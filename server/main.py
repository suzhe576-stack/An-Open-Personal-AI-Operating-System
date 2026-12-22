#!/usr/bin/env python3
"""
Desk Hub V1 — 局域网联调服务 (FastAPI)

职责：
  1. 接收手机端 POST /presence 上报的在场状态（IDLE_PRESENT / AWAY / RETURNED / RETURN_PENDING / MUTED_PHYSICAL）
  2. 维护 LATEST_HANDOFF 队列（断点交接包）与手动注入接口，方便先不接真实 Agent 跑通闭环
  3. 预留钩子：收到 AWAY 触发后台任务接管；收到 RETURNED/RETURN_PENDING 返回最新断点摘要
  4. 把状态写进 desk_hub_state.json，服务重启不丢断点
  5. 提供 /ws WebSocket 实时广播（手机端可选用，V1 默认走 HTTP 响应携带断点）
  6. 提供 /status 调试页与 /health 健康检查

启动：
  cd desk-hub-v1/server
  python3 -m pip install -r requirements.txt
  python3 -m uvicorn main:app --host 0.0.0.0 --port 8787

手机端配置：电脑局域网 IP（如 192.168.1.20） + 端口 8787
"""

from __future__ import annotations

import json
import os
import re
import subprocess
import sys
import threading
import time
from pathlib import Path
from typing import Any, Optional

from fastapi import FastAPI, WebSocket, WebSocketDisconnect
from fastapi.responses import JSONResponse
from pydantic import BaseModel, Field

import command_worker

APP_VERSION = "1.4.0"
BASE_DIR = Path(__file__).resolve().parent
STATE_FILE = BASE_DIR / "desk_hub_state.json"
COMMANDS_FILE = BASE_DIR / "voice_commands.json"
# 执行端分工：workbuddy = 手机只分类/传话，WorkBuddy 会话负责理解与执行（默认）；
# openclaw = 由本机 openclaw agent 直接执行（备用/无人值守）。
EXECUTOR = os.environ.get("DESKHUB_EXECUTOR", "workbuddy").lower()

# 语音里点名「豆包 / doubao」→ 本机豆包 Work CLI；点名 WorkBuddy → 收件箱流程；
# 都没点名 → 看 DESKHUB_DEFAULT_AGENT（默认 doubao，改 workbuddy 可一键回退）
DOUBAO_RE = re.compile(r"(?:让|叫|请|麻烦)?\s*(?:豆包|doubao)", re.IGNORECASE)
WORKBUDDY_RE = re.compile(
    r"(?:让|叫|请|麻烦)?\s*(?:workbuddy|work\s*buddy|沃克巴迪|工作伙伴)", re.IGNORECASE
)
DEFAULT_AGENT = os.environ.get("DESKHUB_DEFAULT_AGENT", "doubao").strip().lower()


def strip_agent_wake(text: str) -> str:
    """去掉唤醒用的 Agent 名称，只留真正要做的事；去掉后太短就保留原话（如「打开workbuddy」）。"""
    cleaned = re.sub(r"\s+", " ", WORKBUDDY_RE.sub(" ", DOUBAO_RE.sub(" ", text)))
    cleaned = cleaned.strip(" \t，,。、：:；;！!？?…—")
    return cleaned if len(cleaned) >= 4 else text


def pick_agent(text: str) -> str:
    """doubao | workbuddy —— 显式点名优先，否则用默认执行者。"""
    if DOUBAO_RE.search(text):
        return "doubao"
    if WORKBUDDY_RE.search(text):
        return "workbuddy"
    return "doubao" if DEFAULT_AGENT == "doubao" else "workbuddy"

# ---- AWAY 自动任务（巡检网站 + 写 5 篇博客） -------------------------------
AWAY_WORKER = BASE_DIR / "away_worker.py"
AWAY_JOBS_DIR = BASE_DIR.parent / "away-jobs"
AWAY_COOLDOWN_SEC = float(os.environ.get("AWAY_COOLDOWN_SEC", "90"))
AWAY_JOB: dict[str, Any] = {
    "status": "idle",      # idle | running | done | failed | skipped
    "started_at": 0,
    "finished_at": 0,
    "pid": 0,
    "log": "",
    "reason": "",
    "detail": "",
}
_away_lock = threading.Lock()
_away_last_start = 0.0

