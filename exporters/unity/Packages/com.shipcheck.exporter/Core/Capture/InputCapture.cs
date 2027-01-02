using System;
using System.Collections.Generic;
using System.IO;
using ShipCheck.Exporters.Core.Formats;

namespace ShipCheck.Exporters.Core.Capture
{
    /// <summary>
    /// The input sequence recording (docs/exporters.md 3.5, docs/input-sequence.md 3 and 8.2): rows `[t, d, c, v]` of the
    /// raw input go into `events` and, for the controls the developer mapped, the value the game used into `applied`;
    /// `t` in microseconds of the session clock, `v` an integer count of millionths. Each array has a bounded spool; a
    /// file is finished before a cap of the format (450000 rows of 500000, or 6 MiB) and at the end, and each file
    /// stands alone: its header repeats the devices and controls, and it starts with one row per control with the
    /// value in force (and per mapped control for `applied`), so a resting stick is evidence of rest. Rows are written
    /// on a change only. Written through the canonical writer: the document with empty arrays is split where `events`
    /// begins, so the bytes are the writer's bytes.
    ///
    /// Time is never read here: the caller passes `t`, so no wall-clock value can reach a file. A control holds the
    /// value 0 until its first row (a key held when the session starts shows as released until it changes).
    /// </summary>
    public sealed class InputCapture
    {
        public const int BufferRows = 4096;
        public const int ChunkRows = 2048;
        public const string KindEvents = "input_ev";
        public const string KindApplied = "input_ap";
        public const string EventsHead = "\"events\": [\n";
        public const string AppliedHead = "],\n\"applied\": [\n";
        public const string Tail = "]\n}\n";

        public readonly Session Session = new Session();
        public long RowsWritten;
        public long Unchanged;
        private List<object> _devices = new List<object>();
        private int[] _deviceOf = new int[0];
        private int[] _controlOf = new int[0];
        private int[] _first = new int[0];
        private List<string> _types = new List<string>();
        private bool[] _mapped = new bool[0];
        private long[] _raw = new long[0];
        private long[] _used = new long[0];
        private Obj _labels = new Obj();
        private bool _hasApplied;
        private readonly Spool _events = new Spool();
        private readonly Spool _applied = new Spool();
        private long _lastEvents = -1;
        private long _lastApplied = -1;
        private long _rows;
        private long _bytes;
        private long _head;
        private long _maxRows = Rollover.InputRows;
        private bool _begun;

        /// <summary>
        /// Starts a capture. Besides the keys of Session.Begin: `devices` (the format's devices, 1 to 8), `applied` (a list
        /// of `[device index, control index]` pairs that have an `applied` series; none: no `applied` member), `name` and
        /// `profile` (labels: cleaned, left out when empty) and `max_rows` (1 to 450000). Returns the problems.
        /// </summary>
        public List<Obj> Start(Obj config)
        {
            var problems = Session.Begin(config, Rollover.Segments("input_sequence"));
            if (problems.Count > 0) return problems;
            problems = Declare(config);
            Encoded head = null;
            if (problems.Count == 0)
            {
                head = Exporter.Encode("input_sequence", Header());
                problems = head.Problems;
            }
            if (problems.Count > 0) return Refuse(problems);
            // E60: the game keeps its devices and may change them; every file repeats the capture's own copy.
            _devices = (List<object>)Model.Copy(_devices);
            _head = head.Bytes.Length;
            RowsWritten = 0;
            Unchanged = 0;
            _lastEvents = -1;
            _lastApplied = -1;
            _begun = false;
            if (!BeginSegment()) return Refuse(new List<Obj> { new Obj().Set("code", "exporter.spool_failed").Set("step", "open").Set("error", (long)SpoolError()) });
            return new List<Obj>();
        }

        private List<Obj> Refuse(List<Obj> problems)
        {
            Session.State = Session.Idle;
            return problems;
        }

        private static List<Obj> Invalid(string key)
        {
            return new List<Obj> { new Obj().Set("code", "exporter.config_invalid").Set("key", key) };
        }

