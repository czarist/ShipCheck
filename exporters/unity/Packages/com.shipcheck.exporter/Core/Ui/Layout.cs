using System;
using System.Collections.Generic;

namespace ShipCheck.Exporters.Core.Ui
{
    /// <summary>
    /// One layout of the layout stress export (docs/exporters.md 3.3, docs/layout-stress.md 2.5, 2.6): the elements of
    /// a scene laid out at one resolution, from the node records in tree order. The boxes are the engine's, in
    /// viewport pixels, already rounded outward by the seam; `parent` is the nearest exported ancestor; `clip` is the
    /// node's own box when it clips its children; `textOverflow` is the engine's own report (see `Overflows`), written
    /// true or false for a text the engine reported on and left out for one it did not.
    /// </summary>
    public static class Layout
    {
        public static readonly string[] MarkKeys = { "layout", "interactive", "scrolls", "id", "skip", "decor" };
        public const long Coord = 1000000;
        public const int MaxProblems = 20;

        public static ScreenResult Screen(IList<Node> nodes, Ledger ledger, ClassTable table)
        {
            var found = new ScreenResult();
            var dead = new int[nodes.Count];
            var exported = new Dictionary<int, string>();
            for (var i = 0; i < nodes.Count; i++)
            {
                var node = nodes[i];
                var bad = Classify.BadMark(node, MarkKeys);
                if (bad != "")
                {
                    found.Problems.Add(new Obj().Set("code", "exporter.mark_invalid").Set("path", node.Path).Set("key", bad));
                    continue;
                }
                var counts = found.Counts;
                var parent = node.Parent;
                if (Contrast.Skip(node) || (parent >= 0 && dead[parent] == 1))
                {
                    dead[i] = 1;
                    counts.Skipped++;
                    continue;
                }
                if (!node.Visible || node.Tint[3] == 0 || node.SelfTint[3] == 0 || node.Box[2] < 1 || node.Box[3] < 1)
                {
                    dead[i] = 2;
                    counts.Hidden++;
                    continue;
                }
                var verdict = Classify.Layout(node, table);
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
                    Export(nodes, i, verdict, exported, ledger, found, table);
                }
                if (found.Problems.Count >= MaxProblems) break;
            }
            return found;
        }

        /// <summary>The engine's report that a text did not fit its box: it cut lines, or it trims or clips a single line that its own font measures wider than the box. The measure is the engine's, never ours.</summary>
        public static bool Overflows(Overflow overflow)
        {
            if (overflow.Lines > overflow.Visible) return true;
            return overflow.Trims && !overflow.Wraps && overflow.TextW > overflow.BoxW;
        }

        /// <summary>The records whose box changed between two walks of the same scene, one frame apart: their paths, and the paths of the nodes that exist in only one walk.</summary>
        public static List<string> Unstable(IList<Node> first, IList<Node> second)
        {
            var changed = new List<string>();
            for (var i = 0; i < Math.Max(first.Count, second.Count); i++)
            {
                if (i >= first.Count) changed.Add(second[i].Path);
                else if (i >= second.Count || first[i].Path != second[i].Path || !SameBox(first[i].Box, second[i].Box) || first[i].Z != second[i].Z) changed.Add(first[i].Path);
            }
            return changed;
        }

        private static bool SameBox(int[] a, int[] b)
        {
            for (var i = 0; i < 4; i++)
            {
                if (a[i] != b[i]) return false;
            }
            return true;
        }

        private static void Export(IList<Node> nodes, int i, Verdict verdict, Dictionary<int, string> exported, Ledger ledger, ScreenResult found, ClassTable table)
        {
            var node = nodes[i];
            Obj problem;
            var id = Classify.ElementId(node, out problem);
            if (problem != null)
            {
                found.Problems.Add(problem);
                return;
            }
            var box = node.Box;
            if (!InRange(box, node.Z))
            {
                ledger.Add("exporter.element_unresolved", "box_range", new Obj().Set("element", node.Path).Set("reason", "box_range"));
                found.Counts.Omitted++;
                return;
            }
            var element = new Obj().Set("id", id).Set("kind", verdict.Kind).Set("interactive", verdict.Interactive)
                .Set("x", (long)box[0]).Set("y", (long)box[1]).Set("w", (long)box[2]).Set("h", (long)box[3]);
            if (node.Z != 0) element.Set("z", (long)node.Z);
            var parent = ParentId(nodes, i, exported);
            if (parent != "") element.Set("parent", parent);
            if (node.Clips) element.Set("clip", new Obj().Set("x", (long)box[0]).Set("y", (long)box[1]).Set("w", (long)box[2]).Set("h", (long)box[3]));
            var scrolls = node.Marks.Has("scrolls") ? (bool)node.Marks["scrolls"] : table.Scroll != "" && node.Classes.Contains(table.Scroll);
            if (scrolls && !node.Clips)
            {
                if (node.Marks.Has("scrolls"))
                {
                    found.Problems.Add(new Obj().Set("code", "exporter.mark_invalid").Set("path", node.Path).Set("key", "scrolls"));
                    return;
                }
                scrolls = false;
            }
            if (scrolls) element.Set("scrolls", true);
            if (verdict.Kind == "text" && node.Overflow != null) element.Set("textOverflow", Overflows(node.Overflow));
            if (verdict.Assumed)
            {
                ledger.Add("exporter.element_assumed", node.Classes[0] + "|" + verdict.Kind, new Obj().Set("class", node.Classes[0]).Set("kind", verdict.Kind));
                found.Counts.Assumed++;
            }
            if (verdict.Interactive) found.Interactive++;
            exported[i] = id;
            found.Elements.Add(element);
        }

        private static bool InRange(int[] box, int z)
        {
            return Math.Abs((long)box[0]) <= Coord && Math.Abs((long)box[1]) <= Coord && box[2] <= Coord && box[3] <= Coord && Math.Abs((long)z) <= Coord;
        }

        /// <summary>The id of the nearest exported ancestor, "" when there is none.</summary>
        private static string ParentId(IList<Node> nodes, int i, Dictionary<int, string> exported)
        {
            var at = nodes[i].Parent;
            while (at >= 0 && !exported.ContainsKey(at)) at = nodes[at].Parent;
            return at >= 0 ? exported[at] : "";
        }
    }
}
