## Level 4 of docs/exporters.md 14.3: the seam in the real engine (E28). One small project, driven by the environment of
## tools/run-engine-tests.sh: what each run does is named by L4_SCENARIO, the output folder by L4_OUT, the notes the game
## writes by L4_RESULT. No Ren'Py asset: the two sounds are written by tools/make_wav.py. The expectations are checked by
## tests/engine/check_level4.py, not here.

default l4_done = False

init python:
    import faulthandler
    import gc
    import os
    import time

    # E42: a run that hits its limit is sent SIGABRT by tools/xvfb-exec.sh first; with this on, Python writes the stack of every thread
    # to the engine's output (stderr, engine.log) before the process ends, so a hang names the call it stopped in.
    faulthandler.enable()

    import shipcheck.settings as shipcheck_settings

    shipcheck_settings.out_dir = os.environ.get("L4_OUT", "")
    shipcheck_settings.auto_start = os.environ.get("L4_AUTO") == "1"
    shipcheck_settings.release_capture = os.environ.get("L4_RELEASE") == "1"
    shipcheck_settings.name = "level4"
    shipcheck_settings.cues = [
        {"id": "door", "role": "gameplay", "alternatives": ["door_open"]},
        {"id": "step", "role": "flavor", "windowMs": 300, "alternatives": []},
        {"id": "alarm", "role": "gameplay", "alternatives": [], "directional": True},
    ]
    shipcheck_settings.visuals = ["door_open", "alarm_light"]
    shipcheck_settings.files = {"audio/a.wav": "door", "audio/b.wav": "step"}
    shipcheck_settings.counters = [
        {"id": "memory", "source": "memory_resident"},
        {"id": "objects", "source": "object_count"},
        {"id": "rollback", "kind": "other", "unit": "count"},
    ]
    shipcheck_settings.interval_ms = 100
    shipcheck_settings.ui_screens = [{"id": "hud", "screen": "l4_hud", "set": {"l4_label": "Ready"}}]
    shipcheck_settings.ui_marks = {"hud/state": {"weight": 300}}
    # E32: the SDK's own template screens (copied into the project at run time by tools/run-engine-tests.sh, never kept in the repository)
    if os.environ.get("L4_SCREENS") == "preferences":
        shipcheck_settings.ui_screens = [{"id": "preferences", "screen": "preferences"}]
        shipcheck_settings.ui_marks = {}
        if os.environ.get("L4_SKIP") == "1":
            # one mark on the scrolling list skips everything below it: the answer to a screen whose texts sit in a viewport (docs/exporters.md 14.6)
            shipcheck_settings.ui_marks = {"preferences/MultiBox.0/Window.1/MultiBox.1/Window.1/Side.0/Viewport.0": {"skip": True}}
    if os.environ.get("L4_SCREENS") == "confirm":
        shipcheck_settings.ui_screens = [{"id": "confirm", "screen": "confirm", "args": ["Are you sure you want to quit?", None, None]}]
        shipcheck_settings.ui_marks = {}
    # E59: screens that block, each followed by a good one
    if os.environ.get("L4_SCREENS") in ("blocked", "stuck", "left", "except", "finally", "raise", "hide", "hidestuck"):
        l4_bad = {"blocked": ["l4_newcontext", "l4_menu"], "stuck": ["l4_spin"], "left": ["l4_jump"], "except": ["l4_except"], "finally": ["l4_finally"], "raise": ["l4_nest"], "hide": ["l4_onshow", "l4_onhide"], "hidestuck": ["l4_hidespin"]}[os.environ["L4_SCREENS"]]
        shipcheck_settings.ui_screens = [{"id": name[3:], "screen": name} for name in l4_bad] + [{"id": "hud", "screen": "l4_hud", "set": {"l4_label": "Ready"}}]
        shipcheck_settings.ui_marks = {}
        shipcheck_settings.ui_screen_timeout = 3
    shipcheck_settings.ui_strict = os.environ.get("L4_STRICT") == "1"
    shipcheck_settings.ui_safe_area = {"left": 16, "top": 9, "right": 16, "bottom": 9}
    if os.environ.get("L4_SIZE"):
        config.screen_width, config.screen_height = [int(part) for part in os.environ["L4_SIZE"].split("x")]
    shipcheck_settings.manifest = {"build": {"name": "Level4", "version": "1.0", "platform": "linux-x64"},
                                   "rules": [{"match": "game/audio", "group": "audio"}]}
    if os.environ.get("L4_DEV") == "0":
        config.developer = False

    def l4_note(text):
        with open(os.environ["L4_RESULT"], "a") as stream:
            stream.write(text + "\n")

    def l4_objects_cost():
        started = time.perf_counter()
        for _ in range(20):
            len(gc.get_objects())
        return int((time.perf_counter() - started) * 1000 / 20 * 1000)  # microseconds per call

