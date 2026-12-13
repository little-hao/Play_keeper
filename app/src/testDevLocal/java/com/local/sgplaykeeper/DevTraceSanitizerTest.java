package com.local.sgplaykeeper;

import org.junit.Test;
import static org.junit.Assert.*;

public class DevTraceSanitizerTest {
    @Test public void credentialsAndQueryParametersAreRemoved() {
        String value = DevTraceSanitizer.clean("Bearer abcdef password=unsafe token=hidden "
                + "https://sgplay.cc/AFK.html?session=private#fragment test@example.com");
        for (String secret : new String[]{"abcdef", "unsafe", "hidden", "session=private", "test@example.com"})
            assertFalse(value.contains(secret));
        assertTrue(value.contains("https://sgplay.cc/AFK.html"));
    }

    @Test public void normalProbeEvidenceIsRetained() {
        assertEquals("retry|missing_entry", DevTraceSanitizer.clean("retry|missing_entry"));
        assertEquals("", DevTraceSanitizer.clean(null));
        assertEquals(800, DevTraceSanitizer.clean("x".repeat(1000)).length());
    }
}
