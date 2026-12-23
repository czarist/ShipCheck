extends Resource
## The cue catalogue of the audio capture as a resource the developer edits in the inspector (docs/exporters.md 3.6):
## the same members as the setting `shipcheck/audio/cues`, one Dictionary per cue ({id, role, alternatives,
## directional?, windowMs?}) and the visual ids. Nothing is inferred from the project's audio buses or players.

export(Array) var cues = []
export(PoolStringArray) var visuals = PoolStringArray()
