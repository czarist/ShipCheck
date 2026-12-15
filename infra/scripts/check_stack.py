"""Rules for the rendered Compose configuration of the integrated stack (task X2).

`make check-stack` pipes `docker compose ... config --format json` (the root file merged with the
backend and frontend lane files and docker-compose.integrated.yml) into this script. Unlike the text
checks of `make check-compose`, this sees what Compose will really create after merging, so a lane
file cannot publish PostgreSQL, bind a port to all interfaces or use host networking unnoticed.
Standard library only. It never prints an environment value (the rendered config holds the token).
"""
import json
import re
import sys

# Every published port the stack may have: service -> container ports. A fixed list on purpose: a lane that
# adds a port gets a failing `make check-stack` until the infra lane adds it here (and infra/README.md and
# SECURITY.md say why), so no service becomes reachable from the host unnoticed.
ALLOWED_PUBLISHED = {
    "backend": {8080},
    "frontend-dev": {4200},
    "infra-portprobe-backend": {8080},
    "infra-portprobe-frontend": {4200},
}
LOOPBACK = "127.0.0.1"
# docker-compose.external.yml (the Electron `external` run): the origins and Host names it sets, literally.
PACKAGED_ORIGIN = "app://shipcheck"
EXTERNAL_ORIGINS = ["http://localhost:4200", PACKAGED_ORIGIN]
EXTERNAL_HOSTS = ["backend"]
# Images built by the repository itself carry this prefix and a `build:` section; everything else must be pinned.
LOCAL_IMAGE = re.compile(r"shipcheck-[a-z0-9-]+:[A-Za-z0-9._-]+")
# Namespaces a service may not share with the host or with another container.
SHARED_NAMESPACE_KEYS = ("network_mode", "pid", "ipc")
HOST_ONLY_KEYS = ("userns_mode", "uts", "cgroup")
# Host paths that are never bound into a container, whatever the mode: the whole filesystem, the runtime
# directories (their sockets), and the kernel and configuration trees. Exactly these, and below them for
# the trees (a repository checked out under /run/media is fine; a socket anywhere is not).
FORBIDDEN_BIND_EXACT = ("/", "/run", "/var/run", "/var", "/usr", "/boot", "/root", "/home")
FORBIDDEN_BIND_TREES = ("/proc", "/sys", "/etc", "/dev", "/var/lib/docker")


def bind_problem(source):
    """Why a bind mount source is refused, or None. Windows paths and named pipes are covered too."""
    path = source.replace("\\", "/").rstrip("/")
    lowered = path.lower()
    if lowered.startswith(("//./pipe", "//?/pipe")):
        return "a Windows named pipe (the Docker engine) must never be mounted"
    if lowered.endswith(".sock") or "docker.sock" in lowered:
        return "a socket (the Docker socket included) must never be mounted"
    if path == "" or re.fullmatch(r"[A-Za-z]:", path):
        return f"the whole filesystem or drive {source!r} must never be mounted"
    if path in FORBIDDEN_BIND_EXACT:
        return f"the host directory {source!r} must never be mounted"
    for tree in FORBIDDEN_BIND_TREES:
        if path == tree or path.startswith(tree + "/"):
            return f"the host tree {tree} must never be mounted ({source!r})"
    return None


def image_problem(name, image, built=False):
    if not image:
        return None  # built from a Dockerfile, no image name to pin
    if LOCAL_IMAGE.fullmatch(image):
        if built:
            return None
        return f"{name}: image {image} looks local but the service has no build section, so it would be pulled; pin a version"
    if re.fullmatch(r"[^@\s]+@sha256:[0-9a-f]{64}", image):
        return None  # pinned by digest
    tag = image.split("@", 1)[0].rsplit(":", 1)
    if len(tag) == 2 and "/" not in tag[1] and tag[1]:
        if tag[1] == "latest":
            return f"{name}: image {image} uses the latest tag; pin a version"
        return None
    return f"{name}: image {image} has no tag; pin a version"


def split_list(value):
    return [item.strip() for item in (value or "").split(",") if item.strip()]


