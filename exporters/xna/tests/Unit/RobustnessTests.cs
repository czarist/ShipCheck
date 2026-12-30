using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Threading;
using ShipCheck.Exporters.Core;
using ShipCheck.Exporters.Core.Capture;
using ShipCheck.Exporters.Core.Formats;
using ShipCheck.Exporters.Xna;
using Xunit;

namespace ShipCheck.Exporters.Tests
{
    /// <summary>
    /// The exporter never throws into the game and never stops it (E50 review). Part of SessionTests, so that the tests
    /// that fill the small tmpfs at /full (exporters/docker-compose.exporters.yml) run one at a time.
    /// </summary>
    public partial class SessionTests
    {
        private const string Full = "/full";

        /// <summary>An empty data folder on the small filesystem.</summary>
        private static string SmallDisk()
        {
            Assert.True(Directory.Exists(Full), Full + " is the small tmpfs of the exporters-monogame service");
            foreach (var entry in Directory.GetDirectories(Full)) Directory.Delete(entry, true);
            foreach (var entry in Directory.GetFiles(Full)) File.Delete(entry);
            return Full + "/data";
        }

        /// <summary>Takes every free block of the small filesystem.</summary>
        private static string Fill()
        {
            var path = Full + "/filler";
            var block = new byte[4096];
            var stream = new FileStream(path, FileMode.Create, FileAccess.Write, FileShare.None, 1);
            try
            {
                while (true) stream.Write(block, 0, block.Length);
            }
            catch (IOException)
            {
                stream.Dispose();
            }
            return path;
        }

        /// <summary>The streams given up on a full disk are finalized: a finalizer that threw would end the test run.</summary>
        private static void Collect()
        {
            GC.Collect();
            GC.WaitForPendingFinalizers();
        }

        private static int Lines(List<string> log, string code) { return log.Count(line => line.Contains(code + ":")); }

        private const string Refused = "exporter.call_in_callback";

        private static Obj Series(params Obj[] resources) { return O().Set("interval_ms", 100L).Set("warmup_ms", 0L).Set("name", "s").Set("build", "1").Set("resources", L(resources)); }

        private static Obj Resource(string id, Func<long> callable = null)
        {
            var resource = O().Set("id", id).Set("kind", "objects").Set("unit", "count");
            if (callable != null) resource.Set("callable", callable);
            return resource;
        }

        /// <summary>The exit path of the framework side (Game.Disposed, the end of the process).</summary>
        private static void Finish(ShipCheckSession session)
        {
            typeof(ShipCheckSession).GetMethod("Finish", System.Reflection.BindingFlags.Instance | System.Reflection.BindingFlags.NonPublic).Invoke(session, null);
        }

        [Fact]
        public void A_counter_that_restarts_the_session_does_not_feed_a_replacement_capture()
        {
            var log = new List<string>();
            var host = new FakeHost();
            var options = Options(log, "stability", "audio");
            var first = options.DataFolder;
            ShipCheckSession session = null;
            var answers = new List<object>();
            Func<long> restarts = () =>
            {
                var stopped = session.Stop();
                options.Stability = Series(Resource("second"));
                options.DataFolder = Env.Scratch("xna-second");
                answers.Add(stopped.State);
                answers.Add(string.Join(",", stopped.Notes.Select(n => Core.Text.Str(n["code"]))));
                answers.Add(string.Join(" ", session.Start()));
                answers.Add(session.Cue("beep"));
                answers.Add(session.Visual("icon"));
                answers.Add(session.RecordApplied("pad", "a", 1));
                session.Scene("x");
                session.Update();
                session.Frame();
                session.Counter("later", 7);  // only remembers a value: allowed
                return 999;
            };
            options.Stability = Series(Resource("asked", restarts), Resource("later"));
            session = ShipCheckSession.Over(host, options);
            Assert.Empty(session.Start());
            Turn(session, host, 1);
            Assert.Equal(Session.Running, answers[0]);
            Assert.Equal(Refused, answers[1]);
            Assert.StartsWith(Refused + ": \"Start\" was called from a callback", (string)answers[2]);
            Assert.Equal(new object[] { false, false, false }, answers.Skip(3).ToArray());
            Assert.True(session.Running);
            Assert.Equal(1, Lines(log, Refused));
            Assert.Equal(Session.Stopped, session.Stop().State);
            Assert.Empty(Json(options.DataFolder));
            var series = (List<object>)Read(first, SessionStability.Suffix, SessionStability.Validate)["resources"];
            Assert.Equal(999, N(Assert.Single(Rows(((Obj)series[0])["samples"]))[1]));
            Assert.Equal(7, N(Assert.Single(Rows(((Obj)series[1])["samples"]))[1]));
        }

