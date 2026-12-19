using System.Collections.Generic;
using System.Text;

namespace ShipCheck.Exporters.Core.Formats
{
    /// <summary>
    /// Audio cue log, `docs/audio-cues.md` sections 2 and 3: validator and canonical writer.
    /// Model: `log` {`name`, `engine`, `build`} (optional), `cues` [{`id`, `role`, `alternatives`,
    /// `directional`, `windowMs`}], `visuals` [ids], `audioEvents` [[t, c, d]], `visualEvents` [[t, v, d]].
    /// </summary>
    public static class AudioCues
    {
        public const string Format = "shipcheck.audio-cues";
        public const string Suffix = ".audio-cues.json";
        public const string Id = "^[a-z][a-z0-9_]{0,39}$";
        public static readonly string[] Roles = { "gameplay", "flavor" };
        public const int MaxCues = 64;
        public const int MaxVisuals = 64;
        public const int MaxAlternatives = 16;
        public const int MaxAudio = 100000;
        public const int MaxVisual = 150000;
        public const int MaxWindowMs = 10000;
        public const int Sectors = 8;
        private static readonly string[] Top = { "format", "formatVersion", "x-exporter", "log", "cues", "visuals", "audioEvents", "visualEvents" };
        public static readonly string[] Cue = { "id", "role", "alternatives", "directional", "windowMs" };

        public static List<Obj> Validate(object model)
        {
            var report = new Problems();
            var obj = model as Obj;
            if (obj == null)
            {
                report.Add("wrong_type", "");
                return report.Items;
            }
            var needed = new[] { "cues", "visuals", "audioEvents", "visualEvents" };
            Check.Header(report, obj, Format);
            Check.Object(report, obj, "", Top, needed);
            if (!Check.Present(obj, needed)) return report.Items;
            if (obj.Has("log")) Check.Labels(report, obj["log"], "/log", new[] { "name", "engine", "build" });
            var visuals = Visuals(report, obj.Get("visuals"));
            var directional = Cues(report, obj.Get("cues"), visuals);
            if (!report.Ok) return report.Items;
            Events(report, obj["audioEvents"], "/audioEvents", MaxAudio, directional.Count, directional);
            Events(report, obj["visualEvents"], "/visualEvents", MaxVisual, visuals.Count, new List<bool>());
            return report.Items;
        }

        private static HashSet<string> Visuals(Problems report, object visuals)
        {
            var ids = new HashSet<string>();
            if (!Check.Array(report, visuals, "/visuals", 0, MaxVisuals)) return ids;
            var list = (List<object>)visuals;
            for (var v = 0; v < list.Count; v++)
            {
                var at = "/visuals/" + Text.Str(v);
                if (Check.Token(report, list[v], at, Id)) Check.Unique(report, ids, (string)list[v], at);
            }
            return ids;
        }

        /// <summary>The catalogue; returns, per cue, whether it is directional.</summary>
        private static List<bool> Cues(Problems report, object cues, HashSet<string> visuals)
        {
            var directional = new List<bool>();
            if (!Check.Array(report, cues, "/cues", 1, MaxCues)) return directional;
            var ids = new HashSet<string>();
            var list = (List<object>)cues;
            for (var c = 0; c < list.Count; c++)
            {
                var at = "/cues/" + Text.Str(c);
                directional.Add(false);
                if (!Check.Object(report, list[c], at, Cue, new[] { "id", "role", "alternatives" })) continue;
                var cue = (Obj)list[c];
                if (Check.Token(report, cue["id"], at + "/id", Id)) Check.Unique(report, ids, (string)cue["id"], at + "/id");
                Check.Choice(report, cue["role"], at + "/role", Roles);
                Alternatives(report, cue["alternatives"], at + "/alternatives", visuals);
                if (cue.Has("directional") && Check.Boolean(report, cue["directional"], at + "/directional")) directional[c] = (bool)cue["directional"];
                if (cue.Has("windowMs")) Check.Integer(report, cue["windowMs"], at + "/windowMs", 1, MaxWindowMs);
            }
            return directional;
        }

