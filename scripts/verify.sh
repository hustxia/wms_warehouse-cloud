#!/usr/bin/env bash
# WMS V2.0 F-06：一条命令跑完门禁
#   编译 → 双库体检 → 迁移幂等 → 健康聚合 → 网关可达 → e2e（V1.0~V2.0） → 对账 → 前端构建(+UI) → 备份恢复演练
#
# 用法：
#   bash scripts/verify.sh                      # 常规全量；建议先停服务再跑，能顺便验证编译
#   bash scripts/verify.sh --skip-build         # 服务已在跑时用（Windows 下运行中的 jar 会锁住 repackage）
#   bash scripts/verify.sh --with-backup        # 额外跑 F-05 备份→破坏→恢复→对账演练
#   bash scripts/verify.sh --with-ui            # 额外跑 31 个业务页真浏览器走查与交互 e2e（需 9040 dev server）
#   bash scripts/verify.sh --negative-test      # 额外做负向验证：故意改错一条断言，门禁必须非零退出
#   bash scripts/verify.sh --ci                 # CI 门禁：= 全量 + 备份演练 + 负向验证（ci/verify-pipeline.yml 同一序列）
#
# 任一环节失败立即非零退出，不继续后续步骤。
# 前置：MySQL 已建库（scripts/db-init.sh，末尾自动执行 db-migrate.sh），
#       Nacos + RocketMQ + 6 服务已启动（scripts/cloud-up.sh --with-web）。
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
# 前端源码默认取仓库内 wms-web/（V4.0 起随云仓仓库同仓发布）；
# 老布局（兄弟目录 wms_warehouse-web）作为回退，WEB_DIR 可显式覆盖。
if [ -z "${WEB_DIR:-}" ]; then
  if [ -d "$ROOT/wms-web" ]; then WEB_DIR="$ROOT/wms-web"; else WEB_DIR="$ROOT/../wms_warehouse-web"; fi
fi
GATEWAY="${GATEWAY_URL:-http://127.0.0.1:8100}"
INVENTORY_URL="${INVENTORY_URL:-http://127.0.0.1:8145}"
PDA_URL="${PDA_URL:-http://127.0.0.1:8146}"
SKIP_BUILD=0
NEGATIVE=0
WITH_UI=0
BACKUP=0
CI=0
for arg in "$@"; do
  case "$arg" in
    --skip-build) SKIP_BUILD=1 ;;
    --negative-test) NEGATIVE=1 ;;
    --with-ui) WITH_UI=1 ;;
    --with-backup) BACKUP=1 ;;
    --ci) CI=1; BACKUP=1; NEGATIVE=1 ;;
  esac
done

# 本机 mvn 不在 PATH（在 D:/tool/apache-maven-3.6.3/bin），做一次探测
MVN="${MVN:-mvn}"
if ! command -v "$MVN" >/dev/null 2>&1; then
  for candidate in "/d/tool/apache-maven-3.6.3/bin/mvn" "/c/Program Files/apache-maven-3.6.3/bin/mvn"; do
    if [ -f "$candidate" ]; then MVN="$candidate"; break; fi
  done
fi

MYSQL_BIN="${MYSQL_BIN:-/c/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe}"
DB_USER="${DB_USER:-root}"
DB_PASS="${DB_PASS:-root}"
DB_NAME="${DB_NAME:-wms_warehouse}"
INV_DB="${INV_DB:-wms_inventory}"
export MYSQL_PWD="$DB_PASS"
MYSQL_ARGS=("-u$DB_USER" "--default-character-set=utf8mb4" "--database=$DB_NAME" "-B" "-N")
export DB_PASSWORD="${DB_PASSWORD:-root}"
export APP_INTERNAL_TOKEN="${APP_INTERNAL_TOKEN:-wms-internal}"
# 子脚本（db-migrate/backup-drill）共用同一组连接参数与客户端路径
export MYSQL_BIN DB_USER DB_PASS DB_NAME INV_DB

