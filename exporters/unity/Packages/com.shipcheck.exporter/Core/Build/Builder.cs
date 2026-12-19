using System.Collections.Generic;
using System.IO;
using ShipCheck.Exporters.Core.Formats;

namespace ShipCheck.Exporters.Core.Build
{
    /// <summary>The outcome of a build: the model, or why not.</summary>
    public sealed class BuildResult
    {
        public bool Ok;
        public Obj Model = new Obj();
        public List<Obj> Problems = new List<Obj>();
        public List<Obj> Notes = new List<Obj>();
        public Obj Summary = new Obj();
        public string Path = "";
    }

    /// <summary>
    /// The build manifest exporter (docs/exporters.md 3.1, docs/manifest.md): walks an exported build folder, hashes
    /// every file it lists, checks the references the developer declared against that folder, and writes
    /// `shipcheck.manifest.json` into it through the validator, writer and sink. Plain data in, plain data out: no
    /// engine state, so an editor hook, a command and the tests all call it.
    ///
    /// Config (an Obj; every member optional but `root`):
    ///   root               the absolute build folder (the manifest is written there)
    ///   build              {name, version, platform}: labels, cleaned and cut; a `platform` outside its grammar is left out
    ///   rules              [{match, group, critical, required}]: path patterns, in order; the last rule that matches sets each member
    ///   list               [pattern]: list only the files these match (a subset is a valid manifest); `unexpected_report` must stay off
    ///   ignore             [path]: files and folders that are not listed and that `unexpected.report` never reports
    ///   unexpected_report  bool, default false (docs/manifest.md 3.4)
    ///   references         [{match, paths}]: the files each match refers to; every path must exist in the build
    ///   signature          the `x-exporter` label ("" for none; default `shipcheck-unity &lt;VERSION&gt;`)
    ///   max_files, chunk   test hooks: a lower file limit, a smaller read chunk for the SHA-256
    /// </summary>
    public static class Builder
    {
        public static readonly string[] Keys = { "root", "build", "rules", "list", "ignore", "unexpected_report", "references", "signature", "max_files", "chunk" };
        private static readonly string[] RuleKeys = { "match", "group", "critical", "required" };
        private static readonly string[] ReferenceKeys = { "match", "paths" };
        private static readonly string[] Labels = { "name", "version", "platform" };
        public const int MaxEntries = 1000;
        public const string DefaultGroup = "default";

        /// <summary>Builds the model of the manifest of the folder `config["root"]`, or says why not. Nothing is written.</summary>
        public static BuildResult Build(Obj config)
        {
            var notes = new Notes();
            var bad = Check(config);
            if (bad != "") return Failed(One(new Obj().Set("code", "exporter.config_invalid").Set("key", bad)), notes);
            var root = (string)config["root"];
            if (!Directory.Exists(root)) return Failed(One(new Obj().Set("code", "exporter.build_folder_missing").Set("folder", root)), notes);
            var rules = Items(config, "rules");
            var references = Items(config, "references");
            var targets = new HashSet<string>();
            foreach (Obj rule in references)
            {
                foreach (string target in (List<object>)rule["paths"]) targets.Add(target);
            }
            var list = Strings(config, "list");
            long limit = config.Has("max_files") ? Check_N(config["max_files"]) : Manifest.MaxFiles;
            var walk = Walk.Run(root, Strings(config, "ignore"), list, targets, limit, notes);
            if (!walk.Ok) return Failed(walk.Problems, notes);
            for (var i = 0; i < list.Count; i++)
            {
                if (!walk.Hits[i]) notes.Note("exporter.pattern_unmatched", "pattern", list[i]);
            }
            var paths = walk.Paths;
            var files = Entries(paths, rules, notes);
            var linked = References(paths, files, references, notes);
            if (linked != null) return Failed(One(linked), notes);
            var missing = Missing(paths, files, walk.Found);
            if (missing != null) return Failed(One(missing), notes);
            var unreadable = Hash(root, paths, files, config.Has("chunk") ? (int)Check_N(config["chunk"]) : Core.Hash.Chunk);
            if (unreadable != null) return Failed(One(unreadable), notes);
            var model = ModelOf(config, files, notes);
            var problems = Manifest.Validate(model);
            if (problems.Count > 0) return Failed(problems, notes);
            long bytes = 0;
            foreach (Obj file in files) bytes += (long)file["size"];
            var summary = new Obj().Set("walked", walk.Walked).Set("listed", (long)files.Count).Set("ignored", walk.Ignored).Set("unlisted", walk.Unlisted).Set("bytes", bytes);
            return new BuildResult { Ok = true, Model = model, Notes = notes.All(), Summary = summary };
        }

        /// <summary>`Build`, then the writer and sink: `shipcheck.manifest.json` in the build folder, never overwritten.</summary>
        public static BuildResult Write(Obj config)
        {
            var built = Build(config);
            if (!built.Ok) return built;
            var written = Exporter.Write("manifest", built.Model, (string)config["root"]);
            built.Ok = written.Ok;
            built.Path = written.Path;
            built.Problems = written.Problems;
            return built;
        }

