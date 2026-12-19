using System.Collections.Generic;
using System.Text.RegularExpressions;

namespace ShipCheck.Exporters.Core
{
    /// <summary>
    /// Checks shared by the seven validators: types, ranges, member lists, ids, labels and rows. Every check
    /// reports into a Problems and returns whether the value passed, so a caller can skip the checks that depend
    /// on it. The model is plain data (docs/exporters.md 4.1): Obj, List&lt;object&gt;, string, bool and long.
    /// </summary>
    public static class Check
    {
        public const long MaxSafe = 9007199254740991L;  // 2^53 - 1, the largest integer of every format
        public const int LabelMax = 120;
        public const string ExporterMember = "x-exporter";

        private static readonly Dictionary<string, Regex> Cache = new Dictionary<string, Regex>();

        /// <summary>
        /// A compiled expression, built once per pattern. A pattern is written `^...$` and matches the whole text:
        /// `$` here never allows a trailing line feed (the backend's own match does not either).
        /// </summary>
        public static Regex Rx(string pattern)
        {
            lock (Cache)
            {
                Regex found;
                if (!Cache.TryGetValue(pattern, out found))
                {
                    var inner = pattern;
                    if (inner.StartsWith("^", System.StringComparison.Ordinal)) inner = inner.Substring(1);
                    if (inner.EndsWith("$", System.StringComparison.Ordinal)) inner = inner.Substring(0, inner.Length - 1);
                    found = new Regex("\\A(?:" + inner + ")\\z", RegexOptions.CultureInvariant);
                    Cache[pattern] = found;
                }
                return found;
            }
        }

        public static bool Matches(string pattern, string text) { return Rx(pattern).IsMatch(text); }

        /// <summary>The integer inside a model value, false when it is not one (a double, a string).</summary>
        public static bool TryInt(object value, out long number)
        {
            if (value is long) { number = (long)value; return true; }
            if (value is int) { number = (int)value; return true; }
            number = 0;
            return false;
        }

        /// <summary>The integer of a value already checked by Integer or Row.</summary>
        public static long N(object value)
        {
            long number;
            TryInt(value, out number);
            return number;
        }

        /// <summary>`value` is an object whose members are all in `allowed` and include every one of `required`.</summary>
        public static bool Object(Problems report, object value, string pointer, string[] allowed, string[] required)
        {
            var obj = value as Obj;
            if (obj == null)
            {
                report.Add("wrong_type", pointer);
                return false;
            }
            var passed = true;
            foreach (var key in obj.Keys)
            {
                if (System.Array.IndexOf(allowed, key) < 0)
                {
                    report.Add("unknown_member", Problems.At(pointer, key));
                    passed = false;
                }
            }
            foreach (var key in required)
            {
                if (!obj.Has(key))
                {
                    report.Add("missing_member", Problems.At(pointer, key));
                    passed = false;
                }
            }
            return passed;
        }

        /// <summary>
        /// Every one of `keys` is a member of `value` (a missing one was already reported by Object, so the checks
        /// that need it are skipped instead of reporting it twice).
        /// </summary>
        public static bool Present(Obj value, params string[] keys)
        {
            foreach (var key in keys) if (!value.Has(key)) return false;
            return true;
        }

        /// <summary>`value` is an array of `low` to `high` items: an empty one under a low of 1 is `invalid_value`.</summary>
        public static bool Array(Problems report, object value, string pointer, int low, int high)
        {
            var list = value as List<object>;
            if (list == null)
            {
                report.Add("wrong_type", pointer);
                return false;
            }
            if (list.Count < low)
            {
                report.Add("invalid_value", pointer);
                return false;
            }
            if (list.Count > high)
            {
                report.Add("too_many_items", pointer);
                return false;
            }
            return true;
        }

        /// <summary>An integer from `low` to `high`; anything that is not an integer (a double, a string) is `wrong_type`.</summary>
        public static bool Integer(Problems report, object value, string pointer, long low, long high)
        {
            long number;
            if (!TryInt(value, out number))
            {
                report.Add("wrong_type", pointer);
                return false;
            }
            if (number < low || number > high)
            {
                report.Add("invalid_value", pointer);
                return false;
            }
            return true;
        }

        public static bool Boolean(Problems report, object value, string pointer)
        {
            if (!(value is bool))
            {
                report.Add("wrong_type", pointer);
                return false;
            }
            return true;
        }

