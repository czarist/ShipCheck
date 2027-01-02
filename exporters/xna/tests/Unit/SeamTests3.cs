using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Linq;
using ShipCheck.Exporters.Core;
using ShipCheck.Exporters.Core.Formats;
using Xunit;

namespace ShipCheck.Exporters.Tests
{
    /// <summary>
    /// Level 3 (docs/exporters.md 15.6): the game of tests/SeamGame in the real framework (MonoGame, or FNA in the build
    /// with SHIPCHECK_FNA), under Xvfb and the
    /// software renderer, on the .NET 8.0 and 11 runtimes. run-tests.sh runs it apart from level 1, with the built game
    /// in SHIPCHECK_SEAM_GAME. Nothing is asserted about how fast the machine is, only that the deliberate 150 ms frame is
    /// at least that long.
    /// </summary>
    [Trait("Level", "3")]
    public class SeamTests3
    {
        private static readonly string Game = Environment.GetEnvironmentVariable("SHIPCHECK_SEAM_GAME") ?? "";

#if SHIPCHECK_FNA
        private const string Exporter = "shipcheck-fna ", Engine = "fna 26.12";
        private static readonly bool DrawCalls = false;  // FNA has no counter: the column is absent, never zero
#else
        private const string Exporter = "shipcheck-monogame ", Engine = "monogame 3.8.6.1";
        private static readonly bool DrawCalls = true;
#endif

        private sealed class Run
        {
            public string Folder, Home, Output;
        }

        private static Run Play(string runtime, string scenario, params string[] switches)
        {
            // A game that does not end is the failure of these: the limit is short.
            var limit = scenario.StartsWith("exit-", StringComparison.Ordinal) || scenario.StartsWith("dispose-", StringComparison.Ordinal) ? "40" : "90";
            Assert.True(File.Exists(Game), "SHIPCHECK_SEAM_GAME is not the built game: " + Game);
            var run = new Run { Folder = Env.Scratch("seam3"), Home = Env.Scratch("seam3-home") };
            var log = run.Home + "/xvfb.log";
            // timeout ends the whole group, xvfb-exec.sh then stops the game and its server (E42).
            var start = new ProcessStartInfo("timeout") { RedirectStandardOutput = true, RedirectStandardError = true };
            foreach (var part in new[] { "-k", "10", limit, "sh", Env.Repo + "/exporters/renpy/tools/xvfb-exec.sh", "320x180x24", "dotnet", Game, scenario, run.Folder }.Concat(switches))
            {
                start.ArgumentList.Add(part);
            }
            start.Environment["HOME"] = run.Home;
            start.Environment.Remove("XDG_DATA_HOME");
            start.Environment["SDL_AUDIODRIVER"] = "dummy";
            start.Environment["ALSOFT_DRIVERS"] = "null";
            start.Environment["XVFB_EXEC_LOG"] = log;
            start.Environment.Remove("DOTNET_ROLL_FORWARD");
            if (runtime == "11") start.Environment["DOTNET_ROLL_FORWARD"] = "LatestMajor";
            var clock = Stopwatch.StartNew();
            using var process = Process.Start(start);
            var errors = process.StandardError.ReadToEndAsync();
            var output = process.StandardOutput.ReadToEnd();
            process.WaitForExit();
            run.Output = output + errors.Result;
            var phases = File.Exists(log) ? File.ReadAllText(log) : "";
            if (scenario == "crash")
            {
                Assert.True(process.ExitCode != 0 && run.Output.Contains("the game crashed"), "status " + process.ExitCode + "\n" + run.Output + phases);
                return run;
            }
            // What the game wrote and the last mark it reached: a game that hangs says nothing else.
            var mark = output.Split('\n').LastOrDefault(line => line.StartsWith("seam:", StringComparison.Ordinal)) ?? "none (the game's Main did not report)";
            Assert.True(process.ExitCode == 0, "status " + process.ExitCode + " after " + clock.ElapsedMilliseconds + " ms; last mark: " + mark
                + "\n--- the game wrote:\n" + (run.Output.Length == 0 ? "(nothing)\n" : run.Output) + "--- xvfb-exec:\n" + phases);
            Assert.Contains("runtime=" + runtime, run.Output);
            return run;
        }

        [Theory]
        [InlineData("8", "exit-counter")]
        [InlineData("11", "exit-counter")]
        public void Environment_Exit_from_a_counter_ends_the_game_without_its_files(string runtime, string scenario)
        {
            var run = Play(runtime, scenario);
            Assert.Empty(Files(run.Folder).Where(name => name.EndsWith(".json", StringComparison.Ordinal)));
            Assert.NotEmpty(Files(run.Folder).Where(name => name.EndsWith(Core.Capture.Spool.Suffix, StringComparison.Ordinal)));
        }

