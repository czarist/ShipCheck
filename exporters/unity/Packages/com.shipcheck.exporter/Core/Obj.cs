using System.Collections;
using System.Collections.Generic;

namespace ShipCheck.Exporters.Core
{
    /// <summary>
    /// A JSON object of a model: members by name, in the order they were added (the order the conformance
    /// vectors and the problem lists rely on, which a plain Dictionary does not keep after a removal). The
    /// model is plain data (docs/exporters.md 4.1): Obj, List&lt;object&gt;, string, bool and long.
    /// </summary>
    public sealed class Obj : IEnumerable<KeyValuePair<string, object>>
    {
        private readonly List<string> _keys = new List<string>();
        private readonly Dictionary<string, object> _values = new Dictionary<string, object>();

        public int Count { get { return _keys.Count; } }

        public IReadOnlyList<string> Keys { get { return _keys; } }

        public bool Has(string key) { return _values.ContainsKey(key); }

        /// <summary>The member, or null when it is absent.</summary>
        public object Get(string key)
        {
            object value;
            return _values.TryGetValue(key, out value) ? value : null;
        }

        public object this[string key]
        {
            get { return _values[key]; }
            set
            {
                if (!_values.ContainsKey(key)) _keys.Add(key);
                _values[key] = value;
            }
        }

        public Obj Set(string key, object value)
        {
            this[key] = value;
            return this;
        }

        public bool Remove(string key)
        {
            if (!_values.Remove(key)) return false;
            _keys.Remove(key);
            return true;
        }

        public Obj Copy()
        {
            var copy = new Obj();
            foreach (var key in _keys) copy[key] = _values[key];
            return copy;
        }

        public IEnumerator<KeyValuePair<string, object>> GetEnumerator()
        {
            foreach (var key in _keys) yield return new KeyValuePair<string, object>(key, _values[key]);
        }

        IEnumerator IEnumerable.GetEnumerator() { return GetEnumerator(); }
    }
}
