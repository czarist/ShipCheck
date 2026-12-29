using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Text.RegularExpressions;
using Xunit;

namespace ShipCheck.Exporters.Tests
{
    /// <summary>
    /// The security source scan of docs/exporters.md 15.7 over src/ and tool/: no network, no process start, no
    /// reflection or dynamic load, no code evaluation. The one allowed use of `Process` is
    /// `Process.GetCurrentProcess`, for the counters. The linked Core has its own scan in the Unity tests.
    /// It is a search in the text, not a parser, so it is a guard against a mistake and not against intent: a process kept
    /// in a variable is caught only when it is killed, and a name built or reached another way passes.
    /// </summary>
    public class SourceScanTests
    {
        private static readonly string Xna = Env.Repo + "/exporters/xna";

        private static readonly string[] Forbidden =
        {
            @"System\.Net\b", @"\bHttpClient\b", @"\bWebClient\b", @"\bSocket\b", @"\bTcpClient\b", @"\bUdpClient\b",
            @"\bProcess\.(?!GetCurrentProcess\b)\w+", @"\bnew\s+Process\b", @"\bProcessStartInfo\b", @"\busing\s+static\s+System\.Diagnostics",
            @"\busing\s+\w+\s*=\s*(global::)?System\.Diagnostics\.Process\b",
            @"\bGetCurrentProcess\(\)\s*\??\.\s*(?!(Threads|HandleCount|Refresh)\b)\w+", @"\.\s*Kill\s*\(", @"\bGetMethods?\s*\(",
            @"\bAssembly\.(Load|LoadFrom|LoadFile|UnsafeLoadFrom)\b", @"\bAssemblyLoadContext\b", @"\bActivator\b", @"\bType\.GetType\b",
            @"\bSystem\.Reflection\b", @"\bDllImport\b", @"\bLibraryImport\b", @"\bNativeLibrary\b", @"\bCSharpScript\b", @"\bCodeDom\b",
        };

        private static List<string> Scan(string folder)
        {
            var found = new List<string>();
            foreach (var path in Directory.GetFiles(folder, "*.cs", SearchOption.AllDirectories))
            {
                var text = File.ReadAllText(path);
                found.AddRange(Forbidden.Where(rule => Regex.IsMatch(text, rule)).Select(rule => path + " matches " + rule));
            }
            return found;
        }

        [Theory]
        [InlineData("src")]
        [InlineData("tool")]
        public void The_sources_pass_the_scan(string folder)
        {
            Assert.NotEmpty(Directory.GetFiles(Xna + "/" + folder, "*.cs", SearchOption.AllDirectories));
            Assert.Empty(Scan(Xna + "/" + folder));
        }

        [Theory]
        [InlineData("using System.Net.Http;")]
        [InlineData("var client = new HttpClient();")]
        [InlineData("Process.Start(path);")]
        [InlineData("var p = new Process();")]
        [InlineData("var info = new ProcessStartInfo(path);")]
        [InlineData("using static System.Diagnostics.Process;")]
        [InlineData("using P = System.Diagnostics.Process;")]
        [InlineData("Process.GetCurrentProcess().CloseMainWindow();")]
        [InlineData("process.Kill();")]
        [InlineData("type.GetMethod(name).Invoke(null, null);")]
        [InlineData("Assembly.LoadFrom(path);")]
        [InlineData("Activator.CreateInstance(type);")]
        [InlineData("[DllImport(\"libc\")]")]
        [InlineData("NativeLibrary.Load(path);")]
        public void The_scan_is_red_on_a_planted_line(string line)
        {
            var folder = Env.Scratch("scan");
            File.WriteAllText(folder + "/Planted.cs", "class Planted { }\n" + line + "\n");
            Assert.NotEmpty(Scan(folder));
            Directory.Delete(folder, true);
        }

        [Fact]
        public void The_scan_allows_reading_the_counters_of_the_current_process()
        {
            var folder = Env.Scratch("scan-counters");
            File.WriteAllText(folder + "/Counters.cs", "using System.Diagnostics;\nvar threads = Process.GetCurrentProcess().Threads.Count;\nvar memory = System.Environment.WorkingSet;\n");
            Assert.Empty(Scan(folder));
            Directory.Delete(folder, true);
        }
    }
}
