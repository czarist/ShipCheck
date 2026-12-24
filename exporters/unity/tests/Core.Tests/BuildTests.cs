using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Text;
using ShipCheck.Exporters.Core;
using ShipCheck.Exporters.Core.Build;
using ShipCheck.Exporters.Core.Formats;
using Xunit;

namespace ShipCheck.Exporters.Tests
{
    /// <summary>
    /// The build manifest exporter core (docs/exporters.md 3.1), the same cases as the Godot core: the walk, the
    /// hashes, the rules, the references, the limits, the labels, the refusals, and the sample of docs/manifest.md 8.2
    /// built from the Starfall build folder and compared as parsed content.
    /// </summary>
    public class BuildTests
    {
        private static List<object> L(params object[] items) { return new List<object>(items); }

        private static void Put(string root, string relative, string content = "")
        {
            var path = root + "/" + relative;
            Directory.CreateDirectory(Path.GetDirectoryName(path));
            File.WriteAllBytes(path, Encoding.UTF8.GetBytes(content));
        }

        /// <summary>`sha256sum` of a file, run in the container: the independent value that the streaming hash must equal.</summary>
        private static string Sha256Sum(string path)
        {
            var start = new ProcessStartInfo("sha256sum", "\"" + path + "\"") { RedirectStandardOutput = true, UseShellExecute = false };
            using (var process = Process.Start(start))
            {
                var output = process.StandardOutput.ReadToEnd();
                process.WaitForExit();
                return output.Split(' ')[0];
            }
        }

        private static string[] Names(string folder)
        {
            var names = Directory.GetFileSystemEntries(folder).Select(Path.GetFileName).ToArray();
            Array.Sort(names, StringComparer.Ordinal);
            return names;
        }

        private static List<string> Paths(BuildResult result)
        {
            return ((List<object>)result.Model["files"]).Select(f => (string)((Obj)f)["path"]).ToList();
        }

        private static Obj Code(string code) { return new Obj().Set("code", code); }

        private static void SameProblems(BuildResult result, params Obj[] expected)
        {
            Assert.True(Deep.Equal(new List<object>(expected), new List<object>(result.Problems)), "problems: " + string.Join("; ", result.Problems.Select(p => string.Join(",", p.Select(x => x.Key + "=" + Text.Str(x.Value))))));
        }

        // ------------------------------------------------------------------------------------------------ the sample

        private static void Starfall(string root)
        {
            Put(root, "Starfall.exe", "MZ-starfall-executable\n");
            Put(root, "Starfall_Data/level0", "level0 needs textures/hero.png audio/theme.ogg audio/sfx_jump.ogg shaders/lit.shader\n");
            Put(root, "Starfall_Data/textures/hero.png", "PNG-hero-sprite-v1\n");
            Put(root, "Starfall_Data/audio/theme.ogg", "OGG-theme-music\n");
            Put(root, "Starfall_Data/audio/sfx_jump.ogg", "OGG-jump\n");
            Put(root, "Starfall_Data/shaders/lit.shader", "shader-lit\n");
            Put(root, "Starfall_Data/credits.txt", "Thanks for playing\n");
            Put(root, "Starfall_Data/Logs/player.log", "a log the game writes at run time\n");
        }

        private static Obj StarfallConfig(string root)
        {
            Func<string, string, Obj> rule = (m, g) => new Obj().Set("match", m).Set("group", g);
            return new Obj().Set("root", root)
                .Set("build", new Obj().Set("name", "Starfall").Set("version", "0.3.1").Set("platform", "windows-x64"))
                .Set("unexpected_report", true).Set("ignore", L("Starfall_Data/Logs"))
                .Set("rules", L(rule("Starfall.exe", "executable").Set("critical", true), rule("Starfall_Data/level0", "data"), rule("Starfall_Data/textures", "graphics"),
                    rule("Starfall_Data/audio", "audio"), rule("Starfall_Data/shaders", "shaders"), rule("Starfall_Data/credits.txt", "data").Set("required", false)))
                .Set("references", L(new Obj().Set("match", "Starfall_Data/level0").Set("paths", L("Starfall_Data/textures/hero.png", "Starfall_Data/audio/theme.ogg", "Starfall_Data/audio/sfx_jump.ogg", "Starfall_Data/shaders/lit.shader"))));
        }

