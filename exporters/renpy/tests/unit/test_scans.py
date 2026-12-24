"""The source scans of docs/exporters.md 14.4 and 14.7 over the shipped package: integers only, the allowed imports, no network,
no process, no `eval` of external data. Each scan is also shown red on a planted fault: a scan that cannot fail proves
nothing."""

import ast
import os
import unittest

from tests.support import scans, vectors

PACKAGE = os.path.normpath(os.path.join(os.path.dirname(__file__), "..", "..", "shipcheck"))
CORE = os.path.join(PACKAGE, "core")


def tree(source):
    return ast.parse(source)


class TheShippedPackage(unittest.TestCase):
    def test_it_is_found_and_has_no_violation(self):
        result = scans.scan_tree(PACKAGE, CORE)
        self.assertGreaterEqual(result["files"], 20)
        self.assertEqual(result["integers"], [])
        self.assertEqual(result["imports"], [])
        self.assertEqual(result["security"], [])

    def test_the_core_names_no_engine_and_no_thread(self):
        for path in scans.python_files(CORE):
            modules = [module for module, level, line in scans.imports(scans.parse_file(path)) if level == 0]
            for banned in ["renpy", "threading", "gc", "json", "time", "unittest", "sqlite3"]:
                self.assertNotIn(banned, modules, path)

    def test_the_core_allow_list_is_the_one_of_the_document(self):
        text = vectors.read_text(vectors.DOCS + "/docs/exporters.md")
        start = text.find("The core **allows** only")
        self.assertGreater(start, 0)
        line = text[start:text.find("\n", start)]
        self.assertIn("`" + " ".join(scans.CORE_IMPORTS[:-1]) + "`", line)
        self.assertIn("`time`", line)
        self.assertEqual(scans.CORE_IMPORTS[-1], "time")
        self.assertIn("`threading`", line)

    def test_the_package_holds_only_python_and_text_files(self):
        for base, folders, files in os.walk(PACKAGE):
            for name in files:
                self.assertTrue(name.endswith((".py", ".rpy", ".txt", ".md")) or name == "LICENSE", os.path.join(base, name))


class TheIntegerScan(unittest.TestCase):
    def found(self, source):
        return scans.integer_violations(tree(source), "t.py")

    def test_a_float_literal_a_division_and_a_round_are_found(self):
        self.assertEqual(len(self.found("x = 1.5")), 1)
        self.assertEqual(len(self.found("x = 1e3")), 1)
        self.assertEqual(len(self.found("x = 2j")), 1)
        self.assertEqual(len(self.found("x = a / 2")), 1)
        self.assertEqual(len(self.found("x /= 2")), 1)
        self.assertEqual(len(self.found("x = round(a)")), 1)
        self.assertEqual(len(self.found("x = float(a)")), 1)
        self.assertEqual(len(self.found("x = complex(a)")), 1)

    def test_integer_arithmetic_is_not(self):
        self.assertEqual(self.found("x = a // 2 + b % 3 - c * 4 + 10 ** 3 + -7"), [])
        self.assertEqual(self.found("x = 'a / b 1.5'"), [])


class TheImportScan(unittest.TestCase):
    def found(self, source):
        return scans.import_violations(tree(source), "t.py", scans.CORE_IMPORTS)

    def test_an_import_outside_the_list_is_found(self):
        self.assertEqual(len(self.found("import json")), 1)
        self.assertEqual(len(self.found("import os.path, threading")), 1)
        self.assertEqual(len(self.found("from unittest import mock")), 1)
        self.assertEqual(len(self.found("def f():\n    import socket\n")), 1)

    def test_the_allowed_ones_and_the_package_itself_are_not(self):
        self.assertEqual(self.found("import hashlib, os, stat, re\nfrom os import path\nfrom . import check\nfrom ..formats import manifest"), [])


