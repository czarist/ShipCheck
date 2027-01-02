using System;
using System.Collections.Generic;
using System.IO;
using ShipCheck.Exporters.Core;
using ShipCheck.Exporters.Core.Capture;
using ShipCheck.Exporters.Core.Formats;
using ShipCheck.Exporters.Core.Ui;

namespace ShipCheck.Exporters.Xna
{
    /// <summary>The UI contrast and layout stress exports (docs/exporters.md 15.4): the marks of the game, built and written by the Core.</summary>
    public sealed partial class ShipCheckSession
    {
        /// <summary>The switch that asks for one UI export, at the first `Update`.</summary>
        public const string UiSwitch = "--shipcheck-ui";

        private static readonly string[] UiKeys = { "resolutions", "backdrop", "strict", "stem", "name", "build" };

        private bool _uiPending;        // the switch asked and no export has run yet
        private string _uiFolder = "";  // `--shipcheck-out`, below the data folder

        /// <summary>
        /// Runs the UI callbacks of the options and writes the UI contrast and layout stress files (each only when something
        /// of its kind is reported), all or nothing as far
        /// as they can be refused: a problem of one writes neither. Needs `AllowCapture`. Never throws into the game.
        /// </summary>
        public UiResult ExportUi()
        {
            lock (_gate)
            {
                if (_inCallback > 0)
                {
                    var refused = new UiResult();
                    refused.Problems.Add(InCallback("ExportUi"));
                    Refuse("ExportUi");
                    return refused;
                }
                _uiPending = false;
                var result = Export();
                foreach (var path in result.Paths) Write("wrote " + Path.GetFileName(path));
                Say(result.Notes);
                Say(result.Problems);
                return result;
            }
        }

        private static UiResult Refused(IEnumerable<Obj> problems)
        {
            var result = new UiResult();
            result.Problems.AddRange(problems);
            return result;
        }

        private UiResult Export()
        {
            var blocked = Guard.Decide(true, false, _options.AllowCapture);
            if (blocked.Count > 0) return Refused(blocked);
            // A copy to the last list and object: the callbacks are the game's code and may change what it gave.
            var given = (Obj)Snapshot(_options.Ui ?? new Obj(), 0);
            var layoutCallback = _options.UiLayout;
            var current = _options.UiCurrent;
            foreach (var key in given.Keys)
            {
                if (Array.IndexOf(UiKeys, key) < 0) return Refused(One(Invalid("ui." + key)));
            }
            if (layoutCallback != null && current != null) return Refused(One(Invalid("UiCurrent")));
            if (layoutCallback == null && current == null) return Refused(One(new Obj().Set("code", XnaMessages.UiNothingReported)));
            if (layoutCallback == null && given.Has("resolutions")) return Refused(One(Invalid("ui.resolutions")));

            List<object> sizes;
            if (given.Has("resolutions"))
            {
                sizes = given["resolutions"] as List<object>;
                if (sizes == null) return Refused(One(Invalid("ui.resolutions")));
                foreach (var item in sizes)
                {
                    var entry = item as Obj;
                    // A safe area is said per screen, by the recorder.
                    if (entry == null || entry.Has("safe_area")) return Refused(One(Invalid("ui.resolutions")));
                }
            }
            else
            {
                int width, height;
                _host.BackBuffer(out width, out height);
                sizes = new List<object> { new Obj().Set("width", (long)width).Set("height", (long)height) };
            }
            // The Core's own check of the settings, before a callback runs; the screen is a stand-in.
            var probe = given.Copy();
            probe["resolutions"] = sizes;
            probe["screens"] = new List<object> { new Obj().Set("id", "a") };
            var bad = UiExport.Check(probe, UiExport.Layout, new UiOptions());
            if (bad != "") return Refused(One(Invalid("ui." + bad)));

            var state = new UiRecorder.Shared();
            var recorders = new List<UiRecorder>();
            foreach (Obj size in sizes)
            {
                var recorder = new UiRecorder(state, (int)Core.Check.N(size["width"]), (int)Core.Check.N(size["height"]));
                _inCallback++;
                try
                {
                    if (layoutCallback != null) layoutCallback(recorder.Width, recorder.Height, recorder);
                    else current(recorder);
                }
                catch (Exception e)
                {
                    // The type only: a message of the game may hold anything.
                    state.Problem(new Obj().Set("code", XnaMessages.UiCallbackFailed).Set("error", e.GetType().Name)
                        .Set("width", (long)recorder.Width).Set("height", (long)recorder.Height));
                }
                finally
                {
                    _inCallback--;
                    recorder.Close();
                }
                if (state.Problems.Count > 0) return Refused(state.Problems);
                recorders.Add(recorder);
            }
            return Build(given, recorders);
        }

