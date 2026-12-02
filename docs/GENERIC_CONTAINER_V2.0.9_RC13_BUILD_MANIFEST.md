# 通用容器 v2.0.9-rc13 构建清单

- 分支：`codex/generic-container-v2.0.9-sync`
- APK：`dist/PlayKeeper-Android10Plus-v2.0.9-rc13-generic-candidate.apk`
- applicationId：`com.local.sgplaykeeper.candidate`
- versionCode：`2000913`
- versionName：`2.0.9-rc13-candidate`
- APK 字节数：`2674002`
- APK SHA-256：`f33d7305f8f43f1bc803435be770acc69f214d1ef5580790f36b188d2aecd4ba`
- 签名证书 SHA-256：`11e8c49415512da2ce088b92b1c2161a960744bcb5829507bcd0021fb3cf512f`
- Android Candidate 单元测试：86/86 通过
- Android Candidate Lint、Assemble：通过
- VPS Node.js 测试：本轮未改动 VPS；沿用并复核 75/75 通过
- VPS `npm audit --audit-level=moderate`：0 漏洞

本版在 workflow 启动时立即写入脱敏“运行中”记录，结束时原位更新。APP 进程意外退出、被系统回收或崩溃后，下一次启动会将仍未完成的记录标记为异常中断；正常关闭触发的取消仍记录为普通失败/停止。
