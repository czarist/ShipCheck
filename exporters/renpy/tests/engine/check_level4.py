"""Checks what one level 4 run wrote (docs/exporters.md 14.3, E28), on the SDK's own Python:
`check_level4.py <tree> <base> <scenario>`. Every written file must be the canonical bytes of its format (the strict reader reads it,
the validator accepts it, the writer gives the same bytes back). Prints the measured facts it proves, which the report quotes."""

import os
import sys


# The exit status the engine must end with, per scenario (measured in the engine, E28; every scenario ends by `renpy.quit()`, a
# command that refuses its arguments, or a game that returns). A status of 124 (the `timeout` of the runner) or 128 and more (a
# signal) is never a pass, whatever the log says: a run that hung after printing the refusal is not a refusal.
EXPECTED_STATUS = {"audio": 0, "reload": 0, "command": 0, "command_auto": 0, "wrong": 0, "auto": 0, "release": 0, "release_set": 0, "ui": 0, "ui_size": 0, "ui_refused": 1, "tags": 0, "window": 0, "package": 0,
                   "package_again": 1, "package_refused": 1, "template_preferences": 0, "template_preferences_skip": 0, "template_confirm": 0,
                   "ui_blocked": 1, "ui_stuck": 124, "ui_left": 1, "ui_except": 124, "ui_finally": 124, "ui_raise": 1, "ui_hide": 1, "ui_hidestuck": 124}


def status_problem(status, scenario):
    """Why the exit status of a run cannot be accepted, "" when it can."""
    try:
        code = int(status)
    except ValueError:
        return "the engine's exit status is missing or not a number: %r" % (status,)
    if code == 124 and EXPECTED_STATUS.get(scenario) != 124:  # E59: only a screen nothing can stop is ended by the runner
        return "the engine run timed out (status 124)"
    if code >= 128:
        return "the engine run was ended by a signal (status %d)" % code
    if code != EXPECTED_STATUS.get(scenario, 0):
        return "the engine ended with status %d, expected %d" % (code, EXPECTED_STATUS.get(scenario, 0))
    return ""


def the_scenario_was_entered_once(result, scenario, expect):
    """E46: `renpy.sh test` starts the game at `label start`, which jumps to the scenario, and the testcase jumped there again: every
    run entered it twice (a second `start=` line, extra audio plays, and the visual call twice when the jumps were 0.7 s apart). The
    scenario writes "entered" on every entry. `audio` writes it once, after one "start label". `reload` writes each twice: its
    `renpy.rollback(checkpoints=1)` goes back past the label jump and runs the start of the game again (measured), and result.txt is
    not rolled back; an entry that did not come from `label start` leaves more "entered" than "start label" lines."""
    lines = result.split("\n")
    starts, entries = lines.count("start label"), lines.count("entered")
    wanted = 2 if scenario == "reload" else 1
    expect(starts == wanted and entries == wanted, "the_scenario_was_entered_once: %d of 'start label' and %d of 'entered', expected %d of each" % (starts, entries, wanted))


