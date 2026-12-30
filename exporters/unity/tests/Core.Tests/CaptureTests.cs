using System;
using System.Collections.Generic;
using System.IO;
using System.Reflection;
using ShipCheck.Exporters.Core;
using ShipCheck.Exporters.Core.Capture;
using ShipCheck.Exporters.Core.Formats;
using Xunit;

namespace ShipCheck.Exporters.Tests
{
    /// <summary>
    /// The four runtime captures with a synthetic clock and synthetic rows: every file they write is the canonical
    /// writer's bytes for the same model, every refused row is counted and never edited, every rollover starts a file
    /// that stands alone.
    /// </summary>
    public class CaptureTests
    {
        private static List<object> L(params object[] items) { return new List<object>(items); }

        private static Obj Config(string folder, string stem = "s")
        {
            return new Obj().Set("requested", true).Set("debug_build", true).Set("folder", folder).Set("stem", stem);
        }

        /// <summary>The canonical bytes of a model: the file a capture must have written.</summary>
        private static byte[] Canonical(string id, Obj model)
        {
            var encoded = Exporter.Encode(id, model);
            Assert.True(encoded.Ok, id + " model: " + (encoded.Ok ? "" : Text.Str(encoded.Problems[0]["pointer"])));
            return encoded.Bytes;
        }

        private static string[] Names(string folder, string pattern)
        {
            var names = Directory.GetFiles(folder, pattern);
            for (var i = 0; i < names.Length; i++) names[i] = Path.GetFileName(names[i]);
            Array.Sort(names, StringComparer.Ordinal);
            return names;
        }

        private static void AssertFile(string folder, string name, string id, Obj model)
        {
            Assert.True(File.Exists(folder + "/" + name), name + " exists");
            Assert.Equal(Canonical(id, model), File.ReadAllBytes(folder + "/" + name));
        }

        private static long Count(Summary summary, string code, string reason = null)
        {
            long total = 0;
            foreach (var note in summary.Notes)
            {
                if ((string)note["code"] != code) continue;
                if (reason != null && !note.Has("reason") && !note.Has("scene") && !note.Has("cue") && !note.Has("max")) continue;
                if (reason != null)
                {
                    var found = false;
                    foreach (var pair in note) if (pair.Key != "code" && pair.Key != "count" && Text.Str(pair.Value) == reason) found = true;
                    if (!found) continue;
                }
                total += (long)note["count"];
            }
            return total;
        }

        private static Obj Frame(long t, long ft) { return null; }

        // ------------------------------------------------------------------------------------------------ performance

        [Fact]
        public void Perf_writes_the_canonical_bytes_of_one_scene_with_both_metrics()
        {
            var folder = Env.Scratch("perf");
            var capture = new PerfCapture();
            var config = Config(folder).Set("metrics", L("drawCalls", "memoryBytes")).Set("name", "My\u0001 Game").Set("engine", "Unity 6").Set("hardware", "\u0002")
                .Set("budget", new Obj().Set("default", new Obj().Set("minFps", 30L)));
            Assert.Empty(capture.Start(config));
            Assert.True(capture.Frame(1000, 16000, 10, 2000));
            Assert.True(capture.Frame(17000, 16000, 11, 2100));
            Assert.True(capture.Frame(33000, 40000, 12, 2200));
            var summary = capture.Stop();
            Assert.Equal(Session.Stopped, summary.State);
            Assert.Empty(summary.Notes);
            Assert.Equal(3, capture.FramesWritten);
            Assert.Equal(new[] { folder + "/s-001.perf-capture.json" }, summary.Files.ToArray());
            var expected = new Obj().Set("x-exporter", Exporter.Signature()).Set("capture", new Obj().Set("name", "My Game").Set("engine", "Unity 6"))
                .Set("scenes", L("session")).Set("metrics", L("drawCalls", "memoryBytes"))
                .Set("budget", new Obj().Set("default", new Obj().Set("minFps", 30L)))
                .Set("frames", L(L(1000L, 16000L, 10L, 2000L), L(17000L, 16000L, 11L, 2100L), L(33000L, 40000L, 12L, 2200L)));
            AssertFile(folder, "s-001.perf-capture.json", "performance_budget", expected);
            Assert.Empty(Names(folder, "*.shipcheck-spool"));
            Directory.Delete(folder, true);
        }

        [Fact]
        public void Perf_with_one_metric_keeps_only_that_column_and_a_memory_first_order()
        {
            var folder = Env.Scratch("perf");
            var capture = new PerfCapture();
            Assert.Empty(capture.Start(Config(folder).Set("metrics", L("memoryBytes")).Set("signature", "")));
            Assert.True(capture.Frame(1, 2, 999, 5000));
            Assert.True(capture.Frame(3, 2, 999, 5001));
            capture.Stop();
            AssertFile(folder, "s-001.perf-capture.json", "performance_budget", new Obj().Set("scenes", L("session")).Set("metrics", L("memoryBytes")).Set("frames", L(L(1L, 2L, 5000L), L(3L, 2L, 5001L))));
            Directory.Delete(folder, true);

            var plain = Env.Scratch("perf");
            var bare = new PerfCapture();
            Assert.Empty(bare.Start(Config(plain)));
            Assert.True(bare.Frame(1, 2, 0, 0));
            bare.Stop();
            AssertFile(plain, "s-001.perf-capture.json", "performance_budget", new Obj().Set("x-exporter", Exporter.Signature()).Set("scenes", L("session")).Set("frames", L(L(1L, 2L))));
            Directory.Delete(plain, true);
        }

        [Fact]
        public void Perf_drops_a_row_the_format_would_refuse_and_counts_it()
        {
            var folder = Env.Scratch("perf");
            var capture = new PerfCapture();
            Assert.Empty(capture.Start(Config(folder).Set("metrics", L("drawCalls", "memoryBytes"))));
            Assert.False(capture.Frame(-1, 10, 1, 1));
            Assert.False(capture.Frame(Check.MaxSafe + 1, 10, 1, 1));
            Assert.True(capture.Frame(1000, 10, 1, 1));
            Assert.False(capture.Frame(1000, 10, 1, 1));
            Assert.False(capture.Frame(900, 10, 1, 1));
            Assert.False(capture.Frame(2000, 0, 1, 1));
            Assert.False(capture.Frame(2000, PerformanceBudget.MaxFt + 1, 1, 1));
            Assert.False(capture.Frame(2000, 10, -1, 1));
            Assert.False(capture.Frame(2000, 10, 100000001, 1));
            Assert.False(capture.Frame(2000, 10, 1, -1));
            Assert.False(capture.Frame(2000, 10, 1, 1099511627776L));
            var summary = capture.Stop();
            Assert.Equal(2, Count(summary, "exporter.frame_dropped", "time_range"));
            Assert.Equal(2, Count(summary, "exporter.frame_dropped", "time_order"));
            Assert.Equal(2, Count(summary, "exporter.frame_dropped", "frame_time"));
            Assert.Equal(4, Count(summary, "exporter.frame_dropped", "metric_range"));
            Assert.Equal(1, capture.FramesWritten);
            Directory.Delete(folder, true);
        }

