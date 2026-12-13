# Play Keeper v2.0.11 电脑和手机协同调试

基线：正式标签 `v2.0.11` / `4ac8c7d`，原正式包版本码2001100。开发分支：`codex/v2.0.11-local-debug`。

本地调试 APK 位于 `app/build/outputs/apk/devLocal/app-devLocal.apk`。公网远控候选 APK 位于 `app/build/outputs/apk/candidate/app-candidate.apk`。

## 用电脑接入手机

手机开启 USB 调试，连接数据线并确认授权。在电脑运行 `./tools/dev doctor` 查看序列号和 scrcpy 安装状态。scrcpy 可使用 [官方发行包](https://github.com/Genymobile/scrcpy)。

```bash
# 安装开发版并启动投屏，同时对当前 APP 进程采集日志
./tools/dev connect --device 手机序列号

# APP 已打开时直接接入现场
./tools/dev attach --device 手机序列号
```

默认启动离线领奖面板。用 `connect --mode live` 可进入实号测试页面，登录后在手机确认领奖。也可以打开「完整 APP 界面」，在账号的「一键脚本」中单独接受任务、领奖，或运行现有副本及装备上架和购买功能。退出投屏或按 Ctrl+C 可结束电脑端采集。

日志和异常附件位于 `local-debug/runs/dev-phone-*/`。开发版保存失败诊断后，电脑会自动拉取该次结构化记录或已有的失败截图。原生崩溃、进程退出会保留电脑端已收到的日志。直接让 Codex 分析最新测试即可。

## 公网远控对比

使用 `2.0.11-candidate-preview.1` 候选 APP 和包含本次改动的 Relay，在同一台手机和同一网络下对比点击、滚动和连续操作。网页「手机页面 → 远控延迟」支持下载 JSON，包含样本数、中位数、P95、命令 ID 与显示帧序号。

- 收到回执和结果往返均用浏览器时钟计算。手机排队、执行、绘制和编码分别用手机的单调时钟计算。
- 浏览器显示时间以解码后进入渲染周期为近似。操作至画面关联手机执行后采集的帧。
- 已执行点击或触摸代表输入已投递。只有滚动位置或下拉框选择回读符合预期时才显示「页面结果已验证」。
- 可用旧 APP 并行回归原有远控协议。旧 APP 缺少新增计时字段时，报告保留已经测到的样本。

## 已实现范围

- `devLocal` 使用包名 `com.local.sgplaykeeper.devlocal`，版本 `2.0.11-dev.2`，版本码 2001102，使用本机开发证书，可以与正式版并存。
- 专用开发面板：选择离线场景、单独领奖、结构化页面诊断、停止、进入完整APP界面。
- 离线回放复用正式`AutomationCoordinator.runCompletedTasksNow()`及同一份`CompletedTaskPageScript.SCRIPT`，没有另写一套领奖规则。
- 开发构建开启WebView调试；正式构建没有新增调试入口。
- 电脑端`tools/dev`完成构建、模拟器启动、安装、单独测试、采集与场景矩阵。
- 本地开发包的调试面板和完整 APP 界面都禁用 VPS 连接。公网远控测试使用候选 APP。

命令行单步与离线矩阵覆盖领奖。接受任务、副本和装备操作通过完整 APP 界面执行，由协同会话采集日志及失败证据。Java 改动通过 `connect` 构建和安装。

## 开始使用

需要Java17、Python3、Android SDK35/Build Tools35.0.0、ADB。Mac会自动寻找`local.properties`或`ANDROID_SDK_ROOT`中的SDK。

```bash
./tools/dev doctor
./tools/dev setup       # 安装官方模拟器/API35镜像并创建AVD；不自动接受新许可证
./tools/dev up          # 启动模拟器、构建、测试、安装独立开发包
./tools/dev run --stage completed-tasks --mode fixture --scenario green-dot
```

若已有连接且授权的手机，也可用`./tools/dev up --device 序列号`安装同一个独立开发包。多设备时每条命令都用`--device`明确指定；工具不会安装或清除正式包。

模拟器启动失败查`local-debug/emulator.log`；构建失败查`local-debug/build.log`。`setup`需要下载数GB官方组件，网络不足时可以先做下面的无设备测试。镜像安装不是APP代码测试的一部分，组件缺失时`up`明确报错，不假装设备测试通过。

## 不接手机也可执行的测试

```bash
./tools/dev build
python3 -m unittest discover -s tools/tests -v
./tools/dev web-test
```

`web-test`使用本机已安装Chrome/Chromium的无头模式、临时空Profile和仅绑定127.0.0.1的测试服务器。游戏域名仅在该测试进程中映射到本地；不使用用户Chrome登录态、不访问游戏数据。它测试共用页面识别脚本，**不能等同Android WebView、原生协调器时序或手机ROM验收**。

网页回放也写入统一的`local-debug/runs/`与`latest.json`，因此暂时没有模拟器时，Codex仍可直接读取探测序列并分析异常；报告明确标注`web-fixture`来源。

支持8个场景：

| 场景 | 预期结果 |
| --- | --- |
| `green-dot` | 只领取绿点任务1项，灰点任务保留 |
| `empty` | 稳定空列表，真实0项 |
| `delayed-entry` | 入口4.5秒后出现，最终完成 |
| `delayed-claim` | 点击后2.2秒才消失，等回读后计数 |
| `loading` | 始终加载，保留未验证/超时 |
| `missing-entry` | 缺少入口，超时，不伪造0项成功 |
| `stalled-claim` | 点击后任务不消失，超时，不计为领取 |
| `nested-action` | 已知页面结构陷阱：容器与按钮同文，可能误点容器，预期超时 |

“矩阵通过”表示实际结果符合预期，包括成功捕获预期异常；不表示8个场景全部领奖成功。最后一个场景为本轮回放发现的问题，保留正式识别脚本语义，未在本期修改线上领奖逻辑。它能复现一类误点击，但尚不能推断当前真实游戏一定采用此结构。

有模拟器后运行原生矩阵：

```bash
./tools/dev matrix
./tools/dev collect --latest
```

## 实号单步骤验证

```bash
./tools/dev open --mode live
# 在开发包里手动登录测试账号，再执行：
./tools/dev run --stage completed-tasks --mode live --account hao7 --allow-live-write
```

APP还会要求人工确认领奖。`--account`只是报告标签，不会登录或切换游戏账号；执行前必须核对页面中的实际账号，停止其他脚本。实号和fixture使用独立WebView Profile；不支持Profile隔离时拒绝live模式。完整APP页面的会话与专用live面板也各自独立，可能需要分别登录。

实号测试确实会领取任务奖励，默认不执行。代码中没有内置测试账号、密码或登录令牌。实号模式默认不保存截图；页面证据只记录文档就绪状态、结构数量，不保存表单、完整HTML、Cookie或站点存储。

## 给Codex分析

每次`run`后自动采集至：

```text
local-debug/runs/dev-时间-随机标识/
  build-info.json         APP版本、模式、场景与WebView版本
  host-build-info.json    源码提交、工作区状态、APK SHA-256
  events.jsonl            runId、账号标签、phase、探测结果、耗时
  state.json             白名单任务状态与已知计数
  page-evidence.json     结构数量；未知不会补成0
  screenshot.png        仅fixture生成
  app-logcat.txt         可取得PID时采集该进程日志，并做脱敏
  crash.txt             仅发现明确属于开发包的崩溃时生成
  result.json
  summary.md
  codex-input.md
```

`local-debug/latest.json`指向最近记录。后续直接对Codex说“分析最新本地测试”，即可读取同一工作区里的文件，不必上传手机截图或逐条复制报错。采集不会自动创建聊天或调用额外AI服务。

APP早期崩溃、尚未创建运行目录时，电脑端也会写失败报告；此时不声称有任务计数。ADB连接丢失等情况下可能只能取得部分证据，需保留现场后再`collect`。75秒开发看门狗仅防单步测试无限挂起，不修改正式流程超时策略。

诊断目录被Git忽略；只允许从开发包导出白名单文件，阻止路径穿越和超大诊断包。日志做凭据和查询参数脱敏，但仍按本地测试数据管理，不应直接公开整份logcat。

## 本轮验证状态（2026-12-09）

- `assembleDevLocal`构建成功；独立包名、版本码和可调试属性已核对。
- 开发构建64项JVM测试、正式构建62项JVM测试通过。
- 电脑采集工具10项Python测试通过。
- 共用JS的8个本地Chrome场景均符合预期，含4个成功和4个预期超时。
- 共用JS从v2.0.11原方法抽出，语义不作修改；正式构建默认不走离线测试分支。
- 本机尚无可用模拟器/连接手机。sdkmanager发生网络错误，官方镜像直接下载速度也不足，已停止低速下载并保留`/tmp/playkeeper-*.zip`部分文件；**原生模拟器端到端、Android WebView真实渲染与实号领奖尚未验收**。

后续先完成SDK组件安装，执行`up`与`matrix`，再用独立测试账号进行一次实号领奖。不能把本地Chrome通过写成Android真机通过。
