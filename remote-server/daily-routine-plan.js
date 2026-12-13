import crypto from "node:crypto";

const TERMINAL = new Set(["ok", "error", "unverified", "cancelled"]);

export class DailyRoutinePlan {
  constructor({ emitAction, onUpdate, onAuctionReady, now = () => Date.now() } = {}) {
    this.emitAction = emitAction;
    this.onUpdate = onUpdate;
    this.onAuctionReady = onAuctionReady;
    this.now = now;
    this.state = this.#empty();
  }

  #empty() {
    return { status: "idle", runId: "", ownerId: "", ownerUsername: "",
      startedAt: 0, updatedAt: 0, auctionDecision: "pending", auctionDecisionDeadlineAt: 0,
      auctionHandoff: false, options: {}, accounts: [], message: "未运行" };
  }

  snapshot() { return structuredClone(this.state); }
  isActive() { return ["running", "awaiting_auction"].includes(this.state.status); }

  start(route, options = {}, owner = {}) {
    if (this.isActive()) throw new Error("各账号每日任务正在运行");
    if (!Array.isArray(route) || route.length < 1) throw new Error("未找到可运行的账号");
    const now = this.now();
    const runId = `daily-${now}-${crypto.randomBytes(4).toString("hex")}`;
    this.state = { status: "running", runId, ownerId: owner.id || "",
      ownerUsername: owner.username || "", startedAt: now, updatedAt: now,
      auctionDecision: "pending", auctionDecisionDeadlineAt: now + 30_000,
      auctionHandoff: false, options: structuredClone(options), message: "账号每日任务并行执行中",
      accounts: route.map((account) => ({ ...account, status: "queued", task: "daily_routine",
        message: "等待 APP 接收", updatedAt: now, evidence: {}, inventoryCounts: {},
        inventoryRequested: false, returnRequested: false, dispatched: false, history: [] })) };
    this.#publish();
    this.#dispatchQueued();
    this.#settle();
    return this.snapshot();
  }

  onCommandResult(action, success, message = "") {
    if (this.state.status !== "running" || action?.parameters?.runId !== this.state.runId) return this.snapshot();
    const account = this.state.accounts.find((entry) => entry.deviceId === action.deviceId
      && entry.accountIndex === action.accountIndex);
    if (account && action.command === "reload_account") {
      if (account.status !== "refreshing" || account.refreshReadyAt) return this.snapshot();
      if (success) {
        account.refreshReadyAt = this.now() + 4_000;
        account.message = "已请求刷新，等待页面载入";
        this.#publish();
        return this.snapshot();
      }
      message = "刷新当前页面失败：" + (message || "APP 未确认");
    }
    if (account && !success && !TERMINAL.has(account.status)) {
      account.status = "error";
      account.message = message || "APP 拒绝执行";
      account.updatedAt = this.now();
      this.#settle();
    }
    return this.snapshot();
  }

  onTelemetry(deviceId, telemetry) {
    for (const account of this.state.accounts.filter((entry) => entry.deviceId === deviceId)) {
      const reported = (telemetry?.accounts || []).find((entry) => entry.index === account.accountIndex);
      const automation = reported?.automation;
      if (!automation || automation.dailyRoutineRunId !== this.state.runId) continue;
      account.task = automation.task || account.task;
      account.message = automation.lastMessage || automation.message || account.message;
      account.updatedAt = Number(automation.updatedAt) || this.now();
      account.evidence = {
        dailyTaskPageLoaded: automation.dailyTaskPageLoaded === true,
        dailyTaskAcceptVerified: automation.dailyTaskAcceptVerified === true,
        dailyTaskCandidateCount: Number(automation.dailyTaskCandidateCount),
        dailyTaskAcceptedCount: Number(automation.dailyTaskAcceptedCount),
        dailyTaskAcceptTimedOut: automation.dailyTaskAcceptTimedOut === true,
        completableScanVerified: automation.completableScanVerified === true,
        completableFoundCount: Number(automation.completableFoundCount),
        completableCompletedCount: Number(automation.completableCompletedCount),
        completableRemainingCount: Number(automation.completableRemainingCount),
        completableTimedOut: automation.completableTimedOut === true,
        failureStep: automation.dailyRoutineFailureStep || "",
        failureReason: automation.dailyRoutineFailureReason || ""
      };
      if (automation.task === "daily_routine" && automation.status === "error") {
        account.status = "error";
      } else if (automation.task === "daily_routine" && automation.status === "ok") {
        const proof = account.evidence;
        const acceptSettled = proof.dailyTaskAcceptVerified || proof.dailyTaskAcceptTimedOut;
        const completionSettled = proof.completableScanVerified || proof.completableTimedOut;
        if (!acceptSettled || !completionSettled
            || (!proof.completableTimedOut && proof.completableRemainingCount !== 0)
            || (!proof.completableTimedOut
              && proof.completableCompletedCount < proof.completableFoundCount)) {
          account.status = "unverified";
          account.message = "APP已结束，但领取/完成任务证据不足";
        } else if (!account.inventoryRequested) {
          account.inventoryRequested = true;
          account.status = "inventory_pending";
          account.history.push({ step: "daily_routine", status: "verified", at: this.now() });
          this.#emitFollowUp(account, "run_inventory_snapshot", "inventory");
        }
      } else if (account.status === "inventory_pending" && automation.task === "inventory_snapshot"
          && automation.status === "ok") {
        if (Number(automation.inventoryLastRunAt) < this.state.startedAt) {
          account.status = "unverified";
          account.message = "背包快照不是本轮新数据";
        } else {
          account.inventoryCounts = automation.inventoryCounts && typeof automation.inventoryCounts === "object"
            ? structuredClone(automation.inventoryCounts) : {};
          account.returnRequested = true;
          account.status = "return_pending";
          account.history.push({ step: "inventory_snapshot", status: "verified", at: this.now() });
          this.#emitFollowUp(account, "run_temple_guard", "return_hang");
        }
      } else if (account.status === "return_pending" && automation.task === "temple"
          && automation.status === "ok") {
        account.status = "ok";
        account.history.push({ step: "return_hang", status: "verified", at: this.now() });
      } else if (automation.status === "running"
          && ["queued", "running"].includes(account.status)) account.status = "running";
    }
    this.#settle();
    return this.snapshot();
  }

  #emitFollowUp(account, command, suffix) {
    try {
      this.emitAction({ deviceId: account.deviceId, accountIndex: account.accountIndex,
        accountLabel: account.accountLabel, command,
        stepId: `${this.state.runId}:${suffix}:${account.deviceId}:${account.accountIndex}`,
        parameters: { accountIndex: account.accountIndex, runId: this.state.runId } });
    } catch (error) {
      account.status = "error";
      account.message = String(error?.message || error);
    }
  }

  decideAuction(enabled) {
    if (!this.isActive()) throw new Error("当前没有可选择拍卖的每日任务");
    this.state.auctionDecision = enabled ? "yes" : "no";
    this.state.updatedAt = this.now();
    this.#settle();
    return this.snapshot();
  }

  tick() {
    if (this.state.status === "running") {
      const ready = this.state.accounts.filter(account => account.status === "refreshing"
        && account.refreshReadyAt && account.refreshReadyAt <= this.now());
      for (const account of ready) this.#startRefreshedAccount(account);
      if (ready.length) this.#settle();
    }
    if (this.state.auctionDecision === "pending"
        && this.now() >= this.state.auctionDecisionDeadlineAt) {
      this.state.auctionDecision = "no";
      this.state.message = "30 秒内未选择拍卖，已按默认不拍卖继续";
      this.#settle();
    }
    return this.snapshot();
  }

  cancel() {
    if (!this.isActive()) return this.snapshot();
    for (const account of this.state.accounts.filter((entry) => !TERMINAL.has(entry.status))) {
      if (account.dispatched) try { this.emitAction({ deviceId: account.deviceId,
        accountIndex: account.accountIndex, accountLabel: account.accountLabel,
        command: "cancel_automation",
        stepId: `${this.state.runId}:cancel:${account.deviceId}:${account.accountIndex}`,
        parameters: { accountIndex: account.accountIndex } }); } catch { /* offline */ }
      account.status = "cancelled";
      account.message = "已请求中断";
    }
    this.state.status = "cancelled";
    this.state.message = "各账号每日任务已中断";
    this.#publish();
    return this.snapshot();
  }

  #settle() {
    this.tickGuard = true;
    this.#dispatchQueued();
    const allDone = this.state.accounts.length > 0
      && this.state.accounts.every((entry) => TERMINAL.has(entry.status));
    if (allDone) {
      const failed = this.state.accounts.filter((entry) => entry.status !== "ok");
      if (failed.length) {
        this.state.status = "error";
        this.state.message = `${failed.length} 个账号失败或未验证，已停止后续拍卖`;
      } else if (this.state.auctionDecision === "yes" && !this.state.auctionHandoff) {
        this.state.status = "awaiting_auction";
        this.state.message = "每日任务完成，正在移交串行拍卖";
        this.state.auctionHandoff = true;
        try { this.onAuctionReady?.(this.snapshot()); }
        catch (error) { this.state.status = "error"; this.state.message = String(error?.message || error); }
      } else if (this.state.auctionDecision === "no") {
        this.state.status = "success";
        this.state.message = "全部账号每日任务及返回指定副本挂机已完成（未拍卖）";
      }
    }
    this.state.updatedAt = this.now();
    this.#publish();
  }

  markAuctionHandoff() {
    this.state.status = "success";
    this.state.message = "全部账号每日任务已完成，拍卖已移交串行流程";
    this.#publish();
  }

  completionReport() {
    const inventoryByAccount = Object.fromEntries(this.state.accounts
      .map((account) => [account.accountLabel, account.inventoryCounts || {}]));
    return { ...this.snapshot(), inventoryByAccount,
      reportEmail: this.state.options.reportEmail || "" };
  }

  #publish() { this.onUpdate?.(this.snapshot()); }

  #dispatchQueued() {
    if (this.state.status !== "running") return;
    const devices = [...new Set(this.state.accounts.map((account) => account.deviceId))];
    for (const deviceId of devices) {
      const deviceAccounts = this.state.accounts.filter((account) => account.deviceId === deviceId);
      const limit = Math.max(1, Math.min(16,
        Number(deviceAccounts.find((account) => account.concurrencyLimit)?.concurrencyLimit) || 4));
      let occupied = deviceAccounts.filter((account) => account.dispatched
        && !TERMINAL.has(account.status)).length;
      if (occupied > 0) continue;
      for (const account of deviceAccounts.filter((entry) => !entry.dispatched
          && entry.status === "queued")) {
        if (occupied >= limit) break;
        account.dispatched = true;
        try {
          account.status = "refreshing";
          account.message = "正在刷新当前页面";
          this.emitAction({ deviceId: account.deviceId, accountIndex: account.accountIndex,
            accountLabel: account.accountLabel, command: "reload_account",
            stepId: `${this.state.runId}:reload:${account.deviceId}:${account.accountIndex}`,
            parameters: { accountIndex: account.accountIndex, runId: this.state.runId } });
          occupied++;
        } catch (error) {
          account.status = "error";
          account.message = "刷新当前页面失败：" + String(error?.message || error);
        }
        account.updatedAt = this.now();
      }
    }
  }

  #startRefreshedAccount(account) {
    const returnMap = String(this.state.options.returnMaps?.[account.accountLabel]
      || this.state.options.returnMap || "圣诞小屋").trim();
    try {
      this.emitAction({ deviceId: account.deviceId, accountIndex: account.accountIndex,
        accountLabel: account.accountLabel, command: "run_daily_routine",
        stepId: `${this.state.runId}:${account.deviceId}:${account.accountIndex}`,
        parameters: { accountIndex: account.accountIndex, runId: this.state.runId,
          items: this.state.options.dungeonItems,
          skill: this.state.options.skill || "auto", returnMap } });
      account.status = "running";
      account.message = `已下发；完成后返回${returnMap}挂机`;
    } catch (error) {
      account.status = "error";
      account.message = String(error?.message || error);
    }
    account.updatedAt = this.now();
  }
}
