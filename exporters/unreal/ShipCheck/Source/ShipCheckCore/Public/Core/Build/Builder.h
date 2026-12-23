#pragma once

#include <string>
#include <vector>

#include "Core/Model.h"
#include "Core/Text.h"

namespace shipcheck {
namespace exporters {

// The outcome of a build: the model, or why not.
struct BuildResult {
  bool ok = false;
  Value model = Value::Object();
  std::vector<Value> problems;
  std::vector<Value> notes;
  Value summary = Value::Object();
  std::string path;
};

// The build manifest exporter (docs/exporters.md 3.1, docs/manifest.md): walks an exported build folder, hashes every
// file it lists, checks the references the developer declared against that folder, and writes
// `shipcheck.manifest.json` into it through the validator, writer and sink. Plain data in, plain data out: no engine
// state, so a commandlet, a command and the tests all call it.
//
// Config (an object; every member optional but `root`):
//   root               the absolute build folder (the manifest is written there)
//   build              {name, version, platform}: labels, cleaned and cut; a `platform` outside its grammar is left out
//   rules              [{match, group, critical, required}]: path patterns, in order; the last rule that matches sets each member
//   list               [pattern]: list only the files these match (a subset is a valid manifest); `unexpected_report` must stay off
//   ignore             [path]: files and folders that are not listed and that `unexpected.report` never reports
//   unexpected_report  bool, default false (docs/manifest.md 3.4)
//   references         [{match, paths}]: the files each match refers to; every path must exist in the build
//   signature          the `x-exporter` label ("" for none; default `shipcheck-unreal <VERSION>`)
//   max_files, chunk   test hooks: a lower file limit, a smaller read chunk for the SHA-256
class Builder {
 public:
  inline static const Names Keys = {"root", "build", "rules", "list", "ignore", "unexpected_report", "references", "signature", "max_files", "chunk"};
  inline static const Names Rule = {"match", "group", "critical", "required"};
  inline static const Names Reference = {"match", "paths"};
  inline static const Names Labels = {"name", "version", "platform"};
  static constexpr int MaxEntries = 1000;
  static constexpr const char* DefaultGroup = "default";

  // Builds the model of the manifest of the folder `config.root`, or says why not. Nothing is written.
  static BuildResult Build(const Value& config);
  // `Build`, then the writer and sink: `shipcheck.manifest.json` in the build folder, never overwritten.
  static BuildResult Write(const Value& config);
};

}  // namespace exporters
}  // namespace shipcheck
