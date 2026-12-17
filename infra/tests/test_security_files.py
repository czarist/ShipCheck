"""Structure rules for the security scanners (task X6): the scanner services, their images and Dockerfiles, the
gitleaks and ESLint configuration, the accepted findings and the wiring of infra/security.mk.

The files use a small, regular subset of YAML and Make, so plain text matching is enough (like test_compose.py).
What the scanners really do is proved by `make security-selftest`; what is decided from their reports, by
test_security.py; which lanes are scanned, by infra/tests/security/Makefile. Run with `make test-infra`.
"""
import json
import re
import sys
import tomllib
import unittest
from datetime import datetime, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "infra" / "scripts"))

import security  # noqa: E402

from test_compose import service_block  # noqa: E402

SECURITY = ROOT / "infra" / "security"
SERVICES = ("infra-osv", "infra-gitleaks", "infra-sast-java", "infra-sast-ts")
NO_NETWORK = ("infra-gitleaks", "infra-sast-java", "infra-sast-ts")
DIGEST_IMAGE = re.compile(r"^ghcr\.io/[a-z0-9-]+/[a-z0-9-]+:v\d+\.\d+\.\d+@sha256:[0-9a-f]{64}$")


def read(path):
    return Path(path).read_text(encoding="utf-8")


class Services(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.text = read(ROOT / "docker-compose.security.yml")
        cls.blocks = {name: service_block(cls.text, name) for name in SERVICES}

    def test_exactly_the_four_scanner_services_exist_and_only_on_the_tools_profile(self):
        self.assertEqual(re.findall(r"(?m)^  ([a-z][a-z0-9-]*):$", self.text.split("\nnetworks:")[0]), list(SERVICES))
        for name, block in self.blocks.items():
            with self.subTest(service=name):
                self.assertIn('    profiles: ["tools"]\n', block)

    def test_every_scanner_is_unprivileged_read_only_without_capabilities_or_ports(self):
        for name, block in self.blocks.items():
            with self.subTest(service=name):
                self.assertIn('    user: "65534:65534"\n', block)
                self.assertRegex(block, r"(?m)^    read_only: true$")
                self.assertIn("    cap_drop: [ALL]\n", block)
                self.assertIn('    security_opt: ["no-new-privileges:true"]\n', block)
                self.assertRegex(block, r"(?m)^    tmpfs:\n      - /tmp:[^\n]*size=\d+m$")
                for forbidden in ("ports:", "cap_add", "privileged", "pid:", "ipc:", "devices:", "docker.sock", "network_mode: host", "extra_hosts"):
                    self.assertNotIn(forbidden, block)

    def test_only_osv_scanner_has_a_network(self):
        for name in NO_NETWORK:
            with self.subTest(service=name):
                self.assertIn("    network_mode: none\n", self.blocks[name])
        self.assertNotIn("network_mode", self.blocks["infra-osv"])  # it asks osv.dev and deps.dev for the advisories of the day

    def test_osv_scanner_has_a_bridge_network_of_its_own_not_the_default_one_of_the_stack(self):
        # On the default network of the project it would share it with the database and the backend.
        self.assertIn("    networks: [osv]\n", self.blocks["infra-osv"])
        self.assertEqual(re.findall(r"(?m)^    networks:", self.text), ["    networks:"])  # no other service joins a network
        self.assertRegex(self.text, r"(?m)^networks:\n(?:  #.*\n)*  osv:\n    driver: bridge\n")
        for forbidden in ("internal: false", "external", "host", "ipam", "default:"):
            self.assertNotIn(forbidden, self.text.split("\nnetworks:")[1])

    def test_third_party_images_are_pinned_by_tag_and_digest(self):
        for name in ("infra-osv", "infra-gitleaks"):
            image = re.search(r"(?m)^    image: (\S+)$", self.blocks[name]).group(1)
            with self.subTest(service=name):
                self.assertRegex(image, DIGEST_IMAGE)

    def test_osv_scanner_sees_only_the_reports_folder_until_make_adds_the_lockfiles(self):
        block = self.blocks["infra-osv"]
        self.assertEqual(re.findall(r"(?m)^        source: (.*)$", block), ["./infra/reports"])
        self.assertIn("        read_only: true\n        bind:\n          create_host_path: false\n", block)

    def test_gitleaks_reads_the_repository_read_only_and_cannot_see_site(self):
        block = self.blocks["infra-gitleaks"]
        self.assertRegex(block, r"(?s)- type: bind\n        source: \.\n        target: /repo\n        read_only: true\n")
        self.assertIn("      - /repo/site:ro,", block)  # an empty read-only tmpfs over site/ (AGENTS.md: nothing reads it)
        # The bind mount belongs to another user than the container's: git must be told it may read it.
        for line in ('GIT_CONFIG_KEY_0: safe.directory', 'GIT_CONFIG_VALUE_0: /repo'):
            self.assertIn(line, block)

    def test_the_java_analysis_has_a_resolvable_host_name_without_a_network(self):
        self.assertIn("    hostname: localhost\n", self.blocks["infra-sast-java"])

    def test_the_local_images_are_built_here_and_their_tags_name_the_tool_versions(self):
        java, ts = self.blocks["infra-sast-java"], self.blocks["infra-sast-ts"]
        dockerfile = read(SECURITY / "sast-java" / "Dockerfile")
        spotbugs = re.search(r"ARG SPOTBUGS_VERSION=(\S+)", dockerfile).group(1)
        findsecbugs = re.search(r"ARG FINDSECBUGS_VERSION=(\S+)", dockerfile).group(1)
        self.assertIn(f"    image: shipcheck-sast-java:spotbugs{spotbugs}-fsb{findsecbugs}\n", java)
        self.assertIn("      context: ./infra/security/sast-java\n", java)
        package = json.loads(read(SECURITY / "eslint" / "package.json"))
        self.assertIn(f"    image: shipcheck-sast-ts:eslint{package['dependencies']['eslint']}\n", ts)
        self.assertIn("      context: ./infra/security/eslint\n", ts)

    def test_the_java_run_script_is_mounted_not_baked_and_read_only(self):
        block = self.blocks["infra-sast-java"]
        self.assertIn("        source: ./infra/security/sast-java\n        target: /opt/shipcheck\n        read_only: true\n", block)
        self.assertIn('    entrypoint: ["/bin/sh", "/opt/shipcheck/run.sh"]\n', block)

    def test_infra_tools_can_read_the_files_the_security_tests_need(self):
        block = service_block(read(ROOT / "docker-compose.yml"), "infra-tools")
        for source in ("./docker-compose.security.yml", "./.gitignore"):
            self.assertRegex(block, rf"(?s)source: {re.escape(source)}\n        target: /repo/{re.escape(source[2:])}\n        read_only: true\n")


class Dockerfiles(unittest.TestCase):
    def test_the_java_image_pins_every_input_by_digest_or_checksum(self):
        text = read(SECURITY / "sast-java" / "Dockerfile")
        bases = re.findall(r"(?m)^FROM (\S+)", text)
        self.assertEqual(bases[0], "shipcheck-backend:dev")  # the backend's own image, from the local store
        self.assertIn("FROM shipcheck-backend:dev AS app\n", text)
        self.assertRegex(bases[1], r"^eclipse-temurin:27\.0\.1\.1_4-jdk-resolute@sha256:[0-9a-f]{64}$")
        self.assertEqual(len(re.findall(r'java /opt/Fetch\.java "\$\{\w+_SHA256\}" ', text)), 2)  # every download is hash-checked
        for name in ("SPOTBUGS_SHA256", "FINDSECBUGS_SHA256"):
            self.assertRegex(text, rf"ARG {name}=[0-9a-f]{{64}}\n")
        self.assertIn("COPY --from=app /app/app /scan/app\n", text)
        self.assertIn("COPY --from=app /app/lib /scan/lib\n", text)
        self.assertNotIn(":latest", text)

    def test_every_download_of_the_infra_images_retries_and_checks_its_digest(self):
        # X6e: Maven Central rate-limits GitHub runners (HTTP 429) and `ADD --checksum` cannot retry.
        mirrors = (
            "https://repo1.maven.org/maven2/",
            "https://repo.maven.apache.org/maven2/",
            "https://maven-central.storage-download.googleapis.com/maven2/",
        )
        for dockerfile in sorted((ROOT / "infra").rglob("Dockerfile*")):
            if "reports" in dockerfile.parts or "tests" in dockerfile.parts:
                continue
            text = read(dockerfile)
            self.assertNotRegex(text, r"(?mi)^\s*ADD\s+(--\S+\s+)*https?://", str(dockerfile))
            self.assertNotRegex(text, r"\b(curl|wget)\b", str(dockerfile))  # only Fetch.java downloads
        java = read(SECURITY / "sast-java" / "Dockerfile").replace("\\\n", " ")
        self.assertIn("COPY Fetch.java /opt/Fetch.java\n", java)
        fetches = re.findall(r"java /opt/Fetch\.java \"\$\{(\w+)\}\" (\S+)((?:\s+\"https://[^\"]+\")+)", java)
        self.assertEqual([f[0] for f in fetches], ["SPOTBUGS_SHA256", "FINDSECBUGS_SHA256"])
        urls = re.findall(r'"(https://[^"]+)"', fetches[1][2])
        for mirror in mirrors:
            self.assertEqual(sum(u.startswith(mirror) for u in urls), 1, mirror)
        self.assertTrue(all(u.startswith("https://") for u in re.findall(r'"(https?://[^"]+)"', fetches[0][2])))

    def test_the_fetch_program_retries_checks_the_digest_and_names_every_url_tried(self):
        text = read(SECURITY / "sast-java" / "Fetch.java")
        self.assertIn('startsWith("https://")', text)
        self.assertIn("HttpResponse.BodyHandlers", text)
        self.assertIn("response.statusCode() != 200", text)  # 429 and 5xx are failures that move on and retry
        self.assertIn('MessageDigest.getInstance("SHA-256")', text)
        self.assertRegex(text, r"(?s)!actual\.equals\(expected\).*?Files\.move\(part, dest")  # kept only after the check
        self.assertIn("Thread.sleep(pause * round * 1000)", text)  # backoff between rounds
        self.assertIn('" rounds. URLs tried: " + String.join(" ", tried)', text)
        self.assertIn("System.exit(1)", text)

    def test_the_java_image_uses_the_same_jdk_as_the_backend_build(self):
        # The digest of docs/testing.md "Backend JDK": the analysis reads class files of this JDK's version (27).
        self.assertIn("eclipse-temurin:27.0.1.1_4-jdk-resolute@sha256:3240edc68020ae7017f807988f1cae752b5d083879a351c1f28dc6b270a084a2", read(SECURITY / "sast-java" / "Dockerfile"))
        self.assertIn("javac --release 27", read(SECURITY / "sast-java" / "run.sh"))

    def test_the_run_script_keeps_stdout_for_the_report_and_writes_only_to_tmp(self):
        text = read(SECURITY / "sast-java" / "run.sh")
        self.assertIn("OUT=/tmp/spotbugs.xml", text)
        self.assertIn('-xml:withMessages -output "$OUT" "$TARGET" >&2', text)
        self.assertTrue(text.rstrip().endswith('cat "$OUT"'))
        self.assertIn("set -eu", text)

    def test_the_security_category_is_the_only_one_reported(self):
        text = read(SECURITY / "sast-java" / "include.xml")
        self.assertEqual(re.findall(r'<Bug category="(\w+)"/>', text), ["SECURITY"])

    def test_the_eslint_image_installs_from_the_lockfile_without_running_package_scripts(self):
        text = read(SECURITY / "eslint" / "Dockerfile")
        self.assertRegex(re.search(r"(?m)^FROM (\S+)", text).group(1), r"^node:\d+\.\d+\.\d+-trixie-slim@sha256:[0-9a-f]{64}$")
        self.assertIn("RUN npm ci --ignore-scripts --no-audit --no-fund", text)
        self.assertIn("COPY package.json package-lock.json ./", text)
        self.assertIn('"--format", "json"', text)

    def test_the_eslint_tooling_is_pinned_exactly_and_the_lockfile_agrees(self):
        package = json.loads(read(SECURITY / "eslint" / "package.json"))
        lock = json.loads(read(SECURITY / "eslint" / "package-lock.json"))
        self.assertTrue(package["private"])
        self.assertEqual(lock["lockfileVersion"], 3)
        for name, version in package["dependencies"].items():
            with self.subTest(package=name):
                self.assertRegex(version, r"^\d+\.\d+\.\d+$")  # no range: the tool does not move by itself
                self.assertEqual(lock["packages"][f"node_modules/{name}"]["version"], version)
        self.assertNotIn("devDependencies", package)
        self.assertTrue(package["dependencies"]["eslint"].startswith("9."))  # @microsoft/eslint-plugin-sdl peers on eslint ^9
        self.assertEqual(package["dependencies"]["typescript"], "6.0.3")  # the frontend lane's version (typescript-eslint < 6.1)


class ToolingLicenses(unittest.TestCase):
    def test_the_eslint_tooling_has_only_permissive_licenses(self):
        # The tooling is never shipped, but AGENTS.md allows no GPL or AGPL and `make license-check` reads lanes only.
        permissive = {"MIT", "Apache-2.0", "ISC", "BSD-2-Clause", "BSD-3-Clause", "BlueOak-1.0.0", "Python-2.0", "0BSD"}
        lock = json.loads(read(SECURITY / "eslint" / "package-lock.json"))
        found = {name: entry.get("license") for name, entry in lock["packages"].items() if name}
        self.assertGreater(len(found), 100)
        self.assertEqual({name: lic for name, lic in found.items() if lic not in permissive}, {})


class GitleaksConfig(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.config = tomllib.loads(read(SECURITY / "gitleaks.toml"))

    def test_the_default_rules_are_used_and_there_is_no_global_allowlist_of_the_old_kind(self):
        self.assertTrue(self.config["extend"]["useDefault"])
        self.assertNotIn("allowlist", self.config)
        self.assertNotIn("rules", self.config)

    def test_an_allowlist_names_one_file_one_value_and_one_rule_and_says_why(self):
        entries = self.config["allowlists"]
        self.assertEqual(len(entries), 20)  # site/, the six made-up values of D1 and the frontend, the seven of the backend tests, the pinned checksum of its Dockerfile and the three Debian package names of D6 and the two documents (AGENTS.md, CHANGELOG.md) that quote them (X11b)
        for entry in entries:
            with self.subTest(description=entry["description"][:50]):
                self.assertGreater(len(entry["description"]), 30)
                (path,) = entry["paths"]
                if "targetRules" not in entry:
                    self.assertEqual(sorted(entry), ["description", "paths"])
                    self.assertEqual(path, "^site/")  # the one allowlist for every rule: a folder outside the project
                    continue
                # Both conditions must hold, and the default target of `regexes` (the secret itself) is not changed.
                target = entry.get("regexTarget", "secret")
                self.assertIn(target, ("secret", "match"))  # no other regexTarget
                wanted = ["condition", "description", "paths", "regexes", "targetRules"] + (["regexTarget"] if "regexTarget" in entry else [])
                self.assertEqual(sorted(entry), sorted(wanted))
                self.assertEqual(entry["condition"], "AND")
                self.assertEqual(entry["targetRules"], ["generic-api-key"])
                # An exact file: anchored, dots escaped, nothing that matches more than itself.
                self.assertRegex(path, r"^\^[A-Za-z0-9_/.\\-]+\$$")
                self.assertNotRegex(path.replace("\\.", ""), r"[.*+?|()\[\]{}]")
                # An exact value: the same rule, and the selftest can plant it.
                (value,) = entry["regexes"]
                if target == "match":
                    self.assertRegex(security.literal(value), r"^[A-Za-z0-9_', -]{16,}$")
                else:
                    self.assertRegex(security.literal(value), r"^[A-Za-z0-9_-]{16,}$")

    def test_no_file_is_allowlisted_twice_and_no_test_directory_is(self):
        paths = [entry["paths"][0] for entry in self.config["allowlists"] if "targetRules" in entry]
        self.assertEqual(len(paths), len(set(paths)))
        for path in paths:
            self.assertRegex(path, r"(\\\.[a-z]+|/Dockerfile)\$$", "an allowlist ends in a file name with its extension (or is the Dockerfile)")
        # The same made-up value may sit in several test files, but each (file, value) pair is one entry.
        pairs = [(entry["paths"][0], entry["regexes"][0]) for entry in self.config["allowlists"] if "targetRules" in entry]
        self.assertEqual(len(pairs), len(set(pairs)))

    def test_the_selftest_plants_every_value_of_the_configuration_and_a_file_it_does_not_name(self):
        text = read(SECURITY / "gitleaks.toml")
        planted = security.secret_plant(text)
        allowlisted = security.allowlisted_values(text)
        self.assertEqual(len(allowlisted), 19)
        for path, value in allowlisted:
            self.assertIn(value, planted[path])
        self.assertIn(security.SELFTEST_UNLISTED, planted)
        self.assertNotIn(security.SELFTEST_UNLISTED, [path for path, _ in allowlisted])
        self.assertRegex(security.SELFTEST_UNLISTED, r"^(desktop|frontend)/")  # the same kind of file as the allowlisted ones


class EslintConfig(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.text = read(SECURITY / "eslint" / "eslint.config.mjs")
        cls.rules = dict(re.findall(r"^\s+'([^']+)': '(error|warn|off)',$", cls.text, re.M))

    def test_a_comment_in_a_lane_cannot_switch_a_rule_off(self):
        self.assertIn("noInlineConfig: true", self.text)

    def test_no_rule_is_switched_off_here_either(self):
        # Exceptions are lines of accepted.tsv (a reason, an approver, an expiry), never an `off` in this file.
        self.assertTrue(self.rules)
        self.assertNotIn("off", self.rules.values())
        # The one `'off'` is not a rule: unused disable directives need not be reported, as they are ignored anyway.
        self.assertEqual(re.findall(r"(\w+): 'off'", self.text), ["reportUnusedDisableDirectives"])

    def test_every_rule_is_a_rule_of_one_of_the_three_rule_sets(self):
        for rule in self.rules:
            with self.subTest(rule=rule):
                self.assertRegex(rule, r"^(no-[a-z-]+|security/detect-[A-Za-z-]+|@microsoft/sdl/no-[a-z-]+)$")

    def test_what_is_known_to_be_dangerous_gates_and_the_heuristics_only_warn(self):
        for rule in ("no-eval", "security/detect-eval-with-expression", "@microsoft/sdl/no-inner-html",
                     "@microsoft/sdl/no-electron-node-integration", "@microsoft/sdl/no-angular-bypass-sanitizer",
                     "security/detect-bidi-characters"):
            self.assertEqual(self.rules[rule], "error", rule)
        for rule in ("security/detect-unsafe-regex", "security/detect-child-process", "security/detect-non-literal-fs-filename"):
            self.assertEqual(self.rules[rule], "warn", rule)

    def test_tests_and_generated_code_are_not_scanned_and_nothing_else_is(self):
        # The test helpers and the generated client are named folder by folder: no `**/testing/**` that would also
        # hide a folder of that name in the product code.
        self.assertIn("ignores: ['**/*.d.ts', '**/*.spec.ts', '**/*.test.ts', 'frontend/src/testing/**', 'frontend/src/app/api/generated/**']", self.text)
        ignores = re.search(r"(?m)^\s+ignores: (\[.*\]),$", self.text).group(1)
        for pattern in ("**/testing", "**/generated"):
            self.assertNotIn(pattern, ignores, "a folder name at any depth would hide a folder of the product code")


class AcceptedFile(unittest.TestCase):
    def test_every_line_is_well_formed_and_within_a_year(self):
        today = datetime.now(timezone.utc).date()
        entries = security.parse_accepted(read(SECURITY / "accepted.tsv"), today)
        for entry in entries:
            with self.subTest(key=entry.key):
                self.assertTrue(entry.key.startswith(("spotbugs:", "eslint:", "GHSA-", "CVE-")), "an acceptance is for a vulnerability or a static finding")

    def test_a_secret_is_never_accepted_here(self):
        # Secrets are allowlisted in gitleaks.toml, one file and one rule; an acceptance has no key for them.
        for entry in security.parse_accepted(read(SECURITY / "accepted.tsv"), datetime.now(timezone.utc).date()):
            self.assertNotRegex(entry.key, r"(?i)gitleaks|secret|token|password")


class Makefile(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.text = read(ROOT / "infra" / "security.mk")
        cls.root = read(ROOT / "Makefile")

    def lines(self):
        return [line for line in self.text.splitlines() if line.startswith("\t")]

    def test_it_is_included_by_the_root_makefile_and_the_security_file_ends_the_stack(self):
        self.assertIn("\ninclude infra/security.mk\n", self.root)
        self.assertRegex(self.root, r"(?m)^STACK_FILES := .* -f docker-compose\.integrated\.yml -f docker-compose\.security\.yml$")
        self.assertRegex(self.root, r"(?m)^test-all: test license-check notices-check security$")
        self.assertRegex(self.root, r"(?m)^test-infra: .* test-infra-security$")

    def test_the_default_thresholds(self):
        self.assertRegex(self.text, r"(?m)^SECURITY_FAIL_ON \?= high$")
        self.assertRegex(self.text, r"(?m)^SECURITY_FAIL_ON_DEV \?= critical$")
        self.assertRegex(self.text, r"(?m)^SECURITY_FAIL_ON_JAVA \?= medium$")

    def test_security_runs_every_part_to_the_end(self):
        recipe = re.search(r"(?m)^security:\n(\t.*\n)+", self.text).group(0)
        self.assertIn("$(MAKE) -k --no-print-directory security-deps security-secrets security-sast-java security-sast-ts", recipe)

    def test_gitleaks_is_run_redacted_and_cannot_be_silenced_from_inside_the_repository(self):
        flags = re.search(r"(?s)GITLEAKS_FLAGS := (.*?)\n\n", self.text).group(1).replace("\\\n", " ")
        for flag in ("--redact", "--exit-code 0", "--ignore-gitleaks-allow", "-i /tmp", "--config /repo/infra/security/gitleaks.toml", "--report-format json", "--report-path -"):
            self.assertIn(flag, flags)
        # Every branch and every parent of a merge, not a simplified history; site/ is not read in the history either.
        self.assertIn('--log-opts="--all --full-history -- $(HISTORY_PATHS) :(exclude)site"', self.text)

    def test_a_gitleaksignore_in_the_scanned_folder_is_refused_before_every_scan(self):
        # gitleaks reads it from the folder it scans whatever `-i` says (found by the selftest), so it is refused.
        self.assertIn("guard_ignore = test ! -e $(1)/.gitleaksignore || { echo ", self.text)
        tree = re.search(r"(?ms)^security-secrets-tree-%:\n(.*?)\n\n", self.text).group(1)
        self.assertRegex(tree.splitlines()[0], r"^\t@\$\(call guard_ignore,\$\(if \$\(filter all,\$\*\),\.,\$\*\)\)$")
        history = re.search(r"(?ms)^security-secrets-history:\n(.*?)\n\n", self.text).group(1)
        self.assertIn("\t@$(call guard_ignore,.)\n", history)
        self.assertLess(history.index("guard_ignore"), history.index("$(GITLEAKS) git ."))

    def test_the_history_scan_needs_git_and_only_the_make_command_line_can_skip_it(self):
        self.assertNotIn("HAS_GIT", self.text)  # the old switch, which the environment could set
        self.assertIn("HISTORY_SKIPPED := $(and $(filter command line,$(origin SECURITY_HISTORY)),$(filter skip,$(SECURITY_HISTORY)))", self.text)
        history = re.search(r"(?ms)^security-secrets-history:\n(.*?)\n\n", self.text).group(1)
        self.assertRegex(history, r"(?s)^ifneq \(\$\(HISTORY_SKIPPED\),\)\n\t@echo [^\n]*SECURITY_HISTORY=skip\nelse ifeq \(\$\(wildcard \.git\),\)\n")
        self.assertRegex(history, r'\t@echo "security-secrets: FAIL there is no \.git folder[^\n]*" >&2; exit 1\nelse\n')
        # CI runs the target as it is: nothing in the workflow or the other makefiles sets the variable.
        for path in ((ROOT / ".github" / "workflows").glob("*.yml")):
            self.assertNotIn("SECURITY_HISTORY", read(path), path.name)
        self.assertNotIn("SECURITY_HISTORY", self.root)

    def test_gitleaks_stderr_is_kept_and_judged_because_its_exit_status_and_report_hide_a_scan_that_read_nothing(self):
        for name in ("gitleaks-tree-$*", "gitleaks-history"):
            self.assertIn(f"> $(REPORTS)/{name}.json 2> $(REPORTS)/{name}.log || {{ cat $(REPORTS)/{name}.log >&2; exit 1; }}", self.text)
            self.assertIn(f"--report /repo/$(REPORTS)/{name}.json --log /repo/$(REPORTS)/{name}.log", self.text)

    def test_osv_scanner_reports_every_package_so_a_missing_scan_is_seen(self):
        runs = [line for line in self.lines() if "scan source" in line]
        self.assertEqual(len(runs), 2)  # the scan and its selftest
        for line in runs:
            self.assertIn("--all-packages --format json", line)

    def test_every_report_is_emptied_before_its_scanner_runs_so_an_old_one_is_never_read(self):
        for report in ("osv.json", "gitleaks-tree-$*.json", "gitleaks-history.json", "spotbugs.xml", "eslint.json"):
            self.assertRegex(self.text, rf"(?m)^\t\$\(file > \$\(REPORTS\)/{re.escape(report)}\)$")
        for report in ("control.json", "real.json", "empty.json", "osv.json", "spotbugs.xml", "eslint.json"):
            self.assertRegex(self.text, rf"(?m)^\t\$\(file > \$\(SELFTEST\)/{re.escape(report)}\)$")

    def test_only_the_two_scanners_that_exit_1_for_findings_may_do_so(self):
        # osv-scanner (1: vulnerabilities found) and ESLint (1: errors found): any other status is a failure of the tool.
        tolerant = [line for line in self.lines() if "|| test $$? -eq 1" in line]
        self.assertEqual(len(tolerant), 4)
        for line in tolerant:
            self.assertRegex(line, r"\$\(OSV\)|infra-osv|infra-sast-ts")
        for line in self.lines():
            if re.search(r"infra-gitleaks|infra-sast-java|\$\(GITLEAKS\)", line):
                self.assertNotRegex(line, r"\|\| (true|test|:)")  # only `|| { cat <log>; exit 1; }`, to show why it failed

    def test_a_scanner_report_is_judged_by_the_script_in_the_next_step_of_the_same_recipe(self):
        for command in ("deps", "secrets", "sast-java", "sast-ts"):
            self.assertRegex(self.text, rf"(?m)^\t@\$\(SEC\) {command} ")

    def test_captured_runs_are_quiet_and_images_are_built_before_they_run(self):
        # Compose writes build progress to stdout, which would end up in the report.
        for line in self.lines():
            if re.search(r"\$\(STACK\) run\b", line):
                self.fail(f"a run whose stdout is a report must use $(STACKQ): {line}")
        self.assertIn("STACKQ = $(COMPOSE) --progress quiet --profile dev --profile tools $(STACK_FILES)", self.text)
        self.assertIn("@$(STACK) build infra-sast-ts", self.text)

    def test_the_backend_image_is_built_first_and_on_its_own_and_then_the_scanner_image_on_top_of_it(self):
        # The scanner image starts from `shipcheck-backend:dev`: one command with both services does not say which
        # comes first, and a stale backend image would be analyzed.
        self.assertNotIn("build backend infra-sast-java", self.text)
        self.assertEqual(self.text.count("\t@$(STACK) build backend\n\t@$(STACK) build infra-sast-java\n"), 2)  # the scan and its selftest
        self.assertEqual(self.text.count("build infra-sast-java"), 2)

    def test_a_lane_without_what_is_scanned_is_an_error_for_the_lanes_of_this_project(self):
        self.assertIn("DEPS_REQUIRED := backend frontend desktop infra\n", self.text)
        self.assertIn("MISSING_DEPS := $(strip $(filter $(DEPS_REQUIRED),$(NO_DEPS)))", self.text)
        self.assertIn("SKIPPED_DEPS := $(strip $(filter-out $(DEPS_REQUIRED),$(NO_DEPS)))", self.text)
        self.assertRegex(self.text, r"(?m)^\t\$\(if \$\(MISSING_DEPS\),@echo \"security-deps: FAIL [^\n]*\" >&2; exit 1\)$")
        self.assertRegex(self.text, r"(?m)^\t\$\(if \$\(SKIPPED_DEPS\),@echo security-deps: skipped ")
        self.assertRegex(self.text, r'(?m)^else ifneq \(\$\(SAST_JAVA_WANTED\),\)\n\t@echo "security-sast-java: FAIL [^\n]*" >&2; exit 1\n')
        self.assertIn("SAST_TS_MISSING := $(strip $(filter-out $(SAST_TS_LANES),$(SAST_TS_WANTED)))", self.text)
        self.assertRegex(self.text, r'(?m)^ifneq \(\$\(SAST_TS_MISSING\),\)\n\t@echo "security-sast-ts: FAIL [^\n]*" >&2; exit 1\n')

    def test_the_selftest_has_fixed_thresholds_and_plants_every_kind_of_input(self):
        selftest = self.text.split("SELFTEST := ", 1)[1]
        self.assertNotIn("$(SECURITY_FAIL_ON", selftest)
        self.assertIn("--fail-on high --fail-on-dev critical", selftest)
        self.assertIn("--fail-on medium", selftest)
        for kind in ("lockfile", "java", "ts"):
            self.assertIn(f"$(PLANT) {kind} >", selftest)
        self.assertIn("$(PLANT) secrets --config $(GITLEAKS_CONFIG) > $(SELFTEST)/plant.tar", selftest)

    def test_the_secret_selftest_scans_with_the_defaults_then_with_the_real_flags_and_proves_the_silencers_do_not_work(self):
        recipe = re.search(r"(?ms)^security-selftest-secrets: .*?\n\n", self.text).group(0)
        steps = [
            "tar --no-same-owner -xf $(SELFTEST)/plant.tar -C $(SELFTEST)/tree",
            "$(SELFTEST_SCAN) $(GITLEAKS_DEFAULTS) > $(SELFTEST)/control.json",
            "$(SEC) secrets --selftest control --config $(GITLEAKS_CONFIG) --report /repo/$(SELFTEST)/control.json",
            "if ( $(call guard_ignore,$(SELFTEST)/tree) ) >/dev/null 2>&1; then echo ",
            "rm -f $(SELFTEST)/tree/.gitleaksignore",
            "$(SELFTEST_SCAN) $(GITLEAKS_FLAGS) > $(SELFTEST)/real.json",
            "$(SEC) secrets --selftest real --config $(GITLEAKS_CONFIG) --report /repo/$(SELFTEST)/real.json",
            "dir . $(GITLEAKS_FLAGS) > $(SELFTEST)/empty.json 2> $(SELFTEST)/empty.log",
            "$(SEC) secrets --selftest empty --report /repo/$(SELFTEST)/empty.json --log /repo/$(SELFTEST)/empty.log",
        ]
        positions = [recipe.find(step) for step in steps]
        self.assertNotIn(-1, positions, [s for s, p in zip(steps, positions) if p < 0])
        self.assertEqual(positions, sorted(positions), "the steps run in this order")
        # The control scan is the defaults of gitleaks: no configuration, no flag that turns a silencer off.
        defaults = re.search(r"(?m)^GITLEAKS_DEFAULTS := (.*)$", self.text).group(1)
        for flag in ("--config", "-i ", "--ignore-gitleaks-allow"):
            self.assertNotIn(flag, defaults)
        self.assertIn("--redact", defaults)

    def test_the_selftest_folders_exist_before_any_report_is_emptied(self):
        selftest = self.text.split("SELFTEST := ", 1)[1]
        # The folders exist before any `$(file > ...)` of a selftest recipe is expanded.
        self.assertRegex(selftest, r"(?m)^security-selftest-dirs:\n\t@mkdir -p ")
        for part in ("secrets", "deps", "sast-java", "sast-ts"):
            self.assertIn(f"security-selftest-{part}: security-selftest-dirs", selftest)

    def test_nothing_here_touches_the_host_docker_or_other_projects(self):
        for forbidden in ("docker.sock", "sudo", "prune", "docker stop", "docker rm", "--privileged", "-v /"):
            self.assertNotIn(forbidden, self.text)
        self.assertIn(".env", read(ROOT / "infra" / "scripts" / "security.py"))  # the local .env is left out of the tree scan


class TestHarness(unittest.TestCase):
    def test_the_make_harness_is_wired_into_test_infra(self):
        root = read(ROOT / "Makefile")
        self.assertIn("test-infra-security:\n\t@$(MAKE) -s --no-print-directory -C infra/tests/security\n", root)
        self.assertTrue((ROOT / "infra" / "tests" / "security" / "Makefile").is_file())


if __name__ == "__main__":
    unittest.main()
