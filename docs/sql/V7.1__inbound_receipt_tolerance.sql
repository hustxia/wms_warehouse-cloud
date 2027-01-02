-- WMS V7.1：收货-上架闭环补强（主库 wms_warehouse，入库域 wms-inbound 独占写入）
--   wms_receive_tolerance        收货容差规则（SKU / SUPPLIER 两档作用域，over_ratio/under_ratio 百分比，生效/失效）
--   wms_receive_tolerance_log    收货容差校验决策日志（**只追加：无 deleted 列，无改删端点**）
--   wms_receive_diff             收货差异登记与处理闭环（OVER/SHORT + OPEN/HANDLED/CLOSED）
--   wms_putaway_override_log     上架覆盖建议库位留痕（任务号/建议库位/实际库位/原因/操作人）
--   权限点：sys_menu 710501~710504（wms:v7.1:tolerance / wms:v7.1:diff / wms:v7.1:putaway / wms:v7.1:stats）授予 role 2/3/4
-- 由 scripts/db-migrate.sh 执行（默认库 wms_warehouse），可重复跑；schema_version 幂等记账。
-- 铁律：只 CREATE TABLE IF NOT EXISTS / INSERT IGNORE；本文件不写任何库存数量。
-- 库存数量变动只经 InventoryCoreService（上架执行复用 wms-inbound 既有 WmsInboundBizService.putaway 链路）；
-- 本文件四张表全部是配置/差异/留痕台账，不持有也不修改 wms_inventory.qty_*。

