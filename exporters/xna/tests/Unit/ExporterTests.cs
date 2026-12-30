extern alias Tool;

using System;
using System.IO;
using ShipCheck.Exporters.Core;
using ShipCheck.Exporters.Core.Formats;
using ShipCheck.Exporters.Xna;
using Tool::ShipCheck.Exporters.Xna.Tool;
using Xunit;

namespace ShipCheck.Exporters.Tests
{
    /// <summary>The E49 acceptance tests: the runtime, the exporter signatures and the manifest tool.</summary>
    public class ExporterTests
    {
        private static string Version() { return Env.Read(Env.Repo + "/VERSION").Trim(); }

        private static (int Code, string Out, string Error) Run(params string[] args)
        {
            var output = new StringWriter();
            var error = new StringWriter();
            var code = ManifestTool.Run(args, output, error);
            return (code, output.ToString(), error.ToString());
        }

        private static string Published(string name)
        {
            var folder = Env.Scratch(name);
            Directory.CreateDirectory(folder + "/Content");
            File.WriteAllText(folder + "/Game.dll", "library\n");
            File.WriteAllText(folder + "/Content/level.xnb", "level\n");
            return folder;
        }

        [Fact]
        public void The_tests_run_on_the_real_net_8_runtime()
        {
            Assert.Equal("8.0.34", Environment.Version.ToString());
            var target = typeof(Signature).Assembly.GetCustomAttributes(typeof(System.Runtime.Versioning.TargetFrameworkAttribute), false);
            Assert.Equal(".NETCoreApp,Version=v8.0", ((System.Runtime.Versioning.TargetFrameworkAttribute)Assert.Single(target)).FrameworkName);
        }

        [Fact]
        public void The_library_signs_with_its_own_name_and_the_version()
        {
            Assert.Equal("shipcheck-monogame " + Version(), Signature.Game());
        }

        [Fact]
        public void The_tool_writes_a_valid_manifest_of_the_folder()
        {
            var folder = Published("tool");
            var result = Run("--manifest-folder", folder + "/");
            Assert.True(result.Code == 0, result.Error);
            Assert.Contains("2 file(s) listed", result.Out);
            var text = Env.Read(folder + "/" + Manifest.Name);
            var manifest = (Obj)Model.FromJson(text).Value;
            Assert.Equal("shipcheck-xna " + Version(), (string)manifest[Check.ExporterMember]);
            manifest.Remove("format");
            manifest.Remove("formatVersion");
            Assert.Empty(Manifest.Validate(manifest));
            Assert.DoesNotContain(folder, text);
            Directory.Delete(folder, true);
        }

        [Fact]
        public void The_tool_never_overwrites_a_manifest()
        {
            var folder = Published("twice");
            Assert.Equal(0, Run("--manifest-folder", folder).Code);
            var first = Env.ReadBytes(folder + "/" + Manifest.Name);
            var again = Run("--manifest-folder", folder);
            Assert.Equal(1, again.Code);
            Assert.Contains("exporter.file_exists", again.Error);
            Assert.Equal(first, Env.ReadBytes(folder + "/" + Manifest.Name));
            Directory.Delete(folder, true);
        }

        [Fact]
        public void The_tool_prints_the_notes_of_the_walk()
        {
            var folder = Published("link");
            File.CreateSymbolicLink(folder + "/link.dll", folder + "/Game.dll");
            var result = Run("--manifest-folder", folder);
            Assert.Equal(0, result.Code);
            Assert.Contains("shipcheck: exporter.", result.Error);
            Directory.Delete(folder, true);
        }

        [Fact]
        public void The_tool_runs_nothing_from_the_folder()
        {
            var folder = Published("run");
            var marker = folder + ".ran";
            File.WriteAllText(folder + "/run.sh", "#!/bin/sh\ntouch '" + marker + "'\n");
            File.SetUnixFileMode(folder + "/run.sh", UnixFileMode.UserRead | UnixFileMode.UserExecute);
            Assert.Equal(0, Run("--manifest-folder", folder).Code);
            Assert.False(File.Exists(marker));
            Directory.Delete(folder, true);
        }

        [Fact]
        public void A_folder_that_does_not_exist_is_refused_with_exit_code_1()
        {
            var result = Run("--manifest-folder", "/tmp/shipcheck-no-such-folder");
            Assert.Equal(1, result.Code);
            Assert.Contains("exporter.build_folder_missing", result.Error);
        }

        [Fact]
        public void The_tool_keeps_a_backslash_that_is_part_of_a_folder_name()
        {
            var parent = Env.Scratch("backslash");
            var folder = parent + "/pub\\lish";
            Directory.CreateDirectory(folder);
            File.WriteAllText(folder + "/Game.dll", "library\n");
            var result = Run("--manifest-folder", folder);
            Assert.True(result.Code == 0, result.Error);
            Assert.True(File.Exists(folder + "/" + Manifest.Name));
            Directory.Delete(parent, true);
        }

