# Play Keeper 开发说明

本文面向后续维护者，记录项目目标、架构决策、状态模型、兼容策略、故障恢复机制和已知限制。修改核心逻辑前请先阅读本文和 `RELEASE_GUIDE.md`。

## 1. 项目目标

Play Keeper 是一个面向 Android 10 及以上系统的轻量 Android WebView 容器，用于长期保持 `sgplay.cc` 网页运行。

基于v2.0.11的本地调试构建、离线领奖回放及Codex证据采集，见[本地Android调试指南](LOCAL_ANDROID_DEBUG_V2_0_11.md)。开发入口为`./tools/dev`，使用独立的`devLocal`包。

当前目标：

- 最多 4 个账号同时保留网页实例。
- 各账号 Cookie、缓存、LocalStorage、IndexedDB 等站点数据相互隔离。
- 前台运行时持续亮屏，并提供 OLED 纯黑遮罩。
- 网络异常、加载卡死及 WebView 渲染进程异常后自动恢复。
- 每个账号保存最后页面、浏览器模式和横竖屏偏好。
- 兼容 Android 15 强制 edge-to-edge，以及 Civi 4 Pro 的刘海和手势区域。
- 前台采集设备电池与热状态，并可通过加密出站连接上报。
- 允许 iPhone Safari/桌面浏览器执行严格白名单内的 APP 操作。

非目标：

- 不保存或自动填写账号密码。
- 不绕过网站登录、安全验证或挂机规则。
- 不承诺按电源键熄屏、退到后台或被 HyperOS 杀进程后网页仍持续运行。
- 不提供整机画面、任意坐标注入、键盘注入、ADB、shell 或系统级远控；只允许用户在最新 WebView 预览上执行受控单击。

## 2. 技术栈与兼容范围

| 项目 | 当前值 |
|---|---|
| 语言 | Java 17 |
| Android Gradle Plugin | 8.7.3 |
| Gradle | 8.9 |
| compileSdk / targetSdk | 35 |
| minSdk | 26 |
| AndroidX WebKit | 1.12.0 |
| 历史兼容包名 | `com.local.sgplaykeeper.test` |
| 版本 | versionCode 15 / versionName 1.7.1 |

AndroidX WebKit 选择 1.12.0 是为了在当前 compileSdk 35 构建环境中稳定使用 Multi-Profile API。升级 WebKit 前需要重新检查其 `minCompileSdk`、传递依赖和 Civi 4 Pro 的实际 WebView 功能支持。

## 3. 代码结构

```text
app/src/main/
├── AndroidManifest.xml
├── java/com/local/sgplaykeeper/
│   ├── MainActivity.java         UI、WebView 会话与命令执行
│   ├── AutomationCoordinator.java  账号级拍卖、商店卖出与圣殿守护
│   ├── BatteryMonitor.java       15 秒实时电池/热状态采样
│   ├── RemoteConfigStore.java    WSS 配置与 Keystore 密钥存储
│   └── RemoteConnectionManager.java  WSS 鉴权、遥测、命令与重连
└── res/
    ├── drawable/                 自适应图标前景/单色图标
    ├── drawable-nodpi/           用户确认的候选 B 图标原图
    ├── mipmap-anydpi-v26/        Android 8+ 自适应图标
    ├── mipmap-anydpi-v33/        Android 13+ 单色主题图标
    ├── values/                   名称、颜色、主题
    ├── values-night/             深色主题
    └── xml/
        ├── data_extraction_rules.xml
        └── network_security_config.xml
```

仓库根目录的 `remote-server/` 是独立 Node.js 20+ 服务：

```text
remote-server/
├── server.js                     HTTP 静态站点、设备/控制端 WSS 中继
├── public/                       iPhone/桌面响应式控制台
├── test/protocol.test.js         鉴权、遥测、命令回执协议测试
├── Caddyfile.example             HTTPS/WSS 反向代理示例
└── play-keeper-relay.service.example  systemd 示例
```

当前功能集中在 `MainActivity.java`，便于原型阶段快速验证。功能继续增长时，建议按以下方向拆分：

- `SessionController`：账号会话创建、恢复、销毁。
- `RecoveryController`：超时、网络恢复和递增重试。
- `ScreenGuardController`：黑屏遮罩、亮度和系统栏。
- `PreferenceStore`：状态键名和持久化。
- `MainToolbarView`：横竖屏自适应工具栏。

## 4. 总体架构

