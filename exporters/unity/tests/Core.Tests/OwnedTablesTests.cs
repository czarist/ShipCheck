using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using ShipCheck.Exporters.Core;
using ShipCheck.Exporters.Core.Capture;
using Xunit;

namespace ShipCheck.Exporters.Tests
{
    /// <summary>
    /// E60: a game keeps the objects it gave at start and may change them during a capture. Each case runs a session
    /// twice, once left alone and once with the game's objects changed after `Start`, and both must give the same files
    /// and the same notes, with no exception.
    /// </summary>
    public partial class OwnedTablesTests
    {
        private static Obj O() { return new Obj(); }

        private static List<object> L(params object[] items) { return new List<object>(items); }

        private static Obj Config(string folder)
        {
            return O().Set("requested", true).Set("debug_build", true).Set("folder", folder).Set("stem", "s").Set("signature", "");
        }

        /// <summary>Every file of the folder by name with its text, then the state and the notes.</summary>
        private static string Result(string folder, Summary summary)
        {
            var files = Directory.GetFiles(folder);
            Array.Sort(files, StringComparer.Ordinal);
            var text = string.Join("", files.Select(f => Path.GetFileName(f) + "\n" + File.ReadAllText(f)));
            text += summary.State + " " + string.Join(",", summary.Notes.Select(n => Text.Str(n["code"])));
            Directory.Delete(folder, true);
            return text;
        }

        // ------------------------------------------------------------------------------------------------ performance

        private sealed class PerfTables
        {
            public readonly Obj Scenes = O().Set("A", "menu").Set("B", "level_1");
            public readonly Obj Budget = O().Set("default", O().Set("minFps", 30L));
            public readonly List<object> Metrics = L("drawCalls", "memoryBytes");
        }

        private static string Perf(Action<PerfTables> change)
        {
            var folder = Env.Scratch("owned-perf");
            var tables = new PerfTables();
            var capture = new PerfCapture();
            Assert.Empty(capture.Start(Config(folder).Set("scenes", tables.Scenes).Set("budget", tables.Budget).Set("metrics", tables.Metrics).Set("max_frames", 2L)));
            if (change != null) change(tables);
            capture.Scene(0, "A");
            capture.Frame(1, 16000, 1, 2);
            capture.Scene(20000, "B");
            capture.Frame(20001, 16000, 3, 4);
            capture.Frame(40000, 16000, 5, 6);  // a second file: the header is written again
            return Result(folder, capture.Stop());
        }

        private static void PerfSame(Action<PerfTables> change) { Assert.Equal(Perf(null), Perf(change)); }

        [Fact]
        public void A_scene_id_changed_during_a_capture_does_not_change_the_file() { PerfSame(t => t.Scenes["B"] = "other"); }

        [Fact]
        public void A_scene_value_replaced_by_a_number_during_a_capture_does_not_throw() { PerfSame(t => t.Scenes["B"] = 5L); }

        [Fact]
        public void A_scene_removed_during_a_capture_is_still_marked() { PerfSame(t => t.Scenes.Remove("B")); }

        [Fact]
        public void A_budget_edited_during_a_capture_does_not_reach_the_file() { PerfSame(t => ((Obj)t.Budget["default"])["minFps"] = -1L); }

        [Fact]
        public void A_budget_cleared_during_a_capture_stays_in_the_file() { PerfSame(t => t.Budget.Remove("default")); }

        [Fact]
        public void A_metrics_list_cleared_during_a_capture_does_not_throw() { PerfSame(t => t.Metrics.Clear()); }

        // ------------------------------------------------------------------------------------------------ audio

        private sealed class AudioTables
        {
            public readonly List<object> Alternatives = L("icon");
            public readonly List<object> Visuals = L("icon", "flash");
            public readonly List<object> Cues;

            public AudioTables()
            {
                Cues = L(O().Set("id", "beep").Set("role", "gameplay").Set("alternatives", Alternatives),
                    O().Set("id", "boom").Set("role", "gameplay").Set("alternatives", L("flash")));
            }
        }

        private static string Audio(Action<AudioTables> change)
        {
            var folder = Env.Scratch("owned-audio");
            var tables = new AudioTables();
            var capture = new AudioCapture();
            Assert.Empty(capture.Start(Config(folder).Set("cues", tables.Cues).Set("visuals", tables.Visuals).Set("max_audio", 1L)));
            if (change != null) change(tables);
            capture.Cue(1000, "boom");
            capture.Visual(1001, "flash");
            capture.Cue(2000000, "beep");
            return Result(folder, capture.Stop());
        }

