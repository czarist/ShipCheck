using System;
using System.Collections.Generic;
using ShipCheck.Exporters.Core;
using ShipCheck.Exporters.Core.Capture;
using ShipCheck.Exporters.Runtime;
using Xunit;

namespace ShipCheck.Exporters.Tests
{
    /// <summary>E60 through the Unity Recorder. Its own file: the xna test project compiles the Core tests, not the Unity seam.</summary>
    public partial class OwnedTablesTests
    {
        // ------------------------------------------------------------------------------------------------ the Unity Recorder

        private sealed class Host : IHost
        {
            public long Time;
            public string Folder = Env.Scratch("owned-recorder");
            public string Scene = "A";
            public long Now() { return Time; }
            public bool DebugBuild { get { return true; } }
            public string DataFolder { get { return Folder; } }
            public string ScenePath { get { return Scene; } }
            public string Engine { get { return "unity 6000.0.0f1"; } }
            public string Stamp() { return "20261219T120000"; }
            public bool RawInput { get { return true; } }
            public long Counter(string source) { return 1000; }
            public bool Down(string source, int code) { return false; }
            public double AppliedAxis(string name) { return 0.0; }
            public bool AppliedButton(string name) { return false; }
        }

        private static string Recorded(Action<PerfTables, AudioTables, InputTables, StabilityTables> change)
        {
            var host = new Host();
            var perf = new PerfTables();
            var audio = new AudioTables();
            var input = new InputTables();
            var stability = new StabilityTables();
            var options = O().Set("kinds", L("performance", "stability", "input", "audio")).Set("stem", "s")
                .Set("scenes", perf.Scenes).Set("budget", perf.Budget)
                .Set("audio", O().Set("cues", audio.Cues).Set("visuals", audio.Visuals))
                .Set("input", O().Set("devices", input.Devices))
                .Set("stability", O().Set("resources", stability.Resources).Set("interval_ms", 100L));
            var recorder = new Recorder(host, false);
            Assert.Empty(recorder.Start(options));
            if (change != null) change(perf, audio, input, stability);
            foreach (var scene in new[] { "A", "B", "B" })
            {
                host.Scene = scene;
                host.Time += 200000;
                recorder.Frame(0.016);
                recorder.Cue("boom", 0);
                recorder.Visual("flash", 0);
                recorder.Counter("one", 5);
                recorder.InputValue("pad", "b", 1);
            }
            var summary = recorder.Stop();
            return Result(host.Folder + "/" + Recorder.DefaultFolder, summary);
        }

        private static void RecordedSame(Action<PerfTables, AudioTables, InputTables, StabilityTables> change)
        {
            Assert.Equal(Recorded(null), Recorded(change));
        }

        [Fact]
        public void The_recorder_keeps_its_scenes_when_the_game_changes_them() { RecordedSame((p, a, i, s) => p.Scenes["B"] = 5L); }

        [Fact]
        public void The_recorder_keeps_its_budget_when_the_game_changes_it() { RecordedSame((p, a, i, s) => ((Obj)p.Budget["default"])["minFps"] = -1L); }

        [Fact]
        public void The_recorder_keeps_its_cue_catalogue_when_the_game_changes_it() { RecordedSame((p, a, i, s) => a.Cues.RemoveAt(0)); }

        [Fact]
        public void The_recorder_keeps_its_visuals_when_the_game_changes_them() { RecordedSame((p, a, i, s) => a.Visuals.Clear()); }

        [Fact]
        public void The_recorder_is_not_reached_by_changed_devices() { RecordedSame((p, a, i, s) => i.Controls.Clear()); }

        [Fact]
        public void The_recorder_is_not_reached_by_changed_resources() { RecordedSame((p, a, i, s) => { s.Resources.Clear(); s.First["id"] = "other"; }); }
    }
}