def problems(config, external=False):
    found = []
    if config.get("name") != "shipcheck":
        found.append(f"project name is {config.get('name')!r}, expected 'shipcheck'")
    services = config.get("services") or {}
    for required in ("postgres", "backend"):
        if required not in services:
            found.append(f"service {required} is missing from the stack")
    for name, service in sorted(services.items()):
        ports = service.get("ports") or []
        if name == "postgres" and ports:
            found.append("postgres publishes a port: it must stay internal to the Compose network")
        allowed = ALLOWED_PUBLISHED.get(name, set())
        for port in ports:
            target, host_ip = port.get("target"), port.get("host_ip")
            published = str(port.get("published") or "")
            if host_ip != LOOPBACK:
                found.append(f"{name}: container port {target} is published on {host_ip or 'all interfaces'}, only {LOOPBACK} is allowed")
            if not published.isdigit():
                found.append(f"{name}: container port {target} has no fixed host port (got {published!r})")
            if not isinstance(target, int) or isinstance(target, bool):
                found.append(f"{name}: a published port has no container port (target is {target!r})")
            elif target not in allowed:
                found.append(f"{name}: publishes container port {target}, which is not in the allowed list of infra/scripts/check_stack.py")
        for key in SHARED_NAMESPACE_KEYS:
            value = str(service.get(key) or "")
            if value == "host" or value.startswith(("container:", "service:")):
                found.append(f"{name}: {key}: {value} is not allowed (no namespace shared with the host or another container)")
        for key in HOST_ONLY_KEYS:
            if service.get(key) == "host":
                found.append(f"{name}: {key}: host is not allowed")
        if service.get("cgroup_parent"):
            found.append(f"{name}: cgroup_parent is not allowed")
        if service.get("privileged"):
            found.append(f"{name}: privileged is not allowed")
        if service.get("cap_add"):
            found.append(f"{name}: cap_add is not allowed")
        if service.get("devices"):
            found.append(f"{name}: devices are not allowed")
        if service.get("extra_hosts"):
            found.append(f"{name}: extra_hosts is not allowed (host-gateway would reach services on the host)")
        for option in service.get("security_opt") or []:
            lowered = str(option).lower().replace(":", "=")
            if "unconfined" in lowered or lowered in ("label=disable", "no-new-privileges=false"):
                found.append(f"{name}: security_opt {option} removes a confinement and is not allowed")
        for volume in service.get("volumes") or []:
            # X3: only `make samples` (infra-samples) writes the sample builds; the backend and the smoke only read them.
            if volume.get("type") == "volume" and volume.get("source") == "samples" and name != "infra-samples" and not volume.get("read_only"):
                found.append(f"{name}: the volume samples is mounted read-write; only infra-samples (make samples) may write the sample builds")
            if volume.get("source"):
                issue = bind_problem(str(volume.get("source") or ""))
                if issue:
                    found.append(f"{name}: {issue}")
        issue = image_problem(name, service.get("image"), built=bool(service.get("build")))
        if issue:
            found.append(issue)

    backend = services.get("backend") or {}
    environment = backend.get("environment") or {}
    origins = split_list(environment.get("SHIPCHECK_ALLOWED_ORIGINS"))
    if not origins:
        found.append("backend: SHIPCHECK_ALLOWED_ORIGINS is empty")
    for origin in origins:
        if origin in ("*", "null") or "*" in origin:
            found.append(f"backend: SHIPCHECK_ALLOWED_ORIGINS contains {origin!r}, which is never allowed")
    hosts = split_list(environment.get("SHIPCHECK_ALLOWED_HOSTS"))
    for host in hosts:
        if not re.fullmatch(r"[A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?", host):
            found.append(f"backend: SHIPCHECK_ALLOWED_HOSTS entry {host!r} must be a host name without port")
    if external:
        # docker-compose.external.yml: exactly these literals, for the backend and for the smoke container that
        # checks every origin the backend lists. Nothing else is added by that override.
        for name, service in (("backend", backend), ("infra-smoke", services.get("infra-smoke") or {})):
            values = service.get("environment") or {}
            if sorted(split_list(values.get("SHIPCHECK_ALLOWED_ORIGINS"))) != sorted(EXTERNAL_ORIGINS):
                found.append(f"{name}: with docker-compose.external.yml SHIPCHECK_ALLOWED_ORIGINS must be exactly {','.join(EXTERNAL_ORIGINS)}")
            if split_list(values.get("SHIPCHECK_ALLOWED_HOSTS")) != EXTERNAL_HOSTS:
                found.append(f"{name}: with docker-compose.external.yml SHIPCHECK_ALLOWED_HOSTS must be exactly {','.join(EXTERNAL_HOSTS)}")
    elif PACKAGED_ORIGIN in origins:
        found.append(f"backend: SHIPCHECK_ALLOWED_ORIGINS allows {PACKAGED_ORIGIN} without docker-compose.external.yml; "
                     f"that origin is only for the Electron external run (`make up EXTERNAL=1`)")
    if environment.get("QUARKUS_PROFILE") != "dev":
        found.append("backend: the integrated stack runs the dev profile")
    if "backend" in services and not backend.get("healthcheck"):
        found.append("backend: no healthcheck, so `make up --wait` would not wait for it")
    return found


def main(stdin, out, err, argv=()):
    if list(argv) not in ([], ["--external"]):
        print("usage: check_stack.py [--external]   (the JSON of `docker compose config --format json` on stdin)", file=err)
        return 2
    external = bool(argv)
    try:
        config = json.load(stdin)
    except ValueError:
        print("check-stack: input is not the JSON of `docker compose config --format json`", file=err)
        return 2
    found = problems(config, external)
    if found:
        for text in found:
            print(f"check-stack: {text}", file=err)
        return 1
    count = len(config.get("services") or {})
    extra = f", origins {','.join(EXTERNAL_ORIGINS)} and Host {','.join(EXTERNAL_HOSTS)} only (external override)" if external else ""
    print(f"check-stack: ok, {count} services, ports only on {LOOPBACK}, postgres internal{extra}", file=out)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.stdin, sys.stdout, sys.stderr, sys.argv[1:]))
