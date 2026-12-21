"""Every locally built image has a `build:` section (task X24): `make check-builds`.

The bug of E11 (`exporters-package-unity`): a service named an image the repository builds itself
(`shipcheck-...`) but had no `build:`, so Compose tried to pull it. It passed locally, where an earlier run had
built the image, and failed on the cold GitHub runner. This reads the JSON of `docker compose config --format json`
(the merged definition of one group of Compose files, every profile on) on stdin and fails, naming each such service.

A local image is one whose name, or any part of its repository path, starts with `shipcheck`: no registry
serves those. Every other image is the business of `check_stack.py` (pinned tags). A service without `image:` builds
or fails in Compose itself. Standard library only; it never prints an environment value (the rendered config holds
the session token). Exit status: 0 ok, 1 an offender, 2 usage or bad input.
"""
import json
import re
import sys

LOCAL = re.compile(r"(?:^|/)shipcheck[a-z0-9_.-]*(?:[:@/]|$)")


def is_local(image):
    return isinstance(image, str) and bool(LOCAL.search(image))


def problems(config):
    found = []
    for name, service in sorted((config.get("services") or {}).items()):
        image = service.get("image")
        if is_local(image) and not service.get("build"):
            found.append(f"{name}: image {image} is built by this repository but the service has no build: section "
                         "(a cold runner would try to pull it)")
    return found


def main(stdin, out, err, argv=()):
    if len(argv) != 1 or not re.fullmatch(r"[a-z0-9-]+", argv[0]):
        print("usage: check_builds.py <group>   (the JSON of `docker compose config --format json` on stdin)", file=err)
        return 2
    try:
        config = json.load(stdin)
        count = len(config.get("services") or {})
    except (ValueError, AttributeError):
        print("check-builds: input is not the JSON of `docker compose config --format json`", file=err)
        return 2
    found = problems(config)
    if found:
        for text in found:
            print(f"check-builds[{argv[0]}]: {text}", file=err)
        return 1
    print(f"check-builds[{argv[0]}]: ok, {count} services, every local image has a build: section", file=out)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.stdin, sys.stdout, sys.stderr, sys.argv[1:]))
