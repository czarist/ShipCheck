"""A stand-in for the `docker` command, for infra/tests/test_smoke_external.py (task X2, stage 2).

It is never installed and never on a PATH: the test defines a shell function `docker` that runs this file, then
sources infra/scripts/smoke-external.sh in the same shell. It answers only the questions that script asks, from
the scenario in $FAKE_DOCKER_STATE/scenario.json, writes every call (and what each one read on stdin) to
calls.jsonl in the same folder, and fails loudly (status 99) on anything else, so a new docker command in the
script cannot go unnoticed by the tests.
"""
import json
import os
import signal
import sys
import time
from pathlib import Path

STATE = Path(os.environ["FAKE_DOCKER_STATE"])
SCENARIO = json.loads((STATE / "scenario.json").read_text(encoding="utf-8"))
GLOBAL_WITH_VALUE = {"-p", "--project-name", "--env-file", "--project-directory", "-f", "--file", "--profile"}
RUN_WITH_VALUE = {"--name", "-e", "--env", "-u", "--user", "--entrypoint", "-w", "--workdir", "-v", "--volume", "--label", "-l"}
TOKEN = SCENARIO["token"]


def record(argv, stdin=None):
    entry = {"argv": argv, "network_env": os.environ.get("SHIPCHECK_EXTERNAL_NETWORK"), "stdin_bytes": None if stdin is None else len(stdin)}
    with (STATE / "calls.jsonl").open("a", encoding="utf-8") as handle:
        handle.write(json.dumps(entry) + "\n")


def split_compose(args):
    index = 0
    while index < len(args):
        if args[index] in GLOBAL_WITH_VALUE:
            index += 2
        elif args[index].startswith("-"):
            index += 1
        else:
            break
    return args[index], args[index + 1:]


def split_run(rest):
    options, index = {}, 0
    while index < len(rest) and rest[index].startswith("-"):
        if rest[index] in RUN_WITH_VALUE:
            options[rest[index]] = rest[index + 1]
            index += 2
        else:
            options[rest[index]] = True
            index += 1
    return options, rest[index], rest[index + 1:]


def say(text, stream=sys.stdout):
    stream.write(text)
    stream.flush()


def backend_environment():
    return [
        "PATH=/usr/local/bin", f"SHIPCHECK_SESSION_TOKEN={TOKEN}",
        f"SHIPCHECK_ALLOWED_ORIGINS={SCENARIO['origins']}", f"SHIPCHECK_ALLOWED_HOSTS={SCENARIO['hosts']}",
    ]


def terminated(signum, frame):
    """The run was stopped from outside (the script kills its background job): leave a trace the test can read."""
    (STATE / "terminated.txt").write_text(str(signum), encoding="utf-8")
    os._exit(128 + signum)


def scratch_modes():
    """The modes (octal) of the scratch folder of the script and of the log of the run in it, while the run is on."""
    lines = []
    for folder in sorted(Path(os.environ.get("TMPDIR", "/tmp")).glob("shipcheck-smoke-external.*")):
        lines.append(f"dir {folder.stat().st_mode & 0o777:o}")
        lines += [f"{item.name} {item.stat().st_mode & 0o777:o}" for item in sorted(folder.iterdir())]
    return "\n".join(lines)


def run_desktop(options):
    signal.signal(signal.SIGTERM, terminated)
    marker = STATE / "running"
    (STATE / "scratch-modes.txt").write_text(scratch_modes(), encoding="utf-8")
    if not SCENARIO["never_running"]:
        marker.write_text(options.get("--name", ""), encoding="utf-8")
    (STATE / "ran").write_text("1", encoding="utf-8")
    # The test runs this file through a shell function, so the job the script kills may be the shell around it, not
    # this process: its going away is the same news as the signal (the real docker CLI is the job itself).
    parent, deadline = os.getppid(), time.monotonic() + SCENARIO["run_seconds"]
    while time.monotonic() < deadline:
        # `hold_until_inspected`: the run goes on until the full inspect of its container was answered, then ends.
        if SCENARIO["hold_until_inspected"] and (STATE / "inspected").exists():
            break
        if os.getppid() != parent:
            terminated(signal.SIGTERM, None)
        time.sleep(0.02)
    if not SCENARIO["never_running"] and "--rm" not in options:
        # Started without --rm: the finished container stays (exited) until `docker rm -f` removes it by name.
        # Written before `running` goes, so there is never a moment with no container; `exited` wins in `inspect`.
        (STATE / "exited").write_text(options.get("--name", ""), encoding="utf-8")
    marker.unlink(missing_ok=True)
    say(SCENARIO["run_output"])
    return SCENARIO["run_rc"]