```text
MainActivity
├── 自适应工具栏
│   ├── 账号1～账号4
│   ├── 黑屏 / 首页 / 刷新
│   ├── 桌面或手机模式
│   ├── 横屏或竖屏
│   ├── 实时电量与温度
│   └── 远程连接状态/设置
├── WebView 容器
│   ├── Session 0 → Default Profile
│   ├── Session 1 → sgplay_account_2
│   ├── Session 2 → sgplay_account_3
│   └── Session 3 → sgplay_account_4
└── 全屏黑色遮罩
```

远程链路与本地挂机解耦：`MainActivity` 继续直接管理 WebView；`RemoteConnectionManager` 只把状态序列化为 JSON，并将通过白名单验证后的命令回调到主线程。服务器故障、密钥错误或网络断开都不能停止 WebView 或触发 Activity 退出。

```text
Play Keeper ── WSS /device ── Relay ── WSS /control ── Safari
     │                            │
     └─ 设备密钥                  └─ 管理密钥
```

所有已打开的 WebView 都保持 `VISIBLE` 并附着在同一个 `FrameLayout` 中，当前账号通过 `bringToFront()` 显示。这样可以减少非当前账号因 `GONE/INVISIBLE` 引起的网页计时器暂停风险。此方式会增加内存消耗，因此账号数量暂时限制为 4。

## 5. 多账号隔离

Android 原生 `CookieManager.getInstance()` 在同一应用内默认共享 Cookie，仅创建多个普通 WebView 会发生串号。

本项目使用 AndroidX WebKit Multi-Profile：

- 账号1继续使用 Default Profile，以兼容 v0.1 单账号版已有登录状态。
- 账号2～账号4分别绑定固定命名 Profile。
- Profile 在调用任何 WebView 设置之前通过 `WebViewCompat.setProfile()` 绑定。
- Cookie 操作使用对应 Profile 的 `CookieManager`。
- Profile 名称不可随意修改，否则用户会丢失原有登录状态。

运行时必须先检查 `WebViewFeature.MULTI_PROFILE`。若系统 WebView 不支持，APP 只允许账号1运行，并提示用户更新 Android System WebView 或 Chrome。禁止回退为多个账号共用 Default Profile，因为这会产生静默串号。

## 6. 横竖屏与自适应界面

屏幕方向按账号保存：

- 默认值为横屏。
- 点击“横屏/竖屏”只修改当前账号。
- 切换账号时调用 `setRequestedOrientation()` 恢复该账号方向。
- Manifest 声明了 `orientation|screenSize|smallestScreenSize` 配置变更，因此旋转不会销毁 Activity 或 WebView。

工具栏布局：

- 横屏：账号与操作按钮共用一行，高度 44dp。
- 竖屏：账号按钮一行、操作按钮一行，总高度 76dp。
- Android 15 edge-to-edge 下，由根视图监听 `WindowInsets`，对页面列添加状态栏、刘海、导航栏和手势区安全边距。
- 黑屏状态下隐藏系统栏；退出黑屏后重新申请 Insets。

不要重新使用 Manifest 固定横屏，否则账号级方向设置会失效。

## 7. 状态持久化

状态保存在 `SharedPreferences`：

| 键 | 含义 |
|---|---|
| `active_account` | 最后选择的账号索引 |
| `account_opened_N` | 账号槽位是否曾经打开 |
| `last_url_N` | 账号最后成功页面 |
| `desktop_mode_N` | 账号桌面/手机 User-Agent 模式 |
| `landscape_mode_N` | 账号横屏/竖屏偏好 |
| `account_label_N` | 网页识别或手动设置的登录用户名 |
| `automation_sell_enabled_N` | 定时拍卖开关（沿用旧键以兼容升级） |
| `automation_sell_items_N` | 拍卖道具文本，默认进化宝石/曙光印记，最多10种 |
| `automation_sell_buyer_N` | 拍卖指定买家，默认 `hao` |
| `automation_sell_interval_N` | 拍卖检查周期，默认 12h |
| `automation_sell_last_N` | 最后完成拍卖检查时间 |
| `automation_store_items_N` | 道具商店卖出道具，当前仅金币券 |
| `automation_store_enabled_N` | 定时金币券卖出开关 |
| `automation_store_interval_N` | 金币券卖出周期，默认 12h |
| `automation_store_last_N` | 最后完成金币券卖出检查时间 |
| `automation_temple_enabled_N` | 圣兽云殿守护开关 |
| `automation_temple_last_N` | 最后圣殿检查时间 |

