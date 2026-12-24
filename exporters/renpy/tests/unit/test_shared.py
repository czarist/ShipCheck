"""Level 1 of docs/exporters.md 14.3: every `check_*` function of tests/support/shared.py is one test. The same functions run
again as plain calls inside the Ren'Py SDK's own Python at level 2 (tools/run_level2.py)."""

import unittest

from tests.support import shared


class SharedChecks(unittest.TestCase):
    def tearDown(self):
        shared.cleanup()


def _make(function):
    def run(self):
        function()

    run.__doc__ = function.__doc__
    return run


for _name in shared.CHECKS:
    setattr(SharedChecks, "test_" + _name[len("check_"):], _make(getattr(shared, _name)))


class TheSharedChecksAreComplete(unittest.TestCase):
    def test_there_are_checks_and_each_has_a_test(self):
        self.assertGreaterEqual(len(shared.CHECKS), 30)
        for name in shared.CHECKS:
            self.assertTrue(hasattr(SharedChecks, "test_" + name[len("check_"):]), name)

    def test_a_failing_check_fails_the_test(self):
        def failing():
            shared.eq(1, 2, "one is not two")

        with self.assertRaises(AssertionError):
            _make(failing)(self)


if __name__ == "__main__":
    unittest.main()
