// The model, the exact JSON reader, the checks, the canonical text pieces, the messages and the entry point of the
// core. Ported from the Unity Core tests, plus what the C++ core does differently: 64-bit integers, duplicate keys
// refused, a bounded depth, the grammar matcher.

#include <initializer_list>
#include <limits>
#include <string>
#include <unordered_set>

#include "Core/Check.h"
#include "Core/Exporter.h"
#include "Core/Formats/Manifest.h"
#include "Core/Messages.h"
#include "Core/Model.h"
#include "Core/Problems.h"
#include "Core/Text.h"
#include "Core/Version.h"
#include "doctest/doctest.h"
#include "support.h"

using namespace shipcheck::exporters;
using namespace shipcheck::exporters::tests;

namespace {

Value Parse(const std::string& text) {
  const Model::Parsed parsed = Model::FromJson(text);
  REQUIRE_MESSAGE(parsed.ok, text);
  return parsed.value;
}

Value List(std::initializer_list<Value> items) {
  Value list = Value::Array();
  for (const Value& item : items) list.Push(item);
  return list;
}

Value Str(const char* text) { return Value::String(text); }
Value Int(std::int64_t number) { return Value::Int(number); }

}  // namespace

TEST_CASE("an object keeps the order of its members after a removal") {
  Value obj = Value::Object();
  obj.Set("a", Int(1));
  obj.Set("b", Int(2));
  obj.Set("c", Int(3));
  CHECK(obj.Erase("a"));
  CHECK_FALSE(obj.Erase("a"));
  obj.Set("a", Int(4));
  CHECK(obj.Keys() == std::vector<std::string>{"b", "c", "a"});
  CHECK(obj.Get("zzz").kind() == Value::Kind::Null);
  CHECK(obj.Find("zzz") == nullptr);
  Value copy = obj;
  copy.Set("b", Int(9));
  CHECK(obj.Get("b").AsInt() == 2);
  obj.Set("b", Int(5));
  CHECK(obj.Size() == 3);
  CHECK(obj.Get("b").AsInt() == 5);
}

TEST_CASE("a value answers for its own kind only") {
  CHECK(Value().kind() == Value::Kind::Null);
  CHECK(Value::Bool(true).AsBool());
  CHECK(Value::Bool(true).IsBool());
  CHECK_FALSE(Int(1).AsBool());
  CHECK(Value::Real(1.5).kind() == Value::Kind::Real);
  CHECK(Int(7).AsInt() == 7);
  CHECK(Str("x").AsInt() == 0);
  CHECK(Int(7).AsString().empty());
  CHECK(Int(7).Size() == 0);
  CHECK(Int(7).Keys().empty());
  CHECK_FALSE(Int(7).Has("a"));
  CHECK(Int(7).IsInt());
  CHECK(Str("s").IsString());
  CHECK(Value::Array().IsArray());
  CHECK(Value::Object().IsObject());
}

TEST_CASE("equality is deep, ignores member order and never equals an integer to a real") {
  CHECK(Parse(R"({"a":1,"b":[1,{"c":"d"}]})").Equals(Parse(R"({"b":[1,{"c":"d"}],"a":1})")));
  CHECK_FALSE(Parse("[1]").Equals(Parse("[1.0]")));
  CHECK_FALSE(Parse("[1]").Equals(Parse("[2]")));
  CHECK_FALSE(Parse("[1]").Equals(Parse("[1,2]")));
  CHECK_FALSE(Parse(R"({"a":1})").Equals(Parse(R"({"a":1,"b":2})")));
  CHECK_FALSE(Parse(R"({"a":1})").Equals(Parse(R"({"b":1})")));
  CHECK_FALSE(Parse(R"({"a":1})").Equals(Parse(R"({"a":2})")));
  CHECK(Parse("1.5").Equals(Parse("1.5")));
  CHECK_FALSE(Parse("1.5").Equals(Parse("2.5")));
  CHECK(Parse("null").Equals(Parse("null")));
  CHECK(Parse("true").Equals(Parse("true")));
  CHECK_FALSE(Parse("true").Equals(Parse("false")));
  CHECK_FALSE(Parse("\"a\"").Equals(Parse("\"b\"")));
  CHECK_FALSE(Parse("\"a\"").Equals(Parse("1")));
}