        /// <summary>The objects and lists of a setting, copied; deeper than any setting goes, a value is kept as it is (the check refuses it).</summary>
        private static object Snapshot(object value, int depth)
        {
            if (depth > 4) return value;
            var obj = value as Obj;
            if (obj != null)
            {
                var copy = new Obj();
                foreach (var pair in obj) copy.Set(pair.Key, Snapshot(pair.Value, depth + 1));
                return copy;
            }
            var list = value as List<object>;
            return list == null ? value : list.ConvertAll(item => Snapshot(item, depth + 1));
        }

        /// <summary>One screen at one size as the Core built it, with where it goes in the files.</summary>
        private sealed class Unit
        {
            public int Screen, Size;
            public object Value;
        }

        /// <summary>What the builds of one format gave.</summary>
        private sealed class Built
        {
            public readonly List<Unit> Units = new List<Unit>();
            public readonly Counts Counts = new Counts();
            public UiFile Like;  // a file of the Core: its labels, signature and stem
        }

        /// <summary>
        /// The Core's builders are given only what was reported, in calls that each make one file (it lays every screen of
        /// a call out at every size of it), and their screens or layouts are then put together into the files of the run
        /// under the Core's own caps, so that the limits count nothing the game did not say.
        /// </summary>
        private UiResult Build(Obj given, List<UiRecorder> recorders)
        {
            var common = given.Copy();
            common.Remove("resolutions");
            common.Remove("strict");  // applied here, over every call
            common["engine"] = _host.Engine;
            common["signature"] = Signature.Game();

            var problems = new List<Obj>();
            var notes = new Dictionary<string, Obj>(StringComparer.Ordinal);
            var order = new List<Obj>();
            var ids = new List<string>();  // every screen, in the order first said
            var index = new Dictionary<string, int>(StringComparer.Ordinal);
            var laidOut = new HashSet<string>(StringComparer.Ordinal);
            foreach (var recorder in recorders)
            {
                foreach (var screen in recorder.Screens)
                {
                    if (!index.ContainsKey(screen.Id))
                    {
                        index[screen.Id] = ids.Count;
                        ids.Add(screen.Id);
                    }
                    if (screen.LayoutNodes.Count > 0) laidOut.Add(screen.Id);
                }
            }

            // What a size does not have of a screen is not written for it, and is said. A screen with no layout element
            // anywhere has only contrast, which the first size gives: at the later sizes nothing of it can be lost.
            foreach (var recorder in recorders)
            {
                foreach (var id in ids)
                {
                    var screen = recorder.Find(id);
                    if (screen != null && screen.LayoutNodes.Count > 0) continue;
                    if (recorder != recorders[0] && !laidOut.Contains(id)) continue;
                    if (screen != null && screen.ContrastNodes.Count > 0 && !laidOut.Contains(id)) continue;
                    Note(notes, order, XnaMessages.UiNotReported, "", 1,
                        new Obj().Set("screen", id).Set("width", (long)recorder.Width).Set("height", (long)recorder.Height));
                }
            }

            // Contrast has no size: the first call is written. The others are judged all the same (all or nothing), and
            // what an element lacks only at one of them is noted like any other, once for each element. The counts of the
            // summary describe the file, which may well hold that element, so those are counted apart (`laterSizes`).
            var first = recorders[0];
            var late = new HashSet<string>(StringComparer.Ordinal);
            var lost = new HashSet<string>(StringComparer.Ordinal);
            var contrast = new Built();
            var later = new Counts();
            for (var r = 0; r < recorders.Count; r++)
            {
                foreach (var screen in recorders[r].Screens)
                {
                    var colour = Colour.Parse(screen.Backdrop ?? given.Get("backdrop") as string);
                    var backdrop = colour == null ? null : new[] { colour[0], colour[1], colour[2] };
                    var written = first.Find(screen.Id);
                    var elements = 0;
                    foreach (var node in screen.ContrastNodes)
                    {
                        var element = (string)node.Marks["id"];
                        var ledger = new Ledger();
                        var judged = Core.Ui.Contrast.Screen(new[] { node }, backdrop, ledger, new ClassTable());
                        elements += judged.Elements.Count;
                        var key = screen.Id + "\n" + element;
                        // The first size is counted by the files' own build.
                        var unseen = judged.Counts.Hidden > 0 && lost.Add(key + "\nhidden");
                        var omitted = judged.Counts.Omitted > 0 && lost.Add(key + "\nomitted");
                        if (r == 0) continue;
                        if (unseen) later.Hidden++;
                        if (omitted)
                        {
                            later.Omitted++;
                            foreach (var note in ledger.All())
                            {
                                Note(notes, order, (string)note["code"], note.Get("reason") as string ?? "", (long)note["count"], note);
                            }
                        }
                        if (written != null && written.HasContrast(element)) continue;
                        if (late.Add(key)) Note(notes, order, XnaMessages.UiContrastNotWritten, "", 1, new Obj().Set("element", node.Path));
                    }
                    if (r > 0 && elements > UiContrast.MaxElements)
                    {
                        problems.Add(new Obj().Set("code", "exporter.limit_elements").Set("screen", screen.Id)
                            .Set("count", (long)elements).Set("limit", (long)UiContrast.MaxElements));
                    }
                }
            }

            var shown = new List<UiScreenMarks>();
            foreach (var screen in first.Screens)
            {
                if (screen.ContrastNodes.Count > 0) shown.Add(screen);
            }
            foreach (var chunk in Chunks(shown, screen => screen.ContrastNodes.Count, UiContrast.MaxScreens, UiContrast.MaxElements))
            {
                var config = common.Copy();
                var declared = new List<object>();
                var shots = new List<ContrastShot>();
                foreach (var screen in chunk)
                {
                    declared.Add(Declared(screen.Id, screen.Backdrop));
                    shots.Add(new ContrastShot { Screen = screen.Id, Nodes = screen.ContrastNodes });
                }
                config["screens"] = declared;
                // The Core takes the label of a contrast file from its theme, not from `name`.
                if (given.Has("name")) config["themes"] = new List<object> { new Obj().Set("id", "default").Set("name", given["name"]) };
                Take(contrast, UiExport.BuildContrast(config, shots, new UiOptions()), "screens", chunk, 0, index, problems, notes, order);
            }

            var layout = new Built();
            for (var r = 0; r < recorders.Count; r++)
            {
                var recorder = recorders[r];
                var there = recorder.Screens.FindAll(screen => screen.LayoutNodes.Count > 0);
                foreach (var chunk in Chunks(there, screen => screen.LayoutNodes.Count, LayoutStress.MaxLayouts, LayoutStress.MaxElementsExport))
                {
                    var config = common.Copy();
                    var declared = new List<object>();
                    var shots = new List<LayoutShot>();
                    foreach (var screen in chunk)
                    {
                        declared.Add(Declared(screen.Id, null));
                        shots.Add(new LayoutShot { Screen = screen.Id, Width = recorder.Width, Height = recorder.Height, Nodes = screen.LayoutNodes });
                    }
                    config["screens"] = declared;
                    config["resolutions"] = new List<object> { new Obj().Set("width", (long)recorder.Width).Set("height", (long)recorder.Height) };
                    var from = layout.Units.Count;
                    Take(layout, UiExport.BuildLayout(config, shots, new UiOptions()), "layouts", chunk, r, index, problems, notes, order);
                    for (var i = from; i < layout.Units.Count; i++) SafeArea((Obj)layout.Units[i].Value, chunk[i - from], recorder);
                }
            }
            // The order the Core gives: screen by screen, then size by size.
            layout.Units.Sort((a, b) => a.Screen != b.Screen ? a.Screen.CompareTo(b.Screen) : a.Size.CompareTo(b.Size));

            var hidden = contrast.Counts.Hidden + later.Hidden + layout.Counts.Hidden;
            if (hidden > 0) Note(notes, order, XnaMessages.UiHidden, "", hidden, new Obj());

            var all = new UiResult { Ok = true };
            all.Notes.AddRange(order);
            if (problems.Count == 0 && contrast.Units.Count == 0 && layout.Units.Count == 0)
            {
                problems.Add(new Obj().Set("code", XnaMessages.UiNothingReported));
            }
            if (problems.Count == 0)
            {
                Pack(all, UiExport.Contrast, "screens", contrast, UiContrast.MaxScreens, UiContrast.MaxElements, UiContrast.MaxExports,
                    "screen(s)", "screens", problems);
                Pack(all, UiExport.Layout, "layouts", layout, LayoutStress.MaxLayouts, LayoutStress.MaxElementsExport, LayoutStress.MaxExports,
                    "screen layout(s)", "screen layouts", problems);
                var written = all.Summary.Get(UiExport.Contrast) as Obj;
                if (written != null) written.Set("laterSizes", new Obj().Set("omitted", later.Omitted).Set("hidden", later.Hidden));
            }
            if (problems.Count == 0 && given.Has("strict") && (bool)given["strict"])
            {
                long refused = 0;
                foreach (var note in order)
                {
                    var code = (string)note["code"];
                    if (Array.IndexOf(UiExport.Strict, code) >= 0 || code == XnaMessages.UiNotReported || code == XnaMessages.UiContrastNotWritten)
                    {
                        refused += (long)note["count"];
                    }
                }
                if (refused > 0) problems.Add(new Obj().Set("code", "exporter.strict_failed").Set("count", refused));
            }
            if (problems.Count > 0)
            {
                all.Ok = false;
                all.Files.Clear();
                all.Problems.AddRange(problems.Count > UiRecorder.MaxProblems ? problems.GetRange(0, UiRecorder.MaxProblems) : problems);
                return all;
            }

            var refusedFolder = Destination(_uiFolder, out var folder);
            if (refusedFolder.Count > 0)
            {
                all.Ok = false;
                all.Problems.AddRange(refusedFolder);
                return all;
            }
            try
            {
                return UiExport.Write(all, folder);
            }
            catch (Exception e) when (Unwritable(e))
            {
                all.Ok = false;
                all.Problems.Add(new Obj().Set("code", "exporter.write_failed").Set("name", "the UI export").Set("step", "ui").Set("error", (long)e.HResult));
                return all;
            }
        }

