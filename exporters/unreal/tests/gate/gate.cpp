#include "gate.h"

#include <algorithm>
#include <cstdint>
#include <filesystem>
#include <fstream>
#include <map>
#include <ostream>
#include <set>
#include <sstream>

#include "Core/Model.h"

namespace shipcheck {
namespace tools {

namespace {

using exporters::Model;
using exporters::Value;

struct Method {
  std::string klass;
  std::string name;
  std::map<std::int64_t, std::int64_t> lines;  // line number to the best count of any file that compiled it

  bool Ran() const {
    return std::any_of(lines.begin(), lines.end(), [](const auto& line) { return line.second > 0; });
  }
  bool Full() const {
    return !lines.empty() && std::all_of(lines.begin(), lines.end(), [](const auto& line) { return line.second > 0; });
  }
};

struct Counts {
  std::int64_t hit = 0;
  std::int64_t total = 0;
};

// What the compiler made, not the developer: it has lines but no method.
bool Generated(const std::string& demangled) {
  return demangled.find("{lambda") != std::string::npos || demangled.find("_GLOBAL__") != std::string::npos ||
         demangled.find("__static_initialization") != std::string::npos;
}

std::string Normal(const std::string& path) { return std::filesystem::path(path).lexically_normal().generic_string(); }

bool Read(const std::string& path, std::string& text) {
  std::ifstream stream(path, std::ios::binary);
  if (!stream) return false;
  std::ostringstream all;
  all << stream.rdbuf();
  text = all.str();
  return true;
}

std::string Replace(std::string text, const std::string& from, const std::string& to) {
  for (std::size_t at = text.find(from); at != std::string::npos; at = text.find(from, at + to.size())) text.replace(at, from.size(), to);
  return text;
}

bool Report(std::ostream& out, const char* name, const Counts& counts) {
  const bool pass = counts.total > 0 && counts.hit * 100 >= static_cast<std::int64_t>(Gate::Threshold) * counts.total;
  const std::int64_t tenths = counts.total == 0 ? 0 : counts.hit * 1000 / counts.total;
  out << name << std::string(9 - std::string(name).size(), ' ') << tenths / 10 << "." << tenths % 10 << "0% (" << counts.hit << " of "
      << counts.total << ")" << (pass ? "" : "  BELOW 80%") << "\n";
  return pass;
}

}  // namespace

std::string Gate::ClassOf(const std::string& demangled, const std::string& file) {
  const std::string name = Replace(demangled, "(anonymous namespace)", "{anonymous}");
  int depth = 0;
  std::size_t end = name.size();
  for (std::size_t i = 0; i < name.size(); i++) {
    if (name[i] == '<') depth++;
    else if (name[i] == '>') depth--;
    else if (name[i] == '(' && depth == 0) {
      end = i;
      break;
    }
  }
  std::vector<std::string> parts;
  std::string current;
  depth = 0;
  for (std::size_t i = 0; i < end; i++) {
    if (name[i] == '<') depth++;
    if (name[i] == '>') depth--;
    if (depth == 0 && name[i] == ':' && i + 1 < end && name[i + 1] == ':') {
      parts.push_back(current);
      current.clear();
      i++;
      continue;
    }
    current.push_back(name[i]);
  }
  parts.push_back(current);
  for (std::size_t k = parts.size() - 1; k-- > 0;) {
    if (!parts[k].empty() && parts[k][0] >= 'A' && parts[k][0] <= 'Z') {
      std::string klass;
      for (std::size_t i = 0; i <= k; i++) klass += (i > 0 ? "::" : "") + parts[i];
      return klass;
    }
  }
  return "file:" + std::filesystem::path(file).filename().generic_string();
}

int Gate::Run(const std::vector<std::string>& args, std::ostream& out, std::ostream& err) {
  std::string sources;
  std::string only = "ShipCheckCore/";
  std::vector<std::string> reports;
  for (std::size_t i = 0; i < args.size(); i++) {
    if (args[i] == "--sources" && i + 1 < args.size()) sources = args[++i];
    else if (args[i] == "--only" && i + 1 < args.size()) only = args[++i];
    else reports.push_back(args[i]);
  }
  if (reports.empty() || sources.empty()) {
    err << "usage: coverage_gate --sources <folder> [--only <path part>] <gcov.json>...\n";
    return 2;
  }

  std::map<std::string, std::int64_t> lines;  // "file:line" to the best count
  std::map<std::string, Method> methods;      // "file|demangled name"
  std::set<std::string> measured;             // every file that has at least one line, whatever the filter
  for (const std::string& path : reports) {
    std::string text;
    if (!Read(path, text)) {
      err << "cannot read " << path << "\n";
      return 2;
    }
    const Model::Parsed parsed = Model::FromJson(text);
    if (!parsed.ok || !parsed.value.IsObject() || !parsed.value.Get("files").IsArray()) {
      err << "cannot read " << path << ": it is not a gcov JSON report\n";
      return 2;
    }
    const Value& files = parsed.value.Get("files");
    for (std::size_t f = 0; f < files.Size(); f++) {
      const Value& entry = files.At(f);
      const std::string file = Normal(entry.Get("file").AsString());
      std::map<std::string, std::string> names;  // mangled to demangled
      const Value& functions = entry.Get("functions");
      for (std::size_t n = 0; n < functions.Size(); n++) {
        names[functions.At(n).Get("name").AsString()] = functions.At(n).Get("demangled_name").AsString();
      }
      const Value& list = entry.Get("lines");
      for (std::size_t l = 0; l < list.Size(); l++) {
        const Value& line = list.At(l);
        if (!line.Get("line_number").IsInt() || !line.Get("count").IsInt()) {
          err << "cannot read " << path << ": a line count is not a number\n";
          return 2;
        }
        measured.insert(file);
        if (file.find(only) == std::string::npos) continue;
        const std::int64_t number = line.Get("line_number").AsInt();
        const std::int64_t count = line.Get("count").AsInt();
        std::int64_t& best = lines[file + ":" + std::to_string(number)];
        best = std::max(best, count);
        const auto demangled = names.find(line.Get("function_name").AsString());
        if (demangled == names.end() || Generated(demangled->second)) continue;
        Method& method = methods[file + "|" + demangled->second];
        method.name = demangled->second;
        method.klass = ClassOf(demangled->second, file);
        std::int64_t& hits = method.lines[number];
        hits = std::max(hits, count);
      }
    }
  }

  // A source that has no line in any report was not compiled with coverage, or never linked: it cannot be measured.
  if (std::filesystem::is_directory(sources)) {
    for (const auto& entry : std::filesystem::recursive_directory_iterator(sources)) {
      if (!entry.is_regular_file() || entry.path().extension() != ".cpp") continue;
      const std::string relative = Normal(std::filesystem::relative(entry.path(), sources).generic_string());
      const bool found = std::any_of(measured.begin(), measured.end(), [&](const std::string& file) {
        return file == relative || (file.size() > relative.size() && file.compare(file.size() - relative.size() - 1, std::string::npos, "/" + relative) == 0);
      });
      if (!found) {
        err << "cannot measure " << relative << ": no line of it is in the report\n";
        return 2;
      }
    }
  } else {
    err << "cannot measure: " << sources << " is not a folder\n";
    return 2;
  }

  std::map<std::string, std::vector<const Method*>> classes;
  Counts lineCounts;
  Counts methodCounts;
  for (const auto& line : lines) {
    lineCounts.total++;
    if (line.second > 0) lineCounts.hit++;
  }
  for (const auto& entry : methods) {
    if (entry.second.lines.empty()) continue;
    classes[entry.second.klass].push_back(&entry.second);
    methodCounts.total++;
    if (entry.second.Ran()) methodCounts.hit++;
  }
  Counts classCounts;
  std::vector<std::string> notCounted;
  for (const auto& entry : classes) {
    const std::int64_t total = static_cast<std::int64_t>(entry.second.size());
    const std::int64_t full = std::count_if(entry.second.begin(), entry.second.end(), [](const Method* m) { return m->Full(); });
    const bool ran = std::any_of(entry.second.begin(), entry.second.end(), [](const Method* m) { return m->Ran(); });
    classCounts.total++;
    if (ran && full * 100 >= static_cast<std::int64_t>(Threshold) * total) {
      classCounts.hit++;
    } else {
      notCounted.push_back("  not counted: " + entry.first + " (" + std::to_string(full) + " of " + std::to_string(total) + " methods ran every line)");
    }
  }

  bool ok = true;
  ok = Report(out, "Lines", lineCounts) && ok;
  ok = Report(out, "Methods", methodCounts) && ok;
  ok = Report(out, "Classes", classCounts) && ok;
  for (const std::string& line : notCounted) out << line << "\n";
  for (const auto& entry : methods) {
    if (entry.second.lines.empty() || entry.second.Full()) continue;
    const std::int64_t hit = std::count_if(entry.second.lines.begin(), entry.second.lines.end(), [](const auto& l) { return l.second > 0; });
    out << "  partial: " << entry.second.name << " (" << hit << " of " << entry.second.lines.size() << " lines)\n";
  }
  return ok ? 0 : 3;
}

}  // namespace tools
}  // namespace shipcheck
