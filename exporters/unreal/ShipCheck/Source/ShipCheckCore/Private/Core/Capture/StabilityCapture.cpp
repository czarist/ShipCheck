#include "Core/Capture/StabilityCapture.h"

#include <algorithm>
#include <limits>

#include "Core/Capture/Rollover.h"
#include "Core/Check.h"
#include "Core/Exporter.h"
#include "Core/Formats/SessionStability.h"
#include "Core/Sink.h"
#include "Core/Text.h"

namespace shipcheck {
namespace exporters {

namespace {

Value SpoolFailed(const char* step, int error) {
  return Conf::Problem("exporter.spool_failed", {{"step", Value::String(step)}, {"error", Value::Int(error)}});
}

}  // namespace

std::vector<Value> StabilityCapture::Start(const Value& config) {
  std::vector<Value> problems = session.Begin(config, Rollover::Segments("session_stability"));
  if (!problems.empty()) return problems;
  problems = Declare(config);
  std::int64_t headBytes = 0;
  if (problems.empty()) {
    Encoded head = Exporter::Encode("session_stability", Header(false));
    problems = head.problems;
    headBytes = static_cast<std::int64_t>(head.bytes.size());
  }
  if (!problems.empty()) return Refuse(problems);
  head_ = headBytes;
  samplesWritten = 0;
  nextDue_ = 0;
  last_.assign(resources_.Size(), -1);
  if (!BeginSegment(false)) return Refuse(Conf::One(SpoolFailed("open", SpoolError())));
  return {};
}

std::vector<Value> StabilityCapture::Refuse(std::vector<Value> problems) {
  session.state = Session::Idle;
  return problems;
}

std::vector<Value> StabilityCapture::Declare(const Value& config) {
  const Value none = Value::Array();
  const Value& resources = config.Has("resources") ? config.Get("resources") : none;
  if (!resources.IsArray()) return Conf::One(Conf::Invalid("resources"));
  struct Limit {
    const char* key;
    std::int64_t fallback;
    std::int64_t low;
    std::int64_t high;
  };
  const Limit limits[] = {{"interval_ms", DefaultIntervalMs, 100, 60000},
                          {"max_samples", Rollover::ResourceSamples, 1, Rollover::ResourceSamples},
                          {"max_file_samples", Rollover::FileSamples, 1, Rollover::FileSamples}};
  std::int64_t values[3] = {0, 0, 0};
  for (int i = 0; i < 3; i++) {
    std::int64_t value = 0;
    if (!Conf::Int(config, limits[i].key, limits[i].fallback, value) || value < limits[i].low || value > limits[i].high) {
      return Conf::One(Conf::Invalid(limits[i].key));
    }
    values[i] = value;
  }
  interval_ = values[0];
  maxOwn_ = values[1];
  maxFile_ = values[2];
  hasWarmup_ = config.Has("warmup_ms");
  warmup_ = config.Get("warmup_ms");
  resources_ = resources;
  labels_ = Value::Object();
  for (const char* key : {"name", "engine", "build"}) {
    const std::string text = Check::CleanLabel(Conf::Str(config, key, ""));
    if (!text.empty()) labels_.Set(key, Value::String(text));
  }
  return {};
}

// The model of a file without its samples; a continuation declares a warm-up of 0.
Value StabilityCapture::Header(bool continued) const {
  Value resources = Value::Array();
  for (std::size_t i = 0; i < resources_.Size(); i++) {
    Value item = resources_.At(i).IsObject() ? resources_.At(i) : Value::Object();
    item.Set("samples", Value::Array());
    resources.Push(item);
  }
  Value model = Value::Object();
  model.Set("resources", resources);
  if (!session.signature.empty()) model.Set(Check::ExporterMember, Value::String(session.signature));
  Value labels = labels_;
  if (continued) {
    labels.Set("warmupMs", Value::Int(0));
  } else if (hasWarmup_) {
    labels.Set("warmupMs", warmup_);
  }
  if (labels.Size() > 0) model.Set("session", labels);
  return model;
}

// Opens the spools of a file; false (with every spool of it deleted) when one cannot be created.
bool StabilityCapture::BeginSegment(bool continued) {
  continued_ = continued;
  bytes_ = 0;
  fileSamples_ = 0;
  counts_.assign(resources_.Size(), 0);
  spools_.clear();
  for (std::size_t i = 0; i < resources_.Size(); i++) {
    spools_.push_back(std::make_unique<Spool>());
    const Value& resource = resources_.At(i);
    const std::string id = resource.IsObject() ? Text::Str(resource.Get("id")) : "";
    if (!spools_.back()->Open(session.SpoolPath(std::string(KindPrefix) + id), 2, BufferRows)) {
      for (auto& spool : spools_) spool->Discard();
      return false;
    }
  }
  return true;
}

void StabilityCapture::DiscardSpools() {
  for (auto& spool : spools_) spool->Discard();
  spools_.clear();
}

int StabilityCapture::SpoolError() const {
  for (const auto& spool : spools_) {
    if (spool->failed) return spool->error;
  }
  return 0;
}

bool StabilityCapture::TickDue(std::int64_t t) {
  if (session.state != Session::Running || t < nextDue_) return false;
  nextDue_ = t > std::numeric_limits<std::int64_t>::max() - interval_ ? std::numeric_limits<std::int64_t>::max() : t + interval_;
  return true;
}

bool StabilityCapture::Sample(int index, std::int64_t t, std::int64_t v) {
  if (session.state != Session::Running) {
    session.ignored++;
    return false;
  }
  const std::string reason = Refused(index, t, v);
  if (!reason.empty()) {
    session.Note("exporter.sample_dropped", "reason", reason);
    return false;
  }
  const std::size_t at = static_cast<std::size_t>(index);
  if (Rollover::StabilityFull(counts_[at], fileSamples_, bytes_, head_, maxOwn_, maxFile_)) {
    if (!Roll()) {
      session.ignored++;
      return false;
    }
  }
  if (!spools_[at]->Put(t, v, 0, 0)) {
    session.Fail(SpoolFailed("write", spools_[at]->error));
    DiscardSpools();
    return false;
  }
  bytes_ += Rollover::Digits(t) + Rollover::Digits(v) + 5;
  counts_[at]++;
  fileSamples_++;
  samplesWritten++;
  last_[at] = t;
  return true;
}

// The reason a sample would be refused, "" when it is fine. Times of one resource strictly increase.
std::string StabilityCapture::Refused(int index, std::int64_t t, std::int64_t v) const {
  if (index < 0 || static_cast<std::size_t>(index) >= resources_.Size()) return "unknown_resource";
  if (t < 0 || t > SessionStability::MaxT) return "time_range";
  if (t <= last_[static_cast<std::size_t>(index)]) return "time_order";
  if (v < 0 || v > Check::MaxSafe) return "value_range";
  return "";
}

bool StabilityCapture::Roll() {
  Finish();
  if (session.state != Session::Running) return false;
  if (!session.MayWrite()) {
    session.Exhaust();
    return false;
  }
  if (!BeginSegment(true)) {
    session.Fail(SpoolFailed("open", SpoolError()));
    return false;
  }
  return true;
}

Summary StabilityCapture::Stop() {
  if (session.state == Session::Running) {
    Finish();
    if (session.state == Session::Running) session.state = Session::Stopped;
  }
  return session.Summarize();
}

// Writes the current file (header and layout from the canonical writer, samples from the spools).
void StabilityCapture::Finish() {
  if (fileSamples_ == 0) {
    DiscardSpools();
    session.Note("exporter.segment_empty");
    return;
  }
  const Encoded encoded = Exporter::Encode("session_stability", Header(continued_));
  std::vector<std::string> pieces;
  if (encoded.ok) {
    const std::string delimiter = EmptyList;
    std::size_t from = 0;
    while (true) {
      const std::size_t at = encoded.bytes.find(delimiter, from);
      pieces.push_back(encoded.bytes.substr(from, at == std::string::npos ? std::string::npos : at - from));
      if (at == std::string::npos) break;
      from = at + delimiter.size();
    }
  }
  if (!encoded.ok || pieces.size() != resources_.Size() + 1) {
    session.Fail(!encoded.ok ? encoded.problems[0] : SpoolFailed("layout", 0));
    DiscardSpools();
    return;
  }
  std::string output;
  output.reserve(encoded.bytes.size() + static_cast<std::size_t>(bytes_) + 1024);  // one allocation: the samples are counted
  for (std::size_t r = 0; r < resources_.Size(); r++) {
    output += pieces[r];
    output += ListHead;
    if (!Stream(output, r)) {
      session.Fail(SpoolFailed("read", spools_[r]->error));
      DiscardSpools();
      return;
    }
    output += counts_[r] > 0 ? "\n]}" : "]}";
  }
  output += pieces[resources_.Size()];
  DiscardSpools();
  const Result result = Sink::WriteSeries(session.folder, session.stem, SessionStability::Suffix, output);
  if (!result.ok) {
    session.Fail(result.problems[0]);
    return;
  }
  session.files.push_back(result.path);
}

// Appends the rows of resource `r` as `[t,v]` lines joined with ",\n"; false when the spool cannot be read.
bool StabilityCapture::Stream(std::string& output, std::size_t r) {
  std::int64_t left = counts_[r];
  if (left == 0) return true;
  if (!spools_[r]->Rewind()) return false;
  while (left > 0) {
    const std::vector<std::int64_t> rows = spools_[r]->Chunk(std::min<std::int64_t>(ChunkRows, left));
    const std::int64_t count = static_cast<std::int64_t>(rows.size()) / 2;
    if (count == 0) return false;
    for (std::int64_t i = 0; i < count; i++) {
      const std::size_t at = static_cast<std::size_t>(i) * 2;
      output += '[';
      output += Text::Str(rows[at]);
      output += ',';
      output += Text::Str(rows[at + 1]);
      output += i + 1 < count ? "],\n" : "]";
    }
    left -= count;
    if (left > 0) output += ",\n";
  }
  return true;
}

}  // namespace exporters
}  // namespace shipcheck
