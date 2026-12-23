extends "res://tests/case.gd"
## The engine-free core of the UI exports (core/ui, E6): colours, backgrounds, marks and the class table, the
## contrast and layout builders and the config, split and strict rules, driven with synthetic node records
## (tests/support/ui_fixture.gd). The real engine, scenes and the files are in test_e6_acceptance.gd.

const Background = preload("res://addons/shipcheck/core/ui/background.gd")
const Classify = preload("res://addons/shipcheck/core/ui/classify.gd")
const Colour = preload("res://addons/shipcheck/core/ui/colour.gd")
const Contrast = preload("res://addons/shipcheck/core/ui/contrast.gd")
const Export = preload("res://addons/shipcheck/core/ui/export.gd")
const Exporter = preload("res://addons/shipcheck/core/exporter.gd")
const Fixture = preload("res://tests/support/ui_fixture.gd")
const Layout = preload("res://addons/shipcheck/core/ui/layout.gd")
const Ledger = preload("res://addons/shipcheck/core/ui/ledger.gd")

const BUTTON = ["Button", "BaseButton", "Control", "CanvasItem", "Node", "Object"]
const PANEL = ["Panel", "Control", "CanvasItem", "Node", "Object"]
const PLAIN = ["Control", "CanvasItem", "Node", "Object"]
const WHITE = [255, 255, 255, 255]


func _codes(ledger) -> Array:
	var codes := []
	for note in ledger.all():
		codes.append([note["code"], note["count"]])
	return codes


## The elements of one contrast screen, with its ledger.
func _names(folder: String) -> Array:
	return names(folder)


func _contrast(nodes: Array, backdrop: Array = []) -> Dictionary:
	var ledger := Ledger.new()
	var built := Contrast.screen(nodes, backdrop, ledger)
	built["ledger"] = ledger
	return built


func _layout(nodes: Array) -> Dictionary:
	var ledger := Ledger.new()
	var built := Layout.screen(nodes, ledger)
	built["ledger"] = ledger
	return built


# --- colours ---------------------------------------------------------------------------------------------------

func test_colour_channels_round_to_nearest_and_a_half_rounds_up() -> void:
	equal(Colour.channel(0.0), 0, "zero")
	equal(Colour.channel(1.0), 255, "one")
	equal(Colour.channel(0.5), 128, "127.5 rounds up")
	equal(Colour.channel(0.1), 26, "25.5 rounds up")
	equal(Colour.channel(1.5), 255, "clamped above")
	equal(Colour.channel(-0.2), 0, "clamped below")
	equal(Colour.pack(1.0, 0.0, 0.5, 0.6), [255, 0, 128, 153], "four channels")


func test_colour_tint_scales_each_channel_with_rounding() -> void:
	equal(Colour.scale(255, 255), 255, "full")
	equal(Colour.scale(200, 128), 100, "100.88 rounds down by 127/255 rule")
	equal(Colour.scale(255, 0), 0, "zero")
	equal(Colour.tint([255, 128, 0, 200], WHITE), [255, 128, 0, 200], "a white tint changes nothing")
	equal(Colour.tint([200, 200, 200, 255], [128, 128, 128, 128]), [100, 100, 100, 128], "a grey tint")


func test_colour_over_is_the_composite_of_the_format() -> void:
	equal(Colour.over([255, 0, 0, 128], [0, 0, 255]), [128, 0, 127], "docs/ui-contrast.md 4.2: floor((a*f + (255-a)*b + 127) / 255)")
	equal(Colour.over([10, 20, 30, 255], [1, 2, 3]), [10, 20, 30], "opaque")
	equal(Colour.over([10, 20, 30, 0], [1, 2, 3]), [1, 2, 3], "transparent")


func test_colour_hex_and_parse_round_trip_and_refuse_other_texts() -> void:
	equal(Colour.hex([255, 0, 16, 255]), "#ff0010", "opaque is six digits")
	equal(Colour.hex([255, 0, 16, 128]), "#ff001080", "alpha is two more, lower case")
	equal(Colour.parse("#FF0010"), [255, 0, 16, 255], "upper case reads")
	equal(Colour.parse("#ff001080"), [255, 0, 16, 128], "with alpha")
	for bad in ["#fff", "red", "#ff00101", "ff0010", "#gg0010", ""]:
		equal(Colour.parse(bad), [], "refused: " + bad)
	equal(Colour.parse(5), [], "not a string")


# --- backgrounds -----------------------------------------------------------------------------------------------

func _flat(rgba: Array) -> Dictionary:
	return {"state": "flat", "rgba": rgba}


func test_background_the_first_opaque_flat_layer_is_the_colour() -> void:
	equal(Background.resolve([_flat([48, 48, 48, 255]), _flat([1, 2, 3, 255])], []), {"ok": true, "rgb": [48, 48, 48]}, "nearest")
	equal(Background.resolve([{"state": "none", "rgba": [0, 0, 0, 0]}, _flat([10, 10, 10, 0]), _flat([5, 6, 7, 255])], []), {"ok": true, "rgb": [5, 6, 7]}, "none and alpha 0 draw nothing")


func test_background_translucent_layers_are_flattened_farthest_first() -> void:
	var button := _flat([26, 26, 26, 153])
	equal(Background.resolve([button, _flat([32, 32, 32, 255])], [])["rgb"], [28, 28, 28], "a translucent button over an opaque panel")
	var two := Background.resolve([_flat([255, 0, 0, 128]), _flat([0, 255, 0, 128]), _flat([0, 0, 255, 255])], [])
	equal(two["rgb"], Colour.over([255, 0, 0, 128], Colour.over([0, 255, 0, 128], [0, 0, 255])), "the farther one first")
	equal(Background.resolve([button], [32, 32, 32])["rgb"], [28, 28, 28], "over the declared backdrop")


