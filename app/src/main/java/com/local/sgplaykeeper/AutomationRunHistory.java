package com.local.sgplaykeeper;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Bounded, privacy-minimised history for user-authorised generic workflows.
 *
 * <p>The journal intentionally excludes DOM text, selectors, form values and full URLs.  It is
 * local to the APP and only keeps enough metadata to answer which script ran, on which instance,
 * and whether it completed.</p>
 */
final class AutomationRunHistory {
    static final int MAX_ENTRIES = 100;

    static final class Entry {
        final int accountIndex;
        final String scriptId;
        final String scriptName;
        final String scriptVersion;
        final String origin;
        final long startedAt;
        final long finishedAt;
        final boolean passed;
        final String message;
        final String failedStepId;
        final int completedStepCount;
        final int totalStepCount;

        Entry(int accountIndex, String scriptId, String scriptName, String scriptVersion,
              String origin, long startedAt, long finishedAt, boolean passed, String message,
              String failedStepId, int completedStepCount, int totalStepCount) {
            this.accountIndex = Math.max(0, accountIndex);
            this.scriptId = clean(scriptId, 80);
            this.scriptName = clean(scriptName, 60);
            this.scriptVersion = clean(scriptVersion, 32);
            this.origin = originOf(origin);
            this.startedAt = Math.max(0L, startedAt);
            this.finishedAt = Math.max(this.startedAt, finishedAt);
            this.passed = passed;
            this.message = clean(message, 160);
            this.failedStepId = clean(failedStepId, 80);
            this.completedStepCount = Math.max(0, completedStepCount);
            this.totalStepCount = Math.max(this.completedStepCount, totalStepCount);
        }
    }

    private AutomationRunHistory() {}

    static List<Entry> parse(String source) {
        List<Entry> entries = new ArrayList<>();
        try {
            JSONArray array = new JSONArray(source == null ? "[]" : source);
            for (int index = 0; index < array.length() && entries.size() < MAX_ENTRIES; index++) {
                JSONObject value = array.optJSONObject(index);
                if (value == null) continue;
                String scriptId = value.optString("scriptId", "").trim();
                if (scriptId.isEmpty()) continue;
                entries.add(new Entry(value.optInt("accountIndex", 0), scriptId,
                        value.optString("scriptName", ""),
                        value.optString("scriptVersion", ""),
                        value.optString("origin", ""),
                        value.optLong("startedAt", 0L), value.optLong("finishedAt", 0L),
                        value.optBoolean("passed", false), value.optString("message", ""),
                        value.optString("failedStepId", ""),
                        value.optInt("completedStepCount", 0),
                        value.optInt("totalStepCount", 0)));
            }
        } catch (JSONException ignored) {
            // A damaged local journal is treated as empty and replaced by the next valid run.
        }
        return entries;
    }

    static String append(String source, Entry newest) {
        List<Entry> entries = parse(source);
        entries.add(0, newest);
        return serialize(entries);
    }

    static String clearAccount(String source, int accountIndex) {
        List<Entry> entries = parse(source);
        entries.removeIf(entry -> entry.accountIndex == accountIndex);
        return serialize(entries);
    }

    static List<Entry> forAccount(String source, int accountIndex) {
        List<Entry> result = new ArrayList<>();
        for (Entry entry : parse(source)) {
            if (entry.accountIndex == accountIndex) result.add(entry);
        }
        return result;
    }

    static String originOf(String value) {
        if (value == null || value.isBlank()) return "";
        try {
            URI uri = new URI(value);
            String scheme = uri.getScheme() == null
                    ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            String host = uri.getHost() == null
                    ? "" : uri.getHost().toLowerCase(Locale.ROOT);
            if (!("http".equals(scheme) || "https".equals(scheme)) || host.isEmpty()) return "";
            int port = uri.getPort();
            return scheme + "://" + host + (port >= 0 ? ":" + port : "");
        } catch (URISyntaxException ignored) {
            return "";
        }
    }

    private static String serialize(List<Entry> entries) {
        JSONArray array = new JSONArray();
        for (int index = 0; index < entries.size() && index < MAX_ENTRIES; index++) {
            Entry entry = entries.get(index);
            try {
                JSONObject value = new JSONObject();
                value.put("accountIndex", entry.accountIndex);
                value.put("scriptId", entry.scriptId);
                value.put("scriptName", entry.scriptName);
                value.put("scriptVersion", entry.scriptVersion);
                value.put("origin", entry.origin);
                value.put("startedAt", entry.startedAt);
                value.put("finishedAt", entry.finishedAt);
                value.put("passed", entry.passed);
                value.put("message", entry.message);
                value.put("failedStepId", entry.failedStepId);
                value.put("completedStepCount", entry.completedStepCount);
                value.put("totalStepCount", entry.totalStepCount);
                array.put(value);
            } catch (JSONException ignored) {
                // All fields are app-controlled primitives; skip an invalid entry defensively.
            }
        }
        return array.toString();
    }

    private static String clean(String value, int limit) {
        String text = value == null ? ""
                : value.replace('\n', ' ').replace('\r', ' ').trim();
        return text.length() <= limit ? text : text.substring(0, limit);
    }
}
