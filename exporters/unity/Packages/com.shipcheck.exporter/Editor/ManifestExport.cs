using System;
using System.Collections.Generic;
using System.IO;
using ShipCheck.Exporters.Core;
using ShipCheck.Exporters.Core.Build;
using ShipCheck.Exporters.Runtime;
using UnityEditor;
using UnityEditor.Build;
using UnityEditor.Build.Reporting;
using UnityEngine;

namespace ShipCheck.Exporters.Editor
{
    /// <summary>
    /// The build manifest (docs/exporters.md 3.1, docs/manifest.md): the hook that runs when a standalone build ends, the
    /// command for the developer's CI, and the menu entry. All three call the Core's `Builder.Write`, which walks the
    /// build folder, hashes what it lists and writes `shipcheck.manifest.json` into it: nothing of the build is run,
    /// changed or deleted, and a manifest that exists is never overwritten.
    /// </summary>
    internal static class ManifestRun
    {
        /// <summary>The `build.platform` of a standalone target, "" when the exporter does not know (the member is then left out).</summary>
        public static string Platform(BuildTarget target)
        {
            if (target == BuildTarget.StandaloneWindows64) return Core.Build.Platform.FromFeatures(new[] { "windows", "x86_64" });
            if (target == BuildTarget.StandaloneLinux64) return Core.Build.Platform.FromFeatures(new[] { "linux", "x86_64" });
            return "";
        }

        /// <summary>Writes the manifest of the build folder `folder`. Returns 0 written, 1 refused (the reason is in the log).</summary>
        public static int Write(string folder, string platform)
        {
            var settings = EditorSupport.Settings();
            var problems = new List<Obj>();
            Obj json;
            if (!SeamConfig.Read(settings != null ? settings.manifestJson : "", "manifestJson", out json, problems))
            {
                EditorSupport.Refuse(problems);
                return 1;
            }
            var config = SeamConfig.Manifest(json, Path.GetFullPath(folder).Replace('\\', '/'), PlayerSettings.productName, PlayerSettings.bundleVersion, platform, problems);
            if (config == null)
            {
                EditorSupport.Refuse(problems);
                return 1;
            }
            var built = Builder.Write(config);
            EditorSupport.Say(built.Notes);
            if (!built.Ok)
            {
                EditorSupport.Refuse(built.Problems);
                return 1;
            }
            Debug.Log("shipcheck: wrote " + Path.GetFileName(built.Path) + " (" + Text.Str(built.Summary["listed"]) + " file(s) listed) into " + Path.GetDirectoryName(built.Path));
            return 0;
        }
    }

    /// <summary>
    /// Runs when a build ends, if `writeManifestOnBuild` is on in the settings, for a Windows or Linux standalone build. The
    /// hook never fails the build: a refusal or an error only prints its code in the log. Whether the build is final when
    /// this runs, or another post-processing step changes it afterwards (signing, packaging), is not proved here: run
    /// the command from the developer's CI after the whole build for a guarantee (exit 1 on a refusal).
    /// </summary>
    internal sealed class ManifestPostprocess : IPostprocessBuildWithReport
    {
        /// <summary>Late, so the steps that change the build run first.</summary>
        public int callbackOrder { get { return int.MaxValue; } }

        public void OnPostprocessBuild(BuildReport report)
        {
            try
            {
                var settings = EditorSupport.Settings();
                if (settings == null || !settings.writeManifestOnBuild) return;
                var target = report.summary.platform;
                if (target != BuildTarget.StandaloneWindows64 && target != BuildTarget.StandaloneLinux64)
                {
                    Debug.LogWarning("shipcheck: exporter.hook_output_unsupported: the manifest hook covers Windows and Linux standalone builds, not " + target + "; run the manifest command after the build.");
                    return;
                }
                var output = Path.GetFullPath(report.summary.outputPath);
                var folder = File.Exists(output) ? Path.GetDirectoryName(output) : output;
                ManifestRun.Write(folder, ManifestRun.Platform(target));
            }
            catch (Exception error)
            {
                Debug.LogError("shipcheck: the manifest hook stopped (" + error.GetType().Name + "); the build is not affected.");
            }
        }
    }

    /// <summary>
    /// The manifest command and menu entry. In batch mode, after the build:
    /// `Unity -batchmode -quit -projectPath &lt;project&gt; -executeMethod ShipCheck.Exporters.Editor.ManifestCommand.Run --shipcheck-manifest-folder=&lt;build folder&gt; [--shipcheck-platform=windows-x64]`.
    /// Exit code 0 written, 1 refused, 2 a wrong argument.
    /// </summary>
    public static class ManifestCommand
    {
        [MenuItem("Tools/ShipCheck/Write build manifest...")]
        private static void Menu()
        {
            var folder = EditorUtility.OpenFolderPanel("The build folder to write shipcheck.manifest.json into", "", "");
            if (!string.IsNullOrEmpty(folder)) ManifestRun.Write(folder, "");
        }

        public static void Run()
        {
            var wrong = EditorSupport.Unknown("--shipcheck-manifest-folder", "--shipcheck-platform");
            var folder = EditorSupport.Argument("--shipcheck-manifest-folder=");
            if (wrong != null || string.IsNullOrEmpty(folder) || !Directory.Exists(folder))
            {
                Debug.LogError("shipcheck: exporter.config_invalid: pass --shipcheck-manifest-folder=<an existing build folder>" + (wrong != null ? " (unknown argument " + wrong + ")" : ""));
                EditorSupport.Exit(2);
                return;
            }
            EditorSupport.Exit(ManifestRun.Write(folder, EditorSupport.Argument("--shipcheck-platform=") ?? ""));
        }
    }
}
