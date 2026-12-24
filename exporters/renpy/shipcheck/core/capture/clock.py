"""The injected monotonic clock (docs/exporters.md 14.5): a function that returns nanoseconds as an int, taken as given. The
core never reads a clock of its own, so a test passes a synthetic one and no wall-clock value can reach a file. Time is counted
from the clock's first reading at construction, in integers, converted by integer division."""


class Clock:
    def __init__(self, source):
        self._source = source
        self._start = source()

    def micros(self):
        """Microseconds since the start (audio cues, EX-14 docs/audio-cues.md 2.4)."""
        return (self._source() - self._start) // 1000

    def millis(self):
        """Milliseconds since the start (session stability, docs/session-stability.md 2.2)."""
        return (self._source() - self._start) // 1000000
