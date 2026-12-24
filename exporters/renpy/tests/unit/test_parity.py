"""Drift control between the trees (docs/exporters.md 14.3, 12.4, EX-44): the Godot 4.8 core, the Godot 3 core and the Unreal
core are read as TEXT (the repository mounts them read-only, as the other runners do) and the Python core must say the same:
the same `exporter.*` codes with the same English texts in the same order, the same limits and grammars (constants) and the
same public function names. A difference is allowed only in tests/parity-allow.json, with its reason, and an entry there that no
longer differs fails too, so the list cannot rot."""

import os
import unittest

from tests.support import parity, vectors

GODOT4 = vectors.REPO + "/exporters/godot/addons/shipcheck/core"
GODOT3 = vectors.REPO + "/exporters/godot3/addons/shipcheck/core"
UNREAL = vectors.REPO + "/exporters/unreal/ShipCheck/Source/ShipCheckCore"
HERE = os.path.dirname(os.path.abspath(__file__))
PACKAGE = os.path.normpath(os.path.join(HERE, "..", "..", "shipcheck", "core"))
ALLOW = os.path.join(HERE, "..", "parity-allow.json")

UNREAL_HEADERS = {
    "check.gd": "Check.h", "hash.gd": "Hash.h", "problems.gd": "Problems.h", "sink.gd": "Sink.h",
    "formats/manifest.gd": "Formats/Manifest.h", "formats/input_sequence.gd": "Formats/InputSequence.h",
    "formats/performance_budget.gd": "Formats/PerformanceBudget.h", "formats/audio_cues.gd": "Formats/AudioCues.h",
    "formats/ui_contrast.gd": "Formats/UiContrast.h", "formats/layout_stress.gd": "Formats/LayoutStress.h",
    "formats/session_stability.gd": "Formats/SessionStability.h", "build/builder.gd": "Build/Builder.h",
}


def gd_files(root):
    found = []
    for base, folders, files in os.walk(root):
        folders.sort()
        for name in sorted(files):
            if name.endswith(".gd"):
                found.append(os.path.relpath(os.path.join(base, name), root).replace(os.sep, "/"))
    return found


def python_of(relative):
    return "formats/__init__.py" if relative == "formats.gd" else relative[:-3] + ".py"


def read(path):
    return vectors.read_text(path)


def allow():
    return vectors.load_json(ALLOW)


def covered(relative, prefixes):
    for prefix in prefixes:
        if relative == prefix or (prefix.endswith("/") and relative.startswith(prefix)):
            return prefix
    return None


def compared_files():
    """The 4.8 core files that have a twin here: [(gd relative path, python path)]."""
    return [(relative, os.path.join(PACKAGE, python_of(relative))) for relative in gd_files(GODOT4)
            if os.path.exists(os.path.join(PACKAGE, python_of(relative)))]


class TheFiles(unittest.TestCase):
    def test_the_core_files_are_the_same_but_for_the_allowed_ones(self):
        entries = allow()
        only_old = entries["files_only_in_4_8"]
        old_files = gd_files(GODOT4)
        new_files = []
        for base, folders, files in os.walk(PACKAGE):
            for name in files:
                if name.endswith(".py") and name != "__init__.py":
                    new_files.append(os.path.relpath(os.path.join(base, name), PACKAGE).replace(os.sep, "/"))
        new_files.append("formats.py")
        for name in ["check.gd", "exporter.gd", "formats.gd", "hash.gd", "messages.gd", "model.gd", "problems.gd", "sink.gd", "text.gd", "version.gd", "formats/manifest.gd", "build/builder.gd"]:
            self.assertIn(name, old_files, name + " is in the 4.8 core")
        seen = set()
        for relative in old_files:
            if os.path.exists(os.path.join(PACKAGE, python_of(relative))):
                self.assertIsNone(covered(relative, only_old), relative + " exists in both, so it must leave files_only_in_4_8")
            else:
                prefix = covered(relative, only_old)
                self.assertIsNotNone(prefix, relative + " is only in the 4.8 core and is not allowed")
                seen.add(prefix)
        for prefix in only_old:
            self.assertIn(prefix, seen, prefix + " in files_only_in_4_8 matches no file any more")
        twins = set(python_of(relative) for relative in old_files)
        for relative in new_files:
            if relative == "formats.py":
                continue
            self.assertTrue(relative in twins or relative in entries["files_only_in_python"], relative + " is only in the Python core and is not allowed")
        for relative in entries["files_only_in_python"]:
            self.assertTrue(os.path.exists(os.path.join(PACKAGE, relative)) and relative not in twins, relative + " is not a Python only file")
        self.assertGreaterEqual(len(compared_files()), 20)

    def test_the_godot_3_core_has_the_same_twins(self):
        old = set(gd_files(GODOT4))
        new = set(gd_files(GODOT3))
        for relative, _ in compared_files():
            self.assertIn(relative, new, relative + " is in the Godot 3 core")
        self.assertTrue(len(old) > 0 and len(new) > 0)


