"""The two checks of the release workflow (task X4): `make release-check` and `make release-notes`.

  release.py check   RELEASE_TAG (the pushed tag, `v<version>`) must be a four-part version tag, equal to the root
                     VERSION file, and CHANGELOG.md must have the section `## [<version>] - <date>` for it
                     (AGENTS.md "Versioning": the coordinator makes that section from [Unreleased] when the owner asks
                     for the tag)
  release.py notes   prints the text of the GitHub Release: the CHANGELOG sections from the first version after the
                     last *published* release up to the tag's own (X23). A red tag that was never published, so its
                     section would be lost, is carried by the next release. "Published" is the file of
                     `make release-published` (infra/scripts/release_published.py, the GitHub API with the job's token);
                     this script reads that file and stays offline. A missing, unreadable or empty file, or no published
                     version older than the tag, is a failure, never a silent fallback to the tag's own section.

Standard library only, no network, nothing written. The tag comes from the environment (the workflow passes
`github.ref_name` through `env:`, never into a command line). Exit status: 0 ok, 1 a check failed, 2 usage.
"""
import os
import re
import json
import sys
from pathlib import Path

TAG = re.compile(r"^v(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$")
MAX_TAG = 64
PUBLISH_NOTE = "_Draft: publish it only after every workflow (Backend, Frontend, Desktop, Infra, Licenses, Security, Stack) is green on this tag._"


PUBLISHED = "infra/reports/published-releases.json"
HEADING = re.compile(r"^## \[(\d+\.\d+\.\d+\.\d+)\] - \d{4}-\d{2}-\d{2}\s*$")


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
    """X21, X22, X26, X27, X28, X29: plain lines naming the exporter assets. The Unity line claims no supported Unity version:
    docs/exporters.md EX-4 (the seam is unverified in Unity until a person has run the manual checklist).
    The Godot 3 line says only what is tested: Godot 3.6.3 (EX-17, DECISIONS.md #55).
    The Unreal line carries the label of docs/exporters.md 13: source only, built with the reader's own engine.
    The Ren'Py line carries the EX-47 label of docs/exporters.md 14.
    The MonoGame line carries the EX-62 label of docs/exporters.md 15 as far as it has shipped: MonoGame and FNA (E52), all seven formats (E53)."""
    return (f"Godot exporter plugin: `shipcheck-godot-{version}.zip` (unzip into a Godot project; "
            "checksum in `SHA256SUMS.txt`).\n\n"
            f"Godot 3 exporter plugin: `shipcheck-godot3-{version}.zip` (unzip into a Godot 3 project; tested on Godot 3.6.3 only, 3.0 to 3.5 and 3.7 are not tested; "
            "checksum in `SHA256SUMS.txt`).\n\n"
            f"Unreal exporter plugin: `shipcheck-unreal-{version}.zip` (Unreal Engine 5.9 target; core tested in CI; not verified in Unreal. "
            "Source only: copy it into your project's `Plugins` folder and build it with your own engine; checksum in `SHA256SUMS.txt`).\n\n"
            f"Ren'Py exporter plugin: `shipcheck-renpy-{version}.zip` (unzip into your project's `game` folder; "
            "Ren'Py 8.6.2 tested in CI on Linux x86_64 (headless); Windows, macOS, a real GPU or audio device and other versions not tested; "
            "checksum in `SHA256SUMS.txt`).\n\n"
            f"MonoGame and FNA exporter: `shipcheck-monogame-{version}.zip` (source zip: add the project of your framework, in its `shipcheck` folder, to your game; "
            "writes all seven formats; the UI contrast and layout stress files hold only the elements the game reports. "
            "MonoGame 3.8.6.1 DesktopGL and FNA 26.12 tested in CI on Linux x86_64, headless, on .NET 8 and 11 runtimes; "
            "Windows, macOS, a real GPU, audio device or gamepad and other versions not tested; "
            "checksum in `SHA256SUMS.txt`).\n\n"
            f"Unity exporter package: `shipcheck-unity-{version}.tgz` (Unity Package Manager tarball; checksum in "
            "`SHA256SUMS.txt`). Its Core is tested in CI; the Unity integration is not verified in Unity.")


def key(version):
    return tuple(int(part) for part in version.split("."))


def previous_published(env, root, version):
    """The newest published version older than `version`, from the file `make release-published` wrote."""
    path = root / env.get("RELEASE_PUBLISHED", PUBLISHED)
    try:
        listed = json.loads(read(path))["published"]
        versions = [item for item in listed if isinstance(item, str) and re.fullmatch(r"\d+(\.\d+){3}", item)]
    except (ValueError, KeyError, TypeError) as error:
        raise Problem(f"{path} is not the list of published releases ({type(error).__name__}): run make release-published") from error
    older = [item for item in versions if key(item) < key(version)]
    if not older:
        raise Problem(f"no published release older than {version} in {path}: the notes cannot tell which sections "
                      "were never published")
    return max(older, key=key)


def sections_since(changelog, previous, version):
    """(heading, body) of every dated section with previous < version <= `version`, newest first."""
    lines = changelog.replace("\r\n", "\n").split("\n")
    found = []
    for index, line in enumerate(lines):
        match = HEADING.match(line)
        if match and key(previous) < key(match.group(1)) <= key(version):
            body = []
            for following in lines[index + 1:]:
                if following.startswith("## ["):
                    break
                body.append(following)
            found.append((key(match.group(1)), line.strip(), "\n".join(body).strip("\n")))
    return [(heading, body) for _, heading, body in sorted(found, reverse=True)]


def notes(env, root):
    version = version_of(env.get("RELEASE_TAG", ""))
    changelog = read(root / "CHANGELOG.md")
    own = section(changelog, version)
    if not own:
        raise Problem(f"CHANGELOG.md has no section for {version}, or it is empty")
    previous = previous_published(env, root, version)
    found = sections_since(changelog, previous, version)
    empty = [heading for heading, body in found if not body.strip()]
    if empty:
        raise Problem(f"the CHANGELOG.md section {empty[0]!r} is empty")
    if len(found) == 1:
        text = found[0][1]  # only the tag's own section: no heading, the Release has its title
    else:
        text = "\n\n".join(f"{heading}\n\n{body}" for heading, body in found)
    return text + "\n\n" + exporter_note(version) + "\n\n" + PUBLISH_NOTE + "\n"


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
