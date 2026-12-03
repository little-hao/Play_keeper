package com.local.sgplaykeeper;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class AfkApiClientTest {
    @Test
    public void summarizesReadOnlyResponsesWithoutSessionSecrets() throws Exception {
        Map<String, Object> responses = completeResponses();

        AfkApiClient.Observation result = AfkApiClient.summarize(
                responses, Collections.emptyList(), responses.size());

        assertEquals("ok", result.status);
        assertEquals(2, result.mapCount);
        assertEquals(3, result.acceptedTaskCount);
        assertEquals(2, result.completableTaskCount);
        assertEquals(2, result.availableTaskCount);
        assertEquals(2, result.bagItemKinds);
        assertEquals(8, result.bagItemTotal);
        assertEquals(1, result.warehouseItemKinds);
        assertEquals(9, result.warehouseItemTotal);
        assertEquals(2, result.unusedEquipmentCount);
        assertEquals(1, result.equippedEquipmentCount);
        assertEquals("伪暗天使", result.mainPetName);
        assertEquals(3, result.skillCount);
        assertEquals("如影随形", result.recommendedSkillName);
        assertTrue(result.cloudIdleKnown);
        assertFalse(result.cloudIdle);
        String telemetry = result.toJson().toString();
        assertFalse(telemetry.contains("token"));
        assertFalse(telemetry.contains("uid"));
    }

    @Test
    public void partialObservationKeepsUsefulEvidence() throws Exception {
        Map<String, Object> responses = new LinkedHashMap<>();
        responses.put("maps", new JSONObject().put("maps", new JSONArray().put(
                new JSONObject().put("mapId", 138))));

        AfkApiClient.Observation result = AfkApiClient.summarize(
                responses, List.of("acceptedTasks: HTTP 503"), 7);

        assertEquals("partial", result.status);
        assertEquals(1, result.mapCount);
        assertEquals(1, result.successfulEndpoints);
        assertEquals(1, result.errors.size());
    }

    @Test
    public void validatesOnlyNumericUserIdsAndNontrivialTokens() {
        assertTrue(new AfkApiClient.Session("12345678901234567890", "733937403").isValid());
        assertFalse(new AfkApiClient.Session("short", "733937403").isValid());
        assertFalse(new AfkApiClient.Session("12345678901234567890", "hao").isValid());
    }

    private static Map<String, Object> completeResponses() throws Exception {
        Map<String, Object> responses = new LinkedHashMap<>();
        responses.put("maps", new JSONObject().put("maps", new JSONArray()
                .put(new JSONObject().put("mapId", 138))
                .put(new JSONObject().put("mapId", 150))));
        responses.put("mainPet", new JSONObject().put("success", true).put("petInfo",
                new JSONObject().put("宠物名字", "伪暗天使")
                        .put("技能显示",
                        "普通攻击|攻击|0|0|false,如影随形|伤害|370|0.2|false,"
                                + "伪暗之吻|回血|249|0.5|false")));
        responses.put("acceptedTasks", new JSONObject().put("data", new JSONObject()
                .put("日常任务", new JSONArray()
                        .put(task(1, true)).put(task(2, false)))
                .put("活动任务", new JSONArray().put(task(3, "1")))));
        responses.put("availableTasks", new JSONObject().put("data", new JSONObject()
                .put("日常任务", new JSONArray().put(task(4, false)).put(task(5, false)))));
        responses.put("bag", new JSONArray()
                .put(new JSONObject().put("itemName", "进化宝石").put("itemCount", 5))
                .put(new JSONObject().put("itemName", "曙光印记").put("itemCount", 3)));
        responses.put("warehouse", new JSONArray()
                .put(new JSONObject().put("itemName", "强化丹A").put("itemCount", 9)));
        responses.put("unusedEquipment", new JSONObject().put("data", new JSONArray()
                .put(new JSONObject().put("name", "装备A"))
                .put(new JSONObject().put("name", "装备B"))));
        responses.put("equippedEquipment", new JSONObject().put("data", new JSONArray()
                .put(new JSONObject().put("name", "装备C"))));
        responses.put("cloudIdle", new JSONObject().put("isIdle", false));
        return responses;
    }

    private static JSONObject task(int id, Object canComplete) throws Exception {
        return new JSONObject().put("taskId", id).put("canComplete", canComplete);
    }
}
