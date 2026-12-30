using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Numerics;
using System.Threading;
using System.Threading.Tasks;
using ShipCheck.Exporters.Core;
using ShipCheck.Exporters.Core.Capture;
using ShipCheck.Exporters.Core.Formats;
using ShipCheck.Exporters.Xna;
using Xunit;

namespace ShipCheck.Exporters.Tests
{
    /// <summary>
    /// The engine-free session of the MonoGame exporter over a fake host with a synthetic clock (level 1). What the
    /// framework answers is proved by level 3 (SeamTests3).
    /// </summary>
    [Collection(FullDisk.Collection)]
    public partial class SessionTests
    {
        private sealed class FakeHost : IHost
        {
            public long Time;
            public long Draws = 4;
            public bool Broken;
            public bool CountsDraws = true;
            public string[] Args = { "game.dll" };
            public string Default = Env.Scratch("xna-default");
            public string Game = Env.Scratch("xna-game");
            public readonly Dictionary<string, long> Counters = new Dictionary<string, long>
            {
                { "memory_managed", 1000 }, { "memory_working_set", 100000000 }, { "threads", 12 }, { "handles", 60 },
            };
            public readonly Dictionary<(PadAxis, PadZone, int), double> Axes = new Dictionary<(PadAxis, PadZone, int), double>();
            public readonly HashSet<(string, int, int)> Held = new HashSet<(string, int, int)>();
            public long Now() { return Time; }
            public string[] CommandLine { get { return Args; } }
            public string DefaultDataFolder { get { return Default; } }
            public string GameFolder { get { return Game; } }
            public string Engine { get { return "monogame 3.8.6.1"; } }
            public string Stamp() { return "20261229T120000"; }
            public bool HasDrawCalls { get { return CountsDraws; } }
            public long DrawCalls() { return Draws; }
            public int Width = 1920, Height = 1080;
            public void BackBuffer(out int width, out int height) { width = Width; height = Height; }
            public long Counter(string source)
            {
                if (Broken) throw new IOException("the read failed");
                long v;
                return Counters.TryGetValue(source, out v) ? v : -1;
            }
            public double Axis(PadAxis axis, PadZone zone, int player) { double v; return Axes.TryGetValue((axis, zone, player), out v) ? v : 0.0; }
            public bool Down(string source, int code, int player) { return Held.Contains((source, code, player)); }
        }

        private static List<object> L(params object[] items) { return new List<object>(items); }

        private static Obj O() { return new Obj(); }

        private static Obj Control(string name, string type, string source, long code, Obj applied = null, long player = -1)
        {
            var at = O().Set(source, code);
            if (player >= 0) at.Set("joy_device", player);
            var control = O().Set("name", name).Set("type", type).Set("source", at);
            if (applied != null) control.Set("applied", applied);
            return control;
        }

        private static Obj Devices(params Obj[] controls)
        {
            return O().Set("devices", L(O().Set("id", "pad").Set("kind", "gamepad").Set("controls", L(controls))));
        }

        private static ShipCheckOptions Options(List<string> log, params string[] kinds)
        {
            var options = new ShipCheckOptions { AllowCapture = true, DataFolder = Env.Scratch("xna-data"), Log = log.Add };
            if (kinds.Length > 0) options.Kinds = kinds;
            options.Stability = O().Set("interval_ms", 100L).Set("resources", L(O().Set("id", "threads").Set("source", "threads")));
            options.Input = Devices(Control("a", "button", "pad_button", 4096));
            options.Audio = O().Set("visuals", L("icon")).Set("cues", L(O().Set("id", "beep").Set("role", "gameplay").Set("alternatives", L("icon"))));
            return options;
        }

        private static string[] All = { "performance", "stability", "input", "audio" };

        private static void Turn(ShipCheckSession session, FakeHost host, int count, long step = 16667)
        {
            for (var i = 0; i < count; i++)
            {
                host.Time += step;
                session.Update();
                session.Frame();
            }
        }

        private static string[] Json(string folder)
        {
            return Directory.Exists(folder) ? Directory.GetFiles(folder, "*.json", SearchOption.AllDirectories).OrderBy(n => n, StringComparer.Ordinal).ToArray() : new string[0];
        }

