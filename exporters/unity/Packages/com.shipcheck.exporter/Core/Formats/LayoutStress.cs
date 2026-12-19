using System.Collections.Generic;
using System.Text;

namespace ShipCheck.Exporters.Core.Formats
{
    /// <summary>
    /// Layout stress export, `docs/layout-stress.md` section 2: validator and canonical writer.
    /// Model: `export` {`name`, `engine`, `build`} (optional), `layouts` [{`screen`, `viewport` {`width`,
    /// `height`}, `safeArea` {`x`, `y`, `w`, `h`} (optional), `elements` [{`id`, `kind`, `interactive`, `x`,
    /// `y`, `w`, `h`, and the optional `z`, `parent`, `clip` {`x`, `y`, `w`, `h`}, `scrolls`, `textOverflow`}]}].
    /// An optional member that the model holds is written, `false` included (8.2 writes `"textOverflow": false`).
    /// </summary>
    public static class LayoutStress
    {
        public const string Format = "shipcheck.layout-stress";
        public const string Suffix = ".layout-stress.json";
        public const string Id = "^[A-Za-z0-9][A-Za-z0-9_./:-]{0,63}$";
        public static readonly string[] Kinds = { "button", "text", "image", "container", "decor" };
        public const int MaxLayouts = 120;
        public const int MaxElements = 1000;
        public const int MaxElementsExport = 10000;
        public const int MaxInteractive = 256;
        public const int MaxAncestors = 16;
        public const int MaxViewport = 32768;
        public const int MaxExports = 4;
        public const long Coord = 1000000;
        private static readonly string[] Top = { "format", "formatVersion", "x-exporter", "export", "layouts" };
        public static readonly string[] Layout = { "screen", "viewport", "safeArea", "elements" };
        public static readonly string[] Element = { "id", "kind", "interactive", "x", "y", "w", "h", "z", "parent", "clip", "scrolls", "textOverflow" };
        public static readonly string[] Rect = { "x", "y", "w", "h" };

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
            Check.Object(report, obj, "", Top, new[] { "layouts" });
            if (!Check.Present(obj, "layouts")) return report.Items;
            if (obj.Has("export")) Check.Labels(report, obj["export"], "/export", new[] { "name", "engine", "build" });
            var layouts = obj.Get("layouts");
            if (!Check.Array(report, layouts, "/layouts", 1, MaxLayouts)) return report.Items;
            var keys = new HashSet<string>();
            long total = 0;
            var list = (List<object>)layouts;
            for (var l = 0; l < list.Count; l++)
            {
                var at = "/layouts/" + Text.Str(l);
                if (!Check.Object(report, list[l], at, Layout, new[] { "screen", "viewport", "elements" })) continue;
                var layout = (Obj)list[l];
                var size = Viewport(report, layout["viewport"], at + "/viewport");
                if (Check.Token(report, layout["screen"], at + "/screen", Id) && size != null)
                {
                    Check.Unique(report, keys, (string)layout["screen"] + " " + Text.Str(size[0]) + "x" + Text.Str(size[1]), at + "/screen");
                }
                if (layout.Has("safeArea") && size != null) SafeArea(report, layout["safeArea"], at + "/safeArea", size);
                var elements = layout["elements"] as List<object>;
                if (elements == null)
                {
                    report.Add("wrong_type", at + "/elements");
                    continue;
                }
                total += elements.Count;
                if (elements.Count > MaxElements || total > MaxElementsExport)
                {
                    report.Add("too_many_items", at + "/elements");
                    return report.Items;
                }
                Elements(report, elements, at + "/elements");
            }
            return report.Items;
        }

        /// <summary>Returns [width, height] when both are valid, else null.</summary>
        private static long[] Viewport(Problems report, object value, string pointer)
        {
            if (!Check.Object(report, value, pointer, new[] { "width", "height" }, new[] { "width", "height" })) return null;
            var viewport = (Obj)value;
            var widthOk = Check.Integer(report, viewport["width"], pointer + "/width", 1, MaxViewport);
            var heightOk = Check.Integer(report, viewport["height"], pointer + "/height", 1, MaxViewport);
            return widthOk && heightOk ? new[] { Check.N(viewport["width"]), Check.N(viewport["height"]) } : null;
        }

        /// <summary>Inside the viewport: x, y >= 0; w, h >= 1; x + w &lt;= W; y + h &lt;= H (the pointer names the member).</summary>
        private static void SafeArea(Problems report, object value, string pointer, long[] size)
        {
            if (!Check.Object(report, value, pointer, Rect, Rect)) return;
            var area = (Obj)value;
            var xOk = Check.Integer(report, area["x"], pointer + "/x", 0, Check.MaxSafe);
            var yOk = Check.Integer(report, area["y"], pointer + "/y", 0, Check.MaxSafe);
            var wOk = Check.Integer(report, area["w"], pointer + "/w", 1, Check.MaxSafe);
            var hOk = Check.Integer(report, area["h"], pointer + "/h", 1, Check.MaxSafe);
            if (xOk && wOk && Check.N(area["x"]) + Check.N(area["w"]) > size[0]) report.Add("invalid_value", pointer + "/w");
            if (yOk && hOk && Check.N(area["y"]) + Check.N(area["h"]) > size[1]) report.Add("invalid_value", pointer + "/h");
        }