        [Fact]
        public void The_starfall_build_gives_the_manifest_of_section_8_2()
        {
            var root = Env.Scratch("starfall");
            Starfall(root);
            var result = Builder.Write(StarfallConfig(root));
            Assert.Empty(result.Problems);
            Assert.True(result.Ok);
            Assert.Equal(root + "/shipcheck.manifest.json", result.Path);
            var written = (Obj)Model.FromJson(File.ReadAllText(result.Path)).Value;
            var expected = (Obj)Vectors.LoadJson(Env.Conformance + "/manifest/starfall.expected.json");
            Assert.Equal(Exporter.Signature(), written["x-exporter"]);
            written.Remove("x-exporter");
            // The sample lists its files in the order of the table, the exporter in the ordinal order of the paths.
            var sampleFiles = ((List<object>)expected["files"]).Cast<Obj>().OrderBy(f => (string)f["path"], StringComparer.Ordinal).ToList<object>();
            expected["files"] = sampleFiles;
            Assert.Equal(sampleFiles.Select(f => (string)((Obj)f)["path"]), ((List<object>)written["files"]).Select(f => (string)((Obj)f)["path"]));
            Assert.True(Deep.Equal(expected, written), "the parsed content of the sample");
            Assert.True(Deep.Equal(new Obj().Set("walked", 8L).Set("listed", 7L).Set("ignored", 1L).Set("unlisted", 0L).Set("bytes", 23L + 85 + 19 + 16 + 9 + 11 + 19), result.Summary));
            Assert.Empty(result.Notes);
            Assert.Empty(Manifest.Validate(Model.FromJson(File.ReadAllText(result.Path)).Value));
            var bytes = File.ReadAllBytes(result.Path);
            Assert.Equal(Exporter.Encode("manifest", result.Model).Bytes, bytes);
            Assert.Equal((byte)10, bytes[bytes.Length - 1]);
            Assert.DoesNotContain((byte)13, bytes);
            Directory.Delete(root, true);
        }

        [Fact]
        public void Every_hash_equals_sha256sum_and_a_file_over_the_read_chunk_is_streamed()
        {
            var root = Env.Scratch("hash");
            Put(root, "small.txt", "hello\n");
            Put(root, "empty.bin", "");
            var big = new byte[1048576 + 5000];
            for (var i = 0; i < big.Length; i++) big[i] = (byte)((i * 31 + i / 251) % 256);
            Directory.CreateDirectory(root + "/Data");
            File.WriteAllBytes(root + "/Data/big.bin", big);
            foreach (var chunk in new[] { 1048576, 1000, 7 })
            {
                var built = Builder.Build(new Obj().Set("root", root).Set("chunk", (long)chunk));
                Assert.Empty(built.Problems);
                var files = ((List<object>)built.Model["files"]).Cast<Obj>().ToList();
                Assert.Equal(3, files.Count);
                foreach (var file in files)
                {
                    Assert.Equal(Sha256Sum(root + "/" + (string)file["path"]), (string)file["sha256"]);
                    Assert.Equal(new FileInfo(root + "/" + (string)file["path"]).Length, (long)file["size"]);
                }
            }
            Directory.Delete(root, true);
        }

        [Fact]
        public void The_run_is_deterministic_sorted_by_code_point_and_holds_no_path_or_time()
        {
            var names = new[] { "alpha.txt", "Zed.txt", "é.txt", "Data/b.bin", "Data/B.bin", "Data/a/z.bin", "a-b/c", "a/b", "\U0001F600.txt", "～.txt" };
            var one = Env.Scratch("det");
            var two = Env.Scratch("det");
            foreach (var name in names) Put(one, name, name + "\n");
            foreach (var name in names.Reverse()) Put(two, name, name + "\n");
            Func<string, Obj> config = r => new Obj().Set("root", r).Set("build", new Obj().Set("name", "Det").Set("version", "1"));
            var first = Builder.Write(config(one));
            var second = Builder.Write(config(two));
            Assert.Equal(File.ReadAllBytes(first.Path), File.ReadAllBytes(second.Path));
            var listed = Paths(first);
            Assert.Equal("Data/B.bin", listed[0]);
            Assert.Equal("\U0001F600.txt", listed[listed.Count - 1]);
            Assert.Equal("～.txt", listed[listed.Count - 2]);
            var text = File.ReadAllText(first.Path);
            Assert.DoesNotContain(one, text);
            Assert.DoesNotMatch("20[0-9]{2}-[0-9]{2}-[0-9]{2}", text);
        }

