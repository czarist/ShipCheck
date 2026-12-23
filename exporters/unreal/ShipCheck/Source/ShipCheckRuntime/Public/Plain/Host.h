#pragma once

#include <cstdint>
#include <string>

namespace shipcheck {
namespace exporters {
namespace seam {

// Everything the runtime capture reads from the engine, as plain values (docs/exporters.md 4.2, 13.4). The Unreal implementation
// is FShipCheckUnrealHost; the tests of the wiring drive the recorder with a fake. Nothing here is an engine type, and the
// recorder holds no engine call: a time or a counter is always an answer of this interface, so no wall-clock value can reach a
// file. `Now` may be called from any thread; every other member from the game thread only.
class Host {
 public:
  virtual ~Host() = default;

  // The session clock in whole microseconds since the host started (monotonic, one rounding).
  virtual std::int64_t Now() = 0;
  // The build is not a Shipping build (the release guard decides on it).
  virtual bool DebugBuild() const = 0;
  // The absolute per-user data folder (Unreal: the project's Saved folder). Output goes below it.
  virtual std::string DataFolder() const = 0;
  // The package path of the map that is loaded, else "".
  virtual std::string MapPath() = 0;
  // The engine label, for example `unreal 5.9.0`.
  virtual std::string Engine() const = 0;
  // The wall clock as a file-name stamp (letters and digits). It may appear in a file name, never in a file.
  virtual std::string Stamp() = 0;
  // Whether raw input events reach the recorder (Slate is up).
  virtual bool RawInput() const = 0;
  // The value of a built-in counter source of Tables::Counters in its unit, or -1 when it cannot be read.
  virtual std::int64_t Counter(const std::string& source) = 0;
  // What the game used for an input action: its value after the modifiers, -1 to 1 (0 for an action that is not known).
  virtual double Applied(const std::string& action) = 0;
};

}  // namespace seam
}  // namespace exporters
}  // namespace shipcheck
