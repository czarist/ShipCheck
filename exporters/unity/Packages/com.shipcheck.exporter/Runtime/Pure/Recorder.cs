using System;
using System.Collections.Generic;
using System.IO;
using ShipCheck.Exporters.Core;
using ShipCheck.Exporters.Core.Capture;

namespace ShipCheck.Exporters.Runtime
{
    /// <summary>
    /// The runtime capture of the Unity exporter (docs/exporters.md 4.3), the port of the Godot `ShipCheck` node: it
    /// wires the Core's performance, session stability, input sequence and audio cue captures to the answers of an
    /// <see cref="IHost"/>. Glue only: every format rule is in the Core. Plain C# with no engine type, so its logic is
    /// tested here without Unity; what the host reads from Unity is not.
    ///
    /// Options (an Obj, the capture settings JSON laid under the start options; any other member is refused):
    ///   kinds           ["performance", "stability", "input", "audio"] (default performance)
    ///   folder          relative folder below the data folder (default output_folder, `shipcheck`; `..` and absolute refused)
    ///   output_folder   same, from the settings
    ///   stem, session_name   the file name stem, else `session_name` (default `session`) and the start stamp
    ///   max_segments    files per capture before it stops, 1 to 999 (default: the number the backend judges)
    ///   scenes, budget, name, hardware       performance (scene path or name to scene id, the budget copied as given)
    ///   stability       {resources, interval_ms, warmup_ms, name, build}
    ///   input           {devices, name, profile}
    ///   audio           {cues, visuals, window_ms, name, build}
    /// </summary>
    public sealed class Recorder
    {
        public static readonly string[] Keys = { "kinds", "folder", "output_folder", "session_name", "stem", "max_segments", "scenes", "budget", "name", "hardware", "stability", "input", "audio" };
        private static readonly string[] StabilityKeys = { "resources", "interval_ms", "warmup_ms", "name", "build" };
        private static readonly string[] InputKeys = { "devices", "name", "profile" };
        private static readonly string[] AudioKeys = { "cues", "visuals", "window_ms", "name", "build" };
        public const string DefaultFolder = "shipcheck";
        public const string DefaultName = "session";

        public readonly PerfCapture Perf = new PerfCapture();
        public readonly StabilityCapture Stability = new StabilityCapture();
        public readonly InputCapture Recording = new InputCapture();
        public readonly AudioCapture Audio = new AudioCapture();

        private readonly IHost _host;
        private readonly bool _allowRelease;
        private List<string> _kinds = new List<string>();
        private string _scene = "";
        private List<string> _ids = new List<string>();
        private List<string> _sources = new List<string>();
        private readonly Dictionary<string, long> _custom = new Dictionary<string, long>();
        private string[] _pollWhich = new string[0];
        private int[] _pollCode = new int[0], _pollDevice = new int[0], _pollControl = new int[0];
        private List<AppliedSpec> _applied = new List<AppliedSpec>();
        private List<string> _appliedTypes = new List<string>();
        private Dictionary<string, int[]> _names = new Dictionary<string, int[]>();

        public Recorder(IHost host, bool allowRelease)
        {
            _host = host;
            _allowRelease = allowRelease;
        }

        /// <summary>Whether any capture of the session is still writing.</summary>
        public bool Running
        {
            get
            {
                foreach (var kind in _kinds)
                {
                    if (SessionOf(kind).State == Session.Running) return true;
                }
                return false;
            }
        }

        /// <summary>Whether a session was started and not yet stopped.</summary>
        public bool Started { get { return _kinds.Count > 0; } }

        public IReadOnlyList<string> Kinds { get { return _kinds; } }

        private Session SessionOf(string kind)
        {
            if (kind == "stability") return Stability.Session;
            if (kind == "input") return Recording.Session;
            if (kind == "audio") return Audio.Session;
            return Perf.Session;
        }

        private static List<Obj> One(Obj problem) { return new List<Obj> { problem }; }

        private static string Str(Obj from, string key) { return from.Get(key) as string ?? ""; }

