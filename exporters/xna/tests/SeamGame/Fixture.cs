using System;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using Microsoft.Xna.Framework;
using Microsoft.Xna.Framework.Graphics;
using ShipCheck.Exporters.Core;
using ShipCheck.Exporters.Core.Capture;
using ShipCheck.Exporters.Xna;
using Model = ShipCheck.Exporters.Core.Model;

/// <summary>
/// `SeamGame fixture &lt;output folder&gt; &lt;conformance folder&gt;` (docs/exporters.md 15.6, level 4): the fixture game's
/// sessions, run inside a real MonoGame game loop. The data are the broken samples of the section 8.2 documents (the
/// conformance models), with their defects: frame spikes and a leak, a resource that grows, bad dead zones, a lost and
/// a missing cue. Nothing here comes from the clock or the machine, so the bytes are the same on every run: the session
/// reads a scripted host (clock, counters, input states) and the performance rows go into the Core's capture, because
/// the session measures each frame time itself and can never produce the sample's gap in the clock.
/// One folder per module; what each capture reported at its end is printed for tools/fixture.sh.
/// </summary>
public sealed class FixtureGame : Game
{
    private sealed class ScriptedHost : IHost
    {
        public long Clock;
        public string Stem = "";
        public string Kind = "";
        public readonly Dictionary<PadAxis, double> Axes = new Dictionary<PadAxis, double>();
        public readonly HashSet<string> Held = new HashSet<string>();

        public long Now() { return Clock; }
        public string[] CommandLine { get { return new[] { "SeamGame", Guard.Switch, Guard.SessionArg + Stem, Guard.Kinds + Kind }; } }
        public string DefaultDataFolder { get { return ""; } }
        public string GameFolder { get { return AppContext.BaseDirectory; } }
        public string Engine { get { return FixtureGame.Engine(); } }
        public string Stamp() { return "0"; }
#if SHIPCHECK_FNA
        public bool HasDrawCalls { get { return false; } }
#else
        public bool HasDrawCalls { get { return true; } }
#endif
        public long DrawCalls() { return 0; }
        public void BackBuffer(out int width, out int height) { width = 320; height = 180; }
        public long Counter(string source) { return -1; }
        public double Axis(PadAxis axis, PadZone zone, int player) { double value; return Axes.TryGetValue(axis, out value) ? value : 0; }
        public bool Down(string source, int code, int player) { return Held.Contains(source + ":" + code.ToString(CultureInfo.InvariantCulture)); }
    }

    private const int FramesPerUpdate = 100;

    private readonly string output;
    private readonly string vectors;
    private IEnumerator<bool> script;
    private bool failed;

    public FixtureGame(string output, string vectors)
    {
        this.output = Path.GetFullPath(output).Replace('\\', '/');
        this.vectors = vectors;
        new GraphicsDeviceManager(this) { PreferredBackBufferWidth = 320, PreferredBackBufferHeight = 180, SynchronizeWithVerticalRetrace = false };
        IsFixedTimeStep = false;
    }

    public bool Failed { get { return failed || script != null; } }

#if SHIPCHECK_FNA
    private static string Engine() { return "fna " + typeof(Game).Assembly.GetName().Version.ToString(2); }
#else
    private static string Engine() { return "monogame " + typeof(Game).Assembly.GetName().Version; }
#endif

    protected override void Initialize()
    {
        base.Initialize();
        script = Script().GetEnumerator();
    }

    protected override void Update(GameTime gameTime)
    {
        if (script != null && !script.MoveNext())
        {
            script = null;
            Exit();
        }
        base.Update(gameTime);
    }

    protected override void Draw(GameTime gameTime)
    {
        GraphicsDevice.Clear(Color.Black);
        base.Draw(gameTime);
    }

    private IEnumerable<bool> Script()
    {
        foreach (var step in Performance()) yield return step;
        foreach (var step in Stability()) yield return step;
        foreach (var step in Input("a")) yield return step;
        foreach (var step in Input("b")) yield return step;
        foreach (var step in Audio()) yield return step;
        foreach (var step in Ui()) yield return step;
    }

    private Obj Sample(string relative)
    {
        var parsed = Model.FromJson(File.ReadAllText(vectors + "/" + relative));
        if (!parsed.Ok) throw new InvalidOperationException(relative + " is not JSON");
        return (Obj)parsed.Value;
    }