func test_background_an_unknown_layer_or_no_opaque_layer_is_not_guessed() -> void:
	equal(Background.resolve([{"state": "unknown", "rgba": [0, 0, 0, 0]}, _flat([1, 1, 1, 255])], [9, 9, 9]), {"ok": false, "reason": "unknown_layer"}, "an image in front")
	equal(Background.resolve([_flat([26, 26, 26, 153])], []), {"ok": false, "reason": "no_opaque_layer"}, "only translucent")
	equal(Background.resolve([], []), {"ok": false, "reason": "no_opaque_layer"}, "nothing")
	equal(Background.resolve([_flat([1, 1, 1, 255]), {"state": "unknown", "rgba": [0, 0, 0, 0]}], [])["ok"], true, "an unknown layer behind an opaque one does not matter")


# --- marks and the class table ---------------------------------------------------------------------------------

func test_the_class_table_decides_by_the_most_specific_listed_class() -> void:
	equal(Classify.lookup(Classify.CONTRAST_CLASSES, ["CheckBox", "Button", "BaseButton", "Control"]), "text", "a CheckBox is a Button")
	equal(Classify.lookup(Classify.CONTRAST_CLASSES, ["TextureButton", "BaseButton", "Control"]), "unmarked", "a TextureButton has no text")
	equal(Classify.lookup(Classify.CONTRAST_CLASSES, ["VBoxContainer", "BoxContainer", "Container", "Control"]), "structure", "a container")
	equal(Classify.lookup(Classify.CONTRAST_CLASSES, ["Control", "CanvasItem"]), "structure", "a plain Control")
	equal(Classify.lookup(Classify.CONTRAST_CLASSES, ["TextureRect", "Control", "CanvasItem"]), "unmarked", "a class the table will not decide")
	equal(Classify.lookup(Classify.LAYOUT_CLASSES, ["ScrollContainer", "Container", "Control"]), "container", "the scroll container is listed before Container")


func test_marks_are_checked_for_type_and_value() -> void:
	var keys := ["contrast", "layout", "interactive", "scrolls", "fg", "bg", "weight", "id", "skip", "decor"]
	var cases := [
		[{"contrast": "text"}, ""], [{"contrast": "button"}, "contrast"], [{"contrast": 3}, "contrast"],
		[{"layout": "decor"}, ""], [{"layout": "exempt"}, "layout"],
		[{"fg": "#11223344"}, ""], [{"fg": "red"}, "fg"], [{"bg": "#112233"}, ""], [{"bg": "#11223380"}, "bg"], [{"bg": "#112233ff"}, ""],
		[{"weight": 700}, ""], [{"weight": 0}, "weight"], [{"weight": 1001}, "weight"], [{"weight": 700.5}, "weight"],
		[{"interactive": true}, ""], [{"interactive": "yes"}, "interactive"],
		[{"interactive": true, "layout": "decor"}, "interactive"], [{"interactive": true, "decor": true}, "interactive"], [{"interactive": false, "layout": "decor"}, ""],
		[{"skip": 1}, "skip"], [{"scrolls": true, "decor": false}, ""], [{"id": 5}, "id"],
	]
	for item in cases:
		equal(Classify.bad_mark(Fixture.node("A", PLAIN, {"marks": item[0]}), keys), item[1], str(item[0]))


func test_element_ids_are_refused_never_rewritten() -> void:
	equal(Classify.element_id(Fixture.node("Menu/Play", PLAIN)), {"id": "Menu/Play"}, "the path")
	equal(Classify.element_id(Fixture.node("Menu/Play", PLAIN, {"marks": {"id": "PlayButton"}})), {"id": "PlayButton"}, "the mark")
	var long_path := "Menu/" + rep("x", 60)
	equal(Classify.element_id(Fixture.node(long_path, PLAIN))["problem"], {"code": "exporter.id_too_long", "path": long_path, "length": 65, "limit": 64}, "65 characters")
	equal(Classify.element_id(Fixture.node("a" + rep("b", 63), PLAIN)), {"id": "a" + rep("b", 63)}, "64 characters is the limit")
	equal(Classify.element_id(Fixture.node("Menu/Play Now", PLAIN))["problem"], {"code": "exporter.id_invalid", "path": "Menu/Play Now"}, "a space")
	equal(Classify.element_id(Fixture.node("Menu/Plaç", PLAIN))["problem"]["code"], "exporter.id_invalid", "a non ASCII name")
	equal(Classify.element_id(Fixture.node("_a", PLAIN))["problem"]["code"], "exporter.id_invalid", "must start with a letter or digit")


func test_contrast_kinds_from_marks_and_the_table() -> void:
	var label := Fixture.label("L", -1, WHITE)
	equal(Classify.contrast(label), {"state": "export", "kind": "text", "assumed": true}, "a label with text")
	label["marks"] = {"contrast": "component"}
	equal(Classify.contrast(label), {"state": "export", "kind": "component", "assumed": false}, "a mark wins")
	label["marks"] = {"decor": true}
	equal(Classify.contrast(label), {"state": "export", "kind": "exempt", "assumed": false}, "decor is exempt")
	var button := Fixture.node("B", BUTTON, {"text": {"fg": WHITE, "size": 16, "weight": 400}, "disabled": true})
	equal(Classify.contrast(button), {"state": "export", "kind": "exempt", "assumed": true}, "a disabled control is exempt, said as assumed")
	equal(Classify.contrast(Fixture.node("B", BUTTON)), {"state": "unmarked"}, "a button with no text is not decided")
	equal(Classify.contrast(Fixture.panel("P", -1, WHITE)), {"state": "structure"}, "a panel is structure")
	equal(Classify.contrast(Fixture.node("C", PLAIN)), {"state": "structure"}, "a plain Control")
	equal(Classify.contrast(Fixture.node("I", ["TextureRect", "Control"])), {"state": "unmarked"}, "an image is not decided")


