using System;
using System.Collections.Generic;
using System.IO;
using System.Text;
using System.Text.RegularExpressions;
using ShipCheck.Exporters.Core;
using ShipCheck.Exporters.Core.Capture;
using ShipCheck.Exporters.Core.Formats;
using Xunit;

[assembly: CollectionBehavior(DisableTestParallelization = true)]

namespace ShipCheck.Exporters.Tests
{
    /// <summary>The model, the checks, the canonical text pieces, the messages and the entry point of the Core.</summary>
    public class CoreTests
    {
        private static List<object> L(params object[] items) { return new List<object>(items); }

        [Fact]
        public void Obj_keeps_the_order_of_its_members_after_a_removal()
        {
            var obj = new Obj().Set("a", 1L).Set("b", 2L).Set("c", 3L);
            Assert.True(obj.Remove("a"));
            Assert.False(obj.Remove("a"));
            obj["a"] = 4L;
            Assert.Equal(new[] { "b", "c", "a" }, new List<string>(obj.Keys).ToArray());
            Assert.Null(obj.Get("zzz"));
            var keys = new List<string>();
            foreach (var pair in obj) keys.Add(pair.Key);
            Assert.Equal(new[] { "b", "c", "a" }, keys.ToArray());
            var copy = obj.Copy();
            copy["b"] = 9L;
            Assert.Equal(2L, obj["b"]);
        }

        [Fact]
        public void Text_writes_integers_by_text_and_millionths_as_the_shortest_decimal()
        {
            Assert.Equal("0", Text.Millionths(0));
            Assert.Equal("1", Text.Millionths(1000000));
            Assert.Equal("-1", Text.Millionths(-1000000));
            Assert.Equal("0.005", Text.Millionths(5000));
            Assert.Equal("-0.123456", Text.Millionths(-123456));
            Assert.Equal("0.000001", Text.Millionths(1));
            Assert.Equal("12.5", Text.Millionths(12500000));
            Assert.Equal("-1234567", Text.Str(-1234567L));
            Assert.Equal("7", Text.Str(7));
            Assert.Equal("true", Text.Str(true));
            Assert.Equal("", Text.Str(null));
            Assert.Equal("1.5", Text.Str(1.5));
        }

        [Fact]
        public void Text_counts_and_cuts_by_code_points()
        {
            var emoji = "a\U0001F600b";
            Assert.Equal(3, Text.Length(emoji));
            Assert.Equal("a\U0001F600", Text.Left(emoji, 2));
            Assert.Equal("", Text.Left(emoji, 0));
            Assert.Equal(emoji, Text.Left(emoji, 9));
            Assert.Equal(new List<int> { 'a', 0x1F600, 'b' }, Text.CodePoints(emoji));
            Assert.Equal(new List<int> { 0xD800 }, Text.CodePoints("\uD800"));
        }

        [Fact]
        public void Text_pieces_build_the_layouts_of_the_formats()
        {
            var source = new Obj().Set("a", 1L).Set("b", "x\"y\\z").Set("c", true);
            Assert.Equal("{\"a\": 1, \"b\": \"x\\\"y\\\\z\", \"c\": true}", Text.Compact(source, new[] { "a", "b", "c", "missing" }));
            Assert.Equal("{ \"a\": 1, \"c\": true }", Text.Spaced(source, new[] { "a", "c" }));
            Assert.Equal("{\"a\": [1]}", Text.Compact(source, new[] { "a" }, new Dictionary<string, string> { { "a", "[1]" } }));
            Assert.Equal("[\"a\", \"b\"]", Text.Strings(L("a", "b")));
            Assert.Equal("[]", Text.Strings(L()));
            Assert.Equal("[1,2,3]", Text.Row(L(1L, 2L, 3L)));
            Assert.Equal("[[1, 2], [3, 4]]", Text.SpacedRows(L(L(1L, 2L), L(3L, 4L))));
            Assert.Equal("a,\nb\n", Text.Block(new[] { "a", "b" }));
            Assert.Equal("", Text.Block(new string[0]));
            Assert.Equal(new byte[] { 0xC3, 0xA9 }, Text.Bytes("é"));
            Assert.Equal("false", Text.Boolean(false));
        }

