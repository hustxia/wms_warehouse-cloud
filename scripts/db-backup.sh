#!/usr/bin/env bash
# WMS V2.0 F-05：双库逻辑备份（wms_warehouse + wms_inventory）+ sha256 校验清单。
#
# 用法：
#   bash scripts/db-backup.sh                     # 输出到 backups/<时间戳>/
#   bash scripts/db-backup.sh --out backups/x     # 指定目录
#
# 为什么用 --single-transaction：InnoDB 一致性快照，不锁业务表，服务运行中也能备份。
# 为什么两库一份文件：逻辑备份恢复要「同时点」——库存库与单据主库分开恢复会出现中间
# 时段一边新一边旧，合并成一个 dump 后是一次导入、同一个时间点。
# 注意：不含 RocketMQ 的 broker 存储（消息是传输通道，最终一致性靠对账兜底，不靠备份消息）。
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
DB_USER="${DB_USER:-root}"
DB_PASS="${DB_PASS:-root}"
DB_NAME="${DB_NAME:-wms_warehouse}"
INV_DB="${INV_DB:-wms_inventory}"

OUT=""
while [ $# -gt 0 ]; do
  case "$1" in
    --out) OUT="${2:-}"; shift 2 ;;
    *) echo "未知参数：$1" >&2; exit 2 ;;
  esac
done
[ -n "$OUT" ] || OUT="$ROOT/backups/$(date +%Y%m%d-%H%M%S)"
mkdir -p "$OUT"
case "$OUT" in /*) ;; *) OUT="$ROOT/$OUT" ;; esac

if [ -n "${MYSQLDUMP_BIN:-}" ]; then
  MYSQLDUMP="$MYSQLDUMP_BIN"
elif [ -f "/c/Program Files/MySQL/MySQL Server 8.0/bin/mysqldump.exe" ]; then
  MYSQLDUMP="/c/Program Files/MySQL/MySQL Server 8.0/bin/mysqldump.exe"
elif command -v mysqldump >/dev/null 2>&1; then
  MYSQLDUMP="mysqldump"
else
  echo "找不到 mysqldump，请用 MYSQLDUMP_BIN=<绝对路径> 指定" >&2
  exit 1
fi

export MYSQL_PWD="$DB_PASS"
echo "备份目标：$OUT"
"$MYSQLDUMP" -u"$DB_USER" --default-character-set=utf8mb4 \
  --single-transaction --skip-lock-tables --triggers --events=false --routines=false \
  --databases "$DB_NAME" "$INV_DB" > "$OUT/wms-all.sql"

# 校验清单放备份目录内：恢复前先 sha256sum -c，防止半截文件/传输损坏被当成完整备份
( cd "$OUT" && sha256sum wms-all.sql > SHA256SUMS )

{
  echo "time=$(date '+%Y-%m-%d %H:%M:%S')"
  echo "databases=$DB_NAME,$INV_DB"
  echo "file=wms-all.sql"
  echo "bytes=$(wc -c < "$OUT/wms-all.sql" | tr -d ' ')"
} > "$OUT/meta.txt"

echo "  文件：wms-all.sql（$(wc -c < "$OUT/wms-all.sql" | tr -d ' ') 字节）"
echo "  校验：SHA256SUMS"
echo "  元信息：meta.txt"
echo "备份完成：$OUT"
