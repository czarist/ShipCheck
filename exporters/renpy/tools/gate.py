"""The coverage gate of the Ren'Py core (DECISIONS.md #52, docs/exporters.md 14.8, EX-46): an own script over the JSON report of
`coverage` 7.18.0 (`coverage json`), applying the rule of AGENTS.md to the files whose path contains --prefix (the engine-free
`core/`; the seam is outside the gate):

  lines    executed statements over statements, all files together
  methods  functions and methods that ran every statement, over all of them
  classes  a class counts when at least one of its methods ran and at least 80% of its methods ran every statement. A Python
           class is one (the report's own `classes` key names them); so is a module that holds top-level functions (the module is the
           class of those, as a script is in the Godot trees; a function nested in another is neither), and a file with no function at all (a table of constants, `__init__`) is not a class.

Each of the three must reach --minimum percent. Exit 0 when all do, 1 when one does not, 2 for a report that cannot be read.
No third-party code: the standard library only, so it runs on any interpreter that has `json`."""

import json
import sys


def units(report, prefix):
    """The measured things of a coverage report: lines, functions and the units (classes and modules) that hold them.
    Returns {"statements", "covered", "methods": [(name, ran, full)], "classes": {name: [(ran, full)]}}."""
    statements = 0
    covered = 0
    methods = []
    classes = {}
    for path in sorted(report["files"]):
        if prefix not in path:
            continue
        entry = report["files"][path]
        statements += entry["summary"]["num_statements"]
        covered += entry["summary"]["covered_lines"]
        module = []
        owners = sorted((name for name in entry.get("classes", {}) if name != ""), key=len, reverse=True)
        for name in sorted(entry.get("functions", {})):
            if name == "":
                continue
            function = entry["functions"][name]
            ran = len(function["executed_lines"]) > 0
            full = len(function["missing_lines"]) == 0
            methods.append((path + ":" + name, ran, full))
            owner = _owner(name, owners)
            if owner != "":
                classes.setdefault(path + ":" + owner, []).append((ran, full))
            elif "." not in name:
                module.append((ran, full))  # only a top-level function; a nested one belongs to the function around it
        if module:
            classes.setdefault(path, []).extend(module)
    return {"statements": statements, "covered": covered, "methods": methods, "classes": classes}


def _owner(name, owners):
    """The class a function is a direct method of, "" when it is not: the report's own `classes` names decide (a function
    `outer.inner` is nested in `outer`, not a method of a class `outer`), the longest first, and what is left of the name after
    the class must be one plain name."""
    for owner in owners:
        if name.startswith(owner + ".") and "." not in name[len(owner) + 1:]:
            return owner
    return ""


def class_counts(members):
    """A class is covered when one of its methods ran and at least 80% of them ran every statement."""
    ran = sum(1 for member in members if member[0])
    full = sum(1 for member in members if member[1])
    return ran >= 1 and full * 100 >= 80 * len(members)


def evaluate(report, prefix, minimum):
    """{"lines", "methods", "classes": (covered, total, percent), "failed": [names of the rules below `minimum`], "files"}."""
    found = units(report, prefix)
    full = sum(1 for method in found["methods"] if method[2])
    covered_classes = sum(1 for members in found["classes"].values() if class_counts(members))
    result = {
        "lines": _part(found["covered"], found["statements"]),
        "methods": _part(full, len(found["methods"])),
        "classes": _part(covered_classes, len(found["classes"])),
        "uncovered": sorted(name for name, members in found["classes"].items() if not class_counts(members)),
        "partial": sorted(method[0] for method in found["methods"] if not method[2]),
    }
    result["failed"] = [rule for rule in ("lines", "methods", "classes") if result[rule][1] == 0 or result[rule][0] * 100 < minimum * result[rule][1]]
    return result


def _part(covered, total):
    """(covered, total, percent to one decimal); the pass or fail itself is decided on the integers, never on this number."""
    return (covered, total, (covered * 1000 // total) / 10 if total else 0)


def main(argv):
    path = None
    prefix = "shipcheck/core/"
    minimum = 80
    at = 1
    while at < len(argv):
        if argv[at] == "--prefix" and at + 1 < len(argv):
            prefix = argv[at + 1]
            at += 2
        elif argv[at] == "--minimum" and at + 1 < len(argv):
            try:
                minimum = int(argv[at + 1])
            except ValueError:
                minimum = -1
            if minimum < 0 or minimum > 100:
                print("gate: --minimum needs a whole number from 0 to 100, not \"%s\"" % argv[at + 1], file=sys.stderr)
                return 2
            at += 2
        elif path is None:
            path = argv[at]
            at += 1
        else:
            print("gate: unexpected argument " + argv[at], file=sys.stderr)
            return 2
    if path is None:
        print("usage: gate.py <coverage.json> [--prefix text] [--minimum percent]", file=sys.stderr)
        return 2
    try:
        with open(path, encoding="utf-8") as stream:
            report = json.load(stream)
        result = evaluate(report, prefix, minimum)
    except (OSError, ValueError, KeyError) as failure:
        print("gate: the report cannot be read: %s" % failure, file=sys.stderr)
        return 2
    for rule in ("lines", "methods", "classes"):
        covered, total, percent = result[rule]
        print("gate: %-8s %5d of %5d  %5.1f%%  (needs %d%%)" % (rule, covered, total, percent, minimum))
    for name in result["uncovered"]:
        print("gate: class not covered: " + name)
    for name in result["partial"][:20]:
        print("gate: method not fully executed: " + name)
    if result["failed"]:
        print("gate: FAILED on " + ", ".join(result["failed"]))
        return 1
    print("gate: ok")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