        [Fact]
        public void Perf_scenes_write_markers_and_each_continuation_starts_with_the_scene_it_is_in()
        {
            var folder = Env.Scratch("perf");
            var capture = new PerfCapture();
            var table = new Obj().Set("res://menu.tscn", "menu").Set("res://level.tscn", "level");
            Assert.Empty(capture.Start(Config(folder).Set("scenes", table).Set("max_frames", 2L)));
            Assert.True(capture.Scene(500, "res://menu.tscn"));
            Assert.True(capture.Frame(1000, 10, 0, 0));
            Assert.True(capture.Frame(2000, 10, 0, 0));
            Assert.True(capture.Scene(2500, "res://level.tscn"));
            Assert.True(capture.Frame(3000, 10, 0, 0));
            Assert.True(capture.Frame(4000, 10, 0, 0));
            Assert.True(capture.Frame(5000, 10, 0, 0));
            var summary = capture.Stop();
            Assert.Equal(3, summary.Files.Count);
            Func<long, Obj> model = null;
            var sign = Exporter.Signature();
            AssertFile(folder, "s-001.perf-capture.json", "performance_budget", new Obj().Set("x-exporter", sign).Set("scenes", L("menu", "level"))
                .Set("markers", L(L(500L, 0L), L(2500L, 1L))).Set("frames", L(L(1000L, 10L), L(2000L, 10L))));
            AssertFile(folder, "s-002.perf-capture.json", "performance_budget", new Obj().Set("x-exporter", sign).Set("scenes", L("menu", "level"))
                .Set("markers", L(L(3000L, 1L))).Set("frames", L(L(3000L, 10L), L(4000L, 10L))));
            AssertFile(folder, "s-003.perf-capture.json", "performance_budget", new Obj().Set("x-exporter", sign).Set("scenes", L("menu", "level"))
                .Set("markers", L(L(5000L, 1L))).Set("frames", L(L(5000L, 10L))));
            Assert.Null(model);
            Directory.Delete(folder, true);
        }

        [Fact]
        public void Perf_counts_a_scene_that_is_not_in_the_table_once_and_a_marker_that_goes_back()
        {
            var folder = Env.Scratch("perf");
            var capture = new PerfCapture();
            var table = new Obj().Set("a", "one").Set("b", "two");
            Assert.Empty(capture.Start(Config(folder).Set("scenes", table)));
            Assert.False(capture.Scene(10, "unknown"));
            Assert.False(capture.Scene(20, "unknown"));
            Assert.True(capture.Scene(100, "a"));
            Assert.False(capture.Scene(50, "b"));
            Assert.False(capture.Scene(-1, "b"));
            var summary = capture.Stop();
            Assert.Equal(1, Count(summary, "exporter.scene_unmapped"));
            Assert.Equal(2, Count(summary, "exporter.marker_dropped", "time_order"));
            Assert.Equal(1, Count(summary, "exporter.segment_empty"));
            Assert.Empty(summary.Files);
            Directory.Delete(folder, true);
        }

        [Fact]
        public void Perf_stops_taking_markers_at_the_cap_of_the_format()
        {
            var folder = Env.Scratch("perf");
            var capture = new PerfCapture();
            Assert.Empty(capture.Start(Config(folder).Set("scenes", new Obj().Set("a", "one").Set("b", "two"))));
            for (var i = 0; i < PerformanceBudget.MaxMarkers; i++) Assert.True(capture.Scene(i, i % 2 == 0 ? "a" : "b"));
            Assert.False(capture.Scene(PerformanceBudget.MaxMarkers, "a"));
            Assert.Equal(1, Count(capture.Stop(), "exporter.marker_dropped", "limit"));
            Directory.Delete(folder, true);
        }

        [Fact]
        public void Perf_never_writes_a_file_of_two_scenes_that_has_no_marker()
        {
            var folder = Env.Scratch("perf");
            var capture = new PerfCapture();
            Assert.Empty(capture.Start(Config(folder).Set("scenes", new Obj().Set("a", "one").Set("b", "two"))));
            Assert.True(capture.Frame(1, 10, 0, 0));
            Assert.True(capture.Frame(2, 10, 0, 0));
            var summary = capture.Stop();
            Assert.Empty(summary.Files);
            Assert.Equal(2, Count(summary, "exporter.frame_dropped", "no_scene"));
            Assert.Equal(0, capture.FramesWritten);
            Assert.Empty(Names(folder, "*"));
            Directory.Delete(folder, true);
        }

        [Fact]
        public void Perf_frames_before_the_first_marker_are_written_unscoped()
        {
            var folder = Env.Scratch("perf");
            var capture = new PerfCapture();
            Assert.Empty(capture.Start(Config(folder).Set("scenes", new Obj().Set("a", "one").Set("b", "two"))));
            Assert.True(capture.Frame(1, 10, 0, 0));
            Assert.True(capture.Scene(5, "b"));
            Assert.True(capture.Frame(10, 10, 0, 0));
            capture.Stop();
            AssertFile(folder, "s-001.perf-capture.json", "performance_budget", new Obj().Set("x-exporter", Exporter.Signature()).Set("scenes", L("one", "two"))
                .Set("markers", L(L(5L, 1L))).Set("frames", L(L(1L, 10L), L(10L, 10L))));
            Directory.Delete(folder, true);
        }

        [Fact]
        public void Perf_stops_writing_after_the_files_the_backend_judges_and_says_so()
        {
            var folder = Env.Scratch("perf");
            var capture = new PerfCapture();
            Assert.Empty(capture.Start(Config(folder).Set("max_frames", 1L).Set("max_segments", 2L)));
            Assert.True(capture.Frame(1000, 10, 0, 0));
            Assert.True(capture.Frame(2000, 10, 0, 0));
            Assert.False(capture.Frame(3000, 10, 0, 0));
            Assert.False(capture.Frame(4000, 10, 0, 0));
            var summary = capture.Stop();
            Assert.Equal(Session.Exhausted, summary.State);
            Assert.Equal(2, summary.Files.Count);
            Assert.Equal(1, Count(summary, "exporter.segments_exhausted"));
            Assert.True(summary.Ignored >= 2);
            Assert.Empty(Names(folder, "*.shipcheck-spool"));
            Directory.Delete(folder, true);
        }

        [Fact]
        public void Perf_ignores_rows_when_it_is_not_running_and_stops_twice_safely()
        {
            var folder = Env.Scratch("perf");
            var capture = new PerfCapture();
            Assert.False(capture.Frame(1, 1, 0, 0));
            Assert.False(capture.Scene(1, "a"));
            Assert.Equal(1, capture.Session.Ignored);
            Assert.Equal(Session.Idle, capture.Stop().State);
            Assert.Empty(capture.Start(Config(folder)));
            Assert.True(capture.Frame(1, 1, 0, 0));
            capture.Stop();
            Assert.False(capture.Frame(2, 1, 0, 0));
            Assert.Equal(Session.Stopped, capture.Stop().State);
            Assert.Single(Names(folder, "*.json"));
            Directory.Delete(folder, true);
        }