# ---- 语音指令（手机自然语言 → openclaw agent 执行） ------------------------
VOICE_COMMANDS: dict[str, dict[str, Any]] = {}
_voice_lock = threading.Lock()          # 串行执行，避免多个 agent 同时改文件
_voice_order: list[str] = []

# ----------------------------------------------------------------------------
# 状态定义
# ----------------------------------------------------------------------------
STATE_IDLE_PRESENT = "IDLE_PRESENT"      # 在座、无断点
STATE_AWAY = "AWAY"                      # 离开超过阈值
STATE_RETURNED = "RETURNED"              # 离座后回到座位（兼容别名）
STATE_RETURN_PENDING = "RETURN_PENDING"  # 回座且存在断点，等待确认
STATE_MUTED_PHYSICAL = "MUTED_PHYSICAL"  # 物理遮挡 / 静音

VALID_STATES = {
    STATE_IDLE_PRESENT,
    STATE_AWAY,
    STATE_RETURNED,
    STATE_RETURN_PENDING,
    STATE_MUTED_PHYSICAL,
}

# ----------------------------------------------------------------------------
# 内存状态（同时持久化到 desk_hub_state.json）
# ----------------------------------------------------------------------------
state: dict[str, Any] = {
    "device_id": "rn8-desk-01",
    "device_state": "IDLE_PRESENT",
    "reason": "",
    "muted": False,
    "last_seen": 0,                 # 最后一次收到任意上报的 Unix 时间戳
    "away_since": 0,                # 最近一次进入 AWAY 的时间戳
    "returned_at": 0,               # 最近一次回座时间戳
    "allow_background_takeover": False,
    "latest_handoff": {             # 断点交接包
        "has_handoff": False,
        "summary": "",
        "pending_count": 0,
        "injected_at": 0,
    },
    "events": [],                   # 最近事件日志（最多保留 200 条）
}


def _save_state() -> None:
    """把状态落盘，服务重启后保留未处理的断点。"""
    try:
        STATE_FILE.write_text(
            json.dumps(state, ensure_ascii=False, indent=2), encoding="utf-8"
        )
    except OSError as exc:  # 落盘失败不影响主流程
        print(f"[warn] 写状态文件失败: {exc}")


def _load_state() -> None:
    """启动时恢复状态（断点队列不丢）。"""
    if STATE_FILE.exists():
        try:
            data = json.loads(STATE_FILE.read_text(encoding="utf-8"))
            if isinstance(data, dict):
                for key in ("device_id", "latest_handoff", "muted", "reason"):
                    if key in data:
                        state[key] = data[key]
                state["device_state"] = STATE_IDLE_PRESENT
                state["allow_background_takeover"] = False
                print(f"[info] 已从 {STATE_FILE.name} 恢复断点状态")
        except (OSError, json.JSONDecodeError) as exc:
            print(f"[warn] 读取状态文件失败，使用默认状态: {exc}")

    if COMMANDS_FILE.exists():
        try:
            data = json.loads(COMMANDS_FILE.read_text(encoding="utf-8"))
            if isinstance(data, dict) and isinstance(data.get("commands"), dict):
                VOICE_COMMANDS.clear()
                VOICE_COMMANDS.update(data["commands"])
                _voice_order[:] = [i for i in data.get("order", []) if i in VOICE_COMMANDS]
                print(f"[info] 已从 {COMMANDS_FILE.name} 恢复 {len(VOICE_COMMANDS)} 条指令")
        except (OSError, json.JSONDecodeError) as exc:
            print(f"[warn] 读取指令文件失败: {exc}")


def _save_commands() -> None:
    """把收件箱指令落盘，重启后 queued / brief 不丢。"""
    try:
        COMMANDS_FILE.write_text(
            json.dumps({"order": _voice_order, "commands": VOICE_COMMANDS}, ensure_ascii=False, indent=2),
            encoding="utf-8",
        )
    except OSError as exc:
        print(f"[warn] 写指令文件失败: {exc}")