label start:
    $ l4_note("start label")
    $ scenario = os.environ.get("L4_SCENARIO", "")
    if scenario == "audio":
        jump l4_audio
    if scenario == "reload":
        jump l4_reload
    if scenario == "window":
        jump l4_window
    if scenario == "tags":
        jump l4_tags
    if scenario == "hang":
        jump l4_hang
    if scenario == "release":
        $ l4_note("start=%r" % (shipcheck.start(),))
    $ renpy.music.play("audio/a.wav", channel="sound")
    $ renpy.pause(1.0, hard=True)
    $ renpy.quit()

# E42: the game is up and idle. The runner waits for the line "ready" in the result file, and only then ends the run by its limit, so the
# short deadline of the timeout_dump scenario never counts the display start or the engine's init.
label l4_hang:
    $ l4_note("ready")
    $ renpy.pause(300, hard=True)
    $ renpy.quit()

# E59: where `l4_jump` takes the game.
label l4_elsewhere:
    $ renpy.pause(300, hard=True)

label l4_audio:
    $ l4_note("entered")
    $ l4_note("start=%r" % (shipcheck.start(),))
    $ l4_note("objects_cost_us=%d" % l4_objects_cost())
    $ renpy.music.play("audio/a.wav", channel="sound")
    $ renpy.pause(0.7, hard=True)
    $ shipcheck.visual("door_open")
    $ renpy.music.play("audio/b.wav", loop=True, channel="music")
    $ renpy.pause(1.5, hard=True)
    $ renpy.music.stop(channel="music")
    $ renpy.music.queue(["audio/a.wav", "audio/b.wav"], channel="sound")
    $ renpy.pause(1.5, hard=True)
    $ shipcheck.cue("alarm", shipcheck.sector(90))
    $ shipcheck.counter("rollback", len(renpy.game.log.log))
    $ renpy.pause(0.5, hard=True)
    $ l4_note("stop=%r" % (shipcheck.stop(),))
    $ l4_done = True
    $ renpy.pause(60, hard=True)

label l4_reload:
    $ l4_note("entered")
    $ l4_note("start=%r sessions=%d" % (shipcheck.start(), shipcheck.runtime.instance.sessions))
    $ renpy.pause(0.6, hard=True)
    $ renpy.checkpoint()
    if not os.environ.get("L4_ROLLED"):
        $ os.environ["L4_ROLLED"] = "1"
        $ l4_note("before_rollback samples=%d" % shipcheck.runtime.instance._stability.samples_written)
        $ renpy.rollback(checkpoints=1, force=True)
    $ l4_note("after_rollback running=%r samples=%d sessions=%d" % (shipcheck.running(), shipcheck.runtime.instance._stability.samples_written, shipcheck.runtime.instance.sessions))
    if not os.environ.get("L4_RELOADED"):
        $ os.environ["L4_RELOADED"] = "1"
        $ renpy.reload_script()
    $ renpy.pause(0.6, hard=True)
    # the second session must have sampled before the stop, or it writes no file: wait for it (at most 10 s), never a fixed time
    $ l4_wait = 0
    while shipcheck.runtime.instance._stability.samples_written == 0 and l4_wait < 40:
        $ renpy.pause(0.25, hard=True)
        $ l4_wait += 1
    $ l4_note("after_reload running=%r samples=%d sessions=%d" % (shipcheck.running(), shipcheck.runtime.instance._stability.samples_written, shipcheck.runtime.instance.sessions))
    $ l4_note("stop=%r" % (shipcheck.stop(),))
    $ l4_done = True
    $ renpy.pause(60, hard=True)