        [Fact]
        public void Perf_refuses_a_start_it_cannot_honour_and_stays_idle()
        {
            var folder = Env.Scratch("perf");
            var capture = new PerfCapture();
            Assert.Equal("exporter.capture_not_requested", capture.Start(new Obj())[0]["code"]);
            Assert.Equal("exporter.capture_release_blocked", capture.Start(Config(folder).Set("debug_build", false))[0]["code"]);
            Assert.Equal("max_frames", capture.Start(Config(folder).Set("max_frames", 0L))[0]["key"]);
            Assert.Equal("max_frames", capture.Start(Config(folder).Set("max_frames", Rollover.Frames + 1L))[0]["key"]);
            Assert.Equal("max_frames", capture.Start(Config(folder).Set("max_frames", "9"))[0]["key"]);
            Assert.Equal("metrics", capture.Start(Config(folder).Set("metrics", "drawCalls"))[0]["key"]);
            Assert.Equal("scenes", capture.Start(Config(folder).Set("scenes", L()))[0]["key"]);
            Assert.Equal("budget", capture.Start(Config(folder).Set("budget", L()))[0]["key"]);
            Assert.Equal("exporter.scene_id_invalid", capture.Start(Config(folder).Set("scenes", new Obj().Set("a", "Bad Scene")))[0]["code"]);
            Assert.Equal("exporter.scene_id_invalid", capture.Start(Config(folder).Set("scenes", new Obj().Set("a", 5L)))[0]["code"]);
            Assert.Equal("exporter.model_invalid", capture.Start(Config(folder).Set("metrics", L("fps")))[0]["code"]);
            Assert.Equal("exporter.model_invalid", capture.Start(Config(folder).Set("budget", new Obj().Set("default", new Obj().Set("minFps", 0L))))[0]["code"]);
            Assert.Equal(Session.Idle, capture.Session.State);
            Assert.Empty(capture.Start(Config(folder)));
            Assert.Equal("exporter.capture_already_running", capture.Start(Config(folder))[0]["code"]);
            Assert.Equal(Session.Running, capture.Session.State);
            capture.Stop();
            Assert.Empty(Names(folder, "*.json"));
            Directory.Delete(folder, true);
        }

        [Fact]
        public void Perf_start_fails_cleanly_when_the_spool_file_cannot_be_created()
        {
            var folder = Env.Scratch("perf");
            Directory.CreateDirectory(folder + "/s.perf" + Spool.Suffix);
            var problems = new PerfCapture().Start(Config(folder));
            Assert.Equal("exporter.spool_failed", problems[0]["code"]);
            Assert.Equal("open", problems[0]["step"]);
            Directory.Delete(folder, true);
        }

        [Fact]
        public void Perf_session_far_over_the_caps_keeps_every_file_in_its_limits_and_its_memory_bounded()
        {
            var folder = Env.Scratch("perf");
            var capture = new PerfCapture();
            Assert.Empty(capture.Start(Config(folder).Set("metrics", L("drawCalls", "memoryBytes")).Set("max_segments", 40L)));
            var baseline = GC.GetTotalMemory(true);
            long peak = 0, firstHalfPeak = 0, secondHalfPeak = 0;
            const int total = 1500000;
            for (var i = 1; i <= total; i++)
            {
                Assert.True(capture.Frame(i * 16667L, 16667, 1200 + i % 50, 600000000L + i));
                // E10 (CI run 50805245762): GetTotalMemory(false) counted garbage not yet collected, so the number
                // followed the runner's GC budget. true collects first: only what the capture keeps alive is measured.
                if (i % 50000 == 0)
                {
                    var live = GC.GetTotalMemory(true) - baseline;
                    peak = Math.Max(peak, live);
                    if (i <= total / 2) firstHalfPeak = Math.Max(firstHalfPeak, live); else secondHalfPeak = Math.Max(secondHalfPeak, live);
                }
            }
            var summary = capture.Stop();
            Assert.Equal(total, capture.FramesWritten);
            Assert.Equal(Session.Stopped, summary.State);
            Assert.InRange(summary.Files.Count, 7, 40);
            Assert.True(peak < 96L * 1024 * 1024, "peak memory above the baseline: " + peak);
            // E12: the limit above is far from what a leak of a few bytes per row reaches. Rows are spooled and flushed, so the
            // live heap is flat: the second half of the session (750000 rows) may not retain more than the first half did.
            // The live heap measured about 10 KB with a spread under 1 KB; 256 KiB is far above that noise and below half a byte per row over that half.
            Assert.True(secondHalfPeak - firstHalfPeak < 256L * 1024,
                "live heap grew with the rows: first half " + firstHalfPeak + ", second half " + secondHalfPeak);
            long rows = 0;
            foreach (var path in summary.Files)
            {
                var info = new FileInfo(path);
                Assert.True(info.Length <= Sink.MaxBytes, path + " is " + info.Length + " bytes");
                var parsed = Model.FromJson(File.ReadAllText(path));
                Assert.True(parsed.Ok);
                Assert.Empty(PerformanceBudget.Validate(parsed.Value));
                rows += ((List<object>)((Obj)parsed.Value)["frames"]).Count;
            }
            Assert.Equal(total, rows);
            Directory.Delete(folder, true);
        }

        // ------------------------------------------------------------------------------------------------ stability

        private static Obj Memory(string id = "mem")
        {
            return new Obj().Set("id", id).Set("kind", "memory").Set("unit", "bytes");
        }

        private static Obj Resource(string id, string kind, string unit, params object[] samples)
        {
            var resource = new Obj().Set("id", id).Set("kind", kind).Set("unit", unit);
            resource["samples"] = new List<object>(samples);
            return resource;
        }

        [Fact]
        public void Stability_writes_the_canonical_bytes_and_the_timer_never_catches_up()
        {
            var folder = Env.Scratch("stab");
            var capture = new StabilityCapture();
            var resources = L(Memory().Set("maxGrowthPerMinute", 100L), new Obj().Set("id", "nodes").Set("kind", "objects").Set("unit", "count"));
            Assert.Empty(capture.Start(Config(folder).Set("resources", resources).Set("warmup_ms", 5000L).Set("name", "G")));
            Assert.True(capture.TickDue(0));
            Assert.True(capture.Sample(0, 0, 100));
            Assert.True(capture.Sample(1, 0, 7));
            Assert.False(capture.TickDue(500));
            Assert.True(capture.TickDue(1000));
            Assert.True(capture.Sample(0, 1000, 110));
            Assert.True(capture.Sample(1, 1000, 8));
            Assert.True(capture.TickDue(10000));
            Assert.False(capture.TickDue(10500));
            Assert.True(capture.Sample(0, 10000, 120));
            capture.Stop();
            Assert.Equal(5, capture.SamplesWritten);
            var expected = new Obj().Set("x-exporter", Exporter.Signature()).Set("session", new Obj().Set("name", "G").Set("warmupMs", 5000L)).Set("resources", L(
                Resource("mem", "memory", "bytes", L(0L, 100L), L(1000L, 110L), L(10000L, 120L)).Set("maxGrowthPerMinute", 100L),
                Resource("nodes", "objects", "count", L(0L, 7L), L(1000L, 8L))));
            AssertFile(folder, "s-001.session-stability.json", "session_stability", expected);
            Assert.False(capture.TickDue(20000));
            Directory.Delete(folder, true);
        }

