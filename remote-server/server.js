import crypto from "node:crypto";
import syncFs from "node:fs";
import fs from "node:fs/promises";
import http from "node:http";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { WebSocket, WebSocketServer } from "ws";
import { EightAccountPlan, resolveAccountRoute } from "./eight-account-plan.js";
import { sendCompletionReport, sendDailyRoutineReport } from "./email-report.js";
import { AuthStore } from "./auth-store.js";
import { PlanDiagnosticsStore } from "./plan-diagnostics.js";
import { EquipmentTransferCoordinator } from "./equipment-transfer-coordinator.js";
import { GptDiagnosticAdvisor } from "./gpt-diagnostics.js";
import { DailyRoutinePlan } from "./daily-routine-plan.js";

const currentDirectory = path.dirname(fileURLToPath(import.meta.url));
const publicDirectory = path.join(currentDirectory, "public");
const MAX_MESSAGE_BYTES = 5 * 1024 * 1024;
const MAX_PREVIEW_BYTES = 2_500 * 1024;
const COMMAND_WINDOW_MS = 60_000;
const COMMAND_LIMIT = 180;
const PREVIEW_QUEUE_LIMIT = 128 * 1024;
const INTERACTIVE_OUTCOMES = new Set(["executed", "verified", "awaiting_selection", "no_change", "failed"]);

function interactiveTiming(message) {
  const timing = {};
  if (INTERACTIVE_OUTCOMES.has(message.outcome)) timing.outcome = message.outcome;
  for (const key of ["deviceQueueMs", "deviceExecutionMs"]) {
    if (Number.isSafeInteger(message[key]) && message[key] >= 0 && message[key] <= 30_000) {
      timing[key] = message[key];
    }
  }
  if (Number.isSafeInteger(message.frameSequence) && message.frameSequence >= 0) {
    timing.frameSequence = message.frameSequence;
  }
  return timing;
}
const DEFAULT_DUNGEONS = Object.freeze([
  "绘画小屋", "伊苏王的神墓", "火龙王的宫殿", "史芬克斯密穴"
]);

const commandValidators = {
  switch_account: accountParameters,
  reload_account: accountParameters,
  open_home: accountParameters,
  set_browser_mode(parameters) {
    return accountParameters(parameters)
      && ["desktop", "mobile"].includes(parameters.mode);
  },
  set_orientation(parameters) {
    return accountParameters(parameters)
      && ["landscape", "portrait"].includes(parameters.orientation);
  },
  enter_black_screen: emptyParameters,
  exit_black_screen: emptyParameters,
  keep_player_start: emptyParameters,
  keep_player_exit: emptyParameters,
  request_status: emptyParameters,
  capture_diagnostic_snapshot(parameters) {
    return accountParameters(parameters)
      && (parameters.diagnosticId === undefined
        || (typeof parameters.diagnosticId === "string" && parameters.diagnosticId.length <= 160));
  },
  preview_start(parameters) {
    return accountParameters(parameters)
      && Number.isInteger(parameters.maxWidth)
      && parameters.maxWidth >= 360
      && parameters.maxWidth <= 2560
      && typeof parameters.fps === "number"
      && parameters.fps >= 0.1
      && parameters.fps <= 3;
  },
  preview_stop: emptyParameters,
  pointer_tap(parameters) {
    return accountParameters(parameters)
      && finiteRange(parameters.x, 0, 1)
      && finiteRange(parameters.y, 0, 1)
      && Number.isSafeInteger(parameters.frameSequence)
      && parameters.frameSequence >= 0;
  },
  pointer_swipe(parameters) {
    return accountParameters(parameters)
      && finiteRange(parameters.x1, 0, 1) && finiteRange(parameters.y1, 0, 1)
      && finiteRange(parameters.x2, 0, 1) && finiteRange(parameters.y2, 0, 1)
      && Number.isInteger(parameters.durationMs)
      && parameters.durationMs >= 120 && parameters.durationMs <= 1_500
      && Number.isSafeInteger(parameters.frameSequence)
      && parameters.frameSequence >= 0;
  },
  select_option(parameters) {
    return accountParameters(parameters)
      && typeof parameters.elementToken === "string"
      && /^[A-Za-z0-9_-]{1,80}$/.test(parameters.elementToken)
      && Number.isInteger(parameters.optionIndex)
      && parameters.optionIndex >= 0
      && parameters.optionIndex < 200;
  },
  configure_auto_auction(parameters) {
    return accountParameters(parameters)
      && typeof parameters.enabled === "boolean"
      && Array.isArray(parameters.items)
      && parameters.items.length >= 1
      && parameters.items.length <= 10
      && parameters.items.every((item) => typeof item === "string"
        && item.trim().length >= 1 && item.trim().length <= 30)
      && typeof parameters.buyer === "string"
      && validAccountLabel(parameters.buyer, true)
      && (parameters.price === undefined || (Number.isInteger(parameters.price)
        && parameters.price >= 1 && parameters.price <= 9_999_999))
      && (parameters.reserveCount === undefined
        || (Number.isInteger(parameters.reserveCount) && [0, 1].includes(parameters.reserveCount)))
      && Number.isInteger(parameters.intervalHours)
      && parameters.intervalHours >= 1
      && parameters.intervalHours <= 168;
  },
  configure_auto_sell(parameters) {
    return commandValidators.configure_auto_auction(parameters);
  },
  run_auto_auction: accountParameters,
  run_auto_sell: accountParameters,
  configure_store_sell(parameters) {
    return accountParameters(parameters)
      && typeof parameters.enabled === "boolean"
      && Array.isArray(parameters.items)
      && parameters.items.length === 1
      && parameters.items[0] === "金币券"
      && Number.isInteger(parameters.intervalHours)
      && parameters.intervalHours >= 1
      && parameters.intervalHours <= 168;
  },
  run_store_sell: accountParameters,
  configure_warehouse_sync(parameters) {
    return accountParameters(parameters)
      && typeof parameters.enabled === "boolean"
      && (parameters.storeAll === undefined || typeof parameters.storeAll === "boolean")
      && (validItemList(parameters.items, 10)
        || validLegacyItem(parameters.item));
  },
  run_warehouse_sync: accountParameters,
  configure_dungeon_sequence(parameters) {
    return accountParameters(parameters) && validItemList(parameters.items, 20)
      && (parameters.completeTasks === undefined
        || typeof parameters.completeTasks === "boolean")
      && (parameters.skill === undefined
        || (typeof parameters.skill === "string" && parameters.skill.length <= 30
          && !/[\r\n\t]/.test(parameters.skill)));
  },
  run_dungeon_sequence: accountParameters,
  resume_dungeon_finish(parameters) {
    return accountParameters(parameters) && ["equip", "inventory", "return"].includes(parameters.stage);
  },
  run_daily_routine(parameters) {
    return accountParameters(parameters)
      && typeof parameters.runId === "string"
      && /^[A-Za-z0-9._:-]{1,120}$/.test(parameters.runId)
      && validItemList(parameters.items, 20)
      && (parameters.skill === undefined || (typeof parameters.skill === "string"
        && parameters.skill.length <= 30 && !/[\r\n\t]/.test(parameters.skill)))
      && typeof parameters.returnMap === "string"
      && parameters.returnMap.trim().length >= 1
      && parameters.returnMap.trim().length <= 30;
  },
  configure_adventure(parameters) {
    return accountParameters(parameters)
      && typeof parameters.map === "string"
      && parameters.map.trim().length >= 1
      && parameters.map.trim().length <= 30
      && !/[\r\n\t]/.test(parameters.map);
  },
  run_auto_capture: accountParameters,
  run_tower_battle: accountParameters,
  run_daily_tasks: accountParameters,
  run_completed_tasks: accountParameters,
  run_api_observation: accountParameters,
  configure_prestige_items(parameters) {
    return accountParameters(parameters)
      && typeof parameters.enabled === "boolean"
      && validItemList(parameters.items, 10);
  },
  run_prestige_items: accountParameters,
  configure_inventory_monitor(parameters) {
    return accountParameters(parameters) && validItemList(parameters.items, 20);
  },
  run_inventory_snapshot: accountParameters,
  set_daily_completion(parameters) {
    return accountParameters(parameters)
      && ["equipment", "dungeon"].includes(parameters.kind)
      && typeof parameters.completed === "boolean";
  },
  configure_equipment_transfer(parameters) {
    return accountParameters(parameters)
      && Array.isArray(parameters.items)
      && parameters.items.length >= 1
      && parameters.items.length <= 12
      && parameters.items.every((item) => typeof item === "string"
        && item.trim().length >= 1 && item.trim().length <= 30)
      && Number.isInteger(parameters.price)
      && parameters.price >= 1
      && parameters.price <= 9_999_999
      && typeof parameters.buyer === "string"
      && validAccountLabel(parameters.buyer, true);
  },
  run_equipment_sell: accountParameters,
  run_equipment_buy: equipmentBuyParameters,
  confirm_equipment_verification(parameters) {
    return accountParameters(parameters)
      && typeof parameters.verificationToken === "string"
      && /^[a-f0-9]{8}-[a-f0-9]{4}-4[a-f0-9]{3}-[89ab][a-f0-9]{3}-[a-f0-9]{12}$/.test(parameters.verificationToken);
  },
  run_seller_cleanup: accountParameters,
  cancel_automation: accountParameters,
  run_auction_buy: accountParameters,
  resolve_temple_confirmation(parameters) {
    return accountParameters(parameters) && typeof parameters.enterTemple === "boolean";
  },
  configure_temple_guard(parameters) {
    return accountParameters(parameters) && typeof parameters.enabled === "boolean";
  },
  configure_return_hang(parameters) {
    return accountParameters(parameters)
      && typeof parameters.map === "string"
      && parameters.map.trim().length >= 1
      && parameters.map.trim().length <= 30;
  },
  run_temple_guard: accountParameters
};

