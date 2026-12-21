using System.Collections.Generic;
using System.IO;
using ShipCheck.Exporters.Core;
using ShipCheck.Exporters.Core.Capture;
using Xunit;

namespace ShipCheck.Exporters.Tests
{
    /// <summary>The pieces every runtime capture shares: the opt-in guard, the direction sectors, the rollover rules, the spool and the session.</summary>
    public class CaptureCoreTests
    {
        private static Obj Config(string folder, string stem)
        {
            return new Obj().Set("requested", true).Set("debug_build", true).Set("folder", folder).Set("stem", stem);
        }

        [Fact]
        public void Nothing_starts_unless_asked_and_a_release_build_asks_twice()
        {
            Assert.Equal("exporter.capture_not_requested", Guard.Decide(false, true, true)[0]["code"]);
            Assert.Equal("exporter.capture_release_blocked", Guard.Decide(true, false, false)[0]["code"]);
            Assert.Empty(Guard.Decide(true, false, true));
            Assert.Empty(Guard.Decide(true, true, false));
        }

        [Fact]
        public void The_command_line_switch_is_read_strictly()
        {
            var good = Guard.ParseSwitch(new[] { "--shipcheck-capture", "--shipcheck-out=captures/run", "--shipcheck-session=play_1", "--shipcheck-max-segments=4", "--shipcheck-kinds=performance,input", "--other" });
            Assert.True(good.Requested);
            Assert.Equal("captures/run", good.Folder);
            Assert.Equal("play_1", good.Stem);
            Assert.Equal(4, good.MaxSegments);
            Assert.Equal(new[] { "performance", "input" }, good.Kinds.ToArray());
            Assert.Empty(good.Problems);

            var none = Guard.ParseSwitch(new string[0]);
            Assert.False(none.Requested);
            Assert.Empty(none.Problems);

            foreach (var bad in new[]
            {
                "--shipcheck-out=", "--shipcheck-out=../x", "--shipcheck-out=/abs", "--shipcheck-session=bad name", "--shipcheck-session=",
                "--shipcheck-max-segments=0", "--shipcheck-max-segments=1000", "--shipcheck-max-segments=x", "--shipcheck-kinds=video",
                "--shipcheck-kinds=input,input", "--shipcheck-kinds=", "--shipcheck-captrue", "--shipcheck-autostart",
            })
            {
                var found = Guard.ParseSwitch(new[] { bad });
                Assert.Single(found.Problems);
                Assert.Equal("exporter.switch_invalid", found.Problems[0]["code"]);
                Assert.Equal(bad, found.Problems[0]["argument"]);
            }
            var wrongKinds = Guard.ParseSwitch(new[] { "--shipcheck-kinds=input,video" });
            Assert.Empty(wrongKinds.Kinds);
            var cut = Guard.ParseSwitch(new[] { "--shipcheck-bad" + new string('x', 100) });
            Assert.Equal(64, ((string)cut.Problems[0]["argument"]).Length);
        }

        [Theory]
        [InlineData(0, 1)]
        [InlineData(22, 1)]
        [InlineData(23, 2)]
        [InlineData(67, 2)]
        [InlineData(68, 3)]
        [InlineData(90, 3)]
        [InlineData(112, 3)]
        [InlineData(113, 4)]
        [InlineData(180, 5)]
        [InlineData(247, 6)]
        [InlineData(270, 7)]
        [InlineData(315, 8)]
        [InlineData(337, 8)]
        [InlineData(338, 1)]
        [InlineData(359, 1)]
        [InlineData(360, 1)]
        [InlineData(-23, 8)]
        [InlineData(-90, 7)]
        [InlineData(-337, 2)]
        public void A_whole_degree_angle_has_one_sector(int degrees, int sector)
        {
            Assert.Equal(sector, Direction.Sector(degrees));
        }

