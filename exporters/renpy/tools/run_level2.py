"""Level 2 of docs/exporters.md 14.3: the core on the interpreter inside the Ren'Py SDK (CPython 3.12.8, run as
`lib/py3-linux-x86_64/python -I tools/run_level2.py <tree>`). That interpreter's standard library has no `unittest`, no
`sqlite3` and no `bdb` (14.4), so this runner calls the plain `check_*` functions of tests/support/shared.py that level 1
also runs as `unittest` tests, and the source scans of tests/support/scans.py. It proves that the core imports only modules the
engine ships and gives the same bytes there.

Arguments: the tree that holds `shipcheck/` and `tests/`; `--plant-failure` adds a check that fails, to show that this runner
exits 1 on a failing check (a runner that cannot fail proves nothing). Exit 0 when every check passed."""

import os
import sys
import time

sys.dont_write_bytecode = True


def main(argv):
    arguments = [argument for argument in argv[1:] if not argument.startswith("--")]
    options = [argument for argument in argv[1:] if argument.startswith("--")]
    if len(arguments) != 1 or any(option != "--plant-failure" for option in options):
        print("usage: run_level2.py <tree> [--plant-failure]", file=sys.stderr)
        return 2
    tree = os.path.abspath(arguments[0])
    sys.path.insert(0, tree)
    print("level 2: python %s" % sys.version.split()[0])
    failures = []

    def expect(condition, label):
        print("  %s  %s" % ("ok  " if condition else "FAIL", label))
        if not condition:
            failures.append(label)

    expect(sys.version_info[:2] == (3, 12), "the engine's interpreter is CPython 3.12 (the minor of level 1)")
    for missing in ["unittest", "sqlite3", "bdb"]:
        try:
            __import__(missing)
            expect(False, "the engine's standard library has no " + missing + " (14.4), so this runner is needed")
        except ImportError:
            expect(True, "the engine's standard library has no " + missing)

    from tests.support import capture_checks, scans, shared, ui_checks
    for module in scans.CORE_IMPORTS:
        try:
            __import__(module)
            expect(True, "the engine ships " + module)
        except ImportError:
            expect(False, "the engine ships " + module)

    result = scans.scan_tree(tree + "/shipcheck", tree + "/shipcheck/core")
    expect(result["files"] >= 20, "the scans read the package (%d Python files)" % result["files"])
    expect(result["integers"] == [], "integers only in core/ " + str(result["integers"][:3]))
    expect(result["imports"] == [], "only allowed imports " + str(result["imports"][:3]))
    expect(result["security"] == [], "no network, no process, no eval " + str(result["security"][:3]))

    import shipcheck.core.exporter
    expect(os.path.abspath(shipcheck.core.exporter.__file__).startswith(tree), "the core is the one of the tree under test")

    checks = list(shared.CHECKS) + list(capture_checks.CHECKS) + list(ui_checks.CHECKS)
    if "--plant-failure" in options:
        def check_planted():
            shared.eq(1, 2, "planted")
        checks.append("check_planted")
        shared.check_planted = check_planted
    started = time.monotonic()
    for name in checks:
        try:
            (getattr(shared, name, None) or getattr(capture_checks, name, None) or getattr(ui_checks, name))()
            expect(True, name)
        except AssertionError as failure:
            expect(False, "%s: %s" % (name, failure))
        except Exception as failure:  # an error is a failure too, with its type
            expect(False, "%s: %s: %s" % (name, type(failure).__name__, failure))
        finally:
            shared.cleanup()
    print("level 2: %d checks in %.1f s, %d failure(s)" % (len(checks), time.monotonic() - started, len(failures)))
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