登录状态不保存在 SharedPreferences，而由 WebView Profile 自己持久化 Cookie 和站点存储。APP 不读取、不记录账号密码。

启动恢复流程：

1. 读取最后活动账号及其方向。
2. 检查 Multi-Profile 能力。
3. 恢复所有曾经打开的账号 WebView。
4. 为每个账号加载最后允许的 `sgplay.cc` 地址。
5. 将最后活动账号置于容器最上层。

仅允许保存和恢复 `sgplay.cc` 及其子域地址，其他 URL 会回退到首页。

## 8. 异常恢复设计

### 8.1 加载超时

每次主页面开始加载时生成新的 `loadToken`，并启动 60 秒看门狗。60 秒后如果同一个 token 仍处于加载状态：

1. 停止当前加载。
2. 标记该账号失败。
3. 进入递增重试。

### 8.2 连接或服务器异常

主框架网络错误，或 HTTP 5xx，会触发以下延迟：

```text
3 秒 → 10 秒 → 30 秒 → 60 秒 → 后续保持 60 秒
```

页面成功完成后重试次数归零。手动点击“刷新”或“首页”也会清除旧重试任务。

### 8.3 网络重新可用

`ConnectivityManager.registerDefaultNetworkCallback()` 监听网络恢复。网络可用 1.5 秒后，立即重新加载所有处于失败状态的账号，并取消其旧延迟任务。

### 8.4 渲染进程异常

`onRenderProcessGone()` 返回 `true`，表示 APP 自己处理异常：

1. 移除并销毁异常 WebView。
2. 保留最后成功 URL 和 Profile 数据。
3. 700ms 后用原账号 Profile 创建新 WebView。
4. 自动加载最后页面。

不要在渲染进程消失后继续读取旧 WebView 状态；恢复只能使用此前持久化的数据。

## 9. 黑屏保护

黑屏不是系统熄屏，而是覆盖在所有内容之上的全屏纯黑 View：

- `FLAG_KEEP_SCREEN_ON` 保持设备唤醒。
- 窗口亮度设为 `0f`。
- 隐藏状态栏与导航栏。
- 底层 WebView 不调用 `onPause()`、`pauseTimers()`，也不销毁。
- 连续 3 秒内点击 5 次，或按任意音量键退出。
- Activity 重新获得焦点时，如果仍在黑屏状态，会再次隐藏系统栏。

退出时恢复进入黑屏前的窗口亮度，并重新应用安全区 Insets。

## 10. 网络与安全边界

- APP 只申请 `INTERNET` 和 `ACCESS_NETWORK_STATE`。
- 顶层导航只允许 `sgplay.cc` 及子域；外部跳转会被阻止。
- 文件访问、Content URI、跨文件 URL 访问均关闭。
- 备份和设备迁移排除应用私有数据，避免登录 Cookie 被云端备份。
- 由于目标网站使用 HTTP，`network_security_config.xml` 只对 `sgplay.cc` 及子域开放明文流量，其他域默认禁止。
- HTTP 登录信息存在被同网络攻击者监听或篡改的风险，不应复用重要密码。
- 远程端点只接受 `wss://`；设备密钥用 Android Keystore 中的 AES-GCM 密钥加密后存入偏好。
- Relay 使用不同的 `DEVICE_TOKEN` 和 `ADMIN_TOKEN` 对设备与控制台分别鉴权。
- 远程命令只允许固定名称与严格参数；服务端生成 UUID，并设置 30 秒过期时间。
- 管理端限速为每连接每分钟 30 条命令，消息体上限 256 KiB。
- 控制台管理密钥只存入浏览器 `sessionStorage`；关闭标签页后清除。
- 遥测只包含设备、APP、账号槽位和电池状态，不包含密码、Cookie 或网页存储。

## 11. 耗电与远程状态

`BatteryMonitor` 每 15 秒读取一次 Android 提供的整机电池数据。当前电流、电量计数等字段在 ROM 不支持时必须保持 `null`/“不可用”，不能用 0 代替。功率按电池电压与瞬时电流估算，代表电池净流入/流出，不是 Play Keeper 单个进程的精确功耗。

`RemoteConnectionManager` 使用 OkHttp WebSocket：

- 连接建立后发送 `device.hello`，鉴权成功才允许上报或执行命令。
- OkHttp 每 30 秒发送协议级 Ping。
- 断线按 2、5、15、30、60 秒重连；成功后归零。
- 服务器拒绝密钥后停止自动重试，避免错误凭据持续请求。
- 状态变化和每次电池采样都会发送最新完整快照。
- 所有命令在 Android 主线程执行，并返回明确成功/失败结果。

