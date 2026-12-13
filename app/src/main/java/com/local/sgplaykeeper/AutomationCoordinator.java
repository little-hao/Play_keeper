package com.local.sgplaykeeper;

import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.webkit.ValueCallback;
import android.webkit.WebView;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Per-account automation for the Play Keeper WebViews.
 *
 * Mutating workflows continue to operate through the visible page DOM. A separate read-only API
 * observer may borrow the WebView session in memory to compare structured state with DOM results;
 * it never retains credentials or forwards the bearer token to the VPS. Auction operations keep
 * one item and preserve the site's default unit price. Store sell operations are kept separate
 * because they use a different page and confirmation dialog.
 */
final class AutomationCoordinator {
    interface Host {
        WebView requireWebView(int accountIndex);

        void openHome(int accountIndex);

        void openAfk(int accountIndex);

        void activateAccount(int accountIndex);

        void prepareAutomation(int accountIndex, boolean landscape);

        boolean isAccountOpened(int accountIndex);

        int findOpenedAccountByLabel(String accountLabel, int excludingAccountIndex);

        void expectDailyTaskConfirmation(int accountIndex);

        void captureAutomationFailure(int accountIndex, String task, String message);

        void clearAutomationFailure(int accountIndex, String task);

        void onAutomationChanged();

        void showMessage(String message);

        void requestTempleConfirmation(int accountIndex, String message, long deadlineAt);

        // 本地测试只替换外部环境；页面操作和领奖证据沿用正式流程。
        default boolean offlineDebugFixture() { return false; }

        default void onTaskPageProbe(int accountIndex, String result) {}
    }

    static final long DEFAULT_SELL_INTERVAL_MS = 12L * 60L * 60L * 1000L;
    static final long TEMPLE_CHECK_INTERVAL_MS = 60L * 60L * 1000L;
    static final long BATTLE_MONITOR_INTERVAL_MS = 30L * 60L * 1000L;
    static final long WAREHOUSE_CHECK_INTERVAL_MS = 10L * 60L * 1000L;
    static final long PRESTIGE_CHECK_INTERVAL_MS = 60L * 60L * 1000L;
    static final long INVENTORY_CHECK_INTERVAL_MS = 24L * 60L * 60L * 1000L;
    private static final long TICK_INTERVAL_MS = 60_000L;
    static final String AUCTION_PRESET_ONE = "曙光印记,进化宝石,强化丹A,强化丹B,天仙玉露";
    static final String AUCTION_PRESET_TWO = "黑暗徽章,黑暗结晶,黑暗首领的勋章,黑暗宝石";
    private static final String DEFAULT_AUCTION_ITEMS = AUCTION_PRESET_ONE;
    private static final String DEFAULT_STORE_ITEMS = "金币券";
    private static final String DEFAULT_BUYER = "hao";
    private static final String DEFAULT_WAREHOUSE_ITEMS = "护宠仙石";
    static final String DEFAULT_PRESTIGE_ITEMS =
            "黑暗徽章,黑暗结晶,黑暗首领的勋章,黑暗宝石";
    static final String DEFAULT_INVENTORY_ITEMS =
            "进化宝石,曙光印记,强化丹A,强化丹B,天仙玉露";
    static final String DEFAULT_EQUIPMENT_ITEMS =
            String.join(",", EquipmentTransferAudit.targetNames());
    static final String LOVER_ROMANCE_EQUIPMENT_ITEMS =
            "柔情方巾§恋§,轻罗流萤衫§恋§,逢羡履§恋§,君我剑§恋§,佳人之恋§恋§,"
                    + "三生戒§恋§,比翼§恋§,相望镯§恋§,尾生之泪§恋§";
    private static final int DEFAULT_EQUIPMENT_PRICE = 920;
    private static final int EQUIPMENT_ACTIVE_LIMIT = 5;
    private static final long EQUIPMENT_WAIT_INTERVAL_MS = 10_000L;
    private static final int MANUAL_RECOVERY_ATTEMPTS = 20;
    private static final long EQUIPMENT_BUYER_START_DELAY_MS = 20_000L;
    private static final long EQUIPMENT_WAIT_TIMEOUT_MS = 24L * 60L * 60L * 1000L;
    private static final long DUNGEON_CHECK_INTERVAL_MS = 15_000L;
    private static final long DUNGEON_STUCK_RETRY_MS = 10L * 60L * 1000L;
    private static final int DUNGEON_MAX_RECOVERY_ATTEMPTS = 3;
    private static final long DUNGEON_TIMEOUT_MS = 3L * 60L * 60L * 1000L;
    private static final long ADVENTURE_STEP_DELAY_MS = 800L;
    private static final int ADVENTURE_RECOVERY_STEPS = 30;
    private static final long TEMPLE_CONFIRM_TIMEOUT_MS = 30_000L;
    static final List<String> DEFAULT_DUNGEON_SEQUENCE = Arrays.asList(
            "绘画小屋", "伊苏王的神墓", "火龙王的宫殿", "史芬克斯密穴");
    private static final Set<String> ALLOWED_STORE_ITEMS = new LinkedHashSet<>(
            Arrays.asList("金币券"));

    private static final String PREF_SELL_ENABLED = "automation_sell_enabled_";
    private static final String PREF_SELL_ITEMS = "automation_sell_items_";
    private static final String PREF_SELL_BUYER = "automation_sell_buyer_";
    private static final String PREF_AUCTION_PRICE = "automation_auction_price_";
    private static final String PREF_AUCTION_RESERVE = "automation_auction_reserve_";
    private static final String PREF_SELL_INTERVAL = "automation_sell_interval_";
    private static final String PREF_SELL_LAST = "automation_sell_last_";
    private static final String PREF_STORE_ITEMS = "automation_store_items_";
    private static final String PREF_STORE_ENABLED = "automation_store_enabled_";
    private static final String PREF_STORE_INTERVAL = "automation_store_interval_";
    private static final String PREF_STORE_LAST = "automation_store_last_";
    private static final String PREF_TEMPLE_ENABLED = "automation_temple_enabled_";
    private static final String PREF_TEMPLE_LAST = "automation_temple_last_";
    private static final String PREF_RETURN_HANG_MAP = "automation_return_hang_map_";
    private static final String PREF_WAREHOUSE_ENABLED = "automation_warehouse_enabled_";
    private static final String PREF_WAREHOUSE_ITEM = "automation_warehouse_item_";
    private static final String PREF_WAREHOUSE_STORE_ALL = "automation_warehouse_store_all_";
    private static final String PREF_WAREHOUSE_LAST = "automation_warehouse_last_";
    private static final String PREF_DUNGEON_ITEMS = "automation_dungeon_items_";
    private static final String PREF_DUNGEON_SKILL = "automation_dungeon_skill_";
    private static final String PREF_DUNGEON_COMPLETE_TASKS =
            "automation_dungeon_complete_tasks_";
    private static final String PREF_CAPTURE_MAP = "automation_capture_map_";
    private static final String PREF_PRESTIGE_ENABLED = "automation_prestige_enabled_";
    private static final String PREF_PRESTIGE_ITEMS = "automation_prestige_items_";
    private static final String PREF_PRESTIGE_LAST = "automation_prestige_last_";
    private static final String PREF_EQUIPMENT_ITEMS = "automation_equipment_items_";
    private static final String PREF_EQUIPMENT_PRICE = "automation_equipment_price_";
    private static final String PREF_EQUIPMENT_BUYER = "automation_equipment_buyer_";
    private static final String PREF_EQUIPMENT_TRANSFER_LAST = "automation_equipment_transfer_last_";
    private static final String PREF_FINAL_EQUIP_LAST = "automation_final_equip_last_";
    private static final String PREF_DUNGEON_LAST = "automation_dungeon_last_";
    private static final String PREF_SIGN_IN_LAST = "automation_sign_in_last_";
    private static final String PREF_DAILY_TASK_LAST = "automation_daily_task_last_";
    private static final String PREF_DAILY_ROUTINE_LAST = "automation_daily_routine_last_";
    private static final String PREF_INVENTORY_ITEMS = "automation_inventory_items_";
    private static final String PREF_INVENTORY_LAST = "automation_inventory_last_";
    private static final String PREF_INVENTORY_STATUS = "automation_inventory_status_";
    private static final String PREF_INVENTORY_COUNTS = "automation_inventory_counts_";
    private static final String PREF_INVENTORY_ERROR = "automation_inventory_error_";

    private enum PetEquipmentNext {
        SELL_TO_EXCHANGE,
        SELLER_REEQUIP_TO_TEMPLE,
        BUYER_UNEQUIP_THEN_EQUIP,
        BUYER_EQUIP_TO_DUNGEONS,
        DUNGEON_FINISH_EQUIP_TO_INVENTORY
    }

    private final SharedPreferences preferences;
    private final Host host;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final AfkApiClient afkApiClient = new AfkApiClient();
    private final RuntimeState[] states;
    private boolean stopped;

    AutomationCoordinator(SharedPreferences preferences, Host host, int accountCount) {
        this.preferences = preferences;
        this.host = host;
        states = new RuntimeState[accountCount];
        for (int i = 0; i < accountCount; i++) {
            states[i] = new RuntimeState();
        }
    }

    void start() {
        stopped = false;
        handler.removeCallbacks(tickRunnable);
        handler.postDelayed(tickRunnable, 10_000L);
    }

    void stop() {
        stopped = true;
        afkApiClient.cancelAll();
        for (RuntimeState state : states) state.epoch.advance();
        handler.removeCallbacksAndMessages(null);
    }

    private void postTask(int accountIndex, Runnable action, long delayMs) {
        long captured = states[accountIndex].epoch.current();
        handler.postDelayed(() -> {
            if (!stopped && states[accountIndex].epoch.isCurrent(captured)) action.run();
        }, delayMs);
    }

    private void evaluateTask(int accountIndex, WebView view, String script,
                              ValueCallback<String> callback) {
        if (stopped) return;
        long captured = states[accountIndex].epoch.current();
        view.evaluateJavascript(script, result -> {
            if (!stopped && states[accountIndex].epoch.isCurrent(captured)) {
                callback.onReceiveValue(result);
            }
        });
    }

    boolean isAuctionEnabled(int accountIndex) {
        return preferences.getBoolean(PREF_SELL_ENABLED + accountIndex, false);
    }

    boolean isTempleEnabled(int accountIndex) {
        return preferences.getBoolean(PREF_TEMPLE_ENABLED + accountIndex, false);
    }

    String returnHangMap(int accountIndex) {
        String value = preferences.getString(PREF_RETURN_HANG_MAP + accountIndex, "圣兽云殿");
        value = value == null ? "" : value.replaceAll("[\\r\\n\\t]", " ").trim();
        return value.isEmpty() ? "圣兽云殿" : value;
    }

    boolean isStoreSellEnabled(int accountIndex) {
        return preferences.getBoolean(PREF_STORE_ENABLED + accountIndex, false);
    }

    boolean isWarehouseEnabled(int accountIndex) {
        return preferences.getBoolean(PREF_WAREHOUSE_ENABLED + accountIndex, false);
    }

    boolean isWarehouseStoreAll(int accountIndex) {
        return preferences.getBoolean(PREF_WAREHOUSE_STORE_ALL + accountIndex, true);
    }

    String warehouseItem(int accountIndex) {
        return warehouseItemsText(accountIndex);
    }

    String warehouseItemsText(int accountIndex) {
        List<String> items = parseAutomationItems(preferences.getString(
                PREF_WAREHOUSE_ITEM + accountIndex, DEFAULT_WAREHOUSE_ITEMS), 10, "存仓道具");
        return items.isEmpty() ? DEFAULT_WAREHOUSE_ITEMS : String.join(",", items);
    }

    String dungeonItemsText(int accountIndex) {
        List<String> items = parseAutomationItems(preferences.getString(
                PREF_DUNGEON_ITEMS + accountIndex,
                String.join(",", DEFAULT_DUNGEON_SEQUENCE)), 20, "副本");
        return items.isEmpty() ? String.join(",", DEFAULT_DUNGEON_SEQUENCE)
                : String.join(",", items);
    }

    String dungeonSkill(int accountIndex) {
        return preferences.getString(PREF_DUNGEON_SKILL + accountIndex, "auto").trim();
    }

    boolean isDungeonTaskCompletionEnabled(int accountIndex) {
        return preferences.getBoolean(PREF_DUNGEON_COMPLETE_TASKS + accountIndex, false);
    }

    String captureMap(int accountIndex) {
        String value = preferences.getString(PREF_CAPTURE_MAP + accountIndex, "圣诞小屋");
        value = value == null ? "" : value.replaceAll("[\\r\\n\\t]", " ").trim();
        return value.isEmpty() ? "圣诞小屋" : value;
    }

    boolean isPrestigeEnabled(int accountIndex) {
        return preferences.getBoolean(PREF_PRESTIGE_ENABLED + accountIndex, false);
    }

    String prestigeItemsText(int accountIndex) {
        List<String> items = parseAutomationItems(preferences.getString(
                PREF_PRESTIGE_ITEMS + accountIndex, DEFAULT_PRESTIGE_ITEMS), 10, "威望道具");
        return items.isEmpty() ? DEFAULT_PRESTIGE_ITEMS : String.join(",", items);
    }

    String inventoryItemsText(int accountIndex) {
        List<String> items = parseAutomationItems(preferences.getString(
                PREF_INVENTORY_ITEMS + accountIndex, DEFAULT_INVENTORY_ITEMS), 20, "监控道具");
        return items.isEmpty() ? DEFAULT_INVENTORY_ITEMS : String.join(",", items);
    }

    String auctionItemsText(int accountIndex) {
        List<String> items = parseAuctionItems(preferences.getString(
                PREF_SELL_ITEMS + accountIndex, DEFAULT_AUCTION_ITEMS));
        return items.isEmpty() ? DEFAULT_AUCTION_ITEMS : String.join(",", items);
    }

    String auctionBuyer(int accountIndex) {
        return sanitizeBuyer(preferences.getString(
                PREF_SELL_BUYER + accountIndex, DEFAULT_BUYER));
    }

    int auctionIntervalHours(int accountIndex) {
        long interval = preferences.getLong(
                PREF_SELL_INTERVAL + accountIndex, DEFAULT_SELL_INTERVAL_MS);
        return (int) Math.max(1L, Math.min(168L, interval / (60L * 60L * 1000L)));
    }

    int auctionPrice(int accountIndex) {
        return Math.max(1, Math.min(9_999_999, preferences.getInt(
                PREF_AUCTION_PRICE + accountIndex, DEFAULT_EQUIPMENT_PRICE)));
    }

    int auctionReserveCount(int accountIndex) {
        return Math.max(0, Math.min(1, preferences.getInt(
                PREF_AUCTION_RESERVE + accountIndex, 1)));
    }

    String storeSellItemsText(int accountIndex) {
        List<String> items = parseAllowedItems(preferences.getString(
                PREF_STORE_ITEMS + accountIndex, DEFAULT_STORE_ITEMS), ALLOWED_STORE_ITEMS);
        return items.isEmpty() ? DEFAULT_STORE_ITEMS : String.join(",", items);
    }

    int storeSellIntervalHours(int accountIndex) {
        long interval = preferences.getLong(
                PREF_STORE_INTERVAL + accountIndex, DEFAULT_SELL_INTERVAL_MS);
        return (int) Math.max(1L, Math.min(168L, interval / (60L * 60L * 1000L)));
    }

    String equipmentItemsText(int accountIndex) {
        List<String> items = parseEquipmentItems(preferences.getString(
                PREF_EQUIPMENT_ITEMS + accountIndex, DEFAULT_EQUIPMENT_ITEMS));
        return items.isEmpty() ? DEFAULT_EQUIPMENT_ITEMS : String.join(",", items);
    }

    int equipmentPrice(int accountIndex) {
        return Math.max(1, Math.min(9_999_999, preferences.getInt(
                PREF_EQUIPMENT_PRICE + accountIndex, DEFAULT_EQUIPMENT_PRICE)));
    }

    String equipmentBuyer(int accountIndex) {
        return sanitizePlayerId(preferences.getString(PREF_EQUIPMENT_BUYER + accountIndex, ""));
    }

    void configureAuction(int accountIndex, boolean enabled, String itemText,
                          String buyer, int intervalHours) {
        configureAuction(accountIndex, enabled, itemText, buyer, intervalHours,
                auctionPrice(accountIndex), auctionReserveCount(accountIndex));
    }

    void configureAuction(int accountIndex, boolean enabled, String itemText,
                          String buyer, int intervalHours, int price) {
        configureAuction(accountIndex, enabled, itemText, buyer, intervalHours, price,
                auctionReserveCount(accountIndex));
    }

    void configureAuction(int accountIndex, boolean enabled, String itemText,
                          String buyer, int intervalHours, int price, int reserveCount) {
        requireAccount(accountIndex);
        List<String> items = parseAuctionItems(itemText);
        if (items.isEmpty()) {
            throw new IllegalArgumentException("至少需要一种拍卖道具");
        }
        String safeBuyer = sanitizeBuyer(buyer);
        if (enabled && safeBuyer.isBlank()) {
            throw new IllegalArgumentException("指定买家不能为空");
        }
        int safeHours = Math.max(1, Math.min(168, intervalHours));
        if (price < 1 || price > 9_999_999) {
            throw new IllegalArgumentException("拍卖单价需为1–9999999金币");
        }
        if (reserveCount < 0 || reserveCount > 1) {
            throw new IllegalArgumentException("拍卖保留数量只能是0或1");
        }
        preferences.edit()
                .putBoolean(PREF_SELL_ENABLED + accountIndex, enabled)
                .putString(PREF_SELL_ITEMS + accountIndex, String.join(",", items))
                .putString(PREF_SELL_BUYER + accountIndex, safeBuyer)
                .putInt(PREF_AUCTION_PRICE + accountIndex, price)
                .putInt(PREF_AUCTION_RESERVE + accountIndex, reserveCount)
                .putLong(PREF_SELL_INTERVAL + accountIndex,
                        safeHours * 60L * 60L * 1000L)
                .apply();
        host.onAutomationChanged();
    }

    void configureStoreSell(int accountIndex, boolean enabled, String itemText,
                            int intervalHours) {
        requireAccount(accountIndex);
        List<String> items = requireAllowedItems(itemText, ALLOWED_STORE_ITEMS, "商店卖出");
        int safeHours = Math.max(1, Math.min(168, intervalHours));
        preferences.edit()
                .putBoolean(PREF_STORE_ENABLED + accountIndex, enabled)
                .putString(PREF_STORE_ITEMS + accountIndex, String.join(",", items))
                .putLong(PREF_STORE_INTERVAL + accountIndex,
                        safeHours * 60L * 60L * 1000L)
                .apply();
        host.onAutomationChanged();
    }

    void configureTemple(int accountIndex, boolean enabled) {
        requireAccount(accountIndex);
        preferences.edit().putBoolean(PREF_TEMPLE_ENABLED + accountIndex, enabled).apply();
        host.onAutomationChanged();
    }

    void configureReturnHang(int accountIndex, String map) {
        requireAccount(accountIndex);
        String safe = map == null ? "" : map.replaceAll("[\\r\\n\\t]", " ").trim();
        if (safe.isEmpty() || safe.length() > 30) {
            throw new IllegalArgumentException("返回挂机副本名称无效");
        }
        preferences.edit().putString(PREF_RETURN_HANG_MAP + accountIndex, safe).apply();
        host.onAutomationChanged();
    }

    void configureWarehouse(int accountIndex, boolean enabled, String itemName) {
        configureWarehouse(accountIndex, enabled, itemName, isWarehouseStoreAll(accountIndex));
    }

    void configureWarehouse(int accountIndex, boolean enabled, String itemName,
                            boolean storeAll) {
        requireAccount(accountIndex);
        List<String> safeItems = parseAutomationItems(itemName, 10, "存仓道具");
        if (safeItems.isEmpty()) {
            throw new IllegalArgumentException("仓库存放道具不能为空");
        }
        preferences.edit()
                .putBoolean(PREF_WAREHOUSE_ENABLED + accountIndex, enabled)
                .putString(PREF_WAREHOUSE_ITEM + accountIndex, String.join(",", safeItems))
                .putBoolean(PREF_WAREHOUSE_STORE_ALL + accountIndex, storeAll)
                .apply();
        host.onAutomationChanged();
    }

    void configureDungeonSequence(int accountIndex, String itemText, String skill) {
        configureDungeonSequence(accountIndex, itemText, skill,
                isDungeonTaskCompletionEnabled(accountIndex));
    }

    void configureDungeonSequence(int accountIndex, String itemText, String skill,
                                  boolean completeTasks) {
        requireAccount(accountIndex);
        List<String> items = parseAutomationItems(itemText, 20, "副本");
        if (items.isEmpty()) throw new IllegalArgumentException("至少需要一个副本");
        String safeSkill = skill == null || skill.trim().isEmpty() ? "auto" : skill.trim();
        if (safeSkill.length() > 30 || safeSkill.matches(".*[\\r\\n\\t].*")) {
            throw new IllegalArgumentException("副本技能名称无效");
        }
        preferences.edit()
                .putString(PREF_DUNGEON_ITEMS + accountIndex, String.join(",", items))
                .putString(PREF_DUNGEON_SKILL + accountIndex, safeSkill)
                .putBoolean(PREF_DUNGEON_COMPLETE_TASKS + accountIndex, completeTasks)
                .apply();
        host.onAutomationChanged();
    }

    void configureAdventure(int accountIndex, String map) {
        requireAccount(accountIndex);
        String safe = map == null ? "" : map.replaceAll("[\\r\\n\\t]", " ").trim();
        if (safe.isEmpty() || safe.length() > 30) {
            throw new IllegalArgumentException("自动捕捉地图名称无效");
        }
        preferences.edit().putString(PREF_CAPTURE_MAP + accountIndex, safe).apply();
        host.onAutomationChanged();
    }

    void configurePrestige(int accountIndex, boolean enabled, String itemText) {
        requireAccount(accountIndex);
        List<String> items = parseAutomationItems(itemText, 10, "威望道具");
        if (items.isEmpty()) throw new IllegalArgumentException("至少需要一种威望道具");
        preferences.edit()
                .putBoolean(PREF_PRESTIGE_ENABLED + accountIndex, enabled)
                .putString(PREF_PRESTIGE_ITEMS + accountIndex, String.join(",", items))
                .apply();
        host.onAutomationChanged();
    }

    void configureInventoryMonitor(int accountIndex, String itemText) {
        requireAccount(accountIndex);
        List<String> items = parseAutomationItems(itemText, 20, "监控道具");
        if (items.isEmpty()) throw new IllegalArgumentException("至少需要一种监控道具");
        preferences.edit().putString(PREF_INVENTORY_ITEMS + accountIndex,
                String.join(",", items)).apply();
        host.onAutomationChanged();
    }

    void configureEquipmentTransfer(int accountIndex, String itemText, int price,
                                    String buyer) {
        requireAccount(accountIndex);
        List<String> items = parseEquipmentItems(itemText);
        if (items.isEmpty()) {
            throw new IllegalArgumentException("至少需要一件装备");
        }
        if (price < 1 || price > 9_999_999) {
            throw new IllegalArgumentException("装备单价需为1–9999999金币");
        }
        String safeBuyer = sanitizePlayerId(buyer);
        preferences.edit()
                .putString(PREF_EQUIPMENT_ITEMS + accountIndex, String.join(",", items))
                .putInt(PREF_EQUIPMENT_PRICE + accountIndex, price)
                .putString(PREF_EQUIPMENT_BUYER + accountIndex, safeBuyer)
                .apply();
        host.onAutomationChanged();
    }

    void runAuctionNow(int accountIndex) {
        requireAccount(accountIndex);
        runAutoAuction(accountIndex, true);
    }

    void runAuctionBuyNow(int accountIndex) {
        requireAccount(accountIndex);
        runAuctionBuy(accountIndex, true);
    }

    void runStoreSellNow(int accountIndex) {
        requireAccount(accountIndex);
        runStoreSell(accountIndex, true);
    }

    void runTempleNow(int accountIndex) {
        requireAccount(accountIndex);
        runTempleGuard(accountIndex, true, false);
    }

    void runWarehouseNow(int accountIndex) {
        requireAccount(accountIndex);
        runWarehouseSync(accountIndex, true, false);
    }

    void runEquipmentSellNow(int accountIndex) {
        requireAccount(accountIndex);
        runEquipmentTransfer(accountIndex, true, true);
    }

    void runEquipmentBuyNow(int accountIndex) {
        runEquipmentBuyNow(accountIndex, -1);
    }

    void runEquipmentBuyNow(int accountIndex, int linkedSellerAccountIndex) {
        requireAccount(accountIndex);
        if (linkedSellerAccountIndex >= 0) {
            requireAccount(linkedSellerAccountIndex);
            if (linkedSellerAccountIndex == accountIndex) {
                throw new IllegalArgumentException("买卖账号不能相同");
            }
            RuntimeState sellerState = states[linkedSellerAccountIndex];
            if (sellerState.busy && "equipment_sell".equals(sellerState.task)) {
                sellerState.equipmentBuyerTriggered = true;
                sellerState.linkedEquipmentAccount = accountIndex;
                states[accountIndex].linkedEquipmentAccount = linkedSellerAccountIndex;
                updateState(linkedSellerAccountIndex,
                        "断线恢复：买方已同步启动，卖方继续复核上架记录");
            }
        }
        runEquipmentTransfer(accountIndex, false, true);
    }

    boolean isBusy(int accountIndex) {
        requireAccount(accountIndex);
        return states[accountIndex].busy;
    }

    String equipmentVerificationToken(int accountIndex) {
        requireAccount(accountIndex);
        return states[accountIndex].equipmentVerificationToken;
    }

    String equipmentVerificationMessage(int accountIndex) {
        return states[accountIndex].equipmentVerificationReason + "\n请逐件确认当前账号主宠已穿戴："
                + String.join("、", states[accountIndex].equipmentVerificationItems);
    }

    void confirmEquipmentVerification(int accountIndex, String token) {
        requireAccount(accountIndex);
        RuntimeState state = states[accountIndex];
        if (!state.busy || token == null || token.isEmpty()
                || !token.equals(state.equipmentVerificationToken)) {
            throw new IllegalArgumentException("确认请求已失效，请刷新状态后重试");
        }
        if (!state.equipmentVerificationItems.equals(
                parseEquipmentItems(equipmentItemsText(accountIndex)))) {
            throw new IllegalArgumentException("装备配置已改变，请中断并重新开始，不能确认旧清单");
        }
        state.epoch.advance();
        state.equipmentVerificationToken = "";
        state.equipmentVerificationSource = "manual";
        state.status = "running";
        updateState(accountIndex, "用户已人工确认主宠目标套装，继续副本流程");
        preferences.edit().putLong(PREF_EQUIPMENT_TRANSFER_LAST + accountIndex,
                System.currentTimeMillis()).apply();
        returnToAfkForDungeons(accountIndex, host.requireWebView(accountIndex), state.manualRun);
    }

    private void pauseEquipmentVerification(int accountIndex, List<String> items, String reason) {
        RuntimeState state = states[accountIndex];
        state.epoch.advance();
        state.equipmentVerificationToken = UUID.randomUUID().toString();
        state.equipmentVerificationItems = new ArrayList<>(items);
        state.equipmentVerificationReason = reason;
        state.status = "awaiting_confirmation";
        updateState(accountIndex, "等待人工确认装备：" + reason
                + "；请核对主宠穿戴后在“脚本”或远程待处理区域确认继续");
        host.captureAutomationFailure(accountIndex, "equipment_verification", state.lastMessage);
        host.showMessage(accountName(accountIndex) + "：装备无法可靠核验，已暂停等待人工确认");
    }

    void runSellerCleanupNow(int accountIndex) {
        requireAccount(accountIndex);
        RuntimeState state = states[accountIndex];
        if (state.busy) cancelCurrent(accountIndex);
        state.epoch.advance();
        state.busy = true;
        state.task = "seller_cleanup";
        state.status = "running";
        state.lastMessage = "正在重新穿戴剩余装备并返回" + returnHangMap(accountIndex);
        state.startedAt = System.currentTimeMillis();
        state.updatedAt = state.startedAt;
        state.manualRun = false;
        state.orientationRecoveryClicked = false;
        state.petEquipmentRecoveryReloaded = false;
        host.onAutomationChanged();
        WebView view;
        try {
            view = host.requireWebView(accountIndex);
        } catch (RuntimeException error) {
            finish(accountIndex, state.task, "error", "账号页面未就绪", false);
            return;
        }
        host.prepareAutomation(accountIndex, true);
        host.openHome(accountIndex);
        List<String> items = parseEquipmentItems(equipmentItemsText(accountIndex));
        postTask(accountIndex, () -> preparePetEquipment(accountIndex, items, true,
                PetEquipmentNext.SELLER_REEQUIP_TO_TEMPLE, false, 0), 1_800L);
    }

    void runDungeonNow(int accountIndex) {
        requireAccount(accountIndex);
        states[accountIndex].dailyRoutineMode = false;
        states[accountIndex].dailyRoutineRunId = "";
        runDungeonQueue(accountIndex, true, false);
    }

    void resumeDungeonFinish(int accountIndex, String stage) {
        requireAccount(accountIndex);
        if (!List.of("equip", "inventory", "return").contains(stage)
                || preferences.getLong(PREF_DUNGEON_LAST + accountIndex, 0L) <= 0) {
            throw new IllegalArgumentException("缺少已完成副本记录或收尾阶段无效");
        }
        RuntimeState state = states[accountIndex];
        state.epoch.advance();
        state.busy = true;
        state.status = "running";
        state.task = "dungeon_queue";
        state.startedAt = System.currentTimeMillis();
        state.manualRun = false;
        state.dailyRoutineMode = false;
        state.dailyRoutineRunId = "";
        state.dungeonCompletionMessage = "继续已完成副本的收尾";
        switch (stage) {
            case "equip":
                startFinalEquipmentAndInventory(accountIndex, false, state.dungeonCompletionMessage);
                break;
            case "inventory":
                finishDungeonsWithInventory(accountIndex, false);
                break;
            case "return":
                restoreAfkAndRunTemple(accountIndex, false, state.dungeonCompletionMessage);
                break;
        }
    }

    void runDailyRoutineNow(int accountIndex, String runId, String itemText,
                            String skill, String returnMap) {
        requireAccount(accountIndex);
        RuntimeState state = states[accountIndex];
        if (state.busy) {
            host.showMessage(accountName(accountIndex) + "脚本正在执行");
            return;
        }
        configureDungeonSequence(accountIndex, itemText, skill, true);
        configureReturnHang(accountIndex, returnMap);
        state.dailyRoutineMode = true;
        state.dailyRoutineRunId = runId == null ? "" : runId.trim();
        state.dailyTaskPageLoaded = false;
        state.dailyTaskAcceptVerified = false;
        state.dailyTaskCandidateCount = -1;
        state.dailyTaskAcceptedCount = -1;
        state.dailyTaskNoAcceptStableChecks = 0;
        state.dailyTaskAcceptTimedOut = false;
        state.mainCompletableEvidence.start(state.dailyRoutineRunId, "daily_main");
        state.recoveryCompletableEvidence.reset();
        state.activeCompletablePhase = "main";
        state.dailyRoutineFailureStep = "";
        state.dailyRoutineFailureReason = "";
        runDungeonQueue(accountIndex, false, false);
    }

    void runAutoCaptureNow(int accountIndex) {
        requireAccount(accountIndex);
        RuntimeState state = states[accountIndex];
        if (state.busy) {
            host.showMessage(accountName(accountIndex) + "脚本正在执行");
            return;
        }
        state.epoch.advance();
        state.busy = true;
        state.task = "auto_capture";
        state.status = "running";
        state.lastMessage = "正在进入" + captureMap(accountIndex) + "并准备自动捕捉";
        state.startedAt = System.currentTimeMillis();
        state.updatedAt = state.startedAt;
        state.manualRun = true;
        state.captureAutoAttackEnabled = false;
        state.captureAttemptedThisBattle = false;
        state.captureRounds = 0;
        state.adventureRecoverySteps = 0;
        host.onAutomationChanged();
        host.prepareAutomation(accountIndex, true);
        host.openHome(accountIndex);
        WebView view;
        try {
            view = host.requireWebView(accountIndex);
        } catch (RuntimeException error) {
            finish(accountIndex, state.task, "error", "账号页面未就绪", true);
            return;
        }
        postTask(accountIndex, () -> runAutoCaptureStep(accountIndex, view), 2_000L);
    }

    void runTowerNow(int accountIndex) {
        requireAccount(accountIndex);
        RuntimeState state = states[accountIndex];
        if (state.busy) {
            host.showMessage(accountName(accountIndex) + "脚本正在执行");
            return;
        }
        state.epoch.advance();
        state.busy = true;
        state.task = "tower_battle";
        state.status = "running";
        state.lastMessage = "正在进入通天塔新地图";
        state.startedAt = System.currentTimeMillis();
        state.updatedAt = state.startedAt;
        state.manualRun = true;
        state.towerSkillSelected = false;
        state.towerAutoAttackEnabled = false;
        state.adventureRecoverySteps = 0;
        host.onAutomationChanged();
        host.prepareAutomation(accountIndex, true);
        host.openHome(accountIndex);
        WebView view;
        try {
            view = host.requireWebView(accountIndex);
        } catch (RuntimeException error) {
            finish(accountIndex, state.task, "error", "账号页面未就绪", true);
            return;
        }
        postTask(accountIndex, () -> runTowerStep(accountIndex, view), 2_000L);
    }

    void runDailyTasksNow(int accountIndex) {
        requireAccount(accountIndex);
        RuntimeState state = states[accountIndex];
        if (state.busy) {
            host.showMessage(accountName(accountIndex) + "脚本正在执行");
            return;
        }
        state.epoch.advance();
        state.busy = true;
        state.task = "daily_tasks";
        state.status = "running";
        state.lastMessage = "正在打开日常任务并一键接受";
        state.startedAt = System.currentTimeMillis();
        state.updatedAt = state.startedAt;
        state.manualRun = true;
        state.dailyTaskPageLoaded = false;
        state.dailyTaskAcceptVerified = false;
        state.dailyTaskCandidateCount = -1;
        state.dailyTaskAcceptedCount = -1;
        state.dailyTaskNoAcceptStableChecks = 0;
        state.dailyTaskAcceptTimedOut = false;
        state.dailyRoutineFailureStep = "";
        state.dailyRoutineFailureReason = "";
        host.onAutomationChanged();
        WebView view;
        try {
            view = host.requireWebView(accountIndex);
        } catch (RuntimeException error) {
            finish(accountIndex, state.task, "error", "账号页面未就绪", true);
            return;
        }
        host.prepareAutomation(accountIndex, false);
        host.openAfk(accountIndex);
        postTask(accountIndex, () -> acceptDailyTasksBeforeDungeons(accountIndex, view,
                () -> finish(accountIndex, "daily_tasks",
                        state.dailyTaskAcceptTimedOut ? "error" : "ok",
                        state.dailyTaskAcceptTimedOut
                                ? state.dailyRoutineFailureReason
                                : "日常任务一键接受已完成", true), 0), 4_000L);
    }

