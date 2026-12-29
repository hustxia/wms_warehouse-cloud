#!/usr/bin/env bash
# 启动 WMS cloud 版全套运行环境：Nacos（单机）+ 6 个服务。
#
# 用法（Git Bash，建议在自己开的终端里前台跑，别交给会话后台进程——
#       会话/对话结束时后台进程会被回收，页面立刻全部「请求失败」）：
#   bash scripts/cloud-up.sh --with-web   # 一键：Nacos + 6 服务 + 前端 9040，Ctrl+C 全停
#   bash scripts/cloud-up.sh              # 只起后端（前端另行 npm run dev）
#   bash scripts/cloud-up.sh &            # 后台运行，用 scripts/cloud-down.sh 停止
#
# 两个必须显式指定的参数来自坑库《环境与工具链》N+7 / 《spring-boot-3》第 8 条：
#   1. 宿主会注入 SERVER_PORT（WorkBuddy 桌面端端口），Spring Boot 宽松绑定会拿它
#      覆盖 yml 的 server.port，导致服务抢端口启动失败 → 每个进程单独设 SERVER_PORT + --server.port。
#   2. 多网卡机器注册到 Nacos 的地址可能是虚拟网卡 IP，网关按该地址转发必 503
#      → 显式 --spring.cloud.nacos.discovery.ip=127.0.0.1。
set -euo pipefail

WITH_WEB=0
for arg in "$@"; do
  case "$arg" in
    --with-web) WITH_WEB=1 ;;
  esac
done

ROOT="$(cd "$(dirname "$0")/.." && pwd)"

# V1.1 F-09：application.yml / @Value 里已经不带口令与内部令牌的默认值，
# 裸跑 java -jar 会明确报「缺少配置」并退出。这里显式注入**本地开发值**，
# 让一键启动仍然可用；生产部署请用环境变量覆盖，不要沿用下面这两个值。
export DB_PASSWORD="${DB_PASSWORD:-root}"
export APP_INTERNAL_TOKEN="${APP_INTERNAL_TOKEN:-wms-internal}"
# V2.0 F-01：事务消息。MQ_ENABLED=false 可整套回落 Feign 同步路径（没有 broker 的机器/回归用）
export MQ_ENABLED="${MQ_ENABLED:-true}"
export MQ_NAMESRV="${MQ_NAMESRV:-127.0.0.1:9876}"
echo "凭据注入：DB_PASSWORD / APP_INTERNAL_TOKEN（可用环境变量覆盖）｜MQ_ENABLED=$MQ_ENABLED"

# 宿主 JAVA_HOME 常是 Windows 路径（D:\tool\...），统一转 POSIX，避免 -Dloader.path 等参数混用
JAVA_HOME="$(cygpath -u "${JAVA_HOME:-/d/tool/jdk-21.0.12.1+1}")"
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

# --- RocketMQ（V2.0 F-01 事务消息）：9876 / 10911 没起就拉起 NameServer + Broker ---
# 为什么直接 java -cp 而不用 bin/mqnamesrv.cmd：.cmd 默认堆 4g~8g 且路径写死，
# 在 16G 笔记本上与 6 个服务 + Nacos 抢内存；这里压到 256m/512m，数据目录也独立。
ROCKETMQ_HOME="${ROCKETMQ_HOME:-/d/tool/rocketmq-5.3.1}"
ROCKETMQ_DATA="${ROCKETMQ_DATA:-/d/tool/rocketmq-data}"
if [ "$MQ_ENABLED" = "true" ] && [ -d "$ROCKETMQ_HOME" ]; then
  RMQ_WIN="$(cygpath -m "$ROCKETMQ_HOME")"
  DATA_WIN="$(cygpath -m "$ROCKETMQ_DATA")"
  mkdir -p "$ROCKETMQ_DATA/store"
  if netstat -ano | grep -q ":9876 .*LISTENING"; then
    echo "RocketMQ NameServer 已在运行，复用"
  else
    echo "启动 RocketMQ NameServer (9876) ..."
    ROCKETMQ_HOME="$RMQ_WIN" "$JAVA_HOME/bin/java" -Xms256m -Xmx256m \
      -cp "$RMQ_WIN/conf;$RMQ_WIN/lib/*" \
      org.apache.rocketmq.namesrv.NamesrvStartup \
      > "$LOG_DIR/rocketmq-namesrv.log" 2>&1 &
    echo $! > "$LOG_DIR/rocketmq-namesrv.pid"
    for i in $(seq 1 30); do
      netstat -ano | grep -q ":9876 .*LISTENING" && break
      sleep 1
    done
    netstat -ano | grep -q ":9876 .*LISTENING" && echo "NameServer ready" \
      || echo "WARN RocketMQ NameServer 未在 30s 内监听 9876，日志：$LOG_DIR/rocketmq-namesrv.log"
  fi
  if netstat -ano | grep -q ":10911 .*LISTENING"; then
    echo "RocketMQ Broker 已在运行，复用"
  else
    # 每次启动重写 broker.conf：数据目录跟随 ROCKETMQ_DATA，避免把 D 盘路径写死进仓库
    cat > "$ROCKETMQ_DATA/broker.conf" <<EOF
