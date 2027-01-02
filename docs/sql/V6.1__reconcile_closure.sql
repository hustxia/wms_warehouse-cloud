-- WMS V6.1：一致性对账与差异工单闭环（主库 wms_warehouse）
--   wms_reconcile_run       对账任务（范围仓库/货主/批次号/扫描时间/差异数/状态）
--   wms_reconcile_diff      差异明细与工单（四维 + on_hand/txn_sum/avail_diff + 状态机 + 工单号）
--   wms_reconcile_adjust    冲销调整单（差异ID/方向/数量/关联流水ID/执行结果/request_id）
--   wms_reconcile_review    复核与证据记录（**只追加：无 deleted 列，无改删端点**，含提交人/复核人/双人制）
--   wms_inventory_snapshot  在库快照（快照批次/仓库/货主/SKU/库位/四量/采集时间）
--   权限点：sys_menu 611101~611103（wms:v6.1:run / wms:v6.1:diff / wms:v6.1:adjust）授予 role 2/3/4
-- 由 scripts/db-migrate.sh 执行（默认库 wms_warehouse），可重复跑；schema_version 幂等记账。
-- 铁律：只 CREATE TABLE IF NOT EXISTS / INSERT IGNORE；本文件不写任何库存数量。
-- 差异扫描读库存显式限定 wms_inventory.wms_inventory / wms_inventory.wms_inventory_txn；
-- 一切冲销只经 InventoryCoreService.reconcileAdjust 产生反向 ADJUST 流水，严禁直接 UPDATE 库存数量。

