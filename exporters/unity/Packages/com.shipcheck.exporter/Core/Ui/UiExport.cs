using System.Collections.Generic;
using ShipCheck.Exporters.Core.Formats;

namespace ShipCheck.Exporters.Core.Ui
{
    /// <summary>What the engine seam decides for the UI exporters: the class tables and the grammar of its scene and theme references.</summary>
    public sealed class UiOptions
    {
        public ClassTable Classes = new ClassTable();
        /// <summary>The grammar of a `scene` of the config (a scene the seam loads). The default accepts any relative-looking text without a backslash or a colon.</summary>
        public string Scene = "^[^\\\\:]{1,240}$";
        /// <summary>The grammar of a `theme` of the config.</summary>
        public string Theme = "^[^\\\\:]{1,240}$";
    }

    /// <summary>A node set the seam read for UI contrast: one theme, one screen.</summary>
    public sealed class ContrastShot
    {
        public string Theme = "default";
        public string Screen = "";
        public List<Node> Nodes = new List<Node>();
    }

    /// <summary>A node set the seam read for layout stress: one screen at one resolution; `Next` is the same scene one frame later (or empty).</summary>
    public sealed class LayoutShot
    {
        public string Screen = "";
        public int Width, Height;
        public List<Node> Nodes = new List<Node>();
        public List<Node> Next = new List<Node>();
    }

    /// <summary>One file built: the format id, the stem and the model.</summary>
    public sealed class UiFile
    {
        public string Id = "";
        public string Stem = "";
        public Obj Model = new Obj();
    }

    /// <summary>The outcome of a UI build or write.</summary>
    public sealed class UiResult
    {
        public bool Ok;
        public List<UiFile> Files = new List<UiFile>();
        public List<Obj> Problems = new List<Obj>();
        public List<Obj> Notes = new List<Obj>();
        public Obj Summary = new Obj();
        public List<string> Paths = new List<string>();
    }

    /// <summary>
    /// The UI exporters over the node records (docs/exporters.md 3.2, 3.3): the config check, the build of the models of
    /// the UI contrast and layout stress exports (one file per theme, up to four files, split by the format's caps),
    /// the `strict` rule, and the write through the validator, writer and sink. Plain data in, plain data out.
    ///
    /// Config (an Obj; every member optional unless said):
    ///   screens      [{id, scene, backdrop}]  the screen states to export (required)
    ///   themes       [{id, name, theme}]      contrast only: one file per theme (default one, `default`)
    ///   reference    [width, height]          contrast only: the resolution the scene is laid out at (the seam's)
    ///   resolutions  [{width, height, safe_area}]  layout only (required): the matrix, one layout per screen and entry
    ///   safe_area    {left, top, right, bottom}    layout only: insets in pixels for every entry that has none of its own
    ///   frames       1 to 60: the frames the seam waits for the layout to settle
    ///   backdrop     "#rrggbb": the colour behind every screen that declares none
    ///   strict       bool: any omission or unstable layout refuses the whole export
    ///   stem         file name stem (default `ui`); name, engine, build: labels; signature: the `x-exporter` label
    /// </summary>
    public static class UiExport
    {
        public const string Contrast = "ui_contrast";
        public const string Layout = "layout_stress";
        public static readonly string[] Keys = { "screens", "themes", "reference", "resolutions", "safe_area", "frames", "backdrop", "strict", "stem", "name", "engine", "build", "signature" };
        public const string Name = "^[A-Za-z0-9_-]{1,24}$";
        public const int MaxViewport = 32768;
        private static readonly string[] Insets = { "left", "top", "right", "bottom" };
        /// <summary>What `strict` refuses: the codes that name an omission or a half-finished layout.</summary>
        public static readonly string[] Strict = { "exporter.element_unmarked", "exporter.background_unknown", "exporter.element_unresolved", "exporter.layout_unstable" };

