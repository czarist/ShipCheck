#include "Core/Check.h"

#include <algorithm>
#include <bitset>
#include <functional>
#include <limits>
#include <map>

namespace shipcheck {
namespace exporters {

namespace {

// One element of a grammar: a set of bytes or a group, repeated from `least` to `most` times.
struct Node {
  bool group = false;
  bool negated = false;  // a negated class: one whole UTF-8 code point whose lead byte is not in `set` (a class lists ASCII only)
  std::bitset<256> set;
  std::vector<Node> children;
  std::size_t least = 1;
  std::size_t most = 1;
};

struct Compiled {
  bool valid = false;
  std::vector<Node> nodes;
};

// Compiles the subset of regular expressions the formats use (see Check::Matches). No exception: a pattern that
// is not in the subset is `valid == false` and matches nothing.
class Grammar {
 public:
  explicit Grammar(std::string_view pattern) : p_(pattern) {}

  Compiled Compile() {
    Compiled out;
    if (p_.size() < 2 || p_.front() != '^' || p_.back() != '$') return out;
    p_ = p_.substr(1, p_.size() - 2);
    out.nodes = Sequence(0);
    out.valid = ok_ && at_ == p_.size();
    return out;
  }

 private:
  static constexpr std::size_t kMany = std::numeric_limits<std::size_t>::max();

  std::vector<Node> Sequence(int depth) {
    std::vector<Node> nodes;
    while (ok_ && at_ < p_.size() && p_[at_] != ')') {
      Node node;
      const char c = p_[at_];
      if (c == '(') {
        if (depth > 4) {
          ok_ = false;
          break;
        }
        at_++;
        node.group = true;
        node.children = Sequence(depth + 1);
        if (!ok_ || at_ >= p_.size() || p_[at_] != ')') {
          ok_ = false;
          break;
        }
        at_++;
      } else if (c == '[') {
        Class(node);
      } else if (c == '\\' && at_ + 1 < p_.size()) {
        node.set.set(static_cast<unsigned char>(p_[at_ + 1]));
        at_ += 2;
      } else if (std::string_view("{}.|*^$+?]\\").find(c) != std::string_view::npos) {
        ok_ = false;
        break;
      } else {
        node.set.set(static_cast<unsigned char>(c));
        at_++;
      }
      if (ok_) Quantifier(node);
      nodes.push_back(std::move(node));
    }
    return nodes;
  }

  // `[a-z0-9_./:-]`: ranges and literals; a `-` first or last is a literal; a leading `^` negates it (one whole UTF-8 code point, ASCII members only); a `]` first is a literal.
  void Class(Node& node) {
    at_++;
    const bool negated = at_ < p_.size() && p_[at_] == '^';
    if (negated) at_++;
    bool first = true;
    while (at_ < p_.size() && (p_[at_] != ']' || first)) {
      const unsigned char from = static_cast<unsigned char>(p_[at_]);
      first = false;
      if (negated && from >= 0x80) ok_ = false;
      if (at_ + 2 < p_.size() && p_[at_ + 1] == '-' && p_[at_ + 2] != ']') {
        const unsigned char to = static_cast<unsigned char>(p_[at_ + 2]);
        if (to < from) ok_ = false;
        for (unsigned int b = from; b <= to; b++) node.set.set(b);
        at_ += 3;
      } else {
        node.set.set(from);
        at_++;
      }
    }
    if (at_ >= p_.size()) ok_ = false;
    node.negated = negated;
    at_++;
  }

  void Quantifier(Node& node) {
    if (at_ >= p_.size()) return;
    const char c = p_[at_];
    if (c == '?') {
      node.least = 0;
      node.most = 1;
      at_++;
    } else if (c == '+') {
      node.least = 1;
      node.most = kMany;
      at_++;
    } else if (c == '{') {
      at_++;
      const std::size_t low = Number();
      std::size_t high = low;
      if (at_ < p_.size() && p_[at_] == ',') {
        at_++;
        high = Number();
      }
      if (at_ >= p_.size() || p_[at_] != '}' || high < low) {
        ok_ = false;
        return;
      }
      at_++;
      node.least = low;
      node.most = high;
    }
  }

