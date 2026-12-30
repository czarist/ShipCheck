using System;
using System.Collections.Generic;
using System.IO;

namespace ShipCheck.Exporters.Core
{
    /// <summary>The result of a sink call: the written path, or the problems (each with a stable `code` and its parameters).</summary>
    public sealed class Result
    {
        public bool Ok;
        public string Path = "";
        public List<Obj> Problems = new List<Obj>();
    }

    /// <summary>
    /// The file sink (docs/exporters.md 4.1, 4.3): writes the bytes of one document into a temporary file in the
    /// destination folder, checks its size, then renames it. A name that exists is never overwritten: a series gets
    /// the next free counter, the manifest's fixed name is refused. The rename itself never replaces a file (the
    /// .NET `File.Move` fails when the destination exists), so a second writer that takes the name in between makes
    /// the write fail instead of being replaced. A failed write removes its temporary file. A stale
    /// `&lt;name&gt;.partial` left by a crash blocks that final name: a series takes the next counter, the manifest
    /// is refused with `exporter.file_exists`; the developer deletes the `.partial` file.
    /// </summary>
    public static class Sink
    {
        public const int MaxBytes = 8388608;  // 8 MiB, the file limit of every format
        public const int MaxSerial = 999;
        public const string Stem = "^[A-Za-z0-9_-]{1,64}$";
        public const string Suffix = "^(\\.[a-z0-9-]+)+\\.json$";
        public const string Partial = ".partial";

        private static Result Done(string path, List<Obj> problems)
        {
            return new Result { Ok = problems.Count == 0, Path = path, Problems = problems };
        }

        private static List<Obj> Problem(string code, params object[] pairs)
        {
            var problem = new Obj().Set("code", code);
            for (var i = 0; i + 1 < pairs.Length; i += 2) problem[(string)pairs[i]] = pairs[i + 1];
            return new List<Obj> { problem };
        }

        /// <summary>An absolute path: a leading `/` or a drive letter and a separator (`C:/`, `C:\`).</summary>
        public static bool IsAbsolute(string path)
        {
            if (path.StartsWith("/", System.StringComparison.Ordinal)) return true;
            return path.Length >= 3 && char.IsLetter(path[0]) && path[0] < 128 && path[1] == ':' && (path[2] == '/' || path[2] == '\\');
        }

        /// <summary>
        /// The folder `relative` below `root` (an absolute folder the developer chose). Refused, never followed: an
        /// absolute `relative`, a drive letter, a backslash, a null character, an empty, `.` or `..` segment.
        /// </summary>
        public static Result Inside(string root, string relative)
        {
            var refused = Problem("exporter.destination_refused", "destination", relative);
            if (!IsAbsolute(root) || HasNull(root) || HasNull(relative)) return Done("", refused);
            if (relative == "") return Done(root, new List<Obj>());
            if (IsAbsolute(relative) || relative.Contains("\\") || relative.Contains(":")) return Done("", refused);
            var trimmed = relative.EndsWith("/", System.StringComparison.Ordinal) ? relative.Substring(0, relative.Length - 1) : relative;
            foreach (var segment in trimmed.Split('/'))
            {
                if (segment == "" || segment == "." || segment == "..") return Done("", refused);
            }
            return Done(Join(root, trimmed), new List<Obj>());
        }

        /// <summary>A null character is a name no system takes: `Directory.CreateDirectory` throws on it.</summary>
        private static bool HasNull(string path) { return path.IndexOf('\0') >= 0; }

        /// <summary>`folder` and `name` joined with one `/`.</summary>
        public static string Join(string folder, string name)
        {
            return folder.EndsWith("/", System.StringComparison.Ordinal) ? folder + name : folder + "/" + name;
        }

