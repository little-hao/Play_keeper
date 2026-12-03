# Play Keeper 浏览器插件

这是 Play Keeper Android App 的附属浏览器功能模块，当前测试版为 **v1.8.15**。保留原有DOM捕捉/神宠流程，新增主游戏API快照、独立规划预演、单件绑定经验补级和无材料单次合成。执行前确认实例与消耗，执行后回读核验；结果未知时保留检查点，不自动重试。

- [1.8.15测试包](dist/PlayKeeper-Windows-v1.8.15-api-transactions-test.zip)
- [使用说明](extension/README-v1.8.15.md)
- [接口与验收交接](../docs/WINDOWS_V1_8_15_API_TRANSACTIONS.md)
- [上一版1.8.14只读测试包](dist/PlayKeeper-Windows-v1.8.14-api-read-test.zip)

27项接口自动化测试通过，Mac Chrome读取及补级预演通过；1.8.15真实写入与Windows实机仍待验证。本轮未更新Android或VPS。

## 目录

- `extension/`：可直接由 Chrome“加载已解压的扩展程序”的源码根目录，`manifest.json` 位于该目录顶层。
- `docs/DEVELOPMENT_HISTORY.md`：从累计经验修复到许可证生产化的开发过程与关键设计决定。
- `scripts/package-macos.sh`：在 Mac 上生成根目录直接包含 `manifest.json` 的 ZIP。

## Mac 接续开发

```bash
git clone https://github.com/little-hao/Play_keeper.git
cd Play_keeper
git switch codex/windows-v1.8.15-api-transactions
node --check browser-extension/extension/background.js
node browser-extension/extension/tests-god-planner.js
node --test browser-extension/tests/*.test.cjs
```

在 Chrome 打开 `chrome://extensions`，启用开发者模式，选择“加载已解压的扩展程序”，指向 `browser-extension/extension`。

打包：

```bash
sh browser-extension/scripts/package-api-transactions.sh
```

输出位于 `browser-extension/dist/`。本分支仅将已核验的1.8.14和1.8.15测试包作为明确指定的发行文件提交；其他本地产物、私有状态和服务器密钥不上传。脚本拒绝覆盖已有测试包，重建前应先比对版本与校验值。

## 授权与敏感信息

仓库仅保存插件需要的生产 HTTPS 地址和验证公钥。服务器私钥、激活码清单、设备状态、OWNER-ONLY 服务器包及用户诊断数据不得提交。

生产激活码应通过私密渠道交付。插件源码可被阅读和修改，因此许可证用于控制正常发行版本的使用资格，不应被视为不可逆的代码加密。

## 发布检查

1. 更新 `manifest.json`、`license-config.js` 和三个运行脚本中的版本号。
2. 对 JavaScript 文件运行 `node --check`。
3. 运行 `tests-god-planner.js`。
4. 检查 ZIP 根目录直接包含 `manifest.json`。
5. 搜索并确认没有激活码、私钥、账号 Cookie、设备令牌或未脱敏诊断日志。
