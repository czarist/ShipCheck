## The UI export of the ShipCheck exporter (docs/exporters.md 14.6): `renpy.sh <project> test shipcheck_export_ui`, run by the
## developer's CI under a display (Xvfb). It shows each screen the game declared in `shipcheck.settings.ui_screens`, lets one
## interaction pass, walks it and writes the UI contrast file into the output folder (`out_dir`, never inside `game/`). The
## logic is in `shipcheck/ui.py` and `core/ui/`; this file is glue, outside the coverage gate, and `lint` and `compile` read it.
## A refusal (a wrong table, `ui_strict`, the release guard, an `internal_error`) ends the run with the exit status 1, so the developer's
## CI sees it: the label raises `SystemExit(1)` and the testcase asserts `succeeded()` too.
## It is excluded from distributions with the rest of the plugin (seam.rpy).

testcase shipcheck_export_ui:
    run Jump("shipcheck_export_ui")
    ## Waits for the end of the run, whatever it was, and then judges it: a screen that takes the game elsewhere ends the run at once
    ## (`exporter.screen_left`, E59) and must not leave the testcase waiting for its own limit.
    assert eval shipcheck.ui.finished() timeout 120
    assert eval shipcheck.ui.succeeded()

label shipcheck_export_ui:
    python:
        ## `modal=False`: a timed pause holds while a modal screen is shown (the template's `confirm` is one), so the one interaction
        ## that lets a screen settle never ended and the export hung (E32, R9).
        shipcheck.ui.run(lambda: renpy.pause(0.5, hard=True, modal=False))
        if not shipcheck.ui.succeeded():
            raise SystemExit(1)
    $ renpy.pause(60, hard=True, modal=False)
