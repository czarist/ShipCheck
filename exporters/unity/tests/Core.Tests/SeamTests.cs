using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using ShipCheck.Exporters.Core;
using ShipCheck.Exporters.Core.Capture;
using ShipCheck.Exporters.Core.Ui;
using ShipCheck.Exporters.Runtime;
using Xunit;

namespace ShipCheck.Exporters.Tests
{
    /// <summary>
    /// The engine-free files of the Unity seam (Runtime/Pure and Shared/IRecorderBackend.cs, E9): the wiring of the captures to
    /// a host, driven here by a fake host with a synthetic clock. They are outside the coverage gate (DECISIONS.md #52). What the
    /// real host reads from Unity, the Editor part and the UI snapshot are NOT tested here (the seam is only compiled against
    /// stubs, see docs/manual-tests.md).
    /// </summary>
    [Collection(FullDisk.Collection)]
    public class SeamTests
    {
        private sealed class FakeHost : IHost
        {
            public long Time;
            public bool Debug = true;
            public string Folder = Env.Scratch("seam");
            public string Scene = "";
            public bool Raw = true;
            public readonly Dictionary<string, bool> Keys = new Dictionary<string, bool>();
            public readonly Dictionary<string, double> Axes = new Dictionary<string, double>();
            public long Now() { return Time; }
            public bool DebugBuild { get { return Debug; } }
            public string DataFolder { get { return Folder; } }
            public string ScenePath { get { return Scene; } }
            public string Engine { get { return "unity 6000.0.0f1"; } }
            public string Stamp() { return "20261219T120000"; }
            public bool RawInput { get { return Raw; } }
            public long Counter(string source) { return source == "memory_total" ? 1000000 + Time / 1000 : -1; }
            public bool Down(string source, int code) { bool v; return Keys.TryGetValue(source + ":" + code, out v) && v; }
            public double AppliedAxis(string name) { double v; return Axes.TryGetValue(name, out v) ? v : 0.0; }
            public bool AppliedButton(string name) { return AppliedAxis(name) > 0.5; }
        }

        private static List<string> Log() { return new List<string>(); }

        private static RecorderBackend Backend(FakeHost host, string settings, bool allow, List<string> log)
        {
            return new RecorderBackend(host, settings, allow, log.Add);
        }

        private static void Run(RecorderBackend backend, FakeHost host, int frames, long stepMicros)
        {
            for (var i = 0; i < frames; i++)
            {
                host.Time += stepMicros;
                backend.Tick(0.016667);
            }
        }

        [Fact]
        public void The_clock_converts_ticks_to_microseconds_without_overflow()
        {
            Assert.Equal(1500000L, SessionClock.Micros(3000000000L, 2000000000L));
            Assert.Equal(1L, SessionClock.Micros(1000, 1000000000L));
            var hundredHours = 100L * 3600 * 1000000000L;
            Assert.Equal(100L * 3600 * 1000000, SessionClock.Micros(hundredHours, 1000000000L));
            Assert.Equal(0L, SessionClock.Micros(-1, 1000));
            Assert.Equal(0L, SessionClock.Micros(10, 0));
        }

        [Fact]
        public void Settings_text_becomes_an_object_or_the_named_setting_is_refused()
        {
            var problems = new List<Obj>();
            Obj config;
            Assert.True(SeamConfig.Read("  ", "uiJson", out config, problems));
            Assert.Equal(0, config.Count);
            Assert.True(SeamConfig.Read("{\"strict\": true}", "uiJson", out config, problems));
            Assert.True((bool)config["strict"]);
            Assert.False(SeamConfig.Read("[1]", "uiJson", out config, problems));
            Assert.False(SeamConfig.Read("{bad", "manifestJson", out config, problems));
            Assert.Equal(new[] { "uiJson", "manifestJson" }, problems.Select(p => (string)p["key"]).ToArray());
            Assert.All(problems, p => Assert.Equal("exporter.config_invalid", (string)p["code"]));
        }

