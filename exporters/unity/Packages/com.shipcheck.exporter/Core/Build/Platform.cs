using System.Collections.Generic;

namespace ShipCheck.Exporters.Core.Build
{
    /// <summary>
    /// `build.platform` from the export features of the engine (docs/exporters.md 3.1): `windows-x64`, `linux-x64`,
    /// `linux-arm64`, `macos-arm64`. A preset that does not map gives "" and the member is left out.
    /// </summary>
    public static class Platform
    {
        public static readonly string[] Systems = { "windows", "linux", "macos" };
        public static readonly string[][] Architectures = { new[] { "x86_64", "x64" }, new[] { "arm64", "arm64" }, new[] { "x86_32", "x86" }, new[] { "arm32", "arm32" } };

        public static string FromFeatures(ICollection<string> features)
        {
            var system = "";
            foreach (var candidate in Systems)
            {
                if (features.Contains(candidate)) { system = candidate; break; }
            }
            if (system == "") return "";
            foreach (var pair in Architectures)
            {
                if (features.Contains(pair[0])) return system + "-" + pair[1];
            }
            return "";
        }
    }
}
