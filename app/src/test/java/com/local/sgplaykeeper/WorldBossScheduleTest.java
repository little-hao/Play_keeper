package com.local.sgplaykeeper;

import org.junit.Test;

import java.util.Calendar;

import static org.junit.Assert.*;

public class WorldBossScheduleTest {
    private long at(int hour, int minute) {
        Calendar value = Calendar.getInstance(WorldBossSchedule.BEIJING);
        value.clear();
        value.set(2026, Calendar.DECEMBER, 2, hour, minute, 0);
        return value.getTimeInMillis();
    }

    @Test public void recognizesCommonWorldBossNames() {
        assertTrue(WorldBossSchedule.isWorldBoss("世界 BOSS"));
        assertTrue(WorldBossSchedule.isWorldBoss("世界boss"));
        assertFalse(WorldBossSchedule.isWorldBoss("伊苏王的神墓"));
    }

    @Test public void enforcesBeijingBattleWindow() {
        assertFalse(WorldBossSchedule.isBattleTime(at(5, 59)));
        assertTrue(WorldBossSchedule.isBattleTime(at(6, 0)));
        assertTrue(WorldBossSchedule.isBattleTime(at(23, 29)));
        assertFalse(WorldBossSchedule.isBattleTime(at(23, 30)));
    }
}
