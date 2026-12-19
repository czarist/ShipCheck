using System.Collections.Generic;
using System.Text;

namespace ShipCheck.Exporters.Core.Formats
{
    /// <summary>
    /// Input sequence recording, `docs/input-sequence.md` section 3: validator and canonical writer.
    /// Model (plain data, the format's members): `recording` {`name`, `profile`} (optional), `devices`
    /// [{`id`, `kind`, `controls` [{`name`, `type`, `stick`}]}], `events` and the optional `applied`: rows
    /// [t, d, c, v] where `v` is an integer count of millionths (the writer turns it into the decimal of 3.1).
    /// </summary>
    public static class InputSequence
    {
        public const string Format = "shipcheck.input-sequence";
        public const string Suffix = ".input-sequence.json";
        public const string Id = "^[a-z][a-z0-9_]{0,31}$";
        public static readonly string[] Kinds = { "gamepad", "keyboard", "mouse" };
        public static readonly string[] Types = { "axis", "trigger", "button" };
        public const int MaxDevices = 8;
        public const int MaxControls = 64;
        public const int MaxRows = 500000;
        public const long One = 1000000;
        private static readonly string[] Top = { "format", "formatVersion", "x-exporter", "recording", "devices", "events", "applied" };

        private static string[] TypesOf(string kind)
        {
            if (kind == "gamepad") return Types;
            if (kind == "keyboard") return new[] { "button" };
            return new[] { "axis", "button" };
        }

        public static List<Obj> Validate(object model)
        {
            var report = new Problems();
            var obj = model as Obj;
            if (obj == null)
            {
                report.Add("wrong_type", "");
                return report.Items;
            }
            Check.Header(report, obj, Format);
            Check.Object(report, obj, "", Top, new[] { "devices", "events" });
            if (!Check.Present(obj, "devices", "events")) return report.Items;
            if (obj.Has("recording")) Check.Labels(report, obj["recording"], "/recording", new[] { "name", "profile" });
            var types = Devices(report, obj.Get("devices"));
            if (!report.Ok) return report.Items;
            long total = 0;
            foreach (var name in new[] { "events", "applied" })
            {
                if (obj.Has(name)) total = Rows(report, obj[name], "/" + name, types, total);
            }
            return report.Items;
        }

        /// <summary>The devices; returns, per device, the type of each control (empty when a device is not valid).</summary>
        private static List<List<string>> Devices(Problems report, object devices)
        {
            var types = new List<List<string>>();
            if (!Check.Array(report, devices, "/devices", 1, MaxDevices)) return types;
            var ids = new HashSet<string>();
            var list = (List<object>)devices;
            for (var d = 0; d < list.Count; d++)
            {
                var pointer = "/devices/" + Text.Str(d);
                types.Add(new List<string>());
                if (!Check.Object(report, list[d], pointer, new[] { "id", "kind", "controls" }, new[] { "id", "kind", "controls" })) continue;
                var device = (Obj)list[d];
                if (Check.Token(report, device["id"], pointer + "/id", Id)) Check.Unique(report, ids, (string)device["id"], pointer + "/id");
                var kindOk = Check.Choice(report, device["kind"], pointer + "/kind", Kinds);
                types[d] = Controls(report, device["controls"], pointer + "/controls", kindOk ? (string)device["kind"] : "");
            }
            return types;
        }

        private static List<string> Controls(Problems report, object controls, string pointer, string kind)
        {
            var types = new List<string>();
            if (!Check.Array(report, controls, pointer, 1, MaxControls)) return types;
            var names = new HashSet<string>();
            var sticks = new Dictionary<string, List<string>>();
            var list = (List<object>)controls;
            for (var c = 0; c < list.Count; c++)
            {
                var at = pointer + "/" + Text.Str(c);
                types.Add("");
                if (!Check.Object(report, list[c], at, new[] { "name", "type", "stick" }, new[] { "name", "type" })) continue;
                var control = (Obj)list[c];
                if (Check.Token(report, control["name"], at + "/name", Id)) Check.Unique(report, names, (string)control["name"], at + "/name");
                if (Check.Choice(report, control["type"], at + "/type", Types))
                {
                    if (kind != "" && System.Array.IndexOf(TypesOf(kind), (string)control["type"]) < 0) report.Add("invalid_value", at + "/type");
                    types[c] = (string)control["type"];
                }
                if (control.Has("stick")) Stick(report, control, at, sticks);
            }
            foreach (var stick in sticks)
            {
                if (stick.Value.Count == 1) report.Add("invalid_value", stick.Value[0]);
            }
            return types;
        }

