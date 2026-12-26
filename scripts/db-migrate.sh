#!/usr/bin/env bash
# WMS V2.0 F-07：迁移脚本版本化（幂等、可重复执行、按 schema_version 跳过已执行版本）。
#
# 用法：
#   bash scripts/db-migrate.sh            # 应用所有未执行迁移
#   bash scripts/db-migrate.sh --status   # 只打印已执行版本
#
# 约定：
#   docs/sql/V*.sql 按文件名排序执行；版本号取文件名去掉 .sql（如 V2.0__wms_inventory_split）。
#   执行成功后写 schema_version（主库），失败立即非零退出、不写版本。
#   数据搬迁（copy_inventory_data）是脚本步骤而非纯 SQL：要剔除生成列 qty_available，
#   静态 SQL 写不死，从 information_schema 取列名更稳。
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
DB_USER="${DB_USER:-root}"
DB_PASS="${DB_PASS:-root}"
DB_NAME="${DB_NAME:-wms_warehouse}"
INV_DB="${INV_DB:-wms_inventory}"

if [ -n "${MYSQL_BIN:-}" ]; then
  MYSQL="$MYSQL_BIN"
elif command -v mysql >/dev/null 2>&1; then
  MYSQL="mysql"
elif [ -f "/c/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe" ]; then
  MYSQL="/c/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe"
else
  echo "找不到 mysql 客户端，请用 MYSQL_BIN=<绝对路径> 指定" >&2
  exit 1
fi

export MYSQL_PWD="$DB_PASS"
MYSQL_ARGS=("-u$DB_USER" "--default-character-set=utf8mb4")
q() { "$MYSQL" "${MYSQL_ARGS[@]}" --database="$DB_NAME" -B -N -e "$1"; }

# 基线表可能还不存在（全新库第一次跑）
"$MYSQL" "${MYSQL_ARGS[@]}" -e "CREATE DATABASE IF NOT EXISTS \`$DB_NAME\` DEFAULT CHARACTER SET utf8mb4" >/dev/null
q "CREATE TABLE IF NOT EXISTS schema_version (
     version VARCHAR(64) NOT NULL, description VARCHAR(200) NOT NULL,
     applied_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, PRIMARY KEY (version)
   ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4" >/dev/null

if [ "${1:-}" = "--status" ]; then
  echo "已执行迁移（$DB_NAME.schema_version）："
  q "SELECT CONCAT(version, '  ', applied_at, '  ', description) FROM schema_version ORDER BY version"
  exit 0
fi

applied() {
  [ "$(q "SELECT COUNT(*) FROM schema_version WHERE version='$1'")" = "1" ]
}
record() {
  q "INSERT IGNORE INTO schema_version(version, description) VALUES ('$1', '$2')" >/dev/null
}

APPLIED_COUNT=0
SKIPPED_COUNT=0

echo "== 迁移目标库：$DB_NAME（库存域 $INV_DB） =="

# ---------- 1. 纯 SQL 迁移：按文件名顺序 ----------
for f in "$ROOT"/docs/sql/V*.sql; do
  [ -f "$f" ] || continue
  base="$(basename "$f" .sql)"
  if applied "$base"; then
    echo "  SKIP  $base（已执行）"
    SKIPPED_COUNT=$((SKIPPED_COUNT + 1))
    continue
  fi
  echo "  RUN   $base"
  # 注意：脚本内自带 CREATE DATABASE / 跨库限定名，这里仍以主库为默认库
  "$MYSQL" "${MYSQL_ARGS[@]}" --database="$DB_NAME" < "$f"
  record "$base" "SQL 迁移：${base}"
  APPLIED_COUNT=$((APPLIED_COUNT + 1))
done

# ---------- 2. 库存域数据搬迁（脚本步骤，剔除生成列） ----------
COPY_VERSION="V2.0__copy_inventory_data"
if applied "$COPY_VERSION"; then
  echo "  SKIP  $COPY_VERSION（已执行）"
  SKIPPED_COUNT=$((SKIPPED_COUNT + 1))
