using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Threading;
using ShipCheck.Exporters.Core;
using ShipCheck.Exporters.Core.Formats;
using ShipCheck.Exporters.Core.Ui;
using ShipCheck.Exporters.Xna;
using Xunit;

namespace ShipCheck.Exporters.Tests
{
    /// <summary>
    /// The E53 acceptance tests, level 1 (docs/exporters.md 15.4): the marks API and the two UI exports over a fake host.
    /// </summary>
    public partial class SessionTests
    {
        private static ShipCheckOptions UiOptionsFor(List<string> log, Action<int, int, UiRecorder> layout = null, Obj settings = null)
        {
            var options = new ShipCheckOptions { AllowCapture = true, DataFolder = Env.Scratch("xna-ui"), Log = log.Add };
            options.UiLayout = layout;
            options.Ui = settings;
            return options;
        }

        private static Obj Sizes(params int[] pairs)
        {
            var list = new List<object>();
            for (var i = 0; i < pairs.Length; i += 2) list.Add(O().Set("width", (long)pairs[i]).Set("height", (long)pairs[i + 1]));
            return O().Set("resolutions", list);
        }

        private static (UiResult Result, ShipCheckOptions Options, List<string> Log) Export(Action<int, int, UiRecorder> layout, Obj settings = null, FakeHost host = null)
        {
            var log = new List<string>();
            var options = UiOptionsFor(log, layout, settings);
            var result = ShipCheckSession.Over(host ?? new FakeHost(), options).ExportUi();
            return (result, options, log);
        }

        private static void Nothing(UiResult result, ShipCheckOptions options, string code)
        {
            Assert.False(result.Ok);
            Assert.Empty(result.Paths);
            Assert.Contains(result.Problems, p => (string)p["code"] == code);
            Assert.Empty(Json(options.DataFolder));
        }

        private static List<Obj> Items(object list) { return ((List<object>)list).Cast<Obj>().ToList(); }

        private static long Note(UiResult result, string code, string reason = null)
        {
            return result.Notes.Where(n => (string)n["code"] == code && (reason == null || (string)n["reason"] == reason)).Sum(n => (long)n["count"]);
        }

        [Fact]
        public void E53_the_marks_of_a_game_become_the_two_files()
        {
            var calls = new List<string>();
            var run = Export((width, height, ui) =>
            {
                calls.Add(width + "x" + height);
                var menu = ui.Screen("menu", new UiSafeArea(10, 20, 30, 40), "#101010");
                menu.Contrast("title", "text", 10, 10, 100, 20, fg: "#FFFFFF", bg: "#000000", size: 24, weight: 700);
                menu.Contrast("frame", "component", 10, 40, 100, 20, fg: "#e0e0e0");
                menu.Contrast("logo", "exempt", 0, 0, 5, 5);
                menu.Layout("panel", "container", false, 0.5, 0.5, 100, 100, clip: true, scrolls: true);
                menu.Layout("title", "text", false, 10.2, 10.8, 99.5, 20, parent: "panel", z: -3, textOverflow: true);
                menu.Layout("play", "button", true, -5, 200, 40, 40, textOverflow: null);
            }, Sizes(1280, 720, 800, 600));
            Assert.True(run.Result.Ok, string.Join("\n", run.Log));
            Assert.Equal(new[] { "1280x720", "800x600" }, calls);
            Assert.Empty(run.Result.Notes);
            Assert.Equal(new[] { "ui-001.layout-stress.json", "ui-default-001.ui-contrast.json" }, run.Result.Paths.Select(Path.GetFileName).OrderBy(n => n, StringComparer.Ordinal).ToArray());
            Assert.Contains(run.Log, line => line.Contains("wrote ui-001.layout-stress.json"));

            var contrast = Read(run.Options.DataFolder, UiContrast.Suffix, UiContrast.Validate);
            Assert.False(((Obj)contrast["export"]).Has("name"));
            Assert.Equal("monogame 3.8.6.1", ((Obj)contrast["export"])["engine"]);
            var screen = Assert.Single(Items(contrast["screens"]));
            var elements = Items(screen["elements"]);
            Assert.Equal(new[] { "title", "frame", "logo" }, elements.Select(e => (string)e["id"]));
            Assert.Equal("#ffffff", elements[0]["fg"]);
            Assert.Equal(700L, elements[0]["weight"]);
            Assert.Equal("#101010", elements[1]["bg"]);  // the screen's backdrop
            Assert.False(elements[2].Has("fg"));

            var layout = Read(run.Options.DataFolder, LayoutStress.Suffix, LayoutStress.Validate);
            var layouts = Items(layout["layouts"]);
            Assert.Equal(2, layouts.Count);
            var area = (Obj)layouts[1]["safeArea"];
            Assert.Equal(new[] { 10L, 20L, 760L, 540L }, new[] { "x", "y", "w", "h" }.Select(k => (long)area[k]));
            var boxes = Items(layouts[0]["elements"]);
            // Outward: 0.5 to 100.5 is 0 to 101; 10.2 to 109.7 is 10 to 110; 10.8 to 30.8 is 10 to 31.
            Assert.Equal(new[] { 0L, 0L, 101L, 101L }, new[] { "x", "y", "w", "h" }.Select(k => (long)boxes[0][k]));
            Assert.Equal(new[] { 10L, 10L, 100L, 21L }, new[] { "x", "y", "w", "h" }.Select(k => (long)boxes[1][k]));
            Assert.Equal(true, boxes[0]["scrolls"]);
            Assert.Equal(101L, ((Obj)boxes[0]["clip"])["w"]);
            Assert.Equal("panel", boxes[1]["parent"]);
            Assert.Equal(-3L, boxes[1]["z"]);
            Assert.Equal(true, boxes[1]["textOverflow"]);
            Assert.Equal(true, boxes[2]["interactive"]);
            Assert.False(boxes[2].Has("textOverflow"));
            Assert.False(boxes[2].Has("parent"));
        }

        [Fact]
        public void E53_the_name_and_build_settings_label_both_files()
        {
            var run = Export((w, h, ui) =>
            {
                var s = ui.Screen("s");
                s.Contrast("a", "exempt", 0, 0, 1, 1);
                s.Layout("a", "decor", false, 0, 0, 1, 1);
            }, O().Set("name", "Menus").Set("build", "1.2"));
            Assert.True(run.Result.Ok, string.Join("\n", run.Log));
            foreach (var file in new[] { Read(run.Options.DataFolder, UiContrast.Suffix, UiContrast.Validate), Read(run.Options.DataFolder, LayoutStress.Suffix, LayoutStress.Validate) })
            {
                Assert.Equal("Menus", ((Obj)file["export"])["name"]);
                Assert.Equal("1.2", ((Obj)file["export"])["build"]);
            }
        }