        [Fact]
        public void The_angle_is_clockwise_from_the_facing_and_never_invented()
        {
            Assert.Equal(90, Direction.Angle(0, -1, 1, 0));
            Assert.Equal(45, Direction.Angle(0, -1, 1, -1));
            Assert.Equal(-90, Direction.Angle(0, -1, -1, 0));
            Assert.Equal(180, Direction.Angle(0, -1, 0, 1));
            Assert.Equal(0, Direction.Angle(0, -1, 0, -5));
            Assert.Equal(Direction.None, Direction.Angle(0, 0, 1, 0));
            Assert.Equal(Direction.None, Direction.Angle(0, -1, 0, 0));
            Assert.Equal(Direction.None, Direction.Angle(double.NaN, -1, 1, 0));
            Assert.Equal(3, Direction.FromVectors(0, -1, 4, 0));
            Assert.Equal(1, Direction.FromVectors(0, -1, 0, -2));
            Assert.Equal(5, Direction.FromVectors(0, -1, 0, 2));
            Assert.Equal(0, Direction.FromVectors(0, -1, 0, 0));
        }

        [Theory]
        [InlineData(0f, 1f, 1)]    // ahead (Y up)
        [InlineData(1f, 1f, 2)]
        [InlineData(1f, 0f, 3)]    // right
        [InlineData(1f, -1f, 4)]
        [InlineData(0f, -1f, 5)]   // behind
        [InlineData(-1f, -1f, 6)]
        [InlineData(-1f, 0f, 7)]   // left
        [InlineData(-1f, 1f, 8)]
        [InlineData(0f, 0f, 0)]    // at the listener
        public void The_2D_helper_flips_the_up_axis_for_a_listener_facing_up(float dx, float dy, int sector)
        {
            Assert.Equal(sector, Direction.FromYUp(10f, 20f, 10f + dx, 20f + dy, 0f, 1f));
            // the flip convention: the same answer as the core's own measure with the second axis down
            Assert.Equal(Direction.FromVectors(0, -1, dx, -dy), Direction.FromYUp(10f, 20f, 10f + dx, 20f + dy, 0f, 1f));
        }

        [Fact]
        public void The_2D_helper_follows_the_facing_and_has_no_sector_without_one()
        {
            Assert.Equal(1, Direction.FromYUp(0f, 0f, 5f, 0f, 1f, 0f));    // facing right, source to the right: front
            Assert.Equal(7, Direction.FromYUp(0f, 0f, 0f, 5f, 1f, 0f));    // facing right, source above: left
            Assert.Equal(0, Direction.FromYUp(3f, 3f, 3f, 3f, 0f, 1f));
            Assert.Equal(0, Direction.FromYUp(0f, 0f, 1f, 1f, 0f, 0f));    // no facing: no angle
        }

        [Theory]
        [InlineData(0f, 1f, 1)]    // in front (+Z)
        [InlineData(1f, 1f, 2)]
        [InlineData(1f, 0f, 3)]    // right (+X)
        [InlineData(1f, -1f, 4)]
        [InlineData(0f, -1f, 5)]   // behind
        [InlineData(-1f, -1f, 6)]
        [InlineData(-1f, 0f, 7)]   // left
        [InlineData(-1f, 1f, 8)]
        [InlineData(0f, 0f, 0)]    // at the listener, or straight above or below it
        public void The_3D_helper_flips_the_forward_axis(float localX, float localZ, int sector)
        {
            Assert.Equal(sector, Direction.FromLocalZForward(localX, localZ));
            Assert.Equal(Direction.FromVectors(0, -1, localX, -localZ), Direction.FromLocalZForward(localX, localZ));
        }

        [Fact]
        public void Digits_and_decimal_length_count_without_building_text()
        {
            foreach (var n in new long[] { 0, 9, 10, 99, 100, 999, 1000, 9999, 10000, 99999, 100000, 999999, 1000000, 9999999, 10000000, 99999999, 100000000, 999999999, 1000000000, 9999999999, 10000000000, 99999999999, 100000000000, 999999999999, 1000000000000, 9999999999999, 10000000000000, 99999999999999, 100000000000000, 999999999999999, 1000000000000000, 9007199254740991 })
            {
                Assert.Equal(n.ToString().Length, Rollover.Digits(n));
            }
            foreach (var v in new long[] { 0, 1000000, -1000000, 5000, -5000, 123456, -123456, 1, 12500000, -999999, 1999999 })
            {
                Assert.Equal(Text.Millionths(v).Length, Rollover.DecimalLength(v));
            }
        }