def compose(args):
    sub, rest = split_compose(args)
    if sub == "ps":
        services = [word for word in rest if not word.startswith("-")]
        ids = SCENARIO["stack_ids"]
        say("".join(f"{ids[s]}\n" for s in services if s in ids))
        return 0
    if sub == "run":
        options, service, command = split_run(rest)
        if service == "infra-preflight":
            say("preflight: ok\n" if SCENARIO["preflight_rc"] == 0 else "preflight: SHIPCHECK_SESSION_TOKEN is not set\n", sys.stdout if SCENARIO["preflight_rc"] == 0 else sys.stderr)
            return SCENARIO["preflight_rc"]
        if service == "desktop-external":
            return run_desktop(options)
        if service == "infra-smoke" and command in (["container"], ["output"]):
            data = sys.stdin.read()
            (STATE / f"{command[0]}-stdin.txt").write_text(data, encoding="utf-8")
            (STATE / f"{command[0]}-env.txt").write_text(str(options.get("-e", "")), encoding="utf-8")
            record(sys.argv[1:], data)
            key = "flags" if command == ["container"] else "scan"
            say(SCENARIO[f"{key}_output"])
            return SCENARIO[f"{key}_rc"]
    return fail(f"unexpected docker compose call: {args}")


def inspect(args):
    template = args[args.index("-f") + 1] if "-f" in args else None
    target = args[-1]
    if target.startswith("shipcheck-desktop-external-smoke-"):  # the one-off desktop container, by its name
        running, exited = (STATE / "running").exists(), (STATE / "exited").exists()
        if not (running or exited):
            say(f"Error: No such object: {target}\n", sys.stderr)
            return 1
        if template == "{{.State.Status}}":
            say("exited\n" if exited else "running\n")
            return 0
        if template is None:
            item = json.loads(json.dumps(SCENARIO["container_inspect"]))
            if exited:  # what Docker keeps of a finished container: the configuration, with the state it ended in
                item["State"] = {"Running": False, "Status": "exited", "ExitCode": SCENARIO["run_rc"], "StartedAt": "2026-12-15T10:00:00Z"}
            say(json.dumps([item]))
            (STATE / "inspected").touch()  # only after the answer: a held run must not end before the state was read
            return 0
        return fail(f"unexpected inspect template for the container: {template}")
    if target not in SCENARIO["stack_ids"].values():
        say(f"Error: No such object: {target}\n", sys.stderr)
        return 1
    if template is None:
        return fail("the script must not dump the whole inspect of a stack container")
    if "range .Config.Env" in template:
        say("".join(f"{line}\n" for line in backend_environment()))
    elif "range $name, $net := .NetworkSettings.Networks" in template:
        say("".join(f"{name}\n" for name in SCENARIO["backend_networks"]))
    elif ".State.Health" in template:
        say(f"{SCENARIO['backend_status']}\n")
    elif ".State.StartedAt" in template:
        started = "2026-12-15T10:00:00Z" if not ((STATE / "ran").exists() and SCENARIO["restart_during_run"]) else "2026-12-15T10:05:00Z"
        say(f"{target}full running {started}\n")
    else:
        return fail(f"unexpected inspect template for a stack container: {template}")
    return 0


def main(argv):
    if argv[:2] == ["image", "inspect"]:
        record(argv)
        return 0 if SCENARIO["image_exists"] else 1
    if argv[:2] == ["network", "ls"]:
        record(argv)
        say(SCENARIO["network_list"])
        return 0
    if argv[:2] == ["network", "inspect"]:
        record(argv)
        return 0 if SCENARIO["network_exists"] else 1
    if argv[:2] == ["rm", "-f"]:
        record(argv)
        for marker in ("running", "exited"):
            (STATE / marker).unlink(missing_ok=True)
        return 0
    if argv[:1] == ["inspect"]:
        record(argv)
        return inspect(argv[1:])
    if argv[:1] == ["compose"]:
        record(argv)
        return compose(argv[1:])
    return fail(f"unexpected docker call: {argv}")


def fail(text):
    say(f"fake docker: {text}\n", sys.stderr)
    return 99


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
