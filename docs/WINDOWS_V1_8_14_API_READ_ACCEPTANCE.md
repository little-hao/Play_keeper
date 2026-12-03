# Windows 插件1.8.14：主游戏接口读取验收

日期：2026-12-03，北京时间13:44。用户确认允许在当前Chrome加载本地开发版并验证读取。

## 结果

已在真实Chrome的 `http://sgplay.cc/home.html#/` 页面通过扩展读取游戏接口。无需打开挂机辅助页后再获取数据，也无需用debugger附加目标来完成接口读取。

当前Chrome启用本地1.8.14，扩展ID `gbfpaalgfdpdieifeffomdggehkoogip`；原1.8.11停用并保留，未卸载。没有触发原自动合宠循环。

主游戏当前公开资源 `assets/index-a83e29f8.js` 中，会话存储使用 `app_` 前缀的 `jwtToken`、`uid`，即 `app_jwtToken/app_uid`，值使用 `value/expire` 包装；另有本窗口 `sessionStorage.jwtToken`。挂机辅助页面使用相同键格式。HTTP/HTTPS、不同端口各自具有独立源，不能跨源直接假定登录态相通。

## Chrome界面观察

加载未打包扩展、刷新主游戏、展开“主游戏接口读取 · v1.8.14”、点击“读取当前账号”后，面板显示：

- 账号：hao7。
- 牧场：14只；携带：2只。
- 背包：86种；材料：12项。
- 更新时间：13:44:34。
- 提示“材料编号存在重复，暂不自动选择绑定材料”。
- 宠物57579：流氓奶牛，六阶、Lv1、成长3.4。
- 宠物78912：另一只流氓奶牛，六阶、Lv1、成长4。

这也实际证明同名宠物必须按实例ID区分。面板记录的是手动读取时的快照，游戏状态变更后需要再次读取。

## 实现范围

- `browser-extension/extension/afk-read-core.js`：会话包装解析、当前页/扩展发送方校验、账号验证、固定只读端点、脱敏结果与未知字段处理。
- `browser-extension/extension/afk-read-panel.js`：主游戏专用面板、手动读取、账号变化丢弃过期结果。
- `background.js`：只读消息分发，不接受任意URL、方法或写操作。
- `manifest.json`：注入上述模块，版本1.8.14，沿用既有权限。
- 原插件版本标识同步更新，其他原捕捉/合成执行逻辑保持原样。

只读操作包含四个GET和一个用于读取身份的 `/api/Player/GetPlayerInfo` POST。会话只经扩展内部消息传到worker，再通过Authorization发给游戏同源接口；不写入文件、扩展持久存储或Play Keeper VPS。

目前账号身份确认失败时整个读取停止；单个列表失败保留null/未知，不显示为空列表；已确认的空列表才显示0。绑定与未绑定材料编号冲突时只提示，不自动选材。

## 验证

- `node --test browser-extension/tests/afk-read.test.cjs`：10/10通过。
- 全部插件JS `node --check`：通过。
- ZIP完整性检查：通过。
- 真实Chrome：扩展注入、按钮、service worker请求、身份核对、牧场/携带/背包/材料返回、界面显示均通过。
- 没有在本次Chrome测试中执行补级、合成、捕捉、物品使用或移动。

## 交付与后续

源码：`browser-extension/extension/`。

测试包：`browser-extension/dist/PlayKeeper-Windows-v1.8.14-api-read-test.zip`。

后续可将只读快照接入现有规划器，再独立引入定向补级和单次合成API执行器。非空UsedItems的绑定库存选择、冷却/失败分支和超时对账尚待单独验收。本轮未更改Android/VPS实现，也未推送GitHub。
