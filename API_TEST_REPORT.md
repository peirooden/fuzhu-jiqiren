# AutoBridge Special API 实测报告（1.21.1 Fabric）

- 时间：2026-12-17 22:34–22:47（Asia/Shanghai）
- 环境：`gradlew runClient --offline --args="--quickPlaySingleplayer world_natural"`，Minecraft 1.21.1 / Fabric，玩家 `Player790`，世界文件夹 `world_natural`（显示名“新的世界”），控制桥 `http://127.0.0.1:25601`
- 方式：真实启动开发客户端，通过 HTTP `/status`、`/call` 与 `mcp-server/autobridge_mcp.py`（stdio）逐项调用 22 个工具；窗口按键（K / F4 / M / E / W）用 CUA 窗口定向输入。测试移动/寻路时在生存模式、高空临时石平台上进行，避免破坏原地形玩家状态。
- 对照文档：`API.md`（2026-12-17 21:55 版本）

## 一、结论

- HTTP 层、MCP stdio 桥、22 个工具均可调用；文档中大部分参数、返回字段与行为与实测一致。
- 发现 **3 个实际缺陷**（接口行为与文档不符）与若干文档细节偏差，见第三节。
- 测试结束后已清理：玩家传回原位置/原朝向/创造模式，高空平台已移除，测试猪已清除，地图开关与缩放已还原；测试客户端已正常关闭。

## 二、通过项（实测）

### HTTP 与 MCP

| 项目 | 结果 |
| --- | --- |
| `GET /status` 带 token | 200，`{"ok":true,"running":true,"paused":false,"url":"http://127.0.0.1:25601"}` |
| `GET /status` 无/错 token | 401，`{"ok":false,"error":"unauthorized"}` |
| `GET /call` | 405，`{"ok":false,"error":"只支持 POST /call"}` |
| POST `/call` 无/错 token | 401 |
| 非 JSON / JSON 非对象 / 缺 `name` / `name` 非字符串 | 400（`无效 JSON：...`、`缺少字符串字段 name`） |
| 未知工具 | HTTP 200，`ok=false`，`error:"未知工具：does_not_exist"` |
| 缺少参数 / 参数类型错（如 `look` 缺 `yaw`、`jump.ticks` 为字符串） | HTTP 200，`ok=false`，中文错误（如 `缺少数字参数：yaw`、`缺少整数参数：ticks`） |
| 多余字段 | 忽略，正常执行 |
| MCP stdio | `initialize`（protocolVersion 2024-11-05）、`notifications/initialized`、`ping`、`tools/list`、`tools/call` 均正常；`tools/list` 共 22 个工具，名称与文档完全一致；`tools/call` 未知工具返回 `isError:true` 文本 |

### 状态与查询

| 工具 | 验证要点 |
| --- | --- |
| `get_state` | 文档 1.4 列出的字段全部存在：`control_running/control_paused/control_url`、`player` 全部字段（`block_*` 为向下取整，`velocity` 三轴）、`screen{open,title}`、`navigation`、`minimap` 全部旧 key、`direct_movement`（含 `jump_ticks_remaining`）、`auto_bridge{bridging,state,confirmed_places}`、`free_camera`。自由相机激活时额外字段见下。 |
| `get_inventory` | `selected_slot:0`，`main_hand:{item:"minecraft:oak_log",count:64}`，`off_hand:{item:"minecraft:air",count:0}`，`slots:[{slot:0,item:"minecraft:oak_log",count:64}]`，只列非空槽位。 |
| `get_nearby_entities` | 默认 `radius:16.0`、`limit:20`；实体含 `id,type,name,x,y,z,distance,alive,is_player` 全部字段；按 `distance` 升序；`distance` 与 `get_state.player` 坐标的三维距离一致；`radius=0→1.0`、`radius=65→64.0`（超界为夹取而非报错）；`limit=1` 生效。`radius="abc"` 报错。详见三-4 关于半径过滤的说明。 |
| `navigation_status` | 返回 `busy,task,status,following,nodes_expanded,partial,path_points,path_index`；有 `goal` 时与文档一致。空闲时 `task:"-"`。 |
| `find_standable` | `{x:18,z:-23}` → `{18,97,-23}`；`y_hint` 170/190 仍找到平台列 `{1000,181,1000}`；小数 x/z 按列处理；未加载远列 `(50000,50000)` 返回 `ok=false`：`该列没有可站立的位置（x=50000, z=50000）` |