        [Fact]
        public void E53_a_screen_is_written_only_at_the_sizes_it_was_reported_at()
        {
            var run = Export((width, height, ui) =>
            {
                ui.Screen("always").Layout("a", "button", true, 0, 0, 50, 50);
                if (width == 800) ui.Screen("narrow").Layout("b", "button", true, 0, 0, 50, 50);
                ui.Screen("colours").Contrast("c", "exempt", 0, 0, 1, 1);
            }, Sizes(1280, 720, 800, 600));
            Assert.True(run.Result.Ok, string.Join("\n", run.Log));
            var layouts = Items(Read(run.Options.DataFolder, LayoutStress.Suffix, LayoutStress.Validate)["layouts"]);
            Assert.Equal(new[] { "always 1280", "always 800", "narrow 800" }, layouts.Select(l => l["screen"] + " " + ((Obj)l["viewport"])["width"]).OrderBy(n => n, StringComparer.Ordinal));
            Assert.Equal("colours", Assert.Single(Items(Read(run.Options.DataFolder, UiContrast.Suffix, UiContrast.Validate)["screens"]))["id"]);
            Assert.Equal(3L, ((Obj)run.Result.Summary["layout_stress"])["screens"]);
            Assert.Equal(1, Note(run.Result, "exporter.ui_not_reported"));
        }

        [Fact]
        public void E53_only_the_kind_of_export_that_was_reported_is_written()
        {
            var run = Export((w, h, ui) => ui.Screen("m").Contrast("c", "exempt", 0, 0, 1, 1));
            Assert.True(run.Result.Ok);
            Assert.EndsWith(UiContrast.Suffix, Assert.Single(run.Result.Paths));
            run = Export((w, h, ui) => ui.Screen("m").Layout("c", "decor", false, 0, 0, 1, 1));
            Assert.True(run.Result.Ok);
            Assert.EndsWith(LayoutStress.Suffix, Assert.Single(run.Result.Paths));
        }

        [Fact]
        public void E53_without_a_layout_callback_only_the_back_buffer_is_exported()
        {
            var log = new List<string>();
            var options = UiOptionsFor(log);
            options.UiCurrent = ui => ui.Screen("menu").Layout("a", "button", true, 0, 0, 50, 50);
            var session = ShipCheckSession.Over(new FakeHost { Width = 640, Height = 360 }, options);
            Assert.True(session.ExportUi().Ok, string.Join("\n", log));
            var viewport = (Obj)Assert.Single(Items(Read(options.DataFolder, LayoutStress.Suffix, LayoutStress.Validate)["layouts"]))["viewport"];
            Assert.Equal(new[] { 640L, 360L }, new[] { (long)viewport["width"], (long)viewport["height"] });

            options = UiOptionsFor(log, null, Sizes(1280, 720));
            options.UiCurrent = ui => { throw new InvalidOperationException("never called"); };
            Nothing(ShipCheckSession.Over(new FakeHost(), options).ExportUi(), options, "exporter.config_invalid");
        }

        [Fact]
        public void E53_without_AllowCapture_no_callback_runs_and_nothing_is_written()
        {
            var called = 0;
            var log = new List<string>();
            var options = UiOptionsFor(log, (w, h, ui) => called++);
            options.AllowCapture = false;
            options.DataFolder = Env.Scratch("xna-ui-blocked") + "/data";
            var host = new FakeHost { Args = new[] { "game.dll", "--shipcheck-ui" } };
            var session = ShipCheckSession.Over(host, options);
            session.Update();
            Assert.Single(log, line => line.Contains("exporter.capture_release_blocked"));
            Nothing(session.ExportUi(), options, "exporter.capture_release_blocked");
            Assert.Equal(0, called);
            Assert.False(Directory.Exists(options.DataFolder));
        }

        [Fact]
        public void E53_the_switch_exports_once_at_the_first_update_into_its_folder()
        {
            var called = 0;
            var log = new List<string>();
            var options = UiOptionsFor(log, (w, h, ui) => { called++; ui.Screen("m").Layout("a", "button", true, 0, 0, 50, 50); });
            var host = new FakeHost { Args = new[] { "game.dll", "--shipcheck-ui", "--shipcheck-out=run" } };
            var session = ShipCheckSession.Over(host, options);
            Assert.Equal(0, called);
            Assert.False(session.Running);
            session.Update();
            session.Update();
            Assert.Equal(1, called);
            Assert.Single(Json(options.DataFolder + "/run"));
        }

        [Fact]
        public void E53_the_two_switches_together_capture_and_export()
        {
            var log = new List<string>();
            var options = UiOptionsFor(log, (w, h, ui) => ui.Screen("m").Layout("a", "button", true, 0, 0, 50, 50));
            var host = new FakeHost { Args = new[] { "game.dll", "--shipcheck-capture", "--shipcheck-ui" } };
            var session = ShipCheckSession.Over(host, options);
            Assert.True(session.Running);
            session.Update();
            Assert.Single(Json(options.DataFolder));
            session.Stop();

            // A switch the Core does not know still stops everything, the UI one included.
            log.Clear();
            options = UiOptionsFor(log, (w, h, ui) => throw new InvalidOperationException("never called"));
            host = new FakeHost { Args = new[] { "game.dll", "--shipcheck-ui", "--shipcheck-uix" } };
            session = ShipCheckSession.Over(host, options);
            session.Update();
            Assert.Single(log, line => line.Contains("exporter.switch_invalid"));
            Assert.Empty(Json(options.DataFolder));
        }