        [Fact]
        public void The_rollover_rules_cut_before_a_cap_of_the_format()
        {
            Assert.False(Rollover.PerfFull(10, 100, 2, 225000));
            Assert.True(Rollover.PerfFull(225000, 100, 2, 225000));
            Assert.True(Rollover.PerfFull(3, 100, 9000, 225000));
            Assert.True(Rollover.PerfFull(3, Rollover.Bytes, 0, 225000));
            Assert.False(Rollover.StabilityFull(1, 1, 100, 500, 45000, 180000));
            Assert.True(Rollover.StabilityFull(45000, 1, 100, 500, 45000, 180000));
            Assert.True(Rollover.StabilityFull(1, 180000, 100, 500, 45000, 180000));
            Assert.True(Rollover.StabilityFull(1, 1, Rollover.Bytes, 500, 45000, 180000));
            Assert.False(Rollover.InputFull(1, 100, 500, 450000));
            Assert.True(Rollover.InputFull(450000, 100, 500, 450000));
            Assert.True(Rollover.InputFull(1, Rollover.Bytes, 500, 450000));
            Assert.Equal(90000, Rollover.Soft(100000));
            Assert.Equal(1, Rollover.Soft(1));
            Assert.Equal("bytes", Rollover.AudioHard(false, 0, 0, Rollover.Bytes, 0, 100000, 150000));
            Assert.Equal("audio_events", Rollover.AudioHard(false, 100000, 0, 0, 0, 100000, 150000));
            Assert.Equal("", Rollover.AudioHard(false, 0, 150000, 0, 0, 100000, 150000));
            Assert.Equal("visual_events", Rollover.AudioHard(true, 0, 150000, 0, 0, 100000, 150000));
            Assert.Equal("", Rollover.AudioHard(true, 100000, 0, 0, 0, 100000, 150000));
            Assert.True(Rollover.AudioSoft(90000, 0, 0, 0, 100000, 150000));
            Assert.True(Rollover.AudioSoft(0, 135000, 0, 0, 100000, 150000));
            Assert.True(Rollover.AudioSoft(0, 0, Rollover.SoftBytes, 0, 100000, 150000));
            Assert.False(Rollover.AudioSoft(89999, 134999, 0, 0, 100000, 150000));
            Assert.Equal(6, Rollover.Segments("performance_budget"));
            Assert.Equal(6, Rollover.Segments("input_sequence"));
            Assert.Equal(6, Rollover.Segments("audio_cues"));
            Assert.Equal(3, Rollover.Segments("session_stability"));
        }

        [Fact]
        public void The_spool_returns_the_rows_in_order_across_several_flushes()
        {
            var folder = Env.Scratch("spool");
            var spool = new Spool();
            Assert.True(spool.Open(folder + "/a.shipcheck-spool", 3, 4));
            for (long i = 0; i < 11; i++) Assert.True(spool.Put(i, i * 10, i * 100, 7));
            Assert.Equal(11, spool.Rows);
            Assert.True(spool.Rewind());
            var first = spool.Chunk(5);
            Assert.Equal(15, first.Length);
            Assert.Equal(new long[] { 0, 0, 0, 1, 10, 100 }, new List<long>(first).GetRange(0, 6).ToArray());
            var second = spool.Chunk(100);
            Assert.Equal(18, second.Length);
            Assert.Equal(10L, second[15]);
            Assert.Empty(spool.Chunk(5));
            spool.Discard();
            Assert.False(File.Exists(folder + "/a.shipcheck-spool"));
            Assert.Equal(0, spool.Rows);
            spool.Discard();

            var two = new Spool();
            Assert.True(two.Open(folder + "/b.shipcheck-spool", 2, 8));
            Assert.True(two.Put(5, 6, 99, 99));
            Assert.True(two.Rewind());
            Assert.Equal(new long[] { 5, 6 }, two.Chunk(1));
            two.Discard();
            Directory.Delete(folder, true);
        }

