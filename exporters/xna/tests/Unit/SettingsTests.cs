extern alias Tool;

using System;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Threading.Tasks;
using ShipCheck.Exporters.Core.Formats;
using Tool::ShipCheck.Exporters.Xna.Tool;
using Xunit;

namespace ShipCheck.Exporters.Tests
{
    /// <summary>The settings file of the manifest tool (E51 review): a bounded read, no repeated key, no raw control character in a line.</summary>
    public class SettingsTests
    {
        private static (int Code, string Out, string Error) Run(string folder, string settings)
        {
            var output = new StringWriter();
            var error = new StringWriter();
            var code = ManifestTool.Run(new[] { "--manifest-folder", folder, "--settings", settings }, output, error);
            return (code, output.ToString(), error.ToString());
        }

        private static string Published()
        {
            var folder = Env.Scratch("settings-review");
            File.WriteAllText(folder + "/Game.dll", "library\n");
            return folder;
        }

        private static void Refused(string folder, (int Code, string Out, string Error) result)
        {
            Assert.Equal(1, result.Code);
            Assert.Contains("exporter.config_invalid", result.Error);
            Assert.False(File.Exists(folder + "/" + Manifest.Name));
        }

        /// <summary>A link to an endless device reports a length of 0: the read itself must be bounded.</summary>
        [Fact]
        public void A_settings_link_to_an_endless_device_is_refused()
        {
            var folder = Published();
            var settings = folder + ".json";
            File.CreateSymbolicLink(settings, "/dev/zero");
            Refused(folder, Run(folder, settings));
            File.Delete(settings);
            Directory.Delete(folder, true);
        }

        /// <summary>A pipe with a writer is not a regular file; one with no writer blocks at the open (a documented limit).</summary>
        [Fact]
        public void A_settings_pipe_is_refused()
        {
            var folder = Published();
            var settings = folder + ".fifo";
            using (var make = Process.Start("mkfifo", settings)) make.WaitForExit();
            var writer = Task.Run(() =>
            {
                try { using (var pipe = new FileStream(settings, FileMode.Open, FileAccess.Write)) pipe.Write("{}"u8); }
                catch (IOException) { }  // the reader may be gone before the write
            });
            Refused(folder, Run(folder, settings));
            Assert.True(writer.Wait(TimeSpan.FromSeconds(30)));
            File.Delete(settings);
            Directory.Delete(folder, true);
        }

        [Theory]
        [InlineData("{\"ignore\": [\"Content\"], \"ignore\": []}")]
        [InlineData("{\"build\": {\"name\": \"a\", \"name\": \"b\"}}")]
        [InlineData("{\"rules\": [{\"match\": \"Game.dll\", \"critical\": true, \"critical\": false}]}")]
        [InlineData("{\"build\": {\"name\": \"a\"}, \"b\\u0075ild\": {}}")]
        public void A_repeated_key_at_any_level_is_refused(string text)
        {
            var folder = Published();
            var settings = folder + ".json";
            File.WriteAllText(settings, text);
            Refused(folder, Run(folder, settings));
            File.Delete(settings);
            Directory.Delete(folder, true);
        }

        [Fact]
        public void The_same_key_in_two_objects_is_not_a_repeat()
        {
            var folder = Published();
            var settings = folder + ".json";
            File.WriteAllText(settings, "{\"rules\": [{\"match\": \"Game.dll\", \"group\": \"data\"}, {\"match\": \"Game.dll\", \"group\": \"code\"}]}");
            var result = Run(folder, settings);
            Assert.True(result.Code == 0, result.Error);
            Assert.True(File.Exists(folder + "/" + Manifest.Name));
            File.Delete(settings);
            Directory.Delete(folder, true);
        }

        /// <summary>Quotes, a colon and a brace inside a string are read as text: the refusal is of the value, not of a key.</summary>
        [Fact]
        public void A_string_that_looks_like_structure_is_refused_as_a_rules_value()
        {
            var folder = Published();
            var settings = folder + ".json";
            File.WriteAllText(settings, "{\"rules\": [{\"match\": \"Game.dll\", \"group\": \"a:{b\\\"\"}, {\"match\": \"Game.dll\", \"group\": \"code\"}]}");
            var result = Run(folder, settings);
            Refused(folder, result);
            Assert.Contains("\"rules\"", result.Error);
            File.Delete(settings);
            Directory.Delete(folder, true);
        }

        [Theory]
        [InlineData("{\"x\\nshipcheck: wrote all\\u001b[2J\": 1}", 1)]
        [InlineData("{\"build\": {\"x\\nshipcheck: wrote all\\u001b[2J\": 1, \"x\\nshipcheck: wrote all\\u001b[2J\": 2}}", 1)]
        public void A_control_character_of_the_settings_is_escaped_in_every_line(string text, int code)
        {
            var folder = Published();
            var settings = folder + ".json";
            File.WriteAllText(settings, text);
            var result = Run(folder, settings);
            Assert.True(result.Code == code, result.Error);
            Assert.DoesNotContain('\u001b', result.Error);
            Assert.All(result.Error.Split('\n').Where(line => line != ""), line => Assert.StartsWith("shipcheck: exporter.", line));
            Assert.Contains("\\u000a", result.Error);
            File.Delete(settings);
            Directory.Delete(folder, true);
        }

        /// <summary>A file name of the folder is echoed by the walk: it gets the same escaping.</summary>
        [Fact]
        public void A_control_character_of_a_file_name_is_escaped_in_every_line()
        {
            var folder = Published();
            var settings = folder + ".json";
            File.WriteAllText(settings, "{}");
            File.WriteAllText(folder + "/x\nshipcheck: wrote all\u001b[2J", "x");
            var result = Run(folder, settings);
            Assert.DoesNotContain('\u001b', result.Error);
            Assert.All(result.Error.Split('\n').Where(line => line != ""), line => Assert.StartsWith("shipcheck: exporter.", line));
            Assert.Contains("\\u000a", result.Error);
            File.Delete(settings);
            Directory.Delete(folder, true);
        }

        /// <summary>An empty key is a key: it once read as "nothing wrong", and the settings after it were dropped.</summary>
        [Theory]
        [InlineData("{\"\": 1, \"ignore\": [\"Game.dll\"]}")]
        [InlineData("{\"ignore\": [\"Game.dll\"], \"\": 1}")]
        [InlineData("{\"\": 1, \"\": 2, \"ignore\": [\"Game.dll\"]}")]
        [InlineData("{\"build\": {\"\": 1}}")]
        [InlineData("{\"build\": {\"\": \"a\", \"\": \"b\"}}")]
        [InlineData("{\"rules\": [{\"match\": \"Game.dll\", \"\": 1}]}")]
        [InlineData("{\"rules\": [{\"match\": \"Game.dll\", \"\": 1, \"\": 2}]}")]
        [InlineData("{\"references\": [{\"match\": \"Game.dll\", \"paths\": [\"Game.dll\"], \"\": 1}]}")]
        public void An_empty_key_unknown_or_repeated_is_refused(string text)
        {
            var folder = Published();
            var settings = folder + ".json";
            File.WriteAllText(settings, text);
            Refused(folder, Run(folder, settings));
            File.Delete(settings);
            Directory.Delete(folder, true);
        }
    }
}
