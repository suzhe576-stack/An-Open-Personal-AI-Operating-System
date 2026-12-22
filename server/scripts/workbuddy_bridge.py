#!/usr/bin/env python3
"""WorkBuddy 与 Desk Hub 收件箱之间的小工具。

分工：手机端负责接收/传递/分类；WorkBuddy 负责反推真实需求、给建议、确认后分步执行。

标准四步：
  1. python workbuddy_bridge.py fetch                         # 拉取待办
  2. python workbuddy_bridge.py brief <id> --result "..."     # 回填「我理解你要的是 X，建议 A/B/C，说'就这么办'开始」
  3. 手机播报建议，用户说「就这么办」→ 服务端重新入队
  4. python workbuddy_bridge.py fetch                         # 再拉到带 confirm_note 的已确认任务
     python workbuddy_bridge.py complete <id> --status done --result "..."

其他：
  python workbuddy_bridge.py complete <id> --status failed --result "未完成：..." --attention
  python workbuddy_bridge.py dismiss <id>                     # 用户否决建议
"""
from __future__ import annotations

import argparse
import json
import sys
import urllib.error
import urllib.request

BASE = "http://127.0.0.1:8787"


def req(method: str, path: str, payload: dict | None = None) -> dict:
    data = json.dumps(payload, ensure_ascii=False).encode("utf-8") if payload is not None else None
    r = urllib.request.Request(
        BASE + path,
        data=data,
        method=method,
        headers={"Content-Type": "application/json"} if data else {},
    )
    try:
        with urllib.request.urlopen(r, timeout=8) as resp:
            return json.loads(resp.read().decode("utf-8"))
    except urllib.error.HTTPError as exc:
        return {"ok": False, "http": exc.code, "detail": exc.read().decode("utf-8", "replace")}
    except Exception as exc:  # noqa: BLE001
        return {"ok": False, "detail": str(exc)}


def main() -> None:
    ap = argparse.ArgumentParser()
    sub = ap.add_subparsers(dest="cmd", required=True)
    sub.add_parser("fetch")

    brief = sub.add_parser("brief")
    brief.add_argument("id")
    brief.add_argument("--result", required=True, help="需求理解 + 建议 + 确认提示，手机会语音播报")

    done = sub.add_parser("complete")
    done.add_argument("id")
    done.add_argument("--status", default="done", choices=["done", "failed"])
    done.add_argument("--result", required=True)
    done.add_argument("--attention", action="store_true")

    confirm = sub.add_parser("confirm")
    confirm.add_argument("id")
    confirm.add_argument("--note", default="")

    dismiss = sub.add_parser("dismiss")
    dismiss.add_argument("id")

    args = ap.parse_args()

    if args.cmd == "fetch":
        out = req("GET", "/inbox")
    elif args.cmd == "brief":
        out = req("POST", f"/command/{args.id}/complete", {
            "status": "brief",
            "result": args.result,
        })
    elif args.cmd == "confirm":
        out = req("POST", f"/command/{args.id}/confirm", {
            "confirmed": True,
            "note": args.note,
        })
    elif args.cmd == "dismiss":
        out = req("POST", f"/command/{args.id}/confirm", {"confirmed": False})
    else:
        out = req("POST", f"/command/{args.id}/complete", {
            "status": args.status,
            "result": args.result,
            "needs_attention": args.attention or args.status == "failed",
        })
    print(json.dumps(out, ensure_ascii=False, indent=2))
    if not out.get("ok"):
        sys.exit(1)


if __name__ == "__main__":
    main()