        /// <summary>The first key of the config that is wrong for the export `kind`, "" when right.</summary>
        public static string Check(Obj config, string kind, UiOptions options)
        {
            foreach (var key in config.Keys)
            {
                if (System.Array.IndexOf(Keys, key) < 0) return key;
            }
            if (!Screens(config.Get("screens"), kind == Layout ? LayoutStress.MaxLayouts : UiContrast.MaxScreens, options)) return "screens";
            if (kind == Contrast && config.Has("themes") && !Themes(config["themes"], options)) return "themes";
            if (kind == Contrast && config.Has("reference") && !Size(config["reference"])) return "reference";
            if (kind == Layout && !Resolutions(config.Get("resolutions"))) return "resolutions";
            if (kind == Layout && config.Has("safe_area") && !AllFit(config["safe_area"], (List<object>)config["resolutions"])) return "safe_area";
            if (config.Has("frames"))
            {
                long frames;
                if (!Core.Check.TryInt(config["frames"], out frames) || frames < 1 || frames > 60) return "frames";
            }
            if (config.Has("backdrop") && !Opaque(config["backdrop"])) return "backdrop";
            if (config.Has("strict") && !(config["strict"] is bool)) return "strict";
            if (config.Has("stem") && (!(config["stem"] is string) || !Core.Check.Matches(Name, (string)config["stem"]))) return "stem";
            foreach (var key in new[] { "name", "engine", "build" })
            {
                if (config.Has(key) && !(config[key] is string)) return key;
            }
            if (config.Has("signature") && (!(config["signature"] is string) || !Core.Check.Printable((string)config["signature"]))) return "signature";
            return "";
        }

        /// <summary>The models of the UI contrast export, one file per theme (more when a theme passes a cap of the format).</summary>
        public static UiResult BuildContrast(Obj config, IList<ContrastShot> shots, UiOptions options)
        {
            var bad = Check(config, Contrast, options);
            if (bad != "") return Failed(new Obj().Set("code", "exporter.config_invalid").Set("key", bad), new Ledger());
            var ledger = new Ledger();
            var found = new Found();
            var index = new Dictionary<string, List<Node>>();
            foreach (var shot in shots) index[shot.Theme + "|" + shot.Screen] = shot.Nodes;
            var themes = config.Has("themes") ? (List<object>)config["themes"] : new List<object> { new Obj().Set("id", "default").Set("name", "") };
            foreach (Obj theme in themes)
            {
                var screens = new List<object>();
                foreach (Obj screen in (List<object>)config["screens"])
                {
                    List<Node> nodes;
                    if (!index.TryGetValue((string)theme["id"] + "|" + (string)screen["id"], out nodes)) nodes = new List<Node>();
                    var color = Ui.Colour.Parse(screen.Has("backdrop") ? screen["backdrop"] : config.Has("backdrop") ? config["backdrop"] : "");
                    var backdrop = color != null ? new[] { color[0], color[1], color[2] } : null;
                    var built = Ui.Contrast.Screen(nodes, backdrop, ledger, options.Classes);
                    found.Problems.AddRange(built.Problems);
                    found.Counts.Add(built.Counts);
                    if (built.Elements.Count > UiContrast.MaxElements)
                    {
                        found.Problems.Add(new Obj().Set("code", "exporter.limit_elements").Set("screen", screen["id"]).Set("count", (long)built.Elements.Count).Set("limit", (long)UiContrast.MaxElements));
                    }
                    screens.Add(new Obj().Set("id", screen["id"]).Set("elements", built.Elements));
                }
                var stem = (config.Has("stem") ? (string)config["stem"] : "ui") + "-" + (string)theme["id"];
                Files(found, config, Contrast, stem, Labels(config, theme.Has("name") ? (string)theme["name"] : (string)theme["id"]), screens);
            }
            return Finish(found, ledger, config, UiContrast.MaxExports, UiContrast.Validate);
        }

