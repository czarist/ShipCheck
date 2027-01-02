using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Linq;
using System.Reflection;
using Microsoft.Xna.Framework;
using Microsoft.Xna.Framework.Audio;
using Microsoft.Xna.Framework.Graphics;
using Microsoft.Xna.Framework.Input;
using ShipCheck.Exporters.Core;
using ShipCheck.Exporters.Xna;

/// <summary>
/// `SeamGame &lt;scenario&gt; &lt;data folder&gt; [--shipcheck-* ...]`. The script runs on the count of frames drawn, never
/// on time, so what each frame does is known: tests/Unit/SeamTests3.cs holds the expected values.
///   full     starts all four captures from code and plays the script; exits by itself
///   blocked  the same without AllowCapture: nothing may be written
///   switch   no call to Start, the default data folder and no Dispose: the command line starts it, the end of the process ends it
///   crash    as full, with an exception that nothing catches at frame 60
///   exit-counter     as full; a counter of the game calls Environment.Exit from frame 60 on
///   dispose-counter  as full; a counter of the game disposes the game from frame 60 on
///   exit-ui          as full; the UI callback calls Environment.Exit at the second size of an export at frame 60
///   dispose-ui       as full; the UI callback disposes the game at the second size of an export at frame 60
///   exit-update      as full; Update calls Environment.Exit at frame 60, outside any callback
///   ui       no capture: `ExportUi` from code, the screens at the back buffer's size (`UiCurrent`)
///   ui-switch  no capture and no call: `--shipcheck-ui` exports two sizes through `UiLayout` at the first update
///   fixture  the sessions of the fixture game (Fixture.cs; its arguments are the output and conformance folders)
/// </summary>
public sealed class SeamGame : Game
{
    public const int Frames = 120;

    private readonly GraphicsDeviceManager graphics;
    private readonly string scenario;
    private readonly string folder;
    private ShipCheckSession session;
    private SpriteBatch sprites;
    private Texture2D white;
    private string scene = "menu";
    private int drawn;
    private int step = -1;
#if !SHIPCHECK_FNA
    private int exits;
#endif
    private bool left;

    public SeamGame(string scenario, string folder)
    {
        this.scenario = scenario;
        this.folder = folder;
        graphics = new GraphicsDeviceManager(this) { PreferredBackBufferWidth = 320, PreferredBackBufferHeight = 180 };
    }

    private static List<object> L(params object[] items) { return new List<object>(items); }

    private static Obj O() { return new Obj(); }

    private static Obj Control(string name, string type, string source, long code, Obj applied = null)
    {
        var control = O().Set("name", name).Set("type", type).Set("source", O().Set(source, code));
        if (applied != null) control.Set("applied", applied);
        return control;
    }

    private static Obj Stick(string value) { return O().Set("negative", value).Set("positive", value); }

    private ShipCheckOptions Options()
    {
        var options = new ShipCheckOptions
        {
            AllowCapture = scenario != "blocked",
            DataFolder = scenario == "switch" ? "" : folder,
            Kinds = new[] { "performance", "stability", "input", "audio" },
            Name = "seam game",
            Scenes = O().Set("menu", "menu").Set("level", "level_1"),
            Budget = O().Set("default", O().Set("minFps", 30L).Set("maxDrawCalls", 100L)),
        };
        if (scenario == "exit-ui" || scenario == "dispose-ui")
        {
            options.Ui = O().Set("resolutions", L(O().Set("width", 640L).Set("height", 360L), O().Set("width", 800L).Set("height", 600L)));
            options.UiLayout = (width, height, ui) =>
            {
                Report(ui);
                if (width != 800) return;
                Console.WriteLine("seam: leaving from the ui callback");
                if (scenario == "exit-ui") Environment.Exit(0);
                Dispose();
            };
        }
        if (scenario == "ui") options.UiCurrent = ui => Report(ui);
        if (scenario == "ui-switch" || scenario == "blocked")
        {
            options.Ui = O().Set("resolutions", L(O().Set("width", 640L).Set("height", 360L), O().Set("width", 800L).Set("height", 600L)));
            options.UiLayout = (width, height, ui) =>
            {
                Console.WriteLine("seam: ui callback " + width + "x" + height);
                Report(ui);
            };
        }
        options.Stability = O().Set("interval_ms", 100L).Set("resources", L(
            O().Set("id", "managed").Set("source", "memory_managed"),
            O().Set("id", "working_set").Set("source", "memory_working_set"),
            O().Set("id", "threads").Set("source", "threads"),
            O().Set("id", "handles").Set("source", "handles"),
            O().Set("id", "sprites").Set("kind", "objects").Set("unit", "count")));
        if (scenario == "exit-counter" || scenario == "dispose-counter")
        {
            Func<long> leaves = Leave;
            ((List<object>)options.Stability["resources"]).Add(O().Set("id", "leaves").Set("kind", "objects").Set("unit", "count").Set("callable", leaves));
        }
        options.Input = O().Set("devices", L(
            O().Set("id", "pad").Set("kind", "gamepad").Set("controls", L(
                Control("left_x", "axis", "pad_axis", 0, Stick("left_x_independent")),
                Control("right_x", "axis", "pad_axis", 2, Stick("right_x_circular")),
                Control("right_trigger", "trigger", "pad_trigger", 1, O().Set("action", "right_trigger_independent")),
                Control("a", "button", "pad_button", (long)Buttons.A, O().Set("call", true)),
                Control("left_y", "axis", "pad_axis", 1), Control("right_y", "axis", "pad_axis", 3),
                Control("left_trigger", "trigger", "pad_trigger", 0))),
            O().Set("id", "keyboard").Set("kind", "keyboard").Set("controls", L(Control("z", "button", "key", (long)Keys.Z))),
            O().Set("id", "mouse").Set("kind", "mouse").Set("controls", L(Control("left", "button", "mouse_button", 0)))));
        options.Audio = O().Set("visuals", L("door_icon")).Set("cues", L(
            O().Set("id", "door_open").Set("role", "gameplay").Set("alternatives", L("door_icon")).Set("directional", true)));
        return options;
    }