  std::size_t Number() {
    std::size_t value = 0;
    std::size_t digits = 0;
    while (at_ < p_.size() && p_[at_] >= '0' && p_[at_] <= '9') {
      value = value * 10 + static_cast<std::size_t>(p_[at_] - '0');
      at_++;
      digits++;
    }
    if (digits == 0 || digits > 6) ok_ = false;
    return value;
  }

  std::string_view p_;
  std::size_t at_ = 0;
  bool ok_ = true;
};

using Next = std::function<bool(std::size_t)>;

// The byte width of the well-formed UTF-8 code point at `at` (the shortest form is not checked); 0 when it is not one.
std::size_t CodePointWidth(std::string_view text, std::size_t at) {
  const unsigned char lead = static_cast<unsigned char>(text[at]);
  std::size_t width = 0;
  if (lead < 0x80) {
    width = 1;
  } else if (lead >= 0xC2 && lead <= 0xDF) {
    width = 2;
  } else if (lead >= 0xE0 && lead <= 0xEF) {
    width = 3;
  } else if (lead >= 0xF0 && lead <= 0xF4) {
    width = 4;
  }
  if (width == 0 || at + width > text.size()) return 0;
  for (std::size_t i = 1; i < width; i++) {
    if ((static_cast<unsigned char>(text[at + i]) & 0xC0) != 0x80) return 0;
  }
  return width;
}

bool MatchNodes(const std::vector<Node>& nodes, std::size_t index, std::string_view text, std::size_t at, const Next& next);

// `nodes[index]` from its `count`-th repeat on, greedy, backing off when the rest does not match.
bool MatchRepeat(const std::vector<Node>& nodes, std::size_t index, std::size_t count, std::string_view text, std::size_t at,
                 const Next& next) {
  const Node& node = nodes[index];
  if (count < node.most) {
    // A repeat that consumed nothing satisfies every remaining repeat (more would match nothing too): no endless loop.
    const Next again = [&](std::size_t after) {
      return after > at ? MatchRepeat(nodes, index, count + 1, text, after, next) : MatchNodes(nodes, index + 1, text, after, next);
    };
    bool matched = false;
    if (node.group) {
      matched = MatchNodes(node.children, 0, text, at, again);
    } else if (node.negated) {
      const std::size_t width = at < text.size() ? CodePointWidth(text, at) : 0;
      matched = width != 0 && !node.set[static_cast<unsigned char>(text[at])] && again(at + width);
    } else {
      matched = at < text.size() && node.set[static_cast<unsigned char>(text[at])] && again(at + 1);
    }
    if (matched) return true;
  }
  return count >= node.least && MatchNodes(nodes, index + 1, text, at, next);
}

bool MatchNodes(const std::vector<Node>& nodes, std::size_t index, std::string_view text, std::size_t at, const Next& next) {
  if (index == nodes.size()) return next(at);
  return MatchRepeat(nodes, index, 0, text, at, next);
}

}  // namespace

bool Check::Matches(std::string_view pattern, std::string_view text) {
  static std::map<std::string, Compiled> cache;
  const std::string key(pattern);
  auto found = cache.find(key);
  if (found == cache.end()) found = cache.emplace(key, Grammar(pattern).Compile()).first;
  if (!found->second.valid) return false;
  return MatchNodes(found->second.nodes, 0, text, 0, [&](std::size_t end) { return end == text.size(); });
}

std::int64_t Check::N(const Value& value) { return value.AsInt(); }

bool Check::Object(Problems& report, const Value& value, std::string_view pointer, const Names& allowed, const Names& required) {
  if (!value.IsObject()) {
    report.Add("wrong_type", pointer);
    return false;
  }
  bool passed = true;
  for (const std::string& key : value.Keys()) {
    if (std::find(allowed.begin(), allowed.end(), key) == allowed.end()) {
      report.Add("unknown_member", Problems::At(pointer, key));
      passed = false;
    }
  }
  for (const std::string_view key : required) {
    if (!value.Has(key)) {
      report.Add("missing_member", Problems::At(pointer, key));
      passed = false;
    }
  }
  return passed;
}

bool Check::Present(const Value& value, const Names& keys) {
  for (const std::string_view key : keys) {
    if (!value.Has(key)) return false;
  }
  return true;
}

bool Check::Array(Problems& report, const Value& value, std::string_view pointer, std::size_t low, std::size_t high) {
  if (!value.IsArray()) {
    report.Add("wrong_type", pointer);
    return false;
  }
  if (value.Size() < low) {
    report.Add("invalid_value", pointer);
    return false;
  }
  if (value.Size() > high) {
    report.Add("too_many_items", pointer);
    return false;
  }
  return true;
}

bool Check::Integer(Problems& report, const Value& value, std::string_view pointer, std::int64_t low, std::int64_t high) {
  if (!value.IsInt()) {
    report.Add("wrong_type", pointer);
    return false;
  }
  if (value.AsInt() < low || value.AsInt() > high) {
    report.Add("invalid_value", pointer);
    return false;
  }
  return true;
}

bool Check::Boolean(Problems& report, const Value& value, std::string_view pointer) {
  if (!value.IsBool()) {
    report.Add("wrong_type", pointer);
    return false;
  }
  return true;
}

bool Check::Token(Problems& report, const Value& value, std::string_view pointer, std::string_view pattern) {
  if (!value.IsString()) {
    report.Add("wrong_type", pointer);
    return false;
  }
  if (!Matches(pattern, value.AsString())) {
    report.Add("invalid_value", pointer);
    return false;
  }
  return true;
}

bool Check::Choice(Problems& report, const Value& value, std::string_view pointer, const Names& allowed) {
  if (!value.IsString()) {
    report.Add("wrong_type", pointer);
    return false;
  }
  if (std::find(allowed.begin(), allowed.end(), value.AsString()) != allowed.end()) return true;
  report.Add("invalid_value", pointer);
  return false;
}

bool Check::Label(Problems& report, const Value& value, std::string_view pointer, std::size_t most) {
  if (!value.IsString()) {
    report.Add("wrong_type", pointer);
    return false;
  }
  const std::size_t length = Text::Length(value.AsString());
  if (length < 1 || length > most || !Printable(value.AsString())) {
    report.Add("invalid_value", pointer);
    return false;
  }
  return true;
}

bool Check::Printable(std::string_view text) {
  for (const std::int32_t code : Text::CodePoints(text)) {
    if (!PrintableCode(code)) return false;
  }
  return true;
}

bool Check::PrintableCode(std::int32_t code) {
  if (code < 0x20 || (code >= 0x7f && code <= 0x9f)) return false;
  return code < 0xd800 || code > 0xdfff;
}

std::string Check::CleanLabel(std::string_view text, std::size_t most) {
  std::string kept;
  for (const std::int32_t code : Text::CodePoints(text)) {
    if (PrintableCode(code)) Text::Append(kept, code);
  }
  return Text::Left(kept, most);
}

bool Check::Row(Problems& report, const Value& value, std::string_view pointer, std::size_t count) {
  if (!value.IsArray()) {
    report.Add("wrong_type", pointer);
    return false;
  }
  if (value.Size() != count) {
    report.Add("invalid_value", pointer);
    return false;
  }
  bool passed = true;
  for (std::size_t i = 0; i < count; i++) {
    if (!value.At(i).IsInt()) {
      report.Add("wrong_type", Problems::At(pointer, i));
      passed = false;
    }
  }
  return passed;
}

void Check::Header(Problems& report, const Value& model, std::string_view format) {
  if (model.Has("format")) {
    const Value& name = model.Get("format");
    if (!name.IsString()) report.Add("wrong_type", "/format");
    else if (name.AsString() != format) report.Add("invalid_value", "/format");
  }
  if (model.Has("formatVersion")) {
    const Value& version = model.Get("formatVersion");
    if (!version.IsInt()) report.Add("wrong_type", "/formatVersion");
    else if (version.AsInt() != 1) report.Add("unsupported_version", "/formatVersion");
  }
  if (model.Has(ExporterMember)) Label(report, model.Get(ExporterMember), Problems::At("", ExporterMember), LabelMax);
}

void Check::Labels(Problems& report, const Value& value, std::string_view pointer, const Names& names, std::size_t most) {
  if (!Object(report, value, pointer, names, Names())) return;
  for (const std::string_view key : names) {
    if (value.Has(key)) Label(report, value.Get(key), Problems::At(pointer, key), most);
  }
}

void Check::Unique(Problems& report, std::unordered_set<std::string>& seen, const std::string& value, std::string_view pointer,
                   std::string_view problem) {
  if (!seen.insert(value).second) report.Add(problem, pointer);
}

}  // namespace exporters
}  // namespace shipcheck
