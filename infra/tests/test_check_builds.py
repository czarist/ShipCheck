"""Tests of infra/scripts/check_builds.py and infra/builds.mk (task X24): a locally built image needs a `build:` section.

`make check-builds` feeds the script the real merged Compose files; here a small configuration is bent one rule at
a time, and the Makefile text is checked for the groups and the self-test. Run with `make test-infra`.
"""
import copy
import io
import json
import re
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "scripts"))

import check_builds  # noqa: E402

ROOT = Path(__file__).resolve().parents[2]
GOOD = {"services": {
    "postgres": {"image": "postgres:19.0-alpine3.25"},
    "backend": {"image": "shipcheck-backend:dev", "build": {"context": "backend"}},
    "pkg-package": {"image": "shipcheck-desktop-package", "build": {"context": "."}},
    "unity": {"image": "mcr.microsoft.com/dotnet/sdk:9.0", "entrypoint": ["dotnet"]},
}}
PULLED = {"postgres", "mcr.microsoft.com/dotnet/sdk"}
DIGEST = "@sha256:" + "a" * 64


def run(config, group="stack", raw=None):
    out, err = io.StringIO(), io.StringIO()
    stdin = io.StringIO(raw if raw is not None else json.dumps(config))
    return check_builds.main(stdin, out, err, [group], pulled=PULLED), out.getvalue(), err.getvalue()


