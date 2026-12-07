#!/bin/bash
# 推送代码到 GitLab
#
# 认证说明（实测得出）：
#   1. 该 GitLab 实例的 SSH 端口是 3022，不是默认的 22
#   2. 外网域名 pa.master336.cn:3022 不可达，必须走内网 192.168.1.6:3022
#   3. 密钥需提前部署到 /root/.ssh/id_rsa 并 chmod 600
#
# 用法: bash scripts/push.sh
set -e
source /opt/env.sh

REPO_URL="ssh://git@192.168.1.6:3022/share/java-demo-spring-cloud-gateway.git"
export GIT_SSH_COMMAND="ssh -o StrictHostKeyChecking=no -o IdentitiesOnly=yes -i /root/.ssh/id_rsa"

cd "$(dirname "$0")/.."

if [ ! -d .git ]; then
  git init -q
fi

git config user.name "Kevin"
git config user.email "kevin@example.com"
git branch -M main

git add -A
if git diff --cached --quiet; then
  echo "没有需要提交的变更"
else
  git commit -q -m "${1:-feat: 更新 Spring Cloud Gateway 演示工程}"
fi

git remote remove origin 2>/dev/null || true
git remote add origin "$REPO_URL"

echo "=== 推送 ==="
git push -u origin main 2>&1 | tail -10

echo ""
echo "=== 远端状态 ==="
git ls-remote origin 2>&1 | head -3
