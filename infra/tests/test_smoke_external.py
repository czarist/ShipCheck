"""Tests of infra/scripts/smoke-external.sh (task X2, stage 2): `make smoke-external`.

The script is run for real (sourced by sh) against a stand-in for the `docker` command
(infra/tests/fake_docker.py), so every branch is reached without a stack: each precondition, the exit status of
the check kept as it is, the flags of the running container, the scan of the output, the stack found again as it
was. Nothing here starts a container. The stand-in records every call, so the tests also show what the script never
does (start, stop or recreate anything of the stack, remove a container but its own, put the token in an argument).
Run with `make test-infra`.
"""
import json
import os
import re
import subprocess
import sys
import signal
import tempfile
import time
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SCRIPT = ROOT / "infra" / "scripts" / "smoke-external.sh"
FAKE = Path(__file__).resolve().parent / "fake_docker.py"
TOKEN = "T0kenOfTheExternalRun-0123456789abcdefghijklmnopqrs"
NETWORK = "shipcheck_default"
STACK = "docker compose -p shipcheck --env-file .env.example --profile dev --profile tools -f docker-compose.yml -f docker-compose.external.yml"
PREFLIGHT = "docker compose -p shipcheck --env-file .env.example --profile tools run --rm -T infra-preflight"
CONTAINER_PREFIX = "shipcheck-desktop-external-smoke-"
NAME_PATTERN = rf"^{CONTAINER_PREFIX}\d+-\d+$"  # the process id and the time: no other run shares it
RUN_MARK = "external-check: the line of the run that must be shown"
CONTAINER_JSON = {"Id": "abc", "State": {"Status": "running", "Running": True}, "Config": {"Env": [f"SHIPCHECK_SESSION_TOKEN={TOKEN}"]}}


def scenario(**changes):
    base = {
        "token": TOKEN, "preflight_rc": 0, "image_exists": True,
        "stack_ids": {"postgres": "pg0001", "backend": "be0001"}, "backend_status": "running healthy",
        "origins": "http://localhost:4200,app://shipcheck", "hosts": "backend",
        "network_list": f"{NETWORK}\n", "network_exists": True, "backend_networks": [NETWORK],
        "run_rc": 0, "run_output": RUN_MARK + "\nexternal-check: ok\n", "run_seconds": 0.5, "never_running": False,
        "container_inspect": CONTAINER_JSON, "flags_rc": 0, "flags_output": "ok   container.user: runs as 1000:1000\n",
        "scan_rc": 0, "scan_output": "ok   external.secrets: none of the secrets is in the output\n",
        "restart_during_run": False, "hold_until_inspected": False,
    }
    base.update(changes)
    return base


class Result:
    def __init__(self, process, calls, state, leftovers):
        self.code, self.out, self.err = process.returncode, process.stdout, process.stderr
        self.calls, self.state, self.leftovers = calls, state, leftovers

    def all_output(self):
        return self.out + self.err

    def compose_calls(self, service):
        return [c for c in self.calls if c["argv"][:1] == ["compose"] and service in c["argv"]]


class Finished:
    """What `subprocess.run` gives, for a process that was started with Popen."""

    def __init__(self, returncode, stdout, stderr):
        self.returncode, self.stdout, self.stderr = returncode, stdout, stderr


def wait_for(path, seconds=30):
    deadline = time.monotonic() + seconds
    while not path.exists() and time.monotonic() < deadline:
        time.sleep(0.05)
    return path.exists()


