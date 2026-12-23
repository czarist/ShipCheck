#include "Core/Exporter.h"

#include <algorithm>

#include "Core/Formats/AudioCues.h"
#include "Core/Formats/InputSequence.h"
#include "Core/Formats/LayoutStress.h"
#include "Core/Formats/Manifest.h"
#include "Core/Formats/PerformanceBudget.h"
#include "Core/Formats/SessionStability.h"
#include "Core/Formats/UiContrast.h"
#include "Core/Problems.h"
#include "Core/Version.h"

namespace shipcheck {
namespace exporters {

bool FormatTable::Known(std::string_view id) { return std::find(Ids.begin(), Ids.end(), id) != Ids.end(); }

std::vector<Value> FormatTable::Validate(std::string_view id, const Value& model) {
  if (id == "manifest") return Manifest::Validate(model);
  if (id == "input_sequence") return InputSequence::Validate(model);
  if (id == "performance_budget") return PerformanceBudget::Validate(model);
  if (id == "audio_cues") return AudioCues::Validate(model);
  if (id == "ui_contrast") return UiContrast::Validate(model);
  if (id == "layout_stress") return LayoutStress::Validate(model);
  return SessionStability::Validate(model);
}

std::string FormatTable::Write(std::string_view id, const Value& model) {
  if (id == "manifest") return Manifest::Write(model);
  if (id == "input_sequence") return InputSequence::Write(model);
  if (id == "performance_budget") return PerformanceBudget::Write(model);
  if (id == "audio_cues") return AudioCues::Write(model);
  if (id == "ui_contrast") return UiContrast::Write(model);
  if (id == "layout_stress") return LayoutStress::Write(model);
  return SessionStability::Write(model);
}

std::string FormatTable::Suffix(std::string_view id) {
  if (id == "input_sequence") return InputSequence::Suffix;
  if (id == "performance_budget") return PerformanceBudget::Suffix;
  if (id == "audio_cues") return AudioCues::Suffix;
  if (id == "ui_contrast") return UiContrast::Suffix;
  if (id == "layout_stress") return LayoutStress::Suffix;
  if (id == "session_stability") return SessionStability::Suffix;
  return "";
}

std::string Exporter::Signature() { return std::string("shipcheck-unreal ") + Version::Value; }

Encoded Exporter::Encode(std::string_view id, const Value& model) {
  Encoded result;
  if (!FormatTable::Known(id)) {
    Value problem = Value::Object();
    problem.Set("code", Value::String("exporter.format_unknown"));
    problem.Set("format", Value::String(std::string(id)));
    result.problems.push_back(std::move(problem));
    return result;
  }
  result.problems = FormatTable::Validate(id, model);
  if (!result.problems.empty()) return result;
  std::string data = FormatTable::Write(id, model);
  if (static_cast<std::int64_t>(data.size()) > Sink::MaxBytes) {
    Value problem = Value::Object();
    problem.Set("code", Value::String(Problems::Code));
    problem.Set("problem", Value::String("too_large"));
    problem.Set("pointer", Value::String(""));
    result.problems.push_back(std::move(problem));
    return result;
  }
  result.ok = true;
  result.bytes = std::move(data);
  return result;
}

Result Exporter::Write(std::string_view id, const Value& model, std::string_view folder, std::string_view stem) {
  Encoded encoded = Encode(id, model);
  if (!encoded.ok) {
    Result refused;
    refused.problems = std::move(encoded.problems);
    return refused;
  }
  if (id == "manifest") return Sink::WriteFixed(folder, Manifest::Name, encoded.bytes);
  return Sink::WriteSeries(folder, stem, FormatTable::Suffix(id), encoded.bytes);
}

}  // namespace exporters
}  // namespace shipcheck
