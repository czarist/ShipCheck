// The live-bytes memory test of the captures (docs/exporters.md 13.7, the E10 and E12 lessons of the Unity core): the global
// allocation functions of this process are replaced by a counter of the bytes that are alive, a session of 20 times the caps
// of each format is fed into each capture (the four drivers run one after the other in this one process; the meter is
// re-baselined at the start of each, and what a driver keeps is freed before the next), and three things are checked:
//   1. the peak of live bytes above the start stays under a stated ceiling (16 MiB, the Godot 3 test's);
//   2. the live bytes between files are flat: the second half of the session holds no more than the first half did (a leak
//      of a few bytes per row shows up here long before it reaches the ceiling);
//   3. the measurement is not zero: the counter sees the capture's own buffers, and a probe allocation moves it.
// Every written file is read back, validated by its format and removed as it appears, so the disk stays bounded.
// `--inject=keep` keeps every row in a vector and `--inject=leak` leaks 16 bytes per row: each must make this program exit
// 1 and print "MEMORY CEILING EXCEEDED" or "LIVE HEAP GREW", which tools/run-tests.sh requires for every driver (a test
// that cannot fail proves nothing, and a crash, an OOM kill or a timeout is not a red test). With a fault injected a driver
// stops as soon as the ceiling is crossed. `--only=<driver>` runs one driver. No argument runs everything clean.

#include <algorithm>
#include <array>
#include <atomic>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <limits>
#include <new>
#include <string>
#include <vector>

#include "Core/Build/Notes.h"
#include "Core/Build/Walk.h"
#include "Core/Capture/AudioCapture.h"
#include "Core/Capture/InputCapture.h"
#include "Core/Capture/PerfCapture.h"
#include "Core/Capture/Rollover.h"
#include "Core/Capture/StabilityCapture.h"
#include "Core/Formats/AudioCues.h"
#include "Core/Formats/InputSequence.h"
#include "Core/Formats/PerformanceBudget.h"
#include "Core/Formats/SessionStability.h"
#include "Core/Model.h"
#include "Core/Sink.h"

// ---- the live-bytes counter ---------------------------------------------------------------------------------------

namespace {

constexpr std::size_t kHeader = 16;  // the default alignment of operator new on the targets of the image

std::atomic<std::size_t> g_live{0};
std::atomic<std::size_t> g_peak{0};

// One path for every form: `align` is the alignment asked for (kHeader for the plain forms). The block is
// [padding up to the header][size_t: the size asked][user bytes]; the header is as large as the alignment so that the
// user pointer keeps it. Null when the size would overflow or the system has no memory.
void* TakeRaw(std::size_t size, std::size_t align) noexcept {
  if (align < kHeader) align = kHeader;
  const std::size_t header = align;
  if (size > std::numeric_limits<std::size_t>::max() - header - align) return nullptr;
  std::size_t total = size + header;
  total = (total + align - 1) / align * align;
  void* raw = std::aligned_alloc(align, total);
  if (raw == nullptr) return nullptr;
  char* user = static_cast<char*>(raw) + header;
  std::memcpy(user - sizeof(std::size_t), &size, sizeof(std::size_t));
  const std::size_t live = g_live.fetch_add(size) + size;
  std::size_t peak = g_peak.load();
  while (live > peak && !g_peak.compare_exchange_weak(peak, live)) {
  }
  return user;
}

void* Take(std::size_t size, std::size_t align) {
  void* user = TakeRaw(size, align);
  if (user == nullptr) throw std::bad_alloc();  // what the standard requires of the throwing forms
  return user;
}

void Give(void* pointer, std::size_t align) noexcept {
  if (pointer == nullptr) return;
  if (align < kHeader) align = kHeader;
  std::size_t size = 0;
  std::memcpy(&size, static_cast<char*>(pointer) - sizeof(std::size_t), sizeof(std::size_t));
  g_live.fetch_sub(size);
  std::free(static_cast<char*>(pointer) - align);
}

}  // namespace