        private static long Check_N(object value) { return Core.Check.N(value); }

        private static List<Obj> One(Obj problem) { return new List<Obj> { problem }; }

        private static BuildResult Failed(List<Obj> problems, Notes notes)
        {
            return new BuildResult { Ok = false, Problems = problems, Notes = notes.All() };
        }

        private static List<object> Items(Obj config, string key)
        {
            return config.Has(key) ? (List<object>)config[key] : new List<object>();
        }

        private static List<string> Strings(Obj config, string key)
        {
            var list = new List<string>();
            foreach (var item in Items(config, key)) list.Add((string)item);
            return list;
        }

        /// <summary>The first member of the config that is wrong, "" when it is right.</summary>
        private static string Check(Obj config)
        {
            foreach (var key in config.Keys)
            {
                if (System.Array.IndexOf(Keys, key) < 0) return key;
            }
            var root = config.Get("root") as string;
            if (root == null || !Sink.IsAbsolute(root)) return "root";
            foreach (var key in new[] { "build", "signature", "max_files", "chunk", "unexpected_report" })
            {
                if (config.Has(key) && !Typed(key, config[key])) return key;
            }
            foreach (var key in new[] { "rules", "list", "ignore", "references" })
            {
                if (!config.Has(key)) continue;
                var items = config[key] as List<object>;
                if (items == null || items.Count > MaxEntries) return key;
            }
            foreach (var rule in Items(config, "rules"))
            {
                if (!Rule(rule)) return "rules";
            }
            foreach (var pattern in Items(config, "list"))
            {
                if (!Pattern.Valid(pattern)) return "list";
            }
            foreach (var basePath in Items(config, "ignore"))
            {
                if (!PathOk(basePath)) return "ignore";
            }
            if (config.Has("unexpected_report") && (bool)config["unexpected_report"] && Items(config, "list").Count > 0) return "unexpected_report";
            foreach (var rule in Items(config, "references"))
            {
                if (!Reference(rule)) return "references";
            }
            return "";
        }

        private static bool Typed(string key, object value)
        {
            if (key == "build") return value is Obj && LabelsOk((Obj)value);
            if (key == "signature") return value is string && Core.Check.Printable((string)value);
            if (key == "unexpected_report") return value is bool;
            long number;
            return Core.Check.TryInt(value, out number) && number >= 1 && (key != "max_files" || number <= Manifest.MaxFiles);
        }

        private static bool LabelsOk(Obj labels)
        {
            foreach (var key in labels.Keys)
            {
                if (System.Array.IndexOf(Labels, key) < 0 || !(labels[key] is string)) return false;
            }
            return true;
        }

        /// <summary>A normalised relative path of the settings (docs/manifest.md 3.6).</summary>
        private static bool PathOk(object value)
        {
            var text = value as string;
            return text != null && Manifest.Normalized(text) && Text.Length(text) <= Manifest.MaxPath;
        }

        /// <summary>A rule: an Obj of the allowed members, a valid `match` pattern, a group in its grammar, booleans.</summary>
        private static bool Rule(object value)
        {
            if (!Members(value, RuleKeys)) return false;
            var rule = (Obj)value;
            if (rule.Has("group") && (!(rule["group"] is string) || !Core.Check.Matches(Manifest.Group, (string)rule["group"]))) return false;
            foreach (var flag in new[] { "critical", "required" })
            {
                if (rule.Has(flag) && !(rule[flag] is bool)) return false;
            }
            return true;
        }

        private static bool Reference(object value)
        {
            if (!Members(value, ReferenceKeys)) return false;
            var paths = ((Obj)value).Get("paths") as List<object>;
            if (paths == null || paths.Count == 0 || paths.Count > MaxEntries) return false;
            foreach (var target in paths)
            {
                if (!PathOk(target)) return false;
            }
            return true;
        }

        /// <summary>An Obj of the allowed members only, with a valid `match` pattern.</summary>
        private static bool Members(object value, string[] allowed)
        {
            var rule = value as Obj;
            if (rule == null) return false;
            foreach (var key in rule.Keys)
            {
                if (System.Array.IndexOf(allowed, key) < 0) return false;
            }
            return Pattern.Valid(rule.Get("match"));
        }

        /// <summary>One entry per listed path, with the members the rules gave it (the last matching rule wins each).</summary>
        private static List<object> Entries(List<string> paths, List<object> rules, Notes notes)
        {
            var used = new bool[rules.Count];
            var files = new List<object>();
            foreach (var path in paths)
            {
                var file = new Obj().Set("path", path);
                for (var i = 0; i < rules.Count; i++)
                {
                    var rule = (Obj)rules[i];
                    if (!Pattern.Matches((string)rule["match"], path)) continue;
                    used[i] = true;
                    foreach (var key in new[] { "group", "critical", "required" })
                    {
                        if (rule.Has(key)) file[key] = rule[key];
                    }
                }
                files.Add(file);
            }
            for (var i = 0; i < rules.Count; i++)
            {
                if (!used[i]) notes.Note("exporter.pattern_unmatched", "pattern", (string)((Obj)rules[i])["match"]);
            }
            return files;
        }

