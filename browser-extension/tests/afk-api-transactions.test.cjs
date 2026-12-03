"use strict";
const test = require("node:test"), assert = require("node:assert/strict");
const api = require("../extension/afk-api-transactions.js");
const credentials = { uid: "123", token: "test-token-value-123456789" };
const sender = { id: "test-extension", frameId: 0, url: "http://sgplay.cc/home.html#/",
  tab: { id: 2, url: "http://sgplay.cc/home.html#/" } };
const pet = (id, name, extra = {}) => ({ id, name, tier: "五阶", level: 40, growth: 2.6,
  exp: 5650000, synthesisCount: 0, equipped: false, isMain: false, status: "牧场", ...extra });
function state() {
  return { userId: "123", nickname: "测试", gold: 100000, errors: [], data: {
    pasture: [pet(1, "光驹"), pet(2, "雷光鼠"), pet(3, "流氓奶牛", { tier: "六阶", growth: 4 })],
    carried: [], materials: [], bag: [{ seq: 10, typeId: "3013", name: "500W经验月饼【绑定】", count: 2, bound: true, type: "经验道具" }] } };
}
const synth = { kind: "synthesize", mainPetId: 1, vicePetId: 2 };
const feed = { kind: "feed", petId: 1, itemSeq: 10 };
test("native worker fetch keeps its global receiver", async () => {
  const original = globalThis.fetch;
  globalThis.fetch = async function () {
    assert.equal(this, globalThis);
    return { ok: true, json: async () => ({ success: true, data: { isIdle: false, status: "IDLE" } }) };
  };
  try {
    const engine = new api.Engine({ journal: {} });
    await engine.checkIdle("http://sgplay.cc", credentials);
  } finally { globalThis.fetch = original; }
});
function setup(options = {}) {
  let snapshot = state(), clock = 1, failRead = false, saved = null;
  const writes = [], calls = [];
  const journal = { get: async () => structuredClone(saved), put: async (_, value) => { saved = structuredClone(value); } };
  const fetcher = async (url, init) => {
    calls.push(url);
    if (url.endsWith("/api/CloudIdle/realtime")) return { ok: true, json: async () => ({ success: true, data: { isIdle: false, status: options.cloudStatus || "IDLE" } }) };
    writes.push({ url, body: JSON.parse(init.body) });
    if (options.write) await options.write(snapshot, init, () => { failRead = true; });
    if (options.networkError) throw new Error("network error");
    return { ok: true, json: async () => options.reply || { success: true, data: { newGrowth: 3.4 } } };
  };
  const dependencies = { journal, fetcher, read: async () => {
    if (failRead) throw new Error("read failed"); return structuredClone(snapshot);
  }, now: () => clock, id: () => "ticket-1" };
  let engine = new api.Engine(dependencies);
  const run = (operation, extra = {}, from = sender, authorize = async () => {}) => engine.run(
    { type: api.MESSAGE, operation, session: credentials, ...extra }, from, "test-extension", authorize);
  return { run, writes, calls, journal, get saved() { return saved; }, get snapshot() { return snapshot; },
    tick: value => { clock = value; }, restore: () => { failRead = false; engine = new api.Engine(dependencies); } };
}
test("preflight rejects ten-tier, equipped, incomplete and duplicate pets", () => {
  for (const extra of [{ tier: "十阶" }, { equipped: true }, { equipped: null }, { isMain: true }, { level: null }]) {
    const value = state(); Object.assign(value.data.pasture[0], extra);
    assert.throws(() => api.plan(value, synth));
  }
  assert.throws(() => api.plan(state(), { ...synth, vicePetId: 1 }));
  const carried = state(); carried.data.carried.push(carried.data.pasture[0]);
  assert.throws(() => api.plan(carried, synth));
});
test("a returned new result ID requires consumption of the original main instance", () => {
  const before = state(), after = structuredClone(before);
  after.data.pasture.splice(1, 1); after.gold -= 50000;
  after.data.pasture.push(pet(99, "流氓奶牛", { tier: "六阶", level: 1, growth: 3.4, exp: 0 }));
  const record = { before, plan: api.plan(before, synth), reply: { success: true, data: { newPetId: 99 } } };
  assert.equal(api.reconcile(record, after).status, "unknown");
  after.data.pasture = after.data.pasture.filter(row => row.id !== 1);
  assert.equal(api.reconcile(record, after).status, "verified");
});
test("feed allows only bound whitelisted inventory with a target below forty", () => {
  const value = state(); value.data.pasture[0].level = 1; value.data.pasture[0].exp = 0;
  assert.equal(api.plan(value, feed).quantity, 1);
  value.data.bag[0].bound = false; assert.throws(() => api.plan(value, feed));
  value.data.bag[0].bound = true; value.data.bag[0].typeId = "3014"; assert.throws(() => api.plan(value, feed));
  assert.throws(() => api.plan(state(), feed));
});
test("prepare does not write to the game", async () => {
  const h = setup(); const result = await h.run("prepare", { selection: synth });
  assert.equal(result.plan.gold, 50000); assert.equal(h.writes.length, 0);
});
test("single synthesis uses no materials and reconciles the original instance even with a same-name pet", async () => {
  const h = setup({ write: snapshot => {
    Object.assign(snapshot.data.pasture[0], { name: "流氓奶牛", tier: "六阶", level: 1, exp: 0, growth: 3.4, synthesisCount: 1 });
    snapshot.data.pasture.splice(1, 1); snapshot.gold -= 50000;
  } });
  const ready = await h.run("prepare", { selection: synth });
  const result = await h.run("commit", { ticket: ready.ticket });
  assert.equal(result.journal.status, "verified"); assert.equal(result.journal.resultPet.id, 1);
  assert.equal(h.writes.length, 1); assert.deepEqual(h.writes[0].body, { MainPetId: 1, VicePetId: 2, UsedItems: [] });
  assert.ok(!JSON.stringify(h.saved).includes(credentials.token));
});
test("ticket replay and cross-tab commit never create a second write", async () => {
  const h = setup(); const ready = await h.run("prepare", { selection: synth });
  const other = { ...sender, tab: { ...sender.tab, id: 3 } };
  await assert.rejects(h.run("commit", { ticket: ready.ticket }, other), /失效/);
  await assert.rejects(h.run("commit", { ticket: ready.ticket }), /失效/);
  assert.equal(h.writes.length, 0);
});
test("expired or changed preflight aborts before POST", async () => {
  for (const changed of [false, true]) {
    const h = setup(); const ready = await h.run("prepare", { selection: synth });
    if (changed) h.snapshot.gold--; else h.tick(100000);
    await assert.rejects(h.run("commit", { ticket: ready.ticket }));
    assert.equal(h.writes.length, 0);
  }
});
test("license failure prevents a write", async () => {
  const h = setup(); const ready = await h.run("prepare", { selection: synth });
  await assert.rejects(h.run("commit", { ticket: ready.ticket }, sender, async () => { throw new Error("license invalid"); }), /license/);
  assert.equal(h.writes.length, 0);
});
test("unknown request result persists across worker restart and only permits read reconciliation", async () => {
  const h = setup({ networkError: true, write: snapshot => {
    Object.assign(snapshot.data.pasture[0], { name: "流氓奶牛", tier: "六阶", level: 1, exp: 0, growth: 3.4 });
    snapshot.data.pasture.splice(1, 1); snapshot.gold -= 50000;
  } });
  const ready = await h.run("prepare", { selection: synth });
  const pending = await h.run("commit", { ticket: ready.ticket }); assert.equal(pending.journal.status, "unknown");
  h.restore(); await assert.rejects(h.run("prepare", { selection: synth }), /上笔/);
  const recovered = await h.run("reconcile"); assert.equal(recovered.journal.status, "verified");
  assert.equal(h.writes.length, 1);
});
test("unchanged unknown result stays locked rather than assuming no operation occurred", async () => {
  const h = setup({ networkError: true }); const ready = await h.run("prepare", { selection: synth });
  await h.run("commit", { ticket: ready.ticket }); h.restore();
  assert.equal((await h.run("reconcile")).journal.status, "unknown"); assert.equal(h.writes.length, 1);
});
test("failed business result is recorded as failed, never success", async () => {
  const h = setup({ reply: { success: false, data: {} }, write: snapshot => { snapshot.gold -= 50000; snapshot.data.pasture.splice(1, 1); } });
  const ready = await h.run("prepare", { selection: synth });
  const result = await h.run("commit", { ticket: ready.ticket });
  assert.equal(result.journal.outcome, "business_failed"); assert.equal(h.writes.length, 1);
});
test("one-item feed requires exact experience and inventory readback", async () => {
  const h = setup({ reply: { success: true }, write: snapshot => {
    snapshot.data.pasture[0].exp = 5000000; snapshot.data.pasture[0].level = 39; snapshot.data.bag[0].count--;
  } });
  Object.assign(h.snapshot.data.pasture[0], { level: 1, exp: 0 });
  const ready = await h.run("prepare", { selection: feed });
  const result = await h.run("commit", { ticket: ready.ticket });
  assert.equal(result.journal.outcome, "fed"); assert.equal(h.writes[0].body.UseCount, 1);
  assert.equal(h.writes.length, 1);
});
test("click or successful response without resource evidence is unknown", async () => {
  const h = setup(); const ready = await h.run("prepare", { selection: synth });
  assert.equal((await h.run("commit", { ticket: ready.ticket })).journal.status, "unknown");
});
test("journal save failure prevents game writes", async () => {
  const h = setup(); const ready = await h.run("prepare", { selection: synth });
  h.journal.put = async () => { throw new Error("disk error"); };
  await assert.rejects(h.run("commit", { ticket: ready.ticket }), /disk/); assert.equal(h.writes.length, 0);
});
test("cloud state unknown or running prevents prepare", async () => {
  const h = setup({ cloudStatus: "RUNNING" });
  await assert.rejects(h.run("prepare", { selection: synth }), /云挂机/); assert.equal(h.writes.length, 0);
});
test("same-account concurrent operations are blocked", async () => {
  const h = setup(); const first = h.run("prepare", { selection: synth });
  await assert.rejects(h.run("prepare", { selection: synth }), /已有/); await first;
});