        [Fact]
        public void The_walk_lists_hidden_files_skips_the_manifest_and_what_ignore_covers()
        {
            var root = Env.Scratch("walk");
            Put(root, ".hidden", "h\n");
            Put(root, ".cache/entry", "c\n");
            Put(root, "shipcheck.manifest.json", "{}\n");
            Put(root, "sub/shipcheck.manifest.json", "{}\n");
            Put(root, "Logs/a.log", "l\n");
            Put(root, "Logs/deep/b.log", "l\n");
            Put(root, "Logs.txt", "not a log folder\n");
            Put(root, "keep.bin", "k\n");
            Directory.CreateDirectory(root + "/empty-folder");
            var built = Builder.Build(new Obj().Set("root", root).Set("ignore", L("Logs")));
            Assert.Empty(built.Problems);
            Assert.Equal(new[] { ".cache/entry", ".hidden", "Logs.txt", "keep.bin", "sub/shipcheck.manifest.json" }, Paths(built));
            Assert.Equal(2L, built.Summary["ignored"]);
            Assert.Equal(7L, built.Summary["walked"]);
            Assert.True(Deep.Equal(new Obj().Set("report", false).Set("ignore", L("Logs")), built.Model["unexpected"]));
        }

        [Fact]
        public void Unexpected_is_left_out_by_default_and_report_is_written_when_asked()
        {
            var root = Env.Scratch("unexpected");
            Put(root, "a", "a\n");
            Assert.False(Builder.Build(new Obj().Set("root", root)).Model.Has("unexpected"));
            Assert.False(Builder.Build(new Obj().Set("root", root).Set("unexpected_report", false)).Model.Has("unexpected"));
            Assert.True(Deep.Equal(new Obj().Set("report", true), Builder.Build(new Obj().Set("root", root).Set("unexpected_report", true)).Model["unexpected"]));
        }

        [Fact]
        public void Rules_apply_in_order_and_the_formats_defaults_are_left_out()
        {
            var root = Env.Scratch("rules");
            foreach (var name in new[] { "Game.exe", "data/a.pck", "data/b.pck", "data/opt/c.pck", "readme.txt" }) Put(root, name, name);
            var rules = L(new Obj().Set("match", "data").Set("group", "data"), new Obj().Set("match", "**/*.pck").Set("critical", true),
                new Obj().Set("match", "data/opt").Set("required", false).Set("critical", false),
                new Obj().Set("match", "Game.exe").Set("group", "default").Set("required", true), new Obj().Set("match", "nothing/*"));
            var built = Builder.Build(new Obj().Set("root", root).Set("rules", rules));
            Assert.Empty(built.Problems);
            var files = ((List<object>)built.Model["files"]).Cast<Obj>().ToDictionary(f => (string)f["path"]);
            Assert.Equal(3, files["Game.exe"].Count);
            Assert.Equal("data", files["data/a.pck"]["group"]);
            Assert.Equal(true, files["data/a.pck"]["critical"]);
            Assert.Equal(false, files["data/opt/c.pck"]["required"]);
            Assert.False(files["data/opt/c.pck"].Has("critical"));
            Assert.False(files["readme.txt"].Has("group"));
            Assert.True(Deep.Equal(L(new Obj().Set("code", "exporter.pattern_unmatched").Set("count", 1L).Set("pattern", "nothing/*")), new List<object>(built.Notes)));
        }

        [Fact]
        public void A_reference_must_exist_in_the_build_folder_and_a_missing_one_refuses_everything()
        {
            var root = Env.Scratch("refs");
            Put(root, "level0", "l\n");
            Put(root, "other", "o\n");
            Put(root, "tex/hero.png", "h\n");
            var config = new Obj().Set("root", root).Set("references", L(new Obj().Set("match", "level0").Set("paths", L("tex/hero.png", "tex/gone.png", "tex/Hero.png")),
                new Obj().Set("match", "other").Set("paths", L("audio/gone.ogg"))));
            var result = Builder.Write(config);
            Assert.False(result.Ok);
            SameProblems(result, Code("exporter.reference_missing").Set("file", "level0").Set("target", "tex/gone.png").Set("count", 3L));
            Assert.Equal(new[] { "level0", "other", "tex" }, Names(root));
            Assert.Equal("", result.Path);
        }

        [Fact]
        public void A_reference_is_checked_against_the_folder_not_against_the_list_written()
        {
            var root = Env.Scratch("refs-folder");
            Put(root, "main.pck", "p\n");
            Put(root, "Logs/trace.log", "t\n");
            Put(root, "extra/notlisted.dat", "n\n");
            var result = Builder.Build(new Obj().Set("root", root).Set("ignore", L("Logs")).Set("list", L("main.pck"))
                .Set("references", L(new Obj().Set("match", "main.pck").Set("paths", L("Logs/trace.log", "extra/notlisted.dat", "shipcheck.manifest.json")))));
            Assert.Empty(result.Problems);
            var files = (List<object>)result.Model["files"];
            Assert.Single(files);
            Assert.True(Deep.Equal(L("Logs/trace.log", "extra/notlisted.dat", "shipcheck.manifest.json"), ((Obj)files[0])["references"]));
            Assert.Equal(1L, result.Summary["unlisted"]);
        }

