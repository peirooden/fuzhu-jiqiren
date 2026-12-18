# AutoBridge Special 接口文档

适用版本：Minecraft 1.21.1 / Fabric，mod id `autobridge_special`。  
本文档覆盖三层接口：

1. **控制桥 HTTP / MCP 接口**：供外部 AI、脚本、MCP 客户端调用游戏内功能。
2. **Java 公共 API**：供模组内其他模块或扩展代码调用寻路、自由相机、地图、缓存等能力。
3. **配置与快捷键**：用户可见的设置项及其语义。

> 约定：游戏内坐标均为 Minecraft 方块坐标 `(x, y, z)`，`y` 为脚部方块 Y；角度单位为度。
> 水平朝向 `yaw`：`0` 朝南(+Z)，顺时针增大，`90` 朝西(-X)，`-90` 朝东(+X)，`±180` 朝北(-Z)。
> 俯仰 `pitch`：正数向下看，负数向上看，范围 `[-90, 90]`。

---

## 1. 控制桥 HTTP / MCP 接口

### 1.1 启动、发现与鉴权

- 默认监听：`127.0.0.1:25601`（只监听本机回环）。端口被占用时从配置端口起连续尝试 10 个端口（默认 `25601..25610`；`port` 可配 `1024..65535`，越界或非法值忽略）。
- 配置文件：`run/config/autobridge_ai.properties`（`enabled=true/false`、`port=25601`）；面板“设置 → 自动搭路 → AI 控制桥”开关会调用 `ControlBridge.applyConfig()` 立即启停。
- 发现文件：`%USERPROFILE%\.autobridge\bridge.json`，内容示例：

```json
{
  "url": "http://127.0.0.1:25601",
  "token": "<48 位十六进制 token>",
  "port": 25601,
  "player": "Player496"
}
```

- 可用环境变量 `AUTOBRIDGE_DISCOVERY` 覆盖发现文件路径。
- 所有 HTTP 请求都需要请求头：`Authorization: Bearer <token>`。
- 客户端关闭时桥会停止并删除发现文件（`CLIENT_STOPPING`）；仅退出世界/断开连接不会停桥。发现文件在 `start()`（启动客户端或面板重启桥）时写一次，`player` 为当时玩家名（主菜单启动时为空字符串），进入/切换世界不会刷新。

### 1.2 HTTP 端点

#### `POST /call`

请求体：

```json
{
  "name": "工具名",
  "arguments": { }
}
```

成功响应（HTTP 200）：

```json
{
  "ok": true,
  "result": { }
}
```

工具执行失败（HTTP 200，`ok=false`，`error` 通常为中文错误说明；401 的 `error` 为英文 `unauthorized`）：

```json
{
  "ok": false,
  "error": "当前打开了界面：..."
}
```

其他 HTTP 状态：

| 状态 | 场景 |
| --- | --- |
| `400` | 请求体不是 JSON 对象、缺少字符串字段 `name` |
| `401` | 缺少/错误 `Authorization: Bearer` token |
| `405` | 非 POST 请求 |
| `500` | 控制桥内部异常 |

- 工具调用会投递到客户端主线程执行，等待上限 **8 秒**（`TIMEOUT_SECONDS=8`）；超时返回 HTTP 200、`ok=false`、`等待游戏主线程超时…`。注意：超时只放弃等待，**不会撤回**已投递到主线程的排队任务，游戏恢复后该工具仍可能执行（例如延迟生效的 `set_movement`、`send_chat`）。MCP 的 `AUTOBRIDGE_TIMEOUT`（默认 15 秒）是另一层 HTTP 客户端超时，通常先收到桥的 8 秒失败结果。
- 只读工具（在暂停/自由相机/非模组界面期间仍可用）：`get_state`、`get_inventory`、`get_nearby_entities`、`navigation_status`、`find_standable`、`screenshot`；停止类工具 `stop_movement`、`stop_navigation`、`stop_all`、`close_panel` 也免检。其余非只读工具在以下情况会被拒绝：
  - 控制桥已暂停（游戏内按 `K` 切换）；`K` 仅在桥运行、玩家/世界存在且没有打开任何界面时响应。**暂停会用 `PathController.stop("AI 控制已暂停")` 结束并清空当前寻路/跟随/探索任务**（连同直接移动意图），恢复后不会续跑旧任务；面板标题栏的暂停/继续才走 `setPaused/togglePaused`，可原位恢复。
  - 当前处于自由相机选点状态（按 `F4` 关闭）；注意 `open_panel` 也在被拒之列，虽然其代码先 `FreeCamera.exit`，实际到不了该分支——须先按 `F4`、右键、`stop_all` 或键盘 `M` 退出。
  - 当前打开了非模组自带界面（如箱子、死亡界面、原版设置）。`ui_click` / `ui_scroll` / `ui_drag` 只能操作当前打开的模组自带界面或控制面板/全屏地图界面（`OwnScreen`）；没有打开任何界面时这三个工具报“当前没有打开的界面”。

#### `GET /status`

需要 Bearer token。响应：

```json
{
  "ok": true,
  "running": true,
  "paused": false,
  "url": "http://127.0.0.1:25601"
}
```

#### MCP stdio 桥

`mcp-server/autobridge_mcp.py` 通过 stdio 暴露与 HTTP `/call` 相同的 22 个工具：

- 协议：JSON-RPC 2.0（`initialize`、`notifications/initialized`、`ping`、`tools/list`、`tools/call`）。
- 环境变量：`AUTOBRIDGE_URL`、`AUTOBRIDGE_TOKEN`（**两者同时非空**才完全绕过发现文件；只设其一时缺失字段仍从发现文件补齐，文件不存在会报错）、`AUTOBRIDGE_DISCOVERY`、`AUTOBRIDGE_TIMEOUT`（默认 15 秒，非法/非有限/≤0 回退默认值）。
- 只有 Python 标准库，Python 3.9+。详见 `mcp-server/README.md`。

### 1.3 工具一览

共 22 个工具。所有参数均为 JSON 对象；未列出的字段会被忽略。

- `arguments` 缺失或不是 JSON 对象时按空对象 `{}` 处理；参数类型错误（如字符串传给数字参数）由工具层抛中文错误，返回 HTTP 200、`ok=false`。HTTP 400 只用于请求体非 JSON、非对象或缺字符串 `name`；未知工具是 HTTP 200、`ok=false`、`未知工具：<name>`。
- 部分数值范围是**夹取而非报错**：`get_nearby_entities` 的 `radius`/`limit`、`jump.ticks`、`ui_drag.steps`；`open_panel.page` 越界归 0；`ui_click`/`ui_scroll` 的 `nx`/`ny`/`amount` 与 `minimap_action.button` 在 HTTP 层不校验也不夹取（MCP schema 只是声明范围，不强制），`minimap_action` 对 0–6 之外的值静默无操作但回显原 `button`。

