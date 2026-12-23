#include "Plain/Tables.h"

#include "Plain/Gate.h"
#if SHIPCHECK_CAPTURE

#include <algorithm>
#include <vector>

namespace shipcheck {
namespace exporters {
namespace seam {

namespace {

const std::vector<std::string>& Keyboard() {
  static const std::vector<std::string> names = [] {
    std::vector<std::string> list;
    for (char letter = 'A'; letter <= 'Z'; letter++) list.push_back(std::string(1, letter));
    for (const char* digit : {"Zero", "One", "Two", "Three", "Four", "Five", "Six", "Seven", "Eight", "Nine"}) list.push_back(digit);
    for (int f = 1; f <= 12; f++) list.push_back("F" + std::to_string(f));
    for (const char* key : {"SpaceBar", "Enter", "Escape", "Tab", "BackSpace", "Delete", "Insert", "Home", "End", "PageUp", "PageDown", "Up", "Down", "Left",
                            "Right", "LeftShift", "RightShift", "LeftControl", "RightControl", "LeftAlt", "RightAlt"}) {
      list.push_back(key);
    }
    return list;
  }();
  return names;
}

const std::vector<std::string>& Mouse() {
  static const std::vector<std::string> names = {"LeftMouseButton", "RightMouseButton", "MiddleMouseButton", "ThumbMouseButton", "ThumbMouseButton2"};
  return names;
}

const std::vector<std::string>& PadButtons() {
  static const std::vector<std::string> names = {"Gamepad_FaceButton_Bottom", "Gamepad_FaceButton_Right", "Gamepad_FaceButton_Left", "Gamepad_FaceButton_Top",
                                                 "Gamepad_LeftShoulder", "Gamepad_RightShoulder", "Gamepad_Special_Left", "Gamepad_Special_Right",
                                                 "Gamepad_LeftThumbstick", "Gamepad_RightThumbstick", "Gamepad_DPad_Up", "Gamepad_DPad_Down",
                                                 "Gamepad_DPad_Left", "Gamepad_DPad_Right", "Gamepad_LeftTrigger", "Gamepad_RightTrigger"};
  return names;
}

const std::vector<std::string>& PadAxes() {
  static const std::vector<std::string> names = {"Gamepad_LeftX", "Gamepad_LeftY", "Gamepad_RightX", "Gamepad_RightY", "Gamepad_LeftTriggerAxis",
                                                 "Gamepad_RightTriggerAxis"};
  return names;
}

bool Find(const std::vector<std::string>& names, const std::string& name, int& code) {
  const auto at = std::find(names.begin(), names.end(), name);
  if (at == names.end()) return false;
  code = static_cast<int>(at - names.begin());
  return true;
}

}  // namespace

std::map<std::string, SourceInfo> Tables::Counters() {
  return {{"memory_physical", {"memory", "bytes"}}, {"memory_virtual", {"memory", "bytes"}}, {"object_count", {"objects", "count"}}};
}

std::map<std::string, SourceSpec> Tables::Inputs() {
  return {{"key", {{"button"}, "keyboard", false}},
          {"mouse_button", {{"button"}, "mouse", false}},
          {"pad_button", {{"button"}, "gamepad", true}},
          {"pad_axis", {{"axis", "trigger"}, "gamepad", true}}};
}

ClassTable Tables::Classes() {
  ClassTable table;
  table.plain = "UserWidget";
  table.scroll = "ScrollBox";
  for (const char* name : {"TextBlock", "RichTextBlock"}) table.contrast[name] = "text";
  for (const char* name : {"Border", "Image", "Button", "CheckBox", "SizeBox", "ScaleBox", "ScrollBox", "CanvasPanel", "Overlay", "HorizontalBox", "VerticalBox",
                           "GridPanel", "UniformGridPanel", "WrapBox", "Spacer", "NamedSlot", "PanelWidget", "ContentWidget"}) {
    table.contrast[name] = "structure";
  }
  for (const char* name : {"TextBlock", "RichTextBlock"}) table.layout[name] = "text";
  for (const char* name : {"Button", "CheckBox"}) table.layout[name] = "button";
  table.layout["Image"] = "image";
  table.layout["ScrollBox"] = "container";
  for (const char* name : {"Border", "SizeBox", "ScaleBox", "CanvasPanel", "Overlay", "HorizontalBox", "VerticalBox", "GridPanel", "UniformGridPanel", "WrapBox",
                           "Spacer", "NamedSlot", "PanelWidget", "ContentWidget"}) {
    table.layout[name] = "structure";
  }
  return table;
}

UiOptions Tables::Ui() {
  UiOptions options;
  options.classes = Classes();
  options.scene = "^/[A-Za-z0-9_]{1,64}/[A-Za-z0-9_./-]{1,200}$";
  return options;
}

bool Tables::KeySource(const std::string& keyName, std::string& which, int& code) {
  if (Find(Mouse(), keyName, code)) {
    which = "mouse_button";
  } else if (Find(PadAxes(), keyName, code)) {
    which = "pad_axis";
  } else if (Find(PadButtons(), keyName, code)) {
    which = "pad_button";
  } else if (Find(Keyboard(), keyName, code)) {
    which = "key";
  } else {
    return false;
  }
  return true;
}

}  // namespace seam
}  // namespace exporters
}  // namespace shipcheck

#endif  // SHIPCHECK_CAPTURE
