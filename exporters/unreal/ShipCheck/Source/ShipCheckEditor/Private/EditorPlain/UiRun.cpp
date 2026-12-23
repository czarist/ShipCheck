#include "EditorPlain/UiRun.h"

#include <algorithm>
#include <filesystem>
#include <system_error>
#include <utility>

#include "Core/Capture/Session.h"
#include "Core/Messages.h"
#include "Core/Path.h"
#include "Core/Sink.h"
#include "Core/Ui/UiExport.h"
#include "Plain/SeamConfig.h"
#include "Plain/Tables.h"

namespace shipcheck {
namespace exporters {
namespace seam {

namespace {

void Say(const UiRun::Log& log, const std::vector<Value>& entries) {
  for (const Value& entry : entries) log("shipcheck: " + Messages::Text(entry));
}

UiResult Failed(std::vector<Value> problems) {
  UiResult result;
  result.problems = std::move(problems);
  return result;
}

UiResult BuildContrast(const Value& config, const UiOptions& options, ScreenReader& reader) {
  int width = 1920;
  int height = 1080;
  if (config.Has("reference")) {
    width = static_cast<int>(config.Get("reference").At(0).AsInt());
    height = static_cast<int>(config.Get("reference").At(1).AsInt());
  }
  std::vector<Value> problems;
  std::vector<ContrastShot> shots;
  for (std::size_t i = 0; i < config.Get("screens").Size(); i++) {
    const Value& screen = config.Get("screens").At(i);
    ContrastShot shot;
    shot.screen = screen.Get("id").AsString();
    std::vector<Node> unused;
    if (!reader.Read(screen.Has("scene") ? screen.Get("scene").AsString() : "", width, height, 0, shot.nodes, unused, problems)) return Failed(problems);
    shots.push_back(std::move(shot));
  }
  return UiExport::Contrast(config, shots, options);
}

UiResult BuildLayout(const Value& config, const UiOptions& options, ScreenReader& reader) {
  const int frames = config.Has("frames") ? static_cast<int>(config.Get("frames").AsInt()) : UiRun::DefaultFrames;
  std::vector<Value> problems;
  std::vector<LayoutShot> shots;
  for (std::size_t i = 0; i < config.Get("screens").Size(); i++) {
    const Value& screen = config.Get("screens").At(i);
    for (std::size_t r = 0; r < config.Get("resolutions").Size(); r++) {
      const Value& size = config.Get("resolutions").At(r);
      LayoutShot shot;
      shot.screen = screen.Get("id").AsString();
      shot.width = static_cast<int>(size.Get("width").AsInt());
      shot.height = static_cast<int>(size.Get("height").AsInt());
      if (!reader.Read(screen.Has("scene") ? screen.Get("scene").AsString() : "", shot.width, shot.height, frames, shot.nodes, shot.next, problems)) return Failed(problems);
      shots.push_back(std::move(shot));
    }
  }
  return UiExport::Layout(config, shots, options);
}

}  // namespace

int UiRun::Run(const UiArgs& args, ScreenReader& reader, const Log& log) {
  std::vector<Value> problems;
  Value json;
  Value config;
  if (!SeamConfig::Read(args.settingsJson, "uiJson", json, problems) || !SeamConfig::Ui(json, args.engine, config, problems)) {
    Say(log, problems);
    return 1;
  }
  if (args.strict) config.Set("strict", Value::Bool(true));
  const UiOptions options = Tables::Ui();
  std::vector<std::string> formats = args.formats;
  if (formats.empty()) {
    formats.push_back(UiExport::ContrastId);
    if (config.Has("resolutions")) formats.push_back(UiExport::LayoutId);
  }
  const Result inside = Sink::Inside(args.base, args.out.empty() ? std::string(DefaultFolder) : args.out);
  if (!inside.ok) {
    Say(log, inside.problems);
    return 1;
  }
  bool failed = false;
  for (const std::string& format : formats) {
    const std::string bad = UiExport::Check(config, format, options);
    if (!bad.empty()) {
      Say(log, {Conf::Invalid(bad)});
      failed = true;
      continue;
    }
    UiResult built = format == UiExport::ContrastId ? BuildContrast(config, options, reader) : BuildLayout(config, options, reader);
    if (built.ok) {
      std::error_code error;
      std::filesystem::create_directories(Path::From(inside.path), error);
      built = UiExport::Write(built, inside.path);
    }
    Say(log, built.notes);
    if (!built.ok) {
      Say(log, built.problems);
      failed = true;
      continue;
    }
    for (const std::string& path : built.paths) log("shipcheck: wrote " + path.substr(path.find_last_of('/') + 1));
  }
  return failed ? 1 : 0;
}


bool UiRun::ParseFormats(const std::string& text, std::vector<std::string>& formats, const Log& log) {
  formats.clear();
  std::size_t from = 0;
  while (!text.empty() && from <= text.size()) {
    const std::size_t comma = text.find(',', from);
    const std::string item = text.substr(from, comma == std::string::npos ? std::string::npos : comma - from);
    if (item != UiExport::ContrastId && item != UiExport::LayoutId) {
      formats.clear();
      Say(log, {Conf::Invalid("formats")});
      return false;
    }
    if (std::find(formats.begin(), formats.end(), item) == formats.end()) formats.push_back(item);
    if (comma == std::string::npos) break;
    from = comma + 1;
  }
  return true;
}
}  // namespace seam
}  // namespace exporters
}  // namespace shipcheck
