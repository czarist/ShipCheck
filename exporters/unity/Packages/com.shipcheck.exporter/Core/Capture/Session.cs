using System;
using System.Collections.Generic;
using System.IO;

namespace ShipCheck.Exporters.Core.Capture
{
    /// <summary>
    /// The state every runtime capture shares (docs/exporters.md 4.3): the start rules, the destination, the files
    /// written so far, the segment cap (EX-14) and the counted notes. A capture holds one. Time is never read here:
    /// every call that has a time takes it from the caller, so a test drives a synthetic clock and no wall-clock
    /// value can reach a file.
    /// </summary>
    public sealed class Session
    {
        public const string Idle = "idle";
        public const string Running = "running";
        public const string Stopped = "stopped";
        public const string Exhausted = "exhausted";
        public const string Failed = "failed";
        public const string Stale = "^[A-Za-z0-9_-]{1,64}\\.[a-z0-9_]{1,48}\\.shipcheck-spool$";

        public string State = Idle;
        public string Folder = "";
        public string Stem = "";
        public string Signature = "";
        public int MaxSegments;
        public List<string> Files = new List<string>();
        public long Ignored;
        private Obj _notes = new Obj();

        /// <summary>
        /// Checks the request and the destination. Config keys: `requested`, `debug_build`, `allow_release`, `folder` (an
        /// absolute, existing folder), `stem`, `max_segments` (optional), `signature` (optional: the `x-exporter` label,
        /// "" for none) and `discard_stale` (optional, default true; false for the second and later capture of one start
        /// in a folder, whose first capture has live spool files there). Returns the problems, none when the session may run.
        /// </summary>
        public List<Obj> Begin(Obj config, int defaultSegments)
        {
            if (State == Running) return One(new Obj().Set("code", "exporter.capture_already_running"));
            var problems = Guard.Decide(Conf.Bool(config, "requested", false), Conf.Bool(config, "debug_build", false), Conf.Bool(config, "allow_release", false));
            if (problems.Count > 0) return problems;
            Folder = Conf.Str(config, "folder", "");
            Stem = Conf.Str(config, "stem", "");
            if (!Sink.IsAbsolute(Folder) || !Directory.Exists(Folder)) return One(new Obj().Set("code", "exporter.destination_missing").Set("folder", Folder));
            if (!Check.Matches(Sink.Stem, Stem)) return One(new Obj().Set("code", "exporter.name_invalid").Set("stem", Stem).Set("suffix", ""));
            long segments;
            if (!Check.TryInt(config.Has("max_segments") ? config["max_segments"] : (long)defaultSegments, out segments) || segments < 1 || segments > Sink.MaxSerial)
            {
                return One(new Obj().Set("code", "exporter.config_invalid").Set("key", "max_segments"));
            }
            MaxSegments = (int)segments;
            var signature = config.Has("signature") ? config["signature"] : Exporter.Signature();
            Signature = signature as string ?? "";
            if (!(signature is string) || (Signature != "" && !Check.Printable(Signature)))
            {
                return One(new Obj().Set("code", "exporter.config_invalid").Set("key", "signature"));
            }
            Files = new List<string>();
            Ignored = 0;
            _notes = new Obj();
            if (Conf.Bool(config, "discard_stale", true)) DiscardStale();
            State = Running;
            return new List<Obj>();
        }

        private static List<Obj> One(Obj problem)
        {
            return new List<Obj> { problem };
        }

        /// <summary>
        /// The documented rule for what a killed process leaves: every spool file of ours in the capture folder is
        /// deleted at the next start, and said (`exporter.spool_discarded`). One capture runs per folder at a time.
        /// </summary>
        private void DiscardStale()
        {
            var names = new List<string>();
            foreach (var path in Directory.GetFiles(Folder)) names.Add(System.IO.Path.GetFileName(path));
            names.Sort(StringComparer.Ordinal);
            foreach (var name in names)
            {
                if (!name.EndsWith(Spool.Suffix, System.StringComparison.Ordinal) || !Check.Matches(Stale, name)) continue;
                try
                {
                    File.Delete(Sink.Join(Folder, name));
                    Note("exporter.spool_discarded", "name", name);
                }
                catch (IOException) { }
                catch (UnauthorizedAccessException) { }
            }
        }

        public string SpoolPath(string kind)
        {
            return Sink.Join(Folder, Stem + "." + kind + Spool.Suffix);
        }

