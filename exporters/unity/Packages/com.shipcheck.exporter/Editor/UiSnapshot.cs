using System;
using System.Collections.Generic;
using Obj = ShipCheck.Exporters.Core.Obj;
using ShipCheck.Exporters.Core.Ui;
using TMPro;
using UnityEngine;
using UiText = UnityEngine.UI.Text;
using UnityEngine.UI;

namespace ShipCheck.Exporters.Editor
{
    /// <summary>
    /// The seam of the UI exports (docs/exporters.md 3.2, 3.3, 4.2): reads a laid-out uGUI canvas into the plain node
    /// records of `Core/Ui` (see Node.cs). Glue over the engine, outside the coverage gate: it only reads what Unity reports and
    /// decides nothing about a format. Every colour is packed to integers here, every box is rounded outward here, and
    /// nothing is read from pixels.
    ///
    /// What it reads, from the objects' own components: the box from `RectTransform.GetWorldCorners` (the bounding box of the
    /// four corners, so rotation and scale are in it) of a canvas that <see cref="UiScreen"/> has laid out in
    /// world space at the viewport size (1 canvas unit = `scale` pixels); the clip from an enabled `RectMask2D` or `Mask`;
    /// the draw order from the `sortingOrder` of the canvases (the order of siblings is the order of the records); the
    /// tint from the `CanvasGroup` alphas up the tree; the text colour, size and weight of a `Text` or `TMP_Text`; the flat colour
    /// behind an element from an `Image` with no sprite (times the Selectable's normal colour when it tints that image);
    /// and for a text the engine's own report of whether it fits. A sprite, a texture, a custom graphic or an animated
    /// transition is `unknown`: never guessed.
    /// </summary>
    internal static class UiSnapshot
    {
        /// <summary>A box that moved by less than this many pixels is the float noise of a transform, not a movement.</summary>
        private const double Epsilon = 0.001;
        private static readonly Vector3[] Corners = new Vector3[4];

        /// <summary>The records of `root` and of every RectTransform below it, in tree order, appended to `into`.</summary>
        public static void Take(Canvas root, double scale, int viewportHeight, List<Node> into)
        {
            Walk(root.transform, root.gameObject.name, -1, 1.0, root.sortingOrder, scale, viewportHeight, into);
        }

        private static void Walk(Transform at, string path, int parent, double alpha, int z, double scale, int height, List<Node> into)
        {
            var group = at.GetComponent<CanvasGroup>();
            if (group != null) alpha = group.ignoreParentGroups ? group.alpha : alpha * group.alpha;
            var canvas = at.GetComponent<Canvas>();
            if (canvas != null && canvas.overrideSorting) z = canvas.sortingOrder;
            var next = parent;
            var rect = at as RectTransform;
            if (rect != null)
            {
                into.Add(Record(rect, path, parent, alpha, z, scale, height));
                next = into.Count - 1;
            }
            for (var i = 0; i < at.childCount; i++)
            {
                var child = at.GetChild(i);
                Walk(child, path + "/" + child.gameObject.name, next, alpha, z, scale, height, into);
            }
        }

        private static Node Record(RectTransform rect, string path, int parent, double alpha, int z, double scale, int height)
        {
            var go = rect.gameObject;
            var selectable = go.GetComponent<Selectable>();
            var graphic = go.GetComponent<Graphic>();
            var scroll = go.GetComponent<ScrollRect>();
            var rectMask = go.GetComponent<RectMask2D>();
            var mask = go.GetComponent<Mask>();
            Component primary = null;
            if (selectable != null) primary = selectable;
            else if (scroll != null) primary = scroll;
            else if (graphic != null) primary = graphic;
            else if (rectMask != null) primary = rectMask;
            else if (mask != null) primary = mask;
            var node = new Node
            {
                Path = path,
                Classes = Classes(primary),
                Parent = parent,
                Visible = go.activeInHierarchy && (graphic == null || graphic.enabled),
                Box = Box(rect, scale, height),
                Clips = (rectMask != null && rectMask.enabled) || (mask != null && mask.enabled),
                Tint = new[] { 255, 255, 255, Colour.Channel(alpha) },
                Marks = Marks(go),
                Disabled = selectable != null && !selectable.interactable,
                Layer = LayerOf(graphic, selectable),
                Z = z,
            };
            var uiText = graphic as UiText;
            var tmp = graphic as TMP_Text;
            var lossy = Math.Abs((double)rect.lossyScale.y);
            if (uiText != null && !string.IsNullOrEmpty(uiText.text))
            {
                var bold = uiText.fontStyle == FontStyle.Bold || uiText.fontStyle == FontStyle.BoldAndItalic;
                node.Text = new TextInfo { Fg = Pack(uiText.color), Size = (int)Math.Floor(uiText.fontSize * scale * lossy + 0.5), Weight = bold ? 700 : 400 };
                var cut = uiText.verticalOverflow == VerticalWrapMode.Truncate && uiText.preferredHeight > rect.rect.height + Epsilon;
                node.Overflow = new Overflow { Lines = cut ? 2 : 1, Visible = 1, Wraps = uiText.horizontalOverflow == HorizontalWrapMode.Wrap };
            }
            else if (tmp != null && !string.IsNullOrEmpty(tmp.text))
            {
                tmp.ForceMeshUpdate();
                var bold = (tmp.fontStyle & FontStyles.Bold) != 0;
                node.Text = new TextInfo { Fg = Pack(tmp.color), Size = (int)Math.Floor(tmp.fontSize * scale * lossy + 0.5), Weight = bold ? 700 : (int)tmp.fontWeight };
                node.Overflow = new Overflow { Lines = tmp.isTextOverflowing ? 2 : 1, Visible = 1 };
            }
            return node;
        }