brokerClusterName = DefaultCluster
brokerName = broker-a
brokerId = 0
brokerIP1 = 127.0.0.1
listenPort = 10911
namesrvAddr = ${MQ_NAMESRV}
deleteWhen = 04
fileReservedTime = 48
brokerRole = ASYNC_MASTER
flushDiskType = ASYNC_FLUSH
storePathRootDir = ${DATA_WIN}/store
storePathCommitLog = ${DATA_WIN}/store/commitlog
autoCreateTopicEnable = true
autoCreateSubscriptionGroup = true
transactionTimeOut = 6000
transactionCheckInterval = 10000
transactionCheckMax = 15
EOF
    echo "启动 RocketMQ Broker (10911) ..."
    ROCKETMQ_HOME="$RMQ_WIN" "$JAVA_HOME/bin/java" -Xms512m -Xmx512m -Xmn256m \
      -cp "$RMQ_WIN/conf;$RMQ_WIN/lib/*" \
      org.apache.rocketmq.broker.BrokerStartup -c "$DATA_WIN/broker.conf" \
      > "$LOG_DIR/rocketmq-broker.log" 2>&1 &
    echo $! > "$LOG_DIR/rocketmq-broker.pid"
    for i in $(seq 1 40); do
      netstat -ano | grep -q ":10911 .*LISTENING" && break
      sleep 1
    done
    netstat -ano | grep -q ":10911 .*LISTENING" && echo "Broker ready" \
      || echo "WARN RocketMQ Broker 未在 40s 内监听 10911，日志：$LOG_DIR/rocketmq-broker.log"
  fi
  # 预建 topic：autoCreateTopicEnable 要等第一条消息才建主题，消费端在主题出现前发现不了路由
  # （rebalance 周期 20s），首次事务消息会被拖到 ~10s 后才消费，awaitConsumed 窗口等不到就降级了。
  # 注意 Git Bash 下 bin/mqadmin 脚本拼的是冒号 classpath 会 ClassNotFound，这里直接 java 分号类路径调。
  if netstat -ano | grep -q ":10911 .*LISTENING"; then
    echo "预创建 topic WMS_INVENTORY_EVENT ..."
    ROCKETMQ_HOME="$RMQ_WIN" "$JAVA_HOME/bin/java" -Xms128m -Xmx256m \
      -cp "$RMQ_WIN/conf;$RMQ_WIN/lib/*" \
      org.apache.rocketmq.tools.command.MQAdminStartup \
      updateTopic -n "$MQ_NAMESRV" -c DefaultCluster -t WMS_INVENTORY_EVENT \
      > "$LOG_DIR/rocketmq-topic.log" 2>&1 || true
    grep -q "create topic.*success" "$LOG_DIR/rocketmq-topic.log" \
      && echo "topic ready" || echo "WARN 预创建 topic 未确认，日志：$LOG_DIR/rocketmq-topic.log"
  fi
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
start_service wms-pda       8146
start_service wms-gateway   8100

echo "等待 7 个服务注册到 Nacos ..."
count=0
for i in $(seq 1 90); do
  # 服务还没注册时 grep -o 无匹配返回 1；pipefail + set -e 会把整个脚本杀掉
  # （连带宿主回收所有子进程 → 页面全部「请求失败」）。这里显式吞掉非 0 退出码。
  count=$( { curl -s --max-time 3 "http://127.0.0.1:8848/nacos/v1/ns/service/list?pageNo=1&pageSize=20" \
    | grep -o 'wms-[a-z]*' | sort -u | wc -l; } || true )
  count=${count:-0}
  # 不能用 `[ ... ] && break`：条件为假时整个列表返回 1，set -e 同样会退出
  if [ "$count" -ge 7 ]; then
    break
  fi
  sleep 1
done
echo "注册服务数：$count"

if [ "$WITH_WEB" = "1" ]; then
  # 前端源码默认取仓库内 wms-web/（V4.0 起随云仓仓库同仓发布）；
  # 老布局（兄弟目录 wms_warehouse-web）作为回退，WEB_DIR 可显式覆盖。
  if [ -z "${WEB_DIR:-}" ]; then
    if [ -d "$ROOT/wms-web" ]; then WEB_DIR="$ROOT/wms-web"; else WEB_DIR="$ROOT/../wms_warehouse-web"; fi
  fi
  if netstat -ano | grep -q ":9040 .*LISTENING"; then
    echo "前端 dev server (9040) 已在运行，跳过"
  else
    echo "启动前端 dev server (9040) ..."
    # 坑库《环境与工具链》N+3：宿主注入的 NODE_OPTIONS shim 会让 npm 构建失败，必须清空
    ( cd "$WEB_DIR" && NODE_OPTIONS= npm run dev ) > "$LOG_DIR/web.log" 2>&1 &
    echo $! > "$LOG_DIR/web.pid"
    echo "前端已拉起，日志：$LOG_DIR/web.log"
  fi
fi

echo "启动完成。可执行：node scripts/e2e-cloud.mjs"
echo "页面：http://127.0.0.1:9040  网关：http://127.0.0.1:8100"
echo "（本脚本保持前台以托管子进程；停止用 scripts/cloud-down.sh --with-nacos）"
wait