def run_script(build=True, env=None, signal_when_running=None, **changes):
    """Run the script against the stand-in. `signal_when_running`: send that signal to the script once the desktop
    container is up (the run should then be long: `run_seconds`)."""
    with tempfile.TemporaryDirectory() as folder:
        folder = Path(folder)
        state, work = folder / "state", folder / "work"
        state.mkdir()
        (work / "frontend" / "dist" / "shipcheck" / "browser").mkdir(parents=True)
        if build:
            (work / "frontend" / "dist" / "shipcheck" / "browser" / "index.html").write_text("<html></html>", encoding="utf-8")
        (state / "scenario.json").write_text(json.dumps(scenario(**changes)), encoding="utf-8")
        environment = {
            "PATH": os.environ["PATH"], "FAKE": str(FAKE), "SCRIPT": str(SCRIPT), "PYTHON": sys.executable,
            "FAKE_DOCKER_STATE": str(state), "TMPDIR": str(folder),
            "SMOKE_EXTERNAL_STACK": STACK, "SMOKE_EXTERNAL_PREFLIGHT": PREFLIGHT, "SMOKE_EXTERNAL_ENV_FILE": ".env.example",
            "SMOKE_EXTERNAL_POLL": "0.05", **(env or {}),
        }
        command = ["sh", "-c", 'docker() { "$PYTHON" -I -B "$FAKE" "$@"; }; . "$SCRIPT"']
        if signal_when_running is None:
            process = subprocess.run(command, cwd=work, env=environment, capture_output=True, text=True, timeout=120)
        else:
            with (folder / "out.txt").open("w") as out, (folder / "err.txt").open("w") as err:
                child = subprocess.Popen(command, cwd=work, env=environment, stdout=out, stderr=err, text=True)
                try:
                    assert wait_for(state / "running"), "the desktop container never came up"
                    time.sleep(0.5)  # let the script reach its wait for the run
                    child.send_signal(signal_when_running)
                    child.wait(timeout=30)
                finally:
                    if child.poll() is None:
                        child.kill()
                        child.wait()
            wait_for(state / "terminated.txt", 5)  # the job gets its signal a moment after the script has gone
            process = Finished(child.returncode, (folder / "out.txt").read_text(), (folder / "err.txt").read_text())
        log = state / "calls.jsonl"
        calls = [json.loads(line) for line in log.read_text(encoding="utf-8").splitlines()] if log.exists() else []
        files = {p.name: p.read_text(encoding="utf-8") for p in state.iterdir() if p.name.endswith(".txt")}
        leftovers = sorted(p.name for p in folder.iterdir() if p.name.startswith("shipcheck-smoke-external."))
        return Result(process, calls, files, leftovers)


