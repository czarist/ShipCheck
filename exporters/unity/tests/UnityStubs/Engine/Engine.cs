// STUBS, NOT UNITY (E9, docs/exporters.md 2 and 6.4). These are declarations written by the exporters lane, one for each
// member of the Unity engine API that the seam under Packages/com.shipcheck.exporter calls, with the signature that
// the Unity manual gives as far as the author knows it. They exist so that the seam compiles in Docker without an
// editor or an account. A successful compile proves the seam is consistent with THESE declarations and names no
// member that is not declared here; it does NOT prove that Unity has these members, with these signatures, in any
// version, and it proves nothing about what they do at run time. Every body throws: no seam code can run against them.
// docs/manual-tests.md is what proves the seam against a real Unity.
#pragma warning disable CS0067, CS0660, CS0661, CS8981
using System;

namespace UnityEngine
{
    public enum HideFlags { None = 0, HideInHierarchy = 1 }

    public class Object
    {
        public string name { get { throw Stub.Unity(); } set { throw Stub.Unity(); } }
        public HideFlags hideFlags { get { throw Stub.Unity(); } set { throw Stub.Unity(); } }
        public static void DontDestroyOnLoad(Object target) { throw Stub.Unity(); }
        public static bool operator ==(Object a, Object b) { throw Stub.Unity(); }
        public static bool operator !=(Object a, Object b) { throw Stub.Unity(); }
        public override bool Equals(object other) { throw Stub.Unity(); }
        public override int GetHashCode() { throw Stub.Unity(); }
    }

    internal static class Stub
    {
        public static Exception Unity() { return new NotSupportedException("a stub of the Unity API: it declares a signature and does nothing"); }
    }

    public struct Vector2
    {
        public float x, y;
        public Vector2(float x, float y) { this.x = x; this.y = y; }
    }

    public struct Vector3
    {
        public float x, y, z;
        public Vector3(float x, float y, float z) { this.x = x; this.y = y; this.z = z; }
        public static Vector3 one { get { throw Stub.Unity(); } }
        public static Vector3 zero { get { throw Stub.Unity(); } }
    }

    public struct Quaternion
    {
        public static Quaternion identity { get { throw Stub.Unity(); } }
    }

    public struct Rect
    {
        public float height { get { throw Stub.Unity(); } }
    }

    public struct Color
    {
        public float r, g, b, a;
    }

    public class Component : Object
    {
        public GameObject gameObject { get { throw Stub.Unity(); } }
        public Transform transform { get { throw Stub.Unity(); } }
        public T GetComponent<T>() { throw Stub.Unity(); }
    }

    public class Behaviour : Component
    {
        public bool enabled { get { throw Stub.Unity(); } set { throw Stub.Unity(); } }
    }

    public class MonoBehaviour : Behaviour { }

    public class ScriptableObject : Object { }

    public sealed class GameObject : Object
    {
        public GameObject(string name) { throw Stub.Unity(); }
        public bool activeInHierarchy { get { throw Stub.Unity(); } }
        public T AddComponent<T>() where T : Component { throw Stub.Unity(); }
        public T GetComponent<T>() { throw Stub.Unity(); }
        public T[] GetComponentsInChildren<T>(bool includeInactive) { throw Stub.Unity(); }
    }

    public class Transform : Component
    {
        public int childCount { get { throw Stub.Unity(); } }
        public Transform GetChild(int index) { throw Stub.Unity(); }
        public Vector3 lossyScale { get { throw Stub.Unity(); } }
        public Vector3 localScale { get { throw Stub.Unity(); } set { throw Stub.Unity(); } }
        public Quaternion localRotation { get { throw Stub.Unity(); } set { throw Stub.Unity(); } }
        public Vector3 localPosition { get { throw Stub.Unity(); } set { throw Stub.Unity(); } }
        public Vector3 InverseTransformPoint(Vector3 position) { throw Stub.Unity(); }
    }

    public class RectTransform : Transform
    {
        public Vector2 anchorMin { get { throw Stub.Unity(); } set { throw Stub.Unity(); } }
        public Vector2 anchorMax { get { throw Stub.Unity(); } set { throw Stub.Unity(); } }
        public Vector2 pivot { get { throw Stub.Unity(); } set { throw Stub.Unity(); } }
        public Vector2 sizeDelta { get { throw Stub.Unity(); } set { throw Stub.Unity(); } }
        public Rect rect { get { throw Stub.Unity(); } }
        public void GetWorldCorners(Vector3[] fourCornersArray) { throw Stub.Unity(); }
    }

    public enum RenderMode { ScreenSpaceOverlay = 0, ScreenSpaceCamera = 1, WorldSpace = 2 }

