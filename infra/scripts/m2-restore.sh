#!/bin/sh
# X1c: unpack the cached Maven repository into the volume mounted at /m2 (make cache-maven-restore, inside the
# throwaway container; /cache is read-only). Fails closed: the members are listed first and the tar is refused
# when any is not a plain file or directory, or has an absolute or `..` path. Owner of the members is not taken
# from the tar: everything goes to 10001:10001, the user of the backend build container.
set -eu
tar_file=/cache/m2.tar
if [ ! -f "$tar_file" ]; then
  echo "cache-maven-restore: no cache, cold volume"
  exit 0
fi
# The listing is read with Python's tarfile, which shows the member names as stored (busybox tar strips a
# leading `/` and `../` from what it prints, so its listing cannot be used for this check).
python3 - "$tar_file" <<'PY'
import sys, tarfile
bad = []
with tarfile.open(sys.argv[1]) as t:
    for m in t:
        parts = m.name.split("/")
        if not (m.isreg() or m.isdir()):
            bad.append(("special member", m.name))
        elif m.name.startswith("/") or ".." in parts:
            bad.append(("absolute or .. path", m.name))
if bad:
    for why, name in bad[:5]:
        print(f"cache-maven-restore: REFUSED, {why}: {name!r}", file=sys.stderr)
    sys.exit(1)
PY
tar -xf "$tar_file" -C /m2 --no-same-owner
chown -R 10001:10001 /m2
echo "cache-maven-restore: restored $(du -sh /m2 | cut -f1)"
