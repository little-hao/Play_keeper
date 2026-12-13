package com.local.sgplaykeeper;

import android.content.Context;
import android.os.Build;
import android.os.SystemClock;
import org.json.JSONObject;
import org.json.JSONException;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** 每次运行独立保存，电脑通过debug包的run-as取走；不启动Relay。 */
final class DevRunRecorder {
    final String runId;
    final File directory;
    private final String account;
    private final long started = SystemClock.elapsedRealtime();

    DevRunRecorder(Context context, String mode, String scenario, String stage, String account,
                   String requestedId) throws IOException, JSONException {
        runId = requestedId != null && requestedId.matches("dev-[A-Za-z0-9-]{1,90}") ? requestedId
                : "dev-" + System.currentTimeMillis() + "-" + UUID.randomUUID().toString().substring(0, 8);
        this.account = DevTraceSanitizer.clean(account);
        directory = new File(context.getFilesDir(), "dev-runs/" + runId);
        if (!directory.mkdirs()) throw new IOException("无法创建本地测试记录");
        JSONObject build = new JSONObject();
        build.put("runId", runId); build.put("baseVersion", "2.0.11");
        build.put("version", BuildConfig.VERSION_NAME); build.put("versionCode", BuildConfig.VERSION_CODE);
        build.put("packageName", BuildConfig.APPLICATION_ID); build.put("androidApi", Build.VERSION.SDK_INT);
        build.put("mode", mode); build.put("scenario", scenario); build.put("stage", stage);
        build.put("account", DevTraceSanitizer.clean(account));
        if (android.webkit.WebView.getCurrentWebViewPackage() != null)
            build.put("webViewVersion", android.webkit.WebView.getCurrentWebViewPackage().versionName);
        write("build-info.json", build.toString(2));
        event("run_started", "running", stage);
    }

    void event(String step, String status, String detail) {
        try {
            JSONObject row = new JSONObject(); row.put("runId", runId);
            row.put("account", account); row.put("phase", "recovery");
            row.put("at", System.currentTimeMillis()); row.put("elapsedMs", SystemClock.elapsedRealtime() - started);
            row.put("step", step); row.put("status", status); row.put("detail", DevTraceSanitizer.clean(detail));
            try (FileOutputStream stream = new FileOutputStream(new File(directory, "events.jsonl"), true)) {
                stream.write((row + "\n").getBytes(StandardCharsets.UTF_8));
            }
        } catch (IOException | JSONException ignored) { /* 记录失败不代替原任务结果。 */ }
    }

    void write(String name, String contents) throws IOException {
        if (!name.matches("[a-zA-Z0-9._-]+")) throw new IOException("无效的记录文件名");
        try (FileOutputStream stream = new FileOutputStream(new File(directory, name))) {
            stream.write(contents.getBytes(StandardCharsets.UTF_8));
        }
    }
}
