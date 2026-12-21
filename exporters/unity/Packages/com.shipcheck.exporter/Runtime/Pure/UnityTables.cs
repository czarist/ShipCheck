using System.Collections.Generic;
using ShipCheck.Exporters.Core.Capture;
using ShipCheck.Exporters.Core.Ui;

namespace ShipCheck.Exporters.Runtime
{
    /// <summary>
    /// The tables of the Unity seam that the Core takes as data (docs/exporters.md 3.2, 3.3, 3.5, 3.7, EX-7): the
    /// built-in counter sources, the raw input sources, the class table of the UI exports and the grammar of a scene.
    /// Plain data keyed by Unity's own names.
    /// </summary>
    public static class UnityTables
    {
        /// <summary>
        /// What Unity can measure for a session stability series. `Profiler` gives the memory figures only: a handle or a
        /// thread count is not offered (reading them through the process APIs is not proved under Unity's
        /// runtimes), and a game that has such a number declares a counter of its own and feeds it
        /// (`ShipCheckRecorder.Counter`). A kind Unity cannot measure is never faked.
        /// </summary>
        public static Dictionary<string, SourceInfo> Counters()
        {
            return new Dictionary<string, SourceInfo>
            {
                { "memory_total", new SourceInfo("memory", "bytes") },
                { "memory_mono", new SourceInfo("memory", "bytes") },
                { "memory_reserved", new SourceInfo("memory", "bytes") },
            };
        }

        /// <summary>
        /// The raw sources the seam polls once a frame (the legacy Input Manager): a key (its `KeyCode` number), a mouse
        /// button, a joystick button 0 to 19 on any joystick. An axis has no number to name it, so an axis is fed by
        /// `ShipCheckRecorder.InputValue`, and a button or key of the Input System is polled by nothing and fed the same way.
        /// </summary>
        public static Dictionary<string, SourceSpec> Inputs()
        {
            return new Dictionary<string, SourceSpec>
            {
                { "key", new SourceSpec("keyboard", false, "button") },
                { "mouse_button", new SourceSpec("mouse", false, "button") },
                { "joy_button", new SourceSpec("gamepad", false, "button") },
            };
        }

        /// <summary>
        /// The class table of the UI exports (EX-7 (b)) keyed by the names of Unity's uGUI classes, the first class of the
        /// chain of a node's main component that is listed deciding (a Button's label is its child, a text, so the Button is
        /// `structure` for contrast and a `button` for layout; its own Image is read as the colour behind). A class that is
        /// not listed (a Slider, a Dropdown, an input field, a custom graphic) is left out and counted, never assumed.
        /// </summary>
        public static ClassTable Classes()
        {
            var table = new ClassTable { Plain = "RectTransform", Scroll = "ScrollRect" };
            foreach (var name in new[] { "Text", "TMP_Text" }) table.Contrast[name] = "text";
            foreach (var name in new[] { "Selectable", "ScrollRect", "Image", "RawImage", "Mask", "RectMask2D" }) table.Contrast[name] = "structure";
            foreach (var name in new[] { "Text", "TMP_Text" }) table.Layout[name] = "text";
            foreach (var name in new[] { "Button", "Toggle" }) table.Layout[name] = "button";
            foreach (var name in new[] { "Image", "RawImage" }) table.Layout[name] = "image";
            table.Layout["ScrollRect"] = "container";
            foreach (var name in new[] { "Mask", "RectMask2D" }) table.Layout[name] = "structure";
            return table;
        }

        /// <summary>The Classes table with the grammar of a screen: a scene or a prefab of the project (`Assets/...`). There are no themes (see SeamConfig.Ui).</summary>
        public static UiOptions Ui()
        {
            return new UiOptions
            {
                Classes = Classes(),
                Scene = "^Assets/[^\\\\:]{1,240}\\.(unity|prefab)$",
                Theme = "^(?!)$",
            };
        }
    }
}
