package com.local.sgplaykeeper;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Iterator;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/**
 * Read-only observer for the AFK helper API.
 *
 * <p>The bearer token is borrowed from the account WebView for the duration of one observation.
 * It is never persisted, included in telemetry, or sent to the Play Keeper VPS.</p>
 */
final class AfkApiClient {
    static final String BASE_URL = "http://sgplay.cc";
    private static final Object NULL_RESPONSE = new Object();

    interface ObservationCallback {
        void onComplete(Observation observation);
    }

    static final class Session {
        final String token;
        final String userId;
        final String mainPetId;

        Session(String token, String userId) {
            this(token, userId, "");
        }

        Session(String token, String userId, String mainPetId) {
            this.token = token == null ? "" : token.trim();
            this.userId = userId == null ? "" : userId.trim();
            this.mainPetId = mainPetId == null ? "" : mainPetId.trim();
        }

        boolean isValid() {
            return token.length() >= 20 && userId.matches("[0-9]{1,20}");
        }
    }

    static final class Observation {
        String status = "error";
        String message = "尚未读取";
        int successfulEndpoints;
        int totalEndpoints;
        int mapCount = -1;
        int acceptedTaskCount = -1;
        int completableTaskCount = -1;
        int availableTaskCount = -1;
        int bagItemKinds = -1;
        int bagItemTotal = -1;
        int warehouseItemKinds = -1;
        int warehouseItemTotal = -1;
        int unusedEquipmentCount = -1;
        int equippedEquipmentCount = -1;
        String mainPetName = "";
        int skillCount = -1;
        String recommendedSkillName = "";
        boolean cloudIdleKnown;
        boolean cloudIdle;
        final List<String> errors = new ArrayList<>();

        JSONObject toJson() throws JSONException {
            JSONObject result = new JSONObject();
            result.put("status", status);
            result.put("message", message);
            result.put("successfulEndpoints", successfulEndpoints);
            result.put("totalEndpoints", totalEndpoints);
            result.put("mapCount", mapCount);
            result.put("acceptedTaskCount", acceptedTaskCount);
            result.put("completableTaskCount", completableTaskCount);
            result.put("availableTaskCount", availableTaskCount);
            result.put("bagItemKinds", bagItemKinds);
            result.put("bagItemTotal", bagItemTotal);
            result.put("warehouseItemKinds", warehouseItemKinds);
            result.put("warehouseItemTotal", warehouseItemTotal);
            result.put("unusedEquipmentCount", unusedEquipmentCount);
            result.put("equippedEquipmentCount", equippedEquipmentCount);
            result.put("mainPetName", mainPetName);
            result.put("skillCount", skillCount);
            result.put("recommendedSkillName", recommendedSkillName);
            result.put("cloudIdleKnown", cloudIdleKnown);
            result.put("cloudIdle", cloudIdle);
            result.put("errors", new JSONArray(errors));
            return result;
        }
    }

    static final String SESSION_EXTRACTION_SCRIPT =
            "(function(){const read=k=>{try{const raw=localStorage.getItem(k);if(!raw)return null;"
                    + "const parsed=JSON.parse(raw);return parsed&&typeof parsed==='object'"
                    + "&&Object.prototype.hasOwnProperty.call(parsed,'value')?parsed.value:parsed;"
                    + "}catch(e){return null;}};"
                    + "const token=read('app_jwtToken'),uid=read('app_uid'),user=read('app_user_info');"
                    + "if(!token||!uid)return JSON.stringify({ok:false,reason:'missing_session'});"
                    + "const petId=user&&typeof user==='object'?(user.mainPetId||user.main_pet_id||''):'';"
                    + "return JSON.stringify({ok:true,token:String(token),uid:String(uid),petId:String(petId)});})()";

    private final OkHttpClient client;

    AfkApiClient() {
        this(new OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .callTimeout(20, TimeUnit.SECONDS)
                .build());
    }

    AfkApiClient(OkHttpClient client) {
        this.client = client;
    }

    void cancelAll() {
        client.dispatcher().cancelAll();
    }

    void observe(Session session, ObservationCallback callback) {
        if (session == null || !session.isValid()) {
            Observation observation = new Observation();
            observation.message = "挂机辅助登录会话无效";
            observation.errors.add("session: invalid");
            callback.onComplete(observation);
            return;
        }
        Map<String, String> endpoints = new LinkedHashMap<>();
        endpoints.put("maps", "/api/Map/list/" + session.userId);
        endpoints.put("mainPet", "/api/Player/GetMainPet?userId=" + session.userId);
        endpoints.put("acceptedTasks", "/api/Task/accepted/" + session.userId);
        endpoints.put("availableTasks", "/api/Task/available/" + session.userId);
        endpoints.put("bag", "/api/Prop/user/" + session.userId + "/position/1");
        endpoints.put("warehouse", "/api/Prop/user/" + session.userId + "/position/2");
        endpoints.put("unusedEquipment", "/api/Equipment/user/" + session.userId + "/unused");
        if (session.mainPetId.matches("[0-9]{1,20}")) {
            endpoints.put("equippedEquipment", "/api/Equipment/pet/" + session.mainPetId
                    + "/user/" + session.userId);
        }
        endpoints.put("cloudIdle", "/api/CloudIdle/realtime");
        observeEndpoints(session, endpoints, callback);
    }