        [Theory]
        [InlineData("key", "exporter.config_invalid")]
        [InlineData("safe_area", "exporter.config_invalid")]
        [InlineData("resolutions_text", "exporter.config_invalid")]
        [InlineData("resolutions_empty", "exporter.config_invalid")]
        [InlineData("resolutions_twice", "exporter.config_invalid")]
        [InlineData("resolutions_huge", "exporter.config_invalid")]
        [InlineData("resolutions_121", "exporter.config_invalid")]
        [InlineData("stem", "exporter.config_invalid")]
        [InlineData("backdrop", "exporter.config_invalid")]
        [InlineData("both_callbacks", "exporter.config_invalid")]
        [InlineData("no_callback", "exporter.ui_nothing_reported")]
        [InlineData("no_back_buffer", "exporter.config_invalid")]
        public void E53_a_setting_that_is_not_valid_is_refused_before_any_callback(string what, string code)
        {
            var called = 0;
            Action<int, int, UiRecorder> callback = (w, h, ui) => called++;
            var settings = O();
            var host = new FakeHost();
            if (what == "key") settings.Set("frames", 2L);
            if (what == "safe_area") settings = O().Set("resolutions", L(O().Set("width", 10L).Set("height", 10L).Set("safe_area", O())));
            if (what == "resolutions_text") settings.Set("resolutions", "1280x720");
            if (what == "resolutions_empty") settings.Set("resolutions", L());
            if (what == "resolutions_twice") settings = Sizes(10, 10, 10, 10);
            if (what == "resolutions_huge") settings = Sizes(32769, 10);
            if (what == "resolutions_121") settings = Sizes(Enumerable.Range(1, 121).SelectMany(n => new[] { n, n }).ToArray());
            if (what == "stem") settings.Set("stem", "../x");
            if (what == "backdrop") settings.Set("backdrop", "#ffffff00");
            if (what == "no_back_buffer") host.Width = 0;
            var log = new List<string>();
            var options = UiOptionsFor(log, what == "no_callback" ? null : callback, settings);
            if (what == "both_callbacks") options.UiCurrent = ui => called++;
            Nothing(ShipCheckSession.Over(host, options).ExportUi(), options, code);
            Assert.Equal(0, called);
        }

        public static readonly Dictionary<string, (Action<UiRecorder> Report, string Code, string Key)> Hostile =
            new Dictionary<string, (Action<UiRecorder>, string, string)>
            {
                { "nan", (ui => ui.Screen("s").Layout("a", "button", true, double.NaN, 0, 1, 1), "exporter.mark_invalid", "box") },
                { "infinity", (ui => ui.Screen("s").Layout("a", "button", true, 0, double.PositiveInfinity, 1, 1), "exporter.mark_invalid", "box") },
                { "infinite width", (ui => ui.Screen("s").Contrast("a", "exempt", 0, 0, double.PositiveInfinity, 1), "exporter.mark_invalid", "box") },
                { "nan height", (ui => ui.Screen("s").Contrast("a", "exempt", 0, 0, 1, double.NaN), "exporter.mark_invalid", "box") },
                { "negative width", (ui => ui.Screen("s").Layout("a", "button", true, 0, 0, -1, 1), "exporter.mark_invalid", "box") },
                { "negative height", (ui => ui.Screen("s").Contrast("a", "exempt", 0, 0, 1, -0.5), "exporter.mark_invalid", "box") },
                { "far away", (ui => ui.Screen("s").Layout("a", "button", true, 1e300, 0, 1, 1), "exporter.mark_invalid", "box") },
                { "far left", (ui => ui.Screen("s").Layout("a", "button", true, -1e10, 0, 1, 1), "exporter.mark_invalid", "box") },
                { "null id", (ui => ui.Screen("s").Layout(null, "button", true, 0, 0, 1, 1), "exporter.mark_invalid", "id") },
                { "null contrast id", (ui => ui.Screen("s").Contrast(null, "exempt", 0, 0, 1, 1), "exporter.mark_invalid", "id") },
                { "bad id", (ui => ui.Screen("s").Layout("a b", "button", true, 0, 0, 1, 1), "exporter.id_invalid", null) },
                { "long id", (ui => ui.Screen("s").Contrast(new string('a', 65), "exempt", 0, 0, 1, 1), "exporter.id_too_long", null) },
                { "newline id", (ui => ui.Screen("s").Contrast("a\nshipcheck: wrote x", "exempt", 0, 0, 1, 1), "exporter.id_invalid", null) },
                { "dup id", (ui => { var s = ui.Screen("s"); s.Layout("a", "button", true, 0, 0, 1, 1); s.Layout("a", "button", true, 0, 0, 1, 1); }, "exporter.mark_invalid", "id") },
                { "dup contrast id", (ui => { var s = ui.Screen("s"); s.Contrast("a", "exempt", 0, 0, 1, 1); s.Contrast("a", "exempt", 0, 0, 1, 1); }, "exporter.mark_invalid", "id") },
                { "unknown parent", (ui => ui.Screen("s").Layout("a", "button", true, 0, 0, 1, 1, parent: "none"), "exporter.mark_invalid", "parent") },
                { "its own parent", (ui => ui.Screen("s").Layout("a", "button", true, 0, 0, 1, 1, parent: "a"), "exporter.mark_invalid", "parent") },
                { "a cycle", (ui => { var s = ui.Screen("s"); s.Layout("a", "button", true, 0, 0, 1, 1, parent: "b"); s.Layout("b", "button", true, 0, 0, 1, 1, parent: "a"); }, "exporter.mark_invalid", "parent") },
                { "null kind", (ui => ui.Screen("s").Layout("a", null, true, 0, 0, 1, 1), "exporter.mark_invalid", "layout") },
                { "bad kind", (ui => ui.Screen("s").Contrast("a", "button", 0, 0, 1, 1), "exporter.mark_invalid", "contrast") },
                { "interactive decor", (ui => ui.Screen("s").Layout("a", "decor", true, 0, 0, 1, 1), "exporter.mark_invalid", "interactive") },
                { "scrolls without clip", (ui => ui.Screen("s").Layout("a", "container", false, 0, 0, 1, 1, scrolls: true), "exporter.mark_invalid", "scrolls") },
                { "overflow of a button", (ui => ui.Screen("s").Layout("a", "button", true, 0, 0, 1, 1, textOverflow: false), "exporter.mark_invalid", "textOverflow") },
                { "bad fg", (ui => ui.Screen("s").Contrast("a", "text", 0, 0, 1, 1, fg: "red", bg: "#000000", size: 1), "exporter.mark_invalid", "fg") },
                { "bg with alpha", (ui => ui.Screen("s").Contrast("a", "text", 0, 0, 1, 1, fg: "#000000", bg: "#00000080", size: 1), "exporter.mark_invalid", "bg") },
                { "fg with a newline", (ui => ui.Screen("s").Contrast("a", "text", 0, 0, 1, 1, fg: "#000000\n", bg: "#000000", size: 1), "exporter.mark_invalid", "fg") },
                { "weight 0", (ui => ui.Screen("s").Contrast("a", "exempt", 0, 0, 1, 1, weight: 0), "exporter.mark_invalid", "weight") },
                { "weight 1001", (ui => ui.Screen("s").Contrast("a", "exempt", 0, 0, 1, 1, weight: 1001), "exporter.mark_invalid", "weight") },
                { "null screen", (ui => ui.Screen(null).Layout("a", "button", true, 0, 0, 1, 1), "exporter.id_invalid", null) },
                { "bad screen", (ui => ui.Screen("a b\n").Contrast("a", "exempt", 0, 0, 1, 1), "exporter.id_invalid", null) },
                { "screen twice", (ui => { ui.Screen("s"); ui.Screen("s"); }, "exporter.mark_invalid", "screen") },
                { "negative inset", (ui => ui.Screen("s", new UiSafeArea(-1, 0, 0, 0)), "exporter.mark_invalid", "safe_area") },
                { "no room", (ui => ui.Screen("s", new UiSafeArea(int.MaxValue, 0, int.MaxValue, 0)), "exporter.mark_invalid", "safe_area") },
                { "no height", (ui => ui.Screen("s", new UiSafeArea(0, 540, 0, 540)), "exporter.mark_invalid", "safe_area") },
                { "screen backdrop", (ui => ui.Screen("s", backdrop: "white"), "exporter.mark_invalid", "backdrop") },
            };