CREATE TABLE IF NOT EXISTS schema_version (
  version VARCHAR(64) NOT NULL, description VARCHAR(200) NOT NULL,
  applied_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, PRIMARY KEY (version)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='数据库迁移版本记录';

-- ---------- 1. 对账任务 ----------
CREATE TABLE IF NOT EXISTS wms_reconcile_run (
  id BIGINT NOT NULL COMMENT '对账任务ID',
  run_no VARCHAR(64) NOT NULL COMMENT '对账任务编号',
  warehouse_id BIGINT DEFAULT NULL COMMENT '范围仓库ID(NULL=全部)',
  owner_id BIGINT DEFAULT NULL COMMENT '范围货主ID(NULL=全部)',
  batch_no VARCHAR(64) DEFAULT NULL COMMENT '范围批次号(模糊匹配,NULL=全部)',
  scan_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '扫描时间',
  status VARCHAR(24) NOT NULL DEFAULT 'RUNNING' COMMENT 'RUNNING/FINISHED/FAILED',
  total_checked INT NOT NULL DEFAULT 0 COMMENT '核查四维分组数',
  diff_count INT NOT NULL DEFAULT 0 COMMENT '发现的差异工单数',
  snapshot_count INT NOT NULL DEFAULT 0 COMMENT '本次采集快照行数',
  request_id VARCHAR(64) DEFAULT NULL COMMENT '幂等键',
  remark VARCHAR(255) DEFAULT NULL COMMENT '任务说明',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_reconcile_run_no (run_no),
  KEY idx_reconcile_run_scope (warehouse_id, owner_id, scan_time),
  KEY idx_reconcile_run_request (request_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='V6.1 对账任务';

-- ---------- 2. 差异明细与工单 ----------
CREATE TABLE IF NOT EXISTS wms_reconcile_diff (
  id BIGINT NOT NULL COMMENT '差异工单ID',
  diff_no VARCHAR(64) NOT NULL COMMENT '差异工单号',
  run_id BIGINT NOT NULL COMMENT '对账任务ID(逻辑外键 wms_reconcile_run.id)',
  run_no VARCHAR(64) DEFAULT NULL COMMENT '对账任务编号',
  warehouse_id BIGINT NOT NULL COMMENT '仓库ID(四维之一)',
  owner_id BIGINT NOT NULL COMMENT '货主ID(四维之一)',
  sku_id BIGINT NOT NULL COMMENT 'SKU ID(四维之一)',
  location_id BIGINT NOT NULL COMMENT '库位ID(四维之一)',
  batch_no VARCHAR(64) DEFAULT NULL COMMENT '代表批次号',
  inventory_id BIGINT DEFAULT NULL COMMENT '代表库存行ID(冲销目标)',
  on_hand DECIMAL(14,3) NOT NULL DEFAULT 0.000 COMMENT '四维在库量合计',
  txn_sum DECIMAL(14,3) NOT NULL DEFAULT 0.000 COMMENT '期初基线+Σ qty_change',
  allocated DECIMAL(14,3) NOT NULL DEFAULT 0.000 COMMENT '四维已分配量合计',
  locked DECIMAL(14,3) NOT NULL DEFAULT 0.000 COMMENT '四维锁定量合计',
  available DECIMAL(14,3) NOT NULL DEFAULT 0.000 COMMENT '四维生成列可用量合计',
  avail_diff DECIMAL(14,3) NOT NULL DEFAULT 0.000 COMMENT '可用量恒等式偏差',
  diff_type VARCHAR(32) NOT NULL COMMENT 'ON_HAND_EXCESS/ON_HAND_SHORTAGE/AVAIL_IDENTITY/MIXED',
  reason_code VARCHAR(64) DEFAULT NULL COMMENT '差异原因分类编码',
  reason VARCHAR(255) DEFAULT NULL COMMENT '差异原因说明',
  evidence_json VARCHAR(1024) DEFAULT NULL COMMENT '最近一次登记证据摘要JSON(完整留痕在 wms_reconcile_review)',
  status VARCHAR(24) NOT NULL DEFAULT 'DETECTED' COMMENT 'DETECTED/ANALYZED/ADJUSTING/REVIEWED/CLOSED',
  adjust_no VARCHAR(64) DEFAULT NULL COMMENT '关联冲销调整单号',
  request_id VARCHAR(64) DEFAULT NULL COMMENT '幂等键',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_reconcile_diff_no (diff_no),
  KEY idx_reconcile_diff_run (run_id),
  KEY idx_reconcile_diff_status (status, warehouse_id, owner_id),
  KEY idx_reconcile_diff_dim (warehouse_id, owner_id, sku_id, location_id),
  KEY idx_reconcile_diff_request (request_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='V6.1 差异明细与工单';

-- ---------- 3. 冲销调整单 ----------
CREATE TABLE IF NOT EXISTS wms_reconcile_adjust (
  id BIGINT NOT NULL COMMENT '冲销调整单ID',
  adjust_no VARCHAR(64) NOT NULL COMMENT '冲销调整单号(写入库存流水 ref_order_no)',
  diff_id BIGINT NOT NULL COMMENT '差异工单ID(逻辑外键 wms_reconcile_diff.id)',
  diff_no VARCHAR(64) DEFAULT NULL COMMENT '差异工单号',
  inventory_id BIGINT NOT NULL COMMENT '库存行ID(必在 wms_inventory.wms_inventory)',
  direction VARCHAR(16) NOT NULL COMMENT 'INCREASE/DECREASE',
  qty DECIMAL(14,3) NOT NULL COMMENT '反向冲销数量(>0)',
  before_qty DECIMAL(14,3) NOT NULL DEFAULT 0.000 COMMENT '冲销前在库量',
  target_qty DECIMAL(14,3) NOT NULL DEFAULT 0.000 COMMENT '冲销目标在库量(=流水 qty_after)',
  txn_id BIGINT DEFAULT NULL COMMENT 'InventoryCoreService 写出的 wms_inventory_txn.id',
  txn_no VARCHAR(64) DEFAULT NULL COMMENT 'InventoryCoreService 写出的流水号',
  result VARCHAR(16) NOT NULL DEFAULT 'SUCCESS' COMMENT 'SUCCESS/FAILED',
  request_id VARCHAR(64) DEFAULT NULL COMMENT '幂等键',
  remark VARCHAR(255) DEFAULT NULL COMMENT '冲销说明',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_reconcile_adjust_no (adjust_no),
  KEY idx_reconcile_adjust_diff (diff_id, result),
  KEY idx_reconcile_adjust_txn (txn_id),
  KEY idx_reconcile_adjust_request (request_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='V6.1 冲销调整单(唯一写入口 InventoryCoreService)';

-- ---------- 4. 复核与证据记录（只追加：无 deleted 列，无改删端点） ----------
CREATE TABLE IF NOT EXISTS wms_reconcile_review (
  id BIGINT NOT NULL COMMENT '复核记录ID',
  review_no VARCHAR(64) NOT NULL COMMENT '复核记录号',
  diff_id BIGINT NOT NULL COMMENT '差异工单ID',
  diff_no VARCHAR(64) DEFAULT NULL COMMENT '差异工单号',
  action VARCHAR(24) NOT NULL COMMENT 'REASON/SUBMIT/REVIEW/ADJUST_CHECK/CLOSE_CHECK',
  submit_by VARCHAR(64) DEFAULT NULL COMMENT '提交人',
  reviewer_by VARCHAR(64) DEFAULT NULL COMMENT '复核人',
  dual_check TINYINT NOT NULL DEFAULT 0 COMMENT '双人制校验:1=提交人与复核人不同',
  reason_code VARCHAR(64) DEFAULT NULL COMMENT '差异原因分类编码(REASON)',
  comment VARCHAR(512) DEFAULT NULL COMMENT '复核/证据说明',
  evidence_json VARCHAR(1024) DEFAULT NULL COMMENT '证据JSON(只追加留痕)',
  request_id VARCHAR(64) DEFAULT NULL COMMENT '幂等键',
  operated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '记录时间',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_reconcile_review_no (review_no),
  KEY idx_reconcile_review_diff (diff_id, operated_at),
  KEY idx_reconcile_review_action (action, diff_id),
  KEY idx_reconcile_review_request (request_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='V6.1 复核与证据记录(只追加,无deleted)';

-- ---------- 5. 在库快照 ----------
CREATE TABLE IF NOT EXISTS wms_inventory_snapshot (
  id BIGINT NOT NULL COMMENT '快照ID',
  snapshot_no VARCHAR(64) NOT NULL COMMENT '快照批次号',
  run_id BIGINT DEFAULT NULL COMMENT '关联对账任务ID(独立采集时为NULL)',
  warehouse_id BIGINT NOT NULL COMMENT '仓库ID',
  owner_id BIGINT NOT NULL COMMENT '货主ID',
  sku_id BIGINT NOT NULL COMMENT 'SKU ID',
  location_id BIGINT NOT NULL COMMENT '库位ID',
  batch_no VARCHAR(64) DEFAULT NULL COMMENT '批次号',
  inventory_id BIGINT DEFAULT NULL COMMENT '库存行ID',
  on_hand DECIMAL(14,3) NOT NULL DEFAULT 0.000 COMMENT '在库量',
  allocated DECIMAL(14,3) NOT NULL DEFAULT 0.000 COMMENT '已分配量',
  locked DECIMAL(14,3) NOT NULL DEFAULT 0.000 COMMENT '锁定量',
  available DECIMAL(14,3) NOT NULL DEFAULT 0.000 COMMENT '可用量(on_hand-allocated-locked)',
  captured_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '采集时间',
  request_id VARCHAR(64) DEFAULT NULL COMMENT '幂等键',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_inventory_snapshot_no (snapshot_no),
  KEY idx_snapshot_dim (warehouse_id, owner_id, sku_id, location_id, captured_at),
  KEY idx_snapshot_run (run_id),
  KEY idx_snapshot_request (request_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='V6.1 在库快照';

-- ---------- 6. 中文种子（示范口径，外键自洽；不写任何库存数量） ----------
INSERT IGNORE INTO wms_reconcile_run
  (id, run_no, warehouse_id, owner_id, batch_no, scan_time, status, total_checked, diff_count, snapshot_count, request_id, remark, create_by)
VALUES
  (611001, 'V61-SEED-RUN-001', 9999, 9999, NULL, NOW(), 'FINISHED', 1, 1, 1,
   'seed-v61-run-1', '示范：四维在库与流水对账任务，已闭环（9999 为示范虚拟范围）', 'admin');

INSERT IGNORE INTO wms_inventory_snapshot
  (id, snapshot_no, run_id, warehouse_id, owner_id, sku_id, location_id, batch_no, inventory_id,
   on_hand, allocated, locked, available, request_id, create_by)
VALUES
  (611101, 'V61-SEED-SNAPSHOT-001', 611001, 9999, 9999, 9999, 9999, 'V61-SEED-BATCH', 0,
   0.000, 0.000, 0.000, 0.000, 'seed-v61-snapshot-1', 'admin');

INSERT IGNORE INTO wms_reconcile_diff
  (id, diff_no, run_id, run_no, warehouse_id, owner_id, sku_id, location_id, batch_no, inventory_id,
   on_hand, txn_sum, allocated, locked, available, avail_diff, diff_type,
   reason_code, reason, status, adjust_no, request_id, remark, create_by)
VALUES
  (611201, 'V61-SEED-DIFF-001', 611001, 'V61-SEED-RUN-001', 9999, 9999, 9999, 9999, 'V61-SEED-BATCH', 0,
   0.000, 0.000, 0.000, 0.000, 0.000, 0.000, 'ON_HAND_EXCESS',
   'MANUAL_COUNT', '示范：人工盘点盈库差异（已冲销闭环）', 'CLOSED', 'V61-SEED-ADJUST-001',
   'seed-v61-diff-1', '已双人复核并经库存核心冲销', 'admin');

INSERT IGNORE INTO wms_reconcile_adjust
  (id, adjust_no, diff_id, diff_no, inventory_id, direction, qty, before_qty, target_qty,
   txn_id, txn_no, result, request_id, remark, create_by)
VALUES
  (611401, 'V61-SEED-ADJUST-001', 611201, 'V61-SEED-DIFF-001', 0, 'DECREASE',
   0.000, 0.000, 0.000, 0, 'V61-SEED-TXN-001', 'SUCCESS', 'seed-v61-adjust-1',
   '示范：经 InventoryCoreService 产生反向流水', 'admin');

INSERT IGNORE INTO wms_reconcile_review
  (id, review_no, diff_id, diff_no, action, submit_by, reviewer_by, dual_check,
   reason_code, comment, evidence_json, request_id, create_by)
VALUES
  (611301, 'V61-SEED-REVIEW-001', 611201, 'V61-SEED-DIFF-001', 'REVIEW', 'operator1', 'manager1', 1,
   'MANUAL_COUNT', '示范：双人复核确认盘点盈库差异', '{"source":"seed","checked":true}',
   'seed-v61-review-1', 'admin');

-- ---------- 7. 权限点与菜单（sys_menu 611101~611103，授 role 2/3/4） ----------
INSERT IGNORE INTO sys_menu (id, parent_id, name, path, component, perms, type, sort, status, deleted) VALUES
  (611101, 0, 'V6.1 对账任务', '/v61/run', 'v61/Run', 'wms:v6.1:run', 1, 11101, 1, 0),
  (611102, 0, 'V6.1 差异工单', '/v61/diff', 'v61/Diff', 'wms:v6.1:diff', 1, 11102, 1, 0),
  (611103, 0, 'V6.1 冲销复核', '/v61/adjust', 'v61/Adjust', 'wms:v6.1:adjust', 1, 11103, 1, 0);

INSERT IGNORE INTO sys_role_menu (role_id, menu_id) VALUES
  (2, 611101), (2, 611102), (2, 611103),
  (3, 611101), (3, 611102), (3, 611103),
  (4, 611101), (4, 611102), (4, 611103);

-- ---------- 8. schema_version 幂等记账（db-migrate.sh 亦会记账，INSERT IGNORE 保证重复跑 0 变更） ----------
INSERT IGNORE INTO schema_version (version, description)
VALUES ('V6.1__reconcile_closure', 'SQL 迁移：V6.1 一致性对账与差异工单闭环（5 主库表 + 中文种子 + 菜单 611101~611103）');
