using System.Collections.Generic;
using System.Text;

namespace ShipCheck.Exporters.Core.Formats
{
    /// <summary>
    /// Session stability series, `docs/session-stability.md` section 2: validator and canonical writer.
    /// Model: `session` {`name`, `engine`, `build`, `warmupMs`} (optional), `resources` [{`id`, `kind`,
    /// `unit`, `maxGrowthPerMinute` (optional), `samples` [[t, v]]}], `t` in milliseconds.
    /// </summary>
    public static class SessionStability
    {
        public const string Format = "shipcheck.session-stability";
        public const string Suffix = ".session-stability.json";
        public const string Id = "^[a-z][a-z0-9_]{0,39}$";
        public static readonly string[] Kinds = { "memory", "gpu_memory", "handles", "threads", "objects", "other" };
        public static readonly string[] Units = { "bytes", "count" };
        public const int MaxResources = 16;
        public const int MaxSamples = 50000;
        public const int MaxFileSamples = 200000;
        public const int MaxFiles = 3;
        public const long MaxT = 1099511627775L;       // 2^40 - 1
        public const long MaxGrowth = 1099511627776L;  // 2^40
        public const int MaxWarmup = 3600000;
        private static readonly string[] Top = { "format", "formatVersion", "x-exporter", "session", "resources" };
        public static readonly string[] Session = { "name", "engine", "build", "warmupMs" };
        public static readonly string[] Resource = { "id", "kind", "unit", "maxGrowthPerMinute", "samples" };

        /// <summary>Whether a kind may have a unit (2.5: `other` is either).</summary>
        public static bool UnitFits(string kind, string unit)
        {
            if (kind == "memory" || kind == "gpu_memory") return unit == "bytes";
            if (kind == "handles" || kind == "threads" || kind == "objects") return unit == "count";
            return unit == "bytes" || unit == "count";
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
            Check.Object(report, obj, "", Top, new[] { "resources" });
            if (!Check.Present(obj, "resources")) return report.Items;
            if (obj.Has("session")) SessionCheck(report, obj["session"]);
            var resources = obj.Get("resources");
            if (!Check.Array(report, resources, "/resources", 1, MaxResources)) return report.Items;
            var ids = new HashSet<string>();
            long total = 0;
            var list = (List<object>)resources;
            for (var r = 0; r < list.Count; r++)
            {
                var at = "/resources/" + Text.Str(r);
                if (!Check.Object(report, list[r], at, Resource, new[] { "id", "kind", "unit", "samples" })) continue;
                var resource = (Obj)list[r];
                if (Check.Token(report, resource["id"], at + "/id", Id)) Check.Unique(report, ids, (string)resource["id"], at + "/id");
                var kindOk = Check.Choice(report, resource["kind"], at + "/kind", Kinds);
                if (Check.Choice(report, resource["unit"], at + "/unit", Units) && kindOk)
                {
                    if (!UnitFits((string)resource["kind"], (string)resource["unit"])) report.Add("invalid_value", at + "/unit");
                }
                if (resource.Has("maxGrowthPerMinute")) Check.Integer(report, resource["maxGrowthPerMinute"], at + "/maxGrowthPerMinute", 1, MaxGrowth);
                var samples = resource["samples"] as List<object>;
                if (samples == null)
                {
                    report.Add("wrong_type", at + "/samples");
                    continue;
                }
                total += samples.Count;
                if (total > MaxFileSamples)
                {
                    report.Add("too_many_items", "/resources");
                    return report.Items;
                }
            }
            if (report.Ok)
            {
                for (var r = 0; r < list.Count; r++) Samples(report, (List<object>)((Obj)list[r])["samples"], "/resources/" + Text.Str(r) + "/samples");
            }
            return report.Items;
        }

        private static void SessionCheck(Problems report, object value)
        {
            if (!Check.Object(report, value, "/session", Session, new string[0])) return;
            var session = (Obj)value;
            foreach (var key in new[] { "name", "engine", "build" })
            {
                if (session.Has(key)) Check.Label(report, session[key], "/session/" + key, Check.LabelMax);
            }
            if (session.Has("warmupMs")) Check.Integer(report, session["warmupMs"], "/session/warmupMs", 0, MaxWarmup);
        }

        /// <summary>The samples of one resource: at most 50000, `[t, v]`, `t` strictly increasing.</summary>
        private static void Samples(Problems report, List<object> rows, string pointer)
        {
            if (rows.Count > MaxSamples)
            {
                report.Add("too_many_items", pointer);
                return;
            }
            long last = -1;
            for (var s = 0; s < rows.Count; s++)
            {
                if (report.Full) return;
                var at = pointer + "/" + Text.Str(s);
                if (!Check.Row(report, rows[s], at, 2)) continue;
                var row = (List<object>)rows[s];
                if (Check.Integer(report, row[0], at + "/0", 0, MaxT))
                {
                    if (Check.N(row[0]) <= last) report.Add("time_order", at + "/0");
                    last = Check.N(row[0]);
                }
                Check.Integer(report, row[1], at + "/1", 0, Check.MaxSafe);
            }
        }

        /// <summary>The canonical text of a valid model: the layout of docs/session-stability.md 8.2.</summary>
        public static byte[] Write(Obj model)
        {
            var sb = new StringBuilder("{\n\"format\": \"" + Format + "\",\n\"formatVersion\": 1,\n");
            if (model.Has(Check.ExporterMember)) sb.Append("\"x-exporter\": " + Text.Quote((string)model[Check.ExporterMember]) + ",\n");
            var session = model.Get("session") as Obj;
            if (session != null && session.Count > 0) sb.Append("\"session\": " + Text.Compact(session, Session) + ",\n");
            var resources = new List<string>();
            foreach (Obj resource in (List<object>)model["resources"])
            {
                var samples = (List<object>)resource["samples"];
                var lines = new List<string>(samples.Count);
                foreach (List<object> sample in samples) lines.Add(Text.Row(sample));
                // The head ends with `"samples": [}`: the `}` is dropped, the rows and the closing `]}` follow.
                var head = Text.Compact(resource, Resource, new Dictionary<string, string> { { "samples", "[" } });
                resources.Add(head.Substring(0, head.Length - 1) + "\n" + Text.Block(lines) + "]}");
            }
            sb.Append("\"resources\": [\n" + Text.Block(resources) + "]\n}\n");
            return Text.Bytes(sb.ToString());
        }
    }
}