        /// <summary>
        /// The sink the captures write their files through. A test sets it to make the sink fail in ways a file system
        /// cannot, such as a removal that fails after a write (E31); null means Sink.WriteSeries.
        /// </summary>
        public Func<string, string, string, byte[], Result> Writer;

        /// <summary>The file of a series, written through the sink.</summary>
        public Result WriteSeries(string suffix, byte[] data)
        {
            return Writer != null ? Writer(Folder, Stem, suffix, data) : Sink.WriteSeries(Folder, Stem, suffix, data);
        }

        /// <summary>
        /// Counts one occurrence of `code`; the first of each (code, value) keeps its parameter. Allocates only the
        /// first time, so a stream of dropped rows costs no memory.
        /// </summary>
        public void Note(string code, string name = "", string value = "", long times = 1)
        {
            if (!_notes.Has(code)) _notes[code] = new Obj();
            var group = (Obj)_notes[code];
            if (group.Has(value))
            {
                var seen = (Obj)group[value];
                seen["count"] = (long)seen["count"] + times;
                return;
            }
            var entry = new Obj().Set("code", code).Set("count", times);
            if (name != "") entry[name] = value;
            group[value] = entry;
        }

        /// <summary>Every noted problem as {code, count, ...its parameter}, in the order first seen (by code, then by value).</summary>
        public List<Obj> Notes()
        {
            var all = new List<Obj>();
            foreach (var code in _notes)
            {
                foreach (var value in (Obj)code.Value) all.Add((Obj)value.Value);
            }
            return all;
        }

        /// <summary>One more file may be written (the number of files is below the cap).</summary>
        public bool MayWrite() { return Files.Count < MaxSegments; }

        /// <summary>The cap is reached: the capture stops writing and says so once (EX-14).</summary>
        public void Exhaust()
        {
            State = Exhausted;
            Note("exporter.segments_exhausted", "max", Text.Str(MaxSegments));
        }

        /// <summary>The capture cannot go on: a failed write or spool.</summary>
        public void Fail(Obj problem)
        {
            FailAll(new List<Obj> { problem });
        }

        /// <summary>
        /// The same with every problem of one failure, in order and with all their parameters: a commit that failed and
        /// whose temporary file then could not be removed is exporter.write_failed then exporter.cleanup_failed (E31);
        /// the summary keeps both, so the file left behind is named.
        /// </summary>
        public void FailAll(List<Obj> problems)
        {
            State = Failed;
            foreach (var problem in problems) Record(problem);
        }

        private void Record(Obj problem)
        {
            var code = Text.Str(problem["code"]);
            if (!_notes.Has(code)) _notes[code] = new Obj();
            var group = (Obj)_notes[code];
            var names = new List<string>();
            foreach (var name in problem.Keys)
            {
                if (name != "code") names.Add(name);
            }
            names.Sort(string.CompareOrdinal);
            var key = "";
            foreach (var name in names) key += name + "=" + Text.Str(problem[name]) + ";";
            if (group.Has(key))
            {
                var seen = (Obj)group[key];
                seen["count"] = (long)seen["count"] + 1;
                return;
            }
            var entry = new Obj().Set("code", code).Set("count", 1L);
            foreach (var name in names) entry[name] = problem[name];
            group[key] = entry;
        }

        public Summary Summarize()
        {
            return new Summary { State = State, Files = new List<string>(Files), Ignored = Ignored, Notes = Notes() };
        }
    }

    /// <summary>What a capture reports when it stops: its state, the files written, the rows ignored and the counted notes.</summary>
    public sealed class Summary
    {
        public string State = "";
        public List<string> Files = new List<string>();
        public long Ignored;
        public List<Obj> Notes = new List<Obj>();
    }

    /// <summary>Reads typed values out of a capture's configuration (an Obj with the keys of each `Start`).</summary>
    public static class Conf
    {
        public static bool Bool(Obj config, string key, bool fallback)
        {
            return config.Has(key) && config[key] is bool ? (bool)config[key] : fallback;
        }

        public static string Str(Obj config, string key, string fallback)
        {
            return config.Has(key) && config[key] is string ? (string)config[key] : fallback;
        }

        /// <summary>The integer under `key` (or `fallback`); false when the member holds anything but an integer.</summary>
        public static bool Int(Obj config, string key, long fallback, out long value)
        {
            if (!config.Has(key))
            {
                value = fallback;
                return true;
            }
            return Check.TryInt(config[key], out value);
        }
    }
}
