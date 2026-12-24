"""The coverage gate (tools/gate.py) against hand-made reports: it passes a core that meets the rule and fails, by name, each
way of missing it. A gate that cannot fail proves nothing."""

import contextlib
import io
import json
import os
import shutil
import tempfile
import unittest

from tools import gate


def function(ran, full):
    """A function entry of a coverage report: it ran (some statement executed) and ran every statement (none missing)."""
    return {"executed_lines": [1] if ran else [], "missing_lines": [] if full else [2]}


def module(path, functions, statements=10, covered=10, classes=None):
    """A file entry. `classes` are the class names of the report's own `classes` key (coverage lists them there); by default the
    prefixes of the one-dot function names, which is what a file of plain classes gives."""
    if classes is None:
        classes = sorted(set(name.split(".")[0] for name in functions if name.count(".") == 1))
    return path, {"summary": {"num_statements": statements, "covered_lines": covered}, "functions": functions,
                  "classes": dict([("", function(True, True))] + [(name, function(True, True)) for name in classes])}


def report(*files):
    return {"files": dict(files)}


PREFIX = "shipcheck/core/"


class TheRule(unittest.TestCase):
    def test_a_core_that_meets_it_passes(self):
        result = gate.evaluate(report(module("shipcheck/core/a.py", {"f": function(True, True), "": function(True, True)})), PREFIX, 80)
        self.assertEqual(result["failed"], [])
        self.assertEqual(result["lines"], (10, 10, 100.0))
        self.assertEqual(result["methods"], (1, 1, 100.0))
        self.assertEqual(result["classes"], (1, 1, 100.0))

    def test_lines_below_80_fail_alone(self):
        result = gate.evaluate(report(module("shipcheck/core/a.py", {"f": function(True, True)}, 100, 79)), PREFIX, 80)
        self.assertEqual(result["failed"], ["lines"])
        result = gate.evaluate(report(module("shipcheck/core/a.py", {"f": function(True, True)}, 100, 80)), PREFIX, 80)
        self.assertEqual(result["failed"], [])

    def test_methods_below_80_fail(self):
        functions = {"f%d" % i: function(True, i != 0) for i in range(5)}
        self.assertEqual(gate.evaluate(report(module("shipcheck/core/a.py", functions)), PREFIX, 80)["failed"], [])
        functions = {"f%d" % i: function(True, i > 1) for i in range(5)}
        result = gate.evaluate(report(module("shipcheck/core/a.py", functions)), PREFIX, 80)
        self.assertEqual(result["failed"], ["methods", "classes"])
        self.assertEqual(len(result["partial"]), 2)

    def test_a_class_needs_a_method_that_ran(self):
        functions = {"f%d" % i: function(False, True) for i in range(5)}
        result = gate.evaluate(report(module("shipcheck/core/a.py", functions)), PREFIX, 80)
        self.assertEqual(result["failed"], ["classes"])
        self.assertEqual(result["uncovered"], ["shipcheck/core/a.py"])

    def test_a_class_needs_80_percent_of_its_methods_whole(self):
        good = {"K.m%d" % i: function(True, True) for i in range(4)}
        good["K.n"] = function(True, False)
        self.assertEqual(gate.evaluate(report(module("shipcheck/core/a.py", good)), PREFIX, 80)["classes"], (1, 1, 100.0))
        bad = {"K.m%d" % i: function(True, True) for i in range(3)}
        bad["K.n"] = function(True, False)
        bad["K.o"] = function(True, False)
        result = gate.evaluate(report(module("shipcheck/core/a.py", bad)), PREFIX, 80)
        self.assertEqual(result["uncovered"], ["shipcheck/core/a.py:K"])
        self.assertIn("classes", result["failed"])

    def test_a_file_with_no_function_is_not_a_class_and_the_module_level_code_is_not_a_method(self):
        constants = module("shipcheck/core/version.py", {"": function(True, True)}, 1, 1)
        result = gate.evaluate(report(constants, module("shipcheck/core/a.py", {"f": function(True, True)})), PREFIX, 80)
        self.assertEqual(result["classes"][1], 1)
        self.assertEqual(result["methods"][1], 1)

    def test_a_nested_function_makes_no_class_and_only_top_level_functions_join_the_module(self):
        """Regression: `outer.inner` was read as a method of a class `outer`."""
        functions = {"outer": function(True, True), "outer.inner": function(False, False), "K.m": function(True, True), "K.m.deep": function(False, False)}
        result = gate.evaluate(report(module("shipcheck/core/a.py", functions, classes=["K"])), PREFIX, 80)
        self.assertEqual(result["classes"][1], 2, "the module and K, no class `outer` and no class `K.m`")
        self.assertEqual(result["uncovered"], [])
        self.assertEqual(result["methods"][1], 4, "a nested function is still a measured function")

    def test_a_nested_class_owns_its_methods(self):
        functions = {"Outer.Inner.m": function(True, True), "Outer.Inner.n": function(False, False), "Outer.k": function(True, True)}
        result = gate.evaluate(report(module("shipcheck/core/a.py", functions, classes=["Outer", "Outer.Inner"])), PREFIX, 80)
        self.assertEqual(result["uncovered"], ["shipcheck/core/a.py:Outer.Inner"])

    def test_files_outside_the_prefix_are_not_measured(self):
        outside = module("shipcheck/seam.py", {"f": function(False, False)}, 100, 0)
        result = gate.evaluate(report(outside, module("shipcheck/core/a.py", {"f": function(True, True)})), PREFIX, 80)
        self.assertEqual(result["failed"], [])
        self.assertEqual(result["lines"][1], 10)

    def test_a_report_with_nothing_to_measure_fails(self):
        result = gate.evaluate(report(module("elsewhere/a.py", {"f": function(True, True)})), PREFIX, 80)
        self.assertEqual(result["failed"], ["lines", "methods", "classes"])