    private string Folder(string module)
    {
        var folder = output + "/" + module;
        Directory.CreateDirectory(folder);
        return folder;
    }

    private static List<object> Items(Obj of, string key) { return (List<object>)of[key]; }

    private static long N(object value) { return Convert.ToInt64(value, CultureInfo.InvariantCulture); }

    private void Report(string label, Summary summary)
    {
        var notes = new SortedDictionary<string, int>(StringComparer.Ordinal);
        foreach (var note in summary.Notes)
        {
            var name = note["code"] + (note.Has("reason") ? ":" + note["reason"] : "") + (note.Has("count") ? "*" + note["count"] : "");
            notes[name] = notes.TryGetValue(name, out var seen) ? seen + 1 : 1;
        }
        var listed = new List<string>();
        foreach (var pair in notes) listed.Add(pair.Key + " x" + pair.Value.ToString(CultureInfo.InvariantCulture));
        Console.WriteLine("fixture: " + label + " state=" + summary.State + " files=" + summary.Files.Count + " ignored=" + summary.Ignored + " notes=[" + string.Join(", ", listed) + "]");
        if (summary.State != Session.Stopped || summary.Files.Count != 1) failed = true;
    }

    private static void Refused(string label, IList<Obj> problems)
    {
        if (problems.Count > 0) throw new InvalidOperationException(label + " refused: " + Messages.Text(problems[0]));
    }

    private IEnumerable<bool> Performance()
    {
        var model = Sample("performance-budget/broken.model.json");
        var scenes = Items(model, "scenes");
        var table = new Obj();
        foreach (string id in scenes) table.Set(id, id);
        var capture = new PerfCapture();
        Refused("performance", capture.Start(new Obj().Set("requested", true).Set("allow_release", true).Set("folder", Folder("performance_budget"))
            .Set("stem", "session").Set("signature", Signature.Game()).Set("metrics", Metrics(model)).Set("scenes", table).Set("budget", model["budget"])
            .Set("name", ((Obj)model["capture"])["name"]).Set("engine", Engine())));
        var markers = Items(model, "markers");
        var next = 0;
        var done = 0;
        foreach (List<object> row in Items(model, "frames"))
        {
            while (next < markers.Count && N(((List<object>)markers[next])[0]) <= N(row[0]))
            {
                var marker = (List<object>)markers[next++];
                capture.Scene(N(marker[0]), (string)scenes[(int)N(marker[1])]);
            }
            capture.Frame(N(row[0]), N(row[1]), N(row[2]), N(row[3]));
            if (++done % FramesPerUpdate == 0) yield return true;
        }
        Report("performance", capture.Stop());
    }

    /// <summary>The sample's metrics; without the draw calls where the framework does not count them (the column is left out).</summary>
    private static object Metrics(Obj model)
    {
#if SHIPCHECK_FNA
        return new List<object> { PerfCapture.Memory };
#else
        return model["metrics"];
#endif
    }

    /// <summary>A session started by its switches (so the stem is the sample's), over the scripted host.</summary>
    private ShipCheckSession Open(ScriptedHost host, string kind, string stem, ShipCheckOptions options)
    {
        host.Kind = kind;
        host.Stem = stem;
        options.AllowCapture = true;
        options.Log = line => Console.WriteLine(line);
        var session = ShipCheckSession.Over(host, options);
        if (!session.Running) throw new InvalidOperationException(kind + " did not start");
        return session;
    }

    private IEnumerable<bool> Stability()
    {
        var model = Sample("session-stability/broken.model.json");
        var host = new ScriptedHost();
        var times = new SortedSet<long>();
        var declared = new List<object>();
        foreach (Obj resource in Items(model, "resources"))
        {
            var values = new Dictionary<long, long>();
            foreach (List<object> sample in Items(resource, "samples"))
            {
                values[N(sample[0])] = N(sample[1]);
                times.Add(N(sample[0]));
            }
            // A counter with no reading at a time answers -1: the session drops that sample and says so.
            Func<long> read = () => values.TryGetValue(host.Clock / 1000, out var value) ? value : -1;
            declared.Add(new Obj().Set("id", resource["id"]).Set("kind", resource["kind"]).Set("unit", resource["unit"]).Set("callable", read));
        }
        var session = Open(host, "stability", "session", new ShipCheckOptions
        {
            DataFolder = Folder("session_stability"),
            Stability = new Obj().Set("resources", declared).Set("interval_ms", 10000L).Set("name", ((Obj)model["session"])["name"]),
        });
        foreach (var t in times)
        {
            host.Clock = t * 1000;
            session.Update();
            yield return true;
        }
        Report("stability", session.Stop());
    }