        private static Obj Read(string folder, string suffix, Func<object, List<Obj>> validate)
        {
            var path = Assert.Single(Json(folder).Where(p => p.EndsWith(suffix, StringComparison.Ordinal)));
            var parsed = Model.FromJson(Env.Read(path));
            Assert.True(parsed.Ok);
            Assert.Empty(validate(parsed.Value));
            var model = (Obj)parsed.Value;
            Assert.Equal("shipcheck-monogame " + Core.Version.Value, model["x-exporter"]);
            return model;
        }

        private static List<object[]> Rows(object list) { return ((List<object>)list).Select(row => ((List<object>)row).ToArray()).ToList(); }

        private static long N(object value) { return Convert.ToInt64(value); }

        [Fact]
        public void Without_AllowCapture_nothing_is_touched_whatever_asks()
        {
            var log = new List<string>();
            var host = new FakeHost { Args = new[] { "game.dll", "--shipcheck-capture" } };
            var options = Options(log, All);
            options.AllowCapture = false;
            options.DataFolder = Env.Scratch("xna-blocked") + "/not-made";
            var session = ShipCheckSession.Over(host, options);
            var lines = session.Start();
            Assert.Equal("exporter.capture_release_blocked: Nothing is recorded: the game has not set ShipCheckOptions.AllowCapture.", Assert.Single(lines));
            Assert.Equal(2, log.Count);  // the switch, then the call
            session.Scene("a");
            Turn(session, host, 3);
            Assert.False(session.Cue("beep"));
            Assert.False(session.Visual("icon"));
            Assert.False(session.RecordApplied("pad", "a", 1));
            session.Counter("x", 1);
            Assert.False(session.Running);
            Assert.Equal(Session.Idle, session.Stop().State);
            Assert.False(Directory.Exists(options.DataFolder));
        }

        [Fact]
        public void The_default_is_no_capture()
        {
            Assert.False(new ShipCheckOptions().AllowCapture);
        }

        [Fact]
        public void A_session_writes_the_four_files_with_the_label_and_the_values_of_the_host()
        {
            var log = new List<string>();
            var host = new FakeHost();
            var options = Options(log, "audio", "input", "stability", "performance");
            options.Name = "test";
            options.Hardware = "box";
            options.Scenes = O().Set("menu", "menu").Set("level", "level_1");
            options.Budget = O().Set("default", O().Set("maxDrawCalls", 9L));
            var session = ShipCheckSession.Over(host, options);
            session.Scene("menu");
            Assert.Equal("", string.Join(" | ", session.Start()));
            Assert.True(session.Running);
            Assert.Equal("exporter.capture_already_running", session.Start()[0].Split(':')[0]);
            Turn(session, host, 3);
            host.Time += 100;
            session.Scene("level");  // inside the fourth frame: marked at its start
            host.Draws = 7;
            host.Held.Add(("pad_button", 4096, 0));
            Assert.True(session.Cue("beep"));
            Assert.True(session.Visual("icon"));
            Turn(session, host, 10);
            var summary = session.Stop();
            Assert.Equal(Session.Stopped, summary.State);
            Assert.Equal(4, summary.Files.Count);
            Assert.False(session.Running);
            Assert.Contains("shipcheck: capture started", log);
            Assert.Contains("shipcheck: 4 file(s) written, 0 row(s) ignored", log);
            var folder = options.DataFolder;
            var perf = Read(folder, PerformanceBudget.Suffix, PerformanceBudget.Validate);
            var frames = Rows(perf["frames"]);
            Assert.Equal(12, frames.Count);
            Assert.Equal(new long[] { 16667, 16667, 4, 100000000 }, frames[0].Select(N));
            Assert.Equal(16767, N(frames[2][1]));
            var markers = Rows(perf["markers"]);
            Assert.Equal(N(frames[2][0]), N(markers[1][0]));
            Assert.Equal(7, N(frames[2][2]));
            Assert.Equal("box", ((Obj)perf["capture"])["hardware"]);
            Assert.True(perf.Has("budget"));
            var stability = Read(folder, SessionStability.Suffix, SessionStability.Validate);
            Assert.All(Rows(((Obj)((List<object>)stability["resources"])[0])["samples"]), s => Assert.Equal(12, N(s[1])));
            var input = Read(folder, InputSequence.Suffix, InputFile.Validate);
            Assert.Equal(2, Rows(input["events"]).Count);
            Assert.Single(Rows(Read(folder, AudioCues.Suffix, AudioCues.Validate)["audioEvents"]));
        }