        [Theory]
        [InlineData("8", "dispose-counter")]
        [InlineData("11", "dispose-counter")]
        [InlineData("8", "exit-update")]
        [InlineData("11", "exit-update")]
        public void Disposing_from_a_counter_and_exiting_from_Update_write_the_files(string runtime, string scenario)
        {
            var run = Play(runtime, scenario);
            if (scenario == "dispose-counter") Assert.Contains("seam: disposed in a counter running=False exit handlers=0", run.Output);
            var files = Files(run.Folder);
            Assert.Equal(4, files.Count(name => name.EndsWith(".json", StringComparison.Ordinal)));
            Assert.Empty(files.Where(name => name.EndsWith(Core.Capture.Spool.Suffix, StringComparison.Ordinal)));
        }

        /// <summary>The end of the process from a UI callback: it ends (the run is limited), and no file is left, UI or capture.</summary>
        [Theory]
        [InlineData("8")]
        [InlineData("11")]
        public void E53_Environment_Exit_from_a_ui_callback_ends_the_game_without_files(string runtime)
        {
            var run = Play(runtime, "exit-ui");
            Assert.DoesNotContain("seam: ui ok=", run.Output);
            Assert.DoesNotContain(Files(run.Folder), name => name.EndsWith(".json", StringComparison.Ordinal));
        }

        /// <summary>Disposing from a UI callback: the captures are written, and the export then finishes whole.</summary>
        [Theory]
        [InlineData("8")]
        [InlineData("11")]
        public void E53_disposing_from_a_ui_callback_writes_the_captures_and_the_whole_export(string runtime)
        {
            var run = Play(runtime, "dispose-ui");
            Assert.Contains("seam: ui ok=True files=2 running=False", run.Output);
            var files = Files(run.Folder);
            Assert.Equal(6, files.Count(name => name.EndsWith(".json", StringComparison.Ordinal)));
            Assert.DoesNotContain(files, name => name.EndsWith(Core.Capture.Spool.Suffix, StringComparison.Ordinal));
            Assert.Equal(2, ((List<object>)Read(run.Folder, LayoutStress.Suffix, LayoutStress.Validate, run)["layouts"]).Count);
        }

        private static readonly Dictionary<string, Run> FullRuns = new Dictionary<string, Run>();

        /// <summary>The `full` game of a runtime, played once; the tests of one class never run at the same time.</summary>
        private static Run Full(string runtime)
        {
            if (!FullRuns.TryGetValue(runtime, out var run)) FullRuns[runtime] = run = Play(runtime, "full");
            return run;
        }

        [Theory]
        [InlineData("8")]
        [InlineData("11")]
        public void E54_direction_of_a_null_listener_or_emitter_is_0(string runtime)
        {
            var run = Full(runtime);
            Assert.Contains("seam: null listener=0\n", run.Output);
            Assert.Contains("seam: null emitter=0\n", run.Output);
        }

        private static string[] Files(string folder)
        {
            return Directory.Exists(folder) ? Directory.GetFiles(folder, "*", SearchOption.AllDirectories).Select(Path.GetFileName).OrderBy(n => n, StringComparer.Ordinal).ToArray() : new string[0];
        }

        private static Obj Read(string folder, string suffix, Func<object, List<Obj>> validate, Run run)
        {
            var found = Directory.GetFiles(folder, "*" + suffix);
            Assert.True(found.Length == 1, suffix + ": " + found.Length + " files\n" + run.Output);
            var parsed = Model.FromJson(Env.Read(found[0]));
            Assert.True(parsed.Ok);
            Assert.Empty(validate(parsed.Value));
            var model = (Obj)parsed.Value;
            Assert.Equal(Exporter + Core.Version.Value, model["x-exporter"]);
            return model;
        }

        private static List<object[]> Rows(object list) { return ((List<object>)list).Select(row => ((List<object>)row).ToArray()).ToList(); }

        private static long N(object value) { return Convert.ToInt64(value); }