#### 状态与查询

| 工具 | 参数 | 返回 |
| --- | --- | --- |
| `get_state` | 无 | 完整状态快照，字段见 1.4 |
| `get_inventory` | 无 | `selected_slot`、`main_hand`、`off_hand`（`{item,count}`）、`slots[]`（`{slot,item,count}`），只列非空槽位 |
| `get_nearby_entities` | `radius`（number，默认 16，夹取到 1–64）、`limit`（int，默认 20，夹取到 1–100） | `radius`、`count`、`entities[{id,type,name,x,y,z,distance,alive,is_player}]`，按距离升序；以玩家为中心 ±`radius` 的**轴对齐立方体**检索（`distance` 为三维欧氏距离，可能大于 `radius`），`count` 是截断到 `limit` 后的返回条数 |
| `navigation_status` | 无 | 导航状态对象，字段见 1.5 |
| `find_standable` | `x`（必填）、`z`（必填）、`y_hint`（可选，默认玩家脚部 Y） | `{x,y,z}`；仅支持当前已加载区块，找不到抛错误 |

#### 视角与直接移动

| 工具 | 参数 | 返回 / 说明 |
| --- | --- | --- |
| `look` | `yaw`、`pitch`（必填，number） | `{yaw,pitch}`；`yaw` 经 `wrapDegrees` 归一到 `[-180,180)`、`pitch` 夹取 `[-90,90]`，返回归一后的值；只改视角，不影响寻路/移动意图；自动搭路接管中会拒绝 |
| `look_at` | `x`、`y`、`z`（必填，目标世界坐标） | `{yaw,pitch}`；按玩家眼睛高度计算 |
| `set_movement` | `forward`、`backward`、`left`、`right`、`jump`（bool，默认 false） | 返回当前直接移动状态；**会停止当前寻路**；意图持续到再次调用或 `stop_movement` |
| `stop_movement` | 无 | 返回直接移动状态；不清除寻路任务 |
| `jump` | `ticks`（int，默认 3，夹取到 1–20） | `{jump_ticks}`；按住跳跃键指定游戏刻后松开；已有剩余刻数时取较大值（不缩短）；不停止寻路；自动搭路接管中会拒绝 |

#### 寻路与跟随

| 工具 | 参数 | 返回 / 说明 |
| --- | --- | --- |
| `navigate_to` | `x`、`z`（必填，number），`y`（可选，number） | **立即**返回初始导航状态（`status:"准备前往"`、`partial:false`、`nodes_expanded:0`、`path_points:0`）+ `exact`、`adjusted:false`；搜索在后续 tick 才开始，部分路径的 `partial:true` 要用 `navigation_status` 轮询。省略 `y` 时自动在当前已加载区块的目标列寻找离玩家高度最近的可行走脚部格；**指定 `y` 时按精确目标 Y 前往，目标区块未加载也可以**（超出世界高度则报错；未加载期间先按 XZ 推进，目标区块进入搜索视图后才恢复精确 Y）。`x`/`z` 向下取整为方块列 |
| `follow_entity` | `entity_id`（必填，int） | 返回导航状态；用寻路持续跟随实体，目标丢失/死亡/消失时任务结束 |
| `stop_navigation` | 无 | 停止当前寻路并返回导航状态；不清除直接移动意图 |

> 远距离目标的推荐做法：始终传 `x`、`y`、`z` 三个精确坐标（例如地图右键/自由相机选点得到的目标）。  
> 若只传 `x`、`z` 且目标区块尚未加载，因离线区块无法解析可站立面，会返回 `目标列没有可站立的位置（x=…, z=…）`；`find_standable` 找不到时文案是 `该列没有可站立的位置（…）`。

#### 聊天、面板、截图、UI 操作

| 工具 | 参数 | 返回 / 说明 |
| --- | --- | --- |
| `send_chat` | `message`（必填，字符串，`length()` 1–256；以 `/` 开头作为命令执行） | `{sent}`（回显原字符串，不是布尔）；纯空白字符串可通过（只拒绝空串与超长） |
| `stop_all` | 无 | 停止直接移动、寻路、自动搭路并退出自由相机 | `{stopped:true,control_paused}` |
| `open_panel` | `page`（int，默认 0；`0=寻路`、`1=实体追踪`、`2=自由相机`、`3=功能模块`、`4=设置`、`5=Conflux 全屏地图`；越界归 0） | `{opened,page}`；`page=5` 走 `ConfluxMapIntegration.openMap()`，若地图入口（`PathingConfig.showMinimap`，设置页“地图入口（M）”）已关闭或地图服务未就绪则报错；代码先退出自由相机，但该工具本身在自由相机期间会被门禁拒绝（见 1.2） |
| `close_panel` | 无 | `{closed:true}`；在没有界面时也返回成功；当前无论是模组界面还是原版界面（箱子/原版设置）都用 `client.setScreen(null)` 直接关闭；对 Conflux 地图不调 `close()`/淡出，`removed()` 会清 `embeddedBlur`，但不经过 `close() → releaseMapView`，可能跳过缩放记忆、瓦片/预测视口清理与结构标记 flush（已知代码缺口） |
| `screenshot` | `name`（字符串，可选，默认 `ui`） | `{file}`：保存到游戏目录 `screenshots/ai_<name>.png` 的绝对路径；`name` 中 `[a-zA-Z0-9_.-]` 之外字符替换为 `_`，已含 `.png` 不再重复追加；文件异步落盘，返回时可能尚未写完（实测约 30 ms 后） |
| `ui_click` | `nx`、`ny`（必填，界面相对坐标 0–1），`button`（int，0 左键 / 1 右键，默认 0） | `{handled,x,y}`；同时调用 `mouseClicked` 与 `mouseReleased`，用于打开右键菜单/按钮；HTTP 层不校验 `nx/ny/button` 范围；暂停、自由相机或当前为非模组界面时被拒（见 1.2） |
| `ui_scroll` | `nx`、`ny`（必填，0–1），`amount`（number，默认 1.0，正数向上/放大） | `{handled}`；HTTP 层不校验/不夹取 `nx/ny/amount`；同样的界面/暂停门禁 |
| `ui_drag` | `nx1`、`ny1`、`nx2`、`ny2`（必填，0–1），`steps`（int，默认 8，夹取到 1–60） | `{dragged:true,minimap}`；逐点调用 `mouseDragged(mx,my,0,0.0,0.0)`，**传给屏幕的 delta 恒为 0**，而全屏地图平移依赖 delta——返回 `dragged:true` 不代表地图实际移动（已知代码缺口：地图拖动无效） |
| `minimap_action` | `button`（int，默认 0，有效 0–6：`0` 回中玩家、`1` 地形/群系显示模式、`2` 区块网格、`3` 缩放步进、`4` 实体雷达、`5` 路径叠加、`6` 性能统计叠加） | `{button,minimap}`；越界值静默无操作并回显原值。`button=3` 总是优先放大（`scale/1.26`），到缩放下限 `0.125` 后在 `0.125`/`0.158` 间振荡，不能靠它循环回放大视野（见 `API_TEST_REPORT.md` 三-3）；同样的界面/暂停门禁 |

