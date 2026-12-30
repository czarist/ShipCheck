using System;
using System.Collections.Generic;
using System.IO;
using System.Text;
using System.Text.Json;
using ShipCheck.Exporters.Core;
using ShipCheck.Exporters.Core.Build;

namespace ShipCheck.Exporters.Xna.Tool
{
    /// <summary>
    /// `shipcheck-manifest --manifest-folder &lt;publish folder&gt; [--settings &lt;file.json&gt;]`, run after `dotnet publish`:
    /// writes `shipcheck.manifest.json` into the folder. It lists and hashes the files and runs none of them; an existing
    /// manifest is never overwritten. The settings file is a JSON object with any of the members of the Core's builder
    /// that a developer chooses: `build`, `rules`, `list`, `ignore`, `unexpected_report`, `references`. Exit code 0
    /// written, 1 refused (the reason is printed), 2 wrong arguments.
    /// </summary>
    public static class ManifestTool
    {
        private const string Usage = "usage: shipcheck-manifest --manifest-folder <publish folder> [--settings <file.json>]";
        private const int MaxSettingsBytes = 1024 * 1024;
        private static readonly string[] SettingsKeys = { "build", "rules", "list", "ignore", "unexpected_report", "references" };

        public static int Main(string[] args)
        {
            return Run(args, Console.Out, Console.Error);
        }

        public static int Run(string[] args, TextWriter output, TextWriter error)
        {
            if (!Arguments(args, out var published, out var settings))
            {
                error.WriteLine(Usage);
                return 2;
            }
            string folder;
            try { folder = Path.TrimEndingDirectorySeparator(Path.GetFullPath(published)); }
            catch (Exception e) when (e is ArgumentException || e is NotSupportedException || e is IOException)
            {
                Line(error, "the folder path is not valid: " + e.Message);
                return 2;
            }
            // The Core takes "/"; on Linux and macOS a backslash is part of a name.
            if (Path.DirectorySeparatorChar == '\\') folder = folder.Replace('\\', '/');
            var config = new Obj();
            if (settings != "")
            {
                var wrong = Read(settings, config);
                if (wrong != null)
                {
                    Line(error, Messages.Text(new Obj().Set("code", "exporter.config_invalid").Set("key", wrong)));
                    return 1;
                }
            }
            var built = Builder.Write(config.Set("root", folder).Set("signature", "shipcheck-xna " + Core.Version.Value));
            foreach (var note in built.Notes) Line(error, Messages.Text(note));
            foreach (var problem in built.Problems) Line(error, Messages.Text(problem));
            if (!built.Ok) return 1;
            Line(output, "wrote " + built.Path + " (" + Core.Text.Str(built.Summary["listed"]) + " file(s) listed)");
            return 0;
        }

        /// <summary>The two options, each at most once and with a value; the folder is required.</summary>
        private static bool Arguments(string[] args, out string folder, out string settings)
        {
            folder = settings = "";
            if (args.Length % 2 != 0) return false;
            for (var i = 0; i < args.Length; i += 2)
            {
                if (args[i + 1] == "") return false;
                if (args[i] == "--manifest-folder" && folder == "") folder = args[i + 1];
                else if (args[i] == "--settings" && settings == "") settings = args[i + 1];
                else return false;
            }
            return folder != "";
        }

        /// <summary>One line of the tool: a control character in a key, a value or a file name is written as `\uXXXX`.</summary>
        private static void Line(TextWriter to, string text)
        {
            var line = new StringBuilder("shipcheck: ");
            foreach (var c in text)
            {
                if (char.IsControl(c)) line.Append("\\u").Append(((int)c).ToString("x4"));
                else line.Append(c);
            }
            to.WriteLine(line.ToString());
        }

        /// <summary>
        /// The members of the settings file into `config`; returns what is wrong (a key may be the empty string), null when it is right. At most
        /// the limit
        /// and one byte more are read, whatever length the file system reports (a device reports 0), and a file that
        /// cannot be sought (a pipe) is refused. .NET cannot tell a named pipe before opening it, so one with no writer
        /// blocks the tool, as in the Unity manifest walk.
        /// </summary>
        private static string Read(string path, Obj config)
        {
            string text;
            try
            {
                var bytes = new byte[MaxSettingsBytes + 1];
                int length;
                using (var file = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.Read))
                {
                    if (!file.CanSeek) return "settings";
                    length = file.ReadAtLeast(bytes, bytes.Length, false);
                }
                if (length > MaxSettingsBytes) return "settings";
                text = new UTF8Encoding(false, true).GetString(bytes, 0, length);
            }
            catch (Exception e) when (e is ArgumentException || e is NotSupportedException || e is IOException || e is UnauthorizedAccessException)
            {
                return "settings";
            }
            text = text.TrimStart('\uFEFF');
            var parsed = Model.FromJson(text);
            var members = parsed.Ok ? parsed.Value as Obj : null;
            if (members == null) return "settings";
            var repeated = Repeated(text);
            if (repeated != null) return repeated;
            foreach (var pair in members)
            {
                if (Array.IndexOf(SettingsKeys, pair.Key) < 0) return pair.Key;
                config[pair.Key] = pair.Value;
            }
            return null;
        }

        /// <summary>A key that one object holds twice (the Core keeps the last one), "settings" when it cannot be said, null when none.</summary>
        private static string Repeated(string text)
        {
            try
            {
                using (var document = JsonDocument.Parse(text, new JsonDocumentOptions { MaxDepth = 64 })) return Repeated(document.RootElement);
            }
            catch (Exception e) when (e is JsonException || e is InvalidOperationException)
            {
                return "settings";
            }
        }

        private static string Repeated(JsonElement element)
        {
            if (element.ValueKind == JsonValueKind.Object)
            {
                var names = new HashSet<string>(StringComparer.Ordinal);
                foreach (var member in element.EnumerateObject())
                {
                    var found = names.Add(member.Name) ? Repeated(member.Value) : member.Name;
                    if (found != null) return found;
                }
            }
            else if (element.ValueKind == JsonValueKind.Array)
            {
                foreach (var item in element.EnumerateArray())
                {
                    var found = Repeated(item);
                    if (found != null) return found;
                }
            }
            return null;
        }
    }
}
