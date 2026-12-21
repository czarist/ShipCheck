using ShipCheck.Exporters.Core.Capture;
using UnityEngine;

namespace ShipCheck.Exporters
{
    /// <summary>
    /// The calls a game makes (docs/exporters.md 3.4 to 3.7, 4.3). Always compiled, so the game's code builds in every
    /// configuration; with no capture registered (a release build, or before the runtime started) every call does
    /// nothing and says so by its return value, so a call can stay in the game.
    ///
    /// There is no engine-wide hook that sees every sound: the game calls <see cref="Cue"/> where it plays one and
    /// <see cref="Visual"/> where it shows the icon, caption or flash.
    /// </summary>
    public static class ShipCheckRecorder
    {
        private static IRecorderBackend _backend;
        private static readonly string[] None = new string[0];

        /// <summary>Called by the runtime assembly when it starts. Not for game code.</summary>
        public static void Register(IRecorderBackend backend) { _backend = backend; }

        /// <summary>A capture implementation is present (the runtime assembly is compiled in this build).</summary>
        public static bool Available { get { return _backend != null; } }

        /// <summary>A session is running.</summary>
        public static bool Running { get { return _backend != null && _backend.Running; } }

        /// <summary>
        /// Starts the captures. `optionsJson` (may be empty) holds the keys of the capture settings of the README, and
        /// overrides the settings asset. Returns the problems as English texts: empty when the captures run.
        /// </summary>
        public static string[] StartSession(string optionsJson = "")
        {
            return _backend == null ? new[] { "exporter.capture_not_requested: the capture is not compiled into this build." } : _backend.Start(optionsJson ?? "");
        }

        /// <summary>Ends the captures, writes the last files and returns what was left out as English texts.</summary>
        public static string[] StopSession() { return _backend == null ? None : _backend.Stop(); }

        /// <summary>The game played the sound `id` of the catalogue now, from `direction` (0 to 8, see the helpers below).</summary>
        public static bool Cue(string id, int direction = 0) { return _backend != null && _backend.Cue(id, direction); }

        /// <summary>The game showed the visual event `id` now (an icon, a caption, a flash), conveying `direction`.</summary>
        public static bool Visual(string id, int direction = 0) { return _backend != null && _backend.Visual(id, direction); }

        /// <summary>The latest value of a counter of the developer's own (a stability resource declared with `kind` and `unit` and no `source`).</summary>
        public static void Counter(string id, long value) { if (_backend != null) _backend.Counter(id, value); }

        /// <summary>A raw value the game reads itself (a stick of the Input System, a custom device): the control of the device (ids of the mapping) is at `value`.</summary>
        public static bool InputValue(string device, string control, double value) { return _backend != null && _backend.InputValue(device, control, value); }

        /// <summary>What the game used for a control whose mapping says `{"applied": {"call": true}}`.</summary>
        public static bool RecordApplied(string device, string control, double value) { return _backend != null && _backend.RecordApplied(device, control, value); }

        /// <summary>The game entered the scene `path` (a scene path or name of the scene table), when its own scene handling bypasses the active scene.</summary>
        public static bool MarkScene(string path) { return _backend != null && _backend.MarkScene(path); }

        /// <summary>
        /// The sector 1 to 8 of a sound at `source` for a listener at `listener` that faces `facing` (default: up, +Y),
        /// in a 2D game with Y up; 0 when the source is at the listener (no direction exists).
        /// </summary>
        public static int Direction2D(Vector2 listener, Vector2 source, Vector2 facing)
        {
            // The core measures with the second axis pointing down; Unity's Y points up (the flip lives in the tested core).
            return Direction.FromYUp(listener.x, listener.y, source.x, source.y, facing.x, facing.y);
        }

        /// <summary>
        /// The sector of `source` as seen by a listener (an AudioListener or a camera transform): Unity looks along +Z
        /// with +X to the right, and only the horizontal angle counts, so a source straight above or below has none (0).
        /// </summary>
        public static int Direction3D(Transform listener, Vector3 source)
        {
            var local = listener.InverseTransformPoint(source);
            return Direction.FromLocalZForward(local.x, local.z);
        }
    }
}
