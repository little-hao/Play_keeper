package com.local.sgplaykeeper;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Keeps the evidence from every probe across WebView refreshes for one dungeon start. */
final class DungeonStartEvidenceTracker {
    enum Outcome { CONFIRMED_STARTED, EXPLICIT_NOT_STARTED, UNCONFIRMED }

    private final List<String> history = new ArrayList<>();
    private boolean confirmed;
    private boolean observedSelectedIdle;
    private boolean observedUnconfirmed;

    void reset() {
        history.clear();
        confirmed = false;
        observedSelectedIdle = false;
        observedUnconfirmed = false;
    }

    void record(int refresh, int probe, DungeonRunEvidence evidence) {
        DungeonRunEvidence.Outcome outcome = evidence.outcome();
        history.add("refresh=" + refresh + ",probe=" + probe + ",outcome="
                + outcome.telemetryName + "," + evidence.diagnostic());
        if (outcome == DungeonRunEvidence.Outcome.CONFIRMED_STARTED) confirmed = true;
        else if (outcome == DungeonRunEvidence.Outcome.SELECTED_IDLE) observedSelectedIdle = true;
        else observedUnconfirmed = true;
    }

    Outcome outcome() {
        if (confirmed) return Outcome.CONFIRMED_STARTED;
        if (observedSelectedIdle && !observedUnconfirmed) return Outcome.EXPLICIT_NOT_STARTED;
        return Outcome.UNCONFIRMED;
    }

    List<String> history() {
        return Collections.unmodifiableList(history);
    }

    String diagnostic() {
        return history.isEmpty() ? "no_probes" : String.join(" | ", history);
    }
}