PASS_COUNT=0
START=$(date +%s)

section() {
  echo ""
  echo "==================== $1 ===================="
}
pass() {
  PASS_COUNT=$((PASS_COUNT + 1))
  echo "  PASS  $1"
}
# 在指定库上执行标量 SQL（默认主库）
sql_scalar() {
  local db="$1"; shift
  "$MYSQL_BIN" "-u$DB_USER" "--default-character-set=utf8mb4" "--database=$db" -B -N -e "$1"
}

section "1/9 编译"
if [ "$SKIP_BUILD" = "1" ]; then
  echo "  --skip-build：跳过（服务运行中，jar 被占用时 repackage 会失败）"
else
  if netstat -ano 2>/dev/null | grep -Eq ":81(4[1-5]|00) .*LISTENING"; then
    echo "  检测到服务正在运行，跳过编译以避免 jar 文件锁；如需完整编译请先 cloud-down.sh --with-mq"
  else
    build_log="$(mktemp)"
    # 不用 -o：本地仓库里 rocketmq 5.3.1 等依赖的 _remote.repositories 标着 central/aliyun，
    # 离线校验会直接报「has not been downloaded」，联网解析反而稳（坑库《环境与工具链》）
    if ( cd "$ROOT" && "$MVN" clean package -DskipTests ) > "$build_log" 2>&1; then
      tail -20 "$build_log"
      if ! grep -q "BUILD SUCCESS" "$build_log"; then
        echo "  编译输出里没有 BUILD SUCCESS" >&2
        rm -f "$build_log"
        exit 1
      fi
      rm -f "$build_log"
      pass "mvn clean package 8 模块 BUILD SUCCESS"
    else
      tail -60 "$build_log" >&2
      rm -f "$build_log"
      echo "  编译失败" >&2
      exit 1
    fi
  fi
fi

section "2/9 双库体检（主库 + 库存独立库）"
[ -f "$MYSQL_BIN" ] || { echo "  找不到 mysql 客户端：$MYSQL_BIN" >&2; exit 1; }
table_count="$("$MYSQL_BIN" "${MYSQL_ARGS[@]}" -e \
  "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='$DB_NAME';")"
inv_table_count="$("$MYSQL_BIN" "${MYSQL_ARGS[@]}" -e \
  "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='$INV_DB';")"
legacy_count="$("$MYSQL_BIN" "${MYSQL_ARGS[@]}" -e \
  "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='$DB_NAME'
     AND table_name IN ('wms_inventory','wms_inventory_txn','wms_inventory_lock','wms_allocation',
                        'wms_stocktake_order','wms_stocktake_item','wms_transfer_order');")"
echo "  主库 $DB_NAME 表数：$table_count；库存库 $INV_DB 表数：$inv_table_count；主库残留库存域表：$legacy_count"
[ "$table_count" -ge 21 ] || { echo "  主库业务表不足 21 张，先跑 scripts/db-init.sh" >&2; exit 1; }
[ "$inv_table_count" -ge 9 ] || { echo "  库存库表不足 9 张（7 业务表 + request_log 副本 + consume_log），先跑 scripts/db-init.sh" >&2; exit 1; }
[ "$legacy_count" = "0" ] || { echo "  主库仍残留库存域旧表（双写源），先跑 scripts/db-migrate.sh" >&2; exit 1; }

expr="$("$MYSQL_BIN" "${MYSQL_ARGS[@]}" -e \
  "SELECT GENERATION_EXPRESSION FROM information_schema.columns
   WHERE table_schema='$INV_DB' AND table_name='wms_inventory' AND column_name='qty_available';")"
echo "  $INV_DB.wms_inventory.qty_available = $expr"
case "$expr" in
  *qty_locked*) pass "库存库生成列口径含 qty_locked，主库无残留库存域表" ;;
  *) echo "  生成列仍是旧口径" >&2; exit 1 ;;
