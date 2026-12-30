using Microsoft.Xna.Framework;
using Microsoft.Xna.Framework.Graphics;

namespace ShipCheck.Exporters.Xna
{
    /// <summary>What differs between MonoGame and FNA (docs/exporters.md 15.4): nothing else may.</summary>
    internal static class Framework
    {
#if SHIPCHECK_FNA
        public static string Engine() { return "fna " + typeof(Game).Assembly.GetName().Version.ToString(2); }

        /// <summary>FNA 26.12 has no draw counter: the metric is left out of a capture, never written as zero.</summary>
        public const bool HasDrawCalls = false;

        public static long DrawCalls(GraphicsDevice device) { return 0; }
#else
        public static string Engine() { return "monogame " + typeof(Game).Assembly.GetName().Version; }

        public const bool HasDrawCalls = true;

        public static long DrawCalls(GraphicsDevice device) { return device.Metrics.DrawCount; }
#endif

        public static System.Numerics.Vector3 Plain(Vector3 from) { return new System.Numerics.Vector3(from.X, from.Y, from.Z); }
    }
}
