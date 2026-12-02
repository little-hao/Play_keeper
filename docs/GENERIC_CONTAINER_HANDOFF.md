# Play Keeper 通用化开发交接

## 开发分支

- 分支：`codex/generic-container-v2.0.9-sync`
- 基线：通用容器 rc9 合并 `codex/v2.0.9-api-observation`
- Android 测试版本：`2.0.9-rc13-candidate`
- applicationId：`com.local.sgplaykeeper.candidate`
- versionCode：`2000910`
- 逐步实现记录：`docs/GENERIC_CONTAINER_DEVELOPMENT_LOG.md`

Windows 或其他 Codex 环境继续开发时：

```bash
git fetch origin
git switch codex/generic-container-v2.0.9-sync
```

## 当前已实现

- 每实例 AndroidX WebKit Profile；Cookie、DOM Storage、IndexedDB、Service Worker 数据与缓存按 Profile 分区。
- 实例级 HTTP/HTTPS 首页与精确 origin 导航限制；HTTP 默认关闭，需逐实例明确允许。
- 最小权限 WebView 默认值：拒绝相机、麦克风、MIDI、受保护媒体和地理位置，关闭第三方 Cookie、混合内容与文件访问。
- 省电、均衡、高性能、16实例环境分别驻留 2、4、8、16 个 WebView，兼容旧高性能设置并支持 renderer 异常自动降级。
- 顶部“账号/脚本”入口改为“实例/自动化”。
- 自动化中心展示 SGPlay 内置适配器与通用只读示例的来源和能力；原 SGPlay 配置与执行流程保持可用。
- URL 策略、环境迁移、自动化清单和热路径性能测试。
- `nodemailer` 安全更新。
- 导入的 workflow 可由用户逐次授权，在当前 WebView 页面运行固定受控动作并显示结构化结果。只有已验证发布者签名的包可声明点击或同源导航。
- workflow 支持用户取消、2 分钟整轮超时、授权来源检查与 WebView/Activity 销毁清理，迟到回调不会再推进。
- 当前实例可通过“网址”直接配置自定义首页；顶部两行工具可收起并记住状态。
- 收起后的“展开工具”支持在安全区内拖动并持久化位置。
- 合并 v2.0.9 的日常任务后置验证、副本启动证据和挂机辅助只读 API 观察，不改变通用 workflow 的权限边界。
- 通用 workflow 按实例保留最多 100 条本地运行历史，可查看结果、步骤进度和失败步骤并单独清空；历史不保存网页正文、表单值、Cookie 或完整 URL。
- 导入的 workflow 具备按实例持久化的显式启用状态；导入或更新后默认未启用，启用后每次运行仍需再次确认。
- workflow 启动时立即持久化运行记录；APP 进程异常退出后，下一次启动会将遗留运行标记为异常中断。

## 当前边界

- 自定义清单的实例级启用状态已持久化，但不代表自动执行；每次运行仍需要用户确认。
- 执行器只生成内置固定代码，不接受 manifest 提供的任意 JavaScript；本地历史仅保存脱敏运行元数据，不支持文本输入。
- SGPlay 自动化仍由原 `AutomationCoordinator` 执行。
- 没有伪造 Android ID、GPU、Canvas、传感器、TLS 或网络出口，也不绕过网站限制。

## 下一步

1. 用本地 DOM 夹具和真机页面标定 SGPlay 签到/领取任务的选择器、等待和后置证据。
2. 使用独立官方发布者密钥生成低风险 SGPlay `.pkauto`，私钥不进入 Git。
3. 真机验证实例级启用/停用、更新后复位和逐次运行确认。暂不增加文本输入、交易或后台无人值守。

## 构建与测试

环境基线为 Java 17、Android SDK 35、Build Tools 35.0.0、Node.js 20+。

```bash
./gradlew --no-daemon test
./gradlew --no-daemon assembleCandidate
npm test --prefix remote-server
npm audit --prefix remote-server --audit-level=moderate
```

Candidate 必须使用历史保留 keystore 才能覆盖已安装版本：

- keystore SHA-256：`bc351381ba0cf1846cad1408373a7b55f6f757f400d941ba3f9edacb14799c9f`
- APK 证书 SHA-256：`11e8c49415512da2ce088b92b1c2161a960744bcb5829507bcd0021fb3cf512f`

私钥不在 Git 中。通过加密渠道获取后放到 `signing/debug.keystore`，构建前核对哈希，构建完成后按本地密钥管理要求处理。不要生成同名新密钥代替。

本轮验证结果：Android Candidate 单元测试、lint 和 assemble 通过；VPS 75 项测试全部通过，`npm audit` 为 0 漏洞。

历史 keystore 和证书指纹均与上述记录一致。rc5 继续使用同一 Candidate 包名与证书，可覆盖 versionCode 更低的 Candidate；私钥仍不纳入 Git。
共享 APK：`dist/PlayKeeper-Android10Plus-v2.0.8-rc5-generic-candidate.apk`；SHA-256：`82e539e999c704562c5cbc40f456f27cb434ea333d8f4408eb7ff51afd29c81a`。

rc6 安全区热修复 APK：`dist/PlayKeeper-Android10Plus-v2.0.8-rc6-generic-candidate.apk`；SHA-256：`a81c61479c64f1dc81c55b1fdac9e5a33dc14223c6a51ab93bf691bf311731b9`。

rc7 自动化包 v1 APK：`dist/PlayKeeper-Android10Plus-v2.0.8-rc7-generic-candidate.apk`；SHA-256：`de428d8194192d9713cac4a9916957eef55d394ebe4284496a88ddc39b95cf84`。

`.pkauto` v1 格式、安全边界和打包方法见 `docs/AUTOMATION_PACKAGE_V1.md`；可导入示例为 `examples/readonly-example.pkauto`。

rc8 发布者签名基础 APK：`dist/PlayKeeper-Android10Plus-v2.0.8-rc8-generic-candidate.apk`；SHA-256：`0a025d38ecb0e39e3d30654c03a58ca303984c742cba5700afe7f0db1e94d1bc`。

rc9 受控交互引擎 APK：`dist/PlayKeeper-Android10Plus-v2.0.8-rc9-generic-candidate.apk`；SHA-256：`b160d310b808b59b3a0e4951e90b529e4efa6761fcc7e2fe0c8f9e9969caf26f`。

rc10 v2.0.9 同步 APK：`dist/PlayKeeper-Android10Plus-v2.0.9-rc10-generic-candidate.apk`；SHA-256：`179e4fd12e6f2745a8ad4021bdf9cacde500486da2365a6242f6b49b7c36d82a`。

rc11 本地运行历史 APK：`dist/PlayKeeper-Android10Plus-v2.0.9-rc11-generic-candidate.apk`；SHA-256：`6bcc0ee07fee3fd4f06a5bdaba0e431273b0f755fc98f680926e7f24b1418702`。

rc12 实例级启用状态 APK：`dist/PlayKeeper-Android10Plus-v2.0.9-rc12-generic-candidate.apk`；SHA-256：`0ec92ddfcb6c3eccb5e17ca396866c6ff7a6a27bd09efdf4c2b03859afeccdbf`。

rc13 中断可追溯历史 APK：`dist/PlayKeeper-Android10Plus-v2.0.9-rc13-generic-candidate.apk`；SHA-256：`f33d7305f8f43f1bc803435be770acc69f214d1ef5580790f36b188d2aecd4ba`。