func test_layout_kinds_and_interactive_from_marks_and_the_table() -> void:
	var button := Fixture.node("B", BUTTON)
	equal(Classify.layout(button), {"state": "export", "kind": "button", "interactive": true, "assumed": true}, "a button is interactive")
	button["disabled"] = true
	equal(Classify.layout(button)["interactive"], false, "a disabled one is not")
	button["marks"] = {"layout": "button", "interactive": true}
	equal(Classify.layout(button), {"state": "export", "kind": "button", "interactive": true, "assumed": false}, "fully declared")
	equal(Classify.layout(Fixture.node("D", PANEL, {"marks": {"decor": true}})), {"state": "export", "kind": "decor", "interactive": false, "assumed": false}, "decor")
	equal(Classify.layout(Fixture.node("T", ["Label", "Control"]))["kind"], "text", "a label")
	equal(Classify.layout(Fixture.node("T", ["TextureRect", "Control"]))["kind"], "image", "an image")
	equal(Classify.layout(Fixture.node("S", ["ScrollContainer", "Container", "Control"]))["kind"], "container", "a scroll container")
	equal(Classify.layout(Fixture.node("P", PANEL)), {"state": "structure"}, "a panel that does not clip")
	equal(Classify.layout(Fixture.node("P", PANEL, {"clips": true})), {"state": "export", "kind": "container", "interactive": false, "assumed": true}, "a clip is never lost")
	equal(Classify.layout(Fixture.node("R", ["Range", "Control"])), {"state": "unmarked"}, "a class not decided")
	equal(Classify.layout(Fixture.node("R", ["Range", "Control"], {"marks": {"layout": "button"}})), {"state": "unmarked"}, "a kind with no interactive anywhere is not guessed")
	equal(Classify.layout(Fixture.node("R", ["Range", "Control"], {"marks": {"layout": "button", "interactive": true}}))["interactive"], true, "declared")
	equal(Classify.layout(Fixture.node("L", ["Label", "Control"], {"marks": {"layout": "button"}})), {"state": "unmarked"}, "a label marked button: interactive is not the table's to say")
	equal(Classify.layout(Fixture.node("Q", PANEL, {"marks": {"layout": "container"}})), {"state": "export", "kind": "container", "interactive": false, "assumed": true}, "a panel marked container")


# --- the contrast builder --------------------------------------------------------------------------------------

func _menu() -> Array:
	return [
		Fixture.panel("Menu/P", -1, [48, 48, 48, 255]),
		Fixture.label("Menu/P/T", 0, [255, 255, 255, 255], {"text": {"fg": [255, 255, 255, 255], "size": 32, "weight": 700}}),
	]


func test_contrast_a_text_on_a_panel_has_the_resolved_colours_and_size() -> void:
	var built := _contrast(_menu())
	equal(built["elements"], [{"id": "Menu/P/T", "kind": "text", "fg": "#ffffff", "bg": "#303030", "sizePx": 32, "weight": 700}], "the element")
	equal(built["counts"]["structure"], 1, "the panel is structure")
	equal(_codes(built["ledger"]), [["exporter.element_assumed", 1]], "the class table said")


func test_contrast_weight_400_is_left_out_and_a_mark_overrides_the_engine() -> void:
	var nodes := _menu()
	nodes[1]["text"]["weight"] = 400
	equal(_contrast(nodes)["elements"][0].has("weight"), false, "the default is not written")
	nodes[1]["marks"] = {"weight": 900}
	equal(_contrast(nodes)["elements"][0]["weight"], 900, "the mark")
	nodes[1]["marks"] = {"weight": 400}
	equal(_contrast(nodes)["elements"][0].has("weight"), false, "a declared 400 is the default too")


func test_contrast_tint_and_translucency_are_applied_in_integers() -> void:
	var nodes := _menu()
	nodes[1]["text"]["fg"] = [255, 255, 255, 204]
	nodes[1]["tint"] = [128, 128, 128, 255]
	nodes[0]["layer"]["rgba"] = [200, 200, 200, 255]
	nodes[0]["tint"] = [128, 128, 128, 255]
	var element: Dictionary = _contrast(nodes)["elements"][0]
	equal(element["fg"], "#808080cc", "the text colour times its tint, the alpha kept")
	equal(element["bg"], "#646464", "the fill times the tint of its own node")
	nodes[1]["self_tint"] = [255, 255, 255, 128]
	equal(_contrast(nodes)["elements"][0]["fg"], "#80808066", "self_modulate scales the node's own drawing")


func test_contrast_marks_declare_the_colours_and_win() -> void:
	var nodes := _menu()
	nodes[1]["marks"] = {"fg": "#11223380", "bg": "#445566"}
	var element: Dictionary = _contrast(nodes)["elements"][0]
	equal([element["fg"], element["bg"]], ["#11223380", "#445566"], "declared, as given")
	nodes = [Fixture.node("Menu/X", PLAIN, {"marks": {"contrast": "text", "fg": "#112233", "bg": "#445566"}, "text": {"fg": WHITE, "size": 20, "weight": 400}})]
	equal(_contrast(nodes)["elements"][0]["bg"], "#445566", "a declared background needs no layer")


func test_contrast_a_translucent_button_is_flattened_over_the_panel_and_the_backdrop() -> void:
	var nodes := [
		Fixture.panel("M/P", -1, [32, 32, 32, 255]),
		Fixture.node("M/P/B", BUTTON, {"parent": 0, "layer": {"state": "flat", "rgba": [26, 26, 26, 153]}, "text": {"fg": [223, 223, 223, 255], "size": 16, "weight": 400}}),
	]
	equal(_contrast(nodes)["elements"][0]["bg"], "#1c1c1c", "over the panel")
	nodes[0]["layer"]["rgba"] = [32, 32, 32, 0]
	var without := _contrast(nodes)
	equal(without["elements"], [], "no colour behind: the element is left out")
	equal(_codes(without["ledger"]), [["exporter.background_unknown", 1]], "and counted")
	equal(without["ledger"].all()[0]["reason"], "no_opaque_layer", "with the reason")
	equal(_contrast(nodes, [32, 32, 32])["elements"][0]["bg"], "#1c1c1c", "the declared backdrop is the colour behind")