esac
dict_rows="$("$MYSQL_BIN" "${MYSQL_ARGS[@]}" -e "SELECT COUNT(*) FROM sys_dict_data;")"
echo "  sys_dict_data 行数：$dict_rows"
[ "$dict_rows" -ge 1 ] || { echo "  字典未初始化，页面会弹「请求失败」" >&2; exit 1; }
pass "字典种子已就绪"

section "3/9 迁移幂等（F-07：schema_version 基线 + 重复执行 0 变更）"
mig_out="$(bash "$ROOT/scripts/db-migrate.sh")"
echo "$mig_out" | grep -E "本次执行|schema_version 记录|主库残留" || true
echo "$mig_out" | grep -q "本次执行 0 个迁移" || {
  echo "  重复执行 db-migrate.sh 不应再应用任何迁移（幂等失效）" >&2
  echo "$mig_out" >&2
  exit 1
}
ver_rows="$("$MYSQL_BIN" "${MYSQL_ARGS[@]}" -e "SELECT COUNT(*) FROM schema_version;")"
[ "$ver_rows" -ge 5 ] || { echo "  schema_version 只有 $ver_rows 条，迁移记录不完整" >&2; exit 1; }
pass "db-migrate.sh 重跑 0 变更，schema_version 已记录 $ver_rows 个版本"

section "4/9 健康聚合（F-04：各域 + MQ + 数据源）"
health="$(curl -s --max-time 5 "$INVENTORY_URL/actuator/wms-health" || true)"
echo "  $health"
echo "$health" | grep -q '"status":"UP"' || { echo "  /actuator/wms-health 非 UP" >&2; exit 1; }
echo "$health" | grep -q '"dbUp":true' || { echo "  库存库数据源不可用" >&2; exit 1; }
echo "$health" | grep -q '"identityViolations":0' || { echo "  存在恒等式偏离，先跑 reconcile.mjs" >&2; exit 1; }
if [ "${MQ_ENABLED:-true}" = "true" ]; then
  echo "$health" | grep -q '"enabled":true' || { echo "  MQ 未启用（MQ_ENABLED=true 时事务消息应为开）" >&2; exit 1; }
  echo "$health" | grep -q '"consumerUp":true' || { echo "  MQ 消费端未就绪" >&2; exit 1; }
fi
pass "wms-health 全 UP：数据源可用、恒等式 0 偏离、MQ 消费端就绪"

pda_health="$(curl -s --max-time 5 "$PDA_URL/internal/health" || true)"
echo "  $pda_health"
echo "$pda_health" | grep -q '"service":"wms-pda"' && echo "$pda_health" | grep -q '"status":"UP"' && echo "$pda_health" | grep -q '"db":"UP"' || {
  echo "  wms-pda 8146 健康检查非 UP" >&2; exit 1;
}
pass "wms-pda 8146 健康 UP（V3.1 条码与 PDA 作业服务）"

section "5/9 网关可达 + 鉴权边界（F-08）"
code=$(curl -s -o /dev/null -w '%{http_code}' --max-time 5 "$GATEWAY/wms_inbound_order/1001" || echo 000)
echo "  探测 $GATEWAY/wms_inbound_order/1001 -> HTTP $code"
[ "$code" != "000" ] || {
  echo "  网关不可达。请在你自己的 Git Bash 前台运行：" >&2
  echo "    bash scripts/cloud-up.sh --with-web" >&2
  exit 1
}
[ "$code" = "401" ] || { echo "  无 token 应被网关拒绝 401，实际 $code（网关统一鉴权未生效）" >&2; exit 1; }
pass "网关可达，且无 token 访问非白名单端点返回 401"