class TheSecurityScan(unittest.TestCase):
    def found(self, source):
        return scans.security_violations(tree(source), "t.py")

    def test_the_forbidden_imports_are_found(self):
        for name in ["socket", "ssl", "http.client", "urllib.request", "requests", "subprocess", "multiprocessing", "ctypes", "pickle",
                     "importlib", "asyncio", "webbrowser", "websockets", "marshal", "shelve", "sched", "xmlrpc.client", "ftplib"]:
            self.assertEqual(len(self.found("import " + name)), 1, name)
            self.assertEqual(len(self.found("from " + name + " import x")), 1, name)

    def test_the_calls_that_run_a_string_or_start_a_process_are_found(self):
        for call in ["eval(x)", "exec(x)", "compile(x, 'f', 'exec')", "__import__('os')", "os.system('ls')", "os.popen('ls')", "os.execv('a', [])",
                     "os.execlp('a')", "os.spawnl(0, 'a')", "os.startfile('a')", "os.fork()", "os.kill(1, 9)", "os.posix_spawn('a', [], {})"]:
            self.assertEqual(len(self.found("import os\n" + call)), 1, call)
        self.assertEqual(len(self.found("from os import system")), 1)

    def test_the_renpy_names_are_found(self):
        for name in ["renpy.fetch", "renpy.open_url", "renpy.invoke_in_thread", "renpy.invoke_in_main_thread", "renpy.launch_editor",
                     "renpy.python.py_eval", "renpy.python.py_exec"]:
            self.assertEqual(len(self.found("import renpy\nx = " + name + "('a')")), 1, name)
        self.assertEqual(len(self.found("from renpy.python import py_eval")), 1)

    def test_an_aliased_module_is_resolved(self):
        self.assertEqual(len(self.found("import os as o\no.system('ls')")), 1)
        self.assertEqual(len(self.found("import os.path as p, os as q\nq.popen('ls')")), 1)
        self.assertEqual(len(self.found("import renpy as r\nr.fetch('x')")), 1)
        self.assertEqual(len(self.found("import renpy.python as rp\nrp.py_eval('x')")), 1)
        self.assertEqual(len(self.found("from os import system as s\ns('ls')")), 1)
        self.assertEqual(len(self.found("from renpy import fetch as f\nf('x')")), 1)
        self.assertEqual(len(self.found("from os import path as p\np.join('a', 'b')")), 0)

    def test_a_star_import_is_refused(self):
        self.assertEqual(len(self.found("from os import *")), 1)
        self.assertEqual(len(self.found("from . import *")), 1)
        self.assertEqual(len(self.found("from renpy.python import *")), 1)

    def test_a_forbidden_builtin_is_found_even_when_it_is_not_called(self):
        self.assertEqual(len(self.found("f = eval")), 1)
        self.assertEqual(len(self.found("run = [exec]")), 1)
        self.assertEqual(len(self.found("g = __import__")), 1)
        self.assertEqual(len(self.found("import builtins\nx = getattr(builtins, 'eval')")), 1)
        self.assertEqual(len(self.found("x = getattr(__builtins__, 'exec')")), 1)

    def test_getattr_with_a_constant_forbidden_name_is_found(self):
        self.assertEqual(len(self.found("import os\ngetattr(os, 'system')")), 1)
        self.assertEqual(len(self.found("import os as o\ngetattr(o, 'popen')")), 1)
        self.assertEqual(len(self.found("import os\ngetattr(os, 'execv')")), 1)
        self.assertEqual(len(self.found("import renpy\ngetattr(renpy, 'fetch')")), 1)
        self.assertEqual(self.found("import os\ngetattr(os, 'path')\ngetattr(os, name)\ngetattr(x, 'system')"), [])

    def test_the_plain_names_are_not(self):
        self.assertEqual(self.found("import os, re\nx = re.compile('a')\ny = os.path.join('a', 'b')\nz = os.scandir('.')\nos.replace('a', 'b')"), [])

    def test_an_rpy_file_is_scanned_as_text(self):
        self.assertEqual(len(scans.text_violations("init python:\n    renpy.fetch('x')\n", "a.rpy")), 1)
        self.assertEqual(len(scans.text_violations("init python:\n    eval(x)\n", "a.rpy")), 1)
        self.assertEqual(scans.text_violations("# renpy.fetch is not used\nlabel a:\n    return\n", "a.rpy"), [])


