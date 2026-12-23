// SHA-256 against the FIPS 180-4 vectors, streamed in every possible split, and over files.

#include <filesystem>
#include <string>

#include "Core/Hash.h"
#include "doctest/doctest.h"
#include "support.h"

using namespace shipcheck::exporters;
using namespace shipcheck::exporters::tests;

TEST_CASE("sha256 gives the standard vectors") {
  CHECK(Hash::BytesSha256("") == "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855");
  CHECK(Hash::BytesSha256("abc") == "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
  CHECK(Hash::BytesSha256("abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq") ==
        "248d6a61d20638b8e5c026930c3e6039a33ce45964ff2167f6ecedd419db06c1");
  CHECK(Hash::BytesSha256(std::string(1000000, 'a')) == "cdc76e5c9914fb9281a1c7e284d73e67f1809a48a497200e046d39ccc7112cd0");
}

TEST_CASE("sha256 is the same however the bytes are fed") {
  std::string data;
  for (int i = 0; i < 300; i++) data.push_back(static_cast<char>(i * 7));
  const std::string whole = Hash::BytesSha256(data);
  const unsigned char* bytes = reinterpret_cast<const unsigned char*>(data.data());
  for (std::size_t first = 0; first <= data.size(); first += 13) {
    Sha256 sha;
    sha.Update(bytes, first);
    sha.Update(bytes + first, data.size() - first);
    CHECK_MESSAGE(sha.Finish() == whole, "split at " << first);
  }
  // The padding lands in the same block, in the next block, and exactly at the end of a block.
  for (const std::size_t size : {std::size_t{55}, std::size_t{56}, std::size_t{57}, std::size_t{63}, std::size_t{64}, std::size_t{65},
                                 std::size_t{119}, std::size_t{120}}) {
    Sha256 once;
    once.Update(bytes, size);
    const std::string expected = once.Finish();
    Sha256 bytewise;
    for (std::size_t i = 0; i < size; i++) bytewise.Update(bytes + i, 1);
    CHECK_MESSAGE(bytewise.Finish() == expected, size << " bytes");
  }
}

TEST_CASE("a file is hashed in chunks and never read whole") {
  const std::string folder = Env::Scratch("hash");
  std::string data(100000, 'x');
  for (std::size_t i = 0; i < data.size(); i += 97) data[i] = static_cast<char>(i);
  Env::Write(folder + "/big.bin", data);
  const Hash::FileHash plain = Hash::FileSha256(folder + "/big.bin");
  CHECK(plain.ok);
  CHECK(plain.size == 100000);
  CHECK(plain.sha256 == Hash::BytesSha256(data));
  for (const std::size_t chunk : {std::size_t{1}, std::size_t{7}, std::size_t{4096}, std::size_t{100000}, std::size_t{100001}}) {
    const Hash::FileHash hashed = Hash::FileSha256(folder + "/big.bin", chunk);
    CHECK_MESSAGE(hashed.sha256 == plain.sha256, "chunk " << chunk);
    CHECK(hashed.size == 100000);
  }
  CHECK(Hash::FileSha256(folder + "/big.bin", 0).sha256 == plain.sha256);
  Env::Write(folder + "/empty", "");
  const Hash::FileHash empty = Hash::FileSha256(folder + "/empty");
  CHECK(empty.ok);
  CHECK(empty.size == 0);
  CHECK(empty.sha256 == "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855");
  Env::Remove(folder);
}

TEST_CASE("a file that cannot be read is not ok") {
  const std::string folder = Env::Scratch("hash");
  CHECK_FALSE(Hash::FileSha256(folder + "/missing").ok);
  CHECK(Hash::FileSha256(folder + "/missing").size == -1);
  CHECK_FALSE(Hash::FileSha256(folder).ok);  // a folder is not a file
  Env::Remove(folder);
}
