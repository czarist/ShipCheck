namespace ShipCheck.Exporters.Xna
{
    /// <summary>
    /// The `x-exporter` label the files of a MonoGame or FNA game carry (docs/exporters.md 15.3). The Core's default names Unity, so
    /// every capture, manifest and UI export of this library passes this one.
    /// </summary>
    public static class Signature
    {
#if SHIPCHECK_FNA
        public static string Game() { return "shipcheck-fna " + Core.Version.Value; }
#else
        public static string Game() { return "shipcheck-monogame " + Core.Version.Value; }
#endif
    }
}
