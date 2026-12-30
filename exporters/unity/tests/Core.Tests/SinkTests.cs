using System.IO;
using ShipCheck.Exporters.Core;
using ShipCheck.Exporters.Core.Formats;
using Xunit;

namespace ShipCheck.Exporters.Tests
{
    /// <summary>The file sink (docs/exporters.md 4.1, 4.3): temp file and rename, never overwrite, no partial file left.</summary>
    public class SinkTests
    {
        private static byte[] Data(string text) { return Text.Bytes(text); }

        [Fact]
        public void A_series_takes_the_first_free_counter_and_never_overwrites()
        {
            var folder = Env.Scratch("sink");
            var first = Sink.WriteSeries(folder, "run", ".perf-capture.json", Data("one"));
            Assert.True(first.Ok);
            Assert.Equal(folder + "/run-001.perf-capture.json", first.Path);
            File.WriteAllText(folder + "/run-002.perf-capture.json", "keep");
            var third = Sink.WriteSeries(folder, "run", ".perf-capture.json", Data("three"));
            Assert.Equal(folder + "/run-003.perf-capture.json", third.Path);
            Assert.Equal("keep", File.ReadAllText(folder + "/run-002.perf-capture.json"));
            Assert.Equal("one", File.ReadAllText(first.Path));
            Assert.Empty(Directory.GetFiles(folder, "*.partial"));
            Directory.Delete(folder, true);
        }

        [Fact]
        public void A_stale_partial_file_blocks_its_name_and_a_folder_with_the_name_too()
        {
            var folder = Env.Scratch("sink");
            File.WriteAllText(folder + "/run-001.ui-contrast.json.partial", "stale");
            Directory.CreateDirectory(folder + "/run-002.ui-contrast.json");
            var result = Sink.WriteSeries(folder, "run", ".ui-contrast.json", Data("x"));
            Assert.Equal(folder + "/run-003.ui-contrast.json", result.Path);
            Assert.Equal("stale", File.ReadAllText(folder + "/run-001.ui-contrast.json.partial"));
            File.WriteAllText(folder + "/" + Manifest.Name + ".partial", "stale");
            var fixedName = Sink.WriteFixed(folder, Manifest.Name, Data("m"));
            Assert.Equal("exporter.file_exists", fixedName.Problems[0]["code"]);
            Directory.Delete(folder, true);
        }

        [Fact]
        public void The_fixed_name_is_written_once()
        {
            var folder = Env.Scratch("sink");
            var written = Sink.WriteFixed(folder, "shipcheck.manifest.json", Data("m"));
            Assert.True(written.Ok);
            Assert.Equal("m", File.ReadAllText(written.Path));
            var again = Sink.WriteFixed(folder, "shipcheck.manifest.json", Data("n"));
            Assert.False(again.Ok);
            Assert.Equal("shipcheck.manifest.json", again.Problems[0]["name"]);
            Assert.Equal("m", File.ReadAllText(written.Path));
            Directory.Delete(folder, true);
        }

        [Fact]
        public void The_names_the_sink_refuses()
        {
            var folder = Env.Scratch("sink");
            Assert.Equal("exporter.name_invalid", Sink.WriteSeries(folder, "bad name", ".perf-capture.json", Data("x")).Problems[0]["code"]);
            Assert.Equal("exporter.name_invalid", Sink.WriteSeries(folder, "", ".perf-capture.json", Data("x")).Problems[0]["code"]);
            Assert.Equal("exporter.name_invalid", Sink.WriteSeries(folder, new string('a', 65), ".perf-capture.json", Data("x")).Problems[0]["code"]);
            Assert.Equal("exporter.name_invalid", Sink.WriteSeries(folder, "run", ".exe", Data("x")).Problems[0]["code"]);
            Assert.Equal("exporter.name_invalid", Sink.WriteSeries(folder, "run", ".json", Data("x")).Problems[0]["code"]);
            Assert.Equal("exporter.name_invalid", Sink.WriteSeries(folder, "../run", ".perf-capture.json", Data("x")).Problems[0]["code"]);
            Assert.Empty(Directory.GetFileSystemEntries(folder));
            Directory.Delete(folder, true);
        }

        [Fact]
        public void A_missing_or_relative_folder_and_a_file_over_eight_mib_are_refused_before_any_write()
        {
            Assert.Equal("exporter.destination_missing", Sink.WriteSeries("/nowhere/at/all", "run", ".perf-capture.json", Data("x")).Problems[0]["code"]);
            Assert.Equal("exporter.destination_missing", Sink.WriteSeries("relative", "run", ".perf-capture.json", Data("x")).Problems[0]["code"]);
            Assert.Equal("exporter.destination_missing", Sink.WriteFixed("/nowhere/at/all", "a.json", Data("x")).Problems[0]["code"]);
            var folder = Env.Scratch("sink");
            var big = Sink.WriteSeries(folder, "run", ".perf-capture.json", new byte[Sink.MaxBytes + 1]);
            Assert.Equal("exporter.file_too_large", big.Problems[0]["code"]);
            Assert.Equal((long)Sink.MaxBytes + 1, big.Problems[0]["size"]);
            Assert.Empty(Directory.GetFileSystemEntries(folder));
            Assert.True(Sink.WriteSeries(folder, "run", ".perf-capture.json", new byte[Sink.MaxBytes]).Ok);
            Directory.Delete(folder, true);
        }

