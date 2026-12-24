## The Ren'Py seam of the ShipCheck exporter (docs/exporters.md 14.3): thin glue that reads Ren'Py data into the core's plain
## model. This is the empty seam of E27: it only names the core, at a negative priority so that it runs before the game's own
## init blocks, and holds no state (state lives in module globals of `shipcheck`, never in the default store, which is saved
## and rolled back, 14.3; the import below goes to its own store, not the default one). The captures, the commands and the screen export come with E28 and E29. This file is outside the
## coverage gate; the engine's `lint` and `compile` check it (level 3).

init -100 python in shipcheck_seam:
    import shipcheck.core.exporter