        /// <summary>Starts the captures: all or nothing. Returns the problems, none when they run.</summary>
        public List<Obj> Start(Obj options)
        {
            if (Started && Running) return One(new Obj().Set("code", "exporter.capture_already_running"));
            _kinds = new List<string>();
            foreach (var key in options.Keys)
            {
                if (Array.IndexOf(Keys, key) < 0) return One(SeamConfig.Invalid(key));
            }
            var wanted = Wanted(options);
            if (wanted == null) return One(SeamConfig.Invalid("kinds"));
            var segments = 0L;
            if (options.Has("max_segments") && (!Check.TryInt(options["max_segments"], out segments) || segments < 1 || segments > Sink.MaxSerial))
            {
                return One(SeamConfig.Invalid("max_segments"));
            }
            var relative = options.Has("folder") ? options["folder"] : options.Has("output_folder") ? options["output_folder"] : DefaultFolder;
            var inside = relative is string ? Sink.Inside(_host.DataFolder, (string)relative) : null;
            if (inside == null || !inside.Ok) return inside == null ? One(SeamConfig.Invalid("folder")) : inside.Problems;
            if (options.Has("stem") && !(options["stem"] is string)) return One(SeamConfig.Invalid("stem"));
            if (options.Has("session_name") && !(options["session_name"] is string)) return One(SeamConfig.Invalid("session_name"));
            foreach (var section in new[] { "stability", "input", "audio" })
            {
                if (options.Has(section) && !(options[section] is Obj)) return One(SeamConfig.Invalid(section));
            }
            try
            {
                Directory.CreateDirectory(inside.Path);
            }
            catch (IOException)
            {
                return One(new Obj().Set("code", "exporter.destination_missing").Set("folder", inside.Path));
            }
            catch (UnauthorizedAccessException)
            {
                return One(new Obj().Set("code", "exporter.destination_missing").Set("folder", inside.Path));
            }
            var stem = options.Has("stem") ? (string)options["stem"] : (options.Has("session_name") ? (string)options["session_name"] : DefaultName) + "-" + _host.Stamp();
            var basis = new Obj().Set("requested", true).Set("debug_build", _host.DebugBuild).Set("allow_release", _allowRelease)
                .Set("folder", inside.Path).Set("stem", stem);
            if (segments > 0) basis.Set("max_segments", segments);
            var started = new List<string>();
            foreach (var kind in wanted)
            {
                var problems = StartKind(kind, options, basis.Copy());
                if (problems.Count > 0)
                {
                    foreach (var earlier in started) CaptureStop(earlier);
                    return problems;
                }
                started.Add(kind);
                basis["discard_stale"] = false;  // the first capture cleared the folder; the others' spool files are live
            }
            _kinds = started;
            _scene = "";
            _custom.Clear();
            return new List<Obj>();
        }

        /// <summary>The captures asked for, in the order of Guard.KindNames; null when a name is not one or repeats.</summary>
        private static List<string> Wanted(Obj options)
        {
            var asked = options.Has("kinds") ? options["kinds"] as List<object> : new List<object> { "performance" };
            if (asked == null || asked.Count == 0) return null;
            foreach (var kind in asked)
            {
                if (!(kind is string) || Array.IndexOf(Guard.KindNames, (string)kind) < 0) return null;
            }
            var wanted = new List<string>();
            foreach (var kind in Guard.KindNames)
            {
                if (asked.Contains(kind)) wanted.Add(kind);
            }
            return wanted.Count == asked.Count ? wanted : null;
        }

        private static Obj Section(Obj options, string key, string[] allowed, out List<Obj> problems)
        {
            problems = new List<Obj>();
            var section = options.Has(key) ? options[key] as Obj : new Obj();
            if (section == null)
            {
                problems.Add(SeamConfig.Invalid(key));
                return new Obj();
            }
            foreach (var name in section.Keys)
            {
                if (Array.IndexOf(allowed, name) < 0)
                {
                    problems.Add(SeamConfig.Invalid(key + "." + name));
                    break;
                }
            }
            return section;
        }

        private static void Label(Obj into, Obj from, string key)
        {
            if (from.Has(key)) into[key] = from[key];
        }

        private List<Obj> StartKind(string kind, Obj options, Obj config)
        {
            if (kind == "stability") return StartStability(options, config);
            if (kind == "input") return StartInput(options, config);
            if (kind == "audio") return StartAudio(options, config);
            config["metrics"] = new List<object> { PerfCapture.Memory };  // no per-frame draw-call counter outside the editor's own stats: left out, never faked
            config["scenes"] = options.Has("scenes") ? options["scenes"] : new Obj();
            config["budget"] = options.Has("budget") ? options["budget"] : new Obj();
            Label(config, options, "name");
            Label(config, options, "hardware");
            config["engine"] = _host.Engine;
            return Perf.Start(config);
        }

