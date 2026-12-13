package com.local.sgplaykeeper;

import android.content.Context;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import org.json.JSONException;
import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;

final class RemoteConnectionManager {
    enum State {
        DISABLED,
        CONNECTING,
        CONNECTED,
        ERROR
    }

    interface Listener {
        void onRemoteStateChanged(State state, String message);

        void onRemoteCommand(String commandId, String stepId, String command, JSONObject parameters);

        JSONObject createTelemetry();
    }

    private static final long[] RECONNECT_DELAYS_MS = {
            2_000L, 5_000L, 15_000L, 30_000L, 60_000L
    };
    private static final int MAX_MESSAGE_CHARS = 262_144;

    private final Listener listener;
    private final ExecutionLedgerStore executionLedger;
    private final Map<String, String> stepByCommandId = new ConcurrentHashMap<>();
    private final Map<String, CommandTiming> interactiveTimings = new ConcurrentHashMap<>();
    private static final long PREVIEW_QUEUE_LIMIT = 128 * 1024;

    private static final class CommandTiming {
        final long receivedAt = SystemClock.elapsedRealtime();
        final long frameSequence;
        long startedAt;

        CommandTiming(long frameSequence) {
            this.frameSequence = frameSequence;
        }
    }
    private final String connectionSessionId = UUID.randomUUID().toString();
    private long telemetrySequence;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final OkHttpClient client = new OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build();

    private RemoteConfigStore.Config config;
    private WebSocket webSocket;
    private boolean desiredConnection;
    private boolean authenticated;
    private int reconnectAttempt;
    private int generation;

    RemoteConnectionManager(Context context, Listener listener) {
        this.listener = listener;
        this.executionLedger = new ExecutionLedgerStore(context.getApplicationContext());
    }

    void start(RemoteConfigStore.Config newConfig) {
        stopInternal(false);
        config = newConfig;
        if (!newConfig.isComplete()) {
            desiredConnection = false;
            notifyState(State.DISABLED, "远程连接未启用");
            return;
        }
        desiredConnection = true;
        reconnectAttempt = 0;
        generation++;
        connect(generation);
    }

    void stop() {
        stopInternal(true);
    }

    void destroy() {
        stopInternal(false);
        client.dispatcher().executorService().shutdown();
        client.connectionPool().evictAll();
    }

    void sendTelemetry() {
        if (!authenticated || webSocket == null) {
            return;
        }
        try {
            JSONObject envelope = new JSONObject();
            envelope.put("type", "telemetry.update");
            envelope.put("deviceId", config.deviceId);
            envelope.put("timestamp", System.currentTimeMillis());
            envelope.put("connectionSessionId", connectionSessionId);
            envelope.put("telemetrySequence", ++telemetrySequence);
            envelope.put("payload", listener.createTelemetry());
            webSocket.send(envelope.toString());
        } catch (JSONException ignored) {
            // Telemetry is best effort and will be sent again at the next sample.
        }
    }

    void sendCommandResult(String commandId, boolean success, String message) {
        sendCommandResult(commandId, success, message, success ? "executed" : "failed");
    }

    void sendCommandResult(String commandId, boolean success, String message, String outcome) {
        String stepId = stepByCommandId.remove(commandId);
        if (stepId != null) executionLedger.finish(stepId, success, message);
        sendCommandResultEnvelope(commandId, stepId, success, message, false, outcome);
    }

    JSONArray executionLedgerTelemetry() {
        return executionLedger.toTelemetry();
    }

    private void sendCommandResultEnvelope(String commandId, String stepId, boolean success,
                                           String message, boolean replayed) {
        sendCommandResultEnvelope(commandId, stepId, success, message, replayed, null);
    }

    private void sendCommandResultEnvelope(String commandId, String stepId, boolean success,
                                           String message, boolean replayed, String outcome) {
        CommandTiming timing = interactiveTimings.remove(commandId);
        if (!authenticated || webSocket == null) return;
        try {
            JSONObject result = new JSONObject();
            result.put("type", "command.result");
            result.put("deviceId", config.deviceId);
            result.put("commandId", commandId);
            if (stepId != null && !stepId.isBlank()) result.put("stepId", stepId);
            result.put("success", success);
            result.put("message", message);
            result.put("replayed", replayed);
            result.put("timestamp", System.currentTimeMillis());
            if (timing != null && timing.startedAt > 0L && outcome != null) {
                result.put("outcome", outcome);
                result.put("deviceQueueMs", timing.startedAt - timing.receivedAt);
                result.put("deviceExecutionMs", SystemClock.elapsedRealtime() - timing.startedAt);
                if (timing.frameSequence >= 0L) result.put("frameSequence", timing.frameSequence);
            }
            webSocket.send(result.toString());
        } catch (JSONException ignored) {
            // Command acknowledgement contains only known primitive values.
        }
    }

