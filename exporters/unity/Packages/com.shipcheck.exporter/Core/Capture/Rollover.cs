namespace ShipCheck.Exporters.Core.Capture
{
    /// <summary>
    /// The rollover thresholds of a runtime capture (docs/exporters.md 3.4 and 4.3, EX-14): a file is finished
    /// before it reaches any cap of its format, and the number of files stops at the number the backend judges.
    /// </summary>
    public static class Rollover
    {
        public const int Frames = 225000;         // 90% of the 250000 frames of a capture
        public const long Bytes = 6291456;        // 6 MiB, with 2 MiB of margin to the 8 MiB of every format
        public const int Markers = 9000;          // 90% of the 10000 markers of a capture
        public const long HeaderReserve = 16384;  // more than the header of a capture holds at its limits
        public const int MarkerBytes = 28;        // `[t, s], ` with a 16-digit t, at most
        public const int RowReserve = 64;         // the largest row or sample the next write can add after the size check
        public const int ResourceSamples = 45000; // 90% of the 50000 samples of one resource (docs/session-stability.md 2.8)
        public const int FileSamples = 180000;    // 90% of the 200000 samples of one file
        public const int InputRows = 450000;      // 90% of the 500000 rows of a recording, events and applied together
        public const int AudioEvents = 100000;    // docs/audio-cues.md 2.8
        public const int VisualEvents = 150000;
        public const int SoftPercent = 90;
        public const long SoftBytes = Bytes / 10 * 9;

        /// <summary>Files per session that the backend judges in one run (docs/performance-budget.md 1.1 and its siblings).</summary>
        public static int Segments(string format)
        {
            return format == "session_stability" ? 3 : 6;
        }

        /// <summary>The decimal digits of a non-negative integer of at most 16 digits, by comparisons: no string, no allocation.</summary>
        public static int Digits(long n)
        {
            if (n < 100000000)
            {
                if (n < 10000)
                {
                    if (n < 100) return n < 10 ? 1 : 2;
                    return n < 1000 ? 3 : 4;
                }
                if (n < 1000000) return n < 100000 ? 5 : 6;
                return n < 10000000 ? 7 : 8;
            }
            if (n < 1000000000000L)
            {
                if (n < 10000000000L) return n < 1000000000 ? 9 : 10;
                return n < 100000000000L ? 11 : 12;
            }
            if (n < 100000000000000L) return n < 10000000000000L ? 13 : 14;
            return n < 1000000000000000L ? 15 : 16;
        }

        /// <summary>Whether a performance capture must be finished before it takes one more frame.</summary>
        public static bool PerfFull(long frames, long bytes, long markers, long maxFrames)
        {
            return frames >= maxFrames || markers >= Markers || HeaderReserve + markers * MarkerBytes + bytes >= Bytes;
        }

        /// <summary>
        /// Whether a series file must be finished before it takes one more sample of a resource that has `own`
        /// samples in it. `head` is the size of the file without its samples, `bytes` the sample lines so far.
        /// </summary>
        public static bool StabilityFull(long own, long samples, long bytes, long head, long maxOwn, long maxSamples)
        {
            return own >= maxOwn || samples >= maxSamples || head + bytes + RowReserve >= Bytes;
        }

        /// <summary>Whether a recording must be finished before it takes one more row.</summary>
        public static bool InputFull(long rows, long bytes, long head, long maxRows)
        {
            return rows >= maxRows || head + bytes + RowReserve >= Bytes;
        }

        /// <summary>
        /// The characters of an input-sequence `v` written as the shortest decimal (`0`, `1`, `-0.005`, `0.123456`),
        /// counted without building the text: a sign, the whole digits, and the fraction without its trailing zeros.
        /// </summary>
        public static int DecimalLength(long millionths)
        {
            var magnitude = millionths < 0 ? -millionths : millionths;
            var length = Digits(magnitude / 1000000) + (millionths < 0 ? 1 : 0);
            var fraction = magnitude % 1000000;
            if (fraction == 0) return length;
            var places = 6;
            while (fraction % 10 == 0)
            {
                fraction /= 10;
                places--;
            }
            return length + 1 + places;
        }

        /// <summary>The count from which a file looks for a quiet moment to end at: 90% of its cap, at least 1.</summary>
        public static long Soft(long limit)
        {
            return System.Math.Max(1, limit * SoftPercent / 100);
        }

        /// <summary>
        /// Why a log file must end before it takes one more row, "" when it need not: `audio_events` or `visual_events`
        /// when the array that the row goes into is at its cap, `bytes` when the next row could take it over 6 MiB.
        /// `head` is the size of the file without its rows, `bytes` the row lines so far.
        /// </summary>
        public static string AudioHard(bool isVisual, long audio, long visual, long bytes, long head, long maxAudio, long maxVisual)
        {
            if (head + bytes + RowReserve >= Bytes) return "bytes";
            if (isVisual) return visual >= maxVisual ? "visual_events" : "";
            return audio >= maxAudio ? "audio_events" : "";
        }

        /// <summary>
        /// Whether a log file has reached the point from which it ends at the next quiet moment: either array at 90% of
        /// its cap, or the bytes at 90% of 6 MiB.
        /// </summary>
        public static bool AudioSoft(long audio, long visual, long bytes, long head, long maxAudio, long maxVisual)
        {
            return audio >= Soft(maxAudio) || visual >= Soft(maxVisual) || head + bytes >= SoftBytes;
        }
    }
}