    void runCompletedTasksNow(int accountIndex) {
        requireAccount(accountIndex);
        RuntimeState state = states[accountIndex];
        if (state.busy) {
            host.showMessage(accountName(accountIndex) + "脚本正在执行");
            return;
        }
        state.epoch.advance();
        state.busy = true;
        state.task = "completed_tasks";
        state.status = "running";
        state.lastMessage = "正在打开任务页并识别绿色圆点";
        state.startedAt = System.currentTimeMillis();
        state.updatedAt = state.startedAt;
        state.manualRun = true;
        String recoveryRunId = state.dailyRoutineRunId.isBlank()
                ? "completed_tasks:" + state.startedAt : state.dailyRoutineRunId;
        state.recoveryCompletableEvidence.start(recoveryRunId, "recovery");
        state.activeCompletablePhase = "recovery";
        host.onAutomationChanged();
        WebView view;
        try {
            view = host.requireWebView(accountIndex);
        } catch (RuntimeException error) {
            finish(accountIndex, state.task, "error", "账号页面未就绪", true);
            return;
        }
        host.prepareAutomation(accountIndex, false);
        host.openAfk(accountIndex);
        postTask(accountIndex, () -> completeAvailableTasksAfterDungeons(accountIndex, view,
                () -> finish(accountIndex, "completed_tasks",
                        activeCompletableEvidence(state).verified() ? "ok" : "error",
                        !activeCompletableEvidence(state).verified()
                                ? (activeCompletableEvidence(state).detail.isBlank()
                                ? "完成任务奖励扫描未形成可靠证据"
                                : activeCompletableEvidence(state).detail)
                                : "完成任务奖励领取已结束", true),
                0, 30), 3_000L);
    }

    void runApiObservationNow(int accountIndex) {
        requireAccount(accountIndex);
        RuntimeState state = states[accountIndex];
        if (state.apiObservationRunning) {
            host.showMessage(accountName(accountIndex) + "接口观察正在执行");
            return;
        }
        WebView view;
        try {
            view = host.requireWebView(accountIndex);
        } catch (RuntimeException error) {
            failApiObservation(accountIndex, "账号页面未就绪");
            return;
        }
        int generation = ++state.apiObservationGeneration;
        state.apiObservationRunning = true;
        state.apiObservationStatus = "running";
        state.apiObservationMessage = "正在读取本机登录会话";
        state.apiObservationStartedAt = System.currentTimeMillis();
        state.apiObservationCompletedAt = 0L;
        state.apiObservation = new JSONObject();
        host.onAutomationChanged();
        view.evaluateJavascript(AfkApiClient.SESSION_EXTRACTION_SCRIPT, encoded -> {
            if (stopped || generation != state.apiObservationGeneration) return;
            JSONObject session = decodeObject(encoded);
            if (session == null || !session.optBoolean("ok", false)) {
                failApiObservation(accountIndex, "未读取到挂机辅助登录会话，请先登录该账号");
                return;
            }
            AfkApiClient.Session credentials = new AfkApiClient.Session(
                    session.optString("token", ""), session.optString("uid", ""),
                    session.optString("petId", ""));
            // Remove the token-bearing object reference before any telemetry is assembled.
            session = null;
            if (!credentials.isValid()) {
                failApiObservation(accountIndex, "挂机辅助登录会话格式无效");
                return;
            }
            state.apiObservationMessage = "正在并行读取只读接口";
            host.onAutomationChanged();
            afkApiClient.observe(credentials, observation -> handler.post(() -> {
                if (stopped || generation != state.apiObservationGeneration) return;
                state.apiObservationRunning = false;
                state.apiObservationStatus = observation.status;
                state.apiObservationMessage = observation.message;
                state.apiObservationCompletedAt = System.currentTimeMillis();
                try {
                    state.apiObservation = observation.toJson();
                } catch (JSONException ignored) {
                    state.apiObservation = new JSONObject();
                }
                host.onAutomationChanged();
                host.showMessage(accountName(accountIndex) + "：" + observation.message);
            }));
        });
    }

    private void failApiObservation(int accountIndex, String message) {
        RuntimeState state = states[accountIndex];
        state.apiObservationRunning = false;
        state.apiObservationStatus = "error";
        state.apiObservationMessage = message;
        state.apiObservationCompletedAt = System.currentTimeMillis();
        state.apiObservation = new JSONObject();
        host.onAutomationChanged();
        host.showMessage(accountName(accountIndex) + "：" + message);
    }

    void runPrestigeNow(int accountIndex) {
        requireAccount(accountIndex);
        runPrestigeItems(accountIndex, true, false);
    }

    void runInventorySnapshotNow(int accountIndex) {
        requireAccount(accountIndex);
        runInventorySnapshot(accountIndex, true, false, null);
    }

    void setDailyCompletion(int accountIndex, String kind, boolean completed) {
        requireAccount(accountIndex);
        String key;
        String label;
        if ("equipment".equals(kind)) {
            key = PREF_EQUIPMENT_TRANSFER_LAST + accountIndex;
            label = "装备";
        } else if ("dungeon".equals(kind)) {
            key = PREF_DUNGEON_LAST + accountIndex;
            label = "副本";
        } else {
            throw new IllegalArgumentException("完成状态类型无效");
        }
        preferences.edit().putLong(key, completed ? System.currentTimeMillis() : 0L).apply();
        host.onAutomationChanged();
        host.showMessage(accountName(accountIndex) + "：" + label
                + (completed ? "已人工标记完成" : "完成标记已重置"));
    }

    void cancelCurrent(int accountIndex) {
        requireAccount(accountIndex);
        RuntimeState state = states[accountIndex];
        if (!state.busy && !state.awaitingTempleConfirmation) {
            host.showMessage(accountName(accountIndex) + "：当前没有正在运行的脚本");
            return;
        }
        state.busy = false;
        state.awaitingTempleConfirmation = false;
        state.epoch.advance();
        state.equipmentVerificationToken = "";
        state.confirmationDeadlineAt = 0L;
        clearDungeonRuntimeEvidence(state);
        state.status = "cancelled";
        state.lastMessage = "已由用户中断脚本";
        state.updatedAt = System.currentTimeMillis();
        host.onAutomationChanged();
        host.showMessage(accountName(accountIndex) + "：脚本已中断");
    }

    void resolveTempleConfirmation(int accountIndex, boolean enterTemple) {
        requireAccount(accountIndex);
        RuntimeState state = states[accountIndex];
        if (!state.awaitingTempleConfirmation) return;
        String task = state.task;
        boolean manual = state.manualRun;
        state.awaitingTempleConfirmation = false;
        state.confirmationDeadlineAt = 0L;
        if (!enterTemple) {
            finish(accountIndex, task, "ok", state.confirmationCompletionMessage
                    + "；已按用户选择保持当前页面", manual);
            return;
        }
        updateState(accountIndex, "已确认进入圣兽云殿挂机");
        restoreAfkAndRunTemple(accountIndex, manual, state.confirmationCompletionMessage);
    }

    private CompletableTaskEvidence activeCompletableEvidence(RuntimeState state) {
        if ("relay_return".equals(state.activeCompletablePhase)) return state.relayRewardEvidence;
        return "recovery".equals(state.activeCompletablePhase)
                ? state.recoveryCompletableEvidence : state.mainCompletableEvidence;
    }

    void armRelayRewards(int accountIndex, String runId, int legIndex, String role, String account) {
        RuntimeState state = states[accountIndex];
        if (!state.busy || !runId.matches("[A-Za-z0-9._:-]{1,100}") || legIndex < 0) return;
        state.relayRewardEpoch = state.epoch.current();
        state.relayRewardKey = runId + ":" + legIndex;
        state.rewardRole = "seller".equals(role) ? "seller" : "buyer";
        state.rewardAccount = account;
        state.relayRewardAttempted = false;
    }

    private boolean relayRewardsArmed(RuntimeState state) {
        return !state.relayRewardKey.isEmpty() && state.epoch.isCurrent(state.relayRewardEpoch);
    }

    private boolean claimRelayRewardsBeforeReturn(int accountIndex, WebView view, boolean manual) {
        RuntimeState state = states[accountIndex];
        if (!relayRewardsArmed(state) || state.relayRewardAttempted) return false;
        state.relayRewardAttempted = true;
        String key = state.relayRewardKey;
        String leg = key.substring(key.lastIndexOf(':') + 1);
        String checkpoint = "relay_result_" + state.rewardAccount + "_" + state.rewardRole + "_" + leg;
        String latest = "relay_latest_" + accountIndex;
        JSONObject saved = decodeReward(preferences.getString(checkpoint, ""));
        if (saved != null && key.equals(saved.optString("runId") + ":" + saved.optInt("legIndex"))) {
            preferences.edit().putString(latest, saved.toString()).apply();
            return false;
        }
        if (key.equals(preferences.getString("relay_reward_verified_" + accountIndex + "_" + leg, ""))) {
            return false;
        }
        String previousPhase = state.activeCompletablePhase;
        state.activeCompletablePhase = "relay_return";
        state.relayRewardEvidence.start(key, "relay_return");
        updateState(accountIndex, "返回挂机前正在领取可完成奖励");
        completeAvailableTasksAfterDungeons(accountIndex, view, () -> {
            try {
                JSONObject result = relayResult(state);
                preferences.edit().putString(checkpoint, result.toString())
                        .putString(latest, result.toString()).apply();
            } catch (JSONException error) {
                updateState(accountIndex, "领奖结果保存失败");
            }
            state.activeCompletablePhase = previousPhase;
            // Returning reloads the helper and closes the task dialog.
            host.openAfk(accountIndex);
            postTask(accountIndex, () -> runTempleGuard(accountIndex, manual, true), 2_000L);
        }, 0, 24);
        return true;
    }

    private void putKnownCount(JSONObject target, String name, int value) throws JSONException {
        if (value >= 0) target.put(name, value);
    }

    private JSONObject completableEvidenceJson(CompletableTaskEvidence evidence)
            throws JSONException {
        JSONObject value = new JSONObject();
        value.put("runId", evidence.runId);
        value.put("phase", evidence.phase);
        value.put("status", evidence.status);
        value.put("detail", evidence.detail);
        putKnownCount(value, "found", evidence.found);
        putKnownCount(value, "completed", evidence.completed);
        putKnownCount(value, "remaining", evidence.remaining);
        return value;
    }

    private JSONObject decodeReward(String value) {
        if (value == null || value.isEmpty()) return null;
        try {
            return new JSONObject(value);
        } catch (JSONException error) {
            return null;
        }
    }

    private JSONObject relayResult(RuntimeState state) throws JSONException {
        CompletableTaskEvidence evidence = state.relayRewardEvidence;
        JSONObject reward = completableEvidenceJson(evidence);
        int separator = evidence.runId.lastIndexOf(':');
        reward.put("runId", evidence.runId.substring(0, separator));
        reward.put("legIndex", Integer.parseInt(evidence.runId.substring(separator + 1)));
        reward.put("role", state.rewardRole);
        reward.put("account", state.rewardAccount);
        reward.put("outcome", evidence.verified() ? (evidence.completed > 0 ? "claimed" : "none") : "failed");
        if (!evidence.verified()) {
            reward.put("step", evidence.found > 0 ? "领取复核" :
                    evidence.detail.contains("missing_entry") ? "打开任务页" : "扫描任务");
        }
        return reward;
    }

    void appendAccountTelemetry(JSONObject account, int accountIndex) throws JSONException {
        RuntimeState state = states[accountIndex];
        JSONObject automation = new JSONObject();
        JSONObject reward = decodeReward(preferences.getString("relay_latest_" + accountIndex, ""));
        if (reward != null && reward.optString("account").equals(account.optString("label"))) {
            automation.put("relayReturnRewards", reward);
        }
        List<String> auctionItems = parseAuctionItems(auctionItemsText(accountIndex));
        automation.put("auctionEnabled", isAuctionEnabled(accountIndex));
        automation.put("auctionItems", new JSONArray(auctionItems));
        automation.put("auctionBuyer", auctionBuyer(accountIndex));
        automation.put("auctionPrice", auctionPrice(accountIndex));
        automation.put("auctionReserveCount", auctionReserveCount(accountIndex));
        automation.put("auctionIntervalHours", auctionIntervalHours(accountIndex));
        automation.put("auctionLastRunAt", preferences.getLong(
                PREF_SELL_LAST + accountIndex, 0L));
        automation.put("storeSellItems", new JSONArray(parseAllowedItems(
                storeSellItemsText(accountIndex), ALLOWED_STORE_ITEMS)));
        automation.put("storeSellEnabled", isStoreSellEnabled(accountIndex));
        automation.put("storeSellIntervalHours", storeSellIntervalHours(accountIndex));
        automation.put("storeSellLastRunAt", preferences.getLong(
                PREF_STORE_LAST + accountIndex, 0L));
        // v1.0 Relay compatibility while the VPS is being upgraded.
        automation.put("sellEnabled", isAuctionEnabled(accountIndex));
        automation.put("sellItems", new JSONArray(auctionItems));
        automation.put("sellBuyer", auctionBuyer(accountIndex));
        automation.put("sellIntervalHours", auctionIntervalHours(accountIndex));
        automation.put("sellLastRunAt", preferences.getLong(PREF_SELL_LAST + accountIndex, 0L));
        automation.put("templeEnabled", isTempleEnabled(accountIndex));
        automation.put("returnHangMap", returnHangMap(accountIndex));
        automation.put("templeLastCheckAt", preferences.getLong(
                PREF_TEMPLE_LAST + accountIndex, 0L));
        automation.put("warehouseEnabled", isWarehouseEnabled(accountIndex));
        automation.put("warehouseStoreAll", isWarehouseStoreAll(accountIndex));
        automation.put("warehouseItem", warehouseItemsText(accountIndex));
        automation.put("warehouseItems", new JSONArray(parseAutomationItems(
                warehouseItemsText(accountIndex), 10, "存仓道具")));
        automation.put("warehouseIntervalMinutes", 10);
        automation.put("warehouseLastCheckAt", preferences.getLong(
                PREF_WAREHOUSE_LAST + accountIndex, 0L));
        automation.put("equipmentItems", new JSONArray(parseEquipmentItems(
                equipmentItemsText(accountIndex))));
        automation.put("equipmentPrice", equipmentPrice(accountIndex));
        automation.put("equipmentBuyer", equipmentBuyer(accountIndex));
        automation.put("dungeonItems", new JSONArray(parseAutomationItems(
                dungeonItemsText(accountIndex), 20, "副本")));
        automation.put("dungeonSkill", dungeonSkill(accountIndex));
        automation.put("dungeonCompleteTasks", isDungeonTaskCompletionEnabled(accountIndex));
        automation.put("selectedDungeonSkill", state.selectedDungeonSkill);
        automation.put("dungeonLastEvidence", state.dungeonLastEvidence);
        automation.put("dungeonStartVerificationStatus",
                state.dungeonStartVerificationStatus);
        automation.put("dungeonStartVerificationDungeon",
                state.dungeonStartVerificationDungeon);
        automation.put("dungeonStartRefreshCount", state.dungeonRecoveryAttempts);
        automation.put("dungeonStartEvidenceHistory",
                new JSONArray(state.dungeonStartEvidenceTracker.history()));
        automation.put("dungeonStartLastFailureStatus",
                state.dungeonStartLastFailureStatus);
        automation.put("dungeonStartLastFailureDungeon",
                state.dungeonStartLastFailureDungeon);
        automation.put("dungeonStartLastFailureReason",
                state.dungeonStartLastFailureReason);
        automation.put("dungeonStartLastFailureEvidenceHistory",
                new JSONArray(state.dungeonStartLastFailureEvidenceHistory));
        automation.put("captureMap", captureMap(accountIndex));
        automation.put("captureRounds", state.captureRounds);
        automation.put("prestigeEnabled", isPrestigeEnabled(accountIndex));
        automation.put("prestigeItems", new JSONArray(parseAutomationItems(
                prestigeItemsText(accountIndex), 10, "威望道具")));
        automation.put("prestigeLastRunAt", preferences.getLong(
                PREF_PRESTIGE_LAST + accountIndex, 0L));
        automation.put("equipmentTransferLastRunAt", preferences.getLong(
                PREF_EQUIPMENT_TRANSFER_LAST + accountIndex, 0L));
        automation.put("finalEquipLastRunAt", preferences.getLong(
                PREF_FINAL_EQUIP_LAST + accountIndex, 0L));
        automation.put("dungeonLastRunAt", preferences.getLong(
                PREF_DUNGEON_LAST + accountIndex, 0L));
        automation.put("signInLastRunAt", preferences.getLong(
                PREF_SIGN_IN_LAST + accountIndex, 0L));
        automation.put("dailyTaskLastRunAt", preferences.getLong(
                PREF_DAILY_TASK_LAST + accountIndex, 0L));
        automation.put("dailyRoutineLastRunAt", preferences.getLong(
                PREF_DAILY_ROUTINE_LAST + accountIndex, 0L));
        automation.put("dailyRoutineRunId", state.dailyRoutineRunId);
        automation.put("dailyRoutineMode", state.dailyRoutineMode);
        automation.put("dailyTaskPageLoaded", state.dailyTaskPageLoaded);
        automation.put("dailyTaskAcceptVerified", state.dailyTaskAcceptVerified);
        putKnownCount(automation, "dailyTaskCandidateCount", state.dailyTaskCandidateCount);
        putKnownCount(automation, "dailyTaskAcceptedCount", state.dailyTaskAcceptedCount);
        automation.put("dailyTaskAcceptTimedOut", state.dailyTaskAcceptTimedOut);
        CompletableTaskEvidence legacyCompletable = state.mainCompletableEvidence.hasRun()
                ? state.mainCompletableEvidence : activeCompletableEvidence(state);
        automation.put("completableScanVerified", legacyCompletable.verified());
        putKnownCount(automation, "completableFoundCount", legacyCompletable.found);
        putKnownCount(automation, "completableCompletedCount", legacyCompletable.completed);
        putKnownCount(automation, "completableRemainingCount", legacyCompletable.remaining);
        automation.put("completableTimedOut", legacyCompletable.timedOut());
        JSONObject completableEvidence = new JSONObject();
        completableEvidence.put("main", completableEvidenceJson(state.mainCompletableEvidence));
        completableEvidence.put("recovery",
                completableEvidenceJson(state.recoveryCompletableEvidence));
        automation.put("completableTaskEvidence", completableEvidence);
        automation.put("dailyRoutineFailureStep", state.dailyRoutineFailureStep);
        automation.put("dailyRoutineFailureReason", state.dailyRoutineFailureReason);
        JSONObject apiObservation = new JSONObject(state.apiObservation.toString());
        apiObservation.put("status", state.apiObservationStatus);
        apiObservation.put("message", state.apiObservationMessage);
        apiObservation.put("running", state.apiObservationRunning);
        apiObservation.put("startedAt", state.apiObservationStartedAt);
        apiObservation.put("completedAt", state.apiObservationCompletedAt);
        automation.put("apiObservation", apiObservation);
        automation.put("inventoryItems", new JSONArray(parseAutomationItems(
                inventoryItemsText(accountIndex), 20, "监控道具")));
        automation.put("inventoryLastRunAt", preferences.getLong(
                PREF_INVENTORY_LAST + accountIndex, 0L));
        automation.put("inventoryStatus", preferences.getString(
                PREF_INVENTORY_STATUS + accountIndex, "pending"));
        automation.put("inventoryError", preferences.getString(
                PREF_INVENTORY_ERROR + accountIndex, ""));
        try {
            automation.put("inventoryCounts", new JSONObject(preferences.getString(
                    PREF_INVENTORY_COUNTS + accountIndex, "{}")));
        } catch (JSONException ignored) {
            automation.put("inventoryCounts", new JSONObject());
        }
        automation.put("busy", state.busy);
        automation.put("task", state.task);
        automation.put("status", state.status);
        automation.put("lastMessage", state.lastMessage);
        automation.put("startedAt", state.startedAt);
        automation.put("updatedAt", state.updatedAt);
        automation.put("monitorStatus", state.monitorStatus);
        automation.put("monitorMessage", state.monitorMessage);
        automation.put("lastBattleCount", state.lastBattleCount);
        automation.put("battleLastCheckAt", state.lastBattleCheckAt);
        automation.put("awaitingConfirmation", state.awaitingTempleConfirmation);
        automation.put("confirmationType", state.awaitingTempleConfirmation
                ? "enter_temple" : "");
        automation.put("confirmationMessage", state.confirmationMessage);
        automation.put("confirmationDeadlineAt", state.confirmationDeadlineAt);
        automation.put("dungeonIndex", state.dungeonIndex);
        automation.put("dungeonTotal", parseAutomationItems(
                dungeonItemsText(accountIndex), 20, "副本").size());
        automation.put("equipmentPurchasedNames", new JSONArray(state.equipmentPurchasedNames));
        automation.put("equipmentSkippedNames", new JSONArray(state.equipmentSkippedNames));
        automation.put("equipmentEquippedBySlot", new JSONObject(state.equipmentEquippedBySlot));
        automation.put("equipmentVerificationToken", state.equipmentVerificationToken);
        automation.put("equipmentVerificationItems", new JSONArray(state.equipmentVerificationItems));
        automation.put("equipmentVerificationReason", state.equipmentVerificationReason);
        automation.put("equipmentVerificationSource", state.equipmentVerificationSource);
        automation.put("equipmentListedInBatch", state.equipmentListedInBatch);
        automation.put("equipmentMarketActiveCount", state.equipmentMarketActiveCount);
        automation.put("equipmentBatchNames", new JSONArray(state.equipmentBatchNames));
        automation.put("equipmentUnequipVerified", state.equipmentUnequipVerified);
        automation.put("equipmentAllTransferred", "workflow".equals(state.equipmentVerificationSource)
                || "manual".equals(state.equipmentVerificationSource)
                || ("observed".equals(state.equipmentVerificationSource)
                && EquipmentTransferAudit.evaluateObserved(
                parseEquipmentItems(equipmentItemsText(accountIndex)),
                state.equipmentEquippedBySlot).allTransferred()));
        account.put("automation", automation);
    }

    private final Runnable tickRunnable = new Runnable() {
        @Override
        public void run() {
            if (stopped) {
                return;
            }
            long now = System.currentTimeMillis();
            for (int i = 0; i < states.length; i++) {
                if (states[i].busy || !host.isAccountOpened(i)) {
                    continue;
                }
                long sellInterval = preferences.getLong(
                        PREF_SELL_INTERVAL + i, DEFAULT_SELL_INTERVAL_MS);
                long sellLast = preferences.getLong(PREF_SELL_LAST + i, 0L);
                if (isAuctionEnabled(i) && now - sellLast >= sellInterval) {
                    runAutoAuction(i, false);
                    continue;
                }
                long storeInterval = preferences.getLong(
                        PREF_STORE_INTERVAL + i, DEFAULT_SELL_INTERVAL_MS);
                long storeLast = preferences.getLong(PREF_STORE_LAST + i, 0L);
                if (isStoreSellEnabled(i) && now - storeLast >= storeInterval) {
                    runStoreSell(i, false);
                    continue;
                }
                long warehouseLast = preferences.getLong(PREF_WAREHOUSE_LAST + i, 0L);
                if (isWarehouseEnabled(i)
                        && now - warehouseLast >= WAREHOUSE_CHECK_INTERVAL_MS) {
                    runWarehouseSync(i, false, false);
                    continue;
                }
                long prestigeLast = preferences.getLong(PREF_PRESTIGE_LAST + i, 0L);
                if (isPrestigeEnabled(i)
                        && now - prestigeLast >= PRESTIGE_CHECK_INTERVAL_MS) {
                    runPrestigeItems(i, false, false);
                    continue;
                }
                long templeLast = preferences.getLong(PREF_TEMPLE_LAST + i, 0L);
                if (isTempleEnabled(i) && now - templeLast >= TEMPLE_CHECK_INTERVAL_MS) {
                    runTempleGuard(i, false, false);
                    continue;
                }
                long inventoryLast = preferences.getLong(PREF_INVENTORY_LAST + i, 0L);
                if (now - Math.max(inventoryLast, states[i].inventoryAttemptAt)
                        >= INVENTORY_CHECK_INTERVAL_MS) {
                    runInventorySnapshot(i, false, false, null);
                    continue;
                }
                if (now - states[i].lastBattleCheckAt >= BATTLE_MONITOR_INTERVAL_MS) {
                    monitorBattleProgress(i);
                }
            }
            handler.postDelayed(this, TICK_INTERVAL_MS);
        }
    };

    private void runEquipmentTransfer(int accountIndex, boolean selling, boolean manual) {
        RuntimeState state = states[accountIndex];
        if (state.busy) {
            if (manual) host.showMessage(accountName(accountIndex) + "脚本正在执行");
            return;
        }
        List<String> items = parseEquipmentItems(equipmentItemsText(accountIndex));
        if (items.isEmpty()) {
            finish(accountIndex, selling ? "equipment_sell" : "equipment_buy", "error",
                    "装备列表为空", manual);
            return;
        }
        if (selling && equipmentBuyer(accountIndex).isBlank()) {
            finish(accountIndex, "equipment_sell", "error", "上架前请先填写指定买家ID", manual);
            return;
        }
        if (!selling && !state.equipmentBuyerPreflightDone) {
            state.equipmentBuyerPreflightDone = true;
            runStoreSell(accountIndex, manual, () -> {
                RuntimeState current = states[accountIndex];
                current.busy = false;
                runEquipmentTransfer(accountIndex, false, manual);
            });
            return;
        }
        state.equipmentBuyerPreflightDone = false;
        state.epoch.advance();
        state.busy = true;
        state.task = selling ? "equipment_sell" : "equipment_buy";
        state.status = "running";
        state.lastMessage = selling ? "正在打开主宠资料并执行一键脱装备" : "正在打开装备交易所购买";
        state.startedAt = System.currentTimeMillis();
        state.updatedAt = state.startedAt;
        state.orientationRecoveryClicked = false;
        state.auctionListedCount = 0;
        state.equipmentListedInBatch = 0;
        state.equipmentMarketActiveCount = 0;
        state.equipmentBatchNames.clear();
        state.equipmentListingRecoveryAttempts.clear();
        state.equipmentBatchSeen = false;
        state.equipmentBatchEmptyChecks = 0;
        state.equipmentBuyerTriggered = false;
        state.equipmentBatchSignalCount = 0;
        state.equipmentUnequipVerified = false;
        if (selling) state.linkedEquipmentAccount = -1;
        state.equipmentWaitStartedAt = System.currentTimeMillis();
        state.equipmentPurchasedNames.clear();
        state.equipmentSkippedNames.clear();
        state.equipmentEquippedBySlot.clear();
        state.equipmentVerificationToken = "";
        state.equipmentVerificationSource = "";
        state.equipmentVerificationReason = "";
        state.equipmentVerificationItems.clear();
        state.dungeonIndex = 0;
        state.dungeonStarted = false;
        state.dungeonStartedAt = 0L;
        state.storagePreparedDungeonIndex = -1;
        state.prestigePreparedDungeonIndex = -1;
        state.dungeonDailySignInPrepared = false;
        state.dungeonDailyTasksPrepared = false;
        state.dungeonCompletionTasksPrepared = false;
        state.templeStoragePrepared = false;
        state.manualRun = manual;
        host.onAutomationChanged();
        WebView view;
        try {
            view = host.requireWebView(accountIndex);
        } catch (RuntimeException error) {
            finish(accountIndex, state.task, "error", "账号页面未就绪", manual);
            return;
        }
        host.prepareAutomation(accountIndex, true);
        if (selling) {
            postTask(accountIndex, () -> preparePetEquipment(
                    accountIndex, items, false,
                    PetEquipmentNext.SELL_TO_EXCHANGE, manual, 0), 1_800L);
        } else {
                postTask(accountIndex, () -> navigateToEquipmentExchange(
                        accountIndex, view, items, 0, false, manual, 0), 1_800L);
        }
    }

    private void preparePetEquipment(int accountIndex, List<String> items,
                                     boolean equip, PetEquipmentNext next,
                                     boolean manual, int attempt) {
        if (!isPetEquipmentStepActive(accountIndex, next)) return;
        WebView currentView;
        try {
            currentView = host.requireWebView(accountIndex);
        } catch (RuntimeException error) {
            finish(accountIndex, states[accountIndex].task, "error",
                    "穿戴准备：当前账号 WebView 未就绪", manual);
            return;
        }
        String action = equip ? "一键穿装备" : "一键脱装备";
        boolean sellerCleanup = next == PetEquipmentNext.SELLER_REEQUIP_TO_TEMPLE;
        boolean finishingDungeon = next == PetEquipmentNext.DUNGEON_FINISH_EQUIP_TO_INVENTORY;
        String script = "(function(){"
                + "const visible=e=>e&&e.getClientRects().length>0;"
                + "const clean=e=>(e?.textContent||'').replace(/\\s+/g,'');"
                + orientationRecoveryScript(accountIndex)
                + SELLER_WEAR_COUNT_SCRIPT
                + "const perform=e=>{if(e.disabled||e.getAttribute('aria-disabled')==='true')return 'action_disabled';"
                + "const before=filled();e.click();return 'action_clicked|'+before;};"
                + "const direct=document.querySelector(" + JSONObject.quote(
                        equip ? ".chuan-btn" : ".tuo-btn") + ");"
                + "if(visible(direct))return perform(direct);"
                + "const all=Array.from(document.querySelectorAll('[name],[aria-label],[title],button,[role=button],uni-button,a,view,div,span')).filter(visible);"
                + "const exact=(e,label)=>(e.getAttribute('name')||'').trim()===label"
                + "||(e.getAttribute('aria-label')||'').trim()===label"
                + "||(e.getAttribute('title')||'').trim()===label||clean(e)===label;"
                + "const action=all.find(e=>exact(e," + JSONObject.quote(action) + "));"
                + "if(action)return perform(action);"
                + "const pet=all.find(e=>exact(e,'宠物资料'));"
                + "if(pet){pet.click();return 'pet_clicked';}"
                + "const game=all.find(e=>exact(e,'进入主游戏'));"
                + "if(game){game.click();return 'game_clicked';}return 'missing';})()";
        evaluateTask(accountIndex, currentView, script, encoded -> {
            // A remote plan can cancel equipment_sell and immediately start seller_cleanup.
            // Ignore the old WebView callback so it cannot unequip the seller again or reopen
            // the exchange after the cleanup task has taken ownership of this account.
            if (!isPetEquipmentStepActive(accountIndex, next)) return;
            String result = decodeString(encoded);
            if ("orientation_clicked".equals(result)
                    || "orientation_waiting".equals(result)) {
                states[accountIndex].orientationRecoveryClicked = true;
                host.prepareAutomation(accountIndex, true);
                if ((sellerCleanup || finishingDungeon) && attempt >= 5 && !states[accountIndex].petEquipmentRecoveryReloaded) {
                    states[accountIndex].petEquipmentRecoveryReloaded = true;
                    updateState(accountIndex, "穿戴准备／横屏恢复：重新载入主游戏并复查装备页");
                    host.openHome(accountIndex);
                    postTask(accountIndex, () -> preparePetEquipment(
                            accountIndex, items, equip,
                            next, manual, attempt + 1), 4_000L);
                } else if (attempt < MANUAL_RECOVERY_ATTEMPTS) {
                    updateState(accountIndex, "正在等待桌面横屏画面稳定");
                    postTask(accountIndex, () -> preparePetEquipment(
                            accountIndex, items, equip, next, manual, attempt + 1), 1_500L);
                } else {
                    finish(accountIndex, states[accountIndex].task, "error",
                            "穿戴准备／横屏恢复超时，末次状态：" + result, manual);
                }
            } else if (result.startsWith("action_clicked|")) {
                if (sellerCleanup) {
                    int before = Integer.parseInt(result.substring("action_clicked|".length()));
                    postTask(accountIndex, () -> verifySellerWear(accountIndex, currentView, items,
                            before, 0), 900L);
                    return;
                }
                if (finishingDungeon) {
                    postTask(accountIndex, () -> verifyDungeonFinishWear(accountIndex, items,
                            manual, 0), 900L);
                    return;
                }
                updateState(accountIndex, equip ? "已执行一键穿装备" : "已执行一键脱装备");
                if (equip) {
                    continueAfterPetEquipmentAction(
                            accountIndex, currentView, items, next, manual);
                } else {
                    postTask(accountIndex, () -> verifyPetEquipmentUnequipped(
                            accountIndex, currentView, items, next, manual, attempt), 1_200L);
                }
            } else if (result.endsWith("_clicked") && attempt < MANUAL_RECOVERY_ATTEMPTS) {
                postTask(accountIndex, () -> preparePetEquipment(
                        accountIndex, items, equip, next, manual, attempt + 1), 1_500L);
            } else if (attempt == 0) {
                host.openHome(accountIndex);
                postTask(accountIndex, () -> preparePetEquipment(
                        accountIndex, items, equip, next, manual, 1), 4_000L);
            } else if (attempt < MANUAL_RECOVERY_ATTEMPTS) {
                updateState(accountIndex, "等待页面加载或手动打开“宠物资料”（最多30秒）");
                postTask(accountIndex, () -> preparePetEquipment(
                        accountIndex, items, equip, next, manual, attempt + 1), 1_500L);
            } else {
                finish(accountIndex, states[accountIndex].task, "error",
                        "穿戴准备／装备页未就绪（" + action + "），末次状态：" + result, manual);
            }
        });
    }

    private static final String SELLER_WEAR_COUNT_SCRIPT =
            "const filled=()=>{const panels=Array.from(document.querySelectorAll('.left-box')).filter(visible);"
            + "if(panels.length!==1)return -1;const slots=Array.from(panels[0].querySelectorAll('.item'))"
            + ".filter(e=>/item(?:[1-9]|1[0-2])(?:\\s|$)/.test(e.className||''));"
            + "if(slots.length<10)return -1;return slots.filter(e=>{const img=e.querySelector('img[src]');"
            + "return img&&img.src&&!img.src.includes('/PetInfo/zb04.png');}).length;};";