        [Fact]
        public void The_manifest_config_takes_the_project_labels_only_where_the_settings_set_none()
        {
            var problems = new List<Obj>();
            Obj settings;
            SeamConfig.Read("{\"build\": {\"version\": \"9\"}, \"ignore\": [\"x\"]}", "manifestJson", out settings, problems);
            var config = SeamConfig.Manifest(settings, "/b", "Game", "1.2", "windows-x64", problems);
            Assert.Equal("/b", config["root"]);
            var build = (Obj)config["build"];
            Assert.Equal("Game", build["name"]);
            Assert.Equal("9", build["version"]);
            Assert.Equal("windows-x64", build["platform"]);
            Assert.Equal(0, problems.Count);
            Assert.Null(SeamConfig.Manifest(new Obj().Set("surprise", true), "/b", "", "", "", problems));
            Assert.Equal("surprise", (string)problems.Last()["key"]);
            Assert.Null(SeamConfig.Manifest(new Obj().Set("build", "x"), "/b", "", "", "", problems));
            Assert.Equal("build", (string)problems.Last()["key"]);
            var none = SeamConfig.Manifest(new Obj(), "/b", "", "", "", problems);
            Assert.False(none.Has("build"));
        }

        [Fact]
        public void The_manifest_config_writes_a_manifest_through_the_core()
        {
            var folder = Env.Scratch("manifest-seam");
            File.WriteAllText(folder + "/a.bin", "abc");
            var problems = new List<Obj>();
            var config = SeamConfig.Manifest(new Obj(), folder, "Game", "1.0", "linux-x64", problems);
            var built = ShipCheck.Exporters.Core.Build.Builder.Write(config);
            Assert.True(built.Ok, string.Join(";", built.Problems.Select(p => RecorderBackend.Line(p))));
            Assert.True(File.Exists(folder + "/shipcheck.manifest.json"));
        }

        [Fact]
        public void Ui_config_refuses_themes_and_fills_the_engine_label()
        {
            var problems = new List<Obj>();
            Assert.Null(SeamConfig.Ui(new Obj().Set("themes", new List<object>()), "unity 6", problems));
            Assert.Equal("themes", (string)problems[0]["key"]);
            var config = SeamConfig.Ui(new Obj().Set("strict", true), "unity 6", problems);
            Assert.Equal("unity 6", config["engine"]);
            Assert.Equal("mine", SeamConfig.Ui(new Obj().Set("engine", "mine"), "unity 6", problems)["engine"]);
        }

        [Fact]
        public void The_class_table_decides_unity_node_chains_and_leaves_the_rest_out()
        {
            var classes = UnityTables.Classes();
            Func<string[], List<string>> chain = names => names.ToList();
            Assert.Equal("text", Classify.Lookup(classes.Contrast, chain(new[] { "TextMeshProUGUI", "TMP_Text", "MaskableGraphic", "Graphic" }), classes.Plain));
            Assert.Equal("text", Classify.Lookup(classes.Contrast, chain(new[] { "Text", "MaskableGraphic", "Graphic" }), classes.Plain));
            Assert.Equal("structure", Classify.Lookup(classes.Contrast, chain(new[] { "Button", "Selectable", "UIBehaviour" }), classes.Plain));
            Assert.Equal("structure", Classify.Lookup(classes.Contrast, chain(new[] { "RectTransform", "Transform" }), classes.Plain));
            Assert.Equal("unmarked", Classify.Lookup(classes.Contrast, chain(new[] { "MyGraphic", "MaskableGraphic", "Graphic" }), classes.Plain));
            Assert.Equal("button", Classify.Lookup(classes.Layout, chain(new[] { "Button", "Selectable" }), classes.Plain));
            Assert.Equal("button", Classify.Lookup(classes.Layout, chain(new[] { "Toggle", "Selectable" }), classes.Plain));
            Assert.Equal("unmarked", Classify.Lookup(classes.Layout, chain(new[] { "Slider", "Selectable" }), classes.Plain));
            Assert.Equal("container", Classify.Lookup(classes.Layout, chain(new[] { "ScrollRect", "UIBehaviour" }), classes.Plain));
            Assert.Equal("image", Classify.Lookup(classes.Layout, chain(new[] { "Image", "MaskableGraphic" }), classes.Plain));
            var options = UnityTables.Ui();
            Assert.True(Check.Matches(options.Scene, "Assets/UI/Menu.unity"));
            Assert.True(Check.Matches(options.Scene, "Assets/UI/Menu.prefab"));
            Assert.False(Check.Matches(options.Scene, "../Menu.unity"));
            Assert.False(Check.Matches(options.Theme, "Assets/x.unity"));
        }