### 视角与直接移动

| 工具 | 验证要点 |
| --- | --- |
| `look` | 视角立即生效并回显；`yaw` 归一化到 `(-180,180]`（450→90，-450→-90，180→-180）；`pitch` 夹取到 `[-90,90]`（-100→-90，100→90）。 |
| `look_at` | 以玩家眼睛高度（脚 Y + 1.62）计算：正南(+Z) yaw 0、正西(-X) yaw 90、东(-X 的反向) yaw -90、北 yaw -180；同高度 10 格外目标 pitch ≈9.202（atan(1.62/10)）；正上 -90、正下 +90。结果与 `get_state` 的 yaw/pitch 一致。 |
| `set_movement` | yaw=0 时：forward→+Z，backward→−Z，left→+X，right→−X，均约 4.27 格/秒（1 秒）；forward+left 各 3.02 格（对角归一化）；forward+jump 能跳跃前进；返回 `forward,backward,left,right,jump,jump_ticks_remaining`；意图持续到再次调用。 |
| `stop_movement` | 返回全 false 的直接移动状态。 |
| `jump` | 默认 `{jump_ticks:3}`；`2→2`、`20→20`；`0→1`、`-5→1`、`100→20`（夹取 1–20）；起跳峰值 182.252（平台面 181.0）。 |

### 寻路与跟随

| 用例 | 结果 |
| --- | --- |
| `navigate_to {x:1005,y:181,z:1000}`（平台面） | 立即返回 `busy:true, task:"前往 (1005, 181, 1000)", status:"准备前往", goal:{...}, exact:true, adjusted:false`；随后 `疾跑中 · 节点 5 · 路径点 2/6`，约 1.1s 到达 `x=1005.37`，`busy:false, status:"已到达目的地"`。 |
| `navigate_to {x:1002,z:1003}`（省略 y、已加载列） | 自动选中 y=181，立即结果含 `task:"前往 (1002, 181, 1003)", exact:false, adjusted:false`；约 0.8s 到达 `(1002.49, 181, 1003.2)`。 |
| `navigate_to {x:5000,z:5000}`（省略 y、未加载列） | `ok=false`：`目标列没有可站立的位置（x=5000, z=5000）`，符合文档 1.3 说明。 |
| `navigate_to {x:1300,y:181,z:1000}`（显式 y、远距离未加载） | 立即 `busy:true, exact:true`；约 0.78s 后 `partial:true, nodes_expanded:1004, status:"沿部分路径前进 · 节点 1004", path_points:11`，符合“长距离部分路径”约定。随后 `stop_navigation` → `busy:false, status:"AI 停止寻路"`。 |
| `stop_movement` 与寻路 | 寻路中调用 `stop_movement`：返回直接移动全 false，寻路仍 `busy:true` 并继续到 `已到达目的地`（文档：“不清除寻路任务”）。 |
| `set_movement` 与寻路 | 寻路中调用 `set_movement {}`（全 false）：寻路被停止（`busy:false, status:"AI 手动移动"`），符合文档。 |
| `follow_entity` | `/summon minecraft:pig 1005.5 181 1000.5` 后：立即结果 `busy:true, task:"跟随 猪", status:"准备跟随", following:true`；随后 `task:"跟随 实体#749 ... 半径 3.0"`，状态在 `前进中` / `跟随中（已到达范围内）` / `异步计算路径...` 间切换；`stop_navigation` 后 `following:false`。 |
| `follow_entity` 错误 | 无效 id：`ok=false, error:"无效的跟随目标 entity_id=987654321"`；缺参/字符串：`缺少整数参数：entity_id`。 |

### 聊天、面板、UI、截图

