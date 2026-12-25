#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""AutoBridge MCP stdio server (stdlib only, Python 3.9+).

作用：把 Minecraft Fabric 模组 "AutoBridge"（自动搭路 / 寻路）的本地 HTTP 控制桥接
包装成 MCP (Model Context Protocol) 工具，供 Claude Desktop / Claude Code 等客户端调用。

- 传输层：MCP stdio —— stdin/stdout 上逐行 JSON-RPC 2.0，UTF-8 无 BOM。
- stdout 只写协议响应，所有日志都写 stderr。
- 每次工具调用都会重新读取发现文件（游戏可能换端口/换 token 重启）。
- 仅使用 Python 标准库，无第三方依赖。

手动测试（命令管道）：

    python mcp-server\\autobridge_mcp.py

更完整的示例见同目录 README.md，例如把下面几行存成 messages.jsonl 然后重定向：

    {"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2024-11-05"}}
    {"jsonrpc":"2.0","id":2,"method":"tools/list"}
    {"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"get_state","arguments":{}}}
"""

from __future__ import annotations

import json
import math
import os
import sys
import urllib.error
import urllib.request
from typing import Any, Dict, List, Optional, Tuple

SERVER_NAME = "autobridge-control"
SERVER_VERSION = "1.0.0"
DEFAULT_PROTOCOL_VERSION = "2024-11-05"
DEFAULT_TIMEOUT_SECONDS = 15.0

# 只用于访问本机 127.0.0.1 的桥接，禁用系统代理，避免代理软件拦截回环请求。
_HTTP_OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}))


# --------------------------------------------------------------------------- #
# 日志 / 错误
# --------------------------------------------------------------------------- #

def _configure_stderr() -> None:
    """确保 stderr 能输出 UTF-8 中文（Windows 控制台默认可能是 cp936）。"""
    reconfigure = getattr(sys.stderr, "reconfigure", None)
    if reconfigure is None:
        return
    try:
        reconfigure(encoding="utf-8", errors="replace")
    except Exception:
        pass


def _log(message: str) -> None:
    """仅写 stderr；stdout 是 MCP 协议通道，绝不能写日志。"""
    try:
        sys.stderr.write("[autobridge-mcp] %s\n" % message)
        sys.stderr.flush()
    except Exception:
        pass


class BridgeError(Exception):
    """桥接不可达 / 配置缺失 / 桥接返回 ok=false 等可读错误。"""


class JsonRpcError(Exception):
    """用于把内部错误映射成 JSON-RPC error 响应。"""

    def __init__(self, code: int, message: str) -> None:
        super().__init__(message)
        self.code = code
        self.message = message


def _snippet(text: str, limit: int = 300) -> str:
    text = text.strip().replace("\r", " ").replace("\n", " ")
    if len(text) <= limit:
        return text
    return text[:limit] + "..."


# --------------------------------------------------------------------------- #
# 桥接发现与 HTTP 调用
# --------------------------------------------------------------------------- #

def _discovery_path() -> str:
    override = (os.environ.get("AUTOBRIDGE_DISCOVERY") or "").strip()
    if override:
        return os.path.expanduser(os.path.expandvars(override))
    return os.path.join(os.path.expanduser("~"), ".autobridge", "bridge.json")


def _timeout_seconds() -> float:
    raw = (os.environ.get("AUTOBRIDGE_TIMEOUT") or "").strip()
    if raw:
        try:
            value = float(raw)
            if math.isfinite(value) and value > 0:
                return value
        except ValueError:
            pass
        _log("AUTOBRIDGE_TIMEOUT=%r 无效，使用默认值 %.0fs" % (raw, DEFAULT_TIMEOUT_SECONDS))
    return DEFAULT_TIMEOUT_SECONDS


def _load_bridge_target() -> Tuple[str, str]:
    """每次调用都重新解析桥接地址与 token，返回 (base_url, token)。"""
    env_url = (os.environ.get("AUTOBRIDGE_URL") or "").strip()
    env_token = (os.environ.get("AUTOBRIDGE_TOKEN") or "").strip()
    if env_url and env_token:
        url = env_url
        token = env_token
    else:
        path = _discovery_path()
        try:
            with open(path, "r", encoding="utf-8") as handle:
                data = json.load(handle)
        except FileNotFoundError:
            raise BridgeError(
                "找不到桥接发现文件 %s。请确认 Minecraft 已启动并加载 AutoBridge 模组、"
                "游戏内已开启 HTTP 控制桥接（文件在游戏启动后生成）；"
                "或者改用环境变量 AUTOBRIDGE_URL 与 AUTOBRIDGE_TOKEN 指定桥接地址与令牌。"
                % path
            )
        except OSError as exc:
            raise BridgeError("无法读取桥接发现文件 %s：%s" % (path, exc))
        except ValueError as exc:
            raise BridgeError("桥接发现文件 %s 不是合法 JSON：%s" % (path, exc))
        if not isinstance(data, dict):
            raise BridgeError("桥接发现文件 %s 的内容不是 JSON 对象。" % path)
        url = str(data.get("url") or "").strip() or env_url
        token = str(data.get("token") or "").strip() or env_token

    if not url:
        raise BridgeError("缺少桥接地址 url：发现文件里没有 url，环境变量 AUTOBRIDGE_URL 也未设置。")
    if not token:
        raise BridgeError("缺少桥接令牌 token：发现文件里没有 token，环境变量 AUTOBRIDGE_TOKEN 也未设置。")
    if "://" not in url:
        url = "http://" + url
    return url.rstrip("/"), token


def _error_from_body(body: bytes) -> str:
    """从 HTTP 错误响应体里尽量提取可读的 error 文案。"""
    if not body:
        return ""
    text = body.decode("utf-8", errors="replace").strip()
    if not text:
        return ""
    try:
        data = json.loads(text)
    except ValueError:
        return _snippet(text)
    if isinstance(data, dict):
        for key in ("error", "message", "detail", "reason"):
            value = data.get(key)
            if isinstance(value, str) and value.strip():
                return value.strip()
            if isinstance(value, (dict, list)):
                return json.dumps(value, ensure_ascii=False)
    return _snippet(text)


def call_bridge(tool: str, arguments: Dict[str, Any]) -> Any:
    """向桥接 POST /call，成功返回 result，任何失败都抛 BridgeError。"""
    url, token = _load_bridge_target()
    endpoint = url + "/call"
    body = json.dumps({"name": tool, "arguments": arguments}, ensure_ascii=False).encode("utf-8")
    request = urllib.request.Request(
        endpoint,
        data=body,
        method="POST",
        headers={
            "Authorization": "Bearer " + token,
            "Content-Type": "application/json",
            "Accept": "application/json",
            "User-Agent": "autobridge-mcp/%s" % SERVER_VERSION,
        },
    )
    timeout = _timeout_seconds()

    raw = b""
    status = 200
    try:
        with _HTTP_OPENER.open(request, timeout=timeout) as response:
            status = getattr(response, "status", None) or response.getcode() or 200
            raw = response.read()
    except urllib.error.HTTPError as exc:
        err_body = b""
        try:
            err_body = exc.read()
        except Exception:
            pass
        detail = _error_from_body(err_body) or str(exc.reason or "").strip() or "无错误详情"
        raise BridgeError("桥接返回 HTTP %s：%s" % (exc.code, detail))
    except urllib.error.URLError as exc:
        reason = str(exc.reason or "").strip().rstrip("。.")
        raise BridgeError(
            "无法连接桥接 %s：%s。请确认游戏正在运行且已开启 HTTP 控制桥接（端口可能已变化，"
            "本服务每次调用都会重新读取 %s）。" % (endpoint, reason, _discovery_path())
        )
    except (TimeoutError, OSError) as exc:
        raise BridgeError("调用桥接 %s 失败（超时 %.0fs）：%s: %s" % (endpoint, timeout, type(exc).__name__, exc))
    except Exception as exc:  # http.client 协议的其它异常
        raise BridgeError("调用桥接 %s 时发生异常：%s: %s" % (endpoint, type(exc).__name__, exc))

    text = raw.decode("utf-8", errors="replace").strip()
    if not text:
        raise BridgeError("桥接返回了空响应（HTTP %s）。" % status)
    try:
        data = json.loads(text)
    except ValueError as exc:
        raise BridgeError("桥接响应不是合法 JSON（HTTP %s）：%s；原始内容：%s" % (status, exc, _snippet(text)))
    if not isinstance(data, dict):
        raise BridgeError("桥接响应不是 JSON 对象（HTTP %s）：%s" % (status, _snippet(text)))

    ok = data.get("ok")
    if ok is True or (ok is None and "result" in data):
        return data.get("result")
    error = data.get("error")
    if error is None:
        error = data.get("message")
    if isinstance(error, (dict, list)):
        error = json.dumps(error, ensure_ascii=False)
    if error:
        raise BridgeError(str(error))
    raise BridgeError("桥接返回了无法识别的响应（HTTP %s）：%s" % (status, _snippet(text)))


# --------------------------------------------------------------------------- #
# MCP 说明与工具定义
# --------------------------------------------------------------------------- #

INSTRUCTIONS = (
    "AutoBridge 本地控制桥接（Minecraft 自动搭路 / 寻路模组）。使用约定：\n"
    "1) 每次操作前先调用 get_state，确认玩家位置与朝向、是否被暂停（control_paused）以及当前导航 / 自动搭路 / 自由视角状态。\n"
    "2) 需要走到某个坐标时直接用 navigate_to(x, z[, y])：模组内置 A* 寻路会自动完成寻路、绕障、跳台阶和站立点（standable）选择，"
    "不需要手动用 set_movement 一步步走；用 navigation_status 查看进度，stop_navigation 取消。\n"
    "3) 只有在需要精细控制时（贴边搭路、短距离微调、原地转向）才用 set_movement：移动方向相对于玩家当前 yaw（forward 即视线前方），"
    "一次调用会替换上一组移动意图并持续生效，直到再次调用或 stop_movement；jump 可短按跳跃；look / look_at 调整视线。\n"
    "4) 真人玩家可以在游戏内按 K 暂停 AI 控制 —— 暂停时 get_state 里 control_paused 为 true。"
    "处于暂停状态时绝对不要调用任何控制类工具（look、look_at、set_movement、stop_movement、jump、navigate_to、"
    "follow_entity、stop_navigation、send_chat、stop_all 等），先重新 get_state 等待玩家恢复控制。\n"
    "5) 紧急情况或任务结束时用 stop_all：停掉直接移动、寻路、自动搭路并退出模组的自由视角。\n"
    "6) 工具参数不合法、游戏未运行、端口变化或桥接拒绝执行时，会返回 isError=true 和中文错误说明，按提示修正后重试，不要盲目重复同一调用。"
)

_NUM = {"type": "number"}
_INT = {"type": "integer"}
_BOOL = {"type": "boolean"}

TOOLS: List[Dict[str, Any]] = [
    {
        "name": "get_state",
        "description": (
            "获取玩家与模组的完整状态快照：玩家（位置 x/y/z、维度、yaw/pitch、生命、饥饿、所选物品栏）、"
            "世界（时间、天气、脚下及周边方块）、导航（当前寻路任务、状态、目标、路径长度与进度）、"
            "自动搭路（是否开启、模式与进度）、自由视角（free camera 是否开启）以及控制暂停标志 control_paused。"
            "任何操作前都应先调用本工具。"
        ),
        "inputSchema": {"type": "object", "properties": {}},
    },
    {
        "name": "get_inventory",
        "description": (
            "读取玩家物品栏：所有槽位（槽位索引、物品 id、数量、耐久/附魔等）、当前选中槽位，"
            "以及主手与副手中实际拿着的物品。用于判断手里是否有方块、是否拿着工具/武器等。"
        ),
        "inputSchema": {"type": "object", "properties": {}},
    },
    {
        "name": "get_nearby_entities",
        "description": (
            "列出玩家周围的实体（生物、其他玩家、掉落物等），每项包含实体网络 id、类型 id、名称、坐标与到玩家的距离。"
            "返回的 id 可直接传给 follow_entity。"
        ),
        "inputSchema": {
            "type": "object",
            "properties": {
                "radius": {
                    "type": "number",
                    "description": "搜索半径（格），默认 16，最大 64。",
                    "default": 16,
                    "minimum": 1,
                    "maximum": 64,
                },
                "limit": {
                    "type": "integer",
                    "description": "最多返回的实体数量，默认 20，最大 100（按距离由近到远）。",
                    "default": 20,
                    "minimum": 1,
                    "maximum": 100,
                },
            },
        },
    },
    {
        "name": "look",
        "description": (
            "直接设置玩家视线方向（yaw 与 pitch，单位：度）。yaw=0 朝南(+Z)，yaw 增大顺时针（90 朝西/-X，-90 朝东/+X）；"
            "pitch 为正表示向下看（+90 正下方），为负表示向上看。不改变移动意图与寻路任务。"
        ),
        "inputSchema": {
            "type": "object",
            "properties": {
                "yaw": {"type": "number", "description": "水平朝向（度），0=南，90=西，-90=东，180=-180=北。"},
                "pitch": {"type": "number", "description": "俯仰角（度），范围 -90（抬头看天）到 90（低头看脚）。"},
            },
            "required": ["yaw", "pitch"],
        },
    },
    {
        "name": "look_at",
        "description": (
            "让玩家朝指定世界坐标 (x, y, z) 看去（按玩家眼睛高度自动计算 yaw/pitch）。"
            "适用于对准要挖掘/放置的方块、看向实体或调整搭路方向。"
        ),
        "inputSchema": {
            "type": "object",
            "properties": {
                "x": {"type": "number", "description": "目标世界坐标 X。"},
                "y": {"type": "number", "description": "目标世界坐标 Y（方块中心的 Y 坐标，例如脚下方块 y 用 y+0.5）。"},
                "z": {"type": "number", "description": "目标世界坐标 Z。"},
            },
            "required": ["x", "y", "z"],
        },
    },
    {
        "name": "set_movement",
        "description": (
            "设置持续的直接移动意图，方向相对于玩家当前 yaw 实时计算（forward 始终朝视线前方，left/right 为左右平移）。"
            "省略的字段视为 false；每次调用会整体替换上一次的意图，设置后一直生效（直到再次调用或 stop_movement）。"
            "jump=true 表示持续按住跳跃键。调用本工具会停止正在进行的寻路任务（navigate_to / follow_entity）；"
            "要走到远处目标请优先用 navigate_to，本工具适合短距离或需要边看边走的精细操作。"
        ),
        "inputSchema": {
            "type": "object",
            "properties": {
                "forward": {"type": "boolean", "description": "按住前进键（默认 false）。", "default": False},
                "backward": {"type": "boolean", "description": "按住后退键（默认 false）。", "default": False},
                "left": {"type": "boolean", "description": "按住左平移键（默认 false）。", "default": False},
                "right": {"type": "boolean", "description": "按住右平移键（默认 false）。", "default": False},
                "jump": {"type": "boolean", "description": "持续按住跳跃键（默认 false）。", "default": False},
            },
        },
    },
    {
        "name": "stop_movement",
        "description": (
            "立即清除移动与跳跃意图（松开 forward/backward/left/right/jump），玩家停止移动。"
            "不会停止寻路任务；要同时停掉寻路请用 stop_navigation 或 stop_all。"
        ),
        "inputSchema": {"type": "object", "properties": {}},
    },
    {
        "name": "jump",
        "description": (
            "按住跳跃键 N 个游戏刻后自动松开（默认 3 刻，1~20）。用于跳过一格高的障碍、上台阶或主动跳起；"
            "与 set_movement 的 jump 意图相互独立。"
        ),
        "inputSchema": {
            "type": "object",
            "properties": {
                "ticks": {
                    "type": "integer",
                    "description": "按住跳跃键的游戏刻数，默认 3，最小 1，最大 20（20 刻 = 1 秒）。",
                    "default": 3,
                    "minimum": 1,
                    "maximum": 20,
                },
            },
        },
    },
    {
        "name": "navigate_to",
        "description": (
            "使用模组内置 A* 寻路走到目标方块列 (x, z)。省略 y 时自动选取该列里离玩家当前 Y 最近的可行走（standable）脚部方块；"
            "提供 y 时把 y 当作精确的目标脚部方块 Y（不会自动改到地面）：目标不可直接站立时，模组会自动搭方块垫高/铺桥，或挖掉挡路方块、向下挖到达。"
            "会自动停止 set_movement 的直接移动意图并返回寻路任务/目标/路径信息；用 navigation_status 查看进度，"
            "stop_navigation 取消。这是远距离移动的首选工具。"
        ),
        "inputSchema": {
            "type": "object",
            "properties": {
                "x": {"type": "number", "description": "目标方块 X 坐标（整数方块坐标）。"},
                "z": {"type": "number", "description": "目标方块 Z 坐标（整数方块坐标）。"},
                "y": {
                    "type": "number",
                    "description": "可选：目标脚部方块 Y（整数方块坐标）。省略时自动取该列中离玩家当前 Y 最近的可行走格。",
                },
            },
            "required": ["x", "z"],
        },
    },
    {
        "name": "find_standable",
        "description": (
            "查询方块列 (x, z) 中离参考高度最近的可行走（standable）脚部方块位置（该格为空气且下方有支撑/可站立）。"
            "y_hint 默认取玩家当前脚部方块 Y。常用于确认某列能不能站人、或先探测再 navigate_to。找不到时返回错误。"
        ),
        "inputSchema": {
            "type": "object",
            "properties": {
                "x": {"type": "number", "description": "要查询的方块 X 坐标。"},
                "z": {"type": "number", "description": "要查询的方块 Z 坐标。"},
                "y_hint": {
                    "type": "number",
                    "description": "可选：参考高度（方块 Y）。省略时使用玩家当前脚部方块 Y。",
                },
            },
            "required": ["x", "z"],
        },
    },
    {
        "name": "follow_entity",
        "description": (
            "用模组内置寻路持续跟随指定实体。entity_id 为实体网络 id（可用 get_nearby_entities 获取）。"
            "会停止 set_movement 的直接移动意图；实体走远、死亡或消失时任务结束。"
            "用 navigation_status 查看跟随状态，stop_navigation 停止跟随。"
        ),
        "inputSchema": {
            "type": "object",
            "properties": {
                "entity_id": {"type": "integer", "description": "目标实体的网络 id（来自 get_nearby_entities）。"},
            },
            "required": ["entity_id"],
        },
    },
    {
        "name": "navigation_status",
        "description": (
            "查询当前寻路任务的详细信息：任务类型（navigate_to / follow_entity 等）、运行状态、"
            "目标坐标或目标实体 id、路径点总数、当前路径索引、下一个路径点以及失败/结束原因。"
        ),
        "inputSchema": {"type": "object", "properties": {}},
    },
    {
        "name": "stop_navigation",
        "description": (
            "停止当前寻路任务（navigate_to / follow_entity）并清空路径。"
            "不会清除 set_movement 的直接移动意图；要全部停下请用 stop_all。"
        ),
        "inputSchema": {"type": "object", "properties": {}},
    },
    {
        "name": "send_chat",
        "description": (
            "以玩家身份发送一条聊天消息；以 / 开头则作为命令执行（例如 /tp、/give、/spawnpoint）。"
            "消息最长 256 字符，原样发送到当前服务器。"
        ),
        "inputSchema": {
            "type": "object",
            "properties": {
                "message": {
                    "type": "string",
                    "description": "要发送的聊天内容或命令（以 / 开头即为命令），最长 256 字符。",
                    "minLength": 1,
                    "maxLength": 256,
                },
            },
            "required": ["message"],
        },
    },
    {
        "name": "stop_all",
        "description": (
            "紧急停止 / 收尾：一次性停止直接移动（set_movement）、寻路（A* 导航）、自动搭路，"
            "并退出模组的自由视角（free camera），把角色控制权交回玩家。任务结束或出现危险时调用。"
        ),
        "inputSchema": {"type": "object", "properties": {}},
    },
    {
        "name": "open_panel",
        "description": (
            "打开 AutoBridge 控制台面板。page 0=寻路，1=实体追踪，2=自由相机，3=功能模块，4=设置，6=区域挖掘，7=自动补给，8=建筑施工；"
            "page=5 打开 AbridgeMap 全屏地图（不再创建面板内旧地图页）。"
        ),
        "inputSchema": {
            "type": "object",
            "properties": {
                "page": {
                    "type": "integer",
                    "description": "要打开的页面索引：0=寻路、1=实体追踪、2=自由相机、3=功能模块、4=设置、5=AbridgeMap 全屏地图、6=区域挖掘、7=自动补给、8=建筑施工。默认 0。",
                    "default": 0,
                    "minimum": 0,
                    "maximum": 8,
                },
            },
        },
    },
    {
        "name": "close_panel",
        "description": "关闭当前打开的任何界面（面板、AbridgeMap 地图等），回到游戏画面。",
        "inputSchema": {"type": "object", "properties": {}},
    },
    {
        "name": "screenshot",
        "description": "截取当前画面保存到游戏的 screenshots 目录（文件名自动加 ai_ 前缀并补 .png），返回文件绝对路径。",
        "inputSchema": {
            "type": "object",
            "properties": {
                "name": {
                    "type": "string",
                    "description": "截图名称（可选，默认 ui；非法字符会被替换为下划线）。",
                },
            },
        },
    },
    {
        "name": "ui_click",
        "description": (
            "在当前打开的界面里执行一次鼠标点击（按下后立即释放）。nx/ny 为界面相对坐标（0~1），"
            "button=0 左键、1 右键。AbridgeMap 右键菜单在 mouseReleased 时打开，本工具已同时调用 clicked 与 released。"
        ),
        "inputSchema": {
            "type": "object",
            "properties": {
                "nx": {"type": "number", "description": "界面横向相对坐标（0=最左，1=最右）。", "minimum": 0, "maximum": 1},
                "ny": {"type": "number", "description": "界面纵向相对坐标（0=最上，1=最下）。", "minimum": 0, "maximum": 1},
                "button": {
                    "type": "integer",
                    "description": "鼠标按键：0=左键（默认），1=右键。",
                    "default": 0,
                    "minimum": 0,
                    "maximum": 1,
                },
            },
            "required": ["nx", "ny"],
        },
    },
    {
        "name": "ui_scroll",
        "description": "在当前打开的界面里滚动鼠标滚轮（nx/ny 为相对坐标，amount 为正向上滚动）。用于地图连续缩放、面板列表滚动等。",
        "inputSchema": {
            "type": "object",
            "properties": {
                "nx": {"type": "number", "description": "界面横向相对坐标（0~1）。", "minimum": 0, "maximum": 1},
                "ny": {"type": "number", "description": "界面纵向相对坐标（0~1）。", "minimum": 0, "maximum": 1},
                "amount": {"type": "number", "description": "滚动量，默认 1.0（正数向上滚 / 放大）。", "default": 1.0},
            },
            "required": ["nx", "ny"],
        },
    },
    {
        "name": "ui_drag",
        "description": "在当前打开的界面里按住左键从 (nx1,ny1) 拖拽到 (nx2,ny2)（相对坐标 0~1），用于拖动 AbridgeMap 地图或滑块。",
        "inputSchema": {
            "type": "object",
            "properties": {
                "nx1": {"type": "number", "description": "起点横向相对坐标（0~1）。", "minimum": 0, "maximum": 1},
                "ny1": {"type": "number", "description": "起点纵向相对坐标（0~1）。", "minimum": 0, "maximum": 1},
                "nx2": {"type": "number", "description": "终点横向相对坐标（0~1）。", "minimum": 0, "maximum": 1},
                "ny2": {"type": "number", "description": "终点纵向相对坐标（0~1）。", "minimum": 0, "maximum": 1},
                "steps": {
                    "type": "integer",
                    "description": "拖动过程的插值步数，默认 8，范围 1~60。",
                    "default": 8,
                    "minimum": 1,
                    "maximum": 60,
                },
            },
            "required": ["nx1", "ny1", "nx2", "ny2"],
        },
    },
    {
        "name": "list_blueprints",
        "description": (
            "读取投影模组（Litematica）当前已加载的全部投影放置（placement），返回可用性、当前选中投影，"
            "以及每个投影的序号/名称/原点/子区域数/是否启用与显示。配合 start_build 使用。"
        ),
        "inputSchema": {"type": "object", "properties": {}},
    },
    {
        "name": "start_build",
        "description": (
            "开始建筑施工：读取投影模组中已加载的蓝图，按投影逐格放置/拆除方块，自动寻路到可达站位，"
            "缺料时自动去已标记的补给箱取料并通过现有合成链路补齐材料，已存在的方块会自动跳过（支持断点续建）。"
            "可用 index/name/id 选择投影（省略则使用当前选中投影），也可用 auto_supply/allow_break/ignore_state 临时覆盖施工选项。"
            "启动后用 build_status 查看进度，stop_build 停止。需要已安装 Litematica + MaLiLib。"
        ),
        "inputSchema": {
            "type": "object",
            "properties": {
                "index": {"type": "integer", "description": "要建造的投影序号（来自 list_blueprints，从 0 开始）。"},
                "name": {"type": "string", "description": "按投影名称选择（可包含匹配）。"},
                "id": {"type": "string", "description": "按投影放置 UUID 选择。"},
                "auto_supply": {"type": "boolean", "description": "缺料时是否自动去标记补给箱取料/合成。"},
                "allow_break": {"type": "boolean", "description": "是否允许拆除挡路的错误方块。"},
                "ignore_state": {"type": "boolean", "description": "是否只按方块类型判断完成、忽略朝向等方块状态。"},
                "auto_mine": {"type": "boolean", "description": "缺料时是否自动启动当前挖矿配置补料（最多一轮，用矿种过滤）。"},
            },
        },
    },
    {
        "name": "stop_build",
        "description": "停止当前建筑施工任务（保留世界状态，下次重新开始会自动跳过已完成方块）。",
        "inputSchema": {"type": "object", "properties": {}},
    },
    {
        "name": "pause_build",
        "description": "暂停当前建筑施工任务（保留目标/账本/脚手架，不结束任务），返回 build_status。",
        "inputSchema": {"type": "object", "properties": {}},
    },
    {
        "name": "resume_build",
        "description": "恢复已暂停的建筑施工任务（清暂停/缺料快照/GivenUp 冷却后重新评估），返回 build_status。",
        "inputSchema": {"type": "object", "properties": {}},
    },
    {
        "name": "build_status",
        "description": (
            "查询建筑施工状态：是否正在施工、当前阶段/目标、已处理/总数、已放置/拆除/跳过/已存在数量、"
            "当前投影名称、材料需求与背包缺口、自动补给状态等。"
        ),
        "inputSchema": {"type": "object", "properties": {}},
    },
    {
        "name": "minimap_action",
        "description": (
            "触发 AbridgeMap 地图 / AutoBridge 地图叠加操作并返回按钮号与最新 minimap 统计。"
            "button：0=地图回中玩家；1=切换地形/群系显示模式；2=切换区块网格；3=缩放步进；4=切换实体雷达；"
            "5=切换路径叠加；6=切换性能统计叠加。默认 0。"
        ),
        "inputSchema": {
            "type": "object",
            "properties": {
                "button": {
                    "type": "integer",
                    "description": "操作编号 0~6（0 回中、1 显示模式、2 区块网格、3 缩放、4 雷达、5 路径叠加、6 统计叠加），默认 0。",
                    "default": 0,
                    "minimum": 0,
                    "maximum": 6,
                },
            },
        },
    },
]

TOOL_NAMES = {tool["name"] for tool in TOOLS}


# --------------------------------------------------------------------------- #
# JSON-RPC / MCP 处理
# --------------------------------------------------------------------------- #

def _error_response(req_id: Any, code: int, message: str) -> Dict[str, Any]:
    return {"jsonrpc": "2.0", "id": req_id, "error": {"code": code, "message": message}}


def _tool_error(message: str) -> Dict[str, Any]:
    return {"content": [{"type": "text", "text": message}], "isError": True}


def _tool_success(result: Any) -> Dict[str, Any]:
    try:
        text = json.dumps(result, ensure_ascii=False)
    except (TypeError, ValueError) as exc:
        text = "null" if result is None else str(result)
        _log("工具结果无法序列化为 JSON（%s），已降级为字符串。" % exc)
    return {"content": [{"type": "text", "text": text}], "isError": False}


def _initialize_result(params: Dict[str, Any]) -> Dict[str, Any]:
    client_version = params.get("protocolVersion")
    if isinstance(client_version, str) and client_version.strip():
        protocol_version = client_version.strip()
    else:
        protocol_version = DEFAULT_PROTOCOL_VERSION
    return {
        "protocolVersion": protocol_version,
        "capabilities": {"tools": {}},
        "serverInfo": {"name": SERVER_NAME, "version": SERVER_VERSION},
        "instructions": INSTRUCTIONS,
    }


def _call_tool(params: Dict[str, Any]) -> Dict[str, Any]:
    name = params.get("name")
    if not isinstance(name, str) or not name.strip():
        raise JsonRpcError(-32602, "Invalid params: 'name' 必须是非空字符串")
    name = name.strip()

    arguments = params.get("arguments")
    if arguments is None:
        arguments = {}
    elif not isinstance(arguments, dict):
        raise JsonRpcError(-32602, "Invalid params: 'arguments' 必须是 JSON 对象")

    if name not in TOOL_NAMES:
        return _tool_error("未知工具：%s。可用工具：%s" % (name, ", ".join(sorted(TOOL_NAMES))))

    try:
        result = call_bridge(name, arguments)
    except BridgeError as exc:
        return _tool_error(str(exc))
    except Exception as exc:  # 兜底：绝不让异常冒出导致服务退出
        _log("调用工具 %s 时出现未预期异常：%s: %s" % (name, type(exc).__name__, exc))
        return _tool_error("调用工具 %s 时发生未预期错误：%s: %s" % (name, type(exc).__name__, exc))
    return _tool_success(result)


def handle_message(message: Any) -> Optional[Dict[str, Any]]:
    """处理一条 JSON-RPC 消息；返回响应对象，通知或无需回复时返回 None。"""
    if not isinstance(message, dict):
        return _error_response(None, -32600, "Invalid Request: 期望一个 JSON 对象")

    if "id" not in message:
        # 通知（notification）：不回复。包括 notifications/initialized、notifications/cancelled 等。
        return None

    req_id = message.get("id")
    method = message.get("method")
    if not isinstance(method, str) or not method:
        return _error_response(req_id, -32600, "Invalid Request: 缺少 method")

    params = message.get("params")
    if params is not None and not isinstance(params, dict):
        return _error_response(req_id, -32602, "Invalid params: params 必须是 JSON 对象")
    params = params if isinstance(params, dict) else {}

    try:
        if method == "initialize":
            result: Any = _initialize_result(params)
        elif method == "ping":
            result = {}
        elif method == "tools/list":
            result = {"tools": TOOLS}
        elif method == "tools/call":
            result = _call_tool(params)
        else:
            return _error_response(req_id, -32601, "Method not found: %s" % method)
    except JsonRpcError as exc:
        return _error_response(req_id, exc.code, exc.message)
    except Exception as exc:
        _log("处理请求 %s 时出现未预期异常：%s: %s" % (method, type(exc).__name__, exc))
        return _error_response(req_id, -32603, "Internal error: %s: %s" % (type(exc).__name__, exc))

    return {"jsonrpc": "2.0", "id": req_id, "result": result}


# --------------------------------------------------------------------------- #
# stdio 主循环
# --------------------------------------------------------------------------- #

def _write_response(payload: Dict[str, Any]) -> None:
    """写出一行 UTF-8 JSON 并立即 flush（直接写 bytes，避免 Windows 的 CRLF 转换）。"""
    data = json.dumps(payload, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    out = sys.stdout.buffer
    out.write(data + b"\n")
    out.flush()


def serve() -> int:
    _configure_stderr()
    _log("启动 %s v%s（Python %s，PID %d）" % (SERVER_NAME, SERVER_VERSION, sys.version.split()[0], os.getpid()))
    stdin = sys.stdin.buffer

    while True:
        try:
            line = stdin.readline()
        except KeyboardInterrupt:
            _log("收到 KeyboardInterrupt，退出。")
            return 0
        except Exception as exc:
            _log("读取 stdin 失败：%s: %s" % (type(exc).__name__, exc))
            return 1
        if not line:
            _log("stdin 已关闭（EOF），退出。")
            return 0

        stripped = line.strip()
        if not stripped:
            continue

        try:
            text = stripped.decode("utf-8", errors="replace")
        except Exception as exc:  # 理论上不会发生（errors="replace"）
            _log("解码输入失败：%s" % exc)
            text = ""
        if text.startswith("\ufeff"):
            text = text[1:]

        try:
            message = json.loads(text)
        except ValueError as exc:
            _log("收到非法 JSON：%s" % exc)
            response: Optional[Dict[str, Any]] = _error_response(None, -32700, "Parse error: %s" % exc)
        else:
            try:
                response = handle_message(message)
            except Exception as exc:  # 双保险：任何意外都不能让循环中断
                _log("handle_message 未预期异常：%s: %s" % (type(exc).__name__, exc))
                if isinstance(message, dict) and "id" in message:
                    response = _error_response(message.get("id"), -32603, "Internal error: %s: %s" % (type(exc).__name__, exc))
                else:
                    response = None

        if response is None:
            continue
        try:
            _write_response(response)
        except (BrokenPipeError, ValueError, OSError) as exc:
            _log("写入 stdout 失败（客户端可能已断开）：%s: %s" % (type(exc).__name__, exc))
            return 0


def main() -> int:
    try:
        return serve()
    except KeyboardInterrupt:
        return 0


if __name__ == "__main__":
    sys.exit(main())