        /// <summary>The models of the layout stress export: one layout per screen and resolution, in files of at most 120 layouts and 10000 elements.</summary>
        public static UiResult BuildLayout(Obj config, IList<LayoutShot> shots, UiOptions options)
        {
            var bad = Check(config, Layout, options);
            if (bad != "") return Failed(new Obj().Set("code", "exporter.config_invalid").Set("key", bad), new Ledger());
            var ledger = new Ledger();
            var found = new Found();
            var index = new Dictionary<string, LayoutShot>();
            foreach (var shot in shots) index[shot.Screen + "|" + Text.Str(shot.Width) + "x" + Text.Str(shot.Height)] = shot;
            var layouts = new List<object>();
            foreach (Obj screen in (List<object>)config["screens"])
            {
                foreach (Obj size in (List<object>)config["resolutions"])
                {
                    LayoutShot shot;
                    if (!index.TryGetValue((string)screen["id"] + "|" + Text.Str(size["width"]) + "x" + Text.Str(size["height"]), out shot)) shot = new LayoutShot();
                    layouts.Add(LayoutOf((string)screen["id"], size, config, shot, ledger, found, options));
                }
            }
            Files(found, config, Layout, config.Has("stem") ? (string)config["stem"] : "ui", Labels(config, config.Has("name") ? (string)config["name"] : ""), layouts);
            return Finish(found, ledger, config, LayoutStress.MaxExports, LayoutStress.Validate);
        }

        /// <summary>Writes every file of a built result into `folder` (absolute, existing). All are validated and encoded first, so a model that fails writes nothing; a file that exists is never overwritten (the next counter is taken).</summary>
        public static UiResult Write(UiResult built, string folder)
        {
            var result = new UiResult { Notes = built.Notes, Summary = built.Summary };
            if (!built.Ok)
            {
                result.Problems = built.Problems;
                return result;
            }
            foreach (var file in built.Files)
            {
                var encoded = Exporter.Encode(file.Id, file.Model);
                if (!encoded.Ok)
                {
                    result.Problems = encoded.Problems;
                    return result;
                }
            }
            foreach (var file in built.Files)
            {
                var written = Exporter.Write(file.Id, file.Model, folder, file.Stem);
                if (!written.Ok)
                {
                    result.Problems = written.Problems;
                    return result;
                }
                result.Paths.Add(written.Path);
            }
            result.Ok = true;
            return result;
        }

        private sealed class Found
        {
            public List<UiFile> Files = new List<UiFile>();
            public List<Obj> Problems = new List<Obj>();
            public Counts Counts = new Counts();
            public long Screens, Elements;
        }

        private static UiResult Failed(Obj problem, Ledger ledger)
        {
            return new UiResult { Problems = new List<Obj> { problem }, Notes = ledger.All() };
        }

        /// <summary>The `export` labels of a file: cleaned, and left out when empty (never an empty string).</summary>
        private static Obj Labels(Obj config, string name)
        {
            var labels = new Obj();
            var given = new[] { new[] { "name", name }, new[] { "engine", config.Has("engine") ? (string)config["engine"] : "" }, new[] { "build", config.Has("build") ? (string)config["build"] : "" } };
            foreach (var pair in given)
            {
                var text = Core.Check.CleanLabel(pair[1]);
                if (text != "") labels.Set(pair[0], text);
            }
            return labels;
        }

        private static long ElementsOf(object unit) { return ((List<object>)((Obj)unit)["elements"]).Count; }

        /// <summary>Splits `units` (screens or layouts, in order) into files by the caps of the format and appends them.</summary>
        private static void Files(Found found, Obj config, string id, string stem, Obj labels, List<object> units)
        {
            var contrast = id == Contrast;
            var maxUnits = contrast ? UiContrast.MaxScreens : LayoutStress.MaxLayouts;
            var maxItems = contrast ? UiContrast.MaxElements : LayoutStress.MaxElementsExport;
            var groups = new List<List<object>>();
            var current = new List<object>();
            long items = 0;
            foreach (var unit in units)
            {
                var size = ElementsOf(unit);
                if (current.Count > 0 && (current.Count + 1 > maxUnits || items + size > maxItems))
                {
                    groups.Add(current);
                    current = new List<object>();
                    items = 0;
                }
                current.Add(unit);
                items += size;
            }
            if (current.Count > 0) groups.Add(current);
            var signature = config.Has("signature") ? (string)config["signature"] : Exporter.Signature();
            foreach (var group in groups)
            {
                var model = new Obj();
                if (signature != "") model.Set(Core.Check.ExporterMember, signature);
                if (labels.Count > 0) model.Set("export", labels);
                model.Set(contrast ? "screens" : "layouts", group);
                found.Files.Add(new UiFile { Id = id, Stem = stem, Model = model });
                foreach (var unit in group) found.Elements += ElementsOf(unit);
                found.Screens += group.Count;
            }
        }

