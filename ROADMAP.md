# Roadmap – ShipCheck

Task IDs and waves are defined in `AGENTS.md`.

## Phase 0 – Foundation (1 week)
- [x] LICENSE, CHANGELOG, README
- [x] Repository structure, Docker Compose, Makefile (X0)
- [x] REST contract 0.1 (B1)
- [x] Local Quarkus with health checks and database connection (B2)
- [x] Basic Angular setup with i18n (English, Portuguese) (F1)
- [x] Basic Electron shell (D1)
- [x] CI per lane, license check and third-party notices (X1)
- [x] Line endings normalized with `.gitattributes` (X5)

## Phase 1 – Core (1–2 weeks)
- [x] Base data model and module interface (B3)
- [x] Generic ingestion (B4)
- [x] AiAnalysisService + RestClient (B5)
- [x] Local settings (B6)
- [x] Base Angular UI (F2)
- [x] Embedded PostgreSQL for the packaged app (B12)
- [x] Electron starts and stops the backend (D2)
- [x] Integrated environment and smoke tests (X2)
- [x] Security scanners: dependency audit, secret scan, static analysis (X6)

## Phase 2 – Build Integrity Module (1–2 weeks)
- [x] Manifest format and folder/manifest analysis (B7)
- [x] Deterministic rules (B8)
- [x] Findings + AI report (B9)
- [x] Module UI (F3)
- [x] Sample builds and end-to-end smoke (X3)

## Phase 3 – Sequence / Input Module (1–2 weeks)
- [x] Sequence format and ingestion (B10)
- [x] Rules and AI summary (B11)
- [x] Timeline and curve UI (F4)

## Phase 4 – Polish and Packaging
- [x] Installers for Linux and Windows with electron-builder (D3)
- [x] Release workflow (X4)
- [x] UX and accessibility polish (F5)
- [x] Windows smoke of the installer (D5)
- [x] Windows smoke on a GitHub runner (X7)
- [x] End-to-end UI test against the integrated stack, with real sample builds and recordings (X8)
- [x] Test-only MCP to drive the screens, scenario file and a Haiku UI tester (X9)
- [x] End-to-end UI test on GitHub CI (X10)
- [x] The Linux `.deb` declares the ALSA library it needs (D6)
- [x] The UI in Spanish, Japanese, Korean, Simplified and Traditional Chinese (F8, D7; the e2e switches through every language, X12)
- [x] README in Spanish, Simplified Chinese, Traditional Chinese, Japanese and Korean
- [x] Traditional Chinese system tags (`zh-Hant`, `zh-HK`, `zh-MO`) open the UI in Traditional Chinese (F9, D8)
- [x] Translation review of the five new languages (F10)
- [x] Windows package refuses a modified `app.asar` (D9)
- [x] A local package always carries the current backend, and the package check proves its version (D10)

## Phase 5 – Expansion
- [x] Performance Budget: format approved (B13), module with rules and AI summary (B14, B15), results screen (F11), samples, smoke and end-to-end (X14)
- [x] Three flaky tests fixed at the root: the desktop stop log line (B16, a real shutdown race), a frontend announcer test (F12) and a parser memory test (B18, the parser held more memory than needed)
- [x] A highly compressed zip entry over a module's size limit is read and judged `too_large`, not skipped as `unreadable` (B17, a zip reader bug)
- [x] Audio Cues: format approved (B19), module with rules and AI summary (B20, B21), results screen (F13), samples, smoke and end-to-end (X15)
- [x] Translation review of the Audio Cues texts in es, ja, ko, zh-CN and zh-TW (F14)
- [x] UI Contrast: format approved (B22), module with rules and AI summary (B25, B26), results screen (F15), samples, smoke and end-to-end (X16)
- [x] Layout Stress: format approved (B23), module with rules and AI summary (B27, B28), results screen (F16), samples, smoke and end-to-end (X17)
- [x] Session Stability: format approved (B24), module with rules and AI summary (B29, B30), results screen (F17), samples, smoke and end-to-end (X18)
- [x] Translation review of the UI Contrast, Layout Stress and Session Stability texts in es, ja, ko, zh-CN and zh-TW (F18)
- [x] Release 0.6.0.0: every candidate module of `docs/modules.md` is built

## Phase 6 – Engine exporters
- [x] Engine exporters: design approved (B31, `docs/exporters.md`)
- [x] Exporters lane base and conformance vectors (E1, X19)
- [x] Godot: the runtime capture core and the performance capture (E2)
- [x] Godot: build manifest (E3)
- [x] Godot: session stability and input sequence (E4)
- [x] Godot: audio cues (E5)
- [x] Godot: UI contrast and layout stress (E6)
- [x] Godot fixture project and package (E7), round trip through the real backend (X20), release assets (X21)
- [x] Unity: C# core (E8)
- [x] Unity: the editor and runtime seam (E9)
- [x] Unity release asset (X22)
- [x] Release 0.7.0.1 (0.7.0.0 tagged, its release run failed, E11): the engine exporters for Godot, and the Unity package (not yet verified in Unity)
- [x] Maintenance after 0.7.0.1: small-leak memory check and direction tests in the Unity Core (E12), exporters containers pinned offline (E13), release notes since the last published release (X23), local images always buildable (X24)
- [x] Release 0.7.0.2: the maintenance above
- [x] Local image check by an allowlist of pulled images, not by name (X25)