TEST_CASE("an array item can be removed") {
  Value list = List({Int(1), Int(2), Int(3)});
  list.Remove(1);
  CHECK(list.Equals(List({Int(1), Int(3)})));
  list.At(0) = Int(9);
  CHECK(list.At(0).AsInt() == 9);
}

TEST_CASE("text writes integers by text and millionths as the shortest decimal") {
  CHECK(Text::Millionths(0) == "0");
  CHECK(Text::Millionths(1000000) == "1");
  CHECK(Text::Millionths(-1000000) == "-1");
  CHECK(Text::Millionths(5000) == "0.005");
  CHECK(Text::Millionths(-123456) == "-0.123456");
  CHECK(Text::Millionths(1) == "0.000001");
  CHECK(Text::Millionths(12500000) == "12.5");
  CHECK(Text::Str(std::int64_t{-1234567}) == "-1234567");
  CHECK(Text::Str(std::int64_t{0}) == "0");
  CHECK(Text::Str(std::numeric_limits<std::int64_t>::min()) == "-9223372036854775808");
  CHECK(Text::Str(std::numeric_limits<std::int64_t>::max()) == "9223372036854775807");
  CHECK(Text::Str(Int(7)) == "7");
  CHECK(Text::Str(Value::Bool(true)) == "true");
  CHECK(Text::Str(Value::Bool(false)) == "false");
  CHECK(Text::Str(Value()) == "");
  CHECK(Text::Str(Value::Real(1.5)) == "");
  CHECK(Text::Str(Str("x")) == "x");
}

TEST_CASE("text counts and cuts by code points") {
  const std::string emoji = "a\xF0\x9F\x98\x80" "b";
  CHECK(Text::Length(emoji) == 3);
  CHECK(Text::Left(emoji, 2) == "a\xF0\x9F\x98\x80");
  CHECK(Text::Left(emoji, 0).empty());
  CHECK(Text::Left(emoji, 9) == emoji);
  CHECK(Text::CodePoints(emoji) == std::vector<std::int32_t>{'a', 0x1F600, 'b'});
  CHECK(Text::CodePoints("\xED\xA0\x80") == std::vector<std::int32_t>{0xD800});
  CHECK(Text::CodePoints("\xFF") == std::vector<std::int32_t>{-1});
  CHECK(Text::Length("\xFF\xFE") == 2);
  CHECK(Text::Left("\xFFxy", 2) == "\xFF" "x");
}

TEST_CASE("the utf-8 decoder refuses what is not well formed") {
  std::int32_t code = 0;
  CHECK(Text::Decode("A", 0, code, false) == 1);
  CHECK(code == 'A');
  CHECK(Text::Decode("\xC3\xA9", 0, code, false) == 2);
  CHECK(code == 0xE9);
  CHECK(Text::Decode("\xE2\x82\xAC", 0, code, false) == 3);
  CHECK(code == 0x20AC);
  CHECK(Text::Decode("\xF0\x9F\x98\x80", 0, code, false) == 4);
  CHECK(code == 0x1F600);
  CHECK(Text::Decode("\x80", 0, code, false) == 0);          // a stray continuation byte
  CHECK(Text::Decode("\xC0\x80", 0, code, false) == 0);      // overlong
  CHECK(Text::Decode("\xE0\x80\x80", 0, code, false) == 0);  // overlong
  CHECK(Text::Decode("\xC3", 0, code, false) == 0);          // truncated
  CHECK(Text::Decode("\xC3\x28", 0, code, false) == 0);      // a bad continuation
  CHECK(Text::Decode("\xF4\x90\x80\x80", 0, code, false) == 0);  // over U+10FFFF
  CHECK(Text::Decode("\xF8\x88\x80\x80\x80", 0, code, false) == 0);
  CHECK(Text::Decode("\xED\xA0\x80", 0, code, false) == 0);  // a surrogate
  CHECK(Text::Decode("\xED\xA0\x80", 0, code, true) == 3);
  CHECK(code == 0xD800);
}

TEST_CASE("text appends code points as utf-8") {
  std::string out;
  Text::Append(out, 'a');
  Text::Append(out, 0xE9);
  Text::Append(out, 0x20AC);
  Text::Append(out, 0x1F600);
  Text::Append(out, 0xD800);
  Text::Append(out, -5);
  Text::Append(out, 0x110000);
  CHECK(out == "a\xC3\xA9\xE2\x82\xAC\xF0\x9F\x98\x80\xED\xA0\x80\xEF\xBF\xBD\xEF\xBF\xBD");
}

