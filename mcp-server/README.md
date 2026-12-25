# AutoBridge MCP 服务器

`autobridge_mcp.py` 是一个**只用 Python 标准库**（Python 3.9+，已在 Windows / Python 3.14 验证）的 MCP (Model Context Protocol) stdio 服务器。它把 Minecraft Fabric 模组 **AutoBridge**（自动搭路 / A* 寻路）的本地 HTTP 控制桥接暴露成 MCP 工具，让 Claude Desktop / Claude Code 等客户端可以读取玩家状态、控制移动、寻路、搭路、发聊天等。

- 协议：MCP over stdio（stdin/stdout 逐行 JSON-RPC 2.0，UTF-8 无 BOM），stdout 只写协议响应，日志全部走 stderr。
- 支持方法：`initialize`、`notifications/initialized`（通知，不回复）、`ping`、`tools/list`、`tools/call`。
- 无第三方依赖，直接运行即可，不需要 `pip install`。

## 文件

| 文件 | 说明 |
| --- | --- |
| `autobridge_mcp.py` | MCP stdio 服务器本体（26 个工具，工具名与参数 schema 见 `tools/list`） |
| `README.md` | 本文件 |

## 与模组的连接方式

MCP 服务器**每次工具调用都会重新读取**桥接信息，因此游戏换端口/换 token 重启后无需重启 MCP 服务器。

1. 发现文件：`~/.autobridge/bridge.json`（Windows 即 `C:\Users\<你>\.autobridge\bridge.json`）

   ```json
   {"url": "http://127.0.0.1:25601", "token": "<hex token>", "player": "<name>", "port": 25601}
   ```

   需要 Minecraft 已启动、加载 AutoBridge 模组并开启 HTTP 控制桥接后该文件才会生成。

2. 工具调用：`POST {url}/call`，请求头 `Authorization: Bearer {token}`、`Content-Type: application/json`，
   请求体 `{"name": "<工具名>", "arguments": {...}}`；响应为 `{"ok": true, "result": {...}}` 或 `{"ok": false, "error": "..."}`。
   HTTP 401/400/404、网络错误、JSON 解析失败都会变成 MCP 工具错误（`isError: true`），不会让服务器崩溃。

### 环境变量

| 变量 | 说明 |
| --- | --- |
| `AUTOBRIDGE_URL` | 桥接地址，如 `http://127.0.0.1:25601`。与 `AUTOBRIDGE_TOKEN` 同时设置时**优先于**发现文件（不再读取文件）。 |
| `AUTOBRIDGE_TOKEN` | 桥接令牌（Bearer token）。与 `AUTOBRIDGE_URL` 同时设置时优先于发现文件。 |
| `AUTOBRIDGE_DISCOVERY` | 发现文件路径覆盖，默认 `~/.autobridge/bridge.json`。 |
| `AUTOBRIDGE_TIMEOUT` | 单次 HTTP 请求超时秒数，默认 `15`。 |

只设置其中一个（例如只设 `AUTOBRIDGE_URL`）时，缺失的字段会从发现文件补齐。

## 手动测试（管道）

游戏没开也能测协议层（`initialize` / `tools/list` 正常返回，`tools/call` 会返回 `isError: true` 的中文提示）。

### PowerShell（Windows）

```powershell
$script = "D:\1.20.1fabric自动搭路模组\特殊版\1.21.1fabric\mcp-server\autobridge_mcp.py"
$msgs = @(
  '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2024-11-05","capabilities":{},"clientInfo":{"name":"manual-test","version":"1"}}}',
  '{"jsonrpc":"2.0","method":"notifications/initialized"}',
  '{"jsonrpc":"2.0","id":2,"method":"tools/list"}',
  '{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"get_state","arguments":{}}}',
  '{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"navigate_to","arguments":{"x":100,"z":-250}}}',
  '{"jsonrpc":"2.0","id":5,"method":"tools/call","params":{"name":"no_such_tool","arguments":{}}}',
  '{"jsonrpc":"2.0","id":6,"method":"unknown/method"}',
  'not json at all'
)
$msgs | python $script
```

### cmd.exe / 任意 shell（重定向文件）

把下面的内容存成 `messages.jsonl`（UTF-8 无 BOM），然后：

