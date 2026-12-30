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
        public const string UiCallbackFailed = "exporter.ui_callback_failed";
        public const string UiNothingReported = "exporter.ui_nothing_reported";
        public const string UiLimit = "exporter.ui_limit";
        public const string UiNotReported = "exporter.ui_not_reported";
        public const string UiContrastNotWritten = "exporter.ui_contrast_not_written";
        public const string UiHidden = "exporter.ui_hidden";

        public static readonly IReadOnlyDictionary<string, string> Own = new Dictionary<string, string>
        {
            { CallInCallback, "\"{call}\" was called from a callback of the game (Log, a counter or a UI callback) and was refused; nothing changed. Call it from the game loop." },
            { UiCallbackFailed, "The UI callback threw {error} at {width}x{height}; nothing was written." },
            { UiNothingReported, "The UI export has no element to write: set ShipCheckOptions.UiLayout or UiCurrent and report the screens in it; nothing was written." },
            { UiLimit, "The UI callbacks made more than {limit} {what} in one export; nothing was written." },
            { UiNotReported, "{count} time(s) a screen had nothing to write at a size (not opened, or opened with no element there, though it has some at another size), the first is \"{screen}\" at {width}x{height}." },
            { UiContrastNotWritten, "{count} contrast element(s) were reported only at a size after the first and are not written (the contrast file takes the first size), the first is \"{element}\"." },
            { UiHidden, "{count} element report(s) are hidden (an empty box, or inside an element that clips and has an empty box) and are not written." },
        };

        public static readonly IReadOnlyDictionary<string, string> Overrides = new Dictionary<string, string>
        {
            { "exporter.mark_invalid", "The value \"{key}\" of the report \"{path}\" is not valid (a box that is NaN, infinite or negative, a repeated or unknown id, a kind that the format does not have, a colour that is not #rrggbb, or a value the format refuses); nothing was written." },
            { "exporter.id_too_long", "The id of the element \"{path}\" is {length} characters, over the limit of {limit}; ids are never shortened; nothing was written." },
            { "exporter.id_invalid", "The id \"{path}\" does not match the id grammar of the format (letters, digits and _ . / : -, from 1 to 64, starting with a letter or digit); ids are never rewritten; nothing was written." },
            { "exporter.element_unresolved", "{count} element(s) were left out because the report gave no usable value (reason \"{reason}\"), the first is \"{element}\"." },
            { "exporter.background_unknown", "{count} element(s) were left out because the colour behind them is not known (reason \"{reason}\"), the first is \"{element}\"; say it with `bg`, the screen's backdrop or the setting \"backdrop\"." },
            { "exporter.limit_elements", "The screen \"{screen}\" has {count} elements, over the limit of {limit} the format allows for a screen; nothing was written." },
            { "exporter.limit_interactive", "The screen \"{screen}\" has {count} interactive elements, over the limit of {limit} the format allows for a screen at a size; nothing was written." },
            { "exporter.limit_exports", "The export needs {count} files for {units} {unit} and {elements} element(s), over the {limit} a run writes (each holds at most {most} and {per} elements); nothing was written." },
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