class Rules(unittest.TestCase):
    def test_a_good_configuration_passes(self):
        code, out, err = run(GOOD)
        self.assertEqual((code, err), (0, ""))
        self.assertIn("4 services", out)

    def test_the_e11_bug_a_shipcheck_image_without_build_fails_and_names_the_service(self):
        bad = copy.deepcopy(GOOD)
        bad["services"]["exporters-package-unity"] = {"image": "shipcheck-exporters-unity:1"}
        code, out, err = run(bad, group="exporters")
        self.assertEqual((code, out), (1, ""))
        self.assertIn("check-builds[exporters]: exporters-package-unity: image shipcheck-exporters-unity:1", err)
        self.assertEqual(err.count("\n"), 1, "only the offender is named")

    def test_removing_the_build_of_a_good_service_makes_it_fail(self):
        for name in ("backend", "pkg-package"):
            bad = copy.deepcopy(GOOD)
            del bad["services"][name]["build"]
            code, _, err = run(bad)
            self.assertEqual(code, 1, name)
            self.assertIn(f"{name}: image ", err)

    def test_every_offender_is_named_in_order(self):
        bad = copy.deepcopy(GOOD)
        bad["services"]["b-late"] = {"image": "shipcheck-b"}
        bad["services"]["a-early"] = {"image": "shipcheck-a:2", "build": {}}  # an empty build is no build
        code, _, err = run(bad)
        self.assertEqual(code, 1)
        self.assertEqual([line.split(": ")[1] for line in err.splitlines()], ["a-early", "b-late"])

    def test_a_local_image_under_a_non_shipcheck_name_and_without_build_fails_and_names_the_service(self):
        for image in ("acme/tools:1", "tools", "registry.example:5000/team/tools:2", "myshipcheck-x:1"):
            bad = copy.deepcopy(GOOD)
            bad["services"]["renamed"] = {"image": image}
            code, out, err = run(bad)
            self.assertEqual((code, out), (1, ""), image)
            self.assertIn(f"check-builds[stack]: renamed: image {image} ", err)
            self.assertEqual(err.count("\n"), 1)
        built = copy.deepcopy(GOOD)
        built["services"]["renamed"] = {"image": "acme/tools:1", "build": {"context": "."}}
        self.assertEqual(run(built)[0], 0)

    def test_a_digest_pinned_image_without_build_passes_even_when_not_on_the_list(self):
        config = {"services": {"scanner": {"image": "ghcr.io/x/scanner:v1" + DIGEST}, "bare": {"image": "other" + DIGEST}}}
        self.assertEqual(run(config)[::2], (0, ""))

    def test_a_tag_only_pulled_image_off_the_list_fails_and_names_the_service(self):
        bad = {"services": {"scanner": {"image": "ghcr.io/x/scanner:v1"}, "db": {"image": "postgres:19"}}}
        code, _, err = run(bad)
        self.assertEqual(code, 1)
        self.assertEqual([line.split(": ")[1] for line in err.splitlines()], ["scanner"])
        self.assertIn("neither digest-pinned nor on infra/pulled-images.txt", err)

    def test_a_pulled_image_is_never_required_to_have_a_build(self):
        config = {"services": {"a": {"image": "postgres:19.0-alpine3.25"}, "b": {"image": "postgres"},
                               "c": {"image": "mcr.microsoft.com/dotnet/sdk:9.0", "build": {}}}}
        self.assertEqual(run(config)[::2], (0, ""))

    def test_repository_strips_tag_and_digest_but_keeps_a_registry_port(self):
        for image, repo in {"postgres": "postgres", "postgres:19": "postgres", "a/b:1@sha256:" + "b" * 64: "a/b",
                            "ghcr.io/x/y" + DIGEST: "ghcr.io/x/y", "host:5000/x:2": "host:5000/x"}.items():
            self.assertEqual(check_builds.repository(image), repo)
        self.assertTrue(check_builds.is_digest_pinned("x:1" + DIGEST))
        for image in ("x:1", "x@sha256:abc", "", None, 3):
            self.assertFalse(check_builds.is_digest_pinned(image), image)

    def test_the_list_parser_reads_one_repository_per_line_and_ignores_comments(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "list.txt"
            path.write_text("# c\n\npostgres   # why\n  a/b  \n", encoding="utf-8")
            self.assertEqual(check_builds.load_pulled(path), {"postgres", "a/b"})
        self.assertEqual(check_builds.main(io.StringIO('{"services": {"x": {"image": "postgres"}}}'), io.StringIO(),
                                           io.StringIO(), ["g"], pulled=set()), 1)

    def test_a_service_without_an_image_is_not_this_checks_business(self):
        self.assertEqual(run({"services": {"x": {"build": {"context": "."}}, "y": {}}})[0], 0)
        self.assertEqual(run({})[0], 0)

    def test_bad_input_and_usage_are_exit_2_and_print_no_values(self):
        self.assertEqual(run(None, raw="not json")[0], 2)
        self.assertEqual(run(None, raw="[]")[0], 2)
        for argv in ([], ["a", "b"], ["Bad Group"]):
            self.assertEqual(check_builds.main(io.StringIO("{}"), io.StringIO(), io.StringIO(), argv), 2)
        bad = {"services": {"s": {"image": "shipcheck-s", "environment": {"SHIPCHECK_SESSION_TOKEN": "sekret-value"}}}}
        self.assertNotIn("sekret-value", run(bad)[2])

    def test_the_script_is_standard_library_only_offline_and_writes_nothing(self):
        code = (ROOT / "infra" / "scripts" / "check_builds.py").read_text(encoding="utf-8")
        self.assertEqual(sorted(re.findall(r"(?m)^(?:import|from) (\w+)", code)), ["json", "pathlib", "re", "sys"])
        for forbidden in ("write_text", "open(", "subprocess", "urllib", "socket"):
            self.assertNotIn(forbidden, code)


class Wiring(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.mk = (ROOT / "infra" / "builds.mk").read_text(encoding="utf-8")
        cls.root = (ROOT / "Makefile").read_text(encoding="utf-8")

    def test_the_groups_are_the_ones_the_lane_makefiles_merge(self):
        for group, files in {
            "backend": "-f docker-compose.yml -f backend/docker-compose.backend.yml",
            "frontend": "-f docker-compose.yml -f frontend/docker-compose.yml",
            "exporters": "-f exporters/docker-compose.exporters.yml",
            "e2e": "-f infra/e2e/docker-compose.yml",
            "e2e-mcp": "-f infra/e2e/docker-compose.mcp.yml",
        }.items():
            self.assertIn(f"BUILD_FILES_{group} := {files}\n", self.mk)
        self.assertIn("BUILD_FILES_stack := $(STACK_FILES) -f docker-compose.external.yml -f infra/e2e/docker-compose.db.yml\n", self.mk)
        for name in ("docker-compose.yml", "docker-compose.renderer.yml", "docker-compose.external.yml", "docker-compose.package.yml"):
            self.assertIn(f"desktop/{name}", re.search(r"BUILD_FILES_desktop := .*", self.mk).group(0))
        self.assertIn("BUILD_GROUPS := stack backend frontend desktop exporters e2e e2e-mcp\n", self.mk)

    def test_every_profile_is_rendered_and_a_file_in_no_group_is_an_error_and_site_is_never_listed(self):
        self.assertIn('config --format json | $(TOOLS) /repo/infra/scripts/check_builds.py $*', self.mk)
        self.assertIn('--profile "*"', self.mk)
        self.assertIn("$(error check-builds: Compose file(s) in no group of infra/builds.mk: $(BUILD_UNCOVERED))", self.mk)
        self.assertIn("filter-out site/%", self.mk)
        self.assertNotRegex(self.mk, r"(?m)^[^#\n]*\bsite/(?!%)")

    def test_it_is_plugged_into_the_root_makefile_and_check_infra_so_that_ci_runs_it(self):
        self.assertIn("include infra/builds.mk\n", self.root)
        line = re.search(r"(?m)^check-infra:.*$", self.root).group(0)
        self.assertIn(" check-builds check-builds-selftest ", line)

    def test_check_builds_renders_without_a_dotenv_or_a_session_token_regression_of_the_runner_failure(self):
        # GitHub (dev, 9c002e1): "required variable SHIPCHECK_SESSION_TOKEN is missing a value" in the desktop group,
        # because the render used .env / .env.example. It must use only the placeholder file, never .env.
        self.assertIn("BUILD_COMPOSE := docker compose -p shipcheck --env-file infra/check-builds.env\n", self.mk)
        recipes = [line for line in self.mk.splitlines() if "config --format json" in line]
        self.assertGreaterEqual(len(recipes), 3)
        for line in recipes:
            self.assertIn("$(BUILD_COMPOSE)", line)
            self.assertNotIn("$(COMPOSE)", line)
            self.assertNotIn("ENV_FILE", line)
        env = (ROOT / "infra" / "check-builds.env").read_text(encoding="utf-8")
        given = set(re.findall(r"(?m)^([A-Z_]+)=\S+$", env))
        compose = (ROOT / "docker-compose.yml").read_text(encoding="utf-8")
        for name in set(re.findall(r"\$\{([A-Z_]+):\?", compose)):
            self.assertIn(name, given, f"{name} is required by docker-compose.yml")
        self.assertIn("SHIPCHECK_SESSION_TOKEN", given)  # required by docker-compose.external.yml
        self.assertNotRegex(env, r"(?i)sk-|ghp_|[0-9a-f]{32}")  # placeholders, no secret
        self.assertIn("env -u SHIPCHECK_SESSION_TOKEN", self.mk)  # the self-test renders with the token unset

    def test_the_self_test_injects_services_without_build_and_demands_they_be_named(self):
        self.assertIn("image: shipcheck-injected:1", self.mk)
        self.assertIn("image: acme-injected/tools:1", self.mk)  # X25: a name that does not say shipcheck
        self.assertIn('grep -q "injected-without-build"', self.mk)
        self.assertIn('grep -q "injected-renamed-without-build"', self.mk)
        self.assertIn("-ne 1", self.mk)


class PulledList(unittest.TestCase):
    """The list cannot go stale: it is checked against every `image:` of every Compose file (site/ never read)."""

    @classmethod
    def setUpClass(cls):
        cls.listed = check_builds.load_pulled()
        files = [p for pattern in ("docker-compose*.y*ml", "*/docker-compose*.y*ml", "*/*/docker-compose*.y*ml")
                 for p in ROOT.glob(pattern) if p.relative_to(ROOT).parts[0] != "site"]
        cls.images = {}
        for path in files:
            for image in re.findall(r"(?m)^\s*image:\s*(\S+)", path.read_text(encoding="utf-8")):
                cls.images.setdefault(check_builds.repository(image), set()).add(path.name)

    def test_the_list_is_found_and_every_entry_is_one_bare_repository(self):
        self.assertGreaterEqual(len(self.listed), 5)
        for entry in self.listed:
            self.assertRegex(entry, r"^[a-z0-9][a-z0-9._/-]*$", "no tag, no digest, no spaces")

    def test_every_pulled_image_the_compose_files_use_is_on_the_list(self):
        self.skip_unless_all_mounted()
        pulled = {repo for repo in self.images if not repo.split("/")[-1].startswith("shipcheck")}
        self.assertEqual(sorted(pulled - self.listed), [], "a pulled image missing from infra/pulled-images.txt")

    def test_every_entry_on_the_list_is_still_used_by_a_compose_file(self):
        self.skip_unless_all_mounted()
        self.assertEqual(sorted(self.listed - set(self.images)), [], "a stale entry in infra/pulled-images.txt")

    def skip_unless_all_mounted(self):
        # The infra-tools container mounts only some Compose files; `make check-builds-list` does this on the rendered
        # groups, which see every file. With the whole tree mounted (or on a host) these two run for real.
        if not all((ROOT / name).exists() for name in ("desktop/docker-compose.package.yml", "backend/docker-compose.backend.yml")):
            self.skipTest("not every Compose file is mounted here; `make check-builds-list` checks the rendered groups")

    def test_the_stale_check_names_an_entry_no_service_uses_and_passes_when_all_are_used(self):
        configs = [{"services": {"a": {"image": "postgres:1"}, "b": {"image": "x" + DIGEST}}}, {"services": {"c": {}}}]
        self.assertEqual(check_builds.stale(configs, {"postgres", "x", "gone"}), ["gone"])
        out, err = io.StringIO(), io.StringIO()
        raw = "\n".join(json.dumps(c) for c in configs)
        self.assertEqual(check_builds.main(io.StringIO(raw), out, err, ["--stale"], pulled={"postgres", "gone"}), 1)
        self.assertIn("check-builds[list]: gone: ", err.getvalue())
        self.assertEqual(check_builds.main(io.StringIO(raw), io.StringIO(), io.StringIO(), ["--stale"], pulled={"postgres", "x"}), 0)
        self.assertEqual(check_builds.main(io.StringIO("nope"), io.StringIO(), io.StringIO(), ["--stale"], pulled=set()), 2)

    def test_the_list_check_is_part_of_check_builds(self):
        mk = (ROOT / "infra" / "builds.mk").read_text(encoding="utf-8")
        self.assertIn("check-builds: $(addprefix check-builds-,$(BUILD_GROUPS)) check-builds-list\n", mk)
        self.assertIn("check_builds.py --stale", mk)

    def test_no_entry_is_a_shipcheck_image_the_repository_builds(self):
        for entry in self.listed:
            self.assertFalse(entry.split("/")[-1].startswith("shipcheck"), entry)

    def test_every_entry_says_why(self):
        for line in (ROOT / "infra" / "pulled-images.txt").read_text(encoding="utf-8").splitlines():
            if line.strip() and not line.startswith("#"):
                self.assertRegex(line, r"#\s*\S", line)


if __name__ == "__main__":
    unittest.main()
