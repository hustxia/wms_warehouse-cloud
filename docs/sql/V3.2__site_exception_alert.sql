-- WMS V3.2：现场节点（月台/预约/打包/装车）+ 异常单与审批 + 库存调整单 + 预警与站内通知 + 盘点计划
-- 由 scripts/db-migrate.sh 按文件名顺序执行，成功后在 schema_version 记账；可重复跑。
-- 只新增表与种子，不改已有列语义；库存数量变化仍只经 InventoryCoreService，本文件不含任何库存写。
-- 挂审批的表（wms_exception_order / wms_inventory_adjust）必须在主库：BuiltinFlowService 用 wms-system 主库 JDBC 直 UPDATE。

-- ---------- 1. 月台档案 ----------
CREATE TABLE IF NOT EXISTS wms_dock (
  id BIGINT NOT NULL COMMENT '月台ID',
  dock_code VARCHAR(64) NOT NULL COMMENT '月台编码',
  dock_name VARCHAR(128) NOT NULL COMMENT '月台名称',
  warehouse_id BIGINT NOT NULL COMMENT '仓库ID',
  dock_type VARCHAR(16) NOT NULL DEFAULT 'BOTH' COMMENT '类型:RECEIVE/SHIP/BOTH',
  status VARCHAR(16) NOT NULL DEFAULT 'FREE' COMMENT '状态:FREE空闲/OCCUPIED占用/DISABLED停用',
  current_appointment_id BIGINT DEFAULT NULL COMMENT '当前占用预约ID',
  remark VARCHAR(255) DEFAULT NULL COMMENT '备注',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_dock_code (dock_code),
  KEY idx_dock_wh (warehouse_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='月台档案';

INSERT INTO wms_dock (id, dock_code, dock_name, warehouse_id, dock_type, status, remark) VALUES
  (410001, 'D001', '收货月台1', 1001, 'RECEIVE', 'FREE', '一号收货月台'),
  (410002, 'D002', '收货月台2', 1001, 'RECEIVE', 'FREE', '二号收货月台'),
  (410003, 'D003', '发货月台1', 1001, 'SHIP', 'FREE', '一号发货月台'),
  (410004, 'D004', '发货月台2', 1001, 'BOTH', 'FREE', '收发共用月台')
ON DUPLICATE KEY UPDATE
  dock_name = VALUES(dock_name), warehouse_id = VALUES(warehouse_id), dock_type = VALUES(dock_type),
  remark = VALUES(remark), deleted = 0;

-- ---------- 2. 预约收货与到货登记 ----------
CREATE TABLE IF NOT EXISTS wms_receipt_appointment (
  id BIGINT NOT NULL COMMENT '预约ID',
  appoint_no VARCHAR(64) NOT NULL COMMENT '预约单号',
  inbound_order_id BIGINT NOT NULL COMMENT '入库单ID',
  inbound_order_no VARCHAR(64) NOT NULL COMMENT '入库单号',
  supplier_id BIGINT DEFAULT NULL COMMENT '供应商ID',
  vehicle_no VARCHAR(32) DEFAULT NULL COMMENT '车牌号',
  dock_id BIGINT DEFAULT NULL COMMENT '月台ID',
  expected_arrive DATETIME DEFAULT NULL COMMENT '预计到货时间',
  actual_arrive DATETIME DEFAULT NULL COMMENT '实际到货时间',
  status VARCHAR(16) NOT NULL DEFAULT 'BOOKED' COMMENT 'BOOKED预约/ARRIVED已到货/RECEIVING收货中/DONE完成/CANCELLED取消',
  request_id VARCHAR(64) NOT NULL COMMENT '幂等键',
  remark VARCHAR(255) DEFAULT NULL COMMENT '备注',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_appoint_no (appoint_no),
  UNIQUE KEY uk_request (request_id),
  KEY idx_appt_order (inbound_order_id, status),
  KEY idx_appt_dock (dock_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='收货预约与到货登记';

INSERT INTO wms_receipt_appointment
  (id, appoint_no, inbound_order_id, inbound_order_no, supplier_id, vehicle_no, dock_id, expected_arrive, actual_arrive, status, request_id, remark)
VALUES
  (420001, 'AP-DEMO-0001', 1001, 'IB-DEMO-0001', NULL, '沪A12345', 410001, '2026-12-20 09:00:00', '2026-12-20 09:12:00', 'DONE', 'seed-appt-1', '演示：已完成收货的预约'),
  (420002, 'AP-DEMO-0002', 1001, 'IB-DEMO-0002', NULL, '苏B67890', NULL, '2026-12-21 14:00:00', NULL, 'CANCELLED', 'seed-appt-2', '演示：供应商取消到货')
ON DUPLICATE KEY UPDATE
  status = VALUES(status), remark = VALUES(remark), deleted = 0;

-- ---------- 3. 打包/称重（复核复用 V3.1 wms_pda_check_record） ----------
CREATE TABLE IF NOT EXISTS wms_package (
  id BIGINT NOT NULL COMMENT '包裹ID',
  package_no VARCHAR(64) NOT NULL COMMENT '箱号',
  order_id BIGINT NOT NULL COMMENT '出库单ID',
  order_no VARCHAR(64) NOT NULL COMMENT '出库单号',
  warehouse_id BIGINT DEFAULT NULL COMMENT '仓库ID',
  item_json TEXT COMMENT '箱内明细(JSON数组:skuId/skuCode/qty/batchNo)',
  theory_weight DECIMAL(10,3) DEFAULT NULL COMMENT '理论重量kg(SKU.weight×数量)',
  actual_weight DECIMAL(10,3) DEFAULT NULL COMMENT '实测重量kg(人工录入)',
  weight_tolerance_pct DECIMAL(5,2) NOT NULL DEFAULT 5.00 COMMENT '允许偏差百分比',
  status VARCHAR(24) NOT NULL DEFAULT 'CREATED' COMMENT 'CREATED/WEIGHT_OK/WEIGHT_MISMATCH/PACKED/LOADED',
  request_id VARCHAR(64) NOT NULL COMMENT '幂等键',
  operator VARCHAR(64) DEFAULT NULL COMMENT '打包人',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_package_no (package_no),
  UNIQUE KEY uk_request (request_id),
  KEY idx_pkg_order (order_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='出库包裹(打包/称重)';

INSERT INTO wms_package
  (id, package_no, order_id, order_no, warehouse_id, item_json, theory_weight, actual_weight, status, request_id, operator)
VALUES
  (430001, 'PK-DEMO-0001', 999999, 'OB-DEMO-0001', 1001, '[{"skuCode":"SKU1001","qty":10}]', 12.500, 12.400, 'PACKED', 'seed-pkg-1', 'admin')
ON DUPLICATE KEY UPDATE
  theory_weight = VALUES(theory_weight), actual_weight = VALUES(actual_weight), status = VALUES(status), deleted = 0;

-- ---------- 4. 集货与装车 ----------
CREATE TABLE IF NOT EXISTS wms_load_order (
  id BIGINT NOT NULL COMMENT '装车单ID',
  load_no VARCHAR(64) NOT NULL COMMENT '装车单号',
  warehouse_id BIGINT NOT NULL COMMENT '仓库ID',
  carrier VARCHAR(64) DEFAULT NULL COMMENT '承运商',
  vehicle_no VARCHAR(32) DEFAULT NULL COMMENT '车牌号',
  driver VARCHAR(64) DEFAULT NULL COMMENT '司机',
  seal_no VARCHAR(64) DEFAULT NULL COMMENT '封签号',
  status VARCHAR(16) NOT NULL DEFAULT 'LOADING' COMMENT 'LOADING装车中/SEALED已封签/SHIPPED已发运/CANCELLED取消',
  request_id VARCHAR(64) NOT NULL COMMENT '幂等键',
  shipped_at DATETIME DEFAULT NULL COMMENT '发运时间',
  remark VARCHAR(255) DEFAULT NULL,
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_load_no (load_no),
  UNIQUE KEY uk_request (request_id),
  KEY idx_load_status (warehouse_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='装车单';

CREATE TABLE IF NOT EXISTS wms_load_order_item (
  id BIGINT NOT NULL COMMENT '装车明细ID',
  load_id BIGINT NOT NULL COMMENT '装车单ID',
  order_id BIGINT NOT NULL COMMENT '出库单ID',
  order_no VARCHAR(64) NOT NULL COMMENT '出库单号',
  package_id BIGINT DEFAULT NULL COMMENT '包裹ID(可空=整单散件)',
  staging_location VARCHAR(64) DEFAULT NULL COMMENT '集货位',
  loaded_at DATETIME DEFAULT NULL COMMENT '装车时间',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_load_order (load_id, order_id),
  KEY idx_load_item_order (order_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='装车明细(集货)';

INSERT INTO wms_load_order
  (id, load_no, warehouse_id, carrier, vehicle_no, driver, seal_no, status, request_id, shipped_at, remark)
VALUES
  (440001, 'LD-DEMO-0001', 1001, '顺丰速运', '沪C88888', '张师傅', 'SEAL-DEMO-001', 'SHIPPED', 'seed-load-1', '2026-12-20 16:30:00', '演示：已发运装车单')
ON DUPLICATE KEY UPDATE status = VALUES(status), remark = VALUES(remark), deleted = 0;

INSERT INTO wms_load_order_item (id, load_id, order_id, order_no, package_id, staging_location, loaded_at)
VALUES (440101, 440001, 999999, 'OB-DEMO-0001', 430001, 'STAGE-A01', '2026-12-20 16:10:00')
ON DUPLICATE KEY UPDATE staging_location = VALUES(staging_location), deleted = 0;

-- ---------- 5. 统一异常单 + 处理日志 ----------
CREATE TABLE IF NOT EXISTS wms_exception_order (
  id BIGINT NOT NULL COMMENT '异常单ID',
  exception_no VARCHAR(64) NOT NULL COMMENT '异常单号',
  exception_type VARCHAR(32) NOT NULL COMMENT 'RECEIPT_DIFF/PUTAWAY/PICK/STOCKTAKE_DIFF/INVENTORY_ADJUST/OTHER',
  warehouse_id BIGINT DEFAULT NULL COMMENT '仓库ID',
  ref_order_type VARCHAR(32) DEFAULT NULL COMMENT '关联单据类型:INBOUND/OUTBOUND/STOCKTAKE',
  ref_order_id BIGINT DEFAULT NULL COMMENT '关联单据ID',
  ref_order_no VARCHAR(64) DEFAULT NULL COMMENT '关联单据号',
  title VARCHAR(128) NOT NULL COMMENT '异常标题',
  content TEXT COMMENT '异常描述',
  reason_code VARCHAR(64) DEFAULT NULL COMMENT '原因码(定责必填)',
  responsible VARCHAR(64) DEFAULT NULL COMMENT '责任人用户名(定责)',
  status VARCHAR(16) NOT NULL DEFAULT 'OPEN' COMMENT 'OPEN/ASSIGNED/IN_APPROVAL/RESOLVED/CLOSED',
  approval_status CHAR(1) NOT NULL DEFAULT '0' COMMENT '审批状态:0草稿1待审2通过3驳回(BuiltinFlowService)',
  priority INT NOT NULL DEFAULT 0 COMMENT '优先级(大者优先)',
  request_id VARCHAR(64) NOT NULL COMMENT '幂等键',
  close_reason VARCHAR(255) DEFAULT NULL COMMENT '关闭理由',
  closed_at DATETIME DEFAULT NULL COMMENT '关闭时间',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_exception_no (exception_no),
  UNIQUE KEY uk_request (request_id),
  KEY idx_ex_type (exception_type, status),
  KEY idx_ex_ref (ref_order_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='统一异常单';

CREATE TABLE IF NOT EXISTS wms_exception_log (
  id BIGINT NOT NULL COMMENT '日志ID',
  exception_id BIGINT NOT NULL COMMENT '异常单ID',
  action VARCHAR(16) NOT NULL COMMENT 'REGISTER/ASSIGN/SUBMIT/APPROVE/REJECT/RESOLVE/CLOSE',
  from_status VARCHAR(16) DEFAULT NULL COMMENT '动作前业务状态',
  to_status VARCHAR(16) DEFAULT NULL COMMENT '动作后业务状态',
  operator VARCHAR(64) DEFAULT NULL COMMENT '操作人',
  comment VARCHAR(512) DEFAULT NULL COMMENT '处理意见',
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  KEY idx_exlog (exception_id, create_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='异常单处理日志';

INSERT INTO wms_exception_order
  (id, exception_no, exception_type, warehouse_id, ref_order_type, ref_order_no, title, content, reason_code, responsible, status, approval_status, priority, request_id, close_reason, closed_at)
VALUES
  (450001, 'EX-DEMO-0001', 'RECEIPT_DIFF', 1001, 'INBOUND', 'IB-DEMO-0001', '收货数量短少', '预约到货 100 件，实收 96 件，短少 4 件待供应商确认', NULL, NULL, 'OPEN', '0', 1, 'seed-ex-1', NULL, NULL),
  (450002, 'EX-DEMO-0002', 'STOCKTAKE_DIFF', 1001, 'STOCKTAKE', 'ST-DEMO-0001', '盘点盘亏已核销', 'A 区盘点盘亏 2 件，原因：破损报废，已审批关闭', 'DAMAGE', 'manager1', 'CLOSED', '2', 0, 'seed-ex-2', '破损报废，已核销', '2026-12-21 10:00:00')
ON DUPLICATE KEY UPDATE
  title = VALUES(title), content = VALUES(content), status = VALUES(status), approval_status = VALUES(approval_status), deleted = 0;

INSERT INTO wms_exception_log (id, exception_id, action, from_status, to_status, operator, comment)
SELECT 450101, 450002, 'CLOSE', 'RESOLVED', 'CLOSED', 'manager1', '盘点差异审批通过并核销'
WHERE NOT EXISTS (SELECT 1 FROM wms_exception_log WHERE id = 450101);

-- ---------- 6. 独立库存调整单（审批通过才允许执行） ----------
CREATE TABLE IF NOT EXISTS wms_inventory_adjust (
  id BIGINT NOT NULL COMMENT '调整单ID',
  adjust_no VARCHAR(64) NOT NULL COMMENT '调整单号',
  warehouse_id BIGINT NOT NULL COMMENT '仓库ID',
  sku_id BIGINT NOT NULL COMMENT 'SKU ID',
  location_id BIGINT NOT NULL COMMENT '库位ID',
  batch_no VARCHAR(64) DEFAULT NULL COMMENT '批次号',
  adjust_type VARCHAR(16) NOT NULL COMMENT 'INCREASE盘盈/DECREASE盘亏',
  qty DECIMAL(14,3) NOT NULL COMMENT '调整数量(正数)',
  reason_code VARCHAR(64) NOT NULL COMMENT '原因码',
  reason VARCHAR(255) DEFAULT NULL COMMENT '调整说明',
  status VARCHAR(16) NOT NULL DEFAULT 'DRAFT' COMMENT 'DRAFT/IN_APPROVAL/APPROVED/EXECUTED/REJECTED/CANCELLED',
  approval_status CHAR(1) NOT NULL DEFAULT '0' COMMENT '审批状态:0草稿1待审2通过3驳回',
  request_id VARCHAR(64) NOT NULL COMMENT '幂等键(创建)',
  execute_request_id VARCHAR(64) DEFAULT NULL COMMENT '执行幂等键(库存调整)',
  executed_at DATETIME DEFAULT NULL COMMENT '执行时间',
  execute_msg VARCHAR(255) DEFAULT NULL COMMENT '执行结果说明',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_adjust_no (adjust_no),
  UNIQUE KEY uk_request (request_id),
  KEY idx_adjust_status (status),
  KEY idx_adjust_sku (sku_id, warehouse_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='独立库存调整单';

INSERT INTO wms_inventory_adjust
  (id, adjust_no, warehouse_id, sku_id, location_id, batch_no, adjust_type, qty, reason_code, reason, status, approval_status, request_id)
VALUES
  (460001, 'ADJ-DEMO-0001', 1001, 1001, 1001, 'B20260101', 'INCREASE', 2.000, 'SURPLUS', '演示：复盘发现账外库存，待提交审批', 'DRAFT', '0', 'seed-adj-1'),
  (460002, 'ADJ-DEMO-0002', 1001, 1002, 1002, 'B20260102', 'DECREASE', 1.000, 'DAMAGE', '演示：破损调整被驳回', 'REJECTED', '3', 'seed-adj-2')
ON DUPLICATE KEY UPDATE
  reason = VALUES(reason), status = VALUES(status), approval_status = VALUES(approval_status), deleted = 0;

-- ---------- 7. 预警规则与事件 ----------
CREATE TABLE IF NOT EXISTS wms_alert_rule (
  id BIGINT NOT NULL COMMENT '规则ID',
  rule_code VARCHAR(64) NOT NULL COMMENT '规则编码',
  rule_name VARCHAR(128) NOT NULL COMMENT '规则名称',
  rule_type VARCHAR(24) NOT NULL COMMENT 'OUT_OF_STOCK/OVER_STOCK/TASK_TIMEOUT/EXPIRY',
  warehouse_id BIGINT DEFAULT NULL COMMENT '仓库ID(空=全部)',
  sku_id BIGINT DEFAULT NULL COMMENT 'SKU ID(空=全部)',
  threshold DECIMAL(14,3) NOT NULL DEFAULT 0 COMMENT '阈值:缺货=可用量下限/超储=在库上限/超时=分钟/效期=剩余天数',
  notify_users VARCHAR(512) NOT NULL DEFAULT 'admin' COMMENT '接收人用户名(逗号分隔)',
  enabled TINYINT NOT NULL DEFAULT 1 COMMENT '1启用0停用',
  remark VARCHAR(255) DEFAULT NULL,
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_rule_code (rule_code),
  KEY idx_alert_type (rule_type, enabled)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='预警规则';

CREATE TABLE IF NOT EXISTS wms_alert_event (
  id BIGINT NOT NULL COMMENT '事件ID',
  event_no VARCHAR(64) NOT NULL COMMENT '事件编号',
  rule_id BIGINT NOT NULL COMMENT '规则ID',
  rule_type VARCHAR(24) NOT NULL COMMENT '规则类型冗余',
  biz_key VARCHAR(128) NOT NULL COMMENT '业务键(如 skuId:warehouseId / poolTaskId)',
  dedup_key VARCHAR(192) NOT NULL COMMENT '去重键 ruleId:bizKey',
  title VARCHAR(128) NOT NULL COMMENT '标题',
  content VARCHAR(512) DEFAULT NULL COMMENT '详情',
  level VARCHAR(16) NOT NULL DEFAULT 'WARN' COMMENT 'INFO/WARN/CRITICAL',
  status VARCHAR(16) NOT NULL DEFAULT 'OPEN' COMMENT 'OPEN未处理/ACK已确认/CLOSED已恢复',
  notify_count INT NOT NULL DEFAULT 0 COMMENT '已通知次数',
  first_seen_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '首次命中',
  last_seen_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '最近命中',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_event_no (event_no),
  UNIQUE KEY uk_dedup (dedup_key),
  KEY idx_event_status (status, rule_type)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='预警事件';

INSERT INTO wms_alert_rule
  (id, rule_code, rule_name, rule_type, warehouse_id, sku_id, threshold, notify_users, enabled, remark)
VALUES
  (470001, 'AL-OUT-001', 'SKU1001 缺货预警', 'OUT_OF_STOCK', 1001, 1001, 10.000, 'admin,manager1', 1, '可用量低于 10 触发'),
  (470002, 'AL-OVER-001', '仓库超储预警', 'OVER_STOCK', 1001, NULL, 1000.000, 'admin', 1, '单 SKU 在库超过 1000 触发'),
  (470003, 'AL-TIMEOUT-001', '任务超时预警', 'TASK_TIMEOUT', 1001, NULL, 60.000, 'admin', 1, '任务池任务超过 60 分钟未完成'),
  (470004, 'AL-EXPIRY-001', '临期预警(30天)', 'EXPIRY', 1001, NULL, 30.000, 'admin', 1, '效期剩余不足 30 天')
ON DUPLICATE KEY UPDATE
  rule_name = VALUES(rule_name), threshold = VALUES(threshold), notify_users = VALUES(notify_users),
  enabled = VALUES(enabled), remark = VALUES(remark), deleted = 0;

INSERT INTO wms_alert_event
  (id, event_no, rule_id, rule_type, biz_key, dedup_key, title, content, level, status, notify_count)
VALUES
  (470101, 'AE-DEMO-0001', 470001, 'OUT_OF_STOCK', '1001:1001', 'seed:470001:1001:1001', 'SKU1001 可用量不足', '演示事件：可用量 6 低于阈值 10', 'WARN', 'OPEN', 1)
ON DUPLICATE KEY UPDATE title = VALUES(title), content = VALUES(content), deleted = 0;

-- ---------- 8. 站内通知 ----------
CREATE TABLE IF NOT EXISTS wms_notify_message (
  id BIGINT NOT NULL COMMENT '消息ID',
  msg_no VARCHAR(64) NOT NULL COMMENT '消息编号',
  title VARCHAR(128) NOT NULL COMMENT '标题',
  content VARCHAR(512) DEFAULT NULL COMMENT '内容',
  msg_type VARCHAR(16) NOT NULL DEFAULT 'ALERT' COMMENT 'ALERT预警/EXCEPTION异常/TASK任务/SYSTEM系统',
  ref_id BIGINT DEFAULT NULL COMMENT '关联ID(事件/异常单)',
  receiver VARCHAR(64) NOT NULL COMMENT '接收人用户名',
  read_flag TINYINT NOT NULL DEFAULT 0 COMMENT '0未读1已读',
  read_at DATETIME DEFAULT NULL COMMENT '阅读时间',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_msg_no (msg_no),
  KEY idx_notify_receiver (receiver, read_flag, create_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='站内通知';

INSERT INTO wms_notify_message (id, msg_no, title, content, msg_type, ref_id, receiver, read_flag, read_at)
VALUES
  (480001, 'NM-DEMO-0001', 'SKU1001 可用量不足', '可用量 6 低于阈值 10，请及时补货', 'ALERT', 470101, 'admin', 0, NULL),
  (480002, 'NM-DEMO-0002', '盘点差异已关闭', 'EX-DEMO-0002 盘点盘亏已核销关闭', 'EXCEPTION', 450002, 'admin', 1, '2026-12-21 10:05:00')
ON DUPLICATE KEY UPDATE title = VALUES(title), content = VALUES(content), deleted = 0;

-- ---------- 9. 盘点计划 ----------
CREATE TABLE IF NOT EXISTS wms_stocktake_plan (
  id BIGINT NOT NULL COMMENT '计划ID',
  plan_no VARCHAR(64) NOT NULL COMMENT '计划编号',
  plan_name VARCHAR(128) NOT NULL COMMENT '计划名称',
  warehouse_id BIGINT NOT NULL COMMENT '仓库ID',
  zone_id BIGINT DEFAULT NULL COMMENT '库区ID(空=全仓)',
  cycle_type VARCHAR(16) NOT NULL DEFAULT 'WEEKLY' COMMENT '周期:DAILY/WEEKLY/MONTHLY/ONCE',
  cycle_day INT DEFAULT NULL COMMENT '周几(1-7)或每月几日(1-31)',
  blind_flag TINYINT NOT NULL DEFAULT 0 COMMENT '盲盘:1 PDA不返回账面数量',
  dynamic_flag TINYINT NOT NULL DEFAULT 0 COMMENT '动态盘点:1 只冻结涉及库位/批次',
  owner_username VARCHAR(64) DEFAULT NULL COMMENT '负责人用户名',
  next_run_date DATE DEFAULT NULL COMMENT '下次执行日期',
  last_order_id BIGINT DEFAULT NULL COMMENT '最近生成的盘点单ID',
  enabled TINYINT NOT NULL DEFAULT 1,
  remark VARCHAR(255) DEFAULT NULL,
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_plan_no (plan_no),
  KEY idx_plan_next (enabled, next_run_date)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='盘点计划';

INSERT INTO wms_stocktake_plan
  (id, plan_no, plan_name, warehouse_id, zone_id, cycle_type, cycle_day, blind_flag, dynamic_flag, owner_username, next_run_date, enabled, remark)
VALUES
  (490001, 'PL-DEMO-0001', 'A 区每周盲盘', 1001, NULL, 'WEEKLY', 1, 1, 0, 'manager1', '2026-12-28', 1, '每周一盲盘，PDA 不见账面'),
  (490002, 'PL-DEMO-0002', '全仓月度动态盘点', 1001, NULL, 'MONTHLY', 1, 0, 1, 'manager1', '2027-01-01', 1, '每月 1 日，不停业动态盘点')
ON DUPLICATE KEY UPDATE
  plan_name = VALUES(plan_name), cycle_type = VALUES(cycle_type), cycle_day = VALUES(cycle_day),
  blind_flag = VALUES(blind_flag), dynamic_flag = VALUES(dynamic_flag), enabled = VALUES(enabled),
  remark = VALUES(remark), deleted = 0;

-- ---------- 10. 审批流定义（V3.2 首次真正挂载业务；nodes 列 varchar(1024)，保持精简） ----------
-- 状态语义：approval_status '0'草稿 → submit → '1'待审 → approve '2'通过 / reject '3'驳回
INSERT INTO sys_flow_def (id, flow_code, flow_name, table_name, status_col, nodes, enabled, remark)
SELECT 500001, 'wms_exception', '异常单审批', 'wms_exception_order', 'approval_status',
  '[{"from":"0","to":"1","name":"提交审批"},{"from":"1","to":"2","rejectTo":"3","roleCode":"warehouse_manager","name":"仓储主管审批"}]',
  1, 'V3.2 F-08：异常单登记→定责→审批→关闭'
WHERE NOT EXISTS (SELECT 1 FROM sys_flow_def WHERE flow_code = 'wms_exception');

INSERT INTO sys_flow_def (id, flow_code, flow_name, table_name, status_col, nodes, enabled, remark)
SELECT 500002, 'wms_inv_adjust', '库存调整单审批', 'wms_inventory_adjust', 'approval_status',
  '[{"from":"0","to":"1","name":"提交审批"},{"from":"1","to":"2","rejectTo":"3","roleCode":"warehouse_manager","name":"仓储主管审批"}]',
  1, 'V3.2 F-08：调整单审批通过后才允许执行库存调整'
WHERE NOT EXISTS (SELECT 1 FROM sys_flow_def WHERE flow_code = 'wms_inv_adjust');

-- ---------- 11. 角色与用户种子（验证「无角色不放行」必须有非 admin 角色与用户） ----------
INSERT INTO sys_role (id, role_name, role_key, remark)
SELECT 2, '仓储主管', 'warehouse_manager', 'V3.2：异常/调整审批节点角色'
WHERE NOT EXISTS (SELECT 1 FROM sys_role WHERE role_key = 'warehouse_manager');

INSERT INTO sys_role (id, role_name, role_key, remark)
SELECT 3, '仓库作业员', 'warehouse_operator', 'V3.2：现场作业与通知接收'
WHERE NOT EXISTS (SELECT 1 FROM sys_role WHERE role_key = 'warehouse_operator');

-- 密码与口令算法直接复制 admin（演示环境；e2e 走 sys_session 直插 token，不经验证码）
INSERT INTO sys_user (id, username, password, password_algo, nickname, fail_count)
SELECT 10001, 'operator1', u.password, u.password_algo, '作业员小王', 0 FROM sys_user u WHERE u.username = 'admin'
  AND NOT EXISTS (SELECT 1 FROM sys_user WHERE username = 'operator1');

INSERT INTO sys_user (id, username, password, password_algo, nickname, fail_count)
SELECT 10002, 'manager1', u.password, u.password_algo, '仓储主管李姐', 0 FROM sys_user u WHERE u.username = 'admin'
  AND NOT EXISTS (SELECT 1 FROM sys_user WHERE username = 'manager1');

INSERT INTO sys_user_role (user_id, role_id)
SELECT 10001, 3 WHERE NOT EXISTS (SELECT 1 FROM sys_user_role WHERE user_id = 10001 AND role_id = 3);
INSERT INTO sys_user_role (user_id, role_id)
SELECT 10002, 2 WHERE NOT EXISTS (SELECT 1 FROM sys_user_role WHERE user_id = 10002 AND role_id = 2);

-- ---------- 12. 权限点菜单与授权（perms 通配一级，Java 侧 ApiPermContributor 注册同名前缀） ----------
INSERT INTO sys_menu (id, parent_id, name, path, component, perms, type, sort, status)
SELECT 500101, 0, '月台管理', '', '', 'wms:dock:*', 2, 1, 1
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'wms:dock:*');
INSERT INTO sys_menu (id, parent_id, name, path, component, perms, type, sort, status)
SELECT 500102, 0, '预约收货', '', '', 'wms:appointment:*', 2, 2, 1
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'wms:appointment:*');
INSERT INTO sys_menu (id, parent_id, name, path, component, perms, type, sort, status)
SELECT 500103, 0, '打包称重', '', '', 'wms:package:*', 2, 3, 1
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'wms:package:*');
INSERT INTO sys_menu (id, parent_id, name, path, component, perms, type, sort, status)
SELECT 500104, 0, '集货装车', '', '', 'wms:load:*', 2, 4, 1
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'wms:load:*');
INSERT INTO sys_menu (id, parent_id, name, path, component, perms, type, sort, status)
SELECT 500105, 0, '异常单', '', '', 'wms:exception:*', 2, 5, 1
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'wms:exception:*');
INSERT INTO sys_menu (id, parent_id, name, path, component, perms, type, sort, status)
SELECT 500106, 0, '库存调整单', '', '', 'wms:adjust:*', 2, 6, 1
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'wms:adjust:*');
INSERT INTO sys_menu (id, parent_id, name, path, component, perms, type, sort, status)
SELECT 500107, 0, '预警中心', '', '', 'wms:alert:*', 2, 7, 1
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'wms:alert:*');
INSERT INTO sys_menu (id, parent_id, name, path, component, perms, type, sort, status)
SELECT 500108, 0, '站内通知', '', '', 'wms:notify:*', 2, 8, 1
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'wms:notify:*');
INSERT INTO sys_menu (id, parent_id, name, path, component, perms, type, sort, status)
SELECT 500109, 0, '盘点计划', '', '', 'wms:stocktakePlan:*', 2, 9, 1
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'wms:stocktakePlan:*');
INSERT INTO sys_menu (id, parent_id, name, path, component, perms, type, sort, status)
SELECT 500110, 0, '运营看板', '', '', 'wms:dashboard:*', 2, 10, 1
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'wms:dashboard:*');
INSERT INTO sys_menu (id, parent_id, name, path, component, perms, type, sort, status)
SELECT 500111, 0, '运营报表', '', '', 'wms:report:*', 2, 11, 1
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'wms:report:*');
INSERT INTO sys_menu (id, parent_id, name, path, component, perms, type, sort, status)
SELECT 500112, 0, '任务看板调度', '', '', 'wms:taskPool:*', 2, 12, 1
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'wms:taskPool:*');

-- 仓储主管授予全部 V3.2 权限点；作业员授予通知与任务看板
INSERT INTO sys_role_menu (role_id, menu_id)
SELECT 2, m.id FROM sys_menu m WHERE m.perms LIKE 'wms:%'
  AND NOT EXISTS (SELECT 1 FROM sys_role_menu rm WHERE rm.role_id = 2 AND rm.menu_id = m.id);
INSERT INTO sys_role_menu (role_id, menu_id)
SELECT 3, m.id FROM sys_menu m WHERE m.perms IN ('wms:notify:*', 'wms:taskPool:*')
  AND NOT EXISTS (SELECT 1 FROM sys_role_menu rm WHERE rm.role_id = 3 AND rm.menu_id = m.id);
