#include "Core/Sink.h"

#include <cerrno>
#include <filesystem>
#include <fstream>
#include <system_error>

#include "Core/Check.h"
#include "Core/Path.h"
#include "Core/Text.h"

namespace shipcheck {
namespace exporters {

namespace {

bool EndsWith(std::string_view text, char c) { return !text.empty() && text.back() == c; }

}  // namespace

Result Sink::Done(std::string path, std::vector<Value> problems) {
  Result result;
  result.ok = problems.empty();
  result.path = std::move(path);
  result.problems = std::move(problems);
  return result;
}

std::vector<Value> Sink::Problem(std::string_view code, std::vector<std::pair<std::string, Value>> members) {
  Value problem = Value::Object();
  problem.Set("code", Value::String(std::string(code)));
  for (auto& member : members) problem.Set(member.first, std::move(member.second));
  std::vector<Value> problems;
  problems.push_back(std::move(problem));
  return problems;
}

bool Sink::IsAbsolute(std::string_view path) {
  if (!path.empty() && path[0] == '/') return true;
  if (path.size() < 3) return false;
  const bool letter = (path[0] >= 'A' && path[0] <= 'Z') || (path[0] >= 'a' && path[0] <= 'z');
  return letter && path[1] == ':' && (path[2] == '/' || path[2] == '\\');
}

Result Sink::Inside(std::string_view root, std::string_view relative) {
  const auto refused = [&]() {
    return Done("", Problem("exporter.destination_refused", {{"destination", Value::String(std::string(relative))}}));
  };
  // A null character is where the file system stops reading a name: it would write into the part before it.
  if (!IsAbsolute(root) || root.find('\0') != std::string_view::npos || relative.find('\0') != std::string_view::npos) return refused();
  if (relative.empty()) return Done(std::string(root), {});
  if (IsAbsolute(relative) || relative.find('\\') != std::string_view::npos || relative.find(':') != std::string_view::npos) {
    return refused();
  }
  const std::string_view trimmed = EndsWith(relative, '/') ? relative.substr(0, relative.size() - 1) : relative;
  std::size_t start = 0;
  while (true) {
    const std::size_t slash = trimmed.find('/', start);
    const std::string_view segment = trimmed.substr(start, slash == std::string_view::npos ? std::string_view::npos : slash - start);
    if (segment.empty() || segment == "." || segment == "..") return refused();
    if (slash == std::string_view::npos) break;
    start = slash + 1;
  }
  return Done(Join(root, trimmed), {});
}

std::string Sink::Join(std::string_view folder, std::string_view name) {
  std::string out(folder);
  if (!EndsWith(folder, '/')) out.push_back('/');
  out.append(name);
  return out;
}

Result Sink::WriteSeries(std::string_view folder, std::string_view stem, std::string_view suffix, std::string_view data) {
  if (!Check::Matches(Stem, stem) || !Check::Matches(Suffix, suffix)) {
    return Done("", Problem("exporter.name_invalid",
                            {{"stem", Value::String(std::string(stem))}, {"suffix", Value::String(std::string(suffix))}}));
  }
  std::vector<Value> refused = Refuse(folder, data);
  if (!refused.empty()) return Done("", std::move(refused));
  const auto name = [&](int serial) {
    std::string digits = Text::Str(serial);
    if (digits.size() < 3) digits.insert(0, 3 - digits.size(), '0');
    return std::string(stem) + "-" + digits + std::string(suffix);
  };
  for (int serial = 1; serial <= MaxSerial; serial++) {
    const std::string candidate = name(serial);
    if (!Taken(Join(folder, candidate))) return Commit(folder, candidate, data);
  }
  return Done("", Problem("exporter.names_exhausted", {{"first", Value::String(name(1))}, {"last", Value::String(name(MaxSerial))}}));
}

Result Sink::WriteFixed(std::string_view folder, std::string_view name, std::string_view data) {
  std::vector<Value> refused = Refuse(folder, data);
  if (!refused.empty()) return Done("", std::move(refused));
  if (Taken(Join(folder, name))) return Done("", Problem("exporter.file_exists", {{"name", Value::String(std::string(name))}}));
  return Commit(folder, name, data);
}

std::vector<Value> Sink::Refuse(std::string_view folder, std::string_view data) {
  if (static_cast<std::int64_t>(data.size()) > MaxBytes) {
    return Problem("exporter.file_too_large",
                   {{"size", Value::Int(static_cast<std::int64_t>(data.size()))}, {"limit", Value::Int(MaxBytes)}});
  }
  std::error_code ignored;
  if (!IsAbsolute(folder) || !std::filesystem::is_directory(Path::From(folder), ignored)) {
    return Problem("exporter.destination_missing", {{"folder", Value::String(std::string(folder))}});
  }
  return {};
}

bool Sink::Taken(const std::string& path) {
  std::error_code ignored;
  for (const std::string& candidate : {path, path + Partial}) {
    if (std::filesystem::exists(std::filesystem::symlink_status(Path::From(candidate), ignored))) return true;
  }
  return false;
}

Result Sink::Commit(std::string_view folder, std::string_view name, std::string_view data) {
  const std::string final = Join(folder, name);
  const std::string temp = final + Partial;
  std::string step = "open";
  std::int64_t error = 0;
  bool created = false;
  std::error_code code;
  // A temporary file that exists is someone else's (a crash, another writer): it is never opened, never replaced.
  const bool busy = std::filesystem::exists(std::filesystem::symlink_status(Path::From(temp), code));
  {
    std::ofstream stream;
    if (!busy) stream.open(Path::From(temp), std::ios::binary | std::ios::trunc);
    if (stream.is_open()) {
      created = true;
      step = "write";
      stream.write(data.data(), static_cast<std::streamsize>(data.size()));
      stream.flush();
      if (stream.good()) step = "size";
    }
    if (step != "size") error = busy ? static_cast<std::int64_t>(std::errc::file_exists) : static_cast<std::int64_t>(errno);
  }
  if (step == "size") {
    const std::uintmax_t size = std::filesystem::file_size(Path::From(temp), code);
    if (!code && size == data.size()) {
      step = "rename";
      std::filesystem::rename(Path::From(temp), Path::From(final), code);
      if (!code) step = "";
    }
    if (!step.empty()) error = code.value();
  }
  if (!step.empty()) return Failed(name, step, error, temp, created);
  return Done(final, {});
}

Result Sink::Failed(std::string_view name, const std::string& step, std::int64_t error, const std::string& temp,
                    bool created) {
  std::vector<Value> problems = Problem("exporter.write_failed", {{"name", Value::String(std::string(name))},
                                                                  {"step", Value::String(step)},
                                                                  {"error", Value::Int(error)}});
  if (created) {
    std::error_code removed;
    std::filesystem::remove(Path::From(temp), removed);
    if (removed) {
      // the first failure stays the first problem; the file that could not be removed is named, never hidden
      std::vector<Value> cleanup = Problem("exporter.cleanup_failed", {{"name", Value::String(std::string(name) + Partial)},
                                                                       {"error", Value::Int(removed.value())}});
      problems.push_back(std::move(cleanup[0]));
    }
  }
  return Done("", std::move(problems));
}

}  // namespace exporters
}  // namespace shipcheck
