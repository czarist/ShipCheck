"""The path patterns of the manifest settings (docs/exporters.md 3.1). The format has no globs (docs/manifest.md 3.4), so a
pattern lives only in the developer's settings and the exporter expands it over the real file list. A pattern is a relative
path of `/` separated segments, each an exact name or a glob (`*` any run of characters inside one segment, `?` one
character); a whole segment `**` stands for any number of segments. A pattern matches a path when it matches the whole path or
any folder above it, so `Data/audio` and `Data/au*` both cover everything below that folder. A trailing `/` changes nothing.
Case is never folded and nothing is normalised: names are compared code point by code point."""

from ..formats import manifest


def valid(pattern):
    """A pattern the settings may hold: a string that is a normalised relative path where `*` and `?` are allowed in a segment
    (docs/manifest.md 3.6: no empty, `.` or `..` segment, no backslash, no control character, at most 1024 code points)."""
    if type(pattern) is not str:
        return False
    text = pattern.removesuffix("/")
    return len(text) <= manifest.MAX_PATH and manifest.normalized(text)


def has_wildcard(text):
    return "*" in text or "?" in text


def covers(base, path):
    """An exact path of the settings (an `unexpected.ignore` entry) covers `path` when it equals it or is a folder above it
    (docs/manifest.md 3.6)."""
    return path == base or path.startswith(base + "/")


def matches(pattern, path):
    """`pattern` matches `path` (the whole path or a folder above it)."""
    text = pattern.removesuffix("/")
    if not has_wildcard(text):
        return covers(text, path)
    wanted = text.split("/")
    parts = path.split("/")
    reach = [False] * (len(parts) + 1)
    reach[0] = True
    for segment in wanted:
        following = [False] * (len(parts) + 1)
        for at in range(len(parts) + 1):
            if not reach[at]:
                continue
            if segment == "**":
                for to in range(at, len(parts) + 1):
                    following[to] = True
            elif at < len(parts) and glob(segment, parts[at]):
                following[at + 1] = True
        reach = following
    for at in range(1, len(parts) + 1):
        if reach[at]:
            return True
    return False


def glob(pattern, name):
    """One segment against one name: `*` any run (also empty), `?` one character."""
    p = 0
    n = 0
    star = -1
    mark = 0
    while n < len(name):
        if p < len(pattern) and pattern[p] == "*":
            star = p
            mark = n
            p += 1
        elif p < len(pattern) and (pattern[p] == "?" or pattern[p] == name[n]):
            p += 1
            n += 1
        elif star >= 0:
            p = star + 1
            mark += 1
            n = mark
        else:
            return False
    while p < len(pattern) and pattern[p] == "*":
        p += 1
    return p == len(pattern)