### 1.4 `get_state` 返回结构

```json
{
  "control_running": true,
  "control_paused": false,
  "control_url": "http://127.0.0.1:25601",
  "player": {
    "name": "Player496",
    "x": -1232.93, "y": 71.0, "z": 1928.15,
    "block_x": -1233, "block_y": 71, "block_z": 1928,
    "yaw": 9.4, "pitch": -0.1,
    "health": 20.0, "max_health": 20.0, "food": 20,
    "on_ground": true, "sneaking": false, "sprinting": false,
    "dimension": "minecraft:overworld",
    "main_hand": "minecraft:diamond_pickaxe", "off_hand": "minecraft:air",
    "velocity": { "x": 0.0, "y": -0.078, "z": 0.0 }
  },
  "screen": { "open": false, "title": "" },
  "navigation": { },
  "minimap": {
    "tiles": 15, "samples": 329, "avgSampleUs": 0.0, "maxSampleUs": 0.0,
    "composes": 0, "lastComposeUs": 0.0, "entities": 40, "zoom": "2.000",
    "uiActive": false, "texInit": true, "mapRenderUs": 1901.2,
    "composePending": false, "fps": 246
  },
  "direct_movement": {
    "forward": false, "backward": false, "left": false, "right": false,
    "jump": false, "jump_ticks_remaining": 0
  },
  "auto_bridge": { "bridging": false, "state": "待机", "confirmed_places": 0 },
  "free_camera": {
    "active": false
  }
}
```

`free_camera.active=true` 时额外包含：

```json
{
  "active": true,
  "x": 180.0, "y": 99.0, "z": 77.0,
  "yaw": 0.0, "pitch": 0.0,
  "target": { "x": 180, "y": 99, "z": 77 }
}
```

- `free_camera.x/y/z` 是相机当前世界坐标（平滑插值后的渲染位置）。
- `free_camera.target` 是当前左键确认会使用的**绝对目标方块坐标**（相机坐标向下取整），不再向下扫描地面。
- `minimap` 的键名保持旧版小地图格式，但值来自 Conflux 引擎：`tiles` 是当前世界已加载区域数（`world.totalRegions()`，不是瓦片数）、`samples` 是捕获快照数、`entities` 是雷达快照实体数、`uiActive` 为全屏地图是否打开、`texInit` 为 Conflux 客户端是否存在、`zoom` 是格式化后的地图缩放（未开图时为 `"2.000"`）、`fps` 是客户端当前 FPS、`mapRenderUs` 是最近一次地图内容渲染耗时（微秒）、`composePending` 为是否有待上传瓦片；`avgSampleUs`、`maxSampleUs`、`composes`、`lastComposeUs` 目前保留键名并恒为 0。

### 1.5 导航状态对象

`navigation_status`、`navigate_to`、`follow_entity`、`stop_navigation` 以及 `get_state().navigation` 使用同一结构（`navigate_to` 刚返回时是初始快照：`status:"准备前往"`、`partial:false`、`nodes_expanded:0`、`path_points:0`）：

```json
{
  "busy": true,
  "task": "前往 (-1022, 2, 1479)",
  "status": "沿部分路径前进 · 节点 88",
  "following": false,
  "nodes_expanded": 88,
  "partial": true,
  "goal": { "x": -1022, "y": 2, "z": 1479 },
  "path_points": 49,
  "path_index": 22
}
```

- `busy`：是否有寻路/跟随/探索任务运行中。
- `task`：任务标签（前往坐标 / 跟随实体名 / 区域探索等）。
- `status`：当前状态或失败/结束原因（中文）。
- `following`：是否为跟随实体任务。
- `nodes_expanded`：最近一次搜索展开的 A* 节点数。
- `partial`：当前执行的是否为部分路径（长距离或触达搜索上限时，走到这一段终点后会继续计算下一段）。
- `goal`：当前目标 `{x,y,z}`（仅对 `GoalBlock`/`GoalNear` 返回；其他目标类型省略）。注意 `PathController` 内部的 `goal` 始终保持调用方传入的原始目标（不随搜索视图的 `GoalXZ` 简化或空中目标的“先走到列底”搜索目标改写）；跟随任务中它随实体移动每 tick 更新，`startFollowEntity` 默认生成半径为 `followRadius` 的 `GoalNear`。
- `path_points` / `path_index`：当前路径节点总数与已执行到的索引。

---

## 2. Java 公共 API

包根：`com.autobridge`。以下签名对应 `特殊版/1.21.1fabric/src/main/java`。

### 2.1 自由相机 `com.autobridge.core.FreeCamera`

自由相机选点（默认 `F4` 或控制台“自由相机”页）。相机与玩家实体分离，玩家输入被冻结、水平速度清零并保持可见。注意：**只保留竖直速度 `velocity.y`**，所以空中/水中进入后玩家仍会受重力或浮力影响下落/浮动，不是完全静止；站在地面时表现正常。

| 方法 | 说明 |
| --- | --- |
| `static boolean isActive()` | 是否处于自由相机状态 |
| `static boolean enter(MinecraftClient client, ClientPlayerEntity player)` | 进入自由相机：相机初始位置 = 玩家眼睛坐标，朝向沿用当前视角/视角分离自由视角；替换玩家输入为空输入、清除水平速度；切到第一人称 |
| `static void exit(MinecraftClient client)` | 退出自由相机，恢复玩家输入与之前的视角模式 |
| `static boolean confirmTarget(MinecraftClient client)` | 确认选点：目标为相机坐标向下取整的绝对方块坐标；退出自由相机并调用 `PathController.INSTANCE.startGoto(target)`；超出世界高度时失败并提示 |
| `static void cancel(MinecraftClient client)` | 取消选点并退出自由相机 |
| `static BlockPos getTargetPreview()` | 当前目标预览；等于 `new BlockPos(floor(x), floor(y), floor(z))`，仅超出世界高度时为 `null` |
| `static double getInterpolatedX/Y/Z(float tickDelta)` | 相机位置（渲染插值） |
| `static float getYaw()` / `getPitch()` | 相机/自由视角朝向 |
| `static void addMouseDelta(double deltaX, double deltaY)` | 鼠标增量改道到相机视角（由 `MouseMixin` 调用） |
| `static void tick(MinecraftClient client)` | 每客户端 tick 入口：处理 F4 开关、移动、坐标预览（在 `AutoBridgeClient` 初始化时注册到 `START_CLIENT_TICK`） |