        [Fact]
        public void The_names_start_with_the_session_name_and_the_time()
        {
            var host = new FakeHost();
            var options = Options(new List<string>());
            options.SessionName = "boss";
            options.Log = null;
            var session = ShipCheckSession.Over(host, options);
            Assert.Equal("", string.Join(" | ", session.Start()));
            Turn(session, host, 3);
            Assert.Equal("boss-20261229T120000-001" + PerformanceBudget.Suffix, Path.GetFileName(Assert.Single(session.Stop().Files)));
        }

        [Fact]
        public void A_framework_without_a_draw_counter_leaves_the_metric_out()
        {
            var host = new FakeHost { CountsDraws = false };
            var options = Options(new List<string>());
            var session = ShipCheckSession.Over(host, options);
            session.Start();
            Turn(session, host, 3);
            session.Stop();
            var perf = Read(options.DataFolder, PerformanceBudget.Suffix, PerformanceBudget.Validate);
            Assert.Equal(new object[] { "memoryBytes" }, (List<object>)perf["metrics"]);
        }

        [Fact]
        public void The_switches_start_a_capture_and_set_its_folder_name_kinds_and_segments()
        {
            var host = new FakeHost
            {
                Args = new[] { "game.dll", "other", "--shipcheck-capture", "--shipcheck-out=deep/run", "--shipcheck-session=cli", "--shipcheck-max-segments=2", "--shipcheck-kinds=performance,audio" },
            };
            var options = Options(new List<string>());
            var session = ShipCheckSession.Over(host, options);
            Assert.True(session.Running);
            session.Cue("beep");
            Turn(session, host, 3);
            session.Stop();
            Assert.Equal(new[] { "cli-001" + AudioCues.Suffix, "cli-001" + PerformanceBudget.Suffix }, Json(options.DataFolder + "/deep/run").Select(Path.GetFileName));
        }

        [Fact]
        public void A_wrong_switch_starts_nothing()
        {
            var log = new List<string>();
            var host = new FakeHost { Args = new[] { "--shipcheck-capture", "--shipcheck-uix" } };
            var session = ShipCheckSession.Over(host, Options(log));
            Assert.False(session.Running);
            Assert.StartsWith("shipcheck: exporter.switch_invalid", Assert.Single(log));
        }

        [Fact]
        public void The_default_data_folder_of_the_host_is_used_and_made()
        {
            var host = new FakeHost();
            host.Default += "/a/b";
            var options = Options(new List<string>());
            options.DataFolder = "";
            var session = ShipCheckSession.Over(host, options);
            Assert.Equal("", string.Join(" | ", session.Start()));
            Turn(session, host, 3);
            Assert.StartsWith(host.Default + "/", Assert.Single(session.Stop().Files));
        }

        [Fact]
        public void A_folder_inside_the_game_or_a_relative_one_is_refused_and_nothing_is_made()
        {
            var host = new FakeHost();
            foreach (var folder in new[] { host.Game, host.Game + "/data", host.Game + "/x/../data", "relative" })
            {
                var options = Options(new List<string>());
                options.DataFolder = folder;
                var line = Assert.Single(ShipCheckSession.Over(host, options).Start());
                Assert.StartsWith("exporter.destination_refused: The destination \"", line);
                Assert.Contains("game's own folder", line);
            }
            Assert.Empty(Directory.GetFileSystemEntries(host.Game));
            // Beside the game, with a name that starts like it, is outside it.
            var beside = Options(new List<string>());
            beside.DataFolder = host.Game + "-data";
            Assert.Empty(ShipCheckSession.Over(host, beside).Start());
            var up = Options(new List<string>());
            host.Args = new[] { "--shipcheck-capture", "--shipcheck-out=../x" };
            Assert.False(ShipCheckSession.Over(host, up).Running);
        }

