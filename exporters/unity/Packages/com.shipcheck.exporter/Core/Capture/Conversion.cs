using System;

namespace ShipCheck.Exporters.Core.Capture
{
    /// <summary>
    /// The conversions from an engine's floats to the integers of the formats, each with its one documented
    /// rounding (docs/exporters.md 3, "Integers only"). A value that cannot be represented gives a value the
    /// capture refuses and counts, never a made-up number.
    /// </summary>
    public static class Conversion
    {
        /// <summary>A value that no control accepts, for a float that cannot become millionths (not a number, far too large).</summary>
        public const long Unrepresentable = 1152921504606846976L;
        public const long One = 1000000;

        /// <summary>
        /// Seconds as a float to whole microseconds, half up: `floor(seconds * 1000000 + 0.5)`. A negative or non-finite
        /// value gives 0, which the row check then drops.
        /// </summary>
        public static long Usec(double seconds)
        {
            if (double.IsNaN(seconds) || double.IsInfinity(seconds) || seconds < 0.0 || seconds > 9.0e9) return 0;
            return (long)Math.Floor(seconds * 1000000.0 + 0.5);
        }

        /// <summary>A float of the engine to whole millionths, half away from zero: the one rounding of the recording.</summary>
        public static long Millionths(double value)
        {
            if (double.IsNaN(value) || double.IsInfinity(value)) return Unrepresentable;
            var scaled = value * 1000000.0;
            if (Math.Abs(scaled) > 1.0e15) return Unrepresentable;
            if (scaled < 0.0) return -(long)Math.Floor(-scaled + 0.5);
            return (long)Math.Floor(scaled + 0.5);
        }

        /// <summary>A button as the format writes it: exactly 0 or 1 (in millionths).</summary>
        public static long Button(bool pressed)
        {
            return pressed ? One : 0;
        }
    }
}