        /// <summary>Screens in runs that fit one file of the Core: at most `most`, and `items` reports unless one screen alone has more.</summary>
        private static List<List<UiScreenMarks>> Chunks(List<UiScreenMarks> screens, Func<UiScreenMarks, int> size, int most, int items)
        {
            var chunks = new List<List<UiScreenMarks>>();
            var sum = 0;
            foreach (var screen in screens)
            {
                var count = size(screen);
                if (chunks.Count == 0 || chunks[chunks.Count - 1].Count >= most || sum + count > items)
                {
                    chunks.Add(new List<UiScreenMarks>());
                    sum = 0;
                }
                chunks[chunks.Count - 1].Add(screen);
                sum += count;
            }
            return chunks;
        }

        /// <summary>Keeps what one call of the Core built (its screens or layouts are in the order of `screens`), its problems and its notes.</summary>
        private static void Take(Built into, UiResult part, string list, List<UiScreenMarks> screens, int size, Dictionary<string, int> index,
            List<Obj> problems, Dictionary<string, Obj> notes, List<Obj> order)
        {
            problems.AddRange(part.Problems);
            foreach (var note in part.Notes)
            {
                Note(notes, order, (string)note["code"], note.Has("reason") ? (string)note["reason"] : "", (long)note["count"], note);
            }
            var counts = part.Summary.Get("counts") as Obj;
            if (counts != null)
            {
                into.Counts.Hidden += Core.Check.N(counts["hidden"]);
                into.Counts.Skipped += Core.Check.N(counts["skipped"]);
                into.Counts.Structure += Core.Check.N(counts["structure"]);
                into.Counts.Omitted += Core.Check.N(counts["omitted"]);
                into.Counts.Assumed += Core.Check.N(counts["assumed"]);
            }
            var at = 0;
            foreach (var file in part.Files)
            {
                into.Like = file;
                foreach (var value in (List<object>)file.Model[list])
                {
                    into.Units.Add(new Unit { Screen = index[screens[at++].Id], Size = size, Value = value });
                }
            }
        }

