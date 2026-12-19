using System.Collections.Generic;

namespace ShipCheck.Exporters.Core.Ui
{
    /// <summary>
    /// The class tables of an engine (docs/exporters.md 3.2, 3.3, EX-7). The mechanism is the Core's; the table keyed by
    /// the engine's own class names is the seam's. The first class of a node's chain (the most specific) that is
    /// listed decides: `structure` is a node with nothing to judge, `unmarked` a class the table will not decide. A
    /// class that is not listed and has no listed parent is `unmarked`; the plain base class (`Plain`) is `structure`.
    /// </summary>
    public sealed class ClassTable
    {
        public Dictionary<string, string> Contrast = new Dictionary<string, string>();
        public Dictionary<string, string> Layout = new Dictionary<string, string>();
        /// <summary>A node whose most specific class is this one is `structure` (a plain base class that draws nothing). "" for none.</summary>
        public string Plain = "";
        /// <summary>The class of a node that scrolls its children (`scrolls` defaults to true for it). "" for none.</summary>
        public string Scroll = "";
    }

    /// <summary>The verdict on one node.</summary>
    public sealed class Verdict
    {
        public const string Export = "export";
        public const string Structure = "structure";
        public const string Unmarked = "unmarked";

        public string State = Unmarked;
        public string Kind = "";
        public bool Interactive;
        public bool Assumed;
    }

    /// <summary>Marks and the class table of the UI exports. `kind` and `interactive` are the developer's to state; a mark on the node wins, else the table gives a value that the run says it assumed, and a node that neither covers is left out and counted, never written as `exempt`.</summary>
    public static class Classify
    {
        public const string Id = "^[A-Za-z0-9][A-Za-z0-9_./:-]{0,63}$";
        public const int IdMax = 64;
        public static readonly string[] ContrastKinds = { "text", "component", "exempt" };
        public static readonly string[] LayoutKinds = { "button", "text", "image", "container", "decor" };

        /// <summary>The type of the value each mark takes: s string, b bool, i int.</summary>
        private static readonly Dictionary<string, char> Marks = new Dictionary<string, char>
        {
            { "contrast", 's' }, { "layout", 's' }, { "interactive", 'b' }, { "scrolls", 'b' },
            { "fg", 's' }, { "bg", 's' }, { "weight", 'i' }, { "id", 's' }, { "skip", 'b' }, { "decor", 'b' },
        };

        /// <summary>What the table says of a class chain: a kind, `structure` or `unmarked`.</summary>
        public static string Lookup(Dictionary<string, string> table, List<string> classes, string plain)
        {
            if (classes.Count > 0 && plain != "" && classes[0] == plain) return Verdict.Structure;
            foreach (var name in classes)
            {
                string kind;
                if (table.TryGetValue(name, out kind)) return kind;
            }
            return Verdict.Unmarked;
        }

        /// <summary>The first of `keys` whose mark is wrong (a wrong type, a kind of the other list, a colour that is not one, a `bg` with alpha, a weight outside 1 to 1000, `interactive` true on a decor), "" when all are right.</summary>
        public static string BadMark(Node record, string[] keys)
        {
            foreach (var key in keys)
            {
                if (record.Marks.Has(key) && !MarkOk(key, record.Marks[key], record.Marks)) return key;
            }
            return "";
        }

        private static bool MarkOk(string key, object value, Obj marks)
        {
            var type = Marks[key];
            long number = 0;
            if (type == 's' && !(value is string)) return false;
            if (type == 'b' && !(value is bool)) return false;
            if (type == 'i' && !Check.TryInt(value, out number)) return false;
            if (key == "contrast") return System.Array.IndexOf(ContrastKinds, (string)value) >= 0;
            if (key == "layout") return System.Array.IndexOf(LayoutKinds, (string)value) >= 0;
            if (key == "fg") return Colour.Parse(value) != null;
            if (key == "bg")
            {
                var colour = Colour.Parse(value);
                return colour != null && colour[3] == 255;
            }
            if (key == "weight") return number >= 1 && number <= 1000;
            if (key == "interactive" && (bool)value)
            {
                var layout = marks.Has("layout") ? marks["layout"] as string : "";
                return layout != "decor" && !(marks.Has("decor") && marks["decor"] is bool && (bool)marks["decor"]);
            }
            return true;
        }

        /// <summary>The id of an exported element: the mark `id`, else the node path. Returns the id, or the problem; an id that does not fit the grammar of the formats is refused, never shortened or rewritten.</summary>
        public static string ElementId(Node record, out Obj problem)
        {
            problem = null;
            var id = record.Marks.Has("id") ? (string)record.Marks["id"] : record.Path;
            var length = Text.Length(id);
            if (length > IdMax)
            {
                problem = new Obj().Set("code", "exporter.id_too_long").Set("path", record.Path).Set("length", (long)length).Set("limit", (long)IdMax);
                return "";
            }
            if (!Check.Matches(Id, id))
            {
                problem = new Obj().Set("code", "exporter.id_invalid").Set("path", record.Path);
                return "";
            }
            return id;
        }

        private static bool Flag(Obj marks, string key) { return marks.Has(key) && marks[key] is bool && (bool)marks[key]; }

        /// <summary>UI contrast: export (with its kind), structure or unmarked.</summary>
        public static Verdict Contrast(Node record, ClassTable table)
        {
            var marks = record.Marks;
            if (marks.Has("contrast")) return new Verdict { State = Verdict.Export, Kind = (string)marks["contrast"] };
            if (Flag(marks, "decor")) return new Verdict { State = Verdict.Export, Kind = "exempt" };
            var found = Lookup(table.Contrast, record.Classes, table.Plain);
            if (found == Verdict.Structure) return new Verdict { State = Verdict.Structure };
            if (found != "text" || record.Text == null) return new Verdict();
            // A disabled control is `exempt` (docs/ui-contrast.md 8.7 step 1): not judged, and said as assumed.
            return new Verdict { State = Verdict.Export, Kind = record.Disabled ? "exempt" : "text", Assumed = true };
        }

        /// <summary>Layout stress: export (kind, interactive, assumed), structure or unmarked. A container that clips is exported even when the table calls it structure, so a clip is never lost.</summary>
        public static Verdict Layout(Node record, ClassTable table)
        {
            var marks = record.Marks;
            var found = Lookup(table.Layout, record.Classes, table.Plain);
            string kind;
            var assumed = false;
            if (Flag(marks, "decor"))
            {
                kind = "decor";
            }
            else if (marks.Has("layout"))
            {
                kind = (string)marks["layout"];
            }
            else if (found != Verdict.Structure && found != Verdict.Unmarked)
            {
                kind = found;
                assumed = true;
            }
            else if (found == Verdict.Structure && record.Clips)
            {
                kind = "container";
                assumed = true;
            }
            else if (found == Verdict.Structure)
            {
                return new Verdict { State = Verdict.Structure };
            }
            else
            {
                return new Verdict();
            }
            var interactive = false;
            if (marks.Has("interactive"))
            {
                interactive = (bool)marks["interactive"];
            }
            else if (kind != "decor")
            {
                if (found != kind && !(found == Verdict.Structure && kind == "container")) return new Verdict();
                interactive = kind == "button" && !record.Disabled;
                assumed = true;
            }
            return new Verdict { State = Verdict.Export, Kind = kind, Interactive = interactive, Assumed = assumed };
        }
    }
}
