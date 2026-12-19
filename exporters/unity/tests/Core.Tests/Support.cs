using System;
using System.Collections.Generic;
using System.IO;
using System.Text;
using System.Text.RegularExpressions;
using ShipCheck.Exporters.Core;

namespace ShipCheck.Exporters.Tests
{
    /// <summary>Where the repository parts the tests read are (mounted read-only under /repo in the container).</summary>
    internal static class Env
    {
        public static readonly string Repo = Environment.GetEnvironmentVariable("SHIPCHECK_REPO") ?? "/repo";
        public static readonly string Conformance = Repo + "/exporters/conformance";

        public static string Read(string path) { return File.ReadAllText(path, new UTF8Encoding(false)); }

        public static byte[] ReadBytes(string path) { return File.ReadAllBytes(path); }

        /// <summary>A new empty folder under the temp folder, unique to the caller.</summary>
        public static string Scratch(string name)
        {
            var folder = Path.Combine(Path.GetTempPath(), "shipcheck-" + name + "-" + Guid.NewGuid().ToString("N"));
            Directory.CreateDirectory(folder);
            return folder.Replace('\\', '/');
        }
    }

    /// <summary>Deep comparison of two models, object members in any order.</summary>
    internal static class Deep
    {
        public static bool Equal(object a, object b)
        {
            if (a == null || b == null) return a == null && b == null;
            long x, y;
            if (Check.TryInt(a, out x) && Check.TryInt(b, out y)) return x == y;
            var objA = a as Obj;
            var objB = b as Obj;
            if (objA != null || objB != null)
            {
                if (objA == null || objB == null || objA.Count != objB.Count) return false;
                foreach (var key in objA.Keys) if (!objB.Has(key) || !Equal(objA[key], objB[key])) return false;
                return true;
            }
            var listA = a as List<object>;
            var listB = b as List<object>;
            if (listA != null || listB != null)
            {
                if (listA == null || listB == null || listA.Count != listB.Count) return false;
                for (var i = 0; i < listA.Count; i++) if (!Equal(listA[i], listB[i])) return false;
                return true;
            }
            return a.Equals(b);
        }

        /// <summary>The problems of a validator as the [problem, pointer] pairs of the invalid vectors.</summary>
        public static List<object> Pairs(List<Obj> problems)
        {
            var pairs = new List<object>();
            foreach (var problem in problems) pairs.Add(new List<object> { problem["problem"], problem["pointer"] });
            return pairs;
        }
    }

    /// <summary>
    /// Reading the conformance vectors of exporters/conformance (docs/exporters.md 4.4), engine-free JSON that a second
    /// engine reads the same way: the index, the pins printed in the format documents, the document to model
    /// conversion, and the patch operations of the invalid cases.
    /// </summary>
    internal static class Vectors
    {
        public static Obj Index() { return (Obj)LoadJson(Env.Conformance + "/vectors.json"); }

        public static object LoadJson(string path)
        {
            var parsed = Model.FromJson(Env.Read(path));
            if (!parsed.Ok) throw new InvalidOperationException(path + " is not JSON (line " + parsed.Line + ")");
            return parsed.Value;
        }

        /// <summary>
        /// The size and SHA-256 that the format document prints for a vector, or null. `pin` is {"table": "file name"} (a row
        /// `| `file` ... | size | `sha` |`, docs/input-sequence.md 8.2) or {"profile": "name"} (the sentence
        /// "`name` **size bytes**, `sha`" of the other four). `matches` is how many places printed it.
        /// </summary>
        public static Tuple<long, string, int> Printed(string document, Obj pin)
        {
            var text = Env.Read(Env.Repo + "/" + document);
            string pattern;
            if (pin.Has("table")) pattern = "\\| `" + Regex.Escape((string)pin["table"]) + "`[^|]*\\| (\\d+) \\| `([0-9a-f]{64})` \\|";
            else pattern = "`" + Regex.Escape((string)pin["profile"]) + "` \\*\\*(\\d+) bytes\\*\\*, `([0-9a-f]{64})`";
            var found = Regex.Matches(text, pattern);
            if (found.Count != 1) return Tuple.Create(0L, "", found.Count);
            return Tuple.Create(long.Parse(found[0].Groups[1].Value), found[0].Groups[2].Value, 1);
        }

        /// <summary>The JSON block that follows `heading` in a document (the manifest of docs/manifest.md 8.2).</summary>
        public static string JsonBlock(string document, string heading)
        {
            var text = Env.Read(Env.Repo + "/" + document);
            var start = text.IndexOf(heading, StringComparison.Ordinal);
            var open = text.IndexOf("```json\n", start, StringComparison.Ordinal);
            var close = text.IndexOf("\n```", open + 8, StringComparison.Ordinal);
            if (start < 0 || open < 0 || close < 0) return "";
            return text.Substring(open + 8, close - open - 8);
        }

