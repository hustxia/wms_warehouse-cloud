-- WMS V5.4：增值服务与组合加工（6 张新表 + 库存 owner_type 隔离 + 菜单/种子）
--   增值工单：wms_vas_work_order / wms_vas_material / wms_vas_charge（收费只追加：无 deleted 列）
--   越库直通：wms_crossdock_task（越库不落真实库位，流水 location_id=0；直通落集货位）
--   寄售 VMI：wms_consignment_ledger（只追加，无 deleted 列）+ 库存侧 owner_type=CONSIGNMENT
--   生产/MES：wms_mes_material_log（只追加，无 deleted 列，按 mes_no+action 双幂等）
--   权限点  ：sys_menu 500801~500803（wms:v5:vas / wms:v5:crossdock / wms:v5:consignment）授予 role 2/3/4
-- 由 scripts/db-migrate.sh 执行（默认库 wms_warehouse）；可重复跑。
-- 铁律：只 CREATE TABLE IF NOT EXISTS / ADD COLUMN；不写任何库存数量。

-- ---------- 1. 库存表补 owner_type（默认 OWNED；寄售行 CONSIGNMENT 不参与普通可用量） ----------
SET @stmt = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE wms_inventory.wms_inventory ADD COLUMN owner_type VARCHAR(24) NOT NULL DEFAULT ''OWNED'' COMMENT ''库存所有权类型:OWNED/CONSIGNMENT(V5.4 M5-18)''',
  'SELECT 1')
  FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = 'wms_inventory' AND TABLE_NAME = 'wms_inventory' AND COLUMN_NAME = 'owner_type');
PREPARE s1 FROM @stmt; EXECUTE s1; DEALLOCATE PREPARE s1;

-- 唯一键扩展为含 owner_type（仅当当前 uk_inv 为旧 5 列时执行；同一货主同库位可分别持有自有与寄售库存）
SET @stmt = (SELECT IF(COUNT(*) = 5,
  'ALTER TABLE wms_inventory.wms_inventory DROP INDEX uk_inv, ADD UNIQUE KEY uk_inv (warehouse_id, owner_id, sku_id, location_id, batch_no, owner_type)',
  'SELECT 1')
  FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = 'wms_inventory' AND TABLE_NAME = 'wms_inventory'
    AND INDEX_NAME = 'uk_inv' AND SEQ_IN_INDEX <= 6);
PREPARE s2 FROM @stmt; EXECUTE s2; DEALLOCATE PREPARE s2;

-- ---------- 2. 增值工单主表（M19-1/2/3/4） ----------
CREATE TABLE IF NOT EXISTS wms_vas_work_order (
  id BIGINT NOT NULL COMMENT '增值工单ID',
  order_no VARCHAR(64) NOT NULL COMMENT '工单号 VAS-...',
  order_type VARCHAR(24) NOT NULL COMMENT 'LABEL/RELABEL/PACK/WEIGH/PROCESS/KIT/UNPACK',
  status VARCHAR(16) NOT NULL DEFAULT 'CREATED' COMMENT 'CREATED/IN_PROGRESS/DONE/CANCELLED',
  warehouse_id BIGINT NOT NULL COMMENT '仓库ID',
  owner_id BIGINT NOT NULL COMMENT '货主ID',
  sku_id BIGINT NOT NULL COMMENT '主SKU(贴标/组套成品/拆套成品)',
  batch_no VARCHAR(64) NOT NULL DEFAULT '' COMMENT '主批次',
  location_id BIGINT NOT NULL COMMENT '作业库位',
  plan_qty DECIMAL(14,3) NOT NULL COMMENT '计划完成数量',
  done_qty DECIMAL(14,3) NOT NULL DEFAULT 0 COMMENT '实际完成数量',
  kit_sku_id BIGINT DEFAULT NULL COMMENT '组套原料SKU / 拆套拆出SKU',
  kit_batch_no VARCHAR(64) DEFAULT NULL COMMENT '组套原料批次 / 拆套拆出批次',
  kit_ratio DECIMAL(14,3) DEFAULT NULL COMMENT '一套对应原料件数',
  kit_location_id BIGINT DEFAULT NULL COMMENT '组套原料库位 / 拆套拆入库位',
  label_template_code VARCHAR(64) DEFAULT NULL COMMENT '标签模板编码',
  charge_basis VARCHAR(16) NOT NULL DEFAULT 'PIECE' COMMENT 'PIECE/HOUR/WEIGHT',
  unit_price DECIMAL(14,2) NOT NULL DEFAULT 0 COMMENT '单价(PIECE按件/HOUR按工时/WEIGHT首重价)',
  labor_hours DECIMAL(10,2) DEFAULT NULL COMMENT '工时(HOUR口径)',
  gross_weight DECIMAL(14,3) DEFAULT NULL COMMENT '实重kg(WEIGHT口径)',
  first_weight DECIMAL(10,2) DEFAULT 1 COMMENT '首重kg',
  continued_unit_price DECIMAL(14,2) DEFAULT 0 COMMENT '续重单价',
  ref_order_no VARCHAR(64) DEFAULT NULL COMMENT '关联出库单号(未完工禁止出库)',
  remark VARCHAR(255) DEFAULT NULL COMMENT '备注',
  request_id VARCHAR(64) DEFAULT NULL,
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_vas_no (order_no),
  KEY idx_vas_status (status),
  KEY idx_vas_owner (owner_id),
  KEY idx_vas_ref (ref_order_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='增值工单(V5.4 M19-1/2/3/4)';

-- ---------- 3. 增值工单耗料明细（M19-1/2/4） ----------
CREATE TABLE IF NOT EXISTS wms_vas_material (
  id BIGINT NOT NULL COMMENT '耗料明细ID',
  work_order_no VARCHAR(64) NOT NULL COMMENT '工单号',
  sku_id BIGINT NOT NULL COMMENT '耗料SKU',
  batch_no VARCHAR(64) NOT NULL DEFAULT '' COMMENT '批次',
  location_id BIGINT NOT NULL COMMENT '库位',
  used_qty DECIMAL(14,3) NOT NULL COMMENT '实际耗用数量',
  unit_name VARCHAR(32) DEFAULT NULL COMMENT '单位',
  remark VARCHAR(255) DEFAULT NULL,
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  KEY idx_vas_mat_no (work_order_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='增值工单耗料明细(V5.4)';

-- ---------- 4. 增值收费明细（只追加：无 deleted 列，不提供改删端点） ----------
CREATE TABLE IF NOT EXISTS wms_vas_charge (
  id BIGINT NOT NULL COMMENT '收费明细ID',
  work_order_no VARCHAR(64) NOT NULL COMMENT '工单号',
  owner_id BIGINT NOT NULL COMMENT '货主ID',
  charge_type VARCHAR(24) NOT NULL COMMENT '工单类型',
  charge_basis VARCHAR(16) NOT NULL COMMENT 'PIECE/HOUR/WEIGHT',
  basis_qty DECIMAL(14,3) NOT NULL COMMENT '计费基数',
  unit_price DECIMAL(14,2) NOT NULL COMMENT '单价',
  amount DECIMAL(14,2) NOT NULL COMMENT '应收金额(示范口径)',
  remark VARCHAR(255) DEFAULT NULL,
  operator VARCHAR(64) DEFAULT NULL,
  operated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_vas_charge_order (work_order_no),
  KEY idx_vas_charge_owner (owner_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='增值收费明细(V5.4,只追加,不做资金流)';

-- ---------- 5. 越库/直通任务（M19-8 / M3-13 / M3-14 / M6-15） ----------
CREATE TABLE IF NOT EXISTS wms_crossdock_task (
  id BIGINT NOT NULL COMMENT '越库任务ID',
  task_no VARCHAR(64) NOT NULL COMMENT '任务号 CD-...',
  task_mode VARCHAR(24) NOT NULL COMMENT 'CROSS_DOCK/FLOW_THROUGH',
  status VARCHAR(16) NOT NULL DEFAULT 'CREATED' COMMENT 'CREATED/DONE/CANCELLED',
  inbound_order_no VARCHAR(64) NOT NULL COMMENT '来源入库单号',
  outbound_order_no VARCHAR(64) NOT NULL COMMENT '目标出库单号',
  warehouse_id BIGINT NOT NULL COMMENT '仓库ID',
  owner_id BIGINT NOT NULL COMMENT '货主ID',
  sku_id BIGINT NOT NULL COMMENT 'SKU',
  batch_no VARCHAR(64) NOT NULL DEFAULT '' COMMENT '批次',
  plan_qty DECIMAL(14,3) NOT NULL COMMENT '越库数量',
  done_qty DECIMAL(14,3) NOT NULL DEFAULT 0 COMMENT '已确认数量',
  staging_location_id BIGINT DEFAULT NULL COMMENT '直通集货位(越库必须为NULL)',
  remark VARCHAR(255) DEFAULT NULL,
  request_id VARCHAR(64) DEFAULT NULL,
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_cd_no (task_no),
  KEY idx_cd_status (status),
  KEY idx_cd_inbound (inbound_order_no),
  KEY idx_cd_outbound (outbound_order_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='越库与直通任务(V5.4)';

-- ---------- 6. 寄售 / VMI 独立台账（只追加：无 deleted 列） ----------
CREATE TABLE IF NOT EXISTS wms_consignment_ledger (
  id BIGINT NOT NULL COMMENT '台账ID',
  ledger_no VARCHAR(64) NOT NULL COMMENT '台账流水号',
  owner_id BIGINT NOT NULL COMMENT '货主ID',
  warehouse_id BIGINT NOT NULL COMMENT '仓库ID',
  sku_id BIGINT NOT NULL COMMENT 'SKU',
  batch_no VARCHAR(64) NOT NULL DEFAULT '' COMMENT '批次',
  location_id BIGINT NOT NULL COMMENT '库位',
  txn_type VARCHAR(24) NOT NULL COMMENT 'CONSIGN_IN/CONSIGN_OUT',
  qty DECIMAL(14,3) NOT NULL COMMENT '数量',
  ref_order_no VARCHAR(64) DEFAULT NULL COMMENT '关联单号',
  remark VARCHAR(255) DEFAULT NULL,
  operator VARCHAR(64) DEFAULT NULL,
  operated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_consignment_no (ledger_no),
  KEY idx_consignment_owner (owner_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='寄售/VMI独立台账(V5.4,只追加)';

-- ---------- 7. MES 领退料幂等日志（只追加：无 deleted 列，不做排程） ----------
CREATE TABLE IF NOT EXISTS wms_mes_material_log (
  id BIGINT NOT NULL COMMENT '日志ID',
  mes_no VARCHAR(64) NOT NULL COMMENT 'MES 领退料单号',
  action VARCHAR(16) NOT NULL COMMENT 'ISSUE/RETURN',
  request_id VARCHAR(64) NOT NULL COMMENT '幂等键',
  order_type VARCHAR(24) NOT NULL COMMENT 'PRODUCE_ISSUE/PRODUCE_IN',
  order_no VARCHAR(64) NOT NULL COMMENT '生成的生产单号',
  warehouse_id BIGINT NOT NULL,
  owner_id BIGINT NOT NULL,
  sku_id BIGINT NOT NULL,
  batch_no VARCHAR(64) NOT NULL DEFAULT '',
  location_id BIGINT NOT NULL,
  qty DECIMAL(14,3) NOT NULL,
  operator VARCHAR(64) DEFAULT NULL,
  operated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_mes_action (mes_no, action),
  UNIQUE KEY uk_mes_request (request_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='MES领退料幂等日志(V5.4,只追加)';

-- ---------- 8. 种子数据（示例工单/越库/寄售台账/MES；只落主库，不动库存数量） ----------
INSERT IGNORE INTO wms_vas_work_order
  (id, order_no, order_type, status, warehouse_id, owner_id, sku_id, batch_no, location_id,
   plan_qty, done_qty, label_template_code, charge_basis, unit_price, remark, create_by)
VALUES
  (540001, 'VAS-SEED-LABEL', 'LABEL', 'DONE', 1001, 1001, 1001, 'V54-SEED', 1001,
   10, 10, 'LBL-STD-100', 'PIECE', 0.50, '示范：纯棉T恤贴标 10 件', 'admin'),
  (540002, 'VAS-SEED-KIT', 'KIT', 'DONE', 1001, 1001, 1001, 'V54-KIT', 1001,
   2, 2, NULL, 'PIECE', 2.00, '示范：组套 2 套', 'admin');

INSERT IGNORE INTO wms_vas_charge
  (id, work_order_no, owner_id, charge_type, charge_basis, basis_qty, unit_price, amount, remark, operator)
VALUES
  (540101, 'VAS-SEED-LABEL', 1001, 'LABEL', 'PIECE', 10, 0.50, 5.00, '示范收费：按件', 'admin'),
  (540102, 'VAS-SEED-KIT', 1001, 'KIT', 'PIECE', 2, 2.00, 4.00, '示范收费：组套按件', 'admin');

INSERT IGNORE INTO wms_crossdock_task
  (id, task_no, task_mode, status, inbound_order_no, outbound_order_no, warehouse_id, owner_id,
   sku_id, batch_no, plan_qty, done_qty, staging_location_id, remark, create_by)
VALUES
  (540201, 'CD-SEED-DOCK', 'CROSS_DOCK', 'DONE', 'IN-SEED-1', 'OUT-SEED-1', 1001, 1001,
   1001, 'V54-SEED', 5, 5, NULL, '示范：到货即出库，不落库位', 'admin'),
  (540202, 'CD-SEED-FLOW', 'FLOW_THROUGH', 'DONE', 'IN-SEED-2', 'OUT-SEED-2', 1001, 1001,
   1002, 'V54-SEED', 3, 3, 1002, '示范：经集货位直通', 'admin');

INSERT IGNORE INTO wms_consignment_ledger
  (id, ledger_no, owner_id, warehouse_id, sku_id, batch_no, location_id, txn_type, qty, ref_order_no, remark, operator)
VALUES
  (540301, 'CS-SEED-1', 1001, 1001, 1001, 'V54-CONSIGN', 1001, 'CONSIGN_IN', 20, 'IN-SEED-CS', '示范：寄售入库', 'admin');

INSERT IGNORE INTO wms_mes_material_log
  (id, mes_no, action, request_id, order_type, order_no, warehouse_id, owner_id, sku_id,
   batch_no, location_id, qty, operator)
VALUES
  (540401, 'MES-SEED-1', 'ISSUE', 'seed-mes-issue-1', 'PRODUCE_ISSUE', 'OUT-SEED-MES',
   1001, 1001, 1001, 'V54-SEED', 1001, 1, 'admin');

-- ---------- 9. 权限点与菜单（sys_menu 500801~500803，授 role 2/3/4） ----------
INSERT IGNORE INTO sys_menu (id, parent_id, name, path, component, perms, type, sort, status, deleted) VALUES
  (500801, 0, 'V5.4 增值与组合加工', '/v54/vas', 'v54/Vas', 'wms:v5:vas', 1, 801, 1, 0),
  (500802, 0, 'V5.4 越库与直通', '/v54/crossdock', 'v54/Crossdock', 'wms:v5:crossdock', 1, 802, 1, 0),
  (500803, 0, 'V5.4 寄售与 VMI', '/v54/consignment', 'v54/Consignment', 'wms:v5:consignment', 1, 803, 1, 0);

INSERT IGNORE INTO sys_role_menu (role_id, menu_id) VALUES
  (2, 500801), (2, 500802), (2, 500803),
  (3, 500801), (3, 500802), (3, 500803),
  (4, 500801), (4, 500802), (4, 500803);