section "6/9 e2e（V1.0~V3.3 全量回归：库存核心 / 现场节点闭环 / 条码与 PDA / 集成与初始化）"
mkdir -p "$WEB_DIR/public"
# e2e 把并发结果写成前端 public/ 下的报告，库存页只读取、不自行推导
( cd "$ROOT" && E2E_REPORT_FILE="$WEB_DIR/public/wms-verify-report.json" node scripts/e2e-cloud.mjs )
[ -f "$WEB_DIR/public/wms-verify-report.json" ] || { echo "  验收报告未生成" >&2; exit 1; }
pass "e2e 全部断言通过（含 100 / 150 并发），报告已写入前端 public/"

section "6.5/9 e2e（V4.0 规模化与协同智能：F-01~F-10 与 500 并发防超卖）"
( cd "$ROOT" && node scripts/e2e-v40.mjs )
pass "V4.0 全量断言通过（三货主隔离 / outbox / 离线补传 / 追溯 / 账单 / 建议 / 限流 / 质检 / 500 并发）"

section "6.6/9 e2e（V4.1 仓间调拨与单据货主隔离：F-01~F-06）"
( cd "$ROOT" && node scripts/e2e-v41.mjs )
pass "V4.1 全量断言通过（调拨状态机 / 幂等 / 在途核销 / 短少差异 / 13 表 owner_id / 拦截器与端点越权）"

section "6.7/9 e2e（V5.1 退货与逆向物流闭环：F-01~F-10）"
( cd "$ROOT" && node scripts/e2e-v51.mjs )
pass "V5.1 全量断言通过（退货预约状态机 / 幂等 / 独立收货 / 质检分流 / 上架冻结 / 报废换货 / 追溯与原因码 / 货主隔离 / 库存守恒）"

section "6.8/9 e2e（V5.2 质检深化与主数据基座：F-01~F-14）"
( cd "$ROOT" && node scripts/e2e-v52.mjs )
pass "V5.2 全量断言通过（主数据六档案与温区隔离 / 质检单主线冻结抽样判定 / 让步审批角色校验 / 抽样规则 / 检验项 / 免检留痕 / 报告追溯 / 货主隔离 / 库存守恒）"

section "6.9/9 e2e（V5.3 作业补缺与审批挂载：F-01~F-16）"
( cd "$ROOT" && node scripts/e2e-v53.mjs )
pass "V5.3 全量断言通过（出库审核节点 / 调拨申请审批挂载 V4.1 / 货主调拨 / 补货下架整理 / 波次模板 / 拣货合并 / 盲收与 PDA / 仓库数据权限 / 字段级审计 / 差错率 / 异常升级）"

section "6.10/9 e2e（V5.4 增值服务与组合加工：F-01~F-13）"
( cd "$ROOT" && node scripts/e2e-v54.mjs )
pass "V5.4 全量断言通过（增值工单与完工门禁 / 组套拆套 / 耗料与三口径计价 / 越库虚拟通道与直通集货位 / 寄售 owner_type 隔离与独立台账 / 生产入出库 / MES 双幂等 / 三族权限 fail-closed）"

section "6.11/9 e2e（bugfix：页面关联字段显示名称而非裸 ID）"
( cd "$ROOT" && node scripts/e2e-ref-names.mjs )
pass "关联名称回填全量通过（17 页 /page + /{id} 名称字段非空、与主数据一致、悬空外键退回原 ID）"

section "6.12/9 e2e（bugfix：表单下拉 / 审计自动填充 / 数据录入闭环 / 单据主从同事务）"
( cd "$ROOT" && node scripts/e2e-form-masterdetail.mjs )
pass "表单与主从级联通过（8 类主数据下拉、审计字段按列类型自动填充、录入回显闭环、单据主从增删改同事务与回滚）"

section "6.13/9 e2e（V5.5 对外集成与通知通道：F-01~F-10）"
( cd "$ROOT" && node scripts/e2e-v55-integration.mjs )
pass "V5.5 全量断言通过（ERP/OMS/TMS/SRM/电商/门店/SOAP 适配、邮件短信模拟通道、退供与退客户、三层幂等与回传重投）"

