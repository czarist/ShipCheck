package io.shipcheck.backend.model;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * The queue of the AI reports, as the worker sees it: the pending rows of {@code ai_report} in the order requested, one at
 * a time. A seam, so that the worker is tested without a database; {@link AiReportRepository} is the implementation.
 */
public interface AiReportQueue {

    /** The report that is next in the queue; {@code ticket} tells it from a later report of the same run and module. */
    record Pending(UUID runId, String moduleId, long ticket) {}

    /**
     * How a report ended: {@code ready} with the text, or {@code failed} with the lower case status and cause of the AI
     * service ({@code cause} is null for {@code interrupted}).
     */
    record Outcome(String status, String text, String failureStatus, String failureCause) {

        public static Outcome ready(String text) {
            return new Outcome("ready", text, null, null);
        }

        public static Outcome failed(String failureStatus, String failureCause) {
            return new Outcome("failed", null, failureStatus, failureCause);
        }

        /** The backend stopped while the report was pending. */
        public static Outcome interrupted() {
            return failed("interrupted", null);
        }
    }

    /** The pending report with the smallest ticket, if any. */
    Optional<Pending> oldestPending();

    /** True while the row of {@code pending} still exists and is that report, still pending: false once the run was deleted. */
    boolean isPending(Pending pending);

    /**
     * Ends {@code pending} with {@code outcome}. False when the row is gone (the run or the project was deleted) or is not
     * that pending report any more: the answer is then dropped.
     */
    boolean finish(Pending pending, Instant at, Outcome outcome);

    /** Fails with {@code interrupted} every report that is pending and was requested before {@code cutoff}; returns how many. */
    int failInterrupted(Instant cutoff, Instant at);
}