def checks_ui(folder, out, expect, log, result, size):
    """The UI export of the real engine (E29): the testcase `shipcheck_export_ui` showed the declared screen at the virtual size
    (`size`, what `config.screen_width` by `config.screen_height` said at init), walked it and wrote the contrast and the layout
    files; no file went into `game/`. The layout is checked against facts the layout itself fixes (an element aligned to a corner
    touches it, a padding is the padding, a viewport is the box and the clip it was given) and against the last drawn frame, which
    the game walked by its own function at the moment of the capture (`surftree`, level4.rpy)."""
    import ast
    import math
    from shipcheck.core import exporter
    from tests.support import vectors
    names = sorted(os.listdir(out))
    wanted = ["ui-001.layout-stress.json", "ui-001.ui-contrast.json"]
    expect(names == wanted, "a layout and a contrast file in the output folder: %s" % names)
    if names != wanted:
        return
    models = {}
    for name, format_id in [(wanted[0], "layout_stress"), (wanted[1], "ui_contrast")]:
        with open(out + "/" + name, "rb") as stream:
            data = stream.read()
        models[format_id] = vectors.parse(data.decode("utf-8"))
        encoded = exporter.encode(format_id, models[format_id])
        expect(encoded["ok"] and encoded["bytes"] == data, name + " is the canonical bytes of its format")
    contrast = {element["id"]: element for element in models["ui_contrast"]["screens"][0]["elements"]}
    print("  measured: contrast elements %s" % sorted(contrast))
    expect(models["ui_contrast"]["screens"][0]["id"] == "hud", "the screen id of the table")
    expect(contrast.get("score") == {"id": "score", "kind": "text", "sizePx": 24, "fg": "#808080", "bg": "#202020"},
           "a text with a style colour over a flat fill: %r" % contrast.get("score"))
    expect(contrast.get("start", {}).get("sizePx") == 22 and contrast.get("start", {}).get("bg") == "#202020",
           "the id of a textbutton is its inner Text, over the frame's fill: %r" % contrast.get("start"))
    expect(contrast.get("state", {}).get("weight") == 300, "a declared weight mark: %r" % contrast.get("state"))
    expect("tagged" not in contrast and "tagged_text" in log, "a text with a colour tag is left out and said as tagged_text")
    expect("framed" not in contrast and "exporter.background_unknown" in log, "a text on a Frame is left out and said as background_unknown")
    expect("exporter.element_assumed" in log, "the class table's assumption is said")
    # The layout, at the virtual size and no other.
    layouts = models["layout_stress"]["layouts"]
    expect(len(layouts) == 1 and layouts[0]["screen"] == "hud", "one layout, of the declared screen")
    layout = layouts[0]
    width, height = size
    expect(layout["viewport"] == {"width": width, "height": height}, "the viewport is the virtual size %dx%d: %r" % (width, height, layout["viewport"]))
    expect(layout.get("safeArea") == {"x": 16, "y": 9, "w": width - 32, "h": height - 18}, "the declared insets: %r" % layout.get("safeArea"))
    elements = {element["id"]: element for element in layout["elements"]}
    print("  measured: layout elements %s" % {key: [e["x"], e["y"], e["w"], e["h"]] for key, e in sorted(elements.items())})
    expect(all("z" not in e and "textOverflow" not in e for e in layout["elements"]), "no z and no overflow member (document order, no truncation report)")
    edge = elements.get("edge", {})
    expect(edge.get("x", 0) + edge.get("w", 0) == width and edge.get("y", 0) + edge.get("h", 0) == height,
           "the text aligned to the bottom right corner touches it, so the layout is the virtual size's: %r" % edge)
    expect((elements.get("score", {}).get("x"), elements.get("score", {}).get("y")) == (10, 10), "the frame's padding is the first text's offset: %r" % elements.get("score"))
    buttons = [e for e in layout["elements"] if e["kind"] == "button"]
    expect(len(buttons) == 1 and buttons[0]["interactive"] is True, "the textbutton is one interactive button: %r" % buttons)
    expect(elements.get("start", {}).get("parent") == (buttons[0]["id"] if buttons else None), "its text is the button's child")
    expect(elements.get("start", {}).get("kind") == "text" and elements.get("start", {}).get("interactive") is False, "and a plain text")
    scroller = elements.get("scroller", {})
    box = {"x": 300, "y": 400, "w": 200, "h": 60}
    expect({key: scroller.get(key) for key in box} == box and scroller.get("kind") == "container", "the viewport is a container of the box it was given: %r" % scroller)
    expect(scroller.get("clip") == box and scroller.get("scrolls") is True, "it clips to its box and scrolls: %r" % scroller)
    expect(not any(key in elements for key in ["one", "two", "three"]) and "scrolled" in log,
           "the lines inside the viewport are left out and said as scrolled: the engine hands crop pieces there, whose size is what is left of the viewport")
    expect(not any(e["kind"] == "image" for e in layout["elements"]), "the Frame a window draws behind its text is a layer, not an image element: %r" % [e["id"] for e in layout["elements"] if e["kind"] == "image"])
    # The engine's own last frame, walked by the game.
    drawn = None
    for line in result.split("\n"):
        if line.startswith("surftree "):
            drawn = ast.literal_eval(line.split("boxes=", 1)[1])
    expect(drawn is not None, "the game walked the drawn frame at the capture")
    if drawn is not None:
        ids = {"Score 100": "score", "edge": "edge", "Ready": "state", "Start": "start"}
        compared = 0
        for text, x, y, w, h in drawn:
            found = elements.get(ids.get(text, ""))
            if found is None:
                continue
            compared += 1
            want = [int(math.floor(x)), int(math.floor(y)), int(math.ceil(x + w)) - int(math.floor(x)), int(math.ceil(y + h)) - int(math.floor(y))]
            expect([found["x"], found["y"], found["w"], found["h"]] == want, "%s: the element is the drawn box rounded outward: %r against %r" % (text, [found["x"], found["y"], found["w"], found["h"]], want))
        expect(compared == 4, "four texts compared with the drawn frame: %d" % compared)
    leftovers = []
    for base, folders, files in os.walk(folder + "/project/game"):
        leftovers += [name for name in files if name.endswith(".json")]
    expect(leftovers == [], "nothing was written inside game/: %s" % leftovers)


