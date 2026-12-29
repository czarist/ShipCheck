namespace ShipCheck.Exporters.Xna
{
    /// <summary>
    /// The `x-exporter` label a MonoGame game's files carry (docs/exporters.md 15.3). The Core's default names Unity, so
    /// every capture, manifest and UI export of this library passes this one.
    /// </summary>
    public static class Signature
    {
        public static string Game() { return "shipcheck-monogame " + Core.Version.Value; }
    }
}
