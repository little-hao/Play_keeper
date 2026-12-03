"use strict";

(function init(root) {
  const MESSAGE = "pk-afk/read-snapshot-v1";
  function unwrap(raw, now = Date.now()) {
    if (!raw) return null;
    try {
      const value = JSON.parse(raw);
      if (value && typeof value === "object" && "value" in value) {
        if (value.expire && now >= Number(value.expire)) return null;
        return value.value;
      }
      return value;
    } catch { return raw; }
  }
  function sessionFrom(local, session) {
    const token = unwrap(local.getItem("app_jwtToken"));
    const uid = unwrap(local.getItem("app_uid"));
    const tabToken = unwrap(session.getItem("jwtToken"));
    if (tabToken && token && tabToken !== token) throw new Error("本窗口与最新登录账号不同，请刷新并确认登录账号");
    if (typeof token !== "string" || token.length < 20 || token.length > 8192
        || !/^[0-9]{1,20}$/.test(String(uid || ""))) throw new Error("请先在主游戏页面登录账号");
    return { token, uid: String(uid) };
  }
  function validateSender(sender, extensionId) {
    if (!extensionId || sender?.id !== extensionId || sender.frameId !== 0
        || !Number.isInteger(sender.tab?.id)) throw new Error("拒绝非游戏标签页请求");
    for (const raw of [sender.url, sender.tab.url]) {
      const url = new URL(raw);
      if (!["http:", "https:"].includes(url.protocol) || url.hostname !== "sgplay.cc"
          || url.port || url.pathname !== "/home.html") throw new Error("只支持 sgplay.cc 主游戏页面");
    }
  }
  function knownNumber(value) {
    return value !== null && value !== undefined && value !== ""
      && Number.isFinite(Number(value)) ? Number(value) : null;
  }
  function pet(row) {
    return { id: row.id, name: String(row.name || ""), tier: String(row.tier || ""),
      level: knownNumber(row.level), growth: knownNumber(row.growth),
      status: String(row.status || ""), equipped: row.hasEquipment === "是" ? true
        : row.hasEquipment === "否" ? false : null,
      exp: knownNumber(row.exp), synthesisCount: knownNumber(row.synthesisCount),
      isMain: row.isMain === true || row.isMainPet === true };
  }
  function item(row) {
    return { seq: row.itemSeq, typeId: String(row.itemId || ""),
      name: String(row.itemName || ""), count: knownNumber(row.itemCount),
      type: String(row.itemType || ""), bound: /【绑定】/.test(row.itemName || "") };
  }
  async function snapshot(credentials, baseUrl, fetcher = fetch) {
    const { token, uid } = credentials || {};
    if (typeof token !== "string" || token.length < 20 || token.length > 8192
        || !/^[0-9]{1,20}$/.test(String(uid || ""))) throw new Error("登录会话无效");
    if (!["http://sgplay.cc", "https://sgplay.cc"].includes(baseUrl)) throw new Error("接口地址无效");
    async function request(path, body) {
      const response = await fetcher(baseUrl + path, {
        method: body ? "POST" : "GET", redirect: "error", cache: "no-store",
        credentials: "omit", signal: AbortSignal.timeout(15000),
        headers: { Accept: "application/json", Authorization: `Bearer ${token}`,
          ...(body ? { "Content-Type": "application/json" } : {}) },
        ...(body ? { body: JSON.stringify(body) } : {}),
      });
      if (!response.ok) throw new Error(response.status === 401
        ? "登录已过期，请重新登录" : `接口返回 HTTP ${response.status}`);
      let value;
      try { value = await response.json(); } catch { throw new Error("接口没有返回有效JSON"); }
      if (!value || value.success === false) throw new Error("接口未确认读取成功");
      return value;
    }
    const identity = await request("/api/Player/GetPlayerInfo", { UserId: Number(uid) });
    const player = identity.playerInfo || identity;
    if (String(player.userId) !== String(uid)) throw new Error("接口账号与当前登录账号不一致，已停止读取");
    const entries = [
      ["pasture", `/api/PetManagement/pasture/${uid}?status=${encodeURIComponent("牧场")}&pageSize=1000`],
      ["carried", `/api/Player/GetCarryPets?userId=${uid}`],
      ["bag", `/api/Prop/user/${uid}/position/1`],
      ["materials", `/api/Prop/synthesis-materials?userId=${uid}`],
    ];
    const results = await Promise.allSettled(entries.map(async ([key, path]) => {
      const value = await request(path);
      const rows = key === "bag" ? value : key === "materials" ? value.data : value.pets;
      if (!Array.isArray(rows)) throw new Error("接口列表字段缺失");
      if (key === "pasture" || key === "carried") return rows.map(pet);
      if (key === "bag") return rows.map(item);
      return rows.map(row => ({ code: String(row["道具序号"] || ""),
        name: String(row["道具名字"] || ""), count: knownNumber(row["道具数量"]),
        bound: /【绑定】/.test(row["道具名字"] || "") }));
    }));
    const data = {}, errors = [];
    results.forEach((result, index) => {
      const key = entries[index][0];
      data[key] = result.status === "fulfilled" ? result.value : null;
      if (result.status !== "fulfilled") errors.push(`${key}：读取失败，请稍后重试`);
    });
    const materialCodes = new Map();
    for (const row of data.materials || []) materialCodes.set(row.code, (materialCodes.get(row.code) || 0) + 1);
    return { userId: String(uid), nickname: String(player.nickname || ""),
      readAt: Date.now(), source: baseUrl, gold: knownNumber(player.gold), data, errors,
      materialIdentityAmbiguous: [...materialCodes.values()].some(count => count > 1) };
  }
  async function handle(message, sender, extensionId, fetcher) {
    validateSender(sender, extensionId);
    if (message?.type !== MESSAGE) throw new Error("不支持的请求");
    return snapshot(message.session, new URL(sender.url).origin, fetcher);
  }
  const api = Object.freeze({ MESSAGE, unwrap, sessionFrom, validateSender, snapshot, handle });
  root.PlayKeeperAfkRead = api;
  if (typeof module === "object" && module.exports) module.exports = api;
})(globalThis);