        private static void Alternatives(Problems report, object alternatives, string pointer, HashSet<string> visuals)
        {
            if (!Check.Array(report, alternatives, pointer, 0, MaxAlternatives)) return;
            var seen = new HashSet<string>();
            var list = (List<object>)alternatives;
            for (var a = 0; a < list.Count; a++)
            {
                var at = pointer + "/" + Text.Str(a);
                if (!Check.Token(report, list[a], at, Id)) continue;
                var id = (string)list[a];
                if (!visuals.Contains(id)) report.Add("invalid_reference", at);
                Check.Unique(report, seen, id, at);
            }
        }

        /// <summary>
        /// Event rows `[t, i, d]`: `t` never goes backwards, `i` an index below `references` (the cues or the visuals),
        /// `d` 0 to 8. For audio events (`directional` has one entry per cue) a directional cue has `d` 1 to 8 and any
        /// other cue 0; a visual event (`directional` empty) may convey any direction.
        /// </summary>
        private static void Events(Problems report, object rows, string pointer, int cap, int references, List<bool> directional)
        {
            if (!Check.Array(report, rows, pointer, 0, cap)) return;
            var list = (List<object>)rows;
            long last = -1;
            for (var r = 0; r < list.Count; r++)
            {
                if (report.Full) return;
                var at = pointer + "/" + Text.Str(r);
                if (!Check.Row(report, list[r], at, 3)) continue;
                var row = (List<object>)list[r];
                if (Check.Integer(report, row[0], at + "/0", 0, Check.MaxSafe))
                {
                    if (Check.N(row[0]) < last) report.Add("time_order", at + "/0");
                    last = Check.N(row[0]);
                }
                var index = Check.N(row[1]);
                if (index < 0 || index >= references)
                {
                    report.Add("invalid_reference", at + "/1");
                    continue;
                }
                if (!Check.Integer(report, row[2], at + "/2", 0, Sectors)) continue;
                if (directional.Count > 0 && (Check.N(row[2]) > 0) != directional[(int)index]) report.Add("invalid_value", at + "/2");
            }
        }

        /// <summary>The canonical text of a valid model: the layout of docs/audio-cues.md 8.2.</summary>
        public static byte[] Write(Obj model)
        {
            var sb = new StringBuilder("{\n\"format\": \"" + Format + "\",\n\"formatVersion\": 1,\n");
            if (model.Has(Check.ExporterMember)) sb.Append("\"x-exporter\": " + Text.Quote((string)model[Check.ExporterMember]) + ",\n");
            var log = model.Get("log") as Obj;
            if (log != null && log.Count > 0) sb.Append("\"log\": " + Text.Compact(log, new[] { "name", "engine", "build" }) + ",\n");
            var cues = new List<string>();
            foreach (Obj cue in (List<object>)model["cues"])
            {
                var raw = new Dictionary<string, string> { { "alternatives", Text.Strings((List<object>)cue["alternatives"]) } };
                cues.Add(Text.Compact(cue, Cue, raw));
            }
            sb.Append("\"cues\": [\n" + Text.Block(cues) + "],\n");
            sb.Append("\"visuals\": " + Text.Strings((List<object>)model["visuals"]) + ",\n");
            sb.Append("\"audioEvents\": [\n" + RowsText((List<object>)model["audioEvents"]) + "],\n");
            sb.Append("\"visualEvents\": [\n" + RowsText((List<object>)model["visualEvents"]) + "]\n}\n");
            return Text.Bytes(sb.ToString());
        }

        private static string RowsText(List<object> rows)
        {
            var lines = new List<string>(rows.Count);
            foreach (List<object> row in rows) lines.Add(Text.Row(row));
            return Text.Block(lines);
        }
    }
}