function validItemList(items, maximum) {
  return Array.isArray(items)
    && items.length >= 1
    && items.length <= maximum
    && items.every((item) => typeof item === "string"
      && item.trim().length >= 1 && item.trim().length <= 30
      && !/[\r\n\t]/.test(item));
}

function validAccountLabel(value, allowEmpty = false) {
  if (typeof value !== "string") return false;
  const label = value.trim();
  if (!label) return allowEmpty;
  return label.length <= 30 && !/[\r\n\t→,，]/.test(label);
}

function validLegacyItem(item) {
  return typeof item === "string"
    && item.trim().length >= 1
    && item.trim().length <= 30
    && !/[\r\n\t]/.test(item);
}

function finiteRange(value, minimum, maximum) {
  return typeof value === "number" && Number.isFinite(value)
    && value >= minimum && value <= maximum;
}

const MAX_ACCOUNT_INDEX = 15;

function accountParameters(parameters) {
  return Number.isInteger(parameters?.accountIndex)
    && parameters.accountIndex >= 0
    && parameters.accountIndex <= MAX_ACCOUNT_INDEX;
}

function equipmentBuyParameters(parameters) {
  return accountParameters(parameters)
    && (parameters.sellerAccountIndex === undefined
      || (Number.isInteger(parameters.sellerAccountIndex)
        && parameters.sellerAccountIndex >= -1
        && parameters.sellerAccountIndex <= MAX_ACCOUNT_INDEX))
    && (parameters.recovery === undefined || typeof parameters.recovery === "boolean");
}

function emptyParameters(parameters) {
  return parameters !== null && typeof parameters === "object" && !Array.isArray(parameters);
}

function safeEqual(actual, expected) {
  const actualBuffer = Buffer.from(String(actual ?? ""));
  const expectedBuffer = Buffer.from(String(expected ?? ""));
  return actualBuffer.length === expectedBuffer.length
    && crypto.timingSafeEqual(actualBuffer, expectedBuffer);
}

function sendJson(socket, value) {
  if (socket.readyState === WebSocket.OPEN) {
    socket.send(JSON.stringify(value));
  }
}

function securityHeaders(response) {
  response.setHeader("X-Content-Type-Options", "nosniff");
  response.setHeader("X-Frame-Options", "DENY");
  response.setHeader("Referrer-Policy", "no-referrer");
  response.setHeader("Permissions-Policy", "camera=(), microphone=(), geolocation=()");
  response.setHeader(
    "Content-Security-Policy",
    "default-src 'self'; connect-src 'self' ws: wss:; img-src 'self' data:; "
      + "style-src 'self'; script-src 'self'; object-src 'none'; frame-ancestors 'none'; "
      + "base-uri 'none'; form-action 'self'"
  );
}

const mimeTypes = new Map([
  [".html", "text/html; charset=utf-8"],
  [".js", "text/javascript; charset=utf-8"],
  [".css", "text/css; charset=utf-8"],
  [".json", "application/json; charset=utf-8"],
  [".svg", "image/svg+xml"]
]);

async function serveHttp(request, response) {
  securityHeaders(response);
  if (request.url === "/health") {
    response.writeHead(200, { "Content-Type": "application/json; charset=utf-8" });
    response.end(JSON.stringify({ ok: true, service: "play-keeper-relay", version: "2.0.11" }));
    return;
  }
  if (request.method !== "GET" && request.method !== "HEAD") {
    response.writeHead(405, { Allow: "GET, HEAD" });
    response.end();
    return;
  }

  const requestPath = new URL(request.url, "http://localhost").pathname;
  const relative = requestPath === "/" ? "index.html" : requestPath.slice(1);
  const normalized = path.normalize(relative);
  if (normalized.startsWith("..") || path.isAbsolute(normalized)) {
    response.writeHead(403);
    response.end("Forbidden");
    return;
  }
  try {
    const contents = await fs.readFile(path.join(publicDirectory, normalized));
    response.writeHead(200, {
      "Content-Type": mimeTypes.get(path.extname(normalized)) ?? "application/octet-stream",
      "Cache-Control": normalized === "index.html" ? "no-store" : "public, max-age=3600"
    });
    response.end(request.method === "HEAD" ? undefined : contents);
  } catch (error) {
    response.writeHead(error?.code === "ENOENT" ? 404 : 500);
    response.end(error?.code === "ENOENT" ? "Not found" : "Server error");
  }
}

function normalizePlanOptions(value) {
  const source = value && typeof value === "object" && !Array.isArray(value) ? value : {};
  const resourceItems = Array.isArray(source.resourceItems) ? source.resourceItems : undefined;
  const inventoryItems = Array.isArray(source.inventoryItems)
    ? source.inventoryItems : (resourceItems ?? undefined);
  const resourceReserveCount = source.resourceReserveCount === undefined
    ? 1 : Number(source.resourceReserveCount);
  const dungeonItems = Array.isArray(source.dungeonItems) ? source.dungeonItems : [...DEFAULT_DUNGEONS];
  const routeLabels = Array.isArray(source.routeLabels)
    ? source.routeLabels.map((label) => String(label).trim()).filter(Boolean)
    : ["hao", "hao1", "hao2", "hao3", "hao4", "hao5", "hao6", "hao7", "hao"];
  const equipmentItems = Array.isArray(source.equipmentItems)
    ? source.equipmentItems.map((item) => String(item).trim()).filter(Boolean) : undefined;
  const equipmentPrice = source.equipmentPrice === undefined ? 920 : Number(source.equipmentPrice);
  const resourcePrice = source.resourcePrice === undefined ? 920 : Number(source.resourcePrice);
  const disconnectGraceSeconds = source.disconnectGraceSeconds === undefined
    ? 120 : Number(source.disconnectGraceSeconds);
  const timeoutSource = source.phaseTimeoutSeconds && typeof source.phaseTimeoutSeconds === "object"
    ? source.phaseTimeoutSeconds : {};
  const timeoutDefaults = { starting_leg: 120, seller_running: 240, buyer_running: 720,
    resource_auction_running: 240, standalone_main_running: 900, main_buy_running: 90 };
  const phaseTimeouts = {};
  for (const [phase, fallback] of Object.entries(timeoutDefaults)) {
    const seconds = timeoutSource[phase] === undefined ? fallback : Number(timeoutSource[phase]);
    if (!Number.isInteger(seconds) || seconds < 30 || seconds > 3600) {
      throw new Error("阶段超时需为30–3600秒");
    }
    phaseTimeouts[phase] = seconds * 1000;
  }
  if (resourceItems !== undefined && !validItemList(resourceItems, 10)) {
    throw new Error("道具组合无效");
  }
  if (inventoryItems !== undefined && !validItemList(inventoryItems, 20)) {
    throw new Error("统一背包检查项目无效");
  }
  if (!Number.isInteger(resourceReserveCount) || ![0, 1].includes(resourceReserveCount)) {
    throw new Error("道具保留数量只能是0或1");
  }
  if (!validItemList(dungeonItems, 20)) throw new Error("副本组合无效");
  if (routeLabels.length < 3 || routeLabels.length > 17
      || routeLabels[0] !== routeLabels.at(-1)
      || new Set(routeLabels.slice(0, -1)).size !== routeLabels.length - 1
      || routeLabels.slice(0, -1).some((label) => !validAccountLabel(label))) {
    throw new Error("装备路线必须首尾为同一主号，且参与账号不能重复");
  }
  if (equipmentItems !== undefined
      && (!validItemList(equipmentItems, 12) || new Set(equipmentItems).size !== equipmentItems.length)) {
    throw new Error("装备套装必须包含1–12件不重复装备");
  }
  if (!Number.isInteger(equipmentPrice) || equipmentPrice < 1 || equipmentPrice > 9_999_999) {
    throw new Error("装备定向转移单价无效");
  }
  if (!Number.isInteger(resourcePrice) || resourcePrice < 1 || resourcePrice > 9_999_999) {
    throw new Error("道具拍卖/购买单价无效");
  }
  if (!Number.isInteger(disconnectGraceSeconds) || disconnectGraceSeconds < 30
      || disconnectGraceSeconds > 600) throw new Error("断线宽限期需为30–600秒");
  const returnMap = typeof source.returnMap === "string" ? source.returnMap.trim() : "圣兽云殿";
  if (!returnMap || returnMap.length > 30) throw new Error("返回挂机副本无效");
  const sourceReturnMaps = source.returnMaps && typeof source.returnMaps === "object"
    && !Array.isArray(source.returnMaps) ? source.returnMaps : {};
  const returnMaps = {};
  for (const label of routeLabels.slice(0, -1)) {
    const map = typeof sourceReturnMaps[label] === "string"
      ? sourceReturnMaps[label].trim() : returnMap;
    if (!map || map.length > 30 || /[\r\n\t]/.test(map)) {
      throw new Error(`${label} 返回挂机副本无效`);
    }
    returnMaps[label] = map;
  }
  const reportEmail = typeof source.reportEmail === "string"
    ? source.reportEmail.trim() : "";
  if (reportEmail && !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(reportEmail)) throw new Error("报告邮箱格式无效");
  return { resourceItems, resourceReserveCount, inventoryItems,
    dungeonItems, routeLabels, equipmentItems, equipmentPrice, resourcePrice,
    claimBeforeReturn: source.claimBeforeReturn === true,
    resourceAuctionEnabled: source.resourceAuctionEnabled === true,
    returnMap, returnMaps, reportEmail,
    disconnectGraceSeconds, disconnectGraceMs: disconnectGraceSeconds * 1000,
    phaseTimeoutSeconds: Object.fromEntries(Object.entries(phaseTimeouts)
      .map(([phase, milliseconds]) => [phase, milliseconds / 1000])),
    phaseTimeouts };
}

