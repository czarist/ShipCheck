using System;
using System.IO;
using System.Linq;
using System.Reflection;
using ShipCheck.Exporters.Core;
using Xunit;

namespace ShipCheck.Exporters.Tests
{
    /// <summary>
    /// What the Core must never contain (docs/exporters.md section 7, DECISIONS.md #54): no network, no process, no
    /// engine, no wall clock. A source scan, because the Core is compiled without the engine on purpose.
    /// </summary>
    public class SecurityTests
    {
        private static readonly string Core = Env.Repo + "/exporters/unity/Packages/com.shipcheck.exporter/Core";

        private static string[] Sources()
        {
            return Directory.GetFiles(Core, "*.cs", SearchOption.AllDirectories);
        }

        [Fact]
        public void The_core_sources_exist()
        {
            Assert.True(Sources().Length >= 25, "sources found: " + Sources().Length);
        }

        [Theory]
        [InlineData("System.Net")]
        [InlineData("HttpClient")]
        [InlineData("WebClient")]
        [InlineData("UnityWebRequest")]
        [InlineData("Socket")]
        [InlineData("Process.Start")]
        [InlineData("System.Diagnostics.Process")]
        [InlineData("UnityEngine")]
        [InlineData("UnityEditor")]
        [InlineData("DateTime")]
        [InlineData("Stopwatch")]
        [InlineData("Environment.TickCount")]
        [InlineData("Assembly.Load")]
        [InlineData("DllImport")]
        public void The_core_never_names(string forbidden)
        {
            foreach (var path in Sources())
            {
                var text = File.ReadAllText(path);
                Assert.False(text.Contains(forbidden), path + " names " + forbidden);
            }
        }

        [Fact]
        public void The_core_assembly_targets_netstandard_2_1_which_unity_reads()
        {
            var assembly = typeof(Exporter).Assembly;
            var target = assembly.GetCustomAttributes<System.Runtime.Versioning.TargetFrameworkAttribute>().Single();
            Assert.Equal(".NETStandard,Version=v2.1", target.FrameworkName);
        }

        [Fact]
        public void The_core_references_nothing_but_the_base_library()
        {
            var names = typeof(Exporter).Assembly.GetReferencedAssemblies().Select(a => a.Name).ToArray();
            Assert.All(names, n => Assert.True(n == "netstandard" || n.StartsWith("System."), n));
            Assert.DoesNotContain(names, n => n.Contains("Unity") || n.Contains("Newtonsoft"));
        }


        [Fact]
        public void Every_conformance_vector_goes_through_the_public_entry_point_to_the_pinned_bytes()
        {
            var vectors = (System.Collections.Generic.List<object>)Vectors.Index()["vectors"];
            var written = 0;
            foreach (Obj vector in vectors)
            {
                if ((string)vector["compare"] != "bytes") continue;
                var id = (string)vector["format"];
                var model = Vectors.LoadJson(Env.Conformance + "/" + (string)vector["model"]);
                var folder = Env.Scratch("acceptance");
                var result = Exporter.Write(id, model, folder, "v");
                Assert.True(result.Ok, (string)vector["model"]);
                Assert.Equal(Env.ReadBytes(Env.Conformance + "/" + (string)vector["expected"]), File.ReadAllBytes(result.Path));
                Assert.Empty(Directory.GetFiles(folder, "*.partial"));
                Directory.Delete(folder, true);
                written++;
            }
            Assert.Equal(13, written);
        }
    }
}
