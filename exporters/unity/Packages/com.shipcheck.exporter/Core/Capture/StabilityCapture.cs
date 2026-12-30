using System;
using System.Collections.Generic;
using System.IO;
using ShipCheck.Exporters.Core.Formats;

namespace ShipCheck.Exporters.Core.Capture
{
    /// <summary>
    /// The session stability capture (docs/exporters.md 3.7, docs/session-stability.md 2 and 8.2): a timer reads the
    /// counters the developer declared and each reading is one sample `[t, v]` of a resource, `t` in milliseconds of
    /// the session clock and `v` an integer in the declared unit. Samples go into one bounded spool per resource; a
    /// file is finished before a cap of the format and at the end. The header and the layout come from the canonical
    /// writer (the document with empty sample lists, split where each list sits), the rows are streamed in between,
    /// so the bytes are the writer's bytes and the memory held is the buffers plus one file of at most 6 MiB.
    ///
    /// Time is never read here: the caller passes `t` (a test, a synthetic clock; the seam, the engine's clock), so no
    /// wall-clock value can reach a file.
    /// </summary>
    public sealed class StabilityCapture
    {
        public const int BufferRows = 1024;
        public const int ChunkRows = 2048;
        public const string KindPrefix = "stab_";
        public const string ListHead = "\"samples\": [\n";
        public const string EmptyList = "\"samples\": [\n]}";
        public const int DefaultIntervalMs = 1000;

        public readonly Session Session = new Session();
        public long SamplesWritten;
        private List<object> _resources = new List<object>();
        private List<Spool> _spools = new List<Spool>();
        private long[] _counts = new long[0];
        private long[] _last = new long[0];
        private Obj _labels = new Obj();
        private object _warmup;
        private bool _continued;
        private long _head;
        private long _bytes;
        private long _fileSamples;
        private long _maxOwn = Rollover.ResourceSamples;
        private long _maxFile = Rollover.FileSamples;
        private long _interval = DefaultIntervalMs;
        private long _nextDue;

        /// <summary>
        /// Starts a capture. Besides the keys of Session.Begin: `resources` (the format's `id`, `kind`, `unit` and
        /// optional `maxGrowthPerMinute`, 1 to 16), `warmup_ms` (the game's own warm-up, left out when not given; a
        /// continuation file always declares 0), `name`, `engine`, `build` (labels: cleaned, left out when empty),
        /// `interval_ms` (the timer, 100 to 60000, default 1000), `max_samples` (per resource, 1 to 45000) and
        /// `max_file_samples` (1 to 180000). Returns the problems.
        /// </summary>
        public List<Obj> Start(Obj config)
        {
            var problems = Session.Begin(config, Rollover.Segments("session_stability"));
            if (problems.Count > 0) return problems;
            problems = Declare(config);
            Encoded head = null;
            if (problems.Count == 0)
            {
                head = Exporter.Encode("session_stability", Header(false));
                problems = head.Problems;
            }
            if (problems.Count > 0) return Refuse(problems);
            // E60: the game keeps its resources and may change them; the arrays below and every file follow the copy.
            _resources = (List<object>)Model.Copy(_resources);
            _head = head.Bytes.Length;
            SamplesWritten = 0;
            _nextDue = 0;
            _last = new long[_resources.Count];
            for (var i = 0; i < _last.Length; i++) _last[i] = -1;
            if (!BeginSegment(false)) return Refuse(new List<Obj> { new Obj().Set("code", "exporter.spool_failed").Set("step", "open").Set("error", (long)SpoolError()) });
            return new List<Obj>();
        }

        private List<Obj> Refuse(List<Obj> problems)
        {
            Session.State = Session.Idle;
            return problems;
        }