        private static void Elements(Problems report, List<object> elements, string pointer)
        {
            var ids = new Dictionary<string, int>();  // id -> the number of ancestors of that element
            var interactive = 0;
            for (var e = 0; e < elements.Count; e++)
            {
                if (report.Full) return;
                var at = pointer + "/" + Text.Str(e);
                if (!Check.Object(report, elements[e], at, Element, new[] { "id", "kind", "interactive", "x", "y", "w", "h" })) continue;
                var element = (Obj)elements[e];
                var kind = "";
                if (Check.Choice(report, element["kind"], at + "/kind", Kinds)) kind = (string)element["kind"];
                if (Check.Boolean(report, element["interactive"], at + "/interactive") && (bool)element["interactive"])
                {
                    interactive++;
                    if (kind == "decor") report.Add("invalid_value", at + "/interactive");
                    if (interactive == MaxInteractive + 1) report.Add("too_many_items", pointer);
                }
                Box(report, element, at);
                Flags(report, element, at, kind);
                var depth = Parent(report, element, at, ids);
                if (Check.Token(report, element["id"], at + "/id", Id))
                {
                    var id = (string)element["id"];
                    if (ids.ContainsKey(id)) report.Add("duplicate_name", at + "/id");
                    else ids[id] = depth;
                }
            }
        }

        private static void Box(Problems report, Obj element, string at)
        {
            Check.Integer(report, element["x"], at + "/x", -Coord, Coord);
            Check.Integer(report, element["y"], at + "/y", -Coord, Coord);
            Check.Integer(report, element["w"], at + "/w", 1, Coord);
            Check.Integer(report, element["h"], at + "/h", 1, Coord);
            if (element.Has("z")) Check.Integer(report, element["z"], at + "/z", -Coord, Coord);
            if (element.Has("clip") && Check.Object(report, element["clip"], at + "/clip", Rect, Rect))
            {
                var clip = (Obj)element["clip"];
                Check.Integer(report, clip["x"], at + "/clip/x", -Coord, Coord);
                Check.Integer(report, clip["y"], at + "/clip/y", -Coord, Coord);
                Check.Integer(report, clip["w"], at + "/clip/w", 0, Coord);
                Check.Integer(report, clip["h"], at + "/clip/h", 0, Coord);
            }
        }

        /// <summary>`scrolls` true needs a `clip`; `textOverflow` true only on a `text`.</summary>
        private static void Flags(Problems report, Obj element, string at, string kind)
        {
            if (element.Has("scrolls") && Check.Boolean(report, element["scrolls"], at + "/scrolls"))
            {
                if ((bool)element["scrolls"] && !element.Has("clip")) report.Add("invalid_value", at + "/scrolls");
            }
            if (element.Has("textOverflow") && Check.Boolean(report, element["textOverflow"], at + "/textOverflow"))
            {
                if ((bool)element["textOverflow"] && kind != "" && kind != "text") report.Add("invalid_value", at + "/textOverflow");
            }
        }

        /// <summary>`parent`: an earlier element of the same layout, at most 16 ancestors. Returns this element's ancestors.</summary>
        private static int Parent(Problems report, Obj element, string at, Dictionary<string, int> ids)
        {
            if (!element.Has("parent")) return 0;
            var parent = element["parent"] as string;
            if (parent == null)
            {
                report.Add("wrong_type", at + "/parent");
                return 0;
            }
            int ancestors;
            if (!ids.TryGetValue(parent, out ancestors))
            {
                report.Add("invalid_reference", at + "/parent");
                return 0;
            }
            var depth = ancestors + 1;
            if (depth > MaxAncestors) report.Add("too_deep", at + "/parent");
            return depth;
        }

        /// <summary>The canonical text of a valid model: the layout of docs/layout-stress.md 8.2.</summary>
        public static byte[] Write(Obj model)
        {
            var sb = new StringBuilder("{\n\"format\": \"" + Format + "\",\n\"formatVersion\": 1,\n");
            if (model.Has(Check.ExporterMember)) sb.Append("\"x-exporter\": " + Text.Quote((string)model[Check.ExporterMember]) + ",\n");
            var export = model.Get("export") as Obj;
            if (export != null && export.Count > 0) sb.Append("\"export\": " + Text.Compact(export, new[] { "name", "engine", "build" }) + ",\n");
            var layouts = new List<string>();
            foreach (Obj layout in (List<object>)model["layouts"])
            {
                var raw = new Dictionary<string, string>
                {
                    { "viewport", Text.Compact((Obj)layout["viewport"], new[] { "width", "height" }) },
                    { "elements", "[" },
                };
                if (layout.Has("safeArea")) raw["safeArea"] = Text.Compact((Obj)layout["safeArea"], Rect);
                var lines = new List<string>();
                foreach (Obj element in (List<object>)layout["elements"])
                {
                    var clip = new Dictionary<string, string>();
                    if (element.Has("clip")) clip["clip"] = Text.Compact((Obj)element["clip"], Rect);
                    lines.Add(Text.Compact(element, Element, clip));
                }
                // The head ends with `"elements": [}`: the `}` is dropped, the rows and the closing `]}` follow.
                var head = Text.Compact(layout, Layout, raw);
                layouts.Add(head.Substring(0, head.Length - 1) + "\n" + Text.Block(lines) + "]}");
            }
            sb.Append("\"layouts\": [\n" + Text.Block(layouts) + "]\n}\n");
            return Text.Bytes(sb.ToString());
        }
    }
}
