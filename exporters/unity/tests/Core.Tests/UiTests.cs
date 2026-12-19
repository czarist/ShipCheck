using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using ShipCheck.Exporters.Core;
using ShipCheck.Exporters.Core.Formats;
using ShipCheck.Exporters.Core.Ui;
using Xunit;

namespace ShipCheck.Exporters.Tests
{
    /// <summary>
    /// The engine-free core of the UI exports (docs/exporters.md 3.2, 3.3), the same cases as the Godot core
    /// (core/ui): colours, backgrounds, marks and the class table mechanism, the contrast and layout builders, the
    /// config, split and strict rules, and the section 8.2 samples of both formats rebuilt from node records, byte for
    /// byte. The class names below are test data (the table is the seam's); they are the ones of the Godot tests so the
    /// two cores are driven by the same cases.
    /// </summary>
    public class UiTests
    {
        private static readonly string[] Button = { "Button", "BaseButton", "Control", "CanvasItem", "Node", "Object" };
        private static readonly string[] PanelClasses = { "Panel", "Control", "CanvasItem", "Node", "Object" };
        private static readonly string[] Plain = { "Control", "CanvasItem", "Node", "Object" };
        private static readonly int[] White = { 255, 255, 255, 255 };

        private static List<object> L(params object[] items) { return new List<object>(items); }

        private static UiOptions Options()
        {
            var options = new UiOptions { Scene = "^res://[^\\\\:]{1,240}\\.(tscn|scn)$", Theme = "^res://[^\\\\:]{1,240}\\.(tres|res)$" };
            options.Classes.Plain = "Control";
            options.Classes.Scroll = "ScrollContainer";
            foreach (var pair in new[] { "Label=text", "Button=text", "LinkButton=text", "LineEdit=text", "TextureButton=unmarked", "Container=structure", "Panel=structure", "ColorRect=structure" })
            {
                var parts = pair.Split('=');
                options.Classes.Contrast[parts[0]] = parts[1];
            }
            foreach (var pair in new[] { "Label=text", "RichTextLabel=text", "Button=button", "LinkButton=button", "TextureButton=button", "TextureRect=image", "NinePatchRect=image", "ScrollContainer=container", "Container=structure", "Panel=structure" })
            {
                var parts = pair.Split('=');
                options.Classes.Layout[parts[0]] = parts[1];
            }
            return options;
        }

        private static readonly UiOptions Opt = Options();

        // The node records, as the seam makes them, with the members a test does not name set to plain values.
        private static Node N(string path, string[] classes, Action<Node> init = null)
        {
            var node = new Node { Path = path, Classes = classes.ToList(), Box = new[] { 0, 0, 100, 20 } };
            if (init != null) init(node);
            return node;
        }

        private static Node Label(string path, int parent, int[] colour, Action<Node> init = null)
        {
            var node = N(path, new[] { "Label", "Control", "CanvasItem", "Node", "Object" }, n =>
            {
                n.Parent = parent;
                n.Text = new TextInfo { Fg = colour, Size = 16, Weight = 400 };
            });
            if (init != null) init(node);
            return node;
        }

        private static Node Panel(string path, int parent, int[] rgba, Action<Node> init = null)
        {
            var node = N(path, PanelClasses, n =>
            {
                n.Parent = parent;
                n.Layer = new Layer { State = Layer.Flat, Rgba = rgba };
            });
            if (init != null) init(node);
            return node;
        }

        private static Layer Flat(params int[] rgba) { return new Layer { State = Layer.Flat, Rgba = rgba }; }

        private static ScreenResult Contrasted(List<Node> nodes, Ledger ledger, int[] backdrop = null)
        {
            return Contrast.Screen(nodes, backdrop, ledger, Opt.Classes);
        }

        private static ScreenResult Laid(List<Node> nodes, Ledger ledger) { return Layout.Screen(nodes, ledger, Opt.Classes); }

        private static List<string> Codes(Ledger ledger)
        {
            return ledger.All().Select(n => (string)n["code"] + ":" + Text.Str(n["count"])).ToList();
        }

        private static Obj E(ScreenResult result, int at) { return (Obj)result.Elements[at]; }

        private static void SameElements(ScreenResult result, params Obj[] expected)
        {
            Assert.True(Deep.Equal(new List<object>(expected), result.Elements), "elements: " + result.Elements.Count);
        }

        private static Obj Problem(string code) { return new Obj().Set("code", code); }

        // ------------------------------------------------------------------------------------------------ colours

        [Fact]
        public void Colour_channels_round_to_nearest_and_a_half_rounds_up()
        {
            Assert.Equal(0, Colour.Channel(0.0));
            Assert.Equal(255, Colour.Channel(1.0));
            Assert.Equal(128, Colour.Channel(0.5));
            Assert.Equal(26, Colour.Channel(0.1));
            Assert.Equal(255, Colour.Channel(1.5));
            Assert.Equal(0, Colour.Channel(-0.2));
            Assert.Equal(0, Colour.Channel(double.NaN));
            Assert.Equal(new[] { 255, 0, 128, 153 }, Colour.Pack(1.0, 0.0, 0.5, 0.6));
        }

        [Fact]
        public void Colour_tint_scales_each_channel_with_rounding()
        {
            Assert.Equal(255, Colour.Scale(255, 255));
            Assert.Equal(100, Colour.Scale(200, 128));
            Assert.Equal(0, Colour.Scale(255, 0));
            Assert.Equal(new[] { 255, 128, 0, 200 }, Colour.Tint(new[] { 255, 128, 0, 200 }, White));
            Assert.Equal(new[] { 100, 100, 100, 128 }, Colour.Tint(new[] { 200, 200, 200, 255 }, new[] { 128, 128, 128, 128 }));
        }

        [Fact]
        public void Colour_over_is_the_composite_of_the_format()
        {
            Assert.Equal(new[] { 128, 0, 127 }, Colour.Over(new[] { 255, 0, 0, 128 }, new[] { 0, 0, 255 }));
            Assert.Equal(new[] { 10, 20, 30 }, Colour.Over(new[] { 10, 20, 30, 255 }, new[] { 1, 2, 3 }));
            Assert.Equal(new[] { 1, 2, 3 }, Colour.Over(new[] { 10, 20, 30, 0 }, new[] { 1, 2, 3 }));
        }

        [Fact]
        public void Colour_hex_and_parse_round_trip_and_refuse_other_texts()
        {
            Assert.Equal("#ff0010", Colour.ToHex(new[] { 255, 0, 16, 255 }));
            Assert.Equal("#ff001080", Colour.ToHex(new[] { 255, 0, 16, 128 }));
            Assert.Equal(new[] { 255, 0, 16, 255 }, Colour.Parse("#FF0010"));
            Assert.Equal(new[] { 255, 0, 16, 128 }, Colour.Parse("#ff001080"));
            foreach (var bad in new[] { "#fff", "red", "#ff00101", "ff0010", "#gg0010", "", "#ff0010\n" }) Assert.Null(Colour.Parse(bad));
            Assert.Null(Colour.Parse(5L));
        }

        // ------------------------------------------------------------------------------------------------ backgrounds

        [Fact]
        public void Background_the_first_opaque_flat_layer_is_the_colour()
        {
            Assert.Equal(new[] { 48, 48, 48 }, Background.Resolve(new[] { Flat(48, 48, 48, 255), Flat(1, 2, 3, 255) }, new int[0]).Rgb);
            var skipped = Background.Resolve(new[] { new Layer(), Flat(10, 10, 10, 0), Flat(5, 6, 7, 255) }, null);
            Assert.True(skipped.Ok);
            Assert.Equal(new[] { 5, 6, 7 }, skipped.Rgb);
        }

        [Fact]
        public void Background_translucent_layers_are_flattened_farthest_first()
        {
            var button = Flat(26, 26, 26, 153);
            Assert.Equal(new[] { 28, 28, 28 }, Background.Resolve(new[] { button, Flat(32, 32, 32, 255) }, null).Rgb);
            var two = Background.Resolve(new[] { Flat(255, 0, 0, 128), Flat(0, 255, 0, 128), Flat(0, 0, 255, 255) }, null);
            Assert.Equal(Colour.Over(new[] { 255, 0, 0, 128 }, Colour.Over(new[] { 0, 255, 0, 128 }, new[] { 0, 0, 255 })), two.Rgb);
            Assert.Equal(new[] { 28, 28, 28 }, Background.Resolve(new[] { button }, new[] { 32, 32, 32 }).Rgb);
        }