        private List<Obj> Declare(Obj config)
        {
            var resources = (config.Has("resources") ? config["resources"] : new List<object>()) as List<object>;
            if (resources == null) return Invalid("resources");
            var limits = new[]
            {
                new object[] { "interval_ms", (long)DefaultIntervalMs, 100L, 60000L },
                new object[] { "max_samples", (long)Rollover.ResourceSamples, 1L, (long)Rollover.ResourceSamples },
                new object[] { "max_file_samples", (long)Rollover.FileSamples, 1L, (long)Rollover.FileSamples },
            };
            var values = new long[limits.Length];
            for (var i = 0; i < limits.Length; i++)
            {
                long value;
                if (!Conf.Int(config, (string)limits[i][0], (long)limits[i][1], out value) || value < (long)limits[i][2] || value > (long)limits[i][3])
                {
                    return Invalid((string)limits[i][0]);
                }
                values[i] = value;
            }
            _interval = values[0];
            _maxOwn = values[1];
            _maxFile = values[2];
            _warmup = config.Get("warmup_ms");
            _resources = resources;
            _labels = new Obj();
            foreach (var key in new[] { "name", "engine", "build" })
            {
                var text = Check.CleanLabel(Conf.Str(config, key, ""));
                if (text != "") _labels[key] = text;
            }
            return new List<Obj>();
        }

        private static List<Obj> Invalid(string key)
        {
            return new List<Obj> { new Obj().Set("code", "exporter.config_invalid").Set("key", key) };
        }

        /// <summary>The model of a file without its samples; a continuation declares a warm-up of 0.</summary>
        private Obj Header(bool continued)
        {
            var resources = new List<object>();
            foreach (var resource in _resources)
            {
                var item = resource is Obj ? ((Obj)resource).Copy() : new Obj();
                item["samples"] = new List<object>();
                resources.Add(item);
            }
            var model = new Obj().Set("resources", resources);
            if (Session.Signature != "") model[Check.ExporterMember] = Session.Signature;
            var labels = _labels.Copy();
            if (continued) labels["warmupMs"] = 0L;
            else if (_warmup != null) labels["warmupMs"] = _warmup;
            if (labels.Count > 0) model["session"] = labels;
            return model;
        }

        /// <summary>Opens the spools of a file; false (with every spool of it deleted) when one cannot be created.</summary>
        private bool BeginSegment(bool continued)
        {
            _continued = continued;
            _bytes = 0;
            _fileSamples = 0;
            _counts = new long[_resources.Count];
            _spools = new List<Spool>();
            foreach (var resource in _resources)
            {
                var spool = new Spool();
                _spools.Add(spool);
                var id = resource is Obj ? Text.Str(((Obj)resource).Get("id")) : "";
                if (!spool.Open(Session.SpoolPath(KindPrefix + id), 2, BufferRows))
                {
                    DiscardSpools(true);
                    return false;
                }
            }
            return true;
        }

        private void DiscardSpools(bool keepError = false)
        {
            foreach (var spool in _spools) spool.Discard();
            if (!keepError) _spools = new List<Spool>();
        }

        private int SpoolError()
        {
            foreach (var spool in _spools) if (spool.Failed) return spool.Error;
            return 0;
        }

        /// <summary>
        /// True once per interval (the first call always): the caller reads the counters and calls Sample for each. The
        /// timer never catches up: a stall of the game gives one sample, not a burst.
        /// </summary>
        public bool TickDue(long t)
        {
            if (Session.State != Session.Running || t < _nextDue) return false;
            _nextDue = t + _interval;
            return true;
        }

        /// <summary>
        /// One reading of resource `index` (its position in `resources`): `t` in milliseconds, `v` in the declared unit.
        /// A row the format would refuse is dropped and counted (`exporter.sample_dropped`), never edited. Returns
        /// whether the row was taken.
        /// </summary>
        public bool Sample(int index, long t, long v)
        {
            if (Session.State != Session.Running)
            {
                Session.Ignored++;
                return false;
            }
            var reason = Refused(index, t, v);
            if (reason != "")
            {
                Session.Note("exporter.sample_dropped", "reason", reason);
                return false;
            }
            if (Rollover.StabilityFull(_counts[index], _fileSamples, _bytes, _head, _maxOwn, _maxFile))
            {
                if (!Roll())
                {
                    Session.Ignored++;
                    return false;
                }
            }
            if (!_spools[index].Put(t, v, 0, 0))
            {
                Session.Fail(new Obj().Set("code", "exporter.spool_failed").Set("step", "write").Set("error", (long)_spools[index].Error));
                DiscardSpools();
                return false;
            }
            _bytes += Rollover.Digits(t) + Rollover.Digits(v) + 5;
            _counts[index]++;
            _fileSamples++;
            SamplesWritten++;
            _last[index] = t;
            return true;
        }