    private IEnumerable<bool> Input(string profile)
    {
        var model = Sample("input-sequence/" + profile + ".model.json");
        var recording = (Obj)model["recording"];
        var events = Items(model, "events");
        var applied = Items(model, "applied");
        // The sample's controls, in its order, and the source of each: the sticks, the right trigger and the A button.
        var sources = new[] { Tuple.Create("pad_axis", 0L), Tuple.Create("pad_axis", 1L), Tuple.Create("pad_trigger", 1L), Tuple.Create("pad_button", 4096L) };
        var devices = Items(model, "devices");
        var controls = Items((Obj)devices[0], "controls");
        var names = new List<string>();
        for (var i = 0; i < controls.Count; i++)
        {
            var control = (Obj)controls[i];
            names.Add((string)control["name"]);
            control.Set("source", new Obj().Set(sources[i].Item1, sources[i].Item2)).Set("applied", new Obj().Set("call", true));
        }
        var id = (string)((Obj)devices[0])["id"];
        var host = new ScriptedHost { Clock = N(((List<object>)events[0])[0]) };
        var session = Open(host, "input", "session-" + profile, new ShipCheckOptions
        {
            DataFolder = Folder("input_sequence"),
            Input = new Obj().Set("devices", devices).Set("name", recording["name"]).Set("profile", recording["profile"]),
        });
        var e = 0;
        var a = 0;
        while (e < events.Count || a < applied.Count)
        {
            var t = long.MaxValue;
            if (e < events.Count) t = N(((List<object>)events[e])[0]);
            if (a < applied.Count) t = Math.Min(t, N(((List<object>)applied[a])[0]));
            host.Clock = t;
            for (; e < events.Count && N(((List<object>)events[e])[0]) == t; e++)
            {
                var row = (List<object>)events[e];
                var control = (int)N(row[2]);
                var value = N(row[3]) / 1000000.0;
                if (control == 0) host.Axes[PadAxis.LeftX] = value;
                else if (control == 1) host.Axes[PadAxis.LeftY] = value;
                else if (control == 2) host.Axes[PadAxis.RightTrigger] = value;
                else if (value > 0) host.Held.Add("pad_button:4096");
                else host.Held.Remove("pad_button:4096");
            }
            session.Update();
            for (; a < applied.Count && N(((List<object>)applied[a])[0]) == t; a++)
            {
                var row = (List<object>)applied[a];
                session.RecordApplied(id, names[(int)N(row[2])], N(row[3]) / 1000000.0);
            }
            yield return true;
        }
        Report("input " + profile, session.Stop());
    }

