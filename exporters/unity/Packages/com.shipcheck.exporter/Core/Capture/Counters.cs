using System;
using System.Collections.Generic;

namespace ShipCheck.Exporters.Core.Capture
{
    /// <summary>The kind and unit a built-in counter source stands for.</summary>
    public sealed class SourceInfo
    {
        public string Kind, Unit;
        public SourceInfo(string kind, string unit) { Kind = kind; Unit = unit; }
    }

    /// <summary>One declaration read: the format's resources, and where each value comes from.</summary>
    public sealed class CounterSet
    {
        public bool Ok;
        public List<Obj> Problems = new List<Obj>();
        /// <summary>id, kind, unit and, when declared, maxGrowthPerMinute.</summary>
        public List<Obj> Resources = new List<Obj>();
        /// <summary>The built-in source of each resource, "" for a counter of the developer's own.</summary>
        public List<string> Sources = new List<string>();
        /// <summary>The developer's own function for each resource, null when it is fed by a call.</summary>
        public List<Func<long>> Callables = new List<Func<long>>();
    }

    /// <summary>
    /// The counters of a session stability series, built-in and the developer's own (docs/exporters.md 3.7). The
    /// built-in sources of an engine (the table `sources`: the id the developer names with the kind and unit it
    /// stands for) are the seam's; nothing is faked: a game that can count a handle or a thread itself declares a
    /// counter of its own and feeds it.
    /// </summary>
    public static class Counters
    {
        public static readonly string[] Keys = { "id", "source", "kind", "unit", "maxGrowthPerMinute", "callable" };

        /// <summary>
        /// One declaration (a list of Obj of the developer) into the format's resources and their sources. A built-in
        /// source fixes kind and unit; a counter of the developer's own names both (and optionally a `callable`, a
        /// `Func&lt;long&gt;`; without one it is fed by a call). A problem names the position and the reason, never
        /// rewrites an id.
        /// </summary>
        public static CounterSet Parse(object declared, IDictionary<string, SourceInfo> sources)
        {
            var found = new CounterSet();
            var list = declared as List<object>;
            if (list == null || list.Count == 0)
            {
                found.Problems.Add(Problem(0, "", "none_declared"));
                return found;
            }
            for (var position = 0; position < list.Count; position++)
            {
                var entry = list[position] as Obj;
                var id = entry != null && entry.Has("id") ? Text.Str(entry["id"]) : "";
                if (entry == null)
                {
                    found.Problems.Add(Problem(position, id, "not_an_object"));
                    continue;
                }
                var reason = Reason(entry, sources);
                if (reason != "")
                {
                    found.Problems.Add(Problem(position, id, reason));
                    continue;
                }
                var resource = new Obj().Set("id", entry["id"]);
                var source = entry.Has("source") ? (string)entry["source"] : "";
                resource.Set("kind", source != "" ? sources[source].Kind : entry["kind"]);
                resource.Set("unit", source != "" ? sources[source].Unit : entry["unit"]);
                if (entry.Has("maxGrowthPerMinute")) resource.Set("maxGrowthPerMinute", entry["maxGrowthPerMinute"]);
                found.Resources.Add(resource);
                found.Sources.Add(source);
                found.Callables.Add(entry.Has("callable") ? (Func<long>)entry["callable"] : null);
            }
            found.Ok = found.Problems.Count == 0;
            return found;
        }

        /// <summary>Why a declaration is refused, "" when it is fine. The id grammar and the kind and unit pairs are checked later by the format's own validator, so there is one rule for them.</summary>
        private static string Reason(Obj entry, IDictionary<string, SourceInfo> sources)
        {
            foreach (var key in entry.Keys)
            {
                if (Array.IndexOf(Keys, key) < 0) return "unknown_key";
            }
            if (!(entry.Get("id") is string)) return "id_missing";
            if (entry.Has("source"))
            {
                var source = entry["source"] as string;
                if (source == null || !sources.ContainsKey(source)) return "source_unknown";
                if (entry.Has("kind") || entry.Has("unit") || entry.Has("callable")) return "source_with_kind";
                return "";
            }
            if (!(entry.Get("kind") is string) || !(entry.Get("unit") is string)) return "kind_missing";
            if (entry.Has("callable") && !(entry["callable"] is Func<long>)) return "callable_invalid";
            return "";
        }

        private static Obj Problem(int position, string id, string reason)
        {
            return new Obj().Set("code", "exporter.counter_invalid").Set("position", (long)position).Set("id", Text.Left(id, 64)).Set("reason", reason);
        }

        /// <summary>The interval of the timer in milliseconds, an int from 100 ms to a minute.</summary>
        public static bool IntervalOk(object value)
        {
            long number;
            return Check.TryInt(value, out number) && number >= 100 && number <= 60000;
        }
    }
}
