const MAX_SAMPLES = 200;

export function latencyStats(values) {
  const sorted = values.filter(value => Number.isFinite(value) && value >= 0).sort((a, b) => a - b);
  if (!sorted.length) return null;
  const middle = Math.floor(sorted.length / 2);
  const median = sorted.length % 2 ? sorted[middle] : (sorted[middle - 1] + sorted[middle]) / 2;
  return { count: sorted.length, median: Math.round(median),
    p95: Math.round(sorted[Math.ceil(0.95 * sorted.length) - 1]) };
}

export class PreviewLatency {
  requests = new Map();
  commands = new Map();
  frames = new Map();
  nextId = 0;

  start(deviceId, command, frameSequence, now) {
    const requestId = "input-" + ++this.nextId;
    this.requests.set(requestId, { deviceId, command, frameSequence, sentAt: now });
    if (this.requests.size > MAX_SAMPLES) this.requests.delete(this.requests.keys().next().value);
    return requestId;
  }

  queued({ requestId, commandId, deviceId }) {
    const entry = this.requests.get(requestId);
    if (!entry || entry.deviceId !== deviceId) return false;
    this.requests.delete(requestId);
    this.commands.set(commandId, { ...entry, commandId });
    if (this.commands.size > MAX_SAMPLES) this.commands.delete(this.commands.keys().next().value);
    return true;
  }

  received({ commandId, deviceId }, now) {
    const entry = this.commands.get(commandId);
    if (!entry || entry.deviceId !== deviceId) return false;
    entry.receiptMs ??= now - entry.sentAt;
    return true;
  }

  result(message, now) {
    const entry = this.commands.get(message.commandId);
    if (!entry || entry.deviceId !== message.deviceId) return false;
    if (entry.roundTripMs == null) {
      entry.roundTripMs = now - entry.sentAt;
      entry.outcome = message.outcome || (message.success ? "legacy_receipt" : "failed");
      entry.deviceQueueMs = message.deviceQueueMs;
      entry.deviceExecutionMs = message.deviceExecutionMs;
      entry.replayed = message.replayed === true;
    }
    return true;
  }

  displayed(deviceId, frame, receivedAt, displayedAt) {
    const sample = { deviceId, frameSequence: frame.sequence, drawMs: frame.drawMs,
      encodeMs: frame.encodeMs, browserDisplayMs: displayedAt - receivedAt };
    this.frames.set(deviceId + ":" + frame.sequence, sample);
    if (this.frames.size > MAX_SAMPLES) this.frames.delete(this.frames.keys().next().value);
    for (const id of Array.isArray(frame.afterCommands) ? frame.afterCommands.slice(0, 16) : []) {
      const command = this.commands.get(id);
      if (command?.deviceId !== deviceId || command.displayedFrameSequence != null) continue;
      command.displayedFrameSequence = frame.sequence;
      command.commandToDisplayMs = displayedAt - command.sentAt;
    }
  }

  report(deviceId) {
    const commands = [...this.commands.values()].filter(row => row.deviceId === deviceId);
    const frames = [...this.frames.values()].filter(row => row.deviceId === deviceId);
    const stats = {};
    for (const field of ["receiptMs", "roundTripMs", "deviceQueueMs", "deviceExecutionMs", "commandToDisplayMs"]) {
      stats[field] = latencyStats(commands.filter(row => !row.replayed).map(row => row[field]));
    }
    for (const field of ["drawMs", "encodeMs", "browserDisplayMs"]) {
      stats[field] = latencyStats(frames.map(row => row[field]));
    }
    return { stats, commands, frames };
  }
}
