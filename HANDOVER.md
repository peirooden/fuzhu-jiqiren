# 交接文档（2026-12-16）

项目：`特殊版/1.21.1fabric`（Fabric 1.21.1，mod id `autobridge_special`）
主题：自动搭路/寻路 + Curve Studio 浅紫白控制台 + 精简全屏地图（Conflux 渲染内核）

---

## 0. 快速开始

### 构建

```powershell
$env:JAVA_HOME='D:\zulu21.48.15-ca-jdk21.0.10-win_x64'
$env:Path="$env:JAVA_HOME\bin;$env:Path"
cd 'D:\1.20.1fabric自动搭路模组\特殊版\1.21.1fabric'
.\gradlew.bat build --offline --console=plain
```

### 启动开发客户端

```powershell
.\gradlew.bat runClient --offline --console=plain --args="--quickPlaySingleplayer 新的世界"
```

- 中文世界名参数必须用 PowerShell 调用；`cmd` 可能因编码失败。
- 开发客户端默认打开控制桥：`%USERPROFILE%\.autobridge\bridge.json`（URL + token）。
- 自动化脚本：`mcp-server/autobridge_mcp.py`；临时脚本可直接 POST `/call`。
- 测试完务必停止客户端，避免占用端口/游戏窗口。

---

## 1. 代码结构与分层

```
com.autobridge
├─ AutoBridgeClient                 客户端入口：配置加载、Conflux 客户端初始化、事件注册
├─ path/control/core                寻路 A*、路径执行器、搭路控制器、输入/相机分离
├─ ui/                              PathingPanelScreen 白紫控制台、UiDraw/UiTheme/UiIcons 等
│  └─ PathingPanelScreen            所有设置（寻路/搭路/地图/实体/相机/模块）的唯一 UI 入口
├─ map/                             地图适配层（AutoBridge 侧）
│  ├─ ConfluxMapIntegration         打开地图、方块变化通知、控制桥地图动作、统计门面
│  ├─ MapSettings                   白紫 UI ↔ 地图配置（ConfluxConfig）的唯一设置适配
│  └─ MapActionExecutor             接近→击杀/剪羊毛/挤奶 实体动作执行器
└─ cn.net.rms.confluxmap            精简后的 vendor 地图引擎/UI（GPL-3.0，包名暂保留）
   ├─ core/tile|pyramid|store|color|predict|portal|radar...
   ├─ mc/render|snapshot|radar|predict|portal...
   ├─ mc/ui/screen                  FullscreenMapScreen（精简自绘地图）+ 结构/群系搜索/战利品界面
   ├─ compat / mixin / nativepredict
   └─ resources: assets/confluxmap, natives/*, confluxmap.mixins.json, accesswidener
```

依赖约定：AutoBridge 业务层通过 `com.autobridge.map` 适配层使用地图；不要让新的 AutoBridge 逻辑直接散落进 vendor 地图类。当前仍有少量集成接缝在 vendor 地图 UI 内（见第 6 节），后续继续收口。

---

## 2. 当前地图功能

### 保留

- 全屏精简地图（`M` 或面板“地图”入口 / `open_panel page=5` 打开，`R` 回中，`Esc`/`M` 关闭）
- Conflux 渲染内核：区块采样、区域缓存、瓦片/预测瓦片、地形/群系、连续滚轮缩放、左键拖拽平移、区块网格
- 玩家标记、实体雷达图标（肖像图标）、性能统计叠加
- AutoBridge 路径/目标叠加（`PathingConfig.minimapPath`）与统计叠加（`PathingConfig.minimapShowStats`）
- 右键菜单：寻路到这里、复制坐标；雷达实体：跟随/前往/击杀/剪羊毛/挤奶（缺剪刀/空桶置灰）；结构标记：箱子战利品预览
- 结构搜索、群系搜索（从地图顶部工具栏进入，左侧嵌入可拖拽地图）
- 传送门标记（下界传送门、末地折跃门显示开关）
- 无 HUD 小地图（`MinimapHudRenderer` 未注册/已移除）
- 无 ModMenu 入口；地图设置全部在白紫 UI 的“地图”分组