        [Fact]
        public void A_log_that_restarts_on_a_failure_does_not_hand_the_failure_to_a_new_capture()
        {
            var log = new List<string>();
            var host = new FakeHost();
            var options = Options(log, "performance");
            ShipCheckSession session = null;
            var answers = new List<string>();
            options.Log = line =>
            {
                log.Add(line);
                if (line.Contains("exporter.spool_failed")) answers.AddRange(session.Start());
            };
            session = ShipCheckSession.Over(host, options);
            Assert.Empty(session.Start());
            host.Broken = true;
            Turn(session, host, 3);
            Assert.StartsWith(Refused + ":", Assert.Single(answers));
            Assert.False(session.Running);
            session.Stop();  // the failed capture's own summary
            host.Broken = false;
            Assert.Empty(session.Start());  // from the game loop it is taken, and starts clean
            Turn(session, host, 3);
            var summary = session.Stop();
            Assert.Equal(Session.Stopped, summary.State);
            Assert.Empty(summary.Notes);
        }

        [Fact]
        public void A_log_that_restarts_during_stop_leaves_no_capture_running()
        {
            var host = new FakeHost();
            var options = Options(new List<string>(), "performance");
            options.DataFolder = SmallDisk();
            string filler = null;
            var answers = new List<string>();
            ShipCheckSession session = null;
            options.Log = line =>
            {
                if (!line.Contains("exporter.spool_failed")) return;
                File.Delete(filler);
                answers.AddRange(session.Start());
            };
            session = ShipCheckSession.Over(host, options);
            Assert.Empty(session.Start());
            Turn(session, host, 20);
            filler = Fill();
            Assert.Equal(Session.Failed, session.Stop().State);
            Assert.StartsWith(Refused + ":", Assert.Single(answers));
            Assert.False(session.Running);
            Assert.Empty(Directory.GetFiles(options.DataFolder, "*" + Spool.Suffix));
        }

        [Fact]
        public void A_log_that_calls_back_on_every_line_does_not_recurse()
        {
            var host = new FakeHost();
            var options = Options(new List<string>(), "audio");
            var log = new List<string>();
            var depth = 0;
            var deepest = 0;
            ShipCheckSession session = null;
            options.Log = line =>
            {
                log.Add(line);
                deepest = Math.Max(deepest, ++depth);
                if (depth < 10)
                {
                    session.Start();
                    session.Stop();
                }
                depth--;
            };
            session = ShipCheckSession.Over(host, options);
            Assert.Empty(session.Start());
            Assert.True(session.Running);
            Assert.True(session.Cue("beep"));
            var summary = session.Stop();
            Assert.Equal(Session.Stopped, summary.State);
            Assert.Single(summary.Files);
            Assert.Equal(2, deepest);
            Assert.Equal(1, Lines(log, Refused));
        }