        [Fact]
        public void Model_reads_json_with_integers_for_whole_numbers()
        {
            var parsed = Model.FromJson("{\"a\": [1, 2.0, 1e2, -0, 3.5, 9007199254740993, true, null, \"x\"], \"b\": {}}");
            Assert.True(parsed.Ok);
            var a = (List<object>)((Obj)parsed.Value)["a"];
            Assert.Equal(1L, a[0]);
            Assert.Equal(2L, a[1]);
            Assert.Equal(100L, a[2]);
            Assert.Equal(0L, a[3]);
            Assert.Equal(3.5, a[4]);
            Assert.IsType<double>(a[5]);
            Assert.Equal(true, a[6]);
            Assert.Null(a[7]);
            Assert.Equal("x", a[8]);
            Assert.Equal(0, ((Obj)((Obj)parsed.Value)["b"]).Count);
        }

        [Fact]
        public void Model_reads_strings_with_escapes_and_surrogate_pairs()
        {
            var parsed = Model.FromJson("[\"a\\u00e9\\n\\t\\\"\\\\\\/\\b\\f\\r \\ud83d\\ude00\"]");
            Assert.True(parsed.Ok);
            Assert.Equal("aé\n\t\"\\/\b\f\r \U0001F600", ((List<object>)parsed.Value)[0]);
        }

        [Theory]
        [InlineData("")]
        [InlineData("{")]
        [InlineData("[1,]")]
        [InlineData("[1 2]")]
        [InlineData("{\"a\" 1}")]
        [InlineData("{\"a\": 1,}")]
        [InlineData("{1: 2}")]
        [InlineData("{\"a\": 1")]
        [InlineData("[")]
        [InlineData("\"abc")]
        [InlineData("\"a\\x\"")]
        [InlineData("\"a\\")]
        [InlineData("\"a\\u12\"")]
        [InlineData("\"a\\u12zz\"")]
        [InlineData("\"tab\there\"")]
        [InlineData("01")]
        [InlineData("-")]
        [InlineData("1.")]
        [InlineData("1e")]
        [InlineData("nul")]
        [InlineData("[1] 2")]
        [InlineData("?")]
        public void Model_refuses_text_that_is_not_json(string text)
        {
            Assert.False(Model.FromJson(text).Ok);
        }

        [Fact]
        public void Model_refuses_a_document_nested_too_deep_and_reports_the_line()
        {
            Assert.False(Model.FromJson(new string('[', 600) + new string(']', 600)).Ok);
            Assert.True(Model.FromJson(new string('[', 100) + new string(']', 100)).Ok);
            Assert.Equal(3, Model.FromJson("[\n1,\n?]").Line);
        }

        [Fact]
        public void Model_copies_deeply()
        {
            var original = (Obj)Model.FromJson("{\"a\": [1, {\"b\": 2}]}").Value;
            var copy = (Obj)Model.Copy(original);
            ((Obj)((List<object>)copy["a"])[1])["b"] = 5L;
            Assert.Equal(2L, ((Obj)((List<object>)original["a"])[1])["b"]);
            Assert.Equal("s", Model.Copy("s"));
        }

        [Fact]
        public void Problems_stop_at_twenty_with_one_more_problems_and_cut_the_pointer()
        {
            var report = new Problems();
            for (var i = 0; i < 40; i++) report.Add("invalid_value", "/p/" + i);
            Assert.Equal(21, report.Items.Count);
            Assert.True(report.Full);
            Assert.False(report.Ok);
            Assert.Equal("more_problems", report.Items[20]["problem"]);
            Assert.Equal("", report.Items[20]["pointer"]);
            var cut = new Problems();
            cut.Add("invalid_value", new string('x', 300));
            Assert.Equal(128, ((string)cut.Items[0]["pointer"]).Length);
            Assert.Equal("exporter.model_invalid", cut.Items[0]["code"]);
            Assert.True(new Problems().Ok);
            Assert.Equal("/a~1b/c~0d", Problems.At(Problems.At("", "a/b"), "c~d"));
        }

        [Fact]
        public void Check_matches_the_whole_text_and_never_a_trailing_line_feed()
        {
            Assert.True(Check.Matches("^[a-z][a-z0-9_]{0,31}$", "menu_1"));
            Assert.False(Check.Matches("^[a-z][a-z0-9_]{0,31}$", "menu_1\n"));
            Assert.False(Check.Matches("^[a-z][a-z0-9_]{0,31}$", "Menu"));
            Assert.Same(Check.Rx("^a$"), Check.Rx("^a$"));
        }