def _log_event(event: str, payload: dict[str, Any]) -> None:
    entry = {"ts": int(time.time()), "event": event, "payload": payload}
    state["events"].append(entry)
    # 只保留最近 200 条
    if len(state["events"]) > 200:
        state["events"] = state["events"][-200:]
    print(f"[event] {event} {json.dumps(payload, ensure_ascii=False)}")


# ----------------------------------------------------------------------------
# 请求 / 响应模型
# ----------------------------------------------------------------------------
class PresenceReport(BaseModel):
    device_id: str = Field(default="rn8-desk-01")
    state: str = Field(description="IDLE_PRESENT | AWAY | RETURNED | RETURN_PENDING | MUTED_PHYSICAL")
    reason: str = Field(default="")
    muted: bool = Field(default=False)
    ts: int = Field(default=0)


class PresenceResponse(BaseModel):
    has_handoff: bool = False
    summary: str = ""
    pending_count: int = 0
    server_ts: int = 0
    allow_background_takeover: bool = False
    state_echo: str = ""


class HandoffInject(BaseModel):
    summary: str
    pending_count: int = Field(default=1, ge=0)


class CommandRequest(BaseModel):
    device_id: str = Field(default="rn8-desk-01")
    text: str = Field(..., min_length=1, max_length=4000)


class ControlMessage(BaseModel):
    type: str                       # e.g. "ping" / "inject" / "clear"
    payload: dict[str, Any] = Field(default_factory=dict)


# ----------------------------------------------------------------------------
# WebSocket 广播（可选通道）
# ----------------------------------------------------------------------------
class ConnectionManager:
    def __init__(self) -> None:
        self.active: list[WebSocket] = []

    async def connect(self, ws: WebSocket) -> None:
        await ws.accept()
        self.active.append(ws)

    def disconnect(self, ws: WebSocket) -> None:
        if ws in self.active:
            self.active.remove(ws)

    async def broadcast(self, message: dict[str, Any]) -> None:
        dead: list[WebSocket] = []
        text = json.dumps(message, ensure_ascii=False)
        for ws in self.active:
            try:
                await ws.send_text(text)
            except Exception:
                dead.append(ws)
        for ws in dead:
            self.disconnect(ws)


manager = ConnectionManager()

# ----------------------------------------------------------------------------
# FastAPI 应用
# ----------------------------------------------------------------------------
app = FastAPI(
    title="Desk Hub V1 Local Bridge",
    version=APP_VERSION,
    description="桌面协调中枢局域网联调服务",
)

_load_state()


# ---- 预留钩子 ---------------------------------------------------------------
def _watch_away_worker(proc: subprocess.Popen, log_path: Path) -> None:
    rc = proc.wait()
    AWAY_JOB["finished_at"] = int(time.time())
    if rc == 0:
        AWAY_JOB["status"] = "done"
        AWAY_JOB["detail"] = "巡检 + 5 篇博客 + 部署包完成"
        _log_event("AWAY_JOB_DONE", {"rc": rc, "report": str(log_path)})
    else:
        AWAY_JOB["status"] = "failed"
        AWAY_JOB["detail"] = f"worker 退出码 {rc}"
        _log_event("AWAY_JOB_FAILED", {"rc": rc, "log": str(log_path)})