        [Theory]
        [InlineData(false)]
        [InlineData(true)]
        public void The_exit_path_finishes_the_files_from_inside_a_callback(bool fromLog)
        {
            var host = new FakeHost();
            var options = Options(new List<string>(), "stability", "audio");
            ShipCheckSession session = null;
            var exit = false;
            Action leave = () =>
            {
                if (!exit) return;
                exit = false;
                Finish(session);
            };
            options.Log = line => { if (fromLog) leave(); };
            options.Stability = Series(Resource("asked", () => { if (!fromLog) leave(); return 1; }));
            session = ShipCheckSession.Over(host, options);
            Assert.Empty(session.Start());
            Turn(session, host, 3);
            Assert.True(session.Cue("beep"));  // a log with no row writes no file
            exit = true;
            if (fromLog) Assert.StartsWith("exporter.capture_already_running", Assert.Single(session.Start()));  // its line is logged
            else Turn(session, host, 10);
            Assert.False(session.Running);
            Assert.Equal(2, Json(options.DataFolder).Length);
            Assert.Empty(Directory.GetFiles(options.DataFolder, "*" + Spool.Suffix));
        }

        /// <summary>The method the hook on the end of the process calls.</summary>
        private const string ExitMethod = "FinishAtExit";

        private static void AtExit(ShipCheckSession session)
        {
            typeof(ShipCheckSession).GetMethod(ExitMethod, System.Reflection.BindingFlags.Instance | System.Reflection.BindingFlags.NonPublic).Invoke(session, null);
        }

        /// <summary>
        /// Environment.Exit from a callback: .NET raises ProcessExit on another thread and the caller, which holds the
        /// session's lock, never returns. Waiting for the lock hung the game.
        /// </summary>
        [Fact]
        public void The_end_of_the_process_does_not_wait_for_ever_for_a_callback_that_holds_the_session()
        {
            var options = Options(new List<string>(), "stability");
            var host = new FakeHost();
            ShipCheckSession session = null;
            bool? returned = null;
            Func<long> exits = () =>
            {
                if (returned != null) return 1;
                var other = new Thread(() => AtExit(session)) { IsBackground = true };
                other.Start();
                returned = other.Join(TimeSpan.FromSeconds(20));
                return 1;
            };
            options.Stability = Series(Resource("asked", exits));
            session = ShipCheckSession.Over(host, options);
            Assert.Empty(session.Start());
            Turn(session, host, 1);
            Assert.True(returned);
            Assert.True(session.Running);  // given up: the session is left alone
            Assert.Empty(Json(options.DataFolder));
            session.Stop();
        }

        [Fact]
        public void The_end_of_the_process_waits_for_another_thread_that_holds_the_session_briefly()
        {
            var options = Options(new List<string>(), "stability");
            var host = new FakeHost();
            using var inside = new ManualResetEventSlim();
            Func<long> slow = () =>
            {
                inside.Set();
                Thread.Sleep(300);
                return 1;
            };
            options.Stability = Series(Resource("asked", slow));
            var session = ShipCheckSession.Over(host, options);
            Assert.Empty(session.Start());
            var game = new Thread(() => Turn(session, host, 1));
            game.Start();
            Assert.True(inside.Wait(TimeSpan.FromSeconds(20)));
            AtExit(session);
            game.Join();
            Assert.False(session.Running);
            Assert.Single(Json(options.DataFolder));
        }

        [Fact]
        public void The_recording_is_hooked_before_the_line_that_says_it_started()
        {
            var order = new List<string>();
            var options = Options(new List<string>(), "audio");
            options.Log = order.Add;
            var session = ShipCheckSession.Over(new FakeHost(), options);
            typeof(ShipCheckSession).GetField("_recording", System.Reflection.BindingFlags.Instance | System.Reflection.BindingFlags.NonPublic)
                .SetValue(session, (Action)(() => order.Add("hooked")));
            Assert.Empty(session.Start());
            Assert.Equal(new[] { "hooked", "shipcheck: capture started" }, order);
        }

