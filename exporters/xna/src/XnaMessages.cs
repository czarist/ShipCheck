using System.Collections.Generic;
using System.Text.RegularExpressions;
using ShipCheck.Exporters.Core;

namespace ShipCheck.Exporters.Xna
{
    /// <summary>
    /// The English lines of problems and notes. The texts are the Core's, except where its text names a Godot or Unity
    /// setting, or does not say a case this seam has; codes of the Core never change. `Own` holds the codes only this
    /// seam has.
    /// </summary>
    public static class XnaMessages
    {
        public const string CallInCallback = "exporter.call_in_callback";

        public static readonly IReadOnlyDictionary<string, string> Own = new Dictionary<string, string>
        {
            { CallInCallback, "\"{call}\" was called from a callback of the game (Log or a counter) and was refused; nothing changed. Call it from the game loop." },
        };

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
            if (!Own.TryGetValue(code, out text) && !Overrides.TryGetValue(code, out text)) return Messages.Text(problem);
            return code + ": " + Fill(text, problem);
        }

        /// <summary>Each `{name}` the problem has, in one pass (a value is never read as a placeholder); others stay.</summary>
        private static string Fill(string template, Obj problem)
        {
            return Regex.Replace(template, @"\{([^}]*)\}",
                match => problem.Has(match.Groups[1].Value) ? Core.Text.Str(problem[match.Groups[1].Value]) : match.Value);
        }
    }
}
