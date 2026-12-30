using System;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.Threading;
using ShipCheck.Exporters.Core;
using ShipCheck.Exporters.Core.Capture;

namespace ShipCheck.Exporters.Xna
{
    /// <summary>
    /// The runtime captures of a game (docs/exporters.md 15.5): the game calls `Update` once per update and `Frame`
    /// once per drawn frame before it is presented, and says what only it knows (`Scene`, `Cue`, `Visual`,
    /// `RecordApplied`, `Counter`). Every format rule is in the Core; this wires its four captures to an
    /// <see cref="IHost"/>. Nothing is recorded without `AllowCapture`. One lock covers every entry point, so a sound
    /// may be reported from any thread. A callback of the game (`Log`, a counter's callable, a UI callback) runs under that lock, so
    /// it must not wait for another thread that calls the session. It must not call the session either, which is in the
    /// middle of an operation: every call that records, exports, starts or stops is refused from inside a callback with
    /// `exporter.call_in_callback` and changes nothing (`Counter` and `Running` are allowed). Disposing the game from
    /// a callback writes the files; `Environment.Exit` from a callback ends the game without them (the callback never
    /// returns, so the session is never free again), so call it outside callbacks. No call throws into the game: a file
    /// that cannot be written ends its capture, said once, and the others go on.
    /// </summary>
    public sealed partial class ShipCheckSession
    {
        private static readonly string[] StabilityKeys = { "resources", "interval_ms", "warmup_ms", "name", "build" };
        private static readonly string[] InputKeys = { "devices", "name", "profile" };
        private static readonly string[] AudioKeys = { "cues", "visuals", "window_ms", "name", "build" };

        private sealed class Polled
        {
            public string Source;
            public int Code, Player, Device, Control;
        }

        private sealed class Used
        {
            public int Device, Control, Player;
            public bool Button, Both;
            public KeyValuePair<PadAxis, PadZone> Negative, Positive;
        }

        private readonly object _gate = new object();
        private readonly IHost _host;
        private readonly ShipCheckOptions _options;
        private PerfCapture _perf = new PerfCapture();
        private StabilityCapture _stability = new StabilityCapture();
        private InputCapture _input = new InputCapture();
        private AudioCapture _audio = new AudioCapture();
        private readonly Dictionary<string, long> _custom = new Dictionary<string, long>();
        private readonly List<string> _kinds = new List<string>();
        private readonly List<Polled> _polled = new List<Polled>();
        private readonly List<Used> _used = new List<Used>();
        private Dictionary<string, int[]> _names = new Dictionary<string, int[]>();
        private CounterSet _counters = new CounterSet();
        private string _scene = "";
        private long _frameStart = -1;
        private Summary _ended;     // what the captures that failed left behind, until the session stops
        private bool _saidFailure;  // exporter.spool_failed was logged: once per session
        private int _inCallback;    // above zero while a callback of the game runs (only the thread that holds the lock)
        private bool _saidRefusal;  // exporter.call_in_callback was logged: once per session, so a Log that calls back ends
        private readonly Action _recording;  // a game's: told each time a session starts
        private bool _stopping;     // Stop is running: a disposal from its own log line leaves it to finish
        private const int ExitWaitMs = 2000;

        /// <summary>
        /// A session over any host (a game passes itself to the constructor instead). A method and not a constructor, so
        /// that calling it needs no framework assembly.
        /// </summary>
        public static ShipCheckSession Over(IHost host, ShipCheckOptions options) { return new ShipCheckSession(host, options); }

