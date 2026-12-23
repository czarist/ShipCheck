#include "Core/Capture/AudioCapture.h"

#include <algorithm>

#include "Core/Capture/Rollover.h"
#include "Core/Check.h"
#include "Core/Exporter.h"
#include "Core/Formats/AudioCues.h"
#include "Core/Sink.h"
#include "Core/Text.h"

namespace shipcheck {
namespace exporters {

namespace {

Value SpoolFailed(const char* step, int error) {
  return Conf::Problem("exporter.spool_failed", {{"step", Value::String(step)}, {"error", Value::Int(error)}});
}

}  // namespace

std::vector<Value> AudioCapture::Start(const Value& config) {
  std::vector<Value> problems = session.Begin(config, Rollover::Segments("audio_cues"));
  if (!problems.empty()) return problems;
  problems = Declare(config);
  std::int64_t headBytes = 0;
  if (problems.empty()) {
    Encoded head = Exporter::Encode("audio_cues", Header());
    problems = head.problems;
    headBytes = static_cast<std::int64_t>(head.bytes.size());
  }
  if (!problems.empty()) {
    session.state = Session::Idle;
    return problems;
  }
  head_ = headBytes;
  audioWritten = 0;
  visualWritten = 0;
  lastAudio_ = -1;
  lastVisual_ = -1;
  if (!BeginSegment()) {
    session.state = Session::Idle;
    return Conf::One(SpoolFailed("open", OpenError()));
  }
  return {};
}

std::vector<Value> AudioCapture::Declare(const Value& config) {
  const Value none = Value::Array();
  const Value& cues = config.Has("cues") ? config.Get("cues") : none;
  const Value& visuals = config.Has("visuals") ? config.Get("visuals") : none;
  std::int64_t window = 0;
  std::int64_t mostAudio = 0;
  std::int64_t mostVisual = 0;
  const bool windowOk = Conf::Int(config, "window_ms", DefaultWindowMs, window);
  const bool audioOk = Conf::Int(config, "max_audio", Rollover::AudioEvents, mostAudio);
  const bool visualOk = Conf::Int(config, "max_visual", Rollover::VisualEvents, mostVisual);
  if (!cues.IsArray() || cues.Size() == 0) return Conf::One(Conf::Invalid("cues"));
  if (!visuals.IsArray()) return Conf::One(Conf::Invalid("visuals"));
  if (!windowOk || window < 1 || window > AudioCues::MaxWindowMs) return Conf::One(Conf::Invalid("window_ms"));
  if (!audioOk || mostAudio < 1 || mostAudio > Rollover::AudioEvents) return Conf::One(Conf::Invalid("max_audio"));
  if (!visualOk || mostVisual < 1 || mostVisual > Rollover::VisualEvents) return Conf::One(Conf::Invalid("max_visual"));
  cueIndex_.clear();
  directional_.clear();
  std::int64_t gap = window;
  for (std::size_t i = 0; i < cues.Size(); i++) {
    const Value& cue = cues.At(i);
    if (!cue.IsObject()) return Conf::One(Conf::Invalid("cues"));
    if (!cue.Has("role")) {
      return Conf::One(Conf::Problem("exporter.cue_role_missing", {{"cue", Value::String(Text::Left(Text::Str(cue.Get("id")), 64))}}));
    }
    if (cue.Get("id").IsString() && cueIndex_.count(cue.Get("id").AsString()) == 0) cueIndex_[cue.Get("id").AsString()] = static_cast<int>(i);
    directional_.push_back(cue.Get("directional").IsBool() && cue.Get("directional").AsBool() ? 1 : 0);
    // A window beyond the format's limit is saturated here (the file would refuse it later), so the product below cannot overflow.
    if (cue.Get("windowMs").IsInt() && cue.Get("windowMs").AsInt() > gap) gap = std::min<std::int64_t>(cue.Get("windowMs").AsInt(), AudioCues::MaxWindowMs);
  }
  visualIndex_.clear();
  for (std::size_t i = 0; i < visuals.Size(); i++) {
    if (visuals.At(i).IsString() && visualIndex_.count(visuals.At(i).AsString()) == 0) visualIndex_[visuals.At(i).AsString()] = static_cast<int>(i);
  }
  gap_ = gap * 1000;
  cues_ = cues;
  visuals_ = visuals;
  maxAudio_ = mostAudio;
  maxVisual_ = mostVisual;
  labels_ = Value::Object();
  for (const char* key : {"name", "engine", "build"}) {
    const std::string text = Check::CleanLabel(Conf::Str(config, key, ""));
    if (!text.empty()) labels_.Set(key, Value::String(text));
  }
  return {};
}

// The model of a file without its rows.
Value AudioCapture::Header() const {
  Value model = Value::Object();
  model.Set("cues", cues_);
  model.Set("visuals", visuals_);
  model.Set("audioEvents", Value::Array());
  model.Set("visualEvents", Value::Array());
  if (!session.signature.empty()) model.Set(Check::ExporterMember, Value::String(session.signature));
  if (labels_.Size() > 0) model.Set("log", labels_);
  return model;
}

bool AudioCapture::BeginSegment() {
  audioRows_ = 0;
  visualRows_ = 0;
  bytes_ = 0;
  bool opened = audio_.Open(session.SpoolPath(KindAudio), 3, BufferRows);
  if (opened) opened = visual_.Open(session.SpoolPath(KindVisual), 3, BufferRows);
  if (!opened) DiscardSpools();
  return opened;
}

void AudioCapture::DiscardSpools() {
  audio_.Discard();
  visual_.Discard();
}

int AudioCapture::OpenError() const { return audio_.failed ? audio_.error : visual_.error; }

bool AudioCapture::Cue(std::int64_t t, std::string_view id, int direction) { return Take(false, t, id, direction); }

bool AudioCapture::Visual(std::int64_t t, std::string_view id, int direction) { return Take(true, t, id, direction); }

bool AudioCapture::Take(bool isVisual, std::int64_t t, std::string_view id, int direction) {
  if (session.state != Session::Running) {
    session.ignored++;
    return false;
  }
  const auto& index = isVisual ? visualIndex_ : cueIndex_;
  const auto found = index.find(id);
  const int k = found != index.end() ? found->second : -1;
  const std::string reason = Refused(isVisual, t, k, direction);
  if (!reason.empty()) {
    session.Note("exporter.cue_event_dropped", "reason", reason);
    return false;
  }
  if (!isVisual && (direction > 0) != (directional_[static_cast<std::size_t>(k)] != 0)) {
    session.Note("exporter.direction_mismatch", "cue", id);
    return false;
  }
  if (audioRows_ + visualRows_ > 0 && !MakeRoom(isVisual, t)) {
    session.ignored++;
    return false;
  }
  return Put(isVisual, t, k, direction);
}

// The reason a row would be refused, "" when it is fine. The times of one array never go back; equal ones are legal.
std::string AudioCapture::Refused(bool isVisual, std::int64_t t, int k, int direction) const {
  if (k < 0) return isVisual ? "unknown_visual" : "unknown_cue";
  if (t < 0 || t > Check::MaxSafe) return "time_range";
  if (t < (isVisual ? lastVisual_ : lastAudio_)) return "time_order";
  if (direction < 0 || direction > AudioCues::Sectors) return "direction_range";
  return "";
}

// Ends the file and starts the next when the row at `t` must not go into this one. False when the cap of files is reached
// or a write failed (the row is then counted as ignored).
bool AudioCapture::MakeRoom(bool isVisual, std::int64_t t) {
  const std::string forced = Rollover::AudioHard(isVisual, audioRows_, visualRows_, bytes_, head_, maxAudio_, maxVisual_);
  const std::int64_t latest = std::max(lastAudio_, lastVisual_);
  const bool quiet = t - latest > gap_;
  if (forced.empty() && !(quiet && Rollover::AudioSoft(audioRows_, visualRows_, bytes_, head_, maxAudio_, maxVisual_))) return true;
  if (!Roll()) return false;
  if (!forced.empty() && !quiet) session.Note("exporter.rollover_forced", "reason", forced);
  return true;
}

// Writes one row into the spool of its array and takes it into the state; false when the spool failed.
bool AudioCapture::Put(bool isVisual, std::int64_t t, int k, int direction) {
  Spool& spool = isVisual ? visual_ : audio_;
  if (!spool.Put(t, k, direction, 0)) {
    session.Fail(SpoolFailed("write", spool.error));
    DiscardSpools();
    return false;
  }
  bytes_ += Rollover::Digits(t) + Rollover::Digits(k) + Rollover::Digits(direction) + 6;
  if (isVisual) {
    visualRows_++;
    visualWritten++;
    lastVisual_ = t;
  } else {
    audioRows_++;
    audioWritten++;
    lastAudio_ = t;
  }
  return true;
}

// Finishes the file and starts the next one. False when the cap of files is reached or a write failed.
bool AudioCapture::Roll() {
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
  return true;
}

Summary AudioCapture::Stop() {
  if (session.state == Session::Running) {
    Finish();
    if (session.state == Session::Running) session.state = Session::Stopped;
  }
  return session.Summarize();
}

// Writes the current file: the header from the canonical writer, the rows from the spools.
void AudioCapture::Finish() {
  if (audioRows_ + visualRows_ == 0) {
    DiscardSpools();
    session.Note("exporter.segment_empty");
    return;
  }
  const Encoded encoded = Exporter::Encode("audio_cues", Header());
  std::size_t at = std::string::npos;
  if (encoded.ok) at = encoded.bytes.find(AudioHead);
  if (!encoded.ok || at == std::string::npos) {
    session.Fail(!encoded.ok ? encoded.problems[0] : SpoolFailed("layout", 0));
    DiscardSpools();
    return;
  }
  std::string output;
  output.reserve(encoded.bytes.size() + static_cast<std::size_t>(bytes_) + 1024);  // one allocation: the rows are counted
  output.append(encoded.bytes, 0, at);
  output += AudioHead;
  bool ok = Stream(output, audio_, audioRows_);
  if (ok) {
    output += VisualHead;
    ok = Stream(output, visual_, visualRows_);
  }
  if (!ok) {
    session.Fail(SpoolFailed("read", 0));
    DiscardSpools();
    return;
  }
  output += Tail;
  DiscardSpools();
  const Result result = Sink::WriteSeries(session.folder, session.stem, AudioCues::Suffix, output);
  if (!result.ok) {
    session.Fail(result.problems[0]);
    return;
  }
  session.files.push_back(result.path);
}

// Appends the `count` rows of one spool as `[t,i,d]` lines, each followed by ",\n" except the last, then "\n".
bool AudioCapture::Stream(std::string& output, Spool& spool, std::int64_t count) {
  std::int64_t left = count;
  if (left == 0) return true;
  if (!spool.Rewind()) return false;
  while (left > 0) {
    const std::vector<std::int64_t> rows = spool.Chunk(std::min<std::int64_t>(ChunkRows, left));
    const std::int64_t got = static_cast<std::int64_t>(rows.size()) / 3;
    if (got == 0) return false;
    for (std::int64_t i = 0; i < got; i++) {
      const std::size_t at = static_cast<std::size_t>(i) * 3;
      output += '[';
      output += Text::Str(rows[at]);
      output += ',';
      output += Text::Str(rows[at + 1]);
      output += ',';
      output += Text::Str(rows[at + 2]);
      output += i + 1 < got ? "],\n" : "]";
    }
    left -= got;
    output += left > 0 ? ",\n" : "\n";
  }
  return true;
}

}  // namespace exporters
}  // namespace shipcheck
