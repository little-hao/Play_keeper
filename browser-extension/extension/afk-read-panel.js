"use strict";

(() => {
  if (location.hostname !== "sgplay.cc" || location.pathname !== "/home.html"
      || window !== window.top || document.getElementById("pk-afk-read-panel")) return;
  const api = globalThis.PlayKeeperAfkRead;
  if (!api || !globalThis.chrome?.runtime?.id) return;
  const host = document.createElement("div");
  host.id = "pk-afk-read-panel";
  host.style.cssText = "position:fixed;bottom:14px;right:14px;z-index:2147483647;max-width:calc(100vw - 28px)";
  const shadow = host.attachShadow({ mode: "open" });
  shadow.innerHTML = `<style>
    :host{all:initial;font:13px/1.6 system-ui;color:#eaf2ff}details{width:330px;max-width:calc(100vw - 28px);background:#17212e;border:1px solid #5a728b;border-radius:12px;padding:10px;box-sizing:border-box}
    summary{cursor:pointer;color:#83e7af;font-weight:700}button{background:#83e7af;border:0;border-radius:6px;padding:7px 12px;cursor:pointer;color:#10251c}button:disabled{opacity:.5;cursor:wait}pre{white-space:pre-wrap;overflow:auto;max-height:45vh;margin-bottom:0;font:12px/1.7 system-ui}p{margin:8px 0;color:#aabbd0}
    select{width:100%;margin:4px 0;padding:5px;background:#0c1724;color:#eaf2ff}label{display:block;margin:5px 0}fieldset{border:1px solid #5a728b;margin:10px 0}input{margin-right:5px}
    </style><details><summary>主游戏接口事务 · v1.8.15</summary>
    <p>读取当前登录账号的宠物、背包与材料，不执行游戏操作。</p>
    <button type="button" class="read">读取当前账号</button>
    <fieldset><legend>单步测试 · 一至九阶牧场宠物</legend>
    <label>目标/主宠<select class="main"><option value="">先读取并选择实例</option></select></label>
    <label>副宠（合成用）<select class="vice"><option value="">请选择</option></select></label>
    <label>绑定经验道具（每次1件）<select class="item"><option value="">请选择</option></select></label>
    <button class="preview-feed">预演单次补级</button> <button class="preview-synth">预演单次合成</button>
    <button class="planner">送入规划器预演</button>
    <label><input type="checkbox" class="confirm">已核对实例与消耗，其他游戏脚本已停止</label>
    <button class="commit" disabled>确认执行本次预演</button> <button class="reconcile">只读核验上笔事务</button>
    <p>补级每次只使用1件道具；合成无守护/辅助材料，副宠可能消失。预演90秒有效。</p>
    </fieldset><pre role="status">等待手动读取</pre></details>`;
  const button = shadow.querySelector(".read"), output = shadow.querySelector("pre");
  const main = shadow.querySelector(".main"), vice = shadow.querySelector(".vice"), item = shadow.querySelector(".item");
  const confirm = shadow.querySelector(".confirm"), commit = shadow.querySelector(".commit");
  const activity = globalThis.PlayKeeperApiActivity, tx = globalThis.PlayKeeperAfkTransactions;
  let snapshot, prepared, inFlight = false;
  function clearPreview() { prepared = null; confirm.checked = false; commit.disabled = true; }
  for (const node of [main, vice, item]) node.addEventListener("change", () => { generation++; clearPreview(); });
  confirm.addEventListener("change", () => { commit.disabled = !confirm.checked || !prepared || inFlight; });
  function options(select, rows, label) {
    const value = select.value;
    select.replaceChildren(new Option("请选择", ""), ...rows.map(row => new Option(label(row), String(row.id ?? row.seq))));
    if (rows.some(row => String(row.id ?? row.seq) === value)) select.value = value;
  }
  function receive(value) {
    snapshot = value;
    const pets = (value.data.pasture || []).filter(pet => /^(一|二|三|四|五|六|七|八|九)阶$/.test(pet.tier));
    options(main, pets, pet => `#${pet.id} ${pet.name} ${pet.tier} Lv${pet.level}`);
    options(vice, pets, pet => `#${pet.id} ${pet.name} ${pet.tier} Lv${pet.level}`);
    options(item, (value.data.bag || []).filter(row => row.bound && row.type === "经验道具" && tx.EXP[row.typeId] && row.count > 0),
      row => `#${row.seq} ${row.name} ×${row.count}`);
  }
  let generation = 0;
  function invalidate() { generation++; snapshot = null; clearPreview(); output.textContent = "登录状态发生变化，请重新读取"; }
  window.addEventListener("storage", event => {
    if (["app_uid", "app_jwtToken", "app_active_session"].includes(event.key) || event.key === null) invalidate();
  });
  button.addEventListener("click", async () => {
    if (inFlight) return;
    clearPreview();
    const current = ++generation;
    button.disabled = true;
    output.textContent = "正在核验账号并读取接口…";
    try {
      const session = api.sessionFrom(localStorage, sessionStorage);
      const result = await chrome.runtime.sendMessage({ type: api.MESSAGE, session });
      const latest = api.sessionFrom(localStorage, sessionStorage);
      if (current !== generation || latest.uid !== session.uid || latest.token !== session.token) return invalidate();
      if (!result?.ok) throw new Error(result?.error || "扩展未返回读取结果");
      const value = result.snapshot;
      if (value.userId !== session.uid) throw new Error("账号不一致，已丢弃读取结果");
      receive(value);
      const count = rows => Array.isArray(rows) ? rows.length : "未知";
      const lines = [`账号：${value.nickname || value.userId}`,
        `牧场：${count(value.data.pasture)}只 · 携带：${count(value.data.carried)}只`,
        `背包：${count(value.data.bag)}种 · 材料：${count(value.data.materials)}项`,
        `更新时间：${new Date(value.readAt).toLocaleTimeString()}`];
      if (value.materialIdentityAmbiguous) lines.push("材料编号存在重复，暂不自动选择绑定材料");
      for (const pet of (value.data.pasture || []).slice(0, 16)) {
        lines.push(`#${pet.id} ${pet.name} ${pet.tier} Lv${pet.level ?? "?"} 成长${pet.growth ?? "?"}`);
      }
      lines.push(...value.errors);
      output.textContent = lines.join("\n");
    } catch (error) {
      if (current === generation) output.textContent = error?.message || "读取失败，请重新登录后重试";
    } finally { button.disabled = false; }
  });
  async function operation(operation, selection) {
    if (inFlight || button.disabled) return;
    inFlight = true;
    const current = ++generation;
    let ticket;
    try {
      const session = api.sessionFrom(localStorage, sessionStorage);
      let licenseFields = {};
      if (operation === "commit") {
        activity.assertIdle();
        if (!prepared || !confirm.checked || Date.now() >= prepared.expiresAt) throw new Error("请重新预演并确认");
        if (prepared.uid !== session.uid || prepared.token !== session.token) throw new Error("账号已变化，请重新预演");
        const license = globalThis.PlayKeeperLicense;
        if (!license) throw new Error("许可证组件未加载");
        const verified = await license.ensureValid();
        const fresh = api.sessionFrom(localStorage, sessionStorage);
        if (fresh.uid !== session.uid || fresh.token !== session.token) throw new Error("登录已变化，停止操作");
        licenseFields = { licenseToken: verified.token, installationId: license.installationId() };
        ticket = prepared.ticket;
        activity.mark(ticket);
        clearPreview();
      } else if (operation === "prepare") {
        activity.assertIdle(); clearPreview();
      }
      output.textContent = operation === "commit" ? "正在执行一次并回读核验，请勿手动操作游戏…" : "正在读取并核验…";
      const result = await chrome.runtime.sendMessage({ type: tx.MESSAGE, operation, selection,
        session, ticket, ...licenseFields });
      const latest = api.sessionFrom(localStorage, sessionStorage);
      if (current !== generation || latest.uid !== session.uid || latest.token !== session.token) return invalidate();
      if (!result?.ok) throw new Error(result?.error || "接口未返回结果");
      if (result.snapshot) receive(result.snapshot);
      if (operation === "prepare") {
        prepared = { ticket: result.ticket, expiresAt: result.expiresAt, uid: session.uid, token: session.token };
        const p = result.plan;
        output.textContent = p.kind === "feed" ? `预演：#${p.petId} ${p.petName} Lv${p.beforeLevel}\n使用 ${p.itemName} ×1，增加${p.experience}经验\n${p.notice}`
          : `预演：主宠 #${p.mainPetId} ${p.mainName}\n副宠 #${p.vicePetId} ${p.viceName}\n预计消耗5万金币，材料0\n${p.notice}`;
      } else {
        const record = result.journal;
        if (!record || record.status === "verified") activity.clear();
        else activity.mark(record.id);
        output.textContent = record?.message || "没有待核验事务";
        clearPreview();
      }
    } catch (error) {
      output.textContent = (error?.message || "操作未完成") + (ticket ? "\n请点击只读核验上笔事务，勿重复提交。" : "");
    } finally { inFlight = false; commit.disabled = !prepared || !confirm.checked; }
  }
  shadow.querySelector(".preview-feed").addEventListener("click", () => operation("prepare", { kind: "feed", petId: main.value, itemSeq: item.value }));
  shadow.querySelector(".preview-synth").addEventListener("click", () => operation("prepare", { kind: "synthesize", mainPetId: main.value, vicePetId: vice.value }));
  commit.addEventListener("click", () => operation("commit"));
  shadow.querySelector(".reconcile").addEventListener("click", () => operation("reconcile"));
  shadow.querySelector(".planner").addEventListener("click", () => {
    try {
      activity.assertIdle();
      if (!snapshot || snapshot.userId !== api.sessionFrom(localStorage, sessionStorage).uid) throw new Error("请先读取当前账号");
      const result = globalThis.PlayKeeperGodPlanner.previewApiSnapshot(snapshot, main.value, vice.value);
      output.textContent = `已送入规划器独立API预演，不覆盖旧DOM快照。\n${result.blockers.join("\n") || "规划已生成，请核对现有模式与条件"}`;
    } catch (error) { output.textContent = error.message; }
  });
  document.documentElement.appendChild(host);
})();
