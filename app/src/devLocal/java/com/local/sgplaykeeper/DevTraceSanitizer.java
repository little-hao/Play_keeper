package com.local.sgplaykeeper;

/** 开发日志也不保留会话凭据；采集字段仍须使用白名单。 */
final class DevTraceSanitizer {
    private DevTraceSanitizer() {}

    static String clean(String value) {
        if (value == null) return "";
        String text = value
                .replaceAll("(?i)Bearer\\s+[^\\s\"'<>]+", "Bearer [REDACTED]")
                .replaceAll("eyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+", "[JWT]")
                .replaceAll("(?i)(password|passwd|token|cookie|authorization|secret|密码)"
                        + "[\\s\"']*[:=][\\s\"']*[^\\s,;\"'<>]+", "$1=[REDACTED]")
                .replaceAll("(https?://[^\\s?#]+)[?#][^\\s]*", "$1[query removed]")
                .replaceAll("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}", "[EMAIL]");
        return text.substring(0, Math.min(800, text.length()));
    }
}