void* operator new(std::size_t size) { return Take(size, kHeader); }
void* operator new[](std::size_t size) { return Take(size, kHeader); }
void* operator new(std::size_t size, const std::nothrow_t&) noexcept { return TakeRaw(size, kHeader); }
void* operator new[](std::size_t size, const std::nothrow_t&) noexcept { return TakeRaw(size, kHeader); }
void* operator new(std::size_t size, std::align_val_t align) { return Take(size, static_cast<std::size_t>(align)); }
void* operator new[](std::size_t size, std::align_val_t align) { return Take(size, static_cast<std::size_t>(align)); }
void* operator new(std::size_t size, std::align_val_t align, const std::nothrow_t&) noexcept { return TakeRaw(size, static_cast<std::size_t>(align)); }
void* operator new[](std::size_t size, std::align_val_t align, const std::nothrow_t&) noexcept { return TakeRaw(size, static_cast<std::size_t>(align)); }
void operator delete(void* pointer) noexcept { Give(pointer, kHeader); }
void operator delete[](void* pointer) noexcept { Give(pointer, kHeader); }
void operator delete(void* pointer, std::size_t) noexcept { Give(pointer, kHeader); }
void operator delete[](void* pointer, std::size_t) noexcept { Give(pointer, kHeader); }
void operator delete(void* pointer, const std::nothrow_t&) noexcept { Give(pointer, kHeader); }
void operator delete[](void* pointer, const std::nothrow_t&) noexcept { Give(pointer, kHeader); }
void operator delete(void* pointer, std::align_val_t align) noexcept { Give(pointer, static_cast<std::size_t>(align)); }
void operator delete[](void* pointer, std::align_val_t align) noexcept { Give(pointer, static_cast<std::size_t>(align)); }
void operator delete(void* pointer, std::size_t, std::align_val_t align) noexcept { Give(pointer, static_cast<std::size_t>(align)); }
void operator delete[](void* pointer, std::size_t, std::align_val_t align) noexcept { Give(pointer, static_cast<std::size_t>(align)); }
void operator delete(void* pointer, std::align_val_t align, const std::nothrow_t&) noexcept { Give(pointer, static_cast<std::size_t>(align)); }
void operator delete[](void* pointer, std::align_val_t align, const std::nothrow_t&) noexcept { Give(pointer, static_cast<std::size_t>(align)); }

// ---- the test -----------------------------------------------------------------------------------------------------

using namespace shipcheck::exporters;

namespace {

constexpr std::size_t kCeiling = 16u * 1024u * 1024u;  // peak live bytes above the start
constexpr std::size_t kFlat = 64u * 1024u;             // growth allowed between the first and the second half
constexpr std::size_t kNonZero = 64u * 1024u;          // the capture's own buffers are at least this
constexpr int kTimes = 20;                             // sessions of 20 times the caps

enum class Inject { None, Keep, Leak };
Inject g_inject = Inject::None;
std::vector<std::array<std::int64_t, 4>>* g_kept = nullptr;  // `keep`: every row is kept, as a leaking capture would
char* volatile g_sink = nullptr;                           // `leak`: nothing frees these

char* volatile g_probe = nullptr;  // the probe allocation of Probe(), published so that it cannot be elided
void* volatile g_wide = nullptr;

bool g_failed = false;

void Fail(const std::string& message) {
  std::fprintf(stderr, "memory: %s\n", message.c_str());
  g_failed = true;
}

// What an injected fault does for each row the driver feeds.
void Faulty(std::int64_t a, std::int64_t b, std::int64_t c, std::int64_t d) {
  if (g_inject == Inject::Keep) g_kept->push_back({a, b, c, d});
  if (g_inject == Inject::Leak) g_sink = new char[16];
}

struct Meter {
  std::size_t baseline = 0;
  std::size_t firstHalf = 0;
  std::size_t secondHalf = 0;

