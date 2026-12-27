-- WMS V3.1：条码规则 / 标签模板 / 任务池 / PDA 复核记录
-- 由 scripts/db-migrate.sh 按文件名顺序执行，成功后在 schema_version 记账；可重复跑。
-- 本迁移只新增表，不改已有列语义；所有写操作仍经既有业务服务唯一写入口。

-- ---------- 1. 条码规则：生成 / 解析 / 校验位 ----------
CREATE TABLE IF NOT EXISTS wms_barcode_rule (
  id BIGINT NOT NULL COMMENT '规则ID',
  rule_code VARCHAR(64) NOT NULL COMMENT '规则编码',
  rule_name VARCHAR(128) NOT NULL COMMENT '规则名称',
  doc_type VARCHAR(32) NOT NULL COMMENT '适用对象:SKU/LOCATION/LOT/TASK',
  prefix VARCHAR(16) NOT NULL COMMENT '前缀',
  seq_len INT NOT NULL DEFAULT 6 COMMENT '流水长度',
  barcode_type VARCHAR(16) NOT NULL DEFAULT 'CODE128' COMMENT '码制:CODE128/QR',
  check_digit VARCHAR(16) NOT NULL DEFAULT 'MOD10' COMMENT '校验位:NONE/MOD10/MOD37',
  include_date TINYINT NOT NULL DEFAULT 1 COMMENT '是否含日期:1是0否',
  date_format VARCHAR(16) NOT NULL DEFAULT 'yyyyMMdd' COMMENT '日期格式',
  current_seq BIGINT NOT NULL DEFAULT 0 COMMENT '当前流水号',
  status TINYINT NOT NULL DEFAULT 1 COMMENT '状态:1启用0停用',
  remark VARCHAR(255) DEFAULT NULL COMMENT '备注',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_rule_code (rule_code),
  KEY idx_doc_type (doc_type, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='条码规则';

INSERT INTO wms_barcode_rule
  (id, rule_code, rule_name, doc_type, prefix, seq_len, barcode_type, check_digit, include_date, date_format, current_seq, status, remark)
VALUES
  (310001, 'RULE-SKU', 'SKU 商品码', 'SKU', 'SKU', 6, 'CODE128', 'MOD10', 0, 'yyyyMMdd', 1001, 1, 'SKU 条码，对应 wms_sku.barcode'),
  (310002, 'RULE-LOC', '库位码', 'LOCATION', 'LOC', 4, 'CODE128', 'MOD10', 0, 'yyyyMMdd', 1001, 1, '库位标签，扫码上架/拣货防错'),
  (310003, 'RULE-LOT', '批次标签码', 'LOT', 'LOT', 6, 'CODE128', 'MOD37', 1, 'yyyyMMdd', 1, 1, '批次标签，含日期与 MOD37 校验位')
ON DUPLICATE KEY UPDATE
  rule_name = VALUES(rule_name), doc_type = VALUES(doc_type), prefix = VALUES(prefix),
  seq_len = VALUES(seq_len), barcode_type = VALUES(barcode_type), check_digit = VALUES(check_digit),
  include_date = VALUES(include_date), date_format = VALUES(date_format), status = VALUES(status),
  remark = VALUES(remark), deleted = 0;

-- ---------- 2. 标签模板：HTML 模板 + 占位符字段清单 ----------
CREATE TABLE IF NOT EXISTS wms_label_template (
  id BIGINT NOT NULL COMMENT '模板ID',
  template_code VARCHAR(64) NOT NULL COMMENT '模板编码',
  template_name VARCHAR(128) NOT NULL COMMENT '模板名称',
  doc_type VARCHAR(32) NOT NULL COMMENT '标签类型:SKU/LOCATION/LOT',
  width_mm INT NOT NULL DEFAULT 60 COMMENT '标签宽(mm)',
  height_mm INT NOT NULL DEFAULT 40 COMMENT '标签高(mm)',
  content TEXT NOT NULL COMMENT 'HTML 模板，占位符 ${skuCode} 等',
  field_spec VARCHAR(1024) NOT NULL COMMENT '字段列表(JSON数组)',
  status TINYINT NOT NULL DEFAULT 1 COMMENT '状态:1启用0停用',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_template_code (template_code),
  KEY idx_doc_type (doc_type, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='标签模板';

INSERT INTO wms_label_template
  (id, template_code, template_name, doc_type, width_mm, height_mm, content, field_spec, status)
VALUES
  (320001, 'TPL-SKU', 'SKU 商品标签', 'SKU', 60, 40,
   '<div class="wms-label"><strong>${skuName}</strong><div>${skuCode}</div><div>条码：${barcode}</div><div>规格：${spec}　单位：${unit}</div></div>',
   '["skuCode","skuName","barcode","spec","unit"]', 1),
  (320002, 'TPL-LOC', '库位标签', 'LOCATION', 60, 30,
   '<div class="wms-label"><strong>${locationCode}</strong><div>库区：${zoneCode}</div><div>条码：${barcode}</div></div>',
   '["locationCode","zoneCode","barcode"]', 1),
  (320003, 'TPL-LOT', '批次标签', 'LOT', 80, 50,
   '<div class="wms-label"><strong>${skuName}</strong><div>批次：${batchNo}</div><div>条码：${barcode}</div><div>效期：${expiryDate}</div></div>',
   '["skuName","batchNo","barcode","expiryDate"]', 1)
ON DUPLICATE KEY UPDATE
  template_name = VALUES(template_name), doc_type = VALUES(doc_type), width_mm = VALUES(width_mm),
  height_mm = VALUES(height_mm), content = VALUES(content), field_spec = VALUES(field_spec), status = VALUES(status), deleted = 0;

-- ---------- 3. 任务池：上架/拣货统一池、指派与抢单 ----------
CREATE TABLE IF NOT EXISTS wms_task_pool (
  id BIGINT NOT NULL COMMENT '池任务ID',
  pool_no VARCHAR(64) NOT NULL COMMENT '池任务号',
  task_type VARCHAR(32) NOT NULL COMMENT 'PUTAWAY/PICK',
  task_id BIGINT NOT NULL COMMENT '原任务ID',
  task_no VARCHAR(64) NOT NULL COMMENT '原任务号',
  order_id BIGINT NOT NULL COMMENT '单据ID',
  warehouse_id BIGINT DEFAULT NULL COMMENT '仓库ID',
  sku_id BIGINT DEFAULT NULL COMMENT 'SKU ID',
  location_id BIGINT DEFAULT NULL COMMENT '库位ID',
  batch_no VARCHAR(64) DEFAULT NULL COMMENT '批次号',
  task_qty DECIMAL(14,3) NOT NULL DEFAULT 0 COMMENT '任务数量',
  status VARCHAR(32) NOT NULL DEFAULT 'POOL' COMMENT 'POOL/ASSIGNED/DOING/DONE/CANCELLED',
  assignee VARCHAR(64) DEFAULT NULL COMMENT '作业员用户名',
  priority INT NOT NULL DEFAULT 0 COMMENT '优先级(大者优先)',
  claimed_at DATETIME DEFAULT NULL COMMENT '抢单/指派时间',
  finished_at DATETIME DEFAULT NULL COMMENT '完成时间',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_pool_no (pool_no),
  UNIQUE KEY uk_task (task_type, task_id),
  KEY idx_pool_query (warehouse_id, status, task_type, priority),
  KEY idx_assignee (assignee, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='PDA 任务池';

-- 从现有待作业任务各取 3 条做种子（幂等，真实业务任务会在同步端点持续入池）
INSERT INTO wms_task_pool
  (id, pool_no, task_type, task_id, task_no, order_id, warehouse_id, sku_id, location_id, batch_no, task_qty, status, priority)
SELECT 330001 + t.rn, CONCAT('POOL-PW-', t.id), 'PUTAWAY', t.id, t.task_no, t.order_id, 1001, t.sku_id, t.to_location, t.batch_no, t.task_qty, 'POOL', 0
FROM (SELECT p.*, ROW_NUMBER() OVER (ORDER BY p.id) AS rn FROM wms_warehouse.wms_putaway_task p WHERE p.deleted = 0 AND p.status IN ('PENDING','ASSIGNED') LIMIT 3) t
ON DUPLICATE KEY UPDATE task_no = VALUES(task_no), task_qty = VALUES(task_qty), deleted = 0;

INSERT INTO wms_task_pool
  (id, pool_no, task_type, task_id, task_no, order_id, warehouse_id, sku_id, location_id, batch_no, task_qty, status, priority)
SELECT 330101 + t.rn, CONCAT('POOL-PK-', t.id), 'PICK', t.id, t.task_no, t.order_id, 1001, t.sku_id, t.location_id, t.batch_no, t.task_qty, 'POOL', 0
FROM (SELECT p.*, ROW_NUMBER() OVER (ORDER BY p.id) AS rn FROM wms_warehouse.wms_pick_task p WHERE p.deleted = 0 AND p.status IN ('PENDING','ASSIGNED') LIMIT 3) t
ON DUPLICATE KEY UPDATE task_no = VALUES(task_no), task_qty = VALUES(task_qty), deleted = 0;

-- ---------- 4. PDA 复核记录 ----------
CREATE TABLE IF NOT EXISTS wms_pda_check_record (
  id BIGINT NOT NULL COMMENT '复核ID',
  check_no VARCHAR(64) NOT NULL COMMENT '复核单号',
  order_id BIGINT NOT NULL COMMENT '出库单ID',
  order_no VARCHAR(64) NOT NULL COMMENT '出库单号',
  checker VARCHAR(64) NOT NULL COMMENT '复核人',
  request_id VARCHAR(64) NOT NULL COMMENT '幂等键',
  checked_qty DECIMAL(14,3) NOT NULL DEFAULT 0 COMMENT '复核总数量',
  status VARCHAR(32) NOT NULL COMMENT 'PASSED/FAILED',
  detail_json TEXT COMMENT '逐行核对明细(JSON)',
  checked_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '复核时间',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_check_no (check_no),
  UNIQUE KEY uk_request (request_id),
  KEY idx_order (order_id, checked_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='PDA 复核记录';

-- 演示样例（order_id=999999 不对应真实单据，仅用于模板/查询展示；e2e 会清理）
INSERT INTO wms_pda_check_record
  (id, check_no, order_id, order_no, checker, request_id, checked_qty, status, detail_json)
VALUES
  (340001, 'CHK-DEMO-0001', 999999, 'DEMO-CHK-0001', 'admin', 'seed-pda-check-1', 20.000, 'PASSED', '[{"skuCode":"SKU1001","qty":20,"result":"OK"}]'),
  (340002, 'CHK-DEMO-0002', 999999, 'DEMO-CHK-0002', 'admin', 'seed-pda-check-2', 15.000, 'FAILED', '[{"skuCode":"SKU1001","qty":15,"result":"QTY_MISMATCH"}]')
ON DUPLICATE KEY UPDATE
  checked_qty = VALUES(checked_qty), status = VALUES(status), detail_json = VALUES(detail_json), deleted = 0;
