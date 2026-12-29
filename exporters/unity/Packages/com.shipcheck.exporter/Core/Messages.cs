using System.Collections.Generic;
using System.Text;

namespace ShipCheck.Exporters.Core
{
    /// <summary>
    /// The English text of every problem code of the core (DECISIONS.md #53: plugin texts stay English, and every
    /// message carries a stable `exporter.*` code with its parameters, so a later task can translate it).
    /// </summary>
    public static class Messages
    {
        public static IEnumerable<string> Codes() { return MessageTable.Texts.Keys; }

        /// <summary>The English sentence of one problem, its code in front: `exporter.file_exists: "a.json" already exists...`.</summary>
        public static string Text(Obj problem)
        {
            var code = Core.Text.Str(problem.Get("code"));
            string template;
            if (!MessageTable.Texts.TryGetValue(code, out template)) template = "Unknown problem.";
            return code + ": " + Fill(template, problem);
        }

        /// <summary>Replaces each `{name}` with the problem's member of that name; an unknown name is left as written.</summary>
        internal static string Fill(string template, Obj problem)
        {
            var sb = new StringBuilder();
            var i = 0;
            while (i < template.Length)
            {
                var open = template.IndexOf('{', i);
                var close = open < 0 ? -1 : template.IndexOf('}', open);
                if (open < 0 || close < 0)
                {
                    sb.Append(template, i, template.Length - i);
                    break;
                }
                sb.Append(template, i, open - i);
                var name = template.Substring(open + 1, close - open - 1);
                if (problem.Has(name)) sb.Append(Core.Text.Str(problem[name]));
                else sb.Append(template, open, close - open + 1);
                i = close + 1;
            }
            return sb.ToString();
        }
    }
}
