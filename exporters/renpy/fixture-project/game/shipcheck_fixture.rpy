## The plugin's settings for the fixture and the scripted sessions that the testcases of tests.rpy run (docs/exporters.md 14.9).
## The folders come from the environment of tools/fixture.sh: FIXTURE_OUT (an absolute folder, never inside `game/`) and
## FIXTURE_CONFORMANCE (exporters/conformance, read-only). The sessions are driven in the real engine through the plugin's own runtime
## (`shipcheck.start`, `cue`, `visual`, `periodic`, `stop`) with a SCRIPTED clock, so that no wall-clock value reaches a file and the
## bytes are the same on every run. The rows are the broken samples of docs/audio-cues.md 8 and docs/session-stability.md 8.

init python:
    import os

    ## Read by script.rpy, whether or not the plugin is there (the default distribution excludes it: `game/shipcheck/**`).
    fixture_quit = os.environ.get("FIXTURE_QUIT") == "1"
    ## Everything below needs the plugin. A game that names `shipcheck` unguarded fails at init in a built package (level 5 launches one).
    fixture_has_plugin = os.path.isdir(os.path.join(config.gamedir, "shipcheck"))

    if fixture_has_plugin:
        import json

        import shipcheck.settings as shipcheck_settings

        shipcheck_settings.out_dir = os.environ.get("FIXTURE_OUT", "")
        shipcheck_settings.release_capture = os.environ.get("FIXTURE_RELEASE_CAPTURE") == "1"
        shipcheck_settings.auto_start = False
        shipcheck_settings.session = "session"
        shipcheck_settings.interval_ms = 100

        ## The label of the UI exports; the sessions set their own before they start.
        shipcheck_settings.name = "Starfall menu and HUD"

        ## Audio cues: the catalogue of the broken sample, the visual ids, and one real sound file that maps to a cue.
        shipcheck_settings.cues = [
            {"id": "enemy_footstep_near", "role": "gameplay", "alternatives": ["radar_ping"], "directional": True},
            {"id": "objective_complete", "role": "gameplay", "alternatives": ["objective_banner", "caption_objective"]},
            {"id": "door_open", "role": "gameplay", "alternatives": ["door_anim"], "windowMs": 500},
            {"id": "timer_expired", "role": "gameplay", "alternatives": ["timer_flash"]},
            {"id": "ambient_wind", "role": "flavor", "alternatives": []},
            {"id": "low_health_beep", "role": "gameplay", "alternatives": []},
            {"id": "boss_roar", "role": "gameplay", "alternatives": ["boss_banner"]},
        ]
        shipcheck_settings.visuals = ["radar_ping", "objective_banner", "caption_objective", "door_anim", "timer_flash", "boss_banner"]
        shipcheck_settings.files = {"audio/door.wav": "door_open"}

        ## Session stability: five counters of the game's own, each read from the scripted series of the testcase.
        fixture_series = {"now": 0, "values": {}}

        def fixture_reader(index):
            return lambda: fixture_series["values"].get(index)

        shipcheck_settings.counters = [
            {"id": "process_memory", "kind": "memory", "unit": "bytes", "callable": fixture_reader(0)},
            {"id": "gpu_memory", "kind": "gpu_memory", "unit": "bytes", "callable": fixture_reader(1)},
            {"id": "open_handles", "kind": "handles", "unit": "count", "callable": fixture_reader(2)},
            {"id": "worker_threads", "kind": "threads", "unit": "count", "callable": fixture_reader(3)},
            {"id": "scene_objects", "kind": "objects", "unit": "count", "callable": fixture_reader(4)},
        ]

        ## The manifest of the Starfall build folder (the settings of exporters/godot/fixture-project/project.godot, member for member).
        shipcheck_settings.manifest = {
            "build": {"name": "Starfall", "version": "0.3.1", "platform": "windows-x64"},
            "unexpected_report": True,
            "ignore": ["Starfall_Data/Logs"],
            "rules": [
                {"critical": True, "group": "executable", "match": "Starfall.exe"},
                {"group": "data", "match": "Starfall_Data/level0"},
                {"group": "graphics", "match": "Starfall_Data/textures"},
                {"group": "audio", "match": "Starfall_Data/audio"},
                {"group": "shaders", "match": "Starfall_Data/shaders"},
                {"group": "data", "match": "Starfall_Data/credits.txt", "required": False},
            ],
            "references": [
                {"match": "Starfall_Data/level0", "paths": ["Starfall_Data/textures/hero.png", "Starfall_Data/audio/theme.ogg", "Starfall_Data/audio/sfx_jump.ogg", "Starfall_Data/shaders/lit.shader"]},
            ],
        }

        ## The level 5 run (tools/fixture-level5.sh) writes the manifest of a real distribution of this game: no Starfall rules there.
        if os.environ.get("FIXTURE_MANIFEST") == "package":
            shipcheck_settings.manifest = {
                "build": {"name": "StarfallFixture", "version": "0.3.1", "platform": "linux-x64"},
                "rules": [{"match": "game/audio", "group": "audio"}, {"match": "renpy", "group": "engine"}],
            }

        ## The UI exports: the screens and, in `ui_marks`, the ids of the five buttons (the engine gives a path of `MultiBox.0/Window.0/...`).
        ## The layout is made at the virtual size, 1280 by 720 (options.rpy).
        shipcheck_settings.ui_stem = "fixture"
        shipcheck_settings.ui_screens = [
            {"id": "menu", "screen": "fx_menu"},
            {"id": "hud", "screen": "fx_hud"},
        ]
        shipcheck_settings.ui_marks = {
            "menu/MultiBox.0/Window.0/MultiBox.1/Button.2": {"id": "start_button"},
            "menu/MultiBox.0/Window.0/MultiBox.1/Button.3": {"id": "load_button"},
            "menu/MultiBox.0/Window.0/MultiBox.1/Button.4": {"id": "options_button"},
            "menu/MultiBox.0/Window.0/MultiBox.1/Button.5": {"id": "quit_button"},
            "menu/MultiBox.0/Window.0/MultiBox.1/Button.6": {"id": "mute_button"},
        }

        def fixture_model(name):
            with open(os.path.join(os.environ["FIXTURE_CONFORMANCE"], name), encoding="utf-8") as stream:
                return json.load(stream)

        def fixture_set(nanoseconds):
            fixture_series["now"] = nanoseconds

        def fixture_scripted_clock():
            return fixture_series["now"]

        def fixture_note(text):
            with open(os.environ["FIXTURE_RESULT"], "a") as stream:
                stream.write(text + "\n")

        def fixture_wait_for_sound(runtime, before):
            """The audio thread calls the filename callback when the engine opens the file; wait (at most 5 s) until its record is queued
            or, when an interaction's periodic callback drained it first, written."""
            for _ in range(100):
                if len(runtime._queue) > 0 or runtime._audio.audio_written > before:
                    return True
                renpy.pause(0.05, hard=True)
            return False

        def fixture_audio_session():
            """The dungeon run: sound and visual events merged by time, the sound first. The two `door_open` sounds go through the real
            engine's audio callback; every other row is the game's own call."""
            runtime = shipcheck.runtime.instance
            model = fixture_model("audio-cues/broken.model.json")
            runtime.host.monotonic_ns = fixture_scripted_clock
            shipcheck_settings.name = model["log"]["name"]
            fixture_set(0)
            problems = shipcheck.start(out=os.path.join(os.environ["FIXTURE_OUT"], "audio_cues"), kinds=["audio"], session="session")
            fixture_note("audio start problems=%r" % (problems,))
            sounds = model["audioEvents"]
            shown = model["visualEvents"]
            s = 0
            v = 0
            real = 0
            while s < len(sounds) or v < len(shown):
                if v >= len(shown) or (s < len(sounds) and sounds[s][0] <= shown[v][0]):
                    t, index, direction = sounds[s]
                    cue = model["cues"][index]["id"]
                    fixture_set(t * 1000)
                    if cue == "door_open":
                        before = runtime._audio.audio_written
                        renpy.music.play("audio/door.wav", channel="sound")
                        reached = fixture_wait_for_sound(runtime, before)
                        fixture_note("real sound for %s at %d reached=%r" % (cue, t, reached))
                        real += 1
                    else:
                        shipcheck.cue(cue, direction)
                    s += 1
                else:
                    t, index, direction = shown[v]
                    fixture_set(t * 1000)
                    shipcheck.visual(model["visuals"][index], direction)
                    v += 1
            summary = shipcheck.stop()
            fixture_note("audio stop state=%s files=%d ignored=%d notes=%r real=%d" % (summary["state"], len(summary["files"]), summary["ignored"], summary["notes"], real))

        def fixture_stability_session():
            """The soak test: five resources sampled every ten seconds for an hour, read by the periodic callback of the plugin at each
            scripted instant (a series reads None where it has no sample at that instant, so the sampler skips it)."""
            runtime = shipcheck.runtime.instance
            model = fixture_model("session-stability/broken.model.json")
            runtime.host.monotonic_ns = fixture_scripted_clock
            shipcheck_settings.name = model["session"]["name"]
            fixture_set(0)
            problems = shipcheck.start(out=os.path.join(os.environ["FIXTURE_OUT"], "session_stability"), kinds=["stability"], session="session")
            fixture_note("stability start problems=%r" % (problems,))
            by_time = {}
            for index in range(len(model["resources"])):
                for row in model["resources"][index]["samples"]:
                    by_time.setdefault(row[0], {})[index] = row[1]
            for t in sorted(by_time):
                fixture_series["values"] = by_time[t]
                fixture_set(t * 1000000)
                runtime.periodic()
            summary = shipcheck.stop()
            fixture_note("stability stop state=%s files=%d ignored=%d notes=%r" % (summary["state"], len(summary["files"]), summary["ignored"], summary["notes"]))

default fixture_done = False

label fixture_sessions:
    python:
        fixture_audio_session()
        fixture_stability_session()
    $ fixture_done = True
    $ renpy.pause(60, hard=True)
