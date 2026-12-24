## The Ren'Py seam of the ShipCheck exporter (docs/exporters.md 14.3, 14.5): thin glue that wires the runtime to the engine's
## hooks. The logic is in `shipcheck/wire.py`, `runtime.py` and `core/`; state lives in module globals of `shipcheck.runtime`,
## never in the default store, which is saved in save files and reverted by rollback. The module also survives a reload of the
## script (Shift+R), whose init blocks run again, so everything below is safe to run twice. This file is outside the coverage
## gate; the engine's `lint` and `compile` check it (level 3) and the level 4 testcases run it.
##
## The first line excludes the plugin from distributions (docs/exporters.md 14.5, EX-48): remove it to keep the plugin in a
## build. A capture in a build still needs `shipcheck.settings.release_capture` set explicitly.

init -100 python:
    build.classify("game/shipcheck/**", None)

init 1000 python:
    import shipcheck.wire
    shipcheck.wire.install(config, renpy)
