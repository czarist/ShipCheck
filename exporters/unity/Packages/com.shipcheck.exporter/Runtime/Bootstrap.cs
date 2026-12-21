using ShipCheck.Exporters.Core.Capture;
using UnityEngine;

namespace ShipCheck.Exporters.Runtime
{
    /// <summary>
    /// Registers the capture before the first scene loads (docs/exporters.md 4.3). Nothing starts on its own: a call
    /// (`ShipCheckRecorder.StartSession`), the command-line switch `--shipcheck-capture` or the setting
    /// `captureAutostart` asks for a capture, and a release build also needs `allowInRelease` (EX-13,
    /// `Core/Capture/Guard.cs`). This assembly is not compiled into a release build at all unless the developer defines
    /// SHIPCHECK_RELEASE_CAPTURE (its define constraint), and `ShipCheckRecorder` then does nothing.
    /// </summary>
    internal static class Bootstrap
    {
        [RuntimeInitializeOnLoadMethod(RuntimeInitializeLoadType.BeforeSceneLoad)]
        private static void Init()
        {
            var settings = ShipCheckSettings.Load();
            var backend = new RecorderBackend(new UnityHost(), settings != null ? settings.captureJson : "", settings != null && settings.allowInRelease, message => Debug.Log(message));
            ShipCheckRecorder.Register(backend);
            var holder = new GameObject("ShipCheck capture");
            holder.hideFlags = HideFlags.HideInHierarchy;
            UnityEngine.Object.DontDestroyOnLoad(holder);
            holder.AddComponent<ShipCheckDriver>().Backend = backend;
            var args = Guard.ParseSwitch(System.Environment.GetCommandLineArgs());
            foreach (var problem in args.Problems) Debug.LogWarning("shipcheck: " + RecorderBackend.Line(problem));
            if (args.Problems.Count > 0) return;  // a typo never starts a capture with other options than the developer typed
            if (args.Requested || (settings != null && settings.captureAutostart)) backend.Start(args);
        }
    }
}