        private static void AudioSame(Action<AudioTables> change) { Assert.Equal(Audio(null), Audio(change)); }

        [Fact]
        public void A_cue_removed_during_a_capture_does_not_shift_the_catalogue() { AudioSame(t => t.Cues.RemoveAt(0)); }

        [Fact]
        public void A_catalogue_cleared_during_a_capture_does_not_lose_the_file() { AudioSame(t => t.Cues.Clear()); }

        [Fact]
        public void A_cue_edited_during_a_capture_does_not_reach_the_file() { AudioSame(t => ((Obj)t.Cues[0])["role"] = 5L); }

        [Fact]
        public void The_alternatives_edited_during_a_capture_do_not_reach_the_file() { AudioSame(t => t.Alternatives.Clear()); }

        [Fact]
        public void A_visual_removed_during_a_capture_does_not_shift_the_catalogue() { AudioSame(t => t.Visuals.RemoveAt(0)); }

        // ------------------------------------------------------------------------------------------------ input

        private sealed class InputTables
        {
            public readonly Obj Control = O().Set("name", "a").Set("type", "button");
            public readonly List<object> Controls;
            public readonly List<object> Devices;

            public InputTables()
            {
                Controls = L(Control, O().Set("name", "b").Set("type", "button"));
                Devices = L(O().Set("id", "pad").Set("kind", "gamepad").Set("controls", Controls));
            }
        }

        private static string Input(Action<InputTables> change)
        {
            var folder = Env.Scratch("owned-input");
            var tables = new InputTables();
            var capture = new InputCapture();
            Assert.Empty(capture.Start(Config(folder).Set("devices", tables.Devices).Set("max_rows", 4L)));
            if (change != null) change(tables);
            capture.Begin(0);
            capture.Event(10, 0, 1, 1000000);
            capture.Event(20, 0, 0, 1000000);
            capture.Event(30, 0, 1, 0);
            return Result(folder, capture.Stop());
        }

        private static void InputSame(Action<InputTables> change) { Assert.Equal(Input(null), Input(change)); }

        [Fact]
        public void A_control_removed_during_a_recording_stays_in_the_header() { InputSame(t => t.Controls.RemoveAt(1)); }

        [Fact]
        public void A_control_renamed_during_a_recording_keeps_its_name() { InputSame(t => t.Control["name"] = "z"); }

        [Fact]
        public void The_devices_cleared_during_a_recording_stay_in_the_header() { InputSame(t => t.Devices.Clear()); }

        // ------------------------------------------------------------------------------------------------ stability

        private sealed class StabilityTables
        {
            public readonly Obj First = O().Set("id", "one").Set("kind", "objects").Set("unit", "count");
            public readonly List<object> Resources;

            public StabilityTables() { Resources = L(First, O().Set("id", "two").Set("kind", "objects").Set("unit", "count")); }
        }

        private static string Stability(Action<StabilityTables> change)
        {
            var folder = Env.Scratch("owned-stability");
            var tables = new StabilityTables();
            var capture = new StabilityCapture();
            Assert.Empty(capture.Start(Config(folder).Set("resources", tables.Resources).Set("max_samples", 2L)));
            if (change != null) change(tables);
            for (var t = 0; t < 3; t++)
            {
                capture.Sample(0, t * 1000, 1);
                capture.Sample(1, t * 1000, 2);
                capture.Sample(2, t * 1000, 3);  // not declared: dropped, also after the game adds a third
            }
            return Result(folder, capture.Stop());
        }

        private static void StabilitySame(Action<StabilityTables> change) { Assert.Equal(Stability(null), Stability(change)); }

        [Fact]
        public void A_resource_added_during_a_capture_does_not_throw() { StabilitySame(t => t.Resources.Add(O().Set("id", "three").Set("kind", "objects").Set("unit", "count"))); }

        [Fact]
        public void A_resource_removed_during_a_capture_stays_in_the_file() { StabilitySame(t => t.Resources.RemoveAt(1)); }

        [Fact]
        public void A_resource_renamed_during_a_capture_keeps_its_id() { StabilitySame(t => t.First["id"] = "other"); }
    }
}