        public static IEnumerable<object[]> HostileNames() { return Hostile.Keys.Select(k => new object[] { k }); }

        [Theory]
        [MemberData(nameof(HostileNames))]
        public void E53_a_hostile_report_refuses_the_whole_export_and_never_throws(string name)
        {
            var hostile = Hostile[name];
            var run = Export((w, h, ui) =>
            {
                ui.Screen("good").Layout("ok", "button", true, 0, 0, 50, 50);
                hostile.Report(ui);
            });
            Nothing(run.Result, run.Options, hostile.Code);
            if (hostile.Key != null) Assert.Contains(run.Result.Problems, p => p.Has("key") && (string)p["key"] == hostile.Key);
            // A name of the game never makes a line of its own in the log.
            Assert.All(run.Log, line => Assert.DoesNotContain("\n", line));
        }

        [Fact]
        public void E53_many_bad_reports_are_twenty_problems()
        {
            var run = Export((w, h, ui) =>
            {
                var s = ui.Screen("s");
                for (var i = 0; i < 100; i++) s.Layout("a" + i, "button", true, double.NaN, 0, 1, 1);
            });
            Assert.Equal(20, run.Result.Problems.Count);
        }

        [Fact]
        public void E53_an_element_that_lacks_what_a_rule_needs_is_counted_and_strict_refuses()
        {
            Action<int, int, UiRecorder> report = (w, h, ui) =>
            {
                var s = ui.Screen("s");
                s.Contrast("good", "text", 0, 0, 10, 10, fg: "#000000", bg: "#ffffff", size: 12);
                s.Contrast("no_fg", "text", 0, 0, 10, 10, bg: "#ffffff", size: 12);
                s.Contrast("no_bg", "text", 0, 0, 10, 10, fg: "#000000", size: 12);
                s.Contrast("no_size", "text", 0, 0, 10, 10, fg: "#000000", bg: "#ffffff");
                s.Contrast("bad_size", "text", 0, 0, 10, 10, fg: "#000000", bg: "#ffffff", size: -4);
                s.Contrast("unseen", "component", 0, 0, 10, 10, fg: "#00000000", bg: "#ffffff");
                s.Layout("good", "button", true, 0, 0, 50, 50);
                s.Layout("far", "button", true, 2000000, 0, 50, 50);
            };
            var run = Export(report);
            Assert.True(run.Result.Ok, string.Join("\n", run.Log));
            Assert.Equal(2, Note(run.Result, "exporter.element_unresolved", "foreground"));
            Assert.Equal(2, Note(run.Result, "exporter.element_unresolved", "size"));
            Assert.Equal(1, Note(run.Result, "exporter.element_unresolved", "box_range"));
            Assert.Equal(1, Note(run.Result, "exporter.background_unknown"));
            Assert.Equal("good", Assert.Single(Items(Assert.Single(Items(Read(run.Options.DataFolder, UiContrast.Suffix, UiContrast.Validate)["screens"]))["elements"]))["id"]);
            Assert.Equal(5L, ((Obj)((Obj)run.Result.Summary["ui_contrast"])["counts"])["omitted"]);
            Assert.Contains(run.Log, line => line.Contains("exporter.background_unknown"));

            run = Export(report, O().Set("strict", true));
            Nothing(run.Result, run.Options, "exporter.strict_failed");
        }

        [Fact]
        public void E53_an_empty_box_is_hidden_and_an_empty_clip_hides_what_is_inside()
        {
            var run = Export((w, h, ui) =>
            {
                var s = ui.Screen("s");
                s.Layout("root", "container", false, 0, 0, 400, 400);
                // A width of 0 stays empty, also off a whole pixel.
                s.Layout("shut", "container", false, 10.5, 10, 0, 100, parent: "root", clip: true, scrolls: true);
                s.Layout("inside", "button", true, 10, 10, 50, 50, parent: "shut");
                s.Layout("deeper", "button", true, 10, 10, 50, 50, parent: "inside");
                // An empty box that does not clip hides only itself: its child is written under the nearest one written.
                s.Layout("point", "container", false, 10, 10, 50, 0, parent: "root");
                s.Layout("child", "button", true, 10, 10, 50, 50, parent: "point");
                s.Contrast("flat", "exempt", 0, 0, 0, 10);
                s.Contrast("seen", "exempt", 0, 0, 10, 10);
            });
            Assert.True(run.Result.Ok, string.Join("\n", run.Log));
            var elements = Items(Assert.Single(Items(Read(run.Options.DataFolder, LayoutStress.Suffix, LayoutStress.Validate)["layouts"]))["elements"]);
            Assert.Equal(new[] { "root", "child" }, elements.Select(e => (string)e["id"]));
            Assert.Equal("root", elements[1]["parent"]);
            Assert.Equal(4L, ((Obj)((Obj)run.Result.Summary["layout_stress"])["counts"])["hidden"]);
            Assert.Equal(1L, ((Obj)((Obj)run.Result.Summary["ui_contrast"])["counts"])["hidden"]);
        }

