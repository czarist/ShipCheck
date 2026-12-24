"""Writes two tiny silent 8 kHz mono WAV files (0.3 s and 0.4 s) for the level 4 runs, so that the repository holds no audio
asset: `make_wav.py <folder>` writes `a.wav` and `b.wav`. Plain Python, run by the SDK's own interpreter."""

import struct
import sys


def wav(path, length):
    data = b"\x80" * length
    header = b"RIFF" + struct.pack("<I", 36 + len(data)) + b"WAVEfmt " + struct.pack("<IHHIIHH", 16, 1, 1, 8000, 8000, 1, 8)
    with open(path, "wb") as stream:
        stream.write(header + b"data" + struct.pack("<I", len(data)) + data)


wav(sys.argv[1] + "/a.wav", 2400)
wav(sys.argv[1] + "/b.wav", 3200)