  void Begin() {
    baseline = g_live.load();
    g_peak.store(baseline);
  }
  // Between files, outside any write: what the capture keeps alive.
  void Sample(bool second) {
    const std::size_t live = g_live.load() > baseline ? g_live.load() - baseline : 0;
    (second ? secondHalf : firstHalf) = std::max(second ? secondHalf : firstHalf, live);
  }
  // With a fault injected there is nothing more to learn once the ceiling is crossed: the driver stops, so that the
  // red run is quick and cannot run the machine out of memory.
  bool Tripped() const { return g_inject != Inject::None && g_live.load() > baseline + kCeiling; }
  std::size_t Peak() const { return g_peak.load() > baseline ? g_peak.load() - baseline : 0; }
};

// An input file writes its values as decimals ("0.005"); the validator reads millionths, as the model holds them.
std::string Millionths(const std::string& text) {
  std::string out;
  std::size_t at = 0;
  while (at < text.size()) {
    std::size_t end = text.find('\n', at);
    if (end == std::string::npos) end = text.size();
    std::string line = text.substr(at, end - at);
    at = end + 1;
    const std::size_t first = line.find_first_not_of(' ');
    const std::size_t close = line.find(']');
    const std::size_t comma = line.rfind(',', close);
    if (first != std::string::npos && line[first] == '[' && close != std::string::npos && comma != std::string::npos && close > comma &&
        std::count(line.begin(), line.end(), ',') >= 3) {
      std::string number = line.substr(comma + 1, close - comma - 1);
      const bool negative = !number.empty() && number[0] == '-';
      if (negative) number.erase(0, 1);
      const std::size_t dot = number.find('.');
      std::string whole = dot == std::string::npos ? number : number.substr(0, dot);
      std::string frac = dot == std::string::npos ? "" : number.substr(dot + 1);
      frac.resize(6, '0');
      std::string digits = whole + frac;
      digits.erase(0, std::min(digits.find_first_not_of('0'), digits.size() - 1));
      line = line.substr(0, comma + 1) + (negative && digits != "0" ? "-" : "") + digits + line.substr(close);
    }
    out += line;
    if (end < text.size()) out += '\n';
  }
  return out;
}

// Reads a written file back, validates it and removes it; the allocations of the check are not part of the measurement.
struct Rows {
  std::int64_t first = 0;   // the rows of `member`
  std::int64_t second = 0;  // the rows of `member2`, when asked
};

template <class Validate>
Rows Check(const std::string& path, Validate validate, const char* member, bool counts, bool millionths = false, const char* member2 = nullptr) {
  const std::size_t savedPeak = g_peak.load();
  Rows rows;
  {
    std::string text;
    std::FILE* file = std::fopen(path.c_str(), "rb");
    if (file == nullptr) {
      Fail("cannot read " + path);
    } else {
      char block[65536];
      std::size_t got = 0;
      while ((got = std::fread(block, 1, sizeof(block), file)) > 0) text.append(block, got);
      std::fclose(file);
      if (text.size() > static_cast<std::size_t>(Sink::MaxBytes)) Fail(path + " is over 8 MiB");
      Model::Parsed parsed = Model::FromJson(millionths ? Millionths(text) : text);
      if (!parsed.ok) {
        Fail(path + " is not JSON");
      } else {
        const std::vector<Value> problems = validate(parsed.value);
        if (!problems.empty()) {
          std::string what;
          for (const std::string& key : problems[0].Keys()) what += " " + key + "=" + (problems[0].Get(key).IsString() ? problems[0].Get(key).AsString() : std::to_string(problems[0].Get(key).AsInt()));
          Fail(path + " is invalid:" + what);
        }
        if (counts) rows.first = static_cast<std::int64_t>(parsed.value.Get(member).Size());
        if (member2 != nullptr && parsed.value.Has(member2)) rows.second = static_cast<std::int64_t>(parsed.value.Get(member2).Size());
      }
    }
  }
  std::error_code ignored;
  std::filesystem::remove(path, ignored);
  g_peak.store(savedPeak);
  return rows;
}

// Checks (and removes) the files a capture has written since the last call; returns the rows they hold.
template <class Validate>
Rows Drain(const Session& session, std::size_t& seen, Validate validate, const char* member, bool counts, bool millionths = false, const char* member2 = nullptr) {
  Rows rows;
  for (; seen < session.files.size(); seen++) {
    const Rows one = Check(session.files[seen], validate, member, counts, millionths, member2);
    rows.first += one.first;
    rows.second += one.second;
  }
  return rows;
}

Value Config(const std::string& folder, const std::string& extra) {
  const Model::Parsed parsed = Model::FromJson(extra);
  Value config = parsed.value;
  config.Set("requested", Value::Bool(true));
  config.Set("debug_build", Value::Bool(true));
  config.Set("folder", Value::String(folder));
  config.Set("stem", Value::String("m"));
  config.Set("signature", Value::String(""));
  return config;
}

std::string Folder(const char* name) {
  const std::filesystem::path folder = std::filesystem::temp_directory_path() / (std::string("shipcheck-memory-") + name);
  std::filesystem::remove_all(folder);
  std::filesystem::create_directories(folder);
  return folder.generic_string();
}

void Report(const char* name, const Meter& meter, std::int64_t rows, std::size_t files) {
  std::printf("memory: %-9s rows %9lld files %3zu peak %7.2f MiB, live first half %6zu B, second half %6zu B\n", name, static_cast<long long>(rows), files,
              static_cast<double>(meter.Peak()) / (1024.0 * 1024.0), meter.firstHalf, meter.secondHalf);
  if (meter.Peak() > kCeiling) Fail(std::string(name) + ": MEMORY CEILING EXCEEDED, peak " + std::to_string(meter.Peak()) + " bytes above the start");
  if (meter.secondHalf > meter.firstHalf + kFlat) {
    Fail(std::string(name) + ": LIVE HEAP GREW, first half " + std::to_string(meter.firstHalf) + ", second half " + std::to_string(meter.secondHalf));
  }
  if (meter.Peak() < kNonZero) Fail(std::string(name) + ": the measurement is zero, peak " + std::to_string(meter.Peak()) + " bytes");
}

void Perf() {
  const std::string folder = Folder("perf");
  PerfCapture capture;
  if (!capture.Start(Config(folder, "{\"metrics\": [\"drawCalls\", \"memoryBytes\"], \"max_segments\": 999}")).empty()) return Fail("perf: start");
  Meter meter;
  meter.Begin();
  const std::int64_t total = static_cast<std::int64_t>(PerformanceBudget::MaxFrames) * kTimes;
  std::size_t seen = 0;
  std::int64_t written = 0;
  for (std::int64_t i = 1; i <= total; i++) {
    capture.Frame(i * 16667, 16667, 1200 + i % 50, 600000000 + i);
    Faulty(i, 16667, 0, 0);
    if (i % 50000 == 0) {
      meter.Sample(i > total / 2);
      written += Drain(capture.session, seen, PerformanceBudget::Validate, "frames", true).first;
      if (meter.Tripped()) break;
    }
  }
  const Summary summary = capture.Stop();
  written += Drain(capture.session, seen, PerformanceBudget::Validate, "frames", true).first;
  if (written != total) Fail("perf: " + std::to_string(written) + " rows written of " + std::to_string(total));
  if (summary.state != Session::Stopped) Fail("perf: state " + summary.state);
  Report("perf", meter, written, seen);
}

void Stability() {
  const std::string folder = Folder("stab");
  StabilityCapture capture;
  const std::string resources =
      "[{\"id\": \"mem\", \"kind\": \"memory\", \"unit\": \"bytes\"}, {\"id\": \"gpu\", \"kind\": \"gpu_memory\", \"unit\": \"bytes\"}, "
      "{\"id\": \"objs\", \"kind\": \"objects\", \"unit\": \"count\"}, {\"id\": \"other\", \"kind\": \"other\", \"unit\": \"count\"}]";
  if (!capture.Start(Config(folder, "{\"max_segments\": 999, \"resources\": " + resources + "}")).empty()) return Fail("stability: start");
  Meter meter;
  meter.Begin();
  const std::int64_t total = static_cast<std::int64_t>(SessionStability::MaxFileSamples) * kTimes;
  const std::int64_t each = total / 4;
  std::size_t seen = 0;
  std::int64_t written = 0;
  for (std::int64_t i = 1; i <= each; i++) {
    for (int r = 0; r < 4; r++) {
      capture.Sample(r, i * 1000, 500000000 + i * 10 + r);
      Faulty(i, r, 0, 0);
    }
    if (i % 12500 == 0) {
      meter.Sample(i > each / 2);
      for (; seen < capture.session.files.size(); seen++) {
        std::int64_t rows = 0;
        Check(capture.session.files[seen], [&rows](const Value& model) {
          for (std::size_t r = 0; r < model.Get("resources").Size(); r++) rows += static_cast<std::int64_t>(model.Get("resources").At(r).Get("samples").Size());
          return SessionStability::Validate(model);
        }, "resources", false);
        written += rows;
      }
      if (meter.Tripped()) break;
    }
  }
  capture.Stop();
  for (; seen < capture.session.files.size(); seen++) {
    std::int64_t rows = 0;
    Check(capture.session.files[seen], [&rows](const Value& model) {
      for (std::size_t r = 0; r < model.Get("resources").Size(); r++) rows += static_cast<std::int64_t>(model.Get("resources").At(r).Get("samples").Size());
      return SessionStability::Validate(model);
    }, "resources", false);
    written += rows;
  }
  if (written != each * 4) Fail("stability: " + std::to_string(written) + " samples written of " + std::to_string(each * 4));
  Report("stability", meter, written, seen);
}

void Input() {
  const std::string folder = Folder("input");
  InputCapture capture;
  const std::string pad =
      "[{\"id\": \"pad\", \"kind\": \"gamepad\", \"controls\": [{\"name\": \"left_x\", \"type\": \"axis\"}, "
      "{\"name\": \"trigger\", \"type\": \"trigger\"}, {\"name\": \"a\", \"type\": \"button\"}]}]";
  if (!capture.Start(Config(folder, "{\"max_segments\": 999, \"devices\": " + pad + ", \"applied\": [[0, 0]]}")).empty()) return Fail("input: start");
  Meter meter;
  meter.Begin();
  const std::int64_t total = static_cast<std::int64_t>(InputSequence::MaxRows) * kTimes;
  std::size_t seen = 0;
  std::int64_t fed = 0;
  std::int64_t written = 0;
  capture.Begin(1000);
  for (std::int64_t i = 1; fed < total; i++) {
    const int control = static_cast<int>(i % 3);
    const std::int64_t step = i / 3;
    const std::int64_t value = control == 0 ? (step % 2001 - 1000) * 1000 : control == 1 ? (step % 1001) * 1000 : (step % 2) * 1000000;
    if (capture.Event(1000 + i * 1000, 0, control, value)) fed++;
    if (control == 0 && capture.Applied(1000 + i * 1000, 0, 0, value / 2)) fed++;
    Faulty(i, control, value, 0);
    if (i % 100000 == 0) {
      meter.Sample(fed > total / 2);
      const Rows rows = Drain(capture.session, seen, InputSequence::Validate, "events", true, true, "applied");
      written += rows.first + rows.second;
      if (meter.Tripped()) break;
    }
  }
  const Summary summary = capture.Stop();
  const Rows rest = Drain(capture.session, seen, InputSequence::Validate, "events", true, true, "applied");
  written += rest.first + rest.second;
  if (summary.state != Session::Stopped) Fail("input: state " + summary.state);
  // Every row the capture took is in a file; each file also starts with the seed rows that carry the values in force
  // (3 controls in `events`, 1 pair in `applied`), so the files hold `fed` plus at most 4 per file.
  if (written < fed || written > fed + static_cast<std::int64_t>(seen) * 4) {
    Fail("input: " + std::to_string(written) + " rows written for " + std::to_string(fed) + " taken in " + std::to_string(seen) + " files");
  }
  Report("input", meter, written, seen);
}

void Audio() {
  const std::string folder = Folder("audio");
  AudioCapture capture;
  const std::string cues =
      "[{\"id\": \"door\", \"role\": \"gameplay\", \"alternatives\": [\"anim\"], \"windowMs\": 500}, {\"id\": \"wind\", \"role\": \"flavor\", \"alternatives\": []}]";
  if (!capture.Start(Config(folder, "{\"max_segments\": 999, \"cues\": " + cues + ", \"visuals\": [\"anim\"]}")).empty()) return Fail("audio: start");
  Meter meter;
  meter.Begin();
  const std::int64_t sounds = static_cast<std::int64_t>(AudioCues::MaxAudio) * kTimes;
  const std::int64_t visuals = static_cast<std::int64_t>(AudioCues::MaxVisual) * kTimes;
  std::size_t seen = 0;
  std::int64_t written = 0;
  std::int64_t t = 1000;
  std::int64_t nextVisual = 0;
  std::int64_t taken = 0;  // visuals the capture accepted
  std::int64_t shown = 0;  // visuals found in the files
  for (std::int64_t i = 0; i < sounds; i++) {
    // a quiet moment of 300 ms (more than the 200 ms window) every 1000 sounds, so the soft cut is reached
    t += i % 1000 == 999 ? 300000 : 2000;
    capture.Cue(t, i % 2 == 0 ? "door" : "wind", 0);
    Faulty(i, t, 0, 0);
    // three visuals for every two sounds
    for (int v = 0; v < 2 && nextVisual < visuals && (nextVisual * 2 < (i + 1) * 3); v++, nextVisual++) {
      if (capture.Visual(t + 10 + v, "anim", 0)) taken++;
      Faulty(nextVisual, t, 0, 0);
    }
    if (i % 50000 == 49999) {
      meter.Sample(i > sounds / 2);
      const Rows rows = Drain(capture.session, seen, AudioCues::Validate, "audioEvents", true, false, "visualEvents");
      written += rows.first;
      shown += rows.second;
      if (meter.Tripped()) break;
    }
  }
  const Summary summary = capture.Stop();
  const Rows rest = Drain(capture.session, seen, AudioCues::Validate, "audioEvents", true, false, "visualEvents");
  written += rest.first;
  shown += rest.second;
  if (summary.state != Session::Stopped) Fail("audio: state " + summary.state);
  if (written != sounds) Fail("audio: " + std::to_string(written) + " sounds written of " + std::to_string(sounds));
  if (shown != taken || taken != nextVisual) Fail("audio: " + std::to_string(shown) + " visuals written, " + std::to_string(taken) + " taken, " + std::to_string(nextVisual) + " fed");
  Report("audio", meter, written, seen);
}

// The counter must see an allocation and its release, or the test above measures nothing.
void Probe() {
  const std::size_t before = g_live.load();
  constexpr std::size_t kBlock = 1024 * 1024;
  {
    // The block is written through a volatile pointer and published in a volatile global, so that the compiler cannot
    // elide the allocation (a new that is never used may be removed by the optimiser).
    char* block = new char[kBlock];
    volatile char* write = block;
    write[0] = 1;
    write[kBlock - 1] = 1;
    g_probe = block;
    if (g_live.load() < before + kBlock) Fail("the counter does not see a 1 MiB allocation");
    if (g_peak.load() < before + kBlock) Fail("the peak does not see a 1 MiB allocation");
    delete[] g_probe;
    g_probe = nullptr;
    // An over-aligned allocation is seen as well.
    struct alignas(64) Wide {
      char bytes[64];
    };
    Wide* wide = new Wide[1024];
    g_wide = wide;
    if (g_live.load() < before + sizeof(Wide) * 1024) Fail("the counter does not see an over-aligned allocation");
    if (reinterpret_cast<std::uintptr_t>(wide) % 64 != 0) Fail("an over-aligned allocation is not aligned");
    delete[] wide;
    g_wide = nullptr;
  }
  if (g_live.load() != before) Fail("the counter does not see the release of a 1 MiB allocation");
  // The size that cannot be added to the header: the nothrow form says no, the throwing form throws bad_alloc. The
  // functions are called through volatile pointers, so the optimiser cannot assume anything about the results.
  using Plain = void* (*)(std::size_t);
  using NoThrow = void* (*)(std::size_t, const std::nothrow_t&) noexcept;
  Plain volatile plain = static_cast<Plain>(&::operator new);
  NoThrow volatile nothrowNew = static_cast<NoThrow>(&::operator new);
  if (nothrowNew(std::numeric_limits<std::size_t>::max(), std::nothrow) != nullptr) Fail("an overflowing size was served");
  bool thrown = false;
  try {
    void* none = plain(std::numeric_limits<std::size_t>::max());
    ::operator delete(none);
  } catch (const std::bad_alloc&) {
    thrown = true;
  }
  if (!thrown) Fail("an overflowing size did not throw bad_alloc");
}


// E31: the manifest walk over a folder of 100000 files that `ignore` covers. The walk kept every name of a folder before it
// looked at `ignore`; it now counts them as they come and keeps none, so the peak above the start is a few KiB, not the names.
void WalkIgnored() {
  constexpr int kFiles = 100000;
  constexpr std::size_t kWalkCeiling = 2u * 1024u * 1024u;
  const std::string root = Folder("walk");
  std::filesystem::create_directories(root + "/ignored");
  char name[160];
  for (int i = 0; i < kFiles; i++) {
    std::snprintf(name, sizeof(name), "%s/ignored/ignored-file-with-a-long-enough-name-%08d.bin", root.c_str(), i);
    std::ofstream(name).close();
  }
  std::ofstream(root + "/keep.bin") << "k";
  Notes notes;
  Meter meter;
  meter.Begin();
  // `--inject=keep`: the fault of the old walk, every name of the folder kept before `ignore` is looked at.
  std::vector<std::string> kept;
  if (g_inject == Inject::Keep) {
    for (const auto& entry : std::filesystem::directory_iterator(root + "/ignored")) kept.push_back(entry.path().filename().string());
  }
  const WalkResult result = Walk::Run(root, {"ignored"}, {}, {}, 100000, notes);
  const std::size_t peak = meter.Peak();
  std::printf("memory: walk      %d ignored files, peak %7.2f KiB above the start\n", kFiles, static_cast<double>(peak) / 1024.0);
  if (!result.ok || result.paths != std::vector<std::string>{"keep.bin"}) Fail("walk: the walk did not list only keep.bin");
  if (result.ignored != kFiles) Fail("walk: " + std::to_string(result.ignored) + " ignored files counted of " + std::to_string(kFiles));
  if (peak > kWalkCeiling) Fail("walk: MEMORY CEILING EXCEEDED, peak " + std::to_string(peak) + " bytes above the start for ignored names");
  std::error_code ignored;
  std::filesystem::remove_all(root, ignored);
}

}  // namespace

int main(int argc, char** argv) {
  const char* only = nullptr;
  for (int i = 1; i < argc; i++) {
    if (std::strncmp(argv[i], "--only=", 7) == 0) only = argv[i] + 7;
    if (std::strcmp(argv[i], "--inject=keep") == 0) g_inject = Inject::Keep;
    if (std::strcmp(argv[i], "--inject=leak") == 0) g_inject = Inject::Leak;
  }
  std::vector<std::array<std::int64_t, 4>> kept;
  g_kept = &kept;
  Probe();
  auto wanted = [only](const char* name) { return only == nullptr || std::strcmp(only, name) == 0; };
  if (wanted("perf")) Perf();
  kept.clear();
  kept.shrink_to_fit();
  if (wanted("stability")) Stability();
  kept.clear();
  kept.shrink_to_fit();
  if (wanted("input")) Input();
  kept.clear();
  kept.shrink_to_fit();
  if (wanted("audio")) Audio();
  if (wanted("walk")) WalkIgnored();
  std::printf("memory: %s\n", g_failed ? "FAILED" : "ok");
  return g_failed ? 1 : 0;
}
