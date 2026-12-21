namespace ShipCheck.Exporters
{
    /// <summary>
    /// What a running capture offers the game (docs/exporters.md 4.3). The runtime assembly, which exists only in the
    /// editor and in development builds (or with the define SHIPCHECK_RELEASE_CAPTURE), registers the one
    /// implementation; in a release build nothing registers, and every <see cref="ShipCheckRecorder"/> call does nothing.
    /// Every method that can refuse returns the English texts of its problems (each starts with its stable code).
    /// </summary>
    public interface IRecorderBackend
    {
        bool Running { get; }
        string[] Start(string optionsJson);
        string[] Stop();
        bool Cue(string id, int direction);
        bool Visual(string id, int direction);
        void Counter(string id, long value);
        bool InputValue(string device, string control, double value);
        bool RecordApplied(string device, string control, double value);
        bool MarkScene(string path);
    }
}
