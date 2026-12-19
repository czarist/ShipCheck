using System.Collections.Generic;
using System.IO;
using System.Text.RegularExpressions;
using ShipCheck.Exporters.Core;
using ShipCheck.Exporters.Core.Formats;
using Xunit;

namespace ShipCheck.Exporters.Tests
{
    /// <summary>
    /// The conformance vectors (docs/exporters.md 4.4), the same files the Godot core reads: the expected documents are
    /// pinned to the size and SHA-256 printed in the format documents; each model validates and the canonical writer
    /// turns it into those bytes exactly (the manifest: the same parsed content as docs/manifest.md 8.2); each model
    /// still equals its document; the streaming SHA-256 gives the build files of docs/manifest.md 8.1; every invalid
    /// case is refused with its problems.
    /// </summary>
    public class ConformanceTests
    {
        /// <summary>The number of cases of the seven invalid.json files: a vector that is dropped or skipped fails here.</summary>
        private const int ExpectedInvalidCases = 384;

        private static List<Obj> VectorList()
        {
            var vectors = new List<Obj>();
            foreach (Obj vector in (List<object>)Vectors.Index()["vectors"]) vectors.Add(vector);
            return vectors;
        }

        [Fact]
        public void Every_format_has_a_vector()
        {
            var seen = new HashSet<string>();
            foreach (var vector in VectorList()) seen.Add((string)vector["format"]);
            Assert.Equal(7, seen.Count);
            foreach (var id in FormatTable.Ids) Assert.True(seen.Contains(id), "a vector for " + id);
        }

        [Fact]
        public void The_expected_bytes_are_the_size_and_sha256_the_document_prints()
        {
            var pinned = 0;
            foreach (var vector in VectorList())
            {
                if ((string)vector["compare"] != "bytes") continue;
                var data = Env.ReadBytes(Env.Conformance + "/" + (string)vector["expected"]);
                var printed = Vectors.Printed((string)vector["document"], (Obj)vector["pin"]);
                Assert.True(printed.Item3 == 1, vector["expected"] + ": the pin is printed once in " + vector["document"]);
                Assert.True(data.Length == printed.Item1, vector["expected"] + " size");
                Assert.True(Hash.BytesSha256(data) == printed.Item2, vector["expected"] + " SHA-256");
                pinned++;
            }
            Assert.Equal(13, pinned);
        }

        [Fact]
        public void The_writer_produces_each_expected_document_byte_for_byte()
        {
            foreach (var vector in VectorList())
            {
                if ((string)vector["compare"] != "bytes") continue;
                var id = (string)vector["format"];
                var model = Vectors.LoadJson(Env.Conformance + "/" + (string)vector["model"]);
                Assert.True(Deep.Pairs(FormatTable.Validate(id, model)).Count == 0, vector["model"] + " validates");
                var expected = Env.ReadBytes(Env.Conformance + "/" + (string)vector["expected"]);
                var written = FormatTable.Write(id, (Obj)model);
                Assert.True(written.Length == expected.Length, vector["model"] + " written size");
                Assert.Equal(Hash.BytesSha256(expected), Hash.BytesSha256(written));
                Assert.Equal(expected, written);
                var encoded = Exporter.Encode(id, model);
                Assert.True(encoded.Ok, vector["model"] + " encodes");
                Assert.Equal(expected, encoded.Bytes);
            }
        }

        [Fact]
        public void The_manifest_is_the_parsed_content_of_the_document()
        {
            var vectors = VectorList();
            var vector = vectors[vectors.Count - 1];
            Assert.Equal("manifest", (string)vector["format"]);
            var block = Vectors.JsonBlock((string)vector["document"], (string)vector["block"]);
            Assert.StartsWith("{", block);
            var fromDocument = Model.FromJson(block).Value;
            var expected = Model.FromJson(Env.Read(Env.Conformance + "/" + (string)vector["expected"])).Value;
            Assert.True(Deep.Equal(expected, fromDocument), "the vector copy is the document's manifest");
            var model = Vectors.LoadJson(Env.Conformance + "/" + (string)vector["model"]);
            Assert.Empty(Manifest.Validate(model));
            var written = Model.FromJson(System.Text.Encoding.UTF8.GetString(Manifest.Write((Obj)model))).Value;
            Assert.True(Deep.Equal(written, fromDocument), "the written manifest, parsed");
        }

