using System.Collections.Generic;
using System.IO;

namespace ShipCheck.Exporters.Core.Build
{
    /// <summary>The outcome of a walk.</summary>
    public sealed class WalkResult
    {
        public bool Ok;
        public List<string> Paths = new List<string>();
        public long Walked, Ignored, Unlisted;
        public HashSet<string> Found = new HashSet<string>();
        public bool[] Hits = new bool[0];
        public List<Obj> Problems = new List<Obj>();
    }

    /// <summary>
    /// The walk of an exported build folder (docs/exporters.md 3.1). It lists the files below `root` as normalised
    /// relative paths, in a fixed order (names sorted in each folder, depth first, then the paths sorted), and keeps
    /// only what the manifest will list: never the manifest itself at the root, never a file that `ignore` covers,
    /// and, when `list` names a subset, only the files it matches. A link is not followed and not listed (it is
    /// counted in a note). Memory is bounded: at most `limit` + 1 paths are held, and a file that is only counted
    /// is never kept. Reference targets are looked up as the walk goes, so the check of a reference needs no list of
    /// every file.
    /// </summary>
    public static class Walk
    {
        public static WalkResult Run(string root, IList<string> ignore, IList<string> list, HashSet<string> targets, long limit, Notes notes)
        {
            var result = new WalkResult { Hits = new bool[list.Count] };
            var stack = new Stack<string>();
            stack.Push("");
            while (stack.Count > 0)
            {
                var folder = stack.Pop();
                List<string> files, folders;
                if (!Entries(root, folder, notes, out files, out folders))
                {
                    result.Problems = new List<Obj> { new Obj().Set("code", "exporter.file_unreadable").Set("path", folder != "" ? folder : ".") };
                    return result;
                }
                foreach (var name in files)
                {
                    var path = folder == "" ? name : folder + "/" + name;
                    var problem = File(path, ignore, list, targets, limit, result);
                    if (problem != null)
                    {
                        result.Problems = new List<Obj> { problem };
                        return result;
                    }
                }
                for (var i = folders.Count - 1; i >= 0; i--) stack.Push(folder == "" ? folders[i] : folder + "/" + folders[i]);
            }
            result.Paths.Sort(Text.Compare);
            result.Ok = true;
            return result;
        }

        /// <summary>One file: counted, looked up as a reference target, then ignored, left out of the subset, or kept. Returns the problem that stops the walk, null otherwise.</summary>
        private static Obj File(string path, IList<string> ignore, IList<string> list, HashSet<string> targets, long limit, WalkResult result)
        {
            if (path == Formats.Manifest.Name)
            {
                result.Found.Add(path);
                return null;
            }
            result.Walked++;
            if (targets.Contains(path)) result.Found.Add(path);
            foreach (var basePath in ignore)
            {
                if (Pattern.Covers(basePath, path))
                {
                    result.Ignored++;
                    return null;
                }
            }
            if (list.Count > 0)
            {
                var chosen = false;
                for (var i = 0; i < list.Count; i++)
                {
                    if (!Pattern.Matches(list[i], path)) continue;
                    result.Hits[i] = true;
                    chosen = true;
                }
                if (!chosen)
                {
                    result.Unlisted++;
                    return null;
                }
            }
            if (!Formats.Manifest.Normalized(path) || Text.Length(path) > Formats.Manifest.MaxPath)
            {
                return new Obj().Set("code", "exporter.path_invalid").Set("path", Text.Left(path, 200));
            }
            result.Paths.Add(path);
            if (result.Paths.Count > limit) return new Obj().Set("code", "exporter.limit_files").Set("limit", limit);
            return null;
        }

        /// <summary>The sorted file names and folder names of one folder of the build, links left out and noted.</summary>
        private static bool Entries(string root, string folder, Notes notes, out List<string> files, out List<string> folders)
        {
            files = new List<string>();
            folders = new List<string>();
            try
            {
                var info = new DirectoryInfo(folder == "" ? root : Sink.Join(root, folder));
                foreach (var entry in info.EnumerateFileSystemInfos())
                {
                    if ((entry.Attributes & FileAttributes.ReparsePoint) != 0)
                    {
                        notes.Note("exporter.link_skipped", "path", folder == "" ? entry.Name : folder + "/" + entry.Name);
                    }
                    else if ((entry.Attributes & FileAttributes.Directory) != 0)
                    {
                        folders.Add(entry.Name);
                    }
                    else
                    {
                        files.Add(entry.Name);
                    }
                }
            }
            catch (IOException) { return false; }
            catch (System.UnauthorizedAccessException) { return false; }
            files.Sort(Text.Compare);
            folders.Sort(Text.Compare);
            return true;
        }
    }
}