    private void verifyDungeonFinishWear(int accountIndex, List<String> items,
                                         boolean manual, int attempt) {
        PetEquipmentNext next = PetEquipmentNext.DUNGEON_FINISH_EQUIP_TO_INVENTORY;
        if (!isPetEquipmentStepActive(accountIndex, next)) return;
        WebView view;
        try {
            view = host.requireWebView(accountIndex);
        } catch (RuntimeException error) {
            finish(accountIndex, "dungeon_queue", "error", "穿戴复核：当前账号 WebView 未就绪", manual);
            return;
        }
        int required = EquipmentTransferAudit.requiredEquipmentSlots(items);
        String script = "(function(){const visible=e=>e&&e.getClientRects().length>0;"
                + SELLER_WEAR_COUNT_SCRIPT + "return String(filled());})()";
        evaluateTask(accountIndex, view, script, encoded -> {
            String observed = decodeString(encoded);
            int filled = observed.matches("-?\\d{1,2}") ? Integer.parseInt(observed) : -1;
            if (filled >= required) {
                continueAfterPetEquipmentAction(accountIndex, view, items, next, manual);
            } else if (attempt < 8) {
                postTask(accountIndex, () -> verifyDungeonFinishWear(accountIndex, items,
                        manual, attempt + 1), 900L);
            } else {
                finish(accountIndex, "dungeon_queue", "error",
                        "穿戴复核超时：末次装备栏 " + filled + "/" + required, manual);
            }
        });
    }

    private void verifySellerWear(int accountIndex, WebView view, List<String> items,
                                  int before, int attempt) {
        PetEquipmentNext next = PetEquipmentNext.SELLER_REEQUIP_TO_TEMPLE;
        if (!isPetEquipmentStepActive(accountIndex, next)) return;
        String script = "(function(){const visible=e=>e&&e.getClientRects().length>0;"
                + SELLER_WEAR_COUNT_SCRIPT + "return String(filled());})()";
        evaluateTask(accountIndex, view, script, encoded -> {
            if (!isPetEquipmentStepActive(accountIndex, next)) return;
            int after = Integer.parseInt(decodeString(encoded).matches("-?\\d+")
                    ? decodeString(encoded) : "-1");
            if (before >= 0 && after > before) {
                continueAfterPetEquipmentAction(accountIndex, view, items, next, false);
            } else if (attempt < 8) {
                postTask(accountIndex, () -> verifySellerWear(accountIndex, view, items,
                        before, attempt + 1), 900L);
            } else {
                finish(accountIndex, "seller_cleanup", "error",
                        "卖方收尾／穿戴未验证（装备栏：" + before + " → " + after + "）", false);
            }
        });
    }

    private void verifyPetEquipmentUnequipped(int accountIndex, WebView view,
                                               List<String> items, PetEquipmentNext next,
                                               boolean manual, int attempt) {
        if (!isPetEquipmentStepActive(accountIndex, next)) return;
        String script = "(function(){const visible=e=>e&&e.getClientRects().length>0;"
                + "const panels=Array.from(document.querySelectorAll('.left-box')).filter(visible)"
                + ".filter(e=>Array.from(e.querySelectorAll('.item')).some(x=>"
                + "/item(?:[1-9]|10)(?:\\s|$)/.test(x.className||'')));"
                + "if(panels.length!==1)return JSON.stringify({status:'panel_ambiguous',total:0,filled:-1});"
                + "const panel=panels[0];"
                + "const slots=Array.from(panel.querySelectorAll('.item')).filter(e=>"
                + "/item(?:[1-9]|10)(?:\\s|$)/.test(e.className||''));"
                + "const filled=slots.filter(slot=>{const img=slot.querySelector('img[src]');"
                + "return img&&img.src&&!img.src.includes('/PetInfo/zb04.png');}).length;"
                + "return JSON.stringify({status:'checked',total:slots.length,filled});})()";
        evaluateTask(accountIndex, view, script, encoded -> {
            if (!isPetEquipmentStepActive(accountIndex, next)) return;
            JSONObject result = decodeObject(encoded);
            int total = result == null ? 0 : result.optInt("total", 0);
            int filled = result == null ? -1 : result.optInt("filled", -1);
            EquipmentUnequipVerifier.Result verification =
                    EquipmentUnequipVerifier.evaluate(total, filled);
            if (verification == EquipmentUnequipVerifier.Result.CONFIRMED) {
                if (next == PetEquipmentNext.SELL_TO_EXCHANGE) {
                    states[accountIndex].equipmentUnequipVerified = true;
                }
                updateState(accountIndex, "已确认主宠装备栏清空，继续装备转移");
                continueAfterPetEquipmentAction(accountIndex, view, items, next, manual);
                return;
            }
            if (attempt < MANUAL_RECOVERY_ATTEMPTS) {
                updateState(accountIndex,
                        verification == EquipmentUnequipVerifier.Result.STILL_EQUIPPED
                                ? "一键脱装备后仍检测到主宠穿戴" + filled + "件，正在重试"
                                : "尚未读取到主宠装备栏，正在重新打开宠物资料复核");
                postTask(accountIndex, () -> preparePetEquipment(
                        accountIndex, items, false, next, manual, attempt + 1), 1_200L);
                return;
            }
            finish(accountIndex, states[accountIndex].task, "error",
                    verification == EquipmentUnequipVerifier.Result.STILL_EQUIPPED
                            ? "一键脱装备多次执行后仍有" + filled
                                    + "件装备穿戴，已停止且不会进入交易所"
                            : "无法复核主宠装备栏是否已清空，已停止且不会进入交易所",
                    manual);
        });
    }

    private void continueAfterPetEquipmentAction(int accountIndex, WebView view,
                                                   List<String> items, PetEquipmentNext next,
                                                   boolean manual) {
        if (!isPetEquipmentStepActive(accountIndex, next)) return;
        switch (next) {
            case SELL_TO_EXCHANGE:
                postTask(accountIndex, () -> navigateToEquipmentExchange(
                        accountIndex, view, items, 0, true, manual, 0), 1_800L);
                break;
            case SELLER_REEQUIP_TO_TEMPLE:
                preferences.edit().putLong(PREF_FINAL_EQUIP_LAST + accountIndex,
                        System.currentTimeMillis()).apply();
                postTask(accountIndex, () -> restoreAfkAndRunTemple(
                        accountIndex, false,
                        "装备已全部成交，剩余装备已重新穿戴"), 1_800L);
                break;
            case BUYER_UNEQUIP_THEN_EQUIP:
                postTask(accountIndex, () -> preparePetEquipment(
                        accountIndex, items, true,
                        PetEquipmentNext.BUYER_EQUIP_TO_DUNGEONS,
                        manual, 0), 1_200L);
                break;
            case BUYER_EQUIP_TO_DUNGEONS:
                postTask(accountIndex, () -> repairAndVerifyTargetEquipment(
                        accountIndex, view, items, manual, 0), 1_500L);
                break;
            case DUNGEON_FINISH_EQUIP_TO_INVENTORY:
                preferences.edit().putLong(PREF_FINAL_EQUIP_LAST + accountIndex,
                        System.currentTimeMillis()).apply();
                postTask(accountIndex, () -> finishDungeonsWithInventory(
                        accountIndex, manual), 1_200L);
                break;
        }
    }

    private boolean isPetEquipmentStepActive(int accountIndex, PetEquipmentNext next) {
        RuntimeState state = states[accountIndex];
        if (stopped || !state.busy) return false;
        switch (next) {
            case SELL_TO_EXCHANGE:
                return "equipment_sell".equals(state.task);
            case SELLER_REEQUIP_TO_TEMPLE:
                return "seller_cleanup".equals(state.task);
            case BUYER_UNEQUIP_THEN_EQUIP:
            case BUYER_EQUIP_TO_DUNGEONS:
                return "equipment_buy".equals(state.task);
            case DUNGEON_FINISH_EQUIP_TO_INVENTORY:
                return "dungeon_queue".equals(state.task);
            default:
                return false;
        }
    }

    private void navigateToEquipmentExchange(int accountIndex, WebView view, List<String> items,
                                               int startIndex, boolean selling, boolean manual,
                                               int attempt) {
        String expectedTask = selling ? "equipment_sell" : "equipment_buy";
        if (stopped || !states[accountIndex].busy
                || !expectedTask.equals(states[accountIndex].task)) return;
        String script = "(function(){"
                + "const visible=e=>e&&e.getClientRects().length>0;"
                + "const clean=e=>(e?.textContent||'').replace(/\\s+/g,'');"
                + orientationRecoveryScript(accountIndex)
                + "const boxes=Array.from(document.querySelectorAll('.cont-box'));"
                + "const backpack=boxes.some(e=>visible(e)&&clean(e).includes('装备数：'));"
                + "const market=boxes.some(e=>visible(e)&&clean(e).includes('价格(金币)'));"
                + "if(backpack&&market)return 'ready';"
                + robustNavigationScript("装备交易所", "exchange_clicked")
                + "return 'missing';})()";
        evaluateTask(accountIndex, view, script, encoded -> {
            if (stopped || !states[accountIndex].busy
                    || !expectedTask.equals(states[accountIndex].task)) return;
            String result = decodeString(encoded);
            if ("ready".equals(result)) {
                if (selling) {
                    postTask(accountIndex, () -> reconcileEquipmentListings(
                            accountIndex, view, items, startIndex, manual), 500L);
                } else {
                    postTask(accountIndex, () -> processEquipmentItem(
                            accountIndex, view, items, startIndex, false, manual), 500L);
                }
            } else if ("orientation_clicked".equals(result)
                    || "orientation_waiting".equals(result)) {
                states[accountIndex].orientationRecoveryClicked = true;
                host.prepareAutomation(accountIndex, true);
                if (attempt < MANUAL_RECOVERY_ATTEMPTS) {
                    updateState(accountIndex, "正在等待桌面横屏画面稳定");
                    postTask(accountIndex, () -> navigateToEquipmentExchange(
                            accountIndex, view, items, startIndex, selling, manual,
                            attempt + 1), 1_500L);
                } else {
                    finish(accountIndex, selling ? "equipment_sell" : "equipment_buy", "error",
                            "横屏提示30秒后仍未恢复，已暂停等待手动介入", manual);
                }
            } else if (result.endsWith("_clicked") && attempt < MANUAL_RECOVERY_ATTEMPTS) {
                long delay = "exchange_clicked".equals(result) ? 2_500L : 1_500L;
                postTask(accountIndex, () -> navigateToEquipmentExchange(
                        accountIndex, view, items, startIndex, selling, manual,
                        attempt + 1), delay);
            } else if (attempt == 0) {
                host.openHome(accountIndex);
                postTask(accountIndex, () -> navigateToEquipmentExchange(
                        accountIndex, view, items, startIndex, selling, manual, 1), 4_000L);
            } else if (attempt < MANUAL_RECOVERY_ATTEMPTS) {
                updateState(accountIndex, "等待桌面主游戏或手动打开装备交易所（最多30秒）");
                postTask(accountIndex, () -> navigateToEquipmentExchange(
                        accountIndex, view, items, startIndex, selling, manual,
                        attempt + 1), 1_500L);
            } else {
                finish(accountIndex, selling ? "equipment_sell" : "equipment_buy", "error",
                        "30秒内未找到“中心城镇 → 装备交易所”，已保留桌面横屏现场", manual);
            }
        });
    }

    private void reconcileEquipmentListings(int accountIndex, WebView view,
                                              List<String> items, int startIndex,
                                              boolean manual) {
        RuntimeState state = states[accountIndex];
        if (stopped || !state.busy || !"equipment_sell".equals(state.task)) return;
        int price = equipmentPrice(accountIndex);
        String targets = new JSONArray(items).toString();
        String script = "(function(){const targets=new Set(" + targets + "),price=" + price + ";"
                + "const visible=e=>e&&e.getClientRects().length>0;"
                + "const base=v=>(v||'').replace(/\\s+/g,'').trim().replace(/[（(][+＋](?:[1-9]|1[0-5])[）)]$/,'');"
                + "const wanted=new Set(Array.from(targets).map(base));"
                + "const box=Array.from(document.querySelectorAll('.cont-box'))"
                + ".find(e=>visible(e)&&(e.textContent||'').includes('价格(金币)'));"
                + "if(!box)return JSON.stringify({status:'not_ready'});"
                + "const rows=Array.from(box.querySelectorAll('.ul .li'));const names=[];for(const row of rows){"
                + "const cells=Array.from(row.children).map(e=>(e.textContent||'').trim());"
                + "const name=cells.find(v=>wanted.has(base(v)))||'';"
                + "const priced=cells.some(v=>parseInt(v.replace(/[^0-9]/g,''),10)===price);"
                + "if(name&&priced&&!names.includes(name))names.push(name);}"
                + "return JSON.stringify({status:'ok',names});})()";
        evaluateTask(accountIndex, view, script, encoded -> {
            JSONObject result = decodeObject(encoded);
            if (result == null || !"ok".equals(result.optString("status"))) {
                postTask(accountIndex, () -> navigateToEquipmentExchange(
                        accountIndex, view, items, startIndex, true, manual, 0), 1_000L);
                return;
            }
            List<String> activeNames = new ArrayList<>();
            JSONArray active = result.optJSONArray("names");
            if (active != null) {
                for (int i = 0; i < active.length(); i++) {
                    activeNames.add(active.optString(i));
                }
            }
            EquipmentListingReconciler.Result reconciliation =
                    EquipmentListingReconciler.reconcile(items, startIndex, activeNames);
            state.equipmentBatchNames.clear();
            state.equipmentBatchNames.addAll(reconciliation.activeNames);
            state.equipmentListedInBatch = reconciliation.activeCount();
            state.equipmentMarketActiveCount = reconciliation.marketActiveCount();
            int nextIndex = reconciliation.resumeIndex;
            int batchEnd = Math.min(items.size(), ((startIndex / EQUIPMENT_ACTIVE_LIMIT) + 1)
                    * EQUIPMENT_ACTIVE_LIMIT);
            if (state.equipmentListedInBatch > 0) {
                state.equipmentBatchSeen = true;
                state.equipmentBatchEmptyChecks = 0;
                state.equipmentWaitStartedAt = System.currentTimeMillis();
                updateState(accountIndex, "交易所重入复核：本套装已上架"
                        + state.equipmentListedInBatch + "/" + EQUIPMENT_ACTIVE_LIMIT
                        + "件；其他在售商品不占用本轮批次");
            }
            if (state.equipmentListedInBatch >= EQUIPMENT_ACTIVE_LIMIT
                    || nextIndex >= batchEnd) {
                final int resumeIndex = nextIndex;
                postTask(accountIndex, () -> startBuyerAndWaitForBatchClear(
                        accountIndex, view, items, resumeIndex, manual), 800L);
                return;
            }
            final int resumeIndex = nextIndex;
            postTask(accountIndex, () -> processEquipmentItem(
                    accountIndex, view, items, resumeIndex, true, manual), 350L);
        });
    }

    private void processEquipmentItem(int accountIndex, WebView view, List<String> items,
                                      int itemIndex, boolean selling, boolean manual) {
        if (stopped || !states[accountIndex].busy
                || (selling && !"equipment_sell".equals(states[accountIndex].task))) return;
        if (itemIndex >= items.size()) {
            if (selling) {
                updateState(accountIndex, "目标装备已处理完毕，未自动穿戴背包内其他装备");
                requestTempleConfirmation(accountIndex,
                        "目标装备已处理完毕，副宠和背包内其他装备未操作", manual);
                if (states[accountIndex].linkedEquipmentAccount >= 0) {
                    postTask(accountIndex, () -> host.activateAccount(
                            states[accountIndex].linkedEquipmentAccount), 400L);
                }
            } else {
                updateState(accountIndex, "目标装备购买完成，正在先一键脱装备");
                preparePetEquipment(accountIndex, items, false,
                        PetEquipmentNext.BUYER_UNEQUIP_THEN_EQUIP, manual, 0);
            }
            return;
        }
        String itemName = items.get(itemIndex);
        updateState(accountIndex, (selling ? "正在上架 " : "正在查找 ") + itemName);
        if (selling) {
            openEquipmentSellDialog(accountIndex, view, items, itemIndex, itemName, manual, 0);
        } else {
            openEquipmentBuyDialog(accountIndex, view, items, itemIndex, itemName, manual, 0);
        }
    }

    private void openEquipmentSellDialog(int accountIndex, WebView view, List<String> items,
                                         int itemIndex, String itemName, boolean manual,
                                         int loadAttempt) {
        String script = "(function(){const target=" + JSONObject.quote(itemName) + ";"
                + "const visible=e=>e&&e.getClientRects().length>0;"
                + "const clean=v=>(v||'').normalize('NFKC').replace(/\\s+/g,'').trim().replace(/[•・．]/g,'·');"
                + "const base=v=>clean(v).replace(/(?:已装备|主宠|装备)$/,'')"
                + ".replace(/[（(][+＋](?:[1-9]|1[0-5])[）)]$/,'');"
                + "const boxes=Array.from(document.querySelectorAll('.cont-box'));"
                + "const box=boxes.find(e=>(e.textContent||'').includes('装备数：'));"
                + "if(!box)return JSON.stringify({status:'not_ready'});"
                + "const rows=Array.from(box.querySelectorAll('.ul .li'));"
                + "const rowName=e=>{const named=e.querySelector('.item-name,.name,[data-name]');"
                + "if(named)return(named.getAttribute('data-name')||named.textContent||'').trim();"
                + "const c=Array.from(e.children);if(c[1]&&(c[1].textContent||'').trim())return c[1].textContent.trim();"
                + "return c.map(x=>(x.textContent||'').trim()).find(v=>base(v)===base(target))||'';};"
                + "const observed=rows.map(rowName).filter(Boolean).slice(0,20);"
                + "const matches=rows.filter(e=>base(rowName(e))===base(target));"
                + "if(!matches.length){const refresh=Array.from(document.querySelectorAll('button,uni-button,[role=button],a,view'))"
                + ".find(e=>visible(e)&&(e.textContent||'').replace(/\\s+/g,'')==='点击刷新');"
                + "if(refresh)refresh.click();return JSON.stringify({status:'missing',observed,rows:rows.length});}"
                + "if(matches.length>1)return JSON.stringify({status:'ambiguous',count:matches.length});"
                + "const row=matches[0];row.scrollIntoView({block:'nearest'});row.click();"
                + "return JSON.stringify({status:'selected',before:matches.length});})()";
        evaluateTask(accountIndex, view, script, encoded -> {
            JSONObject result = decodeObject(encoded);
            String status = result == null ? "invalid" : result.optString("status");
            if ("missing".equals(status)) {
                JSONArray observed = result.optJSONArray("observed");
                int rowCount = result.optInt("rows", 0);
                if (loadAttempt < 5) {
                    updateState(accountIndex, itemName + "：页面暂未识别，刷新后重试（"
                            + (loadAttempt + 1) + "/5，当前读取" + rowCount + "条）");
                    postTask(accountIndex, () -> openEquipmentSellDialog(accountIndex, view,
                            items, itemIndex, itemName, manual, loadAttempt + 1), 1_500L);
                    return;
                }
                StringBuilder detail = new StringBuilder();
                if (observed != null) {
                    for (int i = 0; i < observed.length() && i < 10; i++) {
                        String name = observed.optString(i).trim();
                        if (!name.isEmpty()) {
                            if (detail.length() > 0) detail.append('、');
                            detail.append(name);
                        }
                    }
                }
                finish(accountIndex, "equipment_sell", "error",
                        itemName + "：连续刷新后仍未识别，已停止以避免整套被误跳过"
                                + (detail.length() == 0 ? "；页面未读取到装备名称"
                                : "；页面读取到：" + detail), manual);
                return;
            }
            if ("not_ready".equals(status)) {
                updateState(accountIndex, itemName + "：交易所页面已失效，正在重新进入");
                host.openHome(accountIndex);
                postTask(accountIndex, () -> navigateToEquipmentExchange(
                        accountIndex, view, items, itemIndex, true, manual, 0), 4_000L);
                return;
            }
            if ("ambiguous".equals(status)) {
                finish(accountIndex, "equipment_sell", "error",
                        itemName + "：背包出现多条同名装备，已停止以避免选错", manual);
                return;
            }
            if (!"selected".equals(status)) {
                finish(accountIndex, "equipment_sell", "error",
                        itemName + "：无法选中装备（" + status + "）", manual);
                return;
            }
            int before = result.optInt("before", 1);
            postTask(accountIndex, () -> clickEquipmentSellButton(accountIndex, view, items,
                    itemIndex, itemName, before, manual, 0), 600L);
        });
    }

    private void clickEquipmentSellButton(int accountIndex, WebView view, List<String> items,
                                          int itemIndex, String itemName, int before,
                                          boolean manual, int attempt) {
        if (stopped || !states[accountIndex].busy
                || !"equipment_sell".equals(states[accountIndex].task)) return;
        String script = "(function(){const target=" + JSONObject.quote(itemName) + ";"
                + "const visible=e=>e&&e.getClientRects().length>0;"
                + "const text=e=>(e?.textContent||'').replace(/\\s+/g,'').trim();"
                + "const label=e=>((e?.getAttribute?.('name')||e?.getAttribute?.('aria-label')||"
                + "e?.getAttribute?.('title')||text(e))).replace(/\\s+/g,'').trim();"
                + "const base=v=>(v||'').replace(/\\s+/g,'').trim().replace(/[（(][+＋](?:[1-9]|1[0-5])[）)]$/,'');"
                + "const modal=Array.from(document.querySelectorAll('.sell-modal,[role=dialog],.uni-popup__wrapper'))"
                + ".find(visible);if(modal)return JSON.stringify({status:'dialog_open'});"
                + "const boxes=Array.from(document.querySelectorAll('.cont-box')).filter(visible);"
                + "const backpack=boxes.find(e=>(e.textContent||'').includes('装备数：'));"
                + "if(!backpack)return JSON.stringify({status:'not_exchange'});"
                + "const rows=Array.from(backpack.querySelectorAll('.ul .li'));"
                + "const rowName=e=>{const named=e.querySelector('.item-name,.name,[data-name]');"
                + "if(named)return(named.getAttribute('data-name')||named.textContent||'').trim();"
                + "return Array.from(e.children).map(x=>(x.textContent||'').trim())"
                + ".find(v=>base(v)===base(target))||'';};"
                + "const matches=rows.filter(e=>base(rowName(e))===base(target));"
                + "if(matches.length!==1)return JSON.stringify({status:matches.length?'ambiguous':'missing'});"
                + "const row=matches[0];if(!row.classList.contains('active')){row.click();"
                + "return JSON.stringify({status:'reselected',name:rowName(row)});}"
                + "const market=boxes.find(e=>e!==backpack&&e.querySelector('.footer-box .d-f'));"
                + "if(!market)return JSON.stringify({status:'no_market'});"
                + "const controls=Array.from(market.querySelectorAll('.footer-box .d-f button,.footer-box .d-f uni-button,.footer-box .d-f [role=button]')).filter(visible);"
                + "let sell=controls.find(e=>['卖出','出售','上架'].includes(label(e)));"
                + "if(!sell&&controls.length===2&&label(controls[0])==='购买')sell=controls[1];"
                + "if(!sell){const labels=controls.map(label);"
                + "if(labels.some(v=>/下架/.test(v)))return JSON.stringify({status:'already_listed',controls:labels.join('|')});"
                + "return JSON.stringify({status:'no_sell',controls:labels.join('|')});}sell.click();"
                + "return JSON.stringify({status:'sell_clicked'});})()";
        evaluateTask(accountIndex, view, script, encoded -> {
            JSONObject result = decodeObject(encoded);
            String status = result == null ? "invalid" : result.optString("status");
            if ("already_listed".equals(status)) {
                acceptExistingEquipmentListing(accountIndex, view, items,
                        itemIndex, itemName, manual);
                return;
            }
            if (("no_sell".equals(status) || "no_market".equals(status)
                    || "reselected".equals(status) || "invalid".equals(status)) && attempt < 8) {
                postTask(accountIndex, () -> clickEquipmentSellButton(accountIndex, view, items,
                        itemIndex, itemName, before, manual, attempt + 1), 500L);
                return;
            }
            if ("not_exchange".equals(status)) {
                updateState(accountIndex, itemName + "：页面被刷新，正在重新进入装备交易所");
                postTask(accountIndex, () -> navigateToEquipmentExchange(
                        accountIndex, view, items, itemIndex, true, manual, 0), 800L);
                return;
            }
            if (!"sell_clicked".equals(status) && !"dialog_open".equals(status)) {
                String detail = result == null ? "" : result.optString("controls");
                finish(accountIndex, "equipment_sell", "error",
                        itemName + "：选中装备后未找到卖出按钮（" + status
                                + (detail.isBlank() ? "" : "；控件=" + detail) + "）", manual);
                return;
            }
            postTask(accountIndex, () -> fillAndConfirmEquipmentSell(accountIndex, view, items,
                    itemIndex, itemName, before, manual, 0), 800L);
        });
    }

    private void acceptExistingEquipmentListing(int accountIndex, WebView view,
                                                  List<String> items, int itemIndex,
                                                  String itemName, boolean manual) {
        RuntimeState state = states[accountIndex];
        if (stopped || !state.busy || !"equipment_sell".equals(state.task)) return;
        if (!state.equipmentBatchNames.contains(itemName)) {
            state.equipmentBatchNames.add(itemName);
            state.equipmentListedInBatch++;
            state.equipmentMarketActiveCount++;
        }
        state.equipmentBatchSeen = true;
        state.equipmentBatchEmptyChecks = 0;
        state.equipmentWaitStartedAt = System.currentTimeMillis();
        updateState(accountIndex, itemName + "：检测到已有上架记录，继续等待买方成交");
        int nextIndex = itemIndex + 1;
        boolean batchFull = state.equipmentListedInBatch >= EQUIPMENT_ACTIVE_LIMIT;
        boolean allItemsListed = nextIndex >= items.size();
        if (batchFull || allItemsListed) {
            postTask(accountIndex, () -> startBuyerAndWaitForBatchClear(
                    accountIndex, view, items, nextIndex, manual), 500L);
        } else {
            postTask(accountIndex, () -> processEquipmentItem(
                    accountIndex, view, items, nextIndex, true, manual), 350L);
        }
    }

    private void fillAndConfirmEquipmentSell(int accountIndex, WebView view, List<String> items,
                                             int itemIndex, String itemName, int before,
                                             boolean manual, int attempt) {
        if (stopped || !states[accountIndex].busy
                || !"equipment_sell".equals(states[accountIndex].task)) return;
        int price = equipmentPrice(accountIndex);
        String buyer = equipmentBuyer(accountIndex);
        String script = "(function(){const target=" + JSONObject.quote(itemName)
                + ",buyer=" + JSONObject.quote(buyer) + ",price=" + price + ";"
                + "const visible=e=>e&&e.getClientRects().length>0;"
                + "const dialogs=Array.from(document.querySelectorAll('.sell-modal,[role=dialog],.uni-popup__wrapper')).filter(visible);"
                + "const modal=dialogs.find(e=>{const title=(e.querySelector('.modal-title,.uni-popup__title')?.textContent||'').trim();"
                + "const body=(e.textContent||'').trim();return /(上架|出售|卖出)/.test(title+body)&&/(装备|拍卖)/.test(title+body);});"
                + "if(!modal)return JSON.stringify({status:'no_dialog'});"
                + "const item=modal.querySelector('.item-name,.name,[data-name]');"
                + "const name=(item?.getAttribute('data-name')||item?.textContent||'').trim();"
                + "const normalize=" + EquipmentTransferAudit.NORMALIZE_NAME_JS + ";"
                + "if(!name||normalize(name)!==normalize(target))"
                + "return JSON.stringify({status:'wrong_item',name});"
                + "const inputs=Array.from(modal.querySelectorAll('input')).filter(e=>e.type!=='hidden'&&!e.disabled);"
                + "const p=inputs.find(e=>e.type==='number')||inputs[0];"
                + "const b=inputs.find(e=>e!==p&&(e.type==='text'||/ID|买家|玩家/i.test(e.placeholder||'')))||inputs[1];"
                + "if(!p||!b)return JSON.stringify({status:'inputs_missing',count:inputs.length});"
                + "const d=Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value');"
                + "const set=(e,v)=>{d.set.call(e,String(v));e.dispatchEvent(new Event('input',{bubbles:true}));"
                + "e.dispatchEvent(new Event('change',{bubbles:true}));};set(p,price);set(b,buyer);"
                + "const confirm=Array.from(modal.querySelectorAll('button,uni-button,[role=button],view')).filter(visible)"
                + ".find(e=>['确认上架','确认出售','上架'].includes((e.textContent||'').replace(/\\s+/g,'').trim()));"
                + "if(!confirm)return JSON.stringify({status:'no_confirm'});"
                + "if(parseInt(p.value,10)!==price||b.value!==buyer)"
                + "return JSON.stringify({status:'verify_failed',pv:p.value,bv:b.value});"
                + "confirm.click();return JSON.stringify({status:'submitted'});})()";
        evaluateTask(accountIndex, view, script, encoded -> {
            JSONObject result = decodeObject(encoded);
            String status = result == null ? "invalid" : result.optString("status");
            if (!"submitted".equals(status)) {
                if (("no_dialog".equals(status) || "inputs_missing".equals(status)) && attempt < 10) {
                    postTask(accountIndex, () -> fillAndConfirmEquipmentSell(accountIndex, view,
                            items, itemIndex, itemName, before, manual, attempt + 1), 500L);
                    return;
                }
                if ("no_dialog".equals(status)
                        && recoverEquipmentListingOnce(accountIndex, view, items,
                        itemIndex, itemName, manual, "上架弹窗未及时出现")) return;
                finish(accountIndex, "equipment_sell", "error",
                        itemName + "：上架前复核失败（" + status + "）"
                                + ("wrong_item".equals(status)
                                ? "；目标：" + itemName + "；弹窗：" + result.optString("name", "未识别")
                                : ""), manual);
                return;
            }
            postTask(accountIndex, () -> verifyEquipmentSell(accountIndex, view, items,
                    itemIndex, itemName, before, manual, 0), 2_500L);
        });
    }

    private void verifyEquipmentSell(int accountIndex, WebView view, List<String> items,
                                     int itemIndex, String itemName, int before,
                                     boolean manual, int attempt) {
        if (stopped || !states[accountIndex].busy
                || !"equipment_sell".equals(states[accountIndex].task)) return;
        String script = "(function(){const target=" + JSONObject.quote(itemName) + ";"
                + "const base=v=>(v||'').replace(/\\s+/g,'').trim().replace(/[（(][+＋](?:[1-9]|1[0-5])[）)]$/,'');"
                + "const modal=Array.from(document.querySelectorAll('.sell-modal')).find(e=>e.getClientRects().length>0);"
                + "const box=Array.from(document.querySelectorAll('.cont-box'))"
                + ".find(e=>(e.textContent||'').includes('装备数：'));"
                + "const count=box?Array.from(box.querySelectorAll('.ul .li')).filter(e=>{"
                + "const c=Array.from(e.children);return c.length>=2&&base(c[1].textContent)===base(target);}).length:-1;"
                + "const market=Array.from(document.querySelectorAll('.cont-box'))"
                + ".find(e=>(e.textContent||'').includes('价格(金币)'));"
                + "const listed=market?Array.from(market.querySelectorAll('.ul .li')).some(e=>{"
                + "const cells=Array.from(e.children).map(x=>(x.textContent||'').trim());"
                + "return cells.some(v=>base(v)===base(target));}):false;"
                + "if(!listed&&count>=before){const refresh=Array.from(document.querySelectorAll('button,uni-button,[role=button],a,view'))"
                + ".find(e=>e.getClientRects().length>0&&(e.textContent||'').replace(/\\s+/g,'')==='点击刷新');"
                + "if(refresh)refresh.click();}return JSON.stringify({modal:!!modal,count,listed});})()";
        evaluateTask(accountIndex, view, script, encoded -> {
            JSONObject result = decodeObject(encoded);
            boolean done = result != null && !result.optBoolean("modal", true)
                    && (result.optInt("count", before) < before
                    || result.optBoolean("listed", false));
            if (!done && attempt < 4) {
                postTask(accountIndex, () -> verifyEquipmentSell(accountIndex, view, items,
                        itemIndex, itemName, before, manual, attempt + 1), 1_500L);
                return;
            }
            if (!done) {
                if (recoverEquipmentListingOnce(accountIndex, view, items,
                        itemIndex, itemName, manual, "背包数量未及时刷新")) return;
                finish(accountIndex, "equipment_sell", "error",
                        itemName + "：未检测到背包数量变化，请检查五件上架限制", manual);
                return;
            }
            updateState(accountIndex, itemName + "：已指定买家上架");
            RuntimeState state = states[accountIndex];
            state.equipmentListingRecoveryAttempts.remove(itemName);
            state.equipmentListedInBatch++;
            state.equipmentMarketActiveCount++;
            state.equipmentBatchNames.add(itemName);
            int nextIndex = itemIndex + 1;
            boolean batchFull = state.equipmentListedInBatch >= EQUIPMENT_ACTIVE_LIMIT;
            boolean allItemsListed = nextIndex >= items.size();
            if (batchFull || allItemsListed) {
                state.equipmentBatchSeen = false;
                state.equipmentBatchEmptyChecks = 0;
                state.equipmentWaitStartedAt = System.currentTimeMillis();
                if (!state.equipmentBuyerTriggered) {
                    updateState(accountIndex, "首批" + state.equipmentListedInBatch
                            + "件已上架，20秒后自动启动同设备买方账号");
                    postTask(accountIndex, () -> startBuyerAndWaitForBatchClear(
                            accountIndex, view, items, nextIndex, manual),
                            EQUIPMENT_BUYER_START_DELAY_MS);
                } else {
                    updateState(accountIndex, allItemsListed
                            ? "最后一批已上架，等待买方购买完成"
                            : "本批5件已上架，等待买方购买完成");
                    if (state.linkedEquipmentAccount >= 0) {
                        host.activateAccount(state.linkedEquipmentAccount);
                    }
                    postTask(accountIndex, () -> waitForEquipmentBatchClear(
                            accountIndex, view, items, nextIndex, manual), 3_000L);
                }
            } else {
                postTask(accountIndex, () -> processEquipmentItem(
                        accountIndex, view, items, nextIndex, true, manual), 700L);
            }
        });
    }

    private boolean recoverEquipmentListingOnce(int accountIndex, WebView view,
                                                  List<String> items, int itemIndex,
                                                  String itemName, boolean manual,
                                                  String reason) {
        RuntimeState state = states[accountIndex];
        int recoveryAttempt = state.equipmentListingRecoveryAttempts.getOrDefault(itemName, 0);
        if (recoveryAttempt >= 3) return false;
        state.equipmentListingRecoveryAttempts.put(itemName, recoveryAttempt + 1);
        updateState(accountIndex, itemName + "：" + reason + "，正在重进交易所复核上架记录（"
                + (recoveryAttempt + 1) + "/3）");
        postTask(accountIndex, () -> navigateToEquipmentExchange(
                accountIndex, view, items, itemIndex, true, manual, 0), 1_000L);
        return true;
    }

    private void startBuyerAndWaitForBatchClear(int sellerAccountIndex, WebView sellerView,
                                                 List<String> items, int nextIndex,
                                                 boolean manual) {
        RuntimeState sellerState = states[sellerAccountIndex];
        if (stopped || !sellerState.busy || !"equipment_sell".equals(sellerState.task)) {
            return;
        }
        tryStartEquipmentBuyer(sellerAccountIndex, items);
        waitForEquipmentBatchClear(
                sellerAccountIndex, sellerView, items, nextIndex, manual);
    }