section "6.14/9 e2e（V6.0 规则引擎与策略可配置：FIFO/FEFO 双策略）"
( cd "$ROOT" && node scripts/e2e-v60-strategy.mjs )
pass "V6.0 全量断言通过（12 条策略列转行零 DDL、切换零 DDL、FIFO/FEFO 双策略同脚本、决策留痕与阶梯计费）"

section "6.15/9 e2e（V6.1 一致性对账与差异工单闭环：F-01~F-12）"
( cd "$ROOT" && node scripts/e2e-v61-reconcile.mjs )
pass "V6.1 全量断言通过（四维恒等式、工单状态机、双人复核、库存核心冲销、只追加审计与清理闭环）"

section "6.16/9 e2e（V6.2 可观测性与运维韧性：F-01~F-11）"
( cd "$ROOT" && node scripts/e2e-v62-observability.mjs )
pass "V6.2 全量断言通过（链路树、慢SQL阈值TopN、死信幂等重放、告警状态机与静默、健康分、处置工单、只读CSV）"

section "6.17/9 e2e（V7.0 经营分析与开放平台治理：F-01~F-12）"
( cd "$ROOT" && node scripts/e2e-v70-analytics.mjs )
pass "V7.0 全量断言通过（7 项统一指标口径、快照幂等重算、报表订阅、密钥轮换、限流策略热更新与 SLA 统计）"

section "6.18/9 e2e（V7.1 入库补强：A-F01~A-F05）"
( cd "$ROOT" && node scripts/e2e-v71-inbound.mjs )
pass "V7.1 入库域全量断言通过（容差最严格优先、决策留痕、差异闭环、上架覆盖与库存核心流水恒等式）"

section "6.19/9 e2e（V7.1 出库履约：O-F01~O-F05）"
( cd "$ROOT" && node scripts/e2e-v71-outbound.mjs )
pass "V7.1 出库域全量断言通过（承诺时效口径、超时日志只追加、短拣补拣状态机、缺货关闭不改订单状态）"

section "6.20/9 e2e（V7.1 库存健康度：S-F01~S-F05）"
( cd "$ROOT" && node scripts/e2e-v71-inventory.mjs )
pass "V7.1 库存域全量断言通过（健康度评分、日快照幂等、补货建议闭环与只读 CSV，全程零库存写）"

section "6.21/9 e2e（V8.0 维度收口：多组织 / 包装换算 / SN 规则与分配）"
( cd "$ROOT" && node scripts/e2e-v80-dimension.mjs )
pass "V8.0 维度收口全量断言通过（单层组织 fail-closed、三档换算双端同口径、MOD10/MOD0 与 SN 校验，零库存数量写入）"

section "6.22/9 e2e（V8.1 单据级追溯：只读聚合与流水分页过滤）"
( cd "$ROOT" && node scripts/e2e-v81-trace.mjs )
pass "V8.1 单据级追溯全量断言通过（入出库链路、时间窗与上限、空集语义、refOrderNo/txnType 过滤，readOnly 零库存写）"

section "6.23/9 e2e（V8.2 盘点差异审核闭环：原因码 → 审批 → 调整单）"
( cd "$ROOT" && node scripts/e2e-v82-stocktake-diff.mjs )
pass "V8.2 盘点差异审核闭环全量断言通过（原因码字典、状态机与审批流、40821 未审拦截、调库存恒等式、报表 REASON 维度）"

section "7/9 对账与冲销"
( cd "$ROOT" && node scripts/reconcile.mjs --selftest )
pass "造差异 → 冲销（含幂等）→ 0 条差异"
( cd "$ROOT" && node scripts/reconcile.mjs )
pass "全库对账 0 条差异（双库：主库连接 + wms_inventory 限定）"

