#!/bin/zsh
# Desk Hub 电脑端常驻监听 + 自守护脚本
# 用法: ./scripts/start_server.sh   (可在任意目录执行)
# 说明: 监听 8787；若服务异常退出，watchdog 每 5 秒自动拉起。
set -e
DIR="$(cd "$(dirname "$0")/.." && pwd)"
PORT=8787
LOG=/tmp/deskhub_server.log

cd "$DIR"

if ! curl -s -m 3 "http://127.0.0.1:$PORT/health" >/dev/null 2>&1; then
  echo "[$(date '+%F %T')] launch server" >> "$LOG"
  "$DIR/.venv/bin/python" -m uvicorn main:app --host 0.0.0.0 --port $PORT >> "$LOG" 2>&1 &
fi
sleep 2
echo "Desk Hub 常驻监听 (端口 $PORT)"
curl -s -m 3 "http://127.0.0.1:$PORT/health" || true
echo
echo "局域网地址: http://$(ipconfig getifaddr en0 2>/dev/null || echo '<本机IP>'):$PORT"
echo "日志: $LOG"

# watchdog：服务挂了自动拉起
while true; do
  sleep 5
  if ! curl -s -m 3 "http://127.0.0.1:$PORT/health" >/dev/null 2>&1; then
    echo "[$(date '+%F %T')] watchdog restart" >> "$LOG"
    "$DIR/.venv/bin/python" -m uvicorn main:app --host 0.0.0.0 --port $PORT >> "$LOG" 2>&1 &
  fi
done