        /// <summary>A disposal inside `Log` while a capture is being given up for a failed read, at a frame.</summary>
        [Fact]
        public void A_disposal_from_the_line_of_a_lost_capture_does_not_leave_a_summary_behind()
        {
            var log = new List<string>();
            var host = new FakeHost();
            var options = Options(log, "performance", "audio");
            ShipCheckSession session = null;
            options.Log = line =>
            {
                log.Add(line);
                if (line.Contains("exporter.spool_failed")) Finish(session);
            };
            session = ShipCheckSession.Over(host, options);
            Assert.Empty(session.Start());
            Assert.True(session.Cue("beep"));
            host.Broken = true;
            Turn(session, host, 3);
            Assert.False(session.Running);
            Assert.Equal(1, log.Count(line => line.Contains("wrote ")));
            Assert.Equal(1, log.Count(line => line.Contains("file(s) written")));
            Assert.Equal(Session.Idle, session.Stop().State);
        }

        /// <summary>A file whose rewind fails: what `Stop` itself meets as an I/O error.</summary>
        private sealed class NoSeek : FileStream
        {
            public NoSeek(string path) : base(path, FileMode.Open, FileAccess.ReadWrite) { }
            public override long Seek(long offset, SeekOrigin origin) { throw new IOException("the seek failed"); }
        }

        private static void BreakRewind(ShipCheckSession session)
        {
            const System.Reflection.BindingFlags Hidden = System.Reflection.BindingFlags.Instance | System.Reflection.BindingFlags.NonPublic;
            var capture = typeof(ShipCheckSession).GetField("_perf", Hidden).GetValue(session);
            var spool = (Spool)capture.GetType().GetField("_spool", Hidden).GetValue(capture);
            var file = typeof(Spool).GetField("_file", Hidden);
            ((FileStream)file.GetValue(spool)).Dispose();
            file.SetValue(spool, new NoSeek(spool.Path));
        }

        [Fact]
        public void A_disposal_from_the_line_of_a_failed_stop_does_not_list_a_file_twice()
        {
            var log = new List<string>();
            var host = new FakeHost();
            var options = Options(log, "performance", "audio");
            ShipCheckSession session = null;
            options.Log = line =>
            {
                log.Add(line);
                if (line.Contains("exporter.spool_failed")) Finish(session);
            };
            session = ShipCheckSession.Over(host, options);
            Assert.Empty(session.Start());
            Turn(session, host, 3);
            Assert.True(session.Cue("beep"));
            BreakRewind(session);
            var summary = session.Stop();
            Assert.Equal(Session.Failed, summary.State);
            Assert.Single(summary.Files);
            Assert.Equal(1, log.Count(line => line.Contains("wrote ")));
            Assert.Equal(1, log.Count(line => line.Contains("file(s) written")));
            Assert.Equal(Session.Idle, session.Stop().State);
        }

        [Fact]
        public void A_full_disk_at_stop_does_not_crash_the_game()
        {
            var log = new List<string>();
            var host = new FakeHost();
            var options = Options(log, All);
            options.DataFolder = SmallDisk();
            var session = ShipCheckSession.Over(host, options);
            Assert.Empty(session.Start());
            Turn(session, host, 20);
            session.Cue("beep");
            var filler = Fill();
            var summary = session.Stop();
            Assert.Equal(Session.Failed, summary.State);
            Assert.False(session.Running);
            Assert.Equal(1, Lines(log, "exporter.spool_failed"));
            Collect();
            File.Delete(filler);
            // The session is usable again, and what the failed one left is deleted.
            Assert.Empty(session.Start());
            Turn(session, host, 20);
            session.Cue("beep");
            Assert.Equal(Session.Stopped, session.Stop().State);
            Assert.Equal(4, Json(options.DataFolder).Length);
            Assert.Empty(Directory.GetFiles(options.DataFolder, "*" + Spool.Suffix));
        }

