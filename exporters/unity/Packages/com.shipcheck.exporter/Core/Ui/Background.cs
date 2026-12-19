using System.Collections.Generic;

namespace ShipCheck.Exporters.Core.Ui
{
    /// <summary>What a node draws behind its content: nothing, one flat colour, or something unknown (image, gradient, script).</summary>
    public sealed class Layer
    {
        public const string None = "none";
        public const string Flat = "flat";
        public const string Unknown = "unknown";

        public string State = None;
        /// <summary>[r, g, b, a], the node's tint already applied where the caller says so.</summary>
        public int[] Rgba = { 0, 0, 0, 0 };
    }

    /// <summary>The outcome of resolving the colour behind an element.</summary>
    public sealed class Behind
    {
        public bool Ok;
        public int[] Rgb;
        public string Reason = "";
    }

    /// <summary>
    /// The colour behind an element (docs/ui-contrast.md 2.7, docs/exporters.md 3.2). The format needs one opaque
    /// colour immediately behind the element, and an engine knows it only when what lies behind is flat. The layers
    /// are the backgrounds of the node and of its ancestors, nearest first. Translucent flat layers are flattened over
    /// the first opaque one (or over the declared backdrop) with the format's own compositing; a layer that is not flat
    /// before an opaque one is reached makes the colour unknown. Never an average, never a guess.
    /// </summary>
    public static class Background
    {
        /// <summary>`backdrop` is [r, g, b] or null/empty when none is declared.</summary>
        public static Behind Resolve(IList<Layer> layers, int[] backdrop)
        {
            var pending = new List<int[]>();
            foreach (var layer in layers)
            {
                if (layer.State == Layer.None) continue;
                if (layer.State == Layer.Unknown) return new Behind { Reason = "unknown_layer" };
                var rgba = layer.Rgba;
                if (rgba[3] == 0) continue;
                if (rgba[3] == 255) return new Behind { Ok = true, Rgb = Flatten(pending, new[] { rgba[0], rgba[1], rgba[2] }) };
                pending.Add(rgba);
            }
            if (backdrop != null && backdrop.Length == 3) return new Behind { Ok = true, Rgb = Flatten(pending, backdrop) };
            return new Behind { Reason = "no_opaque_layer" };
        }

        /// <summary>The translucent layers (nearest first) composited, farthest first, over the opaque `basis`.</summary>
        private static int[] Flatten(List<int[]> pending, int[] basis)
        {
            var colour = basis;
            for (var i = pending.Count - 1; i >= 0; i--) colour = Colour.Over(pending[i], colour);
            return colour;
        }
    }
}
