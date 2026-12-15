package io.shipcheck.backend.module;

import java.util.UUID;

/** What a module may know about the run: its ids and the kind of the input (never the path). */
public record RunInfo(UUID runId, UUID projectId, InputKind inputKind) {}
