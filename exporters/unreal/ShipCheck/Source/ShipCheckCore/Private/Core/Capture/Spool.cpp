#include "Core/Capture/Spool.h"

#include <cerrno>
#include <filesystem>
#include <system_error>

#include "Core/Path.h"

namespace shipcheck {
namespace exporters {

Spool::~Spool() { Discard(); }

bool Spool::Fail(int code) {
  error = code == 0 ? EIO : code;
  failed = true;
  return false;
}

bool Spool::Open(std::string_view spoolPath, int columns, int bufferRows) {
  Discard();
  path = std::string(spoolPath);
  cols = columns;
  rows = 0;
  fill_ = 0;
  failed = false;
  error = 0;
  buffer_.assign(static_cast<std::size_t>(columns) * static_cast<std::size_t>(bufferRows), 0);
  errno = 0;
  file_.open(Path::From(path), std::ios::in | std::ios::out | std::ios::binary | std::ios::trunc);
  if (!file_.is_open()) return Fail(errno);
  open_ = true;
  return true;
}

bool Spool::Put(std::int64_t a, std::int64_t b, std::int64_t c, std::int64_t d) {
  if (failed) return false;
  buffer_[fill_] = a;
  buffer_[fill_ + 1] = b;
  if (cols > 2) buffer_[fill_ + 2] = c;
  if (cols > 3) buffer_[fill_ + 3] = d;
  fill_ += static_cast<std::size_t>(cols);
  rows++;
  if (fill_ > buffer_.size() - static_cast<std::size_t>(cols)) return Flush();
  return true;
}

bool Spool::Flush() {
  if (fill_ == 0) return true;
  file_.write(reinterpret_cast<const char*>(buffer_.data()), static_cast<std::streamsize>(fill_ * Cell));
  file_.flush();
  fill_ = 0;
  if (!file_) return Fail(errno);
  return true;
}

bool Spool::Rewind() {
  if (failed || !open_ || !Flush()) return false;
  file_.seekg(0, std::ios::beg);
  return static_cast<bool>(file_) || Fail(errno);
}

std::vector<std::int64_t> Spool::Chunk(std::int64_t count) {
  std::vector<std::int64_t> cells(static_cast<std::size_t>(count) * static_cast<std::size_t>(cols), 0);
  file_.read(reinterpret_cast<char*>(cells.data()), static_cast<std::streamsize>(cells.size() * Cell));
  const std::size_t got = static_cast<std::size_t>(file_.gcount()) / Cell;
  cells.resize(got / static_cast<std::size_t>(cols) * static_cast<std::size_t>(cols));
  file_.clear();
  return cells;
}

void Spool::Discard() {
  if (open_) {
    file_.close();
    file_.clear();
    open_ = false;
    std::error_code ignored;
    std::filesystem::remove(Path::From(path), ignored);
  }
  fill_ = 0;
  rows = 0;
}

}  // namespace exporters
}  // namespace shipcheck