func test_contrast_an_image_behind_the_text_makes_the_background_unknown() -> void:
	var nodes := [Fixture.node("M/Img", ["TextureRect", "Control"], {"layer": {"state": "unknown", "rgba": [0, 0, 0, 0]}}), Fixture.label("M/Img/T", 0, WHITE)]
	var built := _contrast(nodes, [1, 2, 3])
	equal(built["elements"], [], "never guessed, even with a backdrop")
	equal(built["ledger"].all()[1]["reason"], "unknown_layer", "the reason")
	equal(built["counts"]["omitted"], 2, "the image and the text on it are counted as omitted")


func test_contrast_a_component_takes_its_own_fill_and_the_colour_behind() -> void:
	var nodes := [
		Fixture.panel("M/P", -1, [32, 32, 32, 255]),
		Fixture.panel("M/P/Border", 0, [224, 224, 224, 255], {"marks": {"contrast": "component"}}),
	]
	equal(_contrast(nodes)["elements"], [{"id": "M/P/Border", "kind": "component", "fg": "#e0e0e0", "bg": "#202020"}], "fill over the parent")
	nodes[1]["layer"] = {"state": "none", "rgba": [0, 0, 0, 0]}
	var none := _contrast(nodes)
	equal(none["elements"], [], "no fill and no mark: nothing to say")
	equal(none["ledger"].all()[0]["reason"], "foreground", "counted")
	nodes[1]["marks"]["fg"] = "#ff0000"
	equal(_contrast(nodes)["elements"][0]["fg"], "#ff0000", "declared")


func test_contrast_exempt_is_id_and_kind_only() -> void:
	var nodes := [Fixture.node("M/Old", PANEL, {"marks": {"contrast": "exempt"}})]
	equal(_contrast(nodes)["elements"], [{"id": "M/Old", "kind": "exempt"}], "not judged, nothing else")


func test_contrast_hidden_skipped_and_empty_nodes_are_left_out_without_a_code() -> void:
	var nodes := [
		Fixture.label("A", -1, WHITE, {"visible": false}),
		Fixture.label("B", -1, WHITE, {"tint": [255, 255, 255, 0]}),
		Fixture.label("C", -1, WHITE, {"self_tint": [255, 255, 255, 0]}),
		Fixture.label("D", -1, WHITE, {"box": [0, 0, 0, 20]}),
		Fixture.label("E", -1, WHITE, {"marks": {"skip": true}}),
		Fixture.label("F", 4, WHITE),
		Fixture.label("G", -1, WHITE, {"text": {"fg": [255, 255, 255, 0], "size": 16, "weight": 400}}),
	]
	var built := _contrast(nodes, [0, 0, 0])
	equal(built["elements"], [], "nothing is written")
	equal([built["counts"]["hidden"], built["counts"]["skipped"], built["counts"]["omitted"]], [4, 2, 1], "hidden 4, skipped 2 (a mark and its child), one with no visible colour")
	equal(_codes(built["ledger"]), [["exporter.element_unresolved", 1]], "only the one that the engine gave no usable colour for is said")


func test_contrast_unmarked_nodes_are_counted_by_class_and_never_written() -> void:
	var nodes := [Fixture.node("A", ["TextureRect", "Control"]), Fixture.node("B", ["TextureRect", "Control"]), Fixture.node("C", ["RichTextLabel", "Control"])]
	var built := _contrast(nodes)
	equal(built["elements"], [], "none written as exempt")
	equal(_codes(built["ledger"]), [["exporter.element_unmarked", 2], ["exporter.element_unmarked", 1]], "two classes")
	equal(built["ledger"].all()[0]["element"], "A", "the first of its class")
	equal(built["counts"]["omitted"], 3, "counted")


func test_contrast_a_size_outside_the_format_is_refused_not_clamped() -> void:
	for size in [0, 1001]:
		var nodes := _menu()
		nodes[1]["text"]["size"] = size
		var built := _contrast(nodes)
		equal(built["elements"], [], "size %d" % size)
		equal(built["ledger"].all()[0]["reason"], "size", "the reason")
	var declared := [Fixture.node("X", PLAIN, {"marks": {"contrast": "text", "fg": "#ffffff", "bg": "#000000"}})]
	equal(_contrast(declared)["ledger"].all()[0]["reason"], "size", "a text with no size from the engine")


func test_contrast_wrong_marks_and_ids_refuse_the_export() -> void:
	var nodes := _menu()
	nodes[1]["marks"] = {"contrast": "bogus"}
	equal(_contrast(nodes)["problems"], [{"code": "exporter.mark_invalid", "path": "Menu/P/T", "key": "contrast"}], "a wrong mark")
	nodes = _menu()
	nodes[1]["path"] = "Menu/" + rep("n", 70)
	equal(_contrast(nodes)["problems"][0]["code"], "exporter.id_too_long", "a long id")
	nodes[1]["path"] = "Menu/a b"
	equal(_contrast(nodes)["problems"][0]["code"], "exporter.id_invalid", "a bad id")


# --- the layout builder ----------------------------------------------------------------------------------------

func _inventory() -> Array:
	return [
		Fixture.node("Inv/Panel", PANEL, {"clips": true, "box": [360, 140, 1200, 800]}),
		Fixture.node("Inv/Panel/Col", ["VBoxContainer", "BoxContainer", "Container", "Control"], {"parent": 0, "box": [360, 140, 1200, 800]}),
		Fixture.node("Inv/Panel/Col/Title", ["Label", "Control", "CanvasItem"], {"parent": 1, "box": [380, 150, 400, 48]}),
		Fixture.node("Inv/Panel/Col/Use", BUTTON, {"parent": 1, "box": [1360, 860, 180, 56], "z": 1}),
	]