def _launch_away_worker(reason: str) -> None:
    """收到 AWAY 时在后台启动 away_worker.py（不阻塞 presence 响应）。"""
    global _away_last_start
    with _away_lock:
        if AWAY_JOB["status"] == "running":
            _log_event("AWAY_JOB_SKIP", {"why": "already_running"})
            return
        now = time.time()
        if now - _away_last_start < AWAY_COOLDOWN_SEC:
            _log_event("AWAY_JOB_SKIP", {"why": "cooldown", "remain": round(AWAY_COOLDOWN_SEC - (now - _away_last_start), 1)})
            return
        _away_last_start = now
        AWAY_JOBS_DIR.mkdir(parents=True, exist_ok=True)
        log_path = AWAY_JOBS_DIR / f"worker-{time.strftime('%Y%m%d-%H%M%S')}.log"
        log_f = open(log_path, "ab")
        env = os.environ.copy()
        env["OIL_SITE_DIR"] = env.get("OIL_SITE_DIR", "/Users/zhesu/WorkBuddy/2026-12-15-11-01-36/oil-gallery-tracking-deploy")
        env["DESK_HUB_SERVER"] = env.get("DESK_HUB_SERVER", f"http://127.0.0.1:{env.get('DESK_HUB_PORT', '8787')}")
        try:
            proc = subprocess.Popen(
                [sys.executable, str(AWAY_WORKER), "--reason", reason],
                stdout=log_f,
                stderr=subprocess.STDOUT,
                env=env,
                start_new_session=True,
            )
        except Exception as exc:  # noqa: BLE001
            AWAY_JOB.update(status="failed", detail=f"启动失败: {exc}")
            _log_event("AWAY_JOB_FAILED", {"error": str(exc)})
            return
        AWAY_JOB.update(
            status="running",
            started_at=int(now),
            finished_at=0,
            pid=proc.pid,
            log=str(log_path),
            reason=reason,
            detail="巡检网站 + 写 5 篇博客中…",
        )
        _log_event("AWAY_JOB_START", {"pid": proc.pid, "reason": reason, "log": str(log_path)})
        threading.Thread(target=_watch_away_worker, args=(proc, log_path), daemon=True).start()


def hook_on_away(device_id: str, reason: str) -> None:
    """收到 AWAY：允许后台接管，并启动自动任务（巡检网站 + 写 5 篇博客）。"""
    state["allow_background_takeover"] = True
    state["away_since"] = int(time.time())
    _log_event("HOOK_ON_AWAY", {"device_id": device_id, "reason": reason})
    print(f"[hook] 后台任务接管已允许（device={device_id}, reason={reason}）")
    _launch_away_worker(reason)


def hook_on_return(device_id: str) -> None:
    """
    预留钩子：收到用户回座时调用。
    V1 仅记录；后续可在这里触发摘要生产（把离开期间 Agent 的结果压缩成 3 句话）。
    """
    state["allow_background_takeover"] = False
    state["returned_at"] = int(time.time())
    _log_event("HOOK_ON_RETURN", {"device_id": device_id})


def _handoff_payload() -> dict[str, Any]:
    handoff = state["latest_handoff"]
    return {
        "has_handoff": bool(handoff.get("has_handoff")),
        "summary": handoff.get("summary", ""),
        "pending_count": int(handoff.get("pending_count", 0)),
    }


# ---- 端点 -------------------------------------------------------------------
@app.get("/health")
def health() -> dict[str, Any]:
    return {"ok": True, "service": "desk-hub-bridge", "version": APP_VERSION, "ts": int(time.time())}


@app.post("/presence", response_model=PresenceResponse)
async def report_presence(report: PresenceReport) -> PresenceResponse:
    """手机端状态上报。响应里直接带回最新断点包（若适用）。"""
    normalized = report.state.strip().upper()
    if normalized not in VALID_STATES:
        return JSONResponse(  # type: ignore[return-value]
            status_code=400,
            content={"detail": f"不支持的 state: {report.state}，允许: {sorted(VALID_STATES)}"},
        )

    now = int(time.time())
    prev_state = state["device_state"]
    state["device_id"] = report.device_id or state["device_id"]
    state["device_state"] = normalized
    state["reason"] = report.reason
    state["muted"] = bool(report.muted)
    state["last_seen"] = now

    # 只在状态真正切换时触发钩子，避免心跳重复触发 AWAY 钩子
    if normalized == STATE_AWAY:
        if prev_state != STATE_AWAY:
            hook_on_away(state["device_id"], report.reason)
    elif normalized in (STATE_RETURNED, STATE_RETURN_PENDING, STATE_IDLE_PRESENT):
        if prev_state in (STATE_AWAY, STATE_RETURNED) and normalized != prev_state:
            hook_on_return(state["device_id"])

    # 响应里是否携带断点：
    # - 离开（AWAY）时不推，避免没人看；
    # - muted（物理遮挡/静音）时不推，尊重静音；
    # - 回座/待确认/在座时把最新断点带回去（无断点则 has_handoff=false）。
    handoff = _handoff_payload()
    if normalized == STATE_AWAY or report.muted:
        handoff = {"has_handoff": False, "summary": "", "pending_count": handoff["pending_count"]}

    _log_event(
        "PRESENCE",
        {
            "device_id": state["device_id"],
            "state": normalized,
            "reason": report.reason,
            "muted": report.muted,
            "client_ts": report.ts,
        },
    )
    _save_state()
    await manager.broadcast(
        {"type": "presence", "state": normalized, "server_ts": now, **handoff}
    )

    return PresenceResponse(
        has_handoff=handoff["has_handoff"],
        summary=handoff["summary"],
        pending_count=handoff["pending_count"],
        server_ts=now,
        allow_background_takeover=state["allow_background_takeover"],
        state_echo=normalized,
    )


