"""Checks what one level 4 run wrote (docs/exporters.md 14.3, E28), on the SDK's own Python:
`check_level4.py <tree> <base> <scenario>`. Every written file must be the canonical bytes of its format (the strict reader reads it,
the validator accepts it, the writer gives the same bytes back). Prints the measured facts it proves, which the report quotes."""

import os
import sys


# The exit status the engine must end with, per scenario (measured in the engine, E28; every scenario ends by `renpy.quit()`, a
# command that refuses its arguments, or a game that returns). A status of 124 (the `timeout` of the runner) or 128 and more (a
# signal) is never a pass, whatever the log says: a run that hung after printing the refusal is not a refusal.
EXPECTED_STATUS = {"audio": 0, "reload": 0, "command": 0, "command_auto": 0, "wrong": 0, "auto": 0, "release": 0, "release_set": 0}


def status_problem(status, scenario):
    """Why the exit status of a run cannot be accepted, "" when it can."""
    try:
        code = int(status)
    except ValueError:
        return "the engine's exit status is missing or not a number: %r" % (status,)
    if code == 124:
        return "the engine run timed out (status 124)"
    if code >= 128:
        return "the engine run was ended by a signal (status %d)" % code
    if code != EXPECTED_STATUS.get(scenario, 0):
        return "the engine ended with status %d, expected %d" % (code, EXPECTED_STATUS.get(scenario, 0))
    return ""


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

    if scenario == "audio":
        expect("start=[]" in result and "stop={" in result, "the session started and stopped")
        cost = [line for line in result.split("\n") if line.startswith("objects_cost_us=")]
        print("  measured: %s (len(gc.get_objects()), per call, in the real engine)" % (cost[0] if cost else "none"))
        audio_rows = rows(audio, "audioEvents")
        door = [row for row in audio_rows if row[1] == 0]
        step = [row for row in audio_rows if row[1] == 1]
        alarm = [row for row in audio_rows if row[1] == 2]
        print("  measured: door (played once, queued once) %d rows, step (looped, queued once) %d rows" % (len(door), len(step)))
        expect(len(door) >= 2, "a one-shot file and a queued file each reached the callback (door rows >= 2)")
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
    else:
        expect(False, "unknown scenario " + scenario)
    print("level 4 %s: %d failure(s)" % (scenario, len(failures)))
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