    private boolean tryStartEquipmentBuyer(int sellerAccountIndex, List<String> items) {
        RuntimeState sellerState = states[sellerAccountIndex];
        if (sellerState.equipmentBuyerTriggered) return true;
        String buyerLabel = equipmentBuyer(sellerAccountIndex);
        int buyerAccountIndex = host.findOpenedAccountByLabel(
                buyerLabel, sellerAccountIndex);
        if (buyerAccountIndex >= 0) {
            RuntimeState buyerState = states[buyerAccountIndex];
            if (!buyerState.busy) {
                preferences.edit()
                        .putString(PREF_EQUIPMENT_ITEMS + buyerAccountIndex,
                                String.join(",", items))
                        .putInt(PREF_EQUIPMENT_PRICE + buyerAccountIndex,
                                equipmentPrice(sellerAccountIndex))
                        .apply();
                sellerState.equipmentBuyerTriggered = true;
                sellerState.linkedEquipmentAccount = buyerAccountIndex;
                buyerState.linkedEquipmentAccount = sellerAccountIndex;
                updateState(sellerAccountIndex, "已启动买方账号“" + buyerLabel
                        + "”购买装备，卖方正在刷新交易所");
                host.activateAccount(buyerAccountIndex);
                runEquipmentTransfer(buyerAccountIndex, false, false);
                return true;
            } else {
                updateState(sellerAccountIndex, "买方账号“" + buyerLabel
                        + "”正在执行其他脚本；下次刷新时重试");
            }
        } else {
            updateState(sellerAccountIndex, "买方不在本设备，卖方将留在装备交易所定时刷新成交状态");
        }
        return false;
    }

    private void waitForEquipmentBatchClear(int accountIndex, WebView view, List<String> items,
                                            int nextIndex, boolean manual) {
        RuntimeState state = states[accountIndex];
        if (stopped || !state.busy || !"equipment_sell".equals(state.task)) return;
        if (System.currentTimeMillis() - state.equipmentWaitStartedAt
                > EQUIPMENT_WAIT_TIMEOUT_MS) {
            finish(accountIndex, "equipment_sell", "error",
                    "等待前5件装备成交超时，已保留后续装备", manual);
            return;
        }
        if (!state.equipmentBuyerTriggered) {
            tryStartEquipmentBuyer(accountIndex, items);
        }
        int price = equipmentPrice(accountIndex);
        String names = new JSONArray(state.equipmentBatchNames).toString();
        String script = "(function(){const names=new Set(" + names + "),price=" + price + ";"
                + "const visible=e=>e&&e.getClientRects().length>0;"
                + "const base=v=>(v||'').replace(/\\s+/g,'').trim().replace(/[（(][+＋](?:[1-9]|1[0-5])[）)]$/,'');"
                + "const wanted=new Set(Array.from(names).map(base));"
                + "const box=Array.from(document.querySelectorAll('.cont-box'))"
                + ".find(e=>visible(e)&&(e.textContent||'').includes('价格(金币)'));"
                + "if(!box)return JSON.stringify({status:'not_ready'});"
                + "const rows=Array.from(box.querySelectorAll('.ul .li'));let count=0;"
                + "for(const row of rows){const cells=Array.from(row.children).map(e=>(e.textContent||'').trim());"
                + "const n=cells.find(v=>wanted.has(base(v)))||'';"
                + "const priced=cells.some(v=>parseInt(v.replace(/[^0-9]/g,''),10)===price);"
                + "if(n&&priced)count++;}"
                + "const refresh=Array.from(document.querySelectorAll('button,uni-button,[role=button],a,view'))"
                + ".find(e=>visible(e)&&(e.textContent||'').replace(/\\s+/g,'')==='点击刷新');"
                + "if(refresh)refresh.click();return JSON.stringify({status:'ok',count});})()";
        evaluateTask(accountIndex, view, script, encoded -> {
            JSONObject result = decodeObject(encoded);
            if (result == null || !"ok".equals(result.optString("status"))) {
                updateState(accountIndex, "卖方已离开装备交易所，正在自动返回并刷新成交状态");
                host.activateAccount(accountIndex);
                postTask(accountIndex, () -> navigateToEquipmentExchangeForBatchWait(
                        accountIndex, view, items, nextIndex, manual, 0), 500L);
                return;
            }
            int count = result.optInt("count", 0);
            if (count > 0) {
                state.equipmentBatchSeen = true;
                state.equipmentBatchEmptyChecks = 0;
                updateState(accountIndex, "前5件剩余" + count + "件待买方购买");
            } else {
                state.equipmentBatchEmptyChecks++;
            }
            if (count == 0
                    && (state.equipmentBatchSeen || state.equipmentBatchEmptyChecks >= 3)) {
                state.equipmentListedInBatch = 0;
                state.equipmentMarketActiveCount = 0;
                state.equipmentBatchNames.clear();
                state.equipmentBatchSeen = false;
                state.equipmentBatchEmptyChecks = 0;
                updateState(accountIndex, "前5件已确认成交，开始上架后续装备");
                postTask(accountIndex, () -> navigateToEquipmentExchange(
                        accountIndex, view, items, nextIndex, true, manual, 0), 1_000L);
                return;
            }
            postTask(accountIndex, () -> waitForEquipmentBatchClear(
                    accountIndex, view, items, nextIndex, manual), EQUIPMENT_WAIT_INTERVAL_MS);
        });
    }

    private void navigateToEquipmentExchangeForBatchWait(int accountIndex, WebView view,
                                                           List<String> items, int nextIndex,
                                                           boolean manual, int attempt) {
        RuntimeState state = states[accountIndex];
        if (stopped || !state.busy || !"equipment_sell".equals(state.task)) return;
        String script = "(function(){const visible=e=>e&&e.getClientRects().length>0;"
                + "const clean=e=>(e?.textContent||'').replace(/\\s+/g,'');"
                + orientationRecoveryScript(accountIndex)
                + "const box=Array.from(document.querySelectorAll('.cont-box'))"
                + ".find(e=>visible(e)&&(e.textContent||'').includes('价格(金币)'));"
                + "if(box)return 'ready';"
                + robustNavigationScript("装备交易所", "exchange_clicked")
                + "return 'missing';})()";
        evaluateTask(accountIndex, view, script, encoded -> {
            String result = decodeString(encoded);
            if ("ready".equals(result)) {
                updateState(accountIndex, "已自动返回装备交易所，继续刷新成交状态");
                postTask(accountIndex, () -> waitForEquipmentBatchClear(
                        accountIndex, view, items, nextIndex, manual), 500L);
            } else if ((result.endsWith("_clicked")
                    || "orientation_clicked".equals(result)
                    || "orientation_waiting".equals(result))
                    && attempt < MANUAL_RECOVERY_ATTEMPTS) {
                states[accountIndex].orientationRecoveryClicked =
                        result.startsWith("orientation_");
                postTask(accountIndex, () -> navigateToEquipmentExchangeForBatchWait(
                        accountIndex, view, items, nextIndex, manual, attempt + 1), 1_500L);
            } else if (attempt == 0) {
                host.openHome(accountIndex);
                postTask(accountIndex, () -> navigateToEquipmentExchangeForBatchWait(
                        accountIndex, view, items, nextIndex, manual, 1), 4_000L);
            } else {
                finish(accountIndex, "equipment_sell", "error",
                        "卖方无法自动返回装备交易所，后续装备仍保留在背包", manual);
            }
        });
    }

    private void openEquipmentBuyDialog(int accountIndex, WebView view, List<String> items,
                                        int itemIndex, String itemName, boolean manual,
                                        int missingAttempt) {
        int price = equipmentPrice(accountIndex);
        String script = "(function(){const target=" + JSONObject.quote(itemName)
                + ",price=" + price + ";const visible=e=>e&&e.getClientRects().length>0;"
                + "const base=v=>(v||'').replace(/\\s+/g,'').trim().replace(/[（(][+＋](?:[1-9]|1[0-5])[）)]$/,'');"
                + "const box=Array.from(document.querySelectorAll('.cont-box'))"
                + ".find(e=>(e.textContent||'').includes('价格(金币)'));"
                + "if(!box)return JSON.stringify({status:'not_ready'});"
                + "const backpack=Array.from(document.querySelectorAll('.cont-box'))"
                + ".find(e=>(e.textContent||'').includes('装备数：'));"
                + "const owned=backpack?Array.from(backpack.querySelectorAll('.ul .li')).some(e=>{"
                + "const c=Array.from(e.children);return c.length>=2&&base(c[1].textContent)===base(target);}):false;"
                + "const rows=Array.from(box.querySelectorAll('.ul .li'));"
                + "const matches=rows.filter(e=>{const c=Array.from(e.children);if(c.length<3)return false;"
                + "const n=(c[1].textContent||'').trim();const p=parseInt((c[2].textContent||'').replace(/[^0-9]/g,''),10);"
                + "return base(n)===base(target)&&p===price;});"
                + "if(!matches.length&&owned)return JSON.stringify({status:'owned'});"
                + "if(!matches.length){const refresh=Array.from(document.querySelectorAll('button,uni-button,[role=button],a,view'))"
                + ".find(e=>visible(e)&&(e.textContent||'').replace(/\\s+/g,'')==='点击刷新');"
                + "if(refresh)refresh.click();return JSON.stringify({status:'missing'});}"
                + "if(matches.length>1)return JSON.stringify({status:'ambiguous',count:matches.length});"
                + "matches[0].scrollIntoView({block:'nearest'});matches[0].click();"
                + "const buy=Array.from(box.querySelectorAll('button,uni-button,[role=button]'))"
                + ".find(e=>visible(e)&&(e.textContent||'').trim()==='购买')"
                + "||Array.from(document.querySelectorAll('button,uni-button,[role=button]'))"
                + ".find(e=>visible(e)&&(e.textContent||'').trim()==='购买');"
                + "if(!buy)return JSON.stringify({status:'no_buy'});buy.click();"
                + "return JSON.stringify({status:'dialog',before:matches.length});})()";
        evaluateTask(accountIndex, view, script, encoded -> {
            JSONObject result = decodeObject(encoded);
            String status = result == null ? "invalid" : result.optString("status");
            if ("owned".equals(status)) {
                states[accountIndex].equipmentPurchasedNames.add(itemName);
                updateState(accountIndex, itemName + "：背包已拥有，跳过重复购买");
                postTask(accountIndex, () -> processEquipmentItem(
                        accountIndex, view, items, itemIndex + 1, false, manual), 350L);
                return;
            }
            if ("not_ready".equals(status)) {
                updateState(accountIndex, itemName + "：正在重新进入装备交易所");
                host.openHome(accountIndex);
                postTask(accountIndex, () -> navigateToEquipmentExchange(
                        accountIndex, view, items, itemIndex, false, manual, 0), 4_000L);
                return;
            }
            if ("missing".equals(status)) {
                RuntimeState state = states[accountIndex];
                if (missingAttempt >= 18) {
                    state.equipmentSkippedNames.add(itemName);
                    updateState(accountIndex, itemName + "：连续刷新仍未找到，已跳过并继续检查下一件");
                    postTask(accountIndex, () -> processEquipmentItem(
                            accountIndex, view, items, itemIndex + 1, false, manual), 350L);
                    return;
                }
                updateState(accountIndex, itemName + "：等待卖方上架（"
                        + (missingAttempt + 1) + "/18）");
                postTask(accountIndex, () -> openEquipmentBuyDialog(
                        accountIndex, view, items, itemIndex, itemName, manual,
                        missingAttempt + 1),
                        EQUIPMENT_WAIT_INTERVAL_MS);
                return;
            }
            if ("ambiguous".equals(status)) {
                finish(accountIndex, "equipment_buy", "error",
                        itemName + "：出现多条同名同价记录，已停止以避免误买", manual);
                return;
            }
            if (!"dialog".equals(status)) {
                finish(accountIndex, "equipment_buy", "error",
                        itemName + "：无法打开购买弹窗（" + status + "）", manual);
                return;
            }
            postTask(accountIndex, () -> confirmEquipmentBuy(accountIndex, view, items,
                    itemIndex, itemName, manual, 0), 700L);
        });
    }

    private void confirmEquipmentBuy(int accountIndex, WebView view, List<String> items,
                                     int itemIndex, String itemName, boolean manual, int attempt) {
        if (stopped || !states[accountIndex].busy) return;
        int price = equipmentPrice(accountIndex);
        String script = "(function(){const target=" + JSONObject.quote(itemName)
                + ",price=" + price + ";const base=v=>(v||'').replace(/\\s+/g,'').trim().replace(/[（(][+＋](?:[1-9]|1[0-5])[）)]$/,'');"
                + "const modal=Array.from(document.querySelectorAll('.sell-modal'))"
                + ".find(e=>e.getClientRects().length>0"
                + "&&(e.querySelector('.modal-title')?.textContent||'').trim()==='购买装备确认');"
                + "if(!modal)return JSON.stringify({status:'no_dialog'});"
                + "const name=(modal.querySelector('.item-name')?.textContent||'').trim();"
                + "const actual=parseInt((modal.querySelector('.pre')?.textContent||'').replace(/[^0-9]/g,''),10);"
                + "if(base(name)!==base(target)||actual!==price)return JSON.stringify({status:'verify_failed',name,actual});"
                + "const confirm=Array.from(modal.querySelectorAll('button,uni-button,[role=button]'))"
                + ".find(e=>(e.textContent||'').trim()==='确认购买');"
                + "if(!confirm)return JSON.stringify({status:'no_confirm'});confirm.click();"
                + "return JSON.stringify({status:'submitted'});})()";
        evaluateTask(accountIndex, view, script, encoded -> {
            JSONObject result = decodeObject(encoded);
            String status = result == null ? "invalid" : result.optString("status");
            if (!"submitted".equals(status)) {
                if ("no_dialog".equals(status) && attempt < 4) {
                    postTask(accountIndex, () -> confirmEquipmentBuy(accountIndex, view, items,
                            itemIndex, itemName, manual, attempt + 1), 500L);
                    return;
                }
                finish(accountIndex, "equipment_buy", "error",
                        itemName + "：购买前复核失败（" + status + "）", manual);
                return;
            }
            updateState(accountIndex, itemName + "：已提交购买");
            postTask(accountIndex, () -> verifyEquipmentBuy(accountIndex, view, items,
                    itemIndex, itemName, manual, 0), 2_000L);
        });
    }

    private void verifyEquipmentBuy(int accountIndex, WebView view, List<String> items,
                                    int itemIndex, String itemName, boolean manual, int attempt) {
        String script = "(function(){const m=Array.from(document.querySelectorAll('.sell-modal'))"
                + ".find(e=>e.getClientRects().length>0"
                + "&&(e.querySelector('.modal-title')?.textContent||'').trim()==='购买装备确认');"
                + "return m?'open':'closed';})()";
        evaluateTask(accountIndex, view, script, encoded -> {
            if (!"closed".equals(decodeString(encoded)) && attempt < 4) {
                postTask(accountIndex, () -> verifyEquipmentBuy(accountIndex, view, items,
                        itemIndex, itemName, manual, attempt + 1), 1_500L);
                return;
            }
            if (!"closed".equals(decodeString(encoded))) {
                finish(accountIndex, "equipment_buy", "error",
                        itemName + "：购买弹窗未关闭，请手动检查", manual);
                return;
            }
            states[accountIndex].equipmentPurchasedNames.add(itemName);
            states[accountIndex].equipmentWaitStartedAt = System.currentTimeMillis();
            RuntimeState buyerState = states[accountIndex];
            int purchased = buyerState.equipmentPurchasedNames.size();
            if (purchased > 0 && purchased < items.size() && purchased % EQUIPMENT_ACTIVE_LIMIT == 0
                    && buyerState.linkedEquipmentAccount >= 0
                    && buyerState.equipmentBatchSignalCount != purchased) {
                buyerState.equipmentBatchSignalCount = purchased;
                updateState(accountIndex, "前" + purchased + "件已购买，自动切换卖方继续上架");
                host.activateAccount(buyerState.linkedEquipmentAccount);
            } else if (purchased >= items.size()
                    && buyerState.linkedEquipmentAccount >= 0) {
                updateState(accountIndex, "目标装备已全部购买，自动切换卖方确认末批成交");
                host.activateAccount(buyerState.linkedEquipmentAccount);
            }
            postTask(accountIndex, () -> processEquipmentItem(
                    accountIndex, view, items, itemIndex + 1, false, manual), 700L);
        });
    }

    private void runAutoAuction(int accountIndex, boolean manual) {
        RuntimeState state = states[accountIndex];
        if (state.busy) {
            if (manual) host.showMessage(accountName(accountIndex) + "脚本正在执行");
            return;
        }
        List<String> items = parseAuctionItems(auctionItemsText(accountIndex));
        if (items.isEmpty()) {
            finish(accountIndex, "auction", "error", "拍卖道具列表为空", manual);
            return;
        }
        if (auctionBuyer(accountIndex).isBlank()) {
            finish(accountIndex, "auction", "error", "请先填写指定买家", manual);
            return;
        }
        state.epoch.advance();
        state.busy = true;
        state.task = "auction";
        state.status = "running";
        state.lastMessage = "正在打开道具交易所";
        state.startedAt = System.currentTimeMillis();
        state.updatedAt = state.startedAt;
        state.orientationRecoveryClicked = false;
        state.auctionListedCount = 0;
        state.manualRun = manual;
        host.onAutomationChanged();
        WebView view;
        try {
            view = host.requireWebView(accountIndex);
        } catch (RuntimeException error) {
            finish(accountIndex, "auction", "error", "账号页面未就绪", manual);
            return;
        }
        host.prepareAutomation(accountIndex, true);
        postTask(accountIndex, () -> navigateToAuction(
                accountIndex, view, items, manual, 0), 1_800L);
    }

    private void navigateToAuction(int accountIndex, WebView view, List<String> items,
                                   boolean manual, int attempt) {
        String script = "(function(){"
                + "const visible=e=>e&&e.getClientRects().length>0;"
                + "const clean=e=>(e?.textContent||'').replace(/\\s+/g,'');"
                + orientationRecoveryScript(accountIndex)
                + "const text=(document.body?.innerText||'').replace(/\\s+/g,'');"
                + "const hasBackpack=Array.from(document.querySelectorAll('.cont-box'))"
                + ".some(e=>visible(e)&&/背包道具数/.test(e.textContent||''));"
                + "const auctionTab=document.querySelector('[name=\"道具拍卖\"],.nav-box .btn1');"
                + "if(hasBackpack&&visible(auctionTab))return 'ready';"
                + robustNavigationScript("道具交易所", "auction_clicked")
                + "return 'missing';})()";
        evaluateTask(accountIndex, view, script, encoded -> {
            String result = decodeString(encoded);
            if ("ready".equals(result)) {
                postTask(accountIndex, () -> processAuctionItem(
                        accountIndex, view, items, 0, manual), 400L);
            } else if ("orientation_clicked".equals(result)
                    || "orientation_waiting".equals(result)) {
                states[accountIndex].orientationRecoveryClicked = true;
                host.prepareAutomation(accountIndex, true);
                if (attempt < MANUAL_RECOVERY_ATTEMPTS) {
                    updateState(accountIndex, "正在等待桌面横屏画面稳定");
                    postTask(accountIndex, () -> navigateToAuction(
                            accountIndex, view, items, manual, attempt + 1), 1_500L);
                } else {
                    finish(accountIndex, "auction", "error",
                            "横屏提示30秒后仍未恢复，已暂停等待手动介入", manual);
                }
            } else if (result.endsWith("_clicked") && attempt < MANUAL_RECOVERY_ATTEMPTS) {
                long delay = "auction_clicked".equals(result) ? 3_000L : 1_500L;
                postTask(accountIndex, () -> navigateToAuction(
                        accountIndex, view, items, manual, attempt + 1), delay);
            } else if (attempt == 0) {
                host.openHome(accountIndex);
                postTask(accountIndex, () -> navigateToAuction(
                        accountIndex, view, items, manual, 1), 4_000L);
            } else {
                finish(accountIndex, "auction", "error",
                        "未找到“中心城镇 → 道具交易所”入口", manual);
            }
        });
    }

    private void processAuctionItem(int accountIndex, WebView view, List<String> items,
                                    int itemIndex, boolean manual) {
        if (stopped || !states[accountIndex].busy) return;
        if (states[accountIndex].auctionListedCount >= EQUIPMENT_ACTIVE_LIMIT) {
            preferences.edit().putLong(PREF_SELL_LAST + accountIndex,
                    System.currentTimeMillis()).apply();
            completeAuctionAndReturn(accountIndex, manual,
                    "已达到5条道具拍卖上限");
            return;
        }
        if (itemIndex >= items.size()) {
            preferences.edit().putLong(PREF_SELL_LAST + accountIndex,
                    System.currentTimeMillis()).apply();
            int reserveCount = auctionReserveCount(accountIndex);
            String completed = states[accountIndex].auctionListedCount == 0
                    ? "组合道具数量均未超过保留数量" + reserveCount + "，已跳过道具拍卖"
                    : "拍卖检查完成，已上架"
                    + states[accountIndex].auctionListedCount + "条";
            completeAuctionAndReturn(accountIndex, manual, completed);
            return;
        }
        String itemName = items.get(itemIndex);
        int reserveCount = auctionReserveCount(accountIndex);
        updateState(accountIndex, "正在检查 " + itemName);
        String script = "(function(){"
                + "const target=" + JSONObject.quote(itemName) + ",reserve=" + reserveCount + ";"
                + "const visible=e=>e&&e.getClientRects().length>0;"
                + "const boxes=Array.from(document.querySelectorAll('.cont-box'));"
                + "const box=boxes.find(e=>/\u80cc\u5305\u9053\u5177\u6570/.test(e.textContent||''));"
                + "if(!box)return JSON.stringify({status:'not_ready'});"
                + "const rows=Array.from(box.querySelectorAll('.ul .li'));"
                + "const row=rows.find(e=>{const c=Array.from(e.children);"
                + "return c.length>=4&&(c[1].textContent||'').trim()===target;});"
                + "if(!row)return JSON.stringify({status:'missing'});"
                + "const cells=Array.from(row.children).map(e=>(e.textContent||'').trim());"
                + "const count=parseInt((cells[3]||'').replace(/[^0-9-]/g,''),10);"
                + "if(!Number.isFinite(count))return JSON.stringify({status:'bad_count'});"
                + "if(count<=reserve)return JSON.stringify({status:'kept',count,reserve});"
                + "row.scrollIntoView({block:'nearest'});row.click();"
                + "const sell=Array.from(document.querySelectorAll('button,uni-button,[role=button]'))"
                + ".find(e=>(e.textContent||'').trim()==='\u5356\u51fa');"
                + "if(!sell)return JSON.stringify({status:'no_sell'});"
                + "sell.click();return JSON.stringify({status:'dialog',count,quantity:count-reserve});})()";
        evaluateTask(accountIndex, view, script, encoded -> {
            JSONObject result = decodeObject(encoded);
            String status = result == null ? "invalid" : result.optString("status");
            if ("kept".equals(status) || "missing".equals(status)) {
                String detail = "kept".equals(status) ? "已按设置保留" + reserveCount + "个" : "背包无此道具";
                updateState(accountIndex, itemName + "：" + detail);
                postTask(accountIndex, () -> processAuctionItem(
                        accountIndex, view, items, itemIndex + 1, manual), 350L);
                return;
            }
            if (!"dialog".equals(status)) {
                finish(accountIndex, "auction", "error",
                        itemName + "：页面结构不匹配，未提交", manual);
                return;
            }
            int quantity = result.optInt("quantity", 0);
            postTask(accountIndex, () -> fillAndConfirmSell(accountIndex, view, items,
                    itemIndex, itemName, quantity, manual, 0), 900L);
        });
    }

    private void completeAuctionAndReturn(int accountIndex, boolean manual,
                                          String completedMessage) {
        if (manual) {
            requestTempleConfirmation(accountIndex, completedMessage, true);
        } else {
            restoreAfkAndRunTemple(accountIndex, false, completedMessage);
        }
    }

    private void fillAndConfirmSell(int accountIndex, WebView view, List<String> items,
                                    int itemIndex, String itemName, int quantity,
                                    boolean manual, int attempt) {
        if (stopped || !states[accountIndex].busy) return;
        String buyer = auctionBuyer(accountIndex);
        int configuredPrice = auctionPrice(accountIndex);
        String script = "(function(){"
                + "const target=" + JSONObject.quote(itemName) + ",buyer="
                + JSONObject.quote(buyer) + ",qty=" + quantity
                + ",configuredPrice=" + configuredPrice + ";"
                + "const modal=Array.from(document.querySelectorAll('.sell-modal'))"
                + ".find(e=>e.getClientRects().length>0"
                + "&&(e.querySelector('.modal-title')?.textContent||'').trim()==='上架拍卖');"
                + "if(!modal)return JSON.stringify({status:'no_dialog'});"
                + "const name=(modal.querySelector('.item-name')?.textContent||'').trim();"
                + "if(name!==target)return JSON.stringify({status:'wrong_item',name});"
                + "const inputs=Array.from(modal.querySelectorAll('input,textarea,[contenteditable=true]'))"
                + ".filter(e=>e.type!=='hidden'&&!e.disabled);"
                + "const attr=e=>{let p=e.parentElement,s='';for(let i=0;p&&i<3;i++,p=p.parentElement)"
                + "s+=' '+(p.textContent||'');return `${e.name||''} ${e.id||''} ${e.placeholder||''} ${s}`;};"
                + "const q=inputs.find(e=>/数量|quantity/i.test(attr(e)))"
                + "||inputs.find(e=>e.type==='number')||inputs[0];"
                + "const p=inputs.find(e=>/单价|price/i.test(attr(e))&&e!==q);"
                + "const b=inputs.find(e=>/指定买家|买家|玩家|buyer|target/i.test(attr(e)))"
                + "||inputs.find(e=>e!==q&&e!==p&&(e.type==='text'||e.tagName==='TEXTAREA'))"
                + "||inputs.find(e=>e!==q&&e!==p);"
                + "if(!q||!b)return JSON.stringify({status:'inputs_missing',count:inputs.length});"
                + "const set=(e,v)=>{if(e.isContentEditable)e.textContent=String(v);else{"
                + "const proto=e.tagName==='TEXTAREA'?HTMLTextAreaElement.prototype:HTMLInputElement.prototype;"
                + "const d=Object.getOwnPropertyDescriptor(proto,'value');d.set.call(e,String(v));}"
                + "e.dispatchEvent(new Event('input',{bubbles:true}));"
                + "e.dispatchEvent(new Event('change',{bubbles:true}));};"
                + "const get=e=>e.isContentEditable?e.textContent:e.value;"
                + "if(!p)return JSON.stringify({status:'price_missing'});"
                + "set(q,qty);set(p,configuredPrice);set(b,buyer);"
                + "const confirm=Array.from(modal.querySelectorAll('button,uni-button,[role=button]'))"
                + ".find(e=>(e.textContent||'').trim()==='\u786e\u8ba4\u4e0a\u67b6');"
                + "if(!confirm)return JSON.stringify({status:'no_confirm'});"
                + "if(parseInt(get(q),10)!==qty||parseInt(get(p),10)!==configuredPrice||get(b)!==buyer)"
                + "return JSON.stringify({status:'verify_failed'});"
                + "confirm.click();return JSON.stringify({status:'submitted',price:configuredPrice});})()";
        evaluateTask(accountIndex, view, script, encoded -> {
            JSONObject result = decodeObject(encoded);
            if (result == null || !"submitted".equals(result.optString("status"))) {
                String reason = result == null ? "未知错误" : result.optString("status");
                if (("no_dialog".equals(reason) || "inputs_missing".equals(reason))
                        && attempt < 4) {
                    postTask(accountIndex, () -> fillAndConfirmSell(accountIndex, view, items,
                            itemIndex, itemName, quantity, manual, attempt + 1), 600L);
                    return;
                }
                finish(accountIndex, "auction", "error",
                        itemName + "：提交前复核失败（" + reason + "）", manual);
                return;
            }
            updateState(accountIndex, String.format(Locale.ROOT,
                    "%s：已按%d金币提交%d个，保留%d个",
                    itemName, configuredPrice, quantity, auctionReserveCount(accountIndex)));
            states[accountIndex].auctionListedCount++;
            postTask(accountIndex, () -> verifySellAndContinue(accountIndex, view, items,
                    itemIndex, itemName, manual, 0), 3_000L);
        });
    }

    private void verifySellAndContinue(int accountIndex, WebView view, List<String> items,
                                       int itemIndex, String itemName, boolean manual,
                                       int attempt) {
        String script = "(function(){const m=Array.from(document.querySelectorAll('.sell-modal'))"
                + ".find(e=>e.getClientRects().length>0"
                + "&&(e.querySelector('.modal-title')?.textContent||'').trim()==='上架拍卖');"
                + "return m?'open':'closed';})()";
        evaluateTask(accountIndex, view, script, encoded -> {
            if (!"closed".equals(decodeString(encoded))) {
                if (attempt < 4) {
                    postTask(accountIndex, () -> verifySellAndContinue(accountIndex, view, items,
                            itemIndex, itemName, manual, attempt + 1), 2_000L);
                    return;
                }
                finish(accountIndex, "auction", "error",
                        itemName + "：上架对话框未关闭，请手动检查", manual);
                return;
            }
            postTask(accountIndex, () -> processAuctionItem(
                    accountIndex, view, items, itemIndex + 1, manual), 1_000L);
        });
    }

    private void runAuctionBuy(int accountIndex, boolean manual) {
        RuntimeState state = states[accountIndex];
        if (state.busy) {
            if (manual) host.showMessage(accountName(accountIndex) + "脚本正在执行");
            return;
        }
        List<String> items = parseAuctionItems(auctionItemsText(accountIndex));
        if (items.isEmpty()) {
            finish(accountIndex, "auction_buy", "error", "拍卖道具列表为空", manual);
            return;
        }
        state.epoch.advance();
        state.busy = true;
        state.task = "auction_buy";
        state.status = "running";
        state.lastMessage = "正在打开道具交易所购买";
        state.startedAt = System.currentTimeMillis();
        state.updatedAt = state.startedAt;
        state.orientationRecoveryClicked = false;
        state.auctionPurchasedCount = 0;
        state.manualRun = manual;
        host.onAutomationChanged();
        WebView view;
        try {
            view = host.requireWebView(accountIndex);
        } catch (RuntimeException error) {
            finish(accountIndex, "auction_buy", "error", "账号页面未就绪", manual);
            return;
        }
        host.prepareAutomation(accountIndex, true);
        postTask(accountIndex, () -> navigateToAuctionBuy(
                accountIndex, view, items, manual, 0), 1_800L);
    }

    private void navigateToAuctionBuy(int accountIndex, WebView view, List<String> items,
                                      boolean manual, int attempt) {
        String script = "(function(){const visible=e=>e&&e.getClientRects().length>0;"
                + "const clean=e=>(e?.textContent||'').replace(/\\s+/g,'');"
                + orientationRecoveryScript(accountIndex)
                + "const boxes=Array.from(document.querySelectorAll('.cont-box')).filter(visible);"
                + "const market=boxes.some(e=>(e.textContent||'').includes('价格(金币)'));"
                + "const auctionTab=document.querySelector('[name=\"道具拍卖\"],.nav-box .btn1');"
                + "if(market&&visible(auctionTab))return 'ready';"
                + robustNavigationScript("道具交易所", "auction_clicked")
                + "return 'missing';})()";
        evaluateTask(accountIndex, view, script, encoded -> {
            String result = decodeString(encoded);
            if ("ready".equals(result)) {
                postTask(accountIndex, () -> processAuctionBuyItem(
                        accountIndex, view, items, 0, manual), 400L);
            } else if ("orientation_clicked".equals(result)
                    || "orientation_waiting".equals(result)) {
                states[accountIndex].orientationRecoveryClicked = true;
                host.prepareAutomation(accountIndex, true);
                if (attempt < MANUAL_RECOVERY_ATTEMPTS) {
                    updateState(accountIndex, "正在等待桌面横屏画面稳定");
                    postTask(accountIndex, () -> navigateToAuctionBuy(
                            accountIndex, view, items, manual, attempt + 1), 1_500L);
                } else {
                    finish(accountIndex, "auction_buy", "error",
                            "横屏提示30秒后仍未恢复，已暂停等待手动介入", manual);
                }
            } else if (result.endsWith("_clicked") && attempt < MANUAL_RECOVERY_ATTEMPTS) {
                postTask(accountIndex, () -> navigateToAuctionBuy(
                        accountIndex, view, items, manual, attempt + 1), 2_000L);
            } else if (attempt == 0) {
                host.openHome(accountIndex);
                postTask(accountIndex, () -> navigateToAuctionBuy(
                        accountIndex, view, items, manual, 1), 4_000L);
            } else {
                finish(accountIndex, "auction_buy", "error",
                        "未找到“中心城镇 → 道具交易所”入口", manual);
            }
        });
    }

    private void processAuctionBuyItem(int accountIndex, WebView view, List<String> items,
                                       int itemIndex, boolean manual) {
        if (stopped || !states[accountIndex].busy) return;
        if (states[accountIndex].auctionPurchasedCount >= 40) {
            completeAuctionBuyAndReturn(accountIndex, manual, "已购买40条"
                    + auctionPrice(accountIndex) + "金币组合内拍卖，达到单次安全上限");
            return;
        }
        int price = auctionPrice(accountIndex);
        updateState(accountIndex, "正在查找全部" + price + "金币的定向拍卖");
        String script = "(function(){const price=" + price + ",targets=new Set("
                + new JSONArray(items).toString() + ");"
                + "const visible=e=>e&&e.getClientRects().length>0;"
                + "const boxes=Array.from(document.querySelectorAll('.cont-box')).filter(visible);"
                + "const box=boxes.find(e=>(e.textContent||'').includes('拍卖的道具')"
                + "||(e.textContent||'').includes('价格(金币)'));"
                + "if(!box)return JSON.stringify({status:'not_ready'});"
                + "const rows=Array.from(box.querySelectorAll('.ul .li'));"
                + "const matches=rows.filter(e=>{const cells=Array.from(e.children).map(c=>(c.textContent||'').trim());"
                + "return cells.length>=3&&targets.has(cells[1])"
                + "&&parseInt(cells[2].replace(/[^0-9]/g,''),10)===price;});"
                + "if(!matches.length)return JSON.stringify({status:'missing'});"
                + "const row=matches[0],cells=Array.from(row.children).map(c=>(c.textContent||'').trim());"
                + "const name=cells[1]||price+'金币道具';"
                + "const quantity=parseInt((cells[3]||'').replace(/[^0-9]/g,''),10);"
                + "row.scrollIntoView({block:'nearest'});row.click();"
                + "const buy=Array.from(document.querySelectorAll('button,uni-button,[role=button]'))"
                + ".find(e=>visible(e)&&(e.textContent||'').trim()==='购买');"
                + "if(!buy)return JSON.stringify({status:'no_buy'});buy.click();"
                + "return JSON.stringify({status:'dialog',name,quantity:Number.isFinite(quantity)&&quantity>0?quantity:1});})()";
        evaluateTask(accountIndex, view, script, encoded -> {
            JSONObject result = decodeObject(encoded);
            String status = result == null ? "invalid" : result.optString("status");
            if ("missing".equals(status)) {
                completeAuctionBuyAndReturn(accountIndex, manual,
                        "全部" + price + "金币定向拍卖已购买完成");
            } else if ("dialog".equals(status)) {
                String itemName = result.optString("name", price + "金币道具");
                int quantity = Math.max(1, result.optInt("quantity", 1));
                postTask(accountIndex, () -> confirmAuctionBuy(
                        accountIndex, view, items, itemIndex, itemName, quantity, manual, 0), 700L);
            } else {
                finish(accountIndex, "auction_buy", "error",
                        price + "金币道具：无法打开购买弹窗（" + status + "）", manual);
            }
        });
    }