        [Fact]
        public void Background_an_unknown_layer_or_no_opaque_layer_is_not_guessed()
        {
            var unknown = Background.Resolve(new[] { new Layer { State = Layer.Unknown }, Flat(1, 1, 1, 255) }, new[] { 9, 9, 9 });
            Assert.False(unknown.Ok);
            Assert.Equal("unknown_layer", unknown.Reason);
            Assert.Equal("no_opaque_layer", Background.Resolve(new[] { Flat(26, 26, 26, 153) }, null).Reason);
            Assert.Equal("no_opaque_layer", Background.Resolve(new Layer[0], null).Reason);
            Assert.True(Background.Resolve(new[] { Flat(1, 1, 1, 255), new Layer { State = Layer.Unknown } }, null).Ok);
        }

        // ------------------------------------------------------------------------------------------------ marks and the table

        [Fact]
        public void The_class_table_decides_by_the_most_specific_listed_class()
        {
            Func<string[], string> contrast = c => Classify.Lookup(Opt.Classes.Contrast, c.ToList(), "Control");
            Assert.Equal("text", contrast(new[] { "CheckBox", "Button", "BaseButton", "Control" }));
            Assert.Equal("unmarked", contrast(new[] { "TextureButton", "BaseButton", "Control" }));
            Assert.Equal("structure", contrast(new[] { "VBoxContainer", "BoxContainer", "Container", "Control" }));
            Assert.Equal("structure", contrast(new[] { "Control", "CanvasItem" }));
            Assert.Equal("unmarked", contrast(new[] { "TextureRect", "Control", "CanvasItem" }));
            Assert.Equal("container", Classify.Lookup(Opt.Classes.Layout, new List<string> { "ScrollContainer", "Container", "Control" }, "Control"));
            Assert.Equal("unmarked", Classify.Lookup(Opt.Classes.Contrast, new List<string>(), ""));
            Assert.Equal("unmarked", Classify.Lookup(new Dictionary<string, string>(), new List<string> { "Control" }, ""));
        }

        [Fact]
        public void Marks_are_checked_for_type_and_value()
        {
            var keys = new[] { "contrast", "layout", "interactive", "scrolls", "fg", "bg", "weight", "id", "skip", "decor" };
            var cases = new List<Tuple<Obj, string>>
            {
                T(new Obj().Set("contrast", "text"), ""), T(new Obj().Set("contrast", "button"), "contrast"), T(new Obj().Set("contrast", 3L), "contrast"),
                T(new Obj().Set("layout", "decor"), ""), T(new Obj().Set("layout", "exempt"), "layout"),
                T(new Obj().Set("fg", "#11223344"), ""), T(new Obj().Set("fg", "red"), "fg"), T(new Obj().Set("bg", "#112233"), ""), T(new Obj().Set("bg", "#11223380"), "bg"), T(new Obj().Set("bg", "#112233ff"), ""),
                T(new Obj().Set("weight", 700L), ""), T(new Obj().Set("weight", 0L), "weight"), T(new Obj().Set("weight", 1001L), "weight"), T(new Obj().Set("weight", 700.5), "weight"),
                T(new Obj().Set("interactive", true), ""), T(new Obj().Set("interactive", "yes"), "interactive"),
                T(new Obj().Set("interactive", true).Set("layout", "decor"), "interactive"), T(new Obj().Set("interactive", true).Set("decor", true), "interactive"), T(new Obj().Set("interactive", false).Set("layout", "decor"), ""),
                T(new Obj().Set("skip", 1L), "skip"), T(new Obj().Set("scrolls", true).Set("decor", false), ""), T(new Obj().Set("id", 5L), "id"),
            };
            foreach (var item in cases) Assert.Equal(item.Item2, Classify.BadMark(N("A", Plain, n => n.Marks = item.Item1), keys));
        }

        private static Tuple<Obj, string> T(Obj marks, string key) { return Tuple.Create(marks, key); }

        [Fact]
        public void Element_ids_are_refused_never_rewritten()
        {
            Obj problem;
            Assert.Equal("Menu/Play", Classify.ElementId(N("Menu/Play", Plain), out problem));
            Assert.Null(problem);
            Assert.Equal("PlayButton", Classify.ElementId(N("Menu/Play", Plain, n => n.Marks = new Obj().Set("id", "PlayButton")), out problem));
            var longPath = "Menu/" + new string('x', 60);
            Classify.ElementId(N(longPath, Plain), out problem);
            Assert.True(Deep.Equal(Problem("exporter.id_too_long").Set("path", longPath).Set("length", 65L).Set("limit", 64L), problem));
            var limit = "a" + new string('b', 63);
            Assert.Equal(limit, Classify.ElementId(N(limit, Plain), out problem));
            Classify.ElementId(N("Menu/Play Now", Plain), out problem);
            Assert.True(Deep.Equal(Problem("exporter.id_invalid").Set("path", "Menu/Play Now"), problem));
            Classify.ElementId(N("Menu/Plaç", Plain), out problem);
            Assert.Equal("exporter.id_invalid", problem["code"]);
            Classify.ElementId(N("_a", Plain), out problem);
            Assert.Equal("exporter.id_invalid", problem["code"]);
        }

        private static Verdict Verdicted(Verdict v, string state, string kind = "", bool assumed = false, bool interactive = false)
        {
            Assert.Equal(state, v.State);
            Assert.Equal(kind, v.Kind);
            Assert.Equal(assumed, v.Assumed);
            Assert.Equal(interactive, v.Interactive);
            return v;
        }

        [Fact]
        public void Contrast_kinds_from_marks_and_the_table()
        {
            var label = Label("L", -1, White);
            Verdicted(Classify.Contrast(label, Opt.Classes), "export", "text", true);
            label.Marks = new Obj().Set("contrast", "component");
            Verdicted(Classify.Contrast(label, Opt.Classes), "export", "component");
            label.Marks = new Obj().Set("decor", true);
            Verdicted(Classify.Contrast(label, Opt.Classes), "export", "exempt");
            var button = N("B", Button, n => { n.Text = new TextInfo { Fg = White, Size = 16 }; n.Disabled = true; });
            Verdicted(Classify.Contrast(button, Opt.Classes), "export", "exempt", true);
            Verdicted(Classify.Contrast(N("B", Button), Opt.Classes), "unmarked");
            Verdicted(Classify.Contrast(Panel("P", -1, White), Opt.Classes), "structure");
            Verdicted(Classify.Contrast(N("C", Plain), Opt.Classes), "structure");
            Verdicted(Classify.Contrast(N("I", new[] { "TextureRect", "Control" }), Opt.Classes), "unmarked");
        }

        [Fact]
        public void Layout_kinds_and_interactive_from_marks_and_the_table()
        {
            var button = N("B", Button);
            Verdicted(Classify.Layout(button, Opt.Classes), "export", "button", true, true);
            button.Disabled = true;
            Assert.False(Classify.Layout(button, Opt.Classes).Interactive);
            button.Marks = new Obj().Set("layout", "button").Set("interactive", true);
            Verdicted(Classify.Layout(button, Opt.Classes), "export", "button", false, true);
            Verdicted(Classify.Layout(N("D", PanelClasses, n => n.Marks = new Obj().Set("decor", true)), Opt.Classes), "export", "decor");
            Assert.Equal("text", Classify.Layout(N("T", new[] { "Label", "Control" }), Opt.Classes).Kind);
            Assert.Equal("image", Classify.Layout(N("T", new[] { "TextureRect", "Control" }), Opt.Classes).Kind);
            Assert.Equal("container", Classify.Layout(N("S", new[] { "ScrollContainer", "Container", "Control" }), Opt.Classes).Kind);
            Verdicted(Classify.Layout(N("P", PanelClasses), Opt.Classes), "structure");
            Verdicted(Classify.Layout(N("P", PanelClasses, n => n.Clips = true), Opt.Classes), "export", "container", true);
            Verdicted(Classify.Layout(N("R", new[] { "Range", "Control" }), Opt.Classes), "unmarked");
            Verdicted(Classify.Layout(N("R", new[] { "Range", "Control" }, n => n.Marks = new Obj().Set("layout", "button")), Opt.Classes), "unmarked");
            Assert.True(Classify.Layout(N("R", new[] { "Range", "Control" }, n => n.Marks = new Obj().Set("layout", "button").Set("interactive", true)), Opt.Classes).Interactive);
            Verdicted(Classify.Layout(N("L", new[] { "Label", "Control" }, n => n.Marks = new Obj().Set("layout", "button")), Opt.Classes), "unmarked");
            Verdicted(Classify.Layout(N("Q", PanelClasses, n => n.Marks = new Obj().Set("layout", "container")), Opt.Classes), "export", "container", true);
        }

