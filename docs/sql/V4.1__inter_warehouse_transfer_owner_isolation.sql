-- WMS V4.1：仓间调拨与单据级货主隔离
--   新增三张表（wms_inventory 库）：wms_wh_transfer 仓间调拨单 / wms_transit_stock 在途库存 / wms_transfer_diff 调拨差异单
--   13 张单据/库存表补 owner_id 列并回填历史数据
--   种子：两个调拨仓 + 库区/库位、货主 1001 的演示库存（配对 INIT 流水）、3 张调拨单、3 个权限点
-- 由 scripts/db-migrate.sh 执行（默认库 wms_warehouse，库存库表用 wms_inventory. 显式限定）；可重复跑。
-- 铁律：不修改已有列语义，只做 CREATE TABLE IF NOT EXISTS / ADD COLUMN（information_schema + PREPARE）；
--       不含任何库存数量写（种子库存行 + 配对 INIT 流水，仅用于演示），业务库存变化仍只经 InventoryCoreService。

-- ---------- 1. 仓间调拨单（wms_inventory 库，与库存同库做本地事务） ----------
CREATE TABLE IF NOT EXISTS wms_inventory.wms_wh_transfer (
  id BIGINT NOT NULL COMMENT '调拨单ID',
  transfer_no VARCHAR(64) NOT NULL COMMENT '调拨单号',
  owner_id BIGINT NOT NULL COMMENT '货主ID',
  from_warehouse_id BIGINT NOT NULL COMMENT '调出仓ID',
  to_warehouse_id BIGINT NOT NULL COMMENT '调入仓ID',
  from_location_id BIGINT NOT NULL COMMENT '调出库位ID',
  to_location_id BIGINT NOT NULL COMMENT '调入库位ID',
  sku_id BIGINT NOT NULL COMMENT 'SKU ID',
  batch_no VARCHAR(64) NOT NULL DEFAULT '' COMMENT '批次号',
  plan_qty DECIMAL(18,4) NOT NULL COMMENT '计划调拨数量',
  out_qty DECIMAL(18,4) NOT NULL DEFAULT 0 COMMENT '已调出数量',
  in_qty DECIMAL(18,4) NOT NULL DEFAULT 0 COMMENT '已调入数量',
  diff_qty DECIMAL(18,4) NOT NULL DEFAULT 0 COMMENT '短少数量',
  status VARCHAR(20) NOT NULL DEFAULT 'CREATED' COMMENT '状态:CREATED/APPROVED/IN_TRANSIT/RECEIVED/DIFF_PENDING/CLOSED/CANCELLED',
  carrier VARCHAR(64) DEFAULT NULL COMMENT '承运商',
  apply_reason VARCHAR(255) DEFAULT NULL COMMENT '调拨申请原因',
  request_id VARCHAR(64) DEFAULT NULL COMMENT '创建请求幂等键',
  approve_by BIGINT DEFAULT NULL COMMENT '审核人',
  approve_at DATETIME DEFAULT NULL COMMENT '审核时间',
  out_request_id VARCHAR(64) DEFAULT NULL COMMENT '调拨出库幂等键',
  out_at DATETIME DEFAULT NULL COMMENT '调出时间',
  in_request_id VARCHAR(64) DEFAULT NULL COMMENT '最近一次入库幂等键',
  in_at DATETIME DEFAULT NULL COMMENT '最近一次入库时间',
  close_reason VARCHAR(255) DEFAULT NULL COMMENT '关闭/取消原因',
  closed_at DATETIME DEFAULT NULL COMMENT '关闭时间',
  remark VARCHAR(255) DEFAULT NULL COMMENT '备注',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_wht_no (transfer_no),
  KEY idx_wht_owner_status (owner_id, status),
  KEY idx_wht_from (from_warehouse_id, to_warehouse_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='仓间调拨单';

-- ---------- 2. 在途库存台账（不进入任何仓库的 wms_inventory） ----------
CREATE TABLE IF NOT EXISTS wms_inventory.wms_transit_stock (
  id BIGINT NOT NULL COMMENT '在途台账ID',
  transfer_id BIGINT NOT NULL COMMENT '调拨单ID',
  transfer_no VARCHAR(64) NOT NULL COMMENT '调拨单号',
  owner_id BIGINT NOT NULL COMMENT '货主ID',
  from_warehouse_id BIGINT NOT NULL COMMENT '调出仓ID',
  to_warehouse_id BIGINT NOT NULL COMMENT '调入仓ID',
  to_location_id BIGINT NOT NULL COMMENT '调入库位ID',
  sku_id BIGINT NOT NULL COMMENT 'SKU ID',
  batch_no VARCHAR(64) NOT NULL DEFAULT '' COMMENT '批次号',
  production_date DATE DEFAULT NULL COMMENT '生产日期(从来源库存带出)',
  expiry_date DATE DEFAULT NULL COMMENT '效期(从来源库存带出)',
  out_qty DECIMAL(18,4) NOT NULL COMMENT '调出数量',
  received_qty DECIMAL(18,4) NOT NULL DEFAULT 0 COMMENT '已收货数量',
  diff_qty DECIMAL(18,4) NOT NULL DEFAULT 0 COMMENT '短少数量',
  in_transit_qty DECIMAL(18,4) NOT NULL COMMENT '当前在途数量 = out_qty - received_qty - diff_qty',
  status VARCHAR(16) NOT NULL DEFAULT 'IN_TRANSIT' COMMENT '状态:IN_TRANSIT/SETTLED',
  out_at DATETIME DEFAULT NULL COMMENT '调出时间',
  settled_at DATETIME DEFAULT NULL COMMENT '结清时间',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_transit_transfer (transfer_id),
  UNIQUE KEY uk_transit_no (transfer_no),
  KEY idx_transit_owner_sku (owner_id, sku_id),
  KEY idx_transit_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='调拨在途库存';

-- ---------- 3. 调拨差异单 ----------
CREATE TABLE IF NOT EXISTS wms_inventory.wms_transfer_diff (
  id BIGINT NOT NULL COMMENT '差异单ID',
  diff_no VARCHAR(64) NOT NULL COMMENT '差异单号',
  transfer_id BIGINT NOT NULL COMMENT '调拨单ID',
  transfer_no VARCHAR(64) NOT NULL COMMENT '调拨单号',
  owner_id BIGINT NOT NULL COMMENT '货主ID',
  from_warehouse_id BIGINT NOT NULL COMMENT '调出仓ID',
  to_warehouse_id BIGINT NOT NULL COMMENT '调入仓ID',
  sku_id BIGINT NOT NULL COMMENT 'SKU ID',
  batch_no VARCHAR(64) NOT NULL DEFAULT '' COMMENT '批次号',
  diff_type VARCHAR(16) NOT NULL DEFAULT 'SHORTAGE' COMMENT '差异类型:SHORTAGE(短少)',
  diff_qty DECIMAL(18,4) NOT NULL COMMENT '差异数量',
  responsible VARCHAR(32) DEFAULT NULL COMMENT '责任方:CARRIER承运/WAREHOUSE仓库/OWNER货主/UNKNOWN待定',
  resolution VARCHAR(255) DEFAULT NULL COMMENT '处理说明',
  status VARCHAR(16) NOT NULL DEFAULT 'PENDING' COMMENT '状态:PENDING/RESOLVED',
  resolved_by BIGINT DEFAULT NULL COMMENT '处理人',
  resolved_at DATETIME DEFAULT NULL COMMENT '处理时间',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_tdiff_no (diff_no),
  UNIQUE KEY uk_tdiff_transfer (transfer_id),
  KEY idx_tdiff_owner_status (owner_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='调拨差异单';

-- ---------- 4. 主库 8 张单据表补 owner_id（information_schema + PREPARE 幂等） ----------
SET @stmt = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE wms_inbound_order_item ADD COLUMN owner_id BIGINT DEFAULT NULL COMMENT ''货主ID(V4.1 单据级隔离,从入库单继承)''',
  'SELECT 1')
  FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'wms_inbound_order_item' AND COLUMN_NAME = 'owner_id');
PREPARE s1 FROM @stmt; EXECUTE s1; DEALLOCATE PREPARE s1;

SET @stmt = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE wms_receipt_record ADD COLUMN owner_id BIGINT DEFAULT NULL COMMENT ''货主ID(V4.1 单据级隔离,从入库单继承)''',
  'SELECT 1')
  FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'wms_receipt_record' AND COLUMN_NAME = 'owner_id');
PREPARE s2 FROM @stmt; EXECUTE s2; DEALLOCATE PREPARE s2;

SET @stmt = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE wms_putaway_task ADD COLUMN owner_id BIGINT DEFAULT NULL COMMENT ''货主ID(V4.1 单据级隔离,从入库单继承)''',
  'SELECT 1')
  FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'wms_putaway_task' AND COLUMN_NAME = 'owner_id');
PREPARE s3 FROM @stmt; EXECUTE s3; DEALLOCATE PREPARE s3;

SET @stmt = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE wms_outbound_order_item ADD COLUMN owner_id BIGINT DEFAULT NULL COMMENT ''货主ID(V4.1 单据级隔离,从出库单继承)''',
  'SELECT 1')
  FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'wms_outbound_order_item' AND COLUMN_NAME = 'owner_id');
PREPARE s4 FROM @stmt; EXECUTE s4; DEALLOCATE PREPARE s4;

SET @stmt = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE wms_pick_task ADD COLUMN owner_id BIGINT DEFAULT NULL COMMENT ''货主ID(V4.1 单据级隔离,从出库单继承)''',
  'SELECT 1')
  FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'wms_pick_task' AND COLUMN_NAME = 'owner_id');
PREPARE s5 FROM @stmt; EXECUTE s5; DEALLOCATE PREPARE s5;

SET @stmt = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE wms_package ADD COLUMN owner_id BIGINT DEFAULT NULL COMMENT ''货主ID(V4.1 单据级隔离,从出库单继承)''',
  'SELECT 1')
  FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'wms_package' AND COLUMN_NAME = 'owner_id');