    private void confirmAuctionBuy(int accountIndex, WebView view, List<String> items,
                                   int itemIndex, String itemName, int quantity, boolean manual,
                                   int attempt) {
        if (stopped || !states[accountIndex].busy) return;
        int price = auctionPrice(accountIndex);
        String script = "(function(){const target=" + JSONObject.quote(itemName)
                + ",price=" + price + ",quantity=" + quantity + ";"
                + "const modal=Array.from(document.querySelectorAll('.sell-modal,[role=dialog],.uni-popup__wrapper'))"
                + ".find(e=>e.getClientRects().length>0&&(e.textContent||'').includes(target));"
                + "if(!modal)return 'no_dialog';"
                + "const text=(modal.textContent||'').replace(/\\s+/g,'');"
                + "if(!text.includes(String(price)))return 'wrong_price';"
                + "const inputs=Array.from(modal.querySelectorAll('input')).filter(e=>e.type!=='hidden'&&!e.disabled);"
                + "const context=e=>{let p=e.parentElement,s='';for(let i=0;p&&i<3;i++,p=p.parentElement)s+=' '+(p.textContent||'');"
                + "return `${e.name||''} ${e.id||''} ${e.placeholder||''} ${s}`;};"
                + "const q=inputs.find(e=>/数量|quantity/i.test(context(e)))||inputs.find(e=>e.type==='number');"
                + "if(!q)return 'quantity_missing';"
                + "const d=Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value');"
                + "d.set.call(q,String(quantity));q.dispatchEvent(new Event('input',{bubbles:true}));"
                + "q.dispatchEvent(new Event('change',{bubbles:true}));"
                + "if(parseInt(q.value,10)!==quantity)return 'quantity_verify_failed';"
                + "const confirm=Array.from(modal.querySelectorAll('button,uni-button,[role=button]'))"
                + ".find(e=>/^(?:确认购买|购买)$/.test((e.textContent||'').trim()));"
                + "if(!confirm)return 'no_confirm';confirm.click();return 'submitted';})()";
        evaluateTask(accountIndex, view, script, encoded -> {
            String status = decodeString(encoded);
            if ("submitted".equals(status)) {
                states[accountIndex].auctionPurchasedCount++;
                updateState(accountIndex, itemName + "：已一次购买该行全部" + quantity + "个");
                postTask(accountIndex, () -> verifyAuctionBuyAndContinue(
                        accountIndex, view, items, itemIndex, itemName, manual, 0), 2_000L);
            } else if ("no_dialog".equals(status) && attempt < 4) {
                postTask(accountIndex, () -> confirmAuctionBuy(
                        accountIndex, view, items, itemIndex, itemName, quantity, manual,
                        attempt + 1), 500L);
            } else {
                finish(accountIndex, "auction_buy", "error",
                        itemName + "：购买前复核失败（" + status + "）", manual);
            }
        });
    }

    private void completeAuctionBuyAndReturn(int accountIndex, boolean manual,
                                             String completedMessage) {
        if (manual) {
            requestTempleConfirmation(accountIndex, completedMessage, true);
        } else {
            restoreAfkAndRunTemple(accountIndex, false, completedMessage);
        }
    }

    private void verifyAuctionBuyAndContinue(int accountIndex, WebView view, List<String> items,
                                             int itemIndex, String itemName, boolean manual,
                                             int attempt) {
        String script = "(function(){return Array.from(document.querySelectorAll('.sell-modal,[role=dialog],.uni-popup__wrapper'))"
                + ".some(e=>e.getClientRects().length>0)?'open':'closed';})()";
        evaluateTask(accountIndex, view, script, encoded -> {
            if (!"closed".equals(decodeString(encoded)) && attempt < 4) {
                postTask(accountIndex, () -> verifyAuctionBuyAndContinue(
                        accountIndex, view, items, itemIndex, itemName, manual, attempt + 1), 1_500L);
            } else if (!"closed".equals(decodeString(encoded))) {
                finish(accountIndex, "auction_buy", "error",
                        itemName + "：购买弹窗未关闭，请手动检查", manual);
            } else {
                postTask(accountIndex, () -> processAuctionBuyItem(
                        accountIndex, view, items, itemIndex + 1, manual), 700L);
            }
        });
    }

    private void runStoreSell(int accountIndex, boolean manual) {
        runStoreSell(accountIndex, manual, null);
    }

    private void runStoreSell(int accountIndex, boolean manual, Runnable completion) {
        RuntimeState state = states[accountIndex];
        if (state.busy) {
            if (manual) host.showMessage(accountName(accountIndex) + "脚本正在执行");
            return;
        }
        List<String> items = parseAllowedItems(
                storeSellItemsText(accountIndex), ALLOWED_STORE_ITEMS);
        if (items.isEmpty()) {
            failStoreSell(accountIndex, manual, "商店卖出道具列表为空", completion);
            return;
        }
        state.epoch.advance();
        state.busy = true;
        state.task = completion == null ? "store_sell" : "equipment_buy";
        state.status = "running";
        state.lastMessage = "正在打开中心城镇道具商店";
        state.startedAt = System.currentTimeMillis();
        state.updatedAt = state.startedAt;
        state.orientationRecoveryClicked = false;
        host.onAutomationChanged();
        WebView view;
        try {
            view = host.requireWebView(accountIndex);
        } catch (RuntimeException error) {
            failStoreSell(accountIndex, manual, "账号页面未就绪", completion);
            return;
        }
        state.storeSoldNames.clear();
        host.prepareAutomation(accountIndex, true);
        postTask(accountIndex, () -> navigateToStore(
                accountIndex, view, items, manual, 0, completion), 1_800L);
    }

    private void navigateToStore(int accountIndex, WebView view, List<String> items,
                                 boolean manual, int attempt, Runnable completion) {
        String script = "(function(){"
                + "const visible=e=>e&&e.getClientRects().length>0;"
                + "const clean=e=>(e?.textContent||'').replace(/\\s+/g,'');"
                + orientationRecoveryScript(accountIndex)
                + "const text=(document.body?.innerText||'').replace(/\\s+/g,'');"
                + "const hasBackpack=!!document.querySelector('#backpack-items')"
                + "||Array.from(document.querySelectorAll('.cont-box'))"
                + ".some(e=>visible(e)&&/背包道具数/.test(e.textContent||''));"
                + "if(hasBackpack&&text.includes('道具商店')&&text.includes('威望商店'))return 'ready';"
                + robustNavigationScript("道具商店", "store_clicked")
                + "return 'missing';})()";
        evaluateTask(accountIndex, view, script, encoded -> {
            String result = decodeString(encoded);
            if ("ready".equals(result)) {
                postTask(accountIndex, () -> processStoreItem(
                        accountIndex, view, items, 0, manual, completion), 400L);
            } else if ("orientation_clicked".equals(result)
                    || "orientation_waiting".equals(result)) {
                states[accountIndex].orientationRecoveryClicked = true;
                host.prepareAutomation(accountIndex, true);
                if (attempt < MANUAL_RECOVERY_ATTEMPTS) {
                    updateState(accountIndex, "正在等待桌面横屏画面稳定");
                    postTask(accountIndex, () -> navigateToStore(
                            accountIndex, view, items, manual, attempt + 1, completion), 1_500L);
                } else {
                    failStoreSell(accountIndex, manual,
                            "横屏提示30秒后仍未恢复", completion);
                }
            } else if (result.endsWith("_clicked") && attempt < MANUAL_RECOVERY_ATTEMPTS) {
                long delay = "store_clicked".equals(result) ? 3_000L : 1_500L;
                postTask(accountIndex, () -> navigateToStore(
                        accountIndex, view, items, manual, attempt + 1, completion), delay);
            } else if (attempt == 0) {
                host.openHome(accountIndex);
                postTask(accountIndex, () -> navigateToStore(
                        accountIndex, view, items, manual, 1, completion), 4_000L);
            } else {
                failStoreSell(accountIndex, manual,
                        "未找到“中心城镇 → 道具商店”入口", completion);
            }
        });
    }

    private void processStoreItem(int accountIndex, WebView view, List<String> items,
                                  int itemIndex, boolean manual, Runnable completion) {
        if (stopped || !states[accountIndex].busy) return;
        if (itemIndex >= items.size()) {
            preferences.edit().putLong(PREF_STORE_LAST + accountIndex,
                    System.currentTimeMillis()).apply();
            if (completion != null) {
                updateState(accountIndex, "买方金币券卖出检查完成，正在进入装备交易所");
                postTask(accountIndex, completion, 500L);
            } else {
                restoreAfkAfterOperation(accountIndex, view, manual, "金币券卖出检查完成");
            }
            return;
        }
        String itemName = items.get(itemIndex);
        updateState(accountIndex, "正在检查商店卖出：" + itemName);
        String skippedNames = new JSONArray(states[accountIndex].storeSoldNames).toString();
        String script = "(function(){"
                + "const target=" + JSONObject.quote(itemName) + ";"
                + "const skipped=new Set(" + skippedNames + ");"
                + "const visible=e=>e&&e.getClientRects().length>0;"
                + "const list=document.querySelector('#backpack-items')"
                + "||Array.from(document.querySelectorAll('.cont-box')).filter(visible)"
                + ".find(e=>/背包道具数/.test(e.textContent||''))?.querySelector('.ul');"
                + "if(!list)return JSON.stringify({status:'not_ready'});"
                + "const rows=Array.from(list.querySelectorAll('.li'));"
                + "const row=rows.find(e=>{const c=Array.from(e.children);"
                + "if(c.length<4)return false;const name=(c[1].textContent||'').trim();"
                + "const count=parseInt((c[3].textContent||'').replace(/[^0-9-]/g,''),10);"
                + "return name.includes(target)&&!skipped.has(name)&&Number.isFinite(count)&&count>0;});"
                + "if(!row)return JSON.stringify({status:'missing'});"
                + "const cells=Array.from(row.children).map(e=>(e.textContent||'').trim());"
                + "const actualName=cells[1]||target;"
                + "const count=parseInt((cells[3]||'').replace(/[^0-9-]/g,''),10);"
                + "if(!Number.isFinite(count)||count<=0)"
                + "return JSON.stringify({status:'bad_count',count});"
                + "row.scrollIntoView({block:'nearest'});row.click();"
                + "const sell=Array.from(document.querySelectorAll('button,uni-button,[role=button]'))"
                + ".find(e=>(e.textContent||'').trim()==='卖出');"
                + "if(!sell)return JSON.stringify({status:'no_sell'});"
                + "sell.click();return JSON.stringify({status:'dialog',actualName,count,quantity:count});})()";
        evaluateTask(accountIndex, view, script, encoded -> {
            JSONObject result = decodeObject(encoded);
            String status = result == null ? "invalid" : result.optString("status");
            if ("missing".equals(status)) {
                updateState(accountIndex, itemName + "：背包无此道具");
                postTask(accountIndex, () -> processStoreItem(
                        accountIndex, view, items, itemIndex + 1, manual, completion), 350L);
                return;
            }
            if (!"dialog".equals(status)) {
                failStoreSell(accountIndex, manual,
                        itemName + "：道具商店页面结构不匹配，未卖出", completion);
                return;
            }
            int quantity = result.optInt("quantity", 0);
            String actualName = result.optString("actualName", itemName);
            postTask(accountIndex, () -> fillAndConfirmStoreSell(accountIndex, view, items,
                    itemIndex, actualName, quantity, manual, 0, completion), 900L);
        });
    }

    private void fillAndConfirmStoreSell(int accountIndex, WebView view, List<String> items,
                                         int itemIndex, String itemName, int quantity,
                                         boolean manual, int attempt, Runnable completion) {
        if (stopped || !states[accountIndex].busy) return;
        String script = "(function(){"
                + "const target=" + JSONObject.quote(itemName) + ",qty=" + quantity + ";"
                + "const modal=Array.from(document.querySelectorAll('.sell-modal,[role=dialog],.uni-popup__wrapper'))"
                + ".find(e=>e.getClientRects().length>0"
                + "&&/(卖出|出售)/.test(e.querySelector('.modal-title,.uni-popup__title')?.textContent||e.textContent||''));"
                + "if(!modal)return JSON.stringify({status:'no_dialog'});"
                + "const name=(modal.querySelector('.item-name')?.textContent||'').trim();"
                + "if(name!==target)return JSON.stringify({status:'wrong_item',name});"
                + "const inputs=Array.from(modal.querySelectorAll('input'))"
                + ".filter(e=>e.type!=='hidden'&&!e.disabled);"
                + "const q=inputs.find(e=>/数量|quantity/i.test(`${e.name||''} ${e.id||''} ${e.placeholder||''}`))"
                + "||inputs.find(e=>e.type==='number')||inputs[0];"
                + "if(!q)return JSON.stringify({status:'quantity_missing',count:inputs.length});"
                + "const d=Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value');"
                + "d.set.call(q,String(qty));q.dispatchEvent(new Event('input',{bubbles:true}));"
                + "q.dispatchEvent(new Event('change',{bubbles:true}));"
                + "const confirm=Array.from(modal.querySelectorAll('button,uni-button,[role=button],view'))"
                + ".find(e=>/^确认(卖出|出售)$/.test((e.textContent||'').replace(/\\s+/g,'')));"
                + "if(!confirm)return JSON.stringify({status:'no_confirm'});"
                + "if(parseInt(q.value,10)!==qty)return JSON.stringify({status:'verify_failed'});"
                + "confirm.click();return JSON.stringify({status:'submitted'});})()";
        evaluateTask(accountIndex, view, script, encoded -> {
            JSONObject result = decodeObject(encoded);
            if (result == null || !"submitted".equals(result.optString("status"))) {
                String reason = result == null ? "未知错误" : result.optString("status");
                if (("no_dialog".equals(reason) || "quantity_missing".equals(reason))
                        && attempt < 4) {
                    postTask(accountIndex, () -> fillAndConfirmStoreSell(accountIndex, view, items,
                            itemIndex, itemName, quantity, manual, attempt + 1, completion), 600L);
                    return;
                }
                failStoreSell(accountIndex, manual,
                        itemName + "：卖出前复核失败（" + reason + "）", completion);
                return;
            }
            updateState(accountIndex, String.format(Locale.ROOT,
                    "%s：已提交卖出%d个", itemName, quantity));
            states[accountIndex].storeSoldNames.add(itemName);
            postTask(accountIndex, () -> verifyStoreSellAndContinue(accountIndex, view, items,
                    itemIndex, itemName, manual, 0, completion), 3_000L);
        });
    }

    private void verifyStoreSellAndContinue(int accountIndex, WebView view, List<String> items,
                                            int itemIndex, String itemName, boolean manual,
                                            int attempt, Runnable completion) {
        String script = "(function(){const m=Array.from(document.querySelectorAll('.sell-modal,[role=dialog],.uni-popup__wrapper'))"
                + ".find(e=>e.getClientRects().length>0"
                + "&&/(卖出|出售)/.test(e.querySelector('.modal-title,.uni-popup__title')?.textContent||e.textContent||''));"
                + "return m?'open':'closed';})()";
        evaluateTask(accountIndex, view, script, encoded -> {
            if (!"closed".equals(decodeString(encoded))) {
                if (attempt < 4) {
                    postTask(accountIndex, () -> verifyStoreSellAndContinue(accountIndex, view,
                            items, itemIndex, itemName, manual, attempt + 1, completion), 2_000L);
                    return;
                }
                failStoreSell(accountIndex, manual,
                        itemName + "：卖出对话框未关闭，请手动检查", completion);
                return;
            }
            postTask(accountIndex, () -> processStoreItem(
                    accountIndex, view, items, itemIndex, manual, completion), 1_500L);
        });
    }

    private String orientationRecoveryScript(int accountIndex) {
        return "const orientationText=(document.body?.innerText||'').replace(/\\s+/g,'');"
                + "if(orientationText.includes('请将手机横屏使用')){"
                + "const fallback=Array.from(document.querySelectorAll('button,[role=button],uni-button,a,view,div'))"
                + ".filter(visible).find(e=>{const t=clean(e);"
                + "return t.includes('手机转不动')&&t.includes('点这里继续');});"
                + "if(!fallback)return 'orientation_waiting';fallback.click();return 'orientation_clicked';"
                + "}";
    }

    private String robustNavigationScript(String targetLabel, String clickedResult) {
        JSONArray labels = new JSONArray();
        labels.put(targetLabel);
        if ("道具交易所".equals(targetLabel)) labels.put("交易所");
        String fallbackSelector = "";
        if ("道具商店".equals(targetLabel)) fallbackSelector = ".btn6";
        if ("道具交易所".equals(targetLabel)) fallbackSelector = ".btn2";
        if ("装备交易所".equals(targetLabel)) fallbackSelector = ".btn20";
        return "const navAll=Array.from(document.querySelectorAll('button,[role=button],uni-button,a,view,div,span,img,[name],[aria-label],[title],[alt]'));"
                + "const navValue=e=>[(e.getAttribute('name')||''),(e.getAttribute('aria-label')||''),"
                + "(e.getAttribute('title')||''),(e.getAttribute('alt')||''),clean(e)].map(v=>v.replace(/\\s+/g,'').trim());"
                + "const navClick=e=>{const c=e.closest('button,[role=button],uni-button,a,view,[name]')||e;c.click();};"
                + "const labels=" + labels + ";"
                + "const target=navAll.find(e=>visible(e)&&navValue(e).some(v=>labels.includes(v)));"
                + "if(target){navClick(target);return " + JSONObject.quote(clickedResult) + ";}"
                + (fallbackSelector.isEmpty() ? "" :
                "const classTarget=Array.from(document.querySelectorAll("
                        + JSONObject.quote(fallbackSelector) + ")).find(visible);"
                        + "if(classTarget){navClick(classTarget);return "
                        + JSONObject.quote(clickedResult) + ";}")
                + ("装备交易所".equals(targetLabel)
                ? "const mapSwitch=Array.from(document.querySelectorAll('[name^=\"切换地图\"]')).find(visible);"
                        + "if(mapSwitch){navClick(mapSwitch);return 'map_clicked';}"
                : "")
                + "const town=navAll.find(e=>visible(e)&&navValue(e).includes('中心城镇'));"
                + "if(town){navClick(town);return 'town_clicked';}"
                + "const townByClass=Array.from(document.querySelectorAll('.nav-btn.bg2')).find(visible);"
                + "if(townByClass){navClick(townByClass);return 'town_clicked';}"
                + "const game=navAll.find(e=>visible(e)&&navValue(e).includes('进入主游戏'));"
                + "if(game){navClick(game);return 'game_clicked';}";
    }

    private void failStoreSell(int accountIndex, boolean manual,
                               String message, Runnable completion) {
        if (completion == null) {
            finish(accountIndex, "store_sell", "error", message, manual);
            return;
        }
        RuntimeState state = states[accountIndex];
        state.busy = false;
        updateState(accountIndex, message + "，已跳过金币券预处理并继续装备购买");
        postTask(accountIndex, completion, 500L);
    }

    private void repairAndVerifyTargetEquipment(int accountIndex, WebView view,
                                                List<String> items, boolean manual,
                                                int attempt) {
        int requiredSlots = EquipmentTransferAudit.requiredEquipmentSlots(items);
        String targets = new JSONArray(items).toString();
        String script = "(function(){const targets=" + targets + ";"
                + "const visible=e=>e&&e.getClientRects().length>0;"
                + "const base=v=>(v||'').replace(/\\s+/g,'').trim().replace(/[（(][+＋](?:[1-9]|1[0-5])[）)]$/,'');"
                + "const close=Array.from(document.querySelectorAll('.close-btn')).find(visible);"
                + "if(!close){const open=document.querySelector('[name=\"装备\"]');"
                + "if(!visible(open))return JSON.stringify({status:'panel_missing'});"
                + "open.click();return JSON.stringify({status:'panel_opened'});}"
                + "const rows=Array.from(document.querySelectorAll('.item'));"
                + "const slotNames=['头部','身体','脚部','武器','项链','戒指','翅膀','手镯','宝石','道具'];"
                + "for(const target of targets){"
                + "const row=rows.find(r=>Array.from(r.children).some(c=>base(c.textContent)===base(target)));"
                + "if(!row)continue;"
                + "const slot=Array.from(row.children).map(c=>(c.textContent||'').trim())"
                + ".find(value=>slotNames.includes(value))||'';"
                + "row.scrollIntoView({block:'center'});row.click();"
                + "const use=Array.from(document.querySelectorAll('button,uni-button,[role=button],a,view,div,span'))"
                + ".find(e=>visible(e)&&(e.textContent||'').replace(/\\s+/g,'')==='使用装备');"
                + "if(!use)return JSON.stringify({status:'use_missing',target,slot});"
                + "use.click();return JSON.stringify({status:'use_clicked',target,slot});}"
                + "close.click();const slots=Array.from(document.querySelectorAll('.left-box .item'))"
                + ".filter(e=>/item(?:[1-9]|10)(?:\\s|$)/.test(e.className||''));"
                + "const filled=slots.filter(slot=>{const img=slot.querySelector('img[src]');"
                + "return img&&img.src&&!img.src.includes('/PetInfo/zb04.png');}).length;"
                + "return JSON.stringify({status:'checked',filled,total:slots.length,bagCount:rows.length});})()";
        evaluateTask(accountIndex, view, script, encoded -> {
            JSONObject result = decodeObject(encoded);
            String status = result == null ? "invalid" : result.optString("status");
            if ("use_clicked".equals(status)) {
                if (attempt >= MANUAL_RECOVERY_ATTEMPTS + 10) {
                    pauseEquipmentVerification(accountIndex, items, "穿戴动作多次执行后仍未能确认结果");
                    return;
                }
                String target = result.optString("target");
                updateState(accountIndex, target + "未穿戴，已点击使用装备");
                postTask(accountIndex, () -> repairAndVerifyTargetEquipment(
                        accountIndex, view, items, manual, attempt + 1), 1_200L);
                return;
            }
            if ("checked".equals(status)) {
                boolean workflowReady = EquipmentTransferAudit.workflowCompleted(items,
                        states[accountIndex].equipmentPurchasedNames,
                        states[accountIndex].equipmentSkippedNames,
                        result.optInt("filled", 0));
                if (!workflowReady) {
                    finish(accountIndex, "equipment_buy", "error",
                            "目标装备购买或穿戴记录不完整（装备栏"
                                    + result.optInt("filled", 0)
                                    + "/" + requiredSlots + "）", manual);
                    return;
                }
                // A clean purchase/wear workflow with every required slot filled is
                // accepted when the site exposes no machine-readable main-pet marker.
                // A proven main-pet name conflict still stops for human review.
                postTask(accountIndex, () -> verifyObservedEquipment(
                        accountIndex, view, items, manual, true), 800L);
            } else if (attempt < MANUAL_RECOVERY_ATTEMPTS + 10) {
                updateState(accountIndex, "等待先脱后穿后的装备栏滚动检查（" + status + "）");
                postTask(accountIndex, () -> repairAndVerifyTargetEquipment(
                        accountIndex, view, items, manual, attempt + 1), 1_500L);
            } else {
                finish(accountIndex, "equipment_buy", "error",
                        "无法完成先脱后穿及装备栏" + requiredSlots + "件目标套装复核", manual);
            }
        });
    }

    private void verifyObservedEquipment(int accountIndex, WebView view,
                                         List<String> items, boolean manual,
                                         boolean workflowReady) {
        evaluateTask(accountIndex, view, EquipmentObservationScript.READ, encoded -> {
            JSONObject evidence = decodeObject(encoded);
            RuntimeState state = states[accountIndex];
            state.equipmentEquippedBySlot.clear();
            JSONObject observed = evidence == null ? null : evidence.optJSONObject("observed");
            if (observed != null) {
                java.util.Iterator<String> keys = observed.keys();
                while (keys.hasNext()) {
                    String slot = keys.next();
                    state.equipmentEquippedBySlot.put(slot, observed.optString(slot));
                }
            }
            boolean mainProven = evidence != null && evidence.optBoolean("main", false);
            boolean exactObserved = mainProven && EquipmentTransferAudit.evaluateObserved(items,
                    state.equipmentEquippedBySlot).allTransferred();
            if (mainProven && !exactObserved) {
                pauseEquipmentVerification(accountIndex, items,
                        evidence.optString("reason", "目标装备名称或槽位无法完整确认"));
                return;
            }
            if (!exactObserved && !workflowReady) {
                pauseEquipmentVerification(accountIndex, items, "穿戴流程未能形成完整证据");
                return;
            }
            state.equipmentVerificationSource = exactObserved ? "observed" : "workflow";
            updateState(accountIndex, exactObserved
                    ? "已根据网页实际装备名称核验目标套装，继续副本"
                    : "购买与穿戴步骤无报错且装备栏数量完整，继续副本");
            preferences.edit().putLong(PREF_EQUIPMENT_TRANSFER_LAST + accountIndex,
                    System.currentTimeMillis()).apply();
            postTask(accountIndex, () -> returnToAfkForDungeons(accountIndex, view, manual), 800L);
        });
    }

    private void returnToAfkForDungeons(int accountIndex, WebView view, boolean manual) {
        updateState(accountIndex, "正在返回挂机辅助并准备副本队列");
        states[accountIndex].dailyRoutineMode = false;
        states[accountIndex].dailyRoutineRunId = "";
        host.prepareAutomation(accountIndex, false);
        host.openAfk(accountIndex);
        RuntimeState state = states[accountIndex];
        state.completedDungeonCount = 0;
        state.dungeonStartLastFailureReason = "";
        state.dungeonIndex = 0;
        state.dungeonStarted = false;
        state.dungeonStartedAt = System.currentTimeMillis();
        state.dungeonLastProgressAt = state.dungeonStartedAt;
        state.dungeonRecoveryAttempts = 0;
        clearDungeonRuntimeEvidence(state);
        state.storagePreparedDungeonIndex = -1;
        state.prestigePreparedDungeonIndex = -1;
        state.dungeonDailySignInPrepared = false;
        state.dungeonDailyTasksPrepared = false;
        state.dungeonCompletionTasksPrepared = false;
        state.skippedDungeons.clear();
        postTask(accountIndex, () -> runDungeonQueue(accountIndex, manual, true), 4_000L);
    }

    private void runCurrentDungeon(int accountIndex, WebView view,
                                   boolean manual, int attempt) {
        RuntimeState state = states[accountIndex];
        if (stopped || !state.busy) return;
        List<String> dungeons = parseAutomationItems(
                dungeonItemsText(accountIndex), 20, "副本");
        if (state.dungeonIndex >= dungeons.size()) {
            if (!state.dailyRoutineMode && (state.completedDungeonCount == 0
                    || !state.dungeonStartLastFailureReason.isBlank())) {
                finish(accountIndex, state.task, "error",
                        "本轮副本完成证据不足"
                                + (state.dungeonStartLastFailureReason.isBlank() ? ""
                                : "：" + state.dungeonStartLastFailureReason), manual);
                return;
            }
            String skipped = state.skippedDungeons.isEmpty() ? ""
                    : "；已安全跳过：" + String.join("、", state.skippedDungeons);
            String completedMessage = "副本队列已完成" + skipped;
            if (state.dailyRoutineMode) {
                if (isDungeonTaskCompletionEnabled(accountIndex)
                        && !state.dungeonCompletionTasksPrepared) {
                    updateState(accountIndex, completedMessage
                            + "，正在挂机辅助页完成可完成任务");
                    host.prepareAutomation(accountIndex, false);
                    host.openAfk(accountIndex);
                    postTask(accountIndex, () -> completeAvailableTasksAfterDungeons(
                            accountIndex, view, () -> {
                                state.dungeonCompletionTasksPrepared = true;
                                preferences.edit().putLong(PREF_DUNGEON_LAST + accountIndex,
                                        System.currentTimeMillis()).apply();
                                restoreAfkAndRunTemple(accountIndex, manual,
                                        completedMessage + "；挂机辅助可完成任务已处理");
                            }, 0, 30), 2_000L);
                    return;
                }
                preferences.edit().putLong(PREF_DUNGEON_LAST + accountIndex,
                        System.currentTimeMillis()).apply();
                restoreAfkAndRunTemple(accountIndex, manual, completedMessage);
                return;
            }
            if (!relayRewardsArmed(state) && isDungeonTaskCompletionEnabled(accountIndex)
                    && !state.dungeonCompletionTasksPrepared) {
                updateState(accountIndex, completedMessage + "，正在完成可领取任务");
                host.prepareAutomation(accountIndex, false);
                host.openAfk(accountIndex);
                postTask(accountIndex, () -> completeAvailableTasksAfterDungeons(
                        accountIndex, view, () -> {
                            state.dungeonCompletionTasksPrepared = true;
                            preferences.edit().putLong(PREF_DUNGEON_LAST + accountIndex,
                                    System.currentTimeMillis()).apply();
                            startFinalEquipmentAndInventory(accountIndex, manual,
                                    completedMessage + "；可完成任务已处理");
                        }, 0, 15), 2_000L);
                return;
            }
            preferences.edit().putLong(PREF_DUNGEON_LAST + accountIndex,
                    System.currentTimeMillis()).apply();
            startFinalEquipmentAndInventory(accountIndex, manual, completedMessage);
            return;
        }
        String dungeon = dungeons.get(state.dungeonIndex);
        if (!state.dungeonDailySignInPrepared) {
            updateState(accountIndex, "正在领取每日签到奖励");
            performDailySignInBeforeDungeons(accountIndex, view, () -> {
                state.dungeonDailySignInPrepared = true;
                runCurrentDungeon(accountIndex, view, manual, 0);
            }, 0);
            return;
        }
        if (!state.dungeonDailyTasksPrepared) {
            updateState(accountIndex, "正在一键接受日常任务");
            acceptDailyTasksBeforeDungeons(accountIndex, view, () -> {
                state.dungeonDailyTasksPrepared = true;
                runCurrentDungeon(accountIndex, view, manual, 0);
            }, 0);
            return;
        }
        if (WorldBossSchedule.shouldSkip(dungeon, System.currentTimeMillis())) {
            state.skippedDungeons.add(dungeon + "（非06:00–23:30战斗时段）");
            state.dungeonIndex++;
            state.dungeonStarted = false;
            state.dungeonStartedAt = System.currentTimeMillis();
            state.dungeonLastProgressAt = state.dungeonStartedAt;
            state.dungeonRecoveryAttempts = 0;
            clearDungeonRuntimeEvidence(state);
            state.dungeonStartVerificationStatus = "skipped_outside_battle_window";
            state.dungeonStartVerificationDungeon = dungeon;
            state.dungeonLastEvidence = "beijing_time_outside_06:00-23:30";
            updateState(accountIndex, dungeon + "当前不在06:00–23:30战斗时间，已安全跳过");
            postTask(accountIndex, () -> runCurrentDungeon(
                    accountIndex, view, manual, 0), 500L);
            return;
        }
        if (!state.dungeonStarted && state.storagePreparedDungeonIndex != state.dungeonIndex) {
            updateState(accountIndex, "进入" + dungeon + "前正在全选存仓");
            storeAllBeforeHang(accountIndex, view, () -> {
                state.storagePreparedDungeonIndex = state.dungeonIndex;
                state.dungeonStartedAt = System.currentTimeMillis();
                runCurrentDungeon(accountIndex, view, manual, 0);
            }, manual, 0);
            return;
        }
        if (System.currentTimeMillis() - state.dungeonStartedAt > DUNGEON_TIMEOUT_MS) {
            finish(accountIndex, state.task, "error", dungeon + "执行超时", manual);
            return;
        }
        String dungeonLiteral = JSONObject.quote(dungeon);
        String skillLiteral = JSONObject.quote(dungeonSkill(accountIndex));
        String script = "(function(){const visible=e=>e&&e.getClientRects().length>0;"
                + "const clean=e=>(e?.textContent||'').replace(/\\s+/g,'');"
                + "const select=Array.from(document.querySelectorAll('select')).find(s=>"
                + "Array.from(s.options).some(o=>(o.textContent||'').includes(" + dungeonLiteral + ")));"
                + "const root=select?.closest('.hang-config,.afk-config,.config-card,.card,section,form')||select?.parentElement?.parentElement||document;"
                + "const controls=Array.from(root.querySelectorAll('button,[role=button],uni-button,view')).filter(visible);"
                + "const stop=controls.find(e=>/停止挂机|停止副本/.test(clean(e)));"
                + "const start=controls.find(e=>clean(e).includes('开始挂机'));"
                + "const option=select?Array.from(select.options).find(o=>(o.textContent||'').includes(" + dungeonLiteral + ")):null;"
                + "const selected=!!(select&&option&&(select.selectedIndex===option.index||select.value===option.value));"
                + "const running=!!root.querySelector('[aria-busy=true],[aria-pressed=true],[data-status=running],[data-state=running],.is-running,.running');"
                + "const startDisabled=!!(start&&(start.disabled||start.getAttribute('aria-disabled')==='true'||start.classList.contains('is-disabled')));"
                + "const progress=Array.from(root.querySelectorAll('[role=status],.status,.progress,[class*=progress]')).filter(visible).some(e=>/运行中|挂机中|战斗中|进行中/.test(clean(e)));"
                + "const evidence=()=>JSON.stringify({selectedDungeon:selected,stopControl:!!stop,runningState:running,startDisabled:startDisabled,progressMarker:progress});"
                + "if(" + state.dungeonStarted + ")return (stop||running||startDisabled||progress)?'running|'+evidence():(start&&selected?'completed|'+evidence():'waiting|'+evidence());"
                + "if(stop){stop.click();return 'stopping_previous';}"
                + "if(!select)return 'missing_controls';"
                + "if(!option)return 'missing_map';"
                + "if((option.textContent||'').includes('未解锁'))return 'locked';"
                + "select.value=option.value;select.selectedIndex=option.index;"
                + "select.dispatchEvent(new Event('input',{bubbles:true}));"
                + "select.dispatchEvent(new Event('change',{bubbles:true}));"
                + "let selectedSkill='';"
                + "const skill=Array.from(document.querySelectorAll('select')).find(s=>s!==select"
                + "&&Array.from(s.options).some(o=>/(?:普通攻击|技能)/.test(o.textContent||'')));"
                + "if(skill&&skill.options.length){const configured=" + skillLiteral + ";"
                + "const norm=v=>(v||'').normalize('NFKC').replace(/\\s+/g,'').replace(/[·•・．]/g,'·');"
                + "const options=Array.from(skill.options).filter(o=>!o.disabled&&!/请选择/.test(o.textContent||''));"
                + "let choice=configured&&configured!=='auto'?options.find(o=>norm(o.textContent)===norm(configured)):null;"
                + "if(!choice){const damage=options.filter(o=>/(攻击|伤害)/.test(o.textContent||'')"
                + "&&!/(回血|治疗|恢复|辅助)/.test(o.textContent||''));choice=damage[1]||damage[0]||options[0];}"
                + "if(!choice)return 'missing_skill';skill.selectedIndex=choice.index;skill.value=choice.value;"
                + "selectedSkill=(choice.textContent||'').trim();"
                + "skill.dispatchEvent(new Event('input',{bubbles:true}));"
                + "skill.dispatchEvent(new Event('change',{bubbles:true}));}"
                + "const manualButton=controls.find(e=>clean(e).includes('手动挂机'));"
                + "if(!manualButton)return 'missing_manual';manualButton.click();"
                + "return 'configured|'+selectedSkill;})()";
        evaluateTask(accountIndex, view, script, encoded -> {
            String result = decodeString(encoded);
            if (result.startsWith("completed|")) {
                state.completedDungeonCount++;
                updateState(accountIndex, dungeon + "已完成");
                state.dungeonIndex++;
                state.dungeonStarted = false;
                state.dungeonStartedAt = System.currentTimeMillis();
                state.dungeonLastProgressAt = state.dungeonStartedAt;
                state.dungeonRecoveryAttempts = 0;
                postTask(accountIndex, () -> runCurrentDungeon(
                        accountIndex, view, manual, 0), 1_200L);
            } else if (result.startsWith("running|")) {
                state.dungeonLastEvidence = result.substring("running|".length());
                if (System.currentTimeMillis() - state.dungeonLastProgressAt
                        >= DUNGEON_STUCK_RETRY_MS) {
                    recoverStuckDungeon(accountIndex, dungeon, manual);
                    return;
                }
                updateState(accountIndex, dungeon + "执行中，等待挂机自动结束");
                postTask(accountIndex, () -> runCurrentDungeon(
                        accountIndex, view, manual, 0), DUNGEON_CHECK_INTERVAL_MS);
            } else if ("locked".equals(result)) {
                state.skippedDungeons.add(dungeon);
                state.dungeonIndex++;
                state.dungeonStarted = false;
                clearDungeonRuntimeEvidence(state);
                state.dungeonStartedAt = System.currentTimeMillis();
                state.dungeonLastProgressAt = state.dungeonStartedAt;
                state.dungeonRecoveryAttempts = 0;
                updateState(accountIndex, dungeon + "未解锁，已安全跳过");
                postTask(accountIndex, () -> runCurrentDungeon(
                        accountIndex, view, manual, 0), 500L);
            } else if (result.startsWith("configured|")) {
                if (!dungeon.equals(state.dungeonStartVerificationDungeon)) {
                    clearDungeonRuntimeEvidence(state);
                    state.dungeonStartVerificationDungeon = dungeon;
                }
                state.dungeonStartVerificationStatus = "verifying";
                state.selectedDungeonSkill = result.substring("configured|".length());
                updateState(accountIndex, "已配置" + dungeon + "手动挂机"
                        + (state.selectedDungeonSkill.isBlank() ? ""
                        : "，技能：" + state.selectedDungeonSkill));
                postTask(accountIndex, () -> clickDungeonStart(
                        accountIndex, view, dungeon, manual, 0), 900L);
            } else if ("stopping_previous".equals(result)) {
                postTask(accountIndex, () -> runCurrentDungeon(
                        accountIndex, view, manual, attempt + 1), 1_500L);
            } else if (result.startsWith("waiting|") && attempt < 12) {
                state.dungeonLastEvidence = result.substring("waiting|".length());
                postTask(accountIndex, () -> runCurrentDungeon(
                        accountIndex, view, manual, attempt + 1), 2_000L);
            } else if (("missing_controls".equals(result) || "missing_map".equals(result))
                    && attempt < 5) {
                postTask(accountIndex, () -> runCurrentDungeon(
                        accountIndex, view, manual, attempt + 1), 2_000L);
            } else {
                finish(accountIndex, states[accountIndex].task, "error",
                        "未找到" + dungeon + "的手动挂机控件", manual);
            }
        });
    }

