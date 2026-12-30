"""`make -C exporters version` writes the Ren'Py core's version module (E27): the real script (godot/tools/set-version.sh) is run
against scratch copies. A normal version is written as the exact text of core/version.py; a bad one is refused and nothing is
written."""

import os
import shutil
import subprocess
import tempfile
import unittest

from tests.support import vectors

SCRIPT = vectors.REPO + "/exporters/godot/tools/set-version.sh"
HERE = os.path.dirname(os.path.abspath(__file__))
VERSION_MODULE = os.path.normpath(os.path.join(HERE, "..", "..", "shipcheck", "core", "version.py"))


class TheVersionScript(unittest.TestCase):
    def setUp(self):
        self.folder = tempfile.mkdtemp(prefix="shipcheck-version-")
        self.fresh()

    def tearDown(self):
        shutil.rmtree(self.folder, ignore_errors=True)

    def fresh(self):
        for name, content in [("version.gd", ""), ("plugin.cfg", "version=\"0\"\n"), ("RenpyVersion.py", "VERSION = \"placeholder\"\n")]:
            with open(os.path.join(self.folder, name), "w", encoding="utf-8") as stream:
                stream.write(content)

    def run_script(self, version):
        # Only these three are in the scratch folder, and the script is told so (E57).
        environment = dict(os.environ, SHIPCHECK_OUT=self.folder, SHIPCHECK_TARGETS="version.gd plugin.cfg RenpyVersion.py")
        return subprocess.run(["sh", SCRIPT, version], env=environment, stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=60)

    def written(self):
        with open(os.path.join(self.folder, "RenpyVersion.py"), encoding="utf-8") as stream:
            return stream.read()

    def test_a_version_is_written_as_the_text_of_the_core_module(self):
        current = vectors.read_text(VERSION_MODULE)
        old = current.split("VERSION = \"")[1].split("\"")[0]
        done = self.run_script("1.2.3.4")
        self.assertEqual(done.returncode, 0, done.stderr)
        self.assertIn(b"renpy shipcheck/core/version.py", done.stdout)
        self.assertEqual(self.written(), current.replace(old, "1.2.3.4"))
        again = self.run_script(old)
        self.assertEqual(again.returncode, 0)
        self.assertEqual(self.written(), current)

    def test_a_bad_version_is_refused_and_nothing_is_written(self):
        for bad in ["0.100", "0.8.0", "a.b.c.d", "0.8.0.01", "00.8.0.0", "1.2.3.4.5", "", "1..2.3", ".1.2.3"]:
            self.fresh()
            done = self.run_script(bad)
            self.assertNotEqual(done.returncode, 0, bad)
            self.assertEqual(self.written(), "VERSION = \"placeholder\"\n", bad)

    def test_the_module_is_python_that_holds_the_version(self):
        namespace = {}
        exec(compile(vectors.read_text(VERSION_MODULE), VERSION_MODULE, "exec"), namespace)
        self.assertRegex(namespace["VERSION"], r"^[0-9]+\.[0-9]+\.[0-9]+\.[0-9]+\Z")


if __name__ == "__main__":
    unittest.main()
