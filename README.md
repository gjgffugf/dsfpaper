# DsfPaper · 定身符咒与追踪·定身符咒

Paper **1.21.11** / Java 21 插件。两类符咒本质物品 id 都是 `minecraft:paper`，只通过
`PersistentDataContainer` 标记与物品模型组件区分，**不改动原版纸的任何用途**，可正常叠加 64 个。

## 自动构建与 Release

推送到 `main` / `master`（或手动 `workflow_dispatch`）会触发
`.github/workflows/build-release.yml`：

1. JDK 21 + Maven 构建服务端插件；JDK 25（Loom 1.20 运行要求）+ Gradle 9.9.4 / Fabric Loom 1.20-SNAPSHOT 构建客户端 mod（mod 源码按 Java 21 编译）
2. 两个 jar 汇总到 `dist/`，校验数量恰好为 2，上传为 Actions 产物 `dsfpaper-jars`
3. 用 `softprops/action-gh-release` 建 Release，tag 为 `v1.0.<run_number>`，两个 jar 一起作为附件

**直出两个 jar**：

| jar | 用途 | 放哪 |
|---|---|---|
| `dsfpaper-plugin-1.0.0.jar` | 服务端 Paper 1.21.11 插件 | 服务器 `plugins/` |
| `dsfpaper-clientmod-1.0.0.jar` | 可选 Fabric 客户端 mod（仅监听 V 键） | 客户端 `mods/`（需 Fabric Loader 0.20+、Fabric API 0.141.7+1.21.11） |

服务端插件完全独立运行：重启即注册配方与事件监听，**不要求任何玩家装 mod**。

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

### 客户端 mod：仅监听 V 键

`clientmod/` 是 Fabric 1.21.11 客户端 mod，**只注册一个 V 键绑定**，不监听其它任何按键、
不改游戏逻辑。按下 V 时向服务端插件通道 `dsfpaper:track` 发送一次空切换信号，
服务端插件收到即开关追踪指标。

- **不装也没事**：服务器不校验、不强制、不踢人。没装 mod 的玩家依旧会被定身、被追踪、
  看到所有服务端效果；只是自己缺少 V 键入口，用不了追踪符咒的指标（可用 `/dsf track` 代替）。
- **装了功能都生效**：V 键切换指标、头顶箭头、自动追踪发射、7 秒定身等全部功能照常工作。
- 服务端未装 DsfPaper 插件时，mod 检测到通道不可用会静默忽略按键，不报错。
- 追踪箭头只对开启指标的玩家可见（服务端实体可见性控制），不会糊到别人屏幕上。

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
