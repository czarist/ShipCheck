using UnityEngine;

namespace ShipCheck.Exporters
{
    /// <summary>
    /// The developer's settings (engine-native configuration, not a ShipCheck format: docs/exporters.md 4.2). One
    /// asset, created with Assets > Create > ShipCheck > Settings. The tables are JSON text with the members named in
    /// the package README, checked by the exporter before anything is written; an unknown member is refused.
    /// For the runtime capture to find it in a player, the asset must be named ShipCheckSettings and sit in a Resources
    /// folder; the asset then travels in the build with all its text.
    /// </summary>
    [CreateAssetMenu(fileName = "ShipCheckSettings", menuName = "ShipCheck/Settings")]
    public sealed class ShipCheckSettings : ScriptableObject
    {
        public const string ResourceName = "ShipCheckSettings";

        [Header("Build manifest")]
        [Tooltip("Write shipcheck.manifest.json next to a Windows or Linux standalone build when the build ends. The hook never fails the build.")]
        public bool writeManifestOnBuild;

        [TextArea(3, 30)]
        [Tooltip("build, rules, list, ignore, unexpected_report, references (see the README).")]
        public string manifestJson = "{}";

        [Header("UI contrast and layout stress")]
        [Tooltip("A folder below the project folder, never outside it.")]
        public string outputFolder = "shipcheck-out";

        [TextArea(3, 30)]
        [Tooltip("screens, reference, resolutions, safe_area, frames, backdrop, strict, stem, name, build (see the README).")]
        public string uiJson = "";

        [Header("Runtime capture")]
        [Tooltip("Start the capture when the game starts (the play button of the editor).")]
        public bool captureAutostart;

        [Tooltip("Allow a capture in a release build (it also needs the scripting define SHIPCHECK_RELEASE_CAPTURE, which compiles the capture in).")]
        public bool allowInRelease;

        [TextArea(3, 30)]
        [Tooltip("kinds, output_folder, session_name, max_segments, scenes, budget, name, hardware, stability, input, audio (see the README).")]
        public string captureJson = "{}";

        /// <summary>The asset named ShipCheckSettings in a Resources folder, or null.</summary>
        public static ShipCheckSettings Load() { return Resources.Load<ShipCheckSettings>(ResourceName); }
    }
}
