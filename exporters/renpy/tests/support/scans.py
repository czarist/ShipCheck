"""The source scans of docs/exporters.md 14.4 and 14.7, as functions that return the violations they find (an empty list is a
pass): integers only, the allowed imports, no network, no process, no `eval` of external data. They read the shipped sources
as text and as syntax trees; nothing is imported or run. No `unittest` import (the same module runs at level 2)."""

import ast
import os
import re
import textwrap

# 14.4: the core imports only these standard-library modules (`time` only for an injected default clock, which no module has
# yet). Relative imports inside the package are always allowed.
CORE_IMPORTS = ["hashlib", "os", "stat", "re", "io", "array", "struct", "collections", "enum", "typing", "dataclasses", "math", "time"]
# The seam adds one lock, the garbage collector and the engine itself.
SEAM_IMPORTS = CORE_IMPORTS + ["threading", "gc", "renpy", "store", "shipcheck"]

# 14.7: imports no file of the plugin may make (the SDK's own standard library contains several of them).
FORBIDDEN_IMPORTS = [
    "socket", "ssl", "http", "urllib", "requests", "urllib3", "websockets", "ftplib", "smtplib", "poplib", "imaplib",
    "xmlrpc", "subprocess", "multiprocessing", "ctypes", "pickle", "marshal", "shelve", "importlib", "webbrowser",
    "asyncio", "sched", "pty", "telnetlib", "socketserver", "imp", "runpy", "code", "codeop", "cffi", "mmap",
]
# Calls by bare name that run or load code.
FORBIDDEN_CALLS = ["eval", "exec", "compile", "__import__", "execfile", "input", "breakpoint"]
# `os.<name>` that start, replace or signal a process (a prefix ending in `*` matches every name that starts with it).
FORBIDDEN_OS = ["system", "popen", "exec*", "spawn*", "startfile", "fork", "forkpty", "kill", "killpg", "posix_spawn*", "putenv", "abort"]
# Ren'Py names that reach the network, open a program or run a string (14.7; the list is the author's reading of the engine's
# own modules and is completed by the tasks that add a seam).
FORBIDDEN_RENPY = [
    "renpy.fetch", "renpy.open_url", "renpy.invoke_in_thread", "renpy.invoke_in_main_thread", "renpy.launch_editor",
    "renpy.python.py_eval", "renpy.python.py_exec", "renpy.python.py_compile", "renpy.python.py_eval_bytecode",
    "renpy.exports.fetch", "renpy.exports.open_url", "renpy.exports.invoke_in_thread", "renpy.exports.invoke_in_main_thread",
    "renpy.exports.launch_editor", "renpy.exports.run_command", "renpy.run_command", "renpy.exports.call_in_new_context_command",
]


def python_files(folder):
    """Every `.py` file below `folder`, sorted."""
    found = []
    for base, folders, files in os.walk(folder):
        folders.sort()
        for name in sorted(files):
            if name.endswith(".py"):
                found.append(os.path.join(base, name))
    return found


def rpy_files(folder):
    found = []
    for base, folders, files in os.walk(folder):
        folders.sort()
        for name in sorted(files):
            if name.endswith(".rpy"):
                found.append(os.path.join(base, name))
    return found


def parse_file(path):
    with open(path, "rb") as stream:
        return ast.parse(stream.read().decode("utf-8"), path)


def _dotted(node):
    """`a.b.c` for an attribute chain over a name, else ''."""
    parts = []
    while isinstance(node, ast.Attribute):
        parts.append(node.attr)
        node = node.value
    if not isinstance(node, ast.Name):
        return ""
    parts.append(node.id)
    return ".".join(reversed(parts))


def imports(tree):
    """[(top-level module, level, line)] of every import statement of a tree; `level` > 0 is a relative import."""
    found = []
    for node in ast.walk(tree):
        if isinstance(node, ast.Import):
            for alias in node.names:
                found.append((alias.name.split(".")[0], 0, node.lineno))
        elif isinstance(node, ast.ImportFrom):
            module = (node.module or "").split(".")[0]
            found.append((module, node.level, node.lineno))
    return found


