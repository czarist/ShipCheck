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
    /// counted in a note). Memory is bounded: at most `limit` + 1 paths are held, a file that is only counted is
    /// counted as it is met and its name is never kept, and the names of one folder that the manifest will list are cut to
    /// `limit` + 1 as they come (E31). Reference targets are looked up as the walk goes, so the check of a reference needs no list of
    /// every file.
    /// </summary>
    public static class Walk
    {
        /// <summary>The most names one folder ever held at once (a test reads it to see that the cut happens while walking, not at the end).</summary>
        public static int PeakNames;

        public static WalkResult Run(string root, IList<string> ignore, IList<string> list, HashSet<string> targets, long limit, Notes notes)
        {
            var result = new WalkResult { Hits = new bool[list.Count] };
            var stack = new Stack<string>();
            stack.Push("");
            while (stack.Count > 0)
            {
                var folder = stack.Pop();
                List<string> files, folders;
                if (!FolderNames(root, folder, notes, ignore, list, targets, limit, result, out files, out folders))
                {
                    result.Problems = new List<Obj> { new Obj().Set("code", "exporter.file_unreadable").Set("path", folder != "" ? folder : ".") };
                    return result;
                }
                foreach (var name in files)
                {
                    var path = folder == "" ? name : folder + "/" + name;
                    var problem = Admit(path, limit, result);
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

        /// <summary>One file: counted, looked up as a reference target, then ignored, left out of the subset, or kept. Returns whether the manifest will list it (the walk then keeps its name; any other file is only counted).</summary>
        private static bool Count(string path, IList<string> ignore, IList<string> list, HashSet<string> targets, WalkResult result)
        {
            if (path == Formats.Manifest.Name)
            {
                result.Found.Add(path);
                return false;
            }
            result.Walked++;
            if (targets.Contains(path)) result.Found.Add(path);
            foreach (var basePath in ignore)
            {
                if (Pattern.Covers(basePath, path))
                {
                    result.Ignored++;
                    return false;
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
                    return false;
                }
            }
            return true;
        }

        /// <summary>A file the manifest will list: its path must be listable and the limit not passed. Returns the problem that stops the walk, null otherwise.</summary>
        private static Obj Admit(string path, long limit, WalkResult result)
        {
            if (!Formats.Manifest.Normalized(path) || Text.Length(path) > Formats.Manifest.MaxPath)
            {
                return new Obj().Set("code", "exporter.path_invalid").Set("path", Text.Left(path, 200));
            }
            result.Paths.Add(path);
            if (result.Paths.Count > limit) return new Obj().Set("code", "exporter.limit_files").Set("limit", limit);
            return null;
        }

        /// <summary>
        /// The sorted names of the files of one folder that the manifest will list (at most `limit` + 1, the smallest by
        /// code point: the walk cannot go past the limit), and the sorted folder names. Every other file is counted as it
        /// is met and its name is not kept, so a folder of a million ignored files holds none. Links are left out and noted. Public so that a test can
        /// look at what one folder keeps (the memory bound of E31).
        /// </summary>
        public static bool FolderNames(string root, string folder, Notes notes, IList<string> ignore, IList<string> list, HashSet<string> targets, long limit, WalkResult result, out List<string> files, out List<string> folders)
        {
            files = new List<string>();
            folders = new List<string>();
            var room = limit + 1;
            try
            {
                var info = new DirectoryInfo(folder == "" ? root : Sink.Join(root, folder));
                foreach (var entry in info.EnumerateFileSystemInfos())
                {
                    var relative = folder == "" ? entry.Name : folder + "/" + entry.Name;
                    if ((entry.Attributes & FileAttributes.ReparsePoint) != 0)
                    {
                        notes.Note("exporter.link_skipped", "path", relative);
                    }
                    else if ((entry.Attributes & FileAttributes.Directory) != 0)
                    {
                        folders.Add(entry.Name);
                    }
                    else if (Count(relative, ignore, list, targets, result))
                    {
                        files.Add(entry.Name);
                        if (files.Count > PeakNames) PeakNames = files.Count;
                        if (files.Count >= 2 * room)
                        {
                            files.Sort(Text.Compare);
                            files.RemoveRange((int)room, files.Count - (int)room);
                        }
                    }
                }
            }
            catch (IOException) { return false; }
            catch (System.UnauthorizedAccessException) { return false; }
            files.Sort(Text.Compare);
            if (files.Count > room) files.RemoveRange((int)room, files.Count - (int)room);
            folders.Sort(Text.Compare);
            return true;
        }
    }
}