## Phase 7 – More engine exporters (candidates, not approved)

Each engine first gets a design document shown to the owner, the way `docs/exporters.md` was for phase 6, and only then code with tests in Docker. Until then every engine below already works with Build Integrity (an exported build folder or zip); the other modules need the documented JSON files written by hand.

- [ ] Unity: run `docs/manual-tests.md` in a real Unity editor and player, so a Unity version can be called supported
- [x] Unreal Engine 5 (C++; design approved, E19, `DECISIONS.md` #56: target 5.9, engine-free core tested in Docker, the engine integration not verified in Unreal): base (E20), core captures (E21), build and UI core (E22), seam and stubs (E23), fixture and package (E24), CI and release (X27); released in 0.9.0.0
- [x] Godot 3.x (GDScript; phase 6 covers Godot 4.8): design approved (E14, `DECISIONS.md` #55); base (E15), runtime captures (E16), editor, fixture and package (E17), CI and release (X26); released in 0.8.0.0
- [ ] GameMaker (GML)
- [ ] Defold (Lua)
- [ ] LÖVE / Love2D (Lua)
- [x] MonoGame 3.8.6.1 and FNA 26.12 (C#; design approved, E48, `DECISIONS.md` #60: the Unity C# core reused, both tested headless in CI on Linux): base (E49), MonoGame captures (E50), fixture and package (E51), FNA (E52), UI marks (E53), CI and release (X29, X30); released in 0.11.0.0, with FNA and the UI marks in 0.12.0.0
- [ ] Stride (C#)
- [ ] Flax Engine (C#)
- [ ] Bevy (Rust)
- [ ] Cocos Creator (TypeScript; in a browser the files can only be downloaded)
- [ ] Phaser (JavaScript, browser)
- [ ] Construct (visual / JavaScript, browser)
- [ ] GDevelop (visual / JavaScript, browser)
- [ ] RPG Maker MZ / MV (JavaScript on NW.js)
- [x] Ren'Py 8.6.2 (Python; design approved, E26, `DECISIONS.md` #57: five of the seven formats, the real engine tested headless in CI on Linux; layout at the game's virtual size only, #58): base and core (E27), captures (E28), manifest and UI (E29), fixture and package (E30), CI and release (X28); released in 0.10.0.0
- [ ] O3DE (C++ / Lua)
- [ ] Roblox (Luau; no exported build and no disk access: a Roblox Studio plugin sending play-test data to a local receiver, Build Integrity does not apply)

## Candidate – macOS (not approved)

macOS is a non-goal today (`docs/SPEC.md`, `AGENTS.md` "Linux and Windows only"); taking it on first changes those decisions. A design document comes first, with the owner's choice between an unsigned build (free, Gatekeeper warnings) and a signed and notarized one (Apple Developer account, paid).

- [ ] Decision: macOS in scope, signed and notarized or unsigned
- [ ] Embedded PostgreSQL and the jlink'd JRE for macOS arm64 and x64
- [ ] Packaging (dmg) on a GitHub macOS runner, outside Docker (Apple tools run only on macOS)
- [ ] macOS smoke of the installed app (like D5: install, start, loopback only, clean stop) on the runner
- [ ] Release workflow attaches the macOS assets and their checksums

## Candidate – FreeBSD (not approved)

FreeBSD is a non-goal today (`docs/SPEC.md`, `AGENTS.md` "Linux and Windows only"); taking it on first changes those decisions. There is no official Electron or electron-builder target, no Temurin JDK and no bundled PostgreSQL binary for FreeBSD, Docker does not run there, and GitHub has no FreeBSD runner. A design document comes first (a desktop task), with probes in a FreeBSD VM, before any code.

- [ ] Decision: FreeBSD in scope, as a native port (`ports/` Makefile on the FreeBSD Electron, OpenJDK and PostgreSQL ports) or not at all (running the Linux AppImage through the Linux compatibility layer is not called support)
- [ ] Design: the Electron, OpenJDK and PostgreSQL versions the ports offer, checked in a VM; the gap to the pinned versions
- [ ] Backend on the system OpenJDK and PostgreSQL instead of the jlink'd JRE and the embedded binaries
- [ ] CI in a FreeBSD VM (QEMU on a Linux runner), its run time against `timeout-minutes`
- [ ] FreeBSD smoke of the installed app (like D5: install, start, loopback only, clean stop)
- [ ] Release workflow attaches the FreeBSD package and its checksum

**Internal MVP**: Phase 2 complete
**Public MVP**: Phase 4 complete
