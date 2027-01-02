"""The facts of the engine that the runtime needs, behind one small class (docs/exporters.md 14.3): the developer flag, the
project and game folders, a monotonic clock, the live resident memory, the object count and the log. It receives Ren'Py's
`config` object and the engine's version text as arguments and imports no engine module, so a test hands it fakes and the real
seam hands it the engine's own."""

import gc
import os
import time


class EngineHost:
    def __init__(self, config, version="", log=lambda text: print(text, flush=True)):
        self._config = config
        self._version = version
        self._log = log

    def developer(self):
        """`config.developer` after the engine resolved it (false in a built package, docs/exporters.md 14.5)."""
        return self._config.developer is True

    def basedir(self):
        return str(getattr(self._config, "basedir", "") or "")

    def gamedir(self):
        return str(getattr(self._config, "gamedir", "") or "")

    def engine(self):
        return ("Ren'Py " + self._version) if self._version else ""

    def monotonic_ns(self):
        return time.monotonic_ns()

    def read_statm(self):
        """The text of `/proc/self/statm`, "" where there is none (not Linux): the memory counter is then unavailable."""
        try:
            with open("/proc/self/statm", "r", encoding="ascii") as stream:
                return stream.read(256)
        except (OSError, UnicodeDecodeError):
            return ""

    def page_size(self):
        try:
            return int(os.sysconf("SC_PAGE_SIZE"))
        except (AttributeError, ValueError, OSError):
            return 0

    def object_count(self):
        """`len(gc.get_objects())`: every object the collector tracks. It walks them all, so its cost grows with the game's
        heap (measured by the level 4 run of E28)."""
        return len(gc.get_objects())

    def log(self, text):
        self._log(text)
