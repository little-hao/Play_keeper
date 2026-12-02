package com.local.sgplaykeeper;

import org.junit.Test;

import static org.junit.Assert.*;

public class DungeonStartEvidenceTrackerTest {
    @Test public void delayedRunningStateAfterRefreshIsConfirmed() {
        DungeonStartEvidenceTracker tracker = new DungeonStartEvidenceTracker();
        tracker.record(0, 0, new DungeonRunEvidence(true, false, false, false, false));
        tracker.record(1, 0, new DungeonRunEvidence(true, false, false, false, false));
        tracker.record(2, 1, new DungeonRunEvidence(true, true, false, false, false));
        assertEquals(DungeonStartEvidenceTracker.Outcome.CONFIRMED_STARTED,
                tracker.outcome());
        assertEquals(3, tracker.history().size());
    }

    @Test public void selectedIdleAcrossAllRefreshesIsExplicitNotStarted() {
        DungeonStartEvidenceTracker tracker = new DungeonStartEvidenceTracker();
        for (int refresh = 0; refresh < 3; refresh++) {
            tracker.record(refresh, 0,
                    new DungeonRunEvidence(true, false, false, false, false));
        }
        assertEquals(DungeonStartEvidenceTracker.Outcome.EXPLICIT_NOT_STARTED,
                tracker.outcome());
    }

    @Test public void MissingSelectionRemainsUnconfirmed() {
        DungeonStartEvidenceTracker tracker = new DungeonStartEvidenceTracker();
        tracker.record(0, 0, new DungeonRunEvidence(false, false, false, false, false));
        tracker.record(1, 0, new DungeonRunEvidence(true, false, false, false, false));
        assertEquals(DungeonStartEvidenceTracker.Outcome.UNCONFIRMED, tracker.outcome());
    }
}
