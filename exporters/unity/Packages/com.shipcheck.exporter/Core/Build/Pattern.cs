using System.Collections.Generic;

namespace ShipCheck.Exporters.Core.Build
{
    /// <summary>
    /// The path patterns of the manifest settings (docs/exporters.md 3.1). The format has no globs (docs/manifest.md
    /// 3.4), so a pattern lives only in the developer's settings and the exporter expands it over the real file
    /// list. A pattern is a relative path of `/` separated segments, each an exact name or a glob (`*` any run of
    /// characters inside one segment, `?` one character); a whole segment `**` stands for any number of segments. A
    /// pattern matches a path when it matches the whole path or any folder above it. A trailing `/` changes
    /// nothing. Case is never folded and nothing is normalised: names are compared code point by code point.
    /// </summary>
    public static class Pattern
    {
        /// <summary>A pattern the settings may hold: a normalised relative path where `*` and `?` are allowed in a segment.</summary>
        public static bool Valid(object pattern)
        {
            var text = pattern as string;
            if (text == null) return false;
            text = Trim(text);
            return Text.Length(text) <= Formats.Manifest.MaxPath && Formats.Manifest.Normalized(text);
        }

        private static string Trim(string text) { return text.EndsWith("/", System.StringComparison.Ordinal) ? text.Substring(0, text.Length - 1) : text; }

        public static bool HasWildcard(string text) { return text.Contains("*") || text.Contains("?"); }

        /// <summary>An exact path of the settings covers `path` when it equals it or is a folder above it (docs/manifest.md 3.6).</summary>
        public static bool Covers(string basePath, string path)
        {
            return path == basePath || path.StartsWith(basePath + "/", System.StringComparison.Ordinal);
        }

        /// <summary>`pattern` matches `path` (the whole path or a folder above it).</summary>
        public static bool Matches(string pattern, string path)
        {
            var text = Trim(pattern);
            if (!HasWildcard(text)) return Covers(text, path);
            var wanted = text.Split('/');
            var parts = path.Split('/');
            var reach = new bool[parts.Length + 1];
            reach[0] = true;
            foreach (var segment in wanted)
            {
                var next = new bool[parts.Length + 1];
                for (var at = 0; at <= parts.Length; at++)
                {
                    if (!reach[at]) continue;
                    if (segment == "**")
                    {
                        for (var to = at; to <= parts.Length; to++) next[to] = true;
                    }
                    else if (at < parts.Length && Glob(segment, parts[at]))
                    {
                        next[at + 1] = true;
                    }
                }
                reach = next;
            }
            for (var at = 1; at <= parts.Length; at++)
            {
                if (reach[at]) return true;
            }
            return false;
        }

        /// <summary>One segment against one name: `*` any run (also empty), `?` one character (one code point).</summary>
        public static bool Glob(string pattern, string name)
        {
            List<int> p = Text.CodePoints(pattern), s = Text.CodePoints(name);
            int pi = 0, n = 0, star = -1, mark = 0;
            while (n < s.Count)
            {
                if (pi < p.Count && p[pi] == '*')
                {
                    star = pi;
                    mark = n;
                    pi++;
                }
                else if (pi < p.Count && (p[pi] == '?' || p[pi] == s[n]))
                {
                    pi++;
                    n++;
                }
                else if (star >= 0)
                {
                    pi = star + 1;
                    mark++;
                    n = mark;
                }
                else
                {
                    return false;
                }
            }
            while (pi < p.Count && p[pi] == '*') pi++;
            return pi == p.Count;
        }
    }
}