        [Fact]
        public void Check_labels_are_cleaned_and_cut_to_their_length_and_validated_without_cleaning()
        {
            Assert.Equal("ab", Check.CleanLabel("a\u0000b\u0085\uD800"));
            Assert.Equal("", Check.CleanLabel("\u0001\u007f"));
            Assert.Equal(120, Text.Length(Check.CleanLabel(new string('x', 200))));
            Assert.Equal("a\U0001F600", Check.CleanLabel("a\U0001F600b", 2));
            var report = new Problems();
            Assert.True(Check.Label(report, "ok", "/x", 120));
            Assert.False(Check.Label(report, "", "/x", 120));
            Assert.False(Check.Label(report, "bad\u0001", "/x", 120));
            Assert.False(Check.Label(report, new string('x', 121), "/x", 120));
            Assert.False(Check.Label(report, 5L, "/x", 120));
            Assert.Equal(new[] { "invalid_value", "invalid_value", "invalid_value", "wrong_type" }, new[]
            {
                (string)report.Items[0]["problem"], (string)report.Items[1]["problem"], (string)report.Items[2]["problem"], (string)report.Items[3]["problem"],
            });
        }

        [Fact]
        public void Check_types_are_strict_about_integers_and_booleans()
        {
            var report = new Problems();
            Assert.True(Check.Integer(report, 5L, "/n", 0, 10));
            Assert.True(Check.Integer(report, 5, "/n", 0, 10));
            Assert.False(Check.Integer(report, 5.0, "/n", 0, 10));
            Assert.False(Check.Integer(report, "5", "/n", 0, 10));
            Assert.False(Check.Integer(report, 11L, "/n", 0, 10));
            Assert.False(Check.Boolean(report, "true", "/b"));
            Assert.True(Check.Boolean(report, true, "/b"));
            Assert.False(Check.Token(report, 5L, "/t", "^a$"));
            Assert.False(Check.Choice(report, 5L, "/c", new[] { "a" }));
            Assert.False(Check.Choice(report, "b", "/c", new[] { "a" }));
            Assert.True(Check.Choice(report, "a", "/c", new[] { "a" }));
            Assert.False(Check.Array(report, "x", "/a", 0, 1));
            Assert.False(Check.Array(report, L(1L, 2L), "/a", 0, 1));
            Assert.False(Check.Row(report, "x", "/r", 2));
            Assert.False(Check.Row(report, L(1L), "/r", 2));
            Assert.False(Check.Row(report, L(1L, "x"), "/r", 2));
            Assert.False(Check.Object(report, "x", "/o", new[] { "a" }, new string[0]));
            Assert.Equal(0L, Check.N("x"));
            Assert.Equal(3L, Check.N(3));
            var shared = new Problems();
            Check.Header(shared, new Obj().Set("format", 3L).Set("formatVersion", "1").Set("x-exporter", ""), "f");
            Check.Header(shared, new Obj().Set("format", "g").Set("formatVersion", 2L), "f");
            Assert.Equal(new[] { "/format", "/formatVersion", "/x-exporter", "/format", "/formatVersion" }, new[]
            {
                (string)shared.Items[0]["pointer"], (string)shared.Items[1]["pointer"], (string)shared.Items[2]["pointer"], (string)shared.Items[3]["pointer"], (string)shared.Items[4]["pointer"],
            });
            Assert.Equal("unsupported_version", shared.Items[4]["problem"]);
        }

        [Fact]
        public void Every_message_code_has_an_english_text_and_the_parameters_fill_it()
        {
            foreach (var code in Messages.Codes())
            {
                Assert.StartsWith("exporter.", code);
                Assert.DoesNotContain("Unknown problem", Messages.Text(new Obj().Set("code", code)));
            }
            var text = Messages.Text(new Obj().Set("code", "exporter.file_exists").Set("name", "a.json"));
            Assert.Equal("exporter.file_exists: \"a.json\" already exists; it is never overwritten.", text);
            Assert.Equal("exporter.file_too_large: The file would be 9 bytes, over the limit of 8 bytes.", Messages.Text(new Obj().Set("code", "exporter.file_too_large").Set("size", 9L).Set("limit", 8L)));
            Assert.Contains("{name}", Messages.Text(new Obj().Set("code", "exporter.file_exists")));
            Assert.Equal("nope: Unknown problem.", Messages.Text(new Obj().Set("code", "nope")));
        }