        /// <summary>It starts at once when the command line has `--shipcheck-capture`; `--shipcheck-ui` exports the UI at the first `Update`.</summary>
        private ShipCheckSession(IHost host, ShipCheckOptions options, Func<ShipCheckSession, Action> recording = null)
        {
            _host = host;
            _options = options;
            _recording = recording?.Invoke(this);  // before the switch starts anything
            var line = host.CommandLine;
            var args = Guard.ParseSwitch(Array.FindAll(line, arg => arg != UiSwitch));  // the Core refuses a switch it does not know
            if (args.Problems.Count > 0)
            {
                Say(args.Problems);
                return;
            }
            _uiFolder = args.Folder;
            if (args.Requested) Begin(args.Folder, args.Stem, args.MaxSegments, args.Kinds.Count > 0 ? args.Kinds.ToArray() : null);
            if (Array.IndexOf(line, UiSwitch) < 0) return;
            // At the first Update, when the game has its content. Without the opt-in it is said here and no callback runs.
            if (options.AllowCapture) _uiPending = true;
            else if (!args.Requested) Say(Guard.Decide(true, false, false));
        }

        /// <summary>Whether a session is recording.</summary>
        public bool Running { get { lock (_gate) return _kinds.Count > 0; } }

        /// <summary>Starts the captures of the options, all or nothing. Returns the lines of the problems, none when they run.</summary>
        public string[] Start()
        {
            lock (_gate)
            {
                if (_inCallback > 0) return new[] { Refuse("Start") };
                return Begin("", "", 0, null);
            }
        }

        private string[] Begin(string folder, string stem, int segments, string[] kinds)
        {
            lock (_gate)
            {
                var problems = Open(folder, stem, segments > 0 ? segments : _options.MaxSegments, kinds ?? _options.Kinds);
                if (problems.Count == 0)
                {
                    _recording?.Invoke();  // first: the game may be disposed from the line below
                    Write("capture started");
                }
                return Say(problems);
            }
        }

        private static List<Obj> One(Obj problem) { return new List<Obj> { problem }; }

        private static Obj Invalid(string key) { return new Obj().Set("code", "exporter.config_invalid").Set("key", key); }

        private List<Obj> Open(string folder, string stem, int segments, string[] asked)
        {
            if (_kinds.Count > 0) return One(new Obj().Set("code", "exporter.capture_already_running"));
            // Before anything touches the disk: without the opt-in not even a folder is made.
            var blocked = Guard.Decide(true, false, _options.AllowCapture);
            if (blocked.Count > 0) return blocked;
            var wanted = Wanted(asked);
            if (wanted == null) return One(Invalid("kinds"));
            if (segments < 0 || segments > Sink.MaxSerial) return One(Invalid("max_segments"));
            var problems = Destination(folder, out var path);
            if (problems.Count > 0) return problems;
            var basis = new Obj().Set("requested", true).Set("allow_release", _options.AllowCapture).Set("folder", path)
                .Set("stem", stem != "" ? stem : _options.SessionName + "-" + _host.Stamp()).Set("signature", Signature.Game());
            if (segments > 0) basis.Set("max_segments", (long)segments);
            _ended = null;
            _saidFailure = false;
            _saidRefusal = false;
            var started = new List<string>();
            foreach (var kind in wanted)
            {
                try
                {
                    problems = StartKind(kind, basis.Copy());
                }
                catch (Exception e) when (Unwritable(e))
                {
                    Renew(kind);
                    problems = One(Unwritten("start", e));
                }
                if (problems.Count > 0)
                {
                    foreach (var earlier in started)
                    {
                        try { StopKind(earlier); }
                        catch (Exception e) when (Unwritable(e)) { Renew(earlier); }
                    }
                    return problems;
                }
                started.Add(kind);
                basis["discard_stale"] = false;  // the first capture cleared the folder; the others' spool files are live
            }
            _kinds.AddRange(started);
            _frameStart = -1;
            // Only now: the recording takes its first rows at once, and a failed start must leave no file.
            if (_kinds.Contains("input"))
            {
                try { _input.Begin(_host.Now()); }
                catch (Exception e) when (Unwritable(e)) { Lose("input", e); }
            }
            if (_scene != "" && _kinds.Contains("performance"))
            {
                try { _perf.Scene(_host.Now(), _scene); }
                catch (Exception e) when (Unwritable(e)) { Lose("performance", e); }
            }
            return problems;
        }

