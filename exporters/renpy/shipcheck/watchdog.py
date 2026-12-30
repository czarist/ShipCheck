"""The time limit of one declared screen of the UI export (docs/exporters.md 14.6, E59). Two ways to act on an expiry, because no one
of them reaches every case:

* `periodic` is one of `config.periodic_callbacks`: the engine calls it on the main thread while an interaction runs, a nested one
  or one in a new context included, so raising there stops whatever holds the screen's interaction open.
* a timer thread only calls `on_stuck` (the message), `GRACE_S` after the limit, for a screen that never lets the main thread come
  back to an interaction (a loop or a wait in Python), or that caught what `periodic` raised and went on. Nothing inside the game
  can stop that.

It imports no engine module: the clock and the timer come in, so a test drives it without waiting."""

import threading

GRACE_S = 2


class ScreenTimeout(BaseException):
    """Raised out of the engine's periodic callback. A `BaseException`, so that no `except Exception` on the way swallows it."""


class ScreenWatch:
    def __init__(self, clock_ns, timer=threading.Timer):
        self._clock_ns = clock_ns
        self._timer = timer
        self._lock = threading.Lock()
        self._deadline = None
        self._raised = False
        self._running = None

    def arm(self, limit_s, on_stuck):
        """Starts the limit of one screen."""
        with self._lock:
            deadline = self._clock_ns() + limit_s * 1000000000
            self._deadline = deadline
            self._raised = False

        def stuck():
            with self._lock:  # held while the message is written, so it never comes after `disarm` returned
                if self._deadline == deadline:  # also after `periodic` raised: the screen may have caught it and blocked on
                    on_stuck()

        self._running = self._timer(limit_s + GRACE_S, stuck)
        self._running.daemon = True
        self._running.start()

    def periodic(self):
        """The engine's periodic callback: raises `ScreenTimeout`, once, when the armed limit has passed."""
        if self._deadline is None or self._raised or self._clock_ns() < self._deadline:
            return
        self._raised = True
        raise ScreenTimeout()

    def disarm(self):
        """Ends the limit; returns whether it had passed (a screen that came back late, on its own or by `periodic`)."""
        with self._lock:
            expired = self._deadline is not None and (self._raised or self._clock_ns() >= self._deadline)
            self._deadline = None
        if self._running is not None:
            self._running.cancel()
            self._running = None
        return expired