        // ------------------------------------------------------------------------------------------------ the contrast builder

        private static List<Node> Menu()
        {
            return new List<Node>
            {
                Panel("Menu/P", -1, new[] { 48, 48, 48, 255 }),
                Label("Menu/P/T", 0, White, n => n.Text = new TextInfo { Fg = White, Size = 32, Weight = 700 }),
            };
        }

        [Fact]
        public void Contrast_a_text_on_a_panel_has_the_resolved_colours_and_size()
        {
            var ledger = new Ledger();
            var built = Contrasted(Menu(), ledger);
            SameElements(built, new Obj().Set("id", "Menu/P/T").Set("kind", "text").Set("sizePx", 32L).Set("weight", 700L).Set("fg", "#ffffff").Set("bg", "#303030"));
            Assert.Equal(1, built.Counts.Structure);
            Assert.Equal(new[] { "exporter.element_assumed:1" }, Codes(ledger));
        }

        [Fact]
        public void Contrast_weight_400_is_left_out_and_a_mark_overrides_the_engine()
        {
            var nodes = Menu();
            nodes[1].Text.Weight = 400;
            Assert.False(E(Contrasted(nodes, new Ledger()), 0).Has("weight"));
            nodes[1].Marks = new Obj().Set("weight", 900L);
            Assert.Equal(900L, E(Contrasted(nodes, new Ledger()), 0)["weight"]);
            nodes[1].Marks = new Obj().Set("weight", 400L);
            Assert.False(E(Contrasted(nodes, new Ledger()), 0).Has("weight"));
        }

        [Fact]
        public void Contrast_tint_and_translucency_are_applied_in_integers()
        {
            var nodes = Menu();
            nodes[1].Text.Fg = new[] { 255, 255, 255, 204 };
            nodes[1].Tint = new[] { 128, 128, 128, 255 };
            nodes[0].Layer.Rgba = new[] { 200, 200, 200, 255 };
            nodes[0].Tint = new[] { 128, 128, 128, 255 };
            var element = E(Contrasted(nodes, new Ledger()), 0);
            Assert.Equal("#808080cc", element["fg"]);
            Assert.Equal("#646464", element["bg"]);
            nodes[1].SelfTint = new[] { 255, 255, 255, 128 };
            Assert.Equal("#80808066", E(Contrasted(nodes, new Ledger()), 0)["fg"]);
        }

        [Fact]
        public void Contrast_marks_declare_the_colours_and_win()
        {
            var nodes = Menu();
            nodes[1].Marks = new Obj().Set("fg", "#11223380").Set("bg", "#445566");
            var element = E(Contrasted(nodes, new Ledger()), 0);
            Assert.Equal("#11223380", element["fg"]);
            Assert.Equal("#445566", element["bg"]);
            var declared = new List<Node> { N("Menu/X", Plain, n => { n.Marks = new Obj().Set("contrast", "text").Set("fg", "#112233").Set("bg", "#445566"); n.Text = new TextInfo { Fg = White, Size = 20, Weight = 400 }; }) };
            Assert.Equal("#445566", E(Contrasted(declared, new Ledger()), 0)["bg"]);
        }

        [Fact]
        public void Contrast_a_translucent_button_is_flattened_over_the_panel_and_the_backdrop()
        {
            var nodes = new List<Node>
            {
                Panel("M/P", -1, new[] { 32, 32, 32, 255 }),
                N("M/P/B", Button, n => { n.Parent = 0; n.Layer = Flat(26, 26, 26, 153); n.Text = new TextInfo { Fg = new[] { 223, 223, 223, 255 }, Size = 16, Weight = 400 }; }),
            };
            Assert.Equal("#1c1c1c", E(Contrasted(nodes, new Ledger()), 0)["bg"]);
            nodes[0].Layer.Rgba = new[] { 32, 32, 32, 0 };
            var ledger = new Ledger();
            var without = Contrasted(nodes, ledger);
            Assert.Empty(without.Elements);
            Assert.Equal(new[] { "exporter.background_unknown:1" }, Codes(ledger));
            Assert.Equal("no_opaque_layer", ledger.All()[0]["reason"]);
            Assert.Equal("#1c1c1c", E(Contrasted(nodes, new Ledger(), new[] { 32, 32, 32 }), 0)["bg"]);
        }

        [Fact]
        public void Contrast_an_image_behind_the_text_makes_the_background_unknown()
        {
            var nodes = new List<Node> { N("M/Img", new[] { "TextureRect", "Control" }, n => n.Layer = new Layer { State = Layer.Unknown }), Label("M/Img/T", 0, White) };
            var ledger = new Ledger();
            var built = Contrasted(nodes, ledger, new[] { 1, 2, 3 });
            Assert.Empty(built.Elements);
            Assert.Equal("unknown_layer", ledger.All()[1]["reason"]);
            Assert.Equal(2, built.Counts.Omitted);
        }

        [Fact]
        public void Contrast_a_component_takes_its_own_fill_and_the_colour_behind()
        {
            var nodes = new List<Node>
            {
                Panel("M/P", -1, new[] { 32, 32, 32, 255 }),
                Panel("M/P/Border", 0, new[] { 224, 224, 224, 255 }, n => n.Marks = new Obj().Set("contrast", "component")),
            };
            SameElements(Contrasted(nodes, new Ledger()), new Obj().Set("id", "M/P/Border").Set("kind", "component").Set("fg", "#e0e0e0").Set("bg", "#202020"));
            nodes[1].Layer = new Layer();
            var ledger = new Ledger();
            Assert.Empty(Contrasted(nodes, ledger).Elements);
            Assert.Equal("foreground", ledger.All()[0]["reason"]);
            nodes[1].Marks["fg"] = "#ff0000";
            Assert.Equal("#ff0000", E(Contrasted(nodes, new Ledger()), 0)["fg"]);
        }

        [Fact]
        public void Contrast_exempt_is_id_and_kind_only()
        {
            var nodes = new List<Node> { N("M/Old", PanelClasses, n => n.Marks = new Obj().Set("contrast", "exempt")) };
            SameElements(Contrasted(nodes, new Ledger()), new Obj().Set("id", "M/Old").Set("kind", "exempt"));
        }

        [Fact]
        public void Contrast_hidden_skipped_and_empty_nodes_are_left_out_without_a_code()
        {
            var nodes = new List<Node>
            {
                Label("A", -1, White, n => n.Visible = false),
                Label("B", -1, White, n => n.Tint = new[] { 255, 255, 255, 0 }),
                Label("C", -1, White, n => n.SelfTint = new[] { 255, 255, 255, 0 }),
                Label("D", -1, White, n => n.Box = new[] { 0, 0, 0, 20 }),
                Label("E", -1, White, n => n.Marks = new Obj().Set("skip", true)),
                Label("F", 4, White),
                Label("G", -1, White, n => n.Text = new TextInfo { Fg = new[] { 255, 255, 255, 0 }, Size = 16, Weight = 400 }),
            };
            var ledger = new Ledger();
            var built = Contrasted(nodes, ledger, new[] { 0, 0, 0 });
            Assert.Empty(built.Elements);
            Assert.Equal(new long[] { 4, 2, 1 }, new[] { built.Counts.Hidden, built.Counts.Skipped, built.Counts.Omitted });
            Assert.Equal(new[] { "exporter.element_unresolved:1" }, Codes(ledger));
        }