class TheMessages(unittest.TestCase):
    def python_texts(self):
        return list(parity.py_constants(read(os.path.join(PACKAGE, "messages.py")))["TEXTS"].items())

    def test_every_code_and_text_is_the_same_as_the_godot_cores(self):
        mine = self.python_texts()
        self.assertGreaterEqual(len(mine), 50)
        for root in [GODOT4, GODOT3]:
            theirs = list(parity.gd_constants(read(root + "/messages.gd"))["TEXTS"].items())
            self.assertEqual(len(mine), len(theirs), root + ": the number of codes")
            self.assertEqual([code for code, _ in mine], [code for code, _ in theirs], root + ": the codes in the same order")
            for (code, text), (_, other) in zip(mine, theirs):
                self.assertEqual(text, other, root + " " + code + ": the English text")

    def test_every_code_and_text_is_the_same_as_the_unreal_core(self):
        mine = self.python_texts()
        theirs = parity.cpp_texts(read(UNREAL + "/Private/Core/Messages.cpp"))
        self.assertEqual(len(theirs), len(mine), "the number of codes")
        self.assertEqual(mine, theirs, "the codes and texts, in order")

    def test_the_module_holds_the_table_the_function_reads(self):
        from shipcheck.core import messages
        self.assertEqual(list(messages.TEXTS.items()), self.python_texts())


