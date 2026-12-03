"use strict";

(function init(root) {
  const READ = root.PlayKeeperAfkRead || (typeof require === "function" ? require("./afk-read-core.js") : null);
  const MESSAGE = "pk-afk/transaction-v1";
  const EXP = Object.freeze({ "3013": 5000000, "3012": 2000000, "3005": 200000, "3004": 100000, "3003": 50000 });
  const tiers = { 一阶: 1, 二阶: 2, 三阶: 3, 四阶: 4, 五阶: 5, 六阶: 6, 七阶: 7, 八阶: 8, 九阶: 9, 十阶: 10 };
  function safePet(snapshot, id) {
    const pet = snapshot.data.pasture.find(row => String(row.id) === String(id));
    if (!pet || !tiers[pet.tier] || tiers[pet.tier] > 9 || pet.status !== "牧场" || pet.equipped !== false || pet.isMain
        || snapshot.data.carried.some(row => String(row.id) === String(id))
        || !Number.isInteger(pet.level) || pet.level < 1 || pet.growth === null) {
      throw new Error("只允许牧场中一至九阶、明确未穿装备、资料完整的非主战宠物");
    }
    return pet;
  }
  function validSnapshot(snapshot) {
    if (snapshot.errors.length || ![snapshot.data.pasture, snapshot.data.carried,
      snapshot.data.bag, snapshot.data.materials].every(Array.isArray)) throw new Error("接口快照不完整，请重新读取");
  }
  function plan(snapshot, selection) {
    validSnapshot(snapshot);
    if (selection.kind === "feed") {
      const pet = safePet(snapshot, selection.petId);
      if (pet.level >= 40 || !Number.isFinite(pet.exp)) throw new Error("宠物已达到40级，或缺少经验数据");
      const item = snapshot.data.bag.find(row => String(row.seq) === String(selection.itemSeq));
      if (!item || !item.bound || item.type !== "经验道具" || !EXP[item.typeId]
          || !Number.isInteger(item.count) || item.count < 1) throw new Error("只允许有库存的绑定白名单经验道具");
      return { kind: "feed", petId: pet.id, itemSeq: item.seq, petName: pet.name,
        beforeLevel: pet.level, itemName: item.name, quantity: 1, experience: EXP[item.typeId],
        notice: "仅使用1件经验道具；达到40级后不会继续喂养" };
    }
    if (selection.kind !== "synthesize") throw new Error("不支持的操作");
    const main = safePet(snapshot, selection.mainPetId), vice = safePet(snapshot, selection.vicePetId);
    if (String(main.id) === String(vice.id) || main.tier !== vice.tier || main.level < 40 || vice.level < 40) {
      throw new Error("单次测试要求两只不同实例、同阶且均达到40级");
    }
    if (!Number.isFinite(snapshot.gold) || snapshot.gold < 50000) throw new Error("金币不足5万或余额未知");
    return { kind: "synthesize", mainPetId: main.id, vicePetId: vice.id,
      mainName: main.name, viceName: vice.name, gold: 50000, usedItems: [],
      notice: "只合成1次，不添加材料；副宠可能消失，产物可能回到1级" };
  }
  function fingerprint(snapshot) {
    return JSON.stringify({ userId: snapshot.userId, gold: snapshot.gold,
      pasture: [...snapshot.data.pasture].sort((a, b) => String(a.id).localeCompare(String(b.id))),
      carried: [...snapshot.data.carried].sort((a, b) => String(a.id).localeCompare(String(b.id))),
      bag: [...snapshot.data.bag].sort((a, b) => String(a.seq).localeCompare(String(b.seq))) });
  }
  function reconcile(record, after) {
    validSnapshot(after);
    if (after.userId !== record.before.userId) throw new Error("账号变化，不能核验此事务");
    const p = record.plan, before = record.before;
    const oldPets = new Map(before.data.pasture.map(x => [String(x.id), x]));
    const newPets = new Map(after.data.pasture.map(x => [String(x.id), x]));
    const oldBag = new Map(before.data.bag.map(x => [String(x.seq), x]));
    const newBag = new Map(after.data.bag.map(x => [String(x.seq), x]));
    const petDiffs = [...new Set([...oldPets.keys(), ...newPets.keys()])].filter(id => JSON.stringify(oldPets.get(id)) !== JSON.stringify(newPets.get(id)));
    const bagDiffs = [...new Set([...oldBag.keys(), ...newBag.keys()])].filter(id => JSON.stringify(oldBag.get(id)) !== JSON.stringify(newBag.get(id)));
    const carriedSame = JSON.stringify(before.data.carried) === JSON.stringify(after.data.carried);
    if (p.kind === "feed") {
      const oldPet = oldPets.get(String(p.petId)), newPet = newPets.get(String(p.petId));
      const oldItem = oldBag.get(String(p.itemSeq)), newItem = newBag.get(String(p.itemSeq));
      const verified = record.reply?.success !== false && record.reply?.data?.success !== false
        && carriedSame && before.gold === after.gold && petDiffs.length === 1
        && petDiffs[0] === String(p.petId) && bagDiffs.length === 1 && bagDiffs[0] === String(p.itemSeq)
        && oldItem.count - (newItem?.count ?? 0) === 1 && newPet
        && newPet.exp - oldPet.exp === p.experience && newPet.level >= oldPet.level;
      return { status: verified ? "verified" : "unknown", outcome: verified ? "fed" : "unconfirmed",
        message: verified ? `已核验 ${newPet.name} 使用1件${p.itemName}，当前Lv${newPet.level}` : "消耗或宠物变化未形成完整证据，禁止自动重试" };
    }
    const oldMain = oldPets.get(String(p.mainPetId)), oldVice = oldPets.get(String(p.vicePetId));
    const reply = record.reply || {}, response = reply.data || {};
    const returnedId = response.afterPetId ?? response.newPetId;
    // 实例ID优先，原ID变身其次，不使用同名宠物替代目标。
    const resultId = returnedId != null ? String(returnedId) : String(p.mainPetId);
    const main = newPets.get(resultId);
    const expectedIds = new Set([String(p.mainPetId), String(p.vicePetId), resultId]);
    const changedOnlyPair = petDiffs.every(id => expectedIds.has(id));
    const levelReset = main && main.level === 1;
    const tierRaised = main && tiers[main.tier] > tiers[oldMain.tier];
    const growthRaised = main && main.growth > oldMain.growth;
    const resultCompatible = reply.success !== false && response.success !== false;
    const success = carriedSame && bagDiffs.length === 0 && changedOnlyPair && main
      && before.gold - after.gold === 50000 && !newPets.has(String(p.vicePetId))
      && (resultId === String(p.mainPetId) || !newPets.has(String(p.mainPetId)))
      && levelReset && (tierRaised || growthRaised) && resultCompatible
      && (response.newGrowth == null || main.growth === Number(response.newGrowth));
    if (success) return { status: "verified", outcome: "synthesized", resultPet: main,
      message: `已核验合成：#${main.id} ${main.name} ${main.tier} Lv${main.level} 成长${main.growth}；金币减少5万` };
    const explicitFailure = reply.success === false || response.success === false;
    const failureVerified = explicitFailure && carriedSame && bagDiffs.length === 0 && changedOnlyPair
      && newPets.get(String(p.mainPetId)) && JSON.stringify(newPets.get(String(p.mainPetId))) === JSON.stringify(oldMain)
      && (!newPets.has(String(p.vicePetId)) || JSON.stringify(newPets.get(String(p.vicePetId))) === JSON.stringify(oldVice))
      && [0, 50000].includes(before.gold - after.gold);
    return { status: failureVerified ? "verified" : "unknown", outcome: failureVerified ? "business_failed" : "unconfirmed",
      message: failureVerified ? "合成未成功，已回读确认资源变化；本轮不重试" : "合成结果仍未知，已保留检查点；禁止自动重试" };
  }
  class Engine {
    constructor({ journal, fetcher = (...args) => globalThis.fetch(...args), read = READ.snapshot, now = Date.now, id = () => crypto.randomUUID() }) {
      Object.assign(this, { journal, fetcher, read, now, id });
      this.prepared = new Map(); this.busy = new Set();
    }
    async request(base, session, path, body) {
      const r = await this.fetcher(base + path, { method: body ? "POST" : "GET", redirect: "error",
        credentials: "omit", cache: "no-store", signal: AbortSignal.timeout(20000),
        headers: { Authorization: `Bearer ${session.token}`, Accept: "application/json",
          ...(body ? { "Content-Type": "application/json" } : {}) }, ...(body ? { body: JSON.stringify(body) } : {}) });
      if (!r.ok) throw new Error("游戏接口请求未完成，需核验后再操作");
      return r.json();
    }
    async checkIdle(base, session) {
      const value = await this.request(base, session, "/api/CloudIdle/realtime");
      if (value.success !== true || value.data?.isIdle !== false || value.data?.status !== "IDLE") {
        throw new Error("云挂机正在运行或状态未知，请先停止挂机");
      }
    }
    async run(message, sender, extensionId, authorize) {
      READ.validateSender(sender, extensionId);
      const session = message.session, uid = String(session?.uid || "");
      if (typeof session?.token !== "string" || !/^[0-9]{1,20}$/.test(uid)) throw new Error("登录会话无效");
      if (this.busy.has(uid)) throw new Error("该账号已有接口事务执行中");
      this.busy.add(uid);
      const base = new URL(sender.url).origin;
      try {
        const previous = await this.journal.get(uid);
        if (message.operation === "status") {
          const snapshot = await this.read(session, base, this.fetcher);
          return { journal: previous, snapshot };
        }
        if (message.operation === "reconcile") {
          if (!previous || !["pending", "unknown"].includes(previous.status)) return { journal: previous };
          const after = await this.read(session, base, this.fetcher);
          const verdict = reconcile(previous, after);
          const record = { ...previous, ...verdict, updatedAt: this.now() };
          await this.journal.put(uid, record);
          return { journal: record, snapshot: after };
        }
        if (previous && ["pending", "unknown"].includes(previous.status)) throw new Error("上笔事务未核验，请先点击只读核验");
        if (message.operation === "prepare") {
          const before = await this.read(session, base, this.fetcher);
          await this.checkIdle(base, session);
          const proposal = plan(before, message.selection || {});
          const ticket = this.id();
          // 每个账号只保留一个90秒预演；token只在worker内存中使用。
          this.prepared.set(uid, { ticket, proposal, before, expiresAt: this.now() + 90000,
            tabId: sender.tab.id, token: session.token, base });
          return { ticket, plan: proposal, expiresAt: this.now() + 90000, snapshot: before };
        }
        if (message.operation !== "commit") throw new Error("不支持的操作");
        await authorize();
        const prepared = this.prepared.get(uid);
        this.prepared.delete(uid); // 票据一次性消费，即使失败也必须重新预演。
        if (!prepared || prepared.ticket !== message.ticket || prepared.expiresAt < this.now()
            || prepared.tabId !== sender.tab.id || prepared.token !== session.token || prepared.base !== base) {
          throw new Error("预演已失效，请重新读取并预演");
        }
        const before = await this.read(session, base, this.fetcher);
        validSnapshot(before);
        if (fingerprint(before) !== fingerprint(prepared.before)) throw new Error("宠物、金币或背包发生变化，请重新预演");
        await this.checkIdle(base, session);
        const p = plan(before, prepared.proposal);
        const record = { id: prepared.ticket, status: "pending", plan: p, before, updatedAt: this.now() };
        // 在发送游戏写请求之前先持久保存。worker中断后不会再次提交此票据。
        await this.journal.put(uid, record);
        try {
          const path = p.kind === "feed" ? "/api/Prop/use-for-pet" : "/api/PetSynthesis/synthesize";
          const body = p.kind === "feed" ? { UserPetId: p.petId, itemSeq: p.itemSeq, UserName: before.nickname, UseCount: 1, userId: Number(uid) }
            : { MainPetId: p.mainPetId, VicePetId: p.vicePetId, UsedItems: [] };
          const reply = await this.request(base, session, path, body);
          record.reply = { success: reply.success, data: { success: reply.data?.success,
            afterPetId: reply.data?.afterPetId, newPetId: reply.data?.newPetId, newGrowth: reply.data?.newGrowth } };
          await this.journal.put(uid, record);
          const after = await this.read(session, base, this.fetcher);
          Object.assign(record, reconcile(record, after), { updatedAt: this.now() });
          await this.journal.put(uid, record);
          return { journal: record, snapshot: after };
        } catch {
          record.status = "unknown"; record.message = "写请求或回读异常，先只读核验，不能再次提交";
          await this.journal.put(uid, record);
          return { journal: record };
        }
      } finally { this.busy.delete(uid); }
    }
  }
  const api = Object.freeze({ MESSAGE, EXP, plan, fingerprint, reconcile, Engine });
  root.PlayKeeperAfkTransactions = api;
  if (typeof module === "object" && module.exports) module.exports = api;
})(globalThis);
