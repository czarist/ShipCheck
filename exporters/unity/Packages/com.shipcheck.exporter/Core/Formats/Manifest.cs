using System.Collections.Generic;
using System.Text;

namespace ShipCheck.Exporters.Core.Formats
{
    /// <summary>
    /// Build manifest, `docs/manifest.md` section 3: validator and canonical writer. The manifest is the one format
    /// whose 8.2 sample is compared as parsed content, not as bytes (docs/exporters.md 4.4).
    /// Model: `build` {`name`, `version`, `platform`} (optional), `unexpected` {`report`, `ignore`} (optional),
    /// `files` [{`path`, `size`, `sha256`, `required`, `critical`, `group`, `references`}].
    /// </summary>
    public static class Manifest
    {
        public const string Format = "shipcheck.manifest";
        public const string Name = "shipcheck.manifest.json";
        public const string Group = "^[a-z][a-z0-9_]{0,39}$";
        public const string Platform = "^[a-z0-9][a-z0-9_.-]{0,39}$";
        public const string Sha256 = "^[0-9a-f]{64}$";
        public const int MaxFiles = 100000;
        public const int MaxReferences = 1000;
        public const int MaxAllReferences = 500000;
        public const int MaxGroups = 64;
        public const int MaxIgnore = 1000;
        public const int MaxPath = 1024;
        public const int VersionMax = 64;
        private static readonly string[] Top = { "format", "formatVersion", "x-exporter", "build", "unexpected", "files" };
        public static readonly string[] File = { "path", "size", "sha256", "group", "critical", "required", "references" };

        /// <summary>
        /// `prefix` is the length, in code points, of the folders above the build root in the input that ShipCheck
        /// will read (docs/manifest.md 3.6: `prefix + path` is at most 1024); 0 when the manifest is at the top.
        /// </summary>
        public static List<Obj> Validate(object model, int prefix = 0)
        {
            var report = new Problems();
            var obj = model as Obj;
            if (obj == null)
            {
                report.Add("wrong_type", "");
                return report.Items;
            }
            Check.Header(report, obj, Format);
            Check.Object(report, obj, "", Top, new[] { "files" });
            if (!Check.Present(obj, "files")) return report.Items;
            if (obj.Has("build")) BuildCheck(report, obj["build"]);
            if (obj.Has("unexpected")) Unexpected(report, obj["unexpected"], prefix);
            var files = obj.Get("files");
            if (!Check.Array(report, files, "/files", 0, MaxFiles)) return report.Items;
            var paths = new HashSet<string>();
            var groups = new HashSet<string>();
            long references = 0;
            var list = (List<object>)files;
            for (var f = 0; f < list.Count; f++)
            {
                if (report.Full) break;
                var at = "/files/" + Text.Str(f);
                if (!Check.Object(report, list[f], at, File, new[] { "path" })) continue;
                var file = (Obj)list[f];
                if (Path(report, file["path"], at + "/path", prefix))
                {
                    if ((string)file["path"] == Name) report.Add("invalid_value", at + "/path");
                    Check.Unique(report, paths, (string)file["path"], at + "/path", "duplicate_path");
                }
                Members(report, file, at, groups);
                if (file.Has("references")) references = References(report, file["references"], at + "/references", prefix, references);
            }
            return report.Items;
        }

        private static void BuildCheck(Problems report, object value)
        {
            if (!Check.Object(report, value, "/build", new[] { "name", "version", "platform" }, new string[0])) return;
            var build = (Obj)value;
            if (build.Has("name")) Check.Label(report, build["name"], "/build/name", Check.LabelMax);
            if (build.Has("version")) Check.Label(report, build["version"], "/build/version", VersionMax);
            if (build.Has("platform")) Check.Token(report, build["platform"], "/build/platform", Platform);
        }

        private static void Unexpected(Problems report, object value, int prefix)
        {
            if (!Check.Object(report, value, "/unexpected", new[] { "report", "ignore" }, new string[0])) return;
            var unexpected = (Obj)value;
            if (unexpected.Has("report")) Check.Boolean(report, unexpected["report"], "/unexpected/report");
            if (unexpected.Has("ignore") && Check.Array(report, unexpected["ignore"], "/unexpected/ignore", 0, MaxIgnore))
            {
                var ignore = (List<object>)unexpected["ignore"];
                for (var i = 0; i < ignore.Count; i++) Path(report, ignore[i], "/unexpected/ignore/" + Text.Str(i), prefix);
            }
        }