        [Fact]
        public void The_tables_offer_only_what_unity_can_measure()
        {
            Assert.Equal(new[] { "memory_mono", "memory_reserved", "memory_total" }, UnityTables.Counters().Keys.OrderBy(k => k, StringComparer.Ordinal).ToArray());
            Assert.Equal(new[] { "joy_button", "key", "mouse_button" }, UnityTables.Inputs().Keys.OrderBy(k => k, StringComparer.Ordinal).ToArray());
        }

        [Fact]
        public void A_performance_session_writes_its_file_from_the_hosts_clock_and_scene()
        {
            var host = new FakeHost { Scene = "Assets/Main.unity" };
            var log = Log();
            var backend = Backend(host, "{\"scenes\": {\"Assets/Main.unity\": \"main\"}, \"name\": \"Run\"}", false, log);
            Assert.Empty(backend.Start(""));
            Assert.True(backend.Running);
            Run(backend, host, 5, 16667);
            var lines = backend.Stop();
            Assert.False(backend.Running);
            var files = Directory.GetFiles(host.Folder + "/shipcheck", "*.perf-capture.json");
            Assert.Single(files);
            Assert.StartsWith("session-20261219T120000-001", Path.GetFileName(files[0]));
            var text = File.ReadAllText(files[0]);
            Assert.Contains("\"memoryBytes\"", text);
            Assert.DoesNotContain("drawCalls", text);
            Assert.Contains("\"main\"", text);
            Assert.Contains("shipcheck-unity", text);
            Assert.DoesNotContain(host.Folder, text);
            Assert.Contains(log, l => l.Contains("wrote session-"));
            Assert.Empty(lines);
        }

        [Fact]
        public void A_refused_start_leaves_no_folder_behind()
        {
            var host = new FakeHost();
            var backend = Backend(host, "", false, Log());
            Assert.StartsWith("exporter.config_invalid:", backend.Start("{\"folder\": \"refused-stem\", \"stem\": 5}")[0]);
            Assert.StartsWith("exporter.config_invalid:", backend.Start("{\"folder\": \"refused-name\", \"session_name\": 5}")[0]);
            Assert.StartsWith("exporter.config_invalid:", backend.Start("{\"folder\": \"refused-audio\", \"audio\": 5}")[0]);
            Assert.False(Directory.Exists(host.Folder + "/refused-stem"));
            Assert.False(Directory.Exists(host.Folder + "/refused-name"));
            Assert.False(Directory.Exists(host.Folder + "/refused-audio"));
        }

        [Fact]
        public void E54_a_full_disk_at_stop_ends_every_capture_without_throwing()
        {
            var host = new FakeHost { Folder = FullDisk.Empty() };
            Directory.CreateDirectory(host.Folder);
            var backend = Backend(host, "", false, Log());
            var options = "{\"kinds\": [\"performance\", \"stability\"], \"stability\": {\"resources\": [{\"id\": \"mem\", \"source\": \"memory_total\"}], \"interval_ms\": 100}}";
            Assert.Empty(backend.Start(options));
            Run(backend, host, 200, 16667);
            var filler = FullDisk.Fill();
            var said = backend.Stop();
            Assert.False(backend.Running);
            Assert.Equal(2, said.Count(line => line.StartsWith("exporter.spool_failed:", StringComparison.Ordinal)));
            Assert.Empty(Directory.GetFiles(host.Folder, "*", SearchOption.AllDirectories));
            FullDisk.Collect();
            File.Delete(filler);
            Assert.Empty(backend.Start(options));
            Run(backend, host, 200, 16667);
            Assert.DoesNotContain(backend.Stop(), line => line.StartsWith("exporter.spool_failed:", StringComparison.Ordinal));
            Assert.Equal(2, Directory.GetFiles(host.Folder, "*.json", SearchOption.AllDirectories).Length);
        }

        [Fact]
        public void E54_a_log_line_names_the_message_code_once()
        {
            var problem = new Obj().Set("code", "exporter.spool_failed").Set("step", "read");
            Assert.Equal("exporter.spool_failed: The spool file failed at the step \"read\"; the capture stopped.", RecorderBackend.Line(problem));
        }

