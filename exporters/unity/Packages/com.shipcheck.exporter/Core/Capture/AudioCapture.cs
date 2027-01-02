using System;
using System.Collections.Generic;
using System.IO;
using ShipCheck.Exporters.Core.Formats;

namespace ShipCheck.Exporters.Core.Capture
{
    /// <summary>
    /// The audio cue log capture (docs/exporters.md 3.6, docs/audio-cues.md 2 and 8.2): the developer declares the
    /// catalogue (the cues with their `role`, alternatives and direction, and the visual ids); the game reports each
    /// sound as `Cue(t, id, direction)` and each visual event as `Visual(t, id, direction)`. Rows `[t, index, d]` go
    /// into one bounded spool per array (`audioEvents`, `visualEvents`) and each file is written through the canonical
    /// writer, with the catalogue repeated in every file so that each stands alone.
    ///
    /// The exporter never classifies a cue: a cue without a `role` refuses the start (`exporter.cue_role_missing`, AC-2).
    /// Time is never read here: the caller passes `t` in microseconds of its session clock.
    ///
    /// Rollover is chosen, not forced (the backend judges a file alone, so a sound at the end of one file and its visual
    /// at the start of the next would be reported as uncovered): from about 90% of a cap the file ends at the first
    /// event that comes after a quiet moment, one longer than the largest window of the catalogue, with no sound and no
    /// visual inside it, so no sound has an open window across the cut. A file that reaches 100% of a cap ends at the
    /// next event whatever the gap, and says so (`exporter.rollover_forced`).
    /// </summary>
    public sealed class AudioCapture
    {
        public const int BufferRows = 4096;
        public const int ChunkRows = 2048;
        public const string KindAudio = "audio_ev";
        public const string KindVisual = "audio_vi";
        public const string AudioHead = "\"audioEvents\": [\n";
        public const string VisualHead = "],\n\"visualEvents\": [\n";
        public const string Tail = "]\n}\n";

        /// <summary>The backend's default window (`shipcheck.audio-cues.window-ms`): a cue with no `windowMs` of its own has it.</summary>
        public const int DefaultWindowMs = 200;

        public readonly Session Session = new Session();
        public long AudioWritten;
        public long VisualWritten;
        private List<object> _cues = new List<object>();
        private List<object> _visuals = new List<object>();
        private Obj _labels = new Obj();
        private Dictionary<string, int> _cueIndex = new Dictionary<string, int>();
        private Dictionary<string, int> _visualIndex = new Dictionary<string, int>();
        private bool[] _directional = new bool[0];
        private long _gap;
        private readonly Spool _audio = new Spool();
        private readonly Spool _visual = new Spool();
        private long _audioRows;
        private long _visualRows;
        private long _lastAudio = -1;
        private long _lastVisual = -1;
        private long _bytes;
        private long _head;
        private long _maxAudio = Rollover.AudioEvents;
        private long _maxVisual = Rollover.VisualEvents;

        /// <summary>
        /// Starts a capture. Besides the keys of Session.Begin: `cues` (the catalogue, each `{id, role, alternatives,
        /// directional?, windowMs?}`), `visuals` (the ids), `name`, `engine`, `build` (labels: cleaned, left out when
        /// empty), `window_ms` (the backend's default window, 1 to 10000, default 200), `max_audio` and `max_visual` (the
        /// caps at which a file is forced to end, 1 to 100000 and 1 to 150000). Returns the problems, none when it runs.
        /// </summary>
        public List<Obj> Start(Obj config)
        {
            var problems = Session.Begin(config, Rollover.Segments("audio_cues"));
            if (problems.Count > 0) return problems;
            problems = Declare(config);
            Encoded head = null;
            if (problems.Count == 0)
            {
                head = Exporter.Encode("audio_cues", Header());
                problems = head.Problems;
            }
            if (problems.Count > 0)
            {
                Session.State = Session.Idle;
                return problems;
            }
            // E60: the game keeps its catalogue and may change it; every file repeats the capture's own copy.
            _cues = (List<object>)Model.Copy(_cues);
            _visuals = (List<object>)Model.Copy(_visuals);
            _head = head.Bytes.Length;
            AudioWritten = 0;
            VisualWritten = 0;
            _lastAudio = -1;
            _lastVisual = -1;
            if (!BeginSegment())
            {
                Session.State = Session.Idle;
                return new List<Obj> { new Obj().Set("code", "exporter.spool_failed").Set("step", "open").Set("error", (long)SpoolError()) };
            }
            return new List<Obj>();
        }