        [Fact]
        public void Over_the_file_limit_with_nothing_named_is_refused_and_a_named_subset_is_listed()
        {
            var root = Env.Scratch("limit");
            for (var i = 0; i < 5; i++) Put(root, "data/f" + i + ".bin", i.ToString());
            Put(root, "Game.exe", "x");
            var refused = Builder.Write(new Obj().Set("root", root).Set("max_files", 4L));
            SameProblems(refused, Code("exporter.limit_files").Set("limit", 4L));
            Assert.Equal(new[] { "Game.exe", "data" }, Names(root));
            var subset = Builder.Write(new Obj().Set("root", root).Set("max_files", 4L).Set("list", L("Game.exe", "data/f1.bin", "data/f3.*", "no/such")));
            Assert.Empty(subset.Problems);
            Assert.Equal(new[] { "Game.exe", "data/f1.bin", "data/f3.bin" }, Paths(subset));
            Assert.True(Deep.Equal(new Obj().Set("walked", 6L).Set("listed", 3L).Set("ignored", 0L).Set("unlisted", 3L).Set("bytes", 3L), subset.Summary));
            Assert.True(Deep.Equal(L(new Obj().Set("code", "exporter.pattern_unmatched").Set("count", 1L).Set("pattern", "no/such")), new List<object>(subset.Notes)));
            SameProblems(Builder.Build(new Obj().Set("root", root).Set("max_files", 4L).Set("list", L("data"))), Code("exporter.limit_files").Set("limit", 4L));
            SameProblems(Builder.Build(new Obj().Set("root", root).Set("list", L("Game.exe")).Set("unexpected_report", true)), Code("exporter.config_invalid").Set("key", "unexpected_report"));
            SameProblems(Builder.Build(new Obj().Set("root", root).Set("max_files", 100001L)), Code("exporter.config_invalid").Set("key", "max_files"));
        }

        [Fact]
        public void More_references_than_the_format_allows_stop_before_the_memory_is_spent()
        {
            var root = Env.Scratch("many-refs");
            for (var i = 0; i < 501; i++) Put(root, "f" + i.ToString("D3"), "");
            var targets = new List<object>();
            for (var i = 0; i < 1000; i++) targets.Add("t" + i);
            var result = Builder.Build(new Obj().Set("root", root).Set("references", L(new Obj().Set("match", "f*").Set("paths", targets))));
            SameProblems(result, Code("exporter.model_invalid").Set("problem", "too_many_items").Set("pointer", "/files/500/references"));
        }

        [Fact]
        public void Labels_are_cleaned_and_cut_and_an_empty_or_invalid_one_is_left_out()
        {
            var root = Env.Scratch("labels");
            Put(root, "a", "a");
            var built = Builder.Build(new Obj().Set("root", root).Set("build", new Obj().Set("name", "Star\tfall\n" + new string('N', 130))
                .Set("version", string.Concat(Enumerable.Repeat("1.0", 30))).Set("platform", "Windows x64")));
            Assert.Empty(built.Problems);
            var build = (Obj)built.Model["build"];
            Assert.Equal(120, ((string)build["name"]).Length);
            Assert.DoesNotContain("\t", (string)build["name"]);
            Assert.Equal(64, ((string)build["version"]).Length);
            Assert.False(build.Has("platform"));
            Assert.True(Deep.Equal(L(new Obj().Set("code", "exporter.platform_omitted").Set("count", 1L).Set("platform", "Windows x64")), new List<object>(built.Notes)));
            var bare = Builder.Build(new Obj().Set("root", root).Set("build", new Obj().Set("name", "\t\n").Set("version", "").Set("platform", "")));
            Assert.False(bare.Model.Has("build"));
            Assert.True(Deep.Equal(new Obj().Set("platform", "linux-x64"), Builder.Build(new Obj().Set("root", root).Set("build", new Obj().Set("platform", "linux-x64"))).Model["build"]));
            Assert.False(Builder.Build(new Obj().Set("root", root).Set("signature", "")).Model.Has("x-exporter"));
            Assert.Equal("mine 1", Builder.Build(new Obj().Set("root", root).Set("signature", "mine 1")).Model["x-exporter"]);
            Assert.Equal(Exporter.Signature(), Builder.Build(new Obj().Set("root", root)).Model["x-exporter"]);
        }

