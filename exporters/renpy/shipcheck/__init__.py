"""ShipCheck exporter for Ren'Py (docs/exporters.md 14): unzip this folder into a project's `game/` folder.

`core/` is pure Python (no `renpy` import, no engine type): the model, the validators, the canonical writers of the seven
formats, the file sink and the manifest walk. The glue that reads Ren'Py data lives beside it and is outside the
coverage gate. Nothing here opens a network connection or starts a process."""
