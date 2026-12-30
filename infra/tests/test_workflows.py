"""Structure rules for .github/workflows that actionlint does not check (task X1).

These are the infra lane rules of AGENTS.md: minimal permissions, a timeout on every
job, actions pinned by commit SHA, CI that only calls `make` targets, no secrets.
The workflows use a small, regular YAML subset, so plain text matching is enough.
Run with `make test-infra`.
"""
import hashlib
import re
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
RELEASE = ROOT / ".github" / "workflows" / "release.yml"
# The release workflow (X4) is the one that differs on purpose: tags only, and a job with write access. It has its own tests.
# The on-demand Windows smoke (X7) is the other one: workflow_dispatch only and one PowerShell script. It has its own tests.
SMOKE = ROOT / ".github" / "workflows" / "windows-smoke.yml"
WORKFLOWS = sorted(path for path in (ROOT / ".github" / "workflows").glob("*.y*ml") if path not in (RELEASE, SMOKE))
# The one `run:` line that is not `make`: the D5 script, from the repository checkout, on the Windows runner (X7).
# The installer is found in the folder of the downloaded artifact and the work folder is the runner's short temp folder.
SMOKE_RUN = ("powershell -NoProfile -ExecutionPolicy Bypass -File desktop\\scripts\\smoke-windows.ps1"
             " -ReleaseDir release-files -WorkDir $env:RUNNER_TEMP -KeepWorkDir")
SMOKE_RUN_LINE = re.compile(r"^        run: " + re.escape(SMOKE_RUN) + r"$")
LANES = {"backend": "test-backend", "frontend": "test-frontend", "desktop": "test-desktop", "exporters": "test-exporters"}
COMMON_PATHS = {"VERSION", "Makefile", "docker-compose*.yml", ".env.example"}
# Folders, contracts (AGENTS.md "Contracts") and shared inputs each lane's tests depend on.
LANE_INPUTS = {
    "backend": {
        "backend/**",
        "docs/api.md", "docs/api.openapi.yaml", "docs/module-interface.md", "docs/manifest.md",
        "docs/input-sequence.md", "docs/desktop.md", "docs/i18n.md",
    },
    "frontend": {
        "frontend/**",
        "docs/api.md", "docs/api.openapi.yaml", "docs/i18n.md", "docs/input-sequence.md",
        "docs/desktop.md", "logos/**",
    },
    "desktop": {
        "desktop/**", "frontend/**",
        "docs/desktop.md", "docs/api.md", "docs/api.openapi.yaml", "docs/i18n.md", "logos/**",
    },
    # X19: the conformance vectors are pinned to the sizes and hashes the seven format documents print.
    "exporters": {
        "exporters/**", "docs/exporters.md",
        "docs/manifest.md", "docs/input-sequence.md", "docs/performance-budget.md", "docs/audio-cues.md",
        "docs/ui-contrast.md", "docs/layout-stress.md", "docs/session-stability.md",
    },
}
TAG_PATTERN = "v[0-9]+.[0-9]+.[0-9]+.[0-9]+"
# A `run:` line is `make`, then targets, and at the end the variables of the Makefile CI may set, each with the one value
# CI uses (EXTERNAL=1; X10: FRONTEND=0 E2E_DB=1 E2E_SLOWMO=0 E2E_VIDEO=0). None of them can replace a command.
# Anchored on the left too, so text after a `#` or a `|` cannot pass for a make command.
RUN_LINE = re.compile(r"^\s*(?:- )?run: make( -k)?( [a-z][a-z0-9-]*)+( (?:EXTERNAL=1|FRONTEND=0|E2E_DB=1|E2E_SLOWMO=0|E2E_VIDEO=0))*$")


def trigger_paths(text, event):
    """The `paths:` list of one `on:` event (push or pull_request)."""
    block = re.search(rf"^  {event}:\n((?:    .*\n|\n)*)", text, re.M)
    if not block:
        return None
    paths = re.search(r"^    paths:\n((?:      - .*\n)+)", block.group(1), re.M)
    if not paths:
        return None
    return [re.sub(r"^      - '(.*)'\s*$", r"\1", line) for line in paths.group(1).splitlines()]


def jobs(text):
    """Job id -> its text, for the 2-space keys under `jobs:`."""
    body = text.split("\njobs:\n", 1)[1]
    parts = re.split(r"^  ([a-z][a-z0-9_-]*):\s*$", body, flags=re.M)
    return dict(zip(parts[1::2], parts[2::2]))


def exporter_split_files():
    """exporters/Makefile, the root Makefile and the Exporters workflow, with LF."""
    return tuple((ROOT / name).read_text(encoding="utf-8").replace("\r\n", "\n")
                 for name in ("exporters/Makefile", "Makefile", ".github/workflows/exporters.yml"))


# The one shape a root recipe of an exporter job may have, and the one of a `test-*` part of the lane: no comment, `-`,
# `echo`, `|| true` or second command fits, so what is listed is what runs.
JOB_RECIPE = re.compile(r"\t@\$\(MAKE\) -k --no-print-directory -C exporters((?: [a-z][a-z0-9-]*)+)")
PART_RECIPE = re.compile(r"\t@\$\(([A-Z][A-Z0-9_]*)\)")
# What such a variable, and COMPOSE under it, must be: an undefined, empty or `true` runner would leave its part green.
LANE_COMPOSE = "COMPOSE := docker compose -p shipcheck -f docker-compose.exporters.yml"
# The two checks are accepted in their known forms only; a new form is red until it is allowed here. A command of
# check-compose is one script of tools/ with plain words, alone or fed by the Compose configuration.
CHECK_COMPOSE_LINE = re.compile(r"\t@(?:\$\(COMPOSE\) config \| )?sh tools/[a-z0-9-]+\.sh(?: [A-Za-z0-9_.-]+)*")
# check-help, word for word; only the list of target names may change.
CHECK_HELP_RECIPE = re.compile("\n".join((
    re.escape("\t@out=\"$$($(MAKE) --no-print-directory help)\" || exit 1; \\"),
    re.escape("\tfor name in") + r"(?: [a-z][a-z0-9-]*)+" + re.escape("; do \\"),
    re.escape("\t  printf '%s\\n' \"$$out\" | grep -q \"^  $$name \" || "
              "{ echo \"make help does not name the target $$name\" >&2; exit 1; }; \\"),
    re.escape("\tdone"),
)))


def make_rules(makefile, target):
    """(rest of the rule line, recipe lines) of every rule that names `target`."""
    rules = re.findall(rf"(?m)^(?:[\w.%-]+[ \t]+)*{re.escape(target)}(?:[ \t]+[\w.%-]+)*[ \t]*::?(?!=)(.*)\n"
                       r"((?:(?:\t|#).*\n|\n)*)", makefile)
    # A commented-out command (`#<tab>...` or `# $(...)`) stays a recipe line, so that the shapes refuse it.
    return [(rest, re.findall(r"(?m)^(?:\t|#\t|#[ \t]*[@+-]*\$\().*$", body)) for rest, body in rules]


def assignments(makefile, name):
    """Every line outside recipes and comments that names a variable other than by reading it: `:=`, `define`, `eval` and so on."""
    return [line for line in makefile.split("\n")
            if not line.startswith(("\t", "#")) and re.search(rf"(?<!\$\()(?<![\w.]){name}(?!\w)", line)]


def one_recipe(makefile, target):
    """The recipe lines of the only rule of `target`; None when there is not exactly one plain rule."""
    rules = make_rules(makefile, target)
    if len(rules) != 1 or rules[0][0].strip():
        return None
    return rules[0][1]