        [Fact]
        public void A_path_that_cannot_be_read_as_one_is_refused_with_a_message_and_exit_code_2()
        {
            var result = Run("--manifest-folder", "/tmp/a\0b");
            Assert.Equal(2, result.Code);
            Assert.StartsWith("shipcheck: the folder path is not valid", result.Error);
        }

        /// <summary>The 13 byte vectors through `Exporter.Write`, the entry the Unity SecurityTests cover on netstandard2.1.</summary>
        [Fact]
        public void Every_conformance_vector_goes_through_the_public_entry_point_on_net_8()
        {
            var written = 0;
            foreach (Obj vector in (System.Collections.Generic.List<object>)Vectors.Index()["vectors"])
            {
                if ((string)vector["compare"] != "bytes") continue;
                var folder = Env.Scratch("entry");
                var model = Vectors.LoadJson(Env.Conformance + "/" + (string)vector["model"]);
                var result = Exporter.Write((string)vector["format"], model, folder, "v");
                Assert.True(result.Ok, (string)vector["model"]);
                Assert.Equal(Env.ReadBytes(Env.Conformance + "/" + (string)vector["expected"]), File.ReadAllBytes(result.Path));
                Directory.Delete(folder, true);
                written++;
            }
            Assert.Equal(13, written);
        }

        [Fact]
        public void The_tool_takes_the_developers_settings_from_a_file()
        {
            var folder = Published("settings");
            var settings = folder + ".json";
            File.WriteAllText(settings, "\uFEFF{\"build\": {\"name\": \"Game\"}, \"ignore\": [\"Content\"], \"unexpected_report\": true, "
                + "\"rules\": [{\"match\": \"Game.dll\", \"group\": \"code\", \"critical\": true}]}");
            var result = Run("--settings", settings, "--manifest-folder", folder);
            Assert.True(result.Code == 0, result.Error);
            var manifest = (Obj)Model.FromJson(Env.Read(folder + "/" + Manifest.Name)).Value;
            Assert.Equal("Game", (string)((Obj)manifest["build"])["name"]);
            var file = (Obj)Assert.Single((System.Collections.Generic.List<object>)manifest["files"]);
            Assert.Equal("code", (string)file["group"]);
            Assert.Equal("shipcheck-xna " + Version(), (string)manifest[Check.ExporterMember]);
            Directory.Delete(folder, true);
            File.Delete(settings);
        }

        [Theory]
        [InlineData("not json", "settings")]
        [InlineData("[]", "settings")]
        [InlineData("{\"root\": \"/\"}", "root")]
        [InlineData("{\"signature\": \"x\"}", "signature")]
        [InlineData("{\"max_files\": 1}", "max_files")]
        [InlineData("{\"rules\": 1}", "rules")]
        [InlineData(null, "settings")]
        public void A_settings_file_that_is_wrong_is_refused_and_writes_nothing(string text, string key)
        {
            var folder = Published("bad-settings");
            var settings = folder + ".json";
            if (text != null) File.WriteAllText(settings, text);
            var result = Run("--manifest-folder", folder, "--settings", settings);
            Assert.Equal(1, result.Code);
            Assert.Contains("exporter.config_invalid", result.Error);
            Assert.Contains(key, result.Error);
            Assert.False(File.Exists(folder + "/" + Manifest.Name));
            Directory.Delete(folder, true);
            File.Delete(settings);
        }

        [Fact]
        public void A_settings_file_too_large_or_not_utf_8_is_refused()
        {
            var folder = Published("large-settings");
            var settings = folder + ".json";
            File.WriteAllText(settings, "{}" + new string(' ', 1024 * 1024));
            Assert.Equal(1, Run("--manifest-folder", folder, "--settings", settings).Code);
            File.WriteAllBytes(settings, new byte[] { (byte)'{', (byte)'"', 0xff, (byte)'"', (byte)'}' });
            Assert.Equal(1, Run("--manifest-folder", folder, "--settings", settings).Code);
            Assert.False(File.Exists(folder + "/" + Manifest.Name));
            Directory.Delete(folder, true);
            File.Delete(settings);
        }

        [Theory]
        [InlineData()]
        [InlineData("--manifest-folder")]
        [InlineData("--manifest-folder", "")]
        [InlineData("--folder", "/tmp")]
        [InlineData("--manifest-folder", "/tmp", "more")]
        [InlineData("--settings", "/tmp/x.json")]
        [InlineData("--manifest-folder", "/tmp", "--settings", "")]
        [InlineData("--manifest-folder", "/tmp", "--manifest-folder", "/tmp")]
        [InlineData("--manifest-folder", "/tmp", "--settings", "a", "--settings", "b")]
        public void Wrong_arguments_give_the_usage_and_exit_code_2(params string[] args)
        {
            var result = Run(args);
            Assert.Equal(2, result.Code);
            Assert.StartsWith("usage: shipcheck-manifest", result.Error);
            Assert.Equal(2, ManifestTool.Main(args));
        }
    }
}