        [Fact]
        public void A_file_that_cannot_be_read_refuses_and_says_which()
        {
            var root = Env.Scratch("unreadable");
            Put(root, "a.bin", "a");
            Put(root, "b.bin", "b");
            Put(root, "locked/c.bin", "c");
            File.SetUnixFileMode(root + "/b.bin", UnixFileMode.None);
            var result = Builder.Write(new Obj().Set("root", root));
            SameProblems(result, Code("exporter.file_unreadable").Set("path", "b.bin"));
            Assert.Equal(new[] { "a.bin", "b.bin", "locked" }, Names(root));
            File.SetUnixFileMode(root + "/b.bin", UnixFileMode.UserRead | UnixFileMode.UserWrite);
            File.SetUnixFileMode(root + "/locked", UnixFileMode.None);
            SameProblems(Builder.Build(new Obj().Set("root", root)), Code("exporter.file_unreadable").Set("path", "locked"));
            File.SetUnixFileMode(root + "/locked", UnixFileMode.UserRead | UnixFileMode.UserWrite | UnixFileMode.UserExecute);
        }

        [Fact]
        public void A_path_that_cannot_be_listed_is_refused_never_rewritten()
        {
            var root = Env.Scratch("paths");
            Put(root, "fine.bin", "f");
            File.WriteAllText(root + "/bad\nname", "");
            SameProblems(Builder.Build(new Obj().Set("root", root)), Code("exporter.path_invalid").Set("path", "bad\nname"));
            SameProblems(Builder.Build(new Obj().Set("root", root).Set("ignore", L("bad\nname"))), Code("exporter.config_invalid").Set("key", "ignore"));
            var deep = Env.Scratch("deep");
            var folder = deep;
            for (var i = 0; i < 6; i++) folder += "/" + new string('d', 200);
            Directory.CreateDirectory(folder);
            Put(folder, "f", "f");
            Assert.Equal("exporter.path_invalid", Builder.Build(new Obj().Set("root", deep)).Problems[0]["code"]);
            Assert.Empty(Builder.Build(new Obj().Set("root", deep).Set("ignore", L(new string('d', 200)))).Problems);
        }

        [Fact]
        public void Links_are_not_followed_and_not_listed()
        {
            var root = Env.Scratch("links");
            Put(root, "real/file.bin", "r");
            File.CreateSymbolicLink(root + "/link-to-file", root + "/real/file.bin");
            File.CreateSymbolicLink(root + "/real/loop", root);
            var built = Builder.Build(new Obj().Set("root", root));
            Assert.Empty(built.Problems);
            Assert.Equal(new[] { "real/file.bin" }, Paths(built));
            Assert.Single(built.Notes);
            Assert.Equal("exporter.link_skipped", built.Notes[0]["code"]);
            Assert.Equal(2L, built.Notes[0]["count"]);
        }

        [Fact]
        public void A_unix_socket_in_the_build_is_refused_by_name_and_never_hangs()
        {
            // E25. No FIFO here: opening one blocks, and the Unity walk cannot tell it from an empty file (docs/exporters.md 6.4).
            if (!System.Runtime.InteropServices.RuntimeInformation.IsOSPlatform(System.Runtime.InteropServices.OSPlatform.Linux)) return;
            var root = Env.Scratch("socket");
            Put(root, "a.bin", "a");
            using (var socket = new System.Net.Sockets.Socket(System.Net.Sockets.AddressFamily.Unix, System.Net.Sockets.SocketType.Stream, System.Net.Sockets.ProtocolType.Unspecified))
            {
                socket.Bind(new System.Net.Sockets.UnixDomainSocketEndPoint(root + "/sub.sock"));
                var task = System.Threading.Tasks.Task.Run(() => Builder.Build(new Obj().Set("root", root)));
                Assert.True(task.Wait(30000), "the walk ended");
                SameProblems(task.Result, Code("exporter.file_unreadable").Set("path", "sub.sock"));
            }
        }

