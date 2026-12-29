using Microsoft.Xna.Framework;
using ShipCheck.Exporters.Xna;

// Level 2 (docs/exporters.md 15.6): a strict game that references the library, compiled against each platform package.
// Never run here.
public sealed class CompileGame : Game
{
    private readonly GraphicsDeviceManager graphics;

    public CompileGame()
    {
        graphics = new GraphicsDeviceManager(this);
    }

    protected override void Initialize()
    {
        Window.Title = Signature.Game() + " " + graphics.PreferredBackBufferWidth;
        base.Initialize();
    }

    private static void Main()
    {
        using var game = new CompileGame();
        game.Run();
    }
}