        [Fact]
        public void Contrast_unmarked_nodes_are_counted_by_class_and_never_written()
        {
            var nodes = new List<Node> { N("A", new[] { "TextureRect", "Control" }), N("B", new[] { "TextureRect", "Control" }), N("C", new[] { "RichTextLabel", "Control" }) };
            var ledger = new Ledger();
            var built = Contrasted(nodes, ledger);
            Assert.Empty(built.Elements);
            Assert.Equal(new[] { "exporter.element_unmarked:2", "exporter.element_unmarked:1" }, Codes(ledger));
            Assert.Equal("A", ledger.All()[0]["element"]);
            Assert.Equal(3, built.Counts.Omitted);
        }

        [Fact]
        public void Contrast_a_size_outside_the_format_is_refused_not_clamped()
        {
            foreach (var size in new[] { 0, 1001 })
            {
                var nodes = Menu();
                nodes[1].Text.Size = size;
                var ledger = new Ledger();
                Assert.Empty(Contrasted(nodes, ledger).Elements);
                Assert.Equal("size", ledger.All()[0]["reason"]);
            }
            var declared = new List<Node> { N("X", Plain, n => n.Marks = new Obj().Set("contrast", "text").Set("fg", "#ffffff").Set("bg", "#000000")) };
            var none = new Ledger();
            Contrasted(declared, none);
            Assert.Equal("size", none.All()[0]["reason"]);
        }

        [Fact]
        public void Contrast_wrong_marks_and_ids_refuse_the_export()
        {
            var nodes = Menu();
            nodes[1].Marks = new Obj().Set("contrast", "bogus");
            Assert.True(Deep.Equal(new List<object> { Problem("exporter.mark_invalid").Set("path", "Menu/P/T").Set("key", "contrast") }, new List<object>(Contrasted(nodes, new Ledger()).Problems)));
            nodes = Menu();
            nodes[1].Path = "Menu/" + new string('n', 70);
            Assert.Equal("exporter.id_too_long", Contrasted(nodes, new Ledger()).Problems[0]["code"]);
            nodes[1].Path = "Menu/a b";
            Assert.Equal("exporter.id_invalid", Contrasted(nodes, new Ledger()).Problems[0]["code"]);
        }

        // ------------------------------------------------------------------------------------------------ the layout builder

        private static List<Node> Inventory()
        {
            return new List<Node>
            {
                N("Inv/Panel", PanelClasses, n => { n.Clips = true; n.Box = new[] { 360, 140, 1200, 800 }; }),
                N("Inv/Panel/Col", new[] { "VBoxContainer", "BoxContainer", "Container", "Control" }, n => { n.Parent = 0; n.Box = new[] { 360, 140, 1200, 800 }; }),
                N("Inv/Panel/Col/Title", new[] { "Label", "Control", "CanvasItem" }, n => { n.Parent = 1; n.Box = new[] { 380, 150, 400, 48 }; }),
                N("Inv/Panel/Col/Use", Button, n => { n.Parent = 1; n.Box = new[] { 1360, 860, 180, 56 }; n.Z = 1; }),
            };
        }

        private static Obj Box(long x, long y, long w, long h) { return new Obj().Set("x", x).Set("y", y).Set("w", w).Set("h", h); }

        [Fact]
        public void Layout_boxes_parents_clips_and_z_follow_the_records()
        {
            var ledger = new Ledger();
            var built = Laid(Inventory(), ledger);
            SameElements(built,
                new Obj().Set("id", "Inv/Panel").Set("kind", "container").Set("interactive", false).Set("x", 360L).Set("y", 140L).Set("w", 1200L).Set("h", 800L).Set("clip", Box(360, 140, 1200, 800)),
                new Obj().Set("id", "Inv/Panel/Col/Title").Set("kind", "text").Set("interactive", false).Set("x", 380L).Set("y", 150L).Set("w", 400L).Set("h", 48L).Set("parent", "Inv/Panel"),
                new Obj().Set("id", "Inv/Panel/Col/Use").Set("kind", "button").Set("interactive", true).Set("x", 1360L).Set("y", 860L).Set("w", 180L).Set("h", 56L).Set("z", 1L).Set("parent", "Inv/Panel"));
            Assert.Equal(1, built.Interactive);
            Assert.Equal(1, built.Counts.Structure);
        }

        [Fact]
        public void Layout_scroll_containers_scroll_and_a_scrolls_mark_needs_a_clip()
        {
            var nodes = new List<Node> { N("S", new[] { "ScrollContainer", "Container", "Control" }, n => { n.Clips = true; n.Box = new[] { 64, 120, 320, 240 }; }) };
            Assert.Equal(true, E(Laid(nodes, new Ledger()), 0)["scrolls"]);
            nodes[0].Clips = false;
            var loose = E(Laid(nodes, new Ledger()), 0);
            Assert.False(loose.Has("scrolls"));
            Assert.False(loose.Has("clip"));
            nodes = new List<Node> { N("C", PanelClasses, n => { n.Marks = new Obj().Set("layout", "container").Set("scrolls", true); n.Clips = true; }) };
            Assert.Equal(true, E(Laid(nodes, new Ledger()), 0)["scrolls"]);
            nodes[0].Clips = false;
            Assert.True(Deep.Equal(new List<object> { Problem("exporter.mark_invalid").Set("path", "C").Set("key", "scrolls") }, new List<object>(Laid(nodes, new Ledger()).Problems)));
            var noScroll = new ClassTable { Plain = "Control" };
            noScroll.Layout["Container"] = "container";
            var plain = Layout.Screen(new List<Node> { N("K", new[] { "Container" }, n => n.Clips = true) }, new Ledger(), noScroll);
            Assert.False(E(plain, 0).Has("scrolls"));
        }

        [Fact]
        public void Layout_text_overflow_is_the_engines_report_only()
        {
            var cut = new Overflow { Lines = 3, Visible = 1, Trims = false, Wraps = true, TextW = 90, BoxW = 100 };
            var wide = new Overflow { Lines = 1, Visible = 1, Trims = true, Wraps = false, TextW = 471, BoxW = 100 };
            var fits = new Overflow { Lines = 1, Visible = 1, Trims = true, Wraps = false, TextW = 100, BoxW = 100 };
            var plain = new Overflow { Lines = 1, Visible = 1, Trims = false, Wraps = false, TextW = 471, BoxW = 100 };
            Assert.Equal(new[] { true, true, false, false }, new[] { Layout.Overflows(cut), Layout.Overflows(wide), Layout.Overflows(fits), Layout.Overflows(plain) });
            var nodes = new List<Node> { N("A", new[] { "Label", "Control" }, n => n.Overflow = cut), N("B", new[] { "Label", "Control" }, n => n.Overflow = fits), N("C", Button, n => n.Overflow = cut) };
            var built = Laid(nodes, new Ledger());
            Assert.Equal(true, E(built, 0)["textOverflow"]);
            Assert.Equal(false, E(built, 1)["textOverflow"]);
            Assert.False(E(built, 2).Has("textOverflow"));
        }

        [Fact]
        public void Layout_unstable_names_the_boxes_that_moved_between_two_frames()
        {
            var first = Inventory();
            var second = Inventory();
            Assert.Empty(Layout.Unstable(first, second));
            second[2].Box = new[] { 380, 150, 401, 48 };
            second[3].Z = 2;
            Assert.Equal(new[] { "Inv/Panel/Col/Title", "Inv/Panel/Col/Use" }, Layout.Unstable(first, second));
            Assert.Equal(new[] { "Inv/Panel/Col/Use" }, Layout.Unstable(first, first.GetRange(0, 3)));
            Assert.Equal(new[] { "Inv/Panel/Col/Title", "Inv/Panel/Col/Use" }, Layout.Unstable(first.GetRange(0, 2), first));
            var renamed = Inventory();
            renamed[1].Path = "Inv/Panel/Other";
            Assert.Equal(new[] { "Inv/Panel/Col" }, Layout.Unstable(first, renamed));
        }