```bat
python "D:\1.20.1fabric自动搭路模组\特殊版\1.21.1fabric\mcp-server\autobridge_mcp.py" < messages.jsonl
```

```jsonl
{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2024-11-05"}}
{"jsonrpc":"2.0","method":"notifications/initialized"}
{"jsonrpc":"2.0","id":2,"method":"ping"}
{"jsonrpc":"2.0","id":3,"method":"tools/list"}
{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"get_state","arguments":{}}}
```

预期输出：`initialize` 回显 `protocolVersion` 并返回 `serverInfo` 与 `instructions`；通知无任何输出；`ping` 返回 `{"jsonrpc":"2.0","id":2,"result":{}}`；`tools/list` 返回 26 个工具；`tools/call` 要么是 `isError:false` 的 `get_state` 结果，要么是 `isError:true` 的中文错误文本。stderr 上的 `[autobridge-mcp] ...` 日志不属于协议输出，可忽略。

也可以一次只发一条来交互调试（交互式输入每行一条 JSON，回车后立刻得到响应）：

```powershell
python "D:\1.20.1fabric自动搭路模组\特殊版\1.21.1fabric\mcp-server\autobridge_mcp.py"
# 然后粘贴一行 JSON 并回车，例如：
# {"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"get_state"}}
```

## 配置示例

### Claude Desktop

编辑 `%APPDATA%\Claude\claude_desktop_config.json`（即 `C:\Users\<你>\AppData\Roaming\Claude\claude_desktop_config.json`），
把 `autobridge` 加到 `mcpServers` 里（保存为 UTF-8，路径在 JSON 中需要用双反斜杠 `\\`）：

```json
{
  "mcpServers": {
    "autobridge": {
      "command": "python",
      "args": ["D:\\1.20.1fabric自动搭路模组\\特殊版\\1.21.1fabric\\mcp-server\\autobridge_mcp.py"],
      "env": {
        "AUTOBRIDGE_TIMEOUT": "15",
        "PYTHONUTF8": "1"
      }
    }
  }
}
```

如果 `python` 不在 Claude Desktop 的 PATH 里，把 `"command"` 换成 Python 绝对路径，例如 `"C:\\Python314\\python.exe"`。
需要跳过发现文件（固定端口 + 固定令牌）时，在 `env` 里加：

```json
"env": {
  "AUTOBRIDGE_URL": "http://127.0.0.1:25601",
  "AUTOBRIDGE_TOKEN": "<hex token>",
  "AUTOBRIDGE_TIMEOUT": "15"
}
```

改完重启 Claude Desktop。

### Claude Code

项目根目录（`D:\1.20.1fabric自动搭路模组\特殊版\1.21.1fabric`）下的 `.mcp.json`：

```json
{
  "mcpServers": {
    "autobridge": {
      "type": "stdio",
      "command": "python",
      "args": ["D:\\1.20.1fabric自动搭路模组\\特殊版\\1.21.1fabric\\mcp-server\\autobridge_mcp.py"],
      "env": {
        "AUTOBRIDGE_TIMEOUT": "15",
        "PYTHONUTF8": "1"
      }
    }
  }
}
```

或者用命令行添加（用户级作用域）：

```powershell
claude mcp add autobridge --scope user -- python "D:\1.20.1fabric自动搭路模组\特殊版\1.21.1fabric\mcp-server\autobridge_mcp.py"
```

添加后用 `claude mcp list` 确认 `autobridge` 已连接，在会话里 `/mcp` 可以看到 26 个工具。

## 工具一览