def integer_violations(tree, name):
    """14.4: no float literal, no complex literal, no true division, no `round`, no `float(`: the Python form of "integers
    only". `round` rounds half to even and `/` makes a float, so neither can appear where a format rounds half up or floors."""
    found = []
    for node in ast.walk(tree):
        if isinstance(node, ast.Constant) and isinstance(node.value, (float, complex)):
            found.append("%s:%d a float or complex literal" % (name, node.lineno))
        elif isinstance(node, ast.BinOp) and isinstance(node.op, ast.Div):
            found.append("%s:%d a true division" % (name, node.lineno))
        elif isinstance(node, ast.AugAssign) and isinstance(node.op, ast.Div):
            found.append("%s:%d a true division" % (name, node.lineno))
        elif isinstance(node, ast.Call) and isinstance(node.func, ast.Name) and node.func.id in ("round", "float", "complex"):
            found.append("%s:%d a call of %s" % (name, node.lineno, node.func.id))
    return found


def import_violations(tree, name, allowed):
    found = []
    for module, level, line in imports(tree):
        if level > 0:
            continue
        if module not in allowed:
            found.append("%s:%d imports %s, which is not allowed here" % (name, line, module))
    return found


def _aliases(tree):
    """{local name: the module or member it stands for} from the import statements of a whole tree (scopes are not told apart:
    a name bound twice keeps the last binding, which is enough for a tripwire)."""
    found = {}
    for node in ast.walk(tree):
        if isinstance(node, ast.Import):
            for alias in node.names:
                if alias.asname:
                    found[alias.asname] = alias.name
        elif isinstance(node, ast.ImportFrom) and node.level == 0 and node.module:
            for alias in node.names:
                if alias.name != "*":
                    found[alias.asname or alias.name] = node.module + "." + alias.name
    return found


def _resolved(node, aliases):
    """`_dotted` with the first name replaced by what an import alias says it is."""
    dotted = _dotted(node)
    if dotted == "":
        return ""
    first, dot, rest = dotted.partition(".")
    return aliases.get(first, first) + dot + rest


def security_violations(tree, name):
    """14.7: the forbidden imports, the names that run code, the `os` names that start a process and the Ren'Py names, also
    through `import x as y`, `from x import y as z`, a name that is only referenced (`f = eval`) and `getattr(x, "name")` with a
    constant name; `from x import *` is refused outright.

    This is a static tripwire, not a boundary: a name built at run time (`getattr(os, a + b)`, a dict of builtins) is not seen.
    The real boundary is the import allow-list (`import_violations`): the core cannot reach `subprocess` or `socket`, and the
    seam's list names only what it needs."""
    found = []
    aliases = _aliases(tree)
    for module, level, line in imports(tree):
        if level == 0 and module in FORBIDDEN_IMPORTS:
            found.append("%s:%d imports %s" % (name, line, module))
    for node in ast.walk(tree):
        if isinstance(node, ast.Name) and isinstance(node.ctx, ast.Load) and node.id in FORBIDDEN_CALLS:
            found.append("%s:%d uses %s" % (name, node.lineno, node.id))
        if isinstance(node, ast.Attribute):
            dotted = _resolved(node, aliases)
            if dotted.startswith("os.") and _forbidden_os(dotted[3:]):
                found.append("%s:%d uses %s" % (name, node.lineno, dotted))
            if dotted in FORBIDDEN_RENPY:
                found.append("%s:%d uses %s" % (name, node.lineno, dotted))
        if isinstance(node, ast.Call):
            found.extend(_getattr_violations(node, name, aliases))
        if isinstance(node, ast.ImportFrom):
            for alias in node.names:
                if alias.name == "*":
                    found.append("%s:%d imports * from %s%s" % (name, node.lineno, "." * node.level, node.module or ""))
        if isinstance(node, ast.ImportFrom) and node.module == "os":
            for alias in node.names:
                if _forbidden_os(alias.name):
                    found.append("%s:%d imports os.%s" % (name, node.lineno, alias.name))
        if isinstance(node, ast.ImportFrom) and node.module in ("renpy", "renpy.exports", "renpy.python"):
            for alias in node.names:
                if node.module + "." + alias.name in FORBIDDEN_RENPY:
                    found.append("%s:%d imports %s.%s" % (name, node.lineno, node.module, alias.name))
    return found


def _getattr_violations(node, name, aliases):
    """`getattr(<module>, "<forbidden>")` with a constant string: the same names as the attribute form, and the builtins."""
    if not (isinstance(node.func, ast.Name) and node.func.id == "getattr" and len(node.args) >= 2):
        return []
    member = node.args[1]
    if not (isinstance(member, ast.Constant) and isinstance(member.value, str)):
        return []
    owner = _resolved(node.args[0], aliases)
    text = member.value
    if text in FORBIDDEN_CALLS and owner in ("builtins", "__builtins__"):
        return ["%s:%d reads %s from the builtins" % (name, node.lineno, text)]
    if owner == "os" and _forbidden_os(text):
        return ["%s:%d reads os.%s" % (name, node.lineno, text)]
    if owner != "" and owner + "." + text in FORBIDDEN_RENPY:
        return ["%s:%d reads %s.%s" % (name, node.lineno, owner, text)]
    return []


