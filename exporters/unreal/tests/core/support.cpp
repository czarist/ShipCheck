#include "support.h"

#include <atomic>
#include <chrono>
#include <cstdlib>
#include <filesystem>
#include <fstream>
#include <regex>
#include <sstream>
#include <stdexcept>

#include "Core/Text.h"

namespace shipcheck {
namespace exporters {
namespace tests {

std::string Env::Repo() {
  const char* value = std::getenv("SHIPCHECK_REPO");
  return value != nullptr ? value : "/repo";
}

std::string Env::Conformance() { return Repo() + "/exporters/conformance"; }

std::string Env::Read(const std::string& path) {
  std::ifstream stream(path, std::ios::binary);
  if (!stream) throw std::runtime_error("cannot read " + path);
  std::ostringstream all;
  all << stream.rdbuf();
  return all.str();
}

bool Env::Exists(const std::string& path) { return std::filesystem::exists(std::filesystem::symlink_status(path)); }

std::string Env::Scratch(const std::string& name) {
  static std::atomic<int> counter{0};
  const auto stamp = std::chrono::steady_clock::now().time_since_epoch().count();
  const std::filesystem::path folder =
      std::filesystem::temp_directory_path() / ("shipcheck-" + name + "-" + std::to_string(stamp) + "-" + std::to_string(counter++));
  std::filesystem::create_directories(folder);
  return folder.generic_string();
}

void Env::Remove(const std::string& path) {
  std::error_code ignored;
  std::filesystem::permissions(path, std::filesystem::perms::owner_all, std::filesystem::perm_options::add, ignored);
  std::filesystem::remove_all(path, ignored);
}

void Env::Write(const std::string& path, std::string_view content) {
  std::ofstream stream(path, std::ios::binary | std::ios::trunc);
  stream.write(content.data(), static_cast<std::streamsize>(content.size()));
}

Value Pairs(const std::vector<Value>& problems) {
  Value pairs = Value::Array();
  for (const Value& problem : problems) {
    Value pair = Value::Array();
    pair.Push(problem.Get("problem"));
    pair.Push(problem.Get("pointer"));
    pairs.Push(pair);
  }
  return pairs;
}

Value Vectors::Index() { return Load(Env::Conformance() + "/vectors.json"); }

Value Vectors::Load(const std::string& path) {
  const Model::Parsed parsed = Model::FromJson(Env::Read(path));
  if (!parsed.ok) throw std::runtime_error(path + " is not JSON (line " + std::to_string(parsed.line) + ")");
  return parsed.value;
}

namespace {

std::string Escaped(const std::string& text) {
  std::string out;
  for (const char c : text) {
    if (std::string_view(R"(\^$.|?*+()[]{})").find(c) != std::string_view::npos) out.push_back('\\');
    out.push_back(c);
  }
  return out;
}

}  // namespace

// The size and SHA-256 that the format document prints for a vector. `pin` is {"table": "file name"} (a row
// `| `file` ... | size | `sha` |`, docs/input-sequence.md 8.2) or {"profile": "name"} (the sentence
// "`name` **size bytes**, `sha`" of the other four).
Pinned Vectors::Printed(const std::string& document, const Value& pin) {
  const std::string text = Env::Read(Env::Repo() + "/" + document);
  std::string pattern;
  if (pin.Has("table")) {
    pattern = "\\| `" + Escaped(pin.Get("table").AsString()) + "`[^|]*\\| ([0-9]+) \\| `([0-9a-f]{64})` \\|";
  } else {
    pattern = "`" + Escaped(pin.Get("profile").AsString()) + "` \\*\\*([0-9]+) bytes\\*\\*, `([0-9a-f]{64})`";
  }
  const std::regex expression(pattern);
  Pinned pinned;
  for (auto it = std::sregex_iterator(text.begin(), text.end(), expression); it != std::sregex_iterator(); ++it) {
    pinned.matches++;
    pinned.size = std::stoll((*it)[1].str());
    pinned.sha256 = (*it)[2].str();
  }
  return pinned;
}

// The JSON block that follows `heading` in a document (the manifest of docs/manifest.md 8.2).
std::string Vectors::JsonBlock(const std::string& document, const std::string& heading) {
  const std::string text = Env::Read(Env::Repo() + "/" + document);
  const std::size_t start = text.find(heading);
  if (start == std::string::npos) return "";
  const std::size_t open = text.find("```json\n", start);
  if (open == std::string::npos) return "";
  const std::size_t close = text.find("\n```", open + 8);
  if (close == std::string::npos) return "";
  return text.substr(open + 8, close - open - 8);
}

// A parsed document as a model: `format` and `formatVersion` dropped (the writer adds them), and for the input
// sequence each decimal `v` turned into its count of millionths, by text (docs/input-sequence.md 3.1).
Value Vectors::DocumentToModel(const std::string& format, const std::string& text) {
  Value model = Model::FromJson(format == "input_sequence" ? MillionthsText(text) : text).value;
  model.Erase("format");
  model.Erase("formatVersion");
  return model;
}

// Rewrites each row `[t,d,c,v]` of a recording so that `v` is an integer count of millionths.
std::string Vectors::MillionthsText(const std::string& text) {
  static const std::regex row("\\[(\\d+),(\\d+),(\\d+),(-?)(\\d+)(?:\\.(\\d+))?\\]");
  std::string out;
  auto last = text.cbegin();
  for (auto it = std::sregex_iterator(text.begin(), text.end(), row); it != std::sregex_iterator(); ++it) {
    const std::smatch& match = *it;
    out.append(last, match[0].first);
    std::string fraction = match[6].matched ? match[6].str() : "";
    fraction.resize(6, '0');
    const long long micro = std::stoll(match[5].str()) * 1000000 + std::stoll(fraction);
    const std::string sign = match[4].str() == "-" && micro != 0 ? "-" : "";
    out += "[" + match[1].str() + "," + match[2].str() + "," + match[3].str() + "," + sign + std::to_string(micro) + "]";
    last = match[0].second;
  }
  out.append(last, text.cend());
  return out;
}

namespace {

std::vector<std::string> Tokens(const std::string& pointer) {
  std::vector<std::string> tokens;
  if (pointer.empty()) return tokens;
  std::size_t start = 1;
  while (true) {
    const std::size_t slash = pointer.find('/', start);
    std::string token = pointer.substr(start, slash == std::string::npos ? std::string::npos : slash - start);
    for (std::size_t at = token.find("~1"); at != std::string::npos; at = token.find("~1", at + 1)) token.replace(at, 2, "/");
    for (std::size_t at = token.find("~0"); at != std::string::npos; at = token.find("~0", at + 1)) token.replace(at, 2, "~");
    tokens.push_back(token);
    if (slash == std::string::npos) break;
    start = slash + 1;
  }
  return tokens;
}

Value* Child(Value* node, const std::string& token) {
  if (node->IsObject()) return node->Find(token);
  return &node->At(static_cast<std::size_t>(std::stoul(token)));
}

Value* NodeAt(Value* model, const std::vector<std::string>& tokens, std::size_t count) {
  Value* node = model;
  for (std::size_t i = 0; i < count; i++) node = Child(node, tokens[i]);
  return node;
}

void SetAt(Value& model, const std::vector<std::string>& tokens, Value value) {
  if (tokens.empty() || (tokens.size() == 1 && tokens[0].empty())) {
    model = std::move(value);
    return;
  }
  Value* parent = NodeAt(&model, tokens, tokens.size() - 1);
  const std::string& last = tokens.back();
  if (parent->IsObject()) {
    parent->Set(last, std::move(value));
    return;
  }
  const std::size_t index = static_cast<std::size_t>(std::stoul(last));
  if (index == parent->Size()) parent->Push(std::move(value));
  else parent->At(index) = std::move(value);
}

Value Varied(Value item, const Value& key, const Value& step, std::int64_t i) {
  const bool self = key.IsString() && key.AsString().empty();
  Value* slot = &item;
  if (!self) slot = key.IsString() ? item.Find(key.AsString()) : &item.At(static_cast<std::size_t>(key.AsInt()));
  if (step.IsString() && step.AsString() == "previous" && i == 0) {
    item.Erase(key.AsString());
    return item;
  }
  if (step.IsString()) {
    const std::int64_t number = step.AsString() == "suffix" ? i : i - 1;
    *slot = Value::String(slot->AsString() + std::to_string(number));
  } else {
    *slot = Value::Int(slot->AsInt() + i * step.AsInt());
  }
  return item;
}

Value Copies(std::int64_t count, const Value& templ, const Value& vary) {
  Value items = Value::Array();
  for (std::int64_t i = 0; i < count; i++) {
    Value item = templ;
    for (std::size_t r = 0; r < vary.Size(); r++) item = Varied(std::move(item), vary.At(r).At(0), vary.At(r).At(1), i);
    items.Push(std::move(item));
  }
  return items;
}

}  // namespace

Value Vectors::Patched(const Value& basis, const Value& testCase) {
  Value model = basis;
  const Value& ops = testCase.Get("ops");
  for (std::size_t o = 0; o < ops.Size(); o++) {
    const Value& op = ops.At(o);
    const std::string& kind = op.At(0).AsString();
    const std::vector<std::string> tokens = Tokens(op.At(1).AsString());
    if (kind == "set") {
      SetAt(model, tokens, op.At(2));
    } else if (kind == "remove") {
      Value* parent = NodeAt(&model, tokens, tokens.size() - 1);
      if (parent->IsObject()) parent->Erase(tokens.back());
      else parent->Remove(static_cast<std::size_t>(std::stoul(tokens.back())));
    } else {
      const Value vary = op.Size() > 4 ? op.At(4) : Value::Array();
      SetAt(model, tokens, Copies(op.At(2).AsInt(), op.At(3), vary));
    }
  }
  return model;
}

}  // namespace tests
}  // namespace exporters
}  // namespace shipcheck
