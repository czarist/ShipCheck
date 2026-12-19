using System;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Xml.Linq;

// The class-rule script of docs/exporters.md 6.1 and DECISIONS.md #52. It reads the Cobertura report that coverlet
// writes and applies the coverage rule of AGENTS.md to the engine-free Unity Core:
//
//   Lines    executed lines over all lines (a line of a compiler-generated closure or iterator counts here)
//   Methods  methods with at least one executed line, over the methods that have a line
//   Classes  a class counts when at least one of its methods ran and at least 80% of its methods ran every line
//
// Each measure must be at least 80%. Compiler-generated classes (a name with `<`: closures, iterators, async state
// machines) have no methods of their own in the count: their lines belong to the lines measure only. A method with no
// line (an abstract or empty one) is left out; a class with no method is left out.
//
// Usage: CoverageGate <coverage.cobertura.xml>...   Exit 0 when the gate holds, 3 when a measure is below 80%, 2 when
// the report cannot be read.
public static class Gate
{
    private const double Threshold = 80.0;

    private sealed class Method
    {
        public string Name;
        public int Lines;
        public int Hit;
        public bool Ran { get { return Hit > 0; } }
        public bool Full { get { return Lines > 0 && Hit == Lines; } }
    }

    public static int Run(string[] args, TextWriter output, TextWriter error)
    {
        if (args.Length == 0)
        {
            error.WriteLine("usage: CoverageGate <coverage.cobertura.xml>...");
            return 2;
        }
        var lines = new Dictionary<string, int>();               // "file:line" -> hits
        var classes = new SortedDictionary<string, List<Method>>(StringComparer.Ordinal);
        foreach (var path in args)
        {
            XDocument report;
            try { report = XDocument.Load(path); }
            catch (Exception e) when (e is IOException || e is System.Xml.XmlException || e is UnauthorizedAccessException)
            {
                error.WriteLine("cannot read " + path + ": " + e.Message);
                return 2;
            }
            try
            {
            foreach (var cls in report.Descendants("class"))
            {
                var name = (string)cls.Attribute("name") ?? "";
                var file = (string)cls.Attribute("filename") ?? "";
                var generated = name.Contains('<');
                foreach (var line in cls.Elements("lines").Elements("line"))
                {
                    var key = file + ":" + (string)line.Attribute("number");
                    var hits = int.Parse((string)line.Attribute("hits"), CultureInfo.InvariantCulture);
                    int seen;
                    lines[key] = lines.TryGetValue(key, out seen) ? Math.Max(seen, hits) : hits;
                }
                if (generated) continue;
                if (!classes.ContainsKey(name)) classes[name] = new List<Method>();
                foreach (var method in cls.Elements("methods").Elements("method"))
                {
                    var own = method.Elements("lines").Elements("line").ToList();
                    if (own.Count == 0) continue;
                    classes[name].Add(new Method
                    {
                        Name = (string)method.Attribute("name") + (string)method.Attribute("signature"),
                        Lines = own.Count,
                        Hit = own.Count(l => int.Parse((string)l.Attribute("hits"), CultureInfo.InvariantCulture) > 0),
                    });
                }
            }
            }
            catch (Exception e) when (e is FormatException || e is OverflowException || e is ArgumentNullException)
            {
                error.WriteLine("cannot read " + path + ": a line count is not a number (" + e.Message + ")");
                return 2;
            }
        }

        var lineTotal = lines.Count;
        var lineHit = lines.Values.Count(h => h > 0);
        var methods = classes.Values.SelectMany(m => m).ToList();
        var methodHit = methods.Count(m => m.Ran);
        var counted = classes.Where(c => c.Value.Count > 0).ToList();
        var classHit = counted.Count(c => c.Value.Any(m => m.Ran) && c.Value.Count(m => m.Full) * 100.0 >= Threshold * c.Value.Count);

        var ok = true;
        ok &= Report(output, "Lines", lineHit, lineTotal);
        ok &= Report(output, "Methods", methodHit, methods.Count);
        ok &= Report(output, "Classes", classHit, counted.Count);

        foreach (var c in counted)
        {
            var full = c.Value.Count(m => m.Full);
            if (c.Value.Any(m => m.Ran) && full * 100.0 >= Threshold * c.Value.Count) continue;
            output.WriteLine("  not counted: " + c.Key + " (" + full + " of " + c.Value.Count + " methods ran every line)");
        }
        foreach (var c in counted)
        {
            foreach (var m in c.Value.Where(m => !m.Full))
            {
                output.WriteLine("  partial: " + c.Key + "." + m.Name + " (" + m.Hit + " of " + m.Lines + " lines)");
            }
        }
        return ok ? 0 : 3;
    }

    private static bool Report(TextWriter output, string name, int hit, int total)
    {
        var percent = total == 0 ? 0.0 : hit * 100.0 / total;
        var pass = total > 0 && percent >= Threshold;
        output.WriteLine(name.PadRight(8) + percent.ToString("0.00", CultureInfo.InvariantCulture) + "% (" + hit + " of " + total + ")" + (pass ? "" : "  BELOW 80%"));
        return pass;
    }
}