        [Fact]
        public void Layout_nodes_the_format_would_refuse_are_counted_not_clamped()
        {
            var nodes = new List<Node>
            {
                N("A", Button, n => n.Box = new[] { 2000000, 0, 10, 10 }), N("B", Button, n => { n.Box = new[] { 0, 0, 10, 10 }; n.Z = 2000000; }), N("C", Button, n => n.Box = new[] { -1000000, 0, 1000000, 10 }),
            };
            var ledger = new Ledger();
            var built = Laid(nodes, ledger);
            Assert.Single(built.Elements);
            Assert.Contains("exporter.element_unresolved:2", Codes(ledger));
        }

        [Fact]
        public void Layout_hidden_skipped_and_unmarked_follow_the_contrast_rules()
        {
            var nodes = new List<Node>
            {
                N("A", Button, n => n.Visible = false), N("B", Button, n => n.Marks = new Obj().Set("skip", true)), N("C", Button, n => n.Parent = 1),
                N("D", new[] { "Range", "Control" }), N("E", Button, n => n.Box = new[] { 0, 0, 5, 0 }), N("F", Button, n => n.Marks = new Obj().Set("layout", "bogus")),
            };
            var ledger = new Ledger();
            var built = Laid(nodes, ledger);
            Assert.Empty(built.Elements);
            Assert.Equal(new long[] { 2, 2, 1 }, new[] { built.Counts.Hidden, built.Counts.Skipped, built.Counts.Omitted });
            Assert.True(Deep.Equal(new List<object> { Problem("exporter.mark_invalid").Set("path", "F").Set("key", "layout") }, new List<object>(built.Problems)));
            Assert.Equal(new[] { "exporter.element_unmarked:1" }, Codes(ledger));
        }

        [Fact]
        public void Layout_ids_are_refused_and_the_assumed_values_are_said()
        {
            Assert.Equal("exporter.id_invalid", Laid(new List<Node> { N("a b", Button) }, new Ledger()).Problems[0]["code"]);
            var ledger = new Ledger();
            Laid(new List<Node> { N("Ok", Button), N("Ok2", Button) }, ledger);
            Assert.Equal(new[] { "exporter.element_assumed:2" }, Codes(ledger));
            Assert.Equal("button", ledger.All()[0]["kind"]);
        }

        // ------------------------------------------------------------------------------------------------ config, build, write

        private static Obj ContrastConfig() { return new Obj().Set("screens", L(new Obj().Set("id", "menu"))).Set("signature", ""); }

        private static Obj LayoutConfig()
        {
            return new Obj().Set("screens", L(new Obj().Set("id", "inv"))).Set("resolutions", L(new Obj().Set("width", 1920L).Set("height", 1080L))).Set("signature", "");
        }

        private static Obj Screens(params Obj[] screens) { return new Obj().Set("screens", new List<object>(screens)); }

        private static Obj A() { return new Obj().Set("id", "a"); }

        private static Obj WithA() { return new Obj().Set("screens", L(A())); }

        [Fact]
        public void Config_every_wrong_member_is_named()
        {
            var cases = new List<Tuple<Obj, string>>
            {
                T(new Obj().Set("bogus", 1L), "bogus"), T(new Obj(), "screens"), T(Screens(), "screens"), T(Screens(new Obj().Set("id", "a b")), "screens"),
                T(Screens(A(), A()), "screens"), T(Screens(A().Set("scene", "/abs/x.tscn")), "screens"), T(Screens(A().Set("scene", "res://../x.tscn")), "screens"),
                T(Screens(A().Set("scene", "res://x.txt")), "screens"), T(Screens(A().Set("scene", 5L)), "screens"), T(Screens(A().Set("backdrop", "#11223380")), "screens"), T(Screens(A().Set("extra", 1L)), "screens"),
                T(new Obj().Set("screens", L("a")), "screens"), T(new Obj().Set("screens", "a"), "screens"),
                T(WithA().Set("themes", L()), "themes"), T(WithA().Set("themes", L(new Obj().Set("id", "x y"))), "themes"), T(WithA().Set("themes", L(new Obj().Set("id", "x"), new Obj().Set("id", "x"))), "themes"),
                T(WithA().Set("themes", L(new Obj().Set("id", "x").Set("theme", "res://t.txt"))), "themes"), T(WithA().Set("themes", L(new Obj().Set("id", "x").Set("name", 5L))), "themes"),
                T(WithA().Set("themes", L(new Obj().Set("id", "x").Set("bogus", 1L))), "themes"), T(WithA().Set("themes", L(1L)), "themes"), T(WithA().Set("themes", "x"), "themes"),
                T(WithA().Set("reference", L(0L, 10L)), "reference"), T(WithA().Set("reference", L(1920L)), "reference"), T(WithA().Set("reference", "x"), "reference"),
                T(WithA().Set("frames", 0L), "frames"), T(WithA().Set("frames", 61L), "frames"), T(WithA().Set("frames", "2"), "frames"),
                T(WithA().Set("backdrop", "#fff"), "backdrop"), T(WithA().Set("strict", 1L), "strict"),
                T(WithA().Set("stem", "a b"), "stem"), T(WithA().Set("stem", 4L), "stem"), T(WithA().Set("name", 5L), "name"), T(WithA().Set("engine", 5L), "engine"), T(WithA().Set("build", 5L), "build"),
                T(WithA().Set("signature", "a\nb"), "signature"), T(WithA().Set("signature", 5L), "signature"),
            };
            foreach (var item in cases) Assert.Equal(item.Item2, UiExport.Check(item.Item1, UiExport.Contrast, Opt));
            Func<long, long, Obj> size = (w, h) => new Obj().Set("width", w).Set("height", h);
            var layoutCases = new List<Tuple<Obj, string>>
            {
                T(WithA(), "resolutions"), T(WithA().Set("resolutions", L()), "resolutions"), T(WithA().Set("resolutions", L(size(0, 5))), "resolutions"), T(WithA().Set("resolutions", L(5L)), "resolutions"),
                T(WithA().Set("resolutions", L(size(5, 5).Set("x", 1L))), "resolutions"), T(WithA().Set("resolutions", L(size(5, 5), size(5, 5))), "resolutions"),
                T(WithA().Set("resolutions", L(size(100, 100).Set("safe_area", new Obj().Set("left", 100L)))), "resolutions"),
                T(WithA().Set("resolutions", L(size(100, 100))).Set("safe_area", new Obj().Set("left", 100L)), "safe_area"),
                T(WithA().Set("resolutions", L(size(100, 100))).Set("safe_area", new Obj().Set("left", -1L)), "safe_area"),
                T(WithA().Set("resolutions", L(size(100, 100))).Set("safe_area", new Obj().Set("middle", 1L)), "safe_area"),
                T(WithA().Set("resolutions", L(size(100, 100))).Set("safe_area", 5L), "safe_area"),
                T(WithA().Set("resolutions", L(size(100, 100))).Set("safe_area", new Obj().Set("left", "x")), "safe_area"),
                T(WithA().Set("resolutions", L(size(100, 100).Set("safe_area", 5L))), "resolutions"),
                T(WithA().Set("resolutions", L(size(100, 40000))), "resolutions"),
            };
            foreach (var item in layoutCases) Assert.Equal(item.Item2, UiExport.Check(item.Item1, UiExport.Layout, Opt));
            var good = new Obj().Set("screens", L(A().Set("scene", "res://x.tscn").Set("backdrop", "#102030"))).Set("themes", L(new Obj().Set("id", "dark").Set("name", "Dark").Set("theme", "res://t.tres")))
                .Set("reference", L(1920L, 1080L)).Set("frames", 2L).Set("strict", true).Set("stem", "ui").Set("name", "n").Set("engine", "e").Set("build", "b").Set("backdrop", "#000000");
            Assert.Equal("", UiExport.Check(good, UiExport.Contrast, Opt));
            Assert.Equal("", UiExport.Check(WithA().Set("resolutions", L(size(100, 100), size(200, 200).Set("safe_area", new Obj().Set("left", 5L)))).Set("safe_area", new Obj().Set("top", 5L)), UiExport.Layout, Opt));
            Assert.Equal("exporter.config_invalid", UiExport.BuildContrast(new Obj().Set("bogus", 1L), new ContrastShot[0], Opt).Problems[0]["code"]);
            Assert.Equal("resolutions", UiExport.BuildLayout(WithA(), new LayoutShot[0], Opt).Problems[0]["key"]);
            var defaults = new UiOptions();
            Assert.Equal("", UiExport.Check(WithA().Set("screens", L(A().Set("scene", "Assets/a.unity"))), UiExport.Contrast, defaults));
        }

