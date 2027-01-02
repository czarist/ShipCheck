using System;
using System.Diagnostics;
using System.Globalization;
using System.IO;

namespace ShipCheck.Exporters.Xna
{
    /// <summary>The answers of a host that need only .NET: the clock, the folders, the command line and the process counters.</summary>
    public abstract class HostBase : IHost
    {
        private readonly Stopwatch _watch = Stopwatch.StartNew();

        public long Now() { return _watch.Elapsed.Ticks / 10; }

        public virtual string[] CommandLine { get { return Environment.GetCommandLineArgs(); } }

        /// <summary>`&lt;local application data&gt;/&lt;entry assembly name&gt;/shipcheck`, whether or not the folders exist yet.</summary>
        public virtual string DefaultDataFolder
        {
            get
            {
                var local = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData, Environment.SpecialFolderOption.DoNotVerify);
                return local == "" ? "" : Path.Combine(local, AppDomain.CurrentDomain.FriendlyName, "shipcheck");
            }
        }

        public virtual string GameFolder { get { return AppContext.BaseDirectory; } }

        public string Stamp() { return DateTime.Now.ToString("yyyyMMdd'T'HHmmss", CultureInfo.InvariantCulture); }

        /// <summary>Managed heap and working set in bytes, thread and handle counts of this process.</summary>
        public long Counter(string source)
        {
            if (source == Tables.ManagedMemory) return GC.GetTotalMemory(false);
            if (source == Tables.WorkingSet) return Environment.WorkingSet;
            if (source != Tables.Threads && source != Tables.Handles) return -1;
            using (var process = Process.GetCurrentProcess())
            {
                return source == Tables.Threads ? process.Threads.Count : process.HandleCount;
            }
        }

        public abstract string Engine { get; }
        public abstract bool HasDrawCalls { get; }
        public abstract long DrawCalls();
        public abstract void BackBuffer(out int width, out int height);
        public abstract double Axis(PadAxis axis, PadZone zone, int player);
        public abstract bool Down(string source, int code, int player);
    }
}