def checks_template(scenario, out, expect, log):
    """E32 (R9), E33: the SDK's own template screens, copied into the project at run time, exported by the plugin's testcase. `preferences` keeps
    its texts in a viewport, whose full path ids are over the limit of 64 characters (117): since E33 (EX-54) the ids drop the structure-only
    segments, so it exports with no marks at all; one `skip` mark on the viewport still leaves its texts out. `confirm` is modal: a timed
    pause holds while a modal screen is shown, and the export hung."""
    from shipcheck.core import exporter
    from tests.support import vectors
    expect("exporter.internal_error" not in log and "QuitException" not in log, "no internal error and no QuitException in the log")
    expect("exporter.id_too_long" not in log and "exporter.id_collision" not in log, "no id was refused")
    if scenario == "template_preferences":
        with open(out + "/ui-001.ui-contrast.json", "rb") as stream:
            contrast = vectors.parse(stream.read().decode("utf-8"))
        texts = [element["id"] for screen in contrast["screens"] for element in screen["elements"]]
        print("  measured: contrast element ids %s" % texts)
        # the template's texts sit on Frame backgrounds the exporter cannot read: they are left out as background_unknown, so the contrast file has no element
        expect(texts == [] and "exporter.background_unknown" in log, "the contrast file has no element: the texts are left out as background_unknown: %r" % texts)
    names = sorted(os.listdir(out))
    expect("ui-001.layout-stress.json" in names, "a layout file was written: %s" % names)
    if "ui-001.layout-stress.json" not in names:
        return
    with open(out + "/ui-001.layout-stress.json", "rb") as stream:
        data = stream.read()
    model = vectors.parse(data.decode("utf-8"))
    encoded = exporter.encode("layout_stress", model)
    expect(encoded["ok"] and encoded["bytes"] == data, "the layout file is the canonical bytes of its format")
    elements = model["layouts"][0]["elements"]
    ids = [element["id"] for element in elements]
    print("  measured: layout elements %s" % ids)
    expect(all(len(identity) <= 64 for identity in ids), "every id fits the limit of 64")
    expect(len(ids) > 0, "the layout has elements: %d" % len(ids))
    expect(len(set(ids)) == len(ids), "no two layout ids are the same")
    structure = ("MultiBox", "Window", "Side", "Viewport", "Fixed", "Grid")
    expect(not any(segment.split(".")[0] in structure for identity in ids for segment in identity.split("/")[:-1]), "no structure-only segment in the ancestor part of an id (an exported box keeps its own, last one)")
    if scenario == "template_preferences":
        expect(any(identity.split("/")[-1].startswith("Viewport.") for identity in ids), "without the skip the viewport is an element (the skip check of the next scenario has something to fail on)")
    buttons = [element for element in elements if element["kind"] == "button" and element["interactive"]]
    if scenario == "template_confirm":
        expect(model["layouts"][0]["screen"] == "confirm", "the layout is of the modal confirm screen")
        expect(len(buttons) == 2, "its two buttons (Yes and No) are interactive elements: %d" % len(buttons))
        expect(not any("Frame" in identity or "DynamicImage" in identity for identity in ids), "the pieces of a Frame background are not elements")
    elif scenario == "template_preferences_skip":
        expect(not any(identity.split("/")[-1].startswith("Viewport.") for identity in ids), "the skipped viewport and what is below it are not exported: %s" % ids)
        expect("scrolled" not in log, "and nothing below it was counted as scrolled, it was skipped")


