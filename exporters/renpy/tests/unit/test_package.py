"""The content test of the Ren'Py plugin package (E30, docs/exporters.md 14.10): the real packager (tools/package.py) is run on the real
plugin folder and on scratch copies with one planted defect each. The package is the plugin only: the exact entry list, one fixed time,
no test, tool, fixture, compiled file or Ren'Py file, the LICENSE and the README in it, the version of the VERSION file, the same bytes
on every run, and a refusal (exit 1) that writes nothing for a link, a hidden file, a file kind or place the package does not hold, a
wrong version and a README without the label of EX-47."""

import hashlib
import os
import re
import shutil
import socket
import subprocess
import sys
import tempfile
import unittest
import zipfile

from tests.support import vectors

SOURCE = vectors.REPO + "/exporters/renpy"
PACKAGER = SOURCE + "/tools/package.py"
LICENSE = vectors.REPO + "/LICENSE"
VERSION_FILE = vectors.REPO + "/VERSION"
LABEL = "Ren'Py 8.6.2 tested in CI on Linux x86_64 (headless); Windows, macOS, a real GPU or audio device and other versions not tested"
FORBIDDEN_NAME = re.compile(r"(^|/)(tests?|tools|fixture(-project)?|stubs?|__pycache__|renpy|cache|saves)(/|$)|(^|/)\.|\.(pyc|rpyc|rpymc|rpa|so|dll|exe|dylib|lib|a|o|ogg|wav|mp3|png|jpg|ttf|otf)$", re.I)


def version():
    with open(VERSION_FILE, encoding="utf-8") as stream:
        return stream.read().strip()


def expected_names():
    """The entries the package must hold, worked out here by a walk of the plugin folder (not by the packager)."""
    names = ["shipcheck/LICENSE", "shipcheck/README.md"]
    folder = SOURCE + "/shipcheck"
    for base, folders, files in os.walk(folder):
        for name in files:
            relative = os.path.relpath(os.path.join(base, name), folder).replace(os.sep, "/")
            names.append("shipcheck/" + relative)
    return sorted(names)