@app.post("/handoff/inject")
async def inject_handoff(body: HandoffInject) -> dict[str, Any]:
    """手动注入测试断点（先不接真实 Agent 也能跑通闭环）。"""
    now = int(time.time())
    state["latest_handoff"] = {
        "has_handoff": True,
        "summary": body.summary.strip(),
        "pending_count": int(body.pending_count),
        "injected_at": now,
    }
    _log_event("HANDOFF_INJECT", state["latest_handoff"])
    _save_state()
    await manager.broadcast({"type": "handoff_injected", **state["latest_handoff"]})
    return {"ok": True, "handoff": state["latest_handoff"]}


@app.get("/handoff")
def get_handoff() -> dict[str, Any]:
    """读取当前断点包。"""
    return {"ok": True, **state["latest_handoff"]}


@app.post("/handoff/ack")
async def ack_handoff() -> dict[str, Any]:
    """
    手机端播报完后确认已读，清空断点。
    （手机端也允许“跳过”——同样调这个接口。）
    """
    state["latest_handoff"] = {
        "has_handoff": False,
        "summary": "",
        "pending_count": 0,
        "injected_at": 0,
    }
    _log_event("HANDOFF_ACK", {})
    _save_state()
    await manager.broadcast({"type": "handoff_acked"})
    return {"ok": True}


@app.get("/status")
def status() -> dict[str, Any]:
    """完整调试状态。"""
    return {
        "ok": True,
        "device_id": state["device_id"],
        "device_state": state["device_state"],
        "reason": state["reason"],
        "muted": state["muted"],
        "last_seen": state["last_seen"],
        "away_since": state["away_since"],
        "returned_at": state["returned_at"],
        "allow_background_takeover": state["allow_background_takeover"],
        "latest_handoff": state["latest_handoff"],
        "away_job": AWAY_JOB,
        "events": state["events"][-20:],
        "server_ts": int(time.time()),
    }


@app.get("/jobs")
def jobs() -> dict[str, Any]:
    """AWAY 自动任务状态 + 最近一次完成结果（away-jobs/latest.json）。"""
    latest: dict[str, Any] = {}
    latest_file = AWAY_JOBS_DIR / "latest.json"
    if latest_file.exists():
        try:
            latest = json.loads(latest_file.read_text(encoding="utf-8"))
        except (OSError, json.JSONDecodeError):
            latest = {}
    tail = ""
    if AWAY_JOB.get("log") and Path(AWAY_JOB["log"]).exists():
        try:
            tail = Path(AWAY_JOB["log"]).read_text(encoding="utf-8", errors="replace")[-1200:]
        except OSError:
            tail = ""
    return {"ok": True, "job": AWAY_JOB, "latest": latest, "log_tail": tail}