        /// <summary>The reason a sample would be refused, "" when it is fine. Times of one resource strictly increase.</summary>
        private string Refused(int index, long t, long v)
        {
            if (index < 0 || index >= _resources.Count) return "unknown_resource";
            if (t < 0 || t > SessionStability.MaxT) return "time_range";
            if (t <= _last[index]) return "time_order";
            if (v < 0 || v > Check.MaxSafe) return "value_range";
            return "";
        }

        /// <summary>Finishes the file and starts the next one; false when the cap of files is reached or a write failed.</summary>
        private bool Roll()
        {
            Finish();
            if (Session.State != Session.Running) return false;
            if (!Session.MayWrite())
            {
                Session.Exhaust();
                return false;
            }
            if (!BeginSegment(true))
            {
                Session.Fail(new Obj().Set("code", "exporter.spool_failed").Set("step", "open").Set("error", (long)SpoolError()));
                return false;
            }
            return true;
        }

        /// <summary>Closes and deletes the spool files of a capture that is given up; nothing is written.</summary>
        internal void Abandon() { DiscardSpools(); }

        /// <summary>
        /// Ends the capture: the last file is written (a capture with no sample writes none) and the summary is returned.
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

        /// <summary>Writes the current file (header and layout from the canonical writer, samples from the spools).</summary>
        private void Finish()
        {
            if (_fileSamples == 0)
            {
                DiscardSpools();
                Session.Note("exporter.segment_empty");
                return;
            }
            var encoded = Exporter.Encode("session_stability", Header(_continued));
            string[] pieces = null;
            if (encoded.Ok) pieces = System.Text.Encoding.UTF8.GetString(encoded.Bytes).Split(new[] { EmptyList }, StringSplitOptions.None);
            if (!encoded.Ok || pieces.Length != _resources.Count + 1)
            {
                Session.Fail(!encoded.Ok ? encoded.Problems[0] : new Obj().Set("code", "exporter.spool_failed").Set("step", "layout").Set("error", 0L));
                DiscardSpools();
                return;
            }
            var output = new MemoryStream();
            for (var r = 0; r < _resources.Count; r++)
            {
                Append(output, pieces[r] + ListHead);
                if (!Stream(output, r))
                {
                    Session.Fail(new Obj().Set("code", "exporter.spool_failed").Set("step", "read").Set("error", (long)_spools[r].Error));
                    DiscardSpools();
                    return;
                }
                Append(output, _counts[r] > 0 ? "\n]}" : "]}");
            }
            Append(output, pieces[_resources.Count]);
            DiscardSpools();
            var result = Session.WriteSeries(SessionStability.Suffix, output.ToArray());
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

        /// <summary>Appends the rows of resource `r` as `[t,v]` lines joined with ",\n"; false when the spool cannot be read.</summary>
        private bool Stream(MemoryStream output, int r)
        {
            var left = _counts[r];
            if (left == 0) return true;
            if (!_spools[r].Rewind()) return false;
            while (left > 0)
            {
                var rows = _spools[r].Chunk((int)Math.Min(ChunkRows, left));
                var count = rows.Length / 2;
                if (count == 0) return false;
                var lines = new List<string>(count);
                for (var i = 0; i < count; i++) lines.Add("[" + Text.Str(rows[i * 2]) + "," + Text.Str(rows[i * 2 + 1]) + "]");
                Append(output, string.Join(",\n", lines));
                left -= count;
                if (left > 0) Append(output, ",\n");
            }
            return true;
        }
    }
}