        private static void Members(Problems report, Obj file, string at, HashSet<string> groups)
        {
            if (file.Has("size")) Check.Integer(report, file["size"], at + "/size", 0, Check.MaxSafe);
            if (file.Has("sha256")) Check.Token(report, file["sha256"], at + "/sha256", Sha256);
            foreach (var key in new[] { "required", "critical" })
            {
                if (file.Has(key)) Check.Boolean(report, file[key], at + "/" + key);
            }
            if (file.Has("group") && Check.Token(report, file["group"], at + "/group", Group))
            {
                groups.Add((string)file["group"]);
                if (groups.Count == MaxGroups + 1) report.Add("too_many_items", at + "/group");
            }
        }

        /// <summary>One `references` list: at most 1000, at most 500000 in the manifest, no path twice. Returns the total.</summary>
        private static long References(Problems report, object value, string pointer, int prefix, long total)
        {
            if (!Check.Array(report, value, pointer, 0, MaxReferences)) return total;
            var references = (List<object>)value;
            if (total + references.Count > MaxAllReferences)
            {
                report.Add("too_many_items", pointer);
                return total + references.Count;
            }
            var seen = new HashSet<string>();
            for (var r = 0; r < references.Count; r++)
            {
                var at = pointer + "/" + Text.Str(r);
                if (Path(report, references[r], at, prefix)) Check.Unique(report, seen, (string)references[r], at, "duplicate_path");
            }
            return total + references.Count;
        }

        /// <summary>
        /// A normalized relative path (docs/manifest.md 3.6): `/` separators, no leading or trailing `/`, no empty,
        /// `.` or `..` segment, no backslash, no control character, `prefix + path` at most 1024 code points.
        /// </summary>
        public static bool Path(Problems report, object value, string pointer, int prefix = 0)
        {
            var text = value as string;
            if (text == null)
            {
                report.Add("wrong_type", pointer);
                return false;
            }
            if (!Normalized(text) || prefix + Text.Length(text) > MaxPath)
            {
                report.Add("invalid_path", pointer);
                return false;
            }
            return true;
        }

        public static bool Normalized(string text)
        {
            if (text.Length == 0 || text.Contains("\\") || !Check.Printable(text)) return false;
            foreach (var segment in text.Split('/'))
            {
                if (segment == "" || segment == "." || segment == "..") return false;
            }
            return true;
        }

        /// <summary>The canonical text of a valid model: the layout of docs/manifest.md 8.2 (two-space indent, one file per line).</summary>
        public static byte[] Write(Obj model)
        {
            var sb = new StringBuilder("{\n  \"format\": \"" + Format + "\",\n  \"formatVersion\": 1,\n");
            if (model.Has(Check.ExporterMember)) sb.Append("  \"x-exporter\": " + Text.Quote((string)model[Check.ExporterMember]) + ",\n");
            var build = model.Get("build") as Obj;
            if (build != null && build.Count > 0) sb.Append("  \"build\": " + Text.Spaced(build, new[] { "name", "version", "platform" }) + ",\n");
            var unexpected = model.Get("unexpected") as Obj;
            if (unexpected != null && unexpected.Count > 0)
            {
                var raw = new Dictionary<string, string>();
                if (unexpected.Has("ignore")) raw["ignore"] = Text.Strings((List<object>)unexpected["ignore"]);
                sb.Append("  \"unexpected\": " + Text.Spaced(unexpected, new[] { "report", "ignore" }, raw) + ",\n");
            }
            var lines = new List<string>();
            foreach (Obj file in (List<object>)model["files"])
            {
                var raw = new Dictionary<string, string>();
                if (file.Has("references")) raw["references"] = Text.Strings((List<object>)file["references"]);
                lines.Add("    " + Text.Spaced(file, File, raw));
            }
            sb.Append("  \"files\": [\n" + Text.Block(lines) + "  ]\n}\n");
            return Text.Bytes(sb.ToString());
        }
    }
}
