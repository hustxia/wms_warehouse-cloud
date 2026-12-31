-- WMS V5.3：作业补缺与审批挂载（13 张新表 + 出库单审核列 + 菜单/种子）
--   审批挂载：wms_transfer_apply（调拨申请/审批）、wms_outbound_order 补 audit_status/audit_by/audit_at/audit_remark
--   库内作业：wms_replenish_task / wms_off_shelf_task / wms_loc_clean_order / wms_loc_clean_item
--   策略配置：wms_wave_template / wms_pick_merge / wms_escalation_rule / wms_escalation_log
--   移动端  ：wms_blind_receive（盲收记录）
--   治理    ：sys_user_warehouse（用户级仓库授权）、wms_data_audit_log（字段级审计，只追加：无 deleted 列）
--   权限点  ：sys_menu 500701~500703（wms:v5:ops / wms:v5:audit）+ 500704（wms:v5:pda，type=2 权限页不挂菜单）授予 role 2/3/4
-- 由 scripts/db-migrate.sh 执行（默认库 wms_warehouse）；可重复跑。
-- 铁律：只 CREATE TABLE IF NOT EXISTS / ADD COLUMN（information_schema + PREPARE）；不写任何库存数量。

-- ---------- 1. 出库单补审核列（默认 APPROVED：存量与未走 V5.3 审核节点的单直通） ----------
SET @stmt = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE wms_outbound_order ADD COLUMN audit_status VARCHAR(16) NOT NULL DEFAULT ''APPROVED'' COMMENT ''审核状态:APPROVED/PENDING/REJECTED(V5.3 M4-5)''',
  'SELECT 1')
  FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'wms_outbound_order' AND COLUMN_NAME = 'audit_status');
PREPARE s1 FROM @stmt; EXECUTE s1; DEALLOCATE PREPARE s1;

SET @stmt = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE wms_outbound_order ADD COLUMN audit_by VARCHAR(64) DEFAULT NULL COMMENT ''审核人''',
  'SELECT 1')
  FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'wms_outbound_order' AND COLUMN_NAME = 'audit_by');
PREPARE s2 FROM @stmt; EXECUTE s2; DEALLOCATE PREPARE s2;

SET @stmt = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE wms_outbound_order ADD COLUMN audit_at DATETIME DEFAULT NULL COMMENT ''审核时间''',
  'SELECT 1')
  FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'wms_outbound_order' AND COLUMN_NAME = 'audit_at');
PREPARE s3 FROM @stmt; EXECUTE s3; DEALLOCATE PREPARE s3;

SET @stmt = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE wms_outbound_order ADD COLUMN audit_remark VARCHAR(255) DEFAULT NULL COMMENT ''审核意见''',
  'SELECT 1')
  FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'wms_outbound_order' AND COLUMN_NAME = 'audit_remark');
PREPARE s4 FROM @stmt; EXECUTE s4; DEALLOCATE PREPARE s4;

