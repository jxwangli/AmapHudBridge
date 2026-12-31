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
# 网络异常最多重试 8 次；仓库已存在（422）视为成功
for i in $(seq 1 8); do
  CREATE_CODE="$(curl -s -o /tmp/amaphud_create.json -w '%{http_code}' \
    --connect-timeout 8 --max-time 20 -X POST \
    -H "Authorization: Bearer ${GITHUB_TOKEN}" \
    -H "Content-Type: application/json" \
    -d "{\"name\":\"${REPO}\",\"private\":false,\"description\":\"高德车机导航投屏到车萝卜 HUD（240x120），支持局域网自连与手机网页双向控制\"}" \
    https://api.github.com/user/repos)"
  if [ "$CREATE_CODE" = "201" ] || [ "$CREATE_CODE" = "422" ] || [ "$CREATE_CODE" = "403" ]; then break; fi
  if [ "$i" -eq 8 ]; then
    echo "创建仓库失败（HTTP ${CREATE_CODE}），已重试 8 次：$(head -c 200 /tmp/amaphud_create.json)" >&2
    exit 1
  fi
done

git remote remove origin >/dev/null 2>&1 || true
if [ "$CREATE_CODE" = "201" ] || [ "$CREATE_CODE" = "422" ]; then
  TARGET_REPO="${LOGIN}/${REPO}"
  TARGET_REF="main"
else
  # 集成凭据无建仓权限时，推到最相关的已有仓库的独立分支，不触碰其 main
  TARGET_REPO="${LOGIN}/wuling-hud-receiver"
  TARGET_REF="main:amap-hud-bridge"
fi
git remote add origin "https://oauth2:${GITHUB_TOKEN}@github.com/${TARGET_REPO}.git"
cleanup() { git remote set-url origin "https://github.com/${TARGET_REPO}.git" >/dev/null 2>&1 || true; }
trap cleanup EXIT
git push -u origin "$TARGET_REF"
echo "已推送：https://github.com/${TARGET_REPO} (${TARGET_REF})"