行为约定：

- **选点**：直接选取相机绝对坐标向下取整值，不扫描下方地面，也不要求目标区块已加载。例：相机位于 `(180.3, 99.7, 77.2)` 时目标为 `(180, 99, 77)`。
- **移动**：`WASD` 平移，玩家设置的 **跳跃键** 上升、**潜行键** 下降、**疾跑键** 加速（按住）；不限制最大距离，可穿过方块，也可进入未加载区块。垂直键读取当前绑定按键（支持鼠标侧键），且不受“切换潜行”影响。
- **身体渲染**：`CameraMixin` 在自由相机激活时把渲染相机的 `thirdPerson` 标记为 `true`，使 `WorldRenderer` 不跳过本地玩家模型；退出后由原版下次 `Camera.update` 按实际视角重设。另外 `HeldItemRendererMixin` 在自由相机激活时取消第一人称手部/手持物品渲染（`ci.cancel()`），画面不显示自己的手。
- **输入隔离**：激活期间玩家输入被替换为空 `Input`，`PathController` 会停止当前寻路任务；模组界面打开/关闭时自动退出。

### 2.2 寻路控制器 `com.autobridge.path.PathController`

单例：`PathController.INSTANCE`。负责 GOTO / FOLLOW / EXPLORE 任务、搜索、路径执行、部分路径拼接与重算。

#### 任务控制

| 方法 | 参数 | 返回 / 说明 |
| --- | --- | --- |
| `boolean startGoto(BlockPos target)` | 目标脚部方块坐标，可为未加载区块 | 开始“前往”任务；成功后 `isBusy()==true`。会自动重置旧任务；搭路接管中/无玩家世界/目标为空时返回 `false` |
| `boolean startFollowEntity(Entity entity)` | 存活且在当前世界的实体（只排除自己，其他玩家实体也可被跟随） | 开始跟随任务 |
| `boolean startExplore(int centerX, int centerZ)` / `startExplore(BlockPos center)` | 探索中心 | 开始区域探索任务 |
| `void stop(String reason)` | 结束原因 | 停止任务、清空路径并释放输入 |
| `void setPaused(boolean value)` / `boolean togglePaused()` | 暂停状态 | 暂停/恢复当前任务（释放移动与跳跃输入） |
| `void tickStart(MinecraftClient client)` | — | 每 tick 入口（已注册到 `START_CLIENT_TICK`） |

#### 状态查询

| 方法 | 说明 |
| --- | --- |
| `boolean isBusy()` | 是否有任务运行 |
| `String getStatusText()` / `String getTaskLabel()` | 状态文本 / 任务标签 |
| `List<BlockPos> getCurrentPath()` / `int getPathIndex()` | 当前路径（绝对方块坐标列表）与执行索引 |
| `Goal getCurrentGoal()` | 当前目标对象 |
| `int getNodesExpanded()` | 最近一次/当前搜索展开节点数 |
| `boolean isFollowing()` / `isExploring()` | 任务类型判断 |
| `boolean isPartialPath()` | 当前路径是否为部分路径 |
| `boolean isForcedJump()` / `isPaused()` / `int getFollowTargetId()` | 执行/暂停/跟随状态 |

#### 长距离寻路约定（`startGoto`）

1. `startGoto` 接受任意 `BlockPos`，不要求目标区块已加载，也没有距离上限。
2. 搜索前，若目标是 `GoalBlock` 或 `GoalNear` 且目标所在区块不在本次搜索所用的世界视图（`CachedPathWorldView` 或 `ClientPathWorldView`）中，目标会被简化成 `GoalXZ(target.x, target.z)`（等价 Baritone 的 `simplifyUnloadedYCoord`）。`CachedPathWorldView.isChunkLoaded` 只表示“缓存里有该区块”，所以对缓存来说“未加载”指未缓存；磁盘恢复的 `.pcz` 区块也被视为可用（见第 6 条与 §5）。
3. `PathSearch` 取出最低代价节点时检查它四个水平邻接列是否未加载/未缓存；只要邻接未加载列就计入边界节点，**累计第 16 个**边界节点时（计数在命中后先自增再比较，该节点不再展开、不计入 `nodesExpanded`）以“到达未加载区块边界”调用收尾逻辑。计数从搜索开始累计，不区分是否朝远目标推进，因此**靠近视图边缘的本地目标也可能被提前截断为部分路径**并反复重算；该 16 个节点是出堆节点数，不是展开节点数。
4. 执行器走完该部分路径后，`PathController` 以玩家新位置继续搜索/预规划下一段；玩家前进会加载并捕获新区块，直到目标区块进入视图。
5. 目标区块加载后恢复原始精确 3D 目标（`GoalBlock`/`GoalNear`），最后一直接近到目标 `(x,y,z)`。
6. 搜索使用 `CachedPathWorldView`（`WorldCacheService`，LRU 默认 256 区块 / 48 MB）或 `ClientPathWorldView`（实时已加载区块）；目标本身不要求被缓存覆盖。缓存视图包含缓存里**所有已捕获或从磁盘恢复的区块**，即使客户端当前并未加载该区块（甚至可能是过期切片）；如该区块已出 LRU 则需重新捕获后才会再次可用。
7. **空中精确目标（连续垫脚上搭）**：当 `GoalBlock` 目标位于某列半空、该列底部能连续上搭到目标时，搜索阶段先把目标改为该列底部的可站立脚部方块；走到该列后 `PathController.tryStartDirectPillar` 直接生成垂直上搭路径，连续放方块升高到精确目标 Y（每步脚下可替换、脚/头净空可通行或可挖）。若中途受阻则退回常规 A* 搜索。

因此，地图/自由相机选中的远处目标（几百至数万格）可以自动导航，但需要角色实际沿路径逐段走过去。能参与碰撞寻路的不是任意新地图数据，而是 `WorldCacheService` 缓存中实际捕获过或从磁盘恢复的区块；实时地图磁盘缓存本身不会自动进入寻路缓存。

### 2.3 目标 `com.autobridge.path.Goal`

```java
public interface Goal {
    boolean isInGoal(int x, int y, int z);
    double heuristic(int x, int y, int z);
    default boolean isInGoal(BlockPos pos) { ... }
    default double heuristic(BlockPos pos) { ... }
    default double heuristic() { return 0; }
}
```

内置实现：