        [Fact]
        public void The_counters_run_out_after_999_names()
        {
            var folder = Env.Scratch("sink");
            for (var serial = 1; serial <= Sink.MaxSerial; serial++) File.WriteAllBytes(folder + "/s-" + serial.ToString("D3") + ".audio-cues.json", new byte[0]);
            var result = Sink.WriteSeries(folder, "s", ".audio-cues.json", Data("x"));
            Assert.Equal("exporter.names_exhausted", result.Problems[0]["code"]);
            Assert.Equal("s-001.audio-cues.json", result.Problems[0]["first"]);
            Assert.Equal("s-999.audio-cues.json", result.Problems[0]["last"]);
            Directory.Delete(folder, true);
        }

        [Fact]
        public void A_failed_write_leaves_no_partial_file()
        {
            var folder = Env.Scratch("sink");
            var noFolder = Sink.Commit(folder + "/missing", "a.json", Data("x"));
            Assert.Equal("exporter.write_failed", noFolder.Problems[0]["code"]);
            Assert.Equal("open", noFolder.Problems[0]["step"]);

            File.WriteAllText(folder + "/taken.json", "old");
            var renamed = Sink.Commit(folder, "taken.json", Data("new"));
            Assert.Equal("rename", renamed.Problems[0]["step"]);
            Assert.Equal("old", File.ReadAllText(folder + "/taken.json"));
            Assert.False(File.Exists(folder + "/taken.json.partial"));

            File.WriteAllText(folder + "/busy.json.partial", "someone else's");
            var busy = Sink.Commit(folder, "busy.json", Data("x"));
            Assert.Equal("open", busy.Problems[0]["step"]);
            Assert.Equal("someone else's", File.ReadAllText(folder + "/busy.json.partial"));
            Directory.Delete(folder, true);
        }

        [Fact]
        public void Inside_refuses_every_way_out_of_the_chosen_folder()
        {
            Assert.Equal("/data/out", Sink.Inside("/data", "out").Path);
            Assert.Equal("/data/a/b", Sink.Inside("/data/", "a/b/").Path);
            Assert.Equal("/data", Sink.Inside("/data", "").Path);
            Assert.True(Sink.Inside("C:/data", "out").Ok);
            foreach (var bad in new[] { "..", "../x", "a/../b", "/abs", "C:/x", "a\\b", "a//b", "./a", "a/.", "c:d", "\\\\host\\share" })
            {
                var result = Sink.Inside("/data", bad);
                Assert.False(result.Ok, bad);
                Assert.Equal("exporter.destination_refused", result.Problems[0]["code"]);
                Assert.Equal(bad, result.Problems[0]["destination"]);
            }
            Assert.False(Sink.Inside("relative", "out").Ok);
            Assert.False(Sink.Inside("/data", "a\0b").Ok);  // E55
            Assert.False(Sink.Inside("/data\0x", "out").Ok);
            Assert.True(Sink.IsAbsolute("D:\\x"));
            Assert.False(Sink.IsAbsolute("1:/x"));
            Assert.False(Sink.IsAbsolute("C:"));
            Assert.Equal("/a/b", Sink.Join("/a/", "b"));
            Assert.Equal("/a/b", Sink.Join("/a", "b"));
        }

        [Fact]
        public void A_temporary_file_that_cannot_be_removed_is_said_as_cleanup_failed()
        {
            // E31: the removal failed silently; a folder where the temporary file should be cannot be deleted as a file
            var folder = Env.Scratch("sink-cleanup");
            Directory.CreateDirectory(folder + "/x.json.partial");
            var result = Sink.Failed("x.json", "rename", 5, folder + "/x.json.partial", true);
            Assert.False(result.Ok);
            Assert.Equal(2, result.Problems.Count);
            Assert.Equal("exporter.write_failed", result.Problems[0]["code"]);
            Assert.Equal("exporter.cleanup_failed", result.Problems[1]["code"]);
            Assert.Equal("x.json.partial", result.Problems[1]["name"]);
            Assert.NotEqual(0L, result.Problems[1]["error"]);
            Assert.Single(Sink.Failed("x.json", "open", 5, folder + "/none", false).Problems);
            Directory.Delete(folder, true);
        }
    }
}