func test_layout_boxes_parents_clips_and_z_follow_the_records() -> void:
	var built := _layout(_inventory())
	equal(built["elements"], [
		{"id": "Inv/Panel", "kind": "container", "interactive": false, "x": 360, "y": 140, "w": 1200, "h": 800, "clip": {"x": 360, "y": 140, "w": 1200, "h": 800}},
		{"id": "Inv/Panel/Col/Title", "kind": "text", "interactive": false, "x": 380, "y": 150, "w": 400, "h": 48, "parent": "Inv/Panel"},
		{"id": "Inv/Panel/Col/Use", "kind": "button", "interactive": true, "x": 1360, "y": 860, "w": 180, "h": 56, "z": 1, "parent": "Inv/Panel"},
	], "the parent of an exported node is the nearest exported ancestor (the unexported column is skipped)")
	equal(built["interactive"], 1, "one interactive")
	equal(built["counts"]["structure"], 1, "the column")


func test_layout_scroll_containers_scroll_and_a_scrolls_mark_needs_a_clip() -> void:
	var nodes := [Fixture.node("S", ["ScrollContainer", "Container", "Control"], {"clips": true, "box": [64, 120, 320, 240]})]
	equal(_layout(nodes)["elements"][0]["scrolls"], true, "a scroll container that clips scrolls")
	nodes[0]["clips"] = false
	var loose: Dictionary = _layout(nodes)["elements"][0]
	equal([loose.has("scrolls"), loose.has("clip")], [false, false], "one that does not clip has neither (what the engine says)")
	nodes = [Fixture.node("C", PANEL, {"marks": {"layout": "container", "scrolls": true}, "clips": true})]
	equal(_layout(nodes)["elements"][0]["scrolls"], true, "a carousel declared by a mark")
	nodes[0]["clips"] = false
	equal(_layout(nodes)["problems"], [{"code": "exporter.mark_invalid", "path": "C", "key": "scrolls"}], "a scrolls mark without a clip is refused")


func test_layout_text_overflow_is_the_engines_report_only() -> void:
	var cut := {"lines": 3, "visible": 1, "trims": false, "wraps": true, "text_w": 90, "box_w": 100}
	var wide := {"lines": 1, "visible": 1, "trims": true, "wraps": false, "text_w": 471, "box_w": 100}
	var fits := {"lines": 1, "visible": 1, "trims": true, "wraps": false, "text_w": 100, "box_w": 100}
	var plain := {"lines": 1, "visible": 1, "trims": false, "wraps": false, "text_w": 471, "box_w": 100}
	equal([Layout.overflows(cut), Layout.overflows(wide), Layout.overflows(fits), Layout.overflows(plain)], [true, true, false, false], "lines cut, trimmed and too wide, exactly fits, a label that grows (never clipped)")
	var nodes := [Fixture.node("A", ["Label", "Control"], {"overflow": cut}), Fixture.node("B", ["Label", "Control"], {"overflow": fits}), Fixture.node("C", BUTTON, {"overflow": cut})]
	var built: Array = _layout(nodes)["elements"]
	equal([built[0].get("textOverflow"), built[1].get("textOverflow"), built[2].has("textOverflow")], [true, false, false], "the report is written true or false for a text, and only a text kind can carry it")


func test_layout_unstable_names_the_boxes_that_moved_between_two_frames() -> void:
	var first := _inventory()
	var second := _inventory()
	equal(Layout.unstable(first, second), [], "equal walks")
	second[2]["box"] = [380, 150, 401, 48]
	second[3]["z"] = 2
	equal(Layout.unstable(first, second), ["Inv/Panel/Col/Title", "Inv/Panel/Col/Use"], "a box and a draw order")
	equal(Layout.unstable(first, first.slice(0, 2)), ["Inv/Panel/Col/Use"], "a node that exists in one walk only")
	equal(Layout.unstable(first.slice(0, 1), first), ["Inv/Panel/Col/Title", "Inv/Panel/Col/Use"], "or the other")


func test_layout_nodes_the_format_would_refuse_are_counted_not_clamped() -> void:
	var nodes := [Fixture.node("A", BUTTON, {"box": [2000000, 0, 10, 10]}), Fixture.node("B", BUTTON, {"box": [0, 0, 10, 10], "z": 2000000}), Fixture.node("C", BUTTON, {"box": [-1000000, 0, 1000000, 10]})]
	var built := _layout(nodes)
	equal(built["elements"].size(), 1, "the one in range is written")
	var unresolved := []
	for code in _codes(built["ledger"]):
		if code[0] == "exporter.element_unresolved":
			unresolved.append(code)
	equal(unresolved, [["exporter.element_unresolved", 2]], "two are counted")


func test_layout_hidden_skipped_and_unmarked_follow_the_contrast_rules() -> void:
	var nodes := [
		Fixture.node("A", BUTTON, {"visible": false}), Fixture.node("B", BUTTON, {"marks": {"skip": true}}), Fixture.node("C", BUTTON, {"parent": 1}),
		Fixture.node("D", ["Range", "Control"]), Fixture.node("E", BUTTON, {"box": [0, 0, 5, 0]}), Fixture.node("F", BUTTON, {"marks": {"layout": "bogus"}}),
	]
	var built := _layout(nodes)
	equal(built["elements"], [], "nothing")
	equal([built["counts"]["hidden"], built["counts"]["skipped"], built["counts"]["omitted"]], [2, 2, 1], "counted")
	equal(built["problems"], [{"code": "exporter.mark_invalid", "path": "F", "key": "layout"}], "a wrong mark")
	equal(_codes(built["ledger"]), [["exporter.element_unmarked", 1]], "one class said")


