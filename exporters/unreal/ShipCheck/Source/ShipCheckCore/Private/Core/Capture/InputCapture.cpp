#include "Core/Capture/InputCapture.h"

#include <algorithm>

#include "Core/Capture/Rollover.h"
#include "Core/Check.h"
#include "Core/Exporter.h"
#include "Core/Formats/InputSequence.h"
#include "Core/Sink.h"
#include "Core/Text.h"

namespace shipcheck {
namespace exporters {

namespace {

Value SpoolFailed(const char* step, int error) {
  return Conf::Problem("exporter.spool_failed", {{"step", Value::String(step)}, {"error", Value::Int(error)}});
}

}  // namespace

std::vector<Value> InputCapture::Start(const Value& config) {
  std::vector<Value> problems = session.Begin(config, Rollover::Segments("input_sequence"));
  if (!problems.empty()) return problems;
  problems = Declare(config);
  std::int64_t headBytes = 0;
  if (problems.empty()) {
    Encoded head = Exporter::Encode("input_sequence", Header());
    problems = head.problems;
    headBytes = static_cast<std::int64_t>(head.bytes.size());
  }
  if (!problems.empty()) return Refuse(problems);
  head_ = headBytes;
  rowsWritten = 0;
  unchanged = 0;
  lastEvents_ = -1;
  lastApplied_ = -1;
  begun_ = false;
  if (!BeginSegment()) return Refuse(Conf::One(SpoolFailed("open", OpenError())));
  return {};
}

std::vector<Value> InputCapture::Refuse(std::vector<Value> problems) {
  session.state = Session::Idle;
  return problems;
}

std::vector<Value> InputCapture::Declare(const Value& config) {
  const Value none = Value::Array();
  const Value& devices = config.Has("devices") ? config.Get("devices") : none;
  const Value& pairs = config.Has("applied") ? config.Get("applied") : none;
  std::int64_t wanted = 0;
  const bool wantedOk = Conf::Int(config, "max_rows", Rollover::InputRows, wanted);
  if (!devices.IsArray()) return Conf::One(Conf::Invalid("devices"));
  if (!pairs.IsArray()) return Conf::One(Conf::Invalid("applied"));
  if (!wantedOk || wanted < 1 || wanted > Rollover::InputRows) return Conf::One(Conf::Invalid("max_rows"));
  maxRows_ = wanted;
  devices_ = devices;
  deviceOf_.clear();
  controlOf_.clear();
  first_.clear();
  types_.clear();
  for (std::size_t d = 0; d < devices.Size(); d++) {
    const Value& device = devices.At(d);
    const Value& controls = device.Get("controls");
    if (!device.IsObject() || !controls.IsArray()) return Conf::One(Conf::Invalid("devices"));
    first_.push_back(static_cast<int>(deviceOf_.size()));
    for (std::size_t c = 0; c < controls.Size(); c++) {
      const Value& control = controls.At(c);
      if (!control.IsObject() || !control.Get("type").IsString()) return Conf::One(Conf::Invalid("devices"));
      deviceOf_.push_back(static_cast<int>(d));
      controlOf_.push_back(static_cast<int>(c));
      types_.push_back(control.Get("type").AsString());
    }
  }
  const std::size_t total = deviceOf_.size();
  raw_.assign(total, 0);
  used_.assign(total, 0);
  mapped_.assign(total, 0);
  for (std::size_t p = 0; p < pairs.Size(); p++) {
    const Value& pair = pairs.At(p);
    int k = -1;
    if (pair.IsArray() && pair.Size() == 2 && pair.At(0).IsInt() && pair.At(1).IsInt()) k = Index(pair.At(0).AsInt(), pair.At(1).AsInt());
    if (k < 0) return Conf::One(Conf::Invalid("applied"));
    mapped_[static_cast<std::size_t>(k)] = 1;
  }
  hasApplied_ = pairs.Size() > 0;
  labels_ = Value::Object();
  for (const char* key : {"name", "profile"}) {
    const std::string text = Check::CleanLabel(Conf::Str(config, key, ""));
    if (!text.empty()) labels_.Set(key, Value::String(text));
  }
  return {};
}

// The model of a file without its rows.
Value InputCapture::Header() const {
  Value model = Value::Object();
  model.Set("devices", devices_);
  model.Set("events", Value::Array());
  if (hasApplied_) model.Set("applied", Value::Array());
  if (!session.signature.empty()) model.Set(Check::ExporterMember, Value::String(session.signature));
  if (labels_.Size() > 0) model.Set("recording", labels_);
  return model;
}

// The position of a control in the flat arrays, -1 when the device or the control does not exist.
int InputCapture::Index(std::int64_t d, std::int64_t c) const {
  if (d < 0 || d >= static_cast<std::int64_t>(first_.size()) || c < 0) return -1;
  const std::int64_t k = first_[static_cast<std::size_t>(d)] + c;
  if (k >= static_cast<std::int64_t>(deviceOf_.size()) || deviceOf_[static_cast<std::size_t>(k)] != d) return -1;
  return static_cast<int>(k);
}

bool InputCapture::BeginSegment() {
  rows_ = 0;
  bytes_ = 0;
  bool opened = events_.Open(session.SpoolPath(KindEvents), 4, BufferRows);
  if (opened && hasApplied_) opened = applied_.Open(session.SpoolPath(KindApplied), 4, BufferRows);
  if (!opened) DiscardSpools();
  return opened;
}

void InputCapture::DiscardSpools() {
  events_.Discard();
  applied_.Discard();
}

int InputCapture::OpenError() const { return events_.failed ? events_.error : applied_.error; }

bool InputCapture::Begin(std::int64_t t) {
  if (session.state != Session::Running || begun_) return false;
  if (t < 0 || t > Check::MaxSafe) {
    session.Note("exporter.event_dropped", "reason", "time_range");
    return false;
  }
  begun_ = true;
  Seed(t);
  return true;
}

// One row per control with the value in force, at `t` or at the last time of its array if that is later.
void InputCapture::Seed(std::int64_t t) {
  for (std::size_t k = 0; k < deviceOf_.size(); k++) {
    const int at = static_cast<int>(k);
    if (!Put(false, std::max(t, lastEvents_), at, raw_[k])) return;
    if (mapped_[k] != 0 && !Put(true, std::max(t, lastApplied_), at, used_[k])) return;
  }
}

bool InputCapture::Event(std::int64_t t, int d, int c, std::int64_t v) { return Take(false, t, d, c, v); }

bool InputCapture::Applied(std::int64_t t, int d, int c, std::int64_t v) { return Take(true, t, d, c, v); }

bool InputCapture::Take(bool isApplied, std::int64_t t, int d, int c, std::int64_t v) {
  if (session.state != Session::Running) {
    session.ignored++;
    return false;
  }
  const int k = Index(d, c);
  const std::string reason = Refused(isApplied, t, k, v);
  if (!reason.empty()) {
    session.Note("exporter.event_dropped", "reason", reason);
    return false;
  }
  if (!begun_) {
    begun_ = true;
    Seed(t);
    if (session.state != Session::Running) return false;
  }
  const std::size_t at = static_cast<std::size_t>(k);
  if (v == (isApplied ? used_[at] : raw_[at])) {
    unchanged++;
    return false;
  }
  if (Rollover::InputFull(rows_, bytes_, head_, maxRows_)) {
    if (!Roll(t)) {
      session.ignored++;
      return false;
    }
  }
  return Put(isApplied, t, k, v);
}

// The reason a row would be refused, "" when it is fine. Times of one array never go back; equal ones are legal.
std::string InputCapture::Refused(bool isApplied, std::int64_t t, int k, std::int64_t v) const {
  if (k < 0) return "unknown_control";
  const std::size_t at = static_cast<std::size_t>(k);
  if (isApplied && mapped_[at] == 0) return "not_mapped";
  if (t < 0 || t > Check::MaxSafe) return "time_range";
  if (t < (isApplied ? lastApplied_ : lastEvents_)) return "time_order";
  const std::string& type = types_[at];
  const std::int64_t low = type == "axis" ? -InputSequence::One : 0;
  if (v < low || v > InputSequence::One || (type == "button" && v != 0 && v != InputSequence::One)) return "value_range";
  return "";
}

// Writes one row into the spool of its array and takes it into the state; false when the spool failed.
bool InputCapture::Put(bool isApplied, std::int64_t t, int k, std::int64_t v) {
  Spool& spool = isApplied ? applied_ : events_;
  const std::size_t at = static_cast<std::size_t>(k);
  if (!spool.Put(t, deviceOf_[at], controlOf_[at], v)) {
    session.Fail(SpoolFailed("write", spool.error));
    DiscardSpools();
    return false;
  }
  bytes_ += Rollover::Digits(t) + Rollover::Digits(deviceOf_[at]) + Rollover::Digits(controlOf_[at]) + Rollover::DecimalLength(v) + 7;
  rows_++;
  rowsWritten++;
  if (isApplied) {
    used_[at] = v;
    lastApplied_ = t;
  } else {
    raw_[at] = v;
    lastEvents_ = t;
  }
  return true;
}

// Finishes the file and starts the next one at time `t`, which opens with the values in force. False when the cap of files
// is reached or a write failed.
bool InputCapture::Roll(std::int64_t t) {
  Finish();
  if (session.state != Session::Running) return false;
  if (!session.MayWrite()) {
    session.Exhaust();
    return false;
  }
  if (!BeginSegment()) {
    session.Fail(SpoolFailed("open", OpenError()));
    return false;
  }
  Seed(t);
  return session.state == Session::Running;
}

Summary InputCapture::Stop() {
  if (session.state == Session::Running) {
    Finish();
    if (session.state == Session::Running) session.state = Session::Stopped;
  }
  return session.Summarize();
}

// Writes the current file: the header from the canonical writer, the rows from the spools.
void InputCapture::Finish() {
  if (rows_ == 0) {
    DiscardSpools();
    session.Note("exporter.segment_empty");
    return;
  }
  const Encoded encoded = Exporter::Encode("input_sequence", Header());
  std::size_t at = std::string::npos;
  if (encoded.ok) at = encoded.bytes.find(EventsHead);
  if (!encoded.ok || at == std::string::npos) {
    session.Fail(!encoded.ok ? encoded.problems[0] : SpoolFailed("layout", 0));
    DiscardSpools();
    return;
  }
  std::string output;
  output.reserve(encoded.bytes.size() + static_cast<std::size_t>(bytes_) + 1024);  // one allocation: the rows are counted
  output.append(encoded.bytes, 0, at);
  output += EventsHead;
  bool ok = Stream(output, events_);
  if (ok && hasApplied_) {
    output += AppliedHead;
    ok = Stream(output, applied_);
  }
  if (!ok) {
    session.Fail(SpoolFailed("read", 0));
    DiscardSpools();
    return;
  }
  output += Tail;
  DiscardSpools();
  const Result result = Sink::WriteSeries(session.folder, session.stem, InputSequence::Suffix, output);
  if (!result.ok) {
    session.Fail(result.problems[0]);
    return;
  }
  session.files.push_back(result.path);
}

// Appends the rows of one spool as `[t,d,c,v]` lines, each followed by ",\n" except the last, then "\n".
bool InputCapture::Stream(std::string& output, Spool& spool) {
  std::int64_t left = spool.rows;
  if (left == 0) return true;
  if (!spool.Rewind()) return false;
  while (left > 0) {
    const std::vector<std::int64_t> rows = spool.Chunk(std::min<std::int64_t>(ChunkRows, left));
    const std::int64_t count = static_cast<std::int64_t>(rows.size()) / 4;
    if (count == 0) return false;
    for (std::int64_t i = 0; i < count; i++) {
      const std::size_t at = static_cast<std::size_t>(i) * 4;
      output += '[';
      output += Text::Str(rows[at]);
      output += ',';
      output += Text::Str(rows[at + 1]);
      output += ',';
      output += Text::Str(rows[at + 2]);
      output += ',';
      output += Text::Millionths(rows[at + 3]);
      output += i + 1 < count ? "],\n" : "]";
    }
    left -= count;
    output += left > 0 ? ",\n" : "\n";
  }
  return true;
}

}  // namespace exporters
}  // namespace shipcheck