TEST_CASE("text pieces build the layouts of the formats") {
  Value source = Value::Object();
  source.Set("a", Int(1));
  source.Set("b", Str("x\"y\\z"));
  source.Set("c", Value::Bool(true));
  CHECK(Text::Compact(source, {"a", "b", "c", "missing"}) == "{\"a\": 1, \"b\": \"x\\\"y\\\\z\", \"c\": true}");
  CHECK(Text::Spaced(source, {"a", "c"}) == "{ \"a\": 1, \"c\": true }");
  Raw raw;
  raw["a"] = "[1]";
  CHECK(Text::Compact(source, {"a"}, raw) == "{\"a\": [1]}");
  CHECK(Text::Strings(List({Str("a"), Str("b")})) == "[\"a\", \"b\"]");
  CHECK(Text::Strings(Value::Array()) == "[]");
  CHECK(Text::Row(List({Int(1), Int(2), Int(3)})) == "[1,2,3]");
  CHECK(Text::SpacedRows(List({List({Int(1), Int(2)}), List({Int(3), Int(4)})})) == "[[1, 2], [3, 4]]");
  CHECK(Text::Block({"a", "b"}) == "a,\nb\n");
  CHECK(Text::Block({}).empty());
  CHECK(Text::Scalar(Int(5)) == "5");
  CHECK(Text::Scalar(Str("s")) == "\"s\"");
  CHECK(Text::Lower("#AbC9") == "#abc9");
  CHECK(Text::Join({"a", "b", "c"}, "-") == "a-b-c");
}

TEST_CASE("the reader keeps 64-bit integers exact and refuses what is not an integer") {
  const Value parsed = Parse("{\"a\": [1, 2.0, 1e2, -0, 3.5, 9007199254740993, true, null, \"x\", 9223372036854775807, -9223372036854775808, "
                             "9223372036854775808, 1e999], \"b\": {}}");
  const Value& a = parsed.Get("a");
  CHECK(a.At(0).AsInt() == 1);
  CHECK(a.At(1).kind() == Value::Kind::Real);  // 2.0 is not an integer literal: a validator says wrong_type
  CHECK(a.At(2).kind() == Value::Kind::Real);
  CHECK(a.At(3).IsInt());
  CHECK(a.At(3).AsInt() == 0);
  CHECK(a.At(4).kind() == Value::Kind::Real);
  CHECK(a.At(5).AsInt() == 9007199254740993);  // exact, not rounded to ...992
  CHECK(a.At(6).AsBool());
  CHECK(a.At(7).kind() == Value::Kind::Null);
  CHECK(a.At(8).AsString() == "x");
  CHECK(a.At(9).AsInt() == std::numeric_limits<std::int64_t>::max());
  CHECK(a.At(10).AsInt() == std::numeric_limits<std::int64_t>::min());
  CHECK(a.At(11).kind() == Value::Kind::Real);  // one past int64
  CHECK(a.At(12).kind() == Value::Kind::Real);
  CHECK(parsed.Get("b").Size() == 0);
}

TEST_CASE("the reader reads strings with escapes and surrogate pairs") {
  const Value parsed = Parse("[\"a\\u00e9\\n\\t\\\"\\\\\\/\\b\\f\\r \\ud83d\\ude00\"]");
  CHECK(parsed.At(0).AsString() == "a\xC3\xA9\n\t\"\\/\b\f\r \xF0\x9F\x98\x80");
  CHECK(Parse("[\"\\u0041\\u00E9\"]").At(0).AsString() == "A\xC3\xA9");
}

TEST_CASE("a lone surrogate escape is kept so that a validator can refuse the label") {
  const Value lone = Parse("[\"\\ud800\", \"\\udc00x\", \"\\ud800\\u0041\", \"\\ud800\\n\"]");
  CHECK(lone.At(0).AsString() == "\xED\xA0\x80");
  CHECK(lone.At(1).AsString() == "\xED\xB0\x80x");
  CHECK(lone.At(2).AsString() == "\xED\xA0\x80" "A");
  CHECK(lone.At(3).AsString() == "\xED\xA0\x80\n");
  CHECK_FALSE(Check::Printable(lone.At(0).AsString()));
  CHECK_FALSE(Check::Printable(lone.At(1).AsString()));
}