        /// <summary>The captures asked for, in the order of Guard.KindNames; null when a name is not one or repeats.</summary>
        private static List<string> Wanted(string[] asked)
        {
            if (asked == null || asked.Length == 0) return null;
            var wanted = new List<string>();
            foreach (var kind in Guard.KindNames)
            {
                if (Array.IndexOf(asked, kind) >= 0) wanted.Add(kind);
            }
            return wanted.Count == asked.Length ? wanted : null;
        }

        /// <summary>The folder to write into, created: the data folder, or `folder` below it.</summary>
        private List<Obj> Destination(string folder, out string path)
        {
            path = "";
            var root = string.IsNullOrEmpty(_options.DataFolder) ? _host.DefaultDataFolder : _options.DataFolder;
            var refused = new Obj().Set("code", "exporter.destination_refused").Set("destination", root);
            // A null character is a name no system takes, and Path.GetFullPath throws on it.
            if (root.IndexOf('\0') >= 0 || !Path.IsPathFullyQualified(root)) return One(refused);
            var inside = Sink.Inside(Path.GetFullPath(root).Replace(Path.DirectorySeparatorChar, '/'), folder);
            if (!inside.Ok) return inside.Problems;
            var fromGame = Path.GetRelativePath(_host.GameFolder, inside.Path);
            var outside = fromGame == ".." || fromGame.StartsWith(".." + Path.DirectorySeparatorChar, StringComparison.Ordinal) || Path.IsPathRooted(fromGame);
            if (!outside) return One(refused);
            try
            {
                Directory.CreateDirectory(inside.Path);
            }
            catch (Exception e) when (e is IOException || e is UnauthorizedAccessException)
            {
                return One(new Obj().Set("code", "exporter.destination_missing").Set("folder", inside.Path));
            }
            path = inside.Path;
            return new List<Obj>();
        }

        /// <summary>A settings section as a config of the Core; a member it does not have is refused.</summary>
        private static List<Obj> Copy(Obj section, string name, string[] allowed, Obj config)
        {
            if (section == null) return new List<Obj>();
            foreach (var pair in section)
            {
                if (Array.IndexOf(allowed, pair.Key) < 0) return One(Invalid(name + "." + pair.Key));
                config[pair.Key] = pair.Value;
            }
            return new List<Obj>();
        }

        private List<Obj> StartKind(string kind, Obj config)
        {
            if (kind == "stability") return StartStability(config);
            if (kind == "input") return StartInput(config);
            if (kind == "audio")
            {
                var bad = Copy(_options.Audio, "audio", AudioKeys, config);
                if (bad.Count > 0) return bad;
                config["engine"] = _host.Engine;
                return _audio.Start(config);
            }
            var metrics = new List<object>();
            if (_host.HasDrawCalls) metrics.Add(PerfCapture.DrawCalls);
            metrics.Add(PerfCapture.Memory);
            config.Set("metrics", metrics).Set("engine", _host.Engine + ", memory: working set").Set("name", _options.Name).Set("hardware", _options.Hardware);
            if (_options.Scenes != null) config["scenes"] = _options.Scenes;
            if (_options.Budget != null) config["budget"] = _options.Budget;
            return _perf.Start(config);
        }

        private List<Obj> StartStability(Obj config)
        {
            var bad = Copy(_options.Stability, "stability", StabilityKeys, config);
            if (bad.Count > 0) return bad;
            var parsed = Counters.Parse(config.Get("resources"), Tables.Counters());
            if (!parsed.Ok) return parsed.Problems;
            config["resources"] = new List<object>(parsed.Resources);
            config["engine"] = _host.Engine;
            var problems = _stability.Start(config);
            if (problems.Count == 0) _counters = parsed;
            return problems;
        }

