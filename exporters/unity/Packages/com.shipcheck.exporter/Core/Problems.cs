using System.Collections.Generic;

namespace ShipCheck.Exporters.Core
{
    /// <summary>
    /// The problems a validator finds in one model (docs/exporters.md 4.1): each is the stable code
    /// `exporter.model_invalid` with the format's own problem name (`invalid_value`, `too_many_items`, ...) and an
    /// RFC 6901 pointer into the model. Bounded like the backend's reader: at most 20, then one `more_problems`
    /// with pointer "" and nothing more, so a model with a million bad rows costs no memory.
    /// </summary>
    public sealed class Problems
    {
        public const string Code = "exporter.model_invalid";
        public const int Max = 20;
        public const int PointerMax = 128;

        public readonly List<Obj> Items = new List<Obj>();
        public bool Full { get; private set; }

        public void Add(string problem, string pointer)
        {
            if (Full) return;
            if (Items.Count == Max)
            {
                Items.Add(Make("more_problems", ""));
                Full = true;
                return;
            }
            Items.Add(Make(problem, Text.Left(pointer, PointerMax)));
        }

        public bool Ok { get { return Items.Count == 0; } }

        private static Obj Make(string problem, string pointer)
        {
            return new Obj().Set("code", Code).Set("problem", problem).Set("pointer", pointer);
        }

        /// <summary>The pointer of `key` under `basepointer`, escaped as RFC 6901 says (`~` is `~0`, `/` is `~1`).</summary>
        public static string At(string basePointer, object key)
        {
            var text = Text.Str(key);
            return basePointer + "/" + text.Replace("~", "~0").Replace("/", "~1");
        }
    }
}