| 工具 | 参数 | 作用 |
| --- | --- | --- |
| `get_state` | 无 | 玩家/世界/导航/自动搭路/自由视角/`control_paused` 状态快照（每次操作前先调用） |
| `get_inventory` | 无 | 物品栏槽位、当前选中槽位、主手/副手 |
| `get_nearby_entities` | `radius`(16, 1~64)、`limit`(20, 1~100) | 附近实体 id/类型/名称/坐标/距离 |
| `look` | `yaw`、`pitch`（度） | 设置视线方向 |
| `look_at` | `x`、`y`、`z` | 朝世界坐标看去 |
| `set_movement` | `forward`/`backward`/`left`/`right`/`jump`（布尔，省略=false） | 持续移动意图（相对当前 yaw，替换旧意图，会停止寻路） |
| `stop_movement` | 无 | 清除移动/跳跃意图 |
| `jump` | `ticks`(默认 3，1~20) | 按住跳跃键 N 刻后松开 |
| `navigate_to` | `x`、`z`（必需）、`y`（可选） | 用模组 A* 寻路走到目标方块列；省略 `y` 自动选最近可站立格，提供 `y` 则按精确脚部坐标走，到不了会自动搭方块/挖方块到达 |
| `find_standable` | `x`、`z`（必需）、`y_hint`（可选） | 查询该列最近的可行走脚部方块 |
| `follow_entity` | `entity_id` | 用寻路跟随实体 |
| `navigation_status` | 无 | 当前寻路任务/状态/目标/路径信息 |
| `stop_navigation` | 无 | 停止寻路任务 |
| `start_mining` | `radius`、`down`、`up`、`mode`(`ores`/`all`)、`collect_drops`、`x`/`y`/`z`（都可选，默认用配置与玩家当前位置） | 开始区域挖掘/自动采集 |
| `stop_mining` | 无 | 停止区域挖掘 |
| `mining_status` | 无 | 查询区域挖掘进度/当前目标/失败数 |
| `send_chat` | `message`（≤256 字符） | 以玩家身份发聊天或命令（`/`开头） |
| `stop_all` | 无 | 停止移动 + 寻路 + 自动搭路并退出自由视角 |
| `list_blueprints` | 无 | 列出投影模组（Litematica）当前已加载的投影放置 |
| `start_build` | `index`/`name`/`id`（可选，选择投影）；`auto_supply`/`allow_break`/`ignore_state`（可选，临时覆盖施工选项） | 开始蓝图建筑施工：材料统计、缺料自动去标记补给箱取料/合成、逐格放置与断点续建 |
| `stop_build` | 无 | 停止建筑施工（保留世界进度，可继续） |
| `build_status` | 无 | 查询施工阶段、进度、目标方块、材料需求与缺口、补给状态 |
| `open_panel` | `page`（0~8，默认 0） | 打开 AutoBridge 面板对应页；`page=5` 打开 AbridgeMap 全屏地图，`8` 打开建筑施工页 |
| `close_panel` | 无 | 关闭当前界面 |
| `screenshot` | `name`（可选） | 截图保存到 screenshots 并返回路径 |
| `ui_click` | `nx`、`ny`（0~1，必需）、`button`（0 左 / 1 右，默认 0） | 当前界面点击（按下后立即释放，兼容右键菜单） |
| `ui_scroll` | `nx`、`ny`（0~1，必需）、`amount`（默认 1.0） | 当前界面滚轮（地图缩放、列表滚动） |
| `ui_drag` | `nx1`/`ny1`/`nx2`/`ny2`（0~1，必需）、`steps`（1~60，默认 8） | 当前界面左键拖拽（地图平移、滑块） |
| `minimap_action` | `button`（0~6，默认 0） | AbridgeMap 地图/叠加操作：0 回中、1 显示模式、2 区块网格、3 缩放、4 雷达、5 路径叠加、6 统计叠加 |

各工具精确的参数类型、默认值与取值范围以 `tools/list` 返回的 JSON Schema 为准。

## 常见问题

- **`找不到桥接发现文件 ...`**：Minecraft 没启动、模组没加载，或游戏内没开启 HTTP 桥接；或者用 `AUTOBRIDGE_URL` + `AUTOBRIDGE_TOKEN` 手动指定。
- **`无法连接桥接 ...`**：游戏已关闭或端口变化；本服务每次调用都会重读发现文件，游戏重启后直接重试即可。
- **`桥接返回 HTTP 401 ...`**：token 过期（游戏重启会换 token）；检查是否用旧 token 配置了 `AUTOBRIDGE_TOKEN`。
- **`control_paused` 为 true**：真人玩家在游戏里按 `K` 暂停了 AI 控制，此时不要调用任何控制类工具，等待玩家恢复。
- **中文乱码**：配置里加 `"PYTHONUTF8": "1"`；日志只写 stderr，不影响协议通道（stdout 以 UTF-8 字节输出）。
