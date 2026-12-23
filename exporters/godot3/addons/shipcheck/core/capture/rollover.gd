extends Reference
## The rollover thresholds of a runtime capture (docs/exporters.md 3.4 and 4.3, EX-14): a file is finished
## before it reaches any cap of its format, and the number of files stops at the number the backend judges.

const FRAMES = 225000  # 90% of the 250000 frames of a capture
const BYTES = 6291456  # 6 MiB, with 2 MiB of margin to the 8 MiB of every format
const MARKERS = 9000  # 90% of the 10000 markers of a capture
const HEADER_RESERVE = 16384  # more than the header of a capture holds at its limits (labels, budget, scenes)
const MARKER_BYTES = 28  # `[t, s], ` with a 16-digit t, at most
const ROW_RESERVE = 64  # the largest row or sample the next write can add after the size check
const RESOURCE_SAMPLES = 45000  # 90% of the 50000 samples of one resource (docs/session-stability.md 2.8)
const FILE_SAMPLES = 180000  # 90% of the 200000 samples of one file
const INPUT_ROWS = 450000  # 90% of the 500000 rows of a recording, events and applied together
## Files per session that the backend judges in one run (docs/performance-budget.md 1.1 and its siblings).
const SEGMENTS = {"performance_budget": 6, "input_sequence": 6, "audio_cues": 6, "session_stability": 3}


## The decimal digits of a non-negative int of at most 16 digits, by comparisons: no string, no allocation.
static func digits(n: int) -> int:
	if n < 100000000:
		if n < 10000:
			if n < 100:
				return 1 if n < 10 else 2
			return 3 if n < 1000 else 4
		if n < 1000000:
			return 5 if n < 100000 else 6
		return 7 if n < 10000000 else 8
	if n < 1000000000000:
		if n < 10000000000:
			return 9 if n < 1000000000 else 10
		return 11 if n < 100000000000 else 12
	if n < 100000000000000:
		return 13 if n < 10000000000000 else 14
	return 15 if n < 1000000000000000 else 16


## Whether a performance capture must be finished before it takes one more frame.
static func perf_full(frames: int, bytes: int, markers: int, max_frames: int) -> bool:
	return frames >= max_frames or markers >= MARKERS or HEADER_RESERVE + markers * MARKER_BYTES + bytes >= BYTES


## Whether a series file must be finished before it takes one more sample of a resource that has `own`
## samples in it. `head` is the size of the file without its samples, `bytes` the sample lines so far.
static func stability_full(own: int, samples: int, bytes: int, head: int, max_own: int, max_samples: int) -> bool:
	return own >= max_own or samples >= max_samples or head + bytes + ROW_RESERVE >= BYTES


## Whether a recording must be finished before it takes one more row.
static func input_full(rows: int, bytes: int, head: int, max_rows: int) -> bool:
	return rows >= max_rows or head + bytes + ROW_RESERVE >= BYTES


## The characters of an input-sequence `v` written as the shortest decimal (`0`, `1`, `-0.005`, `0.123456`),
## counted without building the text: a sign, the whole digits, and the fraction without its trailing zeros.
static func decimal_length(millionths: int) -> int:
	var magnitude: int = -millionths if millionths < 0 else millionths
	var length: int = digits(magnitude / 1000000) + (1 if millionths < 0 else 0)
	var fraction: int = magnitude % 1000000
	if fraction == 0:
		return length
	var places: int = 6
	while fraction % 10 == 0:
		fraction /= 10
		places -= 1
	return length + 1 + places


## The audio cue log (docs/exporters.md 3.6): a file is cut at a quiet moment from about 90% of a cap, and
## forced at 100% of it. The caps are those of docs/audio-cues.md 2.8.
const AUDIO_EVENTS = 100000
const VISUAL_EVENTS = 150000
const SOFT_PERCENT = 90
const SOFT_BYTES = BYTES / 10 * 9


## The count from which a file looks for a quiet moment to end at: 90% of its cap, at least 1.
static func soft(limit: int) -> int:
	return int(max(1, limit * SOFT_PERCENT / 100))


## Why a log file must end before it takes one more row, "" when it need not: `audio_events` or `visual_events`
## when the array that the row goes into is at its cap, `bytes` when the next row could take it over 6 MiB.
## `head` is the size of the file without its rows, `bytes` the row lines so far.
static func audio_hard(is_visual: bool, audio: int, visual: int, bytes: int, head: int, max_audio: int, max_visual: int) -> String:
	if head + bytes + ROW_RESERVE >= BYTES:
		return "bytes"
	if is_visual:
		return "visual_events" if visual >= max_visual else ""
	return "audio_events" if audio >= max_audio else ""


## Whether a log file has reached the point from which it ends at the next quiet moment: either array at 90% of
## its cap, or the bytes at 90% of 6 MiB.
static func audio_soft(audio: int, visual: int, bytes: int, head: int, max_audio: int, max_visual: int) -> bool:
	return audio >= soft(max_audio) or visual >= soft(max_visual) or head + bytes >= SOFT_BYTES
