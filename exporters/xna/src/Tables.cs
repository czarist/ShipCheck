using System.Collections.Generic;
using ShipCheck.Exporters.Core.Capture;

namespace ShipCheck.Exporters.Xna
{
    /// <summary>The names a game uses in its settings, as the data the Core takes (docs/exporters.md 15.4).</summary>
    public static class Tables
    {
        public const string ManagedMemory = "memory_managed";
        public const string WorkingSet = "memory_working_set";
        public const string Threads = "threads";
        public const string Handles = "handles";

        /// <summary>The built-in counter sources of a session stability series.</summary>
        public static Dictionary<string, SourceInfo> Counters()
        {
            return new Dictionary<string, SourceInfo>
            {
                { ManagedMemory, new SourceInfo("memory", "bytes") },
                { WorkingSet, new SourceInfo("memory", "bytes") },
                { Threads, new SourceInfo("threads", "count") },
                { Handles, new SourceInfo("handles", "count") },
            };
        }

        /// <summary>
        /// The raw sources polled once per update. The code is a `PadAxis` stick (`pad_axis`), 0 left or 1 right
        /// (`pad_trigger`), the number of a `Buttons` or `Keys` value, or 0 left, 1 right, 2 middle, 3 and 4 the side
        /// buttons (`mouse_button`). `joy_device` is the player index, 0 to 3 (0 when not given).
        /// </summary>
        public static Dictionary<string, SourceSpec> Inputs()
        {
            return new Dictionary<string, SourceSpec>
            {
                { "pad_axis", new SourceSpec("gamepad", true, "axis") },
                { "pad_trigger", new SourceSpec("gamepad", true, "trigger") },
                { "pad_button", new SourceSpec("gamepad", true, "button") },
                { "key", new SourceSpec("keyboard", false, "button") },
                { "mouse_button", new SourceSpec("mouse", false, "button") },
            };
        }

        /// <summary>
        /// The lowest code of a source. A key 0 is `Keys.None`, which SDL puts in the pressed list for every key the
        /// framework has no value for; a button 0 is no `Buttons` value and never reads down.
        /// </summary>
        public static long MinCode(string source) { return source == "key" || source == "pad_button" ? 1 : 0; }

        /// <summary>The highest code of a source.</summary>
        public static long MaxCode(string source)
        {
            if (source == "pad_axis") return 3;
            if (source == "pad_trigger") return 1;
            if (source == "mouse_button") return 4;
            return int.MaxValue;
        }

        /// <summary>
        /// The named values `applied` may pick: a stick or a trigger after one of the framework's dead zones, as
        /// `left_x_circular` or `right_trigger_independent`. A game with its own curve says `{"call": true}` instead.
        /// </summary>
        public static Dictionary<string, KeyValuePair<PadAxis, PadZone>> Applied()
        {
            var names = new[] { "left_x", "left_y", "right_x", "right_y", "left_trigger", "right_trigger" };
            var zones = new[] { "none", "independent", "circular" };
            var found = new Dictionary<string, KeyValuePair<PadAxis, PadZone>>();
            for (var a = 0; a < names.Length; a++)
            {
                // A trigger has one axis, so no circular zone.
                var count = a < (int)PadAxis.LeftTrigger ? zones.Length : zones.Length - 1;
                for (var z = 0; z < count; z++) found[names[a] + "_" + zones[z]] = new KeyValuePair<PadAxis, PadZone>((PadAxis)a, (PadZone)z);
            }
            return found;
        }
    }
}
