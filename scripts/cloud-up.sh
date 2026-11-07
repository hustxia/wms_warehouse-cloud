#!/usr/bin/env bash
# 启动 WMS cloud 版全套运行环境：Nacos（单机）+ 6 个服务。
#
# 用法（Git Bash）：
#   bash scripts/cloud-up.sh          # 前台保活，Ctrl+C 结束（会连带结束子进程）
#   bash scripts/cloud-up.sh &        # 后台运行，用 scripts/cloud-down.sh 停止
#
# 两个必须显式指定的参数来自坑库《环境与工具链》N+7 / 《spring-boot-3》第 8 条：
#   1. 宿主会注入 SERVER_PORT（WorkBuddy 桌面端端口），Spring Boot 宽松绑定会拿它
#      覆盖 yml 的 server.port，导致服务抢端口启动失败 → 每个进程单独设 SERVER_PORT + --server.port。
#   2. 多网卡机器注册到 Nacos 的地址可能是虚拟网卡 IP，网关按该地址转发必 503
#      → 显式 --spring.cloud.nacos.discovery.ip=127.0.0.1。
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
JAVA_HOME="${JAVA_HOME:-/d/tool/jdk-21.0.12.1+1}"
NACOS_HOME="${NACOS_HOME:-/d/tool/nacos/nacos}"
LOG_DIR="${LOG_DIR:-/tmp/wms-cloud-logs}"
NACOS_ADDR="${NACOS_ADDR:-127.0.0.1:8848}"
mkdir -p "$LOG_DIR"

echo "JAVA_HOME=$JAVA_HOME"
echo "logs=$LOG_DIR"

# --- Nacos：已在跑就复用 ---
if curl -s --max-time 2 "http://127.0.0.1:8848/nacos/v1/console/health/readiness" | grep -q OK; then
  echo "Nacos 已在运行，复用"
else
  NACOS_WIN="$(cygpath -m "$NACOS_HOME")"
  echo "启动 Nacos（standalone）..."
  SERVER_PORT=8848 "$JAVA_HOME/bin/java" \
    -Xms512m -Xmx512m -Xmn256m \
    -Dnacos.standalone=true \
    -Dloader.path="$NACOS_WIN/plugins,$NACOS_WIN/plugins/health,$NACOS_WIN/plugins/cmdb,$NACOS_WIN/plugins/selector" \
    -Dnacos.home="$NACOS_WIN" \
    -jar "$NACOS_HOME/target/nacos-server.jar" \
    --server.port=8848 \
    --spring.config.additional-location="file:$NACOS_WIN/conf/" \
    --logging.config="$NACOS_WIN/conf/nacos-logback.xml" \
    nacos.nacos -m standalone > "$LOG_DIR/nacos.log" 2>&1 &
  echo $! > "$LOG_DIR/nacos.pid"
  curl -s --retry 45 --retry-delay 2 --retry-connrefused \
    "http://127.0.0.1:8848/nacos/v1/console/health/readiness" > /dev/null
  echo "Nacos ready"
fi

start_service() {
  local mod="$1" port="$2"
  if netstat -ano | grep -q ":$port .*LISTENING"; then
    echo "$mod ($port) 已在运行，跳过"
    return
  fi
  SERVER_PORT="$port" "$JAVA_HOME/bin/java" -jar "$ROOT/$mod/target/$mod.jar" \
    --server.port="$port" \
    --spring.cloud.nacos.discovery.server-addr="$NACOS_ADDR" \
    --spring.cloud.nacos.discovery.ip=127.0.0.1 \
    > "$LOG_DIR/$mod.log" 2>&1 &
  echo $! > "$LOG_DIR/$mod.pid"
  echo "已拉起 $mod ($port) pid=$!"
}

start_service wms-system    8141
start_service wms-master    8142
start_service wms-inbound   8143
start_service wms-outbound  8144
start_service wms-inventory 8145
start_service wms-gateway   8100

echo "等待 6 个服务注册到 Nacos ..."
count=0
for i in $(seq 1 90); do
  count=$(curl -s --max-time 3 "http://127.0.0.1:8848/nacos/v1/ns/service/list?pageNo=1&pageSize=20" \
    | grep -o 'wms-[a-z]*' | sort -u | wc -l)
  [ "$count" -ge 6 ] && break
  sleep 1
done
echo "注册服务数：$count"
echo "启动完成。可执行：node scripts/e2e-cloud.mjs"
echo "（本脚本保持前台以托管子进程；停止用 scripts/cloud-down.sh）"
wait
