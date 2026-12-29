using System;
using System.IO;
using ShipCheck.Exporters.Core;
using ShipCheck.Exporters.Core.Capture;
using Xunit;

namespace ShipCheck.Exporters.Tests
{
    /// <summary>
    /// The small tmpfs at /full (exporters/docker-compose.exporters.yml) that a test fills to have a really full disk. The
    /// classes that use it are in one collection, so that one test at a time does.
    /// </summary>
    internal static class FullDisk
    {
        public const string Root = "/full";
        public const string Collection = "full disk";

        /// <summary>The path of a folder on the emptied small filesystem; the folder is not created.</summary>
        public static string Empty()
        {
            Assert.True(Directory.Exists(Root), Root + " is the small tmpfs of the test service");
            foreach (var entry in Directory.GetDirectories(Root)) Directory.Delete(entry, true);
            foreach (var entry in Directory.GetFiles(Root)) File.Delete(entry);
            return Root + "/data";
        }

        /// <summary>Takes every free block of the filesystem.</summary>
        public static string Fill()
        {
            var path = Root + "/filler";
            var block = new byte[4096];
            var stream = new FileStream(path, FileMode.Create, FileAccess.Write, FileShare.None, 1);
            try
            {
                while (true) stream.Write(block, 0, block.Length);
            }
            catch (IOException)
            {
                stream.Dispose();
            }
            return path;
        }

        /// <summary>A stream given up on a full disk is finalized: a finalizer that threw would end the test run.</summary>
        public static void Collect()
        {
            GC.Collect();
            GC.WaitForPendingFinalizers();
        }
    }

    /// <summary>E54: a spool on a full disk says so and never throws into the game.</summary>
    [Collection(FullDisk.Collection)]
    public class FullDiskTests
    {
        private static Spool Opened(int bufferRows)
        {
            var folder = FullDisk.Empty();
            Directory.CreateDirectory(folder);
            var spool = new Spool();
            Assert.True(spool.Open(folder + "/a" + Spool.Suffix, 2, bufferRows));
            return spool;
        }

        private static void GivenUp(Spool spool, string filler)
        {
            spool.Discard();
            Assert.False(File.Exists(spool.Path));
            FullDisk.Collect();
            File.Delete(filler);
        }

        [Fact]
        public void E54_full_disk_at_the_last_partial_block_fails_the_rewind_instead_of_throwing()
        {
            var spool = Opened(4096);
            for (var i = 0; i < 10; i++) Assert.True(spool.Put(i, i, 0, 0));
            var filler = FullDisk.Fill();
            Assert.False(spool.Rewind());
            Assert.True(spool.Failed);
            Assert.NotEqual(0, spool.Error);
            GivenUp(spool, filler);
        }

        [Fact]
        public void E54_full_disk_at_a_small_block_fails_the_row_that_wrote_it()
        {
            var spool = Opened(4);
            var filler = FullDisk.Fill();
            for (var i = 0; i < 3; i++) Assert.True(spool.Put(i, i, 0, 0));
            Assert.False(spool.Put(3, 3, 0, 0));
            Assert.True(spool.Failed);
            GivenUp(spool, filler);
        }

        [Fact]
        public void E54_full_disk_does_not_make_the_discard_of_a_spool_throw()
        {
            var spool = Opened(4);
            var filler = FullDisk.Fill();
            for (var i = 0; i < 5; i++) spool.Put(i, i, 0, 0);
            GivenUp(spool, filler);
        }

        [Fact]
        public void E54_a_read_that_fails_ends_the_rows_instead_of_throwing()
        {
            // Linux: the first page of a process's own memory is not mapped, so reading it is an I/O error.
            var spool = new Spool();
            Assert.True(spool.Open("/proc/self/mem", 2, 4));
            Assert.True(spool.Rewind());
            Assert.Empty(spool.Chunk(1));
            Assert.True(spool.Failed);
            Assert.NotEqual(0, spool.Error);
            spool.Discard();
        }

        [Fact]
        public void E54_a_full_disk_at_the_output_file_leaves_no_half_written_file()
        {
            var folder = FullDisk.Empty();
            Directory.CreateDirectory(folder);
            var filler = FullDisk.Fill();
            var result = Sink.WriteSeries(folder, "a", ".test.json", new byte[100]);
            Assert.False(result.Ok);
            Assert.Equal("exporter.write_failed", (string)result.Problems[0]["code"]);
            Assert.Empty(Directory.GetFileSystemEntries(folder));
            File.Delete(filler);
        }
    }
}
