// The conformance vectors (docs/exporters.md 4.4), the same files the Godot and Unity cores read: the expected
// documents are pinned to the size and SHA-256 printed in the format documents; each model validates and the
// canonical writer turns it into those bytes exactly (the manifest: the same parsed content as docs/manifest.md
// 8.2); each model still equals its document; the streaming SHA-256 gives the build files of docs/manifest.md 8.1;
// every invalid case is refused with its problems.

#include <filesystem>
#include <regex>

#include "Core/Check.h"
#include "Core/Exporter.h"
#include "Core/Formats/Manifest.h"
#include "Core/Hash.h"
#include "doctest/doctest.h"
#include "support.h"

using namespace shipcheck::exporters;
using namespace shipcheck::exporters::tests;

namespace {

// The number of cases of the seven invalid.json files: a vector that is dropped or skipped fails here.
constexpr std::size_t kExpectedInvalidCases = 384;

Value Vector(const Value& index, std::size_t i) { return index.Get("vectors").At(i); }

}  // namespace

TEST_CASE("every format has a vector") {
  const Value index = Vectors::Index();
  const Value& vectors = index.Get("vectors");
  std::size_t seen = 0;
  for (const std::string_view id : FormatTable::Ids) {
    bool found = false;
    for (std::size_t i = 0; i < vectors.Size(); i++) found = found || vectors.At(i).Get("format").AsString() == id;
    CHECK_MESSAGE(found, "a vector for " << id);
    seen += found ? 1 : 0;
  }
  CHECK(seen == 7);
}

TEST_CASE("the expected bytes are the size and sha256 the document prints") {
  const Value index = Vectors::Index();
  int pinned = 0;
  for (std::size_t i = 0; i < index.Get("vectors").Size(); i++) {
    const Value vector = Vector(index, i);
    if (vector.Get("compare").AsString() != "bytes") continue;
    const std::string name = vector.Get("expected").AsString();
    const std::string data = Env::Read(Env::Conformance() + "/" + name);
    const Pinned printed = Vectors::Printed(vector.Get("document").AsString(), vector.Get("pin"));
    CHECK_MESSAGE(printed.matches == 1, name << ": the pin is printed once in " << vector.Get("document").AsString());
    CHECK_MESSAGE(static_cast<std::int64_t>(data.size()) == printed.size, name << " size");
    CHECK_MESSAGE(Hash::BytesSha256(data) == printed.sha256, name << " SHA-256");
    pinned++;
  }
  CHECK(pinned == 13);
}

TEST_CASE("the writer produces each expected document byte for byte") {
  const Value index = Vectors::Index();
  for (std::size_t i = 0; i < index.Get("vectors").Size(); i++) {
    const Value vector = Vector(index, i);
    if (vector.Get("compare").AsString() != "bytes") continue;
    const std::string id = vector.Get("format").AsString();
    const std::string name = vector.Get("model").AsString();
    const Value model = Vectors::Load(Env::Conformance() + "/" + name);
    CHECK_MESSAGE(FormatTable::Validate(id, model).empty(), name << " validates");
    const std::string expected = Env::Read(Env::Conformance() + "/" + vector.Get("expected").AsString());
    const std::string written = FormatTable::Write(id, model);
    CHECK_MESSAGE(written.size() == expected.size(), name << " written size");
    CHECK_MESSAGE(Hash::BytesSha256(written) == Hash::BytesSha256(expected), name << " SHA-256");
    CHECK_MESSAGE(written == expected, name << " bytes");
    const Encoded encoded = Exporter::Encode(id, model);
    CHECK_MESSAGE(encoded.ok, name << " encodes");
    CHECK_MESSAGE(encoded.bytes == expected, name << " encoded bytes");
  }
}

TEST_CASE("the manifest is the parsed content of the document") {
  const Value index = Vectors::Index();
  const std::size_t last = index.Get("vectors").Size() - 1;
  const Value vector = Vector(index, last);
  REQUIRE(vector.Get("format").AsString() == "manifest");
  const std::string block = Vectors::JsonBlock(vector.Get("document").AsString(), vector.Get("block").AsString());
  REQUIRE(block.rfind("{", 0) == 0);
  const Value fromDocument = Model::FromJson(block).value;
  const Value expected = Model::FromJson(Env::Read(Env::Conformance() + "/" + vector.Get("expected").AsString())).value;
  CHECK_MESSAGE(expected.Equals(fromDocument), "the vector copy is the document's manifest");
  const Value model = Vectors::Load(Env::Conformance() + "/" + vector.Get("model").AsString());
  CHECK(Manifest::Validate(model).empty());
  const Value written = Model::FromJson(Manifest::Write(model)).value;
  CHECK_MESSAGE(written.Equals(fromDocument), "the written manifest, parsed");
}

TEST_CASE("each model still equals its document") {
  const Value index = Vectors::Index();
  for (std::size_t i = 0; i < index.Get("vectors").Size(); i++) {
    const Value vector = Vector(index, i);
    const std::string text = Env::Read(Env::Conformance() + "/" + vector.Get("expected").AsString());
    const Value model = Vectors::Load(Env::Conformance() + "/" + vector.Get("model").AsString());
    CHECK_MESSAGE(model.Equals(Vectors::DocumentToModel(vector.Get("format").AsString(), text)),
                  vector.Get("model").AsString() << " is " << vector.Get("expected").AsString());
  }
}

