using System.Collections.Generic;

namespace ShipCheck.Exporters.Core.Ui
{
    /// <summary>The text a node shows: the colour of its current state, the size as the player sees it, the weight.</summary>
    public sealed class TextInfo
    {
        public int[] Fg = { 0, 0, 0, 255 };
        public int Size;
        public int Weight = 400;
    }

    /// <summary>The engine's own report on a label whose text may not fit (layout stress).</summary>
    public sealed class Overflow
    {
        public int Lines, Visible;
        public bool Trims, Wraps;
        public long TextW, BoxW;
    }

    /// <summary>
    /// A node record: the plain data a seam takes from a laid-out node, in tree order (a parent always comes before
    /// its children). Nothing in it is an engine type, so the exporters and their tests run without an engine.
    /// </summary>
    public sealed class Node
    {
        public string Path = "";
        /// <summary>The native class first, then its ancestors.</summary>
        public List<string> Classes = new List<string>();
        /// <summary>Index of the nearest Control ancestor, -1 for none.</summary>
        public int Parent = -1;
        public bool Visible = true;
        /// <summary>[x, y, w, h] in viewport pixels, rounded outward by the seam.</summary>
        public int[] Box = { 0, 0, 0, 0 };
        public bool Clips;
        /// <summary>The product of the `modulate` of the node and its ancestors, and the node's own `self_modulate`, [r, g, b, a].</summary>
        public int[] Tint = { 255, 255, 255, 255 };
        public int[] SelfTint = { 255, 255, 255, 255 };
        /// <summary>The raw values of the node's marks (the developer's own metadata and groups).</summary>
        public Obj Marks = new Obj();
        public bool Disabled;
        public Layer Layer = new Layer();
        public TextInfo Text;
        /// <summary>The draw order the engine gives (layout stress).</summary>
        public int Z;
        public Overflow Overflow;
    }
}