        [Fact]
        public void A_full_disk_at_a_rollover_does_not_crash_the_game_and_the_other_captures_go_on()
        {
            var log = new List<string>();
            var host = new FakeHost();
            var options = Options(log, "performance", "audio");
            options.DataFolder = SmallDisk();
            var session = ShipCheckSession.Over(host, options);
            Assert.Empty(session.Start());
            Turn(session, host, 3);
            // Past the point where the log looks for a quiet moment, with a few rows still in memory.
            for (var i = 0; i < 22 * AudioCapture.BufferRows + 10; i++)
            {
                host.Time += 1000;
                session.Cue("beep");
            }
            var filler = Fill();
            host.Time += 1000000;
            Assert.False(session.Cue("beep"));
            Assert.True(session.Running);
            Assert.False(session.Cue("beep"));
            Collect();
            File.Delete(filler);
            Turn(session, host, 3);
            var summary = session.Stop();
            // E54: the Core reports the failed audio itself, so the one line comes with the end of the session.
            Assert.Equal(1, Lines(log, "exporter.spool_failed"));
            Assert.Equal(Session.Failed, summary.State);
            Assert.EndsWith(PerformanceBudget.Suffix, Assert.Single(summary.Files));
            Assert.Empty(Directory.GetFiles(options.DataFolder, "*" + Spool.Suffix));
        }

        [Fact]
        public void A_folder_that_cannot_be_listed_does_not_crash_the_game_at_start()
        {
            var options = Options(new List<string>(), All);
            File.SetUnixFileMode(options.DataFolder, UnixFileMode.UserWrite | UnixFileMode.UserExecute);
            var session = ShipCheckSession.Over(new FakeHost(), options);
            var line = Assert.Single(session.Start());
            Assert.StartsWith("exporter.spool_failed: The spool file failed at the step \"start\"", line);
            Assert.False(session.Running);
            File.SetUnixFileMode(options.DataFolder, UnixFileMode.UserRead | UnixFileMode.UserWrite | UnixFileMode.UserExecute);
            Assert.Empty(session.Start());
        }

        [Fact]
        public void A_read_of_the_game_that_fails_ends_its_capture_only()
        {
            var host = new FakeHost();
            var options = Options(new List<string>(), "performance", "audio");
            var session = ShipCheckSession.Over(host, options);
            Assert.Empty(session.Start());
            Turn(session, host, 3);
            host.Broken = true;
            Turn(session, host, 1);
            host.Broken = false;
            Assert.True(session.Cue("beep"));
            var summary = session.Stop();
            Assert.Equal(Session.Failed, summary.State);
            Assert.EndsWith(AudioCues.Suffix, Assert.Single(summary.Files));
        }

        [Fact]
        public void A_read_of_the_game_that_fails_in_a_sample_deletes_the_spools_and_is_said_once()
        {
            var log = new List<string>();
            var host = new FakeHost();
            var options = Options(log, "stability", "audio");
            var session = ShipCheckSession.Over(host, options);
            Assert.Empty(session.Start());
            Turn(session, host, 20);
            host.Broken = true;
            Turn(session, host, 20);
            host.Broken = false;
            Assert.Equal(1, Lines(log, "exporter.spool_failed"));
            Assert.Empty(Directory.GetFiles(options.DataFolder, "*.stab_*" + Spool.Suffix, SearchOption.AllDirectories));
            Assert.True(session.Cue("beep"));
            Assert.Equal(Session.Failed, session.Stop().State);
            Assert.Equal(1, Lines(log, "exporter.spool_failed"));
        }

        /// <summary>E54: the files this process still holds open in the data folder (a deleted one is still listed).</summary>
        private static int OpenSpools(string folder)
        {
            return Directory.GetFiles("/proc/self/fd").Count(fd =>
            {
                var target = new FileInfo(fd).LinkTarget;
                return target != null && target.StartsWith(folder, StringComparison.Ordinal) && target.Contains(Spool.Suffix);
            });
        }

        [Fact]
        public void E54_a_capture_given_up_holds_no_file_open()
        {
            var host = new FakeHost();
            var options = Options(new List<string>(), "performance", "stability");
            var session = ShipCheckSession.Over(host, options);
            Assert.Empty(session.Start());
            Turn(session, host, 20);
            var folder = Path.GetFullPath(options.DataFolder);
            Assert.NotEqual(0, OpenSpools(folder));
            host.Broken = true;
            Turn(session, host, 20);
            Assert.False(session.Running);
            Assert.Equal(0, OpenSpools(folder));
            Assert.Empty(Directory.GetFiles(folder, "*" + Spool.Suffix, SearchOption.AllDirectories));
        }