        [Fact]
        public void A_data_folder_that_cannot_be_made_is_said()
        {
            var options = Options(new List<string>());
            var file = options.DataFolder + "/a-file";
            File.WriteAllText(file, "x");
            options.DataFolder = file + "/below";
            Assert.StartsWith("exporter.destination_missing", Assert.Single(ShipCheckSession.Over(new FakeHost(), options).Start()));
        }

        [Theory]
        [InlineData("kinds-empty", "kinds")]
        [InlineData("kinds-unknown", "kinds")]
        [InlineData("kinds-twice", "kinds")]
        [InlineData("kinds-null", "kinds")]
        [InlineData("segments", "max_segments")]
        [InlineData("stability", "stability.extra")]
        [InlineData("input", "input.extra")]
        [InlineData("audio", "audio.extra")]
        public void A_wrong_setting_is_named_and_nothing_starts(string wrong, string key)
        {
            var options = Options(new List<string>(), All);
            if (wrong == "kinds-empty") options.Kinds = new string[0];
            if (wrong == "kinds-unknown") options.Kinds = new[] { "performance", "memory" };
            if (wrong == "kinds-twice") options.Kinds = new[] { "audio", "audio" };
            if (wrong == "kinds-null") options.Kinds = null;
            if (wrong == "segments") options.MaxSegments = 1000;
            if (wrong == "stability") options.Stability.Set("extra", 1L);
            if (wrong == "input") options.Input.Set("extra", 1L);
            if (wrong == "audio") options.Audio.Set("extra", 1L);
            var session = ShipCheckSession.Over(new FakeHost(), options);
            Assert.Equal("exporter.config_invalid: The setting \"" + key + "\" is not valid.", Assert.Single(session.Start()));
            Assert.False(session.Running);
            Assert.Empty(Directory.GetFiles(options.DataFolder));  // no recording of the captures started before it, no spool left
        }

        [Fact]
        public void A_missing_section_is_the_core_s_refusal()
        {
            foreach (var kind in new[] { "stability", "input", "audio" })
            {
                var options = Options(new List<string>(), kind);
                options.Stability = null;
                options.Input = null;
                options.Audio = null;
                Assert.NotEmpty(ShipCheckSession.Over(new FakeHost(), options).Start());
            }
        }

        [Fact]
        public void The_applied_names_are_the_sticks_and_triggers_after_a_dead_zone()
        {
            var names = Tables.Applied();
            Assert.Equal(16, names.Count);
            Assert.Equal(new KeyValuePair<PadAxis, PadZone>(PadAxis.LeftY, PadZone.Circular), names["left_y_circular"]);
            Assert.Equal(new KeyValuePair<PadAxis, PadZone>(PadAxis.RightTrigger, PadZone.Independent), names["right_trigger_independent"]);
            Assert.False(names.ContainsKey("left_trigger_circular"));
        }

