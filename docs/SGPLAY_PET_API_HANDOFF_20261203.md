# 自动合宠接口实测与 Windows 插件迁移方案

日期：2026-12-03。对照对象：曙光口袋助手 EXE 5.0.3、当日公开 AFK 网页、Play Keeper Windows 插件 1.8.13。

## 本轮实际执行

用户追加授权：先升级至40级，做一次合成测试。沿用一至九阶宠物范围；升级只使用绑定经验道具，没有使用守护、辅助、进化、捕捉或开蛋道具。

选择牧场中未穿装备的五阶光驹 `57579` 为主宠、五阶雷光鼠 `57576` 为副宠。两者初始均为 Lv1、成长 2.6。没有更换账号正在携带的十二/十三阶宠物，也没有取出或存入宠物。

每只实际使用：

- 500W经验月饼【绑定】1个，实例 `3193`。
- 修炼秘籍（大）【绑定】3本，实例 `2959`，每本20万经验。
- 修炼秘籍（小）【绑定】1本，实例 `2322`，每本5万经验。

每次只提交一次使用请求，随后回读库存和指定宠物属性。使用月饼后均为 Lv39；完成后两只均回读为 Lv40。每只获得565万经验；合计消耗月饼2、大秘籍6、小秘籍2。

北京时间约13:21:23，仅提交一次宠物合成：

```json
{
  "MainPetId": 57579,
  "VicePetId": 57576,
  "UsedItems": []
}
```

HTTP 200，业务成功。响应核心字段：

```json
{
  "success": true,
  "data": {
    "success": true,
    "growthIncrease": 0.8,
    "newGrowth": 3.4,
    "beforePetNo": 23,
    "beforePetName": "光驹",
    "afterPetNo": 35,
    "afterPetName": "流氓奶牛",
    "costGold": 50000,
    "usedItems": [],
    "isGodPet": false,
    "successRate": 100,
    "usedFormula": false,
    "formulaId": null,
    "protectionTriggered": false,
    "perfectProtectionTriggered": false,
    "synthesisLayer": "advance",
    "materialGrowthBonus": 0,
    "materialSuccessBonus": 0
  }
}
```

回读结果：

| 项目 | 合成前 | 合成后 |
| --- | --- | --- |
| 主宠实例57579 | 光驹，五阶，Lv40，成长2.6 | 流氓奶牛，六阶，Lv1，成长3.4 |
| 副宠实例57576 | 雷光鼠，五阶，Lv40 | 从牧场列表消失 |
| 金币 | 62,032,042 | 61,982,042，减少50,000 |
| 背包 | 合成前完整快照 | 合成阶段所有道具数量不变 |
| 携带宠物 | 57597、73205 | ID列表不变 |

牧场完整前后差异只有上述主副宠；其余宠物没有变化。产物留在牧场，没有继续补级、进化或第二次合成。

这是一次真实同阶升阶成功样本。`successRate=100` 只代表本次响应，不能推广到其他宠物、阶位或合成模式。

## 可供后续开发使用的接口

已经能够获得并调用游戏前端所使用的 HTTP/JSON 接口。它们是当前客户端实现使用的接口契约，不是已确认有长期兼容承诺的公开 SDK。

请求按当前登录用户的 Bearer 会话鉴权。密码和令牌不要写入代码、测试样本、版本库、诊断日志或 Play Keeper VPS 遥测。每个账号必须独立会话。

| 作用 | 方法与端点 | 参数/字段 | 本轮验证程度 |
| --- | --- | --- | --- |
| 牧场 | GET `/api/PetManagement/pasture/{uid}?status=牧场&pageSize=1000` | 返回 `pets,currentCount,maxCapacity` | 实测 |
| 携带宠物 | GET `/api/Player/GetCarryPets?userId={uid}` | 返回 `pets,mainPetId` | 实测 |
| 宠物属性 | GET `/api/Ranking/pet-attributes?petId={id}` | `level,growth,petName` | 实测，补级/合成后回读 |
| 进化信息 | GET `/api/PetEvolution/{id}/info` | `evolveCount,maxEvolveCount,availableEvolutions` | 只读实测 |
| 背包 | GET `/api/Prop/user/{uid}/position/1` | 实例 `itemSeq`、类型 `itemId`、数量、名称 | 实测 |
| 材料清单 | GET `/api/Prop/synthesis-materials?userId={uid}` | 中文字段的材料列表 | 只读实测，有绑定标识歧义 |
| 定向喂经验 | POST `/api/Prop/use-for-pet` | `UserPetId,itemSeq,UserName,UseCount:1,userId` | 实测10次，逐次核验 |
| 合宠 | POST `/api/PetSynthesis/synthesize` | `MainPetId,VicePetId,UsedItems` | 无材料同阶合成实测1次 |
| 碎片合成 | POST `/api/Fragment/synthesize` | `itemId,itemSeq,synthesizeType:"PET",userId` | 前轮绑定三阶碎片实测2次 |
| 进化 | POST `/api/PetEvolution/evolve` | `UserPetId,EvolutionType` | 网页/EXE静态确认，未执行 |
| 携带/存宠 | POST `/api/PetManagement/carry` 或 `/store` | `petId,userId` | 网页/EXE静态确认，未执行 |
| 捕捉 | POST `/api/capture` | `itemNo,mapId,monsterId` | 网页静态确认，未执行 |

