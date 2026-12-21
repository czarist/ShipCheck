using System;
using System.Collections.Generic;
using System.IO;
using ShipCheck.Exporters.Core;
using ShipCheck.Exporters.Core.Ui;
using ShipCheck.Exporters.Runtime;
using UnityEditor;
using UnityEngine;

namespace ShipCheck.Exporters.Editor
{
    /// <summary>
    /// The UI contrast and layout stress exports (docs/exporters.md 3.2, 3.3): reads the screens the developer lists
    /// (scenes and prefabs of the project, see <see cref="UiScreen"/>), builds the models with the Core (`UiExport`) and
    /// writes the files below a folder of the project. Nothing is read from pixels: no screenshot, no image is decoded.
    /// The settings are the JSON of `uiJson` (see the README); the command line and the menu run the same code.
    /// </summary>
    internal static class UiExportRun
    {
        private const string Contrast = "ui_contrast";
        private const string Layout = "layout_stress";
        private const int DefaultFrames = 2;

        /// <summary>Exports `formats` (null: UI contrast, and layout stress when the settings name resolutions). Returns 0 written, 1 refused.</summary>
        public static int Run(string outFolder, string[] formats, bool strict)
        {
            var settings = EditorSupport.Settings();
            var problems = new List<Obj>();
            Obj json;
            if (!SeamConfig.Read(settings != null ? settings.uiJson : "", "uiJson", out json, problems))
            {
                EditorSupport.Refuse(problems);
                return 1;
            }
            var config = SeamConfig.Ui(json, "unity " + Application.unityVersion, problems);
            if (config == null)
            {
                EditorSupport.Refuse(problems);
                return 1;
            }
            if (strict) config["strict"] = true;
            var options = UnityTables.Ui();
            var wanted = formats ?? (config.Has("resolutions") ? new[] { Contrast, Layout } : new[] { Contrast });
            var relative = outFolder ?? (settings != null ? settings.outputFolder : "shipcheck-out");
            var inside = Sink.Inside(Path.GetDirectoryName(Application.dataPath).Replace('\\', '/'), relative);
            if (!inside.Ok)
            {
                EditorSupport.Refuse(inside.Problems);
                return 1;
            }
            var failed = false;
            foreach (var format in wanted)
            {
                var bad = UiExport.Check(config, format, options);
                if (bad != "")
                {
                    EditorSupport.Refuse(new[] { SeamConfig.Invalid(bad) });
                    failed = true;
                    continue;
                }
                var built = format == Contrast ? BuildContrast(config, options) : BuildLayout(config, options);
                if (built.Ok)
                {
                    Directory.CreateDirectory(inside.Path);
                    built = UiExport.Write(built, inside.Path);
                }
                EditorSupport.Say(built.Notes);
                if (!built.Ok)
                {
                    EditorSupport.Refuse(built.Problems);
                    failed = true;
                    continue;
                }
                foreach (var path in built.Paths) Debug.Log("shipcheck: wrote " + Path.GetFileName(path));
            }
            return failed ? 1 : 0;
        }

        private static UiResult BuildContrast(Obj config, UiOptions options)
        {
            var problems = new List<Obj>();
            var width = 1920;
            var height = 1080;
            if (config.Has("reference"))
            {
                var size = (List<object>)config["reference"];
                width = (int)Check.N(size[0]);
                height = (int)Check.N(size[1]);
            }
            var shots = new List<ContrastShot>();
            foreach (Obj screen in (List<object>)config["screens"])
            {
                var path = screen.Get("scene") as string ?? "";
                using (var open = UiScreen.Open(path, problems))
                {
                    if (open == null || !open.Resize(width, height, path, problems)) return new UiResult { Problems = problems };
                    shots.Add(new ContrastShot { Theme = "default", Screen = (string)screen["id"], Nodes = open.Nodes(height) });
                }
            }
            return UiExport.BuildContrast(config, shots, options);
        }

        private static UiResult BuildLayout(Obj config, UiOptions options)
        {
            var problems = new List<Obj>();
            var frames = config.Has("frames") ? (int)Check.N(config["frames"]) : DefaultFrames;
            var shots = new List<LayoutShot>();
            foreach (Obj screen in (List<object>)config["screens"])
            {
                var path = screen.Get("scene") as string ?? "";
                using (var open = UiScreen.Open(path, problems))
                {
                    if (open == null) return new UiResult { Problems = problems };
                    foreach (Obj size in (List<object>)config["resolutions"])
                    {
                        var width = (int)Check.N(size["width"]);
                        var height = (int)Check.N(size["height"]);
                        if (!open.Resize(width, height, path, problems)) return new UiResult { Problems = problems };
                        var nodes = open.Nodes(height);
                        for (var i = 0; i < frames; i++) open.Settle();
                        shots.Add(new LayoutShot { Screen = (string)screen["id"], Width = width, Height = height, Nodes = nodes, Next = open.Nodes(height) });
                    }
                }
            }
            return UiExport.BuildLayout(config, shots, options);
        }
    }

    /// <summary>
    /// The UI export command and menu entry. In batch mode:
    /// `Unity -batchmode -quit -projectPath &lt;project&gt; -executeMethod ShipCheck.Exporters.Editor.UiExportCommand.Run [--shipcheck-ui-out=&lt;folder below the project&gt;] [--shipcheck-formats=ui_contrast,layout_stress] [--shipcheck-strict]`.
    /// Exit code 0 every file written, 1 refused (nothing of that format is written, the reason is in the log), 2 a wrong argument.
    /// </summary>
    public static class UiExportCommand
    {
        [MenuItem("Tools/ShipCheck/Export UI contrast and layout stress")]
        private static void Menu()
        {
            UiExportRun.Run(null, null, false);
        }

        public static void Run()
        {
            var wrong = EditorSupport.Unknown("--shipcheck-ui-out", "--shipcheck-formats", "--shipcheck-strict");
            var formats = EditorSupport.Argument("--shipcheck-formats=");
            string[] list = null;
            if (formats != null)
            {
                list = formats.Split(',');
                foreach (var name in list)
                {
                    if (name != "ui_contrast" && name != "layout_stress") wrong = wrong ?? "--shipcheck-formats=" + formats;
                }
            }
            if (wrong != null)
            {
                Debug.LogError("shipcheck: exporter.config_invalid: unknown or wrong argument " + wrong);
                EditorSupport.Exit(2);
                return;
            }
            EditorSupport.Exit(UiExportRun.Run(EditorSupport.Argument("--shipcheck-ui-out="), list, EditorSupport.Flag("--shipcheck-strict")));
        }
    }
}
