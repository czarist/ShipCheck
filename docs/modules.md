# Candidate Modules – ShipCheck

Brainstorm of analyzer modules, not a specification. The MVP builds **#4 (Build Integrity)** and **#1 + #5 (Input / Sequence)**; Phase 5 built **#3 (Performance Budget, `docs/performance-budget.md`)**, **#2 (Audio Cues, `docs/audio-cues.md`)**, **#6 (UI Contrast, `docs/ui-contrast.md`)**, **#7 (Layout Stress, `docs/layout-stress.md`)** and **#8 (Session Stability, `docs/session-stability.md`)**, so every module below is built (release 0.6.0.0). Since 0.7 the engine exporters of `docs/exporters.md` write the input files of every module from Godot and Unity. Where an approved document differs from the brainstorm below, the document wins: #6, #7 and #8 take exported data only (no screenshots), and their AI summaries never propose colours, coordinates or sizes and offer causes only as hypotheses. Tools named here (LiteLLM, JMS, Jenkins, Godot) are examples: where this file conflicts with `docs/SPEC.md`, `AGENTS.md` or `DECISIONS.md`, those win.

### 1. Controller Sensitivity Curve and Dead Zone Validator

1. **User and problem**: A solo developer or level design artist during development (or before release), while tuning controls for different devices. Addresses the pain of “the controls work on my keyboard, but on the playtester's DualSense they feel unresponsive or hypersensitive”.
2. **Concrete demo example**: A Godot minigame where the player needs to aim precisely. You upload one gamepad profile with zero dead zone + a linear curve and another with an aggressive dead zone. The tool flags the second as “a dead zone > 15 % on the X axis causes precision failures in 80 % of shots”.
3. **Workflow**: Quarkus receives input events (via REST or JMS) and stores the time series in Postgres. Deterministic rules calculate the effective dead zone, response time, and consistency across axes. AI (LiteLLM) generates a natural-language report (“the player loses 40 ms of responsiveness in the 0.12–0.25 zone”) and suggests alternative curves. Angular displays curve charts and side-by-side comparisons.
4. **MVP in ≤ 2 weeks**: Yes, with a headless Godot minigame or even simulated CSV logs. No actual engine integration needed.
5. **Automated test + risk**: An integration test injects known input sequences and checks whether the dead zone rule triggers correctly. Main risk: the quality of captured input data (if the game does not export it properly, the rest will not work).

### 2. Auditor for Essential Audio Cues Without Visual Alternatives

1. **User and problem**: QA or the developer during accessibility polish. Addresses the problem of “a deaf player or someone playing at low volume does not notice that an enemy is behind them / a door opened / the timer ran out”.
2. **Concrete demo example**: A game event log with “enemy_footstep_near” and “objective_complete_sfx” without any corresponding visual event within ±200 ms of the same frame. The tool lists the unmatched cues.
3. **Workflow**: Quarkus parses the event log (deterministically) and correlates audio timestamps with visual/UI events. The game declares each cue `gameplay` or `flavor`; AI only describes the impact (`docs/audio-cues.md`, AC-2). Angular displays an interactive timeline with highlighted gaps.
4. **MVP**: Works with simulated logs or logs from a minigame alone. No deep engine integration.
5. **Test + risk**: Unit and integration tests validate temporal correlation. Risk: defining “essential” clearly enough to avoid noise (requires clear rules + AI feedback).

### 3. Per-Scene Performance Budget Enforcer

1. **User and problem**: A solo developer during optimization or before each playtest build. Addresses “the game runs at 60 FPS on my machine, but the boss scene drops to 25 FPS and I only find out late”.
2. **Concrete demo example**: Profiler data (FPS, draw calls, memory) from a “BossArena” scene that exceeds the defined budget (e.g., < 45 FPS for > 2 s). The tool flags the regression and identifies the exact frame.
3. **Workflow**: Quarkus receives metrics (via REST or a file) and applies deterministic budget rules. AI analyzes the drop pattern and suggests possible causes (“a draw call spike coincides with particle spawning”). Angular displays heatmaps and historical comparisons.
4. **MVP**: Simulated data or data exported from headless Godot. No heavy instrumentation needed initially.
5. **Test + risk**: A test checks whether a known series of metrics violates the budget. Risk: real instrumentation in complex games may require too much work for a small studio (I point this out at the end).

### 4. Packaging and Build Integrity Auditor

