extends Resource
## The sound table of a game, as a Godot `Resource` the developer fills in the editor and saves as a `.tres`
## (docs/exporters.md 3.6). It is engine-native configuration, not a ShipCheck format: the exporter reads it at
## the start of a capture (the setting `shipcheck/audio/table`, or the option `audio.table`) and writes the
## catalogue of the log from it. The developer declares everything; the exporter classifies nothing.
##
## `cues`: one Dictionary per sound, with the members of the format's catalogue (docs/audio-cues.md 3.1):
## `id`, `role` (`gameplay` or `flavor`, no default), `alternatives` (visual ids, possibly empty),
## and optionally `directional` (bool) and `windowMs` (int, 1 to 10000).
## `visuals`: the ids of the visual events that may be an alternative.

@export var cues: Array[Dictionary] = []
@export var visuals: PackedStringArray = PackedStringArray()