        private static List<Obj> Invalid(string key)
        {
            return new List<Obj> { new Obj().Set("code", "exporter.config_invalid").Set("key", key) };
        }

        private List<Obj> Declare(Obj config)
        {
            var cues = (config.Has("cues") ? config["cues"] : new List<object>()) as List<object>;
            var visuals = (config.Has("visuals") ? config["visuals"] : new List<object>()) as List<object>;
            long window, mostAudio, mostVisual;
            var windowOk = Conf.Int(config, "window_ms", DefaultWindowMs, out window);
            var audioOk = Conf.Int(config, "max_audio", Rollover.AudioEvents, out mostAudio);
            var visualOk = Conf.Int(config, "max_visual", Rollover.VisualEvents, out mostVisual);
            if (cues == null || cues.Count == 0) return Invalid("cues");
            if (visuals == null) return Invalid("visuals");
            if (!windowOk || window < 1 || window > AudioCues.MaxWindowMs) return Invalid("window_ms");
            if (!audioOk || mostAudio < 1 || mostAudio > Rollover.AudioEvents) return Invalid("max_audio");
            if (!visualOk || mostVisual < 1 || mostVisual > Rollover.VisualEvents) return Invalid("max_visual");
            _cueIndex = new Dictionary<string, int>();
            var directional = new List<bool>();
            var gap = window;
            for (var i = 0; i < cues.Count; i++)
            {
                var cue = cues[i] as Obj;
                if (cue == null) return Invalid("cues");
                if (!cue.Has("role")) return new List<Obj> { new Obj().Set("code", "exporter.cue_role_missing").Set("cue", Text.Left(Text.Str(cue.Get("id")), 64)) };
                var id = cue.Get("id") as string;
                if (id != null && !_cueIndex.ContainsKey(id)) _cueIndex[id] = i;
                directional.Add(true.Equals(cue.Get("directional")));
                long own;
                if (Check.TryInt(cue.Get("windowMs"), out own) && own > gap) gap = own;
            }
            _visualIndex = new Dictionary<string, int>();
            for (var i = 0; i < visuals.Count; i++)
            {
                var id = visuals[i] as string;
                if (id != null && !_visualIndex.ContainsKey(id)) _visualIndex[id] = i;
            }
            _directional = directional.ToArray();
            _gap = gap * 1000;
            _cues = cues;
            _visuals = visuals;
            _maxAudio = mostAudio;
            _maxVisual = mostVisual;
            _labels = new Obj();
            foreach (var key in new[] { "name", "engine", "build" })
            {
                var text = Check.CleanLabel(Conf.Str(config, key, ""));
                if (text != "") _labels[key] = text;
            }
            return new List<Obj>();
        }

        /// <summary>The model of a file without its rows.</summary>
        private Obj Header()
        {
            var model = new Obj().Set("cues", _cues).Set("visuals", _visuals)
                .Set("audioEvents", new List<object>()).Set("visualEvents", new List<object>());
            if (Session.Signature != "") model[Check.ExporterMember] = Session.Signature;
            if (_labels.Count > 0) model["log"] = _labels;
            return model;
        }

