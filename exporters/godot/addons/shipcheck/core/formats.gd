extends RefCounted
## The seven formats an exporter writes (docs/exporters.md 1), each `formatVersion` 1: the id the plugin
## uses, the script that validates and writes it, and the file name it gets. Six are series of files named
## `<stem>-<nnn><suffix>`; the manifest has one fixed name inside the build folder.

const Manifest = preload("res://addons/shipcheck/core/formats/manifest.gd")
const InputSequence = preload("res://addons/shipcheck/core/formats/input_sequence.gd")
const PerformanceBudget = preload("res://addons/shipcheck/core/formats/performance_budget.gd")
const AudioCues = preload("res://addons/shipcheck/core/formats/audio_cues.gd")
const UiContrast = preload("res://addons/shipcheck/core/formats/ui_contrast.gd")
const LayoutStress = preload("res://addons/shipcheck/core/formats/layout_stress.gd")
const SessionStability = preload("res://addons/shipcheck/core/formats/session_stability.gd")

const SCRIPTS := {
	"manifest": Manifest,
	"input_sequence": InputSequence,
	"performance_budget": PerformanceBudget,
	"audio_cues": AudioCues,
	"ui_contrast": UiContrast,
	"layout_stress": LayoutStress,
	"session_stability": SessionStability,
}


static func ids() -> Array:
	return SCRIPTS.keys()


## The script of a format id, or null when the id is not one of the seven.
static func script(id: String):
	return SCRIPTS.get(id)


## The file name suffix of a series format; "" for the manifest, which has a fixed name.
static func suffix(id: String) -> String:
	if id == "manifest" or not SCRIPTS.has(id):
		return ""
	return SCRIPTS[id].SUFFIX