class TheLimitsAndNames(unittest.TestCase):
    def check_constants(self, root, strict=True):
        """Every constant that both have is equal; with `strict` (the 4.8 core, whose files are the twins of ours) one that only one has
        must be in the allow-list. The Godot 3 core has its own allow-list against 4.8 (E15): only the shared names are compared."""
        entries = allow()
        compared = 0
        for relative, path in compared_files():
            mine = parity.py_constants(read(path))
            theirs = parity.gd_constants(read(root + "/" + relative))
            only_old = entries["constants_only_in_4_8"].get(relative, {})
            only_new = entries["constants_only_in_python"].get(relative, {})
            differ = entries["constants_differ"].get(relative, {})
            for name in theirs:
                if name not in mine:
                    if strict:
                        self.assertIn(name, only_old, "%s: %s is only in the Godot core" % (relative, name))
                elif name in differ:
                    self.assertNotEqual(parity.normalize(mine[name]), parity.normalize(theirs[name]), "%s: %s no longer differs, take it out of constants_differ" % (relative, name))
                else:
                    self.assertEqual(parity.normalize(mine[name]), parity.normalize(theirs[name]), "%s: %s" % (relative, name))
                    self.assertNotIn(name, only_old, "%s: %s is in both, take it out of constants_only_in_4_8" % (relative, name))
                    compared += 1
            for name in mine:
                if strict and name not in theirs:
                    self.assertIn(name, only_new, "%s: %s is only in the Python core" % (relative, name))
        return compared

    def test_the_limits_and_grammars_are_the_same_as_godot_4_8(self):
        self.assertGreaterEqual(self.check_constants(GODOT4), 100)

    def test_the_limits_and_grammars_are_the_same_as_godot_3(self):
        self.assertGreaterEqual(self.check_constants(GODOT3, False), 90)

    def check_functions(self, root, strict=True):
        entries = allow()
        compared = 0
        for relative, path in compared_files():
            mine = parity.py_functions(read(path))
            theirs = parity.gd_functions(read(root + "/" + relative))
            only_old = entries["functions_only_in_4_8"].get(relative, {})
            only_new = entries["functions_only_in_python"].get(relative, {})
            for name in theirs:
                if name in mine:
                    compared += 1
                    self.assertNotIn(name, only_old, "%s: %s() is in both, take it out of functions_only_in_4_8" % (relative, name))
                elif strict:
                    self.assertIn(name, only_old, "%s: %s() is only in the Godot core" % (relative, name))
            for name in mine:
                if strict and name not in theirs:
                    self.assertIn(name, only_new, "%s: %s() is only in the Python core" % (relative, name))
        return compared

    def test_the_public_functions_are_the_same_as_godot_4_8(self):
        self.assertGreaterEqual(self.check_functions(GODOT4), 60)

    def test_the_public_functions_are_the_same_as_godot_3(self):
        self.assertGreaterEqual(self.check_functions(GODOT3, False), 50)

    def test_the_numeric_and_string_limits_are_the_same_as_the_unreal_core(self):
        compared = 0
        for relative, header in UNREAL_HEADERS.items():
            mine = parity.py_constants(read(os.path.join(PACKAGE, python_of(relative))))
            theirs = parity.cpp_limits(read(UNREAL + "/Public/Core/" + header))
            for name, value in theirs.items():
                key = parity.snake(name)
                if key not in mine:
                    continue
                expected = mine[key]
                if isinstance(expected, str):
                    expected = expected.replace("\\Z", "$")
                self.assertEqual(expected, value, "%s: %s" % (header, name))
                compared += 1
        self.assertGreaterEqual(compared, 60)

    def test_the_version_is_the_same_in_every_tree(self):
        mine = parity.py_constants(read(PACKAGE + "/version.py"))["VERSION"]
        self.assertEqual(parity.gd_constants(read(GODOT4 + "/version.gd"))["VERSION"], mine)
        self.assertEqual(parity.gd_constants(read(GODOT3 + "/version.gd"))["VERSION"], mine)
        self.assertIn('"' + mine + '"', read(UNREAL + "/Public/Core/Version.h"))
        self.assertEqual(vectors.read_text(vectors.REPO + "/VERSION").strip(), mine)


class TheAllowList(unittest.TestCase):
    def test_every_entry_still_applies_and_has_a_reason(self):
        entries = allow()
        for kind in ["files_only_in_4_8", "files_only_in_python"]:
            for key, reason in entries[kind].items():
                self.assertTrue(reason.strip() != "", kind + ": " + key + " has no reason")
        old_files = gd_files(GODOT4)
        for kind in ["functions_only_in_4_8", "functions_only_in_python", "constants_only_in_4_8", "constants_only_in_python", "constants_differ"]:
            for relative, names in entries[kind].items():
                path = os.path.join(PACKAGE, python_of(relative))
                self.assertTrue(relative in old_files and os.path.exists(path), "%s: %s matches no file that is in both trees" % (kind, relative))
                mine_source = read(path)
                theirs_source = read(GODOT4 + "/" + relative)
                if kind.startswith("functions"):
                    mine = parity.py_functions(mine_source)
                    theirs = parity.gd_functions(theirs_source)
                else:
                    mine = parity.py_constants(mine_source)
                    theirs = parity.gd_constants(theirs_source)
                for name, reason in names.items():
                    self.assertTrue(reason.strip() != "", "%s: %s %s has no reason" % (kind, relative, name))
                    if kind.endswith("only_in_4_8"):
                        self.assertTrue(name in theirs and name not in mine, "%s: %s %s is not 4.8 only any more" % (kind, relative, name))
                    elif kind.endswith("only_in_python"):
                        self.assertTrue(name in mine and name not in theirs, "%s: %s %s is not Python only any more" % (kind, relative, name))
                    else:
                        self.assertTrue(name in mine and name in theirs, "%s: %s %s is gone from one tree" % (kind, relative, name))
                        self.assertNotEqual(parity.normalize(mine[name]), parity.normalize(theirs[name]), "%s: %s %s no longer differs" % (kind, relative, name))