        private bool BeginSegment()
        {
            _audioRows = 0;
            _visualRows = 0;
            _bytes = 0;
            var opened = _audio.Open(Session.SpoolPath(KindAudio), 3, BufferRows);
            if (opened) opened = _visual.Open(Session.SpoolPath(KindVisual), 3, BufferRows);
            if (!opened) DiscardSpools();
            return opened;
        }

        private void DiscardSpools()
        {
            _audio.Discard();
            _visual.Discard();
        }

        private int SpoolError()
        {
            return _audio.Failed ? _audio.Error : _visual.Error;
        }

        /// <summary>
        /// The sound of the cue `id` started at `t` (microseconds) and came from `direction` (0 to 8). A row the format
        /// would refuse is dropped and counted, never edited: an id that is not declared, a time out of range or back, a
        /// direction out of range (`exporter.cue_event_dropped`), and a direction that disagrees with the catalogue, a
        /// directional cue with 0 or any other cue with a sector (`exporter.direction_mismatch`). Returns whether a row was written.
        /// </summary>
        public bool Cue(long t, string id, int direction = 0) { return Take(false, t, id, direction); }

        /// <summary>The visual event `id` started at `t`, conveying `direction` (0 when it says nothing about direction).</summary>
        public bool Visual(long t, string id, int direction = 0) { return Take(true, t, id, direction); }

        private bool Take(bool isVisual, long t, string id, int direction)
        {
            if (Session.State != Session.Running)
            {
                Session.Ignored++;
                return false;
            }
            int found;
            var k = id != null && (isVisual ? _visualIndex : _cueIndex).TryGetValue(id, out found) ? found : -1;
            var reason = Refused(isVisual, t, k, direction);
            if (reason != "")
            {
                Session.Note("exporter.cue_event_dropped", "reason", reason);
                return false;
            }
            if (!isVisual && (direction > 0) != _directional[k])
            {
                Session.Note("exporter.direction_mismatch", "cue", id);
                return false;
            }
            if (_audioRows + _visualRows > 0 && !MakeRoom(isVisual, t))
            {
                Session.Ignored++;
                return false;
            }
            return Put(isVisual, t, k, direction);
        }

        /// <summary>The reason a row would be refused, "" when it is fine. The times of one array never go back; equal ones are legal.</summary>
        private string Refused(bool isVisual, long t, int k, int direction)
        {
            if (k < 0) return isVisual ? "unknown_visual" : "unknown_cue";
            if (t < 0 || t > Check.MaxSafe) return "time_range";
            if (t < (isVisual ? _lastVisual : _lastAudio)) return "time_order";
            if (direction < 0 || direction > AudioCues.Sectors) return "direction_range";
            return "";
        }

        /// <summary>
        /// Ends the file and starts the next when the row at `t` must not go into this one. False when the cap of files is
        /// reached or a write failed (the row is then counted as ignored).
        /// </summary>
        private bool MakeRoom(bool isVisual, long t)
        {
            var forced = Rollover.AudioHard(isVisual, _audioRows, _visualRows, _bytes, _head, _maxAudio, _maxVisual);
            var latest = Math.Max(_lastAudio, _lastVisual);
            var quiet = t - latest > _gap;
            if (forced == "" && !(quiet && Rollover.AudioSoft(_audioRows, _visualRows, _bytes, _head, _maxAudio, _maxVisual))) return true;
            if (!Roll()) return false;
            if (forced != "" && !quiet) Session.Note("exporter.rollover_forced", "reason", forced);
            return true;
        }

        /// <summary>Writes one row into the spool of its array and takes it into the state; false when the spool failed.</summary>
        private bool Put(bool isVisual, long t, int k, int direction)
        {
            var spool = isVisual ? _visual : _audio;
            if (!spool.Put(t, k, direction, 0))
            {
                Session.Fail(new Obj().Set("code", "exporter.spool_failed").Set("step", "write").Set("error", (long)spool.Error));
                DiscardSpools();
                return false;
            }
            _bytes += Rollover.Digits(t) + Rollover.Digits(k) + Rollover.Digits(direction) + 6;
            if (isVisual)
            {
                _visualRows++;
                VisualWritten++;
                _lastVisual = t;
            }
            else
            {
                _audioRows++;
                AudioWritten++;
                _lastAudio = t;
            }
            return true;
        }