# ---- 语音指令端点 -----------------------------------------------------------
def _run_voice_command(cmd_id: str, text: str, executor: str = "openclaw") -> None:
    """线程内执行：openclaw agent 或 豆包 CLI，完成后把结果写入断点包。"""
    job = VOICE_COMMANDS[cmd_id]
    with _voice_lock:
        job["status"] = "running"
        job["executor"] = executor
        job["started_at"] = int(time.time())
        _log_event("COMMAND_START", {"id": cmd_id, "executor": executor, "text": text[:200]})
        try:
            runner = command_worker.run_doubao if executor == "doubao" else command_worker.run_command
            res = runner(text, cmd_id)
            job["status"] = "done" if res.get("ok") else "failed"
            job["result"] = res.get("result", "")
            job["rc"] = res.get("rc", 0)
            job["needs_attention"] = bool(res.get("needs_attention", not res.get("ok")))
            job["blocker"] = res.get("blocker", "")
        except Exception as exc:  # noqa: BLE001
            job["status"] = "failed"
            job["result"] = f"执行失败: {exc}"
            job["rc"] = -3
            job["needs_attention"] = True
            job["blocker"] = "执行失败"
        job["finished_at"] = int(time.time())
        summary = (job.get("result") or "").strip()[:600]
        if summary:
            state["latest_handoff"] = {
                "has_handoff": True,
                "summary": summary,
                "pending_count": int(state["latest_handoff"].get("pending_count", 0)) + 1,
                "injected_at": int(time.time()),
            }
        _log_event(
            "COMMAND_DONE",
            {"id": cmd_id, "status": job["status"], "rc": job.get("rc", 0)},
        )
        _save_state()


@app.post("/command")
async def create_command(body: CommandRequest) -> dict[str, Any]:
    """手机语音识别出的自然语言指令入口：入队后立即返回 command id。"""
    text = body.text.strip()
    if not text:
        return JSONResponse(status_code=400, content={"ok": False, "detail": "指令为空"})  # type: ignore[return-value]

    cmd_id = f"c{int(time.time() * 1000) % 10_000_000:07d}"
    while cmd_id in VOICE_COMMANDS:
        cmd_id = f"c{int(time.time() * 1000) % 10_000_000:07d}"
    now = int(time.time())
    VOICE_COMMANDS[cmd_id] = {
        "id": cmd_id,
        "device_id": body.device_id,
        "text": text,
        "status": "queued",
        "result": "",
        "rc": 0,
        "needs_attention": False,
        "blocker": "",
        "awaiting_confirmation": False,
        "auto_ack": False,
        "brief": "",
        "confirm_note": "",
        "created_at": now,
        "started_at": 0,
        "finished_at": 0,
    }
    _voice_order.append(cmd_id)
    if len(_voice_order) > 50:
        for old in _voice_order[:-50]:
            VOICE_COMMANDS.pop(old, None)
        _voice_order[:] = _voice_order[-50:]

    _log_event("COMMAND_RECEIVED", {"id": cmd_id, "text": text[:200]})

    # 路由：显式点名优先，否则默认执行者（默认豆包）
    agent = pick_agent(text)
    if agent == "doubao":
        job = VOICE_COMMANDS[cmd_id]
        job.update({
            "status": "queued",
            "executor": "doubao",
            "awaiting_confirmation": False,
            "auto_ack": False,
        })
        _log_event("COMMAND_ROUTE", {"id": cmd_id, "executor": "doubao"})
        _save_commands()
        threading.Thread(
            target=_run_voice_command,
            args=(cmd_id, strip_agent_wake(text), "doubao"),
            daemon=True,
        ).start()
        return {"ok": True, "id": cmd_id, "status": "queued", "executor": "doubao"}

    text = strip_agent_wake(text)

    if EXECUTOR == "workbuddy":
        # 常驻监听层秒回执：手机立刻有反馈，不会因为会话未打开而误报"不在线"；
        # 真正的意图反推与选项由 WorkBuddy 上线后覆盖 brief 补推。
        ack = f"已收到：{text[:60]}。我先记下，等 WorkBuddy 想清楚后给你具体建议。"
        job = VOICE_COMMANDS[cmd_id]
        job.update({
            "status": "brief",
            "awaiting_confirmation": True,
            "auto_ack": True,
            "brief": ack,
            "result": ack,
        })
        _log_event("COMMAND_AUTO_ACK", {"id": cmd_id, "executor": "workbuddy"})
        _save_commands()
        return {"ok": True, "id": cmd_id, "status": "brief", "executor": "workbuddy", "auto_ack": True}
    _save_commands()
    threading.Thread(
        target=_run_voice_command, args=(cmd_id, text), daemon=True
    ).start()
    return {"ok": True, "id": cmd_id, "status": "queued", "executor": "openclaw"}