    private void performDailySignInBeforeDungeons(int accountIndex, WebView view,
                                                   Runnable continuation, int attempt) {
        String script = "(function(){const visible=e=>e&&e.getClientRects().length>0;"
                + "const clean=e=>(e?.textContent||'').replace(/\\s+/g,'').trim();"
                + "const all=Array.from(document.querySelectorAll('button,[role=button],a,view,div,span')).filter(visible);"
                + "const modal=Array.from(document.querySelectorAll('[role=dialog],.uni-popup__wrapper,.sign-modal'))"
                + ".find(e=>visible(e)&&/签到(?:\\/月卡)?/.test(clean(e))&&clean(e).includes('每日签到'));"
                + "if(!modal){const entry=all.find(e=>{const t=clean(e);const a=(e.getAttribute('aria-label')||e.title||'');"
                + "const c=String(e.className||'');return t==='签到'||t==='📅'||t.includes('签到入口')"
                + "||/签到|日历/.test(a)||/calendar|sign(?:in)?/i.test(c);});"
                + "if(!entry)return 'missing';entry.click();return 'opened';}"
                + "const close=()=>{const candidates=Array.from(modal.querySelectorAll('button,[role=button],uni-button,view,span')).filter(visible);"
                + "const b=candidates.find(e=>clean(e)==='关闭'||clean(e)==='×'||clean(e)==='✕')"
                + "||modal.querySelector('[class*=close],[aria-label*=关闭]');if(b)b.click();};"
                + "const text=clean(modal);if(/已领取|今日已签到/.test(text)&&!text.includes('尚未领取')){close();return 'done';}"
                + "const buttons=Array.from(modal.querySelectorAll('button,[role=button],uni-button,view')).filter(visible);"
                + "const claim=buttons.find(e=>clean(e)==='一键领取')||buttons.find(e=>clean(e)==='领取');"
                + "if(claim&&!claim.disabled){claim.click();return 'claimed';}"
                + "if(text.includes('尚未领取'))return 'waiting';close();return 'done';})()";
        evaluateTask(accountIndex, view, script, encoded -> {
            String result = decodeString(encoded);
            if ("done".equals(result)) {
                preferences.edit().putLong(PREF_SIGN_IN_LAST + accountIndex,
                        System.currentTimeMillis()).apply();
                updateState(accountIndex, "每日签到已完成或今日已领取");
                postTask(accountIndex, continuation, 700L);
            } else if (("opened".equals(result) || "claimed".equals(result)
                    || "waiting".equals(result) || "missing".equals(result)) && attempt < 9) {
                postTask(accountIndex, () -> performDailySignInBeforeDungeons(
                        accountIndex, view, continuation, attempt + 1),
                        "claimed".equals(result) ? 2_000L : 1_200L);
            } else {
                updateState(accountIndex, "每日签到页面未就绪，已记录并继续副本流程");
                evaluateTask(accountIndex, view, "(function(){const v=e=>e&&e.getClientRects().length>0;"
                        + "const m=Array.from(document.querySelectorAll('[role=dialog],.uni-popup__wrapper,.sign-modal'))"
                        + ".find(e=>v(e)&&/签到(?:\\/月卡)?/.test((e.textContent||'').replace(/\\s+/g,'')));"
                        + "if(!m)return false;const a=Array.from(m.querySelectorAll('button,[role=button],uni-button,view,span'));"
                        + "const b=a.find(e=>v(e)&&/^(关闭|×|✕)$/.test((e.textContent||'').trim()))"
                        + "||m.querySelector('[class*=close],[aria-label*=关闭]');if(b){b.click();return true;}return false;})()",
                        ignored -> postTask(accountIndex, continuation, 700L));
            }
        });
    }

    private void recoverStuckDungeon(int accountIndex, String dungeon, boolean manual) {
        RuntimeState state = states[accountIndex];
        if (state.dungeonRecoveryAttempts >= DUNGEON_MAX_RECOVERY_ATTEMPTS) {
            continueAfterDungeonVerificationFailure(accountIndex, dungeon, manual,
                    dungeon + "连续三次网络恢复后仍无进展");
            return;
        }
        state.dungeonRecoveryAttempts++;
        state.dungeonStarted = false;
        clearDungeonRuntimeEvidence(state);
        state.dungeonStartedAt = System.currentTimeMillis();
        state.dungeonLastProgressAt = state.dungeonStartedAt;
        // The pre-dungeon storage and prestige steps already succeeded.  Keep their indexes so a
        // network recovery only reloads the helper and re-enters the current dungeon.
        state.storagePreparedDungeonIndex = state.dungeonIndex;
        state.prestigePreparedDungeonIndex = state.dungeonIndex;
        updateState(accountIndex, dungeon + "10分钟无进展，网络恢复第"
                + state.dungeonRecoveryAttempts + "/3次：刷新并重新进入副本");
        host.prepareAutomation(accountIndex, false);
        host.openAfk(accountIndex);
        postTask(accountIndex, () -> runDungeonQueue(accountIndex, manual, true), 4_000L);
    }

    private void continueAfterDungeonVerificationFailure(int accountIndex, String dungeon,
                                                          boolean manual, String reason) {
        RuntimeState state = states[accountIndex];
        state.dungeonStartLastFailureStatus = state.dungeonStartVerificationStatus;
        state.dungeonStartLastFailureDungeon = dungeon;
        state.dungeonStartLastFailureReason = reason;
        state.dungeonStartLastFailureEvidenceHistory.clear();
        state.dungeonStartLastFailureEvidenceHistory.addAll(
                state.dungeonStartEvidenceTracker.history());
        state.dailyRoutineFailureStep = "dungeon_start_verification";
        state.dailyRoutineFailureReason = reason;
        state.skippedDungeons.add(dungeon + "（启动未验证）");
        state.dungeonIndex++;
        state.dungeonStarted = false;
        state.dungeonStartedAt = System.currentTimeMillis();
        state.dungeonLastProgressAt = state.dungeonStartedAt;
        state.dungeonRecoveryAttempts = 0;
        state.storagePreparedDungeonIndex = -1;
        state.prestigePreparedDungeonIndex = -1;
        updateState(accountIndex, reason + "；已记录诊断并继续任务领奖与返回挂机流程");
        postTask(accountIndex, () -> runCurrentDungeon(accountIndex,
                host.requireWebView(accountIndex), manual, 0), 800L);
    }

    private void acceptDailyTasksBeforeDungeons(int accountIndex, WebView view,
                                                  Runnable continuation, int attempt) {
        host.expectDailyTaskConfirmation(accountIndex);
        String script = "(function(){const visible=e=>e&&e.getClientRects().length>0;"
                + "const clean=e=>(e?.textContent||'').replace(/\\s+/g,'').trim();"
                + "const modal=Array.from(document.querySelectorAll('.task-modal,[role=dialog],.uni-popup__wrapper'))"
                + ".find(e=>visible(e)&&clean(e).includes('任务列表'));"
                + "if(!modal){const task=Array.from(document.querySelectorAll('[name=\"任务\"],button,[role=button],uni-button,view,uni-view,a,div,span'))"
                + ".filter(visible).filter(e=>/^(?:📋)?任务$/.test(clean(e))||(e.getAttribute('name')||'')==='任务')"
                + ".sort((a,b)=>a.getBoundingClientRect().width*a.getBoundingClientRect().height-b.getBoundingClientRect().width*b.getBoundingClientRect().height)[0];"
                + "if(!task)return 'missing';task.click();return 'opened';}"
                + "const daily=Array.from(modal.querySelectorAll('button,[role=tab],view,div,span'))"
                + ".filter(visible).find(e=>clean(e).startsWith('日常任务'));"
                + "if(daily&&!/active|selected/.test(daily.className||'')){daily.click();return 'daily_clicked';}"
                + "const loading=modal.querySelector('.task-tabs-hint');if(loading&&visible(loading))return 'loading';"
                + "const items=modal.querySelectorAll('.task-items .task-item').length;"
                + "const accept=Array.from(modal.querySelectorAll('button,[role=button],uni-button,view'))"
                + ".filter(visible).find(e=>clean(e)==='一键接受');"
                + "if(accept&&!accept.disabled){accept.click();return 'accepted|'+items;}"
                + "if(daily&&/active|selected/.test(daily.className||''))return 'no_accept|'+items;"
                + "return 'loading';})()";
        evaluateTask(accountIndex, view, script, encoded -> {
            String result = decodeString(encoded);
            if (result.startsWith("accepted|")) {
                RuntimeState state = states[accountIndex];
                state.dailyTaskPageLoaded = true;
                state.dailyTaskCandidateCount = parseResultCount(result);
                state.dailyTaskNoAcceptStableChecks = 0;
                updateState(accountIndex, "已确认一键接受，正在等待页面更新");
                postTask(accountIndex, () -> verifyDailyTasksAccepted(
                    accountIndex, view, continuation, 0), 2_000L);
            } else if (result.startsWith("no_accept|")) {
                RuntimeState state = states[accountIndex];
                state.dailyTaskPageLoaded = true;
                state.dailyTaskCandidateCount = parseResultCount(result);
                state.dailyTaskNoAcceptStableChecks++;
                if (DailyRoutineVerificationPolicy.dailyNoActionVerified(
                        state.dailyTaskNoAcceptStableChecks)) {
                    state.dailyTaskAcceptVerified = true;
                    state.dailyTaskAcceptedCount = 0;
                    preferences.edit().putLong(PREF_DAILY_TASK_LAST + accountIndex,
                            System.currentTimeMillis()).apply();
                    updateState(accountIndex, "日常任务页已连续三次确认无待接受项");
                    closeTaskModalAndContinue(accountIndex, view, continuation);
                } else {
                    updateState(accountIndex, "日常任务页尚无一键接受按钮，等待页面稳定（"
                            + state.dailyTaskNoAcceptStableChecks + "/3）");
                    postTask(accountIndex, () -> acceptDailyTasksBeforeDungeons(
                            accountIndex, view, continuation, attempt + 1), 2_000L);
                }
            } else if (("opened".equals(result) || "daily_clicked".equals(result)
                    || "missing".equals(result) || "loading".equals(result)) && attempt < 12) {
                postTask(accountIndex, () -> acceptDailyTasksBeforeDungeons(
                        accountIndex, view, continuation, attempt + 1), 2_000L);
            } else {
                RuntimeState state = states[accountIndex];
                state.dailyTaskAcceptTimedOut = true;
                state.dailyRoutineFailureStep = "daily_task_accept_timeout";
                state.dailyRoutineFailureReason = "一键接受日常任务30秒超时，已跳过并继续后续阶段";
                updateState(accountIndex, state.dailyRoutineFailureReason);
                closeTaskModalAndContinue(accountIndex, view, continuation);
            }
        });
    }

    private void verifyDailyTasksAccepted(int accountIndex, WebView view,
                                          Runnable continuation, int attempt) {
        host.expectDailyTaskConfirmation(accountIndex);
        String script = "(function(){const visible=e=>e&&e.getClientRects().length>0;"
                + "const clean=e=>(e?.textContent||'').replace(/\\s+/g,'').trim();"
                + "const modal=Array.from(document.querySelectorAll('.task-modal,[role=dialog],.uni-popup__wrapper'))"
                + ".find(e=>visible(e)&&clean(e).includes('任务列表'));"
                + "if(!modal)return 'missing';"
                + "const daily=Array.from(modal.querySelectorAll('button,[role=tab],view,div,span'))"
                + ".filter(visible).find(e=>clean(e).startsWith('日常任务'));"
                + "if(daily&&!/active|selected/.test(daily.className||'')){daily.click();return 'daily_clicked';}"
                + "const loading=modal.querySelector('.task-tabs-hint');if(loading&&visible(loading))return 'loading';"
                + "const items=modal.querySelectorAll('.task-items .task-item').length;"
                + "const accept=Array.from(modal.querySelectorAll('button,[role=button],uni-button,view'))"
                + ".filter(visible).find(e=>clean(e)==='一键接受');"
                + "if(accept&&!accept.disabled){accept.click();return 'retry';}"
                + "return 'verified|'+items;})()";
        evaluateTask(accountIndex, view, script, encoded -> {
            String result = decodeString(encoded);
            if ("retry".equals(result) && attempt < 8) {
                states[accountIndex].dailyTaskNoAcceptStableChecks = 0;
                updateState(accountIndex, "日常任务页仍有待接受项，正在重试");
                postTask(accountIndex, () -> verifyDailyTasksAccepted(
                        accountIndex, view, continuation, attempt + 1), 2_000L);
            } else if (("daily_clicked".equals(result) || "missing".equals(result)
                    || "loading".equals(result)) && attempt < 12) {
                postTask(accountIndex, () -> verifyDailyTasksAccepted(
                        accountIndex, view, continuation, attempt + 1), 2_000L);
            } else {
                if (result.startsWith("verified|")) {
                    RuntimeState state = states[accountIndex];
                    state.dailyTaskPageLoaded = true;
                    state.dailyTaskNoAcceptStableChecks++;
                    if (!DailyRoutineVerificationPolicy.acceptedAfterClickVerified(
                            state.dailyTaskNoAcceptStableChecks) && attempt < 12) {
                        updateState(accountIndex, "一键接受后等待任务列表稳定（"
                                + state.dailyTaskNoAcceptStableChecks + "/2）");
                        postTask(accountIndex, () -> verifyDailyTasksAccepted(
                                accountIndex, view, continuation, attempt + 1), 2_000L);
                    } else {
                        state.dailyTaskAcceptVerified = true;
                        state.dailyTaskAcceptedCount = Math.max(0,
                                state.dailyTaskCandidateCount);
                        preferences.edit().putLong(PREF_DAILY_TASK_LAST + accountIndex,
                                System.currentTimeMillis()).apply();
                        updateState(accountIndex, "日常任务一键接受已连续两次验证");
                        closeTaskModalAndContinue(accountIndex, view, continuation);
                    }
                } else {
                    RuntimeState state = states[accountIndex];
                    state.dailyTaskAcceptTimedOut = true;
                    state.dailyRoutineFailureStep = "daily_task_accept_timeout";
                    state.dailyRoutineFailureReason = "一键接受日常任务30秒超时，已跳过并继续后续阶段";
                    updateState(accountIndex, state.dailyRoutineFailureReason);
                    closeTaskModalAndContinue(accountIndex, view, continuation);
                }
            }
        });
    }

    private int parseResultCount(String result) {
        int separator = result.lastIndexOf('|');
        if (separator < 0) return -1;
        try { return Integer.parseInt(result.substring(separator + 1)); }
        catch (NumberFormatException ignored) { return -1; }
    }

    private void failDailyRoutine(int accountIndex, String step, String reason) {
        RuntimeState state = states[accountIndex];
        state.dailyRoutineFailureStep = step;
        state.dailyRoutineFailureReason = reason;
        finish(accountIndex, "daily_routine", "error", reason, state.manualRun);
    }

    private void closeTaskModalAndContinue(int accountIndex, WebView view, Runnable continuation) {
        view.evaluateJavascript("(function(){const visible=e=>e&&e.getClientRects().length>0;"
                + "const modal=Array.from(document.querySelectorAll('.task-modal,[role=dialog],.uni-popup__wrapper'))"
                + ".find(e=>visible(e)&&(e.textContent||'').replace(/\\s+/g,'').includes('任务列表'));"
                + "const close=modal?.querySelector('.task-close');if(close)close.click();return true;})()", null);
        postTask(accountIndex, continuation, 700L);
    }

    private void preparePrestigeBeforeDungeon(int accountIndex, WebView view,
                                               Runnable continuation, boolean manual,
                                               int attempt) {
        String script = "(function(){const visible=e=>e&&e.getClientRects().length>0;"
                + "const clean=e=>(e?.textContent||'').replace(/\\s+/g,'').trim();"
                + "const modal=Array.from(document.querySelectorAll('.pack-modal')).find(visible);"
                + "if(modal)return 'ready';"
                + "const bag=Array.from(document.querySelectorAll('button,[role=button],uni-button,view,a'))"
                + ".filter(visible).find(e=>clean(e)==='🎒背包'||clean(e)==='背包');"
                + "if(!bag)return 'missing';bag.click();return 'opened';})()";
        evaluateTask(accountIndex, view, script, encoded -> {
            String result = decodeString(encoded);
            if ("ready".equals(result)) {
                usePrestigeItems(accountIndex, view, manual, 0, continuation);
            } else if (("opened".equals(result) || "missing".equals(result)) && attempt < 8) {
                postTask(accountIndex, () -> preparePrestigeBeforeDungeon(accountIndex, view,
                        continuation, manual, attempt + 1), 700L);
            } else {
                updateState(accountIndex, "未找到挂机辅助背包，已跳过威望道具并继续副本");
                postTask(accountIndex, continuation, 400L);
            }
        });
    }

    private void clickDungeonStart(int accountIndex, WebView view, String dungeon,
                                   boolean manual, int attempt) {
        boolean worldBoss = WorldBossSchedule.isWorldBoss(dungeon);
        String dungeonLiteral = JSONObject.quote(dungeon);
        String script = "(function(){const visible=e=>e&&e.getClientRects().length>0;"
                + "const clean=e=>(e?.textContent||'').replace(/\\s+/g,'');"
                + "const select=Array.from(document.querySelectorAll('select')).find(s=>Array.from(s.options).some(o=>(o.textContent||'').includes(" + dungeonLiteral + ")));"
                + "const root=select?.closest('.hang-config,.afk-config,.config-card,.card,section,form')||select?.parentElement?.parentElement||document;"
                + "const controls=Array.from(root.querySelectorAll('button,[role=button],uni-button,view')).filter(visible);"
                + "if(controls.some(e=>/停止挂机|停止副本/.test(clean(e))))return 'running';"
                + "const start=controls.find(e=>/开始挂机|开始挑战|^挑战$/.test(clean(e)));"
                + "if(!start)return 'missing';"
                + "if(!select||!(select.selectedOptions[0]?.textContent||'').includes("
                + dungeonLiteral + "))return 'selection_changed';"
                + "if(start.disabled||start.getAttribute('aria-disabled')==='true'){"
                + (worldBoss ? "return 'start_disabled';}" :
                  "start.disabled=false;start.removeAttribute('disabled');start.removeAttribute('aria-disabled');"
                + "start.classList.remove('disabled','is-disabled');start.click();return 'forced_clicked';}")
                + "start.click();return 'clicked';})()";
        evaluateTask(accountIndex, view, script, encoded -> {
            String result = decodeString(encoded);
            if ("running".equals(result)) {
                postTask(accountIndex, () -> verifyDungeonStarted(
                        accountIndex, view, dungeon, manual, 0), 500L);
            } else if ("clicked".equals(result) || "forced_clicked".equals(result)) {
                if (worldBoss) updateState(accountIndex, dungeon + "已点击开始，等待运行证据");
                if ("forced_clicked".equals(result)) {
                    updateState(accountIndex, dungeon
                            + "仅有普通攻击，已绕过网站错误的禁用状态并尝试启动");
                }
                postTask(accountIndex, () -> verifyDungeonStarted(
                        accountIndex, view, dungeon, manual, 0), 1_500L);
            } else if (attempt < 4) {
                postTask(accountIndex, () -> clickDungeonStart(
                        accountIndex, view, dungeon, manual, attempt + 1), 700L);
            } else {
                String reason = dungeon + "启动前检查失败：" + result;
                if (worldBoss) continueAfterDungeonVerificationFailure(
                        accountIndex, dungeon, manual, reason);
                else finish(accountIndex, states[accountIndex].task, "error", reason, manual);
            }
        });
    }

    private void verifyDungeonStarted(int accountIndex, WebView view, String dungeon,
                                      boolean manual, int attempt) {
        String dungeonLiteral = JSONObject.quote(dungeon);
        String script = "(function(){const visible=e=>e&&e.getClientRects().length>0;"
                + "const clean=e=>(e?.textContent||'').replace(/\\s+/g,'');"
                + "const select=Array.from(document.querySelectorAll('select')).find(s=>Array.from(s.options).some(o=>(o.textContent||'').includes(" + dungeonLiteral + ")));"
                + "const option=select?Array.from(select.options).find(o=>(o.textContent||'').includes(" + dungeonLiteral + ")):null;"
                + "const root=select?.closest('.hang-config,.afk-config,.config-card,.card,section,form')||select?.parentElement?.parentElement||document;"
                + "const controls=Array.from(root.querySelectorAll('button,[role=button],uni-button,view')).filter(visible);"
                + "const stop=controls.some(e=>/停止挂机|停止副本/.test(clean(e)));"
                + "const start=controls.find(e=>clean(e).includes('开始挂机'));"
                + "const selected=!!(select&&option&&(select.selectedIndex===option.index||select.value===option.value));"
                + "const running=!!root.querySelector('[aria-busy=true],[aria-pressed=true],[data-status=running],[data-state=running],.is-running,.running');"
                + "const startDisabled=!!(start&&(start.disabled||start.getAttribute('aria-disabled')==='true'||start.classList.contains('is-disabled')));"
                + "const progress=Array.from(root.querySelectorAll('[role=status],.status,.progress,[class*=progress]')).filter(visible).some(e=>/运行中|挂机中|战斗中|进行中/.test(clean(e)));"
                + "return JSON.stringify({selectedDungeon:selected,stopControl:stop,runningState:running,startDisabled:startDisabled,progressMarker:progress});})()";
        evaluateTask(accountIndex, view, script, encoded -> {
            DungeonRunEvidence evidence = parseDungeonRunEvidence(encoded);
            RuntimeState state = states[accountIndex];
            state.dungeonStartEvidenceTracker.record(
                    state.dungeonRecoveryAttempts, attempt, evidence);
            state.dungeonLastEvidence = state.dungeonStartEvidenceTracker.diagnostic();
            boolean worldBoss = WorldBossSchedule.isWorldBoss(dungeon);
            boolean confirmed = worldBoss
                    ? evidence.selectedDungeon && evidence.stopControl
                    : evidence.confirmsStarted();
            if (confirmed) {
                state.dungeonStartVerificationStatus = "confirmed_started";
                markDungeonStarted(accountIndex, view, dungeon, manual);
            } else if (attempt < (worldBoss ? 18 : 6)) {
                postTask(accountIndex, () -> verifyDungeonStarted(
                        accountIndex, view, dungeon, manual, attempt + 1), 1_500L);
            } else {
                if (worldBoss) {
                    state.dungeonStartVerificationStatus = "unconfirmed";
                    continueAfterDungeonVerificationFailure(accountIndex, dungeon, manual,
                            dungeon + "启动点击后未确认运行；" + state.dungeonLastEvidence);
                    return;
                }
                if (state.dungeonRecoveryAttempts < DUNGEON_MAX_RECOVERY_ATTEMPTS) {
                    state.dungeonRecoveryAttempts++;
                    state.dungeonStarted = false;
                    state.dungeonStartedAt = System.currentTimeMillis();
                    state.dungeonLastProgressAt = state.dungeonStartedAt;
                    updateState(accountIndex, dungeon + "未显示停止挂机，正在重新核对页面（"
                            + state.dungeonRecoveryAttempts + "/3）");
                    host.prepareAutomation(accountIndex, false);
                    host.openAfk(accountIndex);
                    postTask(accountIndex, () -> runDungeonQueue(
                            accountIndex, manual, true), 4_000L);
                } else {
                    DungeonStartEvidenceTracker.Outcome outcome =
                            state.dungeonStartEvidenceTracker.outcome();
                    state.dungeonStartVerificationStatus = outcome
                            == DungeonStartEvidenceTracker.Outcome.EXPLICIT_NOT_STARTED
                            ? "explicit_not_started" : "unconfirmed";
                    String conclusion = outcome
                            == DungeonStartEvidenceTracker.Outcome.EXPLICIT_NOT_STARTED
                            ? "页面在三轮刷新后仍明确显示未启动"
                            : "三轮刷新后仍无法确认是否已启动";
                    continueAfterDungeonVerificationFailure(accountIndex, dungeon, manual,
                            dungeon + conclusion + "；探测历史："
                                    + state.dungeonStartEvidenceTracker.diagnostic());
                }
            }
        });
    }

    private void finishDungeonsWithInventory(int accountIndex, boolean manual) {
        RuntimeState state = states[accountIndex];
        String prefix = state.dungeonCompletionMessage.isBlank()
                ? "副本队列已完成" : state.dungeonCompletionMessage;
        String completedMessage = prefix + "，剩余装备已自动穿戴";
        state.dungeonCompletionMessage = "";
        updateState(accountIndex, completedMessage + "，正在读取每日背包物资");
        host.prepareAutomation(accountIndex, false);
        host.openAfk(accountIndex);
        postTask(accountIndex, () -> runInventorySnapshot(accountIndex, manual, false,
                () -> {
                    if (!"ok".equals(preferences.getString(PREF_INVENTORY_STATUS + accountIndex, ""))) {
                        finish(accountIndex, "dungeon_queue", "error",
                                "背包检查：" + preferences.getString(PREF_INVENTORY_ERROR + accountIndex,
                                        "当前页面未提供背包快照"), manual);
                        return;
                    }
                    restoreAfkAndRunTemple(accountIndex, manual, completedMessage);
                }), 4_000L);
    }

    private void startFinalEquipmentAndInventory(int accountIndex, boolean manual,
                                                  String completedMessage) {
        RuntimeState state = states[accountIndex];
        state.task = "dungeon_queue";
        state.petEquipmentRecoveryReloaded = false;
        state.dungeonCompletionMessage = completedMessage;
        state.orientationRecoveryClicked = false;
        updateState(accountIndex, completedMessage + "，正在一键穿戴剩余装备");
        host.prepareAutomation(accountIndex, true);
        host.openHome(accountIndex);
        List<String> equipment = parseEquipmentItems(equipmentItemsText(accountIndex));
        postTask(accountIndex, () -> preparePetEquipment(accountIndex,
                equipment, true,
                PetEquipmentNext.DUNGEON_FINISH_EQUIP_TO_INVENTORY, manual, 0), 4_000L);
    }

    private void markDungeonStarted(int accountIndex, WebView view, String dungeon,
                                    boolean manual) {
        RuntimeState state = states[accountIndex];
        state.dungeonStarted = true;
        state.dungeonStartedAt = System.currentTimeMillis();
        state.dungeonLastProgressAt = state.dungeonStartedAt;
        updateState(accountIndex, dungeon + "已开始，正在监控副本完成");
        postTask(accountIndex, () -> runCurrentDungeon(
                accountIndex, view, manual, 0), DUNGEON_CHECK_INTERVAL_MS);
    }

    private DungeonRunEvidence parseDungeonRunEvidence(String encoded) {
        JSONObject value = decodeObject(encoded);
        if (value == null) {
            return new DungeonRunEvidence(false, false, false, false, false);
        }
        return new DungeonRunEvidence(
                value.optBoolean("selectedDungeon", false),
                value.optBoolean("stopControl", false),
                value.optBoolean("runningState", false),
                value.optBoolean("startDisabled", false),
                value.optBoolean("progressMarker", false));
    }

    private void clearDungeonRuntimeEvidence(RuntimeState state) {
        state.dungeonLastEvidence = "";
        state.dungeonStartEvidenceTracker.reset();
        state.dungeonStartVerificationStatus = "not_started";
        state.dungeonStartVerificationDungeon = "";
    }

    private void requestTempleConfirmation(int accountIndex, String completedMessage,
                                           boolean manual) {
        RuntimeState state = states[accountIndex];
        state.awaitingTempleConfirmation = true;
        state.confirmationCompletionMessage = completedMessage;
        state.confirmationMessage = completedMessage + "，是否转到" + returnHangMap(accountIndex)
                + "手动挂机？";
        state.confirmationDeadlineAt = System.currentTimeMillis() + TEMPLE_CONFIRM_TIMEOUT_MS;
        updateState(accountIndex, "等待确认是否进入" + returnHangMap(accountIndex)
                + "（30秒后自动进入）");
        host.requestTempleConfirmation(accountIndex, state.confirmationMessage,
                state.confirmationDeadlineAt);
        postTask(accountIndex, () -> {
            RuntimeState current = states[accountIndex];
            if (current.awaitingTempleConfirmation
                    && System.currentTimeMillis() >= current.confirmationDeadlineAt) {
                resolveTempleConfirmation(accountIndex, true);
            }
        }, TEMPLE_CONFIRM_TIMEOUT_MS + 250L);
    }

    private void restoreAfkAndRunTemple(int accountIndex, boolean manual,
                                        String completedMessage) {
        WebView view;
        try {
            view = host.requireWebView(accountIndex);
        } catch (RuntimeException error) {
            finish(accountIndex, states[accountIndex].task, "error",
                    "账号页面未就绪", manual);
            return;
        }
        updateState(accountIndex, completedMessage + "，正在进入" + returnHangMap(accountIndex));
        states[accountIndex].templeStoragePrepared = false;
        host.prepareAutomation(accountIndex, false);
        host.openAfk(accountIndex);
        postTask(accountIndex, () -> runTempleGuard(accountIndex, manual, true), 4_000L);
    }

    private void restoreAfkAfterOperation(int accountIndex, WebView view, boolean manual,
                                          String completedMessage) {
        updateState(accountIndex, completedMessage + "，正在返回挂机辅助");
        host.prepareAutomation(accountIndex, false);
        host.openAfk(accountIndex);
        postTask(accountIndex, () -> runTempleGuard(accountIndex, manual, true), 4_000L);
    }

