using System;
using System.Collections.Generic;

namespace ShipCheck.Exporters.Core.Capture
{
    /// <summary>
    /// What one kind of raw source (an engine's axis, button, key or mouse button) may feed: the control types, the
    /// device kind it belongs to, and whether it may name one device of several (`joy_device`).
    /// </summary>
    public sealed class SourceSpec
    {
        public string[] Types;
        public string Kind;
        public bool Padded;
        public SourceSpec(string kind, bool padded, params string[] types) { Kind = kind; Padded = padded; Types = types; }
    }

    /// <summary>The position of a control and the raw device it reads from; -1 reads any device.</summary>
    public struct SourceAt
    {
        public int Device, Control, Pad;
    }

    /// <summary>What the game used for a control: an action, two actions for an axis, or a call.</summary>
    public sealed class AppliedSpec
    {
        public int Device, Control;
        public string Action = "", Negative = "", Positive = "";
        public bool Call;
    }

    /// <summary>A declaration read.</summary>
    public sealed class InputMap
    {
        public bool Ok;
        public List<Obj> Problems = new List<Obj>();
        /// <summary>The format's devices, no engine members.</summary>
        public List<Obj> Devices = new List<Obj>();
        public Dictionary<string, SourceAt> Sources = new Dictionary<string, SourceAt>();
        public List<AppliedSpec> Applied = new List<AppliedSpec>();
        /// <summary>"device/control" to its position.</summary>
        public Dictionary<string, int[]> Names = new Dictionary<string, int[]>();
    }

    /// <summary>
    /// The developer's mapping of the engine's input to the devices and controls of an input sequence recording
    /// (docs/exporters.md 3.5, docs/input-sequence.md 3.4). The format has no default for any of it, so the exporter
    /// takes it from the developer and never uses a vendor string as an id. A declaration is a list of devices in the
    /// format's own shape (`id`, `kind`, `controls` with `name`, `type`, optional `stick`), and each control may add
    /// two members that are not part of the format: `source` (an Obj with exactly one key of the engine's source
    /// table, whose value is a non-negative int, and for a padded source an optional `joy_device`) and `applied`
    /// (`{"action": name}`, `{"negative": name, "positive": name}`, or `{"call": true}`). The table of sources is the
    /// seam's: the Core checks the shape and the duplicates.
    /// </summary>
    public static class InputMapping
    {
        public static readonly string[] ControlKeys = { "name", "type", "stick", "source", "applied" };
        public const string Pad = "joy_device";

        public static InputMap Parse(object declared, IDictionary<string, SourceSpec> specs)
        {
            var found = new InputMap();
            var list = declared as List<object>;
            if (list == null || list.Count == 0)
            {
                found.Problems.Add(Problem("", "", "none_declared"));
                return found;
            }
            for (var d = 0; d < list.Count; d++)
            {
                var device = list[d] as Obj;
                if (device == null || !(device.Get("controls") is List<object>) || !(device.Get("id") is string))
                {
                    found.Problems.Add(Problem(device != null && device.Has("id") ? Text.Str(device["id"]) : "", "", "device_invalid"));
                    continue;
                }
                var id = (string)device["id"];
                var controls = new List<object>();
                var raw = (List<object>)device["controls"];
                for (var c = 0; c < raw.Count; c++)
                {
                    var reason = ControlReason(raw[c]);
                    var control = raw[c] as Obj;
                    if (reason == "") reason = Source(found.Sources, control, d, c, device.Get("kind"), specs);
                    if (reason == "") reason = AppliedOf(found.Applied, control, d, c);
                    if (reason != "")
                    {
                        found.Problems.Add(Problem(id, control != null && control.Has("name") ? Text.Str(control["name"]) : "", reason));
                        continue;
                    }
                    found.Names[id + "/" + (string)control["name"]] = new[] { d, c };
                    var member = new Obj();
                    foreach (var key in new[] { "name", "type", "stick" })
                    {
                        if (control.Has(key)) member.Set(key, control[key]);
                    }
                    controls.Add(member);
                }
                var kept = new Obj().Set("id", id);
                if (device.Has("kind")) kept.Set("kind", device["kind"]);
                kept.Set("controls", controls);
                found.Devices.Add(kept);
            }
            found.Ok = found.Problems.Count == 0;
            return found;
        }