        private static void Buttons(UiScreenMarks screen, int count, bool interactive = false)
        {
            for (var i = 0; i < count; i++) screen.Layout("e" + i, "button", interactive, 0, 0, 30, 30);
        }

        [Theory]
        [InlineData("elements", "exporter.limit_elements")]
        [InlineData("interactive", "exporter.limit_interactive")]
        [InlineData("contrast", "exporter.limit_elements")]
        [InlineData("screens", "exporter.limit_exports")]
        [InlineData("contrast screens", "exporter.limit_exports")]
        [InlineData("reports", "exporter.ui_limit")]
        [InlineData("files", "exporter.limit_exports")]
        [InlineData("depth", "exporter.model_invalid")]
        public void E53_a_limit_of_the_formats_refuses_the_export(string what, string code)
        {
            var run = Export((w, h, ui) =>
            {
                if (what == "elements") Buttons(ui.Screen("s"), 1001);
                if (what == "interactive") Buttons(ui.Screen("s"), 257, true);
                if (what == "contrast")
                {
                    var s = ui.Screen("s");
                    for (var i = 0; i < 5001; i++) s.Contrast("e" + i, "exempt", 0, 0, 1, 1);
                }
                if (what == "screens")
                {
                    for (var i = 0; i < 500; i++) Buttons(ui.Screen("s" + i), 1);
                }
                if (what == "contrast screens")
                {
                    for (var i = 0; i < 401; i++) ui.Screen("s" + i).Contrast("a", "exempt", 0, 0, 1, 1);
                }
                if (what == "reports")
                {
                    var s = ui.Screen("s");
                    for (var i = 0; i < 100001; i++) s.Layout("e" + i, "decor", false, 0, 0, 0, 0);
                }
                if (what == "files")
                {
                    // 41 screens of 1000 elements: more than four files of 10000.
                    for (var i = 0; i < 41; i++) Buttons(ui.Screen("s" + i), 1000);
                }
                if (what == "depth")
                {
                    var s = ui.Screen("s");
                    for (var i = 0; i < 18; i++) s.Layout("e" + i, "container", false, 0, 0, 30, 30, parent: i == 0 ? null : "e" + (i - 1));
                }
            });
            Nothing(run.Result, run.Options, code);
        }

        [Fact]
        public void E53_more_elements_than_one_file_holds_go_into_the_next()
        {
            var run = Export((w, h, ui) =>
            {
                for (var i = 0; i < 11; i++) Buttons(ui.Screen("s" + i), 1000);
            });
            Assert.True(run.Result.Ok, string.Join("\n", run.Log));
            Assert.Equal(new[] { "ui-001.layout-stress.json", "ui-002.layout-stress.json" }, run.Result.Paths.Select(Path.GetFileName));
        }

        [Fact]
        public void E53_a_callback_that_throws_writes_nothing_and_is_not_thrown_into_the_game()
        {
            var run = Export((w, h, ui) =>
            {
                ui.Screen("s").Layout("a", "button", true, 0, 0, 50, 50);
                if (w == 800) throw new InvalidOperationException("a secret of the game");
            }, Sizes(1280, 720, 800, 600));
            Nothing(run.Result, run.Options, "exporter.ui_callback_failed");
            Assert.Contains(run.Log, line => line == "shipcheck: exporter.ui_callback_failed: The UI callback threw InvalidOperationException at 800x600; nothing was written.");
            Assert.DoesNotContain(run.Log, line => line.Contains("secret"));
        }

        [Fact]
        public void E53_the_session_is_not_called_from_a_ui_callback_and_the_recorder_ends_with_it()
        {
            var log = new List<string>();
            ShipCheckSession session = null;
            UiRecorder kept = null;
            UiScreenMarks screen = null;
            var refused = new List<string>();
            var options = UiOptionsFor(log, (w, h, ui) =>
            {
                kept = ui;
                screen = ui.Screen("s");
                screen.Layout("a", "button", true, 0, 0, 50, 50);
                refused.AddRange(session.Start());
                refused.Add((string)Assert.Single(session.ExportUi().Problems)["code"]);
                session.Update();
                session.Counter("x", 1);
                Assert.False(session.Running);
            });
            session = ShipCheckSession.Over(new FakeHost(), options);
            Assert.True(session.ExportUi().Ok, string.Join("\n", log));
            Assert.Contains("exporter.call_in_callback", refused[0]);
            Assert.Equal("exporter.call_in_callback", refused[1]);
            screen.Layout("late", "button", true, 0, 0, 50, 50);
            screen.Contrast("late", "exempt", 0, 0, 1, 1);
            kept.Screen("late").Layout("late", "button", true, double.NaN, 0, 50, 50);
            Assert.Single(Items(Assert.Single(Items(Read(options.DataFolder, LayoutStress.Suffix, LayoutStress.Validate)["layouts"]))["elements"]));
            Assert.False(session.Running);
        }

        [Fact]
        public void E53_a_log_that_asks_for_an_export_is_refused()
        {
            ShipCheckSession session = null;
            var nested = new List<UiResult>();
            var options = UiOptionsFor(new List<string>(), (w, h, ui) => ui.Screen("s").Layout("a", "button", true, 0, 0, 50, 50));
            options.Log = line => nested.Add(session.ExportUi());
            session = ShipCheckSession.Over(new FakeHost(), options);
            Assert.True(session.ExportUi().Ok);
            Assert.NotEmpty(nested);
            Assert.All(nested, n => Assert.False(n.Ok));
            Assert.Single(Json(options.DataFolder));
        }

        [Fact]
        public void E53_a_second_export_never_overwrites_the_first()
        {
            var run = Export((w, h, ui) => ui.Screen("s").Layout("a", "button", true, 0, 0, 50, 50));
            var second = ShipCheckSession.Over(new FakeHost(), run.Options).ExportUi();
            Assert.EndsWith("ui-002.layout-stress.json", Assert.Single(second.Paths));
        }