    private static void Report(UiRecorder ui)
    {
        var menu = ui.Screen("menu");
        menu.Contrast("title", "text", 10, 10, 100, 20, fg: "#ffffff", bg: "#000000", size: 20);
        menu.Layout("play", "button", true, 10, 40, 100, 32);
    }

    /// <summary>The counter of the scenarios that leave from inside a callback of the session.</summary>
    private long Leave()
    {
        if (step < 60 || left) return 1;
        left = true;
        if (scenario == "exit-counter") Environment.Exit(0);
        Dispose();
        Console.WriteLine("seam: disposed in a counter running=" + session.Running + " exit handlers=" + Hooks());
        // The framework is gone: nothing of the game may run on. The session is finished, so this ends the process.
        Environment.Exit(0);
        return 1;
    }

    protected override void Initialize()
    {
        base.Initialize();
        Console.WriteLine("seam: started runtime=" + Environment.Version.Major);
        session = new ShipCheckSession(this, Options());
#if !SHIPCHECK_FNA
        // Subscribed after the session, so it cancels after anything the session does on Exiting.
        Exiting += (sender, args) => args.Cancel |= exits == 1;
#endif
        session.Scene("menu");  // before Start: the session remembers it
        if (scenario != "switch" && !scenario.StartsWith("ui", StringComparison.Ordinal)) session.Start();
        Sdl.AttachPad();
    }

    protected override void LoadContent()
    {
        sprites = new SpriteBatch(GraphicsDevice);
        white = new Texture2D(GraphicsDevice, 1, 1);
        white.SetData(new[] { Color.White });
    }

    protected override void Update(GameTime gameTime)
    {
        if (step != drawn)
        {
            step = drawn;
            Script();
        }
        if (scenario == "exit-update" && step == 60) Environment.Exit(0);
        if ((scenario == "exit-ui" || scenario == "dispose-ui") && step == 60)
        {
            var result = session.ExportUi();
            Console.WriteLine("seam: ui ok=" + result.Ok + " files=" + result.Paths.Count + " running=" + session.Running);
            Environment.Exit(0);  // the framework is gone: nothing of the game may run on
        }
        session.Counter("sprites", 10);
        session.Update(gameTime);
        base.Update(gameTime);
    }