def _forbidden_os(member):
    for rule in FORBIDDEN_OS:
        if rule.endswith("*"):
            if member.startswith(rule[:-1]):
                return True
        elif member == rule:
            return True
    return False


_BLOCK_HEADER = re.compile(r"^(\s*)(init(\s+-?\d+)?\s+)?python(\s+\w+)*\s*:\s*(#.*)?\Z")
_DOLLAR_LINE = re.compile(r"^(\s*)\$\s+(.*?)\s*\Z")


def rpy_python_blocks(text):
    """[(line, source)] of the Python in an `.rpy` text: the body of every `python` and `init python` block, and every `$` line.
    `source` is dedented and padded with newlines so that the line numbers of a parse are the line numbers of the file."""
    lines = text.split("\n")
    found = []
    i = 0
    while i < len(lines):
        header = _BLOCK_HEADER.match(lines[i])
        dollar = _DOLLAR_LINE.match(lines[i])
        if header:
            indent = len(header.group(1).expandtabs(8))
            body = []
            j = i + 1
            while j < len(lines):
                stripped = lines[j].strip()
                if stripped == "" or stripped.startswith("#") or len(lines[j]) - len(lines[j].lstrip()) > indent:
                    body.append("" if stripped.startswith("#") else lines[j])
                    j += 1
                else:
                    break
            found.append((i + 1, "\n" * (i + 1) + textwrap.dedent("\n".join(body))))
            i = j
            continue
        if dollar:
            found.append((i + 1, "\n" * i + dollar.group(2)))
        i += 1
    return found


def rpy_import_violations(text, name):
    """The imports inside the Python of an `.rpy` file, held to the seam's list (`SEAM_IMPORTS`); a block that does not parse is a
    violation too, so that nothing hides behind it."""
    found = []
    for line, source in rpy_python_blocks(text):
        try:
            tree = ast.parse(source)
        except SyntaxError as failure:
            found.append("%s:%d a python block that does not parse (%s)" % (name, line, failure.msg))
            continue
        found.extend(import_violations(tree, name, SEAM_IMPORTS))
    return found


def rpy_security_violations(text, name):
    """The AST scan of `security_violations`, aliases included, over every Python block and `$` line of an `.rpy` file (a block
    that does not parse is reported by `rpy_import_violations`)."""
    found = []
    for line, source in rpy_python_blocks(text):
        try:
            tree = ast.parse(source)
        except SyntaxError:
            continue
        found.extend(security_violations(tree, name))
    return found


def text_violations(text, name):
    """The names of 14.7 in a text that is not Python (an `.rpy` file): the Ren'Py functions and the calls that run a string."""
    found = []
    for number, line in enumerate(text.split("\n"), 1):
        code = line.split("#")[0]
        for forbidden in FORBIDDEN_RENPY:
            if forbidden in code:
                found.append("%s:%d uses %s" % (name, number, forbidden))
        for call in ("eval(", "exec(", "__import__", "os.system", "os.popen", "subprocess"):
            if call in code:
                found.append("%s:%d uses %s" % (name, number, call))
    return found


def scan_tree(folder, core_folder):
    """All the violations of the shipped package `folder`: the core (a pure-Python package under `core_folder`) by the strict
    rules, the rest of the package by the seam's. Returns {"integers", "imports", "security", "files"}."""
    result = {"integers": [], "imports": [], "security": [], "files": 0}
    for path in python_files(folder):
        tree = parse_file(path)
        name = os.path.relpath(path, folder).replace(os.sep, "/")
        result["files"] += 1
        result["security"].extend(security_violations(tree, name))
        if path.startswith(core_folder):
            result["integers"].extend(integer_violations(tree, name))
            result["imports"].extend(import_violations(tree, name, CORE_IMPORTS))
        else:
            result["imports"].extend(import_violations(tree, name, SEAM_IMPORTS))
    for path in rpy_files(folder):
        with open(path, "rb") as stream:
            text = stream.read().decode("utf-8")
        label = os.path.relpath(path, folder).replace(os.sep, "/")
        result["security"].extend(text_violations(text, label))
        for violation in rpy_security_violations(text, label):
            if violation not in result["security"]:  # a name both scans see is told once
                result["security"].append(violation)
        result["imports"].extend(rpy_import_violations(text, label))
    return result