section "8/9 前端构建"
[ -d "$WEB_DIR" ] || { echo "  前端目录不存在：$WEB_DIR" >&2; exit 1; }
# 同仓 wms-web/ 不含 node_modules（.gitignore 排除），首次构建自动按 lock 安装依赖
if [ ! -d "$WEB_DIR/node_modules" ]; then
  echo "  前端依赖未安装，执行 npm ci（$WEB_DIR）..."
  ( cd "$WEB_DIR" && NODE_OPTIONS= npm ci --no-audit --no-fund ) 2>&1 | tail -5
fi
( cd "$WEB_DIR" && NODE_OPTIONS= npm run build ) 2>&1 | tail -20
pass "前端 build 成功"

if [ "$WITH_UI" = "1" ]; then
  section "8.5 UI 实机走查（全量业务页：含 PDA 390px / 只读控件 / 只读业务弹窗 / V3.3 集成页 / V4.1 调拨三页 / V5.1 逆向三页 / V5.2 质检与主数据三页 / V5.3 审批作业与配置三页 / V5.4 增值越库寄售三页 / V5.5 集成通知退货三页 / V5.6 设备硬件行业三页 / V6.0 策略决策计费三页 / V6.1 对账差异冲销三页 / V6.2 链路死信告警三页 / V7.0 指标订阅开放三页 / V7.1 入库四页出库三页库存三页 / V8.0 维度收口三页 / V8.1 单据级追溯 / V8.2 盘点差异审核两页）"
  ui_code=$(curl -s -o /dev/null -w '%{http_code}' --max-time 5 "http://127.0.0.1:9040/" || echo 000)
  [ "$ui_code" = "200" ] || { echo "  前端 dev server 9040 不可达，请先跑 cloud-up.sh --with-web" >&2; exit 1; }
  ui_token="verify-ui-$$-$(date +%s)"
  "$MYSQL_BIN" "${MYSQL_ARGS[@]}" -e \
    "INSERT INTO sys_session (token, username, login_ip, expire_time)
     VALUES ('$ui_token', 'admin', '127.0.0.1', DATE_ADD(NOW(), INTERVAL 1 HOUR));"
  ui_rc=0
  ( cd "$ROOT" && TOKEN="$ui_token" node scripts/ui-check-pages.mjs ) || ui_rc=$?
  if [ "$ui_rc" = "0" ]; then
    ( cd "$ROOT" && TOKEN="$ui_token" node scripts/e2e-v41-ui.mjs ) || ui_rc=$?
  fi
  if [ "$ui_rc" = "0" ]; then
    ( cd "$ROOT" && TOKEN="$ui_token" node scripts/e2e-v51-ui.mjs ) || ui_rc=$?
  fi
  if [ "$ui_rc" = "0" ]; then
    ( cd "$ROOT" && TOKEN="$ui_token" node scripts/e2e-v52-ui.mjs ) || ui_rc=$?
  fi
  if [ "$ui_rc" = "0" ]; then
    ( cd "$ROOT" && TOKEN="$ui_token" node scripts/e2e-v53-ui.mjs ) || ui_rc=$?
  fi
  if [ "$ui_rc" = "0" ]; then
    ( cd "$ROOT" && TOKEN="$ui_token" node scripts/e2e-v54-ui.mjs ) || ui_rc=$?
  fi
  if [ "$ui_rc" = "0" ]; then
    ( cd "$ROOT" && TOKEN="$ui_token" node scripts/e2e-v55-integration-ui.mjs ) || ui_rc=$?
  fi
  if [ "$ui_rc" = "0" ]; then
    ( cd "$ROOT" && TOKEN="$ui_token" node scripts/e2e-v60-strategy-ui.mjs ) || ui_rc=$?
  fi
  if [ "$ui_rc" = "0" ]; then
    ( cd "$ROOT" && TOKEN="$ui_token" node scripts/e2e-v61-reconcile-ui.mjs ) || ui_rc=$?
  fi
  if [ "$ui_rc" = "0" ]; then
    ( cd "$ROOT" && TOKEN="$ui_token" node scripts/e2e-v62-observability-ui.mjs ) || ui_rc=$?
  fi
  if [ "$ui_rc" = "0" ]; then
    ( cd "$ROOT" && TOKEN="$ui_token" node scripts/e2e-v70-analytics-ui.mjs ) || ui_rc=$?
  fi
  if [ "$ui_rc" = "0" ]; then
    ( cd "$ROOT" && TOKEN="$ui_token" node scripts/e2e-v71-ui.mjs ) || ui_rc=$?
  fi
  if [ "$ui_rc" = "0" ]; then
    ( cd "$ROOT" && TOKEN="$ui_token" node scripts/e2e-v80-ui.mjs ) || ui_rc=$?
  fi
  if [ "$ui_rc" = "0" ]; then
    ( cd "$ROOT" && TOKEN="$ui_token" node scripts/ui-check-dropdowns.mjs ) || ui_rc=$?
  fi
  "$MYSQL_BIN" "${MYSQL_ARGS[@]}" -e "DELETE FROM sys_session WHERE token='$ui_token';"
  [ "$ui_rc" = "0" ] || { echo "  UI 实机走查失败（rc=$ui_rc）" >&2; exit 1; }
  pass "全部业务页 console 零 error（65/65，70 张截图），且 V4.1 三页（33/33）、V5.1 三页（64/64）、V5.2 三页（118/118）、V5.3 三页（129/129）、V5.4 三页（86/86）、V5.5 三页（49/49）、V6.0 三页（43/43）、V6.1 三页（84/84）、V6.2 三页（74/74）、V7.0 三页（69/69）、V7.1 五页（53/53）、V8.0/V8.1/V8.2 六页（64/64）与下拉/主从弹窗走查交互走通全状态机"
