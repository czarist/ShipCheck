using System;
using Microsoft.Xna.Framework;
using ShipCheck.Exporters.Xna;

// The clean game of level 5: the calls of the README and nothing else. `PackageGame <data folder> [--shipcheck-capture]`;
// the opt-in comes from SHIPCHECK_TEST_ALLOW so that one published build can be run with and without it.
internal sealed class PackageGame : Game
{
    private readonly string folder;
    private ShipCheckSession? session;
    private int frames;

    private PackageGame(string folder)
    {
        this.folder = folder;
        _ = new GraphicsDeviceManager(this) { PreferredBackBufferWidth = 320, PreferredBackBufferHeight = 180 };
    }

    protected override void Initialize()
    {
        base.Initialize();
        session = new ShipCheckSession(this, new ShipCheckOptions
        {
            AllowCapture = Environment.GetEnvironmentVariable("SHIPCHECK_TEST_ALLOW") == "1",
            DataFolder = folder,
            UiCurrent = ui =>
            {
                var menu = ui.Screen("menu");
                menu.Contrast("title", "text", 10, 10, 100, 20, fg: "#ffffff", bg: "#000000", size: 20);
                menu.Layout("play", "button", true, 10, 40, 100, 32);
            },
        });
    }

    protected override void Update(GameTime gameTime)
    {
        session!.Update(gameTime);
        if (frames >= 30) Exit();
        base.Update(gameTime);
    }

    protected override void Draw(GameTime gameTime)
    {
        GraphicsDevice.Clear(Color.Black);
        frames++;
        base.Draw(gameTime);
    }

    protected override void EndDraw()
    {
        session!.Frame();
        base.EndDraw();
    }

    private static void Main(string[] args)
    {
        using var game = new PackageGame(args[0]);
        game.Run();
    }
}