        private List<Obj> Declare(Obj config)
        {
            var devices = (config.Has("devices") ? config["devices"] : new List<object>()) as List<object>;
            var pairs = (config.Has("applied") ? config["applied"] : new List<object>()) as List<object>;
            long wanted;
            var wantedOk = Conf.Int(config, "max_rows", Rollover.InputRows, out wanted);
            if (devices == null) return Invalid("devices");
            if (pairs == null) return Invalid("applied");
            if (!wantedOk || wanted < 1 || wanted > Rollover.InputRows) return Invalid("max_rows");
            _maxRows = wanted;
            _devices = devices;
            var deviceOf = new List<int>();
            var controlOf = new List<int>();
            var first = new List<int>();
            _types = new List<string>();
            for (var d = 0; d < devices.Count; d++)
            {
                var device = devices[d] as Obj;
                var controls = device == null ? null : device.Get("controls") as List<object>;
                if (controls == null) return Invalid("devices");
                first.Add(deviceOf.Count);
                for (var c = 0; c < controls.Count; c++)
                {
                    var control = controls[c] as Obj;
                    var type = control == null ? null : control.Get("type") as string;
                    if (type == null) return Invalid("devices");
                    deviceOf.Add(d);
                    controlOf.Add(c);
                    _types.Add(type);
                }
            }
            _deviceOf = deviceOf.ToArray();
            _controlOf = controlOf.ToArray();
            _first = first.ToArray();
            var total = _deviceOf.Length;
            _raw = new long[total];
            _used = new long[total];
            _mapped = new bool[total];
            foreach (var pair in pairs)
            {
                var k = -1;
                var items = pair as List<object>;
                long device, control;
                if (items != null && items.Count == 2 && Check.TryInt(items[0], out device) && Check.TryInt(items[1], out control)) k = Index(device, control);
                if (k < 0) return Invalid("applied");
                _mapped[k] = true;
            }
            _hasApplied = pairs.Count > 0;
            _labels = new Obj();
            foreach (var key in new[] { "name", "profile" })
            {
                var text = Check.CleanLabel(Conf.Str(config, key, ""));
                if (text != "") _labels[key] = text;
            }
            return new List<Obj>();
        }

        /// <summary>The model of a file without its rows.</summary>
        private Obj Header()
        {
            var model = new Obj().Set("devices", _devices).Set("events", new List<object>());
            if (_hasApplied) model["applied"] = new List<object>();
            if (Session.Signature != "") model[Check.ExporterMember] = Session.Signature;
            if (_labels.Count > 0) model["recording"] = _labels;
            return model;
        }

        /// <summary>The position of a control in the flat arrays, -1 when the device or the control does not exist.</summary>
        private int Index(long d, long c)
        {
            if (d < 0 || d >= _first.Length || c < 0) return -1;
            var k = _first[d] + c;
            if (k >= _deviceOf.Length || _deviceOf[k] != d) return -1;
            return (int)k;
        }

        private bool BeginSegment()
        {
            _rows = 0;
            _bytes = 0;
            var opened = _events.Open(Session.SpoolPath(KindEvents), 4, BufferRows);
            if (opened && _hasApplied) opened = _applied.Open(Session.SpoolPath(KindApplied), 4, BufferRows);
            if (!opened) DiscardSpools();
            return opened;
        }

        private void DiscardSpools()
        {
            _events.Discard();
            _applied.Discard();
        }

        private int SpoolError()
        {
            return _events.Failed ? _events.Error : _applied.Error;
        }

        /// <summary>
        /// Starts the recording at `t`: one row per control with its value, which is 0 (and for each mapped control one
        /// `applied` row). Called by the first row when the caller has not; the seam calls it at the start.
        /// </summary>
        public bool Begin(long t)
        {
            if (Session.State != Session.Running || _begun) return false;
            if (t < 0 || t > Check.MaxSafe)
            {
                Session.Note("exporter.event_dropped", "reason", "time_range");
                return false;
            }
            _begun = true;
            Seed(t);
            return true;
        }

        /// <summary>One row per control with the value in force, at `t` or at the last time of its array if that is later.</summary>
        private void Seed(long t)
        {
            for (var k = 0; k < _deviceOf.Length; k++)
            {
                if (!Put(false, Math.Max(t, _lastEvents), k, _raw[k])) return;
                if (_mapped[k] && !Put(true, Math.Max(t, _lastApplied), k, _used[k])) return;
            }
        }

        /// <summary>
        /// One raw row: control `c` of device `d` is at `v` (millionths) from `t`. A row the format would refuse is
        /// dropped and counted (`exporter.event_dropped`), never edited; a value equal to the one in force is not a
        /// change and is not written (counted in `Unchanged`). Returns whether a row was written.
        /// </summary>
        public bool Event(long t, int d, int c, long v) { return Take(false, t, d, c, v); }

        /// <summary>One row of what the game used, for a control that has an `applied` series.</summary>
        public bool Applied(long t, int d, int c, long v) { return Take(true, t, d, c, v); }