        [Fact]
        public void Each_model_still_equals_its_document()
        {
            foreach (var vector in VectorList())
            {
                var text = Env.Read(Env.Conformance + "/" + (string)vector["expected"]);
                var model = Vectors.LoadJson(Env.Conformance + "/" + (string)vector["model"]);
                Assert.True(Deep.Equal(model, Vectors.DocumentToModel((string)vector["format"], text)), vector["model"] + " is " + vector["expected"]);
            }
        }

        /// <summary>
        /// docs/manifest.md 8.1: each file is the content shown, then one LF; the streaming hash (in chunks of 7 bytes
        /// here, so every file takes several) gives the size and SHA-256 of the table, which are also the `size` and
        /// `sha256` of the manifest vector.
        /// </summary>
        [Fact]
        public void The_streaming_sha256_gives_the_build_files_of_the_document()
        {
            var text = Env.Read(Env.Repo + "/docs/manifest.md");
            var section = text.Substring(text.IndexOf("### 8.1 The files", System.StringComparison.Ordinal), 2000);
            var rows = Regex.Matches(section, "\\| `([^`]+)` \\| `([^`]+)` \\| (\\d+) \\| `([0-9a-f]{64})` \\|");
            Assert.Equal(7, rows.Count);
            var model = (Obj)Vectors.LoadJson(Env.Conformance + "/manifest/starfall.model.json");
            var listed = new Dictionary<string, Obj>();
            foreach (Obj file in (List<object>)model["files"]) listed[(string)file["path"]] = file;
            var folder = Env.Scratch("build-files");
            foreach (Match row in rows)
            {
                var path = folder + "/" + row.Groups[1].Value;
                Directory.CreateDirectory(Path.GetDirectoryName(path));
                File.WriteAllBytes(path, Text.Bytes(row.Groups[2].Value + "\n"));
                var hashed = Hash.FileSha256(path, 7);
                Assert.True(hashed.Size == long.Parse(row.Groups[3].Value), row.Groups[1].Value + " size");
                Assert.Equal(row.Groups[4].Value, hashed.Sha256);
                Assert.Equal(row.Groups[4].Value, (string)listed[row.Groups[1].Value]["sha256"]);
                Assert.Equal(hashed.Size, Check.N(listed[row.Groups[1].Value]["size"]));
            }
            Assert.False(Hash.FileSha256(folder + "/missing").Ok);
            Assert.Equal("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", Hash.BytesSha256(new byte[0]));
            Directory.Delete(folder, true);
        }

        [Fact]
        public void Every_invalid_case_is_refused_with_its_problems()
        {
            var cases = 0;
            foreach (string file in (List<object>)Vectors.Index()["invalid"])
            {
                var vectors = (Obj)Vectors.LoadJson(Env.Conformance + "/" + file);
                var id = (string)vectors["format"];
                Assert.True(FormatTable.Known(id), file + ": format " + id);
                foreach (Obj testCase in (List<object>)vectors["cases"])
                {
                    var basis = testCase.Has("model") ? testCase["model"] : ((Obj)vectors["bases"])[testCase.Has("base") ? (string)testCase["base"] : "base"];
                    var model = Vectors.Patched(basis, testCase);
                    var found = Deep.Pairs(FormatTable.Validate(id, model));
                    var expect = testCase["expect"];
                    var name = file + " " + testCase["name"];
                    var summary = expect as Obj;
                    if (summary != null)
                    {
                        Assert.True(found.Count == Check.N(summary["count"]), name + ": count " + found.Count);
                        Assert.True(Deep.Equal(found[0], summary["first"]), name + ": first");
                        Assert.True(Deep.Equal(found[found.Count - 1], summary["last"]), name + ": last");
                    }
                    else
                    {
                        Assert.True(Deep.Equal(found, expect), name + ": " + Text.Str(found.Count) + " problems");
                    }
                    cases++;
                }
            }
            Assert.Equal(ExpectedInvalidCases, cases);
        }
    }
}
