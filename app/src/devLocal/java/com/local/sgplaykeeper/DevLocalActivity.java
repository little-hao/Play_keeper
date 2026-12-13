package com.local.sgplaykeeper;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.ConsoleMessage;
import android.webkit.JsResult;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;
import org.json.JSONObject;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;

/** 仅编译进devLocal；重用正式协调器，不创建远程连接或定时计划。 */
public final class DevLocalActivity extends Activity implements AutomationCoordinator.Host {
    private static final String AFK = "https://sgplay.cc/AFK.html#/hang";
    private static final Set<String> SCENARIOS = new LinkedHashSet<>(Arrays.asList(
            "green-dot", "empty", "delayed-entry", "delayed-claim", "loading", "missing-entry", "stalled-claim", "nested-action"));
    private final Handler handler = new Handler(Looper.getMainLooper());
    private WebView web;
    private TextView statusView;
    private AutomationCoordinator coordinator;
    private DevRunRecorder recorder;
    private String mode = "fixture", scenario = "green-dot", account = "fixture-account";
    private boolean running, finished, autoStarted;
    private String forcedFailure;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        if (!BuildConfig.LOCAL_DEV_ENABLED) { finish(); return; }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        WebView.setWebContentsDebuggingEnabled(true);
        String requestedMode = getIntent().getStringExtra("dev_mode");
        if ("live".equals(requestedMode)) mode = "live";
        String requestedScenario = getIntent().getStringExtra("dev_scenario");
        if (SCENARIOS.contains(requestedScenario)) scenario = requestedScenario;
        String requestedAccount = getIntent().getStringExtra("dev_account");
        if (requestedAccount != null && requestedAccount.matches("[A-Za-z0-9_-]{1,32}")) account = requestedAccount;
        LinearLayout root = new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(android.graphics.Color.rgb(16, 27, 44));
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            view.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets;
        });
        statusView = new TextView(this); statusView.setPadding(12, 8, 12, 8);
        statusView.setTextColor(android.graphics.Color.WHITE); statusView.setTextSize(13);
        statusView.setMaxLines(4); statusView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        root.addView(statusView);
        LinearLayout buttons = new LinearLayout(this);
        addButton(buttons, "选择场景", () -> chooseScenario());
        addButton(buttons, "单独领奖", () -> confirmRun());
        addButton(buttons, "页面诊断", () -> capturePageEvidence());
        addButton(buttons, "停止", () -> stopRun());
        root.addView(buttons);
        LinearLayout navigation = new LinearLayout(this);
        addButton(navigation, "完整APP界面", () -> {
            if (!running) startActivity(new android.content.Intent(this, MainActivity.class));
        });
        addButton(navigation, "调试说明", () -> new AlertDialog.Builder(this).setTitle("本地调试")
                .setMessage("电脑Chrome打开chrome://inspect，可检查WebView。完整APP使用独立开发包，远程连接关闭。\n"
                        + "命令tools/dev run默认离线测试；实号使用tools/dev open --mode live，登录后手动确认领奖。\n"
                        + "account参数只是日志标签，不会自动登录或切换游戏账号。")
                .setPositiveButton("知道了", null).show());
        root.addView(navigation);
        web = new WebView(this);
        // 模拟页面和实号使用独立Profile；不支持隔离的设备只允许离线模式。
        boolean profiles = WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE);
        if (profiles) WebViewCompat.setProfile(web, "devlocal-" + mode);
        else if ("live".equals(mode)) {
            web.destroy(); setContentView(root); statusView.setText("此WebView不支持Profile隔离，仅允许fixture模式"); return;
        }
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true);
        web.getSettings().setAllowFileAccess(false);
        web.getSettings().setAllowContentAccess(false);
        web.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onConsoleMessage(ConsoleMessage message) {
                // 不保存网站原始console，防止第三方脚本输出会话数据。
                if (message.messageLevel() == ConsoleMessage.MessageLevel.ERROR) event("js_error", "error", "网页控制台出现错误；在DevTools查看");
                return true;
            }
            @Override public boolean onJsConfirm(WebView view, String url, String message, JsResult result) {
                if ("fixture".equals(mode)) { result.cancel(); return true; }
                return super.onJsConfirm(view, url, message, result);
            }
        });
        web.setWebViewClient(new WebViewClient() {
            @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                if (!"fixture".equals(mode)) return super.shouldInterceptRequest(view, request);
                Uri uri = request.getUrl();
                try {
                    if ("sgplay.cc".equals(uri.getHost()) && "/AFK.html".equals(uri.getPath()))
                        return new WebResourceResponse("text/html", "UTF-8", getAssets().open("fixtures/completed-tasks.html"));
                } catch (java.io.IOException ignored) { }
                // fixture中的任何其他请求都在设备本地结束，不访问游戏服务器。
                return new WebResourceResponse("text/plain", "UTF-8", new ByteArrayInputStream(new byte[0]));
            }
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                return !"sgplay.cc".equals(uri.getHost()) || !("https".equals(uri.getScheme()) || "http".equals(uri.getScheme()));
            }
            @Override public void onPageFinished(WebView view, String url) {
                if (!autoStarted && getIntent().getBooleanExtra("dev_autorun", false)) {
                    autoStarted = true;
                    if ("fixture".equals(mode)) startRun(); else confirmRun();
                }
            }
            @Override public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                event("renderer_gone", "error", "WebView渲染进程退出");
                // 渲染进程退出后不再读取、截图或调用旧WebView。
                web = null;
                if (coordinator != null) coordinator.stop();
                endRun("error", "renderer_gone");
                if (view.getParent() instanceof ViewGroup) ((ViewGroup)view.getParent()).removeView(view);
                view.destroy();
                return true;
            }
        });
        root.addView(web, new LinearLayout.LayoutParams(-1, 0, 1)); setContentView(root);
        coordinator = new AutomationCoordinator(getSharedPreferences("devlocal-automation", MODE_PRIVATE), this, 1);
        statusView.setText(BuildConfig.VERSION_NAME + " · " + mode + " · " + scenario + "\n未连接VPS；默认离线回放");
        if ("fixture".equals(mode)) openAfk(0); else web.loadUrl("https://sgplay.cc/home.html#/");
    }

    private void addButton(LinearLayout row, String label, Runnable action) {
        Button button = new Button(this); button.setText(label); button.setTextSize(12);
        button.setOnClickListener(v -> action.run()); row.addView(button, new LinearLayout.LayoutParams(0, -2, 1));
    }

    private void chooseScenario() {
        if (running || !"fixture".equals(mode)) return;
        String[] choices = SCENARIOS.toArray(new String[0]);
        new AlertDialog.Builder(this).setTitle("离线回放场景").setItems(choices, (d, n) -> {
            scenario = choices[n]; openAfk(0); statusView.setText("fixture · " + scenario);
        }).show();
    }

    private void confirmRun() {
        if (running || web == null || coordinator == null) return;
        if ("fixture".equals(mode)) { startRun(); return; }
        new AlertDialog.Builder(this).setTitle("实号单独领取任务奖励")
                .setMessage("请先核对当前登录账号。本次只运行可完成任务领奖，会实际领取奖励；请停止该账号的其他脚本。")
                .setNegativeButton("取消", null).setPositiveButton("确认运行", (d, n) -> startRun()).show();
    }

    private void startRun() {
        if (running || web == null) return;
        try {
            recorder = new DevRunRecorder(this, mode, scenario, "completed-tasks", account,
                    getIntent().getStringExtra("dev_run_id"));
            getIntent().removeExtra("dev_run_id");
            running = true; finished = false; forcedFailure = null;
            recorder.write("result.json", new JSONObject().put("runId", recorder.runId).put("status", "running").toString());
            coordinator.runCompletedTasksNow(0);
            final DevRunRecorder captured = recorder;
            handler.postDelayed(() -> {
                if (running && recorder == captured) {
                    forcedFailure = "开发运行超过75秒，看门狗停止";
                    coordinator.cancelCurrent(0);
                    endRun("error", forcedFailure);
                }
            }, 75_000L);
        } catch (Exception error) { statusView.setText("无法启动本地记录：" + error.getClass().getSimpleName()); }
    }

    private void stopRun() {
        if (coordinator != null) coordinator.cancelCurrent(0);
        if (running) endRun("cancelled", "用户停止");
    }

    private void event(String step, String status, String detail) {
        if (recorder != null) recorder.event(step, status, detail);
    }

    @Override public void onAutomationChanged() {
        if (!running || recorder == null) return;
        try {
            JSONObject telemetry = new JSONObject(); coordinator.appendAccountTelemetry(telemetry, 0);
            JSONObject raw = telemetry.getJSONObject("automation"), safe = new JSONObject();
            for (String key : new String[]{"busy", "task", "status", "startedAt", "updatedAt",
                    "completableScanVerified", "completableFoundCount", "completableCompletedCount", "completableRemainingCount"})
                if (raw.has(key)) safe.put(key, raw.get(key));
            safe.put("runId", recorder.runId); safe.put("phase", "recovery");
            JSONObject evidence = raw.optJSONObject("completableTaskEvidence");
            if (evidence != null && evidence.optJSONObject("recovery") != null)
                safe.put("automationRunId", evidence.optJSONObject("recovery").optString("runId"));
            safe.put("lastMessage", DevTraceSanitizer.clean(raw.optString("lastMessage")));
            recorder.write("state.json", safe.toString(2));
            event("automation_state", raw.optString("status"), raw.optString("lastMessage"));
            statusView.setText(recorder.runId + "\n" + safe.optString("lastMessage"));
            if (!raw.optBoolean("busy")) endRun(forcedFailure == null ? raw.optString("status", "error") : "error",
                    forcedFailure == null ? raw.optString("lastMessage") : forcedFailure);
        } catch (Exception error) { event("record_error", "error", error.getClass().getSimpleName()); }
    }

    @Override public void onTaskPageProbe(int accountIndex, String result) { event("page_probe", "probe", result); }

    private void capturePageEvidence() {
        if (web == null || recorder == null) return;
        final DevRunRecorder captured = recorder;
        // 只采集结构计数；不读取表单值、全文HTML、Cookie或存储。
        web.evaluateJavascript("JSON.stringify({ready:document.readyState,taskItems:document.querySelectorAll('.task-item').length,"
                + "greenFixtureDots:document.querySelectorAll('.status-dot.ready').length,"
                + "visibleDialogs:Array.from(document.querySelectorAll('.task-modal,[role=dialog]')).filter(e=>e.getClientRects().length>0).length})", encoded -> {
            if (recorder != captured) return;
            try {
                Object decoded = new org.json.JSONTokener(encoded).nextValue();
                captured.write("page-evidence.json", String.valueOf(decoded));
            } catch (Exception ignored) { event("page_evidence", "error", "页面证据未能保存"); }
        });
        // 实号默认不截图，避免保存登录页、聊天或其他个人信息。
        if ("fixture".equals(mode) && web.getWidth() > 0 && web.getHeight() > 0) {
            Bitmap bitmap = Bitmap.createBitmap(web.getWidth(), web.getHeight(), Bitmap.Config.RGB_565);
            try (FileOutputStream output = new FileOutputStream(new File(captured.directory, "screenshot.png"))) {
                web.draw(new android.graphics.Canvas(bitmap)); bitmap.compress(Bitmap.CompressFormat.PNG, 100, output);
            } catch (Exception ignored) { event("screenshot", "error", "截图未能保存"); }
            finally { bitmap.recycle(); }
        }
    }

    private void endRun(String status, String message) {
        if (!running || finished || recorder == null) return;
        finished = true; running = false;
        event("run_finished", status, message);
        capturePageEvidence();
        final DevRunRecorder captured = recorder;
        final String completedMode = mode, completedScenario = scenario;
        handler.postDelayed(() -> {
            try {
                JSONObject result = new JSONObject().put("runId", captured.runId).put("status", status)
                        .put("mode", completedMode).put("scenario", completedScenario).put("message", DevTraceSanitizer.clean(message));
                captured.write("summary.md", "# 本地调试结果\n\n运行：" + captured.runId + "\n\n模式：" + completedMode
                        + "\n\n场景：" + completedScenario + "\n\n结果：" + status + "\n\n说明：" + DevTraceSanitizer.clean(message)
                        + "\n\n这是单独领奖步骤；fixture不访问真实游戏，也不证明实号领奖成功。\n");
                captured.write("result.json", result.toString(2));
                if ("error".equals(status)) android.util.Log.w("PlayKeeperDev", "evidence_ready " + captured.runId);
                if (recorder == captured) statusView.setText(captured.runId + "\n" + status + " · " + DevTraceSanitizer.clean(message));
            } catch (Exception ignored) { statusView.setText("结果文件保存失败，请使用电脑端collect获取已有证据"); }
        }, 500L);
    }

    @Override public boolean offlineDebugFixture() { return "fixture".equals(mode); }
    @Override public WebView requireWebView(int index) { if (web == null) throw new IllegalStateException("WebView不可用"); return web; }
    @Override public void openHome(int index) { openAfk(index); }
    @Override public void openAfk(int index) {
        String url = "fixture".equals(mode) ? "https://sgplay.cc/AFK.html?scenario=" + scenario + "#/hang" : AFK;
        web.loadUrl(url);
    }
    @Override public void activateAccount(int index) {}
    @Override public void prepareAutomation(int index, boolean landscape) {}
    @Override public boolean isAccountOpened(int index) { return index == 0; }
    @Override public int findOpenedAccountByLabel(String label, int excluding) { return -1; }
    @Override public void expectDailyTaskConfirmation(int index) {}
    @Override public void captureAutomationFailure(int index, String task, String message) { event("automation_failure", "error", message); }
    @Override public void clearAutomationFailure(int index, String task) {}
    @Override public void showMessage(String message) { event("notice", "info", message); }
    @Override public void requestTempleConfirmation(int index, String message, long deadline) {}

    @Override protected void onDestroy() {
        if (running) endRun("cancelled", "调试Activity关闭");
        if (coordinator != null) coordinator.stop();
        if (web != null) { web.stopLoading(); web.destroy(); web = null; }
        super.onDestroy();
    }
}