        [Fact]
        public void E54_a_null_character_in_the_destination_is_refused_not_thrown()
        {
            var options = Options(new List<string>(), All);
            options.DataFolder += "\0x";
            var session = ShipCheckSession.Over(new FakeHost(), options);
            var line = Assert.Single(session.Start());
            Assert.StartsWith("exporter.destination_refused:", line);
            Assert.False(session.Running);
        }

        [Fact]
        public void E54_a_pad_number_past_32_bits_is_refused_and_is_not_player_0()
        {
            var options = Options(new List<string>(), "input");
            var control = Control("lx", "axis", "pad_axis", 0);
            ((Obj)control["source"]).Set("joy_device", 4294967296L);
            options.Input = Devices(control);
            var session = ShipCheckSession.Over(new FakeHost(), options);
            Assert.StartsWith("exporter.input_mapping_invalid:", Assert.Single(session.Start()));
            Assert.False(session.Running);
        }

        /// <summary>E56: SDL puts `Keys.None` (0) in the pressed list for any key the framework has no value for.</summary>
        [Theory]
        [InlineData("keyboard", "key")]
        [InlineData("gamepad", "pad_button")]
        public void E56_code_0_is_refused_because_it_is_not_one_key_or_button(string kind, string source)
        {
            var options = Options(new List<string>(), "input");
            var control = new Obj().Set("name", "a").Set("type", "button").Set("source", new Obj().Set(source, 0L));
            options.Input = new Obj().Set("devices", new List<object> { new Obj().Set("id", "d").Set("kind", kind).Set("controls", new List<object> { control }) });
            var session = ShipCheckSession.Over(new FakeHost(), options);
            var line = Assert.Single(session.Start());
            Assert.Contains("source_invalid", line);
            Assert.False(session.Running);
        }

        [Theory]
        [InlineData("cue")]
        [InlineData("visual")]
        [InlineData("applied")]
        public void E54_the_session_ends_at_the_cap_reached_by_a_call_of_the_game(string call)
        {
            var host = new FakeHost();
            var options = Options(new List<string>(), call == "applied" ? "input" : "audio");
            options.Log = null;
            options.MaxSegments = 1;
            if (call == "applied")
            {
                var control = Control("lx", "axis", "pad_axis", 0);
                control.Set("applied", O().Set("call", true));
                options.Input = Devices(control);
            }
            var session = ShipCheckSession.Over(host, options);
            Assert.Empty(session.Start());
            for (var i = 0; i < 2 * Rollover.InputRows; i++)
            {
                host.Time += 1000;
                var taken = call == "cue" ? session.Cue("beep") : call == "visual" ? session.Visual("icon") : session.RecordApplied("pad", "lx", (i + 1) % 2);
                if (!taken) break;
            }
            Assert.False(session.Running);
            Assert.Single(Json(options.DataFolder));
        }

        [Fact]
        public void E54_a_value_that_looks_like_a_placeholder_is_written_as_it_is()
        {
            var problem = O().Set("code", "exporter.input_action_missing").Set("action", "{device}").Set("device", "pad").Set("control", "lx");
            Assert.Contains("\"{device}\" of the device \"pad\"", XnaMessages.Line(problem));
        }

        [Fact]
        public void A_counter_that_throws_is_a_dropped_sample_not_a_crash()
        {
            var host = new FakeHost();
            var options = Options(new List<string>(), "stability");
            Func<long> broken = () => throw new InvalidOperationException("the game's own bug");
            options.Stability = O().Set("interval_ms", 100L).Set("resources", L(
                O().Set("id", "broken").Set("kind", "objects").Set("unit", "count").Set("callable", broken),
                O().Set("id", "threads").Set("source", "threads")));
            var session = ShipCheckSession.Over(host, options);
            Assert.Empty(session.Start());
            Turn(session, host, 20);
            var summary = session.Stop();
            Assert.Contains(summary.Notes, n => Core.Text.Str(n["code"]) == "exporter.sample_dropped");
            var series = (List<object>)Read(options.DataFolder, SessionStability.Suffix, SessionStability.Validate)["resources"];
            Assert.Empty(Rows(((Obj)series[0])["samples"]));
            Assert.NotEmpty(Rows(((Obj)series[1])["samples"]));
        }

