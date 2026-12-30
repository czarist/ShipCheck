using System.Numerics;
using ShipCheck.Exporters.Core.Capture;

namespace ShipCheck.Exporters.Xna
{
    /// <summary>The direction of a sound in the listener's own frame (docs/exporters.md 15.4).</summary>
    public static class Listener
    {
        /// <summary>
        /// The sector 1 to 8 of `source` seen by a listener at `position` that faces `forward` with `up` above its head
        /// (XNA's default forward is -Z, its up +Y). Only the angle in the listener's horizontal plane counts; 0 when
        /// there is none (the source at, above or below the listener, or a listener with no usable frame).
        /// </summary>
        public static int Sector(Vector3 position, Vector3 forward, Vector3 up, Vector3 source)
        {
            var right = Vector3.Normalize(Vector3.Cross(forward, up));
            var ahead = Vector3.Normalize(Vector3.Cross(up, right));
            var to = source - position;
            return Direction.FromLocalZForward(Vector3.Dot(to, right), Vector3.Dot(to, ahead));
        }
    }
}
