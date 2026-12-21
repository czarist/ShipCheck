using UnityEngine;

namespace ShipCheck.Exporters
{
    public enum ContrastKind { Unset, Text, Component, Exempt }

    public enum LayoutKind { Unset, Button, Text, Image, Container, Decor }

    public enum Flag { Unset, Yes, No }

    /// <summary>
    /// The developer's declarations about one UI object, which the formats refuse to default (docs/exporters.md 3.2, 3.3,
    /// EX-7): the kind of element in each export, whether the player can use it, the colours the engine cannot say.
    /// A mark wins over the class table. A wrong mark refuses the export (`exporter.mark_invalid`), it is never
    /// corrected. The component is plain data and is compiled in every build, so a scene that holds it loads everywhere.
    /// </summary>
    [DisallowMultipleComponent]
    [AddComponentMenu("ShipCheck/Mark")]
    public sealed class ShipCheckMark : MonoBehaviour
    {
        [Tooltip("UI contrast: text, component (judged against its neighbour) or exempt (not judged).")]
        public ContrastKind contrast = ContrastKind.Unset;

        [Tooltip("Layout stress: button, text, image, container or decor.")]
        public LayoutKind layout = LayoutKind.Unset;

        [Tooltip("Layout stress: whether the player can click or select it. Yes on a decor is refused.")]
        public Flag interactive = Flag.Unset;

        [Tooltip("Layout stress: the clip scrolls (needs a mask).")]
        public Flag scrolls = Flag.Unset;

        [Tooltip("UI contrast: the colour the element is drawn in, #rrggbb or #rrggbbaa, when the engine cannot say.")]
        public string fg = "";

        [Tooltip("UI contrast: the opaque colour behind it, #rrggbb, when the engine cannot say.")]
        public string bg = "";

        [Tooltip("UI contrast: the font weight 1 to 1000, when the engine's is not the one shown. 0 leaves it to the engine.")]
        public int weight;

        [Tooltip("The element id (letters, digits and _ . / : -, at most 64), for an object whose path is too long or has other characters. Empty: the path.")]
        public string id = "";

        [Tooltip("Leave this object and everything below it out of both exports.")]
        public bool skip;

        [Tooltip("The object is background: exempt in UI contrast, decor in layout stress.")]
        public bool decor;
    }
}
