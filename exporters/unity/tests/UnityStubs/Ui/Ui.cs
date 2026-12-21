// STUBS, NOT UNITY (E9). See tests/UnityStubs/Engine/Engine.cs: declarations of the uGUI (UnityEngine.UI) and TextMeshPro
// members that the Editor part of the seam calls, written by the exporters lane. They prove the seam is consistent with
// these declarations; they prove nothing about Unity, its packages or their versions. Every body throws.
#pragma warning disable CS0067, CS0660, CS0661
using System;
using UnityEngine;

namespace UnityEngine.UI
{
    public abstract class UIBehaviour : MonoBehaviour { }

    public abstract class Graphic : UIBehaviour
    {
        public Color color { get { throw new NotSupportedException("a stub of the Unity API"); } set { throw new NotSupportedException("a stub of the Unity API"); } }
    }

    public abstract class MaskableGraphic : Graphic { }



    public class Image : MaskableGraphic
    {
        public Sprite sprite { get { throw new NotSupportedException("a stub of the Unity API"); } }
    }

    public class Text : MaskableGraphic
    {
        public string text { get { throw new NotSupportedException("a stub of the Unity API"); } }
        public int fontSize { get { throw new NotSupportedException("a stub of the Unity API"); } }
        public FontStyle fontStyle { get { throw new NotSupportedException("a stub of the Unity API"); } }
        public HorizontalWrapMode horizontalOverflow { get { throw new NotSupportedException("a stub of the Unity API"); } }
        public VerticalWrapMode verticalOverflow { get { throw new NotSupportedException("a stub of the Unity API"); } }
        public float preferredHeight { get { throw new NotSupportedException("a stub of the Unity API"); } }
    }

    public struct ColorBlock
    {
        public Color normalColor { get { throw new NotSupportedException("a stub of the Unity API"); } }
        public Color disabledColor { get { throw new NotSupportedException("a stub of the Unity API"); } }
        public float colorMultiplier { get { throw new NotSupportedException("a stub of the Unity API"); } }
    }

    public class Selectable : UIBehaviour
    {
        public enum Transition { None = 0, ColorTint = 1, SpriteSwap = 2, Animation = 3 }

        public bool interactable { get { throw new NotSupportedException("a stub of the Unity API"); } }
        public Graphic targetGraphic { get { throw new NotSupportedException("a stub of the Unity API"); } }
        public Transition transition { get { throw new NotSupportedException("a stub of the Unity API"); } }
        public ColorBlock colors { get { throw new NotSupportedException("a stub of the Unity API"); } }
    }

    public class Button : Selectable { }

    public class ScrollRect : UIBehaviour { }

    public class Mask : UIBehaviour { }

    public class RectMask2D : UIBehaviour { }

    public class CanvasScaler : UIBehaviour
    {
        public enum ScaleMode { ConstantPixelSize = 0, ScaleWithScreenSize = 1, ConstantPhysicalSize = 2 }

        public enum ScreenMatchMode { MatchWidthOrHeight = 0, Expand = 1, Shrink = 2 }

        public ScaleMode uiScaleMode { get { throw new NotSupportedException("a stub of the Unity API"); } }
        public float scaleFactor { get { throw new NotSupportedException("a stub of the Unity API"); } }
        public Vector2 referenceResolution { get { throw new NotSupportedException("a stub of the Unity API"); } }
        public ScreenMatchMode screenMatchMode { get { throw new NotSupportedException("a stub of the Unity API"); } }
        public float matchWidthOrHeight { get { throw new NotSupportedException("a stub of the Unity API"); } }
    }

    public static class LayoutRebuilder
    {
        public static void ForceRebuildLayoutImmediate(RectTransform layoutRoot) { throw new NotSupportedException("a stub of the Unity API"); }
    }
}

namespace TMPro
{
    [Flags]
    public enum FontStyles { Normal = 0, Bold = 1 }

    public enum FontWeight { Thin = 100, Regular = 400, Bold = 700 }

    public abstract class TMP_Text : UnityEngine.UI.MaskableGraphic
    {
        public string text { get { throw new NotSupportedException("a stub of the Unity API"); } }
        public float fontSize { get { throw new NotSupportedException("a stub of the Unity API"); } }
        public FontStyles fontStyle { get { throw new NotSupportedException("a stub of the Unity API"); } }
        public FontWeight fontWeight { get { throw new NotSupportedException("a stub of the Unity API"); } }
        public bool isTextOverflowing { get { throw new NotSupportedException("a stub of the Unity API"); } }
        public void ForceMeshUpdate() { throw new NotSupportedException("a stub of the Unity API"); }
    }

    public class TextMeshProUGUI : TMP_Text { }
}

namespace UnityEngine
{
    public class Sprite : Object { }
}