// Same as the Godot 4.8 and Unity cores: a lone surrogate escape is a code point of its own in the string, never a
// replacement character, and every label check refuses it, so it is never written. Raw surrogate bytes are not JSON text.
TEST_CASE("a lone surrogate never reaches a written label, by escape or by raw bytes") {
  const Value lone = Parse("\"\\ud800\"");
  Problems report;
  CHECK_FALSE(Check::Label(report, lone, "/x", 20));
  CHECK_FALSE(report.Ok());
  CHECK(Check::CleanLabel(lone.AsString(), 20).empty());
  CHECK_FALSE(Model::FromJson("\"\xED\xA0\x80\"").ok);
  CHECK_FALSE(Model::FromJson("\"\xED\xB0\x80\"").ok);
  CHECK(Model::FromJson("\"\\ud83d\\ude00\"").ok);
}

TEST_CASE("the reader refuses text that is not json") {
  const char* bad[] = {"", "{", "[1,]", "[1 2]", "{\"a\" 1}", "{\"a\": 1,}", "{1: 2}", "{\"a\": 1", "[", "\"abc", "\"a\\x\"", "\"a\\",
                       "\"a\\u12\"", "\"a\\u12zz\"", "\"tab\there\"", "01", "-", "1.", "1e", "nul", "[1] 2", "?", "{\"a\":1,\"a\":2}",
                       "\"\xFF\"", "\"\xC3\"", "\"\xED\xA0\x80\"", "\xEF\xBB\xBF[1]", "[tru]", "-x", "1e+", ".5", "{\"a\"", "{\"a\":", "[1,"};
  for (const char* text : bad) CHECK_MESSAGE(!Model::FromJson(text).ok, "accepted: " << text);
}

TEST_CASE("the reader refuses a duplicate key at any depth") {
  CHECK_FALSE(Model::FromJson(R"({"a": 1, "a": 2})").ok);
  CHECK_FALSE(Model::FromJson(R"({"a": {"b": 1, "b": 1}})").ok);
  CHECK(Model::FromJson(R"({"a": {"b": 1}, "b": {"b": 1}})").ok);
}

TEST_CASE("the reader bounds the depth and reports the line of an error") {
  CHECK_FALSE(Model::FromJson(std::string(600, '[') + std::string(600, ']')).ok);
  CHECK_FALSE(Model::FromJson(std::string(100000, '[')).ok);
  CHECK_FALSE(Model::FromJson(std::string(Model::MaxDepth + 1, '[') + std::string(Model::MaxDepth + 1, ']')).ok);
  CHECK(Model::FromJson(std::string(Model::MaxDepth, '[') + std::string(Model::MaxDepth, ']')).ok);
  std::string objects;
  for (int i = 0; i < 100; i++) objects += "{\"a\":";
  objects += "1" + std::string(100, '}');
  CHECK(Model::FromJson(objects).ok);
  CHECK_FALSE(Model::FromJson(std::string(200, '{')).ok);
  CHECK(Model::FromJson("[\n1,\n?]").line == 3);
  CHECK(Model::FromJson("[1]").line == 0);
}

TEST_CASE("problems stop at twenty with one more_problems and cut the pointer") {
  Problems report;
  for (int i = 0; i < 40; i++) report.Add("invalid_value", "/p/" + std::to_string(i));
  CHECK(report.Items().size() == 21);
  CHECK(report.Full());
  CHECK_FALSE(report.Ok());
  CHECK(report.Items()[20].Get("problem").AsString() == "more_problems");
  CHECK(report.Items()[20].Get("pointer").AsString().empty());
  Problems cut;
  cut.Add("invalid_value", std::string(300, 'x'));
  CHECK(cut.Items()[0].Get("pointer").AsString().size() == 128);
  CHECK(cut.Items()[0].Get("code").AsString() == "exporter.model_invalid");
  CHECK(Problems().Ok());
  CHECK(Problems::At(Problems::At("", "a/b"), "c~d") == "/a~1b/c~0d");
  CHECK(Problems::At("/x", std::size_t{12}) == "/x/12");
}

