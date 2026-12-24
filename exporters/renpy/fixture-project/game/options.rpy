## The Ren'Py fixture game of the ShipCheck exporter (E30, docs/exporters.md 14.9): a small visual novel with intentional defects.
## It holds no Ren'Py asset (the template game `the_question` is not copied): flat `Solid` fills, text only, and two silent sounds
## that tools/make_wav.py writes at run time. Its screens, its `say` and its `choice` screen included, are written by the lane.
## The exporter's output over it is `dist/fixture-renpy/` (`make -C exporters fixture-renpy`), the input of the round trip (X28).

define config.name = "Starfall fixture"
define build.name = "StarfallFixture"
define build.version = "0.3.1"

init -2 python:
    ## The virtual size: the only size a layout is made at (EX-53).
    config.screen_width = 1280
    config.screen_height = 720
    config.window_title = "Starfall fixture"
