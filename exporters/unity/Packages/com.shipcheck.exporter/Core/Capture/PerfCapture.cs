using System;
using System.Collections.Generic;
using System.IO;
using System.Text;
using ShipCheck.Exporters.Core.Formats;

namespace ShipCheck.Exporters.Core.Capture
{
    /// <summary>
    /// The performance capture (docs/exporters.md 3.4, docs/performance-budget.md 2): rows `[t, ft, ...metrics]` go
    /// into a bounded spool, scene markers into two small lists, and a file is finished before a cap of the format
    /// and at the end. Written through the canonical writer: the header (and the empty frame list) is
    /// PerformanceBudget.Write, the rows are streamed in between, so the bytes are the writer's bytes and the memory
    /// held is the spool buffer plus one file of at most 6 MiB, whatever the session length.
    ///
    /// Every number is an integer. The caller passes the session clock `t` in microseconds (never wall-clock time: the
    /// file is the same for the same input), the engine's frame time as `ft` in microseconds (Conversion.Usec converts
    /// seconds, one rounding) and the counters as integers.
    /// </summary>
    public sealed class PerfCapture
    {
        public const int BufferRows = 4096;
        public const int ChunkRows = 2048;
        public const string Tail = "]\n}\n";
        public const string DrawCalls = "drawCalls";
        public const string Memory = "memoryBytes";
        public const string SessionScene = "session";

        public readonly Session Session = new Session();
        public long FramesWritten;
        private readonly Spool _spool = new Spool();
        private List<object> _metrics = new List<object>();
        private int _cols = 2;
        private int _kind2;  // what column 2 holds: 1 draw calls, 2 memory (0: none)
        private int _kind3;
        private List<string> _scenes = new List<string>();
        private Obj _table = new Obj();
        private Obj _labels = new Obj();
        private Obj _budget = new Obj();
        private long _maxFrames = Rollover.Frames;
        private long _frames;
        private long _bytes;
        private readonly List<long> _markerT = new List<long>();
        private readonly List<long> _markerS = new List<long>();
        private long _lastT = -1;
        private int _current = -1;
        private bool _needMarker;
        private HashSet<string> _unmapped = new HashSet<string>();

        /// <summary>
        /// Starts a capture. Besides the keys of Session.Begin: `metrics` (any of "drawCalls", "memoryBytes", the ones the
        /// engine gives), `scenes` (scene path -> scene id; none: the whole session is the scene "session"), `budget` (the
        /// developer's table, copied as given), `name`, `engine`, `hardware` (labels: cleaned, and left out when empty)
        /// and `max_frames` (rows per file, 1 to 225000). Returns the problems.
        /// </summary>
        public List<Obj> Start(Obj config)
        {
            var problems = Session.Begin(config, Rollover.Segments("performance_budget"));
            if (problems.Count > 0) return problems;
            long wanted;
            if (!Conf.Int(config, "max_frames", Rollover.Frames, out wanted) || wanted < 1 || wanted > Rollover.Frames)
            {
                return Refuse(new List<Obj> { new Obj().Set("code", "exporter.config_invalid").Set("key", "max_frames") });
            }
            _maxFrames = wanted;
            problems = Declare(config);
            if (problems.Count == 0)
            {
                var dummy = new List<object>();
                if (_scenes.Count > 1) dummy.Add(new List<object> { 0L, 0L });
                problems = Exporter.Encode("performance_budget", Header(dummy)).Problems;
            }
            if (problems.Count > 0) return Refuse(problems);
            // E60: the game keeps its tables and may change them; from here on only the capture's own copies are read.
            _metrics = (List<object>)Model.Copy(_metrics);
            _table = (Obj)Model.Copy(_table);
            _budget = (Obj)Model.Copy(_budget);
            FramesWritten = 0;
            _lastT = -1;
            _current = -1;
            _unmapped = new HashSet<string>();
            BeginSegment(false);
            if (_spool.Failed) return Refuse(new List<Obj> { new Obj().Set("code", "exporter.spool_failed").Set("step", "open").Set("error", (long)_spool.Error) });
            return new List<Obj>();
        }

        private List<Obj> Refuse(List<Obj> problems)
        {
            Session.State = Session.Idle;
            return problems;
        }