class PassingRun(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        # Held until the flags were read, so the state they were read in is the running one however slow the host (X31).
        cls.result = run_script(hold_until_inspected=True, run_seconds=30)

    def test_it_exits_0_and_shows_the_run_the_flags_and_the_scan(self):
        r = self.result
        self.assertEqual((r.code, r.err), (0, ""), r.out)
        for text in ("preconditions ok", RUN_MARK, "ok   container.user", "ok   external.secrets", "ok   stack.unchanged",
                     "the Electron external check exited 0 (ok)"):
            self.assertIn(text, r.out)

    def test_the_desktop_service_is_run_through_compose_in_the_network_of_the_stack(self):
        runs = self.result.compose_calls("desktop-external")
        self.assertEqual(len(runs), 1)
        argv = runs[0]["argv"]
        for text in ("-p", "shipcheck", "--project-directory", "desktop", "desktop/docker-compose.yml", "desktop/docker-compose.external.yml",
                     "run", "-T", "--no-deps", "desktop-external"):
            self.assertIn(text, argv)
        self.assertNotIn("--rm", argv, "the container must stay until it has been inspected: the cleanup removes it by name")
        name = argv[argv.index("--name") + 1]
        self.assertRegex(name, NAME_PATTERN)
        self.assertEqual(runs[0]["network_env"], NETWORK)
        self.assertEqual(argv[argv.index("--env-file") + 1], ".env.example")

    def test_the_flags_come_from_the_inspect_of_the_running_container_and_the_token_only_travels_on_stdin(self):
        r = self.result
        self.assertEqual(json.loads(r.state["container-stdin.txt"]), [CONTAINER_JSON])
        self.assertEqual(r.state["container-env.txt"], f"SMOKE_EXTERNAL_NETWORK={NETWORK}")
        self.assertIn(RUN_MARK, r.state["output-stdin.txt"])  # the scan reads the whole output of the run before it is shown
        self.assertNotIn(TOKEN, r.all_output())

    def test_nothing_about_the_token_is_in_any_argument(self):
        for call in self.result.calls:
            self.assertNotIn(TOKEN, " ".join(call["argv"]))

    def test_it_only_asks_and_runs_it_never_starts_stops_or_recreates_anything_of_the_stack(self):
        verbs = set()
        for call in self.result.calls:
            argv = call["argv"]
            if argv[0] == "compose":
                index = 1
                while argv[index] in ("-p", "--env-file", "--project-directory", "-f", "--profile"):
                    index += 2
                verbs.add(f"compose {argv[index]}")
            else:
                verbs.add(argv[0] if argv[0] != "image" and argv[0] != "network" else f"{argv[0]} {argv[1]}")
        self.assertEqual(verbs, {"compose ps", "compose run", "image inspect", "network ls", "network inspect", "inspect", "rm"})

    def test_the_only_container_it_removes_is_its_own_by_name(self):
        removals = [c["argv"] for c in self.result.calls if c["argv"][0] == "rm"]
        self.assertEqual(len(removals), 1)
        self.assertEqual(removals[0][:2], ["rm", "-f"])
        self.assertRegex(removals[0][2], NAME_PATTERN)
        self.assertEqual(len(removals[0]), 3)
        run = self.result.compose_calls("desktop-external")[0]["argv"]
        self.assertEqual(removals[0][2], run[run.index("--name") + 1], "it removes the container it named, not another")

    def test_the_scratch_folder_is_gone(self):
        self.assertEqual(self.result.leftovers, [])

    def test_the_scratch_folder_and_the_log_of_the_run_are_for_this_user_only(self):
        # The log holds the output of the run before the scan has passed it: no group or other access, whatever the umask.
        modes = dict(line.split() for line in self.result.state["scratch-modes.txt"].splitlines())
        self.assertEqual(modes, {"dir": "700", "run.log": "600"})

    def test_two_runs_never_share_a_container_name(self):
        other = run_script()
        names = {c["argv"][c["argv"].index("--name") + 1] for r in (self.result, other) for c in r.compose_calls("desktop-external")}
        self.assertEqual(len(names), 2)


class Interrupted(unittest.TestCase):
    """The run is stopped from outside: nothing of it may stay behind."""

    def assert_cleaned_up(self, r, code):
        self.assertEqual(r.code, code, r.all_output())
        removals = [c["argv"] for c in r.calls if c["argv"][0] == "rm"]
        self.assertEqual(len(removals), 1, "exactly one removal")
        self.assertEqual(removals[0][:2], ["rm", "-f"])
        run = r.compose_calls("desktop-external")[0]["argv"]
        self.assertEqual(removals[0][2], run[run.index("--name") + 1])
        self.assertEqual(r.leftovers, [], "the scratch folder is removed")
        self.assertIn("terminated.txt", r.state, "the job of the run is killed, not left running")
        self.assertNotIn(TOKEN, r.all_output())

    def test_terminate_stops_the_run_with_130_and_cleans_up(self):
        r = run_script(signal_when_running=signal.SIGTERM, run_seconds=20)
        self.assert_cleaned_up(r, 130)
        self.assertNotIn("the Electron external check exited", r.all_output(), "no verdict is given for a run that was cut short")

    def test_interrupt_does_the_same(self):
        self.assert_cleaned_up(run_script(signal_when_running=signal.SIGINT, run_seconds=20), 130)

    def test_a_scratch_folder_that_cannot_be_made_removes_nothing_and_launches_nothing(self):
        r = run_script(env={"TMPDIR": "/no/such/folder"})
        self.assertEqual(r.code, 3, r.all_output())
        self.assertIn("no scratch folder could be made", r.err)
        self.assertEqual([c for c in r.calls if c["argv"][0] == "rm"], [])
        self.assertEqual(r.compose_calls("desktop-external"), [])


class CheckExitStatus(unittest.TestCase):
    def test_the_status_of_the_check_is_the_status_of_the_script_with_its_key(self):
        keys = {
            1: "internal_error", 2: "container_not_prepared", 20: "config_invalid", 21: "electron_failed", 22: "backend_unreachable",
            23: "backend_not_ready", 24: "backend_mismatch", 25: "token_rejected", 26: "host_refused", 27: "origin_refused",
            28: "page_call_failed", 29: "page_call_missing", 30: "preflight_mismatch", 64: "usage", 126: "no_report", 137: "no_report",
        }
        for code, key in keys.items():
            with self.subTest(code=code):
                r = run_script(run_rc=code, run_output=f"external-check: FAILED {key} (exit {code}): something\n")
                self.assertEqual(r.code, code, r.all_output())
                self.assertIn(f"the Electron external check exited {code} ({key}", r.err)
                self.assertIn(f"FAILED {key}", r.out, "the output of the failed run is shown")
                self.assertNotIn(TOKEN, r.all_output())

    def test_a_failed_check_wins_over_every_other_problem(self):
        r = run_script(run_rc=27, flags_rc=1, scan_rc=1, restart_during_run=True)
        self.assertEqual(r.code, 27)

    def test_a_failed_run_still_checks_the_flags_of_its_container(self):
        r = run_script(run_rc=25)
        self.assertIn("ok   container.user", r.out)
        self.assertIn("container-stdin.txt", r.state)


class OtherProblems(unittest.TestCase):
    def test_flags_that_do_not_hold_are_status_4(self):
        r = run_script(flags_rc=1, flags_output="FAIL container.read_only: ReadonlyRootfs False\n")
        self.assertEqual(r.code, 4)
        self.assertIn("FAIL container.read_only", r.out)
        self.assertIn("exit 4", r.err)

    def test_a_container_that_never_ran_has_no_flags_to_trust_and_the_run_decides_the_status(self):
        r = run_script(never_running=True, run_seconds=0, run_rc=21)
        self.assertEqual(r.code, 21)
        self.assertIn("container.started FAIL", r.out)
        self.assertIn("could not be checked", r.out)
        r = run_script(never_running=True, run_seconds=0, run_rc=0)
        self.assertEqual(r.code, 4, "a run that was never seen running cannot be called a success")

    def test_a_run_that_is_over_before_the_first_look_still_has_its_flags_checked(self):
        # GitHub runner of 2026-12-15: the whole Electron check took under a second, the container (then started with
        # --rm) was gone at the first look and the flags check failed with state 'none', exit 4, after a green run.
        for run_seconds, poll in ((0, "0.05"), (0.3, "1.5")):
            with self.subTest(run_seconds=run_seconds, poll=poll):
                r = run_script(run_seconds=run_seconds, env={"SMOKE_EXTERNAL_POLL": poll})
                self.assertEqual((r.code, r.err), (0, ""), r.out)
                self.assertNotIn("container.started FAIL", r.out)
                inspected = json.loads(r.state["container-stdin.txt"])[0]
                self.assertIn(inspected["State"]["Status"], ("running", "exited"))
                self.assertNotIn(TOKEN, r.all_output())

    def test_keyerror_status_when_the_run_is_still_going_at_the_inspect(self):
        # X31: the stand-in's running state had no `Status`, so a run that outlived the second `docker inspect` raised
        # KeyError: 'Status'. The run is held until that inspect has been made (at most `run_seconds`), never by timing.
        r = run_script(hold_until_inspected=True, run_seconds=30)
        self.assertEqual((r.code, r.err), (0, ""), r.out)
        inspected = json.loads(r.state["container-stdin.txt"])[0]
        self.assertEqual(inspected["State"]["Status"], "running")
        self.assertTrue(inspected["State"]["Running"])
        self.assertNotIn(TOKEN, r.all_output())

    def test_the_container_is_inspected_after_it_exited_and_removed_only_at_the_end(self):
        r = run_script(run_seconds=0)
        order = [c["argv"][0] for c in r.calls if c["argv"][0] in ("inspect", "rm")]
        self.assertEqual(order[-1], "rm")
        self.assertEqual(order.count("rm"), 1)

    def test_a_secret_in_the_output_is_status_5_and_the_output_is_not_shown(self):
        r = run_script(scan_rc=1, scan_output="FAIL external.secrets: 1 secret(s) found in the output\n",
                       run_output=f"{RUN_MARK}\nthe token is {TOKEN}\n")
        self.assertEqual(r.code, 5)
        self.assertIn("withheld", r.out)
        self.assertNotIn(RUN_MARK, r.all_output())
        self.assertNotIn(TOKEN, r.all_output())

    def test_a_stack_that_changed_during_the_run_is_status_6(self):
        r = run_script(restart_during_run=True)
        self.assertEqual(r.code, 6, r.all_output())
        self.assertIn("FAIL stack.unchanged", r.out)


class Preconditions(unittest.TestCase):
    def refused(self, fragment, fix, build=True, env=None, **changes):
        r = run_script(build=build, env=env, **changes)
        self.assertEqual(r.code, 3, r.all_output())
        self.assertIn("precondition failed:", r.err)
        self.assertIn(fragment, r.err)
        self.assertRegex(r.err, rf"smoke-external: fix: .*{re.escape(fix)}")
        self.assertEqual(r.compose_calls("desktop-external"), [], "nothing is run when a precondition fails")
        self.assertEqual([c for c in r.calls if c["argv"][0] == "rm"], [])
        self.assertNotIn(TOKEN, r.all_output())
        return r

    def test_an_invalid_environment_is_refused_with_the_message_of_the_preflight(self):
        r = self.refused("the environment is not valid", "make env", preflight_rc=1)
        self.assertIn("SHIPCHECK_SESSION_TOKEN is not set", r.err)

    def test_a_missing_frontend_build(self):
        self.refused("frontend production build is missing", "make frontend-build", build=False)

    def test_a_missing_desktop_image(self):
        self.refused("shipcheck-desktop-test does not exist", "make desktop-image", image_exists=False)

    def test_a_stack_that_is_not_running(self):
        self.refused("backend of project shipcheck is not running", "make up EXTERNAL=1", stack_ids={"postgres": "pg0001"})

    def test_a_backend_that_is_not_healthy(self):
        for status in ("running starting", "exited none", "running unhealthy"):
            with self.subTest(status=status):
                self.refused(f"the backend is '{status}'", "make up EXTERNAL=1", backend_status=status)

    def test_a_backend_started_without_the_override(self):
        self.refused("does not allow the origin app://shipcheck", "make up EXTERNAL=1", origins="http://localhost:4200")
        self.refused("does not allow the origin http://localhost:4200", "make up EXTERNAL=1", origins="app://shipcheck")
        self.refused("does not accept the Host name backend", "make up EXTERNAL=1", hosts="")
        r = self.refused("SHIPCHECK_ALLOWED_ORIGINS is ''", "make up EXTERNAL=1", origins="")
        self.assertNotIn("PATH=", r.err)

    def test_an_origin_or_host_that_only_contains_the_wanted_one_does_not_count(self):
        # Whole items of the comma separated lists, not substrings of them.
        self.refused("does not allow the origin app://shipcheck", "make up EXTERNAL=1", origins="http://localhost:4200,app://shipcheck.evil.example")
        self.refused("does not allow the origin app://shipcheck", "make up EXTERNAL=1", origins="http://localhost:4200,xapp://shipcheck")
        self.refused("does not allow the origin http://localhost:4200", "make up EXTERNAL=1", origins="http://localhost:42000,app://shipcheck")
        self.refused("does not accept the Host name backend", "make up EXTERNAL=1", hosts="backend2")
        self.refused("does not accept the Host name backend", "make up EXTERNAL=1", hosts="xbackend,other")
        r = run_script(origins="app://shipcheck, http://localhost:4200", hosts="other,backend")  # a space is not a separator
        self.assertEqual(r.code, 3, r.all_output())
        r = run_script(origins="app://shipcheck,http://localhost:4200", hosts="other,backend")
        self.assertEqual(r.code, 0, r.all_output())

    def test_a_network_whose_name_only_contains_the_wanted_one_is_not_the_network(self):
        self.refused("not attached to the network shipcheck_default", "make up EXTERNAL=1", backend_networks=["shipcheck_default2"])
        self.refused("not attached to the network shipcheck_default", "make up EXTERNAL=1", backend_networks=["other_shipcheck_default"])
        self.refused("not attached to the network shipcheck_default", "make up EXTERNAL=1", backend_networks=["shipcheck_default_old", "bridge"])
        r = run_script(backend_networks=["bridge", NETWORK])  # attached to several: the wanted one is among them
        self.assertEqual(r.code, 0, r.all_output())

    def test_the_network_of_the_stack_must_be_found_exactly_once(self):
        self.refused("no single default network", "make up EXTERNAL=1", network_list="")
        self.refused("no single default network", "make up EXTERNAL=1", network_list="shipcheck_default\nother_default\n")

    def test_the_network_must_exist_and_the_backend_must_be_on_it(self):
        self.refused("network shipcheck_default does not exist", "make up EXTERNAL=1", network_exists=False)
        self.refused("not attached to the network shipcheck_default", "make up EXTERNAL=1", backend_networks=["bridge"])

    def test_a_network_named_in_the_environment_is_used_as_it_is(self):
        r = run_script(env={"SHIPCHECK_EXTERNAL_NETWORK": "custom_net"}, network_list="", backend_networks=["custom_net"])
        self.assertEqual(r.code, 0, r.all_output())
        self.assertEqual(r.compose_calls("desktop-external")[0]["network_env"], "custom_net")
        self.assertEqual(r.state["container-env.txt"], "SMOKE_EXTERNAL_NETWORK=custom_net")
        self.assertEqual([c for c in r.calls if c["argv"][:2] == ["network", "ls"]], [], "the network is not looked up when it is given")

    def test_the_script_run_alone_says_it_belongs_to_make(self):
        process = subprocess.run(["sh", str(SCRIPT)], capture_output=True, text=True, timeout=30, env={"PATH": os.environ["PATH"]})
        self.assertEqual(process.returncode, 64)
        self.assertIn("make smoke-external", process.stderr)


class ScriptText(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.text = SCRIPT.read_text(encoding="utf-8")
        cls.code = "\n".join(line for line in cls.text.splitlines() if not line.lstrip().startswith("#"))

    def test_it_is_posix_sh_with_unset_variables_an_error_and_lf_line_ends(self):
        self.assertTrue(self.text.startswith("#!/bin/sh\n"))
        self.assertNotIn("\r", self.text)
        self.assertRegex(self.code, r"(?m)^set -u$")
        for bashism in ("[[", "local ", "function ", "<(", "pipefail", "declare "):
            self.assertNotIn(bashism, self.code)

    def test_the_session_token_is_never_named_in_the_script(self):
        self.assertNotIn("SESSION_TOKEN", self.code)
        self.assertNotRegex(self.code, r"(?i)\bsecret\w*=|\btoken\w*=")

    def test_the_stack_is_never_started_stopped_or_recreated_and_nothing_is_pruned(self):
        for verb in ("up", "down", "stop", "start", "restart", "kill", "create", "rm", "build", "pull", "pause", "scale"):
            self.assertNotRegex(self.code, rf"\$(stack|desktop) {verb}\b", verb)
        self.assertNotRegex(self.code, r"docker (stop|kill|start|restart|create|pull|build|volume|system|network (rm|create|connect|disconnect|prune))\b")
        for forbidden in ("prune", "--build", "--force-recreate", "--remove-orphans", "--volumes", "make -C desktop", "$(MAKE)"):
            self.assertNotIn(forbidden, self.code, forbidden)

    def test_the_only_removal_is_of_its_own_named_container(self):
        removals = re.findall(r"[^\n]*docker rm [^\n]*", self.code)
        self.assertEqual(removals, ['    [ -n "$launched" ] && docker rm -f "$name" >/dev/null 2>&1'])
        self.assertIn('name="shipcheck-desktop-external-smoke-$$-$(date +%s)"', self.code)

    def test_nothing_is_removed_before_the_run_was_launched_by_this_invocation(self):
        launch = self.code.index('--name "$name" desktop-external')
        self.assertLess(launch, self.code.index("launched=1"), "set after the launch")
        self.assertEqual(self.code.count("launched=1"), 1)
        self.assertRegex(self.code, r"(?m)^launched=$")
        self.assertLess(re.search(r"(?m)^launched=$", self.code).start(), self.code.index("cleanup()"))
        self.assertRegex(self.code, r"(?m)^pid=\$!\nlaunched=1$")

    def test_the_trap_covers_exit_and_the_two_signals_and_the_job_is_killed_by_its_pid(self):
        self.assertRegex(self.code, r"(?m)^trap cleanup EXIT$")
        self.assertRegex(self.code, r"(?m)^trap 'exit 130' INT TERM$")
        self.assertIn('[ -n "$pid" ] && kill "$pid" 2>/dev/null', self.code)
        self.assertRegex(self.code, r"(?m)^pid=\$!$")

    def test_the_files_of_the_run_are_private_to_the_user(self):
        self.assertRegex(self.code, r"(?m)^umask 077")
        self.assertLess(self.code.index("umask 077"), self.code.index("mktemp -d"))

    def test_the_desktop_service_is_run_through_compose_with_the_files_of_the_desktop_lane(self):
        self.assertIn("--project-directory desktop -f desktop/docker-compose.yml -f desktop/docker-compose.external.yml", self.code)
        self.assertIn('run -T --no-deps --quiet-pull --quiet-build --name "$name" desktop-external', self.code)
        self.assertNotIn("run --rm -T --no-deps --quiet-pull", self.code)  # a --rm container can be gone before it is inspected
        self.assertIn("SHIPCHECK_EXTERNAL_NETWORK=$network", self.code)

    def test_every_exit_code_of_the_readme_has_a_key(self):
        for code, key in ((20, "config_invalid"), (21, "electron_failed"), (22, "backend_unreachable"), (23, "backend_not_ready"),
                          (24, "backend_mismatch"), (25, "token_rejected"), (26, "host_refused"), (27, "origin_refused"),
                          (28, "page_call_failed"), (29, "page_call_missing"), (30, "preflight_mismatch")):
            self.assertRegex(self.code, rf"(?m)^\s+{code}\) echo {key} ;;$")


class ExitCodeTable(unittest.TestCase):
    """The codes and keys of the script are those of the table "Exit codes" of desktop/README.md (the desktop lane's)."""

    README = ROOT / "desktop" / "README.md"

    @classmethod
    def setUpClass(cls):
        assert cls.README.exists(), "desktop/README.md must be mounted read-only into infra-tools (docker-compose.yml)"
        text = cls.README.read_text(encoding="utf-8")
        cls.table = {int(code): key for code, key in re.findall(r"(?m)^\| (\d+) \| `([a-z_]+)` \|", text)}
        cls.script = {int(code): key for code, key in re.findall(r"(?m)^\s+(\d+)\) echo \"?([a-z_]+)\b", SCRIPT.read_text(encoding="utf-8"))}

    def test_the_readme_table_was_read(self):
        self.assertEqual(sorted(self.table), [0, 1] + list(range(20, 31)), self.table)

    def test_every_code_of_the_table_has_the_same_key_in_the_script(self):
        for code, key in self.table.items():
            with self.subTest(code=code):
                self.assertEqual(self.script.get(code), key)

    def test_the_script_has_no_code_the_table_lacks_but_the_container_level_ones(self):
        self.assertEqual(sorted(set(self.script) - set(self.table)), [2, 64], "2 and 64 are the container's (desktop/README.md, below the table)")


if __name__ == "__main__":
    unittest.main()