        [Fact]
        public void A_release_build_starts_nothing_without_the_explicit_allow()
        {
            var host = new FakeHost { Debug = false };
            var blocked = Backend(host, "", false, Log()).Start("");
            Assert.Single(blocked);
            Assert.StartsWith("exporter.capture_release_blocked:", blocked[0]);
            Assert.Empty(Backend(host, "", true, Log()).Start(""));
        }

        [Fact]
        public void A_wrong_option_a_folder_outside_the_data_folder_and_a_second_start_are_refused()
        {
            var host = new FakeHost();
            var backend = Backend(host, "", false, Log());
            Assert.StartsWith("exporter.config_invalid:", backend.Start("{\"surprise\": 1}")[0]);
            Assert.StartsWith("exporter.config_invalid:", backend.Start("{\"kinds\": [\"video\"]}")[0]);
            Assert.StartsWith("exporter.config_invalid:", backend.Start("{\"max_segments\": 0}")[0]);
            Assert.StartsWith("exporter.config_invalid:", backend.Start("{\"kinds\": [\"stability\"], \"stability\": {\"nope\": 1}}")[0]);
            Assert.StartsWith("exporter.config_invalid:", backend.Start("[1]")[0]);
            Assert.StartsWith("exporter.destination_refused:", backend.Start("{\"folder\": \"../x\"}")[0]);
            Assert.Empty(backend.Start("{\"folder\": \"sub/ok\"}"));
            Assert.StartsWith("exporter.capture_already_running:", backend.Start("")[0]);
            Assert.True(Directory.Exists(host.Folder + "/sub/ok"));
            backend.Stop();
        }

        [Fact]
        public void E55_a_folder_with_a_null_character_is_refused_not_thrown()
        {
            var host = new FakeHost();
            var backend = Backend(host, "", false, Log());
            var said = Assert.Single(backend.Start("{\"folder\": \"sub\\u0000x\"}"));
            Assert.StartsWith("exporter.destination_refused:", said);
            Assert.False(backend.Running);
            Assert.Empty(Directory.GetFileSystemEntries(host.Folder));
        }

        [Theory]
        [InlineData(2147483648L)]
        [InlineData(4294967296L)]
        public void E55_a_source_code_past_32_bits_is_refused_not_thrown(long code)
        {
            var settings = "{\"kinds\": [\"input\"], \"input\": {\"devices\": [{\"id\": \"pad\", \"kind\": \"gamepad\", \"controls\": [{\"name\": \"a\", \"type\": \"button\", \"source\": {\"joy_button\": " +
                code + "}}]}]}}";
            var backend = Backend(new FakeHost(), settings, false, Log());
            var said = Assert.Single(backend.Start(""));
            Assert.StartsWith("exporter.input_mapping_invalid:", said);
            Assert.False(backend.Running);
        }

        [Fact]
        public void All_four_captures_run_in_one_session_and_start_all_or_nothing()
        {
            var host = new FakeHost();
            var log = Log();
            var settings = "{\"kinds\": [\"performance\", \"stability\", \"input\", \"audio\"]," +
                "\"stability\": {\"resources\": [{\"id\": \"mem\", \"source\": \"memory_total\"}, {\"id\": \"mine\", \"kind\": \"objects\", \"unit\": \"count\"}], \"interval_ms\": 100}," +
                "\"input\": {\"devices\": [{\"id\": \"kb\", \"kind\": \"keyboard\", \"controls\": [{\"name\": \"jump\", \"type\": \"button\", \"source\": {\"key\": 32}, \"applied\": {\"action\": \"Jump\"}}, {\"name\": \"fire\", \"type\": \"button\", \"applied\": {\"call\": true}}]}]}," +
                "\"audio\": {\"cues\": [{\"id\": \"step\", \"role\": \"gameplay\", \"alternatives\": []}], \"visuals\": []}}";
            var backend = Backend(host, settings, false, log);
            Assert.Empty(backend.Start(""));
            Assert.Equal(4, backend.Recorder.Kinds.Count);
            host.Time = 1000;
            backend.Counter("mine", 7);
            host.Keys["key:32"] = true;
            host.Axes["Jump"] = 1.0;
            Run(backend, host, 4, 100000);
            Assert.True(backend.Cue("step", 0));
            Assert.False(backend.Cue("missing", 0));
            host.Time += 1000;
            Assert.True(backend.RecordApplied("kb", "fire", 1.0));
            Assert.False(backend.InputValue("kb", "nope", 1.0));
            Assert.False(backend.Visual("none", 0));
            backend.MarkScene("Assets/Other.unity");
            backend.Stop();
            var all = Directory.GetFiles(host.Folder + "/shipcheck");
            foreach (var suffix in new[] { ".perf-capture.json", ".session-stability.json", ".input-sequence.json", ".audio-cues.json" })
            {
                Assert.Single(all.Where(f => f.EndsWith(suffix, StringComparison.Ordinal)));
            }
            Assert.DoesNotContain(all, f => f.EndsWith(".shipcheck-spool", StringComparison.Ordinal));
            var input = File.ReadAllText(all.Single(f => f.EndsWith(".input-sequence.json", StringComparison.Ordinal)));
            Assert.Contains("\"applied\"", input);
            // A bad capture refuses the whole start and leaves nothing running.
            var second = Backend(new FakeHost(), "{\"kinds\": [\"performance\", \"audio\"]}", false, Log());
            Assert.StartsWith("exporter.config_invalid:", second.Start("")[0]);
            Assert.False(second.Running);
        }