        [Fact]
        public void Raw_and_applied_rows_come_from_the_player_and_the_zone_named()
        {
            var host = new FakeHost();
            var options = Options(new List<string>(), "input");
            options.Input = Devices(
                Control("lx", "axis", "pad_axis", 0, O().Set("negative", "left_x_independent").Set("positive", "left_x_independent"), 1),
                Control("diff", "axis", "pad_axis", 1, O().Set("negative", "left_trigger_none").Set("positive", "right_trigger_none")),
                Control("lt", "trigger", "pad_trigger", 0, O().Set("action", "left_trigger_independent")),
                Control("act", "button", "pad_button", 1, O().Set("action", "right_trigger_none")),
                Control("own", "button", "pad_button", 2, O().Set("call", true)));
            options.Input.Set("name", "take").Set("profile", "p");
            var session = ShipCheckSession.Over(host, options);
            Assert.Equal("", string.Join(" | ", session.Start()));
            host.Time = 10;
            host.Axes[(PadAxis.LeftX, PadZone.None, 1)] = 0.25;
            host.Axes[(PadAxis.LeftX, PadZone.Independent, 1)] = 0.125;
            host.Axes[(PadAxis.LeftX, PadZone.None, 0)] = 0.9;  // another player: not read
            host.Axes[(PadAxis.RightTrigger, PadZone.None, 0)] = 1.0;
            host.Axes[(PadAxis.LeftTrigger, PadZone.None, 0)] = 0.25;
            host.Axes[(PadAxis.LeftTrigger, PadZone.Independent, 0)] = 0.2;
            session.Update();
            Assert.True(session.RecordApplied("pad", "own", 1));
            Assert.False(session.RecordApplied("pad", "none", 1));
            var summary = session.Stop();
            var input = Read(options.DataFolder, InputSequence.Suffix, InputFile.Validate);
            string Last(string array, long control) => Convert.ToString(Rows(input[array]).Last(r => N(r[2]) == control)[3], System.Globalization.CultureInfo.InvariantCulture);
            Assert.Equal("0.25", Last("events", 0));
            Assert.Equal("0.125", Last("applied", 0));
            Assert.Equal("0.75", Last("applied", 1));
            Assert.Equal("0.25", Last("events", 2));
            Assert.Equal("0.2", Last("applied", 2));
            Assert.Equal("1", Last("applied", 3));
            Assert.Equal("1", Last("applied", 4));
            Assert.Contains(summary.Notes, n => Core.Text.Str(n["code"]) == "exporter.event_dropped");
        }

        [Theory]
        [InlineData("pad_axis", "axis", 4, -1)]
        [InlineData("pad_trigger", "trigger", 2, -1)]
        [InlineData("pad_button", "button", 1, 4)]
        public void A_source_out_of_range_is_refused(string source, string type, long code, long player)
        {
            var options = Options(new List<string>(), "input");
            options.Input = Devices(Control("c", type, source, code, null, player));
            var line = Assert.Single(ShipCheckSession.Over(new FakeHost(), options).Start());
            Assert.Equal("exporter.input_mapping_invalid: The input mapping of the device \"pad\", control \"c\" is not valid: source_invalid.", line);
        }

        [Theory]
        [InlineData("jump", "jump", "jump")]
        [InlineData("left_x_none", "left_x", "left_x")]
        [InlineData("up", "left_x_none", "up")]
        public void An_applied_value_the_seam_does_not_offer_is_refused_by_name(string negative, string positive, string named)
        {
            var options = Options(new List<string>(), "input");
            options.Input = Devices(Control("lx", "axis", "pad_axis", 0, O().Set("negative", negative).Set("positive", positive)));
            var line = Assert.Single(ShipCheckSession.Over(new FakeHost(), options).Start());
            Assert.StartsWith("exporter.input_action_missing: The applied value \"" + named + "\" of the device \"pad\", control \"lx\" is not one", line);
            Assert.Empty(Directory.GetFiles(options.DataFolder));
        }

        /// <summary>A recording that is valid but for its one event row: the validator looks at rows only then.</summary>
        private static List<Obj> ReadRecording(string row)
        {
            var parsed = Model.FromJson("{\"format\":\"" + InputSequence.Format + "\",\"formatVersion\":1,"
                + "\"devices\":[{\"id\":\"pad\",\"kind\":\"gamepad\",\"controls\":[{\"name\":\"a\",\"type\":\"button\"}]}],"
                + "\"events\":[" + row + "]}");
            Assert.True(parsed.Ok);
            return InputFile.Validate(parsed.Value);
        }

        [Fact]
        public void A_recording_row_of_four_fields_is_read_by_the_test_reader()
        {
            Assert.Empty(ReadRecording("[0,0,0,0]"));
        }

        [Theory]
        [InlineData("[0,0,0]")]
        [InlineData("[0,0,0,0,0]")]
        public void A_recording_row_without_four_fields_is_refused_by_the_test_reader(string row)
        {
            var problem = Assert.Single(ReadRecording(row));
            Assert.Equal("invalid_value", problem["problem"]);
            Assert.Equal("/events/0", problem["pointer"]);
        }