        /// <summary>Why a control is refused, "" when it is fine.</summary>
        private static string ControlReason(object value)
        {
            var control = value as Obj;
            if (control == null) return "control_invalid";
            foreach (var key in control.Keys)
            {
                if (Array.IndexOf(ControlKeys, key) < 0) return "unknown_key";
            }
            if (!(control.Get("name") is string) || !(control.Get("type") is string)) return "control_invalid";
            if (control.Has("source") && !(control["source"] is Obj)) return "source_invalid";
            return "";
        }

        /// <summary>Checks `source` and records it under its key; "" when fine. Two controls never share a source.</summary>
        private static string Source(Dictionary<string, SourceAt> sources, Obj control, int d, int c, object kind, IDictionary<string, SourceSpec> specs)
        {
            if (!control.Has("source")) return "";
            var source = (Obj)control["source"];
            var named = new List<string>();
            foreach (var key in source.Keys)
            {
                if (specs.ContainsKey(key)) named.Add(key);
                else if (key != Pad) return "source_invalid";
            }
            long code;
            if (named.Count != 1 || !Check.TryInt(source[named[0]], out code) || code < 0 || code > int.MaxValue) return "source_invalid";
            var which = named[0];
            var spec = specs[which];
            if (Array.IndexOf(spec.Types, (string)control["type"]) < 0 || !(kind is string) || spec.Kind != (string)kind) return "source_type";
            long pad = -1;
            if (source.Has(Pad))
            {
                if (!spec.Padded || !Check.TryInt(source[Pad], out pad) || pad < 0 || pad > int.MaxValue) return "source_invalid";
            }
            var key2 = KeyOf(which, code, pad);
            var basis = KeyOf(which, code, -1);
            foreach (var taken in sources.Keys)
            {
                // A source for any pad and one for a named pad would both take the same event.
                if (taken == key2 || (pad == -1 && taken.StartsWith(basis + "@", StringComparison.Ordinal)) || (pad >= 0 && taken == basis)) return "source_duplicate";
            }
            sources[key2] = new SourceAt { Device = d, Control = c, Pad = (int)pad };
            return "";
        }

        /// <summary>The lookup key of a source: `joy_axis:0`, `physical_key:32`. A pad-specific source has `@&lt;pad&gt;` after it.</summary>
        public static string KeyOf(string which, long code, long pad)
        {
            return which + ":" + Text.Str(code) + (pad >= 0 ? "@" + Text.Str(pad) : "");
        }

        /// <summary>Checks `applied` and records it; "" when fine. An axis reads two actions, a trigger or button one.</summary>
        private static string AppliedOf(List<AppliedSpec> applied, Obj control, int d, int c)
        {
            if (!control.Has("applied")) return "";
            var spec = control["applied"] as Obj;
            if (spec == null) return "applied_invalid";
            if (spec.Count == 1 && spec.Has("call") && spec["call"] is bool && (bool)spec["call"])
            {
                applied.Add(new AppliedSpec { Device = d, Control = c, Call = true });
                return "";
            }
            if ((string)control["type"] == "axis")
            {
                if (spec.Count != 2 || !(spec.Get("negative") is string) || !(spec.Get("positive") is string)) return "applied_invalid";
                applied.Add(new AppliedSpec { Device = d, Control = c, Negative = (string)spec["negative"], Positive = (string)spec["positive"] });
                return "";
            }
            if (spec.Count != 1 || !(spec.Get("action") is string)) return "applied_invalid";
            applied.Add(new AppliedSpec { Device = d, Control = c, Action = (string)spec["action"] });
            return "";
        }

        private static Obj Problem(string device, string control, string reason)
        {
            return new Obj().Set("code", "exporter.input_mapping_invalid").Set("device", Text.Left(device, 64)).Set("control", Text.Left(control, 64)).Set("reason", reason);
        }
    }
}
