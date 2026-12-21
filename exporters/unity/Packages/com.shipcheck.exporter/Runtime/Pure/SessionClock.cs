namespace ShipCheck.Exporters.Runtime
{
    /// <summary>The session clock: monotonic ticks to whole microseconds with integer arithmetic (docs/exporters.md 3.4, a Stopwatch and not a float time that loses precision over hours).</summary>
    public static class SessionClock
    {
        /// <summary>
        /// `ticks` at `frequency` ticks per second as whole microseconds, rounded down. The seconds and the remainder are
        /// converted apart, so the product never overflows however long the session runs (a plain `ticks * 1000000`
        /// would, after about 2.5 hours at one nanosecond a tick). A negative `ticks` or a frequency below 1 gives 0.
        /// </summary>
        public static long Micros(long ticks, long frequency)
        {
            if (ticks < 0 || frequency < 1) return 0;
            return (ticks / frequency) * 1000000L + (ticks % frequency) * 1000000L / frequency;
        }
    }
}