        [Fact]
        public void Stability_with_no_label_and_no_warmup_has_no_session_member()
        {
            var folder = Env.Scratch("stab");
            var capture = new StabilityCapture();
            Assert.Empty(capture.Start(Config(folder).Set("resources", L(Memory())).Set("signature", "")));
            Assert.True(capture.Sample(0, 0, 1));
            capture.Stop();
            AssertFile(folder, "s-001.session-stability.json", "session_stability", new Obj().Set("resources", L(Resource("mem", "memory", "bytes", L(0L, 1L)))));
            Directory.Delete(folder, true);
        }

        [Fact]
        public void Stability_drops_a_sample_the_format_would_refuse_and_counts_it()
        {
            var folder = Env.Scratch("stab");
            var capture = new StabilityCapture();
            Assert.Empty(capture.Start(Config(folder).Set("resources", L(Memory()))));
            Assert.False(capture.Sample(5, 1, 1));
            Assert.False(capture.Sample(-1, 1, 1));
            Assert.False(capture.Sample(0, -1, 1));
            Assert.False(capture.Sample(0, SessionStability.MaxT + 1, 1));
            Assert.True(capture.Sample(0, 100, 1));
            Assert.False(capture.Sample(0, 100, 1));
            Assert.False(capture.Sample(0, 50, 1));
            Assert.False(capture.Sample(0, 200, -1));
            Assert.False(capture.Sample(0, 200, Check.MaxSafe + 1));
            var summary = capture.Stop();
            Assert.Equal(2, Count(summary, "exporter.sample_dropped", "unknown_resource"));
            Assert.Equal(2, Count(summary, "exporter.sample_dropped", "time_range"));
            Assert.Equal(2, Count(summary, "exporter.sample_dropped", "time_order"));
            Assert.Equal(2, Count(summary, "exporter.sample_dropped", "value_range"));
            Directory.Delete(folder, true);
        }

        [Fact]
        public void Stability_rolls_over_by_the_resource_cap_and_each_continuation_declares_a_warmup_of_zero()
        {
            var folder = Env.Scratch("stab");
            var capture = new StabilityCapture();
            Assert.Empty(capture.Start(Config(folder).Set("resources", L(Memory())).Set("warmup_ms", 5000L).Set("max_samples", 2L)));
            for (long t = 1; t <= 7; t++) capture.Sample(0, t, t * 10);
            var summary = capture.Stop();
            Assert.Equal(Session.Exhausted, summary.State);
            Assert.Equal(3, summary.Files.Count);
            Assert.Equal(1, Count(summary, "exporter.segments_exhausted"));
            var sign = Exporter.Signature();
            AssertFile(folder, "s-001.session-stability.json", "session_stability", new Obj().Set("x-exporter", sign).Set("session", new Obj().Set("warmupMs", 5000L))
                .Set("resources", L(Resource("mem", "memory", "bytes", L(1L, 10L), L(2L, 20L)))));
            AssertFile(folder, "s-002.session-stability.json", "session_stability", new Obj().Set("x-exporter", sign).Set("session", new Obj().Set("warmupMs", 0L))
                .Set("resources", L(Resource("mem", "memory", "bytes", L(3L, 30L), L(4L, 40L)))));
            AssertFile(folder, "s-003.session-stability.json", "session_stability", new Obj().Set("x-exporter", sign).Set("session", new Obj().Set("warmupMs", 0L))
                .Set("resources", L(Resource("mem", "memory", "bytes", L(5L, 50L), L(6L, 60L)))));
            Directory.Delete(folder, true);
        }

        [Fact]
        public void Stability_rolls_over_by_the_file_cap_across_resources_and_keeps_an_empty_list_for_a_resource_with_no_sample()
        {
            var folder = Env.Scratch("stab");
            var capture = new StabilityCapture();
            var resources = L(Memory(), new Obj().Set("id", "nodes").Set("kind", "objects").Set("unit", "count"));
            Assert.Empty(capture.Start(Config(folder).Set("resources", resources).Set("max_file_samples", 3L).Set("signature", "")));
            Assert.True(capture.Sample(0, 1, 1));
            Assert.True(capture.Sample(0, 2, 2));
            Assert.True(capture.Sample(0, 3, 3));
            Assert.True(capture.Sample(1, 1, 9));
            capture.Stop();
            AssertFile(folder, "s-001.session-stability.json", "session_stability", new Obj().Set("resources", L(
                Resource("mem", "memory", "bytes", L(1L, 1L), L(2L, 2L), L(3L, 3L)), Resource("nodes", "objects", "count"))));
            AssertFile(folder, "s-002.session-stability.json", "session_stability", new Obj().Set("session", new Obj().Set("warmupMs", 0L)).Set("resources", L(
                Resource("mem", "memory", "bytes"), Resource("nodes", "objects", "count", L(1L, 9L)))));
            Directory.Delete(folder, true);
        }

        [Fact]
        public void Stability_refuses_a_start_it_cannot_honour_and_ignores_rows_when_idle()
        {
            var folder = Env.Scratch("stab");
            var capture = new StabilityCapture();
            Assert.False(capture.Sample(0, 1, 1));
            Assert.False(capture.TickDue(0));
            Assert.Equal("resources", capture.Start(Config(folder).Set("resources", "x"))[0]["key"]);
            foreach (var key in new[] { "interval_ms", "max_samples", "max_file_samples" })
            {
                Assert.Equal(key, capture.Start(Config(folder).Set("resources", L(Memory())).Set(key, 0L))[0]["key"]);
                Assert.Equal(key, capture.Start(Config(folder).Set("resources", L(Memory())).Set(key, 100000000L))[0]["key"]);
                Assert.Equal(key, capture.Start(Config(folder).Set("resources", L(Memory())).Set(key, "x"))[0]["key"]);
            }
            Assert.Equal("exporter.model_invalid", capture.Start(Config(folder).Set("resources", L()))[0]["code"]);
            Assert.Equal("exporter.model_invalid", capture.Start(Config(folder).Set("resources", L(new Obj().Set("id", "m").Set("kind", "memory").Set("unit", "count"))))[0]["code"]);
            Assert.Equal("exporter.model_invalid", capture.Start(Config(folder).Set("resources", L(Memory(), Memory())))[0]["code"]);
            Assert.Equal(Session.Idle, capture.Session.State);
            Assert.Empty(capture.Start(Config(folder).Set("resources", L(Memory()))));
            capture.Stop();
            Assert.Equal(1, Count(capture.Session.Summarize(), "exporter.segment_empty"));
            Assert.Empty(Names(folder, "*.json"));
            Directory.Delete(folder, true);
        }

        [Fact]
        public void Stability_start_fails_cleanly_when_a_spool_file_cannot_be_created()
        {
            var folder = Env.Scratch("stab");
            Directory.CreateDirectory(folder + "/s.stab_nodes" + Spool.Suffix);
            var resources = L(Memory(), new Obj().Set("id", "nodes").Set("kind", "objects").Set("unit", "count"));
            var problems = new StabilityCapture().Start(Config(folder).Set("resources", resources));
            Assert.Equal("exporter.spool_failed", problems[0]["code"]);
            Assert.NotEqual(0L, problems[0]["error"]);
            Assert.False(File.Exists(folder + "/s.stab_mem" + Spool.Suffix));
            Directory.Delete(folder, true);
        }

