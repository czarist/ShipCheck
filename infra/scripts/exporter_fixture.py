"""The exporter fixture on its way into the samples volume (task X20): `exporter_fixture.py import DEST` reads a tar stream
of `exporters/dist/fixture/` (what `make -C exporters fixture` writes: one folder per module id and `expectations.json`) from
standard input and makes DEST (`/samples/exporters`) hold exactly that, plus the tampered copy of the build.

Standard library only; it runs in the `infra-samples` container (no network, never root, nothing writable but the volume).
The tar comes from the host and is treated as untrusted: only regular files and folders, relative names without `..`, a
bounded number of members and bytes; a link, a device or a name that escapes DEST is refused and nothing is left behind.

The defects of a build are made here and not by the exporter (`exporters/README.md`, "How X20 consumes the fixture"): the
`tampered.steps` of `expectations.json` (`delete`, `write`) are applied to a copy of `build_integrity/` named
`build_integrity-tampered/`, and the manifest stays as the exporter wrote it. `plan_runs` is the list of runs the smoke makes
(it is shared with `smoke_ex.py`, so both agree on the folder names).

Exit status: 0 imported, 1 refused or inconsistent (the reason on standard error), 2 usage.
"""
import json
import os
import re
import shutil
import sys
import tarfile
from pathlib import Path, PurePosixPath

FORMAT = "shipcheck.exporter-fixture-expectations"
EXPECTATIONS = "expectations.json"
MAX_MEMBERS = 2000
MAX_BYTES = 64 * 1024 * 1024
TAMPERED_SUFFIX = "-tampered"
# The folders of the samples volume the import may replace: the Godot 4 fixture and, X26, the Godot 3 one and, X27, the scripted Unreal one, X28, the Ren'Py one and, X29, the MonoGame one and, X30, the FNA one (each its own tree).
DEST_NAMES = ("exporters", "exporters-godot3", "exporters-unreal", "exporters-renpy", "exporters-monogame", "exporters-fna")
# X28: the coverage policy belongs to the TREE, not to the fixture: the modules a destination may leave out (`notFed`), exactly.
# Godot 4, Godot 3 and Unreal feed all seven; Ren'Py feeds five (docs/exporters.md EX-43: no frame cost, no gamepad axes) and
# X29: MonoGame five too (no marks API for the two UI formats yet, task E53) and, X30, FNA the same five.
# A fixture that names other modules, more or fewer, or any for another tree, is refused by the import and by the smoke.
ALLOWED_NOT_FED = {"exporters": (), "exporters-godot3": (), "exporters-unreal": (), "exporters-renpy": ("input_sequence", "performance_budget"),
                   "exporters-monogame": ("layout_stress", "ui_contrast"),
                   "exporters-fna": ("layout_stress", "ui_contrast")}
# The module folders `make -C exporters fixture` writes (the module ids), in the order of docs/exporters.md.
MODULES = ("build_integrity", "performance_budget", "session_stability", "input_sequence", "audio_cues", "ui_contrast", "layout_stress")


class Refused(Exception):
    """The tar or the expectations are not what the importer accepts."""


def clean_name(name):
    """The relative POSIX path of a tar member, or Refused."""
    path = PurePosixPath(name)
    parts = [p for p in path.parts if p != "."]
    if path.is_absolute() or not parts or ".." in parts or any("\x00" in p or "\\" in p for p in parts):
        raise Refused(f"the tar member {name!r} is not a relative name inside the fixture")
    return PurePosixPath(*parts)


def unpack(stream, dest):
    """Write the regular files and folders of a tar stream below `dest` (which must not exist yet)."""
    count = total = 0
    dest.mkdir(parents=True)
    root = dest.resolve()
    with tarfile.open(fileobj=stream, mode="r|") as archive:
        for member in archive:
            if member.name in (".", "./"):
                continue
            count += 1
            if count > MAX_MEMBERS:
                raise Refused(f"more than {MAX_MEMBERS} members")
            relative = clean_name(member.name)
            target = (root / relative).resolve()
            if root not in target.parents:
                raise Refused(f"the tar member {member.name!r} leaves the fixture folder")
            if member.isdir():
                target.mkdir(parents=True, exist_ok=True)
                os.chmod(target, 0o755)
            elif member.isreg():
                total += member.size
                if total > MAX_BYTES:
                    raise Refused(f"more than {MAX_BYTES} bytes")
                target.parent.mkdir(parents=True, exist_ok=True)
                source = archive.extractfile(member)
                with open(target, "wb") as handle:
                    shutil.copyfileobj(source, handle)
                os.chmod(target, 0o644)
            else:
                raise Refused(f"the tar member {member.name!r} is not a regular file or a folder")
        if stream.read().strip(b"\0"):  # a tar that failed on the host leaves text after a cut-off archive (infra/exporters.mk)
            raise Refused("data after the end of the archive")
    return count


