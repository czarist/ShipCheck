"""Reading the other trees as TEXT for the drift control (docs/exporters.md 14.3, 12.4): the GDScript cores of Godot 4.8 and 3.6
(constants, public function names, the message table), the C++ core of Unreal (the message table and the numeric and string
limits), and the Python core of this tree. Nothing of them is imported or run. No `unittest` import."""

import ast
import re

GD_CONSTANT = re.compile(r"^const ([A-Za-z_][A-Za-z0-9_]*)(?:\s*:\s*[A-Za-z_][A-Za-z0-9_]*)?\s*:?=\s*(.*)$")
GD_FUNCTION = re.compile(r"^(?:static\s+)?func\s+([A-Za-z_][A-Za-z0-9_]*)\s*\(", re.M)


def strip_comment(line):
    """`line` without a trailing `# comment`, a `#` inside a string being kept."""
    quote = ""
    at = 0
    while at < len(line):
        character = line[at]
        if quote:
            if character == "\\":
                at += 1
            elif character == quote:
                quote = ""
        elif character in "\"'":
            quote = character
        elif character == "#":
            return line[:at].rstrip()
        at += 1
    return line.rstrip()


def depth(text):
    """The open brackets of a text, those inside strings not counted."""
    quote = ""
    count = 0
    at = 0
    while at < len(text):
        character = text[at]
        if quote:
            if character == "\\":
                at += 1
            elif character == quote:
                quote = ""
        elif character in "\"'":
            quote = character
        elif character in "([{":
            count += 1
        elif character in ")]}":
            count -= 1
        at += 1
    return count


def words(text):
    """GDScript `true`, `false` and `null` as Python's, outside strings."""
    parts = re.split(r"(\"(?:[^\"\\]|\\.)*\"|'(?:[^'\\]|\\.)*')", text)
    return "".join(part if at % 2 else _replace(part) for at, part in enumerate(parts))


def _replace(text):
    return re.sub(r"\bnull\b", "None", re.sub(r"\bfalse\b", "False", re.sub(r"\btrue\b", "True", text)))


def gd_constants(source):
    """{name: value} of the constants of a GDScript file whose value is a literal (numbers, strings, lists, dictionaries,
    booleans); private ones (a leading `_`), `preload(...)` constants and anything that is not a literal are left out."""
    lines = source.split("\n")
    found = {}
    at = 0
    while at < len(lines):
        match = GD_CONSTANT.match(lines[at])
        at += 1
        if not match or match.group(1).startswith("_"):
            continue
        value = strip_comment(match.group(2))
        while depth(value) > 0 and at < len(lines):
            value += " " + strip_comment(lines[at]).strip()
            at += 1
        try:
            found[match.group(1)] = ast.literal_eval(words(value))
        except (ValueError, SyntaxError):
            continue
    return found


def gd_functions(source):
    """The public functions of a GDScript file: every `func` (static or not) whose name does not start with `_`."""
    return sorted(set(name for name in GD_FUNCTION.findall(source) if not name.startswith("_")))


def py_constants(source):
    """{NAME: value} of the module-level constants of a Python file whose value is a literal."""
    found = {}
    for node in ast.parse(source).body:
        if isinstance(node, ast.Assign) and len(node.targets) == 1 and isinstance(node.targets[0], ast.Name):
            name = node.targets[0].id
            if re.match(r"^[A-Z][A-Z0-9_]*$", name):
                try:
                    found[name] = ast.literal_eval(node.value)
                except ValueError:
                    continue
    return found


def py_functions(source):
    """The public functions of a Python file: the module-level ones and the methods of its classes, names not starting `_`."""
    names = set()
    for node in ast.parse(source).body:
        if isinstance(node, ast.FunctionDef):
            names.add(node.name)
        elif isinstance(node, ast.ClassDef):
            for member in node.body:
                if isinstance(member, ast.FunctionDef):
                    names.add(member.name)
    return sorted(name for name in names if not name.startswith("_"))


def normalize(value):
    """A constant in one spelling for both languages: the end-of-text anchor `\\z` of GDScript (PCRE) is `\\Z` in Python, a tuple
    is a list."""
    if isinstance(value, str):
        return value.replace("\\z", "\\Z")
    if isinstance(value, (list, tuple)):
        return [normalize(item) for item in value]
    if isinstance(value, dict):
        return {key: normalize(item) for key, item in value.items()}
    return value


def cpp_texts(source):
    """[(code, text)] of the message table of the Unreal core, in order: rows `{"exporter.x", "text"},`."""
    rows = re.findall(r'\{"(exporter\.[a-z_0-9]+)", "((?:[^"\\]|\\.)*)"\},', source)
    return [(code, ast.literal_eval('"' + text + '"')) for code, text in rows]


def cpp_limits(source):
    """{CamelName: value} of the `static constexpr` integers and strings of a C++ header."""
    found = {}
    pattern = r"static constexpr (?:const char\*|int|std::size_t|std::int64_t) (\w+) = (\"(?:[^\"\\]|\\.)*\"|[0-9]+);"
    for name, value in re.findall(pattern, source):
        found[name] = ast.literal_eval(value)
    return found


def snake(name):
    """`MaxAllReferences` as `MAX_ALL_REFERENCES`, `Sha256` as `SHA256`."""
    return re.sub(r"(?<=[a-z0-9])(?=[A-Z])", "_", name).upper()
