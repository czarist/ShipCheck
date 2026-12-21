using System.Collections.Generic;
using ShipCheck.Exporters.Core;

namespace ShipCheck.Exporters.Runtime
{
    /// <summary>
    /// The settings asset's JSON text into the plain configs the Core takes (docs/exporters.md 4.2). Nothing here knows
    /// the engine. A text that is not a JSON object, or has a member the Core does not know, is refused with
    /// `exporter.config_invalid` and the name of the setting; nothing is corrected.
    /// </summary>
    public static class SeamConfig
    {
        public static readonly string[] ManifestKeys = { "build", "rules", "list", "ignore", "unexpected_report", "references" };

        public static Obj Invalid(string key)
        {
            return new Obj().Set("code", "exporter.config_invalid").Set("key", key);
        }

        /// <summary>The JSON object in `text` (blank means `{}`), or false with the problem added under the setting `key`.</summary>
        public static bool Read(string text, string key, out Obj config, List<Obj> problems)
        {
            config = new Obj();
            if (string.IsNullOrWhiteSpace(text)) return true;
            var parsed = Model.FromJson(text);
            var found = parsed.Ok ? parsed.Value as Obj : null;
            if (found == null)
            {
                problems.Add(Invalid(key));
                return false;
            }
            config = found;
            return true;
        }

        /// <summary>The members of `over` laid over those of `basis` (shallow): a start option beats the settings asset.</summary>
        public static Obj Merge(Obj basis, Obj over)
        {
            var merged = basis.Copy();
            foreach (var pair in over) merged[pair.Key] = pair.Value;
            return merged;
        }

        /// <summary>
        /// The config of Build.Builder for the build folder `root`: the settings' members plus the labels the project
        /// gives (`name`, `version`, `platform`, each used only when the settings do not set it and it is not empty).
        /// Null, with the problem added, when a member is not one of the manifest settings.
        /// </summary>
        public static Obj Manifest(Obj settings, string root, string name, string version, string platform, List<Obj> problems)
        {
            foreach (var key in settings.Keys)
            {
                if (System.Array.IndexOf(ManifestKeys, key) < 0)
                {
                    problems.Add(Invalid(key));
                    return null;
                }
            }
            var build = settings.Has("build") && settings["build"] is Obj ? ((Obj)settings["build"]).Copy() : new Obj();
            if (settings.Has("build") && !(settings["build"] is Obj))
            {
                problems.Add(Invalid("build"));
                return null;
            }
            if (!build.Has("name") && name != "") build.Set("name", name);
            if (!build.Has("version") && version != "") build.Set("version", version);
            if (!build.Has("platform") && platform != "") build.Set("platform", platform);
            var config = new Obj().Set("root", root);
            foreach (var pair in settings)
            {
                if (pair.Key != "build") config[pair.Key] = pair.Value;
            }
            if (build.Count > 0) config["build"] = build;
            return config;
        }

        /// <summary>
        /// The config of Ui.UiExport from the settings: the members as given, `engine` filled with the engine label when
        /// the settings do not name one. `themes` is refused: Unity's UI has no theme object to lay a screen out with
        /// (docs/exporters.md 0.1.7), so each look is exported as its own run, with its own `stem`. Null, with the problem
        /// added, on a refused member.
        /// </summary>
        public static Obj Ui(Obj settings, string engine, List<Obj> problems)
        {
            if (settings.Has("themes"))
            {
                problems.Add(Invalid("themes"));
                return null;
            }
            var config = settings.Copy();
            if (!config.Has("engine") && engine != "") config.Set("engine", engine);
            return config;
        }
    }
}