        [Fact]
        public void An_input_source_needs_a_host_that_can_poll_it()
        {
            var host = new FakeHost { Raw = false };
            var settings = "{\"kinds\": [\"input\"], \"input\": {\"devices\": [{\"id\": \"kb\", \"kind\": \"keyboard\", \"controls\": [{\"name\": \"jump\", \"type\": \"button\", \"source\": {\"key\": 32}}]}]}}";
            var said = Backend(host, settings, false, Log()).Start("");
            Assert.StartsWith("exporter.input_mapping_invalid:", said[0]);
        }

        [Fact]
        public void Calls_do_nothing_when_no_capture_runs_and_a_stop_with_no_session_says_nothing()
        {
            var host = new FakeHost();
            var backend = Backend(host, "", false, Log());
            Assert.False(backend.Cue("a", 0));
            Assert.False(backend.Visual("a", 0));
            Assert.False(backend.InputValue("a", "b", 1.0));
            Assert.False(backend.RecordApplied("a", "b", 1.0));
            Assert.False(backend.MarkScene("x"));
            backend.Tick(0.01);
            Assert.Empty(backend.Stop());
        }

        [Fact]
        public void The_switch_starts_a_session_with_its_own_options_over_the_settings()
        {
            var host = new FakeHost();
            var args = Guard.ParseSwitch(new[] { "game.exe", "--shipcheck-capture", "--shipcheck-out=sw", "--shipcheck-session=run1", "--shipcheck-max-segments=2" });
            Assert.Empty(args.Problems);
            var backend = Backend(host, "{\"folder\": \"settings\"}", false, Log());
            Assert.Empty(backend.Start(args));
            Run(backend, host, 3, 16667);
            backend.Stop();
            Assert.Single(Directory.GetFiles(host.Folder + "/sw", "run1-001.perf-capture.json"));
            Assert.Equal(2, backend.Recorder.Perf.Session.MaxSegments);
        }

        [Fact]
        public void The_seam_sources_name_no_network_process_or_wall_clock_api_outside_the_stamp()
        {
            var package = Env.Repo + "/exporters/unity/Packages/com.shipcheck.exporter";
            var sources = new[] { "Shared", "Runtime", "Editor" }.SelectMany(d => Directory.GetFiles(package + "/" + d, "*.cs", SearchOption.AllDirectories)).ToArray();
            Assert.True(sources.Length >= 17, "sources: " + sources.Length);
            foreach (var forbidden in new[] { "System.Net", "HttpClient", "WebClient", "UnityWebRequest", "Socket", "Process.Start", "System.Diagnostics.Process", "Assembly.Load", "DllImport", "Application.OpenURL" })
            {
                foreach (var path in sources) Assert.False(File.ReadAllText(path).Contains(forbidden), path + " names " + forbidden);
            }
            // The wall clock is read in one place only, the file-name stamp of the host.
            var clocks = sources.Where(p => File.ReadAllText(p).Contains("DateTime")).Select(Path.GetFileName).ToArray();
            Assert.Equal(new[] { "UnityHost.cs" }, clocks);
        }
    }
}