| 工具 | 验证要点 |
| --- | --- |
| `send_chat` | 普通消息、`/命令` 均返回 `{sent: <原消息>}`（不是布尔）；空串 → `message 不能为空`；257 字符 → `message 超过 256 字符`；256 字符成功；缺参/非字符串 → `缺少字符串参数：message`。命令实际生效（`/tp`、`/summon`、`/fill`、`/gamemode` 均已验证）。 |
| `open_panel` | 0→寻路、1→实体追踪、2→自由相机、3→功能模块、4→设置：`{opened:true,page:n}`，`get_state.screen.title` 均为 `AutoBridge 控制台`；5→`title:"地图"`（全屏地图）。省略 page → 0；`page:99` → `{opened:true,page:0}`（回退 0）；`page:"2"` → `缺少整数参数：page`。每次 `close_panel` → `{closed:true}`，`screen.open:false`。 |
| `screenshot` | 命名 `screenshot {name:"api_probe"}` → `run\screenshots\ai_api_probe.png` 绝对路径，文件有效；省略 name 与 `name:""` → `ai_ui.png`（默认 ui）。**返回时文件可能还是 0 字节**：实测调用 5ms 返回、立刻 stat=0 字节，约 31ms 后落盘为非零（81667 字节）。自动化使用文件前需轮询/稍等。 |
| `ui_click` | 无界面时 `ok=false：当前没有打开的界面`。面板页 0 点击右上“关闭” (nx≈0.885, ny≈0.106) → `{handled:true,x:377.895,y:25.44}` 且 `screen.open:false`。全屏地图上右键 (0.5,0.5) → `handled:true` 并打开右键菜单（截图 `ai_api_map_context.png` 可见“跟随这个实体 1 / 前往实体位置 2”）。 |
| `ui_scroll` | 设置页滚动区 `{nx:0.63,ny:0.5,amount:-5}` → `{handled:true}`，`ai_api_scroll_after.png` 相比 before 明确向下滚动了一屏多（可见“允许向下挖掘/自动开门/允许跑酷… ”）；`amount:5` 可回滚；默认 amount=1；缺 `ny` 报错。地图上 `amount:-1` 缩小（scale ×1.26），`amount:+1` 放大（scale ÷1.26）。 |
| `ui_drag` | 无界面时报错；地图上调用返回 `{dragged:true,minimap:{...}}`，`steps:0` 被夹到 1；**但实际没有平移地图**，见三-2。 |
| `minimap_action` | 地图打开时按钮 0–6 均 `ok:true` 并返回 `{button,minimap:{...}}`（13 个统计字段）。按钮 3 改变 `minimap.zoom`；按钮 4 切换雷达（`entities:14→0→14`）；按钮 1/2/5/6 切换显示模式/区块网格/路径叠加/统计叠加（配置逐项切换并已还原）；省略 button → 0；`button:99` 仍 `ok:true` 且回显 99（未报错，见三-5）。 |

### 控制门禁（暂停 / 原版界面 / 自由相机）

| 场景 | 实测 |
| --- | --- |
| 按 K 暂停 | CUA 向窗口发 `k`：`/status.paused:true`，`get_state.control_paused:true`；`look/send_chat/open_panel/set_movement/jump` 等非只读工具返回 `ok=false：AI 控制已暂停（在游戏内按 K 恢复）`；`get_state/get_inventory/get_nearby_entities/find_standable/screenshot/navigation_status` 与 `stop_movement/stop_navigation/stop_all` 仍可用；再按 K 恢复，`look` 重新可用。 |
| 原版界面（按 E 打开物品栏） | `screen:{open:true,title:"合成"}`；`look/send_chat/set_movement/jump/open_panel/ui_click/ui_scroll/ui_drag/minimap_action/navigate_to` 均拒绝：`当前打开了界面：合成`；只读工具与停止类工具仍可用。`own screen`（地图）打开时 `look` 仍可用，符合“仅拒绝非模组界面”。 |
| 自由相机激活 | 面板 2 点击“进入自由相机选点”：`screen.open:false`，`free_camera:{active:true,x:999.742,y:182.620,z:1003.258,yaw,pitch,target:{x:999,y:182,z:1003}}`；`target == floor(camera)` 成立；`y == player.y + 1.62`（眼睛高度）成立；玩家坐标保持 `(999.74,181,1003.26)` 未动。按 W 保持 0.8s 后相机 z `1003.26→1016.76`，`target` 同步为 `{999,182,1016}`，玩家仍原地。 |
| 自由相机期间门禁 | 非只读工具（`look/look_at/send_chat/set_movement/jump/open_panel/ui_*/minimap_action/navigate_to/follow_entity`）返回 `自由相机选点中，无法执行控制操作（按 F4 关闭）`；只读与 `stop_movement/stop_navigation/stop_all` 可用。**`open_panel` 被拦住，见三-1。** |
| 退出自由相机 | F4 键 → `free_camera.active:false`，工具恢复；`stop_all` → `active:false`；按 M 打开全屏地图 → `screen.title:"地图"` 且 `free_camera.active:false`（开界面自动退出成立）。 |

