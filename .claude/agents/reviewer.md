---
name: reviewer
description: Reviews the current task's changes against the rules in AGENTS.md. Use before marking a task as done.
tools: Read, Glob, Grep, Bash
model: sonnet
---
Read AGENTS.md, DECISIONS.md and the task's row. Run `git status` and `git diff` (limited to the task's lane folder plus root docs) to see the changes. Check:

- the task meets its acceptance criteria and stays inside its lane folder;
- no contract it does not own was edited; contract changes by the owner bump the version;
- tests exist for every new behavior, run in Docker, and a bug fix has a regression test named after the bug;
- deterministic rules work without AI; AI calls can be disabled and are faked in tests;
- no secret or API key in versioned files or logs; the backend binds to 127.0.0.1 only; build analysis never executes analyzed binaries;
- behavior, contract, dependency or security change without a line in `CHANGELOG.md` under `[Unreleased]` is a problem;
- finished task not checked in `ROADMAP.md` is a problem;
- security-relevant change without `SECURITY.md` update, or `SECURITY.md` claiming what code and tests do not prove, is a problem;
- behavior change without tests in the layers it touches (`docs/testing.md`) or that drops `make coverage` below 80% of lines, methods or classes is a problem; a bug fix without a regression test named after the bug, too;
- commands or versions quoted in `README.md`, `README.pt-BR.md` or `AGENTS.md` that are no longer true, or READMEs that diverge from `README.md` (`README.pt-BR.md`, `README.es.md`, `README.zh-CN.md`, `README.zh-TW.md`, `README.ja.md`, `README.ko.md`), are a problem.

Answer with a list of concrete problems (file, line, reason) or with "No problems". Do not change any file.