        [Fact]
        public void Contrast_one_file_per_theme_named_by_the_theme_with_labels_cleaned()
        {
            var config = new Obj().Set("screens", L(new Obj().Set("id", "menu"))).Set("themes", L(new Obj().Set("id", "dark").Set("name", "Dark\u0007 theme"), new Obj().Set("id", "bright")))
                .Set("engine", "godot 4.8 stable").Set("build", "\u0001");
            var shots = new[] { new ContrastShot { Theme = "dark", Screen = "menu", Nodes = Menu() }, new ContrastShot { Theme = "bright", Screen = "menu", Nodes = Menu() } };
            var built = UiExport.BuildContrast(config, shots, Opt);
            Assert.True(built.Ok, string.Join(",", built.Problems.Select(p => Text.Str(p["code"]))));
            Assert.Equal(new[] { "ui-dark", "ui-bright" }, built.Files.Select(f => f.Stem));
            Assert.True(Deep.Equal(new Obj().Set("name", "Dark theme").Set("engine", "godot 4.8 stable"), built.Files[0].Model["export"]));
            Assert.True(Deep.Equal(new Obj().Set("name", "bright").Set("engine", "godot 4.8 stable"), built.Files[1].Model["export"]));
            Assert.Equal(Exporter.Signature(), built.Files[0].Model["x-exporter"]);
            Assert.Equal(2L, built.Summary["files"]);
            var bare = UiExport.BuildContrast(ContrastConfig(), new[] { new ContrastShot { Screen = "menu", Nodes = Menu() } }, Opt);
            Assert.Equal(new[] { "screens" }, bare.Files[0].Model.Keys);
        }

        private static List<Node> Exempts(int count)
        {
            var nodes = new List<Node>();
            for (var i = 0; i < count; i++) nodes.Add(N("M/E" + i, PanelClasses, n => n.Marks = new Obj().Set("contrast", "exempt")));
            return nodes;
        }

        [Fact]
        public void Contrast_a_screen_over_the_element_cap_and_a_split_over_four_files()
        {
            var big = Exempts(3000);
            var one = UiExport.BuildContrast(new Obj().Set("screens", L(A(), new Obj().Set("id", "b"))).Set("signature", ""),
                new[] { new ContrastShot { Screen = "a", Nodes = big }, new ContrastShot { Screen = "b", Nodes = big } }, Opt);
            Assert.True(one.Ok);
            Assert.Equal(new[] { 2, 1, 1 }, new[] { one.Files.Count, ((List<object>)one.Files[0].Model["screens"]).Count, ((List<object>)one.Files[1].Model["screens"]).Count });
            var shots = new List<ContrastShot>();
            foreach (var theme in new[] { "x", "y", "z" })
            {
                shots.Add(new ContrastShot { Theme = theme, Screen = "a", Nodes = big });
                shots.Add(new ContrastShot { Theme = theme, Screen = "b", Nodes = big });
            }
            var many = UiExport.BuildContrast(new Obj().Set("screens", L(A(), new Obj().Set("id", "b"))).Set("themes", L(new Obj().Set("id", "x"), new Obj().Set("id", "y"), new Obj().Set("id", "z"))).Set("signature", ""), shots, Opt);
            Assert.False(many.Ok);
            Assert.True(Deep.Equal(new List<object> { Problem("exporter.limit_exports").Set("count", 6L).Set("limit", 4L) }, new List<object>(many.Problems)));
            var refused = UiExport.BuildContrast(new Obj().Set("screens", L(A())).Set("signature", ""), new[] { new ContrastShot { Screen = "a", Nodes = Exempts(5001) } }, Opt);
            Assert.True(Deep.Equal(Problem("exporter.limit_elements").Set("screen", "a").Set("count", 5001L).Set("limit", 5000L), refused.Problems[0]));
        }

        private static LayoutShot Shot(string screen, int width, int height, List<Node> nodes, List<Node> next = null)
        {
            return new LayoutShot { Screen = screen, Width = width, Height = height, Nodes = nodes, Next = next ?? new List<Node>() };
        }

        [Fact]
        public void Layout_one_layout_per_screen_and_resolution_with_the_safe_area_from_insets()
        {
            Func<long, long, Obj> size = (w, h) => new Obj().Set("width", w).Set("height", h);
            var sizes = new[] { size(1920, 1080), size(3440, 1440).Set("safe_area", new Obj().Set("left", 120L).Set("right", 120L)), size(800, 600).Set("safe_area", new Obj()) };
            var config = new Obj().Set("screens", L(new Obj().Set("id", "inv"))).Set("resolutions", new List<object>(sizes)).Set("safe_area", new Obj().Set("top", 10L)).Set("name", "Inventory").Set("signature", "");
            var shots = new[] { Shot("inv", 1920, 1080, Inventory()), Shot("inv", 3440, 1440, Inventory()), Shot("inv", 800, 600, Inventory()) };
            var built = UiExport.BuildLayout(config, shots, Opt);
            Assert.True(built.Ok, string.Join(",", built.Problems.Select(p => Text.Str(p["code"]))));
            var layouts = (List<object>)built.Files[0].Model["layouts"];
            Assert.True(Deep.Equal(Box(0, 10, 1920, 1070), ((Obj)layouts[0])["safeArea"]));
            Assert.True(Deep.Equal(Box(120, 0, 3200, 1440), ((Obj)layouts[1])["safeArea"]));
            Assert.False(((Obj)layouts[2]).Has("safeArea"));
            Assert.True(Deep.Equal(new Obj().Set("name", "Inventory"), built.Files[0].Model["export"]));
            Assert.Equal("ui", built.Files[0].Stem);
        }

        [Fact]
        public void Layout_limits_per_layout_and_a_split_by_the_export_caps()
        {
            Func<int, List<Node>> thousand = n => Enumerable.Range(0, n).Select(i => N("E" + i, new[] { "Label", "Control" })).ToList();
            Func<int, List<object>> sizes = n => Enumerable.Range(0, n).Select(i => (object)new Obj().Set("width", 1000L + i).Set("height", 600L)).ToList();
            var shots = Enumerable.Range(0, 11).Select(i => Shot("a", 1000 + i, 600, thousand(1000))).ToList();
            var split = UiExport.BuildLayout(new Obj().Set("screens", L(A())).Set("resolutions", sizes(11)).Set("signature", ""), shots, Opt);
            Assert.True(split.Ok);
            Assert.Equal(new[] { 2, 10, 1 }, new[] { split.Files.Count, ((List<object>)split.Files[0].Model["layouts"]).Count, ((List<object>)split.Files[1].Model["layouts"]).Count });
            var one = L(new Obj().Set("width", 640L).Set("height", 360L));
            var refused = UiExport.BuildLayout(new Obj().Set("screens", L(A())).Set("resolutions", one).Set("signature", ""), new[] { Shot("a", 640, 360, thousand(1001)) }, Opt);
            Assert.True(Deep.Equal(Problem("exporter.limit_elements").Set("screen", "a 640x360").Set("count", 1001L).Set("limit", 1000L), refused.Problems[0]));
            var buttons = Enumerable.Range(0, 257).Select(i => N("B" + i, Button)).ToList();
            var many = UiExport.BuildLayout(new Obj().Set("screens", L(A())).Set("resolutions", one).Set("signature", ""), new[] { Shot("a", 640, 360, buttons) }, Opt);
            Assert.True(Deep.Equal(Problem("exporter.limit_interactive").Set("screen", "a 640x360").Set("count", 257L).Set("limit", 256L), many.Problems[0]));
            var five = UiExport.BuildLayout(new Obj().Set("screens", L(A())).Set("resolutions", sizes(41)).Set("signature", ""), Enumerable.Range(0, 41).Select(i => Shot("a", 1000 + i, 600, thousand(1000))).ToList(), Opt);
            Assert.True(Deep.Equal(new List<object> { Problem("exporter.limit_exports").Set("count", 5L).Set("limit", 4L) }, new List<object>(five.Problems)));
        }

