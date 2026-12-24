"""The rollover thresholds of a runtime capture (docs/exporters.md 3.4, 4.3 and 14.5, EX-14): a file is finished before it
reaches any cap of its format, and the number of files stops at the number the backend judges. The twin of the Godot core's
capture/rollover.gd, whose shared constants a test compares."""

BYTES = 6291456  # 6 MiB, with 2 MiB of margin to the 8 MiB of every format
ROW_RESERVE = 64  # the largest row or sample the next write can add after the size check
RESOURCE_SAMPLES = 45000  # 90% of the 50000 samples of one resource (docs/session-stability.md 2.8)
FILE_SAMPLES = 180000  # 90% of the 200000 samples of one file
AUDIO_EVENTS = 100000
VISUAL_EVENTS = 150000
SOFT_PERCENT = 90
SOFT_BYTES = BYTES // 10 * 9
# Files per session that the backend judges in one run (docs/performance-budget.md 1.1 and its siblings).
SEGMENTS = {"performance_budget": 6, "input_sequence": 6, "audio_cues": 6, "session_stability": 3}


def digits(n):
    """The decimal digits of a non-negative int of at most 16 digits (a larger one is counted as 16)."""
    count = 1
    limit = 10
    while n >= limit and count < 16:
        count += 1
        limit *= 10
    return count


def stability_full(own, samples, bytes, head, max_own, max_samples):
    """Whether a series file must be finished before it takes one more sample of a resource that has `own` samples in it.
    `head` is the size of the file without its samples, `bytes` the sample lines so far."""
    return own >= max_own or samples >= max_samples or head + bytes + ROW_RESERVE >= BYTES


def soft(limit):
    """The count from which a file looks for a quiet moment to end at: 90% of its cap, at least 1."""
    return max(1, limit * SOFT_PERCENT // 100)


def audio_hard(is_visual, audio, visual, bytes, head, max_audio, max_visual):
    """Why a log file must end before it takes one more row, "" when it need not: `audio_events` or `visual_events` when the
    array that the row goes into is at its cap, `bytes` when the next row could take it over 6 MiB."""
    if head + bytes + ROW_RESERVE >= BYTES:
        return "bytes"
    if is_visual:
        return "visual_events" if visual >= max_visual else ""
    return "audio_events" if audio >= max_audio else ""


def audio_soft(audio, visual, bytes, head, max_audio, max_visual):
    """Whether a log file has reached the point from which it ends at the next quiet moment: either array at 90% of its cap,
    or the bytes at 90% of 6 MiB."""
    return audio >= soft(max_audio) or visual >= soft(max_visual) or head + bytes >= SOFT_BYTES