else
  echo "  RUN   $COPY_VERSION"
  q "SET SESSION group_concat_max_len = 1000000" >/dev/null
  for t in wms_inventory wms_inventory_txn wms_inventory_lock wms_allocation \
           wms_stocktake_order wms_stocktake_item wms_transfer_order wms_request_log; do
    cols="$(q "SET SESSION group_concat_max_len = 1000000;
               SELECT GROUP_CONCAT(COLUMN_NAME ORDER BY ORDINAL_POSITION)
               FROM information_schema.COLUMNS
               WHERE TABLE_SCHEMA='$DB_NAME' AND TABLE_NAME='$t' AND EXTRA NOT LIKE '%GENERATED%'")"
    if [ -z "$cols" ]; then
      echo "    $t：源表不存在，跳过" >&2
      continue
    fi
    before="$(q "SELECT COUNT(*) FROM \`$INV_DB\`.$t")"
    q "INSERT IGNORE INTO \`$INV_DB\`.$t ($cols) SELECT $cols FROM \`$DB_NAME\`.$t" >/dev/null
    after="$(q "SELECT COUNT(*) FROM \`$INV_DB\`.$t")"
    echo "    $t：$before -> $after 行"
  done
  record "$COPY_VERSION" "库存域 7 表 + request_log 副本搬迁到 $INV_DB（剔除生成列，INSERT IGNORE 幂等）"
  APPLIED_COUNT=$((APPLIED_COUNT + 1))
fi

# ---------- 3. 搬迁完成即下掉主库旧表（避免「双写源」：两份库存表早晚对不齐） ----------
# 只下 7 张库存域表；主库 wms_request_log 仍被入库/出库服务的幂等键使用，**不能**动。
# 前置：copy_inventory_data 必须已执行，否则数据还没搬完就把源表删了。
DROP_VERSION="V2.0__drop_legacy_inventory_tables"
if applied "$DROP_VERSION"; then
  echo "  SKIP  $DROP_VERSION（已执行）"
  SKIPPED_COUNT=$((SKIPPED_COUNT + 1))
elif ! applied "$COPY_VERSION"; then
  echo "  SKIP  $DROP_VERSION（数据尚未搬迁，跳过）"
  SKIPPED_COUNT=$((SKIPPED_COUNT + 1))
else
  echo "  RUN   $DROP_VERSION"
  for t in wms_inventory wms_inventory_txn wms_inventory_lock wms_allocation \
           wms_stocktake_order wms_stocktake_item wms_transfer_order; do
    q "DROP TABLE IF EXISTS \`$DB_NAME\`.\`$t\`" >/dev/null
  done
  record "$DROP_VERSION" "清理主库库存域 7 张旧表（已搬迁到 $INV_DB，避免双写源）"
  APPLIED_COUNT=$((APPLIED_COUNT + 1))
fi

echo ""
echo "本次执行 $APPLIED_COUNT 个迁移，跳过 $SKIPPED_COUNT 个。"
echo "校验："
q "SELECT CONCAT('  主库表数 ', COUNT(*)) FROM information_schema.tables WHERE table_schema='$DB_NAME'"
q "SELECT CONCAT('  库存库表数 ', COUNT(*)) FROM information_schema.tables WHERE table_schema='$INV_DB'"
q "SELECT CONCAT('  schema_version 记录 ', COUNT(*)) FROM schema_version"
q "SELECT CONCAT('  主库残留库存域表 ', COUNT(*)) FROM information_schema.tables WHERE table_schema='$DB_NAME' AND table_name IN ('wms_inventory','wms_inventory_txn','wms_inventory_lock','wms_allocation','wms_stocktake_order','wms_stocktake_item','wms_transfer_order')"
echo "迁移完成。"
