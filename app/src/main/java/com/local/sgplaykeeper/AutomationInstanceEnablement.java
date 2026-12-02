package com.local.sgplaykeeper;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Pure JSON model for per-instance imported-workflow enablement. */
final class AutomationInstanceEnablement {
    private static final int MAX_ACCOUNTS = 16;

    private AutomationInstanceEnablement() {}

    static boolean isEnabled(String source, String scriptId, int accountIndex) {
        if (!valid(scriptId, accountIndex)) return false;
        JSONArray accounts = object(source).optJSONArray(scriptId);
        if (accounts == null) return false;
        for (int index = 0; index < accounts.length(); index++) {
            if (accounts.optInt(index, -1) == accountIndex) return true;
        }
        return false;
    }

    static String setEnabled(String source, String scriptId, int accountIndex, boolean enabled) {
        JSONObject root = object(source);
        if (!valid(scriptId, accountIndex)) return root.toString();
        JSONArray current = root.optJSONArray(scriptId);
        JSONArray updated = new JSONArray();
        boolean present = false;
        if (current != null) {
            for (int index = 0; index < current.length(); index++) {
                int value = current.optInt(index, -1);
                if (value < 0 || value >= MAX_ACCOUNTS || contains(updated, value)) continue;
                if (value == accountIndex) present = true;
                if (value != accountIndex || enabled) updated.put(value);
            }
        }
        if (enabled && !present) updated.put(accountIndex);
        try {
            if (updated.length() == 0) root.remove(scriptId);
            else root.put(scriptId, updated);
        } catch (JSONException ignored) {
            return "{}";
        }
        return root.toString();
    }

    static String removeScript(String source, String scriptId) {
        JSONObject root = object(source);
        if (scriptId != null) root.remove(scriptId);
        return root.toString();
    }

    private static JSONObject object(String source) {
        try {
            return new JSONObject(source == null ? "{}" : source);
        } catch (JSONException ignored) {
            return new JSONObject();
        }
    }

    private static boolean contains(JSONArray array, int value) {
        for (int index = 0; index < array.length(); index++) {
            if (array.optInt(index, -1) == value) return true;
        }
        return false;
    }

    private static boolean valid(String scriptId, int accountIndex) {
        return scriptId != null && scriptId.matches("[a-z][a-z0-9]*(?:[._-][a-z0-9]+){2,}")
                && accountIndex >= 0 && accountIndex < MAX_ACCOUNTS;
    }
}
