package com.local.sgplaykeeper;

import org.junit.Test;

import static org.junit.Assert.*;

public class CompletableTaskEvidenceTest {
    @Test public void countersStayUnknownUntilEvidenceExists() {
        CompletableTaskEvidence evidence = new CompletableTaskEvidence();
        evidence.start("daily-1", "daily_main");
        assertEquals(-1, evidence.found);
        assertEquals(-1, evidence.completed);
        assertEquals(-1, evidence.remaining);
        assertFalse(evidence.verified());
    }

    @Test public void stableEmptyScanIsARealZeroResult() {
        CompletableTaskEvidence evidence = new CompletableTaskEvidence();
        evidence.start("daily-1", "daily_main");
        evidence.recordEmptyProbe();
        evidence.recordEmptyProbe();
        evidence.verifyNoRemaining();
        assertEquals(0, evidence.found);
        assertEquals(0, evidence.completed);
        assertEquals(0, evidence.remaining);
        assertTrue(evidence.verified());
    }

    @Test public void recoveryResetDoesNotMutateMainEvidence() {
        CompletableTaskEvidence main = new CompletableTaskEvidence();
        main.start("daily-1", "daily_main");
        main.recordFound("任务A");
        main.recordCompleted();
        main.verifyNoRemaining();

        CompletableTaskEvidence recovery = new CompletableTaskEvidence();
        recovery.start("daily-1", "recovery");
        recovery.verifyNoRemaining();

        assertEquals(1, main.found);
        assertEquals(1, main.completed);
        assertEquals(0, recovery.found);
        assertEquals(0, recovery.completed);
    }

    @Test public void repeatedSelectionDoesNotInflateFoundCount() {
        CompletableTaskEvidence evidence = new CompletableTaskEvidence();
        evidence.start("daily-1", "daily_main");
        evidence.recordFound("任务A");
        evidence.recordFound("任务A");
        assertEquals(1, evidence.found);
    }

    @Test public void timeoutDoesNotInventUnknownCounts() {
        CompletableTaskEvidence evidence = new CompletableTaskEvidence();
        evidence.start("daily-1", "recovery");
        evidence.timedOut("missing_page");
        assertTrue(evidence.timedOut());
        assertEquals(-1, evidence.found);
        assertEquals(-1, evidence.completed);
        assertEquals(-1, evidence.remaining);
    }

    @Test public void scanFailureIsDistinctFromTimeout() {
        CompletableTaskEvidence evidence = new CompletableTaskEvidence();
        evidence.start("daily-1", "recovery");
        evidence.failed("invalid_page");
        assertEquals(CompletableTaskEvidence.STATUS_FAILED, evidence.status);
        assertFalse(evidence.timedOut());
    }
}