        private List<Obj> StartInput(Obj config)
        {
            var bad = Copy(_options.Input, "input", InputKeys, config);
            if (bad.Count > 0) return bad;
            var map = InputMapping.Parse(config.Get("devices"), Tables.Inputs());
            if (!map.Ok) return map.Problems;
            _polled.Clear();
            var players = new Dictionary<string, int>();
            var keys = new List<string>(map.Sources.Keys);
            keys.Sort(StringComparer.Ordinal);
            foreach (var key in keys)
            {
                // `pad_axis:0` or `pad_axis:0@1` (InputMapping.KeyOf).
                var at = map.Sources[key];
                var source = key.Substring(0, key.IndexOf(':'));
                var code = long.Parse(key.Substring(source.Length + 1).Split('@')[0], CultureInfo.InvariantCulture);
                if (code < Tables.MinCode(source) || code > Tables.MaxCode(source) || at.Pad > 3) return One(BadSource(map, at.Device, at.Control));
                var player = Math.Max(0, at.Pad);
                players[at.Device + "/" + at.Control] = player;
                _polled.Add(new Polled { Source = source, Code = (int)code, Player = player, Device = at.Device, Control = at.Control });
            }
            _used.Clear();
            var named = Tables.Applied();
            var pairs = new List<object>();
            foreach (var spec in map.Applied)
            {
                pairs.Add(new List<object> { (long)spec.Device, (long)spec.Control });
                if (spec.Call) continue;
                var positive = spec.Action != "" ? spec.Action : spec.Positive;
                var negative = spec.Action != "" ? spec.Action : spec.Negative;
                var control = Control(map, spec.Device, spec.Control);
                if (!named.ContainsKey(positive) || !named.ContainsKey(negative))
                {
                    return One(new Obj().Set("code", "exporter.input_action_missing").Set("action", Core.Text.Left(named.ContainsKey(positive) ? negative : positive, 64))
                        .Set("device", map.Devices[spec.Device]["id"]).Set("control", control["name"]));
                }
                int player;
                players.TryGetValue(spec.Device + "/" + spec.Control, out player);
                _used.Add(new Used
                {
                    Device = spec.Device, Control = spec.Control, Player = player, Both = negative != positive,
                    Button = (string)control["type"] == "button", Negative = named[negative], Positive = named[positive],
                });
            }
            config["devices"] = new List<object>(map.Devices);
            config["applied"] = pairs;
            _names = map.Names;
            return _input.Start(config);
        }

        private static Obj Control(InputMap map, int device, int control)
        {
            return (Obj)((List<object>)map.Devices[device]["controls"])[control];
        }

        private static Obj BadSource(InputMap map, int device, int control)
        {
            return new Obj().Set("code", "exporter.input_mapping_invalid").Set("device", map.Devices[device]["id"])
                .Set("control", Control(map, device, control)["name"]).Set("reason", "source_invalid");
        }

        /// <summary>One update of the game: the stability timer runs and the input is polled.</summary>
        public void Update()
        {
            lock (_gate)
            {
                if (_inCallback > 0) { Refuse("Update"); return; }
                if (_uiPending) ExportUi();
                if (_kinds.Count == 0) return;
                var t = _host.Now();
                if (_kinds.Contains("stability"))
                {
                    try { Sample(t / 1000); }
                    catch (Exception e) when (Unwritable(e)) { Lose("stability", e); }
                }
                if (_kinds.Contains("input"))
                {
                    try { Poll(t); }
                    catch (Exception e) when (Unwritable(e)) { Lose("input", e); }
                }
                EndWhenDone();
            }
        }

        /// <summary>
        /// One drawn frame, after its last draw call and before it is presented. The frame time is the interval since the
        /// call before, so the first call only starts the clock.
        /// </summary>
        public void Frame()
        {
            lock (_gate)
            {
                if (_inCallback > 0) { Refuse("Frame"); return; }
                if (!_kinds.Contains("performance")) return;
                var t = _host.Now();
                try
                {
                    if (_frameStart >= 0) _perf.Frame(_frameStart, t - _frameStart, _host.HasDrawCalls ? _host.DrawCalls() : 0, _host.Counter(Tables.WorkingSet));
                }
                catch (Exception e) when (Unwritable(e)) { Lose("performance", e); }
                _frameStart = t;
                EndWhenDone();
            }
        }

