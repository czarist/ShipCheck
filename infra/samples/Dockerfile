# The image of `make samples` (task X3): the same Python as the other infra tools, plus the folder the generator
# writes to. A named volume takes its owner and mode from this folder when it is first created, so the generator
# runs as an unprivileged user (65534) and needs neither root nor a writable bind mount of the checkout (whose owner
# is not the container's user on every machine, `AGENTS.md` testing doctrine item 5).
FROM python:3.15.3-alpine3.25
RUN install -d -o 65534 -g 65534 -m 0755 /samples
