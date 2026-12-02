package com.local.sgplaykeeper;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Evidence collected while claiming rewards from completable tasks.
 *
 * <p>Unknown counters intentionally use {@code -1} internally. They must be omitted from
 * telemetry until the page provides evidence for a real value.</p>
 */
final class CompletableTaskEvidence {
    static final String STATUS_NOT_STARTED = "not_started";
    static final String STATUS_RUNNING = "running";
    static final String STATUS_VERIFIED = "verified";
    static final String STATUS_TIMED_OUT = "timed_out";
    static final String STATUS_FAILED = "failed";

    String runId = "";
    String phase = "";
    String status = STATUS_NOT_STARTED;
    String detail = "";
    int found = -1;
    int completed = -1;
    int remaining = -1;
    int emptyStableChecks;
    private final Set<String> foundLabels = new LinkedHashSet<>();

    void reset() {
        runId = "";
        phase = "";
        status = STATUS_NOT_STARTED;
        detail = "";
        found = -1;
        completed = -1;
        remaining = -1;
        emptyStableChecks = 0;
        foundLabels.clear();
    }

    void start(String runId, String phase) {
        this.runId = runId == null ? "" : runId.trim();
        this.phase = phase == null ? "" : phase.trim();
        status = STATUS_RUNNING;
        detail = "";
        found = -1;
        completed = -1;
        remaining = -1;
        emptyStableChecks = 0;
        foundLabels.clear();
    }

    boolean hasRun() {
        return !phase.isBlank() && !STATUS_NOT_STARTED.equals(status);
    }

    void recordFound(String label) {
        String normalized = label == null ? "" : label.trim();
        if (normalized.isBlank() || foundLabels.add(normalized)) {
            found = Math.max(0, found) + 1;
        }
        emptyStableChecks = 0;
    }

    void recordCompleted() {
        completed = Math.max(0, completed) + 1;
        emptyStableChecks = 0;
    }

    int recordEmptyProbe() {
        return ++emptyStableChecks;
    }

    void verifyNoRemaining() {
        // A stable empty list is evidence that all three counters are known, including a
        // genuine no-op scan where no task was found.
        found = Math.max(0, found);
        completed = Math.max(0, completed);
        remaining = 0;
        status = STATUS_VERIFIED;
        detail = "stable_empty_list";
    }

    void timedOut(String detail) {
        status = STATUS_TIMED_OUT;
        this.detail = detail == null ? "" : detail;
    }

    void failed(String detail) {
        status = STATUS_FAILED;
        this.detail = detail == null ? "" : detail;
    }

    boolean verified() {
        return STATUS_VERIFIED.equals(status);
    }

    boolean timedOut() {
        return STATUS_TIMED_OUT.equals(status);
    }
}