        private bool Take(bool isApplied, long t, int d, int c, long v)
        {
            if (Session.State != Session.Running)
            {
                Session.Ignored++;
                return false;
            }
            var k = Index(d, c);
            var reason = Refused(isApplied, t, k, v);
            if (reason != "")
            {
                Session.Note("exporter.event_dropped", "reason", reason);
                return false;
            }
            if (!_begun)
            {
                _begun = true;
                Seed(t);
                if (Session.State != Session.Running) return false;
            }
            if (v == (isApplied ? _used[k] : _raw[k]))
            {
                Unchanged++;
                return false;
            }
            if (Rollover.InputFull(_rows, _bytes, _head, _maxRows))
            {
                if (!Roll(t))
                {
                    Session.Ignored++;
                    return false;
                }
            }
            return Put(isApplied, t, k, v);
        }

        /// <summary>The reason a row would be refused, "" when it is fine. Times of one array never go back; equal ones are legal.</summary>
        private string Refused(bool isApplied, long t, int k, long v)
        {
            if (k < 0) return "unknown_control";
            if (isApplied && !_mapped[k]) return "not_mapped";
            if (t < 0 || t > Check.MaxSafe) return "time_range";
            if (t < (isApplied ? _lastApplied : _lastEvents)) return "time_order";
            var type = _types[k];
            var low = type == "axis" ? -InputSequence.One : 0;
            if (v < low || v > InputSequence.One || (type == "button" && v != 0 && v != InputSequence.One)) return "value_range";
            return "";
        }

        /// <summary>Writes one row into the spool of its array and takes it into the state; false when the spool failed.</summary>
        private bool Put(bool isApplied, long t, int k, long v)
        {
            var spool = isApplied ? _applied : _events;
            if (!spool.Put(t, _deviceOf[k], _controlOf[k], v))
            {
                Session.Fail(new Obj().Set("code", "exporter.spool_failed").Set("step", "write").Set("error", (long)spool.Error));
                DiscardSpools();
                return false;
            }
            _bytes += Rollover.Digits(t) + Rollover.Digits(_deviceOf[k]) + Rollover.Digits(_controlOf[k]) + Rollover.DecimalLength(v) + 7;
            _rows++;
            RowsWritten++;
            if (isApplied)
            {
                _used[k] = v;
                _lastApplied = t;
            }
            else
            {
                _raw[k] = v;
                _lastEvents = t;
            }
            return true;
        }

        /// <summary>
        /// Finishes the file and starts the next one at time `t`, which opens with the values in force. False when the
        /// cap of files is reached or a write failed.
        /// </summary>
        private bool Roll(long t)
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
            Seed(t);
            return Session.State == Session.Running;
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
            if (_rows == 0)
            {
                DiscardSpools();
                Session.Note("exporter.segment_empty");
                return;
            }
            var encoded = Exporter.Encode("input_sequence", Header());
            var text = "";
            var at = -1;
            if (encoded.Ok)
            {
                text = System.Text.Encoding.UTF8.GetString(encoded.Bytes);
                at = text.IndexOf(EventsHead, StringComparison.Ordinal);
            }
            if (!encoded.Ok || at < 0)
            {
                Session.Fail(!encoded.Ok ? encoded.Problems[0] : new Obj().Set("code", "exporter.spool_failed").Set("step", "layout").Set("error", 0L));
                DiscardSpools();
                return;
            }
            var output = new MemoryStream();
            Append(output, text.Substring(0, at) + EventsHead);
            var ok = Stream(output, _events);
            if (ok && _hasApplied)
            {
                Append(output, AppliedHead);
                ok = Stream(output, _applied);
            }
            if (!ok)
            {
                Session.Fail(new Obj().Set("code", "exporter.spool_failed").Set("step", "read").Set("error", (long)SpoolError()));
                DiscardSpools();
                return;
            }
            Append(output, Tail);
            DiscardSpools();
            var result = Session.WriteSeries(InputSequence.Suffix, output.ToArray());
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

        /// <summary>Appends the rows of one spool as `[t,d,c,v]` lines, each followed by ",\n" except the last, then "\n".</summary>
        private static bool Stream(MemoryStream output, Spool spool)
        {
            var left = spool.Rows;
            if (left == 0) return true;
            if (!spool.Rewind()) return false;
            while (left > 0)
            {
                var rows = spool.Chunk((int)Math.Min(ChunkRows, left));
                var count = rows.Length / 4;
                if (count == 0) return false;
                var lines = new List<string>(count);
                for (var i = 0; i < count; i++)
                {
                    var at = i * 4;
                    lines.Add("[" + Text.Str(rows[at]) + "," + Text.Str(rows[at + 1]) + "," + Text.Str(rows[at + 2]) + "," + Text.Millionths(rows[at + 3]) + "]");
                }
                Append(output, string.Join(",\n", lines));
                left -= count;
                Append(output, left > 0 ? ",\n" : "\n");
            }
            return true;
        }
    }
}