        /// <summary>A string that matches `pattern` (an id grammar, a colour, a platform).</summary>
        public static bool Token(Problems report, object value, string pointer, string pattern)
        {
            var text = value as string;
            if (text == null)
            {
                report.Add("wrong_type", pointer);
                return false;
            }
            if (!Matches(pattern, text))
            {
                report.Add("invalid_value", pointer);
                return false;
            }
            return true;
        }

        /// <summary>One of a fixed set of strings (`kind`, `role`, `unit`).</summary>
        public static bool Choice(Problems report, object value, string pointer, IEnumerable<string> allowed)
        {
            var text = value as string;
            if (text == null)
            {
                report.Add("wrong_type", pointer);
                return false;
            }
            foreach (var option in allowed) if (option == text) return true;
            report.Add("invalid_value", pointer);
            return false;
        }

        /// <summary>
        /// A free-text label: 1 to `most` code points, no control character and no lone surrogate. An empty label is
        /// never written (docs/exporters.md 3), so the model leaves the member out instead.
        /// </summary>
        public static bool Label(Problems report, object value, string pointer, int most)
        {
            var text = value as string;
            if (text == null)
            {
                report.Add("wrong_type", pointer);
                return false;
            }
            var length = Text.Length(text);
            if (length < 1 || length > most || !Printable(text))
            {
                report.Add("invalid_value", pointer);
                return false;
            }
            return true;
        }

        /// <summary>No control character (category Cc: U+0000 to U+001F, U+007F to U+009F) and no surrogate code point.</summary>
        public static bool Printable(string text)
        {
            foreach (var code in Text.CodePoints(text)) if (!PrintableCode(code)) return false;
            return true;
        }

        public static bool PrintableCode(int code)
        {
            if (code < 0x20 || (code >= 0x7f && code <= 0x9f)) return false;
            return code < 0xd800 || code > 0xdfff;
        }

        /// <summary>
        /// The label rule a seam applies to engine text before it goes into a model (docs/exporters.md 3): the control
        /// characters and surrogates removed, then cut to `most` code points. A label may be altered where an id may
        /// not. The result may be "", which means "leave the member out".
        /// </summary>
        public static string CleanLabel(string text, int most = LabelMax)
        {
            var kept = new System.Text.StringBuilder();
            foreach (var code in Text.CodePoints(text)) if (PrintableCode(code)) kept.Append(char.ConvertFromUtf32(code));
            return Text.Left(kept.ToString(), most);
        }

        /// <summary>A row: an array of exactly `count` integers. Returns false (and reports) when it is not one.</summary>
        public static bool Row(Problems report, object value, string pointer, int count)
        {
            var list = value as List<object>;
            if (list == null)
            {
                report.Add("wrong_type", pointer);
                return false;
            }
            if (list.Count != count)
            {
                report.Add("invalid_value", pointer);
                return false;
            }
            var passed = true;
            for (var i = 0; i < count; i++)
            {
                long ignored;
                if (!TryInt(list[i], out ignored))
                {
                    report.Add("wrong_type", Problems.At(pointer, i));
                    passed = false;
                }
            }
            return passed;
        }

        /// <summary>
        /// The members every format shares at the top level: `format` and `formatVersion` (optional in the model, the
        /// writer always writes them, but exact when given) and the one optional `x-exporter` label.
        /// </summary>
        public static void Header(Problems report, Obj model, string format)
        {
            if (model.Has("format"))
            {
                var name = model["format"] as string;
                if (name == null) report.Add("wrong_type", "/format");
                else if (name != format) report.Add("invalid_value", "/format");
            }
            if (model.Has("formatVersion"))
            {
                long version;
                if (!TryInt(model["formatVersion"], out version)) report.Add("wrong_type", "/formatVersion");
                else if (version != 1) report.Add("unsupported_version", "/formatVersion");
            }
            if (model.Has(ExporterMember)) Label(report, model[ExporterMember], Problems.At("", ExporterMember), LabelMax);
        }

        /// <summary>The members of a labels object (`recording`, `capture`, `log`, `export`, `session`): each a label.</summary>
        public static void Labels(Problems report, object value, string pointer, string[] names, int most = LabelMax)
        {
            if (!Object(report, value, pointer, names, new string[0])) return;
            var obj = (Obj)value;
            foreach (var key in names) if (obj.Has(key)) Label(report, obj[key], Problems.At(pointer, key), most);
        }

        /// <summary>Ids of a list are unique: the second of a pair is `duplicate_name` (the caller checked the grammar).</summary>
        public static void Unique(Problems report, HashSet<string> seen, string value, string pointer, string problem = "duplicate_name")
        {
            if (!seen.Add(value)) report.Add(problem, pointer);
        }
    }
}