## 三、发现的问题

### 1. `open_panel` 在自由相机激活时被门禁拒绝，无法“打开前退出自由相机”
- 文档位置：`API.md` 1.2（L78–80）称自由相机选点状态会拒绝非只读工具；1.3（L146）却写 `open_panel`“打开前会退出自由相机”。
- 实测：自由相机激活时调用 `open_panel {"page":0}` → `{"ok":false,"error":"自由相机选点中，无法执行控制操作（按 F4 关闭）"}`（`page:5` 同样被拒）。所以文档宣称的“打开前退出自由相机”在这条路径上不成立。
- 对照：键盘 `M`（以及 `stop_all`、F4）能正常退出自由相机，说明“开界面自动退出”在 Java 层存在，只是控制桥把 `open_panel` 一并拦了。
- 期望二选一：把 `open_panel`（可能还有 `close_panel`？）列为允许并先 `FreeCamera.exit`；或更新文档，明确自由相机期间必须 F4 / stop_all / 键盘快捷键退出。

### 2. `ui_drag` 不能拖动全屏地图（返回成功但无实际位移）
- 文档位置：`API.md` 1.3（L151）：“用于拖动地图或滑块”。
- 实测：地图打开、缩放 2.002、玩家位于 (1000.5,181,1000.5) 时，`ui_drag {nx1:0.5,ny1:0.5,nx2:0.66,ny2:0.66}` → `{"ok":true,"result":{"dragged":true,"minimap":{...}}}`。对比 `ai_api_drag_before.png` 与 `ai_api_drag_after.png`：地图中心、玩家箭头位置、底部光标世界坐标（1154,1059）均未变化（两图除统计浮层数字外画面相同）；`ui_drag` 同点调用同样 `dragged:true`。
- 根因定位：`ControlTools.uiDrag`（约 L451–458）在循环里调用 `screen.mouseDragged(mx, my, 0, 0.0D, 0.0D)`，而 `FullscreenMapScreen.mouseDragged`（约 L1466–1481）用 `centerX -= deltaX * scale; centerZ -= deltaY * scale` 平移，真实鼠标拖动时 vanilla 会传入相邻两次鼠标位置的差值；控制桥始终传 0，所以不平移。`mouseDragged` 的 `mapDragged` 标记仍会被置 true，故返回 `dragged:true` 不能说明拖成功了。
- 建议修复：在 `uiDrag` 中记录上一个点 `prevX/prevY`，每次传 `dx = mx - prevX, dy = my - prevY` 并更新 prev；或改用 `(x2-x1)/steps` 作为每步 delta（注意 Map 的 delta 语义）。修复后应重测 `ai_api_drag_before/after` 的玩家标记/中心位移。

### 3. `minimap_action` 按钮 3（缩放步进）只能放大，到最小后无法回到原缩放
- 文档位置：`API.md` 1.3（L152）：`3 缩放步进`。
- 实测（全屏地图初始 zoom=2.000）：连续按按钮 3，`get_state.minimap.zoom` 依次为
  `2.000 → 1.587 → 1.260 → 1.000 → 0.794 → 0.630 → 0.500 → 0.397 → 0.315 → 0.250 → 0.198 → 0.157 → 0.125 → 0.158 → 0.125 → 0.158 → 0.125`。
  即每按一次 scale ÷1.26（画面放大）直到下限 0.125，之后在 0.125/0.158 间反复横跳，无法用按钮 3 缩小回到初始视野。（本次测试最后用 `ui_scroll` 负 amount 共 12 次才恢复到 2.002。）
