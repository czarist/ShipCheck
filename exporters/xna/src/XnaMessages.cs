using System.Collections.Generic;
using ShipCheck.Exporters.Core;

namespace ShipCheck.Exporters.Xna
{
    /// <summary>
    /// The English lines of problems and notes. The texts are the Core's, except where its text names a Godot or Unity
    /// setting, or does not say a case this seam has; codes never change.
    /// </summary>
    public static class XnaMessages
    {
        public static readonly IReadOnlyDictionary<string, string> Overrides = new Dictionary<string, string>
        {
            { "exporter.capture_release_blocked", "Nothing is recorded: the game has not set ShipCheckOptions.AllowCapture." },
            { "exporter.input_action_missing", "The applied value \"{action}\" of the device \"{device}\", control \"{control}\" is not one the exporter offers (a name such as left_x_circular); nothing was started." },
            { "exporter.destination_refused", "The destination \"{destination}\" is refused: it leaves the data folder, or the data folder is relative or inside the game's own folder." },
        };

        /// <summary>One line, its stable code in front.</summary>
        public static string Line(Obj problem)
        {
            var code = Core.Text.Str(problem.Get("code"));
            string text;
            if (!Overrides.TryGetValue(code, out text)) return Messages.Text(problem);
            foreach (var key in problem.Keys) text = text.Replace("{" + key + "}", Core.Text.Str(problem[key]));
            return code + ": " + text;
        }
    }
}