        /// <summary>A `stick` label, only on an axis; a label shared by exactly two controls (a third is refused at the third).</summary>
        private static void Stick(Problems report, Obj control, string at, Dictionary<string, List<string>> sticks)
        {
            if (!Check.Token(report, control["stick"], at + "/stick", Id)) return;
            if (!"axis".Equals(control["type"]))
            {
                report.Add("invalid_value", at + "/stick");
                return;
            }
            var label = (string)control["stick"];
            List<string> users;
            if (!sticks.TryGetValue(label, out users))
            {
                users = new List<string>();
                sticks[label] = users;
            }
            users.Add(at + "/stick");
            if (users.Count == 3) report.Add("invalid_value", at + "/stick");
        }

        /// <summary>The rows of one array, checked against the devices; returns the row total so far.</summary>
        private static long Rows(Problems report, object rows, string pointer, List<List<string>> types, long total)
        {
            var list = rows as List<object>;
            if (list == null)
            {
                report.Add("wrong_type", pointer);
                return total;
            }
            if (total + list.Count > MaxRows)
            {
                report.Add("too_many_items", pointer);
                return total + list.Count;
            }
            long last = -1;
            for (var r = 0; r < list.Count; r++)
            {
                if (report.Full) break;
                var at = pointer + "/" + Text.Str(r);
                if (!Check.Row(report, list[r], at, 4)) continue;
                var row = (List<object>)list[r];
                if (Check.Integer(report, row[0], at + "/0", 0, Check.MaxSafe))
                {
                    if (Check.N(row[0]) < last) report.Add("time_order", at + "/0");
                    last = Check.N(row[0]);
                }
                var device = Check.N(row[1]);
                if (device < 0 || device >= types.Count)
                {
                    report.Add("invalid_reference", at + "/1");
                    continue;
                }
                var controls = types[(int)device];
                var control = Check.N(row[2]);
                if (control < 0 || control >= controls.Count)
                {
                    report.Add("invalid_reference", at + "/2");
                    continue;
                }
                Value(report, Check.N(row[3]), at + "/3", controls[(int)control]);
            }
            return total + list.Count;
        }

        /// <summary>`v` in millionths: an axis -1 to 1, a trigger 0 to 1, a button exactly 0 or 1.</summary>
        private static void Value(Problems report, long value, string pointer, string type)
        {
            var low = type == "axis" ? -One : 0;
            if (value < low || value > One) report.Add("invalid_value", pointer);
            else if (type == "button" && value != 0 && value != One) report.Add("invalid_value", pointer);
        }

        /// <summary>The canonical text of a valid model: the layout of docs/input-sequence.md 8.2.</summary>
        public static byte[] Write(Obj model)
        {
            var sb = new StringBuilder("{\n\"format\": \"" + Format + "\",\n\"formatVersion\": 1,\n");
            if (model.Has(Check.ExporterMember)) sb.Append("\"x-exporter\": " + Text.Quote((string)model[Check.ExporterMember]) + ",\n");
            var recording = model.Get("recording") as Obj;
            if (recording != null && recording.Count > 0) sb.Append("\"recording\": " + Text.Spaced(recording, new[] { "name", "profile" }) + ",\n");
            var devices = new List<string>();
            foreach (Obj device in (List<object>)model["devices"])
            {
                var controls = new List<string>();
                foreach (Obj control in (List<object>)device["controls"]) controls.Add(Text.Spaced(control, new[] { "name", "type", "stick" }));
                devices.Add("{ \"id\": " + Text.Quote((string)device["id"]) + ", \"kind\": " + Text.Quote((string)device["kind"])
                    + ", \"controls\": [\n" + string.Join(",\n", controls) + " ] }");
            }
            sb.Append("\"devices\": [ " + string.Join(",\n", devices) + " ],\n");
            sb.Append("\"events\": [\n" + RowsText((List<object>)model["events"]));
            if (model.Has("applied")) sb.Append("],\n\"applied\": [\n" + RowsText((List<object>)model["applied"]));
            sb.Append("]\n}\n");
            return Text.Bytes(sb.ToString());
        }

        private static string RowsText(List<object> rows)
        {
            var lines = new List<string>(rows.Count);
            foreach (List<object> row in rows)
            {
                lines.Add("[" + Text.Str(row[0]) + "," + Text.Str(row[1]) + "," + Text.Str(row[2]) + "," + Text.Millionths(Check.N(row[3])) + "]");
            }
            return Text.Block(lines);
        }
    }
}
