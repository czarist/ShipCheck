using System.Collections.Generic;
using System.Globalization;
using UnityEngine;
using UnityEngine.Profiling;
using UnityEngine.SceneManagement;

namespace ShipCheck.Exporters.Runtime
{
    /// <summary>
    /// What the recorder reads from Unity (docs/exporters.md 4.2). Glue over the engine, outside the coverage gate: it
    /// only reads what Unity reports and decides nothing about a format. Only API of the Unity manual is named here, and
    /// none of it is run in the lane's CI (`unity/tests/UnityStubs` compiles it against declarations written by us, which
    /// prove nothing about Unity's behaviour; `docs/manual-tests.md` is what proves it).
    /// </summary>
    internal sealed class UnityHost : IHost
    {
        private readonly long _origin = System.Diagnostics.Stopwatch.GetTimestamp();
        private readonly HashSet<string> _broken = new HashSet<string>();

        /// <summary>The session clock: a Stopwatch in integer microseconds (not a float `Time.realtimeSinceStartup`, which loses precision over hours).</summary>
        public long Now()
        {
            return SessionClock.Micros(System.Diagnostics.Stopwatch.GetTimestamp() - _origin, System.Diagnostics.Stopwatch.Frequency);
        }

        /// <summary>`Debug.isDebugBuild` is true in the editor and in a development build, false in a release build.</summary>
        public bool DebugBuild { get { return Debug.isDebugBuild; } }

        public string DataFolder { get { return Application.persistentDataPath.Replace('\\', '/'); } }

        /// <summary>The path of the active scene (`Assets/...unity`), else its name (a scene made at run time has no path).</summary>
        public string ScenePath
        {
            get
            {
                var scene = SceneManager.GetActiveScene();
                return !string.IsNullOrEmpty(scene.path) ? scene.path : (scene.name ?? "");
            }
        }

        public string Engine { get { return "unity " + Application.unityVersion; } }

        /// <summary>The wall clock, in a file name only.</summary>
        public string Stamp() { return System.DateTime.Now.ToString("yyyyMMdd'T'HHmmss", CultureInfo.InvariantCulture); }

        public bool RawInput
        {
            get
            {
#if ENABLE_LEGACY_INPUT_MANAGER
                return true;
#else
                return false;
#endif
            }
        }

        /// <summary>The memory figures of `UnityEngine.Profiling.Profiler`, in bytes.</summary>
        public long Counter(string source)
        {
            switch (source)
            {
                case "memory_total": return Profiler.GetTotalAllocatedMemoryLong();
                case "memory_mono": return Profiler.GetMonoUsedSizeLong();
                case "memory_reserved": return Profiler.GetTotalReservedMemoryLong();
                default: return -1;
            }
        }

        public bool Down(string source, int code)
        {
#if ENABLE_LEGACY_INPUT_MANAGER
            switch (source)
            {
                case "key": return Input.GetKey((KeyCode)code);
                case "mouse_button": return Input.GetMouseButton(code);
                // JoystickButton0 to 19 are consecutive KeyCodes (checked only against the manual, not run).
                case "joy_button": return code >= 0 && code <= 19 && Input.GetKey((KeyCode)((int)KeyCode.JoystickButton0 + code));
                default: return false;
            }
#else
            return false;
#endif
        }

        /// <summary>`Input.GetAxis` is after the Input Manager's own dead zone and smoothing. An axis that is not defined throws: said once, then 0.</summary>
        public double AppliedAxis(string name)
        {
#if ENABLE_LEGACY_INPUT_MANAGER
            if (_broken.Contains(name)) return 0.0;
            try
            {
                return Input.GetAxis(name);
            }
            catch (System.ArgumentException)
            {
                Refused(name);
            }
#endif
            return 0.0;
        }

        public bool AppliedButton(string name)
        {
#if ENABLE_LEGACY_INPUT_MANAGER
            if (_broken.Contains(name)) return false;
            try
            {
                return Input.GetButton(name);
            }
            catch (System.ArgumentException)
            {
                Refused(name);
            }
#endif
            return false;
        }

        private void Refused(string name)
        {
            _broken.Add(name);
            Debug.LogWarning("shipcheck: exporter.input_action_missing: \"" + name + "\" is not defined in the Input Manager; its applied value stays 0.");
        }
    }
}