TEST_CASE("the grammar matcher reads the whole text and never a trailing line feed") {
  CHECK(Check::Matches("^[a-z][a-z0-9_]{0,31}$", "menu_1"));
  CHECK_FALSE(Check::Matches("^[a-z][a-z0-9_]{0,31}$", "menu_1\n"));
  CHECK_FALSE(Check::Matches("^[a-z][a-z0-9_]{0,31}$", "Menu"));
  CHECK_FALSE(Check::Matches("^[a-z][a-z0-9_]{0,31}$", ""));
  CHECK(Check::Matches("^[a-z][a-z0-9_]{0,31}$", std::string("a") + std::string(31, 'b')));
  CHECK(Check::Matches("^[^\\\\:]{1,4}$", "ab/c"));
  CHECK_FALSE(Check::Matches("^[^\\\\:]{1,4}$", "a:b"));
  CHECK_FALSE(Check::Matches("^[^\\\\:]{1,4}$", "a\\b"));
  CHECK(Check::Matches("^[^a-c]+$", "xyz"));
  CHECK_FALSE(Check::Matches("^[^a-c]+$", "xbz"));
  // A negated class counts whole code points, as the other engines' regular expressions do.
  std::string cjk;
  for (int i = 0; i < 100; i++) cjk += "\xE6\x97\xA5";
  CHECK(Check::Matches("^res://[^\\\\:]{1,240}\\.tscn$", "res://" + cjk + ".tscn"));
  CHECK(Check::Matches("^[^a]{100}$", cjk));
  CHECK_FALSE(Check::Matches("^[^a]{99}$", cjk));
  CHECK_FALSE(Check::Matches("^[^a]{101}$", cjk));
  CHECK_FALSE(Check::Matches("^[^a]+$", "\xE6\x97"));  // a cut code point is no character
  CHECK_FALSE(Check::Matches("^[^a]+$", "\xff"));
  CHECK_FALSE(Check::Matches("^[^a]+$", "\xC0\x80"));
  CHECK(Check::Matches("^[^a]$", "\xF0\x9F\x98\x80"));
  CHECK_FALSE(Check::Matches("^[^]$", "a"));    // no closing bracket: not in the subset
  CHECK_FALSE(Check::Matches("^[^]$", "]"));
  CHECK_FALSE(Check::Matches("^[]$", "]"));
  CHECK(Check::Matches("^[]a]+$", "a]a"));      // a `]` first is a literal
  CHECK_FALSE(Check::Matches("^[]a]+$", "b"));
  CHECK(Check::Matches("^[^]a]$", "b"));
  CHECK_FALSE(Check::Matches("^[^]a]$", "]"));
  CHECK(Check::Matches("^[a^]+$", "^a^"));      // a `^` that is not leading is a literal
  CHECK_FALSE(Check::Matches("^[a^]+$", "b"));
  CHECK_FALSE(Check::Matches("^[^\xC3\xA9]$", "x"));  // a non-ASCII member of a negated class is not in the subset
  CHECK_FALSE(Check::Matches("^[a-z][a-z0-9_]{0,31}$", std::string("a") + std::string(32, 'b')));
  CHECK(Check::Matches("^[A-Za-z0-9][A-Za-z0-9_./:-]{0,63}$", "ui/main:menu-1.x"));
  CHECK_FALSE(Check::Matches("^[A-Za-z0-9][A-Za-z0-9_./:-]{0,63}$", "-a"));
  CHECK_FALSE(Check::Matches("^[A-Za-z0-9][A-Za-z0-9_./:-]{0,63}$", "a b"));
  CHECK_FALSE(Check::Matches("^[A-Za-z0-9][A-Za-z0-9_./:-]{0,63}$", "a\xC3\xA9"));
  CHECK(Check::Matches("^#[0-9A-Fa-f]{6}([0-9A-Fa-f]{2})?$", "#aabbcc"));
  CHECK(Check::Matches("^#[0-9A-Fa-f]{6}([0-9A-Fa-f]{2})?$", "#AABBCCdd"));
  CHECK_FALSE(Check::Matches("^#[0-9A-Fa-f]{6}([0-9A-Fa-f]{2})?$", "#aabbccd"));
  CHECK_FALSE(Check::Matches("^#[0-9A-Fa-f]{6}([0-9A-Fa-f]{2})?$", "#aabbcc\n"));
  CHECK(Check::Matches("^(\\.[a-z0-9-]+)+\\.json$", ".perf-capture.json"));
  CHECK(Check::Matches("^(\\.[a-z0-9-]+)+\\.json$", ".a.b.json"));
  CHECK_FALSE(Check::Matches("^(\\.[a-z0-9-]+)+\\.json$", ".json"));
  CHECK_FALSE(Check::Matches("^(\\.[a-z0-9-]+)+\\.json$", ".exe"));
  CHECK(Check::Matches("^[0-9a-f]{64}$", std::string(64, 'a')));
  CHECK_FALSE(Check::Matches("^[0-9a-f]{64}$", std::string(63, 'a')));
  CHECK(Check::Matches("^a{2}b?$", "aa"));
  CHECK(Check::Matches("^a{2}b?$", "aab"));
  CHECK(Check::Matches("^()a$", "a"));
  CHECK(Check::Matches("^(a?)+b$", "b"));
  CHECK(Check::Matches("^[a-c-]+$", "a-c"));
}