def exporter_split_problems(lane, root, workflow):
    """Why the jobs of the Exporters workflow are not exactly the prerequisites of `test` in exporters/Makefile (X30)."""
    # Every rule that names `test`, not only the first: make adds up the prerequisites of all of them.
    rules = re.findall(r"(?m)^(?:[\w.-]+[ \t]+)*test(?:[ \t]+[\w.-]+)*[ \t]*::?(?!=)((?:.*\\\n)*.*)\n((?:\t.*\n)*)",
                       lane)
    problems = [] if len(rules) == 1 else [f"{len(rules)} rules name `test`: keep its parts in one rule"]
    wanted = [part for prerequisites, _ in rules for part in prerequisites.replace("\\\n", " ").split()]
    if any(recipe for _, recipe in rules):
        problems.append("`test` has a recipe, which no job can be seen to run")
    for line in re.findall(r"(?m)^ *(?:- )?(?:if|continue-on-error|shell|env|defaults|working-directory):.*$", workflow):
        problems.append(f"{line.strip()}: a step could be skipped, changed or left green")
    if re.search(r"(?m)^\.IGNORE\b", lane + "\n" + root):
        problems.append(".IGNORE: a red part would be green")
    for name in (r"\.ONESHELL", r"\.SHELLFLAGS", "SHELL", "MAKEFLAGS"):
        for line in assignments(lane, name) + assignments(root, name):
            problems.append(f"{line}: it changes how a recipe runs or fails")
    for line in re.findall(r"(?m)^[ \t]*[-s]?include\b.*$", lane):
        problems.append(f"{line}: the lane's variables must all be in exporters/Makefile")
    if assignments(lane, "COMPOSE") != [LANE_COMPOSE]:
        problems.append("COMPOSE: not the one definition of the lane's Compose command")

    for line in re.findall(r"(?m)^ *(?:- )?run:.*$", workflow):
        step = re.fullmatch(r"        run: make (info|test-exporters-[a-z-]+)", line)
        if not step:
            problems.append(f"{line.strip()}: not a plain `run: make <job target>` step")
        elif step.group(1) != "info":
            recipe = one_recipe(root, step.group(1))
            if recipe is None or len(recipe) != 1 or not JOB_RECIPE.fullmatch(recipe[0]):
                problems.append(f"{step.group(1)}: its recipe is not the one call of the lane's parts")

    for part in wanted:
        recipe = one_recipe(lane, part)
        if part.startswith("test-"):
            runs = [PART_RECIPE.fullmatch(line) for line in recipe or []]
            plain = runs and all(runs)
            for name in (run.group(1) for run in runs if run):
                defined = assignments(lane, name)
                if len(defined) != 1 or not re.fullmatch(rf"{name} := \$\(COMPOSE\) run --rm -T [a-z0-9-]+", defined[0]):
                    problems.append(f"{part}: {name} is not defined once as a `$(COMPOSE) run` of the lane")
        else:
            lines = [line for line in recipe or [] if not re.match(r"#|\t[@+ \t-]*#", line)]  # comments run nothing
            if part == "check-compose":
                plain = lines and all(CHECK_COMPOSE_LINE.fullmatch(line) for line in lines)
            else:  # any other part that is not `test-*` must be check-help, or it is red
                plain = part == "check-help" and CHECK_HELP_RECIPE.fullmatch("\n".join(lines))
        if not plain:
            problems.append(f"{part}: its recipe in exporters/Makefile runs nothing or can hide a failure")

    # Every line of every step, whatever its form (`run:`, `- run:`, a block); comments and names run nothing.
    called = []
    script = "\n".join(line for line in workflow.split("\n") if not re.match(r" *(#|(- )?name:)", line))
    for arguments in re.findall(r"(?<![\w-])make[ \t]+([^\n;&|]*)", script):
        words = arguments.split()
        direct = "exporters" in words  # make -C exporters <targets>
        for word in words[words.index("exporters") + 1 if direct else 0:]:
            if word in ("test", "test-exporters"):
                called += wanted
            elif direct:
                called += [] if word.startswith("-") else [word]
            else:
                for _, recipe in make_rules(root, word):
                    for match in filter(None, map(JOB_RECIPE.fullmatch, recipe)):
                        called += match.group(1).split()
    for part in sorted(set(wanted) | set(called)):
        if (wanted.count(part), called.count(part)) != (1, 1):
            problems.append(f"{part}: {wanted.count(part)} time(s) in `test`, {called.count(part)} in the jobs")
    return problems


