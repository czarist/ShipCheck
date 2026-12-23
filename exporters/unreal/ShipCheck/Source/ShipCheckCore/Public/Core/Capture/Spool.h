#pragma once

#include <cstdint>
#include <fstream>
#include <string>
#include <string_view>
#include <vector>

namespace shipcheck {
namespace exporters {

// A bounded row buffer with a spool file behind it (docs/exporters.md 4.3). Rows of up to four integers go into a
// preallocated array; when it is full it is written to the spool file as 64-bit integers, so the memory held is the
// buffer, whatever the session length. Put allocates nothing. At the end Rewind and Chunk read the rows back in order.
class Spool {
 public:
  static constexpr const char* Suffix = ".shipcheck-spool";
  static constexpr int Cell = 8;

  Spool() = default;
  Spool(const Spool&) = delete;
  Spool& operator=(const Spool&) = delete;
  ~Spool();

  // Opens (and empties) the spool file. False, with `error`, when it cannot be created.
  bool Open(std::string_view spoolPath, int columns, int bufferRows);
  // One row; the columns past `cols` are ignored. False once the spool has failed (the row is lost).
  bool Put(std::int64_t a, std::int64_t b, std::int64_t c, std::int64_t d);
  // Writes what is buffered and goes back to the first row, to read them.
  bool Rewind();
  // The next `count` rows at most, a flat array of `cols` integers per row; empty at the end.
  std::vector<std::int64_t> Chunk(std::int64_t count);
  // Closes the file and deletes it.
  void Discard();

  std::string path;
  int cols = 0;
  std::int64_t rows = 0;
  bool failed = false;
  int error = 0;

 private:
  bool Fail(int code);
  bool Flush();

  std::vector<std::int64_t> buffer_;
  std::size_t fill_ = 0;
  std::fstream file_;
  bool open_ = false;
};

}  // namespace exporters
}  // namespace shipcheck