1. **User and problem**: Whoever produces the final build or manages the CI pipeline at the release candidate stage. Addresses “I uploaded the build and the audio folder / shader / platform configuration file was missing”.
2. **Concrete demo example**: A zipped build with a texture referenced in the project but missing from the package. The tool lists the missing asset and its estimated impact.
3. **Workflow**: Quarkus scans the manifest + build structure (deterministically) and cross-checks them against the expected dependency list in Postgres. AI generates a severity report and suggests a command to fix the issue. Angular displays a visual diff of what should be present vs. what is actually there.
4. **MVP**: Entirely feasible with simulated builds or a packaged minigame. Ideal for Jenkins integration.
5. **Test + risk**: An integration test uploads an incomplete build and expects the correct failure. Low risk if you control the manifest format.

### 5. Sequence Capture and Replay for Intermittent Bugs

1. **User and problem**: QA or a developer when a bug “only happens sometimes” (race conditions, input order, timing). Addresses the classic pain of being unable to reproduce a bug.
2. **Concrete demo example**: A sequence of 12 inputs + timestamps that makes the character pass through a wall when replayed. The tool saves the sequence and enables deterministic replay.
3. **Workflow**: Quarkus records the sequence in Postgres (deterministically). AI summarizes what happened in natural language and suggests hypotheses (“collision disabled for 3 frames after jumping”). Angular provides a sequence player and state comparison.
4. **MVP**: With a Godot minigame that exports the input sequence. Headless mode helps considerably.
5. **Test + risk**: A test records and replays a known sequence and checks for the same result. Risk: ensuring sufficient determinism in the target game (may require controlled seeds and clocks).

### 6. UI Contrast and Color Blindness Mode Checker

1. **User and problem**: A developer during accessibility work or UI polish. Addresses “red text on a dark background disappears for color-blind players, and nobody tested it”.
2. **Concrete demo example**: A screenshot or UI data with text at a 2.1:1 contrast ratio (below WCAG requirements). The tool flags the failure and simulates protanopia/deuteranopia.
3. **Workflow**: Deterministic rules calculate contrast (WCAG formula). AI describes the impact and suggests alternative palettes. Angular displays visual simulations side by side.
4. **MVP**: Works with screenshots or exported UI data. No engine needed.
5. **Test + risk**: A unit test for the contrast formula + an integration test with known images. Low risk.

### 7. UI Layout Stress Tester for Extreme Resolutions and Aspect Ratios

1. **User and problem**: Whoever handles UI/UX while adding support for multiple resolutions. Addresses overflow, clipped text, and off-screen buttons at ultrawide or low resolutions.
2. **Concrete demo example**: An inventory layout that places the “Use” button outside the clickable area at 21:9. The tool detects the overflow.
3. **Workflow**: Quarkus receives element bounding boxes (deterministically) and applies visibility/overlap rules. AI describes the issue and suggests layout adjustments. Angular renders the problematic resolutions.
4. **MVP**: With simulated bounding box data or an export from a minigame. Very feasible.
5. **Test + risk**: A test injects known bounding boxes and expects overflow detection. Risk: obtaining actual bounding boxes from the game may require some instrumentation.

### 8. Resource Stability Monitor for Long Sessions

1. **User and problem**: A developer before release or during long playtests. Addresses memory leaks, growing handle counts, or degradation after 30–60 minutes.
2. **Concrete demo example**: A memory metrics series that grows by 15 MB per minute after 10 minutes of gameplay. The tool flags the suspected leak.
3. **Workflow**: Quarkus analyzes time series using deterministic rules (growth rate, thresholds). AI summarizes the pattern and suggests possible causes. Angular displays the trend chart.
4. **MVP**: Simulated data or profiler logs. No actual long session needed initially.
5. **Test + risk**: An integration test with a synthetic leak time series. Risk: continuous instrumentation in production may be too resource-intensive for a small studio.

### Comparison

| Idea                                      | Value for indies | MVP effort | Demo quality | Stack fit |
| ----------------------------------------- | ---------------- | ---------- | ------------ | --------- |
| 1. Sensitivity and dead zones              | High             | Low        | High         | Excellent |
| 2. Audio cues without visual alternatives  | High             | Low        | High         | Excellent |
| 3. Per-scene performance budget            | Very high        | Medium     | High         | Very good |
| 4. Packaging integrity                    | High             | Low        | Very high    | Excellent |
| 5. Sequences for intermittent bugs         | Very high        | Medium     | Very high    | Very good |
| 6. Contrast and color blindness            | Medium–High      | Low        | High         | Excellent |
| 7. UI layout stress testing                | High             | Low        | High         | Excellent |
| 8. Stability in long sessions              | High             | Medium     | Medium       | Good      |