        private void Sample(long at)
        {
            if (!_stability.TickDue(at)) return;
            for (var i = 0; i < _counters.Resources.Count; i++)
            {
                long value;
                if (_counters.Sources[i] != "") value = _host.Counter(_counters.Sources[i]);
                else if (_counters.Callables[i] != null) value = Asked(_counters.Callables[i]);
                else if (!_custom.TryGetValue((string)_counters.Resources[i]["id"], out value)) value = -1;
                if (value < 0)
                {
                    _stability.Session.Note("exporter.sample_dropped", "reason", "no_value");
                    continue;
                }
                _stability.Sample(i, at, value);
            }
        }

        /// <summary>A counter of the game's own; one that throws has no value, and its sample is counted as dropped.</summary>
        private long Asked(Func<long> counter)
        {
            _inCallback++;
            try { return counter(); }
            catch (Exception) { return -1; }
            finally { _inCallback--; }
        }

        /// <summary>The raw state of every source, then the named values the game uses: the Core writes a row only on a change.</summary>
        private void Poll(long t)
        {
            foreach (var source in _polled)
            {
                long value;
                if (source.Source == "pad_axis" || source.Source == "pad_trigger")
                {
                    var axis = (PadAxis)(source.Source == "pad_axis" ? source.Code : (int)PadAxis.LeftTrigger + source.Code);
                    value = Conversion.Millionths(_host.Axis(axis, PadZone.None, source.Player));
                }
                else value = Conversion.Button(_host.Down(source.Source, source.Code, source.Player));
                _input.Event(t, source.Device, source.Control, value);
            }
            foreach (var used in _used)
            {
                var value = _host.Axis(used.Positive.Key, used.Positive.Value, used.Player);
                if (used.Both) value = Math.Max(-1.0, Math.Min(1.0, value - _host.Axis(used.Negative.Key, used.Negative.Value, used.Player)));
                _input.Applied(t, used.Device, used.Control, used.Button ? Conversion.Button(value > 0.5) : Conversion.Millionths(value));
            }
        }

        /// <summary>The scene `name` (a key of `Scenes`) runs from the frame being made.</summary>
        public void Scene(string name)
        {
            lock (_gate)
            {
                if (_inCallback > 0) { Refuse("Scene"); return; }
                if (!_options.AllowCapture) return;
                _scene = name ?? "";
                if (!_kinds.Contains("performance")) return;
                try { _perf.Scene(_frameStart >= 0 ? _frameStart : _host.Now(), _scene); }
                catch (Exception e) when (Unwritable(e))
                {
                    Lose("performance", e);
                    EndWhenDone();
                }
            }
        }

        /// <summary>The sound of the cue `id` started now and came from `direction` (0 to 8).</summary>
        public bool Cue(string id, int direction = 0)
        {
            lock (_gate)
            {
                if (_inCallback > 0) { Refuse("Cue"); return false; }
                if (!_kinds.Contains("audio")) return false;
                var taken = false;
                try { taken = _audio.Cue(_host.Now(), id, direction); }
                catch (Exception e) when (Unwritable(e))
                {
                    Lose("audio", e);
                }
                EndWhenDone();  // the call may have been the one that reached the segment cap
                return taken;
            }
        }

        /// <summary>The visual event `id` started now.</summary>
        public bool Visual(string id, int direction = 0)
        {
            lock (_gate)
            {
                if (_inCallback > 0) { Refuse("Visual"); return false; }
                if (!_kinds.Contains("audio")) return false;
                var taken = false;
                try { taken = _audio.Visual(_host.Now(), id, direction); }
                catch (Exception e) when (Unwritable(e))
                {
                    Lose("audio", e);
                }
                EndWhenDone();  // the call may have been the one that reached the segment cap
                return taken;
            }
        }

