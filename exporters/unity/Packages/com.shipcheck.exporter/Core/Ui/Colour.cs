using System;
using System.Globalization;

namespace ShipCheck.Exporters.Core.Ui
{
    /// <summary>
    /// Colours of the UI exports as integers (docs/ui-contrast.md 2.7 and 4.2). The engine gives floats from 0 to 1;
    /// the first thing the seam does is `Pack` them into four ints from 0 to 255 (red, green, blue, alpha), and from
    /// then on every step is integer arithmetic, so the same scene gives the same bytes on any machine.
    /// </summary>
    public static class Colour
    {
        public const string Hex = "^#[0-9A-Fa-f]{6}([0-9A-Fa-f]{2})?$";

        /// <summary>One channel of the engine, 0.0 to 1.0, as 0 to 255: the nearest integer, a half rounds up.</summary>
        public static int Channel(double value)
        {
            var scaled = Math.Floor(value * 255.0 + 0.5);
            if (double.IsNaN(scaled) || scaled < 0) return 0;
            return scaled > 255 ? 255 : (int)scaled;
        }

        public static int[] Pack(double red, double green, double blue, double alpha)
        {
            return new[] { Channel(red), Channel(green), Channel(blue), Channel(alpha) };
        }

        /// <summary>floor(n / 255) of a small non-negative int, exact.</summary>
        private static int Div255(int n) { return n / 255; }

        /// <summary>x * y / 255 rounded to the nearest integer: how a tint (the `modulate` of a node) scales a channel.</summary>
        public static int Scale(int x, int y) { return Div255(x * y + 127); }

        /// <summary>A colour times a tint, channel by channel (a tint of 255 everywhere changes nothing).</summary>
        public static int[] Tint(int[] colour, int[] by)
        {
            return new[] { Scale(colour[0], by[0]), Scale(colour[1], by[1]), Scale(colour[2], by[2]), Scale(colour[3], by[3]) };
        }

        /// <summary>
        /// `top` (with its alpha) composited over the opaque `basis` (three channels), in the encoded sRGB values as the
        /// format says (4.2): c = floor((a * f + (255 - a) * b + 127) / 255).
        /// </summary>
        public static int[] Over(int[] top, int[] basis)
        {
            var a = top[3];
            var result = new int[3];
            for (var i = 0; i < 3; i++) result[i] = Div255(a * top[i] + (255 - a) * basis[i] + 127);
            return result;
        }

        /// <summary>`#rrggbb`, or `#rrggbbaa` when the alpha is below 255 (lower case: the writer's one spelling).</summary>
        public static string ToHex(int[] colour)
        {
            var text = string.Format(CultureInfo.InvariantCulture, "#{0:x2}{1:x2}{2:x2}", colour[0], colour[1], colour[2]);
            if (colour[3] < 255) text += colour[3].ToString("x2", CultureInfo.InvariantCulture);
            return text;
        }

        /// <summary>The four channels of a `#rrggbb` or `#rrggbbaa` text; null when it is not one.</summary>
        public static int[] Parse(object text)
        {
            var value = text as string;
            if (value == null || !Check.Matches(Hex, value)) return null;
            var result = new int[4];
            for (var i = 0; i < 3; i++) result[i] = int.Parse(value.Substring(1 + 2 * i, 2), NumberStyles.HexNumber, CultureInfo.InvariantCulture);
            result[3] = value.Length == 9 ? int.Parse(value.Substring(7, 2), NumberStyles.HexNumber, CultureInfo.InvariantCulture) : 255;
            return result;
        }
    }
}
