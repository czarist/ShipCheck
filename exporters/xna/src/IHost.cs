namespace ShipCheck.Exporters.Xna
{
    /// <summary>The sticks and triggers of a gamepad; the number of a stick is the code of a `pad_axis` source (0 to 3).</summary>
    public enum PadAxis { LeftX, LeftY, RightX, RightY, LeftTrigger, RightTrigger }

    /// <summary>The framework's dead zone applied to an axis: none is the raw value.</summary>
    public enum PadZone { None, Independent, Circular }

    /// <summary>
    /// What a session reads from the game it runs in (docs/exporters.md 15.5). The framework's answers are in the
    /// glue; a test answers them with a fake and drives the session without a framework.
    /// </summary>
    public interface IHost
    {
        /// <summary>The session clock: monotonic, in whole microseconds.</summary>
        long Now();
        string[] CommandLine { get; }
        string DefaultDataFolder { get; }
        /// <summary>The game's own folder, where nothing is ever written.</summary>
        string GameFolder { get; }
        string Engine { get; }
        /// <summary>The wall clock, in a file name only.</summary>
        string Stamp();
        /// <summary>The size of the back buffer in pixels, for the UI exports.</summary>
        void BackBuffer(out int width, out int height);
        /// <summary>False on a framework with no draw counter: the metric is then left out.</summary>
        bool HasDrawCalls { get; }
        /// <summary>The draw calls since the last present.</summary>
        long DrawCalls();
        /// <summary>One of the built-in counter sources of <see cref="Tables.Counters"/>, -1 for another name.</summary>
        long Counter(string source);
        /// <summary>A stick (-1 to 1) or a trigger (0 to 1) of a player's pad, 0 when none is connected.</summary>
        double Axis(PadAxis axis, PadZone zone, int player);
        /// <summary>Whether a `pad_button`, `key` or `mouse_button` source is held.</summary>
        bool Down(string source, int code, int player);
    }
}
