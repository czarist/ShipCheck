#include "Plain/SeamConfig.h"

#include "Plain/Gate.h"
#if SHIPCHECK_CAPTURE

#include <algorithm>

#include "Core/Capture/Session.h"

namespace shipcheck {
namespace exporters {
namespace seam {

namespace {

bool Blank(const std::string& text) {
  return std::all_of(text.begin(), text.end(), [](char c) { return c == ' ' || c == '\t' || c == '\n' || c == '\r'; });
}

}  // namespace

bool SeamConfig::Read(const std::string& text, const std::string& key, Value& config, std::vector<Value>& problems) {
  config = Value::Object();
  if (Blank(text)) return true;
  const Model::Parsed parsed = Model::FromJson(text);
  if (!parsed.ok || !parsed.value.IsObject()) {
    problems.push_back(Conf::Invalid(key));
    return false;
  }
  config = parsed.value;
  return true;
}

Value SeamConfig::Merge(const Value& basis, const Value& over) {
  Value merged = basis;
  for (const std::string& key : over.Keys()) merged.Set(key, over.Get(key));
  return merged;
}

bool SeamConfig::Manifest(const Value& settings, const std::string& root, const std::string& name, const std::string& version, const std::string& platform,
                          Value& config, std::vector<Value>& problems) {
  for (const std::string& key : settings.Keys()) {
    if (std::find(std::begin(ManifestKeys), std::end(ManifestKeys), key) == std::end(ManifestKeys)) {
      problems.push_back(Conf::Invalid(key));
      return false;
    }
  }
  if (settings.Has("build") && !settings.Get("build").IsObject()) {
    problems.push_back(Conf::Invalid("build"));
    return false;
  }
  Value build = settings.Has("build") ? settings.Get("build") : Value::Object();
  if (!build.Has("name") && !name.empty()) build.Set("name", Value::String(name));
  if (!build.Has("version") && !version.empty()) build.Set("version", Value::String(version));
  if (!build.Has("platform") && !platform.empty()) build.Set("platform", Value::String(platform));
  config = Value::Object();
  config.Set("root", Value::String(root));
  for (const std::string& key : settings.Keys()) {
    if (key != "build") config.Set(key, settings.Get(key));
  }
  if (build.Size() > 0) config.Set("build", build);
  return true;
}

bool SeamConfig::Ui(const Value& settings, const std::string& engine, Value& config, std::vector<Value>& problems) {
  if (settings.Has("themes")) {
    problems.push_back(Conf::Invalid("themes"));
    return false;
  }
  config = settings;
  if (!config.Has("engine") && !engine.empty()) config.Set("engine", Value::String(engine));
  return true;
}

}  // namespace seam
}  // namespace exporters
}  // namespace shipcheck

#endif  // SHIPCHECK_CAPTURE