def load_expectations(path, dest_name):
    """The expectations of the fixture in the samples folder `dest_name` (a key of ALLOWED_NOT_FED); Refused when it is not valid for that tree."""
    try:
        with open(path, encoding="utf-8") as handle:
            data = json.load(handle)
    except (OSError, ValueError) as error:
        raise Refused(f"{path}: {type(error).__name__}: {error}")
    if not isinstance(data, dict) or data.get("format") != FORMAT or data.get("version") != 1 or not isinstance(data.get("modules"), dict):
        raise Refused(f"{path} is not {FORMAT} version 1")
    return validate_expectations(data, dest_name)


NAME = re.compile(r"^[A-Za-z0-9][A-Za-z0-9_.-]*$")
# What each module's expectations must state: a result document (or, for the two UI exports, the facts of the file).
REQUIRED = {"build_integrity": (), "performance_budget": ("result",), "session_stability": ("result",), "input_sequence": ("result",),
            "audio_cues": ("result",), "ui_contrast": ("file",), "layout_stress": ("file", "rules")}
RUNS = 8  # build_integrity clean and tampered, then the six other modules (a fixture that feeds fewer modules says so in `notFed`, see expected_runs)


def not_fed(data):
    """X28: the modules a fixture does not feed (`notFed`: module id -> reason, EX-43 for Ren'Py), or Refused. Absent means none."""
    listed = data.get("notFed", {})
    if not isinstance(listed, dict):
        raise Refused("notFed is not an object")
    for module_id, reason in listed.items():
        if module_id not in MODULES or module_id == "build_integrity":
            raise Refused(f"notFed names {module_id!r}, which is not a module a fixture may leave out")
        if not isinstance(reason, str) or not reason.strip():
            raise Refused(f"notFed.{module_id} has no reason")
    return listed


def expected_runs(data):
    """The runs of a fixture: one per fed module and the build manifest twice (clean and tampered)."""
    return len(data["modules"]) + 1


def validate_findings(where, findings):
    if not isinstance(findings, list):
        raise Refused(f"{where}: findings is not a list")
    for n, item in enumerate(findings):
        if not isinstance(item, dict) or not all(isinstance(item.get(k), str) and item[k] for k in ("code", "severity", "path")) \
                or not isinstance(item.get("params", {}), dict):
            raise Refused(f"{where}: finding {n} needs a code, a severity and a path (strings) and params as an object")


def validate_expectations(data, dest_name):
    """The expectations are the oracle: refuse any that would let a run pass for nothing or name a place outside the fixture."""
    modules = data["modules"]
    left_out = not_fed(data)
    if dest_name not in ALLOWED_NOT_FED:
        raise Refused(f"{dest_name!r} is not a fixture tree ({' or '.join(ALLOWED_NOT_FED)})")
    if sorted(left_out) != sorted(ALLOWED_NOT_FED[dest_name]):
        raise Refused(f"{dest_name} may leave out exactly {list(ALLOWED_NOT_FED[dest_name])} (notFed), not {sorted(left_out)}")
    if set(modules) & set(left_out):
        raise Refused(f"a module is both fed and in notFed: {sorted(set(modules) & set(left_out))}")
    if sorted(set(modules) | set(left_out)) != sorted(MODULES) or len(modules) + len(left_out) != len(MODULES):
        raise Refused(f"the modules are {sorted(modules)} and notFed {sorted(left_out)}, not exactly {sorted(MODULES)} together")
    folders = set()
    for module_id, entry in modules.items():
        if not isinstance(entry, dict):
            raise Refused(f"{module_id}: not an object")
        folder = entry.get("folder")
        if not isinstance(folder, str) or not NAME.match(folder) or ".." in folder or folder == EXPECTATIONS:
            raise Refused(f"{module_id}: the folder {folder!r} is not a single relative name")
        if folder in folders or folder + TAMPERED_SUFFIX in folders:
            raise Refused(f"{module_id}: the folder {folder!r} is used twice")
        folders.add(folder)
        files = entry.get("files")
        if not isinstance(files, list) or not files:
            raise Refused(f"{module_id}: files is not a list with at least one name")
        for name in files:
            if not isinstance(name, str) or not NAME.match(name) or ".." in name:
                raise Refused(f"{module_id}: the file name {name!r} is not a single relative name")
        if module_id == "build_integrity":
            for part in ("clean", "tampered"):
                if not isinstance(entry.get(part), dict):
                    raise Refused(f"{module_id}: no {part} block")
                validate_findings(f"{module_id}.{part}", entry[part].get("findings"))
                if not isinstance(entry[part].get("result"), dict):
                    raise Refused(f"{module_id}.{part}: no result")
            if not isinstance(entry["tampered"].get("steps"), list):
                raise Refused(f"{module_id}.tampered: steps is not a list")
        else:
            validate_findings(module_id, entry.get("findings"))
        for key in REQUIRED[module_id]:
            if not isinstance(entry.get(key), dict):
                raise Refused(f"{module_id}: no {key}, so nothing would be compared")
    if folders & {f + TAMPERED_SUFFIX for f in folders}:
        raise Refused("a folder is named like the tampered copy")
    if len(plan_runs(data)) != expected_runs(data):
        raise Refused(f"the plan has {len(plan_runs(data))} runs, not {expected_runs(data)}")
    return data


