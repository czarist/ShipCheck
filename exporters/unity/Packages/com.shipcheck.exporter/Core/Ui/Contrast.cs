using System.Collections.Generic;

namespace ShipCheck.Exporters.Core.Ui
{
    /// <summary>What a screen build left out and why, counted.</summary>
    public sealed class Counts
    {
        public long Hidden, Skipped, Structure, Omitted, Assumed;

        public void Add(Counts other)
        {
            Hidden += other.Hidden;
            Skipped += other.Skipped;
            Structure += other.Structure;
            Omitted += other.Omitted;
            Assumed += other.Assumed;
        }

        public Obj ToObj()
        {
            return new Obj().Set("hidden", Hidden).Set("skipped", Skipped).Set("structure", Structure).Set("omitted", Omitted).Set("assumed", Assumed);
        }
    }

    /// <summary>The outcome of one screen (or one layout).</summary>
    public sealed class ScreenResult
    {
        public List<object> Elements = new List<object>();
        public List<Obj> Problems = new List<Obj>();
        public Counts Counts = new Counts();
        public long Interactive;
    }

    /// <summary>
    /// One screen of the UI contrast export (docs/exporters.md 3.2, docs/ui-contrast.md 2.5 to 2.7) from the node
    /// records of a laid-out scene, in tree order. Nothing is guessed: a colour is the one the engine resolved (the
    /// colour of the node's state, the flat fill of the nearest backgrounds, both times the node's tint) or the one the
    /// developer declared on the node; what cannot be resolved is left out and counted.
    /// </summary>
    public static class Contrast
    {
        public static readonly string[] MarkKeys = { "contrast", "fg", "bg", "weight", "id", "skip", "decor" };
        public const int MaxProblems = 20;
        public const int DefaultWeight = 400;

        /// <summary>`backdrop` is the declared colour behind the root ([r, g, b] or null); `ledger` collects what was assumed, left out or unresolved.</summary>
        public static ScreenResult Screen(IList<Node> nodes, int[] backdrop, Ledger ledger, ClassTable table)
        {
            var result = new ScreenResult();
            var counts = result.Counts;
            var dead = new int[nodes.Count];
            for (var i = 0; i < nodes.Count; i++)
            {
                var node = nodes[i];
                var bad = Classify.BadMark(node, MarkKeys);
                if (bad != "")
                {
                    result.Problems.Add(new Obj().Set("code", "exporter.mark_invalid").Set("path", node.Path).Set("key", bad));
                    continue;
                }
                var parent = node.Parent;
                if (Skip(node) || (parent >= 0 && dead[parent] == 1))
                {
                    dead[i] = 1;
                    counts.Skipped++;
                    continue;
                }
                if (!node.Visible || Transparent(node) || node.Box[2] < 1 || node.Box[3] < 1)
                {
                    dead[i] = 2;
                    counts.Hidden++;
                    continue;
                }
                var verdict = Classify.Contrast(node, table);
                if (verdict.State == Verdict.Structure)
                {
                    counts.Structure++;
                }
                else if (verdict.State == Verdict.Unmarked)
                {
                    ledger.Add("exporter.element_unmarked", node.Classes[0], new Obj().Set("element", node.Path).Set("class", node.Classes[0]));
                    counts.Omitted++;
                }
                else
                {
                    Export(nodes, i, verdict, backdrop, ledger, result);
                }
                if (result.Problems.Count >= MaxProblems) break;
            }
            return result;
        }

        internal static bool Skip(Node node) { return node.Marks.Has("skip") && (bool)node.Marks["skip"]; }

        /// <summary>Nothing of the node is seen: its tint is fully transparent.</summary>
        private static bool Transparent(Node node) { return node.Tint[3] == 0 || node.SelfTint[3] == 0; }