        [Fact]
        public void A_device_with_a_mouse_and_an_unmapped_control_is_taken()
        {
            var options = Options(new List<string>(), "input");
            options.Input = O().Set("devices", L(O().Set("id", "m").Set("kind", "mouse").Set("controls", L(
                Control("left", "button", "mouse_button", 0), O().Set("name", "right").Set("type", "button")))));
            Assert.Empty(ShipCheckSession.Over(new FakeHost(), options).Start());
        }

        [Fact]
        public void Counters_of_the_game_are_fed_by_a_call_or_a_function_and_one_never_set_is_counted()
        {
            var host = new FakeHost();
            var options = Options(new List<string>(), "stability");
            Func<long> five = () => 5;
            options.Stability = O().Set("interval_ms", 100L).Set("warmup_ms", 0L).Set("name", "s").Set("build", "1").Set("resources", L(
                O().Set("id", "fed").Set("kind", "objects").Set("unit", "count"),
                O().Set("id", "asked").Set("kind", "objects").Set("unit", "count").Set("callable", five),
                O().Set("id", "never").Set("kind", "objects").Set("unit", "count")));
            var session = ShipCheckSession.Over(host, options);
            session.Counter("fed", 3);  // before the start: the latest value
            Assert.Equal("", string.Join(" | ", session.Start()));
            Turn(session, host, 20);
            var summary = session.Stop();
            var series = (List<object>)Read(options.DataFolder, SessionStability.Suffix, SessionStability.Validate)["resources"];
            Assert.NotEmpty(Rows(((Obj)series[0])["samples"]));
            Assert.NotEmpty(Rows(((Obj)series[1])["samples"]));
            Assert.All(Rows(((Obj)series[0])["samples"]), s => Assert.Equal(3, N(s[1])));
            Assert.All(Rows(((Obj)series[1])["samples"]), s => Assert.Equal(5, N(s[1])));
            Assert.Empty(Rows(((Obj)series[2])["samples"]));
            Assert.Contains(summary.Notes, n => Core.Text.Str(n["code"]) == "exporter.sample_dropped");
        }

        [Fact]
        public void A_counter_declaration_of_another_engine_is_refused()
        {
            var options = Options(new List<string>(), "stability");
            options.Stability = O().Set("resources", L(O().Set("id", "m").Set("source", "memory_total")));
            Assert.StartsWith("exporter.counter_invalid", Assert.Single(ShipCheckSession.Over(new FakeHost(), options).Start()));
        }

        [Fact]
        public void A_sound_reported_from_many_threads_is_never_lost()
        {
            var host = new FakeHost();
            var options = Options(new List<string>(), "audio");
            var clock = new long[1];
            var session = ShipCheckSession.Over(new TickingHost(host, clock), options);
            Assert.Equal("", string.Join(" | ", session.Start()));
            Parallel.For(0, 4000, new ParallelOptions { MaxDegreeOfParallelism = 8 }, i => Assert.True(session.Cue("beep")));
            Assert.Equal(0, session.Stop().Ignored);
            Assert.Equal(4000, Rows(Read(options.DataFolder, AudioCues.Suffix, AudioCues.Validate)["audioEvents"]).Count);
        }

        /// <summary>A clock that moves on every read: rows are in order only if the time is taken inside the session's lock.</summary>
        private sealed class TickingHost : IHost
        {
            private readonly FakeHost _inner;
            private readonly long[] _clock;
            public TickingHost(FakeHost inner, long[] clock) { _inner = inner; _clock = clock; }
            public long Now() { var t = Interlocked.Increment(ref _clock[0]); Thread.Yield(); return t; }
            public string[] CommandLine { get { return _inner.CommandLine; } }
            public string DefaultDataFolder { get { return _inner.DefaultDataFolder; } }
            public string GameFolder { get { return _inner.GameFolder; } }
            public string Engine { get { return _inner.Engine; } }
            public string Stamp() { return _inner.Stamp(); }
            public bool HasDrawCalls { get { return false; } }
            public long DrawCalls() { return 0; }
            public void BackBuffer(out int width, out int height) { _inner.BackBuffer(out width, out height); }
            public long Counter(string source) { return 0; }
            public double Axis(PadAxis axis, PadZone zone, int player) { return 0; }
            public bool Down(string source, int code, int player) { return false; }
        }