    boolean canSendPreview() {
        WebSocket socket = webSocket;
        return authenticated && socket != null && socket.queueSize() < PREVIEW_QUEUE_LIMIT;
    }

    boolean sendPreviewFrame(JSONObject frame) {
        if (!canSendPreview()) return false;
        WebSocket socket = webSocket;
        if (socket == null) return false;
        try {
            JSONObject envelope = new JSONObject();
            envelope.put("type", "preview.frame");
            envelope.put("deviceId", config.deviceId);
            envelope.put("timestamp", System.currentTimeMillis());
            envelope.put("payload", frame);
            return socket.send(envelope.toString());
        } catch (JSONException ignored) {
            return false;
        }
    }

    private void sendCommandReceived(String commandId) {
        WebSocket socket = webSocket;
        if (!authenticated || socket == null) return;
        try {
            JSONObject receipt = new JSONObject();
            receipt.put("type", "command.received");
            receipt.put("commandId", commandId);
            socket.send(receipt.toString());
        } catch (JSONException ignored) { }
    }

    void sendDiagnosticSnapshot(JSONObject frame) {
        if (!authenticated || webSocket == null) return;
        try {
            JSONObject envelope = new JSONObject();
            envelope.put("type", "diagnostic.snapshot");
            envelope.put("deviceId", config.deviceId);
            envelope.put("timestamp", System.currentTimeMillis());
            envelope.put("payload", frame);
            webSocket.send(envelope.toString());
        } catch (JSONException ignored) {
            // Diagnostic capture is advisory and never interrupts automation.
        }
    }

    void sendSelectInteraction(JSONObject interaction) {
        if (!authenticated || webSocket == null) {
            return;
        }
        try {
            JSONObject envelope = new JSONObject();
            envelope.put("type", "interaction.select");
            envelope.put("deviceId", config.deviceId);
            envelope.put("timestamp", System.currentTimeMillis());
            envelope.put("payload", interaction);
            webSocket.send(envelope.toString());
        } catch (JSONException ignored) {
            // The user can tap the select control again if this response is lost.
        }
    }

    private void connect(int connectionGeneration) {
        if (!desiredConnection || connectionGeneration != generation) {
            return;
        }
        authenticated = false;
        notifyState(State.CONNECTING, "正在连接远程服务器");
        try {
            Request request = new Request.Builder()
                    .url(config.endpoint)
                    .header("User-Agent", "PlayKeeper-Android/" + BuildConfig.VERSION_NAME)
                    .build();
            webSocket = client.newWebSocket(request, new SocketListener(connectionGeneration));
        } catch (RuntimeException error) {
            notifyState(State.ERROR, "远程地址无效");
            scheduleReconnect(connectionGeneration);
        }
    }

    private void stopInternal(boolean notify) {
        desiredConnection = false;
        authenticated = false;
        generation++;
        mainHandler.removeCallbacksAndMessages(null);
        interactiveTimings.clear();
        if (webSocket != null) {
            webSocket.close(1000, "client stopped");
            webSocket = null;
        }
        if (notify) {
            notifyState(State.DISABLED, "远程连接已关闭");
        }
    }

    private void scheduleReconnect(int connectionGeneration) {
        if (!desiredConnection || connectionGeneration != generation) {
            return;
        }
        int index = Math.min(reconnectAttempt, RECONNECT_DELAYS_MS.length - 1);
        long delay = RECONNECT_DELAYS_MS[index];
        reconnectAttempt++;
        mainHandler.postDelayed(() -> connect(connectionGeneration), delay);
    }

    private void notifyState(State state, String message) {
        mainHandler.post(() -> listener.onRemoteStateChanged(state, message));
    }

    private final class SocketListener extends WebSocketListener {
        private final int connectionGeneration;

        SocketListener(int connectionGeneration) {
            this.connectionGeneration = connectionGeneration;
        }

