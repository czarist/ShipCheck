#include "EditorPlain/ManifestRun.h"

#include "Core/Build/Builder.h"
#include "Core/Messages.h"
#include "Core/Sink.h"
#include "Core/Text.h"
#include "Plain/SeamConfig.h"

namespace shipcheck {
namespace exporters {
namespace seam {

int ManifestRun::Run(const ManifestArgs& args, const Log& log) {
  if (!Sink::IsAbsolute(args.root)) {
    log("shipcheck: the build folder must be an absolute path (-ShipCheckBuild=<folder>)");
    return 2;
  }
  std::vector<Value> problems;
  Value settings;
  Value config;
  if (!SeamConfig::Read(args.settingsJson, "manifestJson", settings, problems) ||
      !SeamConfig::Manifest(settings, args.root, args.name, args.version, args.platform, config, problems)) {
    for (const Value& problem : problems) log("shipcheck: " + Messages::Text(problem));
    return 1;
  }
  const BuildResult result = Builder::Write(config);
  for (const Value& note : result.notes) log("shipcheck: " + Messages::Text(note));
  for (const Value& problem : result.problems) log("shipcheck: " + Messages::Text(problem));
  if (!result.ok) return 1;
  const Value& summary = result.summary;
  log("shipcheck: manifest written to " + result.path + ": " + Text::Str(summary.Get("listed").AsInt()) + " files listed (" + Text::Str(summary.Get("bytes").AsInt()) +
      " bytes), " + Text::Str(summary.Get("ignored").AsInt()) + " ignored, " + Text::Str(summary.Get("unlisted").AsInt()) + " outside the list");
  return 0;
}

}  // namespace seam
}  // namespace exporters
}  // namespace shipcheck
