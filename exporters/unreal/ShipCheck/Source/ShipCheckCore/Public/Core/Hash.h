#pragma once

#include <array>
#include <cstddef>
#include <cstdint>
#include <string>
#include <string_view>

namespace shipcheck {
namespace exporters {

// SHA-256 (FIPS 180-4), our own: about a hundred lines, tested against the standard vectors. A streaming
// calculation: bytes are fed in any number of pieces and the state is a fixed 112 bytes.
class Sha256 {
 public:
  Sha256();
  void Update(const unsigned char* data, std::size_t size);
  // The digest as 64 lowercase hex digits (the spelling of docs/manifest.md 3.5). The calculation is over.
  std::string Finish();

 private:
  void Block(const unsigned char* block);

  std::array<std::uint32_t, 8> state_;
  std::array<unsigned char, 64> buffer_;
  std::size_t buffered_ = 0;
  std::uint64_t total_ = 0;
};

// Streaming SHA-256 of a file (docs/exporters.md 3.1, `files[].sha256`): read in chunks, never whole, so a large
// build file costs one chunk of memory.
class Hash {
 public:
  static constexpr std::size_t Chunk = 1048576;

  struct FileHash {
    bool ok = false;
    std::string sha256;
    std::int64_t size = -1;
  };

  // `path` is a UTF-8 path. `ok` is false when the file cannot be opened or read.
  static FileHash FileSha256(std::string_view path, std::size_t chunk = Chunk);

  static std::string BytesSha256(std::string_view data);
};

}  // namespace exporters
}  // namespace shipcheck
