# 通用容器 v2.0.9-rc11 构建清单

- 分支：`codex/generic-container-v2.0.9-sync`
- APK：`dist/PlayKeeper-Android10Plus-v2.0.9-rc11-generic-candidate.apk`
- applicationId：`com.local.sgplaykeeper.candidate`
- versionCode：`2000911`
- versionName：`2.0.9-rc11-candidate`
- APK 字节数：`2671198`
- APK SHA-256：`6bcc0ee07fee3fd4f06a5bdaba0e431273b0f755fc98f680926e7f24b1418702`
- 签名证书 SHA-256：`11e8c49415512da2ce088b92b1c2161a960744bcb5829507bcd0021fb3cf512f`
- Android Candidate 单元测试：80/80 通过
- Android Candidate Lint、Assemble：通过
- VPS Node.js 测试：本轮未改动 VPS；沿用 rc10 的 75/75 通过结果
- VPS `npm audit --audit-level=moderate`：沿用 rc10 的 0 漏洞结果

本版新增按实例保存的通用 workflow 本地运行历史。历史只包含脚本标识、版本、origin、时间、结果、步骤计数和失败步骤 ID，不保存网页正文、选择器、表单值、Cookie 或带路径和参数的完整 URL。每次运行仍需用户确认。
