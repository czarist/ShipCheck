using System;
using System.Collections.Generic;
using System.IO;
using System.IO.Compression;
using System.Linq;
using System.Text;
using System.Text.RegularExpressions;

/// <summary>
/// The MonoGame and FNA exporter package (E51, E52, docs/exporters.md 15.7), `make -C exporters package-monogame`:
///
///     Package pack &lt;repository&gt; &lt;output folder&gt; [version]
///     Package unpack &lt;zip&gt; &lt;new folder&gt;        (used by level 5; the image has no unzip)
///
/// `pack` writes `shipcheck-monogame-&lt;version&gt;.zip`, source only, with one folder `shipcheck/`: the two library projects
/// (MonoGame and FNA) and their sources, a copy of the Unity package's engine-free Core (the repository keeps one, linked in place), the manifest
/// tool, the Directory.Build.props that keeps a game's own build settings out, LICENSE and README. No NuGet lock file
/// (the game resolves its own packages), no tests, fixture, build output, binary or framework file. The version is the
/// argument or, without one, the VERSION file, and the Core must already carry it (`make version`). Deterministic: entries
/// sorted by name, one fixed time and fixed permissions. A link or a file of another kind in a packed folder is refused,
/// and a refusal leaves nothing behind.
/// </summary>
public static class Program
{
    private const string Label = "MonoGame 3.8.6.1 DesktopGL and FNA 26.12 tested in CI on Linux x86_64, headless, on .NET 8 and 11 runtimes; Windows, macOS, a real GPU, audio device or gamepad and other versions not tested";
    private const string Folder = "shipcheck/";
    private const string Xna = "exporters/xna";
    private const string Core = "exporters/unity/Packages/com.shipcheck.exporter/Core";

    private sealed class Refused : Exception
    {
        public Refused(string text) : base(text) { }
    }

    public static int Main(string[] args)
    {
        try
        {
            if (args.Length == 3 && args[0] == "unpack")
            {
                if (Directory.Exists(args[2])) throw new Refused(args[2] + " already exists");
                ZipFile.ExtractToDirectory(args[1], args[2]);
                return 0;
            }
            if ((args.Length == 3 || args.Length == 4) && args[0] == "pack")
            {
                Pack(args[1], args[2], args.Length == 4 ? args[3] : "");
                return 0;
            }
            Console.Error.WriteLine("usage: Package pack <repository> <output folder> [version] | Package unpack <zip> <new folder>");
            return 2;
        }
        catch (Exception e) when (e is Refused || e is IOException || e is UnauthorizedAccessException || e is DecoderFallbackException)
        {
            Console.Error.WriteLine("package-monogame: " + e.Message);
            return 1;
        }
    }

    private static void Pack(string repo, string output, string version)
    {
        if (version == "") version = Text(repo + "/VERSION").Trim();
        if (!Regex.IsMatch(version, @"\A(0|[1-9][0-9]*)(\.(0|[1-9][0-9]*)){3}\z")) throw new Refused("'" + version + "' is not MAJOR.MINOR.PATCH.BUILD");
        if (!Text(repo + "/" + Core + "/Version.cs").Contains("\"" + version + "\"")) throw new Refused("Core/Version.cs does not say " + version + "; run make version at the repository root");
        var readme = Text(repo + "/" + Xna + "/README.md");
        if (!readme.Substring(0, Math.Min(1500, readme.Length)).Replace("\r", "").Replace('\n', ' ').Contains(Label)) throw new Refused("the README does not carry the label in its first lines: " + Label);

        var files = new SortedDictionary<string, byte[]>(StringComparer.Ordinal);
        foreach (var name in new[] { "ShipCheck.MonoGame.csproj", "ShipCheck.FNA.csproj", "Directory.Build.props", "README.md", "tool/ShipCheck.Manifest.csproj", "tool/ManifestTool.cs" })
        {
            files[Folder + name] = Read(repo + "/" + Xna + "/" + name);
        }
        files[Folder + "LICENSE"] = Read(repo + "/LICENSE");
        Sources(files, repo + "/" + Xna + "/src", Folder + "src/");
        Sources(files, repo + "/" + Core, Folder + "Core/");

        var target = Path.Combine(output, "shipcheck-monogame-" + version + ".zip");
        var partial = Path.Combine(output, "shipcheck-monogame-" + Guid.NewGuid().ToString("N") + ".partial");
        try
        {
            using (var stream = new FileStream(partial, FileMode.CreateNew))
            using (var archive = new ZipArchive(stream, ZipArchiveMode.Create))
            {
                foreach (var file in files)
                {
                    var entry = archive.CreateEntry(file.Key, CompressionLevel.SmallestSize);
                    entry.LastWriteTime = new DateTimeOffset(1980, 1, 1, 0, 0, 0, TimeSpan.Zero);
                    entry.ExternalAttributes = Convert.ToInt32("100644", 8) << 16;
                    using (var to = entry.Open()) to.Write(file.Value, 0, file.Value.Length);
                }
            }
            File.Move(partial, target, true);
        }
        finally
        {
            File.Delete(partial);
        }
        Console.WriteLine("package-monogame: wrote " + target + " (" + new FileInfo(target).Length + " bytes, " + files.Count + " files)");
    }

    /// <summary>Every .cs file below `folder`; a .meta file of Unity is left out, anything else is refused.</summary>
    private static void Sources(IDictionary<string, byte[]> files, string folder, string prefix)
    {
        var found = 0;
        foreach (var info in new DirectoryInfo(folder).EnumerateFileSystemInfos().OrderBy(i => i.Name, StringComparer.Ordinal))
        {
            if (info.LinkTarget != null) throw new Refused("a link is not shipped: " + info.FullName);
            if (info is DirectoryInfo)
            {
                if (info.Name == "bin" || info.Name == "obj" || info.Name.StartsWith(".", StringComparison.Ordinal)) throw new Refused("a folder that is not shipped: " + info.FullName);
                Sources(files, info.FullName, prefix + info.Name + "/");
            }
            else if (info.Name.EndsWith(".cs", StringComparison.Ordinal)) files[prefix + info.Name] = Read(info.FullName);
            else if (!info.Name.EndsWith(".meta", StringComparison.Ordinal) && !info.Name.EndsWith(".asmdef", StringComparison.Ordinal)) throw new Refused("a file that is not shipped: " + info.FullName);
            found++;
        }
        if (found == 0) throw new Refused("nothing to ship in " + folder);
    }

    /// <summary>The bytes of a regular file that is not a link and is UTF-8 text.</summary>
    private static byte[] Read(string path)
    {
        var info = new FileInfo(path);
        if (!info.Exists || info.LinkTarget != null) throw new Refused(path + " is missing or is a link");
        var bytes = File.ReadAllBytes(path);
        new UTF8Encoding(false, true).GetString(bytes);
        return bytes;
    }

    private static string Text(string path) { return new UTF8Encoding(false).GetString(Read(path)); }
}
