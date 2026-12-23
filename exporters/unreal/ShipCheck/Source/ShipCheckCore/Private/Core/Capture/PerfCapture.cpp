#include "Core/Capture/PerfCapture.h"

#include <algorithm>

#include "Core/Capture/Rollover.h"
#include "Core/Check.h"
#include "Core/Exporter.h"
#include "Core/Formats/PerformanceBudget.h"
#include "Core/Sink.h"
#include "Core/Text.h"

namespace shipcheck {
namespace exporters {

namespace {

Value SpoolFailed(const char* step, int error) {
  return Conf::Problem("exporter.spool_failed", {{"step", Value::String(step)}, {"error", Value::Int(error)}});
}

}  // namespace

std::vector<Value> PerfCapture::Start(const Value& config) {
  std::vector<Value> problems = session.Begin(config, Rollover::Segments("performance_budget"));
  if (!problems.empty()) return problems;
  std::int64_t wanted = 0;
  if (!Conf::Int(config, "max_frames", Rollover::Frames, wanted) || wanted < 1 || wanted > Rollover::Frames) {
    return Refuse(Conf::One(Conf::Invalid("max_frames")));
  }
  maxFrames_ = wanted;
  problems = Declare(config);
  if (problems.empty()) {
    Value dummy = Value::Array();
    if (scenes_.size() > 1) {
      Value marker = Value::Array();
      marker.Push(Value::Int(0));
      marker.Push(Value::Int(0));
      dummy.Push(marker);
    }
    problems = Exporter::Encode("performance_budget", Header(dummy)).problems;
  }
  if (!problems.empty()) return Refuse(problems);
  framesWritten = 0;
  lastT_ = -1;
  current_ = -1;
  unmapped_.clear();
  BeginSegment(false);
  if (spool_.failed) return Refuse(Conf::One(SpoolFailed("open", spool_.error)));
  return {};
}

std::vector<Value> PerfCapture::Refuse(std::vector<Value> problems) {
  session.state = Session::Idle;
  return problems;
}

// The metrics, scenes, labels and budget of the config; returns the problems (a value of the wrong type).
std::vector<Value> PerfCapture::Declare(const Value& config) {
  const Value none = Value::Array();
  const Value noObject = Value::Object();
  const Value& metrics = config.Has("metrics") ? config.Get("metrics") : none;
  const Value& table = config.Has("scenes") ? config.Get("scenes") : noObject;
  const Value& budget = config.Has("budget") ? config.Get("budget") : noObject;
  if (!metrics.IsArray()) return Conf::One(Conf::Invalid("metrics"));
  if (!table.IsObject()) return Conf::One(Conf::Invalid("scenes"));
  if (!budget.IsObject()) return Conf::One(Conf::Invalid("budget"));
  metrics_ = metrics;
  table_ = table;
  budget_ = budget;
  cols_ = 2 + static_cast<int>(metrics_.Size());
  kind2_ = KindOf(0);
  kind3_ = KindOf(1);
  scenes_.clear();
  for (const std::string& key : table_.Keys()) {
    const Value& id = table_.Get(key);
    if (!id.IsString() || !Check::Matches(PerformanceBudget::Id, id.AsString())) {
      return Conf::One(Conf::Problem("exporter.scene_id_invalid", {{"scene", Value::String(Text::Left(Text::Str(id), 64))}}));
    }
    if (std::find(scenes_.begin(), scenes_.end(), id.AsString()) == scenes_.end()) scenes_.push_back(id.AsString());
  }
  if (scenes_.empty()) scenes_.push_back(SessionScene);
  labels_ = Value::Object();
  for (const char* key : {"name", "engine", "hardware"}) {
    const std::string text = Check::CleanLabel(Conf::Str(config, key, ""));
    if (!text.empty()) labels_.Set(key, Value::String(text));
  }
  return {};
}

int PerfCapture::KindOf(std::size_t index) const {
  if (metrics_.Size() <= index) return 0;
  return metrics_.At(index).IsString() && metrics_.At(index).AsString() == DrawCalls ? 1 : 2;
}

// The model of a file without its frames; `markers` are [t, scene index] rows.
Value PerfCapture::Header(const Value& markers) const {
  Value scenes = Value::Array();
  for (const std::string& scene : scenes_) scenes.Push(Value::String(scene));
  Value model = Value::Object();
  model.Set("scenes", scenes);
  model.Set("frames", Value::Array());
  if (!session.signature.empty()) model.Set(Check::ExporterMember, Value::String(session.signature));
  if (labels_.Size() > 0) model.Set("capture", labels_);
  if (metrics_.Size() > 0) model.Set("metrics", metrics_);
  if (budget_.Size() > 0) model.Set("budget", budget_);
  if (scenes_.size() > 1) model.Set("markers", markers);
  return model;
}

void PerfCapture::BeginSegment(bool continued) {
  frames_ = 0;
  bytes_ = 0;
  markerT_.clear();
  markerS_.clear();
  spool_.Open(session.SpoolPath("perf"), cols_, BufferRows);
  needMarker_ = continued && current_ >= 0 && scenes_.size() > 1;
}

bool PerfCapture::Scene(std::int64_t t, std::string_view path) {
  if (session.state != Session::Running) return false;
  if (!table_.Has(path)) {
    if (unmapped_.insert(std::string(path)).second) session.Note("exporter.scene_unmapped", "scene", Text::Left(path, 120));
    return false;
  }
  const int index = static_cast<int>(std::find(scenes_.begin(), scenes_.end(), table_.Get(path).AsString()) - scenes_.begin());
  if (scenes_.size() == 1) {
    current_ = index;
    return true;
  }
  const std::size_t count = markerT_.size();
  if (t < 0 || t > Check::MaxSafe || (count > 0 && t < markerT_[count - 1])) {
    session.Note("exporter.marker_dropped", "reason", "time_order");
    return false;
  }
  if (static_cast<int>(count) >= PerformanceBudget::MaxMarkers) {
    session.Note("exporter.marker_dropped", "reason", "limit");
    return false;
  }
  markerT_.push_back(t);
  markerS_.push_back(index);
  current_ = index;
  needMarker_ = false;
  return true;
}

bool PerfCapture::Frame(std::int64_t t, std::int64_t ft, std::int64_t drawCalls, std::int64_t memory) {
  if (session.state != Session::Running) {
    session.ignored++;
    return false;
  }
  const std::int64_t v2 = kind2_ == 1 ? drawCalls : memory;
  const std::int64_t v3 = kind3_ == 1 ? drawCalls : memory;
  const std::string reason = Refused(t, ft, v2, v3);
  if (!reason.empty()) {
    session.Note("exporter.frame_dropped", "reason", reason);
    return false;
  }
  if (frames_ > 0 && Rollover::PerfFull(frames_, bytes_, static_cast<std::int64_t>(markerT_.size()), maxFrames_)) {
    if (!Roll()) {
      session.ignored++;
      return false;
    }
  }
  if (needMarker_) {
    markerT_.push_back(t);
    markerS_.push_back(current_);
    needMarker_ = false;
  }
  if (!spool_.Put(t, ft, v2, v3)) {
    session.Fail(SpoolFailed("write", spool_.error));
    spool_.Discard();
    return false;
  }
  bytes_ += Rollover::Digits(t) + Rollover::Digits(ft) + cols_ + 3;
  if (cols_ > 2) bytes_ += Rollover::Digits(v2);
  if (cols_ > 3) bytes_ += Rollover::Digits(v3);
  frames_++;
  framesWritten++;
  lastT_ = t;
  return true;
}

// The reason a row would be refused, "" when it is fine.
std::string PerfCapture::Refused(std::int64_t t, std::int64_t ft, std::int64_t v2, std::int64_t v3) const {
  if (t < 0 || t > Check::MaxSafe) return "time_range";
  if (t <= lastT_) return "time_order";
  if (ft < 1 || ft > PerformanceBudget::MaxFt) return "frame_time";
  if (kind2_ != 0 && (v2 < 0 || v2 > PerformanceBudget::MetricMax(metrics_.At(0).AsString()))) return "metric_range";
  if (kind3_ != 0 && (v3 < 0 || v3 > PerformanceBudget::MetricMax(metrics_.At(1).AsString()))) return "metric_range";
  return "";
}

// Finishes the file and starts the next one; false when the cap of files is reached or a write failed.
bool PerfCapture::Roll() {
  Finish();
  if (session.state != Session::Running) return false;
  if (!session.MayWrite()) {
    session.Exhaust();
    return false;
  }
  BeginSegment(true);
  if (spool_.failed) {
    session.Fail(SpoolFailed("open", spool_.error));
    return false;
  }
  return true;
}

Summary PerfCapture::Stop() {
  if (session.state == Session::Running) {
    Finish();
    if (session.state == Session::Running) session.state = Session::Stopped;
  }
  return session.Summarize();
}

// Writes the current segment (header from the canonical writer, rows from the spool) and deletes the spool.
void PerfCapture::Finish() {
  if (frames_ == 0) {
    spool_.Discard();
    session.Note("exporter.segment_empty");
    return;
  }
  if (scenes_.size() > 1 && markerT_.empty()) {
    // The format needs a marker in a file of two or more scenes (docs/performance-budget.md 2.4): frames before the first
    // marker are written (unscoped), but a file with none cannot be. Counted, not silent.
    session.Note("exporter.frame_dropped", "reason", "no_scene", frames_);
    framesWritten -= frames_;
    spool_.Discard();
    return;
  }
  Value markers = Value::Array();
  for (std::size_t m = 0; m < markerT_.size(); m++) {
    Value marker = Value::Array();
    marker.Push(Value::Int(markerT_[m]));
    marker.Push(Value::Int(markerS_[m]));
    markers.Push(marker);
  }
  Encoded encoded = Exporter::Encode("performance_budget", Header(markers));
  if (!encoded.ok || !spool_.Rewind()) {
    session.Fail(!encoded.ok ? encoded.problems[0] : SpoolFailed("read", spool_.error));
    spool_.Discard();
    return;
  }
  const std::size_t tail = std::string_view(Tail).size();
  std::string output;
  output.reserve(encoded.bytes.size() + static_cast<std::size_t>(bytes_) + 1024);  // one allocation: the rows are counted
  output.append(encoded.bytes, 0, encoded.bytes.size() - tail);
  encoded.bytes.clear();
  encoded.bytes.shrink_to_fit();
  std::int64_t left = frames_;
  while (left > 0) {
    const std::vector<std::int64_t> rows = spool_.Chunk(std::min<std::int64_t>(ChunkRows, left));
    const std::int64_t count = static_cast<std::int64_t>(rows.size()) / cols_;
    if (count == 0) break;
    for (std::int64_t r = 0; r < count; r++) {
      const std::size_t at = static_cast<std::size_t>(r) * static_cast<std::size_t>(cols_);
      output += '[';
      output += Text::Str(rows[at]);
      for (int c = 1; c < cols_; c++) {
        output += ',';
        output += Text::Str(rows[at + static_cast<std::size_t>(c)]);
      }
      output += r + 1 < count ? "],\n" : "]";
    }
    left -= count;
    if (left > 0) output += ",\n";
  }
  output += "\n";
  output += Tail;
  spool_.Discard();
  if (left > 0) {
    session.Fail(SpoolFailed("short", 0));
    return;
  }
  const Result result = Sink::WriteSeries(session.folder, session.stem, PerformanceBudget::Suffix, output);
  if (!result.ok) {
    session.Fail(result.problems[0]);
    return;
  }
  session.files.push_back(result.path);
}

}  // namespace exporters
}  // namespace shipcheck
