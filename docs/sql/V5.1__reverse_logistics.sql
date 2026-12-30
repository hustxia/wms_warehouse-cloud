-- WMS V5.1：退货与逆向物流闭环
--   新增四张表（wms_inventory 库，与库存/流水同库做本地事务）：
--     wms_return_reason   退货原因码字典
--     wms_return_request  退货预约单（RMA）
--     wms_return_receipt  退货收货/质检/上架单（独立类型，不写采购入库单）
--     wms_return_disposal 退货报废/换货处置单
--   种子：货主 3001、V5.1 逆向退货仓与良品/不良品库位、8 条原因码、3 张预约、2 张收货单、3 个权限点
-- 由 scripts/db-migrate.sh 执行（默认库 wms_warehouse，业务表用 wms_inventory. 显式限定）；可重复跑。
-- 铁律：不修改已有列语义，只做 CREATE TABLE IF NOT EXISTS / INSERT IGNORE；
--       库存数量变化只经 InventoryCoreService，种子单据不改变任何库存行。

-- ---------- 1. 退货原因码字典 ----------
CREATE TABLE IF NOT EXISTS wms_inventory.wms_return_reason (
  id BIGINT NOT NULL COMMENT '原因码ID',
  reason_code VARCHAR(32) NOT NULL COMMENT '原因码',
  reason_name VARCHAR(64) NOT NULL COMMENT '原因名称',
  category VARCHAR(32) NOT NULL DEFAULT 'QUALITY' COMMENT '分类:QUALITY质量/DAMAGE破损/ORDER订单/OTHER其他',
  enabled TINYINT NOT NULL DEFAULT 1 COMMENT '1启用 0停用',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_rreason_code (reason_code),
  KEY idx_rreason_category (category, enabled)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='退货原因码字典';

-- ---------- 2. 退货预约单（RMA） ----------
CREATE TABLE IF NOT EXISTS wms_inventory.wms_return_request (
  id BIGINT NOT NULL COMMENT '退货预约ID',
  rma_no VARCHAR(64) NOT NULL COMMENT '退货预约单号 RMA...',
  owner_id BIGINT NOT NULL COMMENT '货主ID',
  source_order_no VARCHAR(64) NOT NULL DEFAULT '' COMMENT '原出库单号(逆向关联)',
  return_type VARCHAR(32) NOT NULL DEFAULT 'CUSTOMER_RETURN' COMMENT '类型:CUSTOMER_RETURN客户退货/SUPPLIER_RETURN退供应商/EXCHANGE换货',
  warehouse_id BIGINT NOT NULL COMMENT '退货仓ID',
  sku_id BIGINT NOT NULL COMMENT 'SKU ID',
  batch_no VARCHAR(64) NOT NULL DEFAULT '' COMMENT '批次号',
  plan_qty DECIMAL(18,4) NOT NULL COMMENT '计划退货数量',
  reason_code VARCHAR(32) NOT NULL COMMENT '退货原因码',
  reason_note VARCHAR(255) DEFAULT NULL COMMENT '原因补充说明',
  expected_at DATETIME DEFAULT NULL COMMENT '预约到货时间',
  status VARCHAR(20) NOT NULL DEFAULT 'CREATED' COMMENT '状态:CREATED/APPROVED/REJECTED/RECEIVED/CANCELLED',
  request_id VARCHAR(64) DEFAULT NULL COMMENT '创建幂等键',
  approve_by VARCHAR(64) DEFAULT NULL COMMENT '审核人',
  approve_at DATETIME DEFAULT NULL COMMENT '审核时间',
  close_reason VARCHAR(255) DEFAULT NULL COMMENT '拒绝/取消原因',
  remark VARCHAR(255) DEFAULT NULL COMMENT '备注',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_rrma_no (rma_no),
  KEY idx_rrma_owner_status (owner_id, status),
  KEY idx_rrma_source (source_order_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='退货预约单(RMA)';

-- ---------- 3. 退货收货/质检/上架单 ----------
CREATE TABLE IF NOT EXISTS wms_inventory.wms_return_receipt (
  id BIGINT NOT NULL COMMENT '退货收货单ID',
  receipt_no VARCHAR(64) NOT NULL COMMENT '退货收货单号 RR...',
  rma_id BIGINT NOT NULL COMMENT '退货预约ID',
  rma_no VARCHAR(64) NOT NULL COMMENT '退货预约单号',
  owner_id BIGINT NOT NULL COMMENT '货主ID',
  source_order_no VARCHAR(64) NOT NULL DEFAULT '' COMMENT '原出库单号',
  warehouse_id BIGINT NOT NULL COMMENT '退货仓ID',
  sku_id BIGINT NOT NULL COMMENT 'SKU ID',
  batch_no VARCHAR(64) NOT NULL DEFAULT '' COMMENT '批次号',
  plan_qty DECIMAL(18,4) NOT NULL COMMENT '计划数量',
  received_qty DECIMAL(18,4) NOT NULL COMMENT '实收数量',
  reason_code VARCHAR(32) NOT NULL COMMENT '原因码',
  good_location_id BIGINT DEFAULT NULL COMMENT '良品上架库位',
  bad_location_id BIGINT DEFAULT NULL COMMENT '不良品/待报废上架库位',
  qc_result VARCHAR(16) NOT NULL DEFAULT 'PENDING' COMMENT '质检结果:PENDING/GOOD/DAMAGED/SCRAP',
  qc_note VARCHAR(255) DEFAULT NULL COMMENT '质检说明',
  qc_by VARCHAR(64) DEFAULT NULL COMMENT '质检人',
  qc_at DATETIME DEFAULT NULL COMMENT '质检时间',
  inventory_id BIGINT DEFAULT NULL COMMENT '上架生成的库存行ID',
  putaway_qty DECIMAL(18,4) NOT NULL DEFAULT 0 COMMENT '上架数量',
  putaway_at DATETIME DEFAULT NULL COMMENT '上架时间',
  status VARCHAR(20) NOT NULL DEFAULT 'RECEIVED' COMMENT '状态:RECEIVED/QC_DONE/PUTAWAY/SCRAPPED/EXCHANGED/CANCELLED',
  remark VARCHAR(255) DEFAULT NULL COMMENT '备注',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_rreceipt_no (receipt_no),
  UNIQUE KEY uk_rreceipt_rma (rma_id),
  KEY idx_rreceipt_owner_status (owner_id, status),
  KEY idx_rreceipt_source (source_order_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='退货收货质检上架单';

-- ---------- 4. 退货报废/换货处置单 ----------
CREATE TABLE IF NOT EXISTS wms_inventory.wms_return_disposal (
  id BIGINT NOT NULL COMMENT '处置单ID',
  disposal_no VARCHAR(64) NOT NULL COMMENT '处置单号 RD...',
  receipt_id BIGINT NOT NULL COMMENT '退货收货单ID',
  receipt_no VARCHAR(64) NOT NULL COMMENT '退货收货单号',
  rma_no VARCHAR(64) NOT NULL COMMENT '退货预约单号',
  owner_id BIGINT NOT NULL COMMENT '货主ID',
  warehouse_id BIGINT NOT NULL COMMENT '退货仓ID',
  sku_id BIGINT NOT NULL COMMENT 'SKU ID',
  batch_no VARCHAR(64) NOT NULL DEFAULT '' COMMENT '批次号',
  disposal_type VARCHAR(16) NOT NULL COMMENT '处置类型:SCRAP报废/EXCHANGE换货出库',
  qty DECIMAL(18,4) NOT NULL COMMENT '处置数量',
  location_id BIGINT NOT NULL COMMENT '扣减库位ID',
  inventory_id BIGINT NOT NULL COMMENT '扣减库存行ID',
  txn_type VARCHAR(32) NOT NULL COMMENT '库存流水类型:SCRAP_OUT/EXCHANGE_OUT',
  status VARCHAR(16) NOT NULL DEFAULT 'DONE' COMMENT '状态:DONE/CANCELLED',
  reason VARCHAR(255) DEFAULT NULL COMMENT '处置说明',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_rdisposal_no (disposal_no),
  UNIQUE KEY uk_rdisposal_receipt (receipt_id),
  KEY idx_rdisposal_owner_type (owner_id, disposal_type)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='退货报废/换货处置单';

-- ---------- 5. 种子：货主 3001 + V5.1 逆向退货仓与库区/库位 ----------
INSERT IGNORE INTO wms_warehouse.wms_owner (id, owner_code, owner_name, contact, phone, status, created_at, create_time, update_time, create_by, update_by, deleted)
VALUES (3001, 'OW-V51-DEMO', 'V5.1 逆向演示货主', '赵逆向', '13800003001', 1, NOW(), NOW(), NOW(), 1, 1, 0);

INSERT IGNORE INTO wms_warehouse (id, warehouse_code, warehouse_name, address, contact_person, contact_phone, status, created_at, updated_at, create_time, update_time, create_by, update_by, deleted)
VALUES (4201, 'WH-V51-R', 'V5.1 逆向退货仓', '郑州市航空港区退货中心', '孙退货', '13800004201', 1, NOW(), NOW(), NOW(), NOW(), 1, 1, 0);

INSERT IGNORE INTO wms_zone (id, warehouse_id, zone_code, zone_name, zone_type, status, created_at, create_time, update_time, create_by, update_by, deleted)
VALUES (420101, 4201, 'V51-R-Z1', '逆向质检分流区', 'RETURN', 1, NOW(), NOW(), NOW(), 1, 1, 0);

INSERT IGNORE INTO wms_location (id, warehouse_id, zone_id, location_code, location_type, max_capacity, is_mixed, status, created_at, create_time, update_time, create_by, update_by, deleted)
VALUES
  (420101, 4201, 420101, 'V51-R-GOOD', 'STORAGE', 1000.000, 0, 1, NOW(), NOW(), NOW(), 1, 1, 0),
  (420102, 4201, 420101, 'V51-R-BAD',  'QUALITY', 1000.000, 0, 1, NOW(), NOW(), NOW(), 1, 1, 0),
  (420103, 4201, 420101, 'V51-R-SCRAP','SCRAP',   1000.000, 0, 1, NOW(), NOW(), NOW(), 1, 1, 0);

-- ---------- 6. 种子：8 条退货原因码 ----------
INSERT IGNORE INTO wms_inventory.wms_return_reason (id, reason_code, reason_name, category, enabled, create_by) VALUES
  (51001, 'DAMAGED',      '运输破损',     'DAMAGE',  1, 1),
  (51002, 'WRONG_ITEM',   '错发漏发',     'ORDER',   1, 1),
  (51003, 'QUALITY_FAIL', '质量不合格',   'QUALITY', 1, 1),
  (51004, 'NEAR_EXPIRY',  '临期/过期',    'QUALITY', 1, 1),
  (51005, 'OVER_SHIP',    '多发/超量',    'ORDER',   1, 1),
  (51006, 'SPEC_MISMATCH','规格不符',     'ORDER',   1, 1),
  (51007, 'CUST_CANCEL',  '客户取消',     'ORDER',   1, 1),
  (51008, 'OTHER',        '其他原因',     'OTHER',   1, 1);

-- ---------- 7. 种子：3 张演示预约单 + 2 张收货单（仅演示，不改变库存） ----------
INSERT IGNORE INTO wms_inventory.wms_return_request
  (id, rma_no, owner_id, source_order_no, return_type, warehouse_id, sku_id, batch_no,
   plan_qty, reason_code, reason_note, expected_at, status, create_by, create_time, update_time)
VALUES
  (51010001, 'RMA20261230000001', 3001, 'OUT20261220000001', 'CUSTOMER_RETURN', 4201, 1, 'V51-SEED-01',
   40.000, 'DAMAGED', '外箱挤压破损', '2026-12-31 10:00:00', 'CREATED', 1, NOW(), NOW()),
  (51010002, 'RMA20261230000002', 3001, 'OUT20261221000002', 'CUSTOMER_RETURN', 4201, 1, 'V51-SEED-02',
   25.000, 'QUALITY_FAIL', '客户反馈表面划伤', '2026-12-30 15:00:00', 'APPROVED', 1, NOW(), NOW()),
  (51010003, 'RMA20261230000003', 3001, 'OUT20261222000003', 'EXCHANGE', 4201, 2, 'V51-SEED-03',
   12.000, 'SPEC_MISMATCH', '型号发错需换货', '2026-12-30 16:00:00', 'RECEIVED', 1, NOW(), NOW());

INSERT IGNORE INTO wms_inventory.wms_return_receipt
  (id, receipt_no, rma_id, rma_no, owner_id, source_order_no, warehouse_id, sku_id, batch_no,
   plan_qty, received_qty, reason_code, good_location_id, bad_location_id, qc_result, status, create_by, create_time, update_time)
VALUES
  (51020001, 'RR20261230000001', 51010003, 'RMA20261230000003', 3001, 'OUT20261222000003', 4201, 2, 'V51-SEED-03',
   12.000, 12.000, 'SPEC_MISMATCH', 420101, 420102, 'PENDING', 'RECEIVED', 1, NOW(), NOW());

-- ---------- 8. 种子：V5.1 权限点（sys_menu 500501~500503，授予 role 2/3/4） ----------
INSERT IGNORE INTO sys_menu (id, parent_id, name, path, component, perms, type, sort, status, deleted) VALUES
  (500501, 0, 'V5.1 退货预约', '/v51/request', 'v51/Request', 'wms:v5:rma', 1, 501, 1, 0),
  (500502, 0, 'V5.1 退货收货', '/v51/receipt', 'v51/Receipt', 'wms:v5:receipt', 1, 502, 1, 0),
  (500503, 0, 'V5.1 逆向处置', '/v51/disposal', 'v51/Disposal', 'wms:v5:disposal', 1, 503, 1, 0);

INSERT IGNORE INTO sys_role_menu (role_id, menu_id) VALUES
  (2, 500501), (2, 500502), (2, 500503),
  (3, 500501), (3, 500502), (3, 500503),
  (4, 500501), (4, 500502), (4, 500503);