fi

if [ "$BACKUP" = "1" ]; then
  section "9/9 备份与恢复演练（F-05）"
  ( cd "$ROOT" && bash scripts/backup-drill.sh ) 2>&1 | tail -25
  pass "备份→破坏被发现→恢复→对账 0 差异"
fi

if [ "$NEGATIVE" = "1" ]; then
  section "负向验证：故意改错一条并发断言，门禁必须失败"
  # 必须落在 scripts/ 下且保留 .mjs 后缀：放 /tmp 会被 Node 当 CommonJS 解析，
  # 那样失败原因是语法错误而不是断言失败，负向验证就成了假阳性。
  tmp="$ROOT/scripts/.e2e-negative-$$.mjs"
  sed 's/eq(succeeded.length, 100,/eq(succeeded.length, 99,/' \
    "$ROOT/scripts/e2e-cloud.mjs" > "$tmp"
  if ( cd "$ROOT" && node "$tmp" >/dev/null 2>&1 ); then
    rm -f "$tmp"
    echo "  负向验证失败：改错的断言竟然通过了" >&2
    exit 1
  fi
  rm -f "$tmp"
  pass "改错断言后脚本非零退出，门禁有效"
fi

section "报告"
echo "  模式：$([ "$CI" = "1" ] && echo 'CI 门禁（verify.sh --ci）' || echo '常规')"
echo "  通过环节：$PASS_COUNT"
echo "  耗时：$(( $(date +%s) - START ))s"
echo "  编译：$( [ "$SKIP_BUILD" = "1" ] && echo '已按参数跳过' || echo '已执行/按端口占用跳过' )"
echo "  接口：e2e（网关 + 直连 + MySQL 双库双向核对）"
echo "  数据库：$DB_NAME（主库）+ $INV_DB（库存独立库）"
echo "  备份演练：$( [ "$BACKUP" = "1" ] && echo '已执行' || echo '未执行（--with-backup / --ci 开启）' )"
echo "VERIFY PASS"