function normalizeDailyRoutineOptions(value) {
  const source = value && typeof value === "object" && !Array.isArray(value) ? value : {};
  const accountLabels = Array.isArray(source.accountLabels)
    ? [...new Set(source.accountLabels.map((item) => String(item).trim()).filter(Boolean))] : [];
  if (accountLabels.length < 1 || accountLabels.length > 16
      || accountLabels.some((label) => !validAccountLabel(label))) {
    throw new Error("每日任务账号列表无效");
  }
  const dungeonItems = Array.isArray(source.dungeonItems)
    ? source.dungeonItems : [...DEFAULT_DUNGEONS];
  if (!validItemList(dungeonItems, 20)) throw new Error("每日任务副本组合无效");
  const returnMap = typeof source.returnMap === "string" ? source.returnMap.trim() : "圣诞小屋";
  if (!returnMap || returnMap.length > 30 || /[\r\n\t]/.test(returnMap)) {
    throw new Error("完成后挂机副本无效");
  }
  const sourceMaps = source.returnMaps && typeof source.returnMaps === "object"
    && !Array.isArray(source.returnMaps) ? source.returnMaps : {};
  const returnMaps = {};
  for (const label of accountLabels) {
    const map = typeof sourceMaps[label] === "string" && sourceMaps[label].trim()
      ? sourceMaps[label].trim() : returnMap;
    if (map.length > 30 || /[\r\n\t]/.test(map)) throw new Error(`${label} 完成后挂机副本无效`);
    returnMaps[label] = map;
  }
  const skill = typeof source.skill === "string" ? source.skill.trim() : "auto";
  if (skill.length > 30 || /[\r\n\t]/.test(skill)) throw new Error("每日任务技能无效");
  const resourceItems = Array.isArray(source.resourceItems) ? source.resourceItems : undefined;
  if (resourceItems !== undefined && !validItemList(resourceItems, 10)) throw new Error("拍卖道具无效");
  const resourcePrice = source.resourcePrice === undefined ? 920 : Number(source.resourcePrice);
  const resourceReserveCount = source.resourceReserveCount === undefined
    ? 1 : Number(source.resourceReserveCount);
  if (!Number.isInteger(resourcePrice) || resourcePrice < 1 || resourcePrice > 9_999_999) {
    throw new Error("拍卖价格无效");
  }
  if (![0, 1].includes(resourceReserveCount)) throw new Error("道具保留数量无效");
  const emailNotify = source.emailNotify === true;
  const reportEmail = typeof source.reportEmail === "string" ? source.reportEmail.trim() : "";
  if (emailNotify && !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(reportEmail)) throw new Error("通知邮箱格式无效");
  const scheduleTime = typeof source.scheduleTime === "string" ? source.scheduleTime : "04:00";
  if (!/^([01]\d|2[0-3]):[0-5]\d$/.test(scheduleTime)) throw new Error("每日任务定时时间无效");
  return { accountLabels, dungeonItems, returnMap, returnMaps, skill,
    resourceItems, resourcePrice, resourceReserveCount, emailNotify, reportEmail,
    scheduleEnabled: source.scheduleEnabled === true && source.scheduleConfirmed === true, scheduleConfirmed: source.scheduleConfirmed === true, scheduleTime,
    scheduleTimeZone: "Asia/Shanghai",
    scheduleLastRunDate: typeof source.scheduleLastRunDate === "string"
      ? source.scheduleLastRunDate : "",
    scheduleLastAttemptAt: Number(source.scheduleLastAttemptAt) || 0,
    scheduleLastError: typeof source.scheduleLastError === "string"
      ? source.scheduleLastError.slice(0, 160) : "" };
}

function defaultPlanSchedule() {
  return { enabled: false, time: "04:00", timeZone: "Asia/Shanghai", lastRunDate: "",
    lastAttemptAt: 0, lastError: "", options: normalizePlanOptions({}) };
}

function normalizePlanSchedule(value, previous = defaultPlanSchedule()) {
  const source = value && typeof value === "object" && !Array.isArray(value) ? value : {};
  const time = typeof source.time === "string" ? source.time : previous.time;
  if (!/^([01]\d|2[0-3]):[0-5]\d$/.test(time)) throw new Error("每日运行时间无效");
  return { enabled: source.enabled === true, time, timeZone: "Asia/Shanghai",
    lastRunDate: typeof source.lastRunDate === "string" ? source.lastRunDate : (previous.lastRunDate || ""),
    lastAttemptAt: Number(source.lastAttemptAt ?? previous.lastAttemptAt) || 0,
    lastError: typeof source.lastError === "string" ? source.lastError.slice(0, 160) : "",
    options: normalizePlanOptions(source.options ?? previous.options) };
}

function normalizeWorkspace(value, schedule) {
  const source = value && typeof value === "object" && !Array.isArray(value) ? value : {};
  const routeLabels = schedule.options.routeLabels;
  const accountLabels = [...new Set(routeLabels.slice(0, -1))];
  const field = (name) => typeof source[name] === "string" ? source[name].trim() : "";
  const quickAuctionAccount = field("quickAuctionAccount");
  const quickHangAccount = field("quickHangAccount");
  const auctionBuyer = field("auctionBuyer");
  const equipmentBuyer = field("equipmentBuyer");
  const quickBuyPrice = Number(source.quickBuyPrice ?? 920);
  const quickHangMap = field("quickHangMap") || schedule.options.returnMap;
  for (const label of [quickAuctionAccount, quickHangAccount, auctionBuyer, equipmentBuyer]) {
    if (!validAccountLabel(label, true)) throw new Error("账号名称格式无效");
  }
  if (!quickHangMap || quickHangMap.length > 30 || /[\r\n\t]/.test(quickHangMap)) {
    throw new Error("快捷挂机副本名称无效");
  }
  if (!Number.isInteger(quickBuyPrice) || quickBuyPrice < 1 || quickBuyPrice > 9_999_999) {
    throw new Error("快捷拍卖/购买单价无效");
  }
  return { accountLabels, mainAccount: routeLabels[0], quickAuctionAccount,
    quickBuyPrice, quickHangAccount, quickHangMap, auctionBuyer, equipmentBuyer };
}

function loadPlanSchedule(file, logger) {
  try {
    if (!syncFs.existsSync(file)) return defaultPlanSchedule();
    return normalizePlanSchedule(JSON.parse(syncFs.readFileSync(file, "utf8")));
  } catch (error) {
    logger.warn?.("Unable to load plan schedule", error.message);
    return defaultPlanSchedule();
  }
}

function savePlanSchedule(file, schedule, logger) {
  try {
    syncFs.mkdirSync(path.dirname(file), { recursive: true });
    syncFs.writeFileSync(file, `${JSON.stringify(schedule, null, 2)}\n`, { mode: 0o600 });
  } catch (error) {
    logger.warn?.("Unable to save plan schedule", error.message);
  }
}

function loadPlanState(file, logger) {
  try {
    if (!syncFs.existsSync(file)) return null;
    const value = JSON.parse(syncFs.readFileSync(file, "utf8"));
    return value && typeof value === "object" && !Array.isArray(value) ? value : null;
  } catch (error) {
    logger.warn?.("Unable to load plan state", error.message);
    return null;
  }
}

function savePlanState(file, state, logger) {
  try {
    syncFs.mkdirSync(path.dirname(file), { recursive: true });
    const temporary = `${file}.tmp`;
    syncFs.writeFileSync(temporary, `${JSON.stringify(state, null, 2)}\n`, { mode: 0o600 });
    syncFs.renameSync(temporary, file);
  } catch (error) {
    logger.warn?.("Unable to save plan state", error.message);
  }
}

function timeToMinutes(time) {
  const [hours, minutes] = time.split(":").map(Number);
  return hours * 60 + minutes;
}

function zonedClock(timestamp, timeZone) {
  const parts = new Intl.DateTimeFormat("en-CA", { timeZone, year: "numeric", month: "2-digit",
    day: "2-digit", hour: "2-digit", minute: "2-digit", hourCycle: "h23" })
    .formatToParts(new Date(timestamp));
  const values = Object.fromEntries(parts.map((part) => [part.type, part.value]));
  return { date: `${values.year}-${values.month}-${values.day}`,
    minutes: Number(values.hour) * 60 + Number(values.minute) };
}

