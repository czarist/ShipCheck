# ShipCheck – Specification

**Name**: ShipCheck  
**Type**: Modular desktop application for indie game QA  
**Main stack**: Electron + Angular + Quarkus (local) + PostgreSQL + AI API  
**License**: MIT  
**Visual identity**: Gamer/indie style — bold, angular icon (stylized crate + neon check mark), high contrast, developer tool energy.

## 1. Vision and Objectives

### Main Objective
Create a desktop application that developers open alongside their game project to analyze builds, logs, input sequences, metrics, and artifacts through modular analyzers, combining deterministic rules with AI assistance.

### Specific Objectives
- Demonstrate a clean modular architecture (core + pluggable analyzers).
- Show real REST integration between Electron/Angular and local Quarkus.
- Include solid relational modeling in PostgreSQL.
- Provide meaningful unit and integration tests.
- Integrate with an AI API (direct, OpenAI-compatible) in a controlled and optional way.
- Support packaging as a desktop app (Windows and Linux).
- Be completely free: no accounts or payments; users bring their own AI subscription.
- Work with as many game engines as possible through per-engine adapters, without requiring any.
- UI in English, Portuguese (Brazil), Spanish, Japanese, Korean, Simplified Chinese and Traditional Chinese, ready for more languages (i18n).
- Serve as a strong engineering and product portfolio project.

### Non-goals (for Now)
- Multi-user support or cloud sync.
- Deep, automated engine instrumentation. (The light engine exporters of `docs/exporters.md`, which write the documented input files on request, are not this non-goal: `DECISIONS.md` #54.)
- Replacing existing profiling tools.
- Mobile and macOS.
- Paid features, hosted services or bundled AI keys.

## 2. High-Level Architecture

Electron shell → Angular frontend ↔ REST localhost → local Quarkus backend → PostgreSQL.  
Optional AI API integration via RestClient.  
Optional engine exporters (`exporters/`, `docs/exporters.md`) run inside the developer's game project and write the input files the modules read; the app never runs them.

## 3. Initial Modules (MVP)

1. **Build Integrity Auditor** — analyzes build/manifest structure and detects missing assets and broken references.
2. **Input / Sequence Analyzer** — input sequences and pattern detection (dead zones, inconsistencies); basic replay is a later task (`DECISIONS.md` #43).

## 4. Visual Identity

- **Name**: ShipCheck
- **Main icon**: bold, angular version (geometric crate + cyan/emerald check mark with dynamic strokes)
- **Base palette**: dark backgrounds + neon/cyan-green accents
- **Tone**: indie tool, energetic but readable, non-corporate

## 5. MVP Success Criteria
- The application launches as a desktop app.
- The user selects a build folder and receives a clear analysis.
- At least one complete workflow with a deterministic rule + an AI call.
- Automated tests covering the core and the first module.

## 6. Stack
Versions: JDK 27.0.1.1; everything else the latest stable release when introduced (`DECISIONS.md` #6).

- Frontend: Angular (latest stable), Tailwind CSS, Font Awesome Free (`fas fa-*`), AOS animations, i18n in seven languages (`en`, `es`, `ja`, `ko`, `pt-BR`, `zh-CN`, `zh-TW`)
- Desktop: Electron + electron-builder (latest stable); Linux (AppImage, deb) and Windows (NSIS)
- Backend: Quarkus (latest stable) on JDK 27.0.1.1, built with Maven
- DB: PostgreSQL everywhere — Docker in development, embedded (bundled binaries) in the packaged app
- Java runtime in the package: jlink'd JRE 27 + Quarkus JVM mode; backend port chosen by Electron at start
- AI: RestClient to any OpenAI-compatible chat completions API (base URL, model and key set by the user; e.g. GLM)
- Inputs: plain folders and zip in the MVP; more archive formats later
- Engine exporters: a Godot 4.8 plugin (GDScript) and a Unity package (C#, netstandard2.1) in `exporters/`, released with the app since 0.7 (the Unity package not yet verified in Unity); a Godot 3.x port (GDScript, tested on Godot 3.6.3) in `exporters/godot3/`, attached to releases from 0.8.0.0; an Unreal Engine 5 plugin (C++, target 5.9, engine-free core tested in CI, not verified in Unreal) in `exporters/unreal/`, attached to releases from 0.9.0.0; a Ren'Py plugin (Python, tested in the real Ren'Py 8.6.2 engine headless on Linux, five of the seven formats) in `exporters/renpy/`, attached to releases from 0.10.0.0; a MonoGame library (C# source, tested in real MonoGame 3.8.6.1 DesktopGL and FNA 26.12 games headless on Linux) in `exporters/xna/`, attached to releases from 0.11.0.0, with FNA and the UI formats from 0.12.0.0
