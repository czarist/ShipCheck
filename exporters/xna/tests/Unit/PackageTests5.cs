using System;
using System.Collections.Generic;
using System.IO;
using System.IO.Compression;
using System.Linq;
using System.Security.Cryptography;
using ShipCheck.Exporters.Core;
using ShipCheck.Exporters.Core.Formats;
using Xunit;

namespace ShipCheck.Exporters.Tests
{
    /// <summary>
    /// The E51 acceptance tests, level 5 (docs/exporters.md 15.6): the content of the package (SHIPCHECK_PACKAGE, and
    /// SHIPCHECK_PACKAGE_AGAIN built a second time) and what tools/level5.sh left in SHIPCHECK_LEVEL5.
    /// </summary>
    [Trait("Level", "5")]
    public class PackageTests5
    {
        private static readonly string Zip = Environment.GetEnvironmentVariable("SHIPCHECK_PACKAGE") ?? "";
        private static readonly string Again = Environment.GetEnvironmentVariable("SHIPCHECK_PACKAGE_AGAIN") ?? "";
        private static readonly string Work = Environment.GetEnvironmentVariable("SHIPCHECK_LEVEL5") ?? "";
        private static readonly string Xna = Env.Repo + "/exporters/xna";
        private static readonly string Unity = Env.Repo + "/exporters/unity/Packages/com.shipcheck.exporter/Core";

#if SHIPCHECK_FNA
        private const string Library = "ShipCheck.FNA.dll", Exporter = "shipcheck-fna ";
#else
        private const string Library = "ShipCheck.MonoGame.dll", Exporter = "shipcheck-monogame ";
#endif

        /// <summary>Name in the zip to the repository file it must be a copy of.</summary>
        private static SortedDictionary<string, string> Wanted()
        {
            var wanted = new SortedDictionary<string, string>(StringComparer.Ordinal);
            foreach (var name in new[] { "ShipCheck.MonoGame.csproj", "ShipCheck.FNA.csproj", "Directory.Build.props", "README.md", "tool/ShipCheck.Manifest.csproj", "tool/ManifestTool.cs" })
            {
                wanted["shipcheck/" + name] = Xna + "/" + name;
            }
            wanted["shipcheck/LICENSE"] = Env.Repo + "/LICENSE";
            foreach (var pair in new[] { new[] { "src", Xna + "/src" }, new[] { "Core", Unity } })
            {
                foreach (var path in Directory.GetFiles(pair[1], "*.cs", SearchOption.AllDirectories))
                {
                    wanted["shipcheck/" + pair[0] + "/" + Path.GetRelativePath(pair[1], path).Replace('\\', '/')] = path;
                }
            }
            return wanted;
        }

        [Fact]
        public void The_package_holds_the_sources_and_nothing_else()
        {
            var wanted = Wanted();
            using var zip = ZipFile.OpenRead(Zip);
            Assert.Equal(wanted.Keys.ToArray(), zip.Entries.Select(e => e.FullName).ToArray());
            foreach (var entry in zip.Entries)
            {
                var bytes = new MemoryStream();
                using (var stream = entry.Open()) stream.CopyTo(bytes);
                Assert.True(Env.ReadBytes(wanted[entry.FullName]).SequenceEqual(bytes.ToArray()), entry.FullName);
            }
            Assert.Contains(zip.Entries, e => e.FullName == "shipcheck/Core/Capture/Session.cs");
        }

        [Fact]
        public void The_same_tree_gives_the_same_bytes()
        {
            Assert.Equal("shipcheck-monogame-" + Env.Read(Env.Repo + "/VERSION").Trim() + ".zip", Path.GetFileName(Zip));
            Assert.Equal(SHA256.HashData(Env.ReadBytes(Zip)), SHA256.HashData(Env.ReadBytes(Again)));
        }

        [Fact]
        public void The_published_build_has_a_manifest_that_lists_the_game_and_the_exporter()
        {
            var parsed = (Obj)Model.FromJson(Env.Read(Work + "/published/" + Manifest.Name)).Value;
            var paths = ((List<object>)parsed["files"]).Select(f => (string)((Obj)f)["path"]).ToList();
            Assert.Contains("PackageGame.dll", paths);
            Assert.Contains(Library, paths);
            Assert.DoesNotContain(Manifest.Name, paths);
        }

        [Fact]
        public void Without_the_opt_in_the_published_build_records_nothing()
        {
            Assert.Contains("exporter.capture_release_blocked", Env.Read(Work + "/blocked.log"));
            Assert.Empty(Directory.GetFileSystemEntries(Work + "/data-blocked"));
        }

        [Fact]
        public void With_the_opt_in_the_published_build_records_a_session()
        {
            var files = Directory.GetFiles(Work + "/data-allowed").OrderBy(n => n, StringComparer.Ordinal).ToArray();
            Assert.Equal(3, files.Length);
            var file = Assert.Single(files, n => n.EndsWith(".perf-capture.json", StringComparison.Ordinal));
            Assert.Single(files, n => n.EndsWith(UiContrast.Suffix, StringComparison.Ordinal));
            var layout = (Obj)Model.FromJson(Env.Read(Assert.Single(files, n => n.EndsWith(LayoutStress.Suffix, StringComparison.Ordinal)))).Value;
            var viewport = (Obj)((Obj)((List<object>)layout["layouts"])[0])["viewport"];
            Assert.Equal(new[] { 320L, 180L }, new[] { (long)viewport["width"], (long)viewport["height"] });
            var model = (Obj)Model.FromJson(Env.Read(file)).Value;
            Assert.Equal(Exporter + Env.Read(Env.Repo + "/VERSION").Trim(), (string)model[Check.ExporterMember]);
            Assert.True(((List<object>)model["frames"]).Count > 0);
            model.Remove("format");
            model.Remove("formatVersion");
            Assert.Empty(PerformanceBudget.Validate(model));
        }
    }
}