        /// <summary>A file of a series: `&lt;stem&gt;-&lt;nnn&gt;&lt;suffix&gt;`, the first counter from 001 whose name is free.</summary>
        public static Result WriteSeries(string folder, string stem, string suffix, byte[] data)
        {
            if (!Check.Matches(Stem, stem) || !Check.Matches(Suffix, suffix))
            {
                return Done("", Problem("exporter.name_invalid", "stem", stem, "suffix", suffix));
            }
            var refused = Refuse(folder, data);
            if (refused.Count > 0) return Done("", refused);
            for (var serial = 1; serial <= MaxSerial; serial++)
            {
                var name = stem + "-" + Text.Str(serial).PadLeft(3, '0') + suffix;
                if (!Taken(Join(folder, name))) return Commit(folder, name, data);
            }
            return Done("", Problem("exporter.names_exhausted",
                "first", stem + "-001" + suffix,
                "last", stem + "-" + Text.Str(MaxSerial).PadLeft(3, '0') + suffix));
        }

        /// <summary>A file with one fixed name (the manifest): refused when the name is taken.</summary>
        public static Result WriteFixed(string folder, string name, byte[] data)
        {
            var refused = Refuse(folder, data);
            if (refused.Count > 0) return Done("", refused);
            if (Taken(Join(folder, name))) return Done("", Problem("exporter.file_exists", "name", name));
            return Commit(folder, name, data);
        }

        /// <summary>The checks made before anything is written: the size and the folder.</summary>
        private static List<Obj> Refuse(string folder, byte[] data)
        {
            if (data.Length > MaxBytes) return Problem("exporter.file_too_large", "size", (long)data.Length, "limit", (long)MaxBytes);
            if (!IsAbsolute(folder) || !Directory.Exists(folder)) return Problem("exporter.destination_missing", "folder", folder);
            return new List<Obj>();
        }

        /// <summary>The name, or its temporary file, exists as a file or a folder.</summary>
        private static bool Taken(string path)
        {
            foreach (var candidate in new[] { path, path + Partial })
            {
                if (File.Exists(candidate) || Directory.Exists(candidate)) return true;
            }
            return false;
        }

        /// <summary>
        /// Writes `&lt;name&gt;.partial`, checks its size, renames it to `name`; on any failure the temporary file is
        /// removed. The low-level step of WriteSeries and WriteFixed, which choose a free name first.
        /// </summary>
        public static Result Commit(string folder, string name, byte[] data)
        {
            var final = Join(folder, name);
            var temp = final + Partial;
            var step = "open";
            var created = false;
            long error = 0;
            try
            {
                using (var stream = new FileStream(temp, FileMode.CreateNew, FileAccess.Write, FileShare.None))
                {
                    created = true;
                    step = "write";
                    stream.Write(data, 0, data.Length);
                    stream.Flush();
                }
                step = "size";
                if (new FileInfo(temp).Length == data.Length)
                {
                    step = "rename";
                    File.Move(temp, final);
                    step = "";
                }
            }
            catch (IOException e)
            {
                error = e.HResult;
            }
            catch (UnauthorizedAccessException e)
            {
                error = e.HResult;
            }
            if (step != "") return Failed(name, step, error, temp, created);
            return Done(final, new List<Obj>());
        }

        /// <summary>
        /// The failure of a commit: `exporter.write_failed`, then the temporary file is removed when it was created; a
        /// removal that fails is said as `exporter.cleanup_failed` after it, naming the file, never hidden (E31).
        /// </summary>
        public static Result Failed(string name, string step, long error, string temp, bool created)
        {
            var problems = Problem("exporter.write_failed", "name", name, "step", step, "error", error);
            if (created)
            {
                var removed = TryDelete(temp);
                if (removed != 0) problems.AddRange(Problem("exporter.cleanup_failed", "name", name + Partial, "error", removed));
            }
            return Done("", problems);
        }

        private static long TryDelete(string path)
        {
            try { File.Delete(path); }
            catch (IOException e) { return e.HResult; }
            catch (UnauthorizedAccessException e) { return e.HResult; }
            return 0;
        }
    }
}
