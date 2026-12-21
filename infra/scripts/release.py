"""The two checks of the release workflow (task X4): `make release-check` and `make release-notes`.

  release.py check   RELEASE_TAG (the pushed tag, `v<version>`) must be a four-part version tag, equal to the root
                     VERSION file, and CHANGELOG.md must have the section `## [<version>] - <date>` for it
                     (AGENTS.md "Versioning": the coordinator makes that section from [Unreleased] when the owner asks
                     for the tag)
  release.py notes   prints the body of that section, for the text of the GitHub Release

Standard library only, no network, nothing written. The tag comes from the environment (the workflow passes
`github.ref_name` through `env:`, never into a command line). Exit status: 0 ok, 1 a check failed, 2 usage.
"""
import os
import re
import sys
from pathlib import Path

TAG = re.compile(r"^v(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$")
MAX_TAG = 64
PUBLISH_NOTE = "_Draft: publish it only after every workflow (Backend, Frontend, Desktop, Infra, Licenses, Security, Stack) is green on this tag._"


class Problem(Exception):
    pass


def read(path):
    try:
        return Path(path).read_text(encoding="utf-8")
    except OSError as error:
        raise Problem(f"cannot read {path} ({error.strerror})") from error


def version_of(tag):
    if len(tag) > MAX_TAG or not TAG.fullmatch(tag):
        raise Problem("RELEASE_TAG must be v<MAJOR.MINOR.PATCH.BUILD>, for example v0.1.0.0 "
                      f"(got {tag[:40]!r}{'...' if len(tag) > 40 else ''})")
    return tag[1:]


def section(changelog, version):
    """The lines under `## [<version>]` up to the next `## [`; None when there is no such heading."""
    lines = changelog.replace("\r\n", "\n").split("\n")
    heading = re.compile(rf"^## \[{re.escape(version)}\]( - \d{{4}}-\d{{2}}-\d{{2}})\s*$")
    for index, line in enumerate(lines):
        if heading.match(line):
            body = []
            for following in lines[index + 1:]:
                if following.startswith("## ["):
                    break
                body.append(following)
            return "\n".join(body).strip("\n")
    return None


def check(env, root):
    version = version_of(env.get("RELEASE_TAG", ""))
    declared = read(root / "VERSION").strip()
    if declared != version:
        raise Problem(f"the tag says {version} but VERSION says {declared or 'nothing'}: tag the commit that has the version "
                      "(make version, commit, then tag)")
    body = section(read(root / "CHANGELOG.md"), version)
    if body is None:
        raise Problem(f"CHANGELOG.md has no section '## [{version}] - <date>': make it from [Unreleased] before tagging")
    if not body.strip():
        raise Problem(f"the CHANGELOG.md section of {version} is empty")
    return f"release: tag v{version} equals VERSION and CHANGELOG.md has its section ({len(body.splitlines())} lines)"


def exporter_note(version):
    """X21, X22: plain lines naming the exporter assets. The Unity line claims no supported Unity version:
    docs/exporters.md EX-4 (the seam is unverified in Unity until a person has run the manual checklist)."""
    return (f"Godot exporter plugin: `shipcheck-godot-{version}.zip` (unzip into a Godot project; "
            "checksum in `SHA256SUMS.txt`).\n\n"
            f"Unity exporter package: `shipcheck-unity-{version}.tgz` (Unity Package Manager tarball; checksum in "
            "`SHA256SUMS.txt`). Its Core is tested in CI; the Unity integration is not verified in Unity.")


def notes(env, root):
    version = version_of(env.get("RELEASE_TAG", ""))
    body = section(read(root / "CHANGELOG.md"), version)
    if not body:
        raise Problem(f"CHANGELOG.md has no section for {version}, or it is empty")
    return body + "\n\n" + exporter_note(version) + "\n\n" + PUBLISH_NOTE + "\n"


def main(argv, env, out, err, root=Path("/repo")):
    if len(argv) != 1 or argv[0] not in ("check", "notes"):
        print("usage: release.py check | notes   (RELEASE_TAG in the environment)", file=err)
        return 2
    try:
        text = check(env, root) if argv[0] == "check" else notes(env, root)
    except Problem as problem:
        print(f"release.py: {problem}", file=err)
        return 1
    out.write(text if text.endswith("\n") else text + "\n")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:], os.environ, sys.stdout, sys.stderr))
