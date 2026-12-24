"""Checks shared by the seven validators: types, ranges, member lists, ids, labels and rows. Every check reports into a
`Problems` and returns whether the value passed, so a caller can skip the checks that depend on it. The model is plain data
(docs/exporters.md 4.1): dicts with the format's member names, lists, str, int and bool; a number is always an `int` and
a `bool` is never one (`type(x) is int`, docs/exporters.md 14.4)."""

import re

from . import problems as problems_module

MAX_SAFE = 9007199254740991  # 2^53 - 1, the largest integer of every format
LABEL_MAX = 120
EXPORTER_MEMBER = "x-exporter"

_regex = {}


def regex(pattern):
    """A compiled regular expression, built once per pattern. Every grammar of the core ends with `\\Z` (the very end of
    the text), never `$`, which also matches before a final line feed (E18)."""
    if pattern not in _regex:
        _regex[pattern] = re.compile(pattern)
    return _regex[pattern]


def matches(pattern, text):
    return regex(pattern).match(text) is not None


def object(report, value, pointer, allowed, required):
    """`value` is a dict whose keys are all in `allowed` and include every one of `required`."""
    if type(value) is not dict:
        report.add("wrong_type", pointer)
        return False
    passed = True
    for key in value.keys():
        if type(key) is not str or key not in allowed:
            report.add("unknown_member", problems_module.at(pointer, key))
            passed = False
    for key in required:
        if key not in value:
            report.add("missing_member", problems_module.at(pointer, key))
            passed = False
    return passed


def present(value, keys):
    """Every one of `keys` is a member of `value` (a missing one was already reported by `object`, so the checks that need
    it are skipped instead of reporting it twice)."""
    for key in keys:
        if key not in value:
            return False
    return True


def array(report, value, pointer, low, high):
    """`value` is a list of `low` to `high` items: an empty one under a low of 1 is `invalid_value`."""
    if type(value) is not list:
        report.add("wrong_type", pointer)
        return False
    if len(value) < low:
        report.add("invalid_value", pointer)
        return False
    if len(value) > high:
        report.add("too_many_items", pointer)
        return False
    return True


def integer(report, value, pointer, low, high):
    """An int from `low` to `high`; anything that is not an int (a float, a string, a bool) is `wrong_type`."""
    if type(value) is not int:
        report.add("wrong_type", pointer)
        return False
    if value < low or value > high:
        report.add("invalid_value", pointer)
        return False
    return True


def boolean(report, value, pointer):
    if type(value) is not bool:
        report.add("wrong_type", pointer)
        return False
    return True


def token(report, value, pointer, pattern):
    """A string that matches `pattern` (an id grammar, a colour, a platform)."""
    if type(value) is not str:
        report.add("wrong_type", pointer)
        return False
    if not matches(pattern, value):
        report.add("invalid_value", pointer)
        return False
    return True


def choice(report, value, pointer, allowed):
    """One of a fixed set of strings (`kind`, `role`, `unit`)."""
    if type(value) is not str:
        report.add("wrong_type", pointer)
        return False
    if value not in allowed:
        report.add("invalid_value", pointer)
        return False
    return True


def label(report, value, pointer, most):
    """A free-text label: 1 to `most` code points, no control character and no lone surrogate. An empty label is never
    written (docs/exporters.md 3), so the model leaves the member out instead."""
    if type(value) is not str:
        report.add("wrong_type", pointer)
        return False
    if len(value) < 1 or len(value) > most or not printable(value):
        report.add("invalid_value", pointer)
        return False
    return True


def printable(text):
    """No control character (category Cc: U+0000 to U+001F, U+007F to U+009F) and no surrogate code point."""
    for character in text:
        if not printable_code(ord(character)):
            return False
    return True


def printable_code(code):
    if code < 0x20 or (code >= 0x7F and code <= 0x9F):
        return False
    return code < 0xD800 or code > 0xDFFF


def clean_label(text, most=LABEL_MAX):
    """The label rule a seam applies to engine text before it goes into a model (docs/exporters.md 3): the control
    characters and surrogates removed, then cut to `most` code points. A label may be altered where an id may not. The
    result may be "", which means "leave the member out"."""
    kept = [character for character in text if printable_code(ord(character))]
    return "".join(kept)[:most]


def row(report, value, pointer, count):
    """A row: a list of exactly `count` ints. Returns False (and reports) when it is not one."""
    if type(value) is not list:
        report.add("wrong_type", pointer)
        return False
    if len(value) != count:
        report.add("invalid_value", pointer)
        return False
    passed = True
    for i in range(count):
        if type(value[i]) is not int:
            report.add("wrong_type", problems_module.at(pointer, i))
            passed = False
    return passed


def header(report, model, format_name):
    """The members every format shares at the top level: `format` and `formatVersion` (optional in the model, the writer
    always writes them, but exact when given) and the one optional `x-exporter` label."""
    if "format" in model:
        if type(model["format"]) is not str:
            report.add("wrong_type", "/format")
        elif model["format"] != format_name:
            report.add("invalid_value", "/format")
    if "formatVersion" in model:
        if type(model["formatVersion"]) is not int:
            report.add("wrong_type", "/formatVersion")
        elif model["formatVersion"] != 1:
            report.add("unsupported_version", "/formatVersion")
    if EXPORTER_MEMBER in model:
        label(report, model[EXPORTER_MEMBER], problems_module.at("", EXPORTER_MEMBER), LABEL_MAX)


def labels(report, value, pointer, names, most=LABEL_MAX):
    """The members of a labels object (`recording`, `capture`, `log`, `export`, `session`): each a label of at most `most`
    code points."""
    if not object(report, value, pointer, names, []):
        return
    for key in names:
        if key in value:
            label(report, value[key], problems_module.at(pointer, key), most)


def unique(report, seen, value, pointer, problem="duplicate_name"):
    """Ids of a list are unique: the second of a pair is `duplicate_name` (the caller checked the grammar)."""
    if value in seen:
        report.add(problem, pointer)
    else:
        seen[value] = True