class TheSeamImports(unittest.TestCase):
    """The imports inside the `python` and `init python` blocks of an `.rpy` file are parsed and held to the seam's list."""

    def found(self, text):
        return scans.rpy_import_violations(text, "a.rpy")

    def test_a_forbidden_import_in_a_block_is_found_with_its_file_line(self):
        found = self.found("label a:\n    return\n\ninit python:\n    import os\n    import json\n")
        self.assertEqual(found, ["a.rpy:6 imports json, which is not allowed here"])

    def test_every_block_header_is_read(self):
        for header in ["python:", "init python:", "init -100 python in shipcheck_seam:", "python early:", "init 5 python hide:", "init:\n    python:"]:
            self.assertEqual(len(self.found(header + "\n        import json\n")), 1, header)

    def test_a_dollar_line_is_read(self):
        self.assertEqual(len(self.found("label a:\n    $ import socket\n    return\n")), 1)

    def test_the_allowed_ones_and_text_outside_a_block_are_not_found(self):
        self.assertEqual(self.found("init -100 python in shipcheck_seam:\n    import shipcheck.core.exporter\n    import threading, gc\n    import renpy\n"), [])
        self.assertEqual(self.found("# import json\nlabel a:\n    \"import json\"\n    return\n"), [])
        self.assertEqual(self.found("init python:\n    import os\n\nlabel a:\n    return\n"), [])

    def test_a_block_that_is_not_python_is_a_violation(self):
        self.assertEqual(len(self.found("init python:\n    this is not python (\n")), 1)

    def test_the_tree_scan_reports_them(self):
        import shutil
        import tempfile
        folder = tempfile.mkdtemp(prefix="shipcheck-scan-")
        try:
            os.makedirs(folder + "/core")
            with open(folder + "/seam.rpy", "w", encoding="utf-8") as stream:
                stream.write("init python:\n    import json\n")
            self.assertEqual(len(scans.scan_tree(folder, folder + "/core")["imports"]), 1)
        finally:
            shutil.rmtree(folder, ignore_errors=True)


class TheRpyAstScan(unittest.TestCase):
    """Regression (E27 review): the python blocks of an `.rpy` file were held only to the import list and a text search, so an
    alias (`import renpy as r; r.fetch()`) or `from os import fork` passed."""

    def found(self, text):
        import shutil
        import tempfile
        folder = tempfile.mkdtemp(prefix="shipcheck-scan-")
        try:
            os.makedirs(folder + "/core")
            with open(folder + "/seam.rpy", "w", encoding="utf-8") as stream:
                stream.write(text)
            return scans.scan_tree(folder, folder + "/core")["security"]
        finally:
            shutil.rmtree(folder, ignore_errors=True)

    def test_a_forbidden_os_member_imported_in_a_block_is_found(self):
        self.assertEqual(len(self.found("init python:\n    from os import fork\n")), 1)

    def test_an_aliased_renpy_function_in_a_block_is_found(self):
        self.assertEqual(len(self.found("init python:\n    import renpy as r\n    r.fetch('x')\n")), 1)

    def test_a_dollar_line_is_scanned_too(self):
        self.assertEqual(len(self.found("label a:\n    $ from os import fork\n")), 1)

    def test_a_clean_block_and_a_name_both_scans_see_are_quiet_or_told_once(self):
        self.assertEqual(self.found("init python:\n    import os\n    x = os.path.join('a', 'b')\n"), [])
        self.assertEqual(len(self.found("init python:\n    renpy.open_url('x')\n")), 1)


class TheTreeScan(unittest.TestCase):
    def test_a_planted_fault_is_found_in_the_core_and_in_a_seam_file(self):
        import shutil
        import tempfile
        folder = tempfile.mkdtemp(prefix="shipcheck-scan-")
        try:
            os.makedirs(folder + "/core")
            with open(folder + "/core/a.py", "w", encoding="utf-8") as stream:
                stream.write("import json\nx = 1.5\nimport socket\n")
            with open(folder + "/seam.py", "w", encoding="utf-8") as stream:
                stream.write("import threading\nimport json\neval('1')\n")
            with open(folder + "/seam.rpy", "w", encoding="utf-8") as stream:
                stream.write("init python:\n    renpy.open_url('x')\n")
            result = scans.scan_tree(folder, folder + "/core")
            self.assertEqual(result["files"], 2)
            self.assertEqual(len(result["integers"]), 1)
            self.assertEqual(len(result["imports"]), 3)
            self.assertEqual(len(result["security"]), 3)
        finally:
            shutil.rmtree(folder, ignore_errors=True)


if __name__ == "__main__":
    unittest.main()