        [Fact]
        public void Stability_session_far_over_the_caps_stays_inside_the_limits_of_the_format()
        {
            var folder = Env.Scratch("stab");
            var capture = new StabilityCapture();
            var resources = L(Memory(), new Obj().Set("id", "nodes").Set("kind", "objects").Set("unit", "count"));
            Assert.Empty(capture.Start(Config(folder).Set("resources", resources).Set("max_segments", 6L)));
            for (long i = 1; i <= 400000; i++)
            {
                capture.Sample(0, i * 1000, 500000000 + i);
                capture.Sample(1, i * 1000, i % 100);
            }
            var summary = capture.Stop();
            Assert.True(capture.SamplesWritten > 0 && capture.SamplesWritten < 800000);
            Assert.Equal(6, summary.Files.Count);
            foreach (var path in summary.Files)
            {
                Assert.True(new FileInfo(path).Length <= Sink.MaxBytes);
                var model = Model.FromJson(File.ReadAllText(path));
                Assert.Empty(SessionStability.Validate(model.Value));
            }
            Directory.Delete(folder, true);
        }

        // ------------------------------------------------------------------------------------------------ input

        private static List<object> Pad()
        {
            return L(new Obj().Set("id", "pad").Set("kind", "gamepad").Set("controls", L(
                new Obj().Set("name", "lx").Set("type", "axis"), new Obj().Set("name", "fire").Set("type", "button"), new Obj().Set("name", "lt").Set("type", "trigger"))));
        }

        [Fact]
        public void Input_seeds_every_control_writes_changes_only_and_writes_the_applied_series()
        {
            var folder = Env.Scratch("input");
            var capture = new InputCapture();
            var config = Config(folder).Set("devices", Pad()).Set("applied", L(L(0L, 0L))).Set("name", "Pad test").Set("profile", "p");
            Assert.Empty(capture.Start(config));
            Assert.True(capture.Event(1000, 0, 0, 500000));
            Assert.False(capture.Event(1000, 0, 0, 500000));
            Assert.True(capture.Event(2000, 0, 1, 1000000));
            Assert.True(capture.Applied(1500, 0, 0, 250000));
            Assert.False(capture.Applied(1500, 0, 1, 1000000));
            Assert.False(capture.Event(1500, 0, 0, 1));
            Assert.False(capture.Event(3000, 0, 0, 1000001));
            Assert.False(capture.Event(3000, 0, 1, 500000));
            Assert.False(capture.Event(3000, 0, 2, -1));
            Assert.False(capture.Event(3000, 3, 0, 1));
            Assert.False(capture.Event(3000, 0, 7, 1));
            Assert.False(capture.Event(-5, 0, 0, 1));
            var summary = capture.Stop();
            Assert.Equal(1, capture.Unchanged);
            Assert.Equal(1, Count(summary, "exporter.event_dropped", "not_mapped"));
            Assert.Equal(1, Count(summary, "exporter.event_dropped", "time_order"));
            Assert.Equal(1, Count(summary, "exporter.event_dropped", "time_range"));
            Assert.Equal(3, Count(summary, "exporter.event_dropped", "value_range"));
            Assert.Equal(2, Count(summary, "exporter.event_dropped", "unknown_control"));
            var expected = new Obj().Set("x-exporter", Exporter.Signature()).Set("recording", new Obj().Set("name", "Pad test").Set("profile", "p")).Set("devices", Pad())
                .Set("events", L(L(1000L, 0L, 0L, 0L), L(1000L, 0L, 1L, 0L), L(1000L, 0L, 2L, 0L), L(1000L, 0L, 0L, 500000L), L(2000L, 0L, 1L, 1000000L)))
                .Set("applied", L(L(1000L, 0L, 0L, 0L), L(1500L, 0L, 0L, 250000L)));
            AssertFile(folder, "s-001.input-sequence.json", "input_sequence", expected);
            Directory.Delete(folder, true);
        }

        [Fact]
        public void Input_without_an_applied_mapping_writes_no_applied_member()
        {
            var folder = Env.Scratch("input");
            var capture = new InputCapture();
            Assert.Empty(capture.Start(Config(folder).Set("devices", Pad()).Set("signature", "")));
            Assert.True(capture.Begin(10));
            Assert.False(capture.Begin(20));
            Assert.True(capture.Event(10, 0, 2, 1000000));
            capture.Stop();
            AssertFile(folder, "s-001.input-sequence.json", "input_sequence", new Obj().Set("devices", Pad())
                .Set("events", L(L(10L, 0L, 0L, 0L), L(10L, 0L, 1L, 0L), L(10L, 0L, 2L, 0L), L(10L, 0L, 2L, 1000000L))));
            Directory.Delete(folder, true);
        }

        [Fact]
        public void Input_begin_refuses_a_time_out_of_range_and_does_nothing_when_idle()
        {
            var folder = Env.Scratch("input");
            var capture = new InputCapture();
            Assert.False(capture.Begin(1));
            Assert.False(capture.Event(1, 0, 0, 1));
            Assert.Empty(capture.Start(Config(folder).Set("devices", Pad())));
            Assert.False(capture.Begin(-1));
            Assert.False(capture.Begin(Check.MaxSafe + 1));
            Assert.Equal(2, Count(capture.Session.Summarize(), "exporter.event_dropped", "time_range"));
            capture.Stop();
            Assert.Empty(Names(folder, "*.json"));
            Directory.Delete(folder, true);
        }

        [Fact]
        public void Input_rolls_over_with_the_values_in_force_so_that_each_file_stands_alone()
        {
            var folder = Env.Scratch("input");
            var capture = new InputCapture();
            Assert.Empty(capture.Start(Config(folder).Set("devices", Pad()).Set("applied", L(L(0L, 0L))).Set("max_rows", 5L).Set("signature", "")));
            Assert.True(capture.Event(1000, 0, 0, 500000));
            Assert.True(capture.Event(2000, 0, 1, 1000000));
            capture.Stop();
            AssertFile(folder, "s-001.input-sequence.json", "input_sequence", new Obj().Set("devices", Pad())
                .Set("events", L(L(1000L, 0L, 0L, 0L), L(1000L, 0L, 1L, 0L), L(1000L, 0L, 2L, 0L), L(1000L, 0L, 0L, 500000L)))
                .Set("applied", L(L(1000L, 0L, 0L, 0L))));
            AssertFile(folder, "s-002.input-sequence.json", "input_sequence", new Obj().Set("devices", Pad())
                .Set("events", L(L(2000L, 0L, 0L, 500000L), L(2000L, 0L, 1L, 0L), L(2000L, 0L, 2L, 0L), L(2000L, 0L, 1L, 1000000L)))
                .Set("applied", L(L(2000L, 0L, 0L, 0L))));
            Directory.Delete(folder, true);
        }