        /// <summary>One counted entry per code and key, with the parameters of its first occurrence, as the Core's ledger.</summary>
        private static void Note(Dictionary<string, Obj> notes, List<Obj> order, string code, string key, long count, Obj first)
        {
            Obj entry;
            if (notes.TryGetValue(code + "|" + key, out entry))
            {
                entry["count"] = (long)entry["count"] + count;
                return;
            }
            entry = new Obj().Set("code", code).Set("count", count);
            foreach (var pair in first)
            {
                if (pair.Key != "code" && pair.Key != "count") entry[pair.Key] = pair.Value;
            }
            notes[code + "|" + key] = entry;
            order.Add(entry);
        }

        /// <summary>The files of one format, split as the Core splits them; a problem when a run does not write that many.</summary>
        private static void Pack(UiResult into, string format, string list, Built built, int most, int items, int files,
            string unit, string mostOf, List<Obj> problems)
        {
            var groups = new List<List<object>>();
            long sum = 0, total = 0;
            foreach (var one in built.Units)
            {
                long size = ((List<object>)((Obj)one.Value)["elements"]).Count;
                if (groups.Count == 0 || groups[groups.Count - 1].Count >= most || sum + size > items)
                {
                    groups.Add(new List<object>());
                    sum = 0;
                }
                groups[groups.Count - 1].Add(one.Value);
                sum += size;
                total += size;
            }
            if (groups.Count > files)
            {
                problems.Add(new Obj().Set("code", "exporter.limit_exports").Set("count", (long)groups.Count).Set("limit", (long)files)
                    .Set("units", (long)built.Units.Count).Set("unit", unit).Set("elements", total)
                    .Set("most", Core.Text.Str((long)most) + " " + mostOf).Set("per", (long)items));
                return;
            }
            foreach (var group in groups)
            {
                var model = built.Like.Model.Copy();
                model[list] = group;
                into.Files.Add(new UiFile { Id = built.Like.Id, Stem = built.Like.Stem, Model = model });
            }
            into.Summary.Set(format, new Obj().Set("files", (long)groups.Count).Set("screens", (long)built.Units.Count).Set("elements", total)
                .Set("counts", built.Counts.ToObj()));
        }

        private static Obj Declared(string id, string backdrop)
        {
            var screen = new Obj().Set("id", id);
            if (backdrop != null) screen.Set("backdrop", backdrop);
            return screen;
        }

        /// <summary>The safe area the game said for this screen at this size, which the Core knows only per size.</summary>
        private static void SafeArea(Obj layout, UiScreenMarks screen, UiRecorder recorder)
        {
            if (screen.SafeArea == null) return;
            var area = screen.SafeArea.Value;
            layout.Set("safeArea", new Obj().Set("x", (long)area.Left).Set("y", (long)area.Top)
                .Set("w", (long)recorder.Width - area.Left - area.Right).Set("h", (long)recorder.Height - area.Top - area.Bottom));
        }
    }
}
