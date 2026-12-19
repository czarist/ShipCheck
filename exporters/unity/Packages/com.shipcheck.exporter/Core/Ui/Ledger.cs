using System.Collections.Generic;

namespace ShipCheck.Exporters.Core.Ui
{
    /// <summary>
    /// What a UI run says besides its refusals (docs/exporters.md 3, "What the exporter says it did"): one counted
    /// entry per code and key, with the parameters of the first occurrence. A scene of ten thousand unmarked nodes
    /// costs one entry per class. Each entry is {code, count, ...the parameters of its first occurrence}.
    /// </summary>
    public sealed class Ledger
    {
        private readonly Dictionary<string, Obj> _entries = new Dictionary<string, Obj>();
        private readonly List<Obj> _order = new List<Obj>();

        public void Add(string code, string key, Obj parameters)
        {
            var at = code + "|" + key;
            Obj entry;
            if (_entries.TryGetValue(at, out entry))
            {
                entry["count"] = (long)entry["count"] + 1;
                return;
            }
            entry = new Obj().Set("code", code).Set("count", 1L);
            foreach (var pair in parameters) entry[pair.Key] = pair.Value;
            _entries[at] = entry;
            _order.Add(entry);
        }

        /// <summary>Every entry, in the order each was first seen.</summary>
        public List<Obj> All() { return new List<Obj>(_order); }
    }
}
