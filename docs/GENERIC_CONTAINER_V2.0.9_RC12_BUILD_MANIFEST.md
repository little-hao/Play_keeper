# 通用容器 v2.0.9-rc12 构建清单

- 分支：`codex/generic-container-v2.0.9-sync`
- APK：`dist/PlayKeeper-Android10Plus-v2.0.9-rc12-generic-candidate.apk`
- applicationId：`com.local.sgplaykeeper.candidate`
- versionCode：`2000912`
- versionName：`2.0.9-rc12-candidate`
- APK 字节数：`2672774`
- APK SHA-256：`0ec92ddfcb6c3eccb5e17ca396866c6ff7a6a27bd09efdf4c2b03859afeccdbf`
- 签名证书 SHA-256：`11e8c49415512da2ce088b92b1c2161a960744bcb5829507bcd0021fb3cf512f`
- Android Candidate 单元测试：84/84 通过
- Android Candidate Lint、Assemble：通过
- VPS Node.js 测试：本轮未改动 VPS；沿用并复核 75/75 通过
- VPS `npm audit --audit-level=moderate`：0 漏洞

本版为导入的通用 workflow 增加按实例持久化的启用状态。导入或更新包后默认回到未启用；启用不代表自动运行，每次执行仍需用户确认。交互能力仍要求已验证发布者签名。