        [Fact]
        public void The_session_ends_by_itself_when_no_capture_writes_any_more()
        {
            var log = new List<string>();
            var host = new FakeHost();
            var options = Options(log);
            options.MaxSegments = 1;
            var session = ShipCheckSession.Over(host, options);
            Assert.Equal("", string.Join(" | ", session.Start()));
            Turn(session, host, Rollover.Frames + 2);
            Assert.False(session.Running);
            Assert.Single(Json(options.DataFolder));
            Assert.Contains(log, line => line.StartsWith("shipcheck: exporter.segments_exhausted", StringComparison.Ordinal));
        }

        [Fact]
        public void A_long_session_rolls_over_within_the_limits_and_holds_no_more_memory_as_it_goes()
        {
            var host = new FakeHost();
            var options = Options(new List<string>(), All);
            options.Log = null;
            options.MaxSegments = 20;
            var session = ShipCheckSession.Over(host, options);
            Assert.Equal("", string.Join(" | ", session.Start()));
            const int total = 600000;
            var baseline = GC.GetTotalMemory(true);
            long peak = 0, firstHalf = 0, secondHalf = 0;
            for (var i = 1; i <= total; i++)
            {
                host.Time += 16667;
                if (i % 2 == 0) host.Held.Add(("pad_button", 4096, 0)); else host.Held.Clear();
                session.Update();
                session.Frame();
                if (i % 5 == 0)
                {
                    session.Cue("beep");
                    session.Visual("icon");
                }
                if (i % 20000 == 0)
                {
                    var live = GC.GetTotalMemory(true) - baseline;
                    peak = Math.Max(peak, live);
                    if (i <= total / 2) firstHalf = Math.Max(firstHalf, live); else secondHalf = Math.Max(secondHalf, live);
                }
            }
            var summary = session.Stop();
            Assert.Equal(Session.Stopped, summary.State);
            Assert.True(peak < 96L * 1024 * 1024, "peak memory above the baseline: " + peak);
            // E12: a leak of a few bytes per frame stays far below the peak limit; the second half may not hold more than the first.
            Assert.True(secondHalf - firstHalf < 256L * 1024, "live heap grew with the frames: first half " + firstHalf + ", second half " + secondHalf);
            long Count(string suffix, Func<object, List<Obj>> validate, Func<Obj, int> rows)
            {
                var files = summary.Files.Where(f => f.EndsWith(suffix, StringComparison.Ordinal)).ToList();
                Assert.True(files.Count > 1, suffix + ": " + files.Count + " file(s), no rollover");
                long sum = 0;
                foreach (var path in files)
                {
                    Assert.True(new FileInfo(path).Length <= Sink.MaxBytes, path);
                    var parsed = Model.FromJson(Env.Read(path));
                    Assert.Empty(validate(parsed.Value));
                    sum += rows((Obj)parsed.Value);
                }
                return sum;
            }
            Assert.Equal(total - 1, Count(PerformanceBudget.Suffix, PerformanceBudget.Validate, m => ((List<object>)m["frames"]).Count));
            // Every file of a recording opens with the value in force.
            var events = Count(InputSequence.Suffix, InputFile.Validate, m => ((List<object>)m["events"]).Count);
            Assert.InRange(events, total, total + 20);
            Assert.Equal(total / 5, Count(AudioCues.Suffix, AudioCues.Validate, m => ((List<object>)m["audioEvents"]).Count));
            // 100 ms timer on 16.667 ms frames: one sample every 6 frames.
            Assert.Equal(total / 6, Count(SessionStability.Suffix, SessionStability.Validate, m => ((List<object>)((Obj)((List<object>)m["resources"])[0])["samples"]).Count));
            Assert.Empty(Directory.GetFiles(options.DataFolder, "*" + Spool.Suffix));
        }