### 已删除（App 级功能保留代码之外的 Conflux 高级地图功能）

路径点/死亡点、标注绘图/测距、时间线、导出/导入、共享路径点/服务端同步、网页地图、多世界浏览/世界档案、玩家轨迹、截图/照片、区块加载状态/耗时、自定义标记/公开 API、HUD 小地图、Conflux ConfigScreen、MaliLib 适配、ModMenu 整合。

源码规模：777 → 364 个 Java 文件；`cn.net.rms.confluxmap` 721 → 308 个文件。

---

## 3. 设置与配置

所有玩家可见设置只通过白紫 UI（`PathingPanelScreen` 设置页）：

- 寻路参数：原有 `autobridge_pathing.properties` 全部保留。
- 自动搭路：`autobridge_special.properties` 的 `BridgeConfig` 项全部迁入白紫设置页。
- 地图：通过 `MapSettings` 读写 `config/confluxmap/config.json`（仅保留功能相关字段：显示模式、区块网格、雷达及类别、结构标记、传送门标记/图标/下界/末地折跃门；路径/统计叠加仍在 `PathingConfig`）。
- 旧 `minimapBiomeMode/minimapChunkGrid/minimapRadar/minimapShowStats/minimapZoomIndex` 配置 key 仍兼容读取，但 UI 改用新设置（路径/统计沿用 PathingConfig）。
- 自动搭路专用按键在白紫 UI“自动搭路”分组绑定；原版按键设置界面仍保留。

---

## 4. 控制桥测试工具

- `get_state`：`minimap` 字段保持旧 key（`tiles/samples/avgSampleUs/maxSampleUs/composes/lastComposeUs/entities/zoom/uiActive/texInit/mapRenderUs/composePending/fps`），值为 Conflux 引擎统计。
- `open_panel {"page":0..4}` 打开白紫控制台对应页；`page=5` 打开全屏地图。
- `close_panel`、`screenshot {"name"}` 不变。
- `ui_click`：`mouseClicked` + `mouseReleased`（必要时用于地图右键菜单）。
- `ui_scroll`、`ui_drag`（拖拽平移）。
- `minimap_action {"button":0..6}`：0 回中、1 地形/群系、2 区块网格、3 缩放步进、4 雷达、5 路径叠加、6 性能统计。

---

## 5. 已验证（2026-12-16 实机）

- `gradlew build --offline` 通过（含 AW 校验、remapJar）。
- 客户端可进入 `新的世界`，无 Conflux/地图运行时异常；日志仅有两条无害的可选 Mixin 目标缺失 WARN。
- 精简地图打开、白紫设置页滚动与地图开关写入配置、`ui_scroll`/`ui_drag`、`minimap_action 0..6` 恢复配置。
- 右键地面“寻路到这里”生成路径并在地图显示路径/目标十字；寻路在地图打开时继续执行。
- 地图顶部结构搜索、群系搜索可打开并返回；传送门开关可写配置。
- 性能：地图页约 300+ FPS，`mapRenderUs` 约 1.1–1.9ms。

尚未完整实机验证：箱子战利品预览内容、实际传送门场景标记、多人无种子时结构/群系搜索（目前无手动种子 UI）、长距离预规划拼接、水桶下落/岩浆块/复杂跑酷等边界场景。

### 5.1 路径系统（2026-12-17 Baritone 对齐）

路径包拆分为 55 个 Java 文件，模块边界：

