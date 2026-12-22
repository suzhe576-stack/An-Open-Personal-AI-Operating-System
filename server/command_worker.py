#!/usr/bin/env python3
"""
Desk Hub 语音指令执行器

把手机端语音识别出的自然语言指令交给本机 openclaw agent 执行（它有 shell / 文件工具）。
- 每条指令使用独立 session，互不污染
- 统一附带工作区 / 油画站点 / WorkBuddy 路径等上下文
- 返回可直接播报的中文总结
"""

from __future__ import annotations

import os
import re
import subprocess
import time
import uuid
from pathlib import Path

WORKSPACE = Path(
    os.environ.get("DESK_HUB_WORKSPACE", "/Users/zhesu/WorkBuddy/2026-12-17-17-49-03")
)
SITE_DIR = Path(
    os.environ.get(
        "OIL_SITE_DIR",
        "/Users/zhesu/WorkBuddy/2026-12-15-11-01-36/oil-gallery-tracking-deploy",
    )
)
OPENCLAW_BIN = os.environ.get("OPENCLAW_BIN", "openclaw")
AGENT_TIMEOUT = int(os.environ.get("COMMAND_TIMEOUT", "600"))

# ---- 豆包 Work CLI（本地电脑侧） -------------------------------------------
DOUBAO_BIN = os.environ.get(
    "DOUBAO_BIN", str(Path.home() / ".npm-global" / "bin" / "doubao")
)
DOUBAO_TIMEOUT = int(os.environ.get("DOUBAO_TIMEOUT", str(AGENT_TIMEOUT)))
DOUBAO_MODEL = os.environ.get("DOUBAO_MODEL", "").strip()
DOUBAO_EFFORT = os.environ.get("DOUBAO_EFFORT", "").strip()
# ask_always / ask_risky / always_allow —— 无人值守要真跑通通常用 always_allow，风险自负
DOUBAO_PERMISSION = os.environ.get("DOUBAO_PERMISSION_MODE", "ask_risky").strip()

DOUBAO_CONTEXT = f"""你是用户 macOS 电脑上的执行助手，可以用 shell 和文件工具直接操作这台电脑。
用户正在电脑外，通过手机语音发来一条自然语言指令，请直接执行，不要反问。

已知路径与环境：
- 工作区：{WORKSPACE}
- 油画独立站源码（纯静态 HTML）：{SITE_DIR}

规则：
- 只做指令要求的事，不要做无关改动。
- 缺少关键信息就直说缺什么，不要瞎编。
- 没真正做成时，回复以「未完成：」开头并说明原因。
- 最终只输出不超过 3 句中文总结：做了什么、产物路径、是否需要下一步操作。"""

SYSTEM_CONTEXT = f"""你是用户电脑（macOS）上的执行助手，可以用 shell 和文件工具直接操作这台电脑。
用户通过手机语音发来一条自然语言指令，请直接执行，不要反问（用户不在电脑前，无法回复）。

已知路径与环境：
- 工作区：{WORKSPACE}
- 油画独立站源码（纯静态 HTML）：{SITE_DIR}
  · 部署方式：把改动的文件打 zip 后由用户手动上传到 Cloudflare Worker
  · 写博客：在 {SITE_DIR}/blog/ 下新增英文 HTML 文章，沿用现有文章模板（含 title / description / JSON-LD / FAQ），
    并更新 {SITE_DIR}/blog/index.html 与 {SITE_DIR}/sitemap.xml，最后在 {SITE_DIR.parent} 下打包 zip
- WorkBuddy 桌面 App：/Applications/WorkBuddy.app，可用 `open -a WorkBuddy` 打开
- 如果指令提到"上传视频"：先在本机常见目录（~/Desktop、~/Downloads、~/Movies、{WORKSPACE}）搜索视频文件，确认后再操作；找不到就说明没找到

规则：
- 只做指令要求的事，不要做无关改动。
- 如果缺少关键信息（找不到文件、需要登录等），不要瞎编，直接说明缺什么。
- 重要：只要任务没有真正做成，最终回复必须以「未完成：」开头，后接具体原因（例如缺哪个文件、需要登录哪个平台）；只有确实做成了才直接写结果。
- 完成后用不超过 3 句中文总结：做了什么、产物路径、是否需要用户下一步操作。
- 最终回复只输出这段中文总结，不要输出工具调用过程。"""


def build_prompt(text: str) -> str:
    return f"{SYSTEM_CONTEXT}\n\n用户指令：\n{text}"


# 明确表示"没做成/做不了"的措辞（用于给手机端发失败提醒）
BLOCKER_PATTERNS = [
    r"找不到|没找到|未找到",
    r"未完成[:：]|无法完成|无法执行|没能完成|不能完成|做不到|未能完成",
    r"需要登录|未登录|需要授权|没有权限|无权限|需要你(确认|提供|操作)",
    r"无法访问|不可达|连接失败",
    r"执行失败|出错了|报错|运行失败|超时",
    r"缺少(关键)?(信息|文件|权限|参数)",
    r"需要确定|需要明确|待确认|无法判断.*哪",
    r"不支持(上传|发布|操作|视频)|(CLI|接口|工具).*不支持",
    r"⚠️|billing error|insufficient balance|run out of credits|out of credits|API key.{0,30}(余额|不足|失效|invalid|expired)",
    r"\b(not found|failed|cannot|couldn't|can't|unauthorized|login required|permission denied)\b",
]
BLOCKER_RE = re.compile("|".join(BLOCKER_PATTERNS), re.IGNORECASE)