| 实现 | 语义 |
| --- | --- |
| `GoalBlock(x,y,z)` | 精确到达该方块坐标 |
| `GoalNear(x,y,z,radius)` | 目标点 3D 欧氏半径内任意位置 |
| `GoalXZ(x,z)` | 只要求 X/Z 到达目标列，任意 Y |
| `GoalYLevel(y)` | 到达指定高度层 |
| `GoalComposite` | 多个 Goal 的逻辑合并 |
| `GoalInverted` | 反向目标（远离）；`isInGoal` 恒 `false`，`heuristic` 返回 `-origin.heuristic`，而 `PathNode` 会把负启发式夹到 `0`，当前 A* 中方向性退化为零启发式/Dijkstra；单独使用永远不会自然到达，通常需配合 `GoalComposite` 等 |
| `GoalGetToBlock` | 到达/贴近目标方块 |
| `GoalRunAway` | 远离指定点/区域；按水平 X/Z 距离判定（`>= distance`，可要求 `maintainY`），`heuristic` 取到各点的负最小 `GoalXZ` 距离（可能为负，当前 A* 中同样被夹到 0，方向性被削弱） |
| `GoalStrictDirection` | 严格方向目标；构造可带 `maxDistance` 终点模式（推荐：沿方向前进 `maxDistance` 格且横向/竖直偏差为 0）；无终点模式 `isInGoal` 恒 `false`，其“前进奖励”为负后被夹到 0，实际只剩偏离轴线的正惩罚，几乎不会产生可用长通道，仅作轴线约束 |
| `GoalTwoBlocks` | 目标方块所在格**及其正下方一格**（`y` 或 `y-1`，不含上方 `y+1`） |
| `GoalAxis` | 沿轴方向目标 |

### 2.4 世界视图与搜索

#### `com.autobridge.path.PathWorldView`

只读世界视图，供 A* 使用（接口的 `default` 实现是保守兜底：`getBreakCost` 默认返回正的 `BREAK_BLOCK_COST + BREAK_ADDITIONAL_PENALTY`，不是 `-1`；“返回 `-1` 表示不可破坏”由 `ClientPathWorldView`/`PathSnapshotWorldView`/`CachedPathWorldView` 各自按格返回）：

```java
boolean isPassable(int x, int y, int z);
boolean isWalkableOn(int x, int y, int z);
default boolean isBreakable(int x, int y, int z);
default boolean isFullyPassable(int x, int y, int z);
default boolean isReplaceable(int x, int y, int z);
default double getBreakCost(int x, int y, int z); // 返回 -1 表示不可破坏
default boolean isWater(int x, int y, int z);
default boolean isClimbable(int x, int y, int z);
default boolean isWaterSurface(int x, int y, int z);
default boolean isSoulSand(int x, int y, int z);
default boolean isMagmaBlock(int x, int y, int z);
boolean isChunkLoaded(int chunkX, int chunkZ);
int getBottomY();
int getHeight();
```

实现：

- `ClientPathWorldView`：实时读取 `ClientWorld`（仅已加载区块），主线程使用。
- `CachedPathWorldView`：由 `WorldCacheService` 的 `PathChunkData` 快照构造，不可变、线程安全，可交给后台搜索线程。
- `PathSnapshotWorldView`：主线程一次性捕获的矩形区域快照，用于异步搜索回退路径。

#### `com.autobridge.path.PathSearch`

A* 搜索，可手动 `step(deadlineNanos)` 分片推进或交给 `AsyncPathSearch`。关键构造参数：

- `world`：`PathWorldView`
- `start`、`goal`
- `maxNodes`（`PathingConfig.maxSearchNodes`，默认 30000）
- `maxFallHeight`
- 各类移动开关（对角、放置、破坏、向下挖、跑酷、跑酷上跳、疾跑、攀爬、斜向上下、游泳）
- 可选 `PathFavoring`（偏好上一路径）与 `CalculationContext`（冻结玩家/库存/工具/权重上下文）

`Result` 主要字段：`public final` 的 `success`、`partial`、`positions`、`nodesExpanded`、`reason`；`cumulativeCosts` 是私有字段，通过 `getCumulativeCosts()`（返回副本）、`cumulativeCostAt(i)`、`moveCostAt(i)`、`totalCost()`、`hasCosts()` 访问（供执行器前瞻校验）。

部分路径行为：

- 开放集耗尽 / 节点上限 / 8 秒总超时（`TOTAL_TIMEOUT_NANOS`，从构造起算）/ 到达未加载区块边界时，若存在距起点 > 5 格的候选节点（`startDistanceSq > PARTIAL_MIN_DISTANCE_SQ(25)`），将返回 `success=true, partial=true`；否则 `success=false`。节点上限判断为 `nodesExpanded > maxNodes` 后才收尾，因此最多可展开 `maxNodes + 1` 个节点。
- 部分路径终点由多系数 `h + g/coefficient`（系数 `{1.5,2,2.5,3,4,5,10}`）与上一路径偏好共同选出；另外还跟踪 `f=g+h` 最小的“尽力而为”节点（`bestEffortNode`，也要求距起点 > 5 格），当多系数候选与上一路径回溯都没有时作为最后兜底。

#### `com.autobridge.path.AsyncPathSearch`

每个实例一条单槽后台搜索线程（`PathController` 的主搜索与 `NextSegmentPlanner` 的预规划各用一条），封装 `submit(PathSearch)` / `cancel()` / `getState()` / `getProgress()` / `getCompletion()`。工作线程只允许访问不可变 `PathWorldView` 和 `PathSearch`，禁止访问 `ClientWorld` / 玩家 / 渲染状态。

#### `com.autobridge.path.world.WorldCacheService`

单例：`WorldCacheService.getInstance()`。负责捕获已加载区块的寻路分类数据并持久化。

常用方法：

| 方法 | 说明 |
| --- | --- |
| `void tickCapture(ClientWorld world, ClientPlayerEntity player)` | 每 tick 预算捕获玩家附近已加载区块（默认最多 2 区块 / 1.5 ms，半径 2 区块） |
| `int captureAround(ClientWorld, ClientPlayerEntity, int radiusChunks, long budgetNanos, int maxChunks, boolean allowOpenDoors, boolean captureBreakability)` | 手动捕获，返回本次打包区块数 |
| `CachedPathWorldView viewForSearch(ClientPlayerEntity, ClientWorld, boolean allowOpenDoors)` | 补齐附近捕获后生成不可变缓存视图 |
| `SearchInputs captureForSearch(ClientPlayerEntity, ClientWorld, boolean allowOpenDoors)` | 一次取得 `CachedPathWorldView view` + `CalculationContext context` |
| `boolean isChunkExplored(int chunkX, int chunkZ)` / `void markExplored(int chunkX, int chunkZ)` | 探索状态查询/标记 |
| `void invalidateChunk(int chunkX, int chunkZ)` / `void markBlockChanged(int blockX, int blockY, int blockZ)` | 方块变化后使缓存失效 |
| `void beginSession(ClientWorld world, String sessionId)` / `resetSession()` / `clearCache()` | 会话管理与清空；自动会话键为维度 id，也可 `setExplicitSessionId(sessionId)` 指定（`sessionId|维度`） |
| `boolean saveNow()` / `void saveAsync()` / `boolean loadSessionFromDisk()` | 持久化：`config/autobridge_path_cache/<清理后的session>-<hash>.pcz`（session 非法字符替换为 `_`，hash 为 `Integer.toHexString(key.hashCode())`），gzip；`saveAsync` 当前缓存为空时不写；加载时丢弃高度或打包选项（开门/可破坏）不匹配的区块，读入受 64 MB 压缩文件大小上限与 4096 条记录上限约束，再经 LRU 裁到预算 |
| `void setCaptureEnabled(boolean)` / `setCaptureRadiusChunks(int)` / `setCaptureBudgetNanos(long)` / `setMaxChunksPerTick(int)` / `setViewCapture(int,long,int)` / `setCacheBudget(int,long)` | 性能参数调节 |