# E29, docs/exporters.md 14.6: does `render(screen, w, h)` at another size equal a real window of that size? Measured: no. The engine
# lays a screen out at the virtual size (`config.screen_width` by `config.screen_height`) whatever the window is, and only scales
# and letterboxes it, so the walk offers the virtual size and a window resize changes nothing the walk can read.
init python:
    import renpy.display.render as l4_render

    def l4_texts(render, x=0, y=0, found=None):
        found = [] if found is None else found
        for shown in render.render_of:
            if type(shown).__name__ == "Text":
                found.append((shown.text[0], int(x), int(y)))
        for item in render.children:
            if isinstance(item[0], l4_render.Render):
                l4_texts(item[0], x + item[1], y + item[2], found)
        return found

    def l4_real():
        tree = renpy.display.interface.surftree
        return "size=(%d,%d) texts=%r" % (tree.width, tree.height, l4_texts(tree))

    def l4_offered(width, height):
        return "size=(%d,%d) texts=%r" % (width, height, l4_texts(l4_render.render(renpy.get_screen("l4_hud"), width, height, 0.0, 0.0)))

label l4_window:
    show screen l4_hud
    $ renpy.pause(0.5, hard=True)
    $ l4_note("physical_before=%r" % (renpy.get_physical_size(),))
    $ l4_note("real_before %s" % l4_real())
    $ l4_note("offered_virtual %s" % l4_offered(config.screen_width, config.screen_height))
    $ renpy.set_physical_size((1600, 600))
    $ renpy.pause(1.0, hard=True)
    $ l4_note("physical_after=%r" % (renpy.get_physical_size(),))
    $ l4_note("real_after %s" % l4_real())
    $ l4_note("offered_other %s" % l4_offered(1600, 600))
    $ l4_done = True
    $ renpy.quit()

# E29 review: the allow-list of text tags that leave the size alone. A text with `{i}`, `{u}` or `{s}` renders at the height of the
# plain text; a size tag does not (so the measure can tell), and every other tag is left to the plugin's `tagged_text` rule.
label l4_tags:
    python:
        def l4_height(markup):
            return int(l4_render.render(Text(markup), 800, 600, 0.0, 0.0).height)
        for l4_name, l4_markup in [("plain", "Word"), ("italic", "{i}Word{/i}"), ("underline", "{u}Word{/u}"), ("strike", "{s}Word{/s}"), ("size", "{size=+20}Word{/size}")]:
            l4_note("height %s %d" % (l4_name, l4_height(l4_markup)))
    $ renpy.quit()

# E29, layout stress: what the plugin walk reports must be what the engine drew. At every capture of the export the last drawn frame
# (`renpy.display.interface.surftree`) is walked here by an own, separate function, and the Text boxes (in the engine's floats) go to the
# result file; tests/engine/check_level4.py compares them with the elements of the layout file.
init 2000 python:
    def l4_boxes(render, x=0.0, y=0.0, found=None):
        found = [] if found is None else found
        for shown in render.render_of:
            if type(shown).__name__ == "Text":
                found.append((shown.text[0], x, y, float(render.width), float(render.height)))
        for item in render.children:
            if isinstance(item[0], l4_render.Render):
                l4_boxes(item[0], x + item[1], y + item[2], found)
        return found

    def l4_wrap_capture():
        engine = shipcheck.ui.instance.engine
        original = engine.capture

        def capture(declared, width, height):
            l4_note("surftree size=%r boxes=%r" % ((width, height), l4_boxes(renpy.display.interface.surftree)))
            return original(declared, width, height)
        engine.capture = capture

    if shipcheck.ui.instance is not None and os.environ.get("L4_SCENARIO") == "ui":
        l4_wrap_capture()

