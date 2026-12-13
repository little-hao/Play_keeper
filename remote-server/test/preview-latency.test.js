import assert from "node:assert/strict";
import test from "node:test";
import { PreviewLatency, latencyStats } from "../public/preview-latency.js";

test("latency report omits missing stages and links only a displayed frame from the same device", () => {
  const latency = new PreviewLatency();
  const requestId = latency.start("phone-a", "pointer_tap", 7, 100);
  assert.equal(latency.queued({ requestId, commandId: "tap", deviceId: "phone-b" }), false);
  assert.equal(latency.queued({ requestId, commandId: "tap", deviceId: "phone-a" }), true);
  latency.received({ commandId: "tap", deviceId: "phone-a" }, 120);
  latency.result({ commandId: "tap", deviceId: "phone-a", success: true, outcome: "executed",
    deviceQueueMs: 8, deviceExecutionMs: 15 }, 153);
  assert.equal(latency.report("phone-a").stats.commandToDisplayMs, null);
  latency.displayed("phone-b", { sequence: 8, afterCommands: ["tap"] }, 180, 200);
  assert.equal(latency.report("phone-a").stats.commandToDisplayMs, null);
  latency.displayed("phone-a", { sequence: 10, afterCommands: ["tap"], drawMs: 4, encodeMs: 21 }, 190, 202);
  const report = latency.report("phone-a");
  assert.equal(report.commands[0].frameSequence, 7);
  assert.equal(report.commands[0].displayedFrameSequence, 10);
  assert.equal(report.stats.commandToDisplayMs.median, 102);
  assert.equal(report.stats.browserDisplayMs.p95, 12);
  assert.equal(report.stats.encodeMs.median, 21);
  assert.equal(report.commands[0].outcome, "executed");
});

test("statistics include real zeros, exclude absent samples, and use nearest rank P95", () => {
  assert.deepEqual(latencyStats([undefined, -1, 30, 0, 100, 10]), { count: 4, median: 20, p95: 100 });
  assert.equal(latencyStats([null, undefined]), null);
});