        [Fact]
        public void E53_a_destination_that_cannot_be_used_is_reported()
        {
            var log = new List<string>();
            var options = UiOptionsFor(log, (w, h, ui) => ui.Screen("s").Layout("a", "button", true, 0, 0, 50, 50));
            options.DataFolder = "relative";
            var result = ShipCheckSession.Over(new FakeHost(), options).ExportUi();
            Assert.False(result.Ok);
            Assert.Equal("exporter.destination_refused", Assert.Single(result.Problems)["code"]);

            options.DataFolder = FullDisk.Empty();
            Directory.CreateDirectory(options.DataFolder);
            var filler = FullDisk.Fill();
            try
            {
                result = ShipCheckSession.Over(new FakeHost(), options).ExportUi();
                Assert.False(result.Ok);
                Assert.Empty(result.Paths);
                Assert.Equal("exporter.write_failed", Assert.Single(result.Problems, p => (string)p["code"] != "exporter.cleanup_failed")["code"]);
                Assert.Empty(Json(options.DataFolder));
            }
            finally
            {
                FullDisk.Collect();
                File.Delete(filler);
            }
        }

        private static int Written(ShipCheckOptions options, string suffix, string list)
        {
            return Json(options.DataFolder).Where(p => p.EndsWith(suffix, StringComparison.Ordinal))
                .Sum(p => Items(((Obj)Model.FromJson(Env.Read(p)).Value)[list]).Count);
        }

        [Fact]
        public void E53_screens_with_nothing_on_them_never_push_others_out()
        {
            var run = Export((w, h, ui) =>
            {
                for (var i = 0; i < 30; i++) ui.Screen("empty" + i);
                for (var i = 0; i < 100; i++)
                {
                    var s = ui.Screen("s" + i);
                    s.Layout("a", "button", true, 0, 0, 30, 30);
                    s.Contrast("a", "exempt", 0, 0, 1, 1);
                }
            });
            Assert.True(run.Result.Ok, string.Join("\n", run.Log));
            Assert.Equal(100, Written(run.Options, LayoutStress.Suffix, "layouts"));
            Assert.Equal(100, Written(run.Options, UiContrast.Suffix, "screens"));
            Assert.Equal(30, Note(run.Result, "exporter.ui_not_reported"));
        }

        [Fact]
        public void E53_more_screen_calls_than_the_bound_refuse_the_export()
        {
            var run = Export((w, h, ui) =>
            {
                ui.Screen("real").Layout("a", "button", true, 0, 0, 30, 30);
                for (var i = 0; i < 60000; i++) ui.Screen("e" + i);
            });
            Nothing(run.Result, run.Options, "exporter.ui_limit");
        }

        [Theory]
        [InlineData("nonsense", "#ff0000", 400, "contrast")]
        [InlineData("text", "red", 400, "fg")]
        [InlineData("text", "#ff0000", 99999, "weight")]
        public void E53_a_bad_contrast_report_at_a_later_size_refuses_the_export(string kind, string fg, int weight, string key)
        {
            var run = Export((w, h, ui) =>
            {
                var s = ui.Screen("s");
                s.Layout("a", "button", true, 0, 0, 30, 30);
                s.Contrast("a", w == 800 ? kind : "text", 0, 0, 10, 10, w == 800 ? fg : "#000000", "#ffffff", 12, w == 800 ? weight : 400);
            }, Sizes(1280, 720, 800, 600));
            Nothing(run.Result, run.Options, "exporter.mark_invalid");
            Assert.Contains(run.Result.Problems, p => (string)p["key"] == key);
        }

        [Fact]
        public void E53_contrast_reported_only_after_the_first_size_is_counted_as_not_written()
        {
            Action<int, int, UiRecorder> report = (w, h, ui) =>
            {
                var s = ui.Screen("s");
                s.Contrast("a", "exempt", 0, 0, 1, 1);
                if (w == 800) s.Contrast("late", "exempt", 0, 0, 1, 1);
                var other = ui.Screen("other");
                other.Layout("x", "button", true, 0, 0, 30, 30);
                if (w == 800) other.Contrast("b", "exempt", 0, 0, 1, 1);
            };
            var run = Export(report, Sizes(1280, 720, 800, 600));
            Assert.True(run.Result.Ok, string.Join("\n", run.Log));
            Assert.Equal(1, Written(run.Options, UiContrast.Suffix, "screens"));
            Assert.Equal(2, Note(run.Result, "exporter.ui_contrast_not_written"));
            Assert.Contains(run.Log, line => line.Contains("exporter.ui_contrast_not_written: 2 ") && line.Contains("s/late"));

            run = Export(report, Sizes(1280, 720, 800, 600).Set("strict", true));
            Nothing(run.Result, run.Options, "exporter.strict_failed");
        }

        [Theory]
        [InlineData(true)]
        [InlineData(false)]
        public void E53_a_size_with_nothing_of_a_screen_is_counted_and_strict_refuses(bool opened)
        {
            Action<int, int, UiRecorder> report = (w, h, ui) =>
            {
                ui.Screen("other").Layout("x", "button", true, 0, 0, 30, 30);
                if (w == 640) ui.Screen("menu").Layout("play", "button", true, 0, 0, 30, 30);
                else if (opened) ui.Screen("menu");
            };
            var run = Export(report, Sizes(640, 360, 1280, 720));
            Assert.True(run.Result.Ok, string.Join("\n", run.Log));
            Assert.Equal(3, Written(run.Options, LayoutStress.Suffix, "layouts"));
            Assert.Equal(1, Note(run.Result, "exporter.ui_not_reported"));
            Assert.Contains(run.Log, line => line.Contains("exporter.ui_not_reported: 1 ") && line.Contains("\"menu\" at 1280x720"));

            run = Export(report, Sizes(640, 360, 1280, 720).Set("strict", true));
            Nothing(run.Result, run.Options, "exporter.strict_failed");
        }

        [Theory]
        [InlineData(100, 6, false, 1)]
        [InlineData(122, 2, true, 3)]
        [InlineData(122, 1, true, 2)]
        [InlineData(480, 1, true, 4)]
        public void E53_the_file_limits_count_only_what_was_reported(int screens, int sizes, bool everySize, int files)
        {
            var settings = Sizes(Enumerable.Range(1, sizes).SelectMany(n => new[] { 100 * n, 100 * n }).ToArray());
            var run = Export((w, h, ui) =>
            {
                for (var i = 0; i < screens; i++)
                {
                    if (everySize || i % sizes == w / 100 - 1) ui.Screen("s" + i).Layout("a", "button", true, 0, 0, 30, 30);
                }
            }, settings);
            Assert.True(run.Result.Ok, string.Join("\n", run.Log));
            Assert.Equal(files, run.Result.Paths.Count);
            Assert.Equal(everySize ? screens * sizes : screens, Written(run.Options, LayoutStress.Suffix, "layouts"));
        }