TEST_CASE("a grammar outside the subset matches nothing") {
  CHECK_FALSE(Check::Matches("[a-z]", "a"));              // no anchors
  CHECK_FALSE(Check::Matches("^[a-z]", "a"));             // no end anchor
  CHECK_FALSE(Check::Matches("^a|b$", "a"));              // alternation
  CHECK_FALSE(Check::Matches("^a*$", "aa"));              // star
  CHECK_FALSE(Check::Matches("^a.b$", "axb"));            // a bare dot
  CHECK_FALSE(Check::Matches("^[z-a]$", "b"));            // a backwards range
  CHECK_FALSE(Check::Matches("^[a-z$", "a"));             // an open class
  CHECK_FALSE(Check::Matches("^(a$", "a"));               // an open group
  CHECK_FALSE(Check::Matches("^a)$", "a"));               // a stray parenthesis
  CHECK_FALSE(Check::Matches("^a{x}$", "a"));             // a bad count
  CHECK_FALSE(Check::Matches("^a{3,2}$", "aaa"));         // a backwards count
  CHECK_FALSE(Check::Matches("^a{2$", "aa"));             // an open count
  CHECK_FALSE(Check::Matches("^a{1234567}$", "a"));       // a count too long
  CHECK_FALSE(Check::Matches("^((((((a))))))$", "a"));    // groups too deep
  CHECK_FALSE(Check::Matches("^a\\$", "a"));              // a trailing backslash
  CHECK_FALSE(Check::Matches("", ""));
}

TEST_CASE("labels are cleaned and cut to their length and validated without cleaning") {
  CHECK(Check::CleanLabel(std::string("a\0b\xC2\x85\xED\xA0\x80", 8)) == "ab");
  CHECK(Check::CleanLabel("\x01\x7f").empty());
  CHECK(Text::Length(Check::CleanLabel(std::string(200, 'x'))) == 120);
  CHECK(Check::CleanLabel("a\xF0\x9F\x98\x80" "b", 2) == "a\xF0\x9F\x98\x80");
  Problems report;
  CHECK(Check::Label(report, Str("ok"), "/x", 120));
  CHECK_FALSE(Check::Label(report, Str(""), "/x", 120));
  CHECK_FALSE(Check::Label(report, Str("bad\x01"), "/x", 120));
  CHECK_FALSE(Check::Label(report, Value::String(std::string(121, 'x')), "/x", 120));
  CHECK_FALSE(Check::Label(report, Int(5), "/x", 120));
  CHECK(report.Items()[0].Get("problem").AsString() == "invalid_value");
  CHECK(report.Items()[1].Get("problem").AsString() == "invalid_value");
  CHECK(report.Items()[2].Get("problem").AsString() == "invalid_value");
  CHECK(report.Items()[3].Get("problem").AsString() == "wrong_type");
  CHECK(Check::PrintableCode(0x20));
  CHECK_FALSE(Check::PrintableCode(0x1F));
  CHECK_FALSE(Check::PrintableCode(0x7F));
  CHECK_FALSE(Check::PrintableCode(0x9F));
  CHECK(Check::PrintableCode(0xA0));
  CHECK_FALSE(Check::PrintableCode(0xDFFF));
  CHECK_FALSE(Check::PrintableCode(-1));
}