        [Fact]
        public void Layout_a_deep_parent_chain_is_the_validators_to_refuse()
        {
            var nodes = new List<Node>();
            for (var i = 0; i < 18; i++) nodes.Add(N("N" + i, new[] { "Panel", "Control" }, n => { n.Parent = nodes.Count - 1; n.Clips = true; }));
            var built = UiExport.BuildLayout(LayoutConfig(), new[] { Shot("inv", 1920, 1080, nodes) }, Opt);
            Assert.False(built.Ok);
            Assert.Equal("exporter.model_invalid", built.Problems[0]["code"]);
            Assert.Equal("too_deep", built.Problems[0]["problem"]);
        }

        [Fact]
        public void Layout_a_moving_layout_is_said_and_strict_refuses_it()
        {
            var second = Inventory();
            second[2].Box = new[] { 380, 150, 401, 48 };
            var shots = new[] { Shot("inv", 1920, 1080, Inventory(), second) };
            var built = UiExport.BuildLayout(LayoutConfig(), shots, Opt);
            Assert.True(built.Ok);
            Assert.Equal(1, built.Notes.Count(n => (string)n["code"] == "exporter.layout_unstable"));
            var strict = UiExport.BuildLayout(LayoutConfig().Set("strict", true), shots, Opt);
            Assert.False(strict.Ok);
            Assert.True(Deep.Equal(new List<object> { Problem("exporter.strict_failed").Set("count", 1L) }, new List<object>(strict.Problems)));
            Assert.Empty(strict.Files);
        }

        [Fact]
        public void Strict_refuses_any_omission_but_not_an_assumption()
        {
            var config = ContrastConfig();
            var shots = new[] { new ContrastShot { Screen = "menu", Nodes = Menu() } };
            Assert.True(UiExport.BuildContrast(config, shots, Opt).Ok);
            config.Set("strict", true);
            Assert.True(UiExport.BuildContrast(config, shots, Opt).Ok);
            var nodes = Menu();
            nodes.Add(N("Menu/Img", new[] { "TextureRect", "Control" }));
            var withImage = new[] { new ContrastShot { Screen = "menu", Nodes = nodes } };
            var refused = UiExport.BuildContrast(config, withImage, Opt);
            Assert.False(refused.Ok);
            Assert.True(Deep.Equal(new List<object> { Problem("exporter.strict_failed").Set("count", 1L) }, new List<object>(refused.Problems)));
            Assert.Empty(refused.Files);
            config.Remove("strict");
            Assert.True(UiExport.BuildContrast(config, withImage, Opt).Ok);
        }

        [Fact]
        public void Strict_refuses_a_background_that_is_unknown_and_an_element_that_is_unresolved()
        {
            var config = ContrastConfig().Set("strict", true);
            var unknownBackground = new List<Node> { Panel("M/P", -1, new[] { 32, 32, 32, 0 }), Label("M/P/T", 0, White) };
            var refused = UiExport.BuildContrast(config, new[] { new ContrastShot { Screen = "menu", Nodes = unknownBackground } }, Opt);
            Assert.False(refused.Ok);
            Assert.True(Deep.Equal(new List<object> { Problem("exporter.strict_failed").Set("count", 1L) }, new List<object>(refused.Problems)));
            Assert.Equal("exporter.background_unknown", refused.Notes[0]["code"]);
            Assert.True(UiExport.BuildContrast(ContrastConfig(), new[] { new ContrastShot { Screen = "menu", Nodes = unknownBackground } }, Opt).Ok);
            var noSize = Menu();
            noSize[1].Text.Size = 0;
            var unresolved = UiExport.BuildContrast(config, new[] { new ContrastShot { Screen = "menu", Nodes = noSize } }, Opt);
            Assert.False(unresolved.Ok);
            Assert.Equal("exporter.element_unresolved", unresolved.Notes.Select(x => (string)x["code"]).First(c => c != "exporter.element_assumed"));
            Assert.True(Deep.Equal(new List<object> { Problem("exporter.strict_failed").Set("count", 1L) }, new List<object>(unresolved.Problems)));
            var farAway = new List<Node> { N("A", Button, nd => nd.Box = new[] { 2000000, 0, 10, 10 }) };
            var layout = UiExport.BuildLayout(LayoutConfig().Set("strict", true), new[] { Shot("inv", 1920, 1080, farAway) }, Opt);
            Assert.False(layout.Ok);
            Assert.Equal(1L, layout.Problems[0]["count"]);
        }

        [Theory]
        [InlineData(1)]
        [InlineData(127)]
        [InlineData(204)]
        [InlineData(254)]
        public void Compositing_equals_an_independent_integer_computation_at_this_alpha(int alpha)
        {
            foreach (var f in new[] { 0, 1, 64, 127, 128, 200, 254, 255 })
            {
                foreach (var b in new[] { 0, 1, 64, 127, 128, 200, 254, 255 })
                {
                    // Independent of Colour.Over: the same rule spelled with a remainder, floor((a*f + (255-a)*b + 127) / 255).
                    long numerator = (long)alpha * f + (long)(255 - alpha) * b + 127;
                    long expected = numerator / 255;
                    if (numerator % 255 < 0) expected--;
                    Assert.Equal((int)expected, Colour.Over(new[] { f, f, f, alpha }, new[] { b, b, b })[1]);
                    Assert.Equal((int)Math.Floor(numerator / 255.0), Colour.Over(new[] { f, 0, 0, alpha }, new[] { b, 0, 0 })[0]);
                }
            }
            // A flattened translucent layer over an opaque one is the same computation.
            var flat = Background.Resolve(new[] { Flat(100, 100, 100, alpha), Flat(40, 40, 40, 255) }, null);
            Assert.Equal((int)((alpha * 100L + (255 - alpha) * 40L + 127) / 255), flat.Rgb[0]);
        }

        [Fact]
        public void Write_writes_every_file_or_none_and_never_overwrites()
        {
            var folder = Env.Scratch("ui-write");
            var built = UiExport.BuildContrast(new Obj().Set("screens", L(new Obj().Set("id", "menu"))).Set("themes", L(new Obj().Set("id", "dark"), new Obj().Set("id", "bright"))).Set("signature", ""),
                new[] { new ContrastShot { Theme = "dark", Screen = "menu", Nodes = Menu() }, new ContrastShot { Theme = "bright", Screen = "menu", Nodes = Menu() } }, Opt);
            var written = UiExport.Write(built, folder);
            Assert.True(written.Ok);
            Assert.Equal(new[] { "ui-bright-001.ui-contrast.json", "ui-dark-001.ui-contrast.json" }, FileNames(folder));
            Assert.True(UiExport.Write(built, folder).Ok);
            Assert.Equal(new[] { "ui-bright-001.ui-contrast.json", "ui-bright-002.ui-contrast.json", "ui-dark-001.ui-contrast.json", "ui-dark-002.ui-contrast.json" }, FileNames(folder));
            var bad = new UiResult { Ok = true };
            bad.Files.Add(new UiFile { Id = "ui_contrast", Stem = "x", Model = new Obj().Set("screens", L()) });
            var refused = UiExport.Write(bad, folder);
            Assert.False(refused.Ok);
            Assert.Equal("exporter.model_invalid", refused.Problems[0]["code"]);
            Assert.Equal(4, FileNames(folder).Length);
            var notBuilt = new UiResult { Problems = new List<Obj> { Problem("x") } };
            Assert.Equal("x", UiExport.Write(notBuilt, folder).Problems[0]["code"]);
            var missing = UiExport.Write(built, Path.GetTempPath().Replace('\\', '/') + "shipcheck-none-e6");
            Assert.False(missing.Ok);
            Assert.Equal("exporter.destination_missing", missing.Problems[0]["code"]);
            var second = new UiResult { Ok = true };
            second.Files.Add(built.Files[0]);
            second.Files.Add(bad.Files[0]);
            var other = Env.Scratch("ui-write2");
            Assert.False(UiExport.Write(second, other).Ok);
            Assert.Empty(FileNames(other));
        }

