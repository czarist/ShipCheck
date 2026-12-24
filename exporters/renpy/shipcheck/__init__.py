"""ShipCheck exporter for Ren'Py (docs/exporters.md 14): unzip this folder into a project's `game/` folder.

`core/` is pure Python (no `renpy` import, no engine type): the model, the validators, the canonical writers of the seven
formats, the file sink, the manifest walk and the capture logic. The glue that reads Ren'Py data lives beside it (`runtime`,
`host`, `settings` and `seam.rpy`) and is outside the coverage gate. Nothing here opens a network connection or starts a process.

The calls a game makes: `shipcheck.start(...)`, `stop()`, `cue(id, direction)`, `visual(id, direction)`, `counter(id, value)`,
`running()` and `sector(degrees)`. The UI export is the testcase `shipcheck_export_ui` (`ui.rpy`) and the manifest the command
`shipcheck_manifest --folder <dir>`."""

from .core.capture.direction import sector
from . import ui
from .runtime import counter, cue, running, start, stop, visual

__all__ = ["counter", "cue", "running", "sector", "start", "stop", "ui", "visual"]
