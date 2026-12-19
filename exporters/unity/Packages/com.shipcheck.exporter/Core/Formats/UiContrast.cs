using System.Collections.Generic;
using System.Text;

namespace ShipCheck.Exporters.Core.Formats
{
    /// <summary>
    /// UI contrast export, `docs/ui-contrast.md` section 2: validator and canonical writer.
    /// Model: `export` {`name`, `engine`, `build`} (optional), `screens` [{`id`, `elements` [{`id`, `kind`,
    /// `fg`, `bg`, `sizePx`, `weight`}]}]. Colours are `#rrggbb` or `#rrggbbaa`; the writer writes them in
    /// lower case (one spelling; the format reads both cases as the same colour, 2.7).
    /// </summary>
    public static class UiContrast
    {
        public const string Format = "shipcheck.ui-contrast";
        public const string Suffix = ".ui-contrast.json";
        public const string Id = "^[A-Za-z0-9][A-Za-z0-9_./:-]{0,63}$";
        public const string Colour = "^#[0-9A-Fa-f]{6}([0-9A-Fa-f]{2})?$";
        public static readonly string[] Kinds = { "text", "component", "exempt" };
        public const int MaxScreens = 100;
        public const int MaxElements = 5000;
        public const int MaxExports = 4;
        private static readonly string[] Top = { "format", "formatVersion", "x-exporter", "export", "screens" };
        public static readonly string[] Element = { "id", "kind", "fg", "bg", "sizePx", "weight" };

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
            Check.Object(report, obj, "", Top, new[] { "screens" });
            if (!Check.Present(obj, "screens")) return report.Items;
            if (obj.Has("export")) Check.Labels(report, obj["export"], "/export", new[] { "name", "engine", "build" });
            var screens = obj.Get("screens");
            if (!Check.Array(report, screens, "/screens", 1, MaxScreens)) return report.Items;
            var ids = new HashSet<string>();
            long total = 0;
            var list = (List<object>)screens;
            for (var s = 0; s < list.Count; s++)
            {
                var at = "/screens/" + Text.Str(s);
                if (!Check.Object(report, list[s], at, new[] { "id", "elements" }, new[] { "id", "elements" })) continue;
                var screen = (Obj)list[s];
                if (Check.Token(report, screen["id"], at + "/id", Id)) Check.Unique(report, ids, (string)screen["id"], at + "/id");
                var elements = screen["elements"] as List<object>;
                if (elements == null)
                {
                    report.Add("wrong_type", at + "/elements");
                    continue;
                }
                total += elements.Count;
                if (total > MaxElements)
                {
                    report.Add("too_many_items", at + "/elements");
                    return report.Items;
                }
                Elements(report, elements, at + "/elements");
            }
            return report.Items;
        }

        private static void Elements(Problems report, List<object> elements, string pointer)
        {
            var ids = new HashSet<string>();
            for (var e = 0; e < elements.Count; e++)
            {
                if (report.Full) return;
                var at = pointer + "/" + Text.Str(e);
                if (!Check.Object(report, elements[e], at, Element, new[] { "id", "kind" })) continue;
                var element = (Obj)elements[e];
                if (Check.Token(report, element["id"], at + "/id", Id)) Check.Unique(report, ids, (string)element["id"], at + "/id");
                var kind = "";
                if (Check.Choice(report, element["kind"], at + "/kind", Kinds)) kind = (string)element["kind"];
                Colours(report, element, at, kind);
                Size(report, element, at, kind);
            }
        }

        /// <summary>`fg` and `bg`: required unless the element is `exempt`; `bg` opaque (no alpha, or `ff`).</summary>
        private static void Colours(Problems report, Obj element, string at, string kind)
        {
            foreach (var key in new[] { "fg", "bg" })
            {
                if (!element.Has(key))
                {
                    if (kind == "text" || kind == "component") report.Add("missing_member", at + "/" + key);
                    continue;
                }
                if (!Check.Token(report, element[key], at + "/" + key, Colour)) continue;
                var colour = (string)element[key];
                if (key == "bg" && colour.Length == 9 && colour.Substring(7).ToLowerInvariant() != "ff") report.Add("invalid_value", at + "/bg");
            }
        }

        /// <summary>`sizePx` required for `text`, `sizePx` and `weight` refused on a `component`; both 1 to 1000.</summary>
        private static void Size(Problems report, Obj element, string at, string kind)
        {
            if (kind == "text" && !element.Has("sizePx")) report.Add("missing_member", at + "/sizePx");
            foreach (var key in new[] { "sizePx", "weight" })
            {
                if (!element.Has(key)) continue;
                if (kind == "component") report.Add("invalid_value", at + "/" + key);
                else Check.Integer(report, element[key], at + "/" + key, 1, 1000);
            }
        }

        /// <summary>The canonical text of a valid model: the layout of docs/ui-contrast.md 8.2.</summary>
        public static byte[] Write(Obj model)
        {
            var sb = new StringBuilder("{\n\"format\": \"" + Format + "\",\n\"formatVersion\": 1,\n");
            if (model.Has(Check.ExporterMember)) sb.Append("\"x-exporter\": " + Text.Quote((string)model[Check.ExporterMember]) + ",\n");
            var export = model.Get("export") as Obj;
            if (export != null && export.Count > 0) sb.Append("\"export\": " + Text.Compact(export, new[] { "name", "engine", "build" }) + ",\n");
            var screens = new List<string>();
            foreach (Obj screen in (List<object>)model["screens"])
            {
                var lines = new List<string>();
                foreach (Obj element in (List<object>)screen["elements"])
                {
                    var raw = new Dictionary<string, string>();
                    foreach (var key in new[] { "fg", "bg" })
                    {
                        if (element.Has(key)) raw[key] = Text.Quote(((string)element[key]).ToLowerInvariant());
                    }
                    lines.Add(Text.Compact(element, Element, raw));
                }
                screens.Add("{\"id\": " + Text.Quote((string)screen["id"]) + ", \"elements\": [\n" + Text.Block(lines) + "]}");
            }
            sb.Append("\"screens\": [\n" + Text.Block(screens) + "]\n}\n");
            return Text.Bytes(sb.ToString());
        }
    }
}