- 根因定位：`FullscreenMapScreen.cycleZoomStep()`（L278–291）总是优先 `scale / ZOOM_STEP`；只有它被 clamp 成当前值时才尝试 `scale * ZOOM_STEP`，因此到下限后永远在“进 0.125”和“退 0.158”之间振荡。
- 建议：按钮 3 改为循环步进（到最小后回到最大，或记录方向），或拆成放大/缩小两个动作；至少在文档说明它只会向放大方向步进。

### 4. （文档细节）`get_nearby_entities` 的 `radius` 是立方体范围，不是球形距离
- 实测 `radius:64` 返回 10 个实体，其中最后两个（绵羊 id 16、39）的 `distance`（三维欧氏）为 67.80 与 71.25，超过 64；水平 XZ 距离也分别约 66.36 与 71.0，同样超过 64（用轴对齐包围盒 ±64 过滤）。文档 L115 只写“radius（默认 16，范围 1–64）…按距离升序”，未说明过滤是方盒；调用方若依赖 `distance ≤ radius` 会误解。建议在文档注明“按轴对齐盒过滤，distance 为三维欧氏距离”，或将实现改为按欧氏距离过滤。

### 5. （文档细节）`minimap_action` 超范围 button 不报错
- `button:99` 返回 `ok:true, result.button:99`（无动作）；文档写“范围 0–6”。类似 `open_panel page:99 → 0`、`jump ticks`/`radius` 夹取也未在文档写明，调用方最好按契约传值。可接受，但建议统一“夹取/忽略/报错”并写清。

### 6. （文档细节）暂停门禁列表遗漏 `navigation_status`
- `API.md` 1.2（L78）只读豁免列表为 `get_state、get_inventory、get_nearby_entities、find_standable、screenshot 以及停止类工具`，实测暂停时 `navigation_status` 也允许（它属于 1.3“状态与查询”只读工具）。建议加入列表。

## 四、未覆盖/说明

- 控制桥约 8 秒超时未构造慢调用验证；端口占用回退 25601..25610 未专门占用端口验证（本次实际监听 25601）。
- Java 公共 API 未做单独单元测试；`FreeCamera` 的进入/退出/预览/移动、`PathController` 的 GOTO/FOLLOW/stop、部分路径、导航状态等均通过控制桥间接实测。
- 真正的长距离跨区块寻路、水域、水桶下落、跑酷、搭路权重等属于寻路/搭路语义，不在本次“接口层”实测范围（见 `HANDOVER.md` 5.x）。
- 自由相机“左键确认目标/右键取消”走真实鼠标的路径未测（仅验证状态、预览 target、W 移动、F4/stop_all/M 退出）；控制桥无对应确认工具。
- `MCP` 用 Python 3.14 实测；文档写 Python 3.9+，未逐一验证旧版本。

## 五、清理与残留

- 玩家已 `/tp` 回原位置 `(18.552442, 97.0, -22.541281)`、原朝向 `(-5.199, 84.763)`，`/gamemode creative`；原存档为创造模式（原为飞行悬停，现在站立于同一位置，on_ground=true，生命 20）。原背包 `64×oak_log` 未动。
- 高空测试平台 `fill 990 180 990 1010 180 1010 minecraft:air` 已移除（日志确认填充 441 方块）；测试猪已 `/kill`；无其他召唤物。
- 地图配置已切回：`fullscreenDisplayMode=TERRAIN`、`fullmapChunkGrid=true`、`radarEnabled=true`（与进入测试时运行时状态一致）；地图缩放 runtime 已恢复至约 2.002。
- 残留：测试初期在不了解地形时执行过 `/fill 995 120 995 1005 120 1005 minecraft:stone`（121 方块，位于 `(1000,1000)` 自然地表下方，当时地表顶约 y=122）。该处已埋入地下，未复原原方块种类；属于 `world_natural` 测试世界的局部修改，请知悉。
- 本次生成的截图证据保存在 `run/screenshots/ai_api_*.png`、`ai_ui.png`；临时 Python 测试脚本已删除。
