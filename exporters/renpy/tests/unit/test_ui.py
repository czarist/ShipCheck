"""Level 1 of docs/exporters.md 14.3 for the UI contrast export and the manifest command (E29): every `check_*` function of
tests/support/ui_checks.py is one test. The same functions run again as plain calls inside the Ren'Py SDK's own Python at level 2
(tools/run_level2.py)."""

import unittest

from tests.support import shared, ui_checks


class UiChecks(unittest.TestCase):
    def tearDown(self):
        shared.cleanup()


def _make(function):
    def run(self):
        function()

    run.__doc__ = function.__doc__
    return run


for _name in ui_checks.CHECKS:
    setattr(UiChecks, "test_" + _name[len("check_"):], _make(getattr(ui_checks, _name)))


class TheUiChecksAreComplete(unittest.TestCase):
    def test_there_are_checks_and_each_has_a_test(self):
        self.assertGreaterEqual(len(ui_checks.CHECKS), 30)
        for name in ui_checks.CHECKS:
            self.assertTrue(hasattr(UiChecks, "test_" + name[len("check_"):]), name)


if __name__ == "__main__":
    unittest.main()