class TheCommand(unittest.TestCase):
    def setUp(self):
        self.folder = tempfile.mkdtemp(prefix="shipcheck-gate-")

    def tearDown(self):
        shutil.rmtree(self.folder, ignore_errors=True)

    def write(self, content):
        path = os.path.join(self.folder, "r.json")
        with open(path, "w", encoding="utf-8") as stream:
            stream.write(content)
        return path

    def run_gate(self, *arguments):
        out = io.StringIO()
        err = io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            code = gate.main(["gate.py"] + list(arguments))
        return code, out.getvalue(), err.getvalue()

    def test_exit_0_for_a_core_that_passes_and_1_for_one_that_does_not(self):
        good = self.write(json.dumps(report(module("shipcheck/core/a.py", {"f": function(True, True)}))))
        code, out, err = self.run_gate(good)
        self.assertEqual((code, err), (0, ""))
        self.assertIn("gate: ok", out)
        self.assertIn("lines", out)
        bad = self.write(json.dumps(report(module("shipcheck/core/a.py", {"f": function(False, False)}, 10, 1))))
        code, out, err = self.run_gate(bad, "--prefix", "shipcheck/core/", "--minimum", "80")
        self.assertEqual(code, 1)
        self.assertIn("FAILED on lines, methods, classes", out)
        self.assertIn("class not covered: shipcheck/core/a.py", out)
        self.assertIn("method not fully executed: shipcheck/core/a.py:f", out)

    def test_exit_2_for_what_it_cannot_read_or_does_not_understand(self):
        self.assertEqual(self.run_gate()[0], 2)
        self.assertEqual(self.run_gate(os.path.join(self.folder, "missing.json"))[0], 2)
        self.assertEqual(self.run_gate(self.write("not json"))[0], 2)
        self.assertEqual(self.run_gate(self.write("{}"))[0], 2)
        good = self.write(json.dumps(report(module("shipcheck/core/a.py", {"f": function(True, True)}))))
        self.assertEqual(self.run_gate(good, "--surprise")[0], 2)
        self.assertEqual(self.run_gate(good, good)[0], 2)

    def test_a_minimum_that_is_not_a_number_is_exit_2_with_a_diagnostic(self):
        good = self.write(json.dumps(report(module("shipcheck/core/a.py", {"f": function(True, True)}))))
        for value in ["eighty", "", "80.5", "-1", "101"]:
            code, out, err = self.run_gate(good, "--minimum", value)
            self.assertEqual(code, 2, value)
            self.assertIn("--minimum", err, value)
        self.assertEqual(self.run_gate(good, "--minimum", "100")[0], 0)


if __name__ == "__main__":
    unittest.main()
