"use strict";
const test = require("node:test");
const assert = require("node:assert/strict");
const api = require("../extension/afk-read-core.js");
const session = { uid: "123", token: "test-session-value-123456789" };
const sender = { id: "test-extension", frameId: 0,
  url: "http://sgplay.cc/home.html#/", tab: { id: 1, url: "http://sgplay.cc/home.html#/" } };
function storage(values) { return { getItem: key => values[key] ?? null }; }
function fixtures(overrides = {}) {
  return { "/api/Player/GetPlayerInfo": { playerInfo: { userId: 123, nickname: "测试账号", email: "private" } },
    "/api/PetManagement/pasture/123?status=%E7%89%A7%E5%9C%BA&pageSize=1000": { success: true, pets: [{ id: 10, name: "宠物", tier: "六阶", level: 1, growth: 3.4 }] },
    "/api/Player/GetCarryPets?userId=123": { success: true, pets: [] },
    "/api/Prop/user/123/position/1": [{ itemSeq: 2, itemId: "8002", itemName: "碎片【绑定】", itemCount: 3 }],
    "/api/Prop/synthesis-materials?userId=123": { success: true, data: [
      { 道具序号: "9029", 道具名字: "护宠仙石", 道具数量: 1 },
      { 道具序号: "9029", 道具名字: "护宠仙石【绑定】", 道具数量: 2 }] }, ...overrides };
}
function fetchMock(values, calls) {
  return async (url, options) => {
    calls.push({ url, options });
    const path = url.slice("http://sgplay.cc".length);
    assert.ok(Object.hasOwn(values, path), `未允许端点 ${path}`);
    return { ok: true, status: 200, json: async () => values[path] };
  };
}
test("main-game storage wrappers and tab token are accepted", () => {
  const local = storage({ app_uid: JSON.stringify({ value: 123, expire: null }),
    app_jwtToken: JSON.stringify({ value: session.token, expire: null }) });
  assert.deepEqual(api.sessionFrom(local, storage({ jwtToken: session.token })), session);
});
test("expired storage is rejected", () => {
  assert.equal(api.unwrap(JSON.stringify({ value: session.token, expire: 1 }), 2), null);
});
test("another account overwriting local storage does not switch the active tab silently", () => {
  assert.throws(() => api.sessionFrom(storage({ app_uid: "123", app_jwtToken: session.token }),
    storage({ jwtToken: "another-session-value-1234" })), /本窗口/);
});
test("only this extension and top-level main game may call the worker", () => {
  api.validateSender(sender, "test-extension");
  for (const wrong of [{ ...sender, id: "another-extension" }, { ...sender, frameId: 2 },
    { ...sender, url: "https://sgplay.cc.evil.example/home.html" },
    { ...sender, url: "http://sgplay.cc:18088/home.html" },
    { ...sender, url: "http://sgplay.cc/AFK.html" }]) {
    assert.throws(() => api.validateSender(wrong, "test-extension"));
  }
});
test("only fixed read operations run, with identity verified first", async () => {
  const calls = [];
  const result = await api.handle({ type: api.MESSAGE, session, url: "http://evil.example" },
    sender, "test-extension", fetchMock(fixtures(), calls));
  assert.equal(calls.length, 5);
  assert.ok(calls[0].url.endsWith("/api/Player/GetPlayerInfo"));
  assert.deepEqual(calls.filter(x => x.options.method === "POST").map(x => new URL(x.url).pathname),
    ["/api/Player/GetPlayerInfo"]);
  assert.ok(calls.every(x => x.options.redirect === "error" && !x.url.includes(session.token)));
  assert.equal(result.materialIdentityAmbiguous, true);
  assert.equal(result.data.pasture[0].growth, 3.4);
  assert.equal(result.data.bag[0].bound, true);
  assert.ok(!JSON.stringify(result).includes(session.token));
  assert.ok(!JSON.stringify(result).includes("private"));
});
test("account mismatch aborts before inventory is requested", async () => {
  const calls = [];
  await assert.rejects(api.snapshot(session, "http://sgplay.cc", fetchMock(fixtures({
    "/api/Player/GetPlayerInfo": { playerInfo: { userId: 456 } } }), calls)), /不一致/);
  assert.equal(calls.length, 1);
});
test("missing lists remain unknown, rather than becoming empty inventory", async () => {
  const result = await api.snapshot(session, "http://sgplay.cc", fetchMock(fixtures({
    "/api/Prop/user/123/position/1": { success: true } }), []));
  assert.equal(result.data.bag, null);
  assert.equal(result.errors.length, 1);
});
test("known empty lists remain real zero results", async () => {
  const result = await api.snapshot(session, "http://sgplay.cc", fetchMock(fixtures(), []));
  assert.deepEqual(result.data.carried, []);
  assert.deepEqual(result.errors, []);
});
test("authentication failure aborts without exposing token", async () => {
  let calls = 0;
  await assert.rejects(api.snapshot(session, "http://sgplay.cc", async () => {
    calls++; return { ok: false, status: 401 };
  }), /登录已过期/);
  assert.equal(calls, 1);
});
test("arbitrary API hosts and operation types are rejected", async () => {
  await assert.rejects(api.snapshot(session, "http://evil.example", () => assert.fail()), /地址/);
  await assert.rejects(api.handle({ type: "synthesize", session }, sender, "test-extension",
    () => assert.fail()), /不支持/);
});