def checks_window(result, expect):
    """The question of docs/exporters.md 14.6 (E29): does `render(screen, w, h)` at another size equal a real window of that size?
    Measured: no. The engine lays out at the virtual size whatever the window is; a window resize changes nothing it draws."""
    import re
    all_lines = [line for line in result.split("\n") if line]
    print("  " + "\n  ".join(all_lines))
    lines = {line.split(" ")[0].split("=")[0]: line for line in all_lines}
    expect("physical_before" in lines and "physical_after" in lines and lines["physical_before"].split("=")[1] != lines["physical_after"].split("=")[1],
           "the real window did change size: %s then %s" % (lines.get("physical_before"), lines.get("physical_after")))
    edge = {}
    for key in ["real_before", "offered_virtual", "real_after", "offered_other"]:
        found = re.search(r"\('edge', (-?\d+), (-?\d+)\)", lines.get(key, ""))
        edge[key] = (int(found.group(1)), int(found.group(2))) if found else None
    print("  measured: the right-aligned text is at %r" % edge)
    size = lambda key: lines.get(key, "").split(" texts=")[0].split(" ")[1]
    expect(size("real_before") == size("offered_virtual"), "the real frame is the virtual size, config.screen_width by config.screen_height: %s" % size("real_before"))
    expect(lines.get("real_after", "").split(" texts=")[1:] == lines.get("real_before", "").split(" texts=")[1:] and size("real_after") == size("real_before"),
           "after the window was resized the real frame did not change: still laid out at the virtual size")
    expect(edge["real_before"] == edge["offered_virtual"] and edge["real_before"] is not None, "render at the virtual size equals the real frame")
    expect(edge["offered_other"] is not None and edge["offered_other"] != edge["real_after"], "render at another size differs from what the real window shows")


def checks_package(folder, scenario, expect, log):
    """Level 5 (E29): `shipcheck_manifest` over a folder that `launcher distribute --format directory` made, run by the project's
    engine; the second run and a folder under game/ are refused with the exit status 1."""
    import hashlib
    from shipcheck.core import exporter
    from tests.support import vectors
    dist = folder + "/dist"
    built = [dist + "/" + name for name in sorted(os.listdir(dist))] if os.path.isdir(dist) else []
    expect(len(built) == 1 and os.path.isdir(built[0]), "the distribution made one folder: %s" % built)
    if scenario == "package_again":
        expect("exporter.file_exists" in log, "a second run is refused, nothing is overwritten")
        return
    if scenario == "package_refused":
        expect("exporter.destination_in_game" in log, "a folder under the project's game/ is refused")
        return
    if len(built) != 1:
        return
    path = built[0] + "/shipcheck.manifest.json"
    expect(os.path.isfile(path), "the manifest is in the built folder")
    if not os.path.isfile(path):
        return
    with open(path, "rb") as stream:
        data = stream.read()
    model = vectors.parse(data.decode("utf-8"))
    encoded = exporter.encode("manifest", model)
    expect(encoded["ok"] and encoded["bytes"] == data, "the manifest is the canonical bytes of its format")
    paths = [entry["path"] for entry in model["files"]]
    print("  measured: %d files listed, %d under game/, %d under game/shipcheck/ (the plugin)" % (
        len(paths), len([p for p in paths if p.startswith("game/")]), len([p for p in paths if p.startswith("game/shipcheck/")])))
    expect(len(paths) > 1000, "the engine's own files are listed (%d)" % len(paths))
    expect(paths == sorted(paths), "in code point order")
    expect("game/audio/a.wav" in paths, "the project's own files are listed")
    entry = [entry for entry in model["files"] if entry["path"] == "game/audio/a.wav"]
    with open(folder + "/project/game/audio/a.wav", "rb") as stream:
        source = stream.read()
    expect(bool(entry) and entry[0]["sha256"] == hashlib.sha256(source).hexdigest() and entry[0]["size"] == len(source),
           "its size and SHA-256 are the file's")
    expect(bool(entry) and entry[0].get("group") == "audio", "the rule of the settings set its group")
    expect(model.get("build") == {"name": "Level4", "version": "1.0", "platform": "linux-x64"}, "the labels of the settings")
    expect(model.get("x-exporter", "").startswith("shipcheck-renpy "), "the exporter label")