CREATE TABLE IF NOT EXISTS schema_version (
  version VARCHAR(64) NOT NULL, description VARCHAR(200) NOT NULL,
  applied_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, PRIMARY KEY (version)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='数据库迁移版本记录';

-- ---------- 1. 收货容差规则（新增规则零 DDL：只加数据行） ----------
CREATE TABLE IF NOT EXISTS wms_receive_tolerance (
  id BIGINT NOT NULL COMMENT '容差规则ID',
  rule_no VARCHAR(64) NOT NULL COMMENT '规则编号',
  rule_name VARCHAR(128) NOT NULL COMMENT '规则名称',
  scope_type VARCHAR(16) NOT NULL COMMENT '作用域类型：SKU/SUPPLIER',
  sku_id BIGINT DEFAULT NULL COMMENT 'SKU ID（scope_type=SKU 时必填）',
  supplier_id BIGINT DEFAULT NULL COMMENT '供应商ID（scope_type=SUPPLIER 时必填）',
  over_ratio DECIMAL(9,4) NOT NULL DEFAULT 0.0000 COMMENT '超收容差百分比(%)，0 表示不允许超收',
  under_ratio DECIMAL(9,4) NOT NULL DEFAULT 0.0000 COMMENT '短收容差百分比(%)，0 表示不允许短收',
  block TINYINT NOT NULL DEFAULT 1 COMMENT '超容差是否拦截：1=拦截(BLOCK) 0=仅提示(WARN)',
  status VARCHAR(16) NOT NULL DEFAULT 'ENABLED' COMMENT '状态：ENABLED 生效 / DISABLED 失效',
  remark VARCHAR(255) DEFAULT NULL COMMENT '规则说明',
  request_id VARCHAR(64) DEFAULT NULL COMMENT '幂等键',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_receive_tolerance_no (rule_no),
  KEY idx_receive_tolerance_scope (scope_type, sku_id, supplier_id, status),
  KEY idx_receive_tolerance_request (request_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='V7.1 收货容差规则（SKU/供应商两档作用域）';

-- ---------- 2. 收货容差校验决策日志（只追加：无 deleted 列，无改删端点） ----------
CREATE TABLE IF NOT EXISTS wms_receive_tolerance_log (
  id BIGINT NOT NULL COMMENT '决策日志ID',
  log_no VARCHAR(64) NOT NULL COMMENT '决策日志号',
  order_id BIGINT NOT NULL COMMENT '入库单ID',
  order_no VARCHAR(64) DEFAULT NULL COMMENT '入库单号',
  item_id BIGINT NOT NULL COMMENT '入库单明细ID',
  line_no INT DEFAULT NULL COMMENT '行号',
  warehouse_id BIGINT DEFAULT NULL COMMENT '仓库ID',
  owner_id BIGINT DEFAULT NULL COMMENT '货主ID',
  sku_id BIGINT DEFAULT NULL COMMENT 'SKU ID',
  supplier_id BIGINT DEFAULT NULL COMMENT '供应商ID',
  expected_qty DECIMAL(14,3) NOT NULL DEFAULT 0.000 COMMENT '预期数量（后端按明细回显，不接收前端改写）',
  received_qty DECIMAL(14,3) NOT NULL DEFAULT 0.000 COMMENT '本次实收数量',
  total_received_qty DECIMAL(14,3) NOT NULL DEFAULT 0.000 COMMENT '累计实收数量（已收+本次）',
  diff_qty DECIMAL(14,3) NOT NULL DEFAULT 0.000 COMMENT '差值（累计实收-预期，正=超收 负=短收）',
  direction VARCHAR(16) NOT NULL DEFAULT 'NONE' COMMENT '差异方向：OVER/SHORT/NONE',
  tolerance_min DECIMAL(14,3) NOT NULL DEFAULT 0.000 COMMENT '容差下限（可收最小值）',
  tolerance_max DECIMAL(14,3) NOT NULL DEFAULT 0.000 COMMENT '容差上限（可收最大值）',
  over_ratio DECIMAL(9,4) NOT NULL DEFAULT 0.0000 COMMENT '本次命中超收容差百分比(%)',
  under_ratio DECIMAL(9,4) NOT NULL DEFAULT 0.0000 COMMENT '本次命中短收容差百分比(%)',
  hit_rule_id BIGINT DEFAULT NULL COMMENT '命中的容差规则ID（NULL=无规则，按默认 0% 处理）',
  hit_rule_no VARCHAR(64) DEFAULT NULL COMMENT '命中的容差规则编号',
  hit_scope_type VARCHAR(16) DEFAULT NULL COMMENT '命中的作用域：SKU/SUPPLIER/DEFAULT',
  decision VARCHAR(16) NOT NULL COMMENT '决策：ALLOW 放行 / WARN 提示放行 / BLOCK 拦截',
  block_hit TINYINT NOT NULL DEFAULT 0 COMMENT '是否触发拦截：1=是',
  reason VARCHAR(512) DEFAULT NULL COMMENT '决策中文说明',
  request_id VARCHAR(64) DEFAULT NULL COMMENT '幂等键',
  operated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '决策时间',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_receive_tolerance_log_no (log_no),
  KEY idx_receive_tolerance_log_item (item_id, operated_at),
  KEY idx_receive_tolerance_log_order (order_id, operated_at),
  KEY idx_receive_tolerance_log_decision (decision, operated_at),
  KEY idx_receive_tolerance_log_request (request_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='V7.1 收货容差校验决策日志(只追加,无deleted)';

-- ---------- 3. 收货差异登记与处理闭环 ----------
CREATE TABLE IF NOT EXISTS wms_receive_diff (
  id BIGINT NOT NULL COMMENT '收货差异ID',
  diff_no VARCHAR(64) NOT NULL COMMENT '差异单号',
  order_id BIGINT NOT NULL COMMENT '入库单ID',
  order_no VARCHAR(64) DEFAULT NULL COMMENT '入库单号',
  item_id BIGINT NOT NULL COMMENT '入库单明细ID',
  line_no INT DEFAULT NULL COMMENT '行号',
  warehouse_id BIGINT DEFAULT NULL COMMENT '仓库ID',
  owner_id BIGINT DEFAULT NULL COMMENT '货主ID',
  sku_id BIGINT DEFAULT NULL COMMENT 'SKU ID',
  supplier_id BIGINT DEFAULT NULL COMMENT '供应商ID',
  expected_qty DECIMAL(14,3) NOT NULL DEFAULT 0.000 COMMENT '预期数量（后端按明细回显，不接收前端改写）',
  received_qty DECIMAL(14,3) NOT NULL DEFAULT 0.000 COMMENT '实收数量（后端按明细回显，不接收前端改写）',
  diff_qty DECIMAL(14,3) NOT NULL DEFAULT 0.000 COMMENT '差异量（绝对值）',
  direction VARCHAR(16) NOT NULL COMMENT '差异方向：OVER 超收 / SHORT 短收',
  status VARCHAR(16) NOT NULL DEFAULT 'OPEN' COMMENT '处理状态：OPEN 待处理 / HANDLED 已处理 / CLOSED 已闭环',
  handler_by VARCHAR(64) DEFAULT NULL COMMENT '处理人',
  handle_remark VARCHAR(512) DEFAULT NULL COMMENT '处理说明',
  handled_at DATETIME DEFAULT NULL COMMENT '处理时间',
  handle_request_id VARCHAR(64) DEFAULT NULL COMMENT '处理动作幂等键',
  request_id VARCHAR(64) DEFAULT NULL COMMENT '登记幂等键',
  remark VARCHAR(255) DEFAULT NULL COMMENT '登记说明',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_receive_diff_no (diff_no),
  KEY idx_receive_diff_status (status, direction, warehouse_id),
  KEY idx_receive_diff_item (item_id, status),
  KEY idx_receive_diff_request (request_id),
  KEY idx_receive_diff_handle_request (handle_request_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='V7.1 收货差异登记与处理闭环';

-- ---------- 4. 上架覆盖建议库位留痕 ----------
CREATE TABLE IF NOT EXISTS wms_putaway_override_log (
  id BIGINT NOT NULL COMMENT '覆盖留痕ID',
  log_no VARCHAR(64) NOT NULL COMMENT '覆盖留痕号',
  task_id BIGINT DEFAULT NULL COMMENT '上架任务ID（执行后回填；执行前为 NULL）',
  task_no VARCHAR(64) DEFAULT NULL COMMENT '上架任务号（无任务时按单据行生成）',
  order_id BIGINT NOT NULL COMMENT '入库单ID',
  order_no VARCHAR(64) DEFAULT NULL COMMENT '入库单号',
  item_id BIGINT NOT NULL COMMENT '入库单明细ID',
  sku_id BIGINT DEFAULT NULL COMMENT 'SKU ID',
  qty DECIMAL(14,3) NOT NULL DEFAULT 0.000 COMMENT '上架数量',
  suggested_location_id BIGINT DEFAULT NULL COMMENT '建议库位ID（后端按明细回显，不接收前端改写）',
  actual_location_id BIGINT NOT NULL COMMENT '实际库位ID',
  override_reason VARCHAR(512) NOT NULL COMMENT '覆盖原因（缺失直接拒绝）',
  operator VARCHAR(64) DEFAULT NULL COMMENT '操作人',
  request_id VARCHAR(64) DEFAULT NULL COMMENT '幂等键',
  operated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '执行时间',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_putaway_override_no (log_no),
  KEY idx_putaway_override_order (order_id, operated_at),
  KEY idx_putaway_override_task (task_id),
  KEY idx_putaway_override_request (request_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='V7.1 上架覆盖建议库位留痕';

-- ---------- 5. 中文种子（示范口径，9999 为示范虚拟范围；不写任何库存数量） ----------
INSERT IGNORE INTO wms_receive_tolerance
  (id, rule_no, rule_name, scope_type, sku_id, supplier_id, over_ratio, under_ratio, block, status, remark, request_id, create_by)
VALUES
  (710001, 'V71-SEED-TOL-SKU-001', '示范：SKU 超收 2% / 短收 1% 提示', 'SKU', 9999, NULL,
   2.0000, 1.0000, 0, 'ENABLED', '示范：SKU 级容差规则，超容差仅提示不拦截', 'seed-v71-tol-1', 'admin'),
  (710002, 'V71-SEED-TOL-SUP-001', '示范：供应商严格容差（0% 拦截）', 'SUPPLIER', NULL, 9999,
   0.0000, 0.0000, 1, 'ENABLED', '示范：供应商级容差规则，任何差异直接拦截', 'seed-v71-tol-2', 'admin');

INSERT IGNORE INTO wms_receive_tolerance_log
  (id, log_no, order_id, order_no, item_id, line_no, warehouse_id, owner_id, sku_id, supplier_id,
   expected_qty, received_qty, total_received_qty, diff_qty, direction, tolerance_min, tolerance_max,
   over_ratio, under_ratio, hit_rule_id, hit_rule_no, hit_scope_type, decision, block_hit, reason,
   request_id, create_by)
VALUES
  (710101, 'V71-SEED-TOL-LOG-001', 9999, 'V71-SEED-ORDER-001', 9999, 1, 9999, 9999, 9999, 9999,
   100.000, 102.000, 102.000, 2.000, 'OVER', 99.000, 102.000,
   2.0000, 1.0000, 710001, 'V71-SEED-TOL-SKU-001', 'SKU', 'WARN', 0,
   '示范：累计实收 102 在容差上限 102 内，提示放行', 'seed-v71-tol-log-1', 'admin');

INSERT IGNORE INTO wms_receive_diff
  (id, diff_no, order_id, order_no, item_id, line_no, warehouse_id, owner_id, sku_id, supplier_id,
   expected_qty, received_qty, diff_qty, direction, status, handler_by, handle_remark, handled_at,
   handle_request_id, request_id, remark, create_by)
VALUES
  (710201, 'V71-SEED-DIFF-001', 9999, 'V71-SEED-ORDER-001', 9999, 1, 9999, 9999, 9999, 9999,
   100.000, 96.000, 4.000, 'SHORT', 'CLOSED', 'manager1', '示范：短收 4 件已与供应商确认补发，差异闭环',
   NOW(), 'seed-v71-diff-handle-1', 'seed-v71-diff-1', '示范：短收差异登记', 'admin');

INSERT IGNORE INTO wms_putaway_override_log
  (id, log_no, task_id, task_no, order_id, order_no, item_id, sku_id, qty,
   suggested_location_id, actual_location_id, override_reason, operator, request_id, create_by)
VALUES
  (710301, 'V71-SEED-OVERRIDE-001', 0, 'V71-SEED-TASK-001', 9999, 'V71-SEED-ORDER-001', 9999, 9999, 10.000,
   9999, 9999, '示范：建议库位已满，改用同区相邻库位', 'operator1', 'seed-v71-override-1', 'admin');

-- ---------- 6. 权限点与菜单（sys_menu 710501~710504，授 role 2/3/4） ----------
INSERT IGNORE INTO sys_menu (id, parent_id, name, path, component, perms, type, sort, status, deleted) VALUES
  (710501, 0, 'V7.1 收货容差', '/v71/tolerance', 'v71_inbound/tolerance', 'wms:v7.1:tolerance', 1, 11201, 1, 0),
  (710502, 0, 'V7.1 收货差异', '/v71/receive-diff', 'v71_inbound/diff', 'wms:v7.1:diff', 1, 11202, 1, 0),
  (710503, 0, 'V7.1 上架覆盖', '/v71/putaway-override', 'v71_inbound/putaway', 'wms:v7.1:putaway', 1, 11203, 1, 0),
  (710504, 0, 'V7.1 收货上架看板', '/v71/inbound-dashboard', 'v71_inbound/dashboard', 'wms:v7.1:stats', 1, 11204, 1, 0);

INSERT IGNORE INTO sys_role_menu (role_id, menu_id) VALUES
  (2, 710501), (2, 710502), (2, 710503), (2, 710504),
  (3, 710501), (3, 710502), (3, 710503), (3, 710504),
  (4, 710501), (4, 710502), (4, 710503), (4, 710504);

-- ---------- 7. schema_version 幂等记账（db-migrate.sh 亦会记账，INSERT IGNORE 保证重复跑 0 变更） ----------
INSERT IGNORE INTO schema_version (version, description)
VALUES ('V7.1__inbound_receipt_tolerance', 'SQL 迁移：V7.1 收货-上架闭环补强（4 张台账表 + 中文种子 + 菜单 710501~710504）');
