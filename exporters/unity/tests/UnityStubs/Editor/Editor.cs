// STUBS, NOT UNITY (E9). See tests/UnityStubs/Engine/Engine.cs: declarations of the UnityEditor members that the Editor part
// of the seam calls, written by the exporters lane. They prove the seam is consistent with these declarations; they prove
// nothing about Unity or its versions: not that `IPostprocessBuildWithReport` runs, nor what `OutputPath` holds. Every body throws.
#pragma warning disable CS0067
using System;
using UnityEngine;
using UnityEngine.SceneManagement;

namespace UnityEditor
{
    public enum BuildTarget { StandaloneOSX = 2, StandaloneWindows64 = 19, StandaloneLinux64 = 24 }

    [AttributeUsage(AttributeTargets.Method)]
    public sealed class MenuItem : Attribute { public MenuItem(string itemName) { } }

    public static class AssetDatabase
    {
        public static string[] FindAssets(string filter) { throw new NotSupportedException("a stub of the Unity API"); }
        public static string GUIDToAssetPath(string guid) { throw new NotSupportedException("a stub of the Unity API"); }
        public static T LoadAssetAtPath<T>(string assetPath) where T : UnityEngine.Object { throw new NotSupportedException("a stub of the Unity API"); }
    }

    public static class EditorUtility
    {
        public static string OpenFolderPanel(string title, string folder, string defaultName) { throw new NotSupportedException("a stub of the Unity API"); }
    }

    public static class EditorApplication
    {
        public static void Exit(int returnValue) { throw new NotSupportedException("a stub of the Unity API"); }
    }

    public static class PlayerSettings
    {
        public static string productName { get { throw new NotSupportedException("a stub of the Unity API"); } }
        public static string bundleVersion { get { throw new NotSupportedException("a stub of the Unity API"); } }
    }

    public static class PrefabUtility
    {
        public static UnityEngine.Object InstantiatePrefab(UnityEngine.Object assetComponentOrGameObject, Scene destinationScene) { throw new NotSupportedException("a stub of the Unity API"); }
    }
}

namespace UnityEditor.Build
{
    public interface IOrderedCallback
    {
        int callbackOrder { get; }
    }

    public interface IPostprocessBuildWithReport : IOrderedCallback
    {
        void OnPostprocessBuild(Reporting.BuildReport report);
    }
}

namespace UnityEditor.Build.Reporting
{
    public struct BuildSummary
    {
        public string outputPath { get { throw new NotSupportedException("a stub of the Unity API"); } }
        public BuildTarget platform { get { throw new NotSupportedException("a stub of the Unity API"); } }
    }

    public class BuildReport : UnityEngine.Object
    {
        public BuildSummary summary { get { throw new NotSupportedException("a stub of the Unity API"); } }
    }
}

namespace UnityEditor.SceneManagement
{
    public enum NewSceneSetup { EmptyScene = 0 }

    public enum NewSceneMode { Single = 0, Additive = 1 }

    public enum OpenSceneMode { Single = 0, Additive = 1 }

    public static class EditorSceneManager
    {
        public static Scene NewScene(NewSceneSetup setup, NewSceneMode mode) { throw new NotSupportedException("a stub of the Unity API"); }
        public static Scene OpenScene(string scenePath, OpenSceneMode mode) { throw new NotSupportedException("a stub of the Unity API"); }
        public static bool CloseScene(Scene scene, bool removeScene) { throw new NotSupportedException("a stub of the Unity API"); }
    }
}
