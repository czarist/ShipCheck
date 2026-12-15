"""Isolation of the `infra-tools` service in docker-compose.yml (task X1).

The license tooling reads files that lanes produce, so its container gets no network, no
capabilities, no writable mount and no privileges. The compose file uses a small, regular
YAML subset, so plain text matching is enough. Run with `make test-infra`.
"""
import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]


def service_block(text, name):
    match = re.search(rf"(?m)^  {re.escape(name)}:\n((?:    .*\n|\n)+)", text)
    return match.group(1) if match else None


class InfraToolsIsolation(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.compose = (ROOT / "docker-compose.yml").read_text(encoding="utf-8")
        cls.block = service_block(cls.compose, "infra-tools")

    def test_service_exists_on_the_tools_profile(self):
        self.assertIsNotNone(self.block, "infra-tools service missing")
        self.assertIn('    profiles: ["tools"]\n', self.block)

    def test_image_is_pinned(self):
        self.assertRegex(self.block, r"(?m)^    image: python:\d+\.\d+\.\d+-alpine\d+\.\d+$")
        self.assertNotIn(":latest", self.block)

    def test_no_network(self):
        self.assertIn("    network_mode: none\n", self.block)
        self.assertNotIn("ports:", self.block)

    def test_read_only_root_with_a_small_tmpfs(self):
        self.assertRegex(self.block, r"(?m)^    read_only: true$")  # the service, not a mount
        self.assertRegex(self.block, r"(?m)^    tmpfs:\n      - /tmp:[^\n]*size=\d+m$")

    def test_no_capabilities_and_no_privilege_escalation(self):
        self.assertIn("    cap_drop: [ALL]\n", self.block)
        self.assertIn('    security_opt: ["no-new-privileges:true"]\n', self.block)
        for forbidden in ("cap_add", "privileged", "pid:", "ipc:", "devices:", "docker.sock"):
            self.assertNotIn(forbidden, self.block)

    def test_unprivileged_user(self):
        self.assertIn('    user: "65534:65534"\n', self.block)

    def test_every_mount_is_a_read_only_bind_of_an_existing_path(self):
        mounts = self.block.count("      - type: bind\n")
        self.assertGreaterEqual(mounts, 1)
        self.assertEqual(self.block.count("        read_only: true\n"), mounts)
        self.assertEqual(self.block.count("          create_host_path: false\n"), mounts)
        self.assertNotIn("type: volume", self.block)

    def test_entrypoint_is_isolated_python_without_bytecode(self):
        self.assertIn('    entrypoint: ["python", "-I", "-B"]\n', self.block)


if __name__ == "__main__":
    unittest.main()