    public sealed class Canvas : Behaviour
    {
        public RenderMode renderMode { get { throw Stub.Unity(); } set { throw Stub.Unity(); } }
        public bool isRootCanvas { get { throw Stub.Unity(); } }
        public int sortingOrder { get { throw Stub.Unity(); } set { throw Stub.Unity(); } }
        public bool overrideSorting { get { throw Stub.Unity(); } set { throw Stub.Unity(); } }
        public static void ForceUpdateCanvases() { throw Stub.Unity(); }
    }

    public sealed class CanvasGroup : Behaviour
    {
        public float alpha { get { throw Stub.Unity(); } set { throw Stub.Unity(); } }
        public bool ignoreParentGroups { get { throw Stub.Unity(); } set { throw Stub.Unity(); } }
    }

    public static class Resources
    {
        public static T Load<T>(string path) where T : Object { throw Stub.Unity(); }
    }

    public static class Application
    {
        public static string persistentDataPath { get { throw Stub.Unity(); } }
        public static string dataPath { get { throw Stub.Unity(); } }
        public static string unityVersion { get { throw Stub.Unity(); } }
        public static bool isBatchMode { get { throw Stub.Unity(); } }
    }

    public static class Debug
    {
        public static bool isDebugBuild { get { throw Stub.Unity(); } }
        public static void Log(object message) { throw Stub.Unity(); }
        public static void LogWarning(object message) { throw Stub.Unity(); }
        public static void LogError(object message) { throw Stub.Unity(); }
    }

    public static class Time
    {
        public static float unscaledDeltaTime { get { throw Stub.Unity(); } }
    }

    public enum KeyCode { None = 0, JoystickButton0 = 330 }

    /// <summary>The legacy Input Manager: the seam names it only under ENABLE_LEGACY_INPUT_MANAGER.</summary>
    public static class Input
    {
        public static bool GetKey(KeyCode key) { throw Stub.Unity(); }
        public static bool GetMouseButton(int button) { throw Stub.Unity(); }
        public static float GetAxis(string axisName) { throw Stub.Unity(); }
        public static bool GetButton(string buttonName) { throw Stub.Unity(); }
    }

    public enum FontStyle { Normal = 0, Bold = 1, Italic = 2, BoldAndItalic = 3 }

    public enum HorizontalWrapMode { Wrap = 0, Overflow = 1 }

    public enum VerticalWrapMode { Truncate = 0, Overflow = 1 }

    public enum RuntimeInitializeLoadType { AfterSceneLoad = 0, BeforeSceneLoad = 1 }

    [AttributeUsage(AttributeTargets.Class)]
    public sealed class DisallowMultipleComponent : Attribute { }

    [AttributeUsage(AttributeTargets.Class)]
    public sealed class AddComponentMenu : Attribute { public AddComponentMenu(string menuName) { } }

    [AttributeUsage(AttributeTargets.Field)]
    public sealed class TooltipAttribute : Attribute { public TooltipAttribute(string tooltip) { } }

    [AttributeUsage(AttributeTargets.Field)]
    public sealed class HeaderAttribute : Attribute { public HeaderAttribute(string header) { } }

    [AttributeUsage(AttributeTargets.Field)]
    public sealed class TextAreaAttribute : Attribute { public TextAreaAttribute(int minLines, int maxLines) { } }

    [AttributeUsage(AttributeTargets.Class)]
    public sealed class CreateAssetMenuAttribute : Attribute
    {
        public string fileName { get; set; }
        public string menuName { get; set; }
    }

    [AttributeUsage(AttributeTargets.Method)]
    public sealed class RuntimeInitializeOnLoadMethodAttribute : Attribute
    {
        public RuntimeInitializeOnLoadMethodAttribute(RuntimeInitializeLoadType loadType) { }
    }
}

namespace UnityEngine.Profiling
{
    public static class Profiler
    {
        public static long GetTotalAllocatedMemoryLong() { throw new NotSupportedException("a stub of the Unity API"); }
        public static long GetTotalReservedMemoryLong() { throw new NotSupportedException("a stub of the Unity API"); }
        public static long GetMonoUsedSizeLong() { throw new NotSupportedException("a stub of the Unity API"); }
    }
}

namespace UnityEngine.SceneManagement
{
    public struct Scene
    {
        public string path { get { throw new NotSupportedException("a stub of the Unity API"); } }
        public string name { get { throw new NotSupportedException("a stub of the Unity API"); } }
        public bool isLoaded { get { throw new NotSupportedException("a stub of the Unity API"); } }
        public bool IsValid() { throw new NotSupportedException("a stub of the Unity API"); }
        public GameObject[] GetRootGameObjects() { throw new NotSupportedException("a stub of the Unity API"); }
    }

    public static class SceneManager
    {
        public static Scene GetActiveScene() { throw new NotSupportedException("a stub of the Unity API"); }
        public static Scene GetSceneByPath(string scenePath) { throw new NotSupportedException("a stub of the Unity API"); }
    }
}