        [Fact]
        public void Input_stops_at_the_number_of_files_the_backend_judges()
        {
            var folder = Env.Scratch("input");
            var capture = new InputCapture();
            Assert.Empty(capture.Start(Config(folder).Set("devices", Pad()).Set("max_rows", 3L).Set("max_segments", 2L)));
            long value = 0;
            var taken = 0;
            for (long t = 1; t <= 10; t++)
            {
                value += 1000;
                if (capture.Event(t, 0, 0, value)) taken++;
            }
            var summary = capture.Stop();
            Assert.Equal(Session.Exhausted, summary.State);
            Assert.Equal(2, summary.Files.Count);
            Assert.True(summary.Ignored > 0);
            Assert.True(taken >= 1);
            Assert.Equal(1, Count(summary, "exporter.segments_exhausted"));
            Assert.Empty(Names(folder, "*.shipcheck-spool"));
            Directory.Delete(folder, true);
        }

        [Fact]
        public void Input_refuses_a_start_it_cannot_honour()
        {
            var folder = Env.Scratch("input");
            var capture = new InputCapture();
            Assert.Equal("devices", capture.Start(Config(folder).Set("devices", "x"))[0]["key"]);
            Assert.Equal("devices", capture.Start(Config(folder).Set("devices", L("x")))[0]["key"]);
            Assert.Equal("devices", capture.Start(Config(folder).Set("devices", L(new Obj().Set("id", "p"))))[0]["key"]);
            Assert.Equal("devices", capture.Start(Config(folder).Set("devices", L(new Obj().Set("controls", L("x")))))[0]["key"]);
            Assert.Equal("devices", capture.Start(Config(folder).Set("devices", L(new Obj().Set("controls", L(new Obj().Set("name", "a"))))))[0]["key"]);
            Assert.Equal("applied", capture.Start(Config(folder).Set("devices", Pad()).Set("applied", "x"))[0]["key"]);
            foreach (var bad in new object[] { L(L(0L)), L(L(5L, 0L)), L(L(0L, 9L)), L(L(0L, -1L)), L(L("a", 0L)), L("x") })
            {
                Assert.Equal("applied", capture.Start(Config(folder).Set("devices", Pad()).Set("applied", bad))[0]["key"]);
            }
            Assert.Equal("max_rows", capture.Start(Config(folder).Set("devices", Pad()).Set("max_rows", 0L))[0]["key"]);
            Assert.Equal("max_rows", capture.Start(Config(folder).Set("devices", Pad()).Set("max_rows", Rollover.InputRows + 1L))[0]["key"]);
            Assert.Equal("exporter.model_invalid", capture.Start(Config(folder).Set("devices", L()))[0]["code"]);
            Assert.Equal(Session.Idle, capture.Session.State);
            Assert.Empty(capture.Start(Config(folder).Set("devices", Pad())));
            Assert.Equal(0, capture.Stop().Files.Count);
            Directory.Delete(folder, true);
        }

        [Fact]
        public void Input_start_fails_cleanly_when_a_spool_file_cannot_be_created()
        {
            var folder = Env.Scratch("input");
            Directory.CreateDirectory(folder + "/s.input_ap" + Spool.Suffix);
            var problems = new InputCapture().Start(Config(folder).Set("devices", Pad()).Set("applied", L(L(0L, 0L))));
            Assert.Equal("exporter.spool_failed", problems[0]["code"]);
            Assert.False(File.Exists(folder + "/s.input_ev" + Spool.Suffix));
            Directory.Delete(folder, true);
        }

        [Fact]
        public void Input_session_far_over_the_caps_stays_inside_the_limits_of_the_format()
        {
            var folder = Env.Scratch("input");
            var capture = new InputCapture();
            Assert.Empty(capture.Start(Config(folder).Set("devices", Pad()).Set("applied", L(L(0L, 0L))).Set("max_segments", 6L)));
            for (long i = 1; i <= 1200000; i++) capture.Event(i, 0, 0, (i % 2000) * 1000 - 999000);
            var summary = capture.Stop();
            Assert.InRange(summary.Files.Count, 3, 6);
            foreach (var path in summary.Files)
            {
                Assert.True(new FileInfo(path).Length <= Sink.MaxBytes);
                // `v` is written as a decimal (-0.998), so the file is read back by the plain parser, not the millionths model.
                var parsed = Model.FromJson(File.ReadAllText(path));
                Assert.True(parsed.Ok);
                var model = (Obj)parsed.Value;
                Assert.True(((List<object>)model["events"]).Count + ((List<object>)model["applied"]).Count <= 500000);
            }
            Directory.Delete(folder, true);
        }

        // ------------------------------------------------------------------------------------------------ audio

        private static List<object> Cues()
        {
            return L(new Obj().Set("id", "hit").Set("role", "gameplay").Set("alternatives", L("flash")).Set("directional", true).Set("windowMs", 100L),
                new Obj().Set("id", "ambient").Set("role", "flavor").Set("alternatives", L()));
        }

        private static Obj Audio(string folder)
        {
            return Config(folder).Set("cues", Cues()).Set("visuals", L("flash", "caption")).Set("window_ms", 100L);
        }

        /// <summary>E54: from now on the spool in `field` cannot be read (Linux: /proc/self/mem), with the rows it says it holds.</summary>
        private static void Unreadable(object capture, string field)
        {
            var spool = (Spool)capture.GetType().GetField(field, BindingFlags.Instance | BindingFlags.NonPublic).GetValue(capture);
            var rows = spool.Rows;
            Assert.True(spool.Open("/proc/self/mem", spool.Cols, 4));
            spool.Rows = rows;
        }

        private static void FailedRead(Summary summary)
        {
            Assert.Equal(Session.Failed, summary.State);
            Assert.Empty(summary.Files);
            var note = Assert.Single(summary.Notes, n => (string)n["code"] == "exporter.spool_failed");
            Assert.Equal("read", (string)note["step"]);
            Assert.NotEqual(0L, (long)note["error"]);
        }

        [Fact]
        public void E54_a_performance_spool_that_cannot_be_read_is_reported_with_its_error()
        {
            var capture = new PerfCapture();
            Assert.Empty(capture.Start(Config(Env.Scratch("unreadable"))));
            capture.Frame(1000, 1000, 0, 0);
            Unreadable(capture, "_spool");
            FailedRead(capture.Stop());
        }

        [Fact]
        public void E54_an_audio_spool_that_cannot_be_read_is_reported_with_its_error()
        {
            var capture = new AudioCapture();
            Assert.Empty(capture.Start(Audio(Env.Scratch("unreadable"))));
            Assert.True(capture.Visual(1000, "flash"));
            Assert.True(capture.Cue(2000, "ambient"));
            Unreadable(capture, "_audio");
            FailedRead(capture.Stop());
        }

        [Fact]
        public void E54_an_input_spool_that_cannot_be_read_is_reported_with_its_error()
        {
            var capture = new InputCapture();
            Assert.Empty(capture.Start(Config(Env.Scratch("unreadable")).Set("devices", Pad())));
            Assert.True(capture.Begin(0));
            Assert.True(capture.Event(1000, 0, 0, 500000));
            Unreadable(capture, "_events");
            FailedRead(capture.Stop());
        }

