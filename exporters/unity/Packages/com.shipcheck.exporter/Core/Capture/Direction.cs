using System;

namespace ShipCheck.Exporters.Core.Capture
{
    /// <summary>
    /// The direction of a sound or a visual event as the eight sectors of docs/audio-cues.md 2.7, from a whole-degree
    /// angle (docs/exporters.md 3.6: integer arithmetic on a whole-degree angle). Sectors are numbered clockwise from
    /// the way the listener faces: 1 front, 2 front right, 3 right, 4 back right, 5 back, 6 back left, 7 left, 8 front
    /// left; 0 means no direction. Each sector is 45 whole degrees wide and the front one is -22 to 22 degrees, so a
    /// boundary never falls between two whole degrees: 22 is the front, 23 is the front right, 337 is the front left
    /// and 338 is the front. The sector after 8 is 1 (the wrap). The core takes plain numbers, never an engine vector
    /// type, so the engine seam only has to measure an angle.
    /// </summary>
    public static class Direction
    {
        public const int Sectors = 8;
        public const int Turn = 360;
        public const int Width = 45;
        public const int Half = 22;
        public const int None = -1000;  // the `angle` of a target that has none

        /// <summary>The sector 1 to 8 of an angle in whole degrees, clockwise from the facing direction (negative ones count anticlockwise).</summary>
        public static int Sector(int degrees)
        {
            var turn = ((degrees % Turn) + Turn) % Turn;
            return (turn + Half) % Turn / Width + 1;
        }

        /// <summary>
        /// The angle, in whole degrees (half away from zero) and clockwise as seen from above, from the vector `facing`
        /// to the vector `target`. Both vectors are in a plane whose second axis points down the screen, so a target to
        /// the right of a facing of (0, -1) is +90. -1000 when an angle does not exist (a zero vector, or a value that
        /// is not a number): never a made-up direction.
        /// </summary>
        public static int Angle(double facingX, double facingY, double targetX, double targetY)
        {
            if ((facingX == 0.0 && facingY == 0.0) || (targetX == 0.0 && targetY == 0.0)) return None;
            var radians = Math.Atan2(facingX * targetY - facingY * targetX, facingX * targetX + facingY * targetY);
            if (double.IsNaN(radians)) return None;
            return (int)Math.Round(radians * (180.0 / Math.PI), MidpointRounding.AwayFromZero);
        }

        /// <summary>
        /// The sector of `target` seen from a listener that faces `facing` (see Angle), 0 when there is no angle: a sound
        /// exactly at the listener has no direction, and a directional cue logged with 0 is refused by the capture.
        /// </summary>
        public static int FromVectors(double facingX, double facingY, double targetX, double targetY)
        {
            var degrees = Angle(facingX, facingY, targetX, targetY);
            return degrees == None ? 0 : Sector(degrees);
        }

        /// <summary>
        /// A 2D game with Y up (Unity's convention): the sector of a source for a listener that faces `facing`. The core
        /// measures with the second axis pointing down, so every Y flips. 0 when the source is at the listener.
        /// </summary>
        public static int FromYUp(float listenerX, float listenerY, float sourceX, float sourceY, float facingX, float facingY)
        {
            return FromVectors(facingX, -(double)facingY, (double)(sourceX - listenerX), -(double)(sourceY - listenerY));
        }

        /// <summary>
        /// A 3D game seen from the listener's own frame (Unity looks along +Z with +X to the right): `localX` and `localZ`
        /// are the source's coordinates in that frame. Only the horizontal angle counts, so a source straight above or
        /// below has none (0). The listener faces +Z, which is "up the screen", so Z flips.
        /// </summary>
        public static int FromLocalZForward(float localX, float localZ)
        {
            return FromVectors(0.0, -1.0, localX, -(double)localZ);
        }
    }
}
