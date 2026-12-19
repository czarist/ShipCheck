using System;
using System.Collections.Generic;
using System.Globalization;
using System.Text;

namespace ShipCheck.Exporters.Core
{
    /// <summary>
    /// The pieces of the canonical writers (docs/exporters.md 4.1). Every number is written from an integer by
    /// text, never through a float or a locale; strings are written as UTF-8 with only `"` and `\` escaped (a
    /// validated model holds no control character). Two object styles exist because the section 8.2 layouts use
    /// both: `Compact` is `{"a": 1, "b": 2}` and `Spaced` is `{ "a": 1, "b": 2 }`.
    /// </summary>
    public static class Text
    {
        /// <summary>A whole number as text, in every culture.</summary>
        public static string Str(long value) { return value.ToString(CultureInfo.InvariantCulture); }

        /// <summary>The text of a model scalar or a problem parameter: a string as is, a bool, an integer.</summary>
        public static string Str(object value)
        {
            if (value == null) return "";
            if (value is string) return (string)value;
            if (value is bool) return (bool)value ? "true" : "false";
            if (value is long) return Str((long)value);
            if (value is int) return Str((long)(int)value);
            return Convert.ToString(value, CultureInfo.InvariantCulture);
        }

        /// <summary>The number of code points of a string (a surrogate pair is one).</summary>
        public static int Length(string text)
        {
            var count = 0;
            for (var i = 0; i < text.Length; i++)
            {
                if (char.IsHighSurrogate(text[i]) && i + 1 < text.Length && char.IsLowSurrogate(text[i + 1])) i++;
                count++;
            }
            return count;
        }

        /// <summary>Code point order (what the Godot sort does), which differs from UTF-16 order above U+FFFF.</summary>
        public static int Compare(string a, string b)
        {
            var x = CodePoints(a);
            var y = CodePoints(b);
            for (var i = 0; i < x.Count && i < y.Count; i++)
            {
                if (x[i] != y[i]) return x[i] < y[i] ? -1 : 1;
            }
            return x.Count == y.Count ? 0 : x.Count < y.Count ? -1 : 1;
        }

        /// <summary>The first `count` code points.</summary>
        public static string Left(string text, int count)
        {
            if (count <= 0) return "";
            var seen = 0;
            for (var i = 0; i < text.Length; i++)
            {
                if (seen == count) return text.Substring(0, i);
                if (char.IsHighSurrogate(text[i]) && i + 1 < text.Length && char.IsLowSurrogate(text[i + 1])) i++;
                seen++;
            }
            return text;
        }

        /// <summary>The code points of a string, each as an int; a lone surrogate is its own code point.</summary>
        public static List<int> CodePoints(string text)
        {
            var points = new List<int>(text.Length);
            for (var i = 0; i < text.Length; i++)
            {
                if (char.IsHighSurrogate(text[i]) && i + 1 < text.Length && char.IsLowSurrogate(text[i + 1]))
                {
                    points.Add(char.ConvertToUtf32(text[i], text[i + 1]));
                    i++;
                }
                else
                {
                    points.Add(text[i]);
                }
            }
            return points;
        }

        /// <summary>A JSON string literal.</summary>
        public static string Quote(string text)
        {
            return "\"" + text.Replace("\\", "\\\\").Replace("\"", "\\\"") + "\"";
        }

        /// <summary>
        /// An integer count of millionths as the shortest decimal: 0, 1, -1, 0.005, -0.123456 (no exponent, no
        /// trailing zero, never -0). The input-sequence `v` (docs/input-sequence.md 3.1).
        /// </summary>
        public static string Millionths(long value)
        {
            var sign = value < 0 ? "-" : "";
            var magnitude = value < 0 ? -value : value;
            var whole = magnitude / 1000000;
            var fraction = magnitude % 1000000;
            if (fraction == 0) return whole != 0 ? sign + Str(whole) : "0";
            var digits = Str(fraction).PadLeft(6, '0').TrimEnd('0');
            return sign + Str(whole) + "." + digits;
        }

        public static string Boolean(bool value) { return value ? "true" : "false"; }

        /// <summary>The JSON text of a scalar of a model: string, bool or integer.</summary>
        public static string Scalar(object value)
        {
            if (value is string) return Quote((string)value);
            if (value is bool) return Boolean((bool)value);
            return Str(value);
        }

        /// <summary>`{"a": 1, "b": 2}` from the members of `source` named in `order`, in that order, skipping absent ones.</summary>
        public static string Compact(Obj source, IEnumerable<string> order, Dictionary<string, string> raw = null)
        {
            return "{" + string.Join(", ", Members(source, order, raw)) + "}";
        }

        /// <summary>`{ "a": 1, "b": 2 }`, the same members as Compact.</summary>
        public static string Spaced(Obj source, IEnumerable<string> order, Dictionary<string, string> raw = null)
        {
            return "{ " + string.Join(", ", Members(source, order, raw)) + " }";
        }

        private static List<string> Members(Obj source, IEnumerable<string> order, Dictionary<string, string> raw)
        {
            var parts = new List<string>();
            foreach (var key in order)
            {
                if (raw != null && raw.ContainsKey(key)) parts.Add(Quote(key) + ": " + raw[key]);
                else if (source.Has(key)) parts.Add(Quote(key) + ": " + Scalar(source[key]));
            }
            return parts;
        }

        /// <summary>`["a", "b"]`: a list of strings with the separator `", "` (`[]` when empty).</summary>
        public static string Strings(IEnumerable<object> values)
        {
            var parts = new List<string>();
            foreach (var value in values) parts.Add(Quote((string)value));
            return "[" + string.Join(", ", parts) + "]";
        }

        /// <summary>`[1,2,3]`: a row of integers with no space.</summary>
        public static string Row(IEnumerable<object> values)
        {
            var parts = new List<string>();
            foreach (var value in values) parts.Add(Str(value));
            return "[" + string.Join(",", parts) + "]";
        }

        /// <summary>`[[1, 2], [3, 4]]`: rows written as one line with the separator `", "` (the markers of a capture).</summary>
        public static string SpacedRows(IEnumerable<object> rows)
        {
            var parts = new List<string>();
            foreach (var row in rows)
            {
                var items = new List<string>();
                foreach (var value in (List<object>)row) items.Add(Str(value));
                parts.Add("[" + string.Join(", ", items) + "]");
            }
            return "[" + string.Join(", ", parts) + "]";
        }

        /// <summary>
        /// Lines joined with `,` after every one but the last, then one LF when there is any: the block between an
        /// opening `[` line and its closing `]` line.
        /// </summary>
        public static string Block(IList<string> lines)
        {
            if (lines.Count == 0) return "";
            return string.Join(",\n", lines) + "\n";
        }

        /// <summary>The document's bytes: UTF-8 without a byte order mark.</summary>
        public static byte[] Bytes(string document)
        {
            return new UTF8Encoding(false).GetBytes(document);
        }
    }
}
