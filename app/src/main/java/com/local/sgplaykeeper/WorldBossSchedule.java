package com.local.sgplaykeeper;

import java.util.Calendar;
import java.util.Locale;
import java.util.TimeZone;

/** Beijing-time availability rules for the world boss dungeon. */
final class WorldBossSchedule {
    static final TimeZone BEIJING = TimeZone.getTimeZone("Asia/Shanghai");
    private static final int OPEN_MINUTE = 6 * 60;
    private static final int CLOSE_MINUTE = 23 * 60 + 30;

    private WorldBossSchedule() {}

    static boolean isWorldBoss(String dungeon) {
        if (dungeon == null) return false;
        String normalized = dungeon.replaceAll("[\\s·・•_-]+", "")
                .toUpperCase(Locale.ROOT);
        return normalized.contains("世界BOSS");
    }

    static boolean isBattleTime(long nowMillis) {
        Calendar now = Calendar.getInstance(BEIJING);
        now.setTimeInMillis(nowMillis);
        int minute = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE);
        return minute >= OPEN_MINUTE && minute < CLOSE_MINUTE;
    }

    static boolean shouldSkip(String dungeon, long nowMillis) {
        return isWorldBoss(dungeon) && !isBattleTime(nowMillis);
    }
}