        [Fact]
        public void Audio_writes_the_canonical_bytes_of_both_arrays()
        {
            var folder = Env.Scratch("audio");
            var capture = new AudioCapture();
            Assert.Empty(capture.Start(Audio(folder).Set("name", "g").Set("build", "1.0")));
            Assert.True(capture.Cue(1000, "hit", 3));
            Assert.True(capture.Visual(1050, "flash", 3));
            Assert.True(capture.Cue(2000, "ambient"));
            Assert.True(capture.Visual(2100, "caption"));
            var summary = capture.Stop();
            Assert.Empty(summary.Notes);
            Assert.Equal(2, capture.AudioWritten);
            Assert.Equal(2, capture.VisualWritten);
            var expected = new Obj().Set("x-exporter", Exporter.Signature()).Set("log", new Obj().Set("name", "g").Set("build", "1.0"))
                .Set("cues", Cues()).Set("visuals", L("flash", "caption"))
                .Set("audioEvents", L(L(1000L, 0L, 3L), L(2000L, 1L, 0L))).Set("visualEvents", L(L(1050L, 0L, 3L), L(2100L, 1L, 0L)));
            AssertFile(folder, "s-001.audio-cues.json", "audio_cues", expected);
            Directory.Delete(folder, true);
        }

        [Fact]
        public void Audio_drops_a_row_the_format_would_refuse_and_never_edits_it()
        {
            var folder = Env.Scratch("audio");
            var capture = new AudioCapture();
            Assert.Empty(capture.Start(Audio(folder)));
            Assert.False(capture.Cue(1, "nope", 0));
            Assert.False(capture.Visual(1, "nope", 0));
            Assert.False(capture.Visual(1, "hit", 0));
            Assert.False(capture.Cue(-1, "ambient"));
            Assert.True(capture.Cue(100, "ambient"));
            Assert.False(capture.Cue(50, "ambient"));
            Assert.False(capture.Visual(1, "caption", 9));
            Assert.False(capture.Cue(200, "ambient", -1));
            Assert.False(capture.Cue(200, "hit", 0));
            Assert.False(capture.Cue(200, "ambient", 2));
            var summary = capture.Stop();
            Assert.Equal(1, Count(summary, "exporter.cue_event_dropped", "unknown_cue"));
            Assert.Equal(2, Count(summary, "exporter.cue_event_dropped", "unknown_visual"));
            Assert.Equal(1, Count(summary, "exporter.cue_event_dropped", "time_range"));
            Assert.Equal(1, Count(summary, "exporter.cue_event_dropped", "time_order"));
            Assert.Equal(2, Count(summary, "exporter.cue_event_dropped", "direction_range"));
            Assert.Equal(1, Count(summary, "exporter.direction_mismatch", "hit"));
            Assert.Equal(1, Count(summary, "exporter.direction_mismatch", "ambient"));
            Directory.Delete(folder, true);
        }

        [Fact]
        public void Audio_cuts_a_full_file_at_a_quiet_moment_without_saying_it_was_forced()
        {
            var folder = Env.Scratch("audio");
            var capture = new AudioCapture();
            Assert.Empty(capture.Start(Audio(folder).Set("max_audio", 4L).Set("signature", "")));
            Assert.True(capture.Cue(0, "ambient"));
            Assert.True(capture.Cue(10, "ambient"));
            Assert.True(capture.Cue(20, "ambient"));
            Assert.True(capture.Cue(50000, "ambient"));
            Assert.True(capture.Cue(300000, "ambient"));
            var summary = capture.Stop();
            Assert.Equal(2, summary.Files.Count);
            Assert.Equal(0, Count(summary, "exporter.rollover_forced"));
            var head = new Obj().Set("cues", Cues()).Set("visuals", L("flash", "caption"));
            AssertFile(folder, "s-001.audio-cues.json", "audio_cues", head.Copy().Set("audioEvents", L(L(0L, 1L, 0L), L(10L, 1L, 0L), L(20L, 1L, 0L), L(50000L, 1L, 0L))).Set("visualEvents", L()));
            AssertFile(folder, "s-002.audio-cues.json", "audio_cues", head.Copy().Set("audioEvents", L(L(300000L, 1L, 0L))).Set("visualEvents", L()));
            Directory.Delete(folder, true);
        }

        [Fact]
        public void Audio_forces_the_cut_at_a_cap_and_says_so_even_with_no_quiet_moment()
        {
            var folder = Env.Scratch("audio");
            var capture = new AudioCapture();
            Assert.Empty(capture.Start(Audio(folder).Set("max_audio", 2L).Set("max_visual", 1L)));
            Assert.True(capture.Cue(0, "ambient"));
            Assert.True(capture.Cue(10, "ambient"));
            Assert.True(capture.Cue(20, "ambient"));
            Assert.True(capture.Visual(30, "caption"));
            Assert.True(capture.Visual(40, "caption"));
            var summary = capture.Stop();
            Assert.Equal(3, summary.Files.Count);
            Assert.Equal(1, Count(summary, "exporter.rollover_forced", "audio_events"));
            Assert.Equal(1, Count(summary, "exporter.rollover_forced", "visual_events"));
            Directory.Delete(folder, true);
        }

        [Fact]
        public void Audio_stops_at_the_number_of_files_the_backend_judges()
        {
            var folder = Env.Scratch("audio");
            var capture = new AudioCapture();
            Assert.Empty(capture.Start(Audio(folder).Set("max_audio", 1L)));
            for (long t = 0; t < 9; t++) capture.Cue(t, "ambient");
            var summary = capture.Stop();
            Assert.Equal(Session.Exhausted, summary.State);
            Assert.Equal(6, summary.Files.Count);
            Assert.Equal(1, Count(summary, "exporter.segments_exhausted"));
            Assert.True(summary.Ignored >= 3);
            Directory.Delete(folder, true);
        }

        [Fact]
        public void Audio_refuses_a_start_it_cannot_honour_and_never_decides_a_role()
        {
            var folder = Env.Scratch("audio");
            var capture = new AudioCapture();
            var noRole = L(new Obj().Set("id", "hit").Set("alternatives", L()));
            var problem = capture.Start(Config(folder).Set("cues", noRole).Set("visuals", L()))[0];
            Assert.Equal("exporter.cue_role_missing", problem["code"]);
            Assert.Equal("hit", problem["cue"]);
            Assert.Equal("cues", capture.Start(Config(folder).Set("visuals", L()))[0]["key"]);
            Assert.Equal("cues", capture.Start(Config(folder).Set("cues", L()).Set("visuals", L()))[0]["key"]);
            Assert.Equal("cues", capture.Start(Config(folder).Set("cues", L("x")).Set("visuals", L()))[0]["key"]);
            Assert.Equal("visuals", capture.Start(Config(folder).Set("cues", Cues()).Set("visuals", "x"))[0]["key"]);
            Assert.Equal("window_ms", capture.Start(Audio(folder).Set("window_ms", 0L))[0]["key"]);
            Assert.Equal("window_ms", capture.Start(Audio(folder).Set("window_ms", 10001L))[0]["key"]);
            Assert.Equal("max_audio", capture.Start(Audio(folder).Set("max_audio", 0L))[0]["key"]);
            Assert.Equal("max_audio", capture.Start(Audio(folder).Set("max_audio", 100001L))[0]["key"]);
            Assert.Equal("max_visual", capture.Start(Audio(folder).Set("max_visual", 150001L))[0]["key"]);
            Assert.Equal("max_visual", capture.Start(Audio(folder).Set("max_visual", "x"))[0]["key"]);
            var badId = L(new Obj().Set("id", "Bad Id").Set("role", "flavor").Set("alternatives", L()));
            Assert.Equal("exporter.model_invalid", capture.Start(Config(folder).Set("cues", badId).Set("visuals", L()))[0]["code"]);
            Assert.Equal(Session.Idle, capture.Session.State);
            Assert.False(capture.Cue(1, "hit", 1));
            Assert.Equal(1, capture.Session.Ignored);
            Assert.Empty(capture.Start(Audio(folder)));
            Assert.Equal(1, Count(capture.Stop(), "exporter.segment_empty"));
            Assert.Equal(Session.Stopped, capture.Stop().State);
            Directory.Delete(folder, true);
        }

