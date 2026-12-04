package com.local.sgplaykeeper;

/** Pure decision logic for dungeon start verification, kept independent from WebView. */
final class DungeonRunEvidence {
    enum Outcome {
        CONFIRMED_STARTED("confirmed_started"),
        SELECTED_IDLE("selected_idle"),
        UNCONFIRMED("unconfirmed");

        final String telemetryName;

        Outcome(String telemetryName) {
            this.telemetryName = telemetryName;
        }
    }

    final boolean selectedDungeon;
    final boolean stopControl;
    final boolean runningState;
    final boolean startDisabled;
    final boolean progressMarker;

    DungeonRunEvidence(boolean selectedDungeon, boolean stopControl,
                       boolean runningState, boolean startDisabled,
                       boolean progressMarker) {
        this.selectedDungeon = selectedDungeon;
        this.stopControl = stopControl;
        this.runningState = runningState;
        this.startDisabled = startDisabled;
        this.progressMarker = progressMarker;
    }

    int reliableSignalCount() {
        int count = selectedDungeon ? 1 : 0;
        if (stopControl) count++;
        if (runningState) count++;
        if (startDisabled) count++;
        if (progressMarker) count++;
        return count;
    }

    boolean confirmsStarted() {
        return selectedDungeon && (stopControl || runningState || progressMarker);
    }

    Outcome outcome() {
        if (confirmsStarted()) return Outcome.CONFIRMED_STARTED;
        if (selectedDungeon && !stopControl && !runningState && !startDisabled
                && !progressMarker) return Outcome.SELECTED_IDLE;
        return Outcome.UNCONFIRMED;
    }

    String diagnostic() {
        return "selected=" + selectedDungeon
                + ",stop=" + stopControl
                + ",running=" + runningState
                + ",startDisabled=" + startDisabled
                + ",progress=" + progressMarker;
    }
}