    /// <summary>
    /// The screens of the Godot fixture (exporters/godot/fixture-project/ui), with its intentional defects, reported
    /// through the marks API: the ids, colours, sizes and boxes are those Godot 4.8 laid out (the files
    /// exporters/unreal/fixture/godot48 keeps). Hand-written: no framework lays anything out here.
    /// </summary>
    private static void Screens(UiRecorder ui)
    {
        const string Dark = "#202020", Black = "#000000", White = "#ffffff", Red = "#ff0000";
        var menu = ui.Screen("main_menu");
        menu.Contrast("title", "text", 100, 40, 400, 50, White, Dark, 32, 700);
        menu.Contrast("error_text", "text", 100, 120, 300, 30, Red, Dark, 16);
        menu.Contrast("play_border", "component", 100, 180, 200, 60, "#e0e0e0", Dark);
        menu.Contrast("divider", "component", 100, 260, 400, 4, "#404040", Dark);
        menu.Layout("title", "text", false, 100, 40, 400, 50, textOverflow: false);
        menu.Layout("error_text", "text", false, 100, 120, 300, 30, textOverflow: false);
        var hud = ui.Screen("hud");
        hud.Contrast("danger_label", "text", 40, 40, 200, 30, Red, Black, 18);
        hud.Contrast("health_icon", "component", 40, 90, 32, 32, Red, "#004000");
        hud.Layout("danger_label", "text", false, 40, 40, 200, 30, textOverflow: false);
        var settings = ui.Screen("settings");
        settings.Contrast("label_hint", "text", 100, 40, 300, 30, "#777777", White, 16);
        settings.Contrast("label_ok", "text", 100, 90, 300, 30, "#767676", White, 16);
        settings.Contrast("caption_large", "text", 100, 140, 400, 50, "#959595", White, 24);
        settings.Contrast("old_logo", "exempt", 100, 220, 64, 64);
        settings.Layout("label_hint", "text", false, 100, 40, 300, 30, textOverflow: false);
        settings.Layout("label_ok", "text", false, 100, 90, 300, 30, textOverflow: false);
        settings.Layout("caption_large", "text", false, 100, 140, 400, 50, textOverflow: false);
        var stress = ui.Screen("stress");
        stress.Contrast("overflow_title", "exempt", 400, 100, 120, 24);
        stress.Layout("overflow_title", "text", false, 400, 100, 120, 24, textOverflow: true);
        stress.Layout("item_icon", "image", false, 1240, 100, 100, 100);
        stress.Layout("clipper", "container", false, 20, 400, 200, 100, clip: true);
        stress.Layout("inner_button", "button", true, 170, 410, 200, 40, parent: "clipper");
        stress.Layout("heal_button", "button", true, 500, 600, 100, 48);
        stress.Layout("buff_button", "button", true, 560, 600, 100, 48);
        stress.Layout("menu_button", "button", true, 900, 600, 80, 20);
        stress.Layout("mute_button", "button", true, 1000, 600, 10, 10);
        stress.Layout("use_button", "button", true, 1300, 600, 120, 56);
    }

    private IEnumerable<bool> Ui()
    {
        var host = new ScriptedHost();
        var folder = Folder("ui");
        var session = ShipCheckSession.Over(host, new ShipCheckOptions
        {
            AllowCapture = true,
            DataFolder = folder,
            Log = line => Console.WriteLine(line),
            Ui = new Obj().Set("name", "Menu, HUD and settings").Set("stem", "fixture").Set("resolutions", new List<object>
            {
                new Obj().Set("width", 1280L).Set("height", 720L), new Obj().Set("width", 3440L).Set("height", 1440L),
            }),
            UiLayout = (width, height, ui) => Screens(ui),
        });
        var result = session.ExportUi();
        Console.WriteLine("fixture-ui: ok=" + result.Ok + " files=" + result.Paths.Count + " notes=" + result.Notes.Count);
        if (!result.Ok || result.Paths.Count != 2 || result.Notes.Count != 0) failed = true;
        // One folder per module, as the other fixtures.
        foreach (var path in result.Paths)
        {
            var module = path.EndsWith(".ui-contrast.json", StringComparison.Ordinal) ? "ui_contrast" : "layout_stress";
            File.Move(path, Folder(module) + "/" + Path.GetFileName(path));
        }
        Directory.Delete(folder);
        yield return true;
    }

    private IEnumerable<bool> Audio()
    {
        var model = Sample("audio-cues/broken.model.json");
        var cues = Items(model, "cues");
        var visuals = Items(model, "visuals");
        var sounds = Items(model, "audioEvents");
        var shown = Items(model, "visualEvents");
        var host = new ScriptedHost();
        var session = Open(host, "audio", "session", new ShipCheckOptions
        {
            DataFolder = Folder("audio_cues"),
            Audio = new Obj().Set("cues", cues).Set("visuals", visuals).Set("name", ((Obj)model["log"])["name"]),
        });
        var s = 0;
        var v = 0;
        while (s < sounds.Count || v < shown.Count)
        {
            // Merged by time, the sound first.
            if (v >= shown.Count || (s < sounds.Count && N(((List<object>)sounds[s])[0]) <= N(((List<object>)shown[v])[0])))
            {
                var row = (List<object>)sounds[s++];
                host.Clock = N(row[0]);
                session.Cue((string)((Obj)cues[(int)N(row[1])])["id"], (int)N(row[2]));
            }
            else
            {
                var row = (List<object>)shown[v++];
                host.Clock = N(row[0]);
                session.Visual((string)visuals[(int)N(row[1])], (int)N(row[2]));
            }
            yield return true;
        }
        Report("audio", session.Stop());
    }
}