        [Theory]
        [InlineData("8")]
        [InlineData("11")]
        public void A_game_that_plays_and_exits_leaves_the_four_files_with_the_values_it_made(string runtime)
        {
            var run = Full(runtime);
            Assert.Contains("drawn=120 running=True", run.Output);  // Run returned: nothing ends at Game.Exiting
            Assert.Contains("seam: exit handlers=1", run.Output);
            Assert.Contains("disposed running=False exit handlers=0", run.Output);

            var perf = Read(run.Folder, PerformanceBudget.Suffix, PerformanceBudget.Validate, run);
            Assert.Equal(new object[] { "menu", "level_1" }, (List<object>)perf["scenes"]);
            var metrics = DrawCalls ? new object[] { "drawCalls", "memoryBytes" } : new object[] { "memoryBytes" };
            Assert.Equal(metrics, (List<object>)perf["metrics"]);
            Assert.Equal(Engine + ", memory: working set", ((Obj)perf["capture"])["engine"]);
            Assert.Equal(30L, N(((Obj)((Obj)perf["budget"])["default"])["minFps"]));
            var frames = Rows(perf["frames"]);
            // One row per frame drawn after the first, also those drawn after the two cancelled exits (MonoGame).
            Assert.Equal(119, frames.Count);
            // Every row has `t`, `ft` and exactly the metrics named: memory is the last.
            Assert.All(frames, f => Assert.Equal(2 + metrics.Length, f.Length));
            var markers = Rows(perf["markers"]);
            Assert.Equal(new long[] { 0, 1 }, markers.Select(m => N(m[1])));
            // The level starts with frame 41 (row 39), exactly where its seven draw calls start.
            Assert.Equal(N(frames[39][0]), N(markers[1][0]));
            if (DrawCalls) Assert.Equal(Enumerable.Repeat(4L, 39).Concat(Enumerable.Repeat(7L, 80)), frames.Select(f => N(f[2])));
            else Assert.DoesNotContain("\"drawCalls\"", Env.Read(Assert.Single(Directory.GetFiles(run.Folder, "*" + PerformanceBudget.Suffix))));
            Assert.True(N(frames[59][1]) >= 150000, "the slow frame 61 took " + frames[59][1] + " us");
            Assert.All(frames, f => Assert.True(N(f[f.Length - 1]) > 16L * 1024 * 1024, "working set " + f[f.Length - 1]));

            var stability = Read(run.Folder, SessionStability.Suffix, SessionStability.Validate, run);
            var series = ((List<object>)stability["resources"]).Cast<Obj>().ToDictionary(r => (string)r["id"], r => Rows(r["samples"]));
            Assert.Equal(new[] { "handles", "managed", "sprites", "threads", "working_set" }, series.Keys.OrderBy(k => k, StringComparer.Ordinal));
            // The first update and the one after the slow frame, at least.
            Assert.All(series.Values, samples => Assert.True(samples.Count >= 2));
            Assert.All(series["sprites"], s => Assert.Equal(10L, N(s[1])));
            Assert.All(series["managed"], s => Assert.True(N(s[1]) > 0));
            Assert.All(series["threads"], s => Assert.InRange(N(s[1]), 1, 1000));
            Assert.All(series["handles"], s => Assert.InRange(N(s[1]), 3, 100000));
            Assert.All(series["working_set"], s => Assert.True(N(s[1]) > 16L * 1024 * 1024));

            var input = Read(run.Folder, InputSequence.Suffix, InputFile.Validate, run);
            var raw = Rows(input["events"]);
            var used = Rows(input["applied"]);
            // Without the opening row of each control (the value 0 in force at the start).
            List<double> Values(List<object[]> rows, int device, int control) =>
                rows.Where(r => N(r[1]) == device && N(r[2]) == control).Skip(1).Select(r => Convert.ToDouble(r[3])).ToList();
            // The pad is unplugged at step 70: every control still held goes back to 0, its last row.
            foreach (var control in new[] { 0, 1, 2, 4, 5, 6 }) Assert.Equal(0.0, Unplugged(Values(raw, 0, control)));
            foreach (var control in new[] { 0, 1, 2 }) Assert.Equal(0.0, Unplugged(Values(used, 0, control)));
            double Unplugged(List<double> values) => values[values.Count - 1];
            List<double> Held(List<object[]> rows, int device, int control) => Values(rows, device, control).SkipLast(1).ToList();
            var left = Held(raw, 0, 0);
            Assert.Equal(2, left.Count);
            Assert.InRange(left[0], 0.099, 0.101);  // 3277 of 32767: raw, inside the dead zone
            Assert.InRange(left[1], 0.499, 0.501);
            var independent = Assert.Single(Held(used, 0, 0));  // 3277 gave no row: the dead zone read 0
            Assert.InRange(independent, 0.30, 0.37);
            var circular = Assert.Single(Held(used, 0, 1));
            Assert.InRange(circular, 0.41, 0.44);  // 0.32 with one dead zone per axis
            Assert.InRange(Assert.Single(Held(raw, 0, 1)), 0.499, 0.501);
            Assert.InRange(Assert.Single(Held(raw, 0, 2)), 0.749, 0.751);
            Assert.InRange(Assert.Single(Held(used, 0, 2)), 0.70, 0.76);
            Assert.Equal(new double[] { 1, 0 }, Values(raw, 0, 3));
            Assert.Equal(new double[] { 1, 0 }, Values(used, 0, 3));  // {"call": true}: the game's RecordApplied
            Assert.Equal(new double[] { 1, 0 }, Values(raw, 1, 0));   // the key Z
            Assert.Equal(new double[] { 1, 0 }, Values(raw, 2, 0));             // the left mouse button
            Assert.InRange(Assert.Single(Held(raw, 0, 4)), 0.499, 0.501);    // left Y, up
            Assert.InRange(Assert.Single(Held(raw, 0, 5)), -0.501, -0.499);  // right Y, down
            Assert.InRange(Assert.Single(Held(raw, 0, 6)), 0.499, 0.501);    // left trigger, half

            var audio = Read(run.Folder, AudioCues.Suffix, AudioCues.Validate, run);
            var cue = Assert.Single(Rows(audio["audioEvents"]));
            var visual = Assert.Single(Rows(audio["visualEvents"]));
            Assert.Equal(3L, N(cue[2]));  // the emitter is to the right
            Assert.Equal(3L, N(visual[2]));
            Assert.Equal(4, Files(run.Folder).Length);
        }

