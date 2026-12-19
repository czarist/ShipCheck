using System.Collections.Generic;

namespace ShipCheck.Exporters.Core
{
    /// <summary>
    /// The seven formats an exporter writes (docs/exporters.md 1), each `formatVersion` 1: the id the plugin uses,
    /// the validator and writer, and the file name each gets. Six are series of files named `&lt;stem&gt;-&lt;nnn&gt;&lt;suffix&gt;`;
    /// the manifest has one fixed name inside the build folder.
    /// </summary>
    public static class FormatTable
    {
        public static readonly string[] Ids =
        {
            "manifest", "input_sequence", "performance_budget", "audio_cues", "ui_contrast", "layout_stress", "session_stability",
        };

        public static bool Known(string id) { return System.Array.IndexOf(Ids, id) >= 0; }

        /// <summary>The problems of `model` in the format `id` (the id must be known).</summary>
        public static List<Obj> Validate(string id, object model)
        {
            switch (id)
            {
                case "manifest": return Formats.Manifest.Validate(model);
                case "input_sequence": return Formats.InputSequence.Validate(model);
                case "performance_budget": return Formats.PerformanceBudget.Validate(model);
                case "audio_cues": return Formats.AudioCues.Validate(model);
                case "ui_contrast": return Formats.UiContrast.Validate(model);
                case "layout_stress": return Formats.LayoutStress.Validate(model);
                default: return Formats.SessionStability.Validate(model);
            }
        }

        /// <summary>The canonical bytes of a valid model in the format `id` (the id must be known).</summary>
        public static byte[] Write(string id, Obj model)
        {
            switch (id)
            {
                case "manifest": return Formats.Manifest.Write(model);
                case "input_sequence": return Formats.InputSequence.Write(model);
                case "performance_budget": return Formats.PerformanceBudget.Write(model);
                case "audio_cues": return Formats.AudioCues.Write(model);
                case "ui_contrast": return Formats.UiContrast.Write(model);
                case "layout_stress": return Formats.LayoutStress.Write(model);
                default: return Formats.SessionStability.Write(model);
            }
        }

        /// <summary>The file name suffix of a series format; "" for the manifest, which has a fixed name, and for an unknown id.</summary>
        public static string Suffix(string id)
        {
            switch (id)
            {
                case "input_sequence": return Formats.InputSequence.Suffix;
                case "performance_budget": return Formats.PerformanceBudget.Suffix;
                case "audio_cues": return Formats.AudioCues.Suffix;
                case "ui_contrast": return Formats.UiContrast.Suffix;
                case "layout_stress": return Formats.LayoutStress.Suffix;
                case "session_stability": return Formats.SessionStability.Suffix;
                default: return "";
            }
        }
    }

    /// <summary>The outcome of Exporter.Encode.</summary>
    public sealed class Encoded
    {
        public bool Ok;
        public byte[] Bytes = new byte[0];
        public List<Obj> Problems = new List<Obj>();
    }

    /// <summary>
    /// The engine-free entry of the core (docs/exporters.md 4.1): model, validator, canonical writer, file sink. A
    /// model that fails is never written; nothing is written whole that breaks a limit.
    /// </summary>
    public static class Exporter
    {
        /// <summary>The one top-level `x-exporter` label an exporter may write (docs/exporters.md 3): `shipcheck-unity &lt;VERSION&gt;`.</summary>
        public static string Signature() { return "shipcheck-unity " + Version.Value; }

        /// <summary>The bytes of `model` in the format `id`, or the problems that stop it.</summary>
        public static Encoded Encode(string id, object model)
        {
            var result = new Encoded();
            if (!FormatTable.Known(id))
            {
                result.Problems.Add(new Obj().Set("code", "exporter.format_unknown").Set("format", id));
                return result;
            }
            result.Problems = FormatTable.Validate(id, model);
            if (result.Problems.Count > 0) return result;
            var data = FormatTable.Write(id, (Obj)model);
            if (data.Length > Sink.MaxBytes)
            {
                result.Problems.Add(new Obj().Set("code", Problems.Code).Set("problem", "too_large").Set("pointer", ""));
                return result;
            }
            result.Ok = true;
            result.Bytes = data;
            return result;
        }

        /// <summary>
        /// Encodes `model` and writes it into `folder` (absolute): the manifest as `shipcheck.manifest.json`, every
        /// other format as the next free `&lt;stem&gt;-&lt;nnn&gt;&lt;suffix&gt;`.
        /// </summary>
        public static Result Write(string id, object model, string folder, string stem = "")
        {
            var encoded = Encode(id, model);
            if (!encoded.Ok) return new Result { Ok = false, Problems = encoded.Problems };
            if (id == "manifest") return Sink.WriteFixed(folder, Formats.Manifest.Name, encoded.Bytes);
            return Sink.WriteSeries(folder, stem, FormatTable.Suffix(id), encoded.Bytes);
        }
    }
}