默认预算常量：`DEFAULT_MAX_CHUNKS_PER_TICK=2`、`DEFAULT_CAPTURE_BUDGET_NANOS=1.5ms`、`DEFAULT_VIEW_CAPTURE_BUDGET_NANOS=6ms`、`DEFAULT_VIEW_MAX_CHUNKS=8`、自动保存间隔 `180s`、持久化文件读取上限 `64 MB`、读取记录上限 `MAX_CHUNKS_READ=4096`（读入后经 LRU 裁到预算）。内存缓存 `PathChunkCache` 默认 `256` 区块 / `48 MB` LRU。首次缓存非空时（上线后首次 `tickCapture`）`lastSaveMillis=0` 会立即触发一次异步保存，之后每 180s；关服/断线 `shutdown()` 时同步保存。内存字节数是 `PathChunkData` 的大小估算（`64` 字节 + 每个非空段 `4096+16` 字节），不是 JVM 实测堆占用。

### 2.5 代价上下文与权重

- `com.autobridge.path.cost.CalculationContext`：搜索开始时冻结的玩家/库存/工具/配置上下文；`CalculationContext.capture(world, player)` 构造。
- `com.autobridge.path.cost.PathingOptions`：冻结的开关/权重快照，由 `PathingOptions.fromConfig()` 从 `PathingConfig` 读取。注意：`defaults()` 是离线/测试兜底，其注释声称与当前配置默认一致，但实参里 `allowParkourPlace=true`（配置默认 `false`），并且 `MovementWeights.defaults()` 的 `parkourPlace=0`，所以实际仍不启用跑酷落点放置；运行时 `capture()` 走 `fromConfig()`，不受影响。
- `com.autobridge.path.cost.MovementWeights`：权重逻辑（由 `PathingConfig` 驱动）。`record` 组件名是 `parkour / placeBlock / parkourPlace`（构造时夹到 `0..10`），分别来自 `PathingConfig.parkourWeight / placeWeight / parkourPlaceWeight`，默认 `(4, 4, 0)`：
  - `parkourWeight`：`0` **硬禁用**跑酷；`1..10` 时额外代价 `(10 - w) * 1.5` tick（越高越倾向跑酷）；三格空档（落点列中心距离 `dist=4`）仅在 `>= 8` 时生成，并额外加固定风险代价 `8` tick（`parkourExtraCost(4)` 合计含风险）。
  - `placeWeight`：`0` **硬禁用**普通放置（放置、垫脚、立柱等）；`1..10` 时每次额外加 `(10 - w) * 4` tick。
  - `parkourPlaceWeight`：`0` 硬禁用（默认）；`1..10` 时跑酷落点放置额外代价 `(10 - w) * 6 + 12` tick。启用前置条件：搜索端要求 `allowParkourPlace && parkourPlaceWeight > 0 && placeWeight > 0`（冻结上下文允许 `allowParkourPlace/allowPlace` 且置放权重启用）且 `allowParkour && parkourWeight > 0`（上跳时还要求 `allowParkourAscend`）；执行端 `PathExecutor.parkourPlaceAllowed()` 还要求 `allowParkour && parkourWeight > 0 && allowPlace && placeWeight > 0 && allowParkourPlace && parkourPlaceWeight > 0`。即单说“仅需 allowParkourPlace 与权重 > 0”不完整。

### 2.6 地图适配层（`com.autobridge.map` / 内嵌 Conflux）

- `ConfluxMapIntegration`：`openMap()`、`markBlockChanged(World, BlockPos)`、`handleMapAction(int)`、`statsJson()`。旧 `openSettings()` 保留但为空实现，地图设置统一走白紫面板。
- `MapActionExecutor.INSTANCE`：地图右键菜单的实体动作：`startKill(Entity)`、`startShear(Entity)`、`startMilk(Entity)`、`cancel()`、`isActive()`、`label()`。
- 全屏地图右键“寻路到这里”（`FullscreenMapScreen.resolveStandableFeet`）：
  - 目标列所在区块已加载：从地图表面高度（`surfaceY + 1`，未知时退回 `player.getBlockY()`）向下最多 32 格（下限夹到 `bottomY + 1`）寻找可行走脚部格；若没找到再向上试 `startY + 1..startY + 3`；仍无则返回 `null`，提示“目标列没有可站立位置”且右键菜单该项禁用/不执行。
  - 目标列所在区块未加载：直接以 `startY`（地图表面高度已知时 `surfaceY + 1`，否则退回玩家脚部 Y）作为目标 `BlockPos` 调用 `startGoto`，由长距离分段寻路推进；不再报“目标列没有可站立位置”。
- `MapSettings` 是白紫设置页 ↔ `ConfluxConfig`/`PathingConfig` 的读写适配（地图入口、路径/统计叠加、显示模式、区块网格、雷达及玩家/敌对/被动/其他分类、结构标记、传送门总开关/图标/下界/末地折跃门）；`PathingConfig.showMinimap` 控制地图入口（`M` 与面板“地图”入口），面板中的“地图”导航项直接 `openMap()`，不是一个可渲染的 6 号设置页。

---

## 3. 配置项（`config/autobridge_pathing.properties`）

通过游戏内白紫设置页修改并自动保存（开关/数值步进即时写回并影响之后的读取；已冻结在 `CalculationContext` 或进行中的搜索不会刷新）。三项权重为 `0–10` 整数：`0` 硬禁用，`1–10` 是偏好（数值越大额外代价越低，`10` 最高）。其余数值从文件读取时**不做统一 clamp**，只在消费端各自限幅（见下文）；设置页控件范围：`maxFallHeight 0–10`、`maxFallHeightBucket 0–64`、`maxSearchNodes 1000–100000`（步长 5000）、`searchBudgetMs 0.5–10.0`、`followRadius 1.0–16.0`（步长 1）、`followReplanCooldownTicks 2–60`（步长 2）、`stuckTicks 10–200`（步长 5）。设置页没有独立的 `allowParkourPlace` 布尔开关：调整 `parkourPlaceWeight` 时会自动令 `allowParkourPlace = weight > 0`（所以 UI 无法做出“开关 true 但权重 0”）。

