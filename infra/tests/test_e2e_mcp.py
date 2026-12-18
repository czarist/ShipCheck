"""Tests of task X9 (`make e2e-mcp`): the test-only MCP that drives the real screens. What is pinned: nothing is published and the remote
debugging port exists only inside the app container, the MCP container shares that namespace and never gets the token, the server is
kept on the app by its flags, `infra/e2e/mcp.json` has the shape Claude Code reads and is loaded by nothing else, the versions are exact
and the licences are Apache-2.0, and the scenario is what `samples.e2e_plan()` and the English locale file say (stale: the test fails).
Nothing here needs Docker or a browser; the run itself is `make e2e-mcp` and `make e2e-mcp-check`. Run with `make test-infra`.
"""
import json
import re
import subprocess
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "scripts"))

import samples  # noqa: E402
import scenario  # noqa: E402

ROOT = Path(__file__).resolve().parents[2]
E2E = ROOT / "infra" / "e2e"
VERSION = "0.0.87"


def read(path):
    return Path(path).read_text(encoding="utf-8")


class Files(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.compose = read(E2E / "docker-compose.mcp.yml")
        cls.app = cls.compose.split("  e2e-app:\n", 1)[1].split("  e2e-mcp:\n", 1)[0]
        cls.mcp = cls.compose.split("  e2e-mcp:\n", 1)[1].split("\n# The network and the samples volume", 1)[0]
        cls.app_sh = read(E2E / "mcp-app.sh")
        cls.server_sh = read(E2E / "mcp-server.sh")
        cls.script = read(ROOT / "infra" / "scripts" / "e2e-mcp.sh")
        cls.mk = read(ROOT / "infra" / "e2e.mk")


class Exposure(Files):
    def test_the_only_published_port_is_the_view_only_live_view_on_loopback(self):
        self.assertEqual(re.findall(r'(?m)^\s+- "(\d[^"]*:\d+)"$', self.compose), ["127.0.0.1:6080:6080"])
        self.assertEqual(self.compose.count("ports:"), 1)
        self.assertIn("ports:", self.app)  # on e2e-app only
        self.assertNotIn("expose:", self.compose)
        self.assertNotIn("network_mode: host", self.compose)
        self.assertNotIn("privileged", self.compose)

    def test_the_live_view_is_an_own_mjpeg_viewer_with_no_input_path(self):
        viewer = read(E2E / "viewer.mjs")
        self.assertIn("Not noVNC and not a VNC server", viewer)
        self.assertIn("Page.startScreencast", viewer)
        self.assertIn("Page.stopScreencast", viewer)
        self.assertNotRegex(re.sub(r"(?m)^\s*//.*$", "", viewer), r"Input\.|\.mouse|\.keyboard|\.touchscreen|\.click\(|\.fill\(|\.type\(|evaluate\(|Runtime\.|Page\.navigate|Emulation\.")
        self.assertEqual(re.findall(r"path === '([^']+)'", viewer), ["/", "/stream"])
        self.assertIn("request.method !== 'GET'", viewer)
        self.assertNotIn("request.on('data'", viewer)  # no body is ever read
        self.assertIn("url().startsWith('app://shipcheck')", viewer)  # the frames are the app page
        self.assertIn("const PORT = 6080;", viewer)
        self.assertIn("node /e2e/viewer.mjs &", self.app_sh)
        self.assertNotRegex(self.compose + read(ROOT / "infra" / "README.md"), r"(?i)novnc.{0,40}(built|serves|runs on)")

    def test_remote_debugging_is_only_in_the_app_container_and_on_loopback(self):
        self.assertIn('--remote-debugging-port=$DEBUG_PORT', self.app_sh)
        self.assertIn("DEBUG_PORT=9222", self.app_sh)
        self.assertNotIn("remote-debugging-address", self.app_sh + self.server_sh)  # the default is loopback; never widened
        self.assertNotIn("0.0.0.0", self.app_sh + self.server_sh + self.compose)
        self.assertIn("http://127.0.0.1:9222", self.server_sh)
        self.assertIn('network_mode: "service:e2e-app"', self.mcp)
        code = re.sub(r"(?m)^\s*#.*$", "", self.compose).replace("fetch('http://127.0.0.1:9222/json/version')", "")
        self.assertNotIn("9222", code)

    def test_remote_debugging_is_nowhere_else_in_the_repository(self):
        wanted = {"infra/e2e/mcp-app.sh", "infra/tests/test_e2e_mcp.py", "infra/e2e/mcp-server.sh", "infra/e2e/docker-compose.mcp.yml",
                  "infra/e2e/mcp-client.mjs", "infra/e2e.mk", "infra/README.md", "infra/e2e/scenarios/full-flow.md"}
        found = set()
        for folder in ("desktop/src", "desktop/packaging", "desktop/scripts", ".github", "frontend/src", "backend/src"):
            for path in (ROOT / folder).rglob("*"):
                if path.is_file() and path.suffix in {".ts", ".mjs", ".js", ".json", ".yml", ".yaml", ".cjs", ".sh", ".java"}:
                    if "remote-debugging" in path.read_text(encoding="utf-8", errors="ignore"):
                        found.add(str(path.relative_to(ROOT)).replace("\\", "/"))
        for name in ("desktop/electron-builder.config.cjs", "desktop/package.json", "docker-compose.yml", "docker-compose.integrated.yml", "docker-compose.external.yml", "Makefile"):
            path = ROOT / name
            if path.exists() and "remote-debugging" in read(path):
                found.add(name)
        self.assertEqual(sorted(found - wanted), [])

    def test_the_mcp_container_never_gets_the_token_and_the_app_gets_it_by_name(self):
        self.assertNotIn("SESSION_TOKEN", self.mcp)
        self.assertIn('SHIPCHECK_SESSION_TOKEN: "${SHIPCHECK_SESSION_TOKEN:-}"', self.app)
        for text in (self.app_sh, self.server_sh, self.script, self.mk):
            self.assertNotRegex(text, r"(echo|printf|cat)[^\n]*SESSION_TOKEN")

    def test_both_services_drop_every_capability_and_write_only_to_memory_and_the_reports(self):
        for line in ("read_only: true", "cap_drop: [ALL]", 'security_opt: ["no-new-privileges:true"]', "init: true",
                     'user: "${E2E_UID:-1000}:${E2E_GID:-1000}"'):
            self.assertIn(line, self.compose.split("services:", 1)[0])
        sources = re.findall(r"(?s)- type: (bind|volume)\n\s+source: ([^\n]+)\n\s+target: ([^\n]+)\n((?:\s+[a-z_]+: [^\n]+\n)*)", self.compose)
        writable = sorted((s, t) for kind, s, t, rest in sources if "read_only: true" not in rest)
        self.assertEqual(writable, [("../reports/e2e-mcp", "/reports"), ("../reports/e2e-mcp", "/reports")])
        self.assertIn("name: ${SHIPCHECK_EXTERNAL_NETWORK:-shipcheck_default}\n    external: true", self.compose)
        self.assertIn("name: ${E2E_SAMPLES_VOLUME:-shipcheck_samples}\n    external: true", self.compose)

    def test_the_server_is_kept_on_the_app(self):
        text = self.server_sh
        for flag in ("--cdp-endpoint http://127.0.0.1:9222", '--allowed-origins "shipcheck;$backend"', "--ignore-roots", "--output-dir /reports", "--no-webmcp"):
            self.assertIn(flag, text)
        for gone in ("--caps", "--allow-unrestricted-file-access", "--host", "--port", "--browser", "--executable-path", "--extension", "--headless", "--proxy-server"):
            self.assertNotRegex(re.sub(r"(?m)^#.*$", "", text), re.escape(gone))
        self.assertTrue(text.rstrip().splitlines()[-1].strip().startswith("--timeout-navigation"))
        self.assertIn("exec node /opt/mcp/node_modules/.bin/playwright-mcp", text)

    def test_the_scripts_are_posix_sh_with_valid_syntax(self):
        for path in (E2E / "mcp-app.sh", E2E / "mcp-server.sh", ROOT / "infra" / "scripts" / "e2e-mcp.sh"):
            with self.subTest(path=path.name):
                self.assertTrue(read(path).startswith("#!/bin/sh\n"))
                self.assertEqual(subprocess.run(["sh", "-n", str(path)], capture_output=True, check=False).returncode, 0)

    def test_the_script_must_be_run_through_make_and_only_starts_the_app_service(self):
        process = subprocess.run(["sh", str(ROOT / "infra" / "scripts" / "e2e-mcp.sh"), "up"], capture_output=True, text=True, env={"PATH": "/usr/bin:/bin"}, check=False)
        self.assertEqual(process.returncode, 64)
        self.assertIn("up -d --no-deps --quiet-pull --wait --wait-timeout 180 e2e-app", self.script)
        self.assertIn("$compose down --timeout 10", self.script)
        self.assertNotRegex(self.script, r"docker (system|volume) prune|docker stop|docker rm")

    def test_the_makefile_wires_the_targets(self):
        for line in ("e2e-mcp-image: e2e-image", "e2e-mcp: e2e-mcp-image", "e2e-mcp-down:", "e2e-scenario:", "e2e-scenario-check:", "e2e-mcp-check:",
                     "sh infra/scripts/e2e-mcp.sh up", "sh infra/scripts/e2e-mcp.sh down"):
            self.assertIn(line, self.mk)
        root = read(ROOT / "Makefile")
        for name in ("e2e-mcp", "mcp.json"):
            self.assertNotIn(name, root.replace("include infra/e2e.mk", ""))  # not part of any default target


class Tester(Files):
    """`.claude/agents/ui-tester.md` (the coordinator's file, mounted read-only into infra-tools): a Haiku tester with exactly these MCP tools."""

    ALLOWED = ("snapshot", "click", "type", "fill_form", "select_option", "press_key", "hover", "wait_for", "take_screenshot", "navigate",
               "navigate_back", "handle_dialog", "console_messages", "find")
    FORBIDDEN = ("evaluate", "run_code_unsafe", "file_upload", "drop", "network_request", "network_requests", "tabs", "close", "resize", "emulate_media", "drag")

    @classmethod
    def front_matter(cls):
        text = read(ROOT / ".claude" / "agents" / "ui-tester.md")
        head = text.split("---\n", 2)[1]
        return dict(line.split(": ", 1) for line in head.strip().splitlines() if ": " in line)

    def test_the_model_is_haiku_and_the_tools_are_exactly_the_fourteen(self):
        meta = self.front_matter()
        self.assertEqual(meta["model"], "haiku")
        tools = [name.strip() for name in meta["tools"].split(",")]
        self.assertEqual(tools, [f"mcp__shipcheck-e2e__browser_{name}" for name in self.ALLOWED])
        self.assertEqual(len(tools), 14)
        for tool in tools:
            self.assertNotIn("*", tool)
            self.assertTrue(tool.startswith("mcp__shipcheck-e2e__browser_"))
        names = {tool.rsplit("__", 1)[1] for tool in tools}
        for forbidden in self.FORBIDDEN:
            self.assertNotIn(f"browser_{forbidden}", names)
        for word in ("Read", "Bash", "Write", "Edit", "Grep", "Glob", "Agent", "WebFetch"):
            self.assertNotIn(word, [tool.split("__")[0] for tool in tools])

    def test_every_listed_tool_exists_in_the_recorded_tool_list_of_the_server(self):
        recorded = json.loads(read(E2E / "mcp-tools.json"))["tools"]
        self.assertEqual(len(recorded), 25)
        self.assertEqual(recorded, sorted(recorded))
        for name in self.ALLOWED:
            self.assertIn(f"browser_{name}", recorded)
        self.assertIn("browser_evaluate", recorded)  # recorded, and withheld from the tester
        self.assertIn("mcp-tools.json", read(E2E / "mcp-client.mjs"))  # `make e2e-mcp-check` asserts the server still lists exactly these


class McpConfig(Files):
    def test_the_file_has_the_shape_claude_code_reads(self):
        data = json.loads(read(E2E / "mcp.json"))
        self.assertEqual(list(data), ["mcpServers"])
        self.assertEqual(list(data["mcpServers"]), ["shipcheck-e2e"])
        server = data["mcpServers"]["shipcheck-e2e"]
        self.assertEqual(server["command"], "docker")
        args = server["args"]
        self.assertEqual(args[:2], ["compose", "-p"])
        self.assertEqual(args[args.index("-p") + 1], "shipcheck")
        self.assertEqual(args[args.index("--env-file") + 1], ".env")
        self.assertEqual(args[args.index("-f") + 1], "infra/e2e/docker-compose.mcp.yml")
        self.assertEqual(args[args.index("--project-directory") + 1], "infra/e2e")
        self.assertEqual(args[-1], "e2e-mcp")
        for flag in ("run", "--rm", "-i", "-T"):
            self.assertIn(flag, args)
        self.assertNotIn("--no-deps", args)  # the service shares the namespace of e2e-app, which compose must resolve
        self.assertEqual(server["env"], {"COMPOSE_IGNORE_ORPHANS": "true"})
        self.assertNotRegex(read(E2E / "mcp.json"), r"(?i)token|secret|password|key")

    def test_it_is_loaded_only_on_request(self):
        self.assertFalse((ROOT / ".mcp.json").exists() and "shipcheck-e2e" in read(ROOT / ".mcp.json"))
        for path in (ROOT / ".claude").rglob("settings*.json"):
            self.assertNotIn("shipcheck-e2e", read(path), path)
        self.assertNotIn("mcp.json", read(ROOT / "Makefile"))


class Versions(Files):
    def test_the_server_is_pinned_to_an_exact_version_with_a_lockfile(self):
        package = json.loads(read(E2E / "mcp" / "package.json"))
        self.assertEqual(package["dependencies"], {"@playwright/mcp": VERSION})
        lock = json.loads(read(E2E / "mcp" / "package-lock.json"))
        self.assertEqual(lock["lockfileVersion"], 3)
        self.assertEqual(lock["packages"]["node_modules/@playwright/mcp"]["version"], VERSION)
        self.assertEqual(lock["packages"][""]["dependencies"], {"@playwright/mcp": VERSION})

    def test_every_package_of_the_tree_is_apache_2_0(self):
        lock = json.loads(read(E2E / "mcp" / "package-lock.json"))
        licences = {name: info.get("license") for name, info in lock["packages"].items() if name}
        self.assertEqual(sorted(set(licences.values())), ["Apache-2.0"], licences)
        self.assertEqual(sorted(name.rsplit("node_modules/", 1)[1] for name in licences), ["@playwright/mcp", "playwright", "playwright-core"])
        for name, info in lock["packages"].items():
            if name:
                self.assertRegex(info.get("integrity", ""), r"^sha512-", name)

    def test_the_image_installs_from_the_lockfile_and_the_tag_names_the_version(self):
        dockerfile = read(E2E / "Dockerfile.mcp")
        self.assertIn("npm ci --ignore-scripts", dockerfile)
        self.assertIn("COPY mcp/package.json mcp/package-lock.json /opt/mcp/", dockerfile)
        self.assertIn("ARG BASE=shipcheck-infra-e2e:playwright-1\nFROM ${BASE}", dockerfile)
        self.assertTrue(dockerfile.rstrip().endswith("USER node"))
        self.assertNotIn("apt-get", dockerfile)
        self.assertIn(f"image: shipcheck-infra-e2e-mcp:playwright-mcp-{VERSION}", self.compose)
        self.assertIn(f"shipcheck-infra-e2e-mcp:playwright-mcp-{VERSION}", self.script)
        self.assertNotIn(":latest", self.compose)


class Scenario(Files):
    def test_the_scenario_file_is_what_the_plan_and_the_labels_say(self):
        text, _ = scenario.render(scenario.LABELS)
        self.assertEqual(read(E2E / "scenarios" / "full-flow.md"), text, "stale: run `make e2e-scenario`")

    def test_a_run_level_finding_location_is_the_locale_label_with_nothing_appended(self):
        # Regression (X10): the scenario said "The whole run (the whole run)" while the app shows "The whole run".
        label = json.loads(read(E2E / "scenarios" / "labels.json"))["en"]["results.finding.location_run"]
        text = read(E2E / "scenarios" / "full-flow.md")
        locations = re.findall(r"\| `([^`]*)`(?: \[x\d+\])?$", text, re.M)
        self.assertIn(label, locations)
        self.assertNotIn(f"{label} (", text)
        self.assertEqual([where for where in locations if where.startswith(label)], [label] * locations.count(label))

    def test_the_labels_are_the_texts_of_the_frontend_when_it_is_mounted(self):
        locales = ROOT / "frontend" / "src" / "locales"
        if not (locales / "en.json").exists():
            self.skipTest("the frontend locale files are not mounted here; `make e2e-scenario-check` compares them")
        text, locale = scenario.render(locales)
        self.assertEqual(read(E2E / "scenarios" / "full-flow.md"), text)
        self.assertEqual(json.loads(read(E2E / "scenarios" / "labels.json")), locale.used)

    def test_every_run_of_the_five_samples_that_it_walks_is_in_the_plan_and_its_expected_values_are_in_the_text(self):
        text = read(E2E / "scenarios" / "full-flow.md")
        plan = samples.e2e_plan()
        chosen = scenario.selected_runs()
        self.assertTrue(all(run in plan for run in chosen))
        self.assertEqual({run["sample"] for run in chosen}, set(scenario.REPRESENTATIVE))
        self.assertEqual(len(re.findall(r"(?m)^### Step \d+\. Run ", text)), len(chosen))
        for run in chosen:
            self.assertIn(f"`{scenario.location(run)}`", text)
            for finding in run["findings"]:
                self.assertIn(f"`{finding['code']}` | {finding['severity'].capitalize()} | ", text)
            if run["bi"] and run["bi"]["state"] == "ok":
                self.assertIn(f"Expected files {run['bi']['expected']}; Files not listed {run['bi']['unexpected']}; Broken references {run['bi']['broken']}; Data hashed {run['bi']['hashedBytes']} bytes", text)
            for recording in (run["is"] or {"recordings": []})["recordings"]:
                self.assertIn(f"`{recording['path']}`", text)
        # Each module alone, none ticked, a zip, and a sample that does not fit the module ticked: all are in the walk.
        self.assertTrue(any(run["modules"] == ["build_integrity"] for run in chosen))
        self.assertTrue(any(run["modules"] == ["input_sequence"] for run in chosen))
        self.assertTrue(any(run["modules"] == [] and run["kind"] == "zip" for run in chosen))
        self.assertTrue(any(run["sample"] == "racer-complete" and run["modules"] == ["build_integrity"] for run in chosen))
        self.assertTrue(any(run["modules"] == ["performance_budget"] for run in chosen))
        self.assertTrue(any(run["modules"] == ["audio_cues"] for run in chosen))
        self.assertTrue(any(run["modules"] == ["ui_contrast"] for run in chosen))
        self.assertTrue(any(run["modules"] == ["layout_stress"] for run in chosen))
        self.assertTrue(any(run["modules"] == ["session_stability"] for run in chosen))
        # X14: the scenes of each Performance Budget capture, in the order the page lists them, and the findings of the plan are in the text.
        for run in chosen:
            for capture in (run.get("pb") or {"captures": []})["captures"]:
                self.assertIn(f"`{capture['path']}`", text)
                if capture["state"] == "ok":
                    self.assertIn(", ".join(f"`{scene}`" for scene in capture["scenes"]), text)
        self.assertIn("**Performance Budget** panel shows Captures found 1 and Captures analyzed 1", text)
        # X15: the logs of each Audio Cues run and the cue cards in the order the page lists them, with their numbers.
        for run in chosen:
            for log in (run.get("ac") or {"logs": []})["logs"]:
                self.assertIn(f"`{log['path']}`", text)
                for cue in log["cues"]:
                    self.assertIn(f"`{cue['id']}`: Times it played {cue['occurrences']}, With an alternative in time {cue['covered']}", text)
        self.assertIn("**Audio cues** panel shows Logs found 1 and Logs analyzed 1", text)
        # X16: the exports of each UI Contrast run, their element cards in the order the page lists them, with the ratios as the page writes them.
        for run in chosen:
            for entry in (run.get("uc") or {"exports": []})["exports"]:
                self.assertIn(f"`{entry['path']}`", text)
                for item in entry["items"]:
                    self.assertIn(f"`{item['id']}` on screen `{item['screenId']}`: Contrast ratio {scenario.ratio(item['ratioHundredths'])}:1, "
                                  f"Required ratio {scenario.ratio(item['requiredHundredths'])}:1", text)
        self.assertIn("**UI contrast** panel shows Exports found 1 and Exports analyzed 1", text)
        self.assertEqual(scenario.ratio(407), "4.07")
        self.assertEqual((scenario.ratio(450), scenario.ratio(2100), scenario.ratio(300)), ("4.5", "21", "3"))

    def test_every_step_names_a_screenshot_and_the_whole_flow_is_there(self):
        text = read(E2E / "scenarios" / "full-flow.md")
        steps = len(re.findall(r"(?m)^### Step \d+\.", text))
        shots = re.findall(r"filename `(\d\d-[a-z0-9-]+\.png)`", text)
        self.assertEqual(len(shots), steps)
        self.assertEqual(len(set(shots)), steps)
        for title in ("The projects page", "Create a project", "Settings with AI off", "Language switch", "Delete the project"):
            self.assertIn(title, text)
        for words in ("Preview what will be sent", "Send and write the report", "AI is not available for this report."):
            self.assertIn(words, text)
        self.assertEqual(text.count("Preview what will be sent"), 7)  # Build Integrity, Input Sequence, Performance Budget, Audio Cues, UI Contrast, Layout Stress and Session Stability, AI off
        self.assertNotIn("/api/", text)  # the tester works through the screens, never the API

    def test_the_scenario_points_only_at_samples_that_exist(self):
        names = {sample.name for sample in samples.build_samples()}
        for name in re.findall(r"/samples/(?:folders|zips)/([a-z0-9-]+)", read(E2E / "scenarios" / "full-flow.md")):
            self.assertIn(name, names)


if __name__ == "__main__":
    unittest.main()