        [Fact]
        public void A_build_folder_that_is_missing_or_a_config_that_is_wrong_is_refused()
        {
            var root = Env.Scratch("config");
            Put(root, "a", "a");
            var missing = Path.GetTempPath() + "no-such-folder-shipcheck";
            SameProblems(Builder.Build(new Obj().Set("root", missing)), Code("exporter.build_folder_missing").Set("folder", missing));
            Func<Obj> good = () => new Obj().Set("root", root);
            Func<string, object, Obj> with = (key, value) => good().Set(key, value);
            Func<string, Obj> rule = m => new Obj().Set("match", m);
            var many = new List<object>();
            for (var i = 0; i < 1001; i++) many.Add("a");
            var wrong = new List<Tuple<string, Obj>>
            {
                Tuple.Create("root", new Obj().Set("root", L(new Obj().Set("root", 5L)))),
                Tuple.Create("root", new Obj().Set("root", "relative/folder")),
                Tuple.Create("root", new Obj()),
                Tuple.Create("unknown", good().Set("unknown", 1L)),
                Tuple.Create("build", with("build", new Obj().Set("name", 5L))), Tuple.Create("build", with("build", new Obj().Set("colour", "x"))), Tuple.Create("build", with("build", "x")),
                Tuple.Create("rules", with("rules", "x")), Tuple.Create("rules", with("rules", L(5L))), Tuple.Create("rules", with("rules", L(new Obj().Set("group", "x")))),
                Tuple.Create("rules", with("rules", L(rule("../x")))), Tuple.Create("rules", with("rules", L(rule("a").Set("group", "Upper")))),
                Tuple.Create("rules", with("rules", L(rule("a").Set("group", 5L)))), Tuple.Create("rules", with("rules", L(rule("a").Set("critical", 1L)))),
                Tuple.Create("rules", with("rules", L(rule("a").Set("required", "no")))), Tuple.Create("rules", with("rules", L(rule("a").Set("other", 1L)))),
                Tuple.Create("rules", with("rules", L(rule("a\\b")))),
                Tuple.Create("list", with("list", L("a", "/abs"))), Tuple.Create("list", with("list", L(5L))), Tuple.Create("list", with("list", L("a//b"))), Tuple.Create("list", with("list", many)),
                Tuple.Create("ignore", with("ignore", L("a/"))), Tuple.Create("ignore", with("ignore", L(""))), Tuple.Create("ignore", with("ignore", L(3L))),
                Tuple.Create("references", with("references", L(rule("a")))), Tuple.Create("references", with("references", L(rule("a").Set("paths", L())))),
                Tuple.Create("references", with("references", L(rule("a").Set("paths", L("../x"))))), Tuple.Create("references", with("references", L(rule("a").Set("paths", L(1L))))),
                Tuple.Create("references", with("references", L(rule("a").Set("paths", "x")))), Tuple.Create("references", with("references", L("a"))),
                Tuple.Create("unexpected_report", with("unexpected_report", 1L)),
                Tuple.Create("signature", with("signature", 3L)), Tuple.Create("signature", with("signature", "a\nb")),
                Tuple.Create("max_files", with("max_files", 0L)), Tuple.Create("max_files", with("max_files", "5")),
                Tuple.Create("chunk", with("chunk", 0L)),
            };
            foreach (var pair in wrong) SameProblems(Builder.Build(pair.Item2), Code("exporter.config_invalid").Set("key", pair.Item1));
            var full = Builder.Build(good().Set("rules", L(rule("a"))).Set("list", L("a/**")).Set("ignore", L("x")).Set("references", L(rule("a").Set("paths", L("a"))))
                .Set("build", new Obj().Set("name", "n")).Set("unexpected_report", false).Set("signature", "s 1").Set("max_files", 10L).Set("chunk", 5L));
            Assert.Empty(full.Problems);
        }

        [Fact]
        public void The_manifest_is_never_overwritten_and_a_failed_write_leaves_nothing()
        {
            var root = Env.Scratch("write");
            Put(root, "a", "a\n");
            var first = Builder.Write(new Obj().Set("root", root));
            Assert.True(first.Ok);
            var before = File.ReadAllBytes(first.Path);
            Put(root, "b", "b\n");
            var second = Builder.Write(new Obj().Set("root", root));
            Assert.False(second.Ok);
            SameProblems(second, Code("exporter.file_exists").Set("name", "shipcheck.manifest.json"));
            Assert.Equal(before, File.ReadAllBytes(first.Path));
            Assert.Equal(new[] { "a", "b", "shipcheck.manifest.json" }, Names(root));
            Assert.Single((List<object>)((Obj)Model.FromJson(Encoding.UTF8.GetString(before)).Value)["files"]);
        }

        [Fact]
        public void An_empty_build_folder_is_a_valid_empty_manifest()
        {
            var root = Env.Scratch("empty");
            var result = Builder.Write(new Obj().Set("root", root).Set("signature", ""));
            Assert.Empty(result.Problems);
            var parsed = (Obj)Model.FromJson(File.ReadAllText(result.Path)).Value;
            Assert.True(Deep.Equal(new Obj().Set("format", "shipcheck.manifest").Set("formatVersion", 1L).Set("files", L()), parsed));
        }