    void observeAcceptedTasks(Session session, ObservationCallback callback) {
        observeEndpoints(session, java.util.Collections.singletonMap("acceptedTasks",
                "/api/Task/accepted/" + session.userId), callback);
    }

    private void observeEndpoints(Session session, Map<String, String> endpoints,
                                  ObservationCallback callback) {
        AtomicInteger remaining = new AtomicInteger(endpoints.size());
        Map<String, Object> responses = new LinkedHashMap<>();
        List<String> errors = new ArrayList<>();
        for (Map.Entry<String, String> endpoint : endpoints.entrySet()) {
            Request request = new Request.Builder()
                    .url(BASE_URL + endpoint.getValue())
                    .header("Accept", "application/json")
                    .header("Authorization", "Bearer " + session.token)
                    .header("User-Agent", "PlayKeeper-AfkObserver/1")
                    .tag(AfkApiClient.class)
                    .get()
                    .build();
            client.newCall(request).enqueue(new Callback() {
                @Override
                public void onFailure(Call call, IOException error) {
                    finishEndpoint(endpoint.getKey(), null,
                            safeError(error), endpoints.size(), remaining,
                            responses, errors, callback);
                }

                @Override
                public void onResponse(Call call, Response response) {
                    try (Response closeable = response) {
                        if (!response.isSuccessful()) {
                            finishEndpoint(endpoint.getKey(), null,
                                    "HTTP " + response.code(), endpoints.size(), remaining,
                                    responses, errors, callback);
                            return;
                        }
                        String body = response.body() == null ? "" : response.body().string();
                        Object parsed = body.isBlank() ? NULL_RESPONSE
                                : new JSONTokener(body).nextValue();
                        finishEndpoint(endpoint.getKey(), parsed, null,
                                endpoints.size(), remaining, responses, errors, callback);
                    } catch (IOException | JSONException error) {
                        finishEndpoint(endpoint.getKey(), null,
                                safeError(error), endpoints.size(), remaining,
                                responses, errors, callback);
                    }
                }
            });
        }
    }

    private static void finishEndpoint(String key, Object response, String error,
                                       int totalEndpoints, AtomicInteger remaining,
                                       Map<String, Object> responses, List<String> errors,
                                       ObservationCallback callback) {
        synchronized (responses) {
            if (response != null) responses.put(key, response);
            if (error != null) errors.add(key + ": " + error);
        }
        if (remaining.decrementAndGet() != 0) return;
        Map<String, Object> snapshot;
        List<String> errorSnapshot;
        synchronized (responses) {
            snapshot = new LinkedHashMap<>(responses);
            errorSnapshot = new ArrayList<>(errors);
        }
        callback.onComplete(summarize(snapshot, errorSnapshot, totalEndpoints));
    }

    static Observation summarize(Map<String, Object> responses, List<String> errors,
                                 int totalEndpoints) {
        Observation result = new Observation();
        result.totalEndpoints = totalEndpoints;
        result.successfulEndpoints = responses.size();
        result.errors.addAll(errors);

        JSONObject maps = asObject(responses.get("maps"));
        JSONArray mapArray = maps == null ? null : maps.optJSONArray("maps");
        if (mapArray != null) result.mapCount = mapArray.length();

        JSONObject mainPet = asObject(responses.get("mainPet"));
        JSONObject petInfo = mainPet == null ? null : mainPet.optJSONObject("petInfo");
        if (petInfo != null) {
            result.mainPetName = firstString(petInfo,
                    "name", "petName", "宠物名字", "宠物名称", "名称");
            String skillDisplay = firstString(petInfo,
                    "技能显示", "skillDisplay", "skillsDisplay");
            List<String[]> skills = parseSkills(skillDisplay);
            result.skillCount = skills.size();
            result.recommendedSkillName = recommendedSkill(skills);
        }

        JSONObject unusedEquipment = asObject(responses.get("unusedEquipment"));
        JSONArray unusedEquipmentData = unusedEquipment == null
                ? null : unusedEquipment.optJSONArray("data");
        if (unusedEquipmentData != null) {
            result.unusedEquipmentCount = unusedEquipmentData.length();
        }
        JSONObject equippedEquipment = asObject(responses.get("equippedEquipment"));
        JSONArray equippedEquipmentData = equippedEquipment == null
                ? null : equippedEquipment.optJSONArray("data");
        if (equippedEquipmentData != null) {
            result.equippedEquipmentCount = equippedEquipmentData.length();
        }

        JSONObject accepted = asObject(responses.get("acceptedTasks"));
        if (accepted != null && accepted.optBoolean("success", true)
                && accepted.opt("data") instanceof JSONObject) {
            result.acceptedTaskCount = countTaskObjects(accepted.opt("data"));
            result.completableTaskCount = countCompletableTasks(accepted.opt("data"));
        }
        JSONObject available = asObject(responses.get("availableTasks"));
        if (available != null) {
            result.availableTaskCount = countTaskObjects(available.opt("data"));
        }

        JSONArray bag = asArray(responses.get("bag"));
        if (bag != null) {
            result.bagItemKinds = bag.length();
            result.bagItemTotal = totalItemCount(bag);
        }
        JSONArray warehouse = asArray(responses.get("warehouse"));
        if (warehouse != null) {
            result.warehouseItemKinds = warehouse.length();
            result.warehouseItemTotal = totalItemCount(warehouse);
        }

        JSONObject cloud = asObject(responses.get("cloudIdle"));
        if (cloud != null) {
            JSONObject data = cloud.optJSONObject("data");
            JSONObject source = data == null ? cloud : data;
            if (source.has("isIdle")) {
                result.cloudIdleKnown = true;
                result.cloudIdle = flexibleBoolean(source.opt("isIdle"));
            }
        }

        if (result.successfulEndpoints == totalEndpoints) {
            result.status = "ok";
            result.message = "只读接口观察完成";
        } else if (result.successfulEndpoints > 0) {
            result.status = "partial";
            result.message = "只读接口部分完成（" + result.successfulEndpoints
                    + "/" + totalEndpoints + "）";
        } else {
            result.status = "error";
            result.message = "只读接口观察失败";
        }
        return result;
    }