        private static string[] FileNames(string folder)
        {
            var names = Directory.GetFiles(folder).Select(Path.GetFileName).ToArray();
            Array.Sort(names, StringComparer.Ordinal);
            return names;
        }

        [Fact]
        public void The_build_is_deterministic()
        {
            var shots = new[] { new ContrastShot { Screen = "menu", Nodes = Menu() } };
            var a = Exporter.Encode("ui_contrast", UiExport.BuildContrast(ContrastConfig(), shots, Opt).Files[0].Model);
            var b = Exporter.Encode("ui_contrast", UiExport.BuildContrast(ContrastConfig(), shots, Opt).Files[0].Model);
            Assert.True(a.Ok);
            Assert.Equal(a.Bytes, b.Bytes);
        }

        [Fact]
        public void The_problems_of_a_screen_stop_at_twenty()
        {
            var nodes = Enumerable.Range(0, 30).Select(i => Label("bad id " + i, -1, White)).ToList();
            Assert.Equal(20, Contrasted(nodes, new Ledger(), new[] { 0, 0, 0 }).Problems.Count);
            var buttons = Enumerable.Range(0, 30).Select(i => N("bad id " + i, Button)).ToList();
            Assert.Equal(20, Laid(buttons, new Ledger()).Problems.Count);
        }

        [Fact]
        public void More_than_twenty_problems_over_many_screens_are_cut_at_twenty()
        {
            var bad = Enumerable.Range(0, 30).Select(i => Label("bad id " + i, -1, White)).ToList();
            var built = UiExport.BuildContrast(new Obj().Set("screens", L(A(), new Obj().Set("id", "b"))).Set("signature", ""), new[] { new ContrastShot { Screen = "a", Nodes = bad }, new ContrastShot { Screen = "b", Nodes = bad } }, Opt);
            Assert.False(built.Ok);
            Assert.Equal(20, built.Problems.Count);
        }

        // ------------------------------------------------------------------------------------------------ the section 8.2 samples

        private static Obj Json(string path) { return (Obj)Vectors.LoadJson(path); }

        /// <summary>The node records that give `screen` of a sample contrast export: a flat panel of the element's `bg` behind a text or a component (the fill of the component is its `fg`), a plain node for an exempt one.</summary>
        private static List<Node> ContrastRecords(Obj screen)
        {
            var nodes = new List<Node>();
            foreach (Obj element in (List<object>)screen["elements"])
            {
                var marks = new Obj().Set("contrast", element["kind"]);
                var id = (string)element["id"];
                if ((string)element["kind"] == "exempt")
                {
                    nodes.Add(N(id, Plain, n => n.Marks = marks));
                    continue;
                }
                nodes.Add(Panel(id + "/behind", -1, Colour.Parse(element["bg"])));
                var parent = nodes.Count - 1;
                if ((string)element["kind"] == "text")
                {
                    nodes.Add(N(id, new[] { "Label", "Control" }, n =>
                    {
                        n.Parent = parent;
                        n.Marks = marks;
                        n.Text = new TextInfo { Fg = Colour.Parse(element["fg"]), Size = (int)Check.N(element["sizePx"]), Weight = element.Has("weight") ? (int)Check.N(element["weight"]) : 400 };
                    }));
                }
                else
                {
                    nodes.Add(Panel(id, parent, Colour.Parse(element["fg"]), n => n.Marks = marks));
                }
            }
            return nodes;
        }

        [Theory]
        [InlineData("complete")]
        [InlineData("broken")]
        public void The_section_8_2_contrast_samples_rebuilt_from_records_equal_the_vectors_byte_for_byte(string profile)
        {
            var path = Env.Conformance + "/ui-contrast/" + profile + ".expected.json";
            var expected = Json(path);
            var screens = new List<object>();
            var shots = new List<ContrastShot>();
            foreach (Obj screen in (List<object>)expected["screens"])
            {
                screens.Add(new Obj().Set("id", screen["id"]));
                shots.Add(new ContrastShot { Theme = "sample", Screen = (string)screen["id"], Nodes = ContrastRecords(screen) });
            }
            var config = new Obj().Set("screens", screens).Set("themes", L(new Obj().Set("id", "sample").Set("name", ((Obj)expected["export"])["name"]))).Set("signature", "");
            var built = UiExport.BuildContrast(config, shots, Opt);
            Assert.True(built.Ok, string.Join(",", built.Problems.Select(p => Text.Str(p["code"]))));
            Assert.Single(built.Files);
            Assert.Equal(File.ReadAllBytes(path), Exporter.Encode("ui_contrast", built.Files[0].Model).Bytes);
        }

        /// <summary>The node records of one layout of a sample: marks give the kind and the flag, the box is the sample's.</summary>
        private static List<Node> LayoutRecords(Obj layout)
        {
            var nodes = new List<Node>();
            var index = new Dictionary<string, int>();
            foreach (Obj element in (List<object>)layout["elements"])
            {
                var marks = new Obj().Set("layout", element["kind"]).Set("interactive", element["interactive"]);
                if (element.Has("scrolls") && (bool)element["scrolls"]) marks.Set("scrolls", true);
                var box = new[] { (int)Check.N(element["x"]), (int)Check.N(element["y"]), (int)Check.N(element["w"]), (int)Check.N(element["h"]) };
                if (element.Has("clip"))
                {
                    var clip = (Obj)element["clip"];
                    Assert.Equal(box, new[] { (int)Check.N(clip["x"]), (int)Check.N(clip["y"]), (int)Check.N(clip["w"]), (int)Check.N(clip["h"]) });
                }
                var parent = element.Has("parent") ? index[(string)element["parent"]] : -1;
                nodes.Add(N((string)element["id"], Plain, n =>
                {
                    n.Parent = parent;
                    n.Box = box;
                    n.Z = element.Has("z") ? (int)Check.N(element["z"]) : 0;
                    n.Marks = marks;
                    n.Clips = element.Has("clip");
                    if (element.Has("textOverflow")) n.Overflow = new Overflow { Lines = (bool)element["textOverflow"] ? 2 : 1, Visible = 1, Trims = false, Wraps = true, TextW = 10, BoxW = 20 };
                }));
                index[(string)element["id"]] = nodes.Count - 1;
            }
            return nodes;
        }

        [Theory]
        [InlineData("complete")]
        [InlineData("broken")]
        public void The_section_8_2_layout_samples_rebuilt_from_records_equal_the_vectors_byte_for_byte(string profile)
        {
            var path = Env.Conformance + "/layout-stress/" + profile + ".expected.json";
            var expected = Json(path);
            var layouts = new List<object>();
            foreach (Obj layout in (List<object>)expected["layouts"])
            {
                var viewport = (Obj)layout["viewport"];
                var size = new Obj().Set("width", viewport["width"]).Set("height", viewport["height"]);
                if (layout.Has("safeArea"))
                {
                    var area = (Obj)layout["safeArea"];
                    size.Set("safe_area", new Obj().Set("left", area["x"]).Set("top", area["y"])
                        .Set("right", Check.N(viewport["width"]) - Check.N(area["x"]) - Check.N(area["w"])).Set("bottom", Check.N(viewport["height"]) - Check.N(area["y"]) - Check.N(area["h"])));
                }
                var config = new Obj().Set("screens", L(new Obj().Set("id", layout["screen"]))).Set("resolutions", L(size)).Set("name", ((Obj)expected["export"])["name"]).Set("signature", "");
                var shot = Shot((string)layout["screen"], (int)Check.N(viewport["width"]), (int)Check.N(viewport["height"]), LayoutRecords(layout));
                var built = UiExport.BuildLayout(config, new[] { shot }, Opt);
                Assert.True(built.Ok, string.Join(",", built.Problems.Select(p => Text.Str(p["code"]))));
                layouts.Add(((List<object>)built.Files[0].Model["layouts"])[0]);
            }
            var model = new Obj().Set("export", new Obj().Set("name", ((Obj)expected["export"])["name"])).Set("layouts", layouts);
            Assert.Equal(File.ReadAllBytes(path), Exporter.Encode("layout_stress", model).Bytes);
        }
    }
}