## 实测后需要修正的关键假设

### 宠物实例与宠物种类

本次合成没有返回 `afterPetId/newPetId`，主宠实例ID仍为57579；`afterPetNo=35` 是种类编号，不能拿它替代实例ID调用喂经验。

结果定位优先顺序建议：明确的返回实例ID→原主宠ID的实际变更→前后列表唯一差异。名称只能辅助核验，不能优先于实例ID，因为账号可能已经拥有同名流氓奶牛。

当前网页/EXE的静态回退逻辑会在未返回ID时尝试按唯一名称查找，再回退旧ID。这在“已有一只同名宠物、原主宠变身为另一只同名宠物”的情形需要更严格的前后差异核验；本轮没有人为制造该情形。

### 同一宠物的成长字段

光驹Lv1时，牧场和 `/Ranking/pet-attributes` 均返回成长2.6；进化信息返回0。不能只读进化信息来判断成长达标。升级和合成后应回读属性与牧场；数据冲突时等待或停止。

### 绑定与未绑定材料

材料清单中，护宠仙石和护宠仙石【绑定】都返回“道具序号9029”。网页把该序号直接放入 `UsedItems`；EXE会转为字符串数组。本轮使用空数组，尚未确认非空材料的类型兼容性及服务端选取绑定库存的优先级。

因此“拿到了合成接口”不等于已经能够保证只消耗绑定合成材料。后续单独验证这个契约，验证前禁用自动选材。

### 牧场可直接补级和合成

本次两只宠物一直在牧场，通过指定实例ID完成补级和合成，未切换当前主战宠物。该样本说明此分支可以减少旧插件取宠、切宠和页面导航，但不能推广到每一种道具/合成模式。

## 与 Windows 插件的差异

| 维度 | 网页/EXE新合宠 | Windows插件1.8.13 | 后续取舍 |
| --- | --- | --- | --- |
| 执行方式 | 直接HTTP请求 | 主游戏DOM、可信点击桥、前台页面恢复 | 新增API适配层，保留界面与现有规则 |
| 宠物定位 | 实例ID及列表 | 页面名称、等级、成长、阶位等唯一匹配 | API提供ID，减少同名歧义 |
| 牧场补级 | 可按ID直接喂经验 | 页面选择、取宠和属性核验 | 优先替换这段，收益明确 |
| 培养策略 | EXE有same_tier、ten_eat_low及成长阈值 | full、partial、formula、rankup及至尊神石条件 | 保留插件细分规则，不统一成一个EXE默认值 |
| 合成结果 | JSON，含消耗、层级与成长 | 消息弹窗/观察器、25秒终态等待、属性回读 | API结果＋库存/宠物回读联合验证 |
| 冷却与失败 | EXE各分支有不同等待/重试策略 | 明确失败可重试，结果未知则停止 | 采用服务端限制；结果未知先对账，不自动重发 |
| 碎片 | 新网页和EXE已有独立循环 | 当前插件无完整碎片模块 | 独立功能，不混入合宠成功计数 |

用原插件 `god-planner-core.js` 的真实纯规则对这两只宠物做预演：Lv1时被拒绝；升级到40后，rankup模式（目标区间6→7）核验通过。本次真实API返回 `synthesisLayer=advance,usedFormula=false`，并从五阶升为六阶，与该条规则匹配。没有额外触发插件执行或第二次合成。

## 推荐的下一版插件实现

1. 保留现有规划器和配置，加“只读API预演”：宠物ID、材料、预算、预计执行步骤。与DOM识别交叉验证。
2. 新增统一适配接口，例如 `readPets/readBag/readPet/feedPet/synthesize/reconcile`。Windows扩展和Android各实现传输层；纯规划规则共享。
3. 第一阶段接入定向补级、同阶单次合成和绑定碎片；full/partial/formula及非空材料单独验收，不扩大已验证范围。
4. 每账号只有一个写任务；按实例ID及本地操作号保存事务。操作号用于本地去重，不能假定游戏API支持幂等键。
5. 网络超时后的恢复先比较原主副宠、等级、合成次数、材料与金币，再判断已结算/未结算/仍未知。仍未知时不自动提交。
6. 避免DOM和API同时写同一个游戏状态。操作完成后刷新显示数据，用户手动接管时暂停自动写入。

Chrome扩展现有manifest已有sgplay.cc的host_permissions。跨源请求可放在扩展service worker，内容脚本通过受限制的业务消息调用。需要校验发送方、账号、方法和端点白名单，不能暴露任意URL请求代理。内容脚本本身仍有跨源限制；普通网页、油猴脚本、Node和Android需要各自的会话/跨源适配，不能因为Node测试成功就声称它们已验收。

参考：[Chrome官方跨源网络请求说明](https://developer.chrome.com/docs/extensions/develop/concepts/network-requests)。

后续可以建立无凭据的接口字段说明、脱敏响应样本和契约测试。接口地址、字段和脚本规则可进入GitHub；账号密码、Bearer和原始个人资料不进入。游戏的账号权益、业务限制和限流仍以服务端及正常客户端为准。

## 未验证范围

带材料合成、进化、十阶培养、公式神宠、宠物合成失败/冷却响应、网络中断后的事务恢复、Chrome后台长期执行、Android真机。当前只完成单次正常合成，不将本次结果视为完整自动合宠循环验收。