PREPARE s6 FROM @stmt; EXECUTE s6; DEALLOCATE PREPARE s6;

SET @stmt = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE wms_shipment ADD COLUMN owner_id BIGINT DEFAULT NULL COMMENT ''货主ID(V4.1 单据级隔离,从出库单继承)''',
  'SELECT 1')
  FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'wms_shipment' AND COLUMN_NAME = 'owner_id');
PREPARE s7 FROM @stmt; EXECUTE s7; DEALLOCATE PREPARE s7;

SET @stmt = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE wms_inventory_adjust ADD COLUMN owner_id BIGINT DEFAULT NULL COMMENT ''货主ID(V4.1 单据级隔离,新建时继承库存货主)''',
  'SELECT 1')
  FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'wms_inventory_adjust' AND COLUMN_NAME = 'owner_id');
PREPARE s8 FROM @stmt; EXECUTE s8; DEALLOCATE PREPARE s8;

-- ---------- 5. 库存库 3 张表补 owner_id ----------
SET @stmt = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE wms_inventory.wms_transfer_order ADD COLUMN owner_id BIGINT DEFAULT NULL COMMENT ''货主ID(V4.1 单据级隔离)''',
  'SELECT 1')
  FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = 'wms_inventory' AND TABLE_NAME = 'wms_transfer_order' AND COLUMN_NAME = 'owner_id');
PREPARE s9 FROM @stmt; EXECUTE s9; DEALLOCATE PREPARE s9;

SET @stmt = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE wms_inventory.wms_allocation ADD COLUMN owner_id BIGINT DEFAULT NULL COMMENT ''货主ID(V4.1 单据级隔离,从库存继承)''',
  'SELECT 1')
  FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = 'wms_inventory' AND TABLE_NAME = 'wms_allocation' AND COLUMN_NAME = 'owner_id');
