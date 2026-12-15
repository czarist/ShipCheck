package io.shipcheck.backend.model;

/** The result of deleting a project or a run (docs/api.md, "GET /runs/{runId} and DELETE /runs/{runId}"). */
public enum DeleteOutcome {
    /** Deleted, with everything it owned. */
    DELETED,
    /** There is no such resource. */
    NOT_FOUND,
    /** A run is {@code running} (the run itself, or one of the project's): it cannot be deleted. */
    IN_PROGRESS
}
