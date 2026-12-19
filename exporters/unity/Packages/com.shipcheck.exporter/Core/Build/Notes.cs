using System.Collections.Generic;

namespace ShipCheck.Exporters.Core.Build
{
    /// <summary>
    /// What a build run says besides its refusals (docs/exporters.md 3, "What the exporter says it did"): one counted
    /// note per code, with the first value of its parameter. A stream of equal notes (a million links) costs one
    /// entry. Each is {code, count, ...its parameter}.
    /// </summary>
    public sealed class Notes
    {
        private readonly Dictionary<string, Obj> _entries = new Dictionary<string, Obj>();
        private readonly List<Obj> _order = new List<Obj>();

        public void Note(string code, string name = "", string value = "")
        {
            Obj entry;
            if (_entries.TryGetValue(code, out entry))
            {
                entry["count"] = (long)entry["count"] + 1;
                return;
            }
            entry = new Obj().Set("code", code).Set("count", 1L);
            if (name != "") entry.Set(name, value);
            _entries[code] = entry;
            _order.Add(entry);
        }

        /// <summary>Every note, in the order each code was first seen.</summary>
        public List<Obj> All() { return new List<Obj>(_order); }
    }
}