    private static JSONObject asObject(Object value) {
        return value instanceof JSONObject ? (JSONObject) value : null;
    }

    private static JSONArray asArray(Object value) {
        return value instanceof JSONArray ? (JSONArray) value : null;
    }

    private static int totalItemCount(JSONArray items) {
        int total = 0;
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            if (item == null) continue;
            total += Math.max(0, item.optInt("itemCount", item.optInt("quantity", 0)));
        }
        return total;
    }

    private static int countTaskObjects(Object value) {
        if (value instanceof JSONArray) {
            int count = 0;
            JSONArray array = (JSONArray) value;
            for (int i = 0; i < array.length(); i++) {
                Object child = array.opt(i);
                if (child instanceof JSONObject && ((JSONObject) child).has("taskId")) count++;
                else count += countTaskObjects(child);
            }
            return count;
        }
        if (value instanceof JSONObject) {
            int count = 0;
            JSONObject object = (JSONObject) value;
            Iterator<String> keys = object.keys();
            while (keys.hasNext()) count += countTaskObjects(object.opt(keys.next()));
            return count;
        }
        return 0;
    }

    private static int countCompletableTasks(Object value) {
        if (value instanceof JSONArray) {
            int count = 0;
            JSONArray array = (JSONArray) value;
            for (int i = 0; i < array.length(); i++) {
                Object child = array.opt(i);
                if (child instanceof JSONObject) {
                    JSONObject task = (JSONObject) child;
                    if (task.has("taskId") && (flexibleBoolean(task.opt("canComplete"))
                            || flexibleBoolean(task.opt("can_complete")))) count++;
                }
                count += countCompletableTasks(child);
            }
            return count;
        }
        if (value instanceof JSONObject) {
            int count = 0;
            JSONObject object = (JSONObject) value;
            Iterator<String> keys = object.keys();
            while (keys.hasNext()) count += countCompletableTasks(object.opt(keys.next()));
            return count;
        }
        return 0;
    }

    private static boolean flexibleBoolean(Object value) {
        if (value instanceof Boolean) return (Boolean) value;
        if (value instanceof Number) return ((Number) value).intValue() != 0;
        if (value instanceof String) {
            String text = ((String) value).trim().toLowerCase(Locale.ROOT);
            return "true".equals(text) || "1".equals(text) || "yes".equals(text);
        }
        return false;
    }

    private static List<String[]> parseSkills(String display) {
        List<String[]> result = new ArrayList<>();
        if (display == null || display.isBlank()) return result;
        for (String entry : display.split(",")) {
            String[] fields = entry.split("\\|", -1);
            if (fields.length >= 2 && !fields[0].isBlank()) result.add(fields);
        }
        return result;
    }

    private static String recommendedSkill(List<String[]> skills) {
        List<String> attacks = new ArrayList<>();
        for (String[] skill : skills) {
            String type = skill[1].trim();
            if (type.contains("攻击") || type.contains("伤害")) attacks.add(skill[0].trim());
        }
        if (attacks.size() >= 2) return attacks.get(1);
        if (!attacks.isEmpty()) return attacks.get(0);
        return skills.size() >= 2 ? skills.get(1)[0].trim()
                : (skills.isEmpty() ? "" : skills.get(0)[0].trim());
    }

    private static String firstString(JSONObject object, String... keys) {
        for (String key : keys) {
            String value = object.optString(key, "").trim();
            if (!value.isEmpty()) return value;
        }
        return "";
    }

    private static String safeError(Exception error) {
        String message = error.getMessage();
        if (message == null || message.isBlank()) return error.getClass().getSimpleName();
        message = message.replaceAll("[\\r\\n\\t]", " ").trim();
        return message.length() > 120 ? message.substring(0, 120) : message;
    }
}
