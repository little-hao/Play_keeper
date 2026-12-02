package com.local.sgplaykeeper;

import org.junit.Test;

import static org.junit.Assert.*;

public final class AutomationInstanceEnablementTest {
    private static final String SCRIPT = "io.example.workflow";

    @Test public void enablementIsIsolatedPerInstance() {
        String stored = AutomationInstanceEnablement.setEnabled("{}", SCRIPT, 2, true);

        assertTrue(AutomationInstanceEnablement.isEnabled(stored, SCRIPT, 2));
        assertFalse(AutomationInstanceEnablement.isEnabled(stored, SCRIPT, 1));
        assertFalse(AutomationInstanceEnablement.isEnabled(stored,
                "io.example.other", 2));
    }

    @Test public void disablingOneInstancePreservesOtherInstances() {
        String stored = AutomationInstanceEnablement.setEnabled("{}", SCRIPT, 1, true);
        stored = AutomationInstanceEnablement.setEnabled(stored, SCRIPT, 3, true);
        stored = AutomationInstanceEnablement.setEnabled(stored, SCRIPT, 1, false);

        assertFalse(AutomationInstanceEnablement.isEnabled(stored, SCRIPT, 1));
        assertTrue(AutomationInstanceEnablement.isEnabled(stored, SCRIPT, 3));
    }

    @Test public void removingScriptClearsAllItsInstancesOnly() {
        String stored = AutomationInstanceEnablement.setEnabled("{}", SCRIPT, 0, true);
        stored = AutomationInstanceEnablement.setEnabled(stored, "io.example.other", 0, true);
        stored = AutomationInstanceEnablement.removeScript(stored, SCRIPT);

        assertFalse(AutomationInstanceEnablement.isEnabled(stored, SCRIPT, 0));
        assertTrue(AutomationInstanceEnablement.isEnabled(stored, "io.example.other", 0));
    }

    @Test public void corruptStateAndInvalidInputsFailClosed() {
        assertFalse(AutomationInstanceEnablement.isEnabled("not-json", SCRIPT, 0));
        assertFalse(AutomationInstanceEnablement.isEnabled(
                AutomationInstanceEnablement.setEnabled("{}", "bad", 0, true), "bad", 0));
        assertFalse(AutomationInstanceEnablement.isEnabled(
                AutomationInstanceEnablement.setEnabled("{}", SCRIPT, 16, true), SCRIPT, 16));
    }
}