        /// <summary>The value the game used for a control that has `applied` (`{"call": true}` when only the game knows it).</summary>
        public bool RecordApplied(string device, string control, double value)
        {
            lock (_gate)
            {
                if (_inCallback > 0) { Refuse("RecordApplied"); return false; }
                if (!_kinds.Contains("input")) return false;
                int[] target;
                if (!_names.TryGetValue(device + "/" + control, out target))
                {
                    _input.Session.Note("exporter.event_dropped", "reason", "unknown_control");
                    return false;
                }
                var taken = false;
                try { taken = _input.Applied(_host.Now(), target[0], target[1], Conversion.Millionths(value)); }
                catch (Exception e) when (Unwritable(e))
                {
                    Lose("input", e);
                }
                EndWhenDone();  // the call may have been the one that reached the segment cap
                return taken;
            }
        }

        /// <summary>The latest value of a counter of the game's own; one never set has no sample, and says so.</summary>
        public void Counter(string id, long value)
        {
            lock (_gate)
            {
                if (_options.AllowCapture && !string.IsNullOrEmpty(id)) _custom[id] = value;
            }
        }

        /// <summary>
        /// Ends the session: the last files are written and one summary returned. Safe to call at any time; from inside a
        /// callback of the game it stops nothing and the summary carries the refusal.
        /// </summary>
        public Summary Stop()
        {
            lock (_gate)
            {
                if (_inCallback > 0)
                {
                    var refused = new Summary { State = _kinds.Count > 0 ? Session.Running : Session.Idle };
                    refused.Notes.Add(InCallback("Stop"));
                    Refuse("Stop");
                    return refused;
                }
                if (_kinds.Count == 0 && _ended == null) return new Summary { State = Session.Idle };
                _stopping = true;
                try { return End(); }
                finally { _stopping = false; }
            }
        }

        private Summary End()
        {
            var summary = _ended ?? new Summary { State = Session.Stopped };
            foreach (var kind in _kinds.ToArray())  // a capture that fails here takes itself out of the list
            {
                try { Add(summary, StopKind(kind)); }
                catch (Exception e) when (Unwritable(e))
                {
                    Add(summary, Drop(kind, e, "stop"));
                    SayFailed("stop", e);
                }
            }
            _kinds.Clear();
            _ended = null;
            foreach (var path in summary.Files) Write("wrote " + Path.GetFileName(path));
            Write(Core.Text.Str((long)summary.Files.Count) + " file(s) written, " + Core.Text.Str(summary.Ignored) + " row(s) ignored");
            // One spool_failed line for the session, however many captures met the full disk; the summary keeps every note.
            var said = _saidFailure;
            Say(summary.Notes.FindAll(note =>
            {
                if (Core.Text.Str(note["code"]) != SpoolFailed) return true;
                var first = !said;
                said = true;
                return first;
            }));
            return summary;
        }

        /// <summary>
        /// The stop of the game's disposal. There is no later moment to stop at, so it is taken inside a callback too;
        /// nothing can start again before that callback returns. A `Stop` already running finishes by itself.
        /// </summary>
        internal void Finish()
        {
            lock (_gate)
            {
                if (_stopping) return;
                var inside = _inCallback;
                _inCallback = 0;
                try { Stop(); }
                finally { _inCallback = inside; }
            }
        }

        /// <summary>
        /// The stop of the end of the process, which .NET raises on a thread of its own. It waits a bounded time for the
        /// session: another thread holds it only for one operation (at most the writing of a segment), so two seconds is
        /// ample and exit stays prompt. A callback that called `Environment.Exit` holds it for ever: then nothing is
        /// touched, that capture's file is not written and the next start deletes its spool files.
        /// </summary>
        internal void FinishAtExit()
        {
            if (!Monitor.TryEnter(_gate, ExitWaitMs)) return;
            try { Finish(); }
            finally { Monitor.Exit(_gate); }
        }