| 键 | 默认 | 说明 |
| --- | --- | --- |
| `configVersion` | `4` | 配置迁移版本：缺该键时额外强制 `allowParkourAscend=true`；`<4`（含非法/非数字，按 0 处理）时强制 `allowParkourPlace=false` 并把 `parkourWeight/placeWeight/parkourPlaceWeight` 重置为 `4/4/0`；`load()` 末尾无条件 `save()` 写回 `configVersion=4` |
| `allowDiagonal` / `allowDiagonalVertical` | `true` / `true` | 水平对角 / 斜向上下移动 |
| `allowPlace` / `allowBreak` / `allowDownward` | `true` / `true` / `true` | 放置 / 挖掘 / 向下挖。搜索层通过 `CalculationContext`/`PathingOptions` 统一门控；但执行器 `PathExecutor` 的头顶受阻、上台阶头顶受阻、低洞入口（目标 `y+2`）三条 `tickBreak` 分支只检查 `PathBlockRules.canBreak`，**不复查 `allowBreak`**；已存在路径/预规划/中途关闭时可能仍会挖。`allowPlace` 还要求快捷栏/副手有可放置方块且 `placeWeight>0` |
| `allowOpenDoors` / `allowClimb` / `allowSwimming` | `true` / `true` / `true` | 开门 / 攀爬 / 游泳。细则：`allowSwimming` 在搜索端实际要求 `allowSwimming && allowSprint && 玩家可疾跑`（`PathController` 用 `SprintPlanner.canSprint`：饥饿值 `>6` 或允许飞行；其后 `PathSearch` 构造还会与冻结上下文 `canSprint = allowSprint && 饥饿值>6` 取与，所以搜索时要求饥饿值 `>6`），`allowSprint=false` 或饥饿 `<=6` 时会间接禁用游泳路径与执行器游泳分派（执行器用 `SprintPlanner.canSprint`）；搜索端 `allowClimb` 门控攀爬边，但 `PathExecutor.executeClimb` 不复查该开关（已含攀爬步的路径/中途关闭仍会爬） |
| `allowParkour` / `allowParkourAscend` / `allowSprint` | `true` / `true` / `true` | 跑酷 / 上跳跑酷 / 疾跑；`allowSprint` 实际还受饥饿值 `>6`/允许飞行影响（执行器 `SprintPlanner.canSprint`）；玩家饥饿 `<=6` 时搜索通常不疾跑（`CalculationContext.canSprint = allowSprint && 饥饿值>6`） |
| `parkourWeight` | `4` | 跑酷权重；`dist=4` 需 `>=8` |
| `placeWeight` | `4` | 搭方块权重 |
| `allowParkourPlace` / `parkourPlaceWeight` | `false` / `0` | 跑酷落点放置开关与权重（默认关闭） |
| `maxFallHeight` / `maxFallHeightBucket` | `3` / `5` | 普通最大下落 / 水桶落地最大下落（格，读取后消费端把负值归 0）。注意：(a) `allowDiagonalVertical` 的斜向下降 1 格角**不受 `maxFallHeight` 限制**，`maxFallHeight=0` 时仍可能生成；(b) 水桶上限只在 A* 规划中放宽（需 `allowWaterBucketFall`、非下界、快捷栏/副手有水桶，规划代价为 `placeBucketCost()`，即普通放方块代价且不含跑酷落点额外风险），**`PathExecutor.executeFall` 没有任何放水桶/开水的执行逻辑**——默认设置下带水桶的玩家可能被规划 4–5 格（或按自定义上限更高）硬摔落。若依赖安全，请先关闭 `allowWaterBucketFall` 并保持 `maxFallHeightBucket<=maxFallHeight`，或等待执行层补齐 |
| `allowWaterBucketFall` / `allowWalkOnMagmaBlocks` | `true` / `false` | 落地水桶 / 岩浆块行走。`allowWaterBucketFall` 见上：**当前只参与搜索规划，执行层不落地水桶**。`allowWalkOnMagmaBlocks` 目前是**空开关**：`PathBlockRules.isHazardous/canWalkOn` 恒把岩浆块视为危险，`PathSearch`/`PathExecutor` 也没有消费 `CalculationContext.allowWalkOnMagmaBlocks()`，开/关行为不变（搜索与执行都仍拒绝踩岩浆块；`allowDiagonalVertical` 的斜向下降分支同样要求落点下方 `y-2` 可站立，因此也不踩） |
| `maxSearchNodes` | `30000` | 单次 A* 展开节点上限；搜索循环为 `nodesExpanded > maxNodes` 后收尾，实际最多可展开 `maxNodes+1` 个；消费端把 `<1` 视为 1 |
| `searchBudgetMs` | `2.0` | 主线程分片搜索每 tick 时间预算（异步线程使用 2 ms 片长） |
| `useAsyncSearch` | `true` | 后台异步搜索（同时控制 `NextSegmentPlanner` 预规划；失败时回退主线程同步分片） |
| `followRadius` / `followReplanCooldownTicks` / `stuckTicks` | `3.0` / `8` / `50` | 跟随距离（`GoalNear` 3D 欧氏半径；`<=0`/NaN 退化为精确 `GoalBlock`）/ 跟随重算冷却 / 卡住判定。`followReplanCooldownTicks` 目前**只在同步搜索新建时被赋值**（`useAsyncSearch=false` 或异步回退/跳过的分支），默认异步成功路径与预规划拼接不设置，所以默认 `useAsyncSearch=true` 时该冷却基本不生效（目标一动就重算）；有效下限 1。`stuckTicks` 判定为 `stuckTicks > max(10, 配置值)`（默认第 51 tick 触发），且只在普通移动/游泳/跑酷/攀爬/下落分支累计，挖掘/放置/开门期间不计 |

补充：properties 还包含 `showHud`、`showMinimap`、`minimapPath`、`minimapShowStats`（分别控制寻路 HUD、地图入口、路径叠加、统计叠加）与旧兼容键 `minimapBiomeMode/minimapChunkGrid/minimapRadar/minimapZoomIndex`（仅读写保留）；以及 `allowPlaceInFluidsSource`、`allowPlaceInFluidsFlow`（默认均 `true`，设置页“流体源放置/流动流体放置”）。最后两项在 `CalculationContext.costOfPlacingAt` 中有判断，但 A* 走 `costOfPlacingAt(world,…)` 时把水格一律当流动流体（`fluidSource=false`），所以源流体开关对寻路实际无作用、流动开关只影响被视图标为水的格，执行器也不复查这两项。`PathSearch` 本身不含 `PathingConfig` 引用，它只读构造时传入的开关与冻结的 `CalculationContext`；执行器与 `SprintPlanner` 则直接读当前静态 `PathingConfig`。

