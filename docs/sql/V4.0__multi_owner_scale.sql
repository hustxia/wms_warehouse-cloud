-- WMS V4.0：规模化与协同智能（多货主强隔离 / outbox 补偿 / SN 与追溯 / 计费账单 /
-- 库位建议 / 开放 API 限流 / 质检冻结 / 货主级数据权限）
-- 由 scripts/db-migrate.sh 按文件名顺序执行，成功后在 schema_version 记账；可重复跑。
-- 铁律：不修改已有列语义，只做 CREATE TABLE IF NOT EXISTS / ADD COLUMN（information_schema + PREPARE）；
--       不含任何库存数量写，所有数量变化仍只经 InventoryCoreService。
--       全部新表在主库 wms_warehouse，utf8mb4 / InnoDB，含 id、owner_id、审计与 deleted 字段。

-- ---------- 1. 运营方组织（货主不属于 org 树，需求 §8 默认口径） ----------
CREATE TABLE IF NOT EXISTS wms_org (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '组织ID',
  org_code VARCHAR(32) NOT NULL COMMENT '组织编码',
  org_name VARCHAR(128) NOT NULL COMMENT '组织名称',
  parent_id BIGINT NOT NULL DEFAULT 0 COMMENT '上级组织ID(0为根)',
  status TINYINT NOT NULL DEFAULT 1 COMMENT '状态:1启用/0停用',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_org_code (org_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='运营方组织';

INSERT IGNORE INTO wms_org (id, org_code, org_name, parent_id) VALUES
  (700001, 'ORG-HQ', '织仓运营总部', 0),
  (700002, 'ORG-ZZ', '郑州运营中心', 700001);

-- ---------- 2. 货主配额与隔离策略 ----------
CREATE TABLE IF NOT EXISTS wms_owner_quota (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '配额ID',
  owner_id BIGINT NOT NULL COMMENT '货主ID',
  max_on_hand DECIMAL(14,3) NOT NULL DEFAULT 0 COMMENT '最大在库量(0不限)',
  allow_mixed_location TINYINT NOT NULL DEFAULT 0 COMMENT '是否允许与其他货主混放库位:0禁止/1允许',
  allow_negative TINYINT NOT NULL DEFAULT 0 COMMENT '是否允许负库存:0禁止',
  status TINYINT NOT NULL DEFAULT 1 COMMENT '状态:1启用/0停用',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_owner_quota (owner_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='货主配额与隔离策略';

-- ---------- 3. 用户货主数据权限（F-01/F-10 强隔离核心） ----------
-- 一个用户可授权多个货主；无授权行的非超管用户视为无货主权限（fail-closed）。
-- admin（role_key=admin）为全货主直通，不依赖本表。
CREATE TABLE IF NOT EXISTS sys_user_owner (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
  user_id BIGINT NOT NULL COMMENT '系统用户ID',
  owner_id BIGINT NOT NULL COMMENT '货主ID',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_user_owner (user_id, owner_id),
  KEY idx_owner (owner_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户货主数据权限';

-- ---------- 4. 本地消息表（F-02 outbox 最终一致主路径） ----------
CREATE TABLE IF NOT EXISTS wms_outbox_message (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '消息ID',
  message_no VARCHAR(64) NOT NULL COMMENT '消息编号',
  owner_id BIGINT NOT NULL COMMENT '货主ID',
  event_type VARCHAR(64) NOT NULL COMMENT '事件类型',
  biz_key VARCHAR(128) NOT NULL COMMENT '业务幂等键',
  payload TEXT NOT NULL COMMENT '事件载荷(JSON)',
  status VARCHAR(16) NOT NULL DEFAULT 'PENDING' COMMENT '状态:PENDING/SENT/FAILED/DEAD',
  attempt INT NOT NULL DEFAULT 0 COMMENT '已尝试次数',
  max_attempt INT NOT NULL DEFAULT 5 COMMENT '最大重试次数',
  next_retry_at DATETIME DEFAULT NULL COMMENT '下次重试时间',
  last_error VARCHAR(512) DEFAULT NULL COMMENT '最近失败原因',
  sent_at DATETIME DEFAULT NULL COMMENT '成功投递时间',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_outbox_biz (event_type, biz_key),
  KEY idx_outbox_retry (status, next_retry_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='本地消息表(outbox)';

-- ---------- 5. 死信队列（F-02/F-07 超限人工介入） ----------
CREATE TABLE IF NOT EXISTS wms_dead_letter (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '死信ID',
  source VARCHAR(32) NOT NULL COMMENT '来源:OUTBOX/OPEN_CALLBACK',
  message_id BIGINT DEFAULT NULL COMMENT '原消息ID',
  message_no VARCHAR(64) DEFAULT NULL COMMENT '原消息编号',
  owner_id BIGINT DEFAULT NULL COMMENT '货主ID',
  biz_key VARCHAR(128) NOT NULL COMMENT '业务幂等键',
  payload TEXT NOT NULL COMMENT '原始载荷',
  error_msg VARCHAR(512) DEFAULT NULL COMMENT '失败原因',
  status VARCHAR(16) NOT NULL DEFAULT 'OPEN' COMMENT '状态:OPEN/REPLAYED/IGNORED',
  replayed_by VARCHAR(64) DEFAULT NULL,
  replayed_at DATETIME DEFAULT NULL,
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_dl_source_key (source, biz_key),
  KEY idx_dl_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='死信队列';

-- ---------- 6. 序列号一物一码（F-04，按 SKU 开关启用） ----------
CREATE TABLE IF NOT EXISTS wms_sn_registry (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT 'SN ID',
  sn_code VARCHAR(64) NOT NULL COMMENT '序列号(全局唯一)',
  owner_id BIGINT NOT NULL COMMENT '货主ID',
  sku_id BIGINT NOT NULL COMMENT 'SKU ID',
  warehouse_id BIGINT NOT NULL COMMENT '仓库ID',
  location_id BIGINT DEFAULT NULL COMMENT '库位ID',
  batch_no VARCHAR(64) NOT NULL DEFAULT '' COMMENT '批次号',
  status VARCHAR(16) NOT NULL DEFAULT 'IN_STOCK' COMMENT '状态:IN_STOCK/IN_TRANSIT/OUTBOUND/VOID',
  doc_no VARCHAR(64) DEFAULT NULL COMMENT '最近关联单据号',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_sn_code (sn_code),
  KEY idx_sn_owner_sku (owner_id, sku_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='序列号登记(一物一码)';

-- ---------- 7. 计费规则（列转行，新增规则零 DDL） ----------
CREATE TABLE IF NOT EXISTS wms_billing_rule (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '规则ID',
  owner_id BIGINT NOT NULL COMMENT '货主ID(0为全货主通用)',
  fee_type VARCHAR(16) NOT NULL COMMENT '计费项:STORAGE/OPERATION/CONSUMABLE/VAS',
  fee_name VARCHAR(64) NOT NULL COMMENT '计费项名称',
  unit_price DECIMAL(14,4) NOT NULL COMMENT '单价',
  calc_mode VARCHAR(16) NOT NULL DEFAULT 'QTY_DAY' COMMENT '计费口径:QTY_DAY/POOL_DAY/TXN_QTY/FIXED',
  status TINYINT NOT NULL DEFAULT 1 COMMENT '状态:1启用/0停用',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_owner_fee (owner_id, fee_type)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='多货主计费规则';

-- ---------- 8. 账单与明细（按货主×账期唯一，支持确认/冲红重出） ----------
CREATE TABLE IF NOT EXISTS wms_bill (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '账单ID',
  bill_no VARCHAR(64) NOT NULL COMMENT '账单号',
  owner_id BIGINT NOT NULL COMMENT '货主ID',
  period_start DATE NOT NULL COMMENT '账期起',
  period_end DATE NOT NULL COMMENT '账期止',
  status VARCHAR(16) NOT NULL DEFAULT 'DRAFT' COMMENT '状态:DRAFT/CONFIRMED/VOID',
  total_amount DECIMAL(14,2) NOT NULL DEFAULT 0.00 COMMENT '账单总额',
  request_id VARCHAR(64) NOT NULL COMMENT '生成幂等键',
  remark VARCHAR(255) DEFAULT NULL,
  confirmed_at DATETIME DEFAULT NULL,
  voided_at DATETIME DEFAULT NULL,
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_bill_no (bill_no),
  UNIQUE KEY uk_bill_period (owner_id, period_start, period_end, status, deleted),
  UNIQUE KEY uk_bill_request (request_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='货主账单';

CREATE TABLE IF NOT EXISTS wms_bill_item (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '明细ID',
  bill_id BIGINT NOT NULL COMMENT '账单ID',
  owner_id BIGINT NOT NULL COMMENT '货主ID',
  fee_type VARCHAR(16) NOT NULL COMMENT '计费项',
  fee_name VARCHAR(64) NOT NULL COMMENT '计费项名称',
  calc_base DECIMAL(14,3) NOT NULL DEFAULT 0 COMMENT '计费基数(来自流水/在库快照)',
  qty_days DECIMAL(14,3) NOT NULL DEFAULT 0 COMMENT '数量或数量×天数',
  unit_price DECIMAL(14,4) NOT NULL DEFAULT 0 COMMENT '单价',
  amount DECIMAL(14,2) NOT NULL DEFAULT 0 COMMENT '金额',
  source_ref VARCHAR(255) DEFAULT NULL COMMENT '口径来源说明',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  KEY idx_bill_item_bill (bill_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='账单明细';

-- ---------- 9. 外部生态调用方管理与调用日志（F-07/F-10） ----------
CREATE TABLE IF NOT EXISTS wms_api_app (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '应用ID',
  app_code VARCHAR(64) NOT NULL COMMENT '应用编码(与 wms_open_app.app_code 对应)',
  owner_id BIGINT NOT NULL DEFAULT 0 COMMENT '绑定货主ID(0为不限)',
  rate_limit_per_min INT NOT NULL DEFAULT 60 COMMENT '每分钟调用上限(0不限)',
  scopes VARCHAR(255) NOT NULL DEFAULT 'OPEN_API' COMMENT '授权范围(逗号分隔)',
  status TINYINT NOT NULL DEFAULT 1 COMMENT '状态:1启用/0停用',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_api_app_code (app_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='开放 API 调用方管理';

CREATE TABLE IF NOT EXISTS wms_api_call_log (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '日志ID',
  app_code VARCHAR(64) NOT NULL COMMENT '应用编码',
  api_path VARCHAR(255) NOT NULL COMMENT '接口路径',
  owner_id BIGINT DEFAULT NULL COMMENT '货主ID',
  status_code INT NOT NULL COMMENT 'HTTP状态码',
  cost_ms INT NOT NULL DEFAULT 0 COMMENT '耗时毫秒',
  request_id VARCHAR(64) DEFAULT NULL COMMENT '幂等键',
  error_msg VARCHAR(255) DEFAULT NULL COMMENT '错误摘要',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  KEY idx_call_app_time (app_code, create_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='开放 API 调用日志';

-- ---------- 10. 上架与补货建议（F-06：建议与执行分离） ----------
CREATE TABLE IF NOT EXISTS wms_putaway_advice (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '建议ID',
  advice_no VARCHAR(64) NOT NULL COMMENT '建议单号',
  advice_type VARCHAR(16) NOT NULL COMMENT '类型:PUTAWAY/REPLENISH',
  owner_id BIGINT NOT NULL COMMENT '货主ID',
  warehouse_id BIGINT NOT NULL COMMENT '仓库ID',
  sku_id BIGINT NOT NULL COMMENT 'SKU ID',
  qty DECIMAL(14,3) NOT NULL DEFAULT 0 COMMENT '建议数量',
  from_location_id BIGINT DEFAULT NULL COMMENT '来源库位(补货)',
  suggested_location_id BIGINT NOT NULL COMMENT '建议库位',
  actual_location_id BIGINT DEFAULT NULL COMMENT '人工实际库位',
  override_reason VARCHAR(255) DEFAULT NULL COMMENT '人工覆盖原因',
  status VARCHAR(16) NOT NULL DEFAULT 'SUGGESTED' COMMENT '状态:SUGGESTED/CONFIRMED/OVERRIDDEN/REJECTED',
  confirmed_by VARCHAR(64) DEFAULT NULL,
  confirmed_at DATETIME DEFAULT NULL,
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_advice_no (advice_no),
  KEY idx_advice_owner (owner_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='上架与补货建议(只建议不自动执行)';

-- ---------- 11. 质量与合规管控（F-09） ----------
CREATE TABLE IF NOT EXISTS wms_qc_hold (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '管控ID',
  hold_no VARCHAR(64) NOT NULL COMMENT '管控单号',
  owner_id BIGINT NOT NULL COMMENT '货主ID',
  warehouse_id BIGINT NOT NULL COMMENT '仓库ID',
  sku_id BIGINT NOT NULL COMMENT 'SKU ID',
  batch_no VARCHAR(64) NOT NULL DEFAULT '' COMMENT '批次号',
  hold_type VARCHAR(16) NOT NULL COMMENT '类型:QC_FAIL/EXPIRY/BATCH_FREEZE/QC_PASS',
  status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE' COMMENT '状态:ACTIVE/RELEASED',
  approve_status VARCHAR(16) NOT NULL DEFAULT 'PENDING' COMMENT '审批:PENDING/APPROVED/REJECTED',
  reason VARCHAR(255) DEFAULT NULL COMMENT '原因',
  inventory_id BIGINT DEFAULT NULL COMMENT '被锁定的库存行ID',
  locked_qty DECIMAL(14,3) NOT NULL DEFAULT 0 COMMENT '本次锁定的可用数量(解冻按此精确释放)',
  location_id BIGINT DEFAULT NULL COMMENT '隔离库位ID',
  handle_by VARCHAR(64) DEFAULT NULL COMMENT '审批人',
  handled_at DATETIME DEFAULT NULL COMMENT '审批时间',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_hold_no (hold_no),
  UNIQUE KEY uk_hold_batch (owner_id, warehouse_id, sku_id, batch_no, hold_type),
  KEY idx_hold_status (status, approve_status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='质检/批次冻结/临期锁定';

-- ---------- 12. 非破坏补列：开放应用限流与货主范围（information_schema + PREPARE 幂等） ----------
SET @stmt = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE wms_open_app ADD COLUMN rate_limit_per_min INT NOT NULL DEFAULT 0 COMMENT ''每分钟调用上限(0不限)''',
  'SELECT 1')
  FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'wms_open_app' AND COLUMN_NAME = 'rate_limit_per_min');
PREPARE s1 FROM @stmt; EXECUTE s1; DEALLOCATE PREPARE s1;

SET @stmt = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE wms_open_app ADD COLUMN owner_scope VARCHAR(255) DEFAULT NULL COMMENT ''允许操作的货主ID列表(逗号分隔,NULL不限)''',
  'SELECT 1')
  FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'wms_open_app' AND COLUMN_NAME = 'owner_scope');
PREPARE s2 FROM @stmt; EXECUTE s2; DEALLOCATE PREPARE s2;

UPDATE wms_open_app SET rate_limit_per_min = 60 WHERE rate_limit_per_min = 0;

-- ---------- 13. 种子：三货主、三货主用户、配额、计费规则、权限点 ----------
INSERT IGNORE INTO wms_owner (id, owner_code, owner_name, contact, phone, status) VALUES
  (2001, 'V4-OW-A', 'V4演示货主A（快消）', '赵甲', '13800002001', 1),
  (2002, 'V4-OW-B', 'V4演示货主B（家电）', '钱乙', '13800002002', 1),
  (2003, 'V4-OW-C', 'V4演示货主C（医药）', '孙丙', '13800002003', 1);

-- 密码与 admin 同密文（admin123）；三个货主用户分别绑定一个货主
INSERT IGNORE INTO sys_user (id, username, password, password_algo, nickname, deleted) VALUES
  (30001, 'owner_a', '$2a$10$BQz.XdhOV7sJOpH9z/BeheARd01UQKdchBsEgPfa.rYgmwTh75PaO', 'bcrypt', '货主A操作员', 0),
  (30002, 'owner_b', '$2a$10$BQz.XdhOV7sJOpH9z/BeheARd01UQKdchBsEgPfa.rYgmwTh75PaO', 'bcrypt', '货主B操作员', 0),
  (30003, 'owner_c', '$2a$10$BQz.XdhOV7sJOpH9z/BeheARd01UQKdchBsEgPfa.rYgmwTh75PaO', 'bcrypt', '货主C操作员', 0);
-- 独立货主操作员角色：只授予 V4.0 端点权限点，不削弱既有仓库作业员角色
INSERT IGNORE INTO sys_role (id, role_name, role_key, remark, deleted) VALUES
  (4, '货主操作员', 'owner_operator', 'V4.0：仅可访问 sys_user_owner 绑定的货主数据与 V4.0 端点', 0);
DELETE FROM sys_user_role WHERE user_id IN (30001, 30002, 30003) AND role_id = 3;
INSERT IGNORE INTO sys_user_role (user_id, role_id) VALUES (30001, 4), (30002, 4), (30003, 4);
INSERT IGNORE INTO sys_user_owner (user_id, owner_id) VALUES (30001, 2001), (30002, 2002), (30003, 2003);

INSERT IGNORE INTO wms_owner_quota (owner_id, max_on_hand, allow_mixed_location, allow_negative) VALUES
  (2001, 100000.000, 0, 0), (2002, 100000.000, 0, 0), (2003, 100000.000, 0, 0);

INSERT IGNORE INTO wms_billing_rule (owner_id, fee_type, fee_name, unit_price, calc_mode) VALUES
  (0, 'STORAGE', '仓储费(件·天)', 0.1000, 'QTY_DAY'),
  (0, 'OPERATION', '操作费(件)', 0.5000, 'TXN_QTY'),
  (2001, 'CONSUMABLE', '耗材费(件)', 0.2000, 'TXN_QTY');

INSERT IGNORE INTO wms_api_app (app_code, owner_id, rate_limit_per_min, scopes, status) VALUES
  ('APP-DEMO', 0, 60, 'OPEN_API,TRACE,BILL', 1),
  ('APP-OMS', 0, 120, 'OPEN_API,CALLBACK', 1);

INSERT IGNORE INTO sys_menu (id, parent_id, name, path, component, perms, type, sort, status, deleted) VALUES
  (500301, 0, 'V4.0 多货主看板', '/v40/dashboard', 'v40/Dashboard', 'wms:v4:dashboard', 1, 301, 1, 0),
  (500302, 0, 'V4.0 批次追溯', '/v40/trace', 'v40/Trace', 'wms:v4:trace', 1, 302, 1, 0),
  (500303, 0, 'V4.0 货主账单', '/v40/billing', 'v40/Billing', 'wms:v4:billing', 1, 303, 1, 0),
  (500304, 0, 'V4.0 上架建议', '/v40/advice', 'v40/Advice', 'wms:v4:advice', 1, 304, 1, 0),
  (500305, 0, 'V4.0 质检冻结', '/v40/qc', 'v40/QcHold', 'wms:v4:qc', 1, 305, 1, 0),
  (500306, 0, 'V4.0 消息补偿', '/v40/outbox', 'v40/Outbox', 'wms:v4:outbox', 1, 306, 1, 0),
  (500307, 0, 'V4.0 货主权限', '/v40/owner', 'v40/OwnerScope', 'wms:v4:owner', 1, 307, 1, 0);

INSERT IGNORE INTO sys_role_menu (role_id, menu_id) VALUES
  (2, 500301), (2, 500302), (2, 500304), (2, 500305),
  (3, 500301), (3, 500302),
  (4, 500301), (4, 500302), (4, 500303), (4, 500304), (4, 500305), (4, 500306), (4, 500307);