        private static Obj InCallback(string call) { return new Obj().Set("code", XnaMessages.CallInCallback).Set("call", call); }

        /// <summary>The line of a refused call. Logged once: the log is a callback too, and may call again.</summary>
        private string Refuse(string call)
        {
            var line = XnaMessages.Line(InCallback(call));
            if (!_saidRefusal)
            {
                _saidRefusal = true;
                Write(line);
            }
            return line;
        }

        private const string SpoolFailed = "exporter.spool_failed";

        private static bool Unwritable(Exception e) { return e is IOException || e is UnauthorizedAccessException; }

        private static Obj Unwritten(string step, Exception e) { return new Obj().Set("code", SpoolFailed).Set("step", step).Set("error", (long)e.HResult); }

        /// <summary>Failed wins over exhausted, which wins over stopped.</summary>
        private static void Add(Summary summary, Summary part)
        {
            if (part.State == Session.Failed || part.State == Session.Exhausted && summary.State != Session.Failed) summary.State = part.State;
            summary.Files.AddRange(part.Files);
            summary.Ignored += part.Ignored;
            summary.Notes.AddRange(part.Notes);
        }

        /// <summary>
        /// The capture whose file call threw is given up: what it wrote stays, its spool files are closed and deleted (a
        /// deletion that fails is left to the next start) and a new one takes its place (the failed one may be half way
        /// through a file). Returns what it did; the caller keeps that and only then says it, with `SayFailed`.
        /// </summary>
        private Summary Drop(string kind, Exception e, string step)
        {
            var session = SessionOf(kind);
            if (session.State == Session.Running) session.Fail(Unwritten(step, e));
            var part = session.Summarize();
            Renew(kind);
            _kinds.Remove(kind);
            return part;
        }

        /// <summary>One line for a failed capture, once per session. The log may dispose the game: nothing may follow it.</summary>
        private void SayFailed(string step, Exception e)
        {
            if (_saidFailure) return;
            _saidFailure = true;
            Say(One(Unwritten(step, e)));
        }

        /// <summary>A capture lost while the session goes on.</summary>
        private void Lose(string kind, Exception e)
        {
            var part = Drop(kind, e, "write");
            if (_ended == null) _ended = new Summary { State = Session.Stopped };
            Add(_ended, part);
            SayFailed("write", e);
        }

        private void Renew(string kind)
        {
            if (kind == "stability") _stability.Abandon();
            else if (kind == "input") _input.Abandon();
            else if (kind == "audio") _audio.Abandon();
            else _perf.Abandon();
            if (kind == "stability") _stability = new StabilityCapture();
            else if (kind == "input") _input = new InputCapture();
            else if (kind == "audio") _audio = new AudioCapture();
            else _perf = new PerfCapture();
        }

        private Summary StopKind(string kind)
        {
            if (kind == "stability") return _stability.Stop();
            if (kind == "input") return _input.Stop();
            if (kind == "audio") return _audio.Stop();
            return _perf.Stop();
        }

        private Session SessionOf(string kind)
        {
            if (kind == "stability") return _stability.Session;
            if (kind == "input") return _input.Session;
            if (kind == "audio") return _audio.Session;
            return _perf.Session;
        }

        /// <summary>Ends the session by itself when no capture writes any more (the segment cap, a failed write).</summary>
        private void EndWhenDone()
        {
            foreach (var kind in _kinds)
            {
                if (SessionOf(kind).State == Session.Running) return;
            }
            Stop();
        }

        private void Write(string line)
        {
            _inCallback++;
            try { _options.Log?.Invoke("shipcheck: " + line); }
            catch (Exception) { }  // the game's own log: its failure is not the capture's, and there is nowhere to say it
            finally { _inCallback--; }
        }

        private string[] Say(IList<Obj> problems)
        {
            var lines = new string[problems.Count];
            for (var i = 0; i < lines.Length; i++)
            {
                lines[i] = XnaMessages.Line(problems[i]);
                Write(lines[i]);
            }
            return lines;
        }
    }
}