        [Fact]
        public void Audio_a_null_id_is_an_unknown_cue_or_visual_never_an_exception()
        {
            var folder = Env.Scratch("audio");
            var capture = new AudioCapture();
            Assert.Empty(capture.Start(Audio(folder)));
            Assert.False(capture.Cue(1, null));
            Assert.False(capture.Visual(1, null));
            var summary = capture.Stop();
            Assert.Equal(1, Count(summary, "exporter.cue_event_dropped", "unknown_cue"));
            Assert.Equal(1, Count(summary, "exporter.cue_event_dropped", "unknown_visual"));
            Directory.Delete(folder, true);
        }

        [Fact]
        public void Audio_a_declaration_with_a_non_string_id_is_refused_by_the_format_never_an_exception()
        {
            var folder = Env.Scratch("audio");
            var badCue = L(new Obj().Set("id", 5L).Set("role", "flavor").Set("alternatives", L()));
            Assert.Equal("exporter.model_invalid", new AudioCapture().Start(Config(folder).Set("cues", badCue).Set("visuals", L()))[0]["code"]);
            Assert.Equal("exporter.model_invalid", new AudioCapture().Start(Config(folder).Set("cues", Cues()).Set("visuals", L(7L)))[0]["code"]);
            var noId = L(new Obj().Set("role", "flavor").Set("alternatives", L()));
            Assert.Equal("exporter.model_invalid", new AudioCapture().Start(Config(folder).Set("cues", noId).Set("visuals", L()))[0]["code"]);
            Directory.Delete(folder, true);
        }

        [Fact]
        public void Audio_start_fails_cleanly_when_a_spool_file_cannot_be_created()
        {
            var folder = Env.Scratch("audio");
            Directory.CreateDirectory(folder + "/s.audio_vi" + Spool.Suffix);
            var problems = new AudioCapture().Start(Audio(folder));
            Assert.Equal("exporter.spool_failed", problems[0]["code"]);
            Assert.False(File.Exists(folder + "/s.audio_ev" + Spool.Suffix));
            Directory.Delete(folder, true);
        }

        [Fact]
        public void Audio_session_far_over_the_caps_stays_inside_the_limits_of_the_format()
        {
            var folder = Env.Scratch("audio");
            var capture = new AudioCapture();
            Assert.Empty(capture.Start(Audio(folder).Set("max_segments", 6L)));
            for (long i = 0; i < 300000; i++)
            {
                capture.Cue(i * 10, "hit", (int)(i % 8) + 1);
                capture.Visual(i * 10 + 5, "flash", (int)(i % 8) + 1);
            }
            var summary = capture.Stop();
            Assert.True(summary.Files.Count >= 3);
            foreach (var path in summary.Files)
            {
                Assert.True(new FileInfo(path).Length <= Sink.MaxBytes);
                Assert.Empty(AudioCues.Validate(Model.FromJson(File.ReadAllText(path)).Value));
            }
            Assert.True(Count(summary, "exporter.rollover_forced") >= 1);
            Directory.Delete(folder, true);
        }

        // ------------------------------------------------------------------------------------------------ E31 review

        /// <summary>A sink that commits nothing: the rename failed and the temporary file could not be removed either.</summary>
        private static Result FailedCommitThenFailedCleanup(string folder, string stem, string suffix, byte[] data)
        {
            var result = new Result { Ok = false };
            result.Problems.Add(new Obj().Set("code", "exporter.write_failed").Set("name", "x-001.json").Set("step", "rename").Set("error", 18L));
            result.Problems.Add(new Obj().Set("code", "exporter.cleanup_failed").Set("name", "x-001.json.partial").Set("error", 13L));
            return result;
        }

        private static void AssertBothProblemsKept(string label, Summary summary, string folder)
        {
            Assert.Equal(Session.Failed, summary.State);
            Assert.Empty(summary.Files);
            Assert.Equal(2, summary.Notes.Count);
            var written = summary.Notes[0];
            Assert.Equal("exporter.write_failed", written["code"]);
            Assert.Equal(1L, written["count"]);
            Assert.Equal("x-001.json", written["name"]);
            Assert.Equal("rename", written["step"]);
            Assert.Equal(18L, written["error"]);
            var cleanup = summary.Notes[1];
            Assert.Equal("exporter.cleanup_failed", cleanup["code"]);
            Assert.Equal(1L, cleanup["count"]);
            Assert.Equal("x-001.json.partial", cleanup["name"]);
            Assert.Equal(13L, cleanup["error"]);
            foreach (var note in summary.Notes) Assert.DoesNotContain("{", Messages.Text(note));
            Directory.Delete(folder, true);
        }

        [Fact]
        public void Regression_a_failed_commit_keeps_both_problems_of_the_sink_with_their_parameters_in_every_capture()
        {
            // E31 review: the captures forwarded only the first problem of the sink and the note kept only `step`, so the
            // leftover temporary file and the removal error never reached the summary
            var folder = Env.Scratch("cleanup-perf");
            var perf = new PerfCapture();
            Assert.Empty(perf.Start(Config(folder)));
            Assert.True(perf.Frame(1000, 16000, 10, 2000));
            perf.Session.Writer = FailedCommitThenFailedCleanup;
            AssertBothProblemsKept("perf", perf.Stop(), folder);

            folder = Env.Scratch("cleanup-stab");
            var stability = new StabilityCapture();
            Assert.Empty(stability.Start(Config(folder).Set("resources", L(Memory()))));
            Assert.True(stability.Sample(0, 100, 1));
            stability.Session.Writer = FailedCommitThenFailedCleanup;
            AssertBothProblemsKept("stability", stability.Stop(), folder);

            folder = Env.Scratch("cleanup-input");
            var input = new InputCapture();
            Assert.Empty(input.Start(Config(folder).Set("devices", Pad())));
            Assert.True(input.Event(1000, 0, 0, 500000));
            input.Session.Writer = FailedCommitThenFailedCleanup;
            AssertBothProblemsKept("input", input.Stop(), folder);

            folder = Env.Scratch("cleanup-audio");
            var audio = new AudioCapture();
            Assert.Empty(audio.Start(Audio(folder)));
            Assert.True(audio.Cue(1000, "hit", 3));
            audio.Session.Writer = FailedCommitThenFailedCleanup;
            AssertBothProblemsKept("audio", audio.Stop(), folder);
        }
    }
}