class Package(unittest.TestCase):
    def setUp(self):
        self.folder = tempfile.mkdtemp(prefix="shipcheck-package-")

    def tearDown(self):
        shutil.rmtree(self.folder, ignore_errors=True)

    def run_packager(self, out, source=SOURCE, arguments=(), license_path=LICENSE):
        os.makedirs(out, exist_ok=True)
        environment = dict(os.environ, SHIPCHECK_RENPY_SOURCE=source, SHIPCHECK_RENPY_OUT=out, SHIPCHECK_RENPY_LICENSE=license_path,
                           SHIPCHECK_RENPY_VERSION_FILE=VERSION_FILE)
        return subprocess.run([sys.executable, "-I", PACKAGER, *arguments], env=environment, stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=120)

    def copy_source(self, name="src"):
        target = self.folder + "/" + name
        os.makedirs(target)
        shutil.copytree(SOURCE + "/shipcheck", target + "/shipcheck", ignore=shutil.ignore_patterns("__pycache__"))
        shutil.copy(SOURCE + "/README.md", target + "/README.md")
        return target

    def build(self, name="out"):
        out = self.folder + "/" + name
        done = self.run_packager(out)
        self.assertEqual(done.returncode, 0, done.stderr)
        path = out + "/shipcheck-renpy-" + version() + ".zip"
        self.assertEqual(os.listdir(out), ["shipcheck-renpy-" + version() + ".zip"], "the zip is the only file written")
        return path

    def refused(self, source, text, arguments=(), license_path=LICENSE):
        out = self.folder + "/refused-out"
        shutil.rmtree(out, ignore_errors=True)
        done = self.run_packager(out, source, arguments, license_path)
        self.assertEqual(done.returncode, 1, done.stdout + done.stderr)
        self.assertIn(text, done.stderr.decode("utf-8"))
        self.assertEqual(os.listdir(out), [], "a refusal leaves no file, not even a partial one")

    # ------------------------------------------------------------------------------------------ the real package

    def test_the_package_holds_exactly_the_plugin_folder_the_licence_and_the_readme(self):
        with zipfile.ZipFile(self.build()) as archive:
            self.assertEqual(sorted(archive.namelist()), expected_names())
            self.assertEqual(archive.namelist(), sorted(archive.namelist()), "entries sorted by name")
            for info in archive.infolist():
                self.assertEqual(info.date_time, (1980, 1, 1, 0, 0, 0), info.filename)
                self.assertEqual(info.external_attr >> 16, 0o100644, info.filename)
                self.assertEqual(info.compress_type, zipfile.ZIP_DEFLATED, info.filename)
                self.assertEqual(info.extra, b"", info.filename)
                self.assertTrue(info.filename.startswith("shipcheck/"), info.filename)
                self.assertIsNone(FORBIDDEN_NAME.search(info.filename), "an entry that must not ship: " + info.filename)

    def test_no_test_tool_fixture_compiled_file_or_renpy_file_is_in_the_package(self):
        with zipfile.ZipFile(self.build()) as archive:
            names = archive.namelist()
            self.assertEqual([name for name in names if not name.endswith((".py", ".rpy", "/LICENSE", "/README.md"))], [])
            self.assertEqual(sum(info.file_size for info in archive.infolist()) < 4 * 1024 * 1024, True, "a plugin of source is small")
            for name in names:
                if name.endswith(".py"):
                    # a package that shipped a copy of the engine would name its own modules: none of these folders is ours
                    self.assertFalse(re.match(r"shipcheck/(renpy|pygame_sdl2|gui|launcher)(/|$)", name), name)

    def test_the_licence_is_the_roots_and_the_readme_carries_the_label_of_ex_47(self):
        with zipfile.ZipFile(self.build()) as archive:
            with open(LICENSE, "rb") as stream:
                self.assertEqual(archive.read("shipcheck/LICENSE"), stream.read())
            readme = archive.read("shipcheck/README.md").decode("utf-8")
            self.assertIn(LABEL, readme.replace("\n", " ")[:1200], "the label is in the first lines")
            with open(SOURCE + "/README.md", "rb") as stream:
                self.assertEqual(archive.read("shipcheck/README.md"), stream.read())

    def test_the_version_comes_from_the_version_file_and_the_plugin_carries_it(self):
        path = self.build()
        self.assertTrue(path.endswith("shipcheck-renpy-" + version() + ".zip"))
        with zipfile.ZipFile(path) as archive:
            self.assertIn('VERSION = "' + version() + '"', archive.read("shipcheck/core/version.py").decode("utf-8"))

    def test_two_runs_give_the_same_bytes(self):
        first = self.build("one")
        second = self.build("two")
        digests = []
        for path in (first, second):
            with open(path, "rb") as stream:
                digests.append(hashlib.sha256(stream.read()).hexdigest())
        self.assertEqual(digests[0], digests[1])

    def test_an_explicit_version_that_the_plugin_does_not_carry_is_refused(self):
        self.refused(SOURCE, "core/version.py does not say 9.9.9.9", ["9.9.9.9"])

    def test_a_malformed_version_is_refused(self):
        for bad in ["0.9.0", "0.9.0.0.1", "a.b.c.d", "0.09.0.0", "", "0.9.0.0 "]:
            if bad == "":
                continue  # no argument means the VERSION file
            self.refused(SOURCE, "is not MAJOR.MINOR.PATCH.BUILD", [bad])

    # ------------------------------------------------------------------------------------------ what it refuses

    def test_a_link_is_refused(self):
        source = self.copy_source()
        os.symlink("/etc/hostname", source + "/shipcheck/core/linked.py")
        self.refused(source, "a link is not shipped: core/linked.py")

    def test_a_link_to_a_folder_is_refused(self):
        source = self.copy_source()
        os.symlink(SOURCE + "/tests", source + "/shipcheck/core/tests_link")
        self.refused(source, "a link is not shipped: core/tests_link")

    def test_a_hidden_file_is_refused(self):
        source = self.copy_source()
        with open(source + "/shipcheck/core/.secret.py", "w", encoding="utf-8") as stream:
            stream.write("x = 1\n")
        self.refused(source, "a hidden file is not shipped: core/.secret.py")

    def test_a_compiled_file_is_refused(self):
        for name in ["core/old.pyc", "seam.rpyc", "core/data.rpa", "core/engine.so"]:
            source = self.copy_source("src-" + name.replace("/", "-"))
            with open(source + "/shipcheck/" + name, "wb") as stream:
                stream.write(b"x")
            self.refused(source, "a file that is not shipped: " + name)

    def test_a_pycache_folder_or_a_test_file_is_refused(self):
        source = self.copy_source("one")
        os.makedirs(source + "/shipcheck/core/__pycache__")
        with open(source + "/shipcheck/core/__pycache__/model.cpython-312.pyc", "wb") as stream:
            stream.write(b"x")
        self.refused(source, "a folder that is not shipped: core/__pycache__")
        source = self.copy_source("two")
        os.makedirs(source + "/shipcheck/tests")
        with open(source + "/shipcheck/tests/test_x.py", "w", encoding="utf-8") as stream:
            stream.write("x = 1\n")
        self.refused(source, "a folder that is not shipped: tests")

    def test_a_file_outside_the_core_and_the_seam_is_refused(self):
        source = self.copy_source()
        with open(source + "/shipcheck/extra.py", "w", encoding="utf-8") as stream:
            stream.write("x = 1\n")
        self.refused(source, "a file that is not shipped: extra.py")

    def test_a_staging_file_of_another_run_is_neither_published_nor_removed(self):
        """Two runs for the same version into one folder used to share the name `<zip>.partial`: one run published or deleted the other's
        half-written file. A file of that name, and one of another run's own staging name, must be left alone."""
        out = self.folder + "/shared"
        os.makedirs(out)
        others = [out + "/shipcheck-renpy-" + version() + ".zip.partial", out + "/shipcheck-renpy-other.partial"]
        for path in others:
            with open(path, "wb") as stream:
                stream.write(b"half written by another run")
        done = self.run_packager(out)
        self.assertEqual(done.returncode, 0, done.stderr)
        for path in others:
            with open(path, "rb") as stream:
                self.assertEqual(stream.read(), b"half written by another run", path)
        with zipfile.ZipFile(out + "/shipcheck-renpy-" + version() + ".zip") as archive:
            self.assertIsNone(archive.testzip())
        self.assertEqual(oct(os.stat(out + "/shipcheck-renpy-" + version() + ".zip").st_mode & 0o777), "0o644")
        # a refused run removes only what it made
        self.refused_in(out, SOURCE, "core/version.py does not say 9.9.9.9", ["9.9.9.9"])
        for path in others:
            self.assertTrue(os.path.exists(path), path)

    def refused_in(self, out, source, text, arguments):
        done = self.run_packager(out, source, arguments)
        self.assertEqual(done.returncode, 1, done.stdout + done.stderr)
        self.assertIn(text, done.stderr.decode("utf-8"))

    def test_a_fifo_is_refused(self):
        source = self.copy_source()
        os.mkfifo(source + "/shipcheck/core/pipe.py")
        self.refused(source, "not a regular file: core/pipe.py")

    def test_a_socket_is_refused(self):
        source = self.copy_source()
        listener = socket.socket(socket.AF_UNIX)
        try:
            listener.bind(source + "/shipcheck/core/sock.py")
        except OSError:
            listener.close()
            self.skipTest("this platform cannot bind a unix socket here")
        try:
            self.refused(source, "not a regular file: core/sock.py")
        finally:
            listener.close()

    def test_a_file_that_is_not_utf8_text_is_refused(self):
        source = self.copy_source()
        with open(source + "/shipcheck/core/binary.py", "wb") as stream:
            stream.write(b"\xff\xfe\x00")
        self.refused(source, "not UTF-8 text: core/binary.py")

    def test_a_missing_seam_file_is_refused(self):
        source = self.copy_source()
        os.remove(source + "/shipcheck/seam.rpy")
        self.refused(source, "the plugin folder has no seam.rpy")

    def test_a_plugin_that_carries_another_version_is_refused(self):
        source = self.copy_source()
        path = source + "/shipcheck/core/version.py"
        with open(path, encoding="utf-8") as stream:
            text = stream.read()
        with open(path, "w", encoding="utf-8") as stream:
            stream.write(text.replace('VERSION = "' + version() + '"', 'VERSION = "0.0.0.1"'))
        self.refused(source, "core/version.py does not say " + version())

    def test_a_readme_without_the_label_is_refused(self):
        source = self.copy_source()
        with open(source + "/README.md", "w", encoding="utf-8") as stream:
            stream.write("# ShipCheck exporter for Ren'Py\n\nTested everywhere.\n")
        self.refused(source, "the README does not carry the label in its first lines")

    def test_a_missing_licence_is_refused(self):
        self.refused(SOURCE, "is missing or is not UTF-8 text", license_path=self.folder + "/no-such-licence")


if __name__ == "__main__":
    unittest.main()