        /// <summary>
        /// Adds the declared references to the files they match. Returns null or the problem of a manifest that would
        /// hold more references than the format allows (stopped before the memory is spent, not after).
        /// </summary>
        private static Obj References(List<string> paths, List<object> files, List<object> references, Notes notes)
        {
            long total = 0;
            var used = new bool[references.Count];
            for (var at = 0; at < files.Count; at++)
            {
                for (var i = 0; i < references.Count; i++)
                {
                    var reference = (Obj)references[i];
                    if (!Pattern.Matches((string)reference["match"], paths[at])) continue;
                    used[i] = true;
                    var targets = (List<object>)reference["paths"];
                    total += targets.Count;
                    if (total > Manifest.MaxAllReferences)
                    {
                        return new Obj().Set("code", Problems.Code).Set("problem", "too_many_items").Set("pointer", "/files/" + Text.Str(at) + "/references");
                    }
                    var file = (Obj)files[at];
                    if (!file.Has("references")) file["references"] = new List<object>();
                    ((List<object>)file["references"]).AddRange(targets);
                }
            }
            for (var i = 0; i < references.Count; i++)
            {
                if (!used[i]) notes.Note("exporter.pattern_unmatched", "pattern", (string)((Obj)references[i])["match"]);
            }
            return null;
        }

        /// <summary>
        /// The first reference whose target is in neither the walked build folder nor the manifest's own path, with the
        /// number of such references; null when every one exists. The check is against the folder, never against the
        /// list of listed files (docs/manifest.md 3.5).
        /// </summary>
        private static Obj Missing(List<string> paths, List<object> files, HashSet<string> found)
        {
            Obj first = null;
            long count = 0;
            for (var at = 0; at < files.Count; at++)
            {
                var targets = ((Obj)files[at]).Get("references") as List<object>;
                if (targets == null) continue;
                foreach (string target in targets)
                {
                    if (target == Manifest.Name || found.Contains(target)) continue;
                    count++;
                    if (first == null) first = new Obj().Set("code", "exporter.reference_missing").Set("file", paths[at]).Set("target", target).Set("count", 0L);
                }
            }
            if (first != null) first["count"] = count;
            return first;
        }

        /// <summary>Size and SHA-256 of every listed file, streamed. Returns null or the problem of the first unreadable one.</summary>
        private static Obj Hash(string root, List<string> paths, List<object> files, int chunk)
        {
            for (var at = 0; at < files.Count; at++)
            {
                var digest = Core.Hash.FileSha256(Sink.Join(root, paths[at]), chunk);
                if (!digest.Ok) return new Obj().Set("code", "exporter.file_unreadable").Set("path", paths[at]);
                var file = (Obj)files[at];
                file["size"] = digest.Size;
                file["sha256"] = digest.Sha256;
                Defaults(file);
            }
            return null;
        }

        /// <summary>The members the format has a default for are left out when they equal it.</summary>
        private static void Defaults(Obj file)
        {
            if (file.Has("group") && (string)file["group"] == DefaultGroup) file.Remove("group");
            if (file.Has("critical") && (bool)file["critical"] == false) file.Remove("critical");
            if (file.Has("required") && (bool)file["required"] == true) file.Remove("required");
        }

        private static Obj ModelOf(Obj config, List<object> files, Notes notes)
        {
            var model = new Obj().Set("files", files);
            var signature = config.Has("signature") ? (string)config["signature"] : Exporter.Signature();
            if (signature != "") model.Set(Core.Check.ExporterMember, signature);
            var build = BuildLabels(config.Get("build") as Obj ?? new Obj(), notes);
            if (build.Count > 0) model.Set("build", build);
            var ignore = Items(config, "ignore");
            var report = config.Has("unexpected_report") && (bool)config["unexpected_report"];
            if (report || ignore.Count > 0)
            {
                var unexpected = new Obj().Set("report", report);
                if (ignore.Count > 0) unexpected.Set("ignore", ignore);
                model.Set("unexpected", unexpected);
            }
            return model;
        }

        /// <summary>
        /// The labels of `build`: control characters removed and cut to the member's own length (a label may be altered
        /// where an id may not), an empty one left out; a platform outside its grammar left out, and said.
        /// </summary>
        private static Obj BuildLabels(Obj labels, Notes notes)
        {
            var build = new Obj();
            var name = Core.Check.CleanLabel(labels.Has("name") ? (string)labels["name"] : "", Core.Check.LabelMax);
            if (name != "") build.Set("name", name);
            var version = Core.Check.CleanLabel(labels.Has("version") ? (string)labels["version"] : "", Manifest.VersionMax);
            if (version != "") build.Set("version", version);
            var platform = labels.Has("platform") ? (string)labels["platform"] : "";
            if (platform != "")
            {
                if (Core.Check.Matches(Manifest.Platform, platform)) build.Set("platform", platform);
                else notes.Note("exporter.platform_omitted", "platform", Text.Left(platform, 64));
            }
            return build;
        }
    }
}
