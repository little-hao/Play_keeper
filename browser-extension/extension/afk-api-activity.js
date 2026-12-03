"use strict";

(() => {
  const key = () => `pk-api-write-pending:${globalThis.PlayKeeperAfkRead?.unwrap(localStorage.getItem("app_uid")) || "unknown"}`;
  globalThis.PlayKeeperApiActivity = Object.freeze({
    blocked() { return Boolean(localStorage.getItem(key())); },
    mark(ticket) { localStorage.setItem(key(), ticket); },
    clear(ticket) { if (!ticket || localStorage.getItem(key()) === ticket) localStorage.removeItem(key()); },
    assertIdle() {
      const dom = globalThis.PlayKeeperGodTransactions?.getRuntime?.();
      const capture = globalThis.PlayKeeperAutoCaptureTest?.isRunning?.();
      if (dom?.running || dom?.autoRunning || capture) throw new Error("请先停止现有合宠/捕捉脚本");
    },
    assertDomAllowed() {
      if (localStorage.getItem(key())) throw new Error("API事务尚未核验，请先在接口面板只读核验");
    },
  });
})();