class WorkflowRules(unittest.TestCase):
    def test_workflows_exist_for_every_lane_and_for_infra(self):
        names = {path.stem for path in WORKFLOWS}
        self.assertTrue({"backend", "frontend", "desktop", "exporters", "infra", "licenses", "security", "stack", "e2e"} <= names, names)

    def test_each_workflow(self):
        for path in WORKFLOWS:
            text = path.read_text(encoding="utf-8")
            with self.subTest(workflow=path.name):
                self.check_workflow(path, text)

    def check_workflow(self, path, text):
        self.assertNotIn("\r", text, "workflows keep LF")
        self.assertIn("\npermissions:\n  contents: read\n", text, "permissions: contents: read at top level")
        self.assertEqual(len(re.findall(r"^\s*permissions:", text, re.M)), 1, "no per-job permissions")
        self.assertNotRegex(text, r"(?i):\s*write\b", "no write permission")
        self.assertNotIn("secrets.", text, "X1 workflows use no secrets")
        self.assertNotIn("pull_request_target", text)
        self.assertRegex(
            text,
            r"\nconcurrency:\n  group: \$\{\{ github\.workflow \}\}-\$\{\{ github\.ref \}\}\n  cancel-in-progress: true\n",
        )
        for job_id, body in jobs(text).items():
            self.assertRegex(body, r"(?m)^    timeout-minutes: \d+$", f"{job_id}: timeout-minutes")
            self.assertRegex(body, r"(?m)^    runs-on: ubuntu-24\.04$", f"{job_id}: pinned runner")
        for line in re.findall(r"^\s*(?:- )?uses: .*$", text, re.M):
            self.assertRegex(line, r"uses: [\w.-]+/[\w./-]+@[0-9a-f]{40} # v\d+(\.\d+)+$", "pinned by full SHA + version")
        for line in re.findall(r"^\s*(?:- )?run: .*$", text, re.M):
            self.assertRegex(line, RUN_LINE, "CI only runs make targets")
        self.assertNotRegex(text, r"run: [|>]", "no multi-line scripts in YAML")

        push, pull = trigger_paths(text, "push"), trigger_paths(text, "pull_request")
        self.assertIsNotNone(push, "push has a paths filter")
        self.assertEqual(push, pull, "push and pull_request path filters stay identical")
        own = {f".github/workflows/{path.name}", ".github/**"}
        self.assertTrue(own & set(push), "a workflow runs when it changes")
        self.assertEqual(len(push), len(set(push)), "no duplicate path")
        self.assertIn("    branches: [main, dev]\n", text)
        # Path filters are not evaluated for tag pushes, so a tag runs every workflow.
        self.assertIn(f"    tags: ['{TAG_PATTERN}']\n", text)
        self.assertIn("\n  workflow_dispatch:\n", text)

    def test_lane_workflows_run_their_lane_target_on_the_lane_paths(self):
        for lane, target in LANES.items():
            text = (ROOT / ".github" / "workflows" / f"{lane}.yml").read_text(encoding="utf-8")
            with self.subTest(lane=lane):
                paths = set(trigger_paths(text, "push"))
                self.assertIn(f"{lane}/**", paths)
                self.assertTrue(COMMON_PATHS <= paths, COMMON_PATHS - paths)
                if lane != "exporters":  # X30: split into jobs, see test_the_exporter_jobs_run_every_part_of_the_lane_test_once
                    self.assertIn(f"run: make {target}\n", text)

    def test_exporters_lane_is_in_the_root_makefile(self):
        # X19, DECISIONS.md #51: the one lane added to LANES after #21, so test, version and the licence check include it.
        make = (ROOT / "Makefile").read_text(encoding="utf-8")
        self.assertRegex(make, r"(?m)^LANES := backend frontend desktop exporters$")

    def test_the_exporter_jobs_run_every_part_of_the_lane_test_once(self):
        # X30: the four jobs together are `make test-exporters`; no part is lost or run twice.
        self.assertEqual(exporter_split_problems(*exporter_split_files()), [])

    def test_the_exporter_split_check_fails_when_a_tree_is_added_dropped_or_run_twice(self):
        lane, root, workflow = exporter_split_files()
        rule = re.search(r"(?m)^test:.*$", lane).group(0)  # the mutations of the lane change this line only

        def mutated(new):
            return lane.replace(f"\n{rule}\n", f"\n{new}\n")

        def after_renpy(extra):
            line = "        run: make test-exporters-renpy\n"
            return workflow.replace(line, line + extra)

        call = "$(MAKE) -k --no-print-directory -C exporters test-renpy"

        def renpy_job(line):
            return root.replace(f"\t@{call}\n", f"\t{line}\n")

        def part(old, new):
            return lane.replace(old + "\n", new + "\n", 1)

        def variable(name, new):
            return re.sub(rf"(?m)^{name} :=.*$", lambda _: new, lane)

        def renpy_step(new):
            return workflow.replace("run: make test-exporters-renpy\n", new + "\n")

        cases = {
            "added": (mutated(rule + " test-love"), root, workflow, "test-love"),
            "dropped from the lane": (mutated(rule.replace(" test-unreal", "")), root, workflow, "test-unreal"),
            "dropped from a job": (lane, root.replace("test-unity test-unreal", "test-unity"), workflow, "test-unreal"),
            "twice": (lane, root.replace("test-monogame test-fna", "test-monogame test-fna test-renpy"), workflow, "test-renpy"),
            "a job gone": (lane, root, workflow.replace("        run: make test-exporters-renpy\n", ""), "test-renpy"),
            "a recipe in test": (mutated(rule + "\n\t@$(LOVE)"), root, workflow, "recipe"),
            "a second test rule": (mutated(rule + "\ntest: test-love"), root, workflow, "rule"),
            "again in a run block": (lane, root, after_renpy("      - run: |\n          make test-exporters-renpy\n"), "test-renpy"),
            "again through the lane": (lane, root, after_renpy("      - run: make -C exporters test-renpy\n"), "test-renpy"),
            "the whole lane again": (lane, root, after_renpy("      - run: make test-exporters\n"), "test-godot"),
            "a step that may fail": (lane, root, after_renpy("        continue-on-error: true\n"), "continue-on-error"),
            "a step that may be skipped": (lane, root, after_renpy("        if: false\n"), "if:"),
            "a commented-out root recipe": (lane, renpy_job("@# " + call), workflow, "test-renpy"),
            "a root recipe that ignores errors": (lane, renpy_job("-@" + call), workflow, "test-exporters-renpy"),
            "an echoed root recipe": (lane, renpy_job("@echo " + call), workflow, "test-renpy"),
            "a root recipe with || true": (lane, renpy_job("@" + call + " || true"), workflow, "test-exporters-renpy"),
            "a root recipe with ; true": (lane, renpy_job("@" + call + "; true"), workflow, "test-exporters-renpy"),
            "make replaced for one job": (lane, root + "test-exporters-renpy: MAKE := true\n", workflow, "test-exporters-renpy"),
            "errors ignored everywhere": (lane, root + ".IGNORE:\n", workflow, ".IGNORE"),
            "a commented-out lane recipe": (part("@$(RENPY)", "@# $(RENPY)"), root, workflow, "test-renpy"),
            "a lane recipe line commented at column 0": (part("\t@$(RENPY)", "#\t@$(RENPY)"), root, workflow, "test-renpy"),
            "a lane part with no command left": (part("\t@$(UNREAL)", "#\t@$(UNREAL)"), root, workflow, "test-unreal"),
            "a lane part that ignores errors": (part("@$(FNA)", "-@$(FNA)"), root, workflow, "test-fna"),
            "a lane part with || true": (part("@$(FNA)", "@$(FNA) || true"), root, workflow, "test-fna"),
            "a lane check that ignores errors": (part("@sh tools/check-curl-retry.sh selftest", "-@sh tools/check-curl-retry.sh selftest"),
                                                 root, workflow, "check-compose"),
            **{f"a lane check followed by {tail}": (part("@sh tools/check-curl-retry.sh selftest",
                                                         f"@sh tools/check-curl-retry.sh selftest{tail}"), root, workflow, "check-compose")
               for tail in ("; echo done", "; exit 0", " | cat", " &", " || echo", " > /dev/null", " $(true)", " && true")},
            **{f"check-help followed by {tail}": (part("\tdone", f"\tdone{tail}"), root, workflow, "check-help")
               for tail in ("; echo done", "; exit 0", " | cat", " &", " || echo")},
            "check-help whose test cannot fail": (part("exit 1; }; \\", "exit 0; }; \\"), root, workflow, "check-help"),
            "a lane part with a misspelt runner": (part("\t@$(GODOT)", "\t@$(GODTO)"), root, workflow, "GODTO"),
            "an empty runner": (variable("RENPY", "RENPY :="), root, workflow, "RENPY"),
            "a runner that is true": (variable("RENPY", "RENPY := true"), root, workflow, "RENPY"),
            "a runner defined again": (lane + "RENPY := true\n", root, workflow, "RENPY"),
            "a runner redefined for a pattern": (lane + "%: FNA := true\n", root, workflow, "FNA"),
            "a runner redefined by eval": (lane + "$(eval UNITY = true)\n", root, workflow, "UNITY"),
            "a runner defined by define": (lane + "define UNREAL\ntrue\nendef\n", root, workflow, "UNREAL"),
            "a Compose command that runs nothing": (variable("COMPOSE", "COMPOSE := true"), root, workflow, "COMPOSE"),
            "an included file": (lane + "include other.mk\n", root, workflow, "include"),
            **{f"{line} in the {where} Makefile": (lane + (line + "\n") * (where == "lane"),
                                                  root + (line + "\n") * (where == "root"), workflow, line.split()[0].rstrip(":"))
               for where in ("lane", "root")
               for line in (".ONESHELL:", ".SHELLFLAGS := -c", "SHELL := true", "override SHELL = true", "MAKEFLAGS += -n")},
            "an echoed step": (lane, root, renpy_step("run: echo make test-exporters-renpy"), "run:"),
            "a step with || true": (lane, root, renpy_step("run: make test-exporters-renpy || true"), "run:"),
            "a step with another shell": (lane, root, after_renpy("        shell: echo {0}\n"), "shell:"),
        }
        for name, (lane_text, root_text, workflow_text, word) in cases.items():
            with self.subTest(name):
                self.assertNotEqual((lane_text, root_text, workflow_text), (lane, root, workflow), "the mutation changed nothing")
                self.assertIn(word, " ".join(exporter_split_problems(lane_text, root_text, workflow_text)))

    def test_the_exporter_jobs_are_named_after_their_target_and_stay_within_45_minutes(self):
        workflow = exporter_split_files()[2]
        found = jobs(workflow)
        self.assertEqual(list(found), ["godot", "unity-unreal", "renpy", "monogame-fna"])
        for job, body in found.items():
            with self.subTest(job=job):
                self.assertIn(f"    name: make test-exporters-{job}\n", body)
                self.assertIn(f"        run: make test-exporters-{job}\n", body)
                self.assertLessEqual(int(re.search(r"(?m)^    timeout-minutes: (\d+)$", body).group(1)), 45)
                self.assertNotRegex(body, r"(?m)^ +(?:- )?(needs|if|continue-on-error):")  # job or step

    def test_each_lane_runs_when_a_contract_or_input_it_consumes_changes(self):
        for lane, required in LANE_INPUTS.items():
            text = (ROOT / ".github" / "workflows" / f"{lane}.yml").read_text(encoding="utf-8")
            with self.subTest(lane=lane):
                missing = required - set(trigger_paths(text, "push"))
                self.assertFalse(missing, f"{lane}.yml does not trigger on {sorted(missing)}")
                self.assertEqual(trigger_paths(text, "push"), trigger_paths(text, "pull_request"))

    def test_every_checkout_drops_the_token_after_cloning(self):
        for path in WORKFLOWS:
            text = path.read_text(encoding="utf-8")
            steps = re.split(r"(?m)^      - name:", text)[1:]
            checkouts = [step for step in steps if "uses: actions/checkout@" in step]
            with self.subTest(workflow=path.name):
                self.assertTrue(checkouts, "every job checks the repository out")
                for step in checkouts:
                    self.assertIn("persist-credentials: false", step)
                self.assertEqual(text.count("actions/checkout@"), len(checkouts))

    def test_infra_and_license_workflows(self):
        infra = (ROOT / ".github" / "workflows" / "infra.yml").read_text(encoding="utf-8")
        self.assertIn("run: make -k check-infra\n", infra)
        self.assertTrue({"infra/**", ".github/**"} <= set(trigger_paths(infra, "push")))
        # `make check-stack` merges the root files with the lane files, so a change to either runs the job.
        for event in ("push", "pull_request"):
            with self.subTest(event=event):
                paths = set(trigger_paths(infra, event))
                self.assertTrue(COMMON_PATHS <= paths, paths)
                self.assertTrue({"backend/docker-compose.backend.yml", "frontend/docker-compose.yml"} <= paths, paths)
                # Documents that infra/tests read: the exit-code table of the desktop lane and the samples of the manifest, of the
                # Performance Budget captures and of the Audio Cues logs (test_perf_samples.py and test_audio_samples.py compare the generated
                # files with their section 8).
                self.assertTrue({"docs/manifest.md", "docs/performance-budget.md", "docs/audio-cues.md", "docs/ui-contrast.md", "docs/layout-stress.md", "docs/session-stability.md", "desktop/README.md"} <= paths, paths)
                self.assertIn("exporters/Makefile", paths)  # X30: a tree added there must run the guard of the exporter jobs
        self.assertEqual(trigger_paths(infra, "push"), trigger_paths(infra, "pull_request"))
        licenses = (ROOT / ".github" / "workflows" / "licenses.yml").read_text(encoding="utf-8")
        self.assertIn("run: make -k license-check notices-check\n", licenses)
        paths = set(trigger_paths(licenses, "push"))
        self.assertTrue({"THIRD_PARTY_NOTICES.md", "DECISIONS.md", "infra/**"} <= paths)
        self.assertTrue({"frontend/package-lock.json", "desktop/package-lock.json", "backend/**/pom.xml"} <= paths)
        self.assertIn("exporters/Makefile", paths)  # X19: the lane publishes an empty inventory through its Makefile

    def test_security_workflow_runs_the_scanners_on_the_whole_history_and_every_week(self):
        text = (ROOT / ".github" / "workflows" / "security.yml").read_text(encoding="utf-8")
        self.assertIn("run: make -k security security-selftest\n", text)
        # The secret scan of the history needs every commit: a shallow clone would scan the last one only.
        self.assertRegex(text, r"(?s)uses: actions/checkout@[0-9a-f]{40} # v\S+\n        with:\n(          .*\n)*?          fetch-depth: 0\n")
        # New advisories appear without a change in the repository, so a schedule runs it anyway.
        self.assertRegex(text, r"(?m)^  schedule:\n    - cron: '[0-9*/, -]+ [0-9*/, -]+ \* \* [0-6]'\n")
        for event in ("push", "pull_request"):
            with self.subTest(event=event):
                paths = set(trigger_paths(text, event))
                self.assertTrue({"backend/**", "frontend/**", "desktop/**", "exporters/**", "infra/**", ".github/**"} <= paths, paths)
                self.assertTrue(COMMON_PATHS <= paths, COMMON_PATHS - paths)
        self.assertIn("timeout-minutes: 60\n", text)  # the cold build of the backend image and of the two tool images

    def test_stack_workflow_runs_the_integrated_environment_and_the_electron_run_and_always_cleans_up(self):
        text = (ROOT / ".github" / "workflows" / "stack.yml").read_text(encoding="utf-8")
        runs = re.findall(r"^\s*run: (.*)$", text, re.M)
        self.assertEqual(runs, [
            "make info", "make env", "make frontend-build", "make desktop-image", "make samples",
            "make cache-buildkit-seed", "make -k up smoke smoke-exporters smoke-external EXTERNAL=1", "make cache-buildkit-save",
            "make down EXTERNAL=1",
        ])
        # The environment is made before anything reads it, the builds before the stack, the stack before the run.
        self.assertLess(runs.index("make env"), runs.index("make frontend-build"))
        self.assertLess(runs.index("make desktop-image"), runs.index("make -k up smoke smoke-exporters smoke-external EXTERNAL=1"))
        # The sample builds exist before the stack is smoked: the Build Integrity smoke reads them (X3 stage 2).
        self.assertLess(runs.index("make samples"), runs.index("make -k up smoke smoke-exporters smoke-external EXTERNAL=1"))
        # The last step runs whatever happened before it, and nothing else does.
        steps = re.split(r"(?m)^      - name:", text)[1:]
        # (the BuildKit cache dump and save, X1d, run `always() && <cache miss>`: they are not clean-up steps)
        self.assertEqual([bool(re.search(r"if: always\(\)$", step, re.M)) for step in steps], [False] * (len(steps) - 1) + [True])
        self.assertIn("make down", steps[-1])
        for forbidden in ("docker", "prune", "secrets."):
            self.assertNotIn(forbidden, "\n".join(runs), forbidden)
        self.assertNotIn("docker compose config", text)  # it would print the generated session token into the log
        self.assertIn("timeout-minutes: 45\n", text)
        for event in ("push", "pull_request"):
            with self.subTest(event=event):
                paths = set(trigger_paths(text, event))
                # X20: the exporter fixture is run through the stack, so a change to the exporters is a trigger
                self.assertTrue({"backend/**", "frontend/**", "desktop/**", "exporters/**", "docs/**", "infra/**", ".github/**"} <= paths, paths)
                self.assertTrue(COMMON_PATHS <= paths, COMMON_PATHS - paths)
        self.assertNotIn("schedule:", text)  # no advisory database is read here, so nothing changes without a commit

    def test_the_e2e_workflow_builds_then_runs_the_ui_without_pauses_and_keeps_the_evidence_of_a_failure(self):
        # X10: `make e2e` against the stack with the throwaway database, on every push to dev and main, pull request and on demand.
        text = (ROOT / ".github" / "workflows" / "e2e.yml").read_text(encoding="utf-8")
        up = "make up FRONTEND=0 EXTERNAL=1 E2E_DB=1"
        run = "make e2e FRONTEND=0 EXTERNAL=1 E2E_DB=1 E2E_SLOWMO=0 E2E_VIDEO=0"
        runs = re.findall(r"^\s*run: (.*)$", text, re.M)
        self.assertEqual(runs, [
            "make info", "make env", "make frontend-build", "make desktop-image", "make samples", "make cache-buildkit-seed",
            up, run, "make cache-buildkit-save", "make down EXTERNAL=1 E2E_DB=1",
        ])
        self.assertLess(runs.index("make env"), runs.index("make frontend-build"))
        self.assertLess(runs.index("make desktop-image"), runs.index(up))
        self.assertLess(runs.index("make samples"), runs.index(up))  # the run opens the samples through the backend
        self.assertLess(runs.index("make cache-buildkit-seed"), runs.index(up))  # the Maven cache is loaded before the backend image builds
        self.assertLess(runs.index(up), runs.index(run))
        # The run is for CI: no pause (nobody watches) and no recording; no flag that weakens the Chromium or Electron sandbox.
        self.assertIn("E2E_SLOWMO=0", run)
        self.assertIn("E2E_VIDEO=0", run)
        for flag in ("no-sandbox", "disable-gpu-sandbox", "disable-setuid-sandbox", "disable-web-security", "--privileged", "--user root"):
            self.assertNotIn(flag, text, flag)
        for forbidden in ("docker", "prune", "secrets.", "E2E_UID", "E2E_GID"):  # uid and gid come from `id` inside infra/scripts/e2e.sh
            self.assertNotIn(forbidden, "\n".join(runs), forbidden)
        self.assertNotIn("secrets.", text)
        self.assertNotIn("docker compose config", text)  # it would print the generated session token into the log
        # Triggers: pushes to dev and main, pull requests, on demand; the path filters of the inputs of the run, identical for both events.
        self.assertIn("    branches: [main, dev]\n", text)
        self.assertIn("\n  workflow_dispatch:\n", text)
        self.assertNotIn("schedule:", text)
        for event in ("push", "pull_request"):
            with self.subTest(event=event):
                paths = set(trigger_paths(text, event))
                self.assertTrue({"backend/**", "frontend/**", "desktop/**", "infra/**", "docs/input-sequence.md", "docs/manifest.md",
                                 "docs/performance-budget.md", "docs/audio-cues.md", "docs/ui-contrast.md", "docs/layout-stress.md", "docs/session-stability.md", ".github/workflows/e2e.yml"} <= paths, paths)
                self.assertTrue(COMMON_PATHS <= paths, COMMON_PATHS - paths)
        # The cache restore comes after the builds and the samples, and the clean-up is the one step that always runs last.
        steps = re.split(r"(?m)^      - name:", text)[1:]
        self.assertIn("actions/cache/restore@", steps[6])
        self.assertEqual([bool(re.search(r"^        if: always\(\)$", st, re.M)) for st in steps].count(True), 1)
        self.assertRegex(steps[-1], r"(?m)^        if: always\(\)\n        run: make down EXTERNAL=1 E2E_DB=1\n$")
        # The evidence of a failure: one upload, only on failure, of the screenshots and the report, short retention.
        upload = [st for st in steps if "actions/upload-artifact@" in st]
        self.assertEqual(len(upload), 1)
        self.assertIn("        if: failure()\n", upload[0])
        self.assertIn("          path: infra/reports/e2e/\n", upload[0])
        self.assertRegex(upload[0], r"retention-days: \d+")
        self.assertLess(text.index("actions/upload-artifact@"), text.index("make down"))
        self.assertIn("timeout-minutes: 45\n", text)  # a cold runner builds four images and the frontend (stack.yml has the same)
        # The pinned actions are the very ones of the other workflows.
        pins = {}
        for other in (*WORKFLOWS, RELEASE, SMOKE):
            if other.stem == "e2e":
                continue
            for action, sha, version in re.findall(r"uses: ([\w./-]+)@([0-9a-f]{40}) # (v\S+)", other.read_text(encoding="utf-8")):
                pins.setdefault(action, set()).add((sha, version))
        found = re.findall(r"uses: ([\w./-]+)@([0-9a-f]{40}) # (v\S+)", text)
        self.assertEqual([a for a, _, _ in found], ["actions/checkout", "actions/cache/restore", "actions/cache/save", "actions/upload-artifact"])
        for action, sha, version in found:
            with self.subTest(action=action):
                self.assertEqual(pins.get(action), {(sha, version)}, "the same pin as every other workflow")

    def test_the_release_workflow_runs_on_version_tags_only_and_only_the_publish_job_can_write(self):
        text = RELEASE.read_text(encoding="utf-8")
        self.assertNotIn("\r", text)
        self.assertIn(f"on:\n  push:\n    tags: ['{TAG_PATTERN}']\n\npermissions:", text)  # nothing but the tag push
        for event in ("pull_request", "branches:", "workflow_dispatch", "schedule", "pull_request_target", "workflow_run"):
            self.assertNotIn(event, text, event)
        self.assertIn("\npermissions:\n  contents: read\n", text)
        self.assertEqual(re.findall(r"(?m)^\s*([a-z-]+: write)\b", text), ["contents: write"])  # one write, and it is this one
        self.assertEqual(len(re.findall(r"^\s*permissions:", text, re.M)), 3)  # top level, windows-smoke (read), publish (write)
        self.assertRegex(text, r"(?ms)^  publish:\n.*^    permissions:\n      contents: write\n")
        parts = jobs(text)
        self.assertEqual(sorted(parts), ["build", "publish", "windows-smoke"])
        self.assertNotIn("write", parts["build"])
        self.assertNotIn("permissions:", parts["build"])
        self.assertIn("    needs: build\n", parts["windows-smoke"])
        self.assertIn("    permissions:\n      contents: read\n", parts["windows-smoke"])
        self.assertNotIn("write", parts["windows-smoke"])
        self.assertIn("    needs: [build, windows-smoke]\n", parts["publish"], "no draft unless Windows passed")
        self.assertNotIn("actions/checkout", parts["publish"], "the job with the write token runs no repository code")
        self.assertNotRegex(parts["publish"], r"(?m)^\s*(?:- )?run:", "and no command at all")
        for job_id, body in parts.items():
            self.assertRegex(body, r"(?m)^    timeout-minutes: \d+$", job_id)
            runner = "windows-2025" if job_id == "windows-smoke" else r"ubuntu-24\.04"
            self.assertRegex(body, rf"(?m)^    runs-on: {runner}$", job_id)
        self.assertRegex(text, r"\nconcurrency:\n  group: \$\{\{ github\.workflow \}\}-\$\{\{ github\.ref \}\}\n")
        self.assertNotIn("cancel-in-progress: true", text)  # a second tag must not cancel a release being built

    def test_the_release_workflow_pins_its_actions_and_calls_only_make_targets_with_no_secret(self):
        text = RELEASE.read_text(encoding="utf-8")
        uses = re.findall(r"^\s*(?:- )?uses: (.*)$", text, re.M)
        self.assertEqual([u.split("@")[0] for u in uses],
                         ["actions/checkout", "actions/cache/restore", "actions/cache/save", "actions/upload-artifact",
                          "actions/checkout", "actions/download-artifact", "actions/upload-artifact",
                          "actions/download-artifact", "softprops/action-gh-release"])
        for line in re.findall(r"^\s*(?:- )?uses: .*$", text, re.M):
            self.assertRegex(line, r"uses: [\w.-]+/[\w./-]+@[0-9a-f]{40} # v\d+(\.\d+)+$")
        runs = re.findall(r"^\s*(?:- )?run: (.*)$", text, re.M)
        self.assertEqual(runs, ["make info", "make release-check", "make cache-buildkit-seed", "make release-build",
                                "make release-exporters", "make cache-buildkit-save", "make release-published",
                                "make release-notes", SMOKE_RUN])
        for line in re.findall(r"^\s*(?:- )?run: .*$", text, re.M):
            if "smoke-windows.ps1" in line:
                self.assertRegex(line, SMOKE_RUN_LINE)  # the one exception, narrowly
            else:
                self.assertRegex(line, RUN_LINE)
        self.assertEqual(text.count("-RequireNonElevated"), 0, "a runner's user is an administrator")
        self.assertNotRegex(text, r"run: [|>]")
        self.assertNotIn("secrets.", text)
        code = "\n".join(line for line in text.splitlines() if not line.lstrip().startswith("#"))
        self.assertNotRegex(code, r"(?i)\b(?:token|password|api[_-]?key)\s*:")  # GITHUB_TOKEN is the action's default, never passed
        self.assertIn("persist-credentials: false", text)
        # The tag reaches the commands through `env:`, never inside a command line (it is text a pusher chooses).
        self.assertEqual(text.count("${{ github.ref_name }}"), 3)  # two env entries and the name of the Release
        for step in re.split(r"(?m)^      - name:", text)[1:]:
            if "RELEASE_TAG: ${{ github.ref_name }}" in step:
                self.assertRegex(step, r"(?m)^        env:\n          RELEASE_TAG: \$\{\{ github\.ref_name \}\}\n        run: make release-")

    def test_the_release_workflow_checks_first_builds_in_docker_and_makes_a_draft_of_the_four_kinds_of_file(self):
        text = RELEASE.read_text(encoding="utf-8")
        runs = re.findall(r"^\s*run: (.*)$", text, re.M)
        self.assertLess(runs.index("make release-check"), runs.index("make release-build"))
        self.assertLess(runs.index("make release-build"), runs.index("make release-notes"))
        self.assertIn("draft: true", text)
        self.assertIn("fail_on_unmatched_files: true", text)
        self.assertIn("if-no-files-found: error", text)
        for pattern in ("*.AppImage", "*.deb", "*-setup.exe", "SHA256SUMS.txt"):
            self.assertEqual(len(re.findall(rf"(?m)^            .*{re.escape(pattern)}$", text)), 2, pattern)  # uploaded and released
        self.assertIn("body_path: release-files/RELEASE_NOTES.md", text)
        self.assertEqual(len(re.findall(r"(?m)^            .*shipcheck-godot-\*\.zip$", text)), 2)  # X21: uploaded and released
        self.assertEqual(len(re.findall(r"(?m)^            .*shipcheck-godot3-\*\.zip$", text)), 2)  # X26: uploaded and released
        self.assertEqual(len(re.findall(r"(?m)^            .*shipcheck-unity-\*\.tgz$", text)), 2)  # X22: uploaded and released
        self.assertEqual(len(re.findall(r"(?m)^            .*shipcheck-unreal-\*\.zip$", text)), 2)  # X27: uploaded and released
        self.assertEqual(len(re.findall(r"(?m)^            .*shipcheck-renpy-\*\.zip$", text)), 2)  # X28: uploaded and released
        self.assertEqual(len(re.findall(r"(?m)^            .*shipcheck-monogame-\*\.zip$", text)), 2)  # X29: uploaded and released
        make = (ROOT / "infra" / "release.mk").read_text(encoding="utf-8")
        self.assertIn("$(MAKE) --no-print-directory -C desktop package package-test", make)
        self.assertNotIn("docker ", text)

    def test_the_release_attaches_the_godot_exporter_asset_after_the_installers_and_publishes_nowhere_else(self):
        text = RELEASE.read_text(encoding="utf-8")
        build = jobs(text)["build"]
        runs = re.findall(r"^\s*run: (.*)$", build, re.M)
        self.assertLess(runs.index("make release-build"), runs.index("make release-exporters"))  # the sums file exists first
        self.assertLess(runs.index("make release-exporters"), runs.index("make release-notes"))
        self.assertEqual(runs.count("make release-exporters"), 1)
        publish = jobs(text)["publish"]
        self.assertIn("release-files/shipcheck-godot-*.zip", publish)
        self.assertIn("release-files/shipcheck-godot3-*.zip", publish)  # X26
        self.assertIn("release-files/shipcheck-unreal-*.zip", publish)  # X27
        self.assertIn("release-files/shipcheck-renpy-*.zip", publish)  # X28
        self.assertIn("release-files/shipcheck-monogame-*.zip", publish)  # X29
        self.assertIn("release-files/shipcheck-unity-*.tgz", publish)
        self.assertIn("draft: true", publish)  # the owner publishes
        self.assertIn("fail_on_unmatched_files: true", publish)  # a missing zip fails the draft
        code = "\n".join(line for line in text.splitlines() if not line.lstrip().startswith("#"))
        self.assertNotRegex(code, r"(?i)asset.?library|openupm|assetstore|fab\.com|npm publish|registry")
        make = (ROOT / "infra" / "release.mk").read_text(encoding="utf-8")
        self.assertIn("$(MAKE) --no-print-directory -C exporters package package-godot3 package-unreal package-renpy package-unity package-monogame SHIPCHECK_VERSION=$(VER)", make)
        self.assertIn("sh infra/scripts/release-exporters.sh $(VER) $(EXPORTERS_DIST)", make)
        self.assertIn(".PHONY: release-check release-build release-windows release-notes release-published release-exporters", make)
        script = (ROOT / "infra" / "scripts" / "release-exporters.sh").read_text(encoding="utf-8")
        self.assertNotIn("\r", script)
        for forbidden in ("curl", "wget", "docker", "gh ", "git "):
            self.assertNotIn(forbidden, script)
        self.assertIn("shipcheck-godot-$version.zip", script)
        self.assertIn("shipcheck-godot3-$version.zip", script)
        self.assertIn("shipcheck-unreal-$version.zip", script)  # X27
        self.assertIn("shipcheck-renpy-$version.zip", script)  # X28
        self.assertIn("shipcheck-monogame-$version.zip", script)  # X29
        self.assertIn("shipcheck-unity-$version.tgz", script)

    def test_the_exporter_release_script_adds_one_sorted_checksum_line_and_replaces_a_repeat(self):
        sh = shutil.which("sh")
        if not sh or not shutil.which("sha256sum"):
            self.skipTest("needs sh and sha256sum (the runner has both)")
        script = ROOT / "infra" / "scripts" / "release-exporters.sh"
        with tempfile.TemporaryDirectory() as tmp:
            work = Path(tmp)
            (work / "desktop" / "release").mkdir(parents=True)
            (work / "exporters" / "dist").mkdir(parents=True)
            sums = work / "desktop" / "release" / "SHA256SUMS.txt"
            sums.write_text(f"{'a' * 64}  ShipCheck-1.0.0.0.AppImage\n{'b' * 64}  ShipCheck-1.0.0.0-win-x64-setup.exe\n",
                            encoding="utf-8")

            def run(version):
                return subprocess.run([sh, str(script), version], cwd=work, capture_output=True, text=True)

            missing = run("1.0.0.0")
            self.assertNotEqual(missing.returncode, 0)
            self.assertIn("is missing", missing.stderr)
            for bad in ("1.0.0", "1.0.0.0.0", "1.0.x.0", "1..0.0", "../1.0.0.0"):
                refused = run(bad)
                self.assertNotEqual(refused.returncode, 0, bad)
                self.assertIn("MAJOR.MINOR.PATCH.BUILD", refused.stderr, bad)
            asset = work / "exporters" / "dist" / "shipcheck-godot-1.0.0.0.zip"
            asset.write_bytes(b"zip one")
            godot3 = work / "exporters" / "dist" / "shipcheck-godot3-1.0.0.0.zip"
            unreal = work / "exporters" / "dist" / "shipcheck-unreal-1.0.0.0.zip"
            renpy = work / "exporters" / "dist" / "shipcheck-renpy-1.0.0.0.zip"
            monogame = work / "exporters" / "dist" / "shipcheck-monogame-1.0.0.0.zip"
            unity = work / "exporters" / "dist" / "shipcheck-unity-1.0.0.0.tgz"
            before = sums.read_bytes()
            unity.write_bytes(b"tgz one")
            for missing_one in ("godot3", "unreal", "renpy", "unity", "monogame", "godot"):  # X26, X27, X28, X29: any single asset missing: fail, never half a release
                godot3.write_bytes(b"zip3 one")
                unreal.write_bytes(b"zipu one")
                renpy.write_bytes(b"zipr one")
                unity.write_bytes(b"tgz one")
                monogame.write_bytes(b"zipm one")
                asset.write_bytes(b"zip one")
                {"godot3": godot3, "unreal": unreal, "renpy": renpy, "unity": unity, "monogame": monogame, "godot": asset}[missing_one].unlink()
                refused = run("1.0.0.0")
                self.assertNotEqual(refused.returncode, 0, missing_one)
                self.assertIn("is missing", refused.stderr, missing_one)
                for left in ("shipcheck-godot-1.0.0.0.zip", "shipcheck-godot3-1.0.0.0.zip", "shipcheck-unreal-1.0.0.0.zip", "shipcheck-renpy-1.0.0.0.zip", "shipcheck-unity-1.0.0.0.tgz", "shipcheck-monogame-1.0.0.0.zip"):
                    self.assertFalse((work / "desktop" / "release" / left).exists(), (missing_one, left))
                self.assertEqual(sums.read_bytes(), before, missing_one)  # no new line, byte for byte
            asset.write_bytes(b"zip one")
            godot3.write_bytes(b"zip3 one")
            unreal.write_bytes(b"zipu one")
            renpy.write_bytes(b"zipr one")
            unity.write_bytes(b"tgz one")
            monogame.write_bytes(b"zipm one")
            for _ in range(2):  # the second run changes nothing: idempotent
                done = run("1.0.0.0")
                self.assertEqual(done.returncode, 0, done.stderr)
            asset.write_bytes(b"zip two")
            godot3.write_bytes(b"zip3 two")
            unreal.write_bytes(b"zipu two")
            renpy.write_bytes(b"zipr two")
            unity.write_bytes(b"tgz two")
            monogame.write_bytes(b"zipm two")
            self.assertEqual(run("1.0.0.0").returncode, 0)
            lines = sums.read_text(encoding="utf-8").splitlines()
            digest = hashlib.sha256(b"zip two").hexdigest()
            self.assertEqual(lines, [f"{'b' * 64}  ShipCheck-1.0.0.0-win-x64-setup.exe",  # '-' sorts before '.', as in the packaging step
                                     f"{'a' * 64}  ShipCheck-1.0.0.0.AppImage",
                                     f"{digest}  shipcheck-godot-1.0.0.0.zip",
                                     f"{hashlib.sha256(b'zip3 two').hexdigest()}  shipcheck-godot3-1.0.0.0.zip",
                                     f"{hashlib.sha256(b'zipm two').hexdigest()}  shipcheck-monogame-1.0.0.0.zip",
                                     f"{hashlib.sha256(b'zipr two').hexdigest()}  shipcheck-renpy-1.0.0.0.zip",  # 'r' sorts after 'g' and before 'u'
                                     f"{hashlib.sha256(b'tgz two').hexdigest()}  shipcheck-unity-1.0.0.0.tgz",  # 'i' sorts before 'r'
                                     f"{hashlib.sha256(b'zipu two').hexdigest()}  shipcheck-unreal-1.0.0.0.zip"])
            self.assertEqual((work / "desktop" / "release" / "shipcheck-unity-1.0.0.0.tgz").read_bytes(), b"tgz two")
            self.assertEqual((work / "desktop" / "release" / "shipcheck-godot-1.0.0.0.zip").read_bytes(), b"zip two")
            self.assertEqual((work / "desktop" / "release" / "shipcheck-godot3-1.0.0.0.zip").read_bytes(), b"zip3 two")
            self.assertEqual((work / "desktop" / "release" / "shipcheck-unreal-1.0.0.0.zip").read_bytes(), b"zipu two")
            self.assertEqual((work / "desktop" / "release" / "shipcheck-renpy-1.0.0.0.zip").read_bytes(), b"zipr two")
            self.assertEqual((work / "desktop" / "release" / "shipcheck-monogame-1.0.0.0.zip").read_bytes(), b"zipm two")
            sums.unlink()
            self.assertNotEqual(run("1.0.0.0").returncode, 0)  # no sums file: release-build did not run

    def test_the_windows_smoke_workflow_is_on_demand_read_only_and_builds_only_the_installer(self):
        text = SMOKE.read_text(encoding="utf-8")
        self.assertNotIn("\r", text)
        self.assertIn("\non:\n  workflow_dispatch:\n\npermissions:\n  contents: read\n", text)  # nothing but the button
        for event in ("push:", "pull_request", "schedule", "tags:", "workflow_run", "workflow_call"):
            self.assertNotIn(event, text, event)
        self.assertNotRegex(text, r"(?i):\s*write\b")
        self.assertNotIn("secrets.", text)
        self.assertNotIn("action-gh-release", text)
        self.assertNotIn("release-build", text)
        parts = jobs(text)
        self.assertEqual(sorted(parts), ["build", "windows-smoke"])
        self.assertIn("    needs: build\n", parts["windows-smoke"])
        self.assertIn("    permissions:\n      contents: read\n", parts["windows-smoke"])
        self.assertRegex(parts["build"], r"(?m)^    runs-on: ubuntu-24\.04$")
        self.assertRegex(parts["windows-smoke"], r"(?m)^    runs-on: windows-2025$")
        for job_id, body in parts.items():
            self.assertRegex(body, r"(?m)^    timeout-minutes: \d+$", job_id)
        for line in re.findall(r"^\s*(?:- )?uses: .*$", text, re.M):
            self.assertRegex(line, r"uses: [\w.-]+/[\w./-]+@[0-9a-f]{40} # v\d+(\.\d+)+$")
        self.assertEqual(re.findall(r"^\s*(?:- )?run: (.*)$", text, re.M), ["make info", "make release-windows", SMOKE_RUN])
        self.assertEqual(text.count("persist-credentials: false"), 2)
        self.assertEqual(text.count("-RequireNonElevated"), 0)

    def test_the_windows_smoke_job_of_the_release_keeps_the_failure_logs_and_the_work_folder(self):
        for path in (RELEASE, SMOKE):
            text = path.read_text(encoding="utf-8")
            with self.subTest(workflow=path.name):
                job = jobs(text)["windows-smoke"]
                self.assertIn("-KeepWorkDir", job)  # the logs are there to be uploaded
                step = job.split("- name: Keep the logs of a failed smoke")[1]
                self.assertIn("if: failure()", step)
                self.assertIn("shipcheck-smoke-*/backend-direct.log", step)
                self.assertIn("shipcheck-smoke-*/app-userdata/logs", step)
                self.assertNotIn("install", step, "the install folder is not uploaded")

    def test_no_other_workflow_publishes_or_runs_on_the_release_tag_alone(self):
        for path in WORKFLOWS:
            text = path.read_text(encoding="utf-8")
            self.assertNotIn("release-build", text, path.name)
            self.assertNotIn("action-gh-release", text, path.name)

    def test_the_run_line_rule_accepts_make_targets_and_refuses_everything_else(self):
        accepted = [
            "      - run: make test-backend", "        run: make -k check-infra", "        run: make down EXTERNAL=1",
            "    run: make -k up smoke smoke-exporters smoke-external EXTERNAL=1",
            "        run: make up FRONTEND=0 EXTERNAL=1 E2E_DB=1",
            "        run: make e2e FRONTEND=0 EXTERNAL=1 E2E_DB=1 E2E_SLOWMO=0 E2E_VIDEO=0",
        ]
        refused = [
            "      - run: curl x | sh # run: make test",    # a make command in a comment is not the command
            "      - run: make e2e EXTERNAL=1 E2E_SLOWMO=1", "      - run: make e2e E2E_VIDEO=1", "      - run: make up FRONTEND=1",
            "      - run: make e2e E2E_DB=1 COMPOSE=true", "      - run: make e2e SLOWMO=0",
            "      - run: make test-backend COMPOSE=true",   # no other variable: it could replace the docker command
            "      - run: make test-backend SHELL=true",
            "      - run: make test-backend EXTERNAL=0", "      - run: make test EXTERNAL=1 COMPOSE=true",
            "      - run: make test && curl x", "      - run: make test; curl x", "      - run: make $(x)", "      - run: make test | sh",
            "      - run: make", "      - run: sh -c 'make test'", "      - run: ./make test", "      - run: make Test",
            "      - run: curl x # run: make test", "      - run: |", "      - run: make test # and more",
        ]
        for line in accepted:
            with self.subTest(accepted=line):
                self.assertRegex(line, RUN_LINE)
        for line in refused:
            with self.subTest(refused=line):
                self.assertNotRegex(line, RUN_LINE)

    def test_the_workflows_that_resolve_maven_carry_its_repository_between_runs(self):
        # X1c: Maven Central answered HTTP 429 to a cold runner. The repository (the volume of the backend build
        # container) is restored before the first Maven step and saved after it, also after a failed run.
        for name in ("backend", "licenses", "security"):
            text = (ROOT / ".github" / "workflows" / f"{name}.yml").read_text(encoding="utf-8")
            with self.subTest(workflow=name):
                steps = re.split(r"(?m)^      - name:", text)[1:]
                steps = [st for st in steps if "m2-buildkit" not in st and "cache-buildkit" not in st]  # X1d, tested below
                uses = [re.search(r"uses: (actions/[\w/]+)@", st) for st in steps]
                uses = [m.group(1) if m else None for m in uses]
                runs = [(re.search(r"run: (.*)", st) or [None, None])[1] for st in steps]
                restore = uses.index("actions/cache/restore")
                # restore, load into the volume, the Maven step, dump the volume, save: in this order and adjacent
                self.assertEqual(runs[restore + 1], "make cache-maven-restore")
                self.assertRegex(runs[restore + 2], r"^make (-k )?(test-backend|license-check|security)")
                self.assertEqual(runs[restore + 3], "make cache-maven-save")
                self.assertEqual(uses[restore + 4], "actions/cache/save")
                self.assertEqual(len(steps), restore + 5)
                self.assertRegex(text, r"uses: actions/cache/restore@[0-9a-f]{40} # v\d+\.\d+\.\d+\n")
                self.assertRegex(text, r"uses: actions/cache/save@[0-9a-f]{40} # v\d+\.\d+\.\d+\n")
                self.assertIn(f"key: m2-{name}-${{{{ hashFiles('backend/pom.xml', 'backend/**/pom.xml') }}}}\n", text)
                self.assertEqual(text.count("if: always() && steps.m2.outputs.cache-hit != 'true'\n"), 2)
                self.assertEqual(text.count("path: infra/reports/m2-cache\n"), 2)
                self.assertRegex(text, r"(?m)^permissions:\n  contents: read\n")  # the cache needs no other permission

    def test_the_workflows_that_build_the_backend_image_carry_the_buildkit_maven_mount(self):
        # X1d: `docker build` of backend/Dockerfile resolves Maven into a BuildKit cache mount, which the volume cache
        # of X1c never reaches. Seed it before the build, dump it after (also after a failure), save it to actions/cache.
        # X4b: the release build job is the third one (its packaging stage builds the backend `package` stage, run 49859899663).
        # X10: the e2e workflow is the fourth one (its `make up` builds the backend image).
        for name, build in (("stack", r"^make -k up smoke"), ("security", r"^make -k security"),
                            ("release", r"^make release-build$"), ("e2e", r"^make up FRONTEND=0 EXTERNAL=1 E2E_DB=1$")):
            text = (ROOT / ".github" / "workflows" / f"{name}.yml").read_text(encoding="utf-8")
            with self.subTest(workflow=name):
                steps = re.split(r"(?m)^      - name:", text)[1:]
                uses = [re.search(r"uses: (actions/[\w/]+)@", st) for st in steps]
                uses = [m.group(1) if m else None for m in uses]
                runs = [(re.search(r"run: (.*)", st) or [None, None])[1] for st in steps]
                restore = [i for i, st in enumerate(steps) if "m2-buildkit" in st and uses[i] == "actions/cache/restore"]
                self.assertEqual(len(restore), 1)
                r = restore[0]
                self.assertEqual(runs[r + 1], "make cache-buildkit-seed")
                self.assertRegex(runs[r + 2], build)
                save = [i for i, st in enumerate(steps) if uses[i] == "actions/cache/save" and "m2-buildkit" in st]
                self.assertEqual(len(save), 1)
                self.assertEqual(runs[save[0] - 1], "make cache-buildkit-save")
                self.assertGreater(save[0], r + 2)
                self.assertIn(f"key: m2-buildkit-{name}-${{{{ hashFiles('backend/pom.xml', 'backend/**/pom.xml') }}}}\n", text)
                self.assertEqual(text.count("if: always() && steps.bk.outputs.cache-hit != 'true'\n"), 2)
                self.assertEqual(text.count("path: infra/reports/m2-buildkit-cache\n"), 2)
                self.assertRegex(text, r"(?m)^permissions:\n  contents: read\n")

    def test_the_release_notes_come_after_the_published_releases_listed_by_the_read_only_build_job(self):
        # X23: v0.7.0.0 was a red tag, never published; its CHANGELOG section was missing from the notes of 0.7.0.1.
        text = RELEASE.read_text(encoding="utf-8")
        parts = jobs(text)
        build, publish = parts["build"], parts["publish"]
        step = re.search(r"(?m)^      - name: Published releases of this repository\n(?:        .*\n)+", build).group(0)
        self.assertEqual(step, "      - name: Published releases of this repository\n        env:\n"
                               "          GITHUB_TOKEN: ${{ github.token }}\n          GITHUB_REPOSITORY: ${{ github.repository }}\n"
                               "        run: make release-published\n")
        runs = re.findall(r"^\s*(?:- )?run: (.*)$", text, re.M)
        self.assertEqual(runs.count("make release-published"), 1)
        self.assertLess(runs.index("make release-published"), runs.index("make release-notes"))
        code = "\n".join(line for line in text.splitlines() if not line.lstrip().startswith("#"))
        self.assertEqual(code.count("github.token"), 1)  # the job's own token, in this one step
        self.assertEqual(code.count("GITHUB_TOKEN"), 1)
        self.assertNotIn("permissions:", build)  # the build job keeps the workflow's contents: read, which lists releases
        self.assertRegex(text, r"(?m)^permissions:\n  contents: read\n")
        self.assertEqual(re.findall(r"contents: write", code), ["contents: write"])  # still only the publish job
        self.assertIn("contents: write", publish)
        self.assertNotIn("release-published", publish)
        self.assertNotIn("checkout", publish)  # no repository code next to the write token
        self.assertEqual(text.count("secrets."), 0)

    def test_the_release_build_restores_the_maven_cache_after_the_tag_check_and_before_the_packaging(self):
        # X4b: the v0.2.1.0 release build resolved the whole Quarkus tree cold and got HTTP 429 from Maven Central.
        text = RELEASE.read_text(encoding="utf-8")
        build = jobs(text)["build"]
        for needle in ("actions/cache/restore@", "make cache-buildkit-seed", "make cache-buildkit-save", "actions/cache/save@"):
            self.assertIn(needle, build, "the cache belongs to the job that packages")
        self.assertEqual(text.count("uses: actions/cache/"), 2, "and to no other job")
        self.assertLess(build.index("make release-check"), build.index("actions/cache/restore@"))
        self.assertLess(build.index("make cache-buildkit-seed"), build.index("make release-build"))
        self.assertLess(build.index("make release-build"), build.index("make cache-buildkit-save"))
        # A tag reads only its own caches and the default branch's: the Stack and Security ones are the fallback.
        self.assertIn("          restore-keys: |\n            m2-buildkit-release-\n            m2-buildkit-stack-\n            m2-buildkit-security-\n            m2-buildkit-\n", build)
        self.assertNotIn("permissions:", build)  # the cache needs no token permission; the build job stays read-only

    def test_the_buildkit_cache_builds_never_reset_the_cache_mount(self):
        # --no-cache starts a fresh, empty cache mount that then replaces the real one (found while writing X1d).
        mk = (ROOT / "infra" / "cache.mk").read_text(encoding="utf-8")
        self.assertIn("BK_BUILD = docker build --build-arg", mk)
        self.assertNotIn("--no-cache", mk.split("BK_BUILD =", 1)[1].split("\n", 1)[0])
        backend = (ROOT / "backend" / "Dockerfile").read_text(encoding="utf-8")
        mount = "--mount=type=cache,target=/home/build/.m2,uid=10001,gid=10001"
        self.assertIn(mount, backend)  # the seed and the dump must name exactly this mount
        for name in ("Dockerfile.seed", "Dockerfile.dump"):
            self.assertIn(mount, (ROOT / "infra" / "buildkit-m2" / name).read_text(encoding="utf-8"))

    def test_the_cache_restore_is_read_only_and_refuses_links_and_escaping_paths(self):
        mk = (ROOT / "infra" / "cache.mk").read_text(encoding="utf-8")
        sh = (ROOT / "infra" / "scripts" / "m2-restore.sh").read_text(encoding="utf-8")
        self.assertIn(':/cache:ro"', mk)
        self.assertIn("--no-same-owner", sh)
        self.assertIn("isreg() or m.isdir()", sh)
        self.assertIn('".." in parts', sh)
        self.assertLess(sh.index("sys.exit(1)"), sh.index("tar -xf"), "the members are checked before anything is extracted")

    def test_the_other_workflows_do_not_start_the_stack(self):
        for path in WORKFLOWS:
            if path.stem in ("stack", "e2e"):
                continue
            with self.subTest(workflow=path.name):
                text = path.read_text(encoding="utf-8")
                for target in ("make up", "smoke-external", "make -k up", "frontend-build", "desktop-image"):
                    self.assertNotIn(f"run: {target}", text)


if __name__ == "__main__":
    unittest.main()