- `path/process/**`：`ProcessManager`、`PathingCommand`/`PathingCommandType`、`PathTickContext`、`PathProcess`、`GotoProcess`、`FollowProcess`、`CustomGoalProcess`、`ExploreProcess`（`ChunkExplorationView` 适配）。
- `path/world/**`：`WorldCacheService`（单例，预算捕获/会话隔离/gzip 持久化到 `config/autobridge_path_cache`）、`PathChunkData`/`PathChunkPacker`/`PathChunkCache`/`ChunkCacheStorage`、`CachedPathWorldView`、`ChunkExplorationView`。已修复 `PathChunkPacker` 负 Y 区块段索引错误。
- `path/cost/**`：`CalculationContext`、`PathingOptions`、`PlayerStateSnapshot`、`FrozenToolSet`（库存/工具/附魔/饥饿/水桶/霜行者/水下速掘/呼吸等感知）；`PathSearch` 新增带 `CalculationContext` 的构造重载。
- `path/movement/**`：从 `PathController` 拆出的 `PathExecutor`（约 1499 行）与 `ExecutionState`、`MovementHost`、`MoveGeometry`、`PathMove`/`PathMoveType`/`PathMoveClassifier`、`MovementLookahead`（成本前瞻/可行性）、`SprintPlanner`、`FallOverride`。
- `path/planning/**`：`NextSegmentPlanner`（后台下一段预规划、目标稳定/缓存覆盖/玩家节点校验、拼接与失败退避，开关常量 `ENABLED` 等）。
- `PathController` 从 3149 行降到约 1673 行，只保留公共 API/Process/搜索规划/预规划/委托执行。
- Goal 家族补齐：`GoalInverted`、`GoalGetToBlock`、`GoalRunAway`、`GoalStrictDirection`、`GoalTwoBlocks`、`GoalAxis`。

已验证：`gradlew build --offline` 成功；模块页“自动探索”可启动区域探索并生成路径（任务显示区域探索进度）；GOTO 使用 `CachedPathWorldView` + `CalculationContext` 成功提交异步搜索（日志 `[PathAsync] cache view submitted ... startDownWalk=true ...`）；持久化缓存文件生成；无运行时异常。`NextSegmentPlanner` 预规划/拼接、SprintPlanner 新增衔接、FallOverride、水桶下落/岩浆等边界场景尚未完整实机验证。

### 5.2 跑酷/搭方块偏好权重与执行稳定性（2026-12-17）

- 新增 `path/cost/MovementWeights`：`parkourWeight`、`placeWeight`、`parkourPlaceWeight` 均为 0–10（0 禁用，10 最高，数字越大越倾向使用）。
  - 默认：跑酷 4、搭方块 4、跑酷落点 0（关闭）；旧配置（`configVersion < 4`）自动迁移并将跑酷落点放置关闭，保存为 `configVersion=4`。
  - 白紫设置页“数值参数”中可调；`autobridge_pathing.properties` 保存 `parkourWeight` / `placeWeight` / `parkourPlaceWeight`。
- 搜索端：按权重叠加额外代价；三格空档（落点中心距离 `dist=4`、中间空 3 格）仅当 `parkourWeight >= 8` 时允许生成，并叠加额外风险代价。
- 执行端：
  - 跑酷先于普通支撑放置分派；落点无支撑且需要 `parkourPlace` 时不再进入普通放置分支（默认关闭时直接重算）。
  - `dist=3/4` 起跳要求实际疾跑水平速度，并改用贴边/越边起跳位置（修正原先距边缘 0.3 格就提前起跳的问题）；`parkourPlace` 仅在离地后尝试空中放置，不在起点蹲放。
  - 普通支撑放置新增原版 `ItemPlacementContext` 校验；当前站位无可见面时寻找附近安全地面站位再瞄准，避免朝脚底/坑内重复空放。
  - 新增 `path/planning/MoveRiskMemory`：跑酷坠落/速度不足/超时/振荡、放置失败写入短期（30s）失败记忆；搜索对失败边/放置点加高额代价或禁用，避免重复选同一条不可行路径。
