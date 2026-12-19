using System.Collections.Generic;
using System.Text;

namespace ShipCheck.Exporters.Core.Formats
{
    /// <summary>
    /// Performance capture, `docs/performance-budget.md` sections 2 and 3: validator and canonical writer.
    /// Model: `capture` {`name`, `engine`, `hardware`} (optional), `scenes` [ids], `metrics` (optional,
    /// `drawCalls` and `memoryBytes`), `budget` {`default`, `scenes` [entry with `id`]} (optional), `markers`
    /// [[t, s]] (optional with one scene), `frames` [[t, ft, ...metrics]].
    /// </summary>
    public static class PerformanceBudget
    {
        public const string Format = "shipcheck.perf-capture";
        public const string Suffix = ".perf-capture.json";
        public const string Id = "^[a-z][a-z0-9_]{0,31}$";
        public const int MaxScenes = 32;
        public const int MaxMarkers = 10000;
        public const int MaxFrames = 250000;
        public const long MaxFt = 60000000;
        private static readonly string[] Top = { "format", "formatVersion", "x-exporter", "capture", "scenes", "metrics", "budget", "markers", "frames" };

        /// <summary>The members of a budget entry, in the order the writer uses (section 3.2).</summary>
        public static readonly string[] Entry = { "minFps", "sustainMs", "spikeMs", "maxSpikes", "maxDrawCalls", "maxMemoryMiB", "maxMemoryGrowthMiBPerMin" };

        private static readonly long[][] Ranges =
        {
            new long[] { 1, 1000 }, new long[] { 0, 600000 }, new long[] { 1, 60000 }, new long[] { 0, 1000000 },
            new long[] { 1, 100000000 }, new long[] { 1, 1048576 }, new long[] { 1, 1048576 },
        };

        /// <summary>The upper bound of a metric column, -1 for a name that is not a metric.</summary>
        public static long MetricMax(string name)
        {
            if (name == "drawCalls") return 100000000;
            if (name == "memoryBytes") return 1099511627775L;
            return -1;
        }

        public static List<Obj> Validate(object model)
        {
            var report = new Problems();
            var obj = model as Obj;
            if (obj == null)
            {
                report.Add("wrong_type", "");
                return report.Items;
            }
            Check.Header(report, obj, Format);
            Check.Object(report, obj, "", Top, new[] { "scenes", "frames" });
            if (!Check.Present(obj, "scenes", "frames")) return report.Items;
            if (obj.Has("capture")) Check.Labels(report, obj["capture"], "/capture", new[] { "name", "engine", "hardware" });
            var scenes = Scenes(report, obj.Get("scenes"));
            var highs = Metrics(report, obj.Has("metrics") ? obj["metrics"] : new List<object>());
            if (obj.Has("budget")) Budget(report, obj["budget"], scenes);
            if (scenes.Count > 0) Markers(report, obj, ((List<object>)obj["scenes"]).Count);
            if (report.Ok) Frames(report, obj["frames"], highs);
            return report.Items;
        }

        /// <summary>The scene ids (empty when the list is not valid).</summary>
        private static HashSet<string> Scenes(Problems report, object scenes)
        {
            var ids = new HashSet<string>();
            if (!Check.Array(report, scenes, "/scenes", 1, MaxScenes)) return ids;
            var seen = new HashSet<string>();
            var list = (List<object>)scenes;
            for (var s = 0; s < list.Count; s++)
            {
                var at = "/scenes/" + Text.Str(s);
                if (Check.Token(report, list[s], at, Id))
                {
                    Check.Unique(report, seen, (string)list[s], at);
                    ids.Add((string)list[s]);
                }
            }
            return ids;
        }

        /// <summary>The metric columns; returns the upper bound of each column, in order.</summary>
        private static List<long> Metrics(Problems report, object metrics)
        {
            var highs = new List<long>();
            if (!Check.Array(report, metrics, "/metrics", 0, 16)) return highs;
            var seen = new HashSet<string>();
            var list = (List<object>)metrics;
            for (var m = 0; m < list.Count; m++)
            {
                var at = "/metrics/" + Text.Str(m);
                if (Check.Choice(report, list[m], at, new[] { "drawCalls", "memoryBytes" }))
                {
                    Check.Unique(report, seen, (string)list[m], at);
                    highs.Add(MetricMax((string)list[m]));
                }
            }
            return highs;
        }

        private static void Budget(Problems report, object budgetValue, HashSet<string> scenes)
        {
            if (!Check.Object(report, budgetValue, "/budget", new[] { "default", "scenes" }, new string[0])) return;
            var budget = (Obj)budgetValue;
            if (budget.Has("default")) EntryCheck(report, budget["default"], "/budget/default", false);
            if (!budget.Has("scenes") || !Check.Array(report, budget["scenes"], "/budget/scenes", 0, MaxScenes)) return;
            var seen = new HashSet<string>();
            var list = (List<object>)budget["scenes"];
            for (var e = 0; e < list.Count; e++)
            {
                var at = "/budget/scenes/" + Text.Str(e);
                if (!EntryCheck(report, list[e], at, true)) continue;
                var entry = (Obj)list[e];
                if (!Check.Token(report, entry["id"], at + "/id", Id)) continue;
                var id = (string)entry["id"];
                if (!scenes.Contains(id)) report.Add("invalid_reference", at + "/id");
                Check.Unique(report, seen, id, at + "/id");
            }
        }