TEST_CASE("the checks are strict about integers, booleans, objects and arrays") {
  Problems report;
  CHECK(Check::Integer(report, Int(5), "/n", 0, 10));
  CHECK_FALSE(Check::Integer(report, Value::Real(5.0), "/n", 0, 10));
  CHECK_FALSE(Check::Integer(report, Str("5"), "/n", 0, 10));
  CHECK_FALSE(Check::Integer(report, Int(11), "/n", 0, 10));
  CHECK_FALSE(Check::Boolean(report, Str("true"), "/b"));
  CHECK(Check::Boolean(report, Value::Bool(true), "/b"));
  CHECK_FALSE(Check::Token(report, Int(5), "/t", "^a$"));
  CHECK_FALSE(Check::Token(report, Str("b"), "/t", "^a$"));
  CHECK(Check::Token(report, Str("a"), "/t", "^a$"));
  CHECK_FALSE(Check::Choice(report, Int(5), "/c", {"a"}));
  CHECK_FALSE(Check::Choice(report, Str("b"), "/c", {"a"}));
  CHECK(Check::Choice(report, Str("a"), "/c", {"a"}));
  CHECK_FALSE(Check::Array(report, Str("x"), "/a", 0, 1));
  CHECK_FALSE(Check::Array(report, List({Int(1), Int(2)}), "/a", 0, 1));
  CHECK_FALSE(Check::Array(report, Value::Array(), "/a", 1, 1));
  CHECK(Check::Array(report, List({Int(1)}), "/a", 1, 1));
  CHECK_FALSE(Check::Row(report, Str("x"), "/r", 2));
  CHECK_FALSE(Check::Row(report, List({Int(1)}), "/r", 2));
  CHECK_FALSE(Check::Row(report, List({Int(1), Str("x")}), "/r", 2));
  CHECK(Check::Row(report, List({Int(1), Int(2)}), "/r", 2));
  CHECK_FALSE(Check::Object(report, Str("x"), "/o", {"a"}, {}));
  CHECK(Check::N(Str("x")) == 0);
  CHECK(Check::N(Int(3)) == 3);
  Value shared = Value::Object();
  shared.Set("format", Int(3));
  shared.Set("formatVersion", Str("1"));
  shared.Set("x-exporter", Str(""));
  Problems header;
  Check::Header(header, shared, "f");
  Value other = Value::Object();
  other.Set("format", Str("g"));
  other.Set("formatVersion", Int(2));
  Check::Header(header, other, "f");
  REQUIRE(header.Items().size() == 5);
  const char* pointers[] = {"/format", "/formatVersion", "/x-exporter", "/format", "/formatVersion"};
  for (std::size_t i = 0; i < 5; i++) CHECK(header.Items()[i].Get("pointer").AsString() == pointers[i]);
  CHECK(header.Items()[4].Get("problem").AsString() == "unsupported_version");
}

TEST_CASE("objects report unknown and missing members, labels report each wrong member") {
  Problems report;
  Value obj = Value::Object();
  obj.Set("a", Int(1));
  obj.Set("z", Int(1));
  CHECK_FALSE(Check::Object(report, obj, "/o", {"a", "b"}, {"b"}));
  CHECK(report.Items()[0].Get("problem").AsString() == "unknown_member");
  CHECK(report.Items()[0].Get("pointer").AsString() == "/o/z");
  CHECK(report.Items()[1].Get("problem").AsString() == "missing_member");
  CHECK(report.Items()[1].Get("pointer").AsString() == "/o/b");
  CHECK(Check::Present(obj, {"a", "z"}));
  CHECK_FALSE(Check::Present(obj, {"a", "b"}));
  Problems labels;
  Value value = Value::Object();
  value.Set("name", Str("ok"));
  value.Set("engine", Str(""));
  Check::Labels(labels, value, "/log", {"name", "engine", "build"});
  REQUIRE(labels.Items().size() == 1);
  CHECK(labels.Items()[0].Get("pointer").AsString() == "/log/engine");
  Check::Labels(labels, Int(1), "/log", {"name"});
  CHECK(labels.Items().size() == 2);
  std::unordered_set<std::string> seen;
  Problems unique;
  Check::Unique(unique, seen, "a", "/x");
  Check::Unique(unique, seen, "a", "/y");
  Check::Unique(unique, seen, "a", "/z", "duplicate_path");
  REQUIRE(unique.Items().size() == 2);
  CHECK(unique.Items()[0].Get("problem").AsString() == "duplicate_name");
  CHECK(unique.Items()[1].Get("problem").AsString() == "duplicate_path");
}

