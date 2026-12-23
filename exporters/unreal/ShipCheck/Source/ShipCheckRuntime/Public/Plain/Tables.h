#pragma once

#include <map>
#include <string>

#include "Core/Capture/Counters.h"
#include "Core/Capture/InputMapping.h"
#include "Core/Ui/UiExport.h"

namespace shipcheck {
namespace exporters {
namespace seam {

// The tables of the Unreal seam that the core takes as data (docs/exporters.md 3.2, 3.3, 3.5, 3.7, 13.6, EX-7): the built-in
// counter sources, the raw input sources, the class table of the UI exports and the grammar of a screen. Plain data keyed by
// Unreal's own names.
class Tables {
 public:
  // What Unreal can measure for a session stability series: the physical and virtual memory of the process and the number of
  // objects. A handle or a thread count is not offered (not proved on both platforms); a game that has such a number declares
  // a counter of its own and feeds it. A kind the engine cannot measure is never faked.
  static std::map<std::string, SourceInfo> Counters();

  // The raw sources the input processor sees: `key`, `mouse_button`, `pad_button` and `pad_axis`. The code of a source is the
  // position of the engine's key name in the table of KeySource, so a control names `{"key": 0}` and not a vendor string.
  static std::map<std::string, SourceSpec> Inputs();

  // The class table of the UI exports keyed by the names of Unreal's UMG classes (EX-7 (b)): the first class of the chain of a
  // widget that is listed decides. A class that is not listed is left out and counted, never assumed.
  static ClassTable Classes();

  // The class table with the grammar of a screen: the path of a widget Blueprint class. Themes are refused (SeamConfig::Ui).
  static UiOptions Ui();

  // The source an engine key name stands for (`SpaceBar`, `Gamepad_LeftX`, `LeftMouseButton`): its kind in Inputs() and its
  // code. False for a key the exporter does not offer.
  static bool KeySource(const std::string& keyName, std::string& which, int& code);
};

}  // namespace seam
}  // namespace exporters
}  // namespace shipcheck