        private List<Obj> StartStability(Obj options, Obj config)
        {
            List<Obj> bad;
            var given = Section(options, "stability", StabilityKeys, out bad);
            if (bad.Count > 0) return bad;
            var parsed = Counters.Parse(given.Get("resources"), UnityTables.Counters());
            if (!parsed.Ok) return parsed.Problems;
            config["resources"] = new List<object>(parsed.Resources);
            Label(config, given, "interval_ms");
            Label(config, given, "warmup_ms");
            Label(config, given, "name");
            Label(config, given, "build");
            config["engine"] = _host.Engine;
            var problems = Stability.Start(config);
            if (problems.Count > 0) return problems;
            _ids = new List<string>();
            foreach (var resource in parsed.Resources) _ids.Add((string)resource["id"]);
            _sources = parsed.Sources;
            return problems;
        }

        private List<Obj> StartInput(Obj options, Obj config)
        {
            List<Obj> bad;
            var given = Section(options, "input", InputKeys, out bad);
            if (bad.Count > 0) return bad;
            var map = InputMapping.Parse(given.Get("devices"), UnityTables.Inputs());
            if (!map.Ok) return map.Problems;
            if (map.Sources.Count > 0 && !_host.RawInput)
            {
                return One(new Obj().Set("code", "exporter.input_mapping_invalid").Set("device", "").Set("control", "").Set("reason", "source_unavailable"));
            }
            var pairs = new List<object>();
            var types = new List<string>();
            foreach (var spec in map.Applied)
            {
                pairs.Add(new List<object> { (long)spec.Device, (long)spec.Control });
                var controls = (List<object>)((Obj)map.Devices[spec.Device])["controls"];
                types.Add((string)((Obj)controls[spec.Control])["type"]);
            }
            config["devices"] = new List<object>(map.Devices);
            config["applied"] = pairs;
            Label(config, given, "name");
            Label(config, given, "profile");
            var problems = Recording.Start(config);
            if (problems.Count > 0) return problems;
            var keys = new List<string>(map.Sources.Keys);
            keys.Sort(StringComparer.Ordinal);
            _pollWhich = new string[keys.Count];
            _pollCode = new int[keys.Count];
            _pollDevice = new int[keys.Count];
            _pollControl = new int[keys.Count];
            for (var i = 0; i < keys.Count; i++)
            {
                var at = keys[i].IndexOf(':');
                _pollWhich[i] = keys[i].Substring(0, at);
                _pollCode[i] = int.Parse(keys[i].Substring(at + 1), System.Globalization.CultureInfo.InvariantCulture);
                _pollDevice[i] = map.Sources[keys[i]].Device;
                _pollControl[i] = map.Sources[keys[i]].Control;
            }
            _applied = map.Applied;
            _appliedTypes = types;
            _names = map.Names;
            Recording.Begin(_host.Now());
            return problems;
        }

        private List<Obj> StartAudio(Obj options, Obj config)
        {
            List<Obj> bad;
            var given = Section(options, "audio", AudioKeys, out bad);
            if (bad.Count > 0) return bad;
            Label(config, given, "cues");
            Label(config, given, "visuals");
            Label(config, given, "window_ms");
            Label(config, given, "name");
            Label(config, given, "build");
            config["engine"] = _host.Engine;
            return Audio.Start(config);
        }

        /// <summary>One frame, `deltaSeconds` the engine's own frame time. Runs the timer of the stability series and polls the input. Returns whether any capture still writes.</summary>
        public bool Frame(double deltaSeconds)
        {
            if (_kinds.Count == 0) return false;
            var t = _host.Now();
            if (_kinds.Contains("performance"))
            {
                WatchScene(t);
                Perf.Frame(t, Conversion.Usec(deltaSeconds), 0, _host.Counter("memory_total"));
            }
            if (_kinds.Contains("stability")) SampleStability(t);
            if (_kinds.Contains("input"))
            {
                Poll(t);
                SampleApplied(t);
            }
            return Running;
        }

        private void WatchScene(long t)
        {
            var path = _host.ScenePath;
            if (path == "" || path == _scene) return;
            _scene = path;
            Perf.Scene(t, path);
        }

