using System;
using System.Collections.Generic;
using ShipCheck.Exporters.Core;
using ShipCheck.Exporters.Runtime;
using UnityEditor;
using UnityEngine;

namespace ShipCheck.Exporters.Editor
{
    /// <summary>What the editor exporters share (docs/exporters.md 4.2): the settings asset, the command-line arguments, the log lines and the exit.</summary>
    internal static class EditorSupport
    {
        /// <summary>The asset of type ShipCheckSettings with the first path in the project (a warning names the others), or null.</summary>
        public static ShipCheckSettings Settings()
        {
            var paths = new List<string>();
            foreach (var guid in AssetDatabase.FindAssets("t:ShipCheckSettings")) paths.Add(AssetDatabase.GUIDToAssetPath(guid));
            if (paths.Count == 0) return null;
            paths.Sort(StringComparer.Ordinal);
            if (paths.Count > 1) Debug.LogWarning("shipcheck: more than one ShipCheckSettings asset; using " + paths[0]);
            return AssetDatabase.LoadAssetAtPath<ShipCheckSettings>(paths[0]);
        }

        /// <summary>The value of `--name=value` on the command line, or null when the argument is not given.</summary>
        public static string Argument(string prefix)
        {
            foreach (var arg in Environment.GetCommandLineArgs())
            {
                if (arg.StartsWith(prefix, StringComparison.Ordinal)) return arg.Substring(prefix.Length);
            }
            return null;
        }

        public static bool Flag(string name)
        {
            return Array.IndexOf(Environment.GetCommandLineArgs(), name) >= 0;
        }

        /// <summary>The first `--shipcheck-` argument that is not one of `known`, or null: a typo never silently changes what a command does.</summary>
        public static string Unknown(params string[] known)
        {
            foreach (var arg in Environment.GetCommandLineArgs())
            {
                if (!arg.StartsWith("--shipcheck-", StringComparison.Ordinal)) continue;
                var ok = false;
                foreach (var name in known)
                {
                    if (arg == name || arg.StartsWith(name + "=", StringComparison.Ordinal)) ok = true;
                }
                if (!ok) return arg;
            }
            return null;
        }

        public static void Say(IEnumerable<Obj> notes)
        {
            foreach (var note in notes) Debug.Log("shipcheck: " + RecorderBackend.Line(note));
        }

        public static void Refuse(IEnumerable<Obj> problems)
        {
            foreach (var problem in problems) Debug.LogError("shipcheck: " + RecorderBackend.Line(problem));
        }

        /// <summary>In batch mode ends the editor with `code` (0 written, 1 refused, 2 a wrong argument, like the Godot commands); in the editor window does nothing.</summary>
        public static void Exit(int code)
        {
            if (Application.isBatchMode) EditorApplication.Exit(code);
        }
    }
}
