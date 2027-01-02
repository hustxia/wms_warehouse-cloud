-- WMS V7.1：履约时效与短拣闭环（出库域，主库 wms_warehouse）
--   wms_sla_policy       履约时效口径配置（列转行：一行一条规则，按承运商/客户/默认最小时效聚合，加规则零 DDL）
--   wms_outbound_sla     出库单承诺时效（PICK_DONE/SHIP_OUT + promise_time + calculated_by + NORMAL/AT_RISK/BREACHED）
--   wms_sla_breach_log   超时日志（**只追加：无改删端点**；uk(sla_id,promise_type) 保证重复扫描不重复落日志）
--   wms_repick_task      补拣任务（短拣确认 → CREATED → ASSIGNED → DONE/CANCELLED，非法跃迁拒绝）
--   wms_stockout_close   缺货关闭记录（放弃补拣时关闭订单行并留原因；**不改发运状态**）
--   权限点：sys_menu 721101~721103（wms:v7.1:sla / wms:v7.1:repick / wms:v7.1:board）授予 role 2/3/4
-- 由 scripts/db-migrate.sh 按文件名顺序执行（默认库 wms_warehouse），可重复跑；schema_version 幂等记账。
-- 铁律：只 CREATE TABLE IF NOT EXISTS / INSERT IGNORE；**本文件不写任何库存数量**；
--       出库域一律不直接 UPDATE wms_inventory.qty_*，需要库存变动只能经 InventoryCoreService（跨域待办见交付报告）。
-- 网关路由：全部端点落在 /wms_outbound_order/v71/**（已由 wms-gateway 既有 wms-outbound 路由覆盖，无需改网关配置）。

CREATE TABLE IF NOT EXISTS schema_version (
  version VARCHAR(64) NOT NULL, description VARCHAR(200) NOT NULL,
  applied_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, PRIMARY KEY (version)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='数据库迁移版本记录';

-- ---------- 1. 履约时效口径配置（列转行，加规则零 DDL） ----------
CREATE TABLE IF NOT EXISTS wms_sla_policy (
  id BIGINT NOT NULL COMMENT '时效规则ID',
  policy_code VARCHAR(64) NOT NULL COMMENT '规则编码(唯一)',
  scope_type VARCHAR(16) NOT NULL DEFAULT 'DEFAULT' COMMENT '口径范围:DEFAULT/CARRIER/CUSTOMER',
  carrier VARCHAR(64) NOT NULL DEFAULT '' COMMENT '承运商(scope_type=CARRIER 时生效，其余为空串)',
  customer_id BIGINT NOT NULL DEFAULT 0 COMMENT '客户ID(scope_type=CUSTOMER 时生效，其余为0)',
  promise_type VARCHAR(24) NOT NULL COMMENT '承诺节点:PICK_DONE(拣货完成)/SHIP_OUT(发运出库)',
  promise_minutes INT NOT NULL COMMENT '承诺时效(分钟，从时间基准起算)',
  at_risk_minutes INT NOT NULL DEFAULT 30 COMMENT '临近超时临界阈值(分钟):剩余时间<=该值判定 AT_RISK',
  enabled TINYINT NOT NULL DEFAULT 1 COMMENT '1启用/0停用',
  priority INT NOT NULL DEFAULT 100 COMMENT '同值优先序(数字越小越优先，最终仍取最小时效)',
  remark VARCHAR(255) DEFAULT NULL COMMENT '规则说明',
  request_id VARCHAR(64) DEFAULT NULL COMMENT '幂等键',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_sla_policy_code (policy_code),
  UNIQUE KEY uk_sla_policy_scope (scope_type, carrier, customer_id, promise_type),
  KEY idx_sla_policy_query (promise_type, enabled, promise_minutes),
  KEY idx_sla_policy_request (request_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='V7.1 履约时效口径配置(列转行,加规则零DDL)';

-- ---------- 2. 出库单承诺时效 ----------
CREATE TABLE IF NOT EXISTS wms_outbound_sla (
  id BIGINT NOT NULL COMMENT '承诺时效ID',
  sla_no VARCHAR(64) NOT NULL COMMENT '承诺时效单号',
  order_id BIGINT NOT NULL COMMENT '出库单ID(逻辑外键 wms_outbound_order.id)',
  order_no VARCHAR(64) NOT NULL COMMENT '出库单号',
  warehouse_id BIGINT NOT NULL COMMENT '仓库ID',
  owner_id BIGINT NOT NULL COMMENT '货主ID',
  customer_id BIGINT NOT NULL DEFAULT 0 COMMENT '客户ID(0=无客户)',
  carrier VARCHAR(64) NOT NULL DEFAULT '' COMMENT '承运商(用于承运商口径匹配)',
  promise_type VARCHAR(24) NOT NULL COMMENT '承诺节点:PICK_DONE/SHIP_OUT',
  promise_time DATETIME NOT NULL COMMENT '承诺完成时间(业务字段只读，由口径规则计算)',
  base_time DATETIME NOT NULL COMMENT '时效起算基准时间(默认创建时刻，可回溯订单创建时间)',
  promise_minutes INT NOT NULL COMMENT '命中口径的承诺时效(分钟，快照留痕，规则后改不影响存量)',
  at_risk_minutes INT NOT NULL DEFAULT 30 COMMENT '命中口径的临界阈值(分钟，快照留痕)',
  policy_code VARCHAR(64) DEFAULT NULL COMMENT '命中的时效规则编码',
  calculated_by VARCHAR(255) NOT NULL COMMENT '口径计算说明(业务字段只读，如 MIN(CARRIER:SF=120,CUSTOMER:1001=180))',
  status VARCHAR(16) NOT NULL DEFAULT 'NORMAL' COMMENT '时效状态:NORMAL/AT_RISK/BREACHED',
  breached_at DATETIME DEFAULT NULL COMMENT '实际超时判定时间(业务字段只读)',
  scanned_at DATETIME DEFAULT NULL COMMENT '最近一次判定扫描时间',
  request_id VARCHAR(64) DEFAULT NULL COMMENT '幂等键',
  remark VARCHAR(255) DEFAULT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_outbound_sla_no (sla_no),
  UNIQUE KEY uk_outbound_sla_order_promise (order_id, promise_type),
  KEY idx_outbound_sla_status (status, promise_time),
  KEY idx_outbound_sla_scope (warehouse_id, owner_id, promise_type),
  KEY idx_outbound_sla_request (request_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='V7.1 出库单承诺时效(口径来自wms_sla_policy)';

-- ---------- 3. 超时日志（只追加：无改删端点） ----------
CREATE TABLE IF NOT EXISTS wms_sla_breach_log (
  id BIGINT NOT NULL COMMENT '超时日志ID',
  log_no VARCHAR(64) NOT NULL COMMENT '超时日志号',
  sla_id BIGINT NOT NULL COMMENT '承诺时效ID(逻辑外键 wms_outbound_sla.id)',
  sla_no VARCHAR(64) DEFAULT NULL COMMENT '承诺时效单号',
  order_id BIGINT NOT NULL COMMENT '出库单ID',
  order_no VARCHAR(64) NOT NULL COMMENT '出库单号',
  warehouse_id BIGINT NOT NULL COMMENT '仓库ID',
  owner_id BIGINT NOT NULL COMMENT '货主ID',
  promise_type VARCHAR(24) NOT NULL COMMENT '承诺节点:PICK_DONE/SHIP_OUT',
  promise_time DATETIME NOT NULL COMMENT '承诺完成时间(超时时刻对比基准)',
  breached_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '判定超时时间',
  delay_minutes INT NOT NULL DEFAULT 0 COMMENT '超时分钟数',
  policy_code VARCHAR(64) DEFAULT NULL COMMENT '命中的时效规则编码',
  operator VARCHAR(64) DEFAULT NULL COMMENT '扫描/判定人',
  remark VARCHAR(255) DEFAULT NULL,
  request_id VARCHAR(64) DEFAULT NULL COMMENT '幂等键',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '追加时间',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_sla_breach_log_no (log_no),
  UNIQUE KEY uk_sla_breach_sla (sla_id, promise_type),
  KEY idx_sla_breach_scope (warehouse_id, owner_id, breached_at),
  KEY idx_sla_breach_request (request_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='V7.1 超时日志(只追加,重复扫描不重复落)';

-- ---------- 4. 补拣任务 ----------
CREATE TABLE IF NOT EXISTS wms_repick_task (
  id BIGINT NOT NULL COMMENT '补拣任务ID',
  repick_no VARCHAR(64) NOT NULL COMMENT '补拣任务号',
  pick_task_id BIGINT NOT NULL COMMENT '原拣货任务ID(逻辑外键 wms_pick_task.id)',
  pick_task_no VARCHAR(64) DEFAULT NULL COMMENT '原拣货任务号',
  order_id BIGINT NOT NULL COMMENT '出库单ID',
  order_no VARCHAR(64) NOT NULL COMMENT '出库单号',
  item_id BIGINT NOT NULL COMMENT '出库单明细ID',
  sku_id BIGINT NOT NULL COMMENT 'SKU ID',
  location_id BIGINT DEFAULT NULL COMMENT '原拣货库位ID',
  batch_no VARCHAR(64) DEFAULT NULL COMMENT '批次号',
  wave_no VARCHAR(64) DEFAULT NULL COMMENT '波次号(看板按波次统计)',
  warehouse_id BIGINT NOT NULL COMMENT '仓库ID',
  owner_id BIGINT NOT NULL COMMENT '货主ID',
  short_qty DECIMAL(14,3) NOT NULL COMMENT '短拣量',
  repick_qty DECIMAL(14,3) NOT NULL COMMENT '补拣量(<=短拣量)',
  status VARCHAR(16) NOT NULL DEFAULT 'CREATED' COMMENT '状态机:CREATED→ASSIGNED→DONE/CANCELLED',
  assignee_id BIGINT DEFAULT NULL COMMENT '处理人ID',
  assignee_name VARCHAR(64) DEFAULT NULL COMMENT '处理人姓名/账号',
  confirmed_by VARCHAR(64) DEFAULT NULL COMMENT '短拣确认人',
  confirmed_at DATETIME DEFAULT NULL COMMENT '短拣确认时间',
  assigned_at DATETIME DEFAULT NULL COMMENT '派工时间',
  finished_at DATETIME DEFAULT NULL COMMENT '补拣完成时间',
  cancelled_at DATETIME DEFAULT NULL COMMENT '取消时间',
  short_reason VARCHAR(255) DEFAULT NULL COMMENT '短拣原因',
  cancel_reason VARCHAR(255) DEFAULT NULL COMMENT '取消原因',
  request_id VARCHAR(64) DEFAULT NULL COMMENT '幂等键',
  remark VARCHAR(255) DEFAULT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_repick_no (repick_no),
  KEY idx_repick_order (order_id, status),
  KEY idx_repick_pick_task (pick_task_id, status),
  KEY idx_repick_scope (warehouse_id, owner_id, status),
  KEY idx_repick_assignee (assignee_id, status),
  KEY idx_repick_request (request_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='V7.1 短拣补拣任务(状态机闭环)';

-- ---------- 5. 缺货关闭记录（只追加：无改删端点，不改发运状态） ----------
CREATE TABLE IF NOT EXISTS wms_stockout_close (
  id BIGINT NOT NULL COMMENT '缺货关闭ID',
  close_no VARCHAR(64) NOT NULL COMMENT '缺货关闭单号',
  repick_id BIGINT NOT NULL COMMENT '补拣任务ID(逻辑外键 wms_repick_task.id)',
  repick_no VARCHAR(64) DEFAULT NULL COMMENT '补拣任务号',
  order_id BIGINT NOT NULL COMMENT '出库单ID',
  order_no VARCHAR(64) NOT NULL COMMENT '出库单号',
  item_id BIGINT NOT NULL COMMENT '出库单明细ID',
  line_no INT DEFAULT NULL COMMENT '出库单行号',
  sku_id BIGINT NOT NULL COMMENT 'SKU ID',
  warehouse_id BIGINT NOT NULL COMMENT '仓库ID',
  owner_id BIGINT NOT NULL COMMENT '货主ID',
  short_qty DECIMAL(14,3) NOT NULL DEFAULT 0.000 COMMENT '被关闭的短拣量',
  closed_qty DECIMAL(14,3) NOT NULL DEFAULT 0.000 COMMENT '本次关闭数量',
  reason_code VARCHAR(64) NOT NULL COMMENT '缺货原因:OUT_OF_STOCK/SKU_DISABLED/OWNER_CANCEL/QUALITY_HOLD/OTHER',
  reason VARCHAR(255) NOT NULL COMMENT '缺货原因中文说明',
  order_status_before VARCHAR(24) DEFAULT NULL COMMENT '关闭前出库单状态(留痕，不改单)',
  item_status_after VARCHAR(24) DEFAULT NULL COMMENT '关闭后订单行状态(部分满足，不改发运)',
  operator VARCHAR(64) DEFAULT NULL COMMENT '操作人',
  request_id VARCHAR(64) DEFAULT NULL COMMENT '幂等键',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '关闭时间',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_stockout_close_no (close_no),
  KEY idx_stockout_close_repick (repick_id),
  KEY idx_stockout_close_item (order_id, item_id),
  KEY idx_stockout_close_scope (warehouse_id, owner_id, created_at),
  KEY idx_stockout_close_request (request_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='V7.1 缺货关闭记录(只追加,不改发运状态)';

-- ---------- 6. 中文种子：时效口径规则（示范口径，不写任何库存数量） ----------
INSERT IGNORE INTO wms_sla_policy
  (id, policy_code, scope_type, carrier, customer_id, promise_type, promise_minutes, at_risk_minutes,
   enabled, priority, remark, request_id, create_by)
VALUES
  (720001, 'V71-POLICY-DFT-PICK', 'DEFAULT', '', 0, 'PICK_DONE', 240, 60, 1, 100,
   '示范：默认拣货完成时限 240 分钟，剩余 60 分钟内判定临近超时', 'seed-v71-policy', 'admin'),
  (720002, 'V71-POLICY-DFT-SHIP', 'DEFAULT', '', 0, 'SHIP_OUT', 720, 120, 1, 100,
   '示范：默认发运出库时限 720 分钟，剩余 120 分钟内判定临近超时', 'seed-v71-policy', 'admin'),
  (720003, 'V71-POLICY-CARRIER-SF', 'CARRIER', 'SF', 0, 'SHIP_OUT', 480, 90, 1, 50,
   '示范：顺丰承运时效加严到 480 分钟(与默认口径取最小)', 'seed-v71-policy', 'admin'),
  (720004, 'V71-POLICY-CUST-1001', 'CUSTOMER', '', 1001, 'PICK_DONE', 180, 45, 1, 60,
   '示范：客户 1001 拣货时限加严到 180 分钟(与默认口径取最小)', 'seed-v71-policy', 'admin'),
  (720005, 'V71-POLICY-CARRIER-JD', 'CARRIER', 'JD', 0, 'SHIP_OUT', 600, 120, 0, 60,
   '示范：京东承运规则已停用(用于验证 enabled 过滤)', 'seed-v71-policy', 'admin');

-- ---------- 7. 中文种子：承诺时效（9999 为示范虚拟单，口径自洽，不回写任何库存） ----------
INSERT IGNORE INTO wms_outbound_sla
  (id, sla_no, order_id, order_no, warehouse_id, owner_id, customer_id, carrier, promise_type,
   promise_time, base_time, promise_minutes, at_risk_minutes, policy_code, calculated_by, status,
   scanned_at, request_id, remark, create_by)
VALUES
  (720011, 'V71-SEED-SLA-001', 9999, 'V71-SEED-ORDER-001', 9999, 9999, 1001, 'SF', 'PICK_DONE',
   DATE_ADD(NOW(), INTERVAL 200 MINUTE), NOW(), 180, 45, 'V71-POLICY-CUST-1001',
   'MIN(CUSTOMER:1001=180, DEFAULT=240)=180 分钟', 'NORMAL', NULL, 'seed-v71-sla', '示范：客户1001拣货时限承诺', 'admin'),
  (720012, 'V71-SEED-SLA-002', 9999, 'V71-SEED-ORDER-001', 9999, 9999, 1001, 'SF', 'SHIP_OUT',
   DATE_ADD(NOW(), INTERVAL 460 MINUTE), NOW(), 480, 90, 'V71-POLICY-CARRIER-SF',
   'MIN(CARRIER:SF=480, DEFAULT=720)=480 分钟', 'NORMAL', NULL, 'seed-v71-sla', '示范：顺丰承运发运时限承诺', 'admin');

-- ---------- 8. 中文种子：超时日志（只追加示范行） ----------
INSERT IGNORE INTO wms_sla_breach_log
  (id, log_no, sla_id, sla_no, order_id, order_no, warehouse_id, owner_id, promise_type,
   promise_time, breached_at, delay_minutes, policy_code, operator, remark, request_id, create_by)
VALUES
  (720021, 'V71-SEED-BREACH-001', 720011, 'V71-SEED-SLA-001', 9999, 'V71-SEED-ORDER-001', 9999, 9999, 'PICK_DONE',
   DATE_SUB(NOW(), INTERVAL 30 MINUTE), NOW(), 30, 'V71-POLICY-CUST-1001', 'admin',
   '示范：拣货时限已超时 30 分钟（只追加留痕，重复扫描不再追加）', 'seed-v71-breach', 'admin');

-- ---------- 9. 中文种子：补拣任务（示范：短拣 3 件已派工） ----------
INSERT IGNORE INTO wms_repick_task
  (id, repick_no, pick_task_id, pick_task_no, order_id, order_no, item_id, sku_id, location_id, batch_no,
   wave_no, warehouse_id, owner_id, short_qty, repick_qty, status, assignee_id, assignee_name,
   confirmed_by, confirmed_at, assigned_at, short_reason, request_id, remark, create_by)
VALUES
  (720031, 'V71-SEED-REPICK-001', 9999, 'V71-SEED-PICK-001', 9999, 'V71-SEED-ORDER-001', 9999, 9999, 9999, 'V71-SEED-BATCH',
   'V71-SEED-WAVE-001', 9999, 9999, 3.000, 3.000, 'ASSIGNED', 1, 'operator1',
   'admin', NOW(), NOW(), '示范：库位实物不足导致短拣 3 件', 'seed-v71-repick', '示范：补拣任务已派工给 operator1', 'admin');

-- ---------- 10. 中文种子：缺货关闭记录（示范：放弃补拣关闭订单行，不改发运） ----------
INSERT IGNORE INTO wms_stockout_close
  (id, close_no, repick_id, repick_no, order_id, order_no, item_id, line_no, sku_id, warehouse_id, owner_id,
   short_qty, closed_qty, reason_code, reason, order_status_before, item_status_after, operator, request_id, create_by)
VALUES
  (720041, 'V71-SEED-STOCKOUT-001', 720031, 'V71-SEED-REPICK-001', 9999, 'V71-SEED-ORDER-001', 9999, 1, 9999, 9999, 9999,
   3.000, 3.000, 'OUT_OF_STOCK', '示范：库位已无实物，放弃补拣并关闭订单行（订单不置为已发运）',
   'ALLOCATED', 'PARTIAL', 'admin', 'seed-v71-stockout', 'admin');

-- ---------- 11. 权限点与菜单（sys_menu 721101~721103，授 role 2/3/4） ----------
INSERT IGNORE INTO sys_menu (id, parent_id, name, path, component, perms, type, sort, status, deleted) VALUES
  (721101, 0, 'V7.1 承诺时效', '/v71/sla', 'v71_outbound/sla', 'wms:v7.1:sla', 1, 1301, 1, 0),
  (721102, 0, 'V7.1 短拣补拣', '/v71/repick', 'v71_outbound/repick', 'wms:v7.1:repick', 1, 1302, 1, 0),
  (721103, 0, 'V7.1 履约看板', '/v71/fulfillment-board', 'v71_outbound/board', 'wms:v7.1:board', 1, 1303, 1, 0);

INSERT IGNORE INTO sys_role_menu (role_id, menu_id) VALUES
  (2, 721101), (2, 721102), (2, 721103),
  (3, 721101), (3, 721102), (3, 721103),
  (4, 721101), (4, 721102), (4, 721103);

-- ---------- 12. schema_version 幂等记账（db-migrate.sh 亦会 INSERT IGNORE 记账） ----------
INSERT IGNORE INTO schema_version (version, description) VALUES
  ('V7.1__outbound_sla_repick', 'SQL 迁移：V7.1 履约时效与短拣闭环（出库域 5 表 + 中文种子 7200xx + 菜单 721101~721103）');