允许的命令固定为：`switch_account`、`reload_account`、`open_home`、`set_browser_mode`、`set_orientation`、`enter_black_screen`、`exit_black_screen`、`request_status`、`preview_start`、`preview_stop`、`pointer_tap`、`select_option`、`configure_auto_auction`、`run_auto_auction`、`configure_store_sell`、`run_store_sell`、`configure_temple_guard`、`run_temple_guard`、`configure_equipment_transfer`、`run_equipment_sell`、`run_equipment_buy`。`configure_auto_sell`/`run_auto_sell` 仅作为 v1.0 兼容别名。不要新增任意 URL、JavaScript 或系统命令入口。

## 12. 页面预览、账号名称与远程单击

- 浏览器发送 `preview_start` 后，Android 在主线程把目标 WebView 绘制到 RGB_565 Bitmap。
- 支持 720/1280/2560 三档最大宽度，对应 1/0.33/0.1 FPS；目标是按需查看细节而不是高分辨率实时串流。
- 图片使用 JPEG 压缩，按分辨率选择 55～72 初始质量；超过 2.5 MiB 时降到 42，仍超限则丢弃该帧。
- 截图通过 WSS Base64 JSON 传输；Relay 只校验并转发，不保存。
- 浏览器隐藏、主动停止或最后一个预览控制连接断开时，Relay 向 Android 下发 `preview_stop`。
- `pointer_tap` 只接受 0～1 的归一化坐标、目标账号和截图序号；超过最近 5 帧的点击拒绝执行。
- Android 将坐标映射到自己的 WebView 并直接分发一次 DOWN/UP，不需要无障碍或 MediaProjection 权限。
- HTML `select` 在 WebView 中通常显示为 Android 原生弹窗，该弹窗不属于 WebView Bitmap。点击前先用 `elementFromPoint()` 检测；若命中 `select`，Android 返回经过截断的选项列表，而不触发原生弹窗。
- 网页选择后发送元素短时 token 和 option 索引；Android 重新定位同一个 `select`、设置 `selectedIndex`，并触发冒泡的 `input/change` 事件。
- 账号登录名称优先解析 `app_user_info.value.username` 和活动会话，再使用限定 DOM 选择器；emoji、等级和状态文字均不作为用户名。自动识别失败时可长按 Android 账号按钮手动设置。
- 黑屏仍是 Activity 前台常亮状态。遮罩只覆盖显示，预览直接绘制底层 WebView；该能力必须在 Civi 4 Pro 真机验证。

## 13. 账号级自动化

`AutomationCoordinator` 只在 Activity 生命周期内运行，每分钟检查一次到期任务，不创建隐式后台服务。各账号使用独立 `SharedPreferences` 键，且同一账号同时只运行一个脚本。

### 13.1 定时拍卖

1. 按可见控件依次进入“进入主游戏 → 中心城镇 → 道具交易所”，不直接调用站点私有 API。
2. 仅在标题包含“背包道具数”的容器中寻找目标行，滚动定位并按用户填写的完整道具名匹配。
3. 数量 `<= 1` 直接跳过；数量 `> 1` 时卖出 `count - 1`。
4. 保留站点弹窗预填的 `itemPrice`，不自行猜测价格。
5. 数量、单价、指定买家先按字段属性定位，再按输入类型和顺序兜底；填写后复核道具名、数量、价格和买家，才点击“确认上架”。
6. 提交后最多等待 11 秒确认对话框关闭；超时时中止，防止重复上架。

默认配置是 12h、`进化宝石,曙光印记`、买家 `hao`，但默认开关为关闭，需要用户按账号显式启用。

### 13.2 道具商店卖出

1. 自动切横屏，并按可见控件进入“进入主游戏 → 中心城镇 → 道具商店”。
2. 只在 `#backpack-items` 或带“背包道具数”的容器中按名称包含“金币券”匹配，覆盖1W/5W/10W等项目。
3. 选择背包行并点击“卖出”，在“卖出确认”弹窗把数量设为当前全部数量。
4. 复核弹窗道具名、数量和“确认卖出”按钮后才提交；该功能不复用拍卖指定买家字段。
5. 支持手动执行及默认12h定时任务，白名单仅 `金币券`；每个匹配名称在单轮任务中只提交一次。

### 13.3 操作后恢复与掉线监控