    private void completeAvailableTasksAfterDungeons(int accountIndex, WebView view,
                                                      Runnable continuation, int attempt,
                                                      int maxAttempts) {
        String script = CompletedTaskPageScript.SCRIPT;
        evaluateTask(accountIndex, view, script, encoded -> {
            String result = decodeString(encoded);
            if (BuildConfig.LOCAL_DEV_ENABLED) host.onTaskPageProbe(accountIndex, result);
            if (result.startsWith("completed_verified|")) {
                RuntimeState state = states[accountIndex];
                activeCompletableEvidence(state).recordCompleted();
                updateState(accountIndex, "已确认领取可完成任务："
                        + result.substring("completed_verified|".length()));
                if (attempt < maxAttempts) {
                    postTask(accountIndex, () -> completeAvailableTasksAfterDungeons(
                            accountIndex, view, continuation, attempt + 1,
                            maxAttempts), 1_500L);
                } else {
                    markCompletableTimeoutAndContinue(accountIndex, continuation,
                            "达到最大操作次数，尚未完成最终复核");
                }
            } else if (result.startsWith("action_clicked|")) {
                updateState(accountIndex, "已点击领取，正在等待确认任务从可完成列表消失："
                        + result.substring("action_clicked|".length()));
                if (attempt < maxAttempts) {
                    postTask(accountIndex, () -> completeAvailableTasksAfterDungeons(
                            accountIndex, view, continuation, attempt + 1,
                            maxAttempts), 1_200L);
                } else {
                    markCompletableTimeoutAndContinue(accountIndex, continuation,
                            "已点击领取，但未获得页面移除任务的证据");
                }
            } else if (result.startsWith("task_selected|")) {
                activeCompletableEvidence(states[accountIndex]).recordFound(
                        result.substring("task_selected|".length()));
                updateState(accountIndex, "已选择可完成任务："
                        + result.substring("task_selected|".length()));
                postTask(accountIndex, () -> completeAvailableTasksAfterDungeons(
                        accountIndex, view, continuation, attempt + 1,
                        maxAttempts), 900L);
            } else if ("retry|waiting_for_afk".equals(result) && attempt == 0) {
                host.openAfk(accountIndex);
                postTask(accountIndex, () -> completeAvailableTasksAfterDungeons(
                        accountIndex, view, continuation, attempt + 1, maxAttempts), 2_000L);
            } else if (result.startsWith("retry|") && attempt < maxAttempts) {
                updateState(accountIndex, "正在等待可完成任务页面："
                        + result.substring("retry|".length()));
                postTask(accountIndex, () -> completeAvailableTasksAfterDungeons(
                        accountIndex, view, continuation, attempt + 1,
                        maxAttempts), 800L);
            } else if ("done".equals(result)) {
                RuntimeState state = states[accountIndex];
                int emptyStableChecks = activeCompletableEvidence(state).recordEmptyProbe();
                if (DailyRoutineVerificationPolicy.completableScanVerified(
                        emptyStableChecks)) {
                    verifyTaskScanWithApi(accountIndex, view, continuation);
                } else if (attempt < maxAttempts) {
                    updateState(accountIndex, "可完成任务列表首次为空，等待页面稳定后复核");
                    postTask(accountIndex, () -> completeAvailableTasksAfterDungeons(
                            accountIndex, view, continuation, attempt + 1,
                            maxAttempts), 1_000L);
                } else {
                    markCompletableTimeoutAndContinue(accountIndex, continuation,
                            "列表仅完成一次空结果探测，未达到稳定复核条件");
                }
            } else {
                boolean waitingTimedOut = DailyRoutineVerificationPolicy
                        .isLoadingTransition(result);
                markCompletableFailureAndContinue(accountIndex, continuation, result,
                        waitingTimedOut);
            }
        });
    }

    private void verifyTaskScanWithApi(int accountIndex, WebView view, Runnable continuation) {
        RuntimeState state = states[accountIndex];
        long epoch = state.epoch.current();
        CompletableTaskEvidence evidence = activeCompletableEvidence(state);
        java.util.function.IntConsumer finishScan = remaining -> {
            if (stopped || !state.busy || !state.epoch.isCurrent(epoch)
                    || activeCompletableEvidence(state) != evidence) return;
            if (remaining > 0) {
                markCompletableTimeoutAndContinue(accountIndex, continuation,
                        "接口仍显示 " + remaining + " 项可完成任务，网页领取未完全核验");
                return;
            }
            evidence.verifyNoRemaining();
            postTask(accountIndex, continuation, 400L);
        };
        if (BuildConfig.LOCAL_DEV_ENABLED && host.offlineDebugFixture()) {
            // 模拟页面没有游戏会话，禁止借用任何登录态或访问真实游戏接口。
            finishScan.accept(-1);
            return;
        }
        evaluateTask(accountIndex, view, AfkApiClient.SESSION_EXTRACTION_SCRIPT, encoded -> {
            JSONObject session = decodeObject(encoded);
            AfkApiClient.Session credentials = session == null ? null : new AfkApiClient.Session(
                    session.optString("token"), session.optString("uid"));
            if (credentials == null || !credentials.isValid()) {
                finishScan.accept(-1);
                return;
            }
            afkApiClient.observeAcceptedTasks(credentials, result ->
                    handler.post(() -> finishScan.accept(result.completableTaskCount)));
        });
    }

    private void markCompletableTimeoutAndContinue(int accountIndex, Runnable continuation,
                                                    String detail) {
        RuntimeState state = states[accountIndex];
        CompletableTaskEvidence evidence = activeCompletableEvidence(state);
        evidence.timedOut(detail);
        String message = "领取完成任务奖励超时，已保留失败证据并继续后续阶段："
                + detail;
        if ("main".equals(state.activeCompletablePhase)) {
            state.dailyRoutineFailureStep = "completable_task_timeout";
            state.dailyRoutineFailureReason = message;
        }
        updateState(accountIndex, message);
        postTask(accountIndex, continuation, 400L);
    }

    private void markCompletableFailureAndContinue(int accountIndex, Runnable continuation,
                                                    String detail, boolean timedOut) {
        if (timedOut) {
            markCompletableTimeoutAndContinue(accountIndex, continuation, detail);
            return;
        }
        RuntimeState state = states[accountIndex];
        CompletableTaskEvidence evidence = activeCompletableEvidence(state);
        evidence.failed(detail);
        String message = "领取完成任务奖励扫描失败，已保留诊断并继续后续阶段："
                + detail;
        if ("main".equals(state.activeCompletablePhase)) {
            state.dailyRoutineFailureStep = "completable_task_scan_failed";
            state.dailyRoutineFailureReason = message;
        }
        updateState(accountIndex, message);
        postTask(accountIndex, continuation, 400L);
    }

    private void runAutoCaptureStep(int accountIndex, WebView view) {
        RuntimeState state = states[accountIndex];
        if (stopped || !state.busy || !"auto_capture".equals(state.task)) return;
        String mapLiteral = JSONObject.quote(captureMap(accountIndex));
        String script = "(function(){const inView=e=>{if(!e)return false;const r=e.getBoundingClientRect();"
                + "return r.width>0&&r.height>0&&r.right>0&&r.bottom>0&&r.left<innerWidth&&r.top<innerHeight;};"
                + "const clean=e=>(e?.textContent||'').replace(/\\s+/g,'').trim();"
                + "const body=(document.body.innerText||'').replace(/\\s+/g,'');"
                + "const controls=Array.from(document.querySelectorAll('button,uni-button,[role=button],view,uni-view,div,span')).filter(inView);"
                + "const clickBattlePoint=(rx,ry)=>{const box=document.querySelector('.battle-box');if(!box)return false;"
                + "const r=box.getBoundingClientRect(),x=r.left+r.width*rx,y=r.top+r.height*ry;"
                + "const e=document.elementFromPoint(x,y);if(!e)return false;e.dispatchEvent(new MouseEvent('click',{bubbles:true,clientX:x,clientY:y}));return true;};"
                + "if(/战斗(?:胜利|失败)|捕捉成功/.test(body)&&body.includes('继续探险')){"
                + "const next=controls.find(e=>clean(e)==='继续探险');if(next)next.click();else clickBattlePoint(.38,.73);return 'continue_clicked';}"
                + "const auto=document.querySelector('[name=\"自动攻击\"]'),catchBtn=document.querySelector('[name=\"捕捉\"]');"
                + "if(auto&&catchBtn&&document.querySelector('.battle-box')){"
                + "const menu=Array.from(document.querySelectorAll('.jineng-list .li,.jineng-list button,.jineng-list uni-button')).filter(inView);"
                + (state.captureAutoAttackEnabled ? ""
                : "const enable=menu.find(e=>/^自动攻击/.test(clean(e)));if(enable){enable.click();return 'auto_enabled';}"
                        + "auto.click();return 'auto_menu_opened';")
                + (state.captureAttemptedThisBattle
                ? "const ball=menu.find(e=>/精灵球/.test(clean(e))&&!/没有可用/.test(clean(e)));if(ball){ball.click();return 'ball_used';}return 'fighting';"
                : "catchBtn.click();return 'capture_clicked';")
                + "}"
                + "const fight=Array.from(document.querySelectorAll('[name=\"战斗\"]')).find(inView);"
                + "if(fight){fight.click();return 'battle_started';}"
                + "const target=Array.from(document.querySelectorAll('[name]')).find(e=>inView(e)&&e.getAttribute('name')===" + mapLiteral + ");"
                + "if(target){target.click();return 'map_clicked';}"
                + "const adventure=Array.from(document.querySelectorAll('[name=\"野外探险\"],.nav-btn.bg1')).find(inView);"
                + "if(adventure){adventure.click();return 'adventure_clicked';}return 'loading';})()";
        evaluateTask(accountIndex, view, script, encoded -> {
            String result = decodeString(encoded);
            long delay = ADVENTURE_STEP_DELAY_MS;
            if ("auto_enabled".equals(result)) {
                state.captureAutoAttackEnabled = true;
                state.adventureRecoverySteps = 0;
                updateState(accountIndex, "自动攻击已开启；本次进入仅触发一次");
                delay = 900L;
            } else if ("capture_clicked".equals(result)) {
                state.captureAttemptedThisBattle = true;
                state.adventureRecoverySteps = 0;
                updateState(accountIndex, "第" + (state.captureRounds + 1)
                        + "场已触发一次捕捉，正在检查可用精灵球");
                delay = 300L;
            } else if ("ball_used".equals(result)) {
                state.adventureRecoverySteps = 0;
                updateState(accountIndex, "已点击可用精灵球，不等待结算");
                delay = 700L;
            } else if ("continue_clicked".equals(result)) {
                state.captureRounds++;
                state.captureAttemptedThisBattle = false;
                state.adventureRecoverySteps = 0;
                updateState(accountIndex, "已进入下一场自动战斗（累计"
                        + state.captureRounds + "场）");
                delay = 700L;
            } else if ("battle_started".equals(result)) {
                state.captureAttemptedThisBattle = false;
                state.adventureRecoverySteps = 0;
                updateState(accountIndex, "战斗页面加载中，等待自动攻击与捕捉控件");
                delay = 700L;
            } else if ("auto_menu_opened".equals(result)
                    || "map_clicked".equals(result)
                    || "adventure_clicked".equals(result)
                    || "fighting".equals(result)) {
                state.adventureRecoverySteps = 0;
            } else {
                state.adventureRecoverySteps++;
                if (state.adventureRecoverySteps >= ADVENTURE_RECOVERY_STEPS) {
                    state.adventureRecoverySteps = 0;
                    state.captureAutoAttackEnabled = false;
                    state.captureAttemptedThisBattle = false;
                    updateState(accountIndex, "页面长时间未就绪，已返回首页恢复自动捕捉");
                    host.openHome(accountIndex);
                    delay = 2_000L;
                }
            }
            postTask(accountIndex, () -> runAutoCaptureStep(accountIndex, view), delay);
        });
    }

    private void runTowerStep(int accountIndex, WebView view) {
        RuntimeState state = states[accountIndex];
        if (stopped || !state.busy || !"tower_battle".equals(state.task)) return;
        String script = "(function(){const inView=e=>{if(!e)return false;const r=e.getBoundingClientRect();"
                + "return r.width>0&&r.height>0&&r.right>0&&r.bottom>0&&r.left<innerWidth&&r.top<innerHeight;};"
                + "const clean=e=>(e?.textContent||'').replace(/\\s+/g,'').trim();"
                + "const body=(document.body.innerText||'').replace(/\\s+/g,'');"
                + "if(/战斗(?:胜利|失败)/.test(body))return body.includes('战斗胜利')?'complete':'failed';"
                + "const auto=document.querySelector('[name=\"自动攻击\"]'),settings=document.querySelector('[name=\"攻击设置\"]');"
                + "if(auto&&settings&&document.querySelector('.battle-box')){"
                + "const menu=Array.from(document.querySelectorAll('.jineng-list .li,.jineng-list button,.jineng-list uni-button')).filter(inView);"
                + (state.towerSkillSelected ? ""
                : "const skills=menu.filter(e=>!/^自动攻击/.test(clean(e))&&!/^关闭自动战斗/.test(clean(e)));"
                        + "if(skills.length>=2){skills[1].click();return 'skill_selected|'+clean(skills[1]);}"
                        + "settings.click();return 'skill_menu_opened';")
                + (state.towerSkillSelected && !state.towerAutoAttackEnabled
                ? "const enable=menu.find(e=>/^自动攻击/.test(clean(e)));if(enable){enable.click();return 'auto_enabled';}"
                        + "auto.click();return 'auto_menu_opened';"
                : "")
                + (state.towerAutoAttackEnabled ? "return 'fighting';" : "")
                + "}"
                + "const fight=Array.from(document.querySelectorAll('[name=\"战斗\"]')).find(inView);"
                + "if(fight){if(/剩余挑战次数[:：]?0次/.test(body))return 'no_attempts';fight.click();return 'battle_started';}"
                + "const tower=Array.from(document.querySelectorAll('[name=\"通天塔\"]')).find(inView);"
                + "if(tower){tower.click();return 'tower_clicked';}"
                + "const nextMap=Array.from(document.querySelectorAll('.map-btn2')).find(inView);"
                + "if(nextMap){nextMap.click();return 'next_map_clicked';}"
                + "const adventure=Array.from(document.querySelectorAll('[name=\"野外探险\"],.nav-btn.bg1')).find(inView);"
                + "if(adventure){adventure.click();return 'adventure_clicked';}return 'loading';})()";
        evaluateTask(accountIndex, view, script, encoded -> {
            String result = decodeString(encoded);
            if ("complete".equals(result)) {
                finish(accountIndex, state.task, "ok", "通天塔自动战斗已胜利结束", true);
                return;
            }
            if ("failed".equals(result)) {
                finish(accountIndex, state.task, "error", "通天塔本场战斗失败", true);
                return;
            }
            if ("no_attempts".equals(result)) {
                finish(accountIndex, state.task, "ok", "通天塔今日无剩余挑战次数", true);
                return;
            }
            long delay = ADVENTURE_STEP_DELAY_MS;
            if (result.startsWith("skill_selected|")) {
                state.towerSkillSelected = true;
                state.adventureRecoverySteps = 0;
                updateState(accountIndex, "通天塔已选择第一排第二个伤害技能："
                        + result.substring("skill_selected|".length()));
                delay = 500L;
            } else if ("auto_enabled".equals(result)) {
                state.towerAutoAttackEnabled = true;
                state.adventureRecoverySteps = 0;
                updateState(accountIndex, "通天塔自动攻击已开启，等待本场结束");
                delay = 900L;
            } else if ("battle_started".equals(result)) {
                state.adventureRecoverySteps = 0;
                updateState(accountIndex, "已进入通天塔战斗，等待攻击设置加载");
                delay = 700L;
            } else if ("skill_menu_opened".equals(result)
                    || "auto_menu_opened".equals(result)
                    || "tower_clicked".equals(result)
                    || "next_map_clicked".equals(result)
                    || "adventure_clicked".equals(result)
                    || "fighting".equals(result)) {
                state.adventureRecoverySteps = 0;
            } else {
                state.adventureRecoverySteps++;
                if (state.adventureRecoverySteps >= ADVENTURE_RECOVERY_STEPS) {
                    finish(accountIndex, state.task, "error", "通天塔页面加载超时", true);
                    return;
                }
            }
            postTask(accountIndex, () -> runTowerStep(accountIndex, view), delay);
        });
    }

    private void runDungeonQueue(int accountIndex, boolean manual, boolean afkRetried) {
        RuntimeState state = states[accountIndex];
        if (!afkRetried) {
            if (state.busy) {
                if (manual) host.showMessage(accountName(accountIndex) + "脚本正在执行");
                return;
            }
            state.epoch.advance();
            state.busy = true;
            state.task = state.dailyRoutineMode ? "daily_routine" : "dungeon_queue";
            state.status = "running";
            state.lastMessage = state.dailyRoutineMode
                    ? "正在挂机辅助页执行每日任务" : "正在进入指定副本组合";
            state.startedAt = System.currentTimeMillis();
            state.updatedAt = state.startedAt;
            state.manualRun = manual;
            state.dungeonIndex = 0;
            state.completedDungeonCount = 0;
            state.dungeonStarted = false;
            state.dungeonStartedAt = System.currentTimeMillis();
            state.dungeonLastProgressAt = state.dungeonStartedAt;
            state.dungeonRecoveryAttempts = 0;
            clearDungeonRuntimeEvidence(state);
            state.dungeonStartLastFailureStatus = "";
            state.dungeonStartLastFailureDungeon = "";
            state.dungeonStartLastFailureReason = "";
            state.dungeonStartLastFailureEvidenceHistory.clear();
            state.storagePreparedDungeonIndex = -1;
            state.prestigePreparedDungeonIndex = -1;
            state.dungeonDailySignInPrepared = false;
            state.dungeonDailyTasksPrepared = false;
            state.dungeonCompletionTasksPrepared = false;
            state.dailyTaskPageLoaded = false;
            state.dailyTaskAcceptVerified = false;
            state.dailyTaskCandidateCount = -1;
            state.dailyTaskAcceptedCount = -1;
            state.dailyTaskNoAcceptStableChecks = 0;
            state.dailyTaskAcceptTimedOut = false;
            String evidenceRunId = state.dailyRoutineMode ? state.dailyRoutineRunId
                    : "dungeon_queue:" + state.startedAt;
            state.mainCompletableEvidence.start(evidenceRunId,
                    state.dailyRoutineMode ? "daily_main" : "dungeon_main");
            state.recoveryCompletableEvidence.reset();
            state.activeCompletablePhase = "main";
            state.skippedDungeons.clear();
            host.onAutomationChanged();
            host.prepareAutomation(accountIndex, false);
        }
        WebView view;
        try {
            view = host.requireWebView(accountIndex);
        } catch (RuntimeException error) {
            finish(accountIndex, state.task, "error", "账号页面未就绪", manual);
            return;
        }
        String script = "(function(){const visible=e=>e&&e.getClientRects().length>0;"
                + "const clean=e=>(e?.textContent||'').replace(/\\s+/g,'');"
                + "const selects=Array.from(document.querySelectorAll('select'));"
                + "if(selects.some(s=>Array.from(s.options).some(o=>/(?:绘画小屋|圣兽云殿)/.test(o.textContent||''))))return 'ready';"
                + "const all=Array.from(document.querySelectorAll('[name],button,[role=button],uni-button,a,view,div')).filter(visible);"
                + "const afk=all.find(e=>(e.getAttribute('name')||'').trim()==='挂机辅助'||clean(e)==='挂机辅助');"
                + "if(afk){afk.click();return 'afk_clicked';}return 'missing';})()";
        evaluateTask(accountIndex, view, script, encoded -> {
            String result = decodeString(encoded);
            if ("ready".equals(result)) {
                state.dungeonStartedAt = System.currentTimeMillis();
                runCurrentDungeon(accountIndex, view, manual, 0);
            } else if ("afk_clicked".equals(result) && !afkRetried) {
                host.prepareAutomation(accountIndex, false);
                postTask(accountIndex, () -> runDungeonQueue(
                        accountIndex, manual, true), 4_000L);
            } else if (!afkRetried) {
                host.openAfk(accountIndex);
                postTask(accountIndex, () -> runDungeonQueue(
                        accountIndex, manual, true), 4_000L);
            } else {
                finish(accountIndex, state.task, "error",
                        "未找到挂机辅助副本控件", manual);
            }
        });
    }

    private void runInventorySnapshot(int accountIndex, boolean manual, boolean afkRetried,
                                      Runnable completion) {
        if (!afkRetried && (completion != null || !states[accountIndex].busy)) {
            states[accountIndex].inventoryAttemptAt = System.currentTimeMillis();
            preferences.edit().remove(PREF_INVENTORY_LAST + accountIndex)
                    .remove(PREF_INVENTORY_COUNTS + accountIndex)
                    .remove(PREF_INVENTORY_ERROR + accountIndex)
                    .putString(PREF_INVENTORY_STATUS + accountIndex, "pending").apply();
        }
        openInventorySnapshot(accountIndex, manual, completion, afkRetried ? 1 : 0);
    }

    private void openInventorySnapshot(int accountIndex, boolean manual, Runnable completion,
                                       int attempt) {
        RuntimeState state = states[accountIndex];
        if (completion == null && attempt == 0) {
            if (state.busy) {
                if (manual) host.showMessage(accountName(accountIndex) + "脚本正在执行");
                return;
            }
            state.epoch.advance();
            state.busy = true;
            state.task = "inventory_snapshot";
            state.status = "running";
            state.lastMessage = "正在读取背包物资快照";
            state.startedAt = System.currentTimeMillis();
            state.updatedAt = state.startedAt;
            state.manualRun = manual;
            host.onAutomationChanged();
        }
        WebView view;
        try {
            if (completion == null && attempt == 0) host.prepareAutomation(accountIndex, false);
            view = host.requireWebView(accountIndex);
        } catch (RuntimeException error) {
            preserveInventorySnapshot(accountIndex, manual, completion, "账号页面暂未就绪");
            return;
        }
        String script = "(function(){const visible=e=>e&&e.getClientRects().length>0;"
                + "const clean=e=>(e?.textContent||'').replace(/\\s+/g,'').trim();"
                + "const modal=Array.from(document.querySelectorAll('.pack-modal')).find(visible);"
                + "if(modal)return 'ready';"
                + "const bag=Array.from(document.querySelectorAll('button,[role=button],uni-button,view,a'))"
                + ".filter(visible).find(e=>clean(e)==='🎒背包'||clean(e)==='背包');"
                + "if(bag){bag.click();return 'opened';}"
                + "const selects=Array.from(document.querySelectorAll('select'));"
                + "if(selects.some(s=>Array.from(s.options).some(o=>/(?:绘画小屋|圣兽云殿)/.test(o.textContent||''))))return 'bag_missing';"
                + "const afk=Array.from(document.querySelectorAll('[name],button,[role=button],uni-button,a,view,div'))"
                + ".filter(visible).find(e=>(e.getAttribute('name')||'').trim()==='挂机辅助'||clean(e)==='挂机辅助');"
                + "if(afk){afk.click();return 'afk_clicked';}return 'missing';})()";
        evaluateTask(accountIndex, view, script, encoded -> {
            String result = decodeString(encoded);
            if ("ready".equals(result)) {
                postTask(accountIndex, () -> readInventorySnapshot(
                        accountIndex, view, manual, completion, 0), 300L);
            } else if (attempt < 8) {
                boolean reopen = "missing".equals(result) && attempt == 0;
                if (reopen) host.openAfk(accountIndex);
                postTask(accountIndex, () -> openInventorySnapshot(
                        accountIndex, manual, completion, attempt + 1), reopen ? 4_000L : 1_200L);
            } else {
                preserveInventorySnapshot(accountIndex, manual, completion,
                        "挂机辅助背包打开失败（" + result + "）");
            }
        });
    }

    private void readInventorySnapshot(int accountIndex, WebView view, boolean manual,
                                       Runnable completion, int attempt) {
        List<String> items = parseAutomationItems(
                inventoryItemsText(accountIndex), 20, "监控道具");
        String targets = new JSONArray(items).toString();
        String script = "(function(){const targets=" + targets + ";"
                + "const visible=e=>e&&e.getClientRects().length>0;"
                + "const modal=Array.from(document.querySelectorAll('.pack-modal')).find(visible);"
                + "if(!modal)return JSON.stringify({status:'loading'});"
                + "const cells=Array.from(modal.querySelectorAll('.pack-cell'));"
                + "if(!cells.length&&!/(背包为空|暂无道具|背包中没有(?:道具|物品))/.test(modal.textContent||''))"
                + "return JSON.stringify({status:'loading'});"
                + "const counts={};for(const target of targets){let total=0;"
                + "for(const cell of cells){const name=(cell.querySelector('.pack-name')?.textContent||'').trim();"
                + "if(name!==target)continue;const text=cell.textContent||'';"
                + "const match=text.match(/[x×]\\s*(\\d+)/i)||text.match(/数量[:：]?\\s*(\\d+)/);"
                + "total+=Math.max(1,match?Number(match[1])||1:1);}counts[target]=total;}"
                + "return JSON.stringify({status:'ok',counts});})()";
        evaluateTask(accountIndex, view, script, encoded -> {
            JSONObject result = decodeObject(encoded);
            String status = result == null ? "invalid" : result.optString("status");
            if ("loading".equals(status) && attempt < 12) {
                postTask(accountIndex, () -> readInventorySnapshot(
                        accountIndex, view, manual, completion, attempt + 1), 700L);
                return;
            }
            long now = System.currentTimeMillis();
            if ("ok".equals(status)) {
                JSONObject counts = result.optJSONObject("counts");
                if (counts == null) counts = new JSONObject();
                preferences.edit()
                        .putLong(PREF_INVENTORY_LAST + accountIndex, now)
                        .putString(PREF_INVENTORY_STATUS + accountIndex, "ok")
                        .putString(PREF_INVENTORY_COUNTS + accountIndex, counts.toString())
                        .remove(PREF_INVENTORY_ERROR + accountIndex)
                        .apply();
                closeBackpackModal(view);
                updateState(accountIndex, "每日背包物资已刷新");
                if (completion != null) {
                    postTask(accountIndex, completion, 450L);
                } else {
                    finish(accountIndex, "inventory_snapshot", "ok",
                            "背包物资快照已刷新", manual);
                }
                return;
            }
            preserveInventorySnapshot(accountIndex, manual, completion,
                    "背包物资暂未加载（" + status + "）");
        });
    }

    private void preserveInventorySnapshot(int accountIndex, boolean manual,
                                           Runnable completion, String reason) {
        preferences.edit()
                .remove(PREF_INVENTORY_LAST + accountIndex)
                .remove(PREF_INVENTORY_COUNTS + accountIndex)
                .putString(PREF_INVENTORY_STATUS + accountIndex, "error")
                .putString(PREF_INVENTORY_ERROR + accountIndex, reason)
                .apply();
        String message = reason + "，本轮背包检查失败";
        updateState(accountIndex, message);
        if (completion != null) {
            postTask(accountIndex, completion, 450L);
        } else {
            finish(accountIndex, "inventory_snapshot", "error", message, manual);
        }
    }

    private void runPrestigeItems(int accountIndex, boolean manual, boolean afkRetried) {
        RuntimeState state = states[accountIndex];
        if (!afkRetried) {
            if (state.busy) {
                if (manual) host.showMessage(accountName(accountIndex) + "脚本正在执行");
                return;
            }
            state.epoch.advance();
            state.busy = true;
            state.task = "prestige";
            state.status = "running";
            state.lastMessage = "正在检查圣殿挂机与威望道具";
            state.startedAt = System.currentTimeMillis();
            state.updatedAt = state.startedAt;
            state.manualRun = manual;
            host.onAutomationChanged();
            host.prepareAutomation(accountIndex, false);
        }
        WebView view;
        try {
            view = host.requireWebView(accountIndex);
        } catch (RuntimeException error) {
            finish(accountIndex, "prestige", "error", "账号页面未就绪", manual);
            return;
        }
        String script = "(function(){const visible=e=>e&&e.getClientRects().length>0;"
                + "const clean=e=>(e?.textContent||'').replace(/\\s+/g,'');"
                + "const selects=Array.from(document.querySelectorAll('select'));"
                + "const map=selects.find(s=>Array.from(s.options).some(o=>(o.textContent||'').includes('圣兽云殿')));"
                + "if(map){const selected=(map.options[map.selectedIndex]?.textContent||'');"
                + "const running=Array.from(document.querySelectorAll('button,[role=button],uni-button,view')).filter(visible)"
                + ".some(e=>clean(e).includes('停止挂机'));"
                + "if(!selected.includes('圣兽云殿')||!running)return 'not_temple';"
                + "const modal=Array.from(document.querySelectorAll('.pack-modal')).find(visible);"
                + "if(modal)return 'pack_ready';"
                + "const bag=Array.from(document.querySelectorAll('button,[role=button],uni-button,view')).filter(visible)"
                + ".find(e=>clean(e)==='🎒背包'||clean(e)==='背包');"
                + "if(bag){bag.click();return 'bag_clicked';}return 'missing_bag';}"
                + "const all=Array.from(document.querySelectorAll('[name],button,[role=button],uni-button,a,view,div')).filter(visible);"
                + "const afk=all.find(e=>(e.getAttribute('name')||'').trim()==='挂机辅助'||clean(e)==='挂机辅助');"
                + "if(afk){afk.click();return 'afk_clicked';}return 'missing';})()";
        evaluateTask(accountIndex, view, script, encoded -> {
            String result = decodeString(encoded);
            if ("pack_ready".equals(result)) {
                usePrestigeItems(accountIndex, view, manual, 0, null);
            } else if ("bag_clicked".equals(result)) {
                postTask(accountIndex, () -> usePrestigeItems(
                        accountIndex, view, manual, 0, null), 1_000L);
            } else if ("not_temple".equals(result)) {
                preferences.edit().putLong(PREF_PRESTIGE_LAST + accountIndex,
                        System.currentTimeMillis()).apply();
                finish(accountIndex, "prestige", "ok",
                        "当前非圣兽云殿挂机状态，本次未使用道具", manual);
            } else if ("afk_clicked".equals(result) && !afkRetried) {
                host.prepareAutomation(accountIndex, false);
                postTask(accountIndex, () -> runPrestigeItems(
                        accountIndex, manual, true), 4_000L);
            } else if (!afkRetried) {
                host.openAfk(accountIndex);
                postTask(accountIndex, () -> runPrestigeItems(
                        accountIndex, manual, true), 4_000L);
            } else {
                finish(accountIndex, "prestige", "error", "未找到挂机辅助背包", manual);
            }
        });
    }

    private void usePrestigeItems(int accountIndex, WebView view,
                                  boolean manual, int attempt, Runnable completion) {
        List<String> items = parseAutomationItems(
                prestigeItemsText(accountIndex), 10, "威望道具");
        useNextPrestigeItem(accountIndex, view, manual, items, 0, 0, attempt, completion);
    }

    private void useNextPrestigeItem(int accountIndex, WebView view, boolean manual,
                                     List<String> items, int itemIndex, int usedCount,
                                     int attempt, Runnable completion) {
        if (itemIndex >= items.size()) {
            preferences.edit().putLong(PREF_PRESTIGE_LAST + accountIndex,
                    System.currentTimeMillis()).apply();
            String message = usedCount > 0
                    ? "已使用" + usedCount + "种威望道具"
                    : "背包中没有指定威望道具";
            if (completion != null) {
                closeBackpackModal(view);
                updateState(accountIndex, message + "，继续副本流程");
                postTask(accountIndex, completion, 500L);
            } else {
                finish(accountIndex, "prestige", "ok", message, manual);
            }
            return;
        }
        String itemName = items.get(itemIndex);
        String script = "(function(){const target=" + JSONObject.quote(itemName) + ";"
                + "const visible=e=>e&&e.getClientRects().length>0;"
                + "const modal=Array.from(document.querySelectorAll('.pack-modal')).find(visible);"
                + "if(!modal)return JSON.stringify({status:'loading'});"
                + "const cells=Array.from(modal.querySelectorAll('.pack-cell'));"
                + "if(!cells.length)return JSON.stringify({status:'loading'});"
                + "const cell=cells.find(e=>(e.querySelector('.pack-name')?.textContent||'').trim()===target);"
                + "if(!cell)return JSON.stringify({status:'absent'});"
                + "cell.click();"
                + "const match=(cell.textContent||'').match(/[x×]\\s*(\\d+)/i);"
                + "const count=Math.max(1,match?Number(match[1])||1:1);"
                + "return JSON.stringify({status:'selected',count:count});})()";
        evaluateTask(accountIndex, view, script, encoded -> {
            JSONObject result = decodeObject(encoded);
            String status = result == null ? "invalid" : result.optString("status");
            if ("selected".equals(status)) {
                int count = Math.max(1, result.optInt("count", 1));
                postTask(accountIndex, () -> openPrestigeConfirmation(accountIndex, view, manual,
                        items, itemIndex, usedCount, count, 0, completion), 500L);
            } else if ("absent".equals(status)) {
                useNextPrestigeItem(accountIndex, view, manual, items,
                        itemIndex + 1, usedCount, 0, completion);
            } else if ("loading".equals(status) && attempt < 8) {
                postTask(accountIndex, () -> useNextPrestigeItem(accountIndex, view, manual,
                        items, itemIndex, usedCount, attempt + 1, completion), 700L);
            } else {
                if (completion != null) {
                    closeBackpackModal(view);
                    updateState(accountIndex, "威望道具使用失败（" + status
                            + "），已跳过并继续副本");
                    postTask(accountIndex, completion, 400L);
                } else {
                    finish(accountIndex, "prestige", "error",
                            "威望道具使用失败（" + status + "）", manual);
                }
            }
        });
    }

    private void openPrestigeConfirmation(int accountIndex, WebView view, boolean manual,
                                          List<String> items, int itemIndex, int usedCount,
                                          int quantity, int attempt, Runnable completion) {
        String script = "(function(){const visible=e=>e&&e.getClientRects().length>0;"
                + "const modal=Array.from(document.querySelectorAll('.pack-modal')).find(visible);"
                + "if(!modal)return 'loading';"
                + "const use=modal.querySelector('.bag-btn.resolve')||Array.from(modal.querySelectorAll('button'))"
                + ".find(e=>(e.textContent||'').replace(/\\s+/g,'')==='批量使用');"
                + "if(!use||use.disabled)return 'loading';use.click();return 'opened';})()";
        evaluateTask(accountIndex, view, script, encoded -> {
            String status = decodeString(encoded);
            if ("opened".equals(status)) {
                postTask(accountIndex, () -> confirmPrestigeItem(accountIndex, view, manual,
                        items, itemIndex, usedCount, quantity, 0, completion), 400L);
            } else if ("loading".equals(status) && attempt < 6) {
                postTask(accountIndex, () -> openPrestigeConfirmation(accountIndex, view, manual,
                        items, itemIndex, usedCount, quantity, attempt + 1, completion), 400L);
            } else {
                if (completion != null) {
                    closeBackpackModal(view);
                    updateState(accountIndex, "未能打开威望道具确认，已继续副本");
                    postTask(accountIndex, completion, 400L);
                } else {
                    finish(accountIndex, "prestige", "error",
                            "未能打开威望道具批量使用确认", manual);
                }
            }
        });
    }

