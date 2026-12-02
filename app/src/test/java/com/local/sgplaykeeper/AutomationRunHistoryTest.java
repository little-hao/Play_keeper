package com.local.sgplaykeeper;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.*;

public final class AutomationRunHistoryTest {
    @Test public void keepsNewestRunsAndAppliesGlobalBound() {
        String stored = "[]";
        for (int index = 0; index < AutomationRunHistory.MAX_ENTRIES + 8; index++) {
            stored = AutomationRunHistory.append(stored, entry(index % 2, "script-" + index,
                    "https://example.test/page?secret=" + index, index, true));
        }

        List<AutomationRunHistory.Entry> entries = AutomationRunHistory.parse(stored);
        assertEquals(AutomationRunHistory.MAX_ENTRIES, entries.size());
        assertEquals("script-107", entries.get(0).scriptId);
        assertEquals("script-8", entries.get(entries.size() - 1).scriptId);
    }

    @Test public void storesOnlyOriginAndSanitisedMetadata() {
        AutomationRunHistory.Entry entry = new AutomationRunHistory.Entry(2,
                "io.example.task", "Example\nWorkflow", "1.2.3",
                "https://Example.Test:8443/private/path?token=secret#fragment",
                100L, 250L, false, "step failed\nprivate detail", "check", 2, 4);
        AutomationRunHistory.Entry restored = AutomationRunHistory.parse(
                AutomationRunHistory.append("[]", entry)).get(0);

        assertEquals("https://example.test:8443", restored.origin);
        assertFalse(restored.origin.contains("private"));
        assertFalse(restored.origin.contains("secret"));
        assertEquals("Example Workflow", restored.scriptName);
        assertEquals("step failed private detail", restored.message);
        assertEquals("check", restored.failedStepId);
        assertEquals(2, restored.completedStepCount);
        assertEquals(4, restored.totalStepCount);
    }

    @Test public void filtersAndClearsOnlySelectedInstance() {
        String stored = AutomationRunHistory.append("[]",
                entry(0, "first", "https://one.test/path", 1, true));
        stored = AutomationRunHistory.append(stored,
                entry(1, "second", "https://two.test/path", 2, false));

        assertEquals(1, AutomationRunHistory.forAccount(stored, 0).size());
        String cleared = AutomationRunHistory.clearAccount(stored, 0);
        List<AutomationRunHistory.Entry> remaining = AutomationRunHistory.parse(cleared);
        assertEquals(1, remaining.size());
        assertEquals("second", remaining.get(0).scriptId);
    }

    @Test public void damagedJournalDoesNotBlockFutureRuns() {
        assertTrue(AutomationRunHistory.parse("not-json").isEmpty());
        String repaired = AutomationRunHistory.append("not-json",
                entry(0, "recovered", "https://example.test", 1, true));
        assertEquals("recovered", AutomationRunHistory.parse(repaired).get(0).scriptId);
    }

    private static AutomationRunHistory.Entry entry(int accountIndex, String id, String url,
                                                     long sequence, boolean passed) {
        return new AutomationRunHistory.Entry(accountIndex, id, "Example", "1.0.0", url,
                sequence * 100L, sequence * 100L + 50L, passed,
                passed ? "completed" : "failed", passed ? "" : "step", 1, 2);
    }
}