- 已验证：构建成功；客户端启动加载权重配置成功；白紫设置页显示三项权重且可滚动；简单 GOTO 导航正常到达。实机三格跑酷、平地坑填放、跑酷落点等原始问题场景尚需进一步复测。
- 修复放置找角度循环：`ExecutionState.placementRelocating` 在放置移到安全站位/贴边时阻止 `snapToValidSegment` 把路径索引回退、阻止偏离判定误触发；直到节点真正推进或重算才清除。此前 `(-711,77,-196)` 落点缺支撑时会反复“前进到节点 13 → 移开找放置角度 → 被回退到 12”。
- 修复跑酷边缘坠落：移除进入起点列时 `behindSrc` 回头/取消疾跑逻辑（保留整格助跑并持续疾跑）；`dist>=3` 起跳沿向改为边缘 (0.45，并用固定起点中心计算避免跨过方块边界后边缘判定回绕)，到边缘时即使速度/对正未满足也强制起跳兜底；`stopExecutionActions` 会清空 `InputArbiter` 移动输入（修复重算期间继续推着走出边缘）；搜索端要求 `dist>=3` 跑酷前一步为同方向平层助跑。
- 修复水域路径循环：`advanceAlongPath` 水中节点到达判定要求水平列与脚所在格 Y 同时匹配（不再在水面误判已到水底节点或跳过正下方 1 格节点）；`holdWaterlinePitch` 对水下目标按目标高度下潜而不是强拉回水面；`atGoal` 允许水中目标在游泳状态到达；站在水底/水下台阶时退出泳姿按普通前进+起跳跨上台阶，离地后恢复泳姿。
- 复杂水域补充修复：`PathSearch` 禁止水中挖实心方块但新增纯水格竖直下潜/上浮移动（`7b`），且水中不生成斜向移动（避免海带/石壁格角卡住）；`PathExecutor` 游泳控高水下目标保持 `y+0.65` 并加垂直死区、窄水道贴墙时用“前进+沿路径线横向归位”混合校正、竖直游泳补前进分量。
- 最终实机验证（2026-12-17，`world_natural` 复杂自然地形，非超平坦）：同一最终构建连续 10 个不同目标点长路线全部到达，路线约 170 格、161–246 个路径点，覆盖陆地、山林、海洋、水下、涉水/游泳、竖直下潜上浮及部分路径重算；10/10 通过（另 1 次自动选点误选封闭洞穴不可达点已由测试选点器修正）。测试客户端保持运行。
- 洞穴低入口修复：向下 1 格进入洞穴时，执行器原先只检查目标脚/头格，未处理目标列 `y+2`（玩家从更高地板跨入时头部高度）被实心方块挡住的情况，导致原地卡在 2/31。新增 `findEntryHeadroomBlocked`：遇到这种低入口先挖开 `target.up(2)`，不可挖则重算。已用同一洞穴目标 `(-1022,2,1479)` 复测：从卡住的 2/31 推进到 27/31 并成功到达 `y=2`。

---

## 6. 后续开发注意

- 区域探索已实现基础流程（`ExploreProcess` + `WorldCacheService`），后续可继续增强候选批量/失败策略/方向偏移；新功能仍应优先加在 AutoBridge 模块，不要塞进 vendor 地图 UI。
- 路径模块修改遵循依赖方向：`process` → `PathController` → `planning`/`movement` → `world`/`cost`；`PathSearch` 是共享搜索核心。Baritone 克隆仅作 1.21.1 参考，不要直接依赖它编译。
- 继续收口反向依赖：当前 `cn.net.rms.confluxmap.mc.input.KeybindActionHandler` 引用 `PathingConfig.showMinimap`；`ConfluxScreen` 实现 AutoBridge 的 `OwnScreen`；`FullscreenMapScreen`/`AutoBridgeMapOverlay` 直接引用 AutoBridge 的 path/config/action 类。
- 地图资源目录 `assets/confluxmap` 中仍有已删功能的遗留图标文件；内部包名/配置路径保留，按用户要求后续再决定是否迁移。
- vendor 仍保留预测/结构/群系搜索/战利品/传送门相关底层依赖及少量兼容类（见上），不要在没有验证的情况下删除。
- `THIRD_PARTY_NOTICES.md` 与 GPL-3.0 许可约束仍适用；`conflux-map-0.1.20.zip` / 解压参考目录不要打进发布 jar。