def safe_relative(path):
    pure = PurePosixPath(path if isinstance(path, str) else "/")
    if not isinstance(path, str) or pure.is_absolute() or not pure.parts or ".." in pure.parts:
        raise Refused(f"the tamper path {path!r} is not a relative path inside the build")
    return pure


def tamper(root, steps):
    """Apply the `delete` and `write` steps of the build manifest's `tampered` block to the folder `root`."""
    base = root.resolve()
    for step in steps:
        op = step.get("op") if isinstance(step, dict) else None
        target = base / safe_relative(step.get("path") if isinstance(step, dict) else None)
        if op == "delete":
            if not target.is_file():
                raise Refused(f"tamper delete: {step['path']} is not a file of the build")
            target.unlink()
        elif op == "write":
            if not isinstance(step.get("text"), str):
                raise Refused(f"tamper write: {step['path']} has no text")
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_text(step["text"], encoding="utf-8", newline="")
            os.chmod(target, 0o644)
        else:
            raise Refused(f"tamper: unknown step {step!r}")


def plan_runs(expectations):
    """The runs of the round trip, in order: `name`, `module`, `folder` (below the fixture folder), `basis`, `findings`,
    `result` (key values of the result document, or None) and `file` / `rules` (facts of the file, or None)."""
    runs = []
    for module_id, entry in expectations["modules"].items():
        base = {"module": module_id, "basis": entry.get("basis"), "files": entry.get("files") or []}
        if "clean" in entry:  # the build manifest: the build as exported, and the build after the tamper steps
            runs.append({**base, "name": f"{module_id}/clean", "folder": entry["folder"], "findings": entry["clean"]["findings"],
                         "result": entry["clean"].get("result"), "file": None, "rules": None})
            runs.append({**base, "name": f"{module_id}/tampered", "folder": entry["folder"] + TAMPERED_SUFFIX,
                         "findings": entry["tampered"]["findings"], "result": entry["tampered"].get("result"), "file": None, "rules": None})
        else:
            runs.append({**base, "name": module_id, "folder": entry["folder"], "findings": entry["findings"],
                         "result": entry.get("result"), "file": entry.get("file"), "rules": entry.get("rules")})
    return runs


def import_fixture(stream, dest):
    """Replace `dest` with the fixture read from `stream`; returns the number of runs of the plan."""
    if dest.name not in DEST_NAMES or not dest.parent.is_dir() or dest.parent.resolve() == Path(dest.parent.anchor):
        raise Refused(f"{dest} is not a folder named {' or '.join(DEST_NAMES)} inside the samples folder")
    if dest.is_symlink() or dest.is_file():
        dest.unlink()
    elif dest.exists():
        shutil.rmtree(dest)
    try:
        unpack(stream, dest)
        expectations = load_expectations(dest / EXPECTATIONS, dest.name)
        for module_id, entry in expectations["modules"].items():
            folder = dest / str(entry.get("folder"))
            if module_id not in MODULES or not folder.is_dir():
                raise Refused(f"the fixture has no folder for the module {module_id!r}")
            for name in entry.get("files") or []:
                if not (folder / name).is_file():
                    raise Refused(f"{module_id}: the listed file {name} is not in the folder")
        build = expectations["modules"].get("build_integrity")
        if build is None or "tampered" not in build:
            raise Refused("expectations.json has no build_integrity.tampered block")
        copy = dest / (build["folder"] + TAMPERED_SUFFIX)
        shutil.copytree(dest / build["folder"], copy)
        tamper(copy, build["tampered"].get("steps") or [])
        return len(plan_runs(expectations))
    except BaseException:
        shutil.rmtree(dest, ignore_errors=True)  # never leave half a fixture for the smoke to run on
        raise


def main(argv, stdin, out, err):
    if len(argv) != 2 or argv[0] != "import":
        err.write("usage: exporter_fixture.py import DEST < fixture.tar\n")
        return 2
    try:
        runs = import_fixture(stdin, Path(argv[1]))
    except (Refused, tarfile.TarError, OSError) as error:
        err.write(f"exporter_fixture: {type(error).__name__}: {error}\n")
        return 1
    out.write(f"exporter_fixture: {argv[1]} holds the fixture, {runs} runs planned\n")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:], sys.stdin.buffer, sys.stdout, sys.stderr))