PREPARE s10 FROM @stmt; EXECUTE s10; DEALLOCATE PREPARE s10;

SET @stmt = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE wms_inventory.wms_inventory_lock ADD COLUMN owner_id BIGINT DEFAULT NULL COMMENT ''货主ID(V4.1 单据级隔离,从库存继承)''',
  'SELECT 1')
  FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = 'wms_inventory' AND TABLE_NAME = 'wms_inventory_lock' AND COLUMN_NAME = 'owner_id');
PREPARE s11 FROM @stmt; EXECUTE s11; DEALLOCATE PREPARE s11;

-- ---------- 6. 历史数据回填（只填 NULL，幂等） ----------
UPDATE wms_inbound_order_item i JOIN wms_inbound_order o ON o.id = i.order_id
  SET i.owner_id = o.owner_id WHERE i.owner_id IS NULL AND o.owner_id IS NOT NULL;
UPDATE wms_receipt_record r JOIN wms_inbound_order o ON o.id = r.order_id
  SET r.owner_id = o.owner_id WHERE r.owner_id IS NULL AND o.owner_id IS NOT NULL;
UPDATE wms_putaway_task t JOIN wms_inbound_order o ON o.id = t.order_id
  SET t.owner_id = o.owner_id WHERE t.owner_id IS NULL AND o.owner_id IS NOT NULL;
UPDATE wms_outbound_order_item i JOIN wms_outbound_order o ON o.id = i.order_id
  SET i.owner_id = o.owner_id WHERE i.owner_id IS NULL AND o.owner_id IS NOT NULL;
UPDATE wms_pick_task t JOIN wms_outbound_order o ON o.id = t.order_id
  SET t.owner_id = o.owner_id WHERE t.owner_id IS NULL AND o.owner_id IS NOT NULL;
UPDATE wms_package p JOIN wms_outbound_order o ON o.id = p.order_id
  SET p.owner_id = o.owner_id WHERE p.owner_id IS NULL AND o.owner_id IS NOT NULL;
UPDATE wms_shipment s JOIN wms_outbound_order o ON o.id = s.order_id
  SET s.owner_id = o.owner_id WHERE s.owner_id IS NULL AND o.owner_id IS NOT NULL;

UPDATE wms_inventory.wms_allocation a JOIN wms_inventory.wms_inventory i ON i.id = a.inventory_id
  SET a.owner_id = i.owner_id WHERE a.owner_id IS NULL;
UPDATE wms_inventory.wms_inventory_lock l JOIN wms_inventory.wms_inventory i ON i.id = l.inventory_id
  SET l.owner_id = i.owner_id WHERE l.owner_id IS NULL;
UPDATE wms_inventory.wms_transfer_order t JOIN wms_inventory.wms_inventory i
  ON i.warehouse_id = t.warehouse_id AND i.sku_id = t.sku_id
 AND i.location_id = t.from_location AND i.batch_no = IFNULL(t.batch_no, '')
  SET t.owner_id = i.owner_id WHERE t.owner_id IS NULL;

-- ---------- 7. 种子：两个调拨仓 + 库区/库位 ----------
INSERT IGNORE INTO wms_warehouse (id, warehouse_code, warehouse_name, address, contact_person, contact_phone, status, created_at, updated_at, create_time, update_time, create_by, update_by, deleted) VALUES
  (4101, 'WH-V41-N', 'V4.1 华北调拨仓', '天津市武清区物流园 A 座', '周华北', '13800004101', 1, NOW(), NOW(), NOW(), NOW(), 1, 1, 0),
  (4102, 'WH-V41-S', 'V4.1 华南调拨仓', '广州市黄埔区保税仓 B 座', '吴华南', '13800004102', 1, NOW(), NOW(), NOW(), NOW(), 1, 1, 0);

INSERT IGNORE INTO wms_zone (id, warehouse_id, zone_code, zone_name, zone_type, status, created_at, create_time, update_time, create_by, update_by, deleted) VALUES
  (410101, 4101, 'V41-N-Z1', '华北收货暂存区', 'STORAGE', 1, NOW(), NOW(), NOW(), 1, 1, 0),
  (410201, 4102, 'V41-S-Z1', '华南收货暂存区', 'STORAGE', 1, NOW(), NOW(), NOW(), 1, 1, 0);

INSERT IGNORE INTO wms_location (id, warehouse_id, zone_id, location_code, location_type, max_capacity, is_mixed, status, created_at, create_time, update_time, create_by, update_by, deleted) VALUES
  (410101, 4101, 410101, 'V41-N-A01', 'STORAGE', 1000.000, 0, 1, NOW(), NOW(), NOW(), 1, 1, 0),
  (410102, 4101, 410101, 'V41-N-A02', 'STORAGE', 1000.000, 0, 1, NOW(), NOW(), NOW(), 1, 1, 0),
  (410201, 4102, 410201, 'V41-S-B01', 'STORAGE', 1000.000, 0, 1, NOW(), NOW(), NOW(), 1, 1, 0),
  (410202, 4102, 410201, 'V41-S-B02', 'STORAGE', 1000.000, 0, 1, NOW(), NOW(), NOW(), 1, 1, 0);

-- ---------- 8. 种子：货主 1001 的演示库存（在库存库 wms_inventory，配对 INIT 流水，避开 e2e-v40 用的货主 2001~2003） ----------
INSERT IGNORE INTO wms_inventory.wms_inventory
  (id, warehouse_id, owner_id, sku_id, location_id, batch_no, production_date, expiry_date,
   qty_on_hand, qty_allocated, qty_locked, version, updated_at, create_time, update_time, create_by, update_by, deleted)
VALUES
  (41010001, 4101, 1001, 1, 410101, 'V41-SEED-01', '2026-06-01', '2027-06-01', 500.000, 0.000, 0.000, 0, NOW(), NOW(), NOW(), 1, 1, 0);

INSERT IGNORE INTO wms_inventory.wms_inventory_txn
  (id, txn_no, txn_type, warehouse_id, owner_id, sku_id, location_id, batch_no,
   qty_change, qty_before, qty_after, ref_order_no, operator_id, remark, created_at, create_time, update_time, create_by, update_by, deleted)
VALUES
  (41010001, 'TXN-V41-SEED-001', 'INIT', 4101, 1001, 1, 410101, 'V41-SEED-01',
   500.000, 0.000, 500.000, 'V41-SEED', 1, 'V4.1 演示库存期初', NOW(), NOW(), NOW(), 1, 1, 0);

-- ---------- 9. 种子：3 张演示调拨单（CREATED / APPROVED / CANCELLED，不改变库存） ----------
INSERT IGNORE INTO wms_inventory.wms_wh_transfer
  (id, transfer_no, owner_id, from_warehouse_id, to_warehouse_id, from_location_id, to_location_id,
   sku_id, batch_no, plan_qty, out_qty, in_qty, diff_qty, status, carrier, apply_reason, close_reason,
   create_by, create_time, update_time, deleted)
VALUES
  (41020001, 'WT20261229000001', 1001, 4101, 4102, 410101, 410201, 1, 'V41-SEED-01', 50.000, 0, 0, 0, 'CREATED', '顺丰干线', '华南仓补货', NULL, 1, NOW(), NOW(), 0),
  (41020002, 'WT20261229000002', 1001, 4101, 4102, 410101, 410201, 1, 'V41-SEED-01', 30.000, 0, 0, 0, 'APPROVED', '德邦整车', '华南仓补货', NULL, 1, NOW(), NOW(), 0),
  (41020003, 'WT20261229000003', 1001, 4101, 4102, 410101, 410201, 1, 'V41-SEED-01', 10.000, 0, 0, 0, 'CANCELLED', '顺丰干线', '临时调拨', '客户取消需求', 1, NOW(), NOW(), 0);

-- ---------- 10. 种子：V4.1 权限点（sys_menu 500401~500403，授予 role 2/3/4） ----------
INSERT IGNORE INTO sys_menu (id, parent_id, name, path, component, perms, type, sort, status, deleted) VALUES
  (500401, 0, 'V4.1 调拨单', '/v41/transfer', 'v41/Transfer', 'wms:v4:transfer', 1, 401, 1, 0),
  (500402, 0, 'V4.1 在途库存', '/v41/transit', 'v41/Transit', 'wms:v4:transit', 1, 402, 1, 0),
  (500403, 0, 'V4.1 调拨差异', '/v41/diff', 'v41/Diff', 'wms:v4:diff', 1, 403, 1, 0);

INSERT IGNORE INTO sys_role_menu (role_id, menu_id) VALUES
  (2, 500401), (2, 500402), (2, 500403),
  (3, 500401), (3, 500402), (3, 500403),
  (4, 500401), (4, 500402), (4, 500403);