@app.get("/command/pending-brief")
def get_pending_brief() -> dict[str, Any]:
    """手机启动/恢复时拉取最近一条待确认的需求建议，实现漏收补推。"""
    for cmd_id in reversed(_voice_order):
        job = VOICE_COMMANDS.get(cmd_id)
        if job and job.get("status") == "brief" and job.get("awaiting_confirmation") and not job.get("auto_ack"):
            return {
                "ok": True,
                "id": cmd_id,
                "text": job.get("text", ""),
                "brief": job.get("brief") or job.get("result", ""),
            }
    return {"ok": True, "id": "", "text": "", "brief": ""}


@app.get("/inbox")
def get_inbox() -> dict[str, Any]:
    """WorkBuddy 拉取待处理指令（按时间正序，只含 queued）。"""
    items = [
        VOICE_COMMANDS[i] for i in _voice_order
        if i in VOICE_COMMANDS and (
            VOICE_COMMANDS[i]["status"] == "queued"
            or (VOICE_COMMANDS[i]["status"] == "brief" and VOICE_COMMANDS[i].get("auto_ack"))
        )
    ]
    return {"ok": True, "executor": EXECUTOR, "count": len(items), "commands": items}


class CommandResult(BaseModel):
    status: str = "done"             # done | failed | brief（需求反推与建议，等待手机确认）
    result: str = ""
    needs_attention: bool = False


@app.post("/command/{cmd_id}/complete")
async def complete_command(cmd_id: str, body: CommandResult) -> dict[str, Any]:
    """WorkBuddy 回填：done/failed 为执行结果，brief 为需求理解与建议（等待确认）。"""
    with _voice_lock:
        job = VOICE_COMMANDS.get(cmd_id)
        if not job:
            return JSONResponse(status_code=404, content={"ok": False, "detail": "command not found"})  # type: ignore[return-value]
        status = body.status if body.status in ("done", "failed", "brief") else "done"
        job["status"] = status
        job["result"] = body.result.strip() or ("已完成" if status == "done" else "执行失败")
        job["needs_attention"] = bool(body.needs_attention) if status != "brief" else False
        job["awaiting_confirmation"] = status == "brief"
        job["blocker"] = "" if status in ("done", "brief") else job["result"][:120]
        job["finished_at"] = int(time.time())
        if not job["started_at"]:
            job["started_at"] = job["finished_at"]
        if status == "brief":
            job["brief"] = job["result"]
            job["auto_ack"] = False
            job["started_at"] = 0
            job["finished_at"] = 0
    _log_event("COMMAND_DONE" if status != "brief" else "COMMAND_BRIEF",
               {"id": cmd_id, "status": status, "executor": "workbuddy"})
    if status != "brief":
        summary = job["result"][:600]
        if summary:
            state["latest_handoff"] = {
                "has_handoff": True,
                "summary": summary,
                "pending_count": int(state["latest_handoff"].get("pending_count", 0)) + 1,
                "injected_at": int(time.time()),
            }
    _save_state()
    _save_commands()
    return {"ok": True, **job}


class ConfirmBody(BaseModel):
    confirmed: bool = True
    note: str = ""