// docs/manifest.md 8.1: each file is the content shown, then one LF; the streaming hash (in chunks of 7 bytes here,
// so every file takes several) gives the size and SHA-256 of the table, which are also the `size` and `sha256` of the
// manifest vector.
TEST_CASE("the streaming sha256 gives the build files of the document") {
  const std::string text = Env::Read(Env::Repo() + "/docs/manifest.md");
  const std::size_t at = text.find("### 8.1 The files");
  REQUIRE(at != std::string::npos);
  const std::string section = text.substr(at, 2000);
  const std::regex rowPattern("\\| `([^`]+)` \\| `([^`]+)` \\| ([0-9]+) \\| `([0-9a-f]{64})` \\|");
  std::vector<std::smatch> rows;
  for (auto it = std::sregex_iterator(section.begin(), section.end(), rowPattern); it != std::sregex_iterator(); ++it) rows.push_back(*it);
  REQUIRE(rows.size() == 7);
  const Value model = Vectors::Load(Env::Conformance() + "/manifest/starfall.model.json");
  const Value& listed = model.Get("files");
  const std::string folder = Env::Scratch("build-files");
  for (const std::smatch& row : rows) {
    const std::string path = folder + "/" + row[1].str();
    std::filesystem::create_directories(std::filesystem::path(path).parent_path());
    Env::Write(path, row[2].str() + "\n");
    const Hash::FileHash hashed = Hash::FileSha256(path, 7);
    CHECK_MESSAGE(hashed.ok, row[1].str());
    CHECK_MESSAGE(hashed.size == std::stoll(row[3].str()), row[1].str() << " size");
    CHECK_MESSAGE(hashed.sha256 == row[4].str(), row[1].str() << " sha256");
    bool found = false;
    for (std::size_t f = 0; f < listed.Size(); f++) {
      if (listed.At(f).Get("path").AsString() != row[1].str()) continue;
      found = true;
      CHECK(listed.At(f).Get("sha256").AsString() == row[4].str());
      CHECK(listed.At(f).Get("size").AsInt() == hashed.size);
    }
    CHECK_MESSAGE(found, row[1].str() << " is in the manifest vector");
  }
  CHECK_FALSE(Hash::FileSha256(folder + "/missing").ok);
  CHECK(Hash::BytesSha256("") == "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855");
  Env::Remove(folder);
}

TEST_CASE("every invalid case is refused with its problems") {
  const Value index = Vectors::Index();
  std::size_t cases = 0;
  const Value& files = index.Get("invalid");
  for (std::size_t f = 0; f < files.Size(); f++) {
    const std::string file = files.At(f).AsString();
    const Value vectors = Vectors::Load(Env::Conformance() + "/" + file);
    const std::string id = vectors.Get("format").AsString();
    CHECK_MESSAGE(FormatTable::Known(id), file << ": format " << id);
    const Value& list = vectors.Get("cases");
    for (std::size_t c = 0; c < list.Size(); c++) {
      const Value& testCase = list.At(c);
      const Value& basis = testCase.Has("model")
                               ? testCase.Get("model")
                               : vectors.Get("bases").Get(testCase.Has("base") ? testCase.Get("base").AsString() : "base");
      const Value model = Vectors::Patched(basis, testCase);
      const Value found = Pairs(FormatTable::Validate(id, model));
      const Value& expect = testCase.Get("expect");
      const std::string name = file + " " + testCase.Get("name").AsString();
      if (expect.IsObject()) {
        CHECK_MESSAGE(static_cast<std::int64_t>(found.Size()) == expect.Get("count").AsInt(), name << ": count " << found.Size());
        if (found.Size() > 0) {
          CHECK_MESSAGE(found.At(0).Equals(expect.Get("first")), name << ": first");
          CHECK_MESSAGE(found.At(found.Size() - 1).Equals(expect.Get("last")), name << ": last");
        }
      } else {
        CHECK_MESSAGE(found.Equals(expect), name << ": " << found.Size() << " problems");
      }
      cases++;
    }
  }
  CHECK(cases == kExpectedInvalidCases);
}

TEST_CASE("every conformance vector goes through the public entry point to the pinned bytes") {
  const Value index = Vectors::Index();
  int written = 0;
  for (std::size_t i = 0; i < index.Get("vectors").Size(); i++) {
    const Value vector = Vector(index, i);
    if (vector.Get("compare").AsString() != "bytes") continue;
    const Value model = Vectors::Load(Env::Conformance() + "/" + vector.Get("model").AsString());
    const std::string folder = Env::Scratch("acceptance");
    const Result result = Exporter::Write(vector.Get("format").AsString(), model, folder, "v");
    CHECK_MESSAGE(result.ok, vector.Get("model").AsString());
    CHECK(Env::Read(result.path) == Env::Read(Env::Conformance() + "/" + vector.Get("expected").AsString()));
    CHECK_FALSE(Env::Exists(result.path + Sink::Partial));
    Env::Remove(folder);
    written++;
  }
  CHECK(written == 13);
}