class TheReaders(unittest.TestCase):
    """The readers themselves: a change they must see, and the spellings they must treat as equal."""

    def test_the_gdscript_reader_finds_constants_in_every_spelling(self):
        source = ("extends RefCounted\nconst MAX := 20  # why\nconst TYPED: int = 7\nconst OLD = 8\nconst LIST := [\n\t\"a\", \"b\",  # c\n]\n"
                  "const TEXT := \"a # b {x}\"\nconst FLAG := true\nconst NONE = null\nconst TABLE := {\"k\": [1, 2], \"t\": false}\n"
                  "const LOADED = preload(\"res://x.gd\")\nconst _PRIVATE = 1\nconst EXPR := A + 1\n")
        found = parity.gd_constants(source)
        self.assertEqual(found, {"MAX": 20, "TYPED": 7, "OLD": 8, "LIST": ["a", "b"], "TEXT": "a # b {x}", "FLAG": True, "NONE": None,
                                 "TABLE": {"k": [1, 2], "t": False}})

    def test_the_gdscript_reader_lists_public_functions_only(self):
        self.assertEqual(parity.gd_functions("static func ok() -> bool:\n\tpass\nfunc also(a):\n\tpass\nfunc _hidden():\n\tpass\n  func indented():\n\tpass\n"), ["also", "ok"])

    def test_the_python_reader_lists_constants_functions_and_methods(self):
        source = "A = 1\nB = [1, 2]\nC = other()\n_D = 3\ndef f():\n    pass\ndef _g():\n    pass\nclass K:\n    def m(self):\n        pass\n    def __init__(self):\n        pass\n"
        self.assertEqual(parity.py_constants(source), {"A": 1, "B": [1, 2]})
        self.assertEqual(parity.py_functions(source), ["f", "m"])

    def test_the_end_of_text_anchor_and_tuples_are_one_spelling(self):
        self.assertEqual(parity.normalize("^a\\z"), parity.normalize("^a\\Z"))
        self.assertEqual(parity.normalize(("a", "b")), ["a", "b"])
        self.assertEqual(parity.normalize({"k": ("a\\z",)}), {"k": ["a\\Z"]})
        self.assertNotEqual(parity.normalize("20"), parity.normalize("21"))

    def test_a_changed_limit_or_text_differs(self):
        self.assertNotEqual(parity.gd_constants("const MAX := 20")["MAX"], parity.gd_constants("const MAX := 21")["MAX"])
        rows = parity.cpp_texts('const E k[] = {\n  {"exporter.x", "One {a} \\"q\\"."},\n  {"exporter.y", "Two."},\n};')
        self.assertEqual(rows, [("exporter.x", "One {a} \"q\"."), ("exporter.y", "Two.")])

    def test_the_cpp_limits_and_the_snake_case(self):
        source = "static constexpr int MaxFiles = 100000;\nstatic constexpr const char* Group = \"^[a-z]$\";\nstatic constexpr std::int64_t MaxSafe = 9007199254740991;\nstatic constexpr double Other = 1;"
        self.assertEqual(parity.cpp_limits(source), {"MaxFiles": 100000, "Group": "^[a-z]$", "MaxSafe": 9007199254740991})
        self.assertEqual(parity.snake("MaxAllReferences"), "MAX_ALL_REFERENCES")
        self.assertEqual(parity.snake("Sha256"), "SHA256")
        self.assertEqual(parity.snake("Id"), "ID")


if __name__ == "__main__":
    unittest.main()