func test_layout_ids_are_refused_and_the_assumed_values_are_said() -> void:
	var built := _layout([Fixture.node("a b", BUTTON)])
	equal(built["problems"][0]["code"], "exporter.id_invalid", "refused")
	built = _layout([Fixture.node("Ok", BUTTON), Fixture.node("Ok2", BUTTON)])
	equal(_codes(built["ledger"]), [["exporter.element_assumed", 2]], "one entry counts both")
	equal(built["ledger"].all()[0]["kind"], "button", "and names what was assumed")


# --- the config, the build and the write -----------------------------------------------------------------------

func _contrast_config() -> Dictionary:
	return {"screens": [{"id": "menu"}], "signature": ""}


func _layout_config() -> Dictionary:
	return {"screens": [{"id": "inv"}], "resolutions": [{"width": 1920, "height": 1080}], "signature": ""}


func test_config_every_wrong_member_is_named() -> void:
	var cases := [
		[{"bogus": 1}, "bogus"], [{}, "screens"], [{"screens": []}, "screens"], [{"screens": [{"id": "a b"}]}, "screens"],
		[{"screens": [{"id": "a"}, {"id": "a"}]}, "screens"], [{"screens": [{"id": "a", "scene": "/abs/x.tscn"}]}, "screens"],
		[{"screens": [{"id": "a", "scene": "res://../x.tscn"}]}, "screens"], [{"screens": [{"id": "a", "scene": "res://x.txt"}]}, "screens"],
		[{"screens": [{"id": "a", "backdrop": "#11223380"}]}, "screens"], [{"screens": [{"id": "a", "extra": 1}]}, "screens"], [{"screens": ["a"]}, "screens"],
		[{"screens": [{"id": "a"}], "themes": []}, "themes"], [{"screens": [{"id": "a"}], "themes": [{"id": "x y"}]}, "themes"],
		[{"screens": [{"id": "a"}], "themes": [{"id": "x"}, {"id": "x"}]}, "themes"], [{"screens": [{"id": "a"}], "themes": [{"id": "x", "theme": "res://t.txt"}]}, "themes"],
		[{"screens": [{"id": "a"}], "themes": [{"id": "x", "name": 5}]}, "themes"], [{"screens": [{"id": "a"}], "themes": [{"id": "x", "bogus": 1}]}, "themes"],
		[{"screens": [{"id": "a"}], "themes": [1]}, "themes"],
		[{"screens": [{"id": "a"}], "reference": [0, 10]}, "reference"], [{"screens": [{"id": "a"}], "reference": [1920]}, "reference"],
		[{"screens": [{"id": "a"}], "frames": 0}, "frames"], [{"screens": [{"id": "a"}], "frames": 61}, "frames"], [{"screens": [{"id": "a"}], "frames": "2"}, "frames"],
		[{"screens": [{"id": "a"}], "backdrop": "#fff"}, "backdrop"], [{"screens": [{"id": "a"}], "strict": 1}, "strict"],
		[{"screens": [{"id": "a"}], "stem": "a b"}, "stem"], [{"screens": [{"id": "a"}], "name": 5}, "name"], [{"screens": [{"id": "a"}], "signature": "a\nb"}, "signature"],
		[{"screens": [{"id": "a"}], "signature": 5}, "signature"],
	]
	for item in cases:
		equal(Export.check(item[0], Export.CONTRAST), item[1], "contrast " + str(item[0]))
	var layout_cases := [
		[{"screens": [{"id": "a"}]}, "resolutions"], [{"screens": [{"id": "a"}], "resolutions": []}, "resolutions"],
		[{"screens": [{"id": "a"}], "resolutions": [{"width": 0, "height": 5}]}, "resolutions"], [{"screens": [{"id": "a"}], "resolutions": [5]}, "resolutions"],
		[{"screens": [{"id": "a"}], "resolutions": [{"width": 5, "height": 5, "x": 1}]}, "resolutions"],
		[{"screens": [{"id": "a"}], "resolutions": [{"width": 5, "height": 5}, {"width": 5, "height": 5}]}, "resolutions"],
		[{"screens": [{"id": "a"}], "resolutions": [{"width": 100, "height": 100, "safe_area": {"left": 100}}]}, "resolutions"],
		[{"screens": [{"id": "a"}], "resolutions": [{"width": 100, "height": 100}], "safe_area": {"left": 100}}, "safe_area"],
		[{"screens": [{"id": "a"}], "resolutions": [{"width": 100, "height": 100}], "safe_area": {"left": -1}}, "safe_area"],
		[{"screens": [{"id": "a"}], "resolutions": [{"width": 100, "height": 100}], "safe_area": {"middle": 1}}, "safe_area"],
		[{"screens": [{"id": "a"}], "resolutions": [{"width": 100, "height": 100}], "safe_area": 5}, "safe_area"],
	]
	for item in layout_cases:
		equal(Export.check(item[0], Export.LAYOUT), item[1], "layout " + str(item[0]))
	equal(Export.check({"screens": [{"id": "a", "scene": "res://x.tscn", "backdrop": "#102030"}], "themes": [{"id": "dark", "name": "Dark", "theme": "res://t.tres"}], "reference": [1920, 1080], "frames": 2, "strict": true, "stem": "ui", "name": "n", "engine": "e", "build": "b", "backdrop": "#000000"}, Export.CONTRAST), "", "a complete good config")
	equal(Export.contrast({"bogus": 1}, [])["problems"], [{"code": "exporter.config_invalid", "key": "bogus"}], "the builder refuses a bad config first")
	equal(Export.layout({"screens": [{"id": "a"}]}, [])["problems"], [{"code": "exporter.config_invalid", "key": "resolutions"}], "also the layout")


