namespace ShipCheck.Exporters.Runtime
{
    /// <summary>
    /// Everything the runtime capture reads from the engine, as plain values (docs/exporters.md 4.2). The Unity
    /// implementation is <c>UnityHost</c>; the tests of the wiring drive <see cref="Recorder"/> with a fake. Nothing
    /// here is an engine type, and the recorder holds no engine call: a time or a counter is always an answer of this
    /// interface, so no wall-clock value can reach a file.
    /// </summary>
    public interface IHost
    {
        /// <summary>The session clock in whole microseconds since the host started (monotonic).</summary>
        long Now();

        /// <summary>The build is the editor or a development build (the release guard of EX-13 decides on it).</summary>
        bool DebugBuild { get; }

        /// <summary>The absolute per-user data folder (Unity: Application.persistentDataPath). Output goes below it.</summary>
        string DataFolder { get; }

        /// <summary>The active scene as a scene path, else its name, else "".</summary>
        string ScenePath { get; }

        /// <summary>The engine label, for example `unity 6000.0.23f1`.</summary>
        string Engine { get; }

        /// <summary>The wall clock as a file-name stamp (letters and digits). It may appear in a file name, never in a file.</summary>
        string Stamp();

        /// <summary>Whether the engine can poll raw keys and buttons (Unity: the legacy Input Manager is on).</summary>
        bool RawInput { get; }

        /// <summary>The value of a built-in counter source of <see cref="UnityTables.Counters"/> in its unit, or -1 when it cannot be read.</summary>
        long Counter(string source);

        /// <summary>Whether the raw key, mouse button or joystick button (a source of <see cref="UnityTables.Inputs"/> and its code) is down.</summary>
        bool Down(string source, int code);

        /// <summary>What the game used for an axis: the value after the engine's own dead zone and smoothing, -1 to 1.</summary>
        double AppliedAxis(string name);

        /// <summary>What the game used for a button.</summary>
        bool AppliedButton(string name);
    }
}