    private void Script()
    {
        switch (step)
        {
            case 5:
                if (scenario == "ui") Console.WriteLine("seam: ui ok=" + session.ExportUi().Ok);
                break;
            case 10: Sdl.Axis(0, 3277); break;
            case 20:
                Sdl.Axis(0, 16384);
                Sdl.Axis(2, 16384);
                Sdl.Axis(3, 16384);  // off both axes, where a circular dead zone differs from one per axis
                break;
            case 22: Sdl.Axis(1, -16384); break;  // SDL's Y points down: up for the framework
            case 25: Sdl.Axis(5, 16384); break;
            case 26: Sdl.Axis(4, 0); break;
            case 45: Sdl.Mouse(true); break;
            case 47: Sdl.Mouse(false); break;
            case 30: Sdl.Button(0, true); session.RecordApplied("pad", "a", 1); break;
            case 35: Sdl.Button(0, false); session.RecordApplied("pad", "a", 0); break;
            case 38: Sdl.Key('z', true); break;
            case 42: Sdl.Key('z', false); break;
            case 40:
                scene = "level";
                session.Scene("level");
                break;
            case 50:
                var listener = new AudioListener();  // at the origin, facing -Z
                var emitter = new AudioEmitter { Position = new Vector3(3, 0, 0) };
                // Reported, not thrown: SeamTests3 has a test of its own for it (E54).
                Console.WriteLine("seam: null listener=" + Answer(() => ShipCheckSession.DirectionOf(null, emitter)));
                Console.WriteLine("seam: null emitter=" + Answer(() => ShipCheckSession.DirectionOf(listener, null)));
                var direction = ShipCheckSession.DirectionOf(listener, emitter);
                session.Cue("door_open", direction);
                session.Visual("door_icon", direction);
                break;
            case 60:
                // The deliberate slow frame: at least 150 ms of work before frame 61.
                var watch = Stopwatch.StartNew();
                while (watch.ElapsedMilliseconds < 150) { }
                if (scenario == "crash") throw new InvalidOperationException("the game crashed");
                break;
            case 70: Sdl.DetachPad(); break;  // unplugged with sticks and triggers held
#if !SHIPCHECK_FNA  // FNA 26.12 has no way to cancel an exit
            case 100: Exit(); break;  // cancelled by a handler: the session must go on
            case 110: Exit(); break;  // cancelled by the override, after base.OnExiting
#endif
            case Frames: Exit(); break;
        }
    }

    private static string Answer(Func<int> call)
    {
        try { return call().ToString(); }
        catch (Exception e) { return e.GetType().Name; }
    }

#if !SHIPCHECK_FNA
    protected override void OnExiting(object sender, ExitingEventArgs args)
    {
        exits++;
        base.OnExiting(sender, args);
        if (exits == 2) args.Cancel = true;
    }
#endif

    protected override void Draw(GameTime gameTime)
    {
        drawn++;
        GraphicsDevice.Clear(Color.Black);
        // One deferred batch of ten sprites is one draw call; each immediate sprite is one more: 4 in the menu, 7 in the level.
        sprites.Begin();
        for (var i = 0; i < 10; i++) sprites.Draw(white, new Rectangle(i * 20, 10, 10, 10), Color.White);
        sprites.End();
#if SHIPCHECK_FNA
        sprites.Begin(SpriteSortMode.Immediate, BlendState.AlphaBlend);  // FNA has no overload with only a sort mode
#else
        sprites.Begin(SpriteSortMode.Immediate);
#endif
        for (var i = 0; i < (scene == "menu" ? 3 : 6); i++) sprites.Draw(white, new Rectangle(i * 20, 40, 10, 10), Color.Red);
        sprites.End();
        base.Draw(gameTime);
    }

    protected override void EndDraw()
    {
        session.Frame();
        base.EndDraw();
    }

    /// <summary>
    /// The exporter's handlers on the process-wide exit event, which would keep a session and its game alive. Read
    /// from the runtime's own field: the event has no public list, and no garbage collection is involved.
    /// </summary>
    private static int Hooks()
    {
        // .NET 8 keeps the handlers in a static field of AppContext, .NET 11 in a field of the current AppDomain.
        var flags = BindingFlags.NonPublic | BindingFlags.Public | BindingFlags.Static | BindingFlags.Instance;
        var field = typeof(AppContext).GetField("ProcessExit", flags) ?? typeof(AppDomain).GetField("ProcessExit", flags);
        if (field == null) throw new InvalidOperationException("the ProcessExit handlers are not there to read");
        var handlers = (Delegate)field.GetValue(field.IsStatic ? null : AppDomain.CurrentDomain);
        return handlers == null ? 0 : handlers.GetInvocationList().Count(h => h.Method.DeclaringType.Assembly == typeof(ShipCheckSession).Assembly);
    }

    private static int Main(string[] args)
    {
        Console.WriteLine("seam: main");  // the marks say how far a game that does not end has got
        if (args.Length == 3 && args[0] == "fixture")
        {
            using (var fixture = new FixtureGame(args[1], args[2]))
            {
                fixture.Run();
                return fixture.Failed ? 1 : 0;
            }
        }

        var game = new SeamGame(args[0], args[1]);
        Console.WriteLine("seam: running the framework");
        game.Run();
        Console.WriteLine("seam: exit handlers=" + Hooks());
        // No Stop() here: the session must finalise by itself, on Game.Disposed or at the end of the process.
        Console.WriteLine("seam: drawn=" + game.drawn + " running=" + game.session.Running + " runtime=" + Environment.Version.Major);
        if (game.scenario != "switch")
        {
            game.Dispose();
            Console.WriteLine("seam: disposed running=" + game.session.Running + " exit handlers=" + Hooks());
        }
        return 0;
    }
}
