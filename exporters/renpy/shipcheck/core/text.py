"""The pieces of the canonical writers (docs/exporters.md 4.1). Every number is written from an int by text, never through
a float or a locale; strings are written as UTF-8 with only `"` and `\\` escaped (a validated model holds no control
character). Two object styles exist because the section 8.2 layouts use both: `compact` is `{"a": 1, "b": 2}` and
`spaced` is `{ "a": 1, "b": 2 }`."""


def quote(text):
    """A JSON string literal."""
    return "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\""


def millionths(value):
    """An integer count of millionths as the shortest decimal: 0, 1, -1, 0.005, -0.123456 (no exponent, no trailing zero,
    never -0). The input-sequence `v` (docs/input-sequence.md 3.1)."""
    sign = "-" if value < 0 else ""
    magnitude = abs(value)
    whole = magnitude // 1000000
    fraction = magnitude % 1000000
    if fraction == 0:
        return sign + str(whole) if whole != 0 else "0"
    digits = str(fraction).rjust(6, "0")
    digits = digits.rstrip("0")
    return sign + str(whole) + "." + digits


def boolean(value):
    """A JSON boolean."""
    return "true" if value else "false"


def scalar(value):
    """The JSON text of a scalar of a model: str, bool or int (a `bool` first: it is an `int` in Python)."""
    if type(value) is str:
        return quote(value)
    if type(value) is bool:
        return boolean(value)
    return str(value)


def compact(source, order, raw=None):
    """`{"a": 1, "b": 2}` from the members of `source` named in `order`, in that order, skipping absent ones. A member whose
    value is already JSON text is given in `raw` (name -> text)."""
    return "{" + ", ".join(_members(source, order, raw or {})) + "}"


def spaced(source, order, raw=None):
    """`{ "a": 1, "b": 2 }`, the same members as `compact`."""
    return "{ " + ", ".join(_members(source, order, raw or {})) + " }"


def _members(source, order, raw):
    parts = []
    for key in order:
        if key in raw:
            parts.append(quote(key) + ": " + raw[key])
        elif key in source:
            parts.append(quote(key) + ": " + scalar(source[key]))
    return parts


def strings(values):
    """`["a", "b"]`: a list of strings with the separator `", "` (`[]` when empty)."""
    return "[" + ", ".join(quote(value) for value in values) + "]"


def row(values):
    """`[1,2,3]`: a row of ints with no space."""
    return "[" + ",".join(str(value) for value in values) + "]"


def spaced_rows(rows):
    """`[[1, 2], [3, 4]]`: rows written as one line with the separator `", "` (the markers of a capture)."""
    parts = []
    for values in rows:
        parts.append("[" + ", ".join(str(value) for value in values) + "]")
    return "[" + ", ".join(parts) + "]"


def block(lines):
    """Lines joined with `,` after every one but the last, then one LF when there is any: the block between an opening
    `[` line and its closing `]` line."""
    if not lines:
        return ""
    return ",\n".join(lines) + "\n"


def to_bytes(document):
    """The document's bytes: UTF-8 without a byte order mark."""
    return document.encode("utf-8")