TEST_CASE("every message code has an english text and the parameters fill it") {
  for (const std::string& code : Messages::Codes()) {
    CHECK(code.rfind("exporter.", 0) == 0);
    Value problem = Value::Object();
    problem.Set("code", Value::String(code));
    CHECK(Messages::Text(problem).find("Unknown problem") == std::string::npos);
  }
  Value exists = Value::Object();
  exists.Set("code", Str("exporter.file_exists"));
  exists.Set("name", Str("a.json"));
  CHECK(Messages::Text(exists) == "exporter.file_exists: \"a.json\" already exists; it is never overwritten.");
  Value large = Value::Object();
  large.Set("code", Str("exporter.file_too_large"));
  large.Set("size", Int(9));
  large.Set("limit", Int(8));
  CHECK(Messages::Text(large) == "exporter.file_too_large: The file would be 9 bytes, over the limit of 8 bytes.");
  Value bare = Value::Object();
  bare.Set("code", Str("exporter.file_exists"));
  CHECK(Messages::Text(bare).find("{name}") != std::string::npos);
  Value nope = Value::Object();
  nope.Set("code", Str("nope"));
  CHECK(Messages::Text(nope) == "nope: Unknown problem.");
}

TEST_CASE("the version and the signature follow the root version file") {
  std::string root = Env::Read(Env::Repo() + "/VERSION");
  while (!root.empty() && (root.back() == '\n' || root.back() == '\r' || root.back() == ' ')) root.pop_back();
  CHECK(root == Version::Value);
  CHECK(Exporter::Signature() == "shipcheck-unreal " + root);
}

TEST_CASE("encode refuses an unknown format and a document over eight mib") {
  const Encoded unknown = Exporter::Encode("nope", Value::Object());
  CHECK_FALSE(unknown.ok);
  CHECK(unknown.problems[0].Get("code").AsString() == "exporter.format_unknown");
  CHECK_FALSE(FormatTable::Known("nope"));
  CHECK(FormatTable::Suffix("manifest").empty());
  CHECK(FormatTable::Suffix("nope").empty());
  for (const std::string_view id : FormatTable::Ids) {
    if (id != "manifest") CHECK(FormatTable::Suffix(id).rfind(".", 0) == 0);
  }
  Value files = Value::Array();
  for (int i = 0; i < 9000; i++) {
    Value file = Value::Object();
    std::string number = std::to_string(i);
    number.insert(0, 5 - number.size(), '0');
    file.Set("path", Value::String(number + std::string(1000, 'p')));
    files.Push(file);
  }
  Value manifest = Value::Object();
  manifest.Set("files", files);
  const Encoded big = Exporter::Encode("manifest", manifest);
  CHECK_FALSE(big.ok);
  CHECK(big.problems[0].Get("problem").AsString() == "too_large");
  const Encoded invalid = Exporter::Encode("manifest", Value::Object());
  CHECK_FALSE(invalid.ok);
  CHECK(invalid.problems[0].Get("problem").AsString() == "missing_member");
}

TEST_CASE("write saves the manifest once and a series with the next counter") {
  const std::string folder = Env::Scratch("write");
  const Value manifest = Parse(R"({"files": [{"path": "a.bin", "size": 1}]})");
  const Result first = Exporter::Write("manifest", manifest, folder);
  CHECK(first.ok);
  CHECK(first.path == folder + "/shipcheck.manifest.json");
  CHECK(Exporter::Write("manifest", manifest, folder).problems[0].Get("code").AsString() == "exporter.file_exists");
  const Value stability = Parse(R"({"resources": [{"id": "mem", "kind": "memory", "unit": "bytes", "samples": [[1, 2]]}]})");
  CHECK(Exporter::Write("session_stability", stability, folder, "run").path == folder + "/run-001.session-stability.json");
  CHECK(Exporter::Write("session_stability", stability, folder, "run").path == folder + "/run-002.session-stability.json");
  const Result refused = Exporter::Write("session_stability", Value::Object(), folder, "run");
  CHECK_FALSE(refused.ok);
  CHECK(refused.problems[0].Get("code").AsString() == "exporter.model_invalid");
  Env::Remove(folder);
}

TEST_CASE("every validator refuses a model that is not an object") {
  CHECK(Manifest::Validate(Int(1))[0].Get("problem").AsString() == "wrong_type");
  for (const std::string_view id : FormatTable::Ids) {
    const std::vector<Value> problems = FormatTable::Validate(id, Str("not an object"));
    REQUIRE(problems.size() == 1);
    CHECK(problems[0].Get("problem").AsString() == "wrong_type");
    CHECK(problems[0].Get("pointer").AsString().empty());
  }
}