        /// <summary>Finishes the file and starts the next one. False when the cap of files is reached or a write failed.</summary>
        private bool Roll()
        {
            Finish();
            if (Session.State != Session.Running) return false;
            if (!Session.MayWrite())
            {
                Session.Exhaust();
                return false;
            }
            if (!BeginSegment())
            {
                Session.Fail(new Obj().Set("code", "exporter.spool_failed").Set("step", "open").Set("error", (long)SpoolError()));
                return false;
            }
            return true;
        }

        /// <summary>Closes and deletes the spool files of a capture that is given up; nothing is written.</summary>
        internal void Abandon() { DiscardSpools(); }

        /// <summary>
        /// Ends the capture: the last file is written (a capture with no row writes none) and the summary is returned.
        /// Safe to call twice and when nothing runs.
        /// </summary>
        public Summary Stop()
        {
            if (Session.State == Session.Running)
            {
                Finish();
                if (Session.State == Session.Running) Session.State = Session.Stopped;
            }
            return Session.Summarize();
        }

        /// <summary>Writes the current file: the header from the canonical writer, the rows from the spools.</summary>
        private void Finish()
        {
            if (_audioRows + _visualRows == 0)
            {
                DiscardSpools();
                Session.Note("exporter.segment_empty");
                return;
            }
            var encoded = Exporter.Encode("audio_cues", Header());
            var text = "";
            var at = -1;
            if (encoded.Ok)
            {
                text = System.Text.Encoding.UTF8.GetString(encoded.Bytes);
                at = text.IndexOf(AudioHead, StringComparison.Ordinal);
            }
            if (!encoded.Ok || at < 0)
            {
                Session.Fail(!encoded.Ok ? encoded.Problems[0] : new Obj().Set("code", "exporter.spool_failed").Set("step", "layout").Set("error", 0L));
                DiscardSpools();
                return;
            }
            var output = new MemoryStream();
            Append(output, text.Substring(0, at) + AudioHead);
            var ok = Stream(output, _audio, _audioRows);
            if (ok)
            {
                Append(output, VisualHead);
                ok = Stream(output, _visual, _visualRows);
            }
            if (!ok)
            {
                Session.Fail(new Obj().Set("code", "exporter.spool_failed").Set("step", "read").Set("error", (long)SpoolError()));
                DiscardSpools();
                return;
            }
            Append(output, Tail);
            DiscardSpools();
            var result = Session.WriteSeries(AudioCues.Suffix, output.ToArray());
            if (!result.Ok)
            {
                Session.FailAll(result.Problems);
                return;
            }
            Session.Files.Add(result.Path);
        }

        private static void Append(MemoryStream output, string text)
        {
            var bytes = Text.Bytes(text);
            output.Write(bytes, 0, bytes.Length);
        }

        /// <summary>Appends the `count` rows of one spool as `[t,i,d]` lines, each followed by ",\n" except the last, then "\n".</summary>
        private static bool Stream(MemoryStream output, Spool spool, long count)
        {
            var left = count;
            if (left == 0) return true;
            if (!spool.Rewind()) return false;
            while (left > 0)
            {
                var rows = spool.Chunk((int)Math.Min(ChunkRows, left));
                var got = rows.Length / 3;
                if (got == 0) return false;
                var lines = new List<string>(got);
                for (var i = 0; i < got; i++) lines.Add("[" + Text.Str(rows[i * 3]) + "," + Text.Str(rows[i * 3 + 1]) + "," + Text.Str(rows[i * 3 + 2]) + "]");
                Append(output, string.Join(",\n", lines));
                left -= got;
                Append(output, left > 0 ? ",\n" : "\n");
            }
            return true;
        }
    }
}
