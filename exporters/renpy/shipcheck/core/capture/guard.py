"""The opt-in rules of a runtime capture (docs/exporters.md 14.5, EX-48): nothing starts unless it is asked for, and a build
where `config.developer` is false (a built package) needs the explicit `release_capture` setting too. `decide` is the one place
that answers; `parse_switch` reads the values of the `shipcheck_capture` command; `out_folder` chooses the destination and
`inside` refuses one below the game folder. The runtime passes the facts of the engine in, so nothing here imports it."""

import os

from .. import check
from .. import sink

OUT = "--out"
SESSION = "--session"
SEGMENTS = "--max-segments"
KINDS = "--kinds"
# The captures a session may run (docs/exporters.md 14.2: the seam feeds audio cues and session stability).
KIND_NAMES = ["audio", "stability"]
COUNT = r"^[1-9][0-9]{0,2}\Z"
DEFAULT_FOLDER = "shipcheck-out"
ARGUMENT_MAX = 64


def decide(requested, developer, release_capture):
    """The problems that stop a start, none when it may go ahead. `requested` is a call from game code, the command or the
    developer-mode auto start; a build where `developer` is false also needs `release_capture` set explicitly."""
    if not requested:
        return [{"code": "exporter.capture_not_requested"}]
    if not developer and not release_capture:
        return [{"code": "exporter.release_blocked"}]
    return []


def parse_switch(values):
    """The values of the command's arguments (a dict of the option names above to the text given, or None when not given)
    as {"folder", "stem", "max_segments" (0: the setting decides), "kinds" (empty: the settings decide), "problems"}. An
    argument whose value is wrong is a problem, so a typo never silently turns a capture on or off."""
    found = {"folder": "", "stem": "", "max_segments": 0, "kinds": [], "problems": []}
    folder = values.get(OUT)
    if folder is not None:
        found["folder"] = folder
        if folder == "" or not sink.is_native_absolute(folder) or not _plain(folder):
            _refuse(found, OUT, folder)
    stem = values.get(SESSION)
    if stem is not None:
        found["stem"] = stem
        if not check.matches(sink.STEM, stem):
            _refuse(found, SESSION, stem)
    count = values.get(SEGMENTS)
    if count is not None:
        if check.matches(COUNT, count):
            found["max_segments"] = int(count)
        else:
            _refuse(found, SEGMENTS, count)
    kinds = values.get(KINDS)
    if kinds is not None:
        names = kinds.split(",")
        if valid_kinds(names):
            found["kinds"] = names
        else:
            _refuse(found, KINDS, kinds)
    return found


def valid_kinds(names):
    """Whether `names` is a list or tuple of capture names the seam runs, each at most once (one place for the command and for
    a call from game code, so a string or an unknown kind is refused the same way)."""
    if type(names) not in (list, tuple):
        return False
    for name in names:
        if type(name) is not str or name not in KIND_NAMES or list(names).count(name) > 1:
            return False
    return True


def kinds_problem(kinds):
    """The `exporter.switch_invalid` problem of kinds that `valid_kinds` refuses."""
    try:
        text = "kinds=" + (",".join(kinds) if type(kinds) in (list, tuple) and all(type(name) is str for name in kinds) else str(kinds))
    except Exception:  # noqa: BLE001 - a value whose text cannot be made is still refused
        text = "kinds"
    return {"code": "exporter.switch_invalid", "argument": text[:ARGUMENT_MAX]}


def _plain(folder):
    """No control character and no `..` segment: a folder the developer names is taken as it is, never normalised away."""
    if not check.printable(folder):
        return False
    return ".." not in folder.replace("\\", "/").split("/")


def _refuse(found, option, value):
    found["problems"].append({"code": "exporter.switch_invalid", "argument": (option + "=" + value)[:ARGUMENT_MAX]})


def out_folder(explicit, developer, basedir):
    """The folder files go into: the one the developer chose (an absolute path), else, in developer mode only, `shipcheck-out`
    below the project folder (docs/exporters.md 14.5, EX-49). A build with no explicit folder writes nothing
    (`exporter.out_missing`). Returns {"folder", "problems"}; the default folder is not created here."""
    if explicit:
        # a null character is a name no system takes, and `realpath` raises on it
        if "\0" in str(explicit):
            return {"folder": "", "problems": [{"code": "exporter.destination_refused", "destination": explicit}]}
        return {"folder": explicit, "problems": []}
    if developer and basedir:
        return {"folder": sink.join(basedir, DEFAULT_FOLDER), "problems": []}
    return {"folder": "", "problems": [{"code": "exporter.out_missing"}]}


def inside(folder, game_dir):
    """Whether `folder`, resolved, is the game folder or lies below it: a capture never writes there (the folder is packed into
    a distribution and may be read-only). With no game folder known it cannot be shown that `folder` lies outside, so the answer
    is yes: the start is refused."""
    if game_dir == "":
        return True
    root = os.path.normcase(os.path.realpath(game_dir))
    path = os.path.normcase(os.path.realpath(folder))
    return path == root or path.startswith(root.rstrip(os.sep) + os.sep)
