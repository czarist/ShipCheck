using Microsoft.Xna.Framework;
using Microsoft.Xna.Framework.Input;

namespace ShipCheck.Exporters.Xna
{
    /// <summary>What the session reads from the framework. It only reads and decides nothing about a format.</summary>
    internal sealed class XnaHost : HostBase
    {
        private readonly Game _game;

        public XnaHost(Game game) { _game = game; }

        public override string Engine { get { return Framework.Engine(); } }

        public override bool HasDrawCalls { get { return Framework.HasDrawCalls; } }

        public override long DrawCalls() { return Framework.DrawCalls(_game.GraphicsDevice); }

        public override void BackBuffer(out int width, out int height)
        {
            var parameters = _game.GraphicsDevice.PresentationParameters;
            width = parameters.BackBufferWidth;
            height = parameters.BackBufferHeight;
        }

        public override double Axis(PadAxis axis, PadZone zone, int player)
        {
            var mode = zone == PadZone.None ? GamePadDeadZone.None : zone == PadZone.Circular ? GamePadDeadZone.Circular : GamePadDeadZone.IndependentAxes;
            var state = GamePad.GetState((PlayerIndex)player, mode);
            switch (axis)
            {
                case PadAxis.LeftX: return state.ThumbSticks.Left.X;
                case PadAxis.LeftY: return state.ThumbSticks.Left.Y;
                case PadAxis.RightX: return state.ThumbSticks.Right.X;
                case PadAxis.RightY: return state.ThumbSticks.Right.Y;
                case PadAxis.LeftTrigger: return state.Triggers.Left;
                default: return state.Triggers.Right;
            }
        }

        public override bool Down(string source, int code, int player)
        {
            if (source == "key") return Keyboard.GetState().IsKeyDown((Keys)code);
            if (source == "pad_button") return GamePad.GetState((PlayerIndex)player).IsButtonDown((Buttons)code);
            var mouse = Mouse.GetState();
            var button = code == 0 ? mouse.LeftButton : code == 1 ? mouse.RightButton : code == 2 ? mouse.MiddleButton : code == 3 ? mouse.XButton1 : mouse.XButton2;
            return button == ButtonState.Pressed;
        }
    }
}