        @Override
        public void onOpen(WebSocket socket, Response response) {
            if (connectionGeneration != generation || !desiredConnection) {
                socket.close(1000, "stale connection");
                return;
            }
            try {
                JSONObject hello = new JSONObject();
                hello.put("type", "device.hello");
                hello.put("deviceId", config.deviceId);
                hello.put("token", config.token);
                hello.put("appVersion", BuildConfig.VERSION_NAME);
                socket.send(hello.toString());
            } catch (JSONException ignored) {
                socket.close(1002, "invalid hello");
            }
        }

        @Override
        public void onMessage(WebSocket socket, String text) {
            if (connectionGeneration != generation || text.length() > MAX_MESSAGE_CHARS) {
                return;
            }
            try {
                JSONObject message = new JSONObject(text);
                String type = message.optString("type");
                if ("device.accepted".equals(type)) {
                    authenticated = true;
                    reconnectAttempt = 0;
                    notifyState(State.CONNECTED, "远程连接已上线");
                    mainHandler.post(RemoteConnectionManager.this::sendTelemetry);
                    return;
                }
                if ("device.rejected".equals(type)) {
                    authenticated = false;
                    desiredConnection = false;
                    notifyState(State.ERROR, "设备密钥被服务器拒绝");
                    socket.close(1008, "authentication rejected");
                    return;
                }
                if ("command.request".equals(type) && authenticated) {
                    handleCommand(message);
                }
            } catch (JSONException ignored) {
                // Malformed remote messages are ignored without affecting local挂机.
            }
        }

        @Override
        public void onClosed(WebSocket socket, int code, String reason) {
            if (connectionGeneration != generation) {
                return;
            }
            authenticated = false;
            webSocket = null;
            if (desiredConnection) {
                notifyState(State.ERROR, "远程连接已断开，正在重连");
                scheduleReconnect(connectionGeneration);
            }
        }

        @Override
        public void onFailure(WebSocket socket, Throwable error, Response response) {
            if (connectionGeneration != generation) {
                return;
            }
            authenticated = false;
            webSocket = null;
            if (desiredConnection) {
                String detail = response == null
                        ? "无法连接远程服务器，请检查网络和 WSS 地址"
                        : "远程服务器拒绝 WebSocket 连接（HTTP " + response.code() + "）";
                notifyState(State.ERROR, detail);
                scheduleReconnect(connectionGeneration);
            }
        }

        private void handleCommand(JSONObject message) throws JSONException {
            String commandId = message.optString("commandId");
            String stepId = message.optString("stepId", commandId).trim();
            String command = message.optString("command");
            long expiresAt = message.optLong("expiresAt", 0L);
            JSONObject parameters = message.optJSONObject("parameters");
            if (parameters == null) {
                parameters = new JSONObject();
            }
            if (commandId.isBlank() || command.isBlank()) {
                return;
            }
            if (expiresAt > 0L && System.currentTimeMillis() > expiresAt) {
                sendCommandResultEnvelope(commandId, stepId, false, "命令已过期", false);
                return;
            }
            ExecutionLedgerStore.Entry previous = executionLedger.find(stepId);
            if (previous != null) {
                if (previous.isFinal()) {
                    sendCommandResultEnvelope(commandId, stepId, previous.success,
                            previous.message.isBlank() ? "已回放本机步骤结果" : previous.message, true);
                } else {
                    sendCommandResultEnvelope(commandId, stepId, true,
                            "相同步骤已在本机执行，未重复启动", true);
                }
                return;
            }
            int accountIndex = parameters.optInt("accountIndex", -1);
            boolean interactive = "pointer_tap".equals(command) || "pointer_swipe".equals(command)
                    || "select_option".equals(command);
            CommandTiming timing = interactive ? new CommandTiming(parameters.optLong("frameSequence", -1L)) : null;
            if (timing != null) {
                interactiveTimings.put(commandId, timing);
                sendCommandReceived(commandId);
                mainHandler.postDelayed(() -> interactiveTimings.remove(commandId, timing), 30_000L);
            }
            executionLedger.markRunning(stepId, command, accountIndex);
            stepByCommandId.put(commandId, stepId);
            JSONObject safeParameters = parameters;
            mainHandler.post(() -> {
                if (timing != null) timing.startedAt = SystemClock.elapsedRealtime();
                listener.onRemoteCommand(commandId, stepId, command, safeParameters);
            });
        }
    }
}