        [Fact]
        public void A_spool_that_cannot_be_created_says_why_and_takes_no_row()
        {
            var folder = Env.Scratch("spool");
            Directory.CreateDirectory(folder + "/taken.shipcheck-spool");
            var spool = new Spool();
            Assert.False(spool.Open(folder + "/taken.shipcheck-spool", 2, 4));
            Assert.True(spool.Failed);
            Assert.NotEqual(0, spool.Error);
            Assert.False(spool.Put(1, 2, 0, 0));
            Assert.False(spool.Rewind());
            Assert.False(new Spool().Open(folder + "/missing/x.shipcheck-spool", 2, 4));
            Directory.Delete(folder, true);
        }

        [Fact]
        public void Reopening_a_spool_starts_it_empty()
        {
            var folder = Env.Scratch("spool");
            var spool = new Spool();
            spool.Open(folder + "/a.shipcheck-spool", 2, 4);
            spool.Put(1, 2, 0, 0);
            Assert.True(spool.Open(folder + "/b.shipcheck-spool", 2, 4));
            Assert.Equal(0, spool.Rows);
            Assert.False(File.Exists(folder + "/a.shipcheck-spool"));
            spool.Discard();
            Directory.Delete(folder, true);
        }

        [Fact]
        public void The_session_checks_the_request_and_the_destination()
        {
            var folder = Env.Scratch("session");
            var session = new Session();
            Assert.Equal(Session.Idle, session.State);
            Assert.Equal("exporter.capture_not_requested", session.Begin(new Obj(), 6)[0]["code"]);
            Assert.Equal("exporter.destination_missing", session.Begin(Config("/nowhere/at/all", "s"), 6)[0]["code"]);
            Assert.Equal("exporter.destination_missing", session.Begin(Config("relative", "s"), 6)[0]["code"]);
            Assert.Equal("exporter.name_invalid", session.Begin(Config(folder, "bad stem"), 6)[0]["code"]);
            Assert.Equal("max_segments", session.Begin(Config(folder, "s").Set("max_segments", 0L), 6)[0]["key"]);
            Assert.Equal("max_segments", session.Begin(Config(folder, "s").Set("max_segments", 1000L), 6)[0]["key"]);
            Assert.Equal("max_segments", session.Begin(Config(folder, "s").Set("max_segments", "3"), 6)[0]["key"]);
            Assert.Equal("signature", session.Begin(Config(folder, "s").Set("signature", 5L), 6)[0]["key"]);
            Assert.Equal("signature", session.Begin(Config(folder, "s").Set("signature", "a\u0001b"), 6)[0]["key"]);
            Assert.Equal(Session.Idle, session.State);

            Assert.Empty(session.Begin(Config(folder, "s").Set("max_segments", 2L).Set("signature", ""), 6));
            Assert.Equal(Session.Running, session.State);
            Assert.Equal(2, session.MaxSegments);
            Assert.Equal("", session.Signature);
            Assert.Equal("exporter.capture_already_running", session.Begin(Config(folder, "s"), 6)[0]["code"]);
            Assert.Equal(folder + "/s.kind" + Spool.Suffix, session.SpoolPath("kind"));
            Directory.Delete(folder, true);
        }

        [Fact]
        public void The_session_signature_defaults_to_the_exporter_label()
        {
            var folder = Env.Scratch("session");
            var session = new Session();
            Assert.Empty(session.Begin(Config(folder, "s"), 3));
            Assert.Equal(Exporter.Signature(), session.Signature);
            Assert.Equal(3, session.MaxSegments);
            Directory.Delete(folder, true);
        }