-- ---------- 2. 调拨申请单（M8-4 / M8-5） ----------
CREATE TABLE IF NOT EXISTS wms_transfer_apply (
  id BIGINT NOT NULL COMMENT '申请单ID',
  apply_no VARCHAR(64) NOT NULL COMMENT '申请单号',
  owner_id BIGINT NOT NULL COMMENT '货主ID',
  from_warehouse_id BIGINT NOT NULL COMMENT '调出仓',
  to_warehouse_id BIGINT NOT NULL COMMENT '调入仓',
  from_location_id BIGINT NOT NULL COMMENT '调出库位',
  to_location_id BIGINT NOT NULL COMMENT '调入库位',
  sku_id BIGINT NOT NULL COMMENT 'SKU',
  batch_no VARCHAR(64) DEFAULT '' COMMENT '批次',
  qty DECIMAL(18,3) NOT NULL COMMENT '申请数量',
  reason VARCHAR(255) DEFAULT NULL COMMENT '申请理由',
  status VARCHAR(16) NOT NULL DEFAULT 'CREATED' COMMENT 'CREATED/SUBMITTED/APPROVED/REJECTED/CANCELLED',
  transfer_id BIGINT DEFAULT NULL COMMENT '审批通过后生成的仓间调拨单ID',
  transfer_no VARCHAR(64) DEFAULT NULL COMMENT '生成的调拨单号',
  request_id VARCHAR(64) DEFAULT NULL,
  approve_by VARCHAR(64) DEFAULT NULL COMMENT '审批人',
  approve_at DATETIME DEFAULT NULL COMMENT '审批时间',
  approve_remark VARCHAR(255) DEFAULT NULL COMMENT '审批意见',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_apply_no (apply_no),
  KEY idx_apply_status (status),
  KEY idx_apply_owner (owner_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='调拨申请单(V5.3 M8-4)';

-- ---------- 3. 货主调拨单（M8-2，同仓跨货主） ----------
CREATE TABLE IF NOT EXISTS wms_owner_transfer (
  id BIGINT NOT NULL COMMENT '货主调拨单ID',
  transfer_no VARCHAR(64) NOT NULL COMMENT '调拨单号',
  warehouse_id BIGINT NOT NULL COMMENT '仓库ID',
  owner_id BIGINT NOT NULL COMMENT '调出货主',
  to_owner_id BIGINT NOT NULL COMMENT '调入货主',
  sku_id BIGINT NOT NULL COMMENT 'SKU',
  batch_no VARCHAR(64) DEFAULT '' COMMENT '批次',
  location_id BIGINT NOT NULL COMMENT '库位ID',
  qty DECIMAL(18,3) NOT NULL COMMENT '调拨数量',
  status VARCHAR(16) NOT NULL DEFAULT 'CREATED' COMMENT 'CREATED/DONE/CANCELLED',
  request_id VARCHAR(64) DEFAULT NULL,
  remark VARCHAR(255) DEFAULT NULL,
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_owner_transfer_no (transfer_no),
  KEY idx_owner_transfer_owner (owner_id),
  KEY idx_owner_transfer_to (to_owner_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='货主调拨单(V5.3 M8-2)';

-- ---------- 4. 补货任务（M6-4 / M12-7） ----------
CREATE TABLE IF NOT EXISTS wms_replenish_task (
  id BIGINT NOT NULL COMMENT '补货任务ID',
  task_no VARCHAR(64) NOT NULL COMMENT '任务号',
  owner_id BIGINT NOT NULL COMMENT '货主ID',
  warehouse_id BIGINT NOT NULL COMMENT '仓库ID',
  sku_id BIGINT NOT NULL COMMENT 'SKU',
  batch_no VARCHAR(64) DEFAULT '' COMMENT '批次',
  from_location_id BIGINT NOT NULL COMMENT '源库位(储备位)',
  to_location_id BIGINT NOT NULL COMMENT '目标库位(拣货位)',
  plan_qty DECIMAL(18,3) NOT NULL COMMENT '计划补货数量',
  moved_qty DECIMAL(18,3) NOT NULL DEFAULT 0 COMMENT '已移数量',
  status VARCHAR(16) NOT NULL DEFAULT 'CREATED' COMMENT 'CREATED/DONE/CANCELLED',
  source VARCHAR(16) NOT NULL DEFAULT 'MANUAL' COMMENT 'MANUAL/PDA',
  assignee VARCHAR(64) DEFAULT NULL COMMENT '作业人(PDA 我的任务)',
  request_id VARCHAR(64) DEFAULT NULL,
  remark VARCHAR(255) DEFAULT NULL,
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_replenish_task_no (task_no),
  KEY idx_replenish_status (status),
  KEY idx_replenish_assignee (assignee)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='补货任务(V5.3 M6-4)';

-- ---------- 5. 下架任务（M6-2） ----------
CREATE TABLE IF NOT EXISTS wms_off_shelf_task (
  id BIGINT NOT NULL COMMENT '下架任务ID',
  task_no VARCHAR(64) NOT NULL COMMENT '任务号',
  owner_id BIGINT NOT NULL COMMENT '货主ID',
  warehouse_id BIGINT NOT NULL COMMENT '仓库ID',
  sku_id BIGINT NOT NULL COMMENT 'SKU',
  batch_no VARCHAR(64) DEFAULT '' COMMENT '批次',
  from_location_id BIGINT NOT NULL COMMENT '下架源库位',
  to_location_id BIGINT NOT NULL COMMENT '下架暂存库位',
  qty DECIMAL(18,3) NOT NULL COMMENT '下架数量',
  status VARCHAR(16) NOT NULL DEFAULT 'CREATED' COMMENT 'CREATED/DONE/CANCELLED',
  reason VARCHAR(255) DEFAULT NULL COMMENT '下架原因',
  request_id VARCHAR(64) DEFAULT NULL,
  remark VARCHAR(255) DEFAULT NULL,
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_off_shelf_task_no (task_no),
  KEY idx_off_shelf_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='下架任务(V5.3 M6-2)';

-- ---------- 6. 库位整理单（M6-13） ----------
CREATE TABLE IF NOT EXISTS wms_loc_clean_order (
  id BIGINT NOT NULL COMMENT '整理单ID',
  order_no VARCHAR(64) NOT NULL COMMENT '整理单号',
  owner_id BIGINT NOT NULL COMMENT '货主ID',
  warehouse_id BIGINT NOT NULL COMMENT '仓库ID',
  from_location_id BIGINT NOT NULL COMMENT '源库位',
  to_location_id BIGINT NOT NULL COMMENT '目标库位',
  clean_type VARCHAR(16) NOT NULL DEFAULT 'RELOCATE' COMMENT 'MERGE/RELOCATE',
  status VARCHAR(16) NOT NULL DEFAULT 'CREATED' COMMENT 'CREATED/CONFIRMED/CANCELLED',
  item_count INT NOT NULL DEFAULT 0 COMMENT '建议行数',
  total_qty DECIMAL(18,3) NOT NULL DEFAULT 0 COMMENT '建议总数',
  request_id VARCHAR(64) DEFAULT NULL,
  remark VARCHAR(255) DEFAULT NULL,
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_loc_clean_order_no (order_no),
  KEY idx_loc_clean_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='库位整理单(V5.3 M6-13)';

CREATE TABLE IF NOT EXISTS wms_loc_clean_item (
  id BIGINT NOT NULL COMMENT '明细ID',
  order_id BIGINT NOT NULL COMMENT '整理单ID',
  order_no VARCHAR(64) NOT NULL COMMENT '整理单号',
  sku_id BIGINT NOT NULL COMMENT 'SKU',
  batch_no VARCHAR(64) DEFAULT '' COMMENT '批次',
  inventory_id BIGINT DEFAULT NULL COMMENT '源库位库存行ID',
  suggest_qty DECIMAL(18,3) NOT NULL COMMENT '建议数量(生成时可用量)',
  moved_qty DECIMAL(18,3) NOT NULL DEFAULT 0 COMMENT '实际移库数量',
  status VARCHAR(16) NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/MOVED',
  PRIMARY KEY (id),
  KEY idx_loc_clean_item_order (order_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='库位整理建议明细(V5.3 M6-13)';

-- ---------- 7. 波次模板（M11-1） ----------
CREATE TABLE IF NOT EXISTS wms_wave_template (
  id BIGINT NOT NULL COMMENT '模板ID',
  template_code VARCHAR(64) NOT NULL COMMENT '模板编码',
  template_name VARCHAR(128) NOT NULL COMMENT '模板名称',
  warehouse_id BIGINT NOT NULL COMMENT '适用仓库',
  carrier VARCHAR(64) DEFAULT NULL COMMENT '承运商条件(空=不限)',
  wave_type VARCHAR(32) NOT NULL DEFAULT '按订单' COMMENT '波次类型',
  release_mode VARCHAR(16) NOT NULL DEFAULT 'MANUAL' COMMENT 'MANUAL/AUTO',
  max_orders INT NOT NULL DEFAULT 50 COMMENT '最大合并单数',
  enabled TINYINT NOT NULL DEFAULT 1 COMMENT '1启用/0停用',
  remark VARCHAR(255) DEFAULT NULL,
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_wave_template_code (template_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='波次模板(V5.3 M11-1)';

-- ---------- 8. 拣货任务合并单（M11-8） ----------
CREATE TABLE IF NOT EXISTS wms_pick_merge (
  id BIGINT NOT NULL COMMENT '合并单ID',
  merge_no VARCHAR(64) NOT NULL COMMENT '合并单号',
  warehouse_id BIGINT NOT NULL COMMENT '仓库ID',
  owner_id BIGINT DEFAULT NULL COMMENT '货主ID',
  location_id BIGINT NOT NULL COMMENT '库位ID',
  batch_no VARCHAR(64) DEFAULT '' COMMENT '批次',
  sku_id BIGINT NOT NULL COMMENT 'SKU',
  task_ids TEXT COMMENT '源拣货任务ID(逗号分隔)',
  order_nos VARCHAR(512) DEFAULT NULL COMMENT '涉及出库单号(逗号分隔)',
  task_count INT NOT NULL DEFAULT 0 COMMENT '源任务数',
  total_qty DECIMAL(18,3) NOT NULL DEFAULT 0 COMMENT '合并总数量',
  status VARCHAR(16) NOT NULL DEFAULT 'OPEN' COMMENT 'OPEN/DONE/CANCELLED',
  request_id VARCHAR(64) DEFAULT NULL,
  remark VARCHAR(255) DEFAULT NULL,
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_pick_merge_no (merge_no),
  KEY idx_pick_merge_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='拣货任务合并单(V5.3 M11-8)';

-- ---------- 9. 盲收记录（M3-12） ----------
CREATE TABLE IF NOT EXISTS wms_blind_receive (
  id BIGINT NOT NULL COMMENT '记录ID',
  record_no VARCHAR(64) NOT NULL COMMENT '记录号',
  inbound_order_no VARCHAR(64) NOT NULL COMMENT '入库单号',
  warehouse_id BIGINT NOT NULL COMMENT '仓库ID',
  owner_id BIGINT DEFAULT NULL COMMENT '货主ID',
  sku_id BIGINT NOT NULL COMMENT 'SKU',
  location_id BIGINT DEFAULT NULL COMMENT '收货库位',
  received_qty DECIMAL(18,3) NOT NULL COMMENT '实收数量',
  operator VARCHAR(64) DEFAULT NULL COMMENT '作业人',
  request_id VARCHAR(64) DEFAULT NULL,
  remark VARCHAR(255) DEFAULT NULL,
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_blind_receive_no (record_no),
  KEY idx_blind_inbound (inbound_order_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='PDA 盲收记录(V5.3 M3-12)';

-- ---------- 10. 用户级仓库授权（M2-2） ----------
CREATE TABLE IF NOT EXISTS sys_user_warehouse (
  id BIGINT NOT NULL COMMENT '授权ID',
  user_id BIGINT NOT NULL COMMENT '用户ID',
  warehouse_id BIGINT NOT NULL COMMENT '仓库ID',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_user_warehouse (user_id, warehouse_id),
  KEY idx_user_warehouse_user (user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户-仓库数据授权(V5.3 M2-2)';

-- ---------- 11. 字段级审计日志（M2-6，只追加：无 deleted 列，无改删端点） ----------
CREATE TABLE IF NOT EXISTS wms_data_audit_log (
  id BIGINT NOT NULL COMMENT '日志ID',
  biz_type VARCHAR(64) NOT NULL COMMENT '业务类型(表名或单据类型)',
  biz_id VARCHAR(64) NOT NULL COMMENT '业务主键',
  biz_no VARCHAR(128) DEFAULT NULL COMMENT '业务单号(便于检索)',
  field_name VARCHAR(64) NOT NULL COMMENT '字段名',
  old_value VARCHAR(512) DEFAULT NULL COMMENT '变更前值',
  new_value VARCHAR(512) DEFAULT NULL COMMENT '变更后值',
  operator VARCHAR(64) DEFAULT NULL COMMENT '操作人',
  operated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '操作时间',
  PRIMARY KEY (id),
  KEY idx_audit_biz (biz_type, biz_id),
  KEY idx_audit_biz_no (biz_no),
  KEY idx_audit_time (operated_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='字段级审计日志(只追加,V5.3 M2-6)';

-- ---------- 12. 异常升级规则与升级记录（M10-14） ----------
CREATE TABLE IF NOT EXISTS wms_escalation_rule (
  id BIGINT NOT NULL COMMENT '规则ID',
  rule_code VARCHAR(64) NOT NULL COMMENT '规则编码',
  rule_name VARCHAR(128) NOT NULL COMMENT '规则名称',
  source_type VARCHAR(32) NOT NULL DEFAULT 'EXCEPTION' COMMENT '来源:EXCEPTION',
  threshold_minutes INT NOT NULL COMMENT '超时阈值(分钟)',
  escalate_to_role VARCHAR(64) NOT NULL COMMENT '升级对象角色',
  notify_channel VARCHAR(32) NOT NULL DEFAULT 'SITE' COMMENT '通知渠道:SITE',
  enabled TINYINT NOT NULL DEFAULT 1 COMMENT '1启用/0停用',
  remark VARCHAR(255) DEFAULT NULL,
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_escalation_rule_code (rule_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='异常升级规则(V5.3 M10-14)';

CREATE TABLE IF NOT EXISTS wms_escalation_log (
  id BIGINT NOT NULL COMMENT '升级记录ID',
  rule_id BIGINT NOT NULL COMMENT '规则ID',
  rule_code VARCHAR(64) NOT NULL COMMENT '规则编码',
  source_type VARCHAR(32) NOT NULL COMMENT '来源',
  biz_id BIGINT NOT NULL COMMENT '来源单据ID',
  biz_no VARCHAR(64) NOT NULL COMMENT '来源单号',
  escalated_to VARCHAR(64) NOT NULL COMMENT '升级对象',
  notified TINYINT NOT NULL DEFAULT 1 COMMENT '是否已写站内通知',
  remark VARCHAR(255) DEFAULT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_escalation_once (rule_id, biz_id),
  KEY idx_escalation_biz (biz_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='异常升级记录(V5.3 M10-14,同规则同单只升级一次)';

-- ---------- 13. 种子数据（示例模板/规则/仓库授权/一条审计示例） ----------
INSERT IGNORE INTO wms_wave_template
  (id, template_code, template_name, warehouse_id, carrier, wave_type, release_mode, max_orders, enabled, remark, create_by)
VALUES
  (530001, 'TPL-NORMAL', '常规按承运商波次', 1001, 'SF', '按承运商', 'MANUAL', 20, 1, '演示仓默认模板：只合并 SF 已分配订单', 'admin'),
  (530002, 'TPL-ALL', '全量按订单波次', 1001, NULL, '按订单', 'MANUAL', 50, 1, '不限承运商，按订单顺序合并', 'admin');

INSERT IGNORE INTO wms_escalation_rule
  (id, rule_code, rule_name, source_type, threshold_minutes, escalate_to_role, notify_channel, enabled, remark, create_by)
VALUES
  (530101, 'ESC-EXC-30', '异常超时 30 分钟升级主管', 'EXCEPTION', 30, 'warehouse_manager', 'SITE', 1, '仓库异常单超时未处理', 'admin'),
  (530102, 'ESC-EXC-120', '异常超时 2 小时升级管理员', 'EXCEPTION', 120, 'admin', 'SITE', 1, '长时间未闭环的异常单', 'admin');

INSERT IGNORE INTO sys_user_warehouse (id, user_id, warehouse_id, create_by) VALUES
  (530201, 10001, 1001, 'admin'),
  (530202, 10002, 1001, 'admin'),
  (530203, 10002, 4101, 'admin'),
  (530204, 30001, 1001, 'admin');

-- 仓内作业岗（operator1 / manager1）的货主范围：演示货主 1001（货主守卫 fail-closed，无授权行即看不到任何货主）
INSERT IGNORE INTO sys_user_owner (id, user_id, owner_id, create_by, deleted) VALUES
  (530205, 10001, 1001, 'admin', 0),
  (530206, 10002, 1001, 'admin', 0);

INSERT IGNORE INTO wms_data_audit_log
  (id, biz_type, biz_id, biz_no, field_name, old_value, new_value, operator, operated_at)
VALUES
  (530301, 'wms_sku', '1001', 'SKU-1001', 'shelf_life', '180', '365', 'admin', '2026-12-30 09:00:00');

-- ---------- 14. 权限点（sys_menu 500701~500703，授 role 2/3/4） ----------
INSERT IGNORE INTO sys_menu (id, parent_id, name, path, component, perms, type, sort, status, deleted) VALUES
  (500701, 0, 'V5.3 审批与审核', '/v53/approval', 'v53/Approval', 'wms:v5:ops', 1, 701, 1, 0),
  (500702, 0, 'V5.3 库内作业', '/v53/ops', 'v53/Ops', 'wms:v5:ops', 1, 702, 1, 0),
  (500703, 0, 'V5.3 审计与配置', '/v53/audit', 'v53/Audit', 'wms:v5:audit', 1, 703, 1, 0),
  (500704, 0, 'V5.3 移动作业(PDA)', '', '', 'wms:v5:pda', 2, 704, 1, 0);

INSERT IGNORE INTO sys_role_menu (role_id, menu_id) VALUES
  (2, 500701), (2, 500702), (2, 500703), (2, 500704),
  (3, 500701), (3, 500702), (3, 500703), (3, 500704),
  (4, 500701), (4, 500702), (4, 500703), (4, 500704);