        [Fact]
        public void The_direction_is_the_angle_in_the_listener_s_own_plane()
        {
            var forward = new Vector3(0, 0, -1);
            var up = Vector3.UnitY;
            var at = new Vector3(1, 1, 1);
            int From(float x, float y, float z) => Listener.Sector(at, forward, up, at + new Vector3(x, y, z));
            Assert.Equal(1, From(0, 0, -5));
            Assert.Equal(3, From(5, 0, 0));
            Assert.Equal(5, From(0, 3, 5));
            Assert.Equal(7, From(-5, 0, 0));
            Assert.Equal(0, From(0, 5, 0));
            Assert.Equal(0, From(0, 0, 0));
            // Turned to face +X, with a forward that is not flat and not of unit length.
            Assert.Equal(1, Listener.Sector(Vector3.Zero, new Vector3(3, 1, 0), up, new Vector3(2, 0, 0)));
            Assert.Equal(3, Listener.Sector(Vector3.Zero, new Vector3(3, 1, 0), up, new Vector3(0, 0, 2)));
            Assert.Equal(0, Listener.Sector(Vector3.Zero, Vector3.Zero, up, new Vector3(1, 0, 0)));
        }

        private sealed class BareHost : HostBase
        {
            public override string Engine { get { return ""; } }
            public override bool HasDrawCalls { get { return false; } }
            public override long DrawCalls() { return 0; }
            public override void BackBuffer(out int width, out int height) { width = 800; height = 600; }
            public override double Axis(PadAxis axis, PadZone zone, int player) { return 0; }
            public override bool Down(string source, int code, int player) { return false; }
        }

        [Fact]
        public void The_dotnet_answers_of_a_host()
        {
            var host = new BareHost();
            var before = host.Now();
            Thread.Sleep(5);
            Assert.True(host.Now() > before);
            Assert.True(host.Counter(Tables.ManagedMemory) > 0);
            Assert.True(host.Counter(Tables.WorkingSet) > 0);
            Assert.True(host.Counter(Tables.Threads) >= 1);
            Assert.True(host.Counter(Tables.Handles) >= 1);
            Assert.Equal(-1, host.Counter("video_memory"));
            Assert.NotEmpty(host.CommandLine);
            Assert.EndsWith(Path.Combine(AppDomain.CurrentDomain.FriendlyName, "shipcheck"), host.DefaultDataFolder);
            Assert.Equal(AppContext.BaseDirectory, host.GameFolder);
            Assert.Matches("^[0-9]{8}T[0-9]{6}$", host.Stamp());
        }

        [Fact]
        public void The_message_overrides_are_the_listed_ones_and_name_codes_of_the_core()
        {
            Assert.Equal(
                new[]
                {
                    "exporter.background_unknown", "exporter.capture_release_blocked", "exporter.destination_refused", "exporter.element_unresolved",
                    "exporter.id_invalid", "exporter.id_too_long", "exporter.input_action_missing", "exporter.limit_elements",
                    "exporter.limit_exports", "exporter.limit_interactive", "exporter.mark_invalid",
                },
                XnaMessages.Overrides.Keys.OrderBy(k => k, StringComparer.Ordinal));
            Assert.All(XnaMessages.Overrides.Keys, code => Assert.Contains(code, Messages.Codes()));
            Assert.Equal(
                new[]
                {
                    XnaMessages.CallInCallback, XnaMessages.UiCallbackFailed, XnaMessages.UiNothingReported, XnaMessages.UiLimit,
                    XnaMessages.UiNotReported, XnaMessages.UiContrastNotWritten, XnaMessages.UiHidden,
                },
                XnaMessages.Own.Keys);
            Assert.All(XnaMessages.Own.Keys, code => Assert.DoesNotContain(code, Messages.Codes()));
            // The seam fills its own texts: known names once, unknown ones as written, the same as the Core does.
            Assert.StartsWith("exporter.call_in_callback: \"{call}\" was", XnaMessages.Line(new Obj().Set("code", XnaMessages.CallInCallback)));
            Assert.StartsWith("exporter.call_in_callback: \"{call}x$0\" was", XnaMessages.Line(new Obj().Set("code", XnaMessages.CallInCallback).Set("call", "{call}x$0")));
            var other = new Obj().Set("code", "exporter.file_exists").Set("name", "a.json");
            Assert.Equal(Messages.Text(other), XnaMessages.Line(other));
        }
    }
}