        [Fact]
        public void E53_the_limit_of_files_is_said_with_the_real_numbers()
        {
            var run = Export((w, h, ui) =>
            {
                for (var i = 0; i < 481; i++) ui.Screen("s" + i).Layout("a", "button", true, 0, 0, 30, 30);
            });
            Nothing(run.Result, run.Options, "exporter.limit_exports");
            Assert.Contains(run.Log, line => line == "shipcheck: exporter.limit_exports: The export needs 5 files for 481 screen layout(s) and 481 element(s), over the 4 a run writes (each holds at most 120 screen layouts and 10000 elements); nothing was written.");
        }

        [Fact]
        public void E53_the_lines_do_not_speak_of_marks_or_nodes()
        {
            var lines = new List<string>();
            lines.AddRange(Export((w, h, ui) => ui.Screen("s").Layout("a", "button", true, double.NaN, 0, 1, 1)).Log);
            lines.AddRange(Export((w, h, ui) => ui.Screen("s").Contrast(new string('a', 65), "exempt", 0, 0, 1, 1)).Log);
            lines.AddRange(Export((w, h, ui) => ui.Screen("s").Contrast("a b", "exempt", 0, 0, 1, 1)).Log);
            lines.AddRange(Export((w, h, ui) => Buttons(ui.Screen("s"), 1001)).Log);
            lines.AddRange(Export((w, h, ui) => Buttons(ui.Screen("s"), 257, true)).Log);
            lines.AddRange(Export((w, h, ui) =>
            {
                ui.Screen("s").Contrast("a", "text", 0, 0, 1, 1, fg: "#000000", size: 1);
                ui.Screen("t").Contrast("a", "text", 0, 0, 1, 1, bg: "#000000", size: 1);
            }).Log);
            Assert.True(lines.Count(line => line.Contains("exporter.")) >= 7);
            // The stable code itself holds the word "mark"; the sentence after it must not.
            Assert.All(lines, line => Assert.DoesNotMatch("[Mm]ark|[Nn]ode|in one|The layout \"", line.Replace("exporter.mark_invalid", "")));
        }

        /// <summary>The contrast file takes the first size only, so a screen with no layout element loses nothing at the others.</summary>
        [Fact]
        public void E53_a_contrast_only_screen_reported_at_the_first_size_loses_nothing()
        {
            var run = Export((w, h, ui) =>
            {
                ui.Screen("s").Layout("a", "button", true, 0, 0, 50, 50);
                if (w == 640) ui.Screen("art").Contrast("x", "exempt", 0, 0, 10, 10);
            }, Sizes(640, 360, 800, 600).Set("strict", true));
            Assert.True(run.Result.Ok, string.Join("\n", run.Log));
            Assert.DoesNotContain(run.Result.Notes, note => (string)note["code"] == "exporter.ui_not_reported");
        }

        [Fact]
        public void E53_strict_and_the_sizes_are_those_of_the_start_of_the_export()
        {
            var settings = Sizes(640, 360, 800, 600).Set("strict", true);
            var list = (List<object>)settings["resolutions"];
            var second = (Obj)list[1];
            var calls = new List<string>();
            var run = Export((w, h, ui) =>
            {
                calls.Add(w + "x" + h);
                second.Set("width", 1L);
                list.Clear();
                settings["strict"] = false;
                var s = ui.Screen("s");
                s.Layout("a", "button", true, 0, 0, 50, 50);
                s.Contrast("t", "text", 0, 0, 10, 10, bg: "#ffffff", size: 12);
            }, settings);
            Assert.Equal(new[] { "640x360", "800x600" }, calls);
            Nothing(run.Result, run.Options, "exporter.strict_failed");
        }

        [Fact]
        public void E53_what_a_later_size_lacks_is_counted_once_and_strict_refuses()
        {
            var run = Export((w, h, ui) =>
            {
                var s = ui.Screen("s");
                s.Layout("a", "button", true, 0, 0, 50, 50);
                s.Contrast("t", "text", 0, 0, 10, 10, fg: w == 640 ? "#000000" : null, bg: "#ffffff", size: 12);
                s.Contrast("flat", "exempt", 0, 0, w == 640 ? 5 : 0, 5);
                // Lost at every size: one element, counted once.
                s.Contrast("never", "text", 0, 0, 10, 10, bg: "#ffffff", size: 12);
                // Lacking at the first size one thing and later another: still one element.
                s.Contrast("two", "text", 0, 0, 10, 10, fg: w == 640 ? "#000000" : null, bg: w == 640 ? null : "#ffffff", size: 12);
            }, Sizes(640, 360, 800, 600, 1024, 768));
            Assert.True(run.Result.Ok, string.Join("\n", run.Log));
            Assert.Equal(2, Note(run.Result, "exporter.element_unresolved", "foreground"));
            Assert.Equal(1, Note(run.Result, "exporter.background_unknown"));
            Assert.Equal(1, Note(run.Result, "exporter.ui_hidden"));
            // `counts` describe the file, which takes the first size; what it holds but a later size lacks is apart.
            var summary = (Obj)run.Result.Summary["ui_contrast"];
            Assert.Equal(2L, summary["elements"]);
            Assert.Equal(2L, ((Obj)summary["counts"])["omitted"]);
            Assert.Equal(0L, ((Obj)summary["counts"])["hidden"]);
            Assert.Equal(1L, ((Obj)summary["laterSizes"])["omitted"]);
            Assert.Equal(1L, ((Obj)summary["laterSizes"])["hidden"]);
        }

        [Fact]
        public void E53_strict_refuses_what_only_a_later_size_lacks()
        {
            var run = Export((w, h, ui) =>
            {
                var s = ui.Screen("s");
                s.Layout("a", "button", true, 0, 0, 50, 50);
                s.Contrast("t", "text", 0, 0, 10, 10, fg: w == 640 ? "#000000" : null, bg: "#ffffff", size: 12);
            }, Sizes(640, 360, 800, 600).Set("strict", true));
            Nothing(run.Result, run.Options, "exporter.strict_failed");
        }

