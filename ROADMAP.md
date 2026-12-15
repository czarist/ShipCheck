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
- [ ] Base data model and module interface (B3)
- [ ] Generic ingestion (B4)
- [ ] AiAnalysisService + RestClient (B5)
- [ ] Local settings (B6)
- [ ] Base Angular UI (F2)
- [ ] Embedded PostgreSQL for the packaged app (B12)
- [x] Electron starts and stops the backend (D2)
- [ ] Integrated environment and smoke tests (X2)
- [ ] Security scanners: dependency audit, secret scan, static analysis (X6)

## Phase 2 – Build Integrity Module (1–2 weeks)
- [ ] Manifest format and folder/manifest analysis (B7)
- [ ] Deterministic rules (B8)
- [ ] Findings + AI report (B9)
- [ ] Module UI (F3)
- [ ] Sample builds and end-to-end smoke (X3)

## Phase 3 – Sequence / Input Module (1–2 weeks)
- [ ] Sequence format and ingestion (B10)
- [ ] Rules and AI summary (B11)
- [ ] Timeline and curve UI (F4)

## Phase 4 – Polish and Packaging
- [ ] Installers for Linux and Windows with electron-builder (D3)
- [ ] Release workflow (X4)
- [ ] UX and accessibility polish (F5)

## Phase 5 – Expansion
- New modules from `docs/modules.md` (performance budget, audio cues, UI contrast, layout stress, long-session stability)

**Internal MVP**: Phase 2 complete
**Public MVP**: Phase 4 complete