def main(argv):
    tree, base, scenario = argv[1], argv[2], argv[3]
    sys.path.insert(0, tree)
    os.environ.setdefault("SHIPCHECK_REPO", "/repo")
    from shipcheck.core import exporter
    from tests.support import vectors

    folder = base + "/" + scenario
    out = folder + "/out"
    failures = []

    def expect(condition, label):
        print("  %s  %s" % ("ok  " if condition else "FAIL", label))
        if not condition:
            failures.append(label)

    def read(name):
        try:
            with open(folder + "/" + name, "r") as stream:
                return stream.read()
        except OSError:
            return ""

    def models(suffix, format_id, where=None):
        found = []
        where = where or out
        for name in sorted(os.listdir(where)):
            if name.endswith(suffix):
                with open(where + "/" + name, "rb") as stream:
                    data = stream.read()
                model = vectors.parse(data.decode("utf-8"))
                encoded = exporter.encode(format_id, model)
                expect(encoded["ok"] and encoded["bytes"] == data, name + " is the canonical bytes of its format")
                found.append(model)
        return found

    def rows(found, key):
        return [row for model in found for row in model[key]]

    result = read("result.txt")
    log = read("engine.log")
    status = read("status").strip()
    reason = status_problem(status, scenario)
    if reason != "":
        print("  FAIL  " + reason)
        print("level 4 %s: 1 failure(s)" % scenario)
        return 1
    spools = [name for name in os.listdir(out) if name.endswith(".shipcheck-spool")]
    audio = models(".audio-cues.json", "audio_cues")
    stability = models(".session-stability.json", "session_stability")
    expect(spools == [], "no spool file is left behind")
    print("  engine exit status %s" % status)

    if scenario in ("audio", "reload"):
        the_scenario_was_entered_once(result, scenario, expect)

    if scenario == "audio":
        expect("start=[]" in result and "stop={" in result, "the session started and stopped")
        cost = [line for line in result.split("\n") if line.startswith("objects_cost_us=")]
        print("  measured: %s (len(gc.get_objects()), per call, in the real engine)" % (cost[0] if cost else "none"))
        audio_rows = rows(audio, "audioEvents")
        door = [row for row in audio_rows if row[1] == 0]
        step = [row for row in audio_rows if row[1] == 1]
        alarm = [row for row in audio_rows if row[1] == 2]
        print("  measured: door (played once, queued once) %d rows, step (looped, queued once) %d rows" % (len(door), len(step)))
        print("  measured: step row times (microseconds) %s" % [row[0] for row in step])
        print("  measured: door row times (microseconds) %s" % [row[0] for row in door])
        # E32 (R6, R8): the first play of a looped file is reported twice, a few tens of milliseconds apart. The engine's audio pass takes the
        # file off the queue to play it, refills the queue with the loop at once, and queues the next repeat in the next pass; the filename
        # callback runs at each of the two, so every later row stands for the repeat after the one that is starting.
        starts = [row[0] for row in step]
        expect(len(starts) >= 3 and starts[1] - starts[0] < 150000, "the first play of a looped file is two rows less than 150 ms apart: %s" % starts[:3])
        expect(len(starts) >= 3 and starts[2] - starts[1] >= 250000, "and the next row comes with the next repeat (the file is 400 ms long): %s" % starts[:3])
        expect(len(door) == 2, "a one-shot file and a queued file each reached the callback once (door rows == 2)")
        expect(len(step) >= 3, "a looped file reaches the callback again at each repeat, and a queued one when opened (step rows >= 3)")
        expect(len(alarm) == 1 and alarm[0][2] == 3, "the explicit cue with a sector 3 (90 degrees) is one row")
        times = [row[0] for row in audio_rows]
        expect(times == sorted(times), "the audio rows are in time order")
        visuals = rows(audio, "visualEvents")
        expect(len(visuals) == 1 and visuals[0][1] == 0, "the visual call is one row")
        expect(not [row for row in audio_rows if row[2] != 0 and row[1] != 2], "no direction on a file report")
        expect(len(stability) >= 1, "a stability file")
        series = {}
        for model in stability:
            for resource in model["resources"]:
                series.setdefault(resource["id"], []).extend(resource["samples"])
        expect(sorted(series) == ["memory", "objects", "rollback"], "the three resources")
        for key in series:
            ticks = [sample[0] for sample in series[key]]
            expect(len(ticks) >= 3 and ticks == sorted(set(ticks)), "%s: %d samples, strictly increasing" % (key, len(ticks)))
        memory = series.get("memory", [])
        expect(len(memory) > 0 and all(sample[1] > 1000000 for sample in memory), "live resident memory in bytes")
        expect(all(sample[1] > 1000 for sample in series.get("objects", [])), "the gc object count")
    elif scenario == "reload":
        lines = result.split("\n")
        print("  " + "\n  ".join(line for line in lines if line))
        expect("sessions=1" in result and "capture_already_running" in result, "auto_start began one session and a second start was refused")
        before = [line for line in lines if line.startswith("before_rollback")]
        after = [line for line in lines if line.startswith("after_rollback")]
        expect(bool(before) and bool(after), "the rollback ran")
        if before and after:
            first = int(before[0].split("samples=")[1])
            second = int(after[0].split("samples=")[1].split()[0])
            expect(second >= first, "a rollback does not rewind the capture (samples %d then %d)" % (first, second))
        expect("after_rollback running=True" in result, "the capture still runs after the rollback")
        # Measured in the engine (docs/exporters.md 14.11 item 8, E28): a reload runs `config.quit_callbacks`, which finalises the
        # session; the init blocks then run again and `auto_start` begins a new one. Never two at once.
        expect("after_reload running=True" in result and "after_reload running=True samples=" in result, "one capture runs after the reload")
        expect("sessions=2" in [part for line in lines if line.startswith("after_reload") for part in line.split()], "the reload ended the first session and auto_start began the second (sessions=2), never two at once")
        expect(sorted(os.listdir(out)) == ["shipcheck-001.session-stability.json", "shipcheck-002.session-stability.json"], "exactly two files, one per session, the first finalised at the reload: %s" % sorted(os.listdir(out)))
    elif scenario == "command":
        expect("start label" in result, "the true path of register_command let the game start")
        expect(len(audio) == 1 and len(stability) == 0, "only the audio capture, as --kinds says")
        expect(sorted(os.listdir(out))[0].startswith("ci_run-001"), "the file stem of --session")
        expect(len(rows(audio, "audioEvents")) >= 1, "the sound played reached the file")
    elif scenario == "command_auto":
        command_out = folder + "/cmdout"
        chosen = models(".audio-cues.json", "audio_cues", command_out)
        expect("start label" in result, "the command did not fail with capture_already_running: the game started")
        expect("capture_already_running" not in log, "and nothing was refused")
        expect(len(chosen) == 1 and sorted(os.listdir(command_out))[0].startswith("ci_run-001"), "the command's session wrote into its own folder with its own stem")
        expect(len(rows(chosen, "audioEvents")) >= 1, "and the sound reached its file")
        expect([name for name in os.listdir(command_out) if name.endswith(".shipcheck-spool")] == [], "no spool in the command's folder")
        expect(os.listdir(out) == [], "the auto session sampled nothing before the command replaced it: its folder holds no file and no spool: %s" % sorted(os.listdir(out)))
    elif scenario == "wrong":
        expect("exporter.switch_invalid" in log, "the wrong argument is named in the log")
        expect(result == "" and os.listdir(out) == [], "nothing started and nothing written")
    elif scenario == "auto":
        expect(len(audio) == 1 and len(stability) >= 1, "auto_start recorded both captures in developer mode")
    elif scenario == "release":
        expect("exporter.release_blocked" in result, "the start is refused in a build that is not a developer build")
        expect(os.listdir(out) == [], "no file and no spool, even with auto_start set")
    elif scenario == "release_set":
        expect("start=[]" in result, "release_capture opens it")
        expect(len(audio) == 1 and len(rows(audio, "audioEvents")) >= 1, "and it records")
    elif scenario == "ui":
        checks_ui(folder, out, expect, log, result, (800, 600))
    elif scenario == "ui_size":
        checks_ui(folder, out, expect, log, result, (640, 480))
    elif scenario == "ui_refused":
        expect("exporter.strict_failed" in log, "ui_strict refused the file and said so")
        expect(os.listdir(out) == [], "and nothing was written: %s" % os.listdir(out))
    elif scenario == "ui_blocked":
        for screen in ["newcontext", "menu"]:
            expect('exporter.screen_timeout: The screen "%s" did not finish within 3 seconds' % screen in log, "the blocked screen %s is named with its limit" % screen)
        expect("exporter.screen_stuck" not in log and "exporter.internal_error" not in log, "both were stopped by the engine's periodic callback")
        # the last screen was still shown and walked: the capture is wrapped to note the frame it read
        expect(result.count("surftree ") == 1, "the good screen after them was captured: %d capture(s)" % result.count("surftree "))
        expect(os.listdir(out) == [], "no file: %s" % os.listdir(out))
    elif scenario == "ui_hide":
        for screen in ["onshow", "onhide"]:
            expect(log.count('exporter.screen_timeout: The screen "%s" did not finish within 3 seconds' % screen) == 1, "the screen blocked by its own %s action is named once" % screen)
        expect("exporter.screen_stuck" not in log and "exporter.internal_error" not in log and '"hud"' not in log, "both were stopped, and the screen after them is clean")
        # `onhide` was captured before its hide blocked, then `hud`
        expect(result.count("surftree ") == 2, "the screen after them was captured: %d capture(s)" % result.count("surftree "))
        expect(os.listdir(out) == [], "no file: %s" % os.listdir(out))
    elif scenario in ("ui_stuck", "ui_except", "ui_finally", "ui_hidestuck"):
        screen = {"ui_stuck": "spin", "ui_except": "except", "ui_finally": "finally", "ui_hidestuck": "hidespin"}[scenario]
        expect('exporter.screen_stuck: The screen "%s" did not finish within 3 seconds' % screen in log and "screens still waiting: hud." in log, "the message is in the log before the run is ended from outside")
        expect(os.listdir(out) == [], "no file: %s" % os.listdir(out))
    elif scenario == "ui_raise":
        expect('exporter.screen_failed: The screen "nest" raised an error' in log and "screens not reached: hud." in log, "the screen that raised is named")
        expect("exporter.internal_error" not in log, "not an internal error")
        expect(os.listdir(out) == [], "no file: %s" % os.listdir(out))
    elif scenario == "ui_left":
        expect('exporter.screen_left: The screen "jump" handed the game back to the engine (JumpException)' in log and "screens not reached: hud." in log, "the screen that left the export is named")
        expect("exporter.internal_error" not in log, "not an internal error")
        expect(os.listdir(out) == [], "no file: %s" % os.listdir(out))
    elif scenario.startswith("template_"):
        checks_template(scenario, out, expect, log)
    elif scenario == "tags":
        heights = {line.split(" ")[1]: int(line.split(" ")[2]) for line in result.split("\n") if line.startswith("height ")}
        print("  measured: rendered heights %r" % heights)
        expect(len(heights) == 5, "five texts were measured")
        expect(heights.get("italic") == heights.get("plain") == heights.get("underline") == heights.get("strike"), "{i}, {u} and {s} leave the height of the text alone")
        expect(heights.get("size", 0) > heights.get("plain", 0), "a size tag does change it, so the measure can tell")
    elif scenario == "window":
        checks_window(result, expect)
    elif scenario.startswith("package"):
        checks_package(folder, scenario, expect, log)
    else:
        expect(False, "unknown scenario " + scenario)
    print("level 4 %s: %d failure(s)" % (scenario, len(failures)))
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
