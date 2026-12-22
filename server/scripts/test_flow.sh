#!/usr/bin/env bash
# Desk Hub V1 — 一键 curl 模拟测试脚本
# 用法：bash scripts/test_flow.sh [HOST] [PORT]
#   默认 HOST=127.0.0.1 PORT=8787
# 覆盖：健康检查 → 注入断点 → AWAY 上报 → 回座 RETURNED 取断点 → ack 清空 → 物理静音 → 状态检查

set -euo pipefail

HOST="${1:-127.0.0.1}"
PORT="${2:-8787}"
BASE="http://${HOST}:${PORT}"

say() { printf '\n\033[1;36m== %s ==\033[0m\n' "$1"; }
jq_or_cat() { if command -v jq >/dev/null 2>&1; then jq .; else cat; fi; }

say "1) 健康检查 GET /health"
curl -sf "${BASE}/health" | jq_or_cat

say "2) 注入一条测试断点 POST /handoff/inject"
curl -sf -X POST "${BASE}/handoff/inject" \
  -H 'Content-Type: application/json' \
  -d '{"summary":"你离开的 18 分钟里，接口联调已完成；邮件草稿卡在收件人确认。现在要继续吗？","pending_count":1}' | jq_or_cat

say "3) 模拟离开 AWAY（此时不应携带断点）POST /presence"
curl -sf -X POST "${BASE}/presence" \
  -H 'Content-Type: application/json' \
  -d '{"device_id":"rn8-desk-01","state":"AWAY","reason":"no_face_300s","muted":false,"ts":1766334200}' | jq_or_cat

say "4) 模拟回座 RETURNED（应返回 has_handoff=true + summary）POST /presence"
curl -sf -X POST "${BASE}/presence" \
  -H 'Content-Type: application/json' \
  -d '{"device_id":"rn8-desk-01","state":"RETURNED","reason":"face_detected","muted":false,"ts":1766334218}' | jq_or_cat

say "5) 模拟物理遮挡/静音 MUTED_PHYSICAL（应返回 has_handoff=false）POST /presence"
curl -sf -X POST "${BASE}/presence" \
  -H 'Content-Type: application/json' \
  -d '{"device_id":"rn8-desk-01","state":"MUTED_PHYSICAL","reason":"proximity_cover","muted":true,"ts":1766334230}' | jq_or_cat

say "6) 确认/跳过断点 POST /handoff/ack"
curl -sf -X POST "${BASE}/handoff/ack" | jq_or_cat

say "7) 查看完整状态 GET /status"
curl -sf "${BASE}/status" | jq_or_cat

say "测试完成 ✅"
