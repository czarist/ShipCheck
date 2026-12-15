"""Structure rules for .github/workflows that actionlint does not check (task X1).

These are the infra lane rules of AGENTS.md: minimal permissions, a timeout on every
job, actions pinned by commit SHA, CI that only calls `make` targets, no secrets.
The workflows use a small, regular YAML subset, so plain text matching is enough.
Run with `make test-infra`.
"""
import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
WORKFLOWS = sorted((ROOT / ".github" / "workflows").glob("*.y*ml"))
LANES = {"backend": "test-backend", "frontend": "test-frontend", "desktop": "test-desktop"}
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
}
TAG_PATTERN = "v[0-9]+.[0-9]+.[0-9]+.[0-9]+"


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


class WorkflowRules(unittest.TestCase):
    def test_workflows_exist_for_every_lane_and_for_infra(self):
        names = {path.stem for path in WORKFLOWS}
        self.assertTrue({"backend", "frontend", "desktop", "infra", "licenses", "security"} <= names, names)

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
            self.assertRegex(line, r"run: make( -k)? [a-z][a-z-]*( [a-z][a-z-]*)*$", "CI only runs make targets")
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
                self.assertIn(f"run: make {target}\n", text)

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
        self.assertEqual(trigger_paths(infra, "push"), trigger_paths(infra, "pull_request"))
        licenses = (ROOT / ".github" / "workflows" / "licenses.yml").read_text(encoding="utf-8")
        self.assertIn("run: make -k license-check notices-check\n", licenses)
        paths = set(trigger_paths(licenses, "push"))
        self.assertTrue({"THIRD_PARTY_NOTICES.md", "DECISIONS.md", "infra/**"} <= paths)
        self.assertTrue({"frontend/package-lock.json", "desktop/package-lock.json", "backend/**/pom.xml"} <= paths)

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
                self.assertTrue({"backend/**", "frontend/**", "desktop/**", "infra/**", ".github/**"} <= paths, paths)
                self.assertTrue(COMMON_PATHS <= paths, COMMON_PATHS - paths)
        self.assertIn("timeout-minutes: 60\n", text)  # the cold build of the backend image and of the two tool images


if __name__ == "__main__":
    unittest.main()