        /// <summary>
        /// A parsed document as a model: `format` and `formatVersion` dropped (the writer adds them), and for the input
        /// sequence each decimal `v` turned into its count of millionths, by text (docs/input-sequence.md 3.1).
        /// </summary>
        public static Obj DocumentToModel(string format, string text)
        {
            if (format == "input_sequence") text = MillionthsText(text);
            var model = (Obj)Model.FromJson(text).Value;
            model.Remove("format");
            model.Remove("formatVersion");
            return model;
        }

        /// <summary>Rewrites each row `[t,d,c,v]` of a recording so that `v` is an integer count of millionths.</summary>
        public static string MillionthsText(string text)
        {
            return Regex.Replace(text, "\\[(\\d+),(\\d+),(\\d+),(-?)(\\d+)(?:\\.(\\d+))?\\]", match =>
            {
                var micro = long.Parse(match.Groups[5].Value) * 1000000 + (match.Groups[6].Success ? long.Parse(match.Groups[6].Value.PadRight(6, '0')) : 0);
                var sign = match.Groups[4].Value == "-" && micro != 0 ? "-" : "";
                return "[" + match.Groups[1].Value + "," + match.Groups[2].Value + "," + match.Groups[3].Value + "," + sign + micro + "]";
            });
        }

        /// <summary>
        /// Applies the operations of an invalid case, in order, to a deep copy of `basis`. `ops` is a list of:
        ///   ["set", pointer, value]               sets a member or an item (an index equal to the size appends)
        ///   ["remove", pointer]                   removes a member or an item
        ///   ["fill", pointer, count, item, vary]  the array at pointer becomes `count` copies of `item`; `vary` is an
        ///                                         optional list of [key, step]: an integer step adds `step * i` to
        ///                                         item[key]; "suffix" appends the copy's number i; "previous" appends
        ///                                         i - 1 and removes the key from copy 0. The key "" is the item itself.
        /// </summary>
        public static object Patched(object basis, Obj testCase)
        {
            var model = Model.Copy(basis);
            var ops = testCase.Get("ops") as List<object>;
            if (ops == null) return model;
            foreach (List<object> op in ops)
            {
                var kind = (string)op[0];
                if (kind == "set")
                {
                    model = SetAt(model, Tokens((string)op[1]), op[2]);
                }
                else if (kind == "remove")
                {
                    var tokens = Tokens((string)op[1]);
                    var parent = NodeAt(model, tokens.GetRange(0, tokens.Count - 1));
                    var obj = parent as Obj;
                    if (obj != null) obj.Remove(tokens[tokens.Count - 1]);
                    else ((List<object>)parent).RemoveAt(int.Parse(tokens[tokens.Count - 1]));
                }
                else
                {
                    var vary = op.Count > 4 ? (List<object>)op[4] : new List<object>();
                    model = SetAt(model, Tokens((string)op[1]), Copies((int)Check.N(op[2]), op[3], vary));
                }
            }
            return model;
        }

        private static List<object> Copies(int count, object template, List<object> vary)
        {
            var items = new List<object>(count);
            for (var i = 0; i < count; i++)
            {
                var item = Model.Copy(template);
                foreach (List<object> rule in vary) item = Varied(item, rule[0], rule[1], i);
                items.Add(item);
            }
            return items;
        }

        private static object Varied(object item, object key, object step, int i)
        {
            var self = key is string && (string)key == "";
            var list = item as List<object>;
            var index = list != null && !self ? (int)Check.N(key) : 0;
            var name = key as string;
            object value = self ? item : list != null ? list[index] : ((Obj)item)[name];
            var text = step as string;
            if (text == "previous" && i == 0)
            {
                ((Obj)item).Remove(name);
                return item;
            }
            if (text != null) value = (string)value + (text == "suffix" ? i : i - 1).ToString();
            else value = Check.N(value) + i * Check.N(step);
            if (self) return value;
            if (list != null) list[index] = value;
            else ((Obj)item)[name] = value;
            return item;
        }

        private static List<string> Tokens(string pointer)
        {
            var tokens = new List<string>();
            foreach (var token in pointer.Substring(1).Split('/')) tokens.Add(token.Replace("~1", "/").Replace("~0", "~"));
            return tokens;
        }

        private static object NodeAt(object model, List<string> tokens)
        {
            var node = model;
            foreach (var token in tokens) node = node is Obj ? ((Obj)node)[token] : ((List<object>)node)[int.Parse(token)];
            return node;
        }

        private static object SetAt(object model, List<string> tokens, object value)
        {
            if (tokens.Count == 0 || (tokens.Count == 1 && tokens[0] == "")) return value;
            var parent = NodeAt(model, tokens.GetRange(0, tokens.Count - 1));
            var last = tokens[tokens.Count - 1];
            var obj = parent as Obj;
            if (obj != null)
            {
                obj[last] = value;
                return model;
            }
            var list = (List<object>)parent;
            var index = int.Parse(last);
            if (index == list.Count) list.Add(value);
            else list[index] = value;
            return model;
        }
    }
}