        [Theory]
        [InlineData("8")]
        [InlineData("11")]
        public void Without_AllowCapture_the_switch_and_the_calls_write_nothing(string runtime)
        {
            var run = Play(runtime, "blocked", "--shipcheck-capture", "--shipcheck-ui");
            Assert.DoesNotContain("seam: ui callback", run.Output);
            Assert.Contains("seam: exit handlers=0", run.Output);
            Assert.Contains("exporter.capture_release_blocked: Nothing is recorded: the game has not set ShipCheckOptions.AllowCapture.", run.Output);
            Assert.Empty(Files(run.Folder));
            Assert.Empty(Directory.GetFileSystemEntries(run.Folder));
            Assert.Empty(Directory.GetFiles(run.Home, "*.json", SearchOption.AllDirectories));
        }

        [Theory]
        [InlineData("8", "ui")]
        [InlineData("11", "ui")]
        [InlineData("8", "ui-switch")]
        [InlineData("11", "ui-switch")]
        public void E53_the_ui_marks_of_a_running_game_become_the_two_files(string runtime, string scenario)
        {
            var switched = scenario == "ui-switch";
            var run = Play(runtime, scenario, switched ? new[] { "--shipcheck-ui" } : new string[0]);
            Assert.Contains(switched ? "seam: ui callback 800x600" : "seam: ui ok=True", run.Output);
            var contrast = Read(run.Folder, UiContrast.Suffix, UiContrast.Validate, run);
            Assert.Equal(Engine, ((Obj)contrast["export"])["engine"]);
            var layouts = ((List<object>)Read(run.Folder, LayoutStress.Suffix, LayoutStress.Validate, run)["layouts"]).Cast<Obj>()
                .Select(l => (Obj)l["viewport"]).Select(v => v["width"] + "x" + v["height"]).ToArray();
            // The back buffer of the game without a layout callback, the sizes of the settings with one.
            Assert.Equal(switched ? new[] { "640x360", "800x600" } : new[] { "320x180" }, layouts);
            Assert.Equal(2, Files(run.Folder).Length);
        }

        [Theory]
        [InlineData("8")]
        [InlineData("11")]
        public void An_exception_nothing_catches_loses_the_open_files_and_leaves_their_spools(string runtime)
        {
            var run = Play(runtime, "crash");
            var left = Files(run.Folder);
            Assert.DoesNotContain(left, name => name.EndsWith(".json", StringComparison.Ordinal));
            Assert.Contains(left, name => name.EndsWith(".perf.shipcheck-spool", StringComparison.Ordinal));
        }

        [Theory]
        [InlineData("8")]
        [InlineData("11")]
        public void The_command_line_alone_starts_a_capture_in_the_default_data_folder(string runtime)
        {
            var run = Play(runtime, "switch", "--shipcheck-capture", "--shipcheck-out=run", "--shipcheck-session=cli", "--shipcheck-kinds=performance");
            Assert.Contains("seam: exit handlers=1", run.Output);
            Assert.Contains("running=True", run.Output);  // no Dispose: written when the process ended
            Assert.Equal(new[] { "cli-001" + PerformanceBudget.Suffix }, Files(run.Home + "/.local/share/SeamGame/shipcheck/run"));
        }
    }
}