        private static void Export(IList<Node> nodes, int i, Verdict verdict, int[] backdrop, Ledger ledger, ScreenResult into)
        {
            var node = nodes[i];
            Obj problem;
            var id = Classify.ElementId(node, out problem);
            if (problem != null)
            {
                into.Problems.Add(problem);
                return;
            }
            var element = new Obj().Set("id", id).Set("kind", verdict.Kind);
            if (verdict.Kind != "exempt")
            {
                string code, reason;
                var members = Colours(nodes, i, verdict.Kind, backdrop, out code, out reason);
                if (members == null)
                {
                    ledger.Add(code, reason, new Obj().Set("element", node.Path).Set("reason", reason));
                    into.Counts.Omitted++;
                    return;
                }
                foreach (var pair in members) element[pair.Key] = pair.Value;
            }
            if (verdict.Assumed)
            {
                ledger.Add("exporter.element_assumed", node.Classes[0] + "|" + verdict.Kind, new Obj().Set("class", node.Classes[0]).Set("kind", verdict.Kind));
                into.Counts.Assumed++;
            }
            into.Elements.Add(element);
        }

        /// <summary>`fg`, `bg` and, for text, `sizePx` and `weight` of a `text` or `component` element, or null with the code and reason that left it out.</summary>
        private static Obj Colours(IList<Node> nodes, int i, string kind, int[] backdrop, out string code, out string reason)
        {
            var node = nodes[i];
            var marks = node.Marks;
            code = "exporter.element_unresolved";
            reason = "foreground";
            var fg = Foreground(node, kind);
            if (fg == null) return null;
            var members = new Obj();
            if (kind == "text")
            {
                var size = node.Text != null ? node.Text.Size : 0;
                if (size < 1 || size > 1000)
                {
                    reason = "size";
                    return null;
                }
                members.Set("sizePx", (long)size);
                var weight = marks.Has("weight") ? (int)Check.N(marks["weight"]) : node.Text != null ? node.Text.Weight : DefaultWeight;
                if (weight != DefaultWeight) members.Set("weight", (long)weight);
            }
            int[] behind;
            if (marks.Has("bg"))
            {
                var parsed = Colour.Parse(marks["bg"]);
                behind = new[] { parsed[0], parsed[1], parsed[2] };
            }
            else
            {
                var found = Background.Resolve(Layers(nodes, kind == "text" ? i : node.Parent), backdrop);
                if (!found.Ok)
                {
                    code = "exporter.background_unknown";
                    reason = found.Reason;
                    return null;
                }
                behind = found.Rgb;
            }
            members.Set("fg", Colour.ToHex(fg));
            members.Set("bg", Colour.ToHex(new[] { behind[0], behind[1], behind[2], 255 }));
            return members;
        }

        /// <summary>The colour the element is drawn in: the declared one, else the node's text colour in its state (a text) or its own flat fill (a component), times the node's tint. Null when the engine gives none; a colour that the player cannot see (alpha 0) is null too.</summary>
        private static int[] Foreground(Node node, string kind)
        {
            int[] colour = null;
            if (node.Marks.Has("fg")) colour = Colour.Parse(node.Marks["fg"]);
            else if (kind == "text" && node.Text != null) colour = Colour.Tint(node.Text.Fg, Own(node));
            else if (kind == "component" && node.Layer.State == Layer.Flat) colour = Colour.Tint(node.Layer.Rgba, Own(node));
            if (colour == null || colour[3] == 0) return null;
            return colour;
        }

        internal static int[] Own(Node node) { return Colour.Tint(node.Tint, node.SelfTint); }

        /// <summary>The backgrounds from `start` outward through the Control ancestors, nearest first, each with its tint.</summary>
        private static List<Layer> Layers(IList<Node> nodes, int start)
        {
            var layers = new List<Layer>();
            var at = start;
            while (at >= 0)
            {
                var layer = nodes[at].Layer;
                layers.Add(new Layer { State = layer.State, Rgba = Colour.Tint(layer.Rgba, Own(nodes[at])) });
                at = nodes[at].Parent;
            }
            return layers;
        }
    }
}
