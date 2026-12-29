using System;
using System.IO;
using ShipCheck.Exporters.Core;
using ShipCheck.Exporters.Core.Build;

namespace ShipCheck.Exporters.Xna.Tool
{
    /// <summary>
    /// `shipcheck-manifest --manifest-folder &lt;publish folder&gt;`, run after `dotnet publish`: writes
    /// `shipcheck.manifest.json` into the folder. It lists and hashes the files and runs none of them; an existing
    /// manifest is never overwritten. Exit code 0 written, 1 refused (the reason is printed), 2 wrong arguments.
    /// </summary>
    public static class ManifestTool
    {
        private const string Usage = "usage: shipcheck-manifest --manifest-folder <publish folder>";

        public static int Main(string[] args)
        {
            return Run(args, Console.Out, Console.Error);
        }

        public static int Run(string[] args, TextWriter output, TextWriter error)
        {
            if (args.Length != 2 || args[0] != "--manifest-folder" || args[1] == "")
            {
                error.WriteLine(Usage);
                return 2;
            }
            string folder;
            try { folder = Path.TrimEndingDirectorySeparator(Path.GetFullPath(args[1])); }
            catch (Exception e) when (e is ArgumentException || e is NotSupportedException || e is IOException)
            {
                error.WriteLine("shipcheck: the folder path is not valid: " + e.Message);
                return 2;
            }
            // The Core takes "/"; on Linux and macOS a backslash is part of a name.
            if (Path.DirectorySeparatorChar == '\\') folder = folder.Replace('\\', '/');
            var built = Builder.Write(new Obj().Set("root", folder).Set("signature", "shipcheck-xna " + Core.Version.Value));
            foreach (var note in built.Notes) error.WriteLine("shipcheck: " + Messages.Text(note));
            foreach (var problem in built.Problems) error.WriteLine("shipcheck: " + Messages.Text(problem));
            if (!built.Ok) return 1;
            output.WriteLine("shipcheck: wrote " + built.Path + " (" + Core.Text.Str(built.Summary["listed"]) + " file(s) listed)");
            return 0;
        }
    }
}
