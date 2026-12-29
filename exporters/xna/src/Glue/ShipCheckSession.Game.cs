using System;
using Microsoft.Xna.Framework;
using Microsoft.Xna.Framework.Audio;

namespace ShipCheck.Exporters.Xna
{
    // The framework side of the session: glue, outside the coverage gate, proved by the game of tests/SeamGame.
    public sealed partial class ShipCheckSession
    {
        /// <summary>
        /// The session of `game`, made in its `Initialize`. The files are finished when the game is disposed
        /// (`Game.Disposed`) or, for a game that never is, when the process ends: `Game.Exiting` can still be cancelled
        /// by a handler or an override that runs after this one. Both events are taken only once something records, so
        /// a game without `AllowCapture` has neither; disposing gives the process-wide one back.
        /// </summary>
        public ShipCheckSession(Game game, ShipCheckOptions options) : this(new XnaHost(game), options)
        {
            EventHandler processEnds = (sender, args) => Stop();
            var hooked = false;
            EventHandler<EventArgs> disposed = null;
            disposed = (sender, args) =>
            {
                Stop();
                // The process-wide event would keep this session and its game alive.
                AppDomain.CurrentDomain.ProcessExit -= processEnds;
                game.Disposed -= disposed;
                hooked = false;
            };
            _recording = () =>
            {
                if (hooked) return;
                hooked = true;
                game.Disposed += disposed;
                AppDomain.CurrentDomain.ProcessExit += processEnds;
            };
            if (Running) _recording();  // the command line started it before the line above
        }

        /// <summary>One `Game.Update`. The elapsed time of `gameTime` is not a measurement and is never used.</summary>
        public void Update(GameTime gameTime) { Update(); }

        /// <summary>The sector 1 to 8 of an emitter as the listener hears it, 0 when there is none (also with no listener or emitter).</summary>
        public static int DirectionOf(AudioListener listener, AudioEmitter emitter)
        {
            if (listener == null || emitter == null) return 0;
            return Listener.Sector(Framework.Plain(listener.Position), Framework.Plain(listener.Forward), Framework.Plain(listener.Up), Framework.Plain(emitter.Position));
        }
    }
}