---

## 4. 快捷键与界面

| 功能 | 默认键 | 说明 |
| --- | --- | --- |
| 打开/关闭控制台面板 | `]`（Right Bracket） | 白紫面板：寻路 / 实体追踪 / 自由相机 / 功能模块 / 设置（侧栏还有第 6 项“地图”，点击直接 `openMap()` 而不是切页；`TAB` 循环 5 个可渲染页并跳过地图） |
| 前往准星目标 | `V` | 以准星命中方块的**相邻格**为目标开始寻路（`hit.getBlockPos().offset(hit.getSide())`，即命中面的外侧一格；不是所指方块本身） |
| 停止寻路 | `Z` | 停止当前寻路任务 |
| 自由相机选点 | `F4` | 开启后：`WASD` 平移，玩家设置的跳跃键上升、潜行键下降、疾跑键加速；左键确认自由相机当前绝对方块坐标并开始寻路；右键或 F4 取消/关闭 |
| 暂停/恢复 AI 控制 | `K` | 暂停控制桥的非只读工具；**暂停会用 `PathController.stop("AI 控制已暂停")` 结束并清空当前寻路任务并清直接移动意图，恢复只切回 `paused=false` 不续跑**；仅当桥运行且无界面时响应。面板标题栏的暂停/继续才走 `setPaused/togglePaused`（可原位恢复） |
| 跟随准星实体 | 未绑定 | 可在按键设置中自行绑定 |
| 全屏地图 | `M` | 打开 Conflux 全屏地图（关闭键 `Esc`/`M`；`R` 回中；受地图入口 `showMinimap` 开关控制；全屏地图打开时不暂停单人游戏） |

自由相机操作要点：

- 相机移动**没有 128 格距离限制**，也不会因为进入未加载区块而停住；未加载区域可能暂时只显示天空/虚空，但坐标与选点仍然有效。
- 相机下降只响应**玩家当前绑定的潜行键**（例如鼠标侧键）；额外按住 `Shift` 不再下降。上升同理使用当前绑定跳跃键。
- 选点显示在 HUD 与相机页预览中，目标是相机坐标向下取整的绝对坐标；例如相机在 `(180.3, 99.7, 77.2)` → 目标 `(180, 99, 77)`，不会自动改到下方地面。
- 自由相机激活期间玩家身体保持可见（渲染相机按第三人称实体绘制），但玩家输入被冻结，不能移动或交互。注意只清水平速度并保留竖直速度，空中/水中玩家仍可能下落/浮动；`PathController` 会停止当前寻路任务，自动搭路也会停止，退出后不恢复旧任务。
- 打开任何其他游戏界面会自动退出自由相机。

---

## 5. 已知边界与注意事项

1. **长距离寻路依赖“已捕获/已恢复”的缓存区块**：没有区块加载器；`CachedPathWorldView` 把缓存里有数据的区块都视为已加载（包括磁盘恢复但客户端当前未加载、甚至过期的切片），未缓存区块不参与碰撞判定。长路线通过“部分路径 + 边界收尾 + 走近后继续”实现，不是一次算完整条路线。边界收尾计数（16 个出堆边界节点）从搜索开始累计、不区分是否朝向远目标，因此靠缓存边缘的本地目标也可能被提前截成部分路径并反复重算。另：目标列在空中时，`PathController.effectiveSearchGoal` 可先把搜索目标改成该列底部地面脚部方块（先上搭/走到列底），到达后再 `tryStartDirectPillar` 垂直上搭到原目标；`goal` 状态仍返回原始目标。
2. **自由相机选点是绝对坐标**：如果相机停在空中或方块内部，选中的目标就是那个方块坐标；寻路会尝试靠近，但最终若该坐标不可站立/不可达，可能在接近后由寻路器判定失败。
3. **控制桥 `navigate_to` 不传 `y`** 时只能解析当前已加载区块的可站立面；远距离未加载目标请显式传入 `y`（或使用地图/自由相机选点）。`navigate_to` 返回的是刚启动时的初始导航状态（`partial:false`、`nodes_expanded:0`），要等后续 `navigation_status` 才能看到搜索进度/部分路径；传了 `y` 而未加载时先按 XZ 推进，目标区块进入搜索视图后才恢复精确 Y；`y` 超出世界高度会报 `目标高度超出世界范围`。
4. **控制桥限制**：单次工具调用最多等待 **8 秒**，超时返回 `ok=false` 但**任务不撤回**（游戏恢复后仍可能执行）。控制暂停（`K`）、自由相机激活或打开非模组界面时非只读工具会被拒绝；`K` 暂停会直接 `stop` 清空寻路任务，面板“暂停”按钮才是可恢复的 `setPaused`。`open_panel` 在自由相机期间也被拒（须先 F4/右键/`stop_all`/键盘 `M` 退出）。死亡界面/原版界面需先由玩家处理或使用外部输入。`ui_drag` 对全屏地图无效（传入 delta 恒为 0），`minimap_action.button=3` 到最缩小时在 0.125/0.158 间振荡。
5. **缓存容量**：`WorldCacheService` 默认仅保留最近 256 个区块（48 MB 估算上限），持久化只保存这 256 个区块；更早的缓存会被 LRU 淘汰。
6. **权重语义**：`0` 是**硬禁用**（`MovementWeights.parkourEnabled/placeEnabled/parkourPlaceEnabled` 为 false，搜索直接不生成对应移动，执行层也拒绝）；`1–10` 才是偏好（额外代价随权重线性降低）。`parkourPlaceWeight=0` 或 `allowParkourPlace=false` 时不会规划/执行跑酷空中放方块；启用还额外要求 `parkourWeight>0`、`placeWeight>0`、`allowParkour`、`allowPlace` 等前置条件。
7. **配置开关与执行层现状**：`allowWaterBucketFall`/`maxFallHeightBucket` 只影响 A* 规划，执行器 `executeFall` 不会真的放水桶（默认带水桶时可能规划并硬摔 4–5 格，安全起见先关闭该开关）；`allowWalkOnMagmaBlocks` 是空开关（岩浆块始终按危险方块拒绝）；`allowSwimming` 依赖 `allowSprint && 玩家可疾跑`；`allowBreak`/`allowClimb` 在执行器的少数分支未复查；`useAsyncSearch=true`（默认）时 `followReplanCooldownTicks` 基本不生效。均见 §3 表项说明。