        /// <summary>The two engines must say the same thing for every code (DECISIONS.md #53): the C# table is the GDScript one.</summary>
        [Fact]
        public void The_message_table_is_the_one_of_the_godot_core()
        {
            var godot = new Dictionary<string, string>();
            foreach (var line in File.ReadAllLines(Env.Repo + "/exporters/godot/addons/shipcheck/core/messages.gd", new UTF8Encoding(false)))
            {
                var match = Regex.Match(line, "^\t\"(exporter\\.[a-z_.]+)\": \"(.*)\",$");
                if (match.Success) godot[match.Groups[1].Value] = match.Groups[2].Value.Replace("\\\"", "\"");
            }
            Assert.True(godot.Count > 40, "codes found in messages.gd: " + godot.Count);
            var ours = new List<string>(Messages.Codes());
            Assert.Equal(godot.Count, ours.Count);
            foreach (var code in ours)
            {
                Assert.True(godot.ContainsKey(code), code + " is in the Godot table");
                var rendered = Messages.Text(new Obj().Set("code", code));
                Assert.Equal(code + ": " + godot[code], rendered);
            }
        }

        [Fact]
        public void The_version_and_the_signature_follow_the_root_version_file()
        {
            var root = Env.Read(Env.Repo + "/VERSION").Trim();
            Assert.Equal(root, Core.Version.Value);
            Assert.Equal("shipcheck-unity " + root, Exporter.Signature());
        }

        [Fact]
        public void Encode_refuses_an_unknown_format_and_a_document_over_eight_mib()
        {
            var unknown = Exporter.Encode("nope", new Obj());
            Assert.False(unknown.Ok);
            Assert.Equal("exporter.format_unknown", unknown.Problems[0]["code"]);
            Assert.False(FormatTable.Known("nope"));
            Assert.Equal("", FormatTable.Suffix("manifest"));
            Assert.Equal("", FormatTable.Suffix("nope"));
            foreach (var id in FormatTable.Ids) if (id != "manifest") Assert.StartsWith(".", FormatTable.Suffix(id));

            var files = new List<object>();
            for (var i = 0; i < 9000; i++) files.Add(new Obj().Set("path", i.ToString("D5") + new string('p', 1000)));
            var big = Exporter.Encode("manifest", new Obj().Set("files", files));
            Assert.False(big.Ok);
            Assert.Equal("too_large", big.Problems[0]["problem"]);

            var invalid = Exporter.Encode("manifest", new Obj());
            Assert.False(invalid.Ok);
            Assert.Equal("missing_member", invalid.Problems[0]["problem"]);
        }

        [Fact]
        public void Write_saves_the_manifest_once_and_a_series_with_the_next_counter()
        {
            var folder = Env.Scratch("write");
            var manifest = new Obj().Set("files", L(new Obj().Set("path", "a.bin").Set("size", 1L)));
            var first = Exporter.Write("manifest", manifest, folder);
            Assert.True(first.Ok);
            Assert.Equal(folder + "/shipcheck.manifest.json", first.Path);
            Assert.Equal("exporter.file_exists", Exporter.Write("manifest", manifest, folder).Problems[0]["code"]);

            var stability = new Obj().Set("resources", L(new Obj().Set("id", "mem").Set("kind", "memory").Set("unit", "bytes").Set("samples", L(L(1L, 2L)))));
            Assert.Equal(folder + "/run-001.session-stability.json", Exporter.Write("session_stability", stability, folder, "run").Path);
            Assert.Equal(folder + "/run-002.session-stability.json", Exporter.Write("session_stability", stability, folder, "run").Path);
            var refused = Exporter.Write("session_stability", new Obj(), folder, "run");
            Assert.False(refused.Ok);
            Assert.Equal("exporter.model_invalid", refused.Problems[0]["code"]);
            Directory.Delete(folder, true);
        }

        [Fact]
        public void Conversion_rounds_once_and_never_invents_a_value()
        {
            Assert.Equal(16667L, Conversion.Usec(0.0166666));
            Assert.Equal(0L, Conversion.Usec(-1.0));
            Assert.Equal(0L, Conversion.Usec(double.NaN));
            Assert.Equal(0L, Conversion.Usec(double.PositiveInfinity));
            Assert.Equal(0L, Conversion.Usec(1.0e10));
            Assert.Equal(1500000L, Conversion.Usec(1.5));
            Assert.Equal(500000L, Conversion.Millionths(0.5));
            Assert.Equal(-500000L, Conversion.Millionths(-0.5));
            Assert.Equal(1L, Conversion.Millionths(0.0000005));
            Assert.Equal(-1L, Conversion.Millionths(-0.0000005));
            Assert.Equal(Conversion.Unrepresentable, Conversion.Millionths(double.NaN));
            Assert.Equal(Conversion.Unrepresentable, Conversion.Millionths(double.NegativeInfinity));
            Assert.Equal(Conversion.Unrepresentable, Conversion.Millionths(1.0e12));
            Assert.Equal(1000000L, Conversion.Button(true));
            Assert.Equal(0L, Conversion.Button(false));
        }
    }
}