        [Fact]
        public void A_killed_process_leaves_spool_files_that_the_next_start_deletes_and_says()
        {
            var folder = Env.Scratch("session");
            File.WriteAllText(folder + "/old.perf.shipcheck-spool", "x");
            File.WriteAllText(folder + "/old.stab_mem.shipcheck-spool", "x");
            File.WriteAllText(folder + "/notes.shipcheck-spool", "keep");
            File.WriteAllText(folder + "/other.txt", "keep");
            var session = new Session();
            Assert.Empty(session.Begin(Config(folder, "s"), 6));
            Assert.False(File.Exists(folder + "/old.perf.shipcheck-spool"));
            Assert.False(File.Exists(folder + "/old.stab_mem.shipcheck-spool"));
            Assert.True(File.Exists(folder + "/notes.shipcheck-spool"));
            Assert.True(File.Exists(folder + "/other.txt"));
            var notes = session.Notes();
            Assert.Equal(2, notes.Count);
            Assert.Equal("old.perf.shipcheck-spool", notes[0]["name"]);
            Assert.Equal("old.stab_mem.shipcheck-spool", notes[1]["name"]);

            File.WriteAllText(folder + "/live.perf.shipcheck-spool", "x");
            var second = new Session();
            Assert.Empty(second.Begin(Config(folder, "s").Set("discard_stale", false), 6));
            Assert.True(File.Exists(folder + "/live.perf.shipcheck-spool"));
            Assert.Empty(second.Notes());
            Directory.Delete(folder, true);
        }

        [Fact]
        public void Notes_count_each_code_and_value_once_in_the_order_first_seen_by_code()
        {
            var session = new Session();
            session.Note("exporter.a", "reason", "x");
            session.Note("exporter.b");
            session.Note("exporter.a", "reason", "y");
            session.Note("exporter.a", "reason", "x", 4);
            session.Note("exporter.b");
            var notes = session.Notes();
            Assert.Equal(3, notes.Count);
            Assert.Equal("x", notes[0]["reason"]);
            Assert.Equal(5L, notes[0]["count"]);
            Assert.Equal("y", notes[1]["reason"]);
            Assert.Equal("exporter.b", notes[2]["code"]);
            Assert.Equal(2L, notes[2]["count"]);
            Assert.False(notes[2].Has("reason"));
        }

        [Fact]
        public void The_session_can_stop_for_the_cap_or_for_a_failure()
        {
            var folder = Env.Scratch("session");
            var session = new Session();
            session.Begin(Config(folder, "s").Set("max_segments", 1L), 6);
            Assert.True(session.MayWrite());
            session.Files.Add("one");
            Assert.False(session.MayWrite());
            session.Exhaust();
            Assert.Equal(Session.Exhausted, session.State);
            var summary = session.Summarize();
            Assert.Equal(Session.Exhausted, summary.State);
            Assert.Equal(new[] { "one" }, summary.Files.ToArray());
            Assert.Equal("exporter.segments_exhausted", summary.Notes[0]["code"]);
            Assert.Equal("1", summary.Notes[0]["max"]);
            session.Fail(new Obj().Set("code", "exporter.write_failed").Set("step", "rename"));
            Assert.Equal(Session.Failed, session.State);
            Assert.Equal("rename", session.Notes()[1]["step"]);
            Directory.Delete(folder, true);
        }

        [Fact]
        public void Conf_reads_typed_values_and_falls_back()
        {
            var config = new Obj().Set("b", true).Set("s", "x").Set("n", 5L).Set("wrong", "y");
            long value;
            Assert.True(Conf.Bool(config, "b", false));
            Assert.True(Conf.Bool(config, "wrong", true));
            Assert.Equal("x", Conf.Str(config, "s", "d"));
            Assert.Equal("d", Conf.Str(config, "n", "d"));
            Assert.True(Conf.Int(config, "n", 1, out value));
            Assert.Equal(5L, value);
            Assert.True(Conf.Int(config, "missing", 7, out value));
            Assert.Equal(7L, value);
            Assert.False(Conf.Int(config, "wrong", 7, out value));
        }
    }
}
