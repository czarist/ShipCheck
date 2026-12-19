using System.Globalization;
using System.IO;
using System.Security.Cryptography;
using System.Text;

namespace ShipCheck.Exporters.Core
{
    /// <summary>
    /// Streaming SHA-256 of a file (docs/exporters.md 3.1, `files[].sha256`): read in chunks, never whole, so a
    /// large build file costs one chunk of memory. Lowercase hex, the spelling of docs/manifest.md 3.5.
    /// </summary>
    public static class Hash
    {
        public const int Chunk = 1048576;

        public sealed class FileHash
        {
            public bool Ok;
            public string Sha256 = "";
            public long Size = -1;
        }

        /// <summary>Ok is false when the file cannot be opened or read.</summary>
        public static FileHash FileSha256(string path, int chunk = Chunk)
        {
            try
            {
                using (var stream = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.Read))
                using (var sha = SHA256.Create())
                {
                    var buffer = new byte[chunk];
                    long size = 0;
                    while (true)
                    {
                        var read = stream.Read(buffer, 0, buffer.Length);
                        if (read == 0) break;
                        sha.TransformBlock(buffer, 0, read, null, 0);
                        size += read;
                    }
                    sha.TransformFinalBlock(new byte[0], 0, 0);
                    return new FileHash { Ok = true, Sha256 = Hex(sha.Hash), Size = size };
                }
            }
            catch (IOException)
            {
                return new FileHash();
            }
            catch (System.UnauthorizedAccessException)
            {
                return new FileHash();
            }
        }

        public static string BytesSha256(byte[] data)
        {
            using (var sha = SHA256.Create()) return Hex(sha.ComputeHash(data));
        }

        private static string Hex(byte[] bytes)
        {
            var sb = new StringBuilder(bytes.Length * 2);
            foreach (var b in bytes) sb.Append(b.ToString("x2", CultureInfo.InvariantCulture));
            return sb.ToString();
        }
    }
}
