using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Text.RegularExpressions;
using ShipCheck.Exporters.Core;
using ShipCheck.Exporters.Core.Formats;
using Xunit;

namespace ShipCheck.Exporters.Tests
{
    /// <summary>
    /// The E51 acceptance tests, level 4 (docs/exporters.md 15.6): the files tools/fixture.sh wrote into
    /// SHIPCHECK_FIXTURE, with what the sessions reported (SHIPCHECK_FIXTURE_NOTES). The captures are the bytes of the
    /// broken samples of the section 8.2 documents but for the two labels only an exporter has.
    /// </summary>
    [Trait("Level", "4")]
    public class FixtureTests4
    {
        private static readonly string Out = Environment.GetEnvironmentVariable("SHIPCHECK_FIXTURE") ?? "";
        private static readonly string Notes = Environment.GetEnvironmentVariable("SHIPCHECK_FIXTURE_NOTES") ?? "";

        private static string Version() { return Env.Read(Env.Repo + "/VERSION").Trim(); }

#if SHIPCHECK_FNA
        private const string Exporter = "shipcheck-fna ", EngineLabel = ", \"engine\": \"fna 26\\.12\"";
#else
        private const string Exporter = "shipcheck-monogame ", EngineLabel = ", \"engine\": \"monogame 3\\.8\\.6\\.[0-9]+\"";
#endif

        /// <summary>
        /// The sample the file must be. The data are the same for both frameworks but for the draw calls, which FNA does
        /// not count (15.4): its performance capture is the sample without that column.
        /// </summary>
        private static string Sample(string name)
        {
            var text = Env.Read(Env.Conformance + "/" + name + ".expected.json");
#if SHIPCHECK_FNA
            if (name.StartsWith("performance-budget/", StringComparison.Ordinal))
            {
                var metrics = "\"metrics\": [\"drawCalls\", \"memoryBytes\"]";
                Assert.Contains(metrics, text);
                text = text.Replace(metrics, "\"metrics\": [\"memoryBytes\"]");
                var row = new Regex(@"^(\s*\[[0-9]+, ?[0-9]+), ?[0-9]+(, ?[0-9]+\],?)$", RegexOptions.Multiline);
                Assert.True(row.Matches(text).Count > 3000, "the rows of the sample were not found");
                text = row.Replace(text, "$1$2");
            }
#endif
            return text;
        }

        private static object Json(string path)
        {
            var parsed = Model.FromJson(Env.Read(path));
            Assert.True(parsed.Ok, path);
            return parsed.Value;
        }

        /// <summary>The file without its signature line and engine label, both checked exactly.</summary>
        private static string AsSample(string path, bool engine)
        {
            var text = Env.Read(path);
            var signature = "\"x-exporter\": \"" + Exporter + Version() + "\",\n";
            Assert.Single(Regex.Matches(text, Regex.Escape(signature)));
            text = text.Replace(signature, "");
            var label = new Regex(EngineLabel);
            Assert.Equal(engine ? 1 : 0, label.Matches(text).Count);
            return label.Replace(text, "");
        }

        [Theory]
        [InlineData("performance_budget/session-001.perf-capture.json", "performance-budget/broken", true)]
        [InlineData("session_stability/session-001.session-stability.json", "session-stability/broken", true)]
        [InlineData("input_sequence/session-a-001.input-sequence.json", "input-sequence/a", false)]
        [InlineData("input_sequence/session-b-001.input-sequence.json", "input-sequence/b", false)]
        [InlineData("audio_cues/session-001.audio-cues.json", "audio-cues/broken", true)]
        public void A_capture_is_the_bytes_of_its_sample(string file, string sample, bool engine)
        {
            Assert.Equal(Sample(sample), AsSample(Out + "/" + file, engine));
        }

        /// <summary>
        /// The marks of the fixture carry what Godot 4.8 laid out for its fixture: the two files are Godot's but for the
        /// signature and the engine label.
        /// </summary>
        [Theory]
        [InlineData("ui_contrast/fixture-default-001.ui-contrast.json", "ui-contrast.json")]
        [InlineData("layout_stress/fixture-001.layout-stress.json", "layout-stress.json")]
        public void E53_a_ui_file_is_the_godot_fixtures(string file, string godot)
        {
            var wanted = Env.Read(Env.Repo + "/exporters/unreal/fixture/godot48/" + godot);
            var signature = new Regex("\"x-exporter\": \"shipcheck-godot [0-9.]+\",\n");
            var label = new Regex(", \"engine\": \"godot 4\\.8 stable\"");
            Assert.Single(signature.Matches(wanted));
            Assert.Single(label.Matches(wanted));
            Assert.Equal(label.Replace(signature.Replace(wanted, ""), ""), AsSample(Out + "/" + file, true));
        }