        /// <summary>One reading of every counter when the timer is due (`t` in microseconds, the series is in milliseconds).</summary>
        private void SampleStability(long t)
        {
            var at = t / 1000;
            if (!Stability.TickDue(at)) return;
            for (var i = 0; i < _ids.Count; i++)
            {
                long value;
                if (_sources[i] != "") value = _host.Counter(_sources[i]);
                else if (!_custom.TryGetValue(_ids[i], out value)) value = -1;
                if (value < 0)
                {
                    Stability.Session.Note("exporter.sample_dropped", "reason", "no_value");
                    continue;
                }
                Stability.Sample(i, at, value);
            }
        }

        /// <summary>The raw state of every polled key and button, once per frame: the Core writes a row only on a change.</summary>
        private void Poll(long t)
        {
            for (var i = 0; i < _pollWhich.Length; i++)
            {
                Recording.Event(t, _pollDevice[i], _pollControl[i], Conversion.Button(_host.Down(_pollWhich[i], _pollCode[i])));
            }
        }

        /// <summary>What the game used: an axis after the engine's own dead zone, a button as pressed. A control with `{call: true}` waits for <see cref="RecordApplied"/>.</summary>
        private void SampleApplied(long t)
        {
            for (var i = 0; i < _applied.Count; i++)
            {
                var spec = _applied[i];
                if (spec.Call) continue;
                long value;
                if (spec.Action != "" && _appliedTypes[i] == "button") value = Conversion.Button(_host.AppliedButton(spec.Action));
                else if (spec.Action != "") value = Conversion.Millionths(_host.AppliedAxis(spec.Action));
                else if (spec.Negative == spec.Positive) value = Conversion.Millionths(_host.AppliedAxis(spec.Positive));
                else value = Conversion.Millionths(Math.Max(-1.0, Math.Min(1.0, _host.AppliedAxis(spec.Positive) - _host.AppliedAxis(spec.Negative))));
                Recording.Applied(t, spec.Device, spec.Control, value);
            }
        }

        public bool Cue(string id, int direction) { return _kinds.Contains("audio") && Audio.Cue(_host.Now(), id, direction); }

        public bool Visual(string id, int direction) { return _kinds.Contains("audio") && Audio.Visual(_host.Now(), id, direction); }

        /// <summary>The latest value of a counter of the developer's own; a counter never set has no sample, and says so.</summary>
        public void Counter(string id, long value) { _custom[id] = value; }

        public bool MarkScene(string path)
        {
            if (!_kinds.Contains("performance")) return false;
            _scene = path;
            return Perf.Scene(_host.Now(), path);
        }

        public bool InputValue(string device, string control, double value) { return Row(false, device, control, value); }

        public bool RecordApplied(string device, string control, double value) { return Row(true, device, control, value); }

        private bool Row(bool applied, string device, string control, double value)
        {
            if (!_kinds.Contains("input")) return false;
            int[] target;
            if (!_names.TryGetValue(device + "/" + control, out target))
            {
                Recording.Session.Note("exporter.event_dropped", "reason", "unknown_control");
                return false;
            }
            var at = _host.Now();
            var millionths = Conversion.Millionths(value);
            return applied ? Recording.Applied(at, target[0], target[1], millionths) : Recording.Event(at, target[0], target[1], millionths);
        }

        private Summary CaptureStop(string kind)
        {
            if (kind == "stability") return Stability.Stop();
            if (kind == "input") return Recording.Stop();
            if (kind == "audio") return Audio.Stop();
            return Perf.Stop();
        }

        /// <summary>Ends every started capture, writes the last files and returns one summary (failed, else exhausted, else stopped; the files, the rows ignored and the counted notes).</summary>
        public Summary Stop()
        {
            var parts = new List<Summary>();
            foreach (var kind in _kinds) parts.Add(CaptureStop(kind));
            _kinds = new List<string>();
            var summary = new Summary { State = parts.Count > 0 ? parts[0].State : Session.Idle };
            var failed = false;
            var exhausted = false;
            foreach (var part in parts)
            {
                failed |= part.State == Session.Failed;
                exhausted |= part.State == Session.Exhausted;
                summary.Files.AddRange(part.Files);
                summary.Ignored += part.Ignored;
                summary.Notes.AddRange(part.Notes);
            }
            if (failed) summary.State = Session.Failed;
            else if (exhausted) summary.State = Session.Exhausted;
            else if (parts.Count > 1) summary.State = Session.Stopped;
            return summary;
        }
    }
}