func test_contrast_one_file_per_theme_named_by_the_theme_with_labels_cleaned() -> void:
	var config := {"screens": [{"id": "menu"}], "themes": [{"id": "dark", "name": "Dark" + char(7) + " theme"}, {"id": "bright"}], "engine": "godot 3.6 stable", "build": char(1)}
	var shots := [{"theme": "dark", "screen": "menu", "nodes": _menu()}, {"theme": "bright", "screen": "menu", "nodes": _menu()}]
	var built := Export.contrast(config, shots)
	equal(built["ok"], true, "built: " + str(built["problems"]))
	equal([built["files"][0]["stem"], built["files"][1]["stem"]], ["ui-dark", "ui-bright"], "the stems")
	equal(built["files"][0]["model"]["export"], {"name": "Dark theme", "engine": "godot 3.6 stable"}, "control characters removed, an empty build left out")
	equal(built["files"][1]["model"]["export"], {"name": "bright", "engine": "godot 3.6 stable"}, "the id is the name by default")
	equal(built["files"][0]["model"]["x-exporter"], Exporter.signature(), "signed by default")
	equal(built["summary"]["files"], 2, "the summary")
	var bare := Export.contrast({"screens": [{"id": "menu"}], "signature": ""}, [{"theme": "default", "screen": "menu", "nodes": _menu()}])
	equal(bare["files"][0]["model"].keys(), ["screens"], "no signature and no label: nothing else")


func test_contrast_a_screen_over_the_element_cap_and_a_split_over_four_files() -> void:
	var big := []
	for i in 3000:
		big.append(Fixture.node("M/E%d" % i, PANEL, {"marks": {"contrast": "exempt"}}))
	var one := Export.contrast({"screens": [{"id": "a"}, {"id": "b"}], "signature": ""}, [{"theme": "default", "screen": "a", "nodes": big}, {"theme": "default", "screen": "b", "nodes": big}])
	equal(one["ok"], true, "two screens of 3000: " + str(one["problems"]))
	equal([one["files"].size(), one["files"][0]["model"]["screens"].size(), one["files"][1]["model"]["screens"].size()], [2, 1, 1], "split at the 5000 element cap, by screen")
	var many := Export.contrast({"screens": [{"id": "a"}, {"id": "b"}], "themes": [{"id": "x"}, {"id": "y"}, {"id": "z"}], "signature": ""},
			[{"theme": "x", "screen": "a", "nodes": big}, {"theme": "x", "screen": "b", "nodes": big}, {"theme": "y", "screen": "a", "nodes": big}, {"theme": "y", "screen": "b", "nodes": big}, {"theme": "z", "screen": "a", "nodes": big}, {"theme": "z", "screen": "b", "nodes": big}])
	equal(many["ok"], false, "six files are more than four")
	equal(many["problems"], [{"code": "exporter.limit_exports", "count": 6, "limit": 4}], "said")
	var over := []
	for i in 5001:
		over.append(Fixture.node("M/E%d" % i, PANEL, {"marks": {"contrast": "exempt"}}))
	var refused := Export.contrast({"screens": [{"id": "a"}], "signature": ""}, [{"theme": "default", "screen": "a", "nodes": over}])
	equal(refused["problems"][0], {"code": "exporter.limit_elements", "screen": "a", "count": 5001, "limit": 5000}, "one screen over the cap")


func test_layout_one_layout_per_screen_and_resolution_with_the_safe_area_from_insets() -> void:
	var config := {"screens": [{"id": "inv"}], "resolutions": [{"width": 1920, "height": 1080}, {"width": 3440, "height": 1440, "safe_area": {"left": 120, "right": 120}}, {"width": 800, "height": 600, "safe_area": {}}],
			"safe_area": {"top": 10}, "name": "Inventory", "signature": ""}
	var shots := []
	for size in config["resolutions"]:
		shots.append({"screen": "inv", "width": size["width"], "height": size["height"], "nodes": _inventory(), "next": []})
	var built := Export.layout(config, shots)
	equal(built["ok"], true, "built: " + str(built["problems"]))
	var layouts: Array = built["files"][0]["model"]["layouts"]
	equal(layouts[0]["safeArea"], {"x": 0, "y": 10, "w": 1920, "h": 1070}, "the global insets")
	equal(layouts[1]["safeArea"], {"x": 120, "y": 0, "w": 3200, "h": 1440}, "its own insets replace them")
	equal(layouts[2].has("safeArea"), false, "no inset, no safe area")
	equal(built["files"][0]["model"]["export"], {"name": "Inventory"}, "the label")
	equal(built["files"][0]["stem"], "ui", "the stem")


func test_layout_limits_per_layout_and_a_split_by_the_export_caps() -> void:
	var thousand := []
	for i in 1000:
		thousand.append(Fixture.node("E%d" % i, ["Label", "Control"]))
	var sizes := []
	var shots := []
	for i in 11:
		sizes.append({"width": 1000 + i, "height": 600})
		shots.append({"screen": "a", "width": 1000 + i, "height": 600, "nodes": thousand, "next": []})
	var split := Export.layout({"screens": [{"id": "a"}], "resolutions": sizes, "signature": ""}, shots)
	equal(split["ok"], true, "11 layouts of 1000: " + str(split["problems"]))
	equal([split["files"].size(), split["files"][0]["model"]["layouts"].size(), split["files"][1]["model"]["layouts"].size()], [2, 10, 1], "split at 10000 elements")
	var over := thousand.duplicate()
	over.append(Fixture.node("E1000", ["Label", "Control"]))
	var refused := Export.layout({"screens": [{"id": "a"}], "resolutions": [{"width": 640, "height": 360}], "signature": ""}, [{"screen": "a", "width": 640, "height": 360, "nodes": over, "next": []}])
	equal(refused["problems"], [{"code": "exporter.limit_elements", "screen": "a 640x360", "count": 1001, "limit": 1000}], "1001 elements in one layout")
	var buttons := []
	for i in 257:
		buttons.append(Fixture.node("B%d" % i, BUTTON))
	var many := Export.layout({"screens": [{"id": "a"}], "resolutions": [{"width": 640, "height": 360}], "signature": ""}, [{"screen": "a", "width": 640, "height": 360, "nodes": buttons, "next": []}])
	equal(many["problems"], [{"code": "exporter.limit_interactive", "screen": "a 640x360", "count": 257, "limit": 256}], "257 interactive")
	var five := []
	var five_sizes := []
	for i in 41:
		five_sizes.append({"width": 1000 + i, "height": 600})
		five.append({"screen": "a", "width": 1000 + i, "height": 600, "nodes": thousand, "next": []})
	var files := Export.layout({"screens": [{"id": "a"}], "resolutions": five_sizes, "signature": ""}, five)
	equal(files["problems"], [{"code": "exporter.limit_exports", "count": 5, "limit": 4}], "41 layouts of 1000 are five files of at most 10000 elements")