        /// <summary>The metrics, scenes, labels and budget of the config; returns the problems (a value of the wrong type).</summary>
        private List<Obj> Declare(Obj config)
        {
            var metrics = (config.Has("metrics") ? config["metrics"] : new List<object>()) as List<object>;
            var table = (config.Has("scenes") ? config["scenes"] : new Obj()) as Obj;
            var budget = (config.Has("budget") ? config["budget"] : new Obj()) as Obj;
            if (metrics == null) return Invalid("metrics");
            if (table == null) return Invalid("scenes");
            if (budget == null) return Invalid("budget");
            _metrics = metrics;
            _table = table;
            _budget = budget;
            _cols = 2 + _metrics.Count;
            _kind2 = KindOf(0);
            _kind3 = KindOf(1);
            _scenes = new List<string>();
            foreach (var pair in _table)
            {
                var id = pair.Value as string;
                if (id == null || !Check.Matches(PerformanceBudget.Id, id))
                {
                    return new List<Obj> { new Obj().Set("code", "exporter.scene_id_invalid").Set("scene", Text.Left(Text.Str(pair.Value), 64)) };
                }
                if (!_scenes.Contains(id)) _scenes.Add(id);
            }
            if (_scenes.Count == 0) _scenes = new List<string> { SessionScene };
            _labels = new Obj();
            foreach (var key in new[] { "name", "engine", "hardware" })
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

        private int KindOf(int index)
        {
            if (_metrics.Count <= index) return 0;
            return DrawCalls.Equals(_metrics[index]) ? 1 : 2;
        }

        /// <summary>The model of a file without its frames; `markers` are [t, scene index] rows.</summary>
        private Obj Header(List<object> markers)
        {
            var scenes = new List<object>();
            foreach (var scene in _scenes) scenes.Add(scene);
            var model = new Obj().Set("scenes", scenes).Set("frames", new List<object>());
            if (Session.Signature != "") model[Check.ExporterMember] = Session.Signature;
            if (_labels.Count > 0) model["capture"] = _labels;
            if (_metrics.Count > 0) model["metrics"] = _metrics;
            if (_budget.Count > 0) model["budget"] = _budget;
            if (_scenes.Count > 1) model["markers"] = markers;
            return model;
        }

        private void BeginSegment(bool continued)
        {
            _frames = 0;
            _bytes = 0;
            _markerT.Clear();
            _markerS.Clear();
            _spool.Open(Session.SpoolPath("perf"), _cols, BufferRows);
            _needMarker = continued && _current >= 0 && _scenes.Count > 1;
        }

        /// <summary>
        /// The scene `path` (its table entry) is running from `t`. A path that is not in the table is not a marker: its
        /// frames stay under the previous one, and that is said once (`exporter.scene_unmapped`).
        /// </summary>
        public bool Scene(long t, string path)
        {
            if (Session.State != Session.Running) return false;
            if (!_table.Has(path))
            {
                if (_unmapped.Add(path)) Session.Note("exporter.scene_unmapped", "scene", Text.Left(path, 120));
                return false;
            }
            var index = _scenes.IndexOf((string)_table[path]);
            if (_scenes.Count == 1)
            {
                _current = index;
                return true;
            }
            var count = _markerT.Count;
            if (t < 0 || t > Check.MaxSafe || (count > 0 && t < _markerT[count - 1]))
            {
                Session.Note("exporter.marker_dropped", "reason", "time_order");
                return false;
            }
            if (count >= PerformanceBudget.MaxMarkers)
            {
                Session.Note("exporter.marker_dropped", "reason", "limit");
                return false;
            }
            _markerT.Add(t);
            _markerS.Add(index);
            _current = index;
            _needMarker = false;
            return true;
        }

        /// <summary>
        /// One frame: `t` its start and `ft` its duration in microseconds, `drawCalls` and `memory` the counters (only the
        /// ones named in `metrics` are kept). A row the format would refuse is dropped and counted
        /// (`exporter.frame_dropped`), never edited. Returns whether the row was taken.
        /// </summary>
        public bool Frame(long t, long ft, long drawCalls, long memory)
        {
            if (Session.State != Session.Running)
            {
                Session.Ignored++;
                return false;
            }
            var v2 = _kind2 == 1 ? drawCalls : memory;
            var v3 = _kind3 == 1 ? drawCalls : memory;
            var reason = Refused(t, ft, v2, v3);
            if (reason != "")
            {
                Session.Note("exporter.frame_dropped", "reason", reason);
                return false;
            }
            if (_frames > 0 && Rollover.PerfFull(_frames, _bytes, _markerT.Count, _maxFrames))
            {
                if (!Roll())
                {
                    Session.Ignored++;
                    return false;
                }
            }
            if (_needMarker)
            {
                _markerT.Add(t);
                _markerS.Add(_current);
                _needMarker = false;
            }
            if (!_spool.Put(t, ft, v2, v3))
            {
                Session.Fail(new Obj().Set("code", "exporter.spool_failed").Set("step", "write").Set("error", (long)_spool.Error));
                _spool.Discard();
                return false;
            }
            _bytes += Rollover.Digits(t) + Rollover.Digits(ft) + _cols + 3;
            if (_cols > 2) _bytes += Rollover.Digits(v2);
            if (_cols > 3) _bytes += Rollover.Digits(v3);
            _frames++;
            FramesWritten++;
            _lastT = t;
            return true;
        }

        /// <summary>The reason a row would be refused, "" when it is fine.</summary>
        private string Refused(long t, long ft, long v2, long v3)
        {
            if (t < 0 || t > Check.MaxSafe) return "time_range";
            if (t <= _lastT) return "time_order";
            if (ft < 1 || ft > PerformanceBudget.MaxFt) return "frame_time";
            if (_kind2 != 0 && (v2 < 0 || v2 > PerformanceBudget.MetricMax((string)_metrics[0]))) return "metric_range";
            if (_kind3 != 0 && (v3 < 0 || v3 > PerformanceBudget.MetricMax((string)_metrics[1]))) return "metric_range";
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
            BeginSegment(true);
            if (_spool.Failed)
            {
                Session.Fail(new Obj().Set("code", "exporter.spool_failed").Set("step", "open").Set("error", (long)_spool.Error));
                return false;
            }
            return true;
        }

        /// <summary>Closes and deletes the spool files of a capture that is given up; nothing is written.</summary>
        internal void Abandon() { _spool.Discard(); }

        /// <summary>
        /// Ends the capture: the last file is written (a capture with no frame writes none) and the summary is returned.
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

        /// <summary>Writes the current segment (header from the canonical writer, rows from the spool) and deletes the spool.</summary>
        private void Finish()
        {
            if (_frames == 0)
            {
                _spool.Discard();
                Session.Note("exporter.segment_empty");
                return;
            }
            if (_scenes.Count > 1 && _markerT.Count == 0)
            {
                // The format needs a marker in a file of two or more scenes (docs/performance-budget.md 2.4): frames before
                // the first marker are written (unscoped), but a file with none cannot be. Counted, not silent.
                Session.Note("exporter.frame_dropped", "reason", "no_scene", _frames);
                FramesWritten -= _frames;
                _spool.Discard();
                return;
            }
            var markers = new List<object>();
            for (var m = 0; m < _markerT.Count; m++) markers.Add(new List<object> { _markerT[m], _markerS[m] });
            var encoded = Exporter.Encode("performance_budget", Header(markers));
            if (!encoded.Ok || !_spool.Rewind())
            {
                var problem = new Obj().Set("code", "exporter.spool_failed").Set("step", "read").Set("error", (long)_spool.Error);
                if (!encoded.Ok) problem = encoded.Problems[0];
                Session.Fail(problem);
                _spool.Discard();
                return;
            }
            var output = new MemoryStream();
            output.Write(encoded.Bytes, 0, encoded.Bytes.Length - Tail.Length);
            var left = _frames;
            while (left > 0)
            {
                var rows = _spool.Chunk((int)Math.Min(ChunkRows, left));
                var count = rows.Length / _cols;
                if (count == 0) break;
                Append(output, RowsText(rows, count));
                left -= count;
                if (left > 0) Append(output, ",\n");
            }
            Append(output, "\n" + Tail);
            _spool.Discard();
            if (left > 0)
            {
                Session.Fail(new Obj().Set("code", "exporter.spool_failed").Set("step", _spool.Failed ? "read" : "short").Set("error", _spool.Failed ? (long)_spool.Error : 0L));
                return;
            }
            var result = Session.WriteSeries(PerformanceBudget.Suffix, output.ToArray());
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

        /// <summary>The rows of one chunk as `[t,ft,...]` lines joined with ",\n".</summary>
        private string RowsText(long[] rows, int count)
        {
            var lines = new List<string>(count);
            for (var r = 0; r < count; r++)
            {
                var at = r * _cols;
                var line = new StringBuilder("[" + Text.Str(rows[at]) + "," + Text.Str(rows[at + 1]));
                for (var c = 2; c < _cols; c++) line.Append(",").Append(Text.Str(rows[at + c]));
                lines.Add(line.Append("]").ToString());
            }
            return string.Join(",\n", lines);
        }
    }
}