        /// <summary>The main component's type name, then its base types up to Object, as Core/Ui/Classify.cs reads a chain; a node with none is a plain RectTransform.</summary>
        private static List<string> Classes(Component primary)
        {
            var classes = new List<string>();
            if (primary == null)
            {
                classes.AddRange(new[] { "RectTransform", "Transform", "Component", "Object" });
                return classes;
            }
            for (var type = primary.GetType(); type != null && type != typeof(object); type = type.BaseType) classes.Add(type.Name);
            return classes;
        }

        private static int[] Pack(Color colour)
        {
            return Colour.Pack(colour.r, colour.g, colour.b, colour.a);
        }

        /// <summary>
        /// The rectangle of the node in viewport pixels, y down: the bounding box of its four world corners, rounded outward
        /// (the origin down, the far edge up), so a box never shrinks (docs/layout-stress.md 8.7 step 3). The canvas stands
        /// with its bottom-left corner at the world origin and one canvas unit is `scale` pixels.
        /// </summary>
        private static int[] Box(RectTransform rect, double scale, int height)
        {
            rect.GetWorldCorners(Corners);
            double left = double.MaxValue, right = double.MinValue, low = double.MaxValue, high = double.MinValue;
            foreach (var corner in Corners)
            {
                left = Math.Min(left, corner.x);
                right = Math.Max(right, corner.x);
                low = Math.Min(low, corner.y);
                high = Math.Max(high, corner.y);
            }
            var x = (int)Math.Floor(left * scale + Epsilon);
            var y = (int)Math.Floor(height - high * scale + Epsilon);
            return new[] { x, y, (int)Math.Ceiling(right * scale - Epsilon) - x, (int)Math.Ceiling(height - low * scale - Epsilon) - y };
        }

        /// <summary>The marks of a ShipCheckMark component, as the Core reads them (see Classify.cs): the developer's own declarations.</summary>
        private static Obj Marks(GameObject go)
        {
            var marks = new Obj();
            var mark = go.GetComponent<ShipCheckMark>();
            if (mark == null) return marks;
            if (mark.contrast != ContrastKind.Unset) marks["contrast"] = mark.contrast.ToString().ToLowerInvariant();
            if (mark.layout != LayoutKind.Unset) marks["layout"] = mark.layout.ToString().ToLowerInvariant();
            if (mark.interactive != Flag.Unset) marks["interactive"] = mark.interactive == Flag.Yes;
            if (mark.scrolls != Flag.Unset) marks["scrolls"] = mark.scrolls == Flag.Yes;
            if (!string.IsNullOrEmpty(mark.fg)) marks["fg"] = mark.fg;
            if (!string.IsNullOrEmpty(mark.bg)) marks["bg"] = mark.bg;
            if (mark.weight != 0) marks["weight"] = (long)mark.weight;
            if (!string.IsNullOrEmpty(mark.id)) marks["id"] = mark.id;
            if (mark.skip) marks["skip"] = true;
            if (mark.decor) marks["decor"] = true;
            return marks;
        }

        /// <summary>
        /// What the node draws behind its content: `flat` (an Image with no sprite: its colour, times the colour a Selectable
        /// tints it with in its normal or disabled state), `none` (a text, which draws glyphs only, or no graphic), or `unknown`
        /// (a sprite, a texture, a custom graphic, or a tint that an animation drives).
        /// </summary>
        private static Layer LayerOf(Graphic graphic, Selectable selectable)
        {
            var none = new Layer { State = Layer.None };
            if (graphic == null || !graphic.enabled || graphic is UiText || graphic is TMP_Text) return none;
            var image = graphic as Image;
            if (image == null || image.sprite != null) return new Layer { State = Layer.Unknown };
            var rgba = Pack(image.color);
            if (selectable != null && selectable.targetGraphic == graphic)
            {
                if (selectable.transition == Selectable.Transition.Animation) return new Layer { State = Layer.Unknown };
                if (selectable.transition == Selectable.Transition.ColorTint)
                {
                    var block = selectable.colors;
                    var tint = selectable.interactable ? block.normalColor : block.disabledColor;
                    var m = (double)block.colorMultiplier;
                    rgba = Colour.Tint(rgba, Colour.Pack(Math.Min(1.0, tint.r * m), Math.Min(1.0, tint.g * m), Math.Min(1.0, tint.b * m), Math.Min(1.0, tint.a * m)));
                }
            }
            return new Layer { State = Layer.Flat, Rgba = rgba };
        }
    }
}
