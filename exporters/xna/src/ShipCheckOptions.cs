using System;
using ShipCheck.Exporters.Core;

namespace ShipCheck.Exporters.Xna
{
    /// <summary>
    /// What a game says about its captures (docs/exporters.md 15.5). The `Obj` members are the Core's own settings
    /// (`new Obj().Set(...)`, or `Model.FromJson`); a member it does not know is refused.
    /// </summary>
    public sealed class ShipCheckOptions
    {
        /// <summary>The opt-in: false (the default) records and writes nothing, whatever the command line says.</summary>
        public bool AllowCapture;
        /// <summary>Any of "performance", "stability", "input" and "audio".</summary>
        public string[] Kinds = { "performance" };
        /// <summary>An absolute folder outside the game's own; "" for the default.</summary>
        public string DataFolder = "";
        /// <summary>The file names start with this and the start time.</summary>
        public string SessionName = "session";
        /// <summary>Files per capture before it stops, 1 to 999; 0 for the number the backend judges.</summary>
        public int MaxSegments;
        /// <summary>Performance labels.</summary>
        public string Name = "", Hardware = "";
        /// <summary>Performance: the name given to `Scene` to the scene id.</summary>
        public Obj Scenes;
        /// <summary>Performance: the budget, copied as given.</summary>
        public Obj Budget;
        /// <summary>{resources, interval_ms, warmup_ms, name, build}</summary>
        public Obj Stability;
        /// <summary>{devices, name, profile}</summary>
        public Obj Input;
        /// <summary>{cues, visuals, window_ms, name, build}</summary>
        public Obj Audio;
        /// <summary>UI exports: {resolutions: [{width, height}], backdrop, strict, stem, name, build}; all optional.</summary>
        public Obj Ui;
        /// <summary>Lays the screens out at the given size and reports their elements (docs/exporters.md 15.4).</summary>
        public Action<int, int, UiRecorder> UiLayout;
        /// <summary>Instead of `UiLayout`, for a game that cannot: reports the screens as they are at the current back buffer size.</summary>
        public Action<UiRecorder> UiCurrent;
        /// <summary>Where the exporter's lines go.</summary>
        public Action<string> Log = Console.Error.WriteLine;
    }
}
