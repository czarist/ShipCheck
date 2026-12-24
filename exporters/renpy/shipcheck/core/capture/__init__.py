"""The runtime captures of the core (docs/exporters.md 14.5): the session, the spool, the rollover, the release guard, the audio
cue log and the session stability series. Engine-free and single-threaded by contract: the caller passes every time, so a test
drives a synthetic clock and no wall-clock value can reach a file."""