@app.post("/command/{cmd_id}/confirm")
async def confirm_brief(cmd_id: str, body: ConfirmBody) -> dict[str, Any]:
    """手机对 WorkBuddy 的需求建议做确认/否决：确认则重新入队执行，否决则关闭。"""
    with _voice_lock:
        job = VOICE_COMMANDS.get(cmd_id)
        if not job:
            return JSONResponse(status_code=404, content={"ok": False, "detail": "command not found"})  # type: ignore[return-value]
        if job.get("status") != "brief":
            return JSONResponse(status_code=400, content={"ok": False, "detail": "command is not awaiting confirmation"})  # type: ignore[return-value]
        if job.get("auto_ack"):
            return JSONResponse(status_code=409, content={"ok": False, "detail": "等待 WorkBuddy 反推，暂不能确认"})  # type: ignore[return-value]
        note = body.note.strip()[:400]
        if body.confirmed:
            job["status"] = "queued"
            job["awaiting_confirmation"] = False
            job["confirm_note"] = note
            job["result"] = ""
            job["started_at"] = 0
            job["finished_at"] = 0
            job["needs_attention"] = False
        else:
            job["status"] = "failed"
            job["awaiting_confirmation"] = False
            job["result"] = "已按你的要求放弃这条建议"
            job["needs_attention"] = False
            job["finished_at"] = int(time.time())
    _log_event("COMMAND_CONFIRMED" if body.confirmed else "COMMAND_DISMISSED",
               {"id": cmd_id, "note": note[:120]})
    _save_state()
    _save_commands()
    return {"ok": True, **job}


@app.get("/command/{cmd_id}")
def get_command(cmd_id: str) -> dict[str, Any]:
    """查询单条语音指令的状态与结果（手机轮询）。"""
    job = VOICE_COMMANDS.get(cmd_id)
    if not job:
        return JSONResponse(status_code=404, content={"ok": False, "detail": "command not found"})  # type: ignore[return-value]
    return {"ok": True, **job}


@app.get("/commands")
def list_commands() -> dict[str, Any]:
    """最近语音指令列表（最新在前）。"""
    items = [VOICE_COMMANDS[i] for i in reversed(_voice_order) if i in VOICE_COMMANDS]
    return {"ok": True, "count": len(items), "commands": items[:20]}


@app.post("/control")
async def control(msg: ControlMessage) -> dict[str, Any]:
    """通用控制：debug 用。type=ping 返回 pong；type=clear_handoff 清空断点。"""
    if msg.type == "ping":
        return {"ok": True, "pong": True, "ts": int(time.time())}
    if msg.type == "clear_handoff":
        return await ack_handoff()
    return {"ok": False, "detail": f"未知 type: {msg.type}"}


@app.websocket("/ws")
async def websocket_endpoint(ws: WebSocket) -> None:
    """可选 WebSocket 通道：连接后先推当前状态，后续事件实时广播。"""
    await manager.connect(ws)
    try:
        await ws.send_text(
            json.dumps(
                {
                    "type": "hello",
                    "server_ts": int(time.time()),
                    "device_state": state["device_state"],
                    "latest_handoff": state["latest_handoff"],
                },
                ensure_ascii=False,
            )
        )
        while True:
            raw = await ws.receive_text()
            try:
                data = json.loads(raw)
            except json.JSONDecodeError:
                await ws.send_text(json.dumps({"type": "error", "detail": "invalid json"}))
                continue
            if data.get("type") == "ping":
                await ws.send_text(json.dumps({"type": "pong", "ts": int(time.time())}))
    except WebSocketDisconnect:
        manager.disconnect(ws)


@app.on_event("startup")
async def _on_startup() -> None:
    print("=" * 60)
    print(f"Desk Hub V1 联调服务已启动  v{APP_VERSION}")
    print("  POST /presence        手机状态上报")
    print("  POST /handoff/inject  注入测试断点")
    print("  GET  /handoff         查看断点")
    print("  POST /handoff/ack     确认/清空断点")
    print("  POST /command         语音指令（自然语言 → 本机 agent 执行）")
    print("  GET  /command/{id}    查询指令状态与结果")
    print("  GET  /commands        最近指令列表")
    print("  GET  /status          完整调试状态")
    print("  WS   /ws              WebSocket 广播")
    print("=" * 60)


if __name__ == "__main__":
    import uvicorn

    host = os.environ.get("DESK_HUB_HOST", "0.0.0.0")
    port = int(os.environ.get("DESK_HUB_PORT", "8787"))
    uvicorn.run(app, host=host, port=port)