        /// <summary>One budget entry; `scene` entries need an `id`. Returns whether the object shape passed.</summary>
        private static bool EntryCheck(Problems report, object value, string at, bool scene)
        {
            var allowed = new List<string>(Entry);
            if (scene) allowed.Add("id");
            if (!Check.Object(report, value, at, allowed.ToArray(), scene ? new[] { "id" } : new string[0])) return false;
            var entry = (Obj)value;
            for (var k = 0; k < Entry.Length; k++)
            {
                if (entry.Has(Entry[k])) Check.Integer(report, entry[Entry[k]], at + "/" + Entry[k], Ranges[k][0], Ranges[k][1]);
            }
            return true;
        }

        /// <summary>`markers`: required and not empty with two or more scenes, `[t, s]` rows in time order.</summary>
        private static void Markers(Problems report, Obj model, int scenes)
        {
            var several = scenes > 1;
            if (!model.Has("markers"))
            {
                if (several) report.Add("missing_member", "/markers");
                return;
            }
            if (!Check.Array(report, model["markers"], "/markers", several ? 1 : 0, MaxMarkers)) return;
            var markers = (List<object>)model["markers"];
            long last = -1;
            for (var m = 0; m < markers.Count; m++)
            {
                var at = "/markers/" + Text.Str(m);
                if (!Check.Row(report, markers[m], at, 2)) continue;
                var row = (List<object>)markers[m];
                if (Check.Integer(report, row[0], at + "/0", 0, Check.MaxSafe))
                {
                    if (Check.N(row[0]) < last) report.Add("time_order", at + "/0");
                    last = Check.N(row[0]);
                }
                if (Check.N(row[1]) < 0 || Check.N(row[1]) >= scenes) report.Add("invalid_reference", at + "/1");
            }
        }

        /// <summary>The frame rows: `[t, ft, ...metrics]`, `t` strictly increasing, `ft` 1 to 60000000.</summary>
        private static void Frames(Problems report, object frames, List<long> highs)
        {
            if (!Check.Array(report, frames, "/frames", 0, MaxFrames)) return;
            var list = (List<object>)frames;
            long last = -1;
            for (var f = 0; f < list.Count; f++)
            {
                if (report.Full) return;
                var at = "/frames/" + Text.Str(f);
                if (!Check.Row(report, list[f], at, 2 + highs.Count)) continue;
                var row = (List<object>)list[f];
                if (Check.Integer(report, row[0], at + "/0", 0, Check.MaxSafe))
                {
                    if (Check.N(row[0]) <= last) report.Add("time_order", at + "/0");
                    last = Check.N(row[0]);
                }
                Check.Integer(report, row[1], at + "/1", 1, MaxFt);
                for (var m = 0; m < highs.Count; m++) Check.Integer(report, row[2 + m], at + "/" + Text.Str(2 + m), 0, highs[m]);
            }
        }

        /// <summary>The canonical text of a valid model: the layout of docs/performance-budget.md 8.2.</summary>
        public static byte[] Write(Obj model)
        {
            var sb = new StringBuilder("{\n\"format\": \"" + Format + "\",\n\"formatVersion\": 1,\n");
            if (model.Has(Check.ExporterMember)) sb.Append("\"x-exporter\": " + Text.Quote((string)model[Check.ExporterMember]) + ",\n");
            var capture = model.Get("capture") as Obj;
            if (capture != null && capture.Count > 0) sb.Append("\"capture\": " + Text.Compact(capture, new[] { "name", "engine", "hardware" }) + ",\n");
            sb.Append("\"scenes\": " + Text.Strings((List<object>)model["scenes"]) + ",\n");
            if (model.Has("metrics")) sb.Append("\"metrics\": " + Text.Strings((List<object>)model["metrics"]) + ",\n");
            if (model.Has("budget")) sb.Append("\"budget\": " + BudgetText((Obj)model["budget"]) + ",\n");
            if (model.Has("markers")) sb.Append("\"markers\": " + Text.SpacedRows((List<object>)model["markers"]) + ",\n");
            var frames = (List<object>)model["frames"];
            var lines = new List<string>(frames.Count);
            foreach (List<object> frame in frames) lines.Add(Text.Row(frame));
            sb.Append("\"frames\": [\n" + Text.Block(lines) + "]\n}\n");
            return Text.Bytes(sb.ToString());
        }

        private static string BudgetText(Obj budget)
        {
            var raw = new Dictionary<string, string>();
            if (budget.Has("default")) raw["default"] = Text.Compact((Obj)budget["default"], Entry);
            if (budget.Has("scenes"))
            {
                var order = new List<string> { "id" };
                order.AddRange(Entry);
                var entries = new List<string>();
                foreach (Obj entry in (List<object>)budget["scenes"]) entries.Add(Text.Compact(entry, order));
                raw["scenes"] = "[" + string.Join(", ", entries) + "]";
            }
            return Text.Compact(budget, new[] { "default", "scenes" }, raw);
        }
    }
}