export function createRelayServer({ adminToken, deviceToken, logger = console,
  planScheduleFile, planStateFile, authFile } = {}) {
  if (!adminToken || adminToken.length < 16 || !deviceToken || deviceToken.length < 16) {
    throw new Error("ADMIN_TOKEN and DEVICE_TOKEN must each contain at least 16 characters");
  }

  const server = http.createServer((request, response) => {
    serveHttp(request, response).catch((error) => {
      logger.error("HTTP request failed", error);
      if (!response.headersSent) response.writeHead(500);
      response.end();
    });
  });
  const deviceServer = new WebSocketServer({ noServer: true, maxPayload: MAX_MESSAGE_BYTES });
  const controlServer = new WebSocketServer({ noServer: true, maxPayload: MAX_MESSAGE_BYTES });
  const devices = new Map();
  const controllers = new Set();
  const pendingPlanCommands = new Map();
  const pendingDailyRoutineCommands = new Map();
  const dailyRoutineReportsSent = new Set();
  const pendingTransferCommands = new Map();
  const latestDiagnosticFrames = new Map();
  const pendingDiagnostics = new Map();
  const diagnosticsInFlight = new Set();
  const diagnosticsQueued = new Set();
  const authStoreFile = authFile || process.env.AUTH_STORE_FILE
    || path.join(currentDirectory, "data", "users.json");
  const authStore = new AuthStore(authStoreFile, adminToken);
  const planDiagnostics = new PlanDiagnosticsStore(
    process.env.PLAN_DIAGNOSTICS_DIR || path.join(path.dirname(authStoreFile), "diagnostics"), logger);
  const gptDiagnostics = new GptDiagnosticAdvisor({ logger });
  const scheduleFile = planScheduleFile || process.env.PLAN_SETTINGS_FILE
    || path.join(currentDirectory, "data", "plan-schedule.json");
  const stateFile = planStateFile || process.env.PLAN_STATE_FILE
    || (planScheduleFile ? `${scheduleFile}.state` : path.join(currentDirectory, "data", "plan-state.json"));
  let planSchedule = loadPlanSchedule(scheduleFile, logger);

  function dispatchDeviceCommand(deviceId, command, parameters, options = {}) {
    const validator = commandValidators[command];
    if (!validator || !validator(parameters)) throw new Error("计划生成了无效命令");
    const target = devices.get(deviceId);
    if (!target) throw new Error(`设备 ${deviceId} 当前不在线`);
    const now = Date.now();
    const commandId = crypto.randomUUID();
    sendJson(target.socket, {
      type: "command.request",
      commandId,
      stepId: typeof options.stepId === "string" ? options.stepId : commandId,
      command,
      parameters,
      issuedAt: now,
      expiresAt: now + Math.max(30_000, Number(options.expiresInMs) || 300_000)
    });
    return commandId;
  }

  const userPlans = new Map();
  const userPlansDir = `${stateFile}.user-cycles`;
  const planKey = (username) => String(username || "");
  const userPlanFile = (key) => path.join(userPlansDir, Buffer.from(key).toString("hex") + ".json");

  function getUserPlan(username) {
    const key = planKey(username);
    if (userPlans.has(key)) return userPlans.get(key);
    const engine = new EightAccountPlan({
      emitAction(action) {
        const commandId = dispatchDeviceCommand(
          action.deviceId, action.command, action.parameters,
          { stepId: action.stepId, expiresInMs: 300_000 });
        pendingPlanCommands.set(commandId, { engine, action: structuredClone(action),
          sentAt: Date.now(), retryCount: 0 });
        broadcast({
          type: "plan.command",
          plan: "eight_account_daily",
          commandId,
          ...action,
          timestamp: Date.now()
        });
      },
      async onComplete(plan) {
        try {
          const result = await sendCompletionReport(plan);
          if (engine.snapshot().runId !== plan.runId) return;
          const payload = engine.updateEmailStatus(result.status);
          publishPlan(payload);
        } catch (error) {
          if (engine.snapshot().runId !== plan.runId) return;
          const payload = engine.updateEmailStatus(
            `发送失败：${String(error?.message || error).slice(0, 80)}`);
          publishPlan(payload);
        }
      }
    });
    userPlans.set(key, engine);
    return engine;
  }

  const legacyPlan = loadPlanState(stateFile, logger);
  if (!syncFs.existsSync(userPlansDir) && legacyPlan?.runId) {
    const key = planKey(legacyPlan.ownerUsername);
    syncFs.mkdirSync(userPlansDir, { recursive: true, mode: 0o700 });
    savePlanState(userPlanFile(key), legacyPlan, logger);
  }
  if (syncFs.existsSync(userPlansDir)) {
    for (const file of syncFs.readdirSync(userPlansDir)) {
      if (!/^(?:[a-f0-9]{2})*\.json$/.test(file)) continue;
      const saved = loadPlanState(path.join(userPlansDir, file), logger);
      if (saved?.runId) getUserPlan(saved.ownerUsername).restore(saved);
    }
  }

  function updateUserPlan(engine, update) {
    const before = JSON.stringify(engine.snapshot());
    const after = update(engine);
    if (JSON.stringify(after) !== before) publishPlan(after);
  }

  function occupiedCycleAccounts(except) {
    return [...userPlans.values()].filter(engine => engine !== except)
      .flatMap(engine => {
        const snapshot = engine.snapshot();
        return ["running", "reconnecting", "intervention"].includes(snapshot.status)
          ? snapshot.route || [] : [];
      });
  }

  function assertNoCycleConflict(route, except) {
    const occupied = occupiedCycleAccounts(except);
    if (dailyRoutinePlan.isActive()) occupied.push(...dailyRoutinePlan.snapshot().accounts);
    const conflict = route.find(account => occupied.some(active =>
      active.deviceId === account.deviceId && active.accountIndex === account.accountIndex));
    if (conflict) throw new Error(`账号 ${conflict.accountLabel} 已参与另一装备循环`);
  }
  const equipmentTransfer = new EquipmentTransferCoordinator({
    emitAction(action) {
      const commandId = dispatchDeviceCommand(action.deviceId, action.command, action.parameters);
      if (action.command !== "cancel_automation") {
        pendingTransferCommands.set(commandId, { action: structuredClone(action), sentAt: Date.now() });
      }
      broadcast({ type: "equipment.transfer.command", ...action, timestamp: Date.now() });
    },
    onUpdate(payload) {
      savePlanState(`${stateFile}.transfer`, payload, logger);
      for (const controller of controllers) {
        if (controller.user?.role === "admin" || controller.user?.id === payload.ownerId) {
          sendJson(controller, { type: "equipment.transfer.update", payload });
        }
      }
    }
  });
  equipmentTransfer.restore(loadPlanState(`${stateFile}.transfer`, logger));

  function publishDailyRoutine(payload) {
    savePlanState(`${stateFile}.daily-routine`, payload, logger);
    const deviceIds = [...new Set((payload.accounts || []).map((entry) => entry.deviceId))];
    for (const controller of controllers) {
      if (controller.user?.role === "admin" || deviceIds.every((deviceId) =>
        authStore.canAccess(controller.user, deviceId))) {
        sendJson(controller, { type: "daily.routine.update", payload });
      }
    }
    if (["success", "error"].includes(payload.status) && payload.options?.emailNotify
        && payload.options?.reportEmail && !dailyRoutineReportsSent.has(payload.runId)) {
      dailyRoutineReportsSent.add(payload.runId);
      sendDailyRoutineReport(dailyRoutinePlan.completionReport()).then((result) => {
        broadcast({ type: "daily.routine.email", message: result.status });
      }).catch((error) => broadcast({ type: "daily.routine.email",
        message: `发送失败：${String(error?.message || error).slice(0, 120)}` }));
    }
  }

  const dailyRoutinePlan = new DailyRoutinePlan({
    emitAction(action) {
      const commandId = dispatchDeviceCommand(action.deviceId, action.command, action.parameters,
        { stepId: action.stepId, expiresInMs: 300_000 });
      pendingDailyRoutineCommands.set(commandId, { action: structuredClone(action), sentAt: Date.now() });
    },
    onUpdate: publishDailyRoutine,
    onAuctionReady(plan) {
      const options = plan.options || {};
      const main = options.accountLabels.includes("hao") ? "hao" : options.accountLabels[0];
      const routeLabels = [main, ...options.accountLabels.filter((label) => label !== main), main];
      startResourceSweep({ ...options, routeLabels },
        { id: plan.ownerId, username: plan.ownerUsername, role: "user" });
      dailyRoutinePlan.markAuctionHandoff();
    }
  });

  function deviceSummary(entry) {
    return {
      deviceId: entry.deviceId,
      connectedAt: entry.connectedAt,
      appVersion: entry.appVersion,
      connectionSessionId: entry.connectionSessionId || "",
      telemetrySequence: Number(entry.telemetrySequence || 0),
      telemetry: entry.telemetry ?? null
    };
  }

  function messageDeviceId(value) {
    return value?.deviceId || value?.device?.deviceId || value?.action?.deviceId || "";
  }

  function broadcast(value) {
    const deviceId = messageDeviceId(value);
    for (const controller of controllers) {
      if (!deviceId || authStore.canAccess(controller.user, deviceId)) sendJson(controller, value);
    }
  }

  function publishPlan(payload) {
    syncFs.mkdirSync(userPlansDir, { recursive: true, mode: 0o700 });
    savePlanState(userPlanFile(planKey(payload.ownerUsername)), payload, logger);
    savePlanState(stateFile, payload, logger);
    planDiagnostics.append(payload);
    for (const controller of controllers) {
      if (planKey(controller.user?.username) === planKey(payload.ownerUsername)) {
        sendJson(controller, { type: "plan.update", plan: "eight_account_daily", payload });
      }
    }
    if (payload?.diagnosticRequested) queuePlanDiagnostic(payload);
  }

  function diagnosticTarget(plan) {
    const label = plan?.errorAccount || plan?.equipmentHolderLabel;
    return (plan?.route || []).find((entry) => entry?.accountLabel === label)
      || plan?.route?.[Math.max(0, Number(plan?.legIndex || 0) + 1)]
      || plan?.route?.[0] || null;
  }

  async function completePlanDiagnostic(plan, screenshot = null) {
    const key = `${plan.runId}:${plan.diagnosticReason || plan.error}`;
    diagnosticsQueued.delete(key);
    if (diagnosticsInFlight.has(key)) return;
    diagnosticsInFlight.add(key);
    try {
      const deviceIds = [...new Set((plan.route || []).map((entry) => entry.deviceId).filter(Boolean))];
      const summaries = deviceIds.map((deviceId) => devices.get(deviceId)).filter(Boolean)
        .map(deviceSummary);
      const suggestion = await gptDiagnostics.analyze({ plan, devices: summaries, screenshot });
      planDiagnostics.writeBundle(plan, { devices: summaries, screenshot, gptSuggestion: suggestion });
      const engine = userPlans.get(planKey(plan.ownerUsername));
      if (engine?.snapshot().runId === plan.runId) {
        publishPlan(engine.applyGptSuggestion(suggestion));
      }
    } finally {
      diagnosticsInFlight.delete(key);
    }
  }

  function queuePlanDiagnostic(plan) {
    const key = `${plan.runId}:${plan.diagnosticReason || plan.error}`;
    if (diagnosticsQueued.has(key) || diagnosticsInFlight.has(key)) return;
    diagnosticsQueued.add(key);
    const target = diagnosticTarget(plan);
    const cached = target ? latestDiagnosticFrames.get(target.deviceId) : null;
    if (cached && Date.now() - cached.timestamp < 60_000) {
      completePlanDiagnostic(structuredClone(plan), cached.payload);
      return;
    }
    if (!target || !devices.has(target.deviceId)) {
      completePlanDiagnostic(structuredClone(plan), null);
      return;
    }
    const diagnosticId = `${plan.runId}:${plan.legIndex}:${Date.now()}`;
    pendingDiagnostics.set(diagnosticId, { plan: structuredClone(plan), deviceId: target.deviceId,
      createdAt: Date.now() });
    try {
      dispatchDeviceCommand(target.deviceId, "capture_diagnostic_snapshot",
        { accountIndex: target.accountIndex, diagnosticId },
        { stepId: `diagnostic:${diagnosticId}`, expiresInMs: 60_000 });
    } catch {
      pendingDiagnostics.delete(diagnosticId);
      completePlanDiagnostic(structuredClone(plan), null);
      return;
    }
    const fallback = setTimeout(() => {
      const pending = pendingDiagnostics.get(diagnosticId);
      if (!pending) return;
      pendingDiagnostics.delete(diagnosticId);
      completePlanDiagnostic(pending.plan, null);
    }, 5_000);
    fallback.unref();
  }

  function replayPendingForDevice(deviceId) {
    for (const [oldCommandId, pending] of [...pendingPlanCommands]) {
      const snapshot = pending.engine.snapshot();
      if (snapshot.runId !== pending.action.runId || !["running", "reconnecting"].includes(snapshot.status)) {
        pendingPlanCommands.delete(oldCommandId);
        continue;
      }
      if (pending.action.deviceId !== deviceId) continue;
      try {
        const commandId = dispatchDeviceCommand(deviceId, pending.action.command,
          pending.action.parameters, { stepId: pending.action.stepId, expiresInMs: 300_000 });
        pendingPlanCommands.delete(oldCommandId);
        pendingPlanCommands.set(commandId, { ...pending, sentAt: Date.now(),
          retryCount: Number(pending.retryCount || 0) + 1 });
      } catch {
        // Device may disappear again between authentication and replay. The grace
        // period keeps the plan safe until its next reconnect attempt.
      }
    }
    const alreadyPending = new Set([...pendingPlanCommands.values()]
      .map((pending) => pending.action.stepId));
    for (const engine of userPlans.values()) for (const action of engine.outstandingActionsForDevice(deviceId)) {
      if (alreadyPending.has(action.stepId)) continue;
      try {
        const commandId = dispatchDeviceCommand(deviceId, action.command, action.parameters,
          { stepId: action.stepId, expiresInMs: 300_000 });
        pendingPlanCommands.set(commandId, { engine, action: structuredClone(action),
          sentAt: Date.now(), retryCount: 0 });
      } catch {
        // The normal reconnect grace period remains authoritative.
      }
    }
  }

  function reconcilePendingSteps(deviceId, telemetry) {
    const entries = Array.isArray(telemetry?.executionLedger) ? telemetry.executionLedger : [];
    if (entries.length === 0) return false;
    const byStep = new Map(entries.filter((entry) => typeof entry?.stepId === "string")
      .map((entry) => [entry.stepId, entry]));
    let changed = false;
    for (const [commandId, pending] of [...pendingPlanCommands]) {
      if (pending.action.deviceId !== deviceId) continue;
      const local = byStep.get(pending.action.stepId);
      if (!local || !["running", "completed", "failed"].includes(local.status)) continue;
      pendingPlanCommands.delete(commandId);
      const accepted = local.status === "running"
        || (local.status === "completed" && local.success !== false);
      updateUserPlan(pending.engine, engine => engine.onCommandResult(pending.action, accepted,
        local.message || `APP本地账本对账：${local.status}`));
      changed = true;
    }
    return changed;
  }

  function broadcastSnapshot(controller) {
    sendJson(controller, {
      type: "devices.snapshot",
      devices: [...devices.values()].filter((entry) =>
        authStore.canAccess(controller.user, entry.deviceId)).map(deviceSummary),
      timestamp: Date.now()
    });
  }

  function sendSchedule(controller) {
    const settings = authStore.getSettings(controller.user);
    const schedule = settings.planSchedule
      ? normalizePlanSchedule(settings.planSchedule) : planSchedule;
    sendJson(controller, { type: "user.settings", payload: settings });
    sendJson(controller, { type: "plan.schedule", payload: schedule });
  }

  function accessibleSummaries(user) {
    return [...devices.values()].filter((entry) =>
      authStore.canAccess(user, entry.deviceId)).map(deviceSummary);
  }

  function syncReportedAccounts(deviceId) {
    const ownerId = authStore.ownerIdForDevice(deviceId);
    if (!ownerId) return;
    const labels = [];
    for (const entry of devices.values()) {
      if (authStore.ownerIdForDevice(entry.deviceId) !== ownerId) continue;
      const accounts = Array.isArray(entry.telemetry?.accounts) ? entry.telemetry.accounts : [];
      for (const account of [...accounts].sort((left, right) =>
        Number(left?.index ?? 0) - Number(right?.index ?? 0))) {
        const label = typeof account?.label === "string" ? account.label.trim() : "";
        if (label && !labels.includes(label)) labels.push(label);
      }
    }
    const settings = authStore.syncAccountLabels(ownerId, labels);
    if (!settings) return;
    for (const controller of controllers) {
      if (controller.user?.id === ownerId) {
        sendJson(controller, { type: "user.settings", payload: settings });
        sendJson(controller, { type: "plan.schedule",
          payload: normalizePlanSchedule(settings.planSchedule) });
      }
    }
  }

  function canAccessCurrentPlan(user) {
    if (user?.role === "admin") return true;
    const route = getUserPlan(user?.username).snapshot().route || [];
    return route.length > 0 && route.every((entry) =>
      authStore.canAccess(user, entry.deviceId));
  }

  function assertNoSingleTransferConflict(route) {
    if (!equipmentTransfer.isActive()) return;
    const { seller, buyer } = equipmentTransfer.snapshot();
    const conflict = route.find(account => [seller, buyer].some(active =>
      active?.deviceId === account.deviceId && active.accountIndex === account.accountIndex));
    if (conflict) throw new Error(`账号 ${conflict.accountLabel} 有单次转移正在运行或等待处理`);
  }

  function startConfiguredPlan(options, user = { role: "admin" }) {
    const summaries = accessibleSummaries(user);
    const route = resolveAccountRoute(summaries, options.routeLabels);
    assertNoSingleTransferConflict(route);
    const engine = getUserPlan(user?.username);
    assertNoCycleConflict(route, engine);
    return engine.start(route, {
      claimBeforeReturn: options.claimBeforeReturn === true,
      resourceAuctionEnabled: options.resourceAuctionEnabled === true,
      items: Array.isArray(options.equipmentItems) ? options.equipmentItems : undefined,
      resourceItems: Array.isArray(options.resourceItems) ? options.resourceItems : undefined,
      resourceReserveCount: options.resourceReserveCount,
      inventoryItems: Array.isArray(options.inventoryItems) ? options.inventoryItems : undefined,
      dungeonItems: Array.isArray(options.dungeonItems) ? options.dungeonItems : undefined,
      equipmentPrice: options.equipmentPrice,
      resourcePrice: options.resourcePrice,
      returnMap: typeof options.returnMap === "string" ? options.returnMap : undefined,
      returnMaps: options.returnMaps,
      reportEmail: typeof options.reportEmail === "string" ? options.reportEmail : undefined,
      ownerUsername: typeof user?.username === "string" ? user.username : ""
    });
  }

  function startResourceSweep(options, user = { role: "admin" }) {
    const summaries = accessibleSummaries(user);
    const mainAccount = options.routeLabels[0];
    const routeLabels = [...options.routeLabels.slice(1, -1), mainAccount];
    const route = resolveAccountRoute(summaries, routeLabels);
    assertNoSingleTransferConflict(route);
    const engine = getUserPlan(user?.username);
    assertNoCycleConflict(route, engine);
    return engine.startResourceSweep(route, {
      resourceItems: Array.isArray(options.resourceItems) ? options.resourceItems : undefined,
      resourceReserveCount: options.resourceReserveCount,
      resourcePrice: options.resourcePrice,
      returnMap: typeof options.returnMap === "string" ? options.returnMap : undefined,
      returnMaps: options.returnMaps,
      ownerUsername: typeof user?.username === "string" ? user.username : ""
    });
  }

  function startDailyRoutine(options, user = { role: "admin" }) {
    const route = resolveAccountRoute(accessibleSummaries(user), options.accountLabels);
    const transfer = equipmentTransfer.snapshot();
    const occupied = [
      ...occupiedCycleAccounts(),
      ...(equipmentTransfer.isActive() ? [transfer.seller, transfer.buyer] : [])
    ].filter(Boolean);
    const conflict = route.find(account => occupied.some(active =>
      active.deviceId === account.deviceId && active.accountIndex === account.accountIndex));
    if (conflict) throw new Error(`账号 ${conflict.accountLabel} 正在参与装备转移，请先完成或中断该任务`);
    return dailyRoutinePlan.start(route, options, user);
  }

  deviceServer.on("connection", (socket) => {
    socket.isAlive = true;
    socket.authenticated = false;
    socket.on("pong", () => { socket.isAlive = true; });
    const authTimer = setTimeout(() => socket.close(1008, "authentication timeout"), 10_000);

    socket.on("message", (buffer, isBinary) => {
      if (isBinary) return socket.close(1003, "text messages only");
      let message;
      try { message = JSON.parse(buffer.toString()); } catch { return socket.close(1007, "invalid json"); }

      if (!socket.authenticated) {
        const deviceOwner = message.type === "device.hello"
          ? authStore.authenticateDeviceToken(message.token, deviceToken) : null;
        if (!deviceOwner || typeof message.deviceId !== "string"
            || !/^PK-[A-Z0-9]{6,32}$/.test(message.deviceId)) {
          sendJson(socket, { type: "device.rejected", message: "authentication failed" });
          return socket.close(1008, "authentication failed");
        }
        clearTimeout(authTimer);
        const previous = devices.get(message.deviceId);
        if (previous && previous.socket !== socket) previous.socket.close(4001, "new connection");
        socket.authenticated = true;
        socket.deviceId = message.deviceId;
        socket.user = deviceOwner;
        authStore.claimDevice(message.deviceId, deviceOwner);
        const entry = {
          deviceId: message.deviceId,
          appVersion: String(message.appVersion ?? "unknown").slice(0, 40),
          connectedAt: Date.now(),
          socket,
          connectionSessionId: previous?.connectionSessionId || "",
          telemetrySequence: Number(previous?.telemetrySequence || 0),
          telemetry: previous?.telemetry ?? null
        };
        devices.set(entry.deviceId, entry);
        sendJson(socket, { type: "device.accepted", serverTime: Date.now() });
        broadcast({ type: "device.online", device: deviceSummary(entry) });
        for (const engine of userPlans.values()) {
          updateUserPlan(engine, plan => plan.onDeviceOnline(entry.deviceId));
        }
        replayPendingForDevice(entry.deviceId);
        return;
      }

      const entry = devices.get(socket.deviceId);
      if (!entry || entry.socket !== socket) return;
      if (message.type === "telemetry.update" && message.payload && typeof message.payload === "object") {
        const incomingSession = typeof message.connectionSessionId === "string"
          ? message.connectionSessionId.slice(0, 80) : "";
        const incomingSequence = Number(message.telemetrySequence || 0);
        if (incomingSession && entry.connectionSessionId === incomingSession
            && Number.isSafeInteger(incomingSequence)
            && incomingSequence <= Number(entry.telemetrySequence || 0)) return;
        entry.connectionSessionId = incomingSession;
        entry.telemetrySequence = Number.isSafeInteger(incomingSequence) && incomingSequence > 0
          ? incomingSequence : Number(entry.telemetrySequence || 0) + 1;
        entry.telemetry = message.payload;
        reconcilePendingSteps(entry.deviceId, entry.telemetry);
        syncReportedAccounts(entry.deviceId);
        broadcast({
          type: "telemetry.update",
          deviceId: entry.deviceId,
          timestamp: Number(message.timestamp) || Date.now(),
          payload: entry.telemetry
        });
        for (const engine of userPlans.values()) {
          updateUserPlan(engine, plan => plan.onTelemetry(entry.deviceId, entry.telemetry));
          const verified = new Set(engine.snapshot().stepLedger.filter(step => step.status === "verified")
            .map(step => step.stepId));
          for (const [commandId, pending] of pendingPlanCommands) {
            if (pending.engine === engine && verified.has(pending.action.stepId)) pendingPlanCommands.delete(commandId);
          }
        }
        equipmentTransfer.onTelemetry(entry.deviceId, entry.telemetry);
        dailyRoutinePlan.onTelemetry(entry.deviceId, entry.telemetry);
      } else if (message.type === "command.received" && typeof message.commandId === "string"
          && /^[\da-f-]{36}$/i.test(message.commandId)) {
        broadcast({ type: "command.received", deviceId: entry.deviceId, commandId: message.commandId });
      } else if (message.type === "command.result" && typeof message.commandId === "string") {
        const pending = pendingPlanCommands.get(message.commandId);
        if (pending && pending.action.deviceId === entry.deviceId) {
          pendingPlanCommands.delete(message.commandId);
          updateUserPlan(pending.engine, engine => engine.onCommandResult(pending.action,
            message.success === true, String(message.message ?? "")));
        }
        const transferPending = pendingTransferCommands.get(message.commandId);
        if (transferPending && transferPending.action.deviceId === entry.deviceId) {
          pendingTransferCommands.delete(message.commandId);
          equipmentTransfer.onCommandResult(transferPending.action, message.success === true,
            String(message.message ?? ""));
        }
        const dailyPending = pendingDailyRoutineCommands.get(message.commandId);
        if (dailyPending && dailyPending.action.deviceId === entry.deviceId) {
          pendingDailyRoutineCommands.delete(message.commandId);
          dailyRoutinePlan.onCommandResult(dailyPending.action, message.success === true,
            String(message.message ?? ""));
        }
        broadcast({
          type: "command.result",
          deviceId: entry.deviceId,
          commandId: message.commandId.slice(0, 80),
          stepId: typeof message.stepId === "string" ? message.stepId.slice(0, 120) : "",
          success: message.success === true,
          replayed: message.replayed === true,
          ...interactiveTiming(message),
          message: String(message.message ?? "").slice(0, 200),
          timestamp: Number(message.timestamp) || Date.now()
        });
      } else if (message.type === "preview.frame" && validPreviewFrame(message.payload)) {
        latestDiagnosticFrames.set(entry.deviceId, { timestamp: Date.now(), payload: message.payload });
        for (const controller of controllers) {
          if (controller.previewDevices?.has(entry.deviceId) && controller.bufferedAmount < PREVIEW_QUEUE_LIMIT
              && authStore.canAccess(controller.user, entry.deviceId)) {
            sendJson(controller, {
              type: "preview.frame",
              deviceId: entry.deviceId,
              timestamp: Number(message.timestamp) || Date.now(),
              payload: message.payload
            });
          }
        }
      } else if (message.type === "diagnostic.snapshot" && validPreviewFrame(message.payload)) {
        latestDiagnosticFrames.set(entry.deviceId, { timestamp: Date.now(), payload: message.payload });
        const diagnosticId = String(message.payload.diagnosticId || "");
        const pending = pendingDiagnostics.get(diagnosticId);
        if (pending && pending.deviceId === entry.deviceId) {
          pendingDiagnostics.delete(diagnosticId);
          completePlanDiagnostic(pending.plan, message.payload);
        }
      } else if (message.type === "interaction.select") {
        const interaction = sanitizeSelectInteraction(message.payload);
        if (!interaction) return;
        for (const controller of controllers) {
          if (controller.previewDevices?.has(entry.deviceId)
              && authStore.canAccess(controller.user, entry.deviceId)) {
            sendJson(controller, {
              type: "interaction.select",
              deviceId: entry.deviceId,
              timestamp: Number(message.timestamp) || Date.now(),
              payload: interaction
            });
          }
        }
      }
    });

    socket.on("close", () => {
      clearTimeout(authTimer);
      if (socket.deviceId && devices.get(socket.deviceId)?.socket === socket) {
        devices.delete(socket.deviceId);
        broadcast({ type: "device.offline", deviceId: socket.deviceId, timestamp: Date.now() });
        for (const engine of userPlans.values()) {
          updateUserPlan(engine, plan => plan.onDeviceOffline(socket.deviceId));
        }
        equipmentTransfer.onDeviceOffline(socket.deviceId);
      }
    });
    socket.on("error", (error) => logger.warn?.("Device socket error", error.message));
  });

  controlServer.on("connection", (socket) => {
    socket.isAlive = true;
    socket.authenticated = false;
    socket.commandTimes = [];
    socket.previewDevices = new Set();
    socket.on("pong", () => { socket.isAlive = true; });
    const authTimer = setTimeout(() => socket.close(1008, "authentication timeout"), 10_000);

    socket.on("message", (buffer, isBinary) => {
      if (isBinary) return socket.close(1003, "text messages only");
      let message;
      try { message = JSON.parse(buffer.toString()); } catch { return socket.close(1007, "invalid json"); }
      if (!socket.authenticated) {
        const user = message.type === "control.hello"
          ? authStore.authenticate(message.username, message.password, message.token,
            message.deviceToken) : null;
        if (!user) {
          sendJson(socket, { type: "control.rejected", message: "authentication failed" });
          return socket.close(1008, "authentication failed");
        }
        clearTimeout(authTimer);
        socket.authenticated = true;
        socket.user = user;
        controllers.add(socket);
        sendJson(socket, { type: "control.accepted", serverTime: Date.now(),
          user: { username: user.username, role: user.role } });
        broadcastSnapshot(socket);
        const planSnapshot = getUserPlan(user.username).snapshot();
        const transferSnapshot = equipmentTransfer.snapshot();
        if (user.role === "admin" || user.id === transferSnapshot.ownerId) {
          sendJson(socket, { type: "equipment.transfer.update", payload: transferSnapshot });
        }
        const routeIds = [...new Set((planSnapshot.route || [])
          .map((entry) => entry.deviceId).filter(Boolean))];
        if (user.role === "admin" || (routeIds.length > 0
            && routeIds.every((deviceId) => authStore.canAccess(user, deviceId)))) {
          sendJson(socket, { type: "plan.update", plan: "eight_account_daily",
            payload: planSnapshot });
        }
        const dailySnapshot = dailyRoutinePlan.snapshot();
        const dailyDeviceIds = [...new Set((dailySnapshot.accounts || [])
          .map((entry) => entry.deviceId).filter(Boolean))];
        if (user.role === "admin" || (dailyDeviceIds.length > 0
            && dailyDeviceIds.every((deviceId) => authStore.canAccess(user, deviceId)))) {
          sendJson(socket, { type: "daily.routine.update", payload: dailySnapshot });
        }
        sendSchedule(socket);
        if (user.role === "admin") {
          sendJson(socket, { type: "admin.snapshot", payload: authStore.publicSnapshot() });
        }
        return;
      }

      if (message.type === "admin.user.upsert") {
        if (socket.user?.role !== "admin") return sendJson(socket,
          { type: "command.error", message: "仅管理员可管理用户" });
        try {
          authStore.upsertUser(message.username, message.password, message.role,
            message.deviceToken, message.accountLabels);
          sendJson(socket, { type: "admin.snapshot", payload: authStore.publicSnapshot() });
        } catch (error) {
          sendJson(socket, { type: "command.error", message: String(error?.message || error) });
        }
        return;
      }
      if (message.type === "admin.device.assign") {
        if (socket.user?.role !== "admin") return sendJson(socket,
          { type: "command.error", message: "仅管理员可分配设备" });
        try {
          if (!devices.has(message.deviceId)) throw new Error("设备当前不在线");
          authStore.assignDevice(message.deviceId, message.username);
          sendJson(socket, { type: "admin.snapshot", payload: authStore.publicSnapshot() });
        } catch (error) {
          sendJson(socket, { type: "command.error", message: String(error?.message || error) });
        }
        return;
      }

      if (message.type === "plan.start") {
        try {
          const options = normalizePlanOptions(message.options);
          const payload = startConfiguredPlan(options, socket.user);
          publishPlan(payload);
        } catch (error) {
          sendJson(socket, { type: "plan.error", message: String(error?.message || error) });
        }
        return;
      }
      if (message.type === "plan.resource_sweep.start") {
        try {
          const options = normalizePlanOptions(message.options);
          const payload = startResourceSweep(options, socket.user);
          publishPlan(payload);
        } catch (error) {
          sendJson(socket, { type: "plan.error", message: String(error?.message || error) });
        }
        return;
      }
      if (message.type === "daily.routine.start") {
        try {
          const options = normalizeDailyRoutineOptions(message.options);
          publishDailyRoutine(startDailyRoutine(options, socket.user));
        } catch (error) {
          sendJson(socket, { type: "daily.routine.error", message: String(error?.message || error) });
        }
        return;
      }
      if (message.type === "daily.routine.settings.update") {
        try {
          const previous = authStore.getSettings(socket.user).dailyRoutineOptions || {};
          const options = normalizeDailyRoutineOptions({ ...message.options,
            scheduleConfirmed: typeof message.options?.scheduleEnabled === "boolean",
            scheduleLastRunDate: previous.scheduleLastRunDate,
            scheduleLastAttemptAt: previous.scheduleLastAttemptAt,
            scheduleLastError: previous.scheduleLastError });
          const settings = authStore.updateSettings(socket.user, { dailyRoutineOptions: options });
          sendJson(socket, { type: "user.settings", payload: settings });
          sendJson(socket, { type: "daily.routine.settings.saved" });
        } catch (error) {
          sendJson(socket, { type: "daily.routine.error", message: String(error?.message || error) });
        }
        return;
      }
      if (message.type === "daily.routine.auction") {
        try {
          if (socket.user?.role !== "admin"
              && socket.user?.id !== dailyRoutinePlan.snapshot().ownerId) throw new Error("无权操作该任务");
          publishDailyRoutine(dailyRoutinePlan.decideAuction(message.enabled === true));
        } catch (error) {
          sendJson(socket, { type: "daily.routine.error", message: String(error?.message || error) });
        }
        return;
      }
      if (message.type === "daily.routine.cancel") {
        try {
          if (socket.user?.role !== "admin"
              && socket.user?.id !== dailyRoutinePlan.snapshot().ownerId) throw new Error("无权操作该任务");
          publishDailyRoutine(dailyRoutinePlan.cancel());
        } catch (error) {
          sendJson(socket, { type: "daily.routine.error", message: String(error?.message || error) });
        }
        return;
      }
      if (message.type === "plan.schedule.update") {
        try {
          const previous = authStore.getSettings(socket.user).planSchedule || defaultPlanSchedule();
          const userSchedule = normalizePlanSchedule(message.payload, previous);
          const workspace = normalizeWorkspace(message.payload?.workspace, userSchedule);
          let settings;
          if (socket.user?.legacy) {
            planSchedule = userSchedule;
            savePlanSchedule(scheduleFile, planSchedule, logger);
            settings = { ...authStore.getSettings(socket.user), ...workspace,
              planSchedule: userSchedule };
          } else {
            settings = authStore.updateSettings(socket.user,
              { ...workspace, planSchedule: userSchedule });
          }
          sendJson(socket, { type: "user.settings", payload: settings });
          sendJson(socket, { type: "plan.schedule", payload: userSchedule });
        } catch (error) {
          sendJson(socket, { type: "plan.error", message: String(error?.message || error) });
        }
        return;
      }
      if (message.type === "plan.diagnostics.request") {
        const username = String(socket.user?.username || "用户");
        sendJson(socket, { type: "plan.diagnostics",
          filename: `多用户挂机报错说明-${username}.md`,
          content: planDiagnostics.read(username) });
        return;
      }
      if (message.type === "plan.diagnostics.bundle.request") {
        const username = String(socket.user?.username || "用户");
        sendJson(socket, { type: "plan.diagnostics.bundle",
          filename: `PlayKeeper-卡顿诊断包-${username}.json`,
          content: planDiagnostics.readBundle(username) });
        return;
      }
      if (message.type === "equipment.transfer.start") {
        try {
          const sellerLabel = String(message.sellerLabel || "").trim();
          const buyerLabel = String(message.buyerLabel || "").trim();
          const items = Array.isArray(message.items)
            ? message.items.map((item) => String(item).trim()).filter(Boolean) : [];
          const price = Number(message.price);
          const returnMap = String(message.returnMap || "圣兽云殿").trim();
          if (!validAccountLabel(sellerLabel) || !validAccountLabel(buyerLabel)
              || !validItemList(items, 12) || !Number.isInteger(price)
              || price < 1 || price > 9_999_999 || !returnMap || returnMap.length > 30) {
            throw new Error("请检查卖方、买方、装备组合、价格和返回挂机地图");
          }
          const [seller, buyer] = resolveAccountRoute(
            accessibleSummaries(socket.user), [sellerLabel, buyerLabel]);
          assertNoCycleConflict([seller, buyer]);
          equipmentTransfer.start({ ownerId: socket.user?.id, seller, buyer,
            items, price, returnMap });
        } catch (error) {
          sendJson(socket, { type: "equipment.transfer.error",
            message: String(error?.message || error) });
        }
        return;
      }
      if (message.type === "equipment.transfer.cancel") {
        const snapshot = equipmentTransfer.snapshot();
        if (socket.user?.role !== "admin" && socket.user?.id !== snapshot.ownerId) {
          sendJson(socket, { type: "equipment.transfer.error", message: "无权中断此单次转移" });
        } else {
          equipmentTransfer.cancel();
        }
        return;
      }
      if (message.type === "plan.retry") {
        if (!canAccessCurrentPlan(socket.user)) {
          sendJson(socket, { type: "plan.error", message: "无权恢复该计划" });
          return;
        }
        try {
          const summaries = accessibleSummaries(socket.user);
          const engine = getUserPlan(socket.user.username);
          const planSnapshot = engine.snapshot();
          const snapshotLabels = Array.isArray(planSnapshot.fullRoute)
            ? planSnapshot.fullRoute.map((entry) => entry.accountLabel) : [];
          const snapshotIsClosed = snapshotLabels.length >= 3
            && snapshotLabels[0] === snapshotLabels.at(-1);
          // rc5 could persist a sliced, non-closed route after the first manual
          // resume. Fall back to this user's saved full route so those existing
          // interrupted plans can be resumed after upgrading the VPS alone.
          const savedSchedule = normalizePlanSchedule(
            authStore.getSettings(socket.user)?.planSchedule);
          const labels = snapshotIsClosed
            ? snapshotLabels : savedSchedule.options.routeLabels;
          const route = resolveAccountRoute(summaries, labels);
          assertNoSingleTransferConflict(route);
          const holder = typeof message.equipmentHolder === "string"
            ? message.equipmentHolder.trim() : "";
          assertNoCycleConflict(route, engine);
          const payload = engine.resume(route, holder);
          publishPlan(payload);
        } catch (error) {
          sendJson(socket, { type: "plan.error", message: String(error?.message || error) });
        }
        return;
      }
      if (message.type === "plan.cancel") {
        if (!canAccessCurrentPlan(socket.user)) {
          sendJson(socket, { type: "plan.error", message: "无权中断该计划" });
          return;
        }
        try {
          const payload = getUserPlan(socket.user.username).cancel("用户从监控页面中断");
          publishPlan(payload);
        } catch (error) {
          sendJson(socket, { type: "plan.error", message: String(error?.message || error) });
        }
        return;
      }
      if (message.type !== "command.send") return;
      const requestId = typeof message.requestId === "string" && /^[A-Za-z0-9_-]{1,80}$/.test(message.requestId)
        ? message.requestId : undefined;
      const validator = commandValidators[message.command];
      const parameters = message.parameters ?? {};
      if (!validator || !validator(parameters)) {
        return sendJson(socket, { type: "command.error", requestId, message: "命令或参数无效" });
      }
      const now = Date.now();
      socket.commandTimes = socket.commandTimes.filter((time) => now - time < COMMAND_WINDOW_MS);
      if (socket.commandTimes.length >= COMMAND_LIMIT) {
        return sendJson(socket, { type: "command.error", requestId, message: "操作过于频繁，请稍后再试" });
      }
      socket.commandTimes.push(now);
      const target = devices.get(message.deviceId);
      if (!target) return sendJson(socket, { type: "command.error", requestId, message: "设备当前不在线" });
      if (!authStore.canAccess(socket.user, target.deviceId)) {
        return sendJson(socket, { type: "command.error", requestId, message: "无权控制该设备" });
      }
      if (message.command === "cancel_automation" && equipmentTransfer.isActive()) {
        const transfer = equipmentTransfer.snapshot();
        if ([transfer.seller, transfer.buyer].some(account =>
          account?.deviceId === target.deviceId && account.accountIndex === parameters.accountIndex)) {
          equipmentTransfer.cancel("用户中断关联账号，单次转移已停止");
        }
      }
      if (message.command === "preview_start") socket.previewDevices.add(target.deviceId);
      if (message.command === "preview_stop") socket.previewDevices.delete(target.deviceId);
      const commandId = dispatchDeviceCommand(target.deviceId, message.command, parameters);
      sendJson(socket, { type: "command.queued", commandId, requestId, deviceId: target.deviceId });
    });

    socket.on("close", () => {
      clearTimeout(authTimer);
      controllers.delete(socket);
      for (const deviceId of socket.previewDevices) {
        const stillViewed = [...controllers].some((controller) =>
          controller.previewDevices?.has(deviceId));
        const target = devices.get(deviceId);
        if (!stillViewed && target) {
          const now = Date.now();
          sendJson(target.socket, {
            type: "command.request",
            commandId: crypto.randomUUID(),
            command: "preview_stop",
            parameters: {},
            issuedAt: now,
            expiresAt: now + 30_000
          });
        }
      }
    });
    socket.on("error", (error) => logger.warn?.("Control socket error", error.message));
  });

  server.on("upgrade", (request, socket, head) => {
    let pathname;
    try { pathname = new URL(request.url, "http://localhost").pathname; } catch { socket.destroy(); return; }
    const target = pathname === "/device" ? deviceServer : pathname === "/control" ? controlServer : null;
    if (!target) return socket.destroy();
    target.handleUpgrade(request, socket, head, (webSocket) => {
      target.emit("connection", webSocket, request);
    });
  });

  const heartbeat = setInterval(() => {
    for (const socket of [...deviceServer.clients, ...controlServer.clients]) {
      if (!socket.isAlive) {
        socket.terminate();
        continue;
      }
      socket.isAlive = false;
      socket.ping();
    }
  }, 30_000);
  heartbeat.unref();
  const planTicker = setInterval(() => {
    const now = Date.now();
    for (const [commandId, pending] of pendingTransferCommands) {
      if (now - pending.sentAt < 30_000) continue;
      pendingTransferCommands.delete(commandId);
      equipmentTransfer.onCommandResult(pending.action, false, "30秒内未收到APP确认");
    }
    equipmentTransfer.tick();
    dailyRoutinePlan.tick();
    for (const [commandId, pending] of pendingDailyRoutineCommands) {
      if (now - pending.sentAt < 30_000) continue;
      pendingDailyRoutineCommands.delete(commandId);
      dailyRoutinePlan.onCommandResult(pending.action, false, "30秒内未收到APP确认");
    }
    for (const [commandId, pending] of pendingPlanCommands) {
      const snapshot = pending.engine.snapshot();
      if (snapshot.runId !== pending.action.runId || !["running", "reconnecting"].includes(snapshot.status)) {
        pendingPlanCommands.delete(commandId);
        continue;
      }
      if (now - pending.sentAt < 30_000) continue;
      if (pending.engine.isDeviceInGrace(pending.action.deviceId)) continue;
      if (devices.has(pending.action.deviceId) && Number(pending.retryCount || 0) < 2) {
        try {
          const replacementId = dispatchDeviceCommand(pending.action.deviceId,
            pending.action.command, pending.action.parameters,
            { stepId: pending.action.stepId, expiresInMs: 300_000 });
          pendingPlanCommands.delete(commandId);
          pendingPlanCommands.set(replacementId, { ...pending, sentAt: now,
            retryCount: Number(pending.retryCount || 0) + 1 });
          continue;
        } catch {
          // Fall through to the normal safe failure path.
        }
      }
      pendingPlanCommands.delete(commandId);
      updateUserPlan(pending.engine, engine => engine.onCommandResult(
        pending.action, false, "重放两次后仍未收到APP执行账本确认"));
    }
    for (const engine of userPlans.values()) updateUserPlan(engine, plan => plan.tick());
  }, 1_000);
  planTicker.unref();
  const scheduleTicker = setInterval(() => {
    for (const user of authStore.scheduledUsers()) {
      const settings = authStore.getSettings(user);
      let schedule;
      try { schedule = normalizePlanSchedule(settings.planSchedule); } catch { continue; }
      if (!schedule.enabled || ["running", "reconnecting", "intervention"].includes(
        getUserPlan(user.username).snapshot().status)) continue;
      const local = zonedClock(Date.now(), schedule.timeZone);
      if (local.minutes < timeToMinutes(schedule.time)
          || schedule.lastRunDate === local.date
          || Date.now() - Number(schedule.lastAttemptAt || 0) < 5 * 60_000) continue;
      schedule.lastAttemptAt = Date.now();
      try {
        const payload = startConfiguredPlan(schedule.options, user);
        schedule.lastRunDate = local.date;
        schedule.lastError = "";
        publishPlan(payload);
      } catch (error) {
        schedule.lastError = String(error?.message || error).slice(0, 160);
      }
      authStore.updateSettings(user, { planSchedule: schedule });
      for (const controller of controllers) {
        if (controller.user?.id === user.id) {
          sendJson(controller, { type: "plan.schedule", payload: schedule });
        }
      }
      break;
    }
  }, 15_000);
  scheduleTicker.unref();
  const dailyRoutineScheduleTicker = setInterval(() => {
    if (dailyRoutinePlan.isActive()) return;
    for (const user of authStore.scheduledUsers()) {
      const settings = authStore.getSettings(user);
      let options;
      try { options = normalizeDailyRoutineOptions(settings.dailyRoutineOptions); } catch { continue; }
      if (!options.scheduleEnabled) continue;
      const local = zonedClock(Date.now(), options.scheduleTimeZone);
      if (local.minutes < timeToMinutes(options.scheduleTime)
          || options.scheduleLastRunDate === local.date
          || Date.now() - options.scheduleLastAttemptAt < 5 * 60_000) continue;
      options.scheduleLastAttemptAt = Date.now();
      try {
        publishDailyRoutine(startDailyRoutine(options, user));
        options.scheduleLastRunDate = local.date;
        options.scheduleLastError = "";
      } catch (error) {
        options.scheduleLastError = String(error?.message || error).slice(0, 160);
      }
      const updated = authStore.updateSettings(user, { dailyRoutineOptions: options });
      for (const controller of controllers) {
        if (controller.user?.id === user.id) {
          sendJson(controller, { type: "user.settings", payload: updated });
        }
      }
      break;
    }
  }, 15_000);
  dailyRoutineScheduleTicker.unref();



  server.on("close", () => {
    clearInterval(heartbeat);
    clearInterval(planTicker);
    clearInterval(scheduleTicker);
    clearInterval(dailyRoutineScheduleTicker);
    for (const socket of deviceServer.clients) socket.terminate();
    for (const socket of controlServer.clients) socket.terminate();
    deviceServer.close();
    controlServer.close();
  });

  return server;
}