        /// <summary>One layout of a screen at a size.</summary>
        private static Obj LayoutOf(string screen, Obj size, Obj config, LayoutShot shot, Ledger ledger, Found found, UiOptions options)
        {
            var where = screen + " " + Text.Str(size["width"]) + "x" + Text.Str(size["height"]);
            var built = Ui.Layout.Screen(shot.Nodes, ledger, options.Classes);
            found.Problems.AddRange(built.Problems);
            found.Counts.Add(built.Counts);
            if (built.Elements.Count > LayoutStress.MaxElements)
            {
                found.Problems.Add(new Obj().Set("code", "exporter.limit_elements").Set("screen", where).Set("count", (long)built.Elements.Count).Set("limit", (long)LayoutStress.MaxElements));
            }
            if (built.Interactive > LayoutStress.MaxInteractive)
            {
                found.Problems.Add(new Obj().Set("code", "exporter.limit_interactive").Set("screen", where).Set("count", built.Interactive).Set("limit", (long)LayoutStress.MaxInteractive));
            }
            if (shot.Next.Count > 0)
            {
                foreach (var path in Ui.Layout.Unstable(shot.Nodes, shot.Next))
                {
                    ledger.Add("exporter.layout_unstable", where, new Obj().Set("screen", where).Set("element", path));
                }
            }
            var made = new Obj().Set("screen", screen).Set("viewport", new Obj().Set("width", size["width"]).Set("height", size["height"])).Set("elements", built.Elements);
            var area = SafeArea(size, config);
            if (area != null) made.Set("safeArea", area);
            return made;
        }

        private static long Inset(Obj insets, string key) { return insets.Has(key) ? Core.Check.N(insets[key]) : 0; }

        /// <summary>The safe area of an entry from its insets (its own, else the global ones); null when every inset is 0.</summary>
        private static Obj SafeArea(Obj size, Obj config)
        {
            var insets = size.Has("safe_area") ? (Obj)size["safe_area"] : config.Has("safe_area") ? (Obj)config["safe_area"] : new Obj();
            long sum = 0;
            foreach (var key in Insets) sum += Inset(insets, key);
            if (sum == 0) return null;
            var left = Inset(insets, "left");
            var top = Inset(insets, "top");
            return new Obj().Set("x", left).Set("y", top).Set("w", Core.Check.N(size["width"]) - left - Inset(insets, "right")).Set("h", Core.Check.N(size["height"]) - top - Inset(insets, "bottom"));
        }

        /// <summary>The caps on the number of files, the validator, `strict`, and the result.</summary>
        private static UiResult Finish(Found found, Ledger ledger, Obj config, int maxExports, System.Func<object, List<Obj>> validate)
        {
            var problems = found.Problems.Count > 20 ? found.Problems.GetRange(0, 20) : new List<Obj>(found.Problems);
            if (found.Files.Count > maxExports)
            {
                problems.Add(new Obj().Set("code", "exporter.limit_exports").Set("count", (long)found.Files.Count).Set("limit", (long)maxExports));
            }
            if (problems.Count == 0)
            {
                foreach (var file in found.Files) problems.AddRange(validate(file.Model));
            }
            var summary = new Obj().Set("files", (long)found.Files.Count).Set("screens", found.Screens).Set("elements", found.Elements).Set("counts", found.Counts.ToObj());
            if (problems.Count == 0 && config.Has("strict") && (bool)config["strict"])
            {
                long refused = 0;
                foreach (var note in ledger.All())
                {
                    if (System.Array.IndexOf(Strict, (string)note["code"]) >= 0) refused += (long)note["count"];
                }
                if (refused > 0) problems.Add(new Obj().Set("code", "exporter.strict_failed").Set("count", refused));
            }
            if (problems.Count > 0) return new UiResult { Problems = problems, Notes = ledger.All(), Summary = summary };
            return new UiResult { Ok = true, Files = found.Files, Notes = ledger.All(), Summary = summary };
        }

