using System;
using System.Collections.Generic;
using ShipCheck.Exporters.Core.Ui;
using UnityEditor;
using UnityEditor.SceneManagement;
using UnityEngine;
using UnityEngine.SceneManagement;
using UnityEngine.UI;
using Obj = ShipCheck.Exporters.Core.Obj;

namespace ShipCheck.Exporters.Editor
{
    /// <summary>
    /// One screen state of the developer's list, open for reading (docs/exporters.md 3.2, 3.3): a scene opened additively or
    /// a prefab put into a new scene, whose root canvases are laid out in world space at the size of a viewport. It never
    /// saves anything: the scene is closed without saving, so the project is not modified. A scene that is already open in
    /// the editor is refused, because laying it out would change the developer's open scene.
    ///
    /// The layout (this is what the Game view does for a canvas, redone by us, and what `docs/manual-tests.md` checks
    /// against the Game view): the root canvas becomes a world-space canvas whose size in canvas units is the viewport
    /// divided by the scale factor of its CanvasScaler (ConstantPixelSize: the factor; ScaleWithScreenSize: the factor
    /// Unity documents for the match mode; a canvas with no scaler: 1), then the layout is rebuilt at once. A
    /// ConstantPhysicalSize scaler depends on the screen's dpi, which no viewport has: the screen is refused.
    /// </summary>
    internal sealed class UiScreen : IDisposable
    {
        private Scene _scene;
        private readonly List<Canvas> _roots = new List<Canvas>();
        private readonly List<double> _scales = new List<double>();

        private UiScreen() { }

        /// <summary>Opens `path` (`Assets/...unity` or `Assets/...prefab`), or null with the problem added.</summary>
        public static UiScreen Open(string path, List<Obj> problems)
        {
            var screen = new UiScreen();
            try
            {
                if (path.EndsWith(".prefab", StringComparison.Ordinal))
                {
                    var asset = AssetDatabase.LoadAssetAtPath<GameObject>(path);
                    if (asset == null) return Unreadable(path, problems);
                    screen._scene = EditorSceneManager.NewScene(NewSceneSetup.EmptyScene, NewSceneMode.Additive);
                    PrefabUtility.InstantiatePrefab(asset, screen._scene);
                }
                else
                {
                    if (SceneManager.GetSceneByPath(path).isLoaded) return Unreadable(path, problems);
                    screen._scene = EditorSceneManager.OpenScene(path, OpenSceneMode.Additive);
                }
            }
            catch (Exception)
            {
                screen.Dispose();
                return Unreadable(path, problems);
            }
            foreach (var root in screen._scene.GetRootGameObjects())
            {
                foreach (var canvas in root.GetComponentsInChildren<Canvas>(false))
                {
                    if (canvas.isRootCanvas) screen._roots.Add(canvas);
                }
            }
            if (screen._roots.Count == 0)
            {
                screen.Dispose();
                return Unreadable(path, problems);
            }
            return screen;
        }

        private static UiScreen Unreadable(string path, List<Obj> problems)
        {
            problems.Add(new Obj().Set("code", "exporter.resource_unreadable").Set("path", path));
            return null;
        }

        /// <summary>Lays every root canvas out at `width` x `height` pixels. False, with the problem added, when a scaler cannot be resolved.</summary>
        public bool Resize(int width, int height, string path, List<Obj> problems)
        {
            _scales.Clear();
            foreach (var canvas in _roots)
            {
                double scale;
                if (!Scale(canvas.GetComponent<CanvasScaler>(), width, height, out scale))
                {
                    Unreadable(path, problems);
                    return false;
                }
                _scales.Add(scale);
                canvas.renderMode = RenderMode.WorldSpace;
                var rect = (RectTransform)canvas.transform;
                rect.anchorMin = new Vector2(0.5f, 0.5f);
                rect.anchorMax = new Vector2(0.5f, 0.5f);
                rect.pivot = new Vector2(0f, 0f);
                rect.localScale = Vector3.one;
                rect.localRotation = Quaternion.identity;
                rect.sizeDelta = new Vector2((float)(width / scale), (float)(height / scale));
                rect.localPosition = Vector3.zero;
            }
            Settle();
            return true;
        }

        /// <summary>Rebuilds the canvases' layout at once, as a frame of the Game view would.</summary>
        public void Settle()
        {
            Canvas.ForceUpdateCanvases();
            foreach (var canvas in _roots) LayoutRebuilder.ForceRebuildLayoutImmediate((RectTransform)canvas.transform);
        }

        /// <summary>The records of every root canvas, in order, for a viewport of `height` pixels.</summary>
        public List<Node> Nodes(int height)
        {
            var nodes = new List<Node>();
            for (var i = 0; i < _roots.Count; i++) UiSnapshot.Take(_roots[i], _scales[i], height, nodes);
            return nodes;
        }

        private static bool Scale(CanvasScaler scaler, int width, int height, out double scale)
        {
            scale = 1.0;
            if (scaler == null) return true;
            if (scaler.uiScaleMode == CanvasScaler.ScaleMode.ConstantPixelSize)
            {
                scale = scaler.scaleFactor;
                return scale > 0.0;
            }
            if (scaler.uiScaleMode != CanvasScaler.ScaleMode.ScaleWithScreenSize) return false;
            var reference = scaler.referenceResolution;
            if (reference.x <= 0f || reference.y <= 0f) return false;
            double byWidth = width / (double)reference.x, byHeight = height / (double)reference.y;
            if (scaler.screenMatchMode == CanvasScaler.ScreenMatchMode.Expand) scale = Math.Min(byWidth, byHeight);
            else if (scaler.screenMatchMode == CanvasScaler.ScreenMatchMode.Shrink) scale = Math.Max(byWidth, byHeight);
            else scale = Math.Pow(2.0, Lerp(Math.Log(byWidth, 2.0), Math.Log(byHeight, 2.0), scaler.matchWidthOrHeight));
            return scale > 0.0;
        }

        private static double Lerp(double a, double b, double t) { return a + (b - a) * Math.Max(0.0, Math.Min(1.0, t)); }

        public void Dispose()
        {
            if (_scene.IsValid()) EditorSceneManager.CloseScene(_scene, true);
        }
    }
}