def detect_blocker(text: str) -> str:
    """返回导致任务未能完成的短语；没有则返回空串。"""
    m = BLOCKER_RE.search(text or "")
    return m.group(0) if m else ""


def _clean_output(raw: str) -> str:
    """去掉 openclaw 的 [tools] 提示行与首尾空白。"""
    lines: list[str] = []
    for line in raw.splitlines():
        stripped = line.strip()
        if not stripped:
            continue
        if stripped.startswith("[tools]"):
            continue
        lines.append(line)
    return "\n".join(lines).strip()


def run_command(text: str, command_id: str | None = None) -> dict:
    """执行一条自然语言指令，返回结果字典。"""
    cmd_id = command_id or uuid.uuid4().hex[:12]
    started = int(time.time())
    prompt = build_prompt(text)
    args = [
        OPENCLAW_BIN,
        "agent",
        "--local",
        "--agent",
        "main",
        "--session-id",
        f"voice-{cmd_id}",
        "-m",
        prompt,
        "--timeout",
        str(AGENT_TIMEOUT),
    ]
    try:
        proc = subprocess.run(
            args,
            capture_output=True,
            text=True,
            timeout=AGENT_TIMEOUT + 60,
            cwd=str(WORKSPACE),
        )
        out = _clean_output(proc.stdout or "")
        err = _clean_output(proc.stderr or "")
        result = out or err or "(无输出)"
        blocker = detect_blocker(result)
        ok = proc.returncode == 0 and bool(out) and not blocker
        return {
            "id": cmd_id,
            "ok": ok,
            "rc": proc.returncode,
            "result": result,
            "needs_attention": not ok,
            "blocker": blocker,
            "started_at": started,
            "finished_at": int(time.time()),
        }
    except subprocess.TimeoutExpired:
        return {
            "id": cmd_id,
            "ok": False,
            "rc": -1,
            "result": f"执行超时（超过 {AGENT_TIMEOUT} 秒）",
            "needs_attention": True,
            "blocker": "执行超时",
            "started_at": started,
            "finished_at": int(time.time()),
        }
    except Exception as exc:  # noqa: BLE001
        return {
            "id": cmd_id,
            "ok": False,
            "rc": -2,
            "result": f"执行失败: {exc}",
            "needs_attention": True,
            "blocker": "执行失败",
            "started_at": started,
            "finished_at": int(time.time()),
        }


def _doubao_env() -> dict:
    """补上 node 与 npm 全局 bin 的 PATH，uvicorn 常驻进程里也可能缺。"""
    env = os.environ.copy()
    extra = [
        str(Path.home() / ".npm-global" / "bin"),
        "/usr/local/bin",
        "/opt/homebrew/bin",
    ]
    env["PATH"] = ":".join(extra + [env.get("PATH", "/usr/bin:/bin")])
    return env


def run_doubao(text: str, command_id: str | None = None) -> dict:
    """把指令交给本机豆包 Work CLI 执行（doubao -p - 走 stdin，免引号转义）。"""
    cmd_id = command_id or uuid.uuid4().hex[:12]
    started = int(time.time())
    prompt = f"{DOUBAO_CONTEXT}\n\n用户指令：\n{text}"

    args = [DOUBAO_BIN, "-p", "-", "-C", str(WORKSPACE)]
    if DOUBAO_MODEL:
        args += ["--model", DOUBAO_MODEL]
    if DOUBAO_EFFORT:
        args += ["--effort", DOUBAO_EFFORT]
    if DOUBAO_PERMISSION:
        args += ["--permission-mode", DOUBAO_PERMISSION]

    if not Path(DOUBAO_BIN).exists():
        return {
            "id": cmd_id, "ok": False, "rc": -4,
            "result": "未完成：没找到豆包 CLI，请先安装 @bytedance/doubao-cli 或设置 DOUBAO_BIN",
            "needs_attention": True, "blocker": "缺少豆包 CLI",
            "started_at": started, "finished_at": int(time.time()),
        }

    try:
        proc = subprocess.run(
            args,
            input=prompt,
            capture_output=True,
            text=True,
            timeout=DOUBAO_TIMEOUT + 60,
            cwd=str(WORKSPACE),
            env=_doubao_env(),
        )
        out = _clean_output(proc.stdout or "")
        err = _clean_output(proc.stderr or "")
        result = out or err or "(无输出)"
        if "login_required" in result or "未登录" in result:
            result = "未完成：豆包 CLI 还没登录，请在电脑终端执行 doubao login 扫码"
        blocker = detect_blocker(result)
        ok = proc.returncode == 0 and bool(out) and not blocker
        return {
            "id": cmd_id, "ok": ok, "rc": proc.returncode,
            "result": result, "needs_attention": not ok, "blocker": blocker,
            "started_at": started, "finished_at": int(time.time()),
        }
    except subprocess.TimeoutExpired:
        return {
            "id": cmd_id, "ok": False, "rc": -1,
            "result": f"执行超时（超过 {DOUBAO_TIMEOUT} 秒）",
            "needs_attention": True, "blocker": "执行超时",
            "started_at": started, "finished_at": int(time.time()),
        }
    except Exception as exc:  # noqa: BLE001
        return {
            "id": cmd_id, "ok": False, "rc": -2,
            "result": f"执行失败: {exc}",
            "needs_attention": True, "blocker": "执行失败",
            "started_at": started, "finished_at": int(time.time()),
        }


if __name__ == "__main__":
    import sys

    if len(sys.argv) < 2:
        print("用法: python3 command_worker.py '自然语言指令'")
        raise SystemExit(2)
    res = run_command(" ".join(sys.argv[1:]))
    print(res["result"])
    raise SystemExit(0 if res["ok"] else 1)
