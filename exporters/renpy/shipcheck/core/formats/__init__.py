"""The seven formats an exporter writes (docs/exporters.md 1), each `formatVersion` 1: the id the plugin uses, the module that
validates and writes it, and the file name it gets. Six are series of files named `<stem>-<nnn><suffix>`; the manifest has
one fixed name inside the build folder. The twin of the Godot core's formats.gd."""

from . import audio_cues
from . import input_sequence
from . import layout_stress
from . import manifest
from . import performance_budget
from . import session_stability
from . import ui_contrast

Manifest = manifest
InputSequence = input_sequence
PerformanceBudget = performance_budget
AudioCues = audio_cues
UiContrast = ui_contrast
LayoutStress = layout_stress
SessionStability = session_stability

SCRIPTS = {
    "manifest": manifest,
    "input_sequence": input_sequence,
    "performance_budget": performance_budget,
    "audio_cues": audio_cues,
    "ui_contrast": ui_contrast,
    "layout_stress": layout_stress,
    "session_stability": session_stability,
}


def ids():
    return list(SCRIPTS.keys())


def script(id):
    """The module of a format id, or None when the id is not one of the seven."""
    return SCRIPTS.get(id)


def suffix(id):
    """The file name suffix of a series format; "" for the manifest, which has a fixed name."""
    if id == "manifest" or id not in SCRIPTS:
        return ""
    return SCRIPTS[id].SUFFIX