        private static bool Screens(object value, int most, UiOptions options)
        {
            var list = value as List<object>;
            if (list == null || list.Count == 0 || list.Count > most) return false;
            var seen = new HashSet<string>();
            foreach (var item in list)
            {
                var screen = item as Obj;
                if (screen == null) return false;
                foreach (var key in screen.Keys)
                {
                    if (key != "id" && key != "scene" && key != "backdrop") return false;
                }
                var id = screen.Get("id") as string;
                if (id == null || !Core.Check.Matches(UiContrast.Id, id) || seen.Contains(id)) return false;
                seen.Add(id);
                if (screen.Has("scene") && !Reference(screen["scene"], options.Scene)) return false;
                if (screen.Has("backdrop") && !Opaque(screen["backdrop"])) return false;
            }
            return true;
        }

        private static bool Reference(object value, string pattern)
        {
            var text = value as string;
            return text != null && Core.Check.Matches(pattern, text) && !text.Contains("..");
        }

        private static bool Themes(object value, UiOptions options)
        {
            var list = value as List<object>;
            if (list == null || list.Count == 0 || list.Count > UiContrast.MaxExports) return false;
            var seen = new HashSet<string>();
            foreach (var item in list)
            {
                var theme = item as Obj;
                if (theme == null) return false;
                foreach (var key in theme.Keys)
                {
                    if (key != "id" && key != "name" && key != "theme") return false;
                }
                var id = theme.Get("id") as string;
                if (id == null || !Core.Check.Matches(Name, id) || seen.Contains(id)) return false;
                seen.Add(id);
                if (theme.Has("name") && !(theme["name"] is string)) return false;
                if (theme.Has("theme") && !Reference(theme["theme"], options.Theme)) return false;
            }
            return true;
        }

        private static bool Size(object value)
        {
            var list = value as List<object>;
            return list != null && list.Count == 2 && Dimension(list[0]) && Dimension(list[1]);
        }

        private static bool Dimension(object value)
        {
            long number;
            return Core.Check.TryInt(value, out number) && number >= 1 && number <= MaxViewport;
        }

        private static bool Resolutions(object value)
        {
            var list = value as List<object>;
            if (list == null || list.Count == 0 || list.Count > LayoutStress.MaxLayouts) return false;
            var seen = new HashSet<string>();
            foreach (var item in list)
            {
                var entry = item as Obj;
                if (entry == null) return false;
                foreach (var key in entry.Keys)
                {
                    if (key != "width" && key != "height" && key != "safe_area") return false;
                }
                if (!Dimension(entry.Get("width")) || !Dimension(entry.Get("height"))) return false;
                var at = Text.Str(entry["width"]) + "x" + Text.Str(entry["height"]);
                if (seen.Contains(at) || (entry.Has("safe_area") && !Fits(entry["safe_area"], entry))) return false;
                seen.Add(at);
            }
            return true;
        }

        /// <summary>Insets with room left: no inset is negative and each is a whole number.</summary>
        private static bool InsetsOk(object value)
        {
            var insets = value as Obj;
            if (insets == null) return false;
            foreach (var key in insets.Keys)
            {
                long number;
                if (System.Array.IndexOf(Insets, key) < 0 || !Core.Check.TryInt(insets[key], out number) || number < 0) return false;
            }
            return true;
        }

        /// <summary>The global insets leave room in every entry that has no insets of its own.</summary>
        private static bool AllFit(object insets, List<object> sizes)
        {
            foreach (Obj size in sizes)
            {
                if (!size.Has("safe_area") && !Fits(insets, size)) return false;
            }
            return InsetsOk(insets);
        }

        private static bool Fits(object insets, Obj size)
        {
            if (!InsetsOk(insets)) return false;
            var box = (Obj)insets;
            return Core.Check.N(size["width"]) - Inset(box, "left") - Inset(box, "right") >= 1 && Core.Check.N(size["height"]) - Inset(box, "top") - Inset(box, "bottom") >= 1;
        }

        private static bool Opaque(object value)
        {
            var colour = Ui.Colour.Parse(value);
            return colour != null && colour[3] == 255;
        }
    }
}