- 拍卖或商店卖出完成后点击主游戏公告栏的“挂机辅助”，切回竖屏，再执行圣兽云殿守护。
- 每30分钟读取竖屏页面“战斗统计”的场次数值。首次读取建立基线，增加标记正常，连续一次不增加标记掉线，数值回退视为新一轮基线。
- 无法读取统计时状态保持未知，不把横屏交易页面误判成掉线。
- 监控结果随遥测发送，远程控制台对掉线账号使用红色标签。

### 13.4 圣兽云殿守护

- 优先寻找页面上含“停止挂机”的可见控件；存在时记录正常，不点击。
- 否则寻找 options 含“圣兽云殿”的 HTML `select`，触发 `input/change`，并选择“手动挂机”。
- 配置后再寻找“开始挂机”并点击；任何控件不匹配都中止并上报错误。
- 定时周期固定为 1h，支持 Android/远程网页手动立即检查。

### 13.5 装备定向转移（v1.4 工作流）

- 配置按账号独立保存：1–10个完整装备名、1–9999999金币单价和最长30字符的指定买家ID。买家ID允许字母、数字、`@_.-`，不保存登录密码。
- 卖方先经“宠物资料 → 一键脱装备”；脚本只把验证为上架成功的装备计入批次，每批5件。首批指定单价记录消失后才继续下一批。
- 卖方流程仅操作右侧含“装备数：”的背包容器，按完整名称匹配。上架弹窗必须同时满足标题“上架装备拍卖”和装备名一致，然后才填入单价与玩家ID。
- 输入使用原生 `HTMLInputElement.value` setter 并触发 `input/change`，兼容 Vue/uni-app 受控输入框。点击确认前再读回价格和买家；提交后必须看到弹窗关闭且背包同名行数减少。
- 买方流程仅操作左侧含“价格(金币)”的拍卖列表，同时精确匹配装备名与单价。购买弹窗再校验“购买装备确认”、装备名和价格。
- 因购买弹窗不显示卖家ID，如同一装备名+价格出现多条，脚本中止并要求人工核对，不选择第一条。
- 买方对未出现的装备持续等待并刷新，不直接跳过。全部购买成功后执行“一键穿装备 → 绘画小屋”，必须观测到“开始挂机 → 停止挂机 → 退出停止挂机”才标记完成。
- 任何结构、数量或复核失败都会中止当前任务。横屏引导页恢复按钮最多点击一次。

## 14. 已知限制

- WebView 是否真正持续执行定时器最终取决于网站实现、系统 WebView 和 HyperOS 资源策略。
- 同时打开 4 个账号会显著增加内存和耗电，应按 1、2、4 个账号逐步压力测试。
- 页面异常检测包含主框架错误、超时及30分钟战斗场次停滞；停滞仅作远程提示，不自动重新登录。
- APP 被系统结束后不能继续挂机；下次启动只能恢复登录状态和最后页面。
- v1.7.1 为了覆盖安装历史版本并保留 WebView Profile，延续现有 Android Debug 证书。此方案仅适合当前个人 GitHub 分发，不适合公开应用商店。
- WebView 硬件渲染在部分 ROM 上可能导致 `draw(Canvas)` 截图空白，需以 Civi 4 Pro 实测为准。
- v0.5 远程只支持单击，不支持拖动、多点触控、键盘、文件上传或声音。
- Activity 不在运行时，当前版本不会额外启动前台服务维持远程在线。
- Activity 不在运行时，定时拍卖和圣殿守护同样不会执行。
- 自动化依赖当前站点 DOM 文字和结构；站点改版时会安全中止，但仍需要真机回归所有交易流程。
- 站点的同 IP 四账号上限属于服务器策略；APP 不尝试规避。清除本地 Profile 不会释放服务器记录，必须正常退出、等待会话过期或联系站点处理。
- 实时监控尚未保存 7 天历史；历史图表和告警阈值属于后续版本。

## 15. 修改原则

1. 不改变现有 Profile 名称和测试包名，除非提供迁移方案。
2. 不把账号密码写入源码、配置、日志或仓库。
3. 新增外部域名前，先确认用途，再最小化修改导航和明文网络白名单。
4. WebView API 必须做系统功能检测，不能假设所有 ROM 支持。
5. 每次修改都运行 `assembleDebug`、`lintDebug`、签名验证和 Android 10+ 回归测试。
6. 版本升级同步更新 `versionCode`、`versionName`、README 和 CHANGELOG。
7. 修改远程协议后必须同时更新 Android、Relay、网页控制台并运行 `npm test`。
