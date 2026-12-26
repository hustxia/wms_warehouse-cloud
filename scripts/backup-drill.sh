#!/usr/bin/env bash
# WMS V2.0 F-05 恢复演练：备份 → 人为破坏 → 对账必须报出差异 → 恢复 → 对账必须 0 差异。
#
# 用法：bash scripts/backup-drill.sh
# 前置：MySQL 运行中；对账脚本只读，但 6 服务建议在跑（保持与正式演练一致）。
#
# 演练的「破坏」不是删库，而是模拟 V1.1 里的真实事故：绕过 InventoryCoreService 直接改
# wms_inventory.qty_on_hand，让账面与最近一条流水 qty_after 偏离——这样能证明恢复真的把
# 数据修回一致，而不仅仅是「文件能导进去」。
#
# 演练夹具：对账只校验「有流水的库存」。e2e 跑完会清掉自身流水，干净库上可能一条流水都没有，
# 因此脚本自带夹具（库存 91010 + 基线流水），备份包含它、恢复后把它清掉，保证可重复执行。
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
DB_USER="${DB_USER:-root}"
DB_PASS="${DB_PASS:-root}"
INV_DB="${INV_DB:-wms_inventory}"

if [ -n "${MYSQL_BIN:-}" ]; then
  MYSQL="$MYSQL_BIN"
elif [ -f "/c/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe" ]; then
  MYSQL="/c/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe"
else
  MYSQL="mysql"
fi
export MYSQL_PWD="$DB_PASS"
q() { "$MYSQL" -u"$DB_USER" --default-character-set=utf8mb4 -B -N -e "$1" 2>/dev/null; }

FIXTURE_ID=91010
FIXTURE_BATCH='BACKUP-DRILL'
FIXTURE_REF='BACKUP-DRILL-BASE'
cleanup_fixture() {
  q "DELETE FROM \`$INV_DB\`.wms_inventory_txn WHERE ref_order_no = '$FIXTURE_REF' AND batch_no = '$FIXTURE_BATCH';
     DELETE FROM \`$INV_DB\`.wms_inventory WHERE id = $FIXTURE_ID AND batch_no = '$FIXTURE_BATCH';" >/dev/null 2>&1 || true
}

STAMP="$(date +%Y%m%d-%H%M%S)"
OUT="$ROOT/backups/drill-$STAMP"

# 先挑现成的「有流水的库存」；没有就自建夹具（备份会把它一起备进去）
TARGET_ID="$(q "SELECT i.id FROM \`$INV_DB\`.wms_inventory i
  WHERE i.deleted = 0
    AND EXISTS (SELECT 1 FROM \`$INV_DB\`.wms_inventory_txn t
                WHERE t.deleted = 0
                  AND t.warehouse_id = i.warehouse_id AND t.owner_id = i.owner_id
                  AND t.sku_id = i.sku_id AND t.location_id = i.location_id
                  AND t.batch_no = i.batch_no)
  ORDER BY i.id LIMIT 1")"
FIXTURE_CREATED=0
if [ -z "$TARGET_ID" ]; then
  echo "== 0/4 现场无带流水的库存，创建演练夹具（id=$FIXTURE_ID 批次 $FIXTURE_BATCH） =="
  cleanup_fixture
  q "INSERT INTO \`$INV_DB\`.wms_inventory
       (id, warehouse_id, owner_id, sku_id, location_id, batch_no,
        qty_on_hand, qty_allocated, qty_locked, version, updated_at, create_time, deleted)
     VALUES ($FIXTURE_ID, 1001, 1001, 1001, 1003, '$FIXTURE_BATCH', 50, 0, 0, 0, NOW(), NOW(), 0);
     INSERT INTO \`$INV_DB\`.wms_inventory_txn
       (txn_no, txn_type, warehouse_id, owner_id, sku_id, location_id, batch_no,
        qty_change, qty_before, qty_after, ref_order_no, remark, created_at, deleted)
     VALUES ('$FIXTURE_REF', 'ADJUST', 1001, 1001, 1001, 1003, '$FIXTURE_BATCH',
        50, 0, 50, '$FIXTURE_REF', '备份演练基线', NOW(), 0);"
  TARGET_ID="$FIXTURE_ID"
  FIXTURE_CREATED=1
fi

echo "== 1/4 备份 =="
bash "$ROOT/scripts/db-backup.sh" --out "$OUT"

echo "== 2/4 人为破坏：把 inventory.id=$TARGET_ID 的 qty_on_hand +500（绕过核心服务） =="
q "UPDATE \`$INV_DB\`.wms_inventory SET qty_on_hand = qty_on_hand + 500 WHERE id = $TARGET_ID"
set +e
DIFF_OUT="$(cd "$ROOT" && node scripts/reconcile.mjs 2>&1)"
DIFF_RC=$?
set -e
if [ "$DIFF_RC" = "0" ]; then
  echo "  演练失败：破坏后对账仍报 0 差异" >&2
  echo "$DIFF_OUT" >&2
  [ "$FIXTURE_CREATED" = "1" ] && cleanup_fixture
  exit 1
fi
echo "$DIFF_OUT" | sed 's/^/  /'
echo "  PASS 破坏后对账非零退出（rc=$DIFF_RC）"

echo "== 3/4 从备份恢复 =="
bash "$ROOT/scripts/db-restore.sh" "$OUT"

echo "== 4/4 恢复后对账 =="
( cd "$ROOT" && node scripts/reconcile.mjs ) | sed 's/^/  /'

# 自建夹具只在本次演练中存在；恢复后从库里清掉，保持现场干净（不影响对账结论）
if [ "$FIXTURE_CREATED" = "1" ]; then
  cleanup_fixture
  echo "  演练夹具 id=$FIXTURE_ID 已清理"
fi

echo ""
echo "BACKUP DRILL PASS：备份($OUT) → 破坏被发现 → 恢复 → 对账 0 差异"
