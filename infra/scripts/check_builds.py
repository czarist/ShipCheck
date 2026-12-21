"""Every locally built image has a `build:` section (tasks X24, X25): `make check-builds`.

The bug of E11 (`exporters-package-unity`): a service named an image the repository builds itself
(`shipcheck-...`) but had no `build:`, so Compose tried to pull it. It passed locally, where an earlier run had
built the image, and failed on the cold GitHub runner. This reads the JSON of `docker compose config --format json`
(the merged definition of one group of Compose files, every profile on) on stdin and fails, naming each such service.

The rule does not depend on names (X25): a service with an `image:` and no non-empty `build:` must be an image the
project pulls, that is one pinned by digest (`@sha256:`) or whose repository is on `infra/pulled-images.txt`. Anything
else is taken to be built by this repository and has to say how. A pulled image is never required to have a build.
Standard library only, reads the list and nothing else; it never prints an environment value (the rendered config holds
the session token). `--stale` (all groups' JSON on stdin) fails on a list entry no service uses. Exit status: 0 ok, 1 an offender, 2 usage or bad input.
"""
import json
import re
import sys
from pathlib import Path

PULLED_LIST = Path(__file__).resolve().parent.parent / "pulled-images.txt"
DIGEST = re.compile(r"@sha256:[0-9a-f]{64}$")


def repository(image):
    """`ghcr.io/x/y:1.2@sha256:...` -> `ghcr.io/x/y`; a registry port (`host:5000/x`) is kept."""
    base = image.split("@", 1)[0]
    head, _, last = base.rpartition("/")
    return (head + "/" if head else "") + last.split(":", 1)[0]


def is_digest_pinned(image):
    return isinstance(image, str) and bool(DIGEST.search(image))


def load_pulled(path=PULLED_LIST):
    names = set()
    for line in Path(path).read_text(encoding="utf-8").splitlines():
        entry = line.split("#", 1)[0].strip()
        if entry:
            names.add(entry)
    return names


def problems(config, pulled):
    found = []
    for name, service in sorted((config.get("services") or {}).items()):
        image = service.get("image")
        if not isinstance(image, str) or not image or service.get("build"):
            continue
        if is_digest_pinned(image) or repository(image) in pulled:
            continue
        found.append(f"{name}: image {image} is neither digest-pinned nor on infra/pulled-images.txt, so this repository "
                     "must build it, but the service has no build: section (a cold runner would try to pull it)")
    return found


def documents(text):
    """Every JSON document of a concatenation (one `docker compose config` per group)."""
    decoder, pos, found = json.JSONDecoder(), 0, []
    while True:
        while pos < len(text) and text[pos].isspace():
            pos += 1
        if pos >= len(text):
            return found
        document, pos = decoder.raw_decode(text, pos)
        found.append(document)


def stale(configs, pulled):
    """Entries of the list that no service of any rendered group uses (the list cannot go stale)."""
    used = {repository(service["image"]) for config in configs for service in (config.get("services") or {}).values()
            if isinstance(service.get("image"), str)}
    return sorted(pulled - used)


def main_stale(stdin, out, err, pulled=None):
    try:
        configs = documents(stdin.read())
        allowed = load_pulled() if pulled is None else pulled
        left = stale(configs, allowed)
    except (ValueError, AttributeError, TypeError, KeyError, OSError):
        print("check-builds: input is not the JSON of `docker compose config --format json` (one per group)", file=err)
        return 2
    if left:
        for entry in left:
            print(f"check-builds[list]: {entry}: on infra/pulled-images.txt but no Compose file uses it any more", file=err)
        return 1
    print(f"check-builds[list]: ok, {len(allowed)} pulled repositories, every one is used by a service", file=out)
    return 0


def main(stdin, out, err, argv=(), pulled=None):
    if tuple(argv) == ("--stale",):
        return main_stale(stdin, out, err, pulled)
    if len(argv) != 1 or not re.fullmatch(r"[a-z0-9-]+", argv[0]):
        print("usage: check_builds.py <group>   (the JSON of `docker compose config --format json` on stdin)", file=err)
        return 2
    try:
        config = json.load(stdin)
        count = len(config.get("services") or {})
    except (ValueError, AttributeError):
        print("check-builds: input is not the JSON of `docker compose config --format json`", file=err)
        return 2
    try:
        allowed = load_pulled() if pulled is None else pulled
    except OSError:
        print("check-builds: cannot read infra/pulled-images.txt", file=err)
        return 2
    found = problems(config, allowed)
    if found:
        for text in found:
            print(f"check-builds[{argv[0]}]: {text}", file=err)
        return 1
    print(f"check-builds[{argv[0]}]: ok, {count} services, every image is pulled or has a build: section", file=out)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.stdin, sys.stdout, sys.stderr, sys.argv[1:]))
