#!/usr/bin/env bash
# 一键创建/推送 AmapHudBridge 到当前 GitHub 账号；token 仅通过环境变量传递，不落盘
set -euo pipefail
cd "$(dirname "$0")"

if [ -z "${GITHUB_TOKEN:-}" ]; then
  source /root/.codebuddy/skills/github-connector/scripts/get_token.sh github
fi

USER_JSON="$(curl -s -H "Authorization: Bearer ${GITHUB_TOKEN}" https://api.github.com/user)"
LOGIN="$(printf '%s' "$USER_JSON" | python3 -c 'import sys,json
try: print(json.load(sys.stdin).get("login",""))
except Exception: print("")')"
if [ -z "$LOGIN" ]; then
  echo "GitHub OAuth 授权已失效，请在 CodeBuddy 设置页面的「连接器」处重新授权 GitHub。" >&2
  exit 1
fi

REPO="AmapHudBridge"
curl -sf -o /dev/null -X POST \
  -H "Authorization: Bearer ${GITHUB_TOKEN}" \
  -H "Content-Type: application/json" \
  -d "{\"name\":\"${REPO}\",\"private\":false}" \
  https://api.github.com/user/repos || true

git remote remove origin >/dev/null 2>&1 || true
git remote add origin "https://oauth2:${GITHUB_TOKEN}@github.com/${LOGIN}/${REPO}.git"
cleanup() { git remote set-url origin "https://github.com/${LOGIN}/${REPO}.git" >/dev/null 2>&1 || true; }
trap cleanup EXIT
git push -u origin main
echo "已推送：https://github.com/${LOGIN}/${REPO}"
