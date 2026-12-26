#!/usr/bin/env bash
# WMS V2.0 F-05：从 db-backup.sh 的备份目录恢复（先校验 sha256，再整份导入）。
#
# 用法：bash scripts/db-restore.sh backups/20261226-101500
#
# dump 内含 CREATE DATABASE IF NOT EXISTS / DROP TABLE IF EXISTS / CREATE TABLE / INSERT，
# 所以恢复是幂等的：同一个备份导两次结果一致。
# 恢复会短暂 DROP 业务表：服务不必停（连接池重连后正常），但请勿在业务高峰执行。
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
DB_USER="${DB_USER:-root}"
DB_PASS="${DB_PASS:-root}"

DIR="${1:-}"
if [ -z "$DIR" ] || [ ! -d "$DIR" ]; then
  echo "用法：bash scripts/db-restore.sh <备份目录>（目录由 scripts/db-backup.sh 产出）" >&2
  exit 2
fi
[ -f "$DIR/wms-all.sql" ] || { echo "备份目录缺少 wms-all.sql：$DIR" >&2; exit 1; }
[ -f "$DIR/SHA256SUMS" ] || { echo "备份目录缺少 SHA256SUMS：$DIR" >&2; exit 1; }

if [ -n "${MYSQL_BIN:-}" ]; then
  MYSQL="$MYSQL_BIN"
elif [ -f "/c/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe" ]; then
  MYSQL="/c/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe"
else
  MYSQL="mysql"
fi

echo "校验备份完整性..."
( cd "$DIR" && sha256sum -c SHA256SUMS )

export MYSQL_PWD="$DB_PASS"
echo "导入备份：$DIR/wms-all.sql"
"$MYSQL" -u"$DB_USER" --default-character-set=utf8mb4 < "$DIR/wms-all.sql"

echo "恢复完成：$(grep '^databases=' "$DIR/meta.txt" 2>/dev/null || echo 'wms_warehouse,wms_inventory')"