        [Fact]
        public void The_manifest_is_the_starfall_sample_as_content()
        {
            var manifest = (Obj)Json(Out + "/build_integrity/" + Manifest.Name);
            Assert.Equal("shipcheck-xna " + Version(), (string)manifest[Check.ExporterMember]);
            manifest.Remove(Check.ExporterMember);
            var sample = (Obj)Json(Env.Conformance + "/manifest/starfall.expected.json");
            sample.Remove(Check.ExporterMember);
            sample["files"] = ((List<object>)sample["files"]).OrderBy(f => (string)((Obj)f)["path"], StringComparer.Ordinal).ToList();
            Assert.True(Deep.Equal(sample, manifest), Env.Read(Out + "/build_integrity/" + Manifest.Name));
        }

        [Fact]
        public void The_expectations_are_the_godot_fixtures_marked_as_confirmed()
        {
            var ours = (Obj)Json(Out + "/expectations.json");
            var godot = (Obj)((Obj)Json(Env.Repo + "/exporters/godot/fixture-project/expectations.json"))["modules"];
            var modules = (Obj)ours["modules"];
            var fed = new[] { "audio_cues", "build_integrity", "input_sequence", "layout_stress", "performance_budget", "session_stability", "ui_contrast" };
            Assert.Equal(fed, modules.Keys.OrderBy(k => k, StringComparer.Ordinal).ToArray());
            Assert.False(ours.Has("notFed"));
            foreach (var name in fed)
            {
                var entry = (Obj)modules[name];
                // Every file of the fixture has been run through the real backend (X29, X30).
                var ui = name == "ui_contrast" || name == "layout_stress";
                Assert.Equal("confirmed", (string)entry["basis"]);
                entry["basis"] = name == "layout_stress" ? "derived" : "document";
                var wanted = (Obj)godot[name];
                // A note is for the reader: Godot's name its own tests and task, ours must not.
                if (ui)
                {
                    Assert.DoesNotMatch("E7|X20", (string)entry["note"]);
                    entry["note"] = wanted["note"];
                }
#if SHIPCHECK_FNA
                // Without the metric the draw-call ceiling has nothing to judge (performance-budget.md 3.2).
                if (name == "performance_budget")
                {
                    var findings = (List<object>)wanted["findings"];
                    Assert.Equal(1, findings.RemoveAll(x => (string)((Obj)x)["code"] == "performance_budget.draw_calls_over"));
                }
#endif
                Assert.True(Deep.Equal(wanted, entry), name + " is not the Godot fixture's");
                foreach (string file in (List<object>)entry["files"]) Assert.True(File.Exists(Out + "/" + (string)entry["folder"] + "/" + file), file);
            }
        }

        [Fact]
        public void Every_session_stopped_with_one_file_and_only_the_missing_readings_were_counted()
        {
            var lines = Env.Read(Notes).Split('\n').Where(line => line.StartsWith("fixture: ", StringComparison.Ordinal)).ToList();
            Assert.Equal(5, lines.Count);
            Assert.All(lines, line => Assert.Contains("state=" + Core.Capture.Session.Stopped + " files=1 ignored=0 ", line));
            // Stability: the sample's series do not all have a reading at every time (a gap and a short series).
            var model = (Obj)Json(Env.Conformance + "/session-stability/broken.model.json");
            var samples = ((List<object>)model["resources"]).Select(r => (List<object>)((Obj)r)["samples"]).ToList();
            var times = samples.SelectMany(s => s).Select(row => (long)((List<object>)row)[0]).Distinct().Count();
            var missing = times * samples.Count - samples.Sum(s => s.Count);
            Assert.True(missing > 0);
            var stability = lines.Single(line => line.StartsWith("fixture: stability ", StringComparison.Ordinal));
            Assert.EndsWith(" notes=[exporter.sample_dropped:no_value*" + missing + " x1]", stability);
            Assert.All(lines.Where(line => line != stability), line => Assert.EndsWith("notes=[]", line));
        }

        [Fact]
        public void No_file_holds_a_machine_path_a_carriage_return_or_a_date()
        {
            var files = Directory.GetFiles(Out, "*.json", SearchOption.AllDirectories).Where(p => !p.EndsWith("expectations.json", StringComparison.Ordinal)).ToList();
            Assert.Equal(8, files.Count);
            foreach (var path in files)
            {
                var text = Env.Read(path);
                Assert.DoesNotMatch("/tmp|/repo|/home|\r|20[0-9][0-9]-[0-9][0-9]-[0-9][0-9]", text);
            }
        }
    }
}