        [Fact]
        public void Hashing_a_large_file_holds_a_chunk_not_the_file()
        {
            var root = Env.Scratch("memory");
            using (var stream = new FileStream(root + "/big.bin", FileMode.CreateNew))
            {
                var block = new byte[1048576];
                for (var i = 0; i < 32; i++) stream.Write(block, 0, block.Length);
            }
            var baseline = GC.GetTotalMemory(true);
            var built = Builder.Build(new Obj().Set("root", root));
            Assert.Empty(built.Problems);
            // E10: live heap after a collection, not uncollected garbage (which follows the runner's GC budget).
            Assert.True(GC.GetTotalMemory(true) - baseline < 16L * 1024 * 1024);
            Assert.Equal(32L * 1048576, ((Obj)((List<object>)built.Model["files"])[0])["size"]);
        }

        [Fact]
        public void A_folder_of_ignored_or_unlisted_files_keeps_no_name_and_a_listed_one_at_most_the_limit_plus_one()
        {
            // E31: the walk kept every name of a folder and filtered afterwards; a million ignored files held a million names.
            var root = Env.Scratch("walk-names");
            Directory.CreateDirectory(root + "/ignored");
            for (var i = 0; i < 3000; i++) File.WriteAllBytes(root + "/ignored/f" + i.ToString("D5") + ".bin", new byte[0]);
            for (var i = 0; i < 40; i++) File.WriteAllBytes(root + "/k" + i.ToString("D3") + ".bin", new byte[0]);
            var result = new WalkResult();
            List<string> files, folders;
            Walk.PeakNames = 0;
            Assert.True(Walk.FolderNames(root, "ignored", new Notes(), new[] { "ignored" }, new string[0], new HashSet<string>(), 5, result, out files, out folders));
            Assert.Empty(files);
            Assert.Equal(3000L, result.Ignored);
            Assert.Equal(0, Walk.PeakNames);
            result = new WalkResult { Hits = new bool[1] };
            Assert.True(Walk.FolderNames(root, "ignored", new Notes(), new string[0], new[] { "nothing" }, new HashSet<string>(), 5, result, out files, out folders));
            Assert.Empty(files);
            Assert.Equal(3000L, result.Unlisted);
            result = new WalkResult();
            Assert.True(Walk.FolderNames(root, "", new Notes(), new string[0], new string[0], new HashSet<string>(), 5, result, out files, out folders));
            Assert.Equal(new[] { "k000.bin", "k001.bin", "k002.bin", "k003.bin", "k004.bin", "k005.bin" }, files);
            Assert.Equal(new[] { "ignored" }, folders);
            Assert.Equal(40L, result.Walked);
            Assert.True(Walk.PeakNames <= 2 * (5 + 1), "names held at once: " + Walk.PeakNames);
            var built = Builder.Build(new Obj().Set("root", root).Set("ignore", L("ignored")).Set("max_files", 40L));
            Assert.Empty(built.Problems);
            Assert.Equal(40, ((List<object>)built.Model["files"]).Count);
        }

        // ------------------------------------------------------------------------------------------------ patterns

        [Fact]
        public void A_pattern_is_a_relative_path_with_wildcards_in_its_segments()
        {
            foreach (var good in new[] { "a", "a/b", "a/*", "**/*.pck", "a?/b*", "Data/", "é/ü", "a b/c", "**", new string('x', 1024) }) Assert.True(Pattern.Valid(good), good);
            foreach (var bad in new object[] { "", "/", "/a", "a//b", "./a", "a/../b", "..", "a\\b", "a\nb", new string('x', 1025), 5L, null, L("a") }) Assert.False(Pattern.Valid(bad), Convert.ToString(bad));
        }

        [Fact]
        public void An_exact_path_or_a_folder_covers_what_is_below_it()
        {
            Assert.True(Pattern.Covers("a", "a"));
            Assert.True(Pattern.Covers("a", "a/b/c"));
            Assert.False(Pattern.Covers("a", "ab"));
            Assert.False(Pattern.Covers("a/b", "a"));
            Assert.False(Pattern.Covers("A", "a"));
        }

        [Theory]
        [InlineData("Data/audio", "Data/audio/theme.ogg", true)]
        [InlineData("Data/audio/", "Data/audio/theme.ogg", true)]
        [InlineData("Data/audio/theme.ogg", "Data/audio/theme.ogg", true)]
        [InlineData("Data/audio", "Data/audios/x", false)]
        [InlineData("data", "Data/x", false)]
        [InlineData("*.exe", "Game.exe", true)]
        [InlineData("*.exe", "bin/Game.exe", false)]
        [InlineData("**/*.exe", "bin/Game.exe", true)]
        [InlineData("**/*.exe", "Game.exe", true)]
        [InlineData("**/*.exe", "a/b/c/Game.exe", true)]
        [InlineData("Data/*/theme.ogg", "Data/audio/theme.ogg", true)]
        [InlineData("Data/*/theme.ogg", "Data/theme.ogg", false)]
        [InlineData("Data/**", "Data/a/b", true)]
        [InlineData("Data/a*", "Data/audio/theme.ogg", true)]
        [InlineData("**", "x/y", true)]
        [InlineData("sfx_?.ogg", "sfx_1.ogg", true)]
        [InlineData("sfx_?.ogg", "sfx_10.ogg", false)]
        [InlineData("a*", "b/a", false)]
        [InlineData("é*", "ép/x", true)]
        public void Wildcards_work_inside_one_segment_and_double_star_crosses_segments(string pattern, string path, bool expected)
        {
            Assert.Equal(expected, Pattern.Matches(pattern, path));
        }