    private void confirmPrestigeItem(int accountIndex, WebView view, boolean manual,
                                     List<String> items, int itemIndex, int usedCount,
                                     int quantity, int attempt, Runnable completion) {
        if (stopped || !states[accountIndex].busy) return;
        String script = "(function(){const visible=e=>e&&e.getClientRects().length>0;"
                + "const clean=e=>(e?.textContent||'').replace(/\\s+/g,'');"
                + "const masks=Array.from(document.querySelectorAll('.modal-mask')).filter(visible);"
                + "const confirm=masks.find(e=>clean(e).includes('批量使用确认'));"
                + "if(!confirm)return 'loading';"
                + "const input=confirm.querySelector('.batch-inp,input[type=number]');"
                + "const button=confirm.querySelector('.bag-btn.store')||Array.from(confirm.querySelectorAll('button'))"
                + ".find(e=>clean(e)==='确认使用');"
                + "if(!input||!button||button.disabled)return 'controls_missing';"
                + "const setter=Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value').set;"
                + "setter.call(input,String(" + quantity + "));"
                + "input.dispatchEvent(new Event('input',{bubbles:true}));"
                + "input.dispatchEvent(new Event('change',{bubbles:true}));"
                + "button.click();return 'confirmed';})()";
        evaluateTask(accountIndex, view, script, encoded -> {
            String status = decodeString(encoded);
            if ("confirmed".equals(status)) {
                updateState(accountIndex, "已使用威望道具：" + items.get(itemIndex));
                postTask(accountIndex, () -> useNextPrestigeItem(accountIndex, view, manual,
                        items, itemIndex + 1, usedCount + 1, 0, completion), 1_000L);
            } else if ("loading".equals(status) && attempt < 6) {
                postTask(accountIndex, () -> confirmPrestigeItem(accountIndex, view, manual,
                        items, itemIndex, usedCount, quantity, attempt + 1, completion), 400L);
            } else {
                if (completion != null) {
                    closeBackpackModal(view);
                    updateState(accountIndex, "威望道具确认失败（" + status
                            + "），已继续副本");
                    postTask(accountIndex, completion, 400L);
                } else {
                    finish(accountIndex, "prestige", "error",
                            "威望道具批量使用确认失败（" + status + "）", manual);
                }
            }
        });
    }

    private void runWarehouseSync(int accountIndex, boolean manual, boolean afkRetried) {
        RuntimeState state = states[accountIndex];
        if (!afkRetried) {
            if (state.busy) {
                if (manual) host.showMessage(accountName(accountIndex) + "脚本正在执行");
                return;
            }
            state.epoch.advance();
            state.busy = true;
            state.task = "warehouse";
            state.status = "running";
            state.lastMessage = "正在检查背包存仓组合：" + warehouseItemsText(accountIndex);
            state.startedAt = System.currentTimeMillis();
            state.updatedAt = state.startedAt;
            state.manualRun = manual;
            host.onAutomationChanged();
            host.prepareAutomation(accountIndex, false);
        }
        WebView view;
        try {
            view = host.requireWebView(accountIndex);
        } catch (RuntimeException error) {
            finishWarehouse(accountIndex, "error", "账号页面未就绪", manual);
            return;
        }
        String script = "(function(){const visible=e=>e&&e.getClientRects().length>0;"
                + "const clean=e=>(e?.textContent||'').replace(/\\s+/g,'').trim();"
                + "const modal=Array.from(document.querySelectorAll('.bag-modal')).find(visible);"
                + "if(modal)return 'modal_open';"
                + "const controls=Array.from(document.querySelectorAll('button,[role=button],uni-button,view,a')).filter(visible);"
                + "const warehouse=controls.find(e=>clean(e)==='🏦仓库'||clean(e)==='仓库');"
                + "if(warehouse){warehouse.click();return 'warehouse_clicked';}"
                + "const afk=controls.find(e=>clean(e)==='挂机辅助');"
                + "if(afk){afk.click();return 'afk_clicked';}return 'missing';})()";
        evaluateTask(accountIndex, view, script, encoded -> {
            String result = decodeString(encoded);
            if ("modal_open".equals(result)) {
                postTask(accountIndex, () -> storeWarehouseItem(
                        accountIndex, view, manual, 0), 300L);
            } else if ("warehouse_clicked".equals(result)) {
                postTask(accountIndex, () -> storeWarehouseItem(
                        accountIndex, view, manual, 0), 1_000L);
            } else if ("afk_clicked".equals(result) && !afkRetried) {
                host.prepareAutomation(accountIndex, false);
                postTask(accountIndex, () -> runWarehouseSync(
                        accountIndex, manual, true), 4_000L);
            } else if (!afkRetried) {
                host.openAfk(accountIndex);
                postTask(accountIndex, () -> runWarehouseSync(
                        accountIndex, manual, true), 4_000L);
            } else {
                finishWarehouse(accountIndex, "error", "未找到挂机辅助的仓库入口", manual);
            }
        });
    }

    private void storeWarehouseItem(int accountIndex, WebView view,
                                    boolean manual, int attempt) {
        if (stopped || !states[accountIndex].busy) return;
        List<String> items = parseAutomationItems(
                warehouseItemsText(accountIndex), 10, "存仓道具");
        String itemLiterals = new JSONArray(items).toString();
        boolean storeAll = isWarehouseStoreAll(accountIndex);
        String script = "(function(){const names=new Set(" + itemLiterals + ");"
                + "const storeAll=" + storeAll + ";"
                + "const visible=e=>e&&e.getClientRects().length>0;"
                + "const modal=Array.from(document.querySelectorAll('.bag-modal')).find(visible);"
                + "if(!modal)return JSON.stringify({status:'modal_missing'});"
                + "const cols=Array.from(modal.querySelectorAll('.bag-col'));"
                + "if(!cols.length)return JSON.stringify({status:'loading'});"
                + "const bag=cols[0];const rows=Array.from(bag.querySelectorAll('.bag-item'));"
                + "const matches=storeAll?rows:rows.filter(row=>names.has((row.querySelector('.bag-item-name')?.textContent||'').trim()));"
                + "if(!matches.length){const loading=(bag.textContent||'').includes('加载中');"
                + "return JSON.stringify({status:loading?'loading':'absent'});}"
                + "if(storeAll){const all=bag.querySelector('input[type=checkbox]');"
                + "if(all&&!all.checked){all.click();return JSON.stringify({status:'selecting'});}}"
                + "const unchecked=matches.map(row=>row.querySelector('input[type=checkbox]'))"
                + ".find(cb=>cb&&!cb.checked);"
                + "if(unchecked){unchecked.click();return JSON.stringify({status:'selecting'});}"
                + "const button=modal.querySelector('.bag-btn.store');"
                + "if(!button)return JSON.stringify({status:'button_missing'});"
                + "if(button.disabled)return JSON.stringify({status:'selection_pending'});"
                + "button.click();return JSON.stringify({status:'store_clicked',count:matches.length});})()";
        evaluateTask(accountIndex, view, script, encoded -> {
            JSONObject result = decodeObject(encoded);
            String status = result == null ? "invalid" : result.optString("status");
            if ("store_clicked".equals(status)) {
                int selectedCount = result.optInt("count", 1);
                updateState(accountIndex, "已提交存放" + selectedCount + "组指定道具，正在核对");
                postTask(accountIndex, () -> verifyWarehouseItemStored(
                        accountIndex, view, manual, 0), 1_200L);
            } else if ("absent".equals(status)) {
                closeWarehouseModal(view);
                finishWarehouse(accountIndex, "ok",
                        "背包中没有存仓组合内的道具，无需存放", manual);
            } else if (("loading".equals(status) || "modal_missing".equals(status)
                    || "selecting".equals(status) || "selection_pending".equals(status))
                    && attempt < 40) {
                long delay = ("selecting".equals(status) || "selection_pending".equals(status))
                        ? 350L : 800L;
                postTask(accountIndex, () -> storeWarehouseItem(
                        accountIndex, view, manual, attempt + 1), delay);
            } else if ("selection_pending".equals(status) || "selecting".equals(status)) {
                closeWarehouseModal(view);
                finishWarehouse(accountIndex, "ok",
                        "存仓选择状态未及时刷新，已跳过本轮且不阻断挂机", manual);
            } else {
                finishWarehouse(accountIndex, "error",
                        "仓库存放准备失败（" + status + "）", manual);
            }
        });
    }

    private void verifyWarehouseItemStored(int accountIndex, WebView view,
                                           boolean manual, int attempt) {
        List<String> items = parseAutomationItems(
                warehouseItemsText(accountIndex), 10, "存仓道具");
        String itemLiterals = new JSONArray(items).toString();
        boolean storeAll = isWarehouseStoreAll(accountIndex);
        String script = "(function(){const names=new Set(" + itemLiterals + ");"
                + "const storeAll=" + storeAll + ";"
                + "const visible=e=>e&&e.getClientRects().length>0;"
                + "const modal=Array.from(document.querySelectorAll('.bag-modal')).find(visible);"
                + "if(!modal)return 'modal_missing';const cols=Array.from(modal.querySelectorAll('.bag-col'));"
                + "if(cols.length<2)return 'loading';"
                + "const bagNames=Array.from(cols[0].querySelectorAll('.bag-item-name'));"
                + "const bagHas=storeAll?bagNames.length>0:bagNames.some(e=>names.has((e.textContent||'').trim()));"
                + "return bagHas?'waiting':'stored';})()";
        evaluateTask(accountIndex, view, script, encoded -> {
            String status = decodeString(encoded);
            if ("stored".equals(status)) {
                closeWarehouseModal(view);
                finishWarehouse(accountIndex, "ok",
                        "指定存仓组合已存入仓库", manual);
            } else if (("waiting".equals(status) || "loading".equals(status)) && attempt < 8) {
                postTask(accountIndex, () -> verifyWarehouseItemStored(
                        accountIndex, view, manual, attempt + 1), 1_000L);
            } else {
                finishWarehouse(accountIndex, "error",
                        "指定存仓组合存放后未通过页面复核", manual);
            }
        });
    }

    private void closeWarehouseModal(WebView view) {
        view.evaluateJavascript("(function(){const m=document.querySelector('.bag-modal');"
                + "const b=m?.querySelector('.task-close');if(b)b.click();return true;})()", null);
    }

    private void closeBackpackModal(WebView view) {
        view.evaluateJavascript("(function(){const m=document.querySelector('.pack-modal');"
                + "const b=m?.querySelector('.task-close');if(b)b.click();return true;})()", null);
    }

    private void finishWarehouse(int accountIndex, String status,
                                 String message, boolean manual) {
        preferences.edit().putLong(PREF_WAREHOUSE_LAST + accountIndex,
                System.currentTimeMillis()).apply();
        finish(accountIndex, "warehouse", status, message, manual);
    }

    private void monitorBattleProgress(int accountIndex) {
        RuntimeState state = states[accountIndex];
        state.lastBattleCheckAt = System.currentTimeMillis();
        WebView view;
        try {
            view = host.requireWebView(accountIndex);
        } catch (RuntimeException error) {
            state.monitorStatus = "unknown";
            state.monitorMessage = "账号页面未就绪";
            host.onAutomationChanged();
            return;
        }
        String script = "(function(){const clean=e=>(e?.textContent||'').replace(/\\s+/g,'');"
                + "const labels=Array.from(document.querySelectorAll('*')).filter(e=>clean(e)==='总场次');"
                + "for(const label of labels){let node=label;for(let depth=0;node&&depth<4;depth++,node=node.parentElement){"
                + "const text=clean(node);const m=text.match(/(\\d+)总场次|总场次[：:]?(\\d+)/);"
                + "if(m)return JSON.stringify({status:'ok',count:parseInt(m[1]||m[2],10)});}}"
                + "const section=Array.from(document.querySelectorAll('*')).find(e=>clean(e)==='战斗统计')?.parentElement;"
                + "const text=clean(section);const fallback=text.match(/(\\d+)总场次|总场次[：:]?(\\d+)/);"
                + "if(!fallback)return JSON.stringify({status:labels.length?'unreadable':'missing'});"
                + "return JSON.stringify({status:'ok',count:parseInt(fallback[1]||fallback[2],10)});})()";
        evaluateTask(accountIndex, view, script, encoded -> {
            JSONObject result = decodeObject(encoded);
            if (result == null || !"ok".equals(result.optString("status"))) {
                state.monitorStatus = "unknown";
                state.monitorMessage = "等待竖屏挂机统计页面";
                host.onAutomationChanged();
                return;
            }
            int count = result.optInt("count", -1);
            if (count < 0) {
                state.monitorStatus = "unknown";
                state.monitorMessage = "无法读取战斗场次";
            } else if (state.lastBattleCount < 0 || count < state.lastBattleCount) {
                state.monitorStatus = "monitoring";
                state.monitorMessage = "已记录战斗统计基线";
            } else if (count > state.lastBattleCount) {
                state.monitorStatus = "online";
                state.monitorMessage = "战斗统计正常增加";
            } else {
                state.monitorStatus = "offline";
                state.monitorMessage = "连续30分钟战斗场次未增加";
            }
            state.lastBattleCount = count;
            host.onAutomationChanged();
        });
    }

    private void runTempleGuard(int accountIndex, boolean manual, boolean homeRetried) {
        RuntimeState state = states[accountIndex];
        String returnMap = returnHangMap(accountIndex);
        if (!homeRetried) {
            if (state.busy) {
                if (manual) host.showMessage(accountName(accountIndex) + "脚本正在执行");
                return;
            }
            state.epoch.advance();
            state.busy = true;
            state.task = "temple";
            state.status = "running";
            state.lastMessage = "正在检查" + returnMap + "挂机";
            state.startedAt = System.currentTimeMillis();
            state.updatedAt = state.startedAt;
            state.templeStoragePrepared = false;
            host.onAutomationChanged();
            host.prepareAutomation(accountIndex, false);
            host.openAfk(accountIndex);
            postTask(accountIndex, () -> runTempleGuard(accountIndex, manual, true), 4_000L);
            return;
        }
        WebView view;
        try {
            view = host.requireWebView(accountIndex);
        } catch (RuntimeException error) {
            finish(accountIndex, "temple", "error", "账号页面未就绪", manual);
            return;
        }
        if (claimRelayRewardsBeforeReturn(accountIndex, view, manual)) return;
        if (!state.templeStoragePrepared) {
            updateState(accountIndex, "进入" + returnMap + "前正在全选存仓");
            storeAllBeforeHang(accountIndex, view, () -> {
                state.templeStoragePrepared = true;
                runTempleGuard(accountIndex, manual, true);
            }, manual, 0);
            return;
        }
        String script = "(function(){const targetMap=" + JSONObject.quote(returnMap) + ";"
                + "const visible=e=>e&&e.getClientRects().length>0;"
                + "const candidates=Array.from(document.querySelectorAll('button,[role=button],uni-button,view')).filter(visible);"
                + "const select=Array.from(document.querySelectorAll('select')).find(s=>"
                + "Array.from(s.options).some(o=>(o.textContent||'').includes(targetMap)));"
                + "if(!select)return JSON.stringify({status:'missing_controls'});"
                + "const option=Array.from(select.options).find(o=>(o.textContent||'').includes(targetMap));"
                + "const selected=(select.options[select.selectedIndex]?.textContent||'');"
                + "const stop=candidates.find(e=>(e.textContent||'').replace(/\\s+/g,'').includes('\u505c\u6b62\u6302\u673a'));"
                + "if(stop&&selected.includes(targetMap))return JSON.stringify({status:'running'});"
                + "if(stop){stop.click();return JSON.stringify({status:'stopping_previous'});}"
                + "select.value=option.value;select.selectedIndex=option.index;"
                + "select.dispatchEvent(new Event('input',{bubbles:true}));"
                + "select.dispatchEvent(new Event('change',{bubbles:true}));"
                + "const manualButton=candidates.find(e=>{const t=(e.textContent||'').replace(/\\s+/g,'');"
                + "return t==='\u624b\u52a8\u6302\u673a'||t.includes('\u624b\u52a8\u6302\u673a');});"
                + "if(manualButton)manualButton.click();return JSON.stringify({status:'configured'});})()";
        evaluateTask(accountIndex, view, script, encoded -> {
            JSONObject result = decodeObject(encoded);
            String status = result == null ? "invalid" : result.optString("status");
            if ("running".equals(status)) {
                preferences.edit().putLong(PREF_TEMPLE_LAST + accountIndex,
                        System.currentTimeMillis()).apply();
                finish(accountIndex, "temple", "ok", returnMap + "正在挂机，无需操作", manual);
            } else if ("configured".equals(status)) {
                postTask(accountIndex, () -> clickTempleStart(accountIndex, view, manual), 900L);
            } else if ("stopping_previous".equals(status)) {
                postTask(accountIndex, () -> runTempleGuard(
                        accountIndex, manual, true), 1_500L);
            } else if (!homeRetried) {
                host.openAfk(accountIndex);
                postTask(accountIndex, () -> runTempleGuard(
                        accountIndex, manual, true), 4_000L);
            } else {
                finish(accountIndex, "temple", "error", "未找到挂机配置控件", manual);
            }
        });
    }

    private void clickTempleStart(int accountIndex, WebView view, boolean manual) {
        String script = "(function(){const visible=e=>e&&e.getClientRects().length>0;"
                + "const all=Array.from(document.querySelectorAll('button,[role=button],uni-button,view')).filter(visible);"
                + "const stop=all.find(e=>(e.textContent||'').replace(/\\s+/g,'').includes('\u505c\u6b62\u6302\u673a'));"
                + "if(stop)return 'running';"
                + "const start=all.find(e=>(e.textContent||'').replace(/\\s+/g,'').includes('\u5f00\u59cb\u6302\u673a'));"
                + "if(!start)return 'missing';start.click();return 'started';})()";
        evaluateTask(accountIndex, view, script, encoded -> {
            String result = decodeString(encoded);
            if ("started".equals(result) || "running".equals(result)) {
                String targetMap = returnHangMap(accountIndex);
                postTask(accountIndex, () -> verifyReturnHang(accountIndex, view, targetMap,
                        manual, 0), 1_000L);
            } else {
                finish(accountIndex, "temple", "error", "返回挂机／未找到“开始挂机”按钮", manual);
            }
        });
    }

    private void verifyReturnHang(int accountIndex, WebView view, String targetMap,
                                  boolean manual, int attempt) {
        String script = "(function(){const target=" + JSONObject.quote(targetMap) + ";"
                + "const select=Array.from(document.querySelectorAll('select')).find(s=>"
                + "Array.from(s.options).some(o=>(o.textContent||'').includes(target)));"
                + "if(!select)return 'map_control_missing';"
                + "const selected=(select.options[select.selectedIndex]?.textContent||'');"
                + "if(!selected.includes(target))return 'wrong_map';"
                + "const stop=Array.from(document.querySelectorAll('button,[role=button],uni-button,view'))"
                + ".some(e=>e.getClientRects().length>0&&(e.textContent||'').replace(/\\s+/g,'').includes('停止挂机'));"
                + "return stop?'running':'start_unconfirmed';})()";
        evaluateTask(accountIndex, view, script, encoded -> {
            String observed = decodeString(encoded);
            if ("running".equals(observed)) {
                preferences.edit().putLong(PREF_TEMPLE_LAST + accountIndex,
                        System.currentTimeMillis()).apply();
                finish(accountIndex, "temple", "ok", targetMap + "正在挂机", manual);
            } else if (attempt < 8) {
                postTask(accountIndex, () -> verifyReturnHang(accountIndex, view, targetMap,
                        manual, attempt + 1), 1_200L);
            } else {
                finish(accountIndex, "temple", "error",
                        "返回挂机／" + targetMap + "启动未验证，末次状态：" + observed, manual);
            }
        });
    }

    private void storeAllBeforeHang(int accountIndex, WebView view, Runnable continuation,
                                    boolean manual, int attempt) {
        if (stopped || !states[accountIndex].busy) return;
        RuntimeState state = states[accountIndex];
        if (attempt == 0) {
            state.preHangStoreRows = -1;
            state.preHangStoreNoProgressChecks = 0;
        }
        String script = "(function(){const visible=e=>e&&e.getClientRects().length>0;"
                + "const clean=e=>(e?.textContent||'').replace(/\\s+/g,'').trim();"
                + "const page=clean(document.body);"
                + "if(page.includes('仓库已满')||/(?:成功0|成功：0).*(?:失败|\u4ed3\u5e93)/.test(page))return 'warehouse_full';"
                + "const modal=Array.from(document.querySelectorAll('.bag-modal')).find(visible);"
                + "if(!modal){const controls=Array.from(document.querySelectorAll('button,[role=button],uni-button,view,a')).filter(visible);"
                + "const warehouse=controls.find(e=>{const text=clean(e);const label=clean({textContent:(e.getAttribute('aria-label')||e.getAttribute('title')||'')});"
                + "return text==='🏦仓库'||text==='仓库'||text.includes('仓库')||label.includes('仓库');});"
                + "if(!warehouse)return 'missing';warehouse.click();return 'opened';}"
                + "const cols=Array.from(modal.querySelectorAll('.bag-col'));if(!cols.length)return 'loading';"
                + "const bag=cols[0],rows=Array.from(bag.querySelectorAll('.bag-item'));"
                + "if(!rows.length){const close=modal.querySelector('.task-close');if(close)close.click();return 'done';}"
                + "if(" + state.preHangStoreRows + ">=0&&rows.length>="
                + state.preHangStoreRows + ")return 'no_progress';"
                + "const all=bag.querySelector('input[type=checkbox]');"
                + "if(all&&!all.checked){all.click();return 'selecting';}"
                + "const unchecked=rows.map(row=>row.querySelector('input[type=checkbox]')).find(cb=>cb&&!cb.checked);"
                + "if(unchecked){unchecked.click();return 'selecting';}"
                + "const store=modal.querySelector('.bag-btn.store');if(!store)return 'button_missing';"
                + "if(store.disabled)return 'selection_pending';"
                + "store.click();return 'storing:'+rows.length;})()";
        evaluateTask(accountIndex, view, script, encoded -> {
            String result = decodeString(encoded);
            if ("done".equals(result)) {
                updateState(accountIndex, "挂机前背包已全部存入仓库");
                postTask(accountIndex, continuation, 500L);
            } else if (result.startsWith("storing:")) {
                try {
                    state.preHangStoreRows = Integer.parseInt(result.substring(8));
                } catch (NumberFormatException ignored) {
                    state.preHangStoreRows = 0;
                }
                postTask(accountIndex, () -> storeAllBeforeHang(accountIndex, view, continuation,
                        manual, attempt + 1), 1_800L);
            } else if ("warehouse_full".equals(result)) {
                closeWarehouseModal(view);
                updateState(accountIndex, "仓库已满，已关闭存仓弹窗并继续后续流程");
                postTask(accountIndex, continuation, 500L);
            } else if ("no_progress".equals(result)) {
                state.preHangStoreNoProgressChecks++;
                if (state.preHangStoreNoProgressChecks < 2) {
                    postTask(accountIndex, () -> storeAllBeforeHang(accountIndex, view,
                            continuation, manual, attempt + 1), 900L);
                } else {
                    closeWarehouseModal(view);
                    updateState(accountIndex, "存仓后背包数量未减少（可能仓库已满），已继续后续流程");
                    postTask(accountIndex, continuation, 500L);
                }
            } else if (("opened".equals(result)
                    || "loading".equals(result) || "selecting".equals(result)
                    || "selection_pending".equals(result)) && attempt < 40) {
                long delay = ("selecting".equals(result) || "selection_pending".equals(result))
                        ? 350L : 700L;
                postTask(accountIndex, () -> storeAllBeforeHang(accountIndex, view, continuation,
                        manual, attempt + 1), delay);
            } else if ("missing".equals(result) && attempt < 10) {
                if (attempt == 0 || attempt == 5) {
                    host.prepareAutomation(accountIndex, false);
                    host.openAfk(accountIndex);
                }
                postTask(accountIndex, () -> storeAllBeforeHang(accountIndex, view, continuation,
                        manual, attempt + 1), 2_000L);
            } else if ("selection_pending".equals(result) || "selecting".equals(result)) {
                closeWarehouseModal(view);
                updateState(accountIndex, "存仓选择状态未及时刷新，已跳过本轮并继续挂机");
                postTask(accountIndex, continuation, 500L);
            } else {
                closeWarehouseModal(view);
                updateState(accountIndex, "挂机前全背包存仓未找到入口（" + result
                        + "），已跳过本轮并继续后续流程");
                postTask(accountIndex, continuation, 500L);
            }
        });
    }

    private void updateState(int accountIndex, String message) {
        RuntimeState state = states[accountIndex];
        state.lastMessage = message;
        state.updatedAt = System.currentTimeMillis();
        host.onAutomationChanged();
    }

    private void finish(int accountIndex, String task, String status,
                        String message, boolean manual) {
        RuntimeState state = states[accountIndex];
        boolean dailyRoutine = state.dailyRoutineMode;
        if (dailyRoutine && ("daily_routine".equals(task)
                || "dungeon_queue".equals(task) || "temple".equals(task))) {
            task = "daily_routine";
            if ("ok".equals(status) && !state.dailyRoutineFailureReason.isBlank()) {
                status = "error";
                message = message + "；部分步骤未验证：" + state.dailyRoutineFailureReason;
            }
            if ("ok".equals(status)) {
                preferences.edit().putLong(PREF_DAILY_ROUTINE_LAST + accountIndex,
                        System.currentTimeMillis()).apply();
            }
            state.dailyRoutineMode = false;
        }
        state.epoch.advance();
        state.busy = false;
        state.equipmentVerificationToken = "";
        state.task = task;
        state.status = status;
        state.lastMessage = message;
        state.updatedAt = System.currentTimeMillis();
        state.awaitingTempleConfirmation = false;
        state.confirmationDeadlineAt = 0L;
        if (BuildConfig.LOCAL_DEV_ENABLED) {
            android.util.Log.i("PlayKeeperDev", "automation_finished accountIndex=" + accountIndex
                    + " task=" + task + " status=" + status
                    + ("error".equals(status) ? " automation_failure" : ""));
        }
        if ("error".equals(status)) {
            host.captureAutomationFailure(accountIndex, task, message);
        } else if ("ok".equals(status)) {
            host.clearAutomationFailure(accountIndex, task);
        }
        host.onAutomationChanged();
        if (manual || "error".equals(status)) {
            host.showMessage(accountName(accountIndex) + "：" + message);
        }
    }

    private void requireAccount(int accountIndex) {
        if (accountIndex < 0 || accountIndex >= states.length) {
            throw new IllegalArgumentException("账号索引无效");
        }
    }

    private List<String> parseAllowedItems(String value, Set<String> allowed) {
        Set<String> unique = new LinkedHashSet<>();
        if (value != null) {
            for (String item : value.split("[,，\\n]")) {
                String safe = item.replaceAll("[\\r\\t]", " ").trim();
                if (allowed.contains(safe)) {
                    unique.add(safe);
                }
            }
        }
        return new ArrayList<>(unique);
    }

    private List<String> parseAuctionItems(String value) {
        Set<String> unique = new LinkedHashSet<>();
        if (value != null) {
            for (String item : value.split("[,，\\n]")) {
                String safe = item.replaceAll("[\\r\\t]", " ").trim();
                if (safe.isBlank()) continue;
                if (safe.length() > 30) {
                    throw new IllegalArgumentException("拍卖道具名称不能超过30个字符");
                }
                unique.add(safe);
                if (unique.size() > 10) {
                    throw new IllegalArgumentException("拍卖道具最多填写10种");
                }
            }
        }
        return new ArrayList<>(unique);
    }

    private List<String> parseEquipmentItems(String value) {
        Set<String> unique = new LinkedHashSet<>();
        if (value != null) {
            for (String item : value.split("[,，\\n]")) {
                String safe = item.replaceAll("[\\r\\t]", " ").trim();
                if (safe.isBlank()) continue;
                if (safe.length() > 30) {
                    throw new IllegalArgumentException("装备名称不能超过30个字符");
                }
                unique.add(safe);
                if (unique.size() > 12) {
                    throw new IllegalArgumentException("装备转移最多12件（10装备槽+2卡片槽），将每5件自动分批处理");
                }
            }
        }
        return new ArrayList<>(unique);
    }

    private List<String> parseAutomationItems(String value, int maximum, String label) {
        Set<String> unique = new LinkedHashSet<>();
        if (value != null) {
            for (String item : value.split("[,，\\n]")) {
                String safe = item.replaceAll("[\\r\\t]", " ").trim();
                if (safe.isBlank()) continue;
                if (safe.length() > 30) {
                    throw new IllegalArgumentException(label + "名称不能超过30个字符");
                }
                unique.add(safe);
                if (unique.size() > maximum) {
                    throw new IllegalArgumentException(label + "最多保存" + maximum + "项");
                }
            }
        }
        return new ArrayList<>(unique);
    }

    private List<String> requireAllowedItems(String value, Set<String> allowed,
                                             String operationName) {
        List<String> items = parseAllowedItems(value, allowed);
        if (items.isEmpty()) {
            throw new IllegalArgumentException(operationName + "至少需要选择一种支持的道具");
        }
        Set<String> requested = new LinkedHashSet<>();
        if (value != null) {
            for (String item : value.split("[,，\\n]")) {
                String safe = item.replaceAll("[\\r\\t]", " ").trim();
                if (!safe.isBlank()) requested.add(safe);
            }
        }
        if (!allowed.containsAll(requested)) {
            throw new IllegalArgumentException(operationName + "包含暂不支持的道具");
        }
        return items;
    }

    private String sanitizeBuyer(String value) {
        if (value == null) return "";
        String safe = value.replaceAll("[\\r\\n\\t→,，]", "").trim();
        return safe.length() > 30 ? safe.substring(0, 30) : safe;
    }

    private String sanitizePlayerId(String value) {
        if (value == null) return "";
        String safe = value.replaceAll("[\\r\\n\\t→,，]", "").trim();
        return safe.length() > 30 ? safe.substring(0, 30) : safe;
    }

    private String sanitizeItemName(String value, String fallback) {
        if (value == null) return fallback;
        String safe = value.replaceAll("[\\r\\n\\t]", " ").trim();
        if (safe.isBlank()) return fallback;
        return safe.length() > 30 ? safe.substring(0, 30) : safe;
    }

    private String decodeString(String encoded) {
        if (encoded == null || "null".equals(encoded)) return "";
        try {
            Object decoded = new JSONTokener(encoded).nextValue();
            return decoded instanceof String ? (String) decoded : String.valueOf(decoded);
        } catch (JSONException error) {
            return "";
        }
    }

    private JSONObject decodeObject(String encoded) {
        String decoded = decodeString(encoded);
        if (decoded.isBlank()) return null;
        try {
            return new JSONObject(decoded);
        } catch (JSONException error) {
            return null;
        }
    }

    private String accountName(int accountIndex) {
        return "账号" + (accountIndex + 1);
    }

    private static final class RuntimeState {
        boolean busy;
        String task = "none";
        String status = "idle";
        String lastMessage = "尚未运行";
        long startedAt;
        long updatedAt;
        final Set<String> storeSoldNames = new LinkedHashSet<>();
        String monitorStatus = "unknown";
        String monitorMessage = "等待首次30分钟检查";
        int lastBattleCount = -1;
        long lastBattleCheckAt;
        boolean orientationRecoveryClicked;
        boolean petEquipmentRecoveryReloaded;
        long inventoryAttemptAt;
        long relayRewardEpoch;
        String relayRewardKey = "";
        String rewardRole = "";
        String rewardAccount = "";
        boolean relayRewardAttempted;
        final CompletableTaskEvidence relayRewardEvidence = new CompletableTaskEvidence();
        int completedDungeonCount;
        int equipmentListedInBatch;
        int equipmentMarketActiveCount;
        final Set<String> equipmentBatchNames = new LinkedHashSet<>();
        final Map<String, Integer> equipmentListingRecoveryAttempts = new LinkedHashMap<>();
        boolean equipmentBatchSeen;
        int equipmentBatchEmptyChecks;
        boolean equipmentBuyerTriggered;
        long equipmentWaitStartedAt;
        final Set<String> equipmentPurchasedNames = new LinkedHashSet<>();
        final Set<String> equipmentSkippedNames = new LinkedHashSet<>();
        final Map<String, String> equipmentEquippedBySlot = new LinkedHashMap<>();
        int dungeonIndex;
        boolean dungeonStarted;
        long dungeonStartedAt;
        long dungeonLastProgressAt;
        int dungeonRecoveryAttempts;
        String dungeonLastEvidence = "";
        final DungeonStartEvidenceTracker dungeonStartEvidenceTracker =
                new DungeonStartEvidenceTracker();
        String dungeonStartVerificationStatus = "not_started";
        String dungeonStartVerificationDungeon = "";
        String dungeonStartLastFailureStatus = "";
        String dungeonStartLastFailureDungeon = "";
        String dungeonStartLastFailureReason = "";
        final List<String> dungeonStartLastFailureEvidenceHistory = new ArrayList<>();
        final Set<String> skippedDungeons = new LinkedHashSet<>();
        boolean awaitingTempleConfirmation;
        String confirmationMessage = "";
        String confirmationCompletionMessage = "";
        long confirmationDeadlineAt;
        boolean manualRun;
        final AutomationEpoch epoch = new AutomationEpoch();
        String equipmentVerificationToken = "";
        String equipmentVerificationReason = "";
        String equipmentVerificationSource = "";
        List<String> equipmentVerificationItems = new ArrayList<>();
        int auctionListedCount;
        int auctionPurchasedCount;
        int storagePreparedDungeonIndex = -1;
        int prestigePreparedDungeonIndex = -1;
        boolean dungeonDailySignInPrepared;
        boolean dungeonDailyTasksPrepared;
        boolean dungeonCompletionTasksPrepared;
        boolean dailyRoutineMode;
        String dailyRoutineRunId = "";
        boolean dailyTaskPageLoaded;
        boolean dailyTaskAcceptVerified;
        int dailyTaskCandidateCount = -1;
        int dailyTaskAcceptedCount = -1;
        int dailyTaskNoAcceptStableChecks;
        boolean dailyTaskAcceptTimedOut;
        final CompletableTaskEvidence mainCompletableEvidence = new CompletableTaskEvidence();
        final CompletableTaskEvidence recoveryCompletableEvidence = new CompletableTaskEvidence();
        String activeCompletablePhase = "main";
        String dailyRoutineFailureStep = "";
        String dailyRoutineFailureReason = "";
        boolean captureAutoAttackEnabled;
        boolean captureAttemptedThisBattle;
        int captureRounds;
        boolean towerSkillSelected;
        boolean towerAutoAttackEnabled;
        int adventureRecoverySteps;
        boolean templeStoragePrepared;
        int preHangStoreRows = -1;
        int preHangStoreNoProgressChecks;
        boolean equipmentBuyerPreflightDone;
        String dungeonCompletionMessage = "";
        int linkedEquipmentAccount = -1;
        int equipmentBatchSignalCount;
        boolean equipmentUnequipVerified;
        String selectedDungeonSkill = "";
        boolean apiObservationRunning;
        String apiObservationStatus = "idle";
        String apiObservationMessage = "尚未运行只读接口观察";
        long apiObservationStartedAt;
        long apiObservationCompletedAt;
        int apiObservationGeneration;
        JSONObject apiObservation = new JSONObject();
    }
}