func test_layout_a_deep_parent_chain_is_the_validators_to_refuse() -> void:
	var nodes := []
	for i in 18:
		nodes.append(Fixture.node("N%d" % i, ["Panel", "Control"], {"parent": i - 1, "clips": true}))
	var built := Export.layout(_layout_config(), [{"screen": "inv", "width": 1920, "height": 1080, "nodes": nodes, "next": []}])
	equal(built["ok"], false, "17 ancestors")
	equal(built["problems"][0]["code"], "exporter.model_invalid", "the E1 validator says so")
	equal(built["problems"][0]["problem"], "too_deep", "too deep")


func test_layout_a_moving_layout_is_said_and_strict_refuses_it() -> void:
	var first := _inventory()
	var second := _inventory()
	second[2]["box"] = [380, 150, 401, 48]
	var shots := [{"screen": "inv", "width": 1920, "height": 1080, "nodes": first, "next": second}]
	var built := Export.layout(_layout_config(), shots)
	equal(built["ok"], true, "said, still written")
	var unstable := 0
	for note in built["notes"]:
		unstable += 1 if note["code"] == "exporter.layout_unstable" else 0
	equal(unstable, 1, "the note")
	var config := _layout_config()
	config["strict"] = true
	var strict := Export.layout(config, shots)
	equal(strict["ok"], false, "strict refuses")
	equal(strict["problems"], [{"code": "exporter.strict_failed", "count": 1}], "with the count")
	equal(strict["files"], [], "and no file")


func test_strict_refuses_any_omission_but_not_an_assumption() -> void:
	var config := _contrast_config()
	var shots := [{"theme": "default", "screen": "menu", "nodes": _menu()}]
	equal(Export.contrast(config, shots)["ok"], true, "assumed values only: written")
	config["strict"] = true
	equal(Export.contrast(config, shots)["ok"], true, "strict allows what the class table assumed")
	var nodes := _menu()
	nodes.append(Fixture.node("Menu/Img", ["TextureRect", "Control"]))
	var refused := Export.contrast(config, [{"theme": "default", "screen": "menu", "nodes": nodes}])
	equal(refused["ok"], false, "an unmarked node")
	equal(refused["problems"], [{"code": "exporter.strict_failed", "count": 1}], "counted")
	equal(refused["files"], [], "no file")
	config.erase("strict")
	equal(Export.contrast(config, [{"theme": "default", "screen": "menu", "nodes": nodes}])["ok"], true, "not strict: written, the omission is only said")


func test_write_writes_every_file_or_none_and_never_overwrites() -> void:
	var folder := scratch("e6-write")
	var built := Export.contrast({"screens": [{"id": "menu"}], "themes": [{"id": "dark"}, {"id": "bright"}], "signature": ""}, [{"theme": "dark", "screen": "menu", "nodes": _menu()}, {"theme": "bright", "screen": "menu", "nodes": _menu()}])
	var written := Export.write(built, folder)
	equal(written["ok"], true, "written: " + str(written["problems"]))
	equal(_names(folder), ["ui-bright-001.ui-contrast.json", "ui-dark-001.ui-contrast.json"], "named by the theme")
	var again := Export.write(built, folder)
	equal(_names(folder), ["ui-bright-001.ui-contrast.json", "ui-bright-002.ui-contrast.json", "ui-dark-001.ui-contrast.json", "ui-dark-002.ui-contrast.json"], "the next counter, nothing overwritten")
	check(again["ok"], "second run ok")
	var bad := {"ok": true, "files": [{"id": "ui_contrast", "stem": "x", "model": {"screens": []}}], "notes": [], "summary": {}}
	var refused := Export.write(bad, folder)
	equal(refused["ok"], false, "a model the validator refuses")
	equal(refused["problems"][0]["code"], "exporter.model_invalid", "its problems")
	equal(_names(folder).size(), 4, "nothing written")
	var not_built := Export.write({"ok": false, "files": [], "problems": [{"code": "x"}], "notes": [], "summary": {}}, folder)
	equal(not_built["problems"], [{"code": "x"}], "a failed build passes its problems on")
	var missing := Export.write(built, "/tmp/shipcheck-tests/none-e6")
	equal(missing["ok"], false, "a folder that does not exist")
	equal(missing["problems"][0]["code"], "exporter.destination_missing", "said")


func test_the_build_is_deterministic() -> void:
	var shots := [{"theme": "default", "screen": "menu", "nodes": _menu()}]
	var a := Exporter.encode("ui_contrast", Export.contrast(_contrast_config(), shots)["files"][0]["model"])
	var b := Exporter.encode("ui_contrast", Export.contrast(_contrast_config(), shots)["files"][0]["model"])
	equal(a["bytes"], b["bytes"], "the same records give the same bytes")
	check(a["ok"] and a["bytes"].size() > 0, "and they are valid")


func test_the_problems_of_a_screen_stop_at_twenty() -> void:
	var nodes := []
	for i in 30:
		nodes.append(Fixture.label("bad id %d" % i, -1, WHITE))
	equal(_contrast(nodes, [0, 0, 0])["problems"].size(), 20, "contrast stops reading at twenty")
	var buttons := []
	for i in 30:
		buttons.append(Fixture.node("bad id %d" % i, BUTTON))
	equal(_layout(buttons)["problems"].size(), 20, "layout stress too")