        [Fact]
        public void Glob_of_one_segment()
        {
            foreach (var pair in new[] { new[] { "*", "" }, new[] { "*", "abc" }, new[] { "a*c", "abc" }, new[] { "a*c", "ac" }, new[] { "a*b*c", "aXbYbZc" }, new[] { "*.pck", "x.pck" }, new[] { "??", "ab" }, new[] { "a**", "abc" }, new[] { "*a", "bbba" }, new[] { "", "" }, new[] { "?", "\U0001F600" } })
            {
                Assert.True(Pattern.Glob(pair[0], pair[1]), pair[0] + " matches " + pair[1]);
            }
            foreach (var pair in new[] { new[] { "a*c", "ab" }, new[] { "??", "a" }, new[] { "??", "abc" }, new[] { "*.pck", "x.pckx" }, new[] { "a", "A" }, new[] { "", "a" }, new[] { "*a", "ab" } })
            {
                Assert.False(Pattern.Glob(pair[0], pair[1]), pair[0] + " does not match " + pair[1]);
            }
        }

        [Fact]
        public void A_trailing_zero_width_space_is_a_character_not_a_slash_the_comparison_is_ordinal()
        {
            Assert.True(Pattern.Matches("a/\u200B", "a/\u200B"));
            Assert.True(Pattern.Matches("a/\u200B/", "a/\u200B/x"));
            Assert.False(Pattern.Matches("a/\u200B", "a/x"));
            Assert.True(Pattern.Covers("a/\u200B", "a/\u200B/y"));
            Assert.True(Pattern.Valid("a/\u200B"));
        }

        [Fact]
        public void The_work_of_a_hostile_pattern_stays_bounded()
        {
            var clock = Stopwatch.StartNew();
            Assert.False(Pattern.Glob("*a*a*a*a*a*a*a*a*a*a*c", new string('a', 1000) + "b"));
            Assert.False(Pattern.Matches("**/**/**/**/**/x", "a/b/c/d/e/f/g/h/i/j/k/l/m/n/o/p"));
            Assert.True(clock.ElapsedMilliseconds < 2000);
        }

        [Fact]
        public void The_platform_comes_from_the_export_features()
        {
            Assert.Equal("windows-x64", Platform.FromFeatures(new[] { "pc", "windows", "x86_64", "template_release" }));
            Assert.Equal("linux-x64", Platform.FromFeatures(new[] { "pc", "linux", "linuxbsd", "x86_64" }));
            Assert.Equal("linux-arm64", Platform.FromFeatures(new[] { "linux", "arm64" }));
            Assert.Equal("macos-arm64", Platform.FromFeatures(new[] { "macos", "arm64" }));
            Assert.Equal("", Platform.FromFeatures(new[] { "web" }));
            Assert.Equal("", Platform.FromFeatures(new[] { "windows" }));
            Assert.Equal("", Platform.FromFeatures(new string[0]));
        }

        [Fact]
        public void Notes_keep_the_first_value_and_count_the_rest()
        {
            var notes = new Notes();
            Assert.Empty(notes.All());
            notes.Note("exporter.link_skipped", "path", "a");
            notes.Note("exporter.link_skipped", "path", "b");
            notes.Note("exporter.platform_omitted");
            var all = notes.All();
            Assert.True(Deep.Equal(L(new Obj().Set("code", "exporter.link_skipped").Set("count", 2L).Set("path", "a"), new Obj().Set("code", "exporter.platform_omitted").Set("count", 1L)), new List<object>(all)));
        }

        [Fact]
        public void Text_compare_orders_by_code_point_not_by_utf16_unit()
        {
            Assert.True(Text.Compare("～", "\U0001F600") < 0);
            Assert.True(string.CompareOrdinal("～", "\U0001F600") > 0);
            Assert.Equal(0, Text.Compare("a", "a"));
            Assert.True(Text.Compare("a", "ab") < 0);
            Assert.True(Text.Compare("ab", "a") > 0);
        }
    }
}