function validPreviewFrame(payload) {
  if (!payload || typeof payload !== "object" || Array.isArray(payload)) return false;
  if (!Number.isInteger(payload.accountIndex)
      || payload.accountIndex < 0 || payload.accountIndex > MAX_ACCOUNT_INDEX) return false;
  if (!Number.isSafeInteger(payload.sequence) || payload.sequence < 0) return false;
  if (!Number.isInteger(payload.width) || payload.width < 1 || payload.width > 2560) return false;
  if (!Number.isInteger(payload.height) || payload.height < 1 || payload.height > 3200) return false;
  if (payload.mime !== "image/jpeg" || typeof payload.imageBase64 !== "string") return false;
  if (payload.imageBase64.length > Math.ceil(MAX_PREVIEW_BYTES * 4 / 3) + 8) return false;
  return Buffer.byteLength(payload.imageBase64, "base64") <= MAX_PREVIEW_BYTES;
}

function sanitizeSelectInteraction(payload) {
  if (!payload || typeof payload !== "object" || Array.isArray(payload)) return null;
  if (!Number.isInteger(payload.accountIndex)
      || payload.accountIndex < 0 || payload.accountIndex > MAX_ACCOUNT_INDEX) return null;
  if (typeof payload.elementToken !== "string"
      || !/^[A-Za-z0-9_-]{1,80}$/.test(payload.elementToken)) return null;
  if (!Array.isArray(payload.options) || payload.options.length < 1
      || payload.options.length > 200) return null;
  const options = [];
  for (const option of payload.options) {
    if (!option || !Number.isInteger(option.index)
        || option.index < 0 || option.index >= 200
        || typeof option.label !== "string") return null;
    options.push({
      index: option.index,
      label: option.label.slice(0, 120),
      selected: option.selected === true,
      disabled: option.disabled === true
    });
  }
  return {
    accountIndex: payload.accountIndex,
    accountLabel: String(payload.accountLabel ?? `账号${payload.accountIndex + 1}`).slice(0, 24),
    elementToken: payload.elementToken,
    title: String(payload.title ?? "请选择").slice(0, 80),
    selectedIndex: Number.isInteger(payload.selectedIndex) ? payload.selectedIndex : -1,
    options
  };
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const port = Number.parseInt(process.env.PORT ?? "8080", 10);
  const server = createRelayServer({
    adminToken: process.env.ADMIN_TOKEN,
    deviceToken: process.env.DEVICE_TOKEN
  });
  server.listen(port, process.env.HOST ?? "127.0.0.1", () => {
    console.log(`Play Keeper relay listening on ${process.env.HOST ?? "127.0.0.1"}:${port}`);
  });
}
