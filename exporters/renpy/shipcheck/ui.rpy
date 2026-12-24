## The UI export of the ShipCheck exporter (docs/exporters.md 14.6): `renpy.sh <project> test shipcheck_export_ui`, run by the
## developer's CI under a display (Xvfb). It shows each screen the game declared in `shipcheck.settings.ui_screens`, lets one
## interaction pass, walks it and writes the UI contrast file into the output folder (`out_dir`, never inside `game/`). The
## logic is in `shipcheck/ui.py` and `core/ui/`; this file is glue, outside the coverage gate, and `lint` and `compile` read it.
## A refusal (a wrong table, `ui_strict`, the release guard, an `internal_error`) ends the run with the exit status 1, so the developer's
## CI sees it: the label raises `SystemExit(1)` and the testcase asserts `succeeded()` too.
## It is excluded from distributions with the rest of the plugin (seam.rpy).

testcase shipcheck_export_ui:
    run Jump("shipcheck_export_ui")
    assert eval shipcheck.ui.succeeded() timeout 120

label shipcheck_export_ui:
    python:
        shipcheck.ui.run(lambda: renpy.pause(0.5, hard=True))
        if not shipcheck.ui.succeeded():
            raise SystemExit(1)
    $ renpy.pause(60, hard=True)
