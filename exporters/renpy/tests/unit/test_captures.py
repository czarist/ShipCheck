"""Level 1 of docs/exporters.md 14.3 for the runtime captures: every `check_*` function of tests/support/capture_checks.py is one
test. The same functions run again as plain calls inside the Ren'Py SDK's own Python at level 2 (tools/run_level2.py)."""

import unittest

from tests.support import capture_checks, shared


class CaptureChecks(unittest.TestCase):
    def tearDown(self):
        shared.cleanup()


def _make(function):
    def run(self):
        function()

    run.__doc__ = function.__doc__
    return run


for _name in capture_checks.CHECKS:
    setattr(CaptureChecks, "test_" + _name[len("check_"):], _make(getattr(capture_checks, _name)))


class TheCaptureChecksAreComplete(unittest.TestCase):
    def test_there_are_checks_and_each_has_a_test(self):
        self.assertGreaterEqual(len(capture_checks.CHECKS), 30)
        for name in capture_checks.CHECKS:
            self.assertTrue(hasattr(CaptureChecks, "test_" + name[len("check_"):]), name)

    def test_a_failing_check_fails_the_test(self):
        def failing():
            shared.eq(1, 2, "one is not two")

        with self.assertRaises(AssertionError):
            _make(failing)(self)


if __name__ == "__main__":
    unittest.main()
