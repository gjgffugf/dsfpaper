# DsfPaper · 定身符咒与追踪·定身符咒

Paper **1.21.11** / Java 21 插件。两类符咒本质物品 id 都是 `minecraft:paper`，只通过
`PersistentDataContainer` 标记与物品模型组件区分，**不改动原版纸的任何用途**，可正常叠加 64 个。

## 自动构建与 Release

推送到 `main` / `master`（或手动 `workflow_dispatch`）会触发
`.github/workflows/build-release.yml`：

1. `actions/setup-java` 装 JDK 21，`mvn -B -ntp clean package`
2. 用 `softprops/action-gh-release` 建 Release，tag 为 `v1.0.<run_number>`
3. 上传 `target/*.jar`（`dsfpaper-1.0.0.jar`）作为附件

服务器只需把 jar 放进 `plugins/`，重启即可；配方、事件监听在 `onEnable` 自动注册。

## 合成配方

四角固定为**金锭**，正中间固定为**普通纸**（无标签的纸）。其余四个边中格：

| 产物 | 四个边中格 |
|---|---|
| 定身符咒 | 1 瓶**缓慢药水**，放在任意一个边中格，其余空 |
| 追踪·定身符咒 | **缓慢药水** + **忠诚附魔书**，两物品在四个边中格内任意无序摆放 |

升级配方：`定身符咒 + 忠诚附魔书`（无序摆放，工作台任意位置）→ 追踪·定身符咒。

所有参与物用 `ExactChoice` 精确匹配（含药水类型与附魔），不会误吃其它带 NBT 的纸。

## 定身符咒

- 左键使用，**无论命中与否都消耗 1 张**，冷却 **10 秒**，并显示末影珍珠冷却读条
- 需对准玩家，有效距离 **150 格**，视线需无方块遮挡
- 六张长黄符从使用者位置边旋转边飞向准星位置，速度 **30 格/秒**，命中后从使用者位置按顺序渐隐
- 命中后目标：锁定移动与左/右键（含丢弃、潜行、疾跑、切槽），**只能转动视角**；可以停在半空
- 持续 **7 秒**；期间**不可使用任何指令，但可以正常发聊天消息**
- 被定前扔出的末影珍珠落地（及 `/tp`、插件传送）不会改变锁定位置
- 目标周围环绕 10 张黄符；金色 BossBar + 视野四周循环金色粒子构成动态金色边框，
  经验值区域上方（ActionBar）显示「定 X.Xs」剩余时间

## 追踪·定身符咒

- 打开追踪指标后，屏幕内的玩家头顶显示**向下箭头**；多个玩家时按"离准星最近（夹角最小）"自动换指向
- **不会瞄准有方块阻挡的玩家**
- 左键发射一张符咒**自动追踪**：可穿墙；目标瞬移（传送、末影珍珠等）后下一 tick 立即改向
- 命中后施加与上面相同的 7 秒定身效果；未命中也消耗符咒，冷却 **14 秒**

### 关于「按 V 打开追踪指标」

纯服务端 Bukkit/Paper **无法监听客户端 V 键**（vanilla 不发送按键包），因此提供三种等价入口：

1. **客户端 Mod**：向插件通道 `dsfpaper:track` 发送任意 plugin message 即切换（推荐给真正要 V 键的场景）
2. **F 键（切换副手）**：手持追踪符咒时按 F 切换指标，且不会真的换到副手
3. **命令**：`/dsf track`

## 命令

| 命令 | 说明 |
|---|---|
| `/dsf track` | 切换追踪指标 |
| `/dsf give <stun\|track> [数量]` | 发放符咒（需 `dsf.give`，默认 OP） |
| `/dsf help` | 帮助 |

## 资源包（有图案的纸）

`resourcepack/` 是完整资源包目录，把其中内容打包成 zip（内含 `pack.mcmeta`）后，
在 `server.properties` 配置 `resource-pack=<URL>` 或让玩家加载：

- `stun_talisman` / `track_talisman`：带符文的黄纸（对应 CMD 1001 / 1002）
- `long_talisman`：旋转飞行的长黄符（CMD 1003）
- `track_arrow`：目标头顶向下箭头（CMD 1004）

插件优先设置 1.21.4+ 的 `item_model` 组件（`dsfpaper:xxx`）；旧版由
`assets/minecraft/items/paper.json` 的 `custom_model_data` 分派表兜底。
`pack_format` 与分派表按实际客户端版本微调即可。
`resourcepack/tools/gen_textures.py` 可重新生成贴图与模型定义。

## 配置（`plugins/DsfPaper/config.yml`）

`range` 150 / `stun-seconds` 7 / `stun-cooldown-seconds` 10 /
`track-cooldown-seconds` 14 / `strip-speed` 30。

## 实现说明与已知边界

- HUD 金色边框：服务端无法直接绘制客户端 GUI 图层，用**金色 BossBar + 仅被定者可见的视野四周金色粒子**近似；
  若需严格的屏幕四边描边，需客户端资源包（shader / GUI 纹理覆盖）配合。
- 「经验值数字上方」由 ActionBar 呈现（与经验条同区域上方），是服务端可用的最贴近方式。
- 视觉实体统一用 `ItemDisplay`（不进背包、不持久化），插件卸载时全部清理。
- `setGravity`、`item_model`、`setTransformation` 等按新版 API 调用并做了兜底，避免低版本构建失败。
