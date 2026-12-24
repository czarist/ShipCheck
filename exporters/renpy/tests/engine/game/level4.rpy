## Level 4 of docs/exporters.md 14.3: the seam in the real engine (E28). One small project, driven by the environment of
## tools/run-engine-tests.sh: what each run does is named by L4_SCENARIO, the output folder by L4_OUT, the notes the game
## writes by L4_RESULT. No Ren'Py asset: the two sounds are written by tools/make_wav.py. The expectations are checked by
## tests/engine/check_level4.py, not here.

default l4_done = False

init python:
    import gc
    import os
    import time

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
    if scenario == "release":
        $ l4_note("start=%r" % (shipcheck.start(),))
    $ renpy.music.play("audio/a.wav", channel="sound")
    $ renpy.pause(1.0, hard=True)
    $ renpy.quit()

label l4_audio:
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