        [Fact]
        public void A_log_that_throws_does_not_leave_the_session()
        {
            var host = new FakeHost { Args = new[] { "--shipcheck-typo" } };
            var options = Options(new List<string>(), All);
            options.Log = line => throw new InvalidOperationException("the game's own bug");
            var session = ShipCheckSession.Over(host, options);
            Assert.Empty(session.Start());
            Turn(session, host, 3);
            Assert.NotEmpty(session.Stop().Files);
            options.AllowCapture = false;
            Assert.Single(session.Start());
        }

        [Fact]
        public void A_null_or_empty_id_never_throws_and_nothing_is_stored_with_capture_off()
        {
            var host = new FakeHost();
            var options = Options(new List<string>(), All);
            options.Scenes = O().Set("menu", "menu").Set("level", "level_1");
            options.Stability = O().Set("interval_ms", 100L).Set("resources", L(O().Set("id", "fed").Set("kind", "objects").Set("unit", "count")));
            var session = ShipCheckSession.Over(host, options);
            void Say()
            {
                foreach (var id in new[] { null, "" })
                {
                    session.Counter(id, 1);
                    session.Scene(id);
                    Assert.False(session.Cue(id));
                    Assert.False(session.Visual(id));
                    Assert.False(session.RecordApplied(id, id, 1));
                }
            }
            options.AllowCapture = false;
            Say();
            session.Counter("fed", 3);
            session.Scene("level");
            options.AllowCapture = true;
            Assert.Empty(session.Start());
            Say();
            Turn(session, host, 20);
            var summary = session.Stop();
            // Neither the value nor the scene said while off was kept: no sample, and no frame belongs to a scene.
            Assert.Contains(summary.Notes, n => Core.Text.Str(n["code"]) == "exporter.sample_dropped");
            Assert.DoesNotContain(summary.Files, f => f.EndsWith(PerformanceBudget.Suffix, StringComparison.Ordinal));
        }

        [Fact]
        public void The_capture_names_the_counter_behind_memory_bytes()
        {
            var host = new FakeHost();
            var options = Options(new List<string>());
            var session = ShipCheckSession.Over(host, options);
            Assert.Empty(session.Start());
            Turn(session, host, 3);
            session.Stop();
            var perf = Read(options.DataFolder, PerformanceBudget.Suffix, PerformanceBudget.Validate);
            Assert.Equal("monogame 3.8.6.1, memory: working set", ((Obj)perf["capture"])["engine"]);
        }

        [Fact]
        public void A_pad_that_goes_away_reads_as_released()
        {
            var host = new FakeHost();
            var options = Options(new List<string>(), "input");
            options.Input = Devices(Control("lx", "axis", "pad_axis", 0), Control("a", "button", "pad_button", 4096));
            var session = ShipCheckSession.Over(host, options);
            Assert.Empty(session.Start());
            host.Time = 10;
            host.Axes[(PadAxis.LeftX, PadZone.None, 0)] = 0.5;
            host.Held.Add(("pad_button", 4096, 0));
            session.Update();
            host.Time = 20;
            host.Axes.Clear();
            host.Held.Clear();
            session.Update();
            session.Stop();
            var rows = Rows(Read(options.DataFolder, InputSequence.Suffix, InputFile.Validate)["events"]);
            foreach (var control in new[] { 0, 1 }) Assert.Equal(0.0, Convert.ToDouble(rows.Last(r => N(r[2]) == control)[3]));
            Assert.Equal(6, rows.Count);
        }
    }
}