        /// <summary>A later size is judged with the screen's backdrop, or the configured one, as the first is.</summary>
        [Theory]
        [InlineData(true)]
        [InlineData(false)]
        public void E53_a_later_size_has_the_backdrop_too(bool ofTheScreen)
        {
            var settings = Sizes(640, 360, 800, 600).Set("strict", true);
            if (!ofTheScreen) settings.Set("backdrop", "#ffffff");
            var run = Export((w, h, ui) =>
            {
                var s = ui.Screen("s", backdrop: ofTheScreen ? "#ffffff" : null);
                s.Layout("a", "button", true, 0, 0, 50, 50);
                s.Contrast("t", "text", 0, 0, 10, 10, fg: "#000000", size: 12);
            }, settings);
            Assert.True(run.Result.Ok, string.Join("\n", run.Log));
            Assert.Empty(run.Result.Notes);
        }

        /// <summary>Reports that are refused, on a screen that holds `shut`, an empty clip: a width or height of 0 or the parent `shut` hides an element.</summary>
        public static readonly Dictionary<string, (Action<UiScreenMarks> Report, string Code, string Key)> Unseen =
            new Dictionary<string, (Action<UiScreenMarks>, string, string)>
            {
                { "scrolls, empty box", (s => s.Layout("a", "container", false, 0, 0, 0, 5, scrolls: true), "exporter.mark_invalid", "scrolls") },
                { "scrolls, in an empty clip", (s => s.Layout("a", "container", false, 0, 0, 5, 5, parent: "shut", scrolls: true), "exporter.mark_invalid", "scrolls") },
                { "bad id, empty box", (s => s.Layout("a b", "button", true, 0, 0, 0, 5), "exporter.id_invalid", null) },
                { "bad id, in an empty clip", (s => s.Layout("a b", "button", true, 0, 0, 5, 5, parent: "shut"), "exporter.id_invalid", null) },
                { "long id, empty box", (s => s.Layout(new string('a', 65), "button", true, 0, 0, 5, 0), "exporter.id_too_long", null) },
                { "bad contrast id, empty box", (s => s.Contrast("a b", "exempt", 0, 0, 0, 5), "exporter.id_invalid", null) },
                { "long contrast id, empty box", (s => s.Contrast(new string('a', 65), "exempt", 0, 0, 5, 0), "exporter.id_too_long", null) },
                { "null id, empty box", (s => s.Layout(null, "button", true, 0, 0, 0, 5), "exporter.mark_invalid", "id") },
                { "kind, empty box", (s => s.Layout("a", "panel", false, 0, 0, 0, 5), "exporter.mark_invalid", "layout") },
                { "contrast kind, empty box", (s => s.Contrast("a", "button", 0, 0, 0, 5), "exporter.mark_invalid", "contrast") },
                { "fg, empty box", (s => s.Contrast("a", "text", 0, 0, 0, 5, fg: "red"), "exporter.mark_invalid", "fg") },
                { "bg, empty box", (s => s.Contrast("a", "text", 0, 0, 0, 5, bg: "#00000080"), "exporter.mark_invalid", "bg") },
                { "weight, empty box", (s => s.Contrast("a", "exempt", 0, 0, 0, 5, weight: 0), "exporter.mark_invalid", "weight") },
                { "interactive decor, empty box", (s => s.Layout("a", "decor", true, 0, 0, 0, 5), "exporter.mark_invalid", "interactive") },
                { "overflow of a button, empty box", (s => s.Layout("a", "button", true, 0, 0, 0, 5, textOverflow: true), "exporter.mark_invalid", "textOverflow") },
                { "duplicate, empty box", (s => s.Layout("shut", "button", true, 0, 0, 0, 5), "exporter.mark_invalid", "id") },
                { "parent, empty box", (s => s.Layout("a", "button", true, 0, 0, 0, 5, parent: "none"), "exporter.mark_invalid", "parent") },
            };

        public static IEnumerable<object[]> UnseenNames() { return Unseen.Keys.Select(k => new object[] { k }); }

        [Theory]
        [MemberData(nameof(UnseenNames))]
        public void E53_a_bad_report_of_an_unseen_element_refuses_the_whole_export(string name)
        {
            var unseen = Unseen[name];
            var run = Export((w, h, ui) =>
            {
                var s = ui.Screen("s");
                s.Layout("shut", "container", false, 0, 0, 0, 100, clip: true);
                unseen.Report(s);
            });
            Nothing(run.Result, run.Options, unseen.Code);
            if (unseen.Key != null) Assert.Contains(run.Result.Problems, p => p.Has("key") && (string)p["key"] == unseen.Key);
        }

        [Fact]
        public void E53_hidden_elements_are_said_in_the_log()
        {
            var run = Export((w, h, ui) =>
            {
                var s = ui.Screen("s");
                s.Layout("shut", "container", false, 0, 0, 0, 100, clip: true);
                s.Layout("inside", "button", true, 0, 0, 50, 50, parent: "shut");
                s.Contrast("flat", "exempt", 0, 0, 0, 10);
            });
            Assert.True(run.Result.Ok, string.Join("\n", run.Log));
            Assert.Equal(3, Note(run.Result, "exporter.ui_hidden"));
            Assert.Contains(run.Log, line => line.Contains("exporter.ui_hidden: 3 "));
        }

        [Fact]
        public void E53_a_thread_that_reports_after_its_callback_throws_nowhere()
        {
            for (var round = 0; round < 20; round++)
            {
                Exception thrown = null;
                var stop = false;
                Thread worker = null;
                var run = Export((w, h, ui) =>
                {
                    ui.Screen("s").Layout("a", "button", true, 0, 0, 30, 30);
                    var started = new ManualResetEventSlim();
                    worker = new Thread(() =>
                    {
                        try
                        {
                            var s = ui.Screen("late");
                            for (var i = 0; !Volatile.Read(ref stop) && i < 2000000; i++)
                            {
                                if (i == 100) started.Set();
                                ui.Screen("x" + i % 40000).Contrast("c" + i, "exempt", 0, 0, 1, 1);
                                s.Layout("e" + i, "decor", false, 0, 0, 0, 0);
                            }
                        }
                        catch (Exception e) { thrown = e; }
                        finally { started.Set(); }
                    });
                    worker.Start();
                    started.Wait();
                });
                Volatile.Write(ref stop, true);
                worker.Join();
                Assert.Null(thrown);
                Assert.True(run.Result.Ok || run.Result.Problems.Count > 0);
            }
        }
    }
}
