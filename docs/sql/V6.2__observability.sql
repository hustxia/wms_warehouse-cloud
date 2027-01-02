-- WMS V6.2：可观测性与运维韧性（链路跨度 / 慢SQL登记 / 死信重放 / 告警静默）
--   wms_trace_span      链路跨度登记（按 traceId 还原父子树）
--   wms_slow_sql_log    慢 SQL 登记与 TopN（阈值配置在 sys_dict_data）
--   wms_dlq_replay      死信重放申请与结果（只追加：无 deleted 列，无改删端点）
--   wms_alert_silence   告警静默窗口（ACTIVE/CANCELLED，条件 UPDATE 撤销）
--   复用既有表：wms_dead_letter / wms_mq_dead_letter / wms_alert_event / wms_escalation_log
--               wms_exception_order / wms_exception_log / sys_dict_type / sys_dict_data
--   权限点：sys_menu 621101~621103（wms:v6:trace / wms:v6:dlq / wms:v6:alert）授 role 2/3/4
-- 由 scripts/db-migrate.sh 执行（默认库 wms_warehouse，按 schema_version 记账）；可重复跑。
-- 铁律：只 CREATE TABLE IF NOT EXISTS / INSERT IGNORE / WHERE NOT EXISTS；不写任何库存数量。

-- ---------- 1. 链路跨度（只追加登记） ----------
CREATE TABLE IF NOT EXISTS wms_trace_span (
  id BIGINT NOT NULL COMMENT '跨度ID',
  trace_id VARCHAR(64) NOT NULL COMMENT '链路ID(X-Trace-Id)',
  span_id VARCHAR(64) NOT NULL COMMENT '跨度ID',
  parent_span_id VARCHAR(64) DEFAULT NULL COMMENT '父跨度ID(NULL=根跨度)',
  service VARCHAR(64) NOT NULL COMMENT '服务名:wms-gateway/wms-inventory/...',
  method VARCHAR(16) NOT NULL DEFAULT 'GET' COMMENT 'HTTP方法或SQL操作',
  path VARCHAR(255) NOT NULL COMMENT '请求路径或SQL摘要',
  http_status INT DEFAULT NULL COMMENT 'HTTP状态码',
  duration_ms INT NOT NULL DEFAULT 0 COMMENT '耗时毫秒',
  error_msg VARCHAR(500) DEFAULT NULL COMMENT '错误信息(空=成功)',
  warehouse_id BIGINT NOT NULL DEFAULT 0 COMMENT '仓库ID(0=不限)',
  owner_id BIGINT NOT NULL DEFAULT 0 COMMENT '货主ID(0=不限)',
  request_id VARCHAR(64) DEFAULT NULL COMMENT '幂等键',
  start_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '开始时间',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_trace_span (trace_id, span_id),
  KEY idx_trace_start (trace_id, start_time),
  KEY idx_span_service (service, path),
  KEY idx_span_scope (warehouse_id, owner_id),
  KEY idx_span_request (request_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='链路跨度登记(V6.2)';

-- ---------- 2. 慢 SQL 登记与 TopN 统计 ----------
CREATE TABLE IF NOT EXISTS wms_slow_sql_log (
  id BIGINT NOT NULL COMMENT '慢SQL登记ID',
  sql_hash VARCHAR(64) NOT NULL COMMENT 'SQL归一化哈希(聚合键)',
  sql_text TEXT NOT NULL COMMENT '慢SQL原文或摘要',
  params_summary VARCHAR(512) DEFAULT NULL COMMENT '参数摘要(不含敏感值)',
  duration_ms INT NOT NULL DEFAULT 0 COMMENT '执行耗时毫秒',
  rows_examined INT NOT NULL DEFAULT 0 COMMENT '扫描行数',
  service VARCHAR(64) NOT NULL DEFAULT 'wms-inventory' COMMENT '来源服务',
  threshold_ms INT NOT NULL DEFAULT 500 COMMENT '命中时阈值快照(毫秒)',
  warehouse_id BIGINT NOT NULL DEFAULT 0 COMMENT '仓库ID(0=不限)',
  owner_id BIGINT NOT NULL DEFAULT 0 COMMENT '货主ID(0=不限)',
  request_id VARCHAR(64) DEFAULT NULL COMMENT '幂等键',
  recorded_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '登记时间',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  KEY idx_slow_hash (sql_hash, recorded_at),
  KEY idx_slow_service (service, duration_ms),
  KEY idx_slow_recorded (recorded_at),
  KEY idx_slow_scope (warehouse_id, owner_id),
  KEY idx_slow_request (request_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='慢SQL登记(V6.2)';

-- ---------- 3. 死信重放申请与结果（只追加：无 deleted 列，每次状态变更追加一行） ----------
CREATE TABLE IF NOT EXISTS wms_dlq_replay (
  id BIGINT NOT NULL COMMENT '重放审计ID',
  message_id VARCHAR(64) NOT NULL COMMENT '死信消息ID(逻辑外键 wms_dead_letter.message_no/事件号)',
  topic VARCHAR(128) NOT NULL DEFAULT 'wms.dlq' COMMENT '消息主题',
  original_payload TEXT DEFAULT NULL COMMENT '原始载荷快照(只读,不直接执行)',
  replay_reason VARCHAR(255) NOT NULL COMMENT '人工重放理由',
  status VARCHAR(24) NOT NULL DEFAULT 'APPLIED' COMMENT 'APPLIED已申请/REPLAYED已交补偿链路/FAILED失败/CANCELLED撤销',
  replay_by VARCHAR(64) DEFAULT NULL COMMENT '申请人',
  replayed_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '申请/结果时间',
  request_id VARCHAR(64) NOT NULL COMMENT '幂等键',
  result_msg VARCHAR(512) DEFAULT NULL COMMENT '结果摘要(交由既有MQ补偿链路执行)',
  warehouse_id BIGINT NOT NULL DEFAULT 0 COMMENT '仓库ID(0=不限)',
  owner_id BIGINT NOT NULL DEFAULT 0 COMMENT '货主ID(0=不限)',
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_dlq_replay_request (request_id),
  KEY idx_dlq_replay_msg (message_id, create_time),
  KEY idx_dlq_replay_status (status, replayed_at),
  KEY idx_dlq_replay_scope (warehouse_id, owner_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='死信重放申请与结果(V6.2,只追加)';

-- ---------- 4. 告警静默窗口（ACTIVE/CANCELLED，无 deleted 列） ----------
CREATE TABLE IF NOT EXISTS wms_alert_silence (
  id BIGINT NOT NULL COMMENT '静默窗口ID',
  alert_code VARCHAR(64) NOT NULL DEFAULT '*' COMMENT '告警编码(*=全部告警)',
  scope_warehouse_id BIGINT NOT NULL DEFAULT 0 COMMENT '适用仓库ID(0=全部仓库)',
  scope_owner_id BIGINT NOT NULL DEFAULT 0 COMMENT '适用货主ID(0=全部货主)',
  silence_from DATETIME NOT NULL COMMENT '静默开始时间',
  silence_to DATETIME NOT NULL COMMENT '静默结束时间',
  reason VARCHAR(255) NOT NULL COMMENT '静默理由',
  created_by VARCHAR(64) DEFAULT NULL COMMENT '创建人',
  status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE生效中/CANCELLED已撤销',
  revoked_by VARCHAR(64) DEFAULT NULL COMMENT '撤销人',
  revoked_at DATETIME DEFAULT NULL COMMENT '撤销时间',
  request_id VARCHAR(64) NOT NULL COMMENT '幂等键',
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_alert_silence_request (request_id),
  KEY idx_silence_status (status, silence_from, silence_to),
  KEY idx_silence_alert (alert_code),
  KEY idx_silence_scope (scope_warehouse_id, scope_owner_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='告警静默窗口(V6.2)';

-- ---------- 5. 中文种子：慢 SQL 默认阈值（复用 sys_dict_type / sys_dict_data） ----------
INSERT IGNORE INTO sys_dict_type (dict_code, dict_name, remark)
VALUES ('wms_v62_slow_sql_threshold', 'V6.2 慢SQL阈值配置', 'dict_value=DEFAULT或服务名，dict_label=阈值毫秒数');

INSERT INTO sys_dict_data (dict_code, dict_value, dict_label, sort)
SELECT 'wms_v62_slow_sql_threshold', 'DEFAULT', '500', 1 FROM (SELECT 1) t
WHERE NOT EXISTS (SELECT 1 FROM sys_dict_data WHERE dict_code = 'wms_v62_slow_sql_threshold' AND dict_value = 'DEFAULT');

-- ---------- 6. 中文种子：示范链路（根 → 服务 → DB 三层） ----------
INSERT IGNORE INTO wms_trace_span
  (id, trace_id, span_id, parent_span_id, service, method, path, http_status, duration_ms,
   error_msg, warehouse_id, owner_id, request_id, start_time, create_by)
VALUES
  (620001, 'V62-SEED-TRACE', 'V62-SEED-SPAN-GW', NULL, 'wms-gateway', 'GET', '/wms_inventory/v62/meta',
   200, 120, NULL, 0, 0, 'seed-v62-span-gw', '2027-01-02 09:00:00', 'admin'),
  (620002, 'V62-SEED-TRACE', 'V62-SEED-SPAN-INV', 'V62-SEED-SPAN-GW', 'wms-inventory', 'GET', '/wms_inventory/v62/meta',
   200, 86, NULL, 0, 0, 'seed-v62-span-inv', '2027-01-02 09:00:01', 'admin'),
  (620003, 'V62-SEED-TRACE', 'V62-SEED-SPAN-DB', 'V62-SEED-SPAN-INV', 'wms-inventory', 'SQL', 'SELECT wms_warehouse.wms_trace_span',
   200, 54, NULL, 0, 0, 'seed-v62-span-db', '2027-01-02 09:00:02', 'admin');

-- ---------- 7. 中文种子：慢 SQL 示范登记 ----------
INSERT IGNORE INTO wms_slow_sql_log
  (id, sql_hash, sql_text, params_summary, duration_ms, rows_examined, service, threshold_ms,
   warehouse_id, owner_id, request_id, recorded_at, create_by)
VALUES
  (620101, 'V62-HASH-TRACE-QUERY', 'SELECT * FROM wms_trace_span WHERE trace_id = ? ORDER BY start_time',
   'traceId=V62-SEED-TRACE', 680, 1240, 'wms-inventory', 500, 0, 0, 'seed-v62-slow-1', '2027-01-02 09:01:00', 'admin'),
  (620102, 'V62-HASH-ALERT-JOIN', 'SELECT e.* FROM wms_alert_event e JOIN wms_alert_rule r ON r.id = e.rule_id WHERE e.status = ?',
   'status=OPEN', 920, 3680, 'wms-inventory', 500, 0, 0, 'seed-v62-slow-2', '2027-01-02 09:02:00', 'admin'),
  (620103, 'V62-HASH-DLQ-SCAN', 'SELECT * FROM wms_dead_letter WHERE status = ? AND owner_id = ?',
   'status=OPEN,ownerId=1001', 1250, 5100, 'wms-inventory', 500, 1001, 1001, 'seed-v62-slow-3', '2027-01-02 09:03:00', 'admin');

-- ---------- 8. 中文种子：死信重放只追加审计示范（不触碰库存数量） ----------
INSERT IGNORE INTO wms_dlq_replay
  (id, message_id, topic, original_payload, replay_reason, status, replay_by, replayed_at,
   request_id, result_msg, warehouse_id, owner_id)
VALUES
  (620201, 'V62-SEED-EVENT', 'wms.dlq', '{"eventType":"OUTBOUND_PICK","bizKey":"OUT-SEED-V62"}',
   '示范：已由既有 MQ 补偿链路受理', 'REPLAYED', 'admin', '2027-01-02 09:10:00',
   'seed-v62-replay-1', '已登记重放申请并交补偿链路，库存数量未变更', 1001, 1001);

-- ---------- 9. 中文种子：告警静默窗口示范（历史窗口，不影响验收） ----------
INSERT IGNORE INTO wms_alert_silence
  (id, alert_code, scope_warehouse_id, scope_owner_id, silence_from, silence_to, reason,
   created_by, status, request_id)
VALUES
  (620301, 'V62-SEED-ALERT', 1001, 1001, '2027-01-01 00:00:00', '2027-01-01 12:00:00',
   '示范：计划内维护静默', 'admin', 'CANCELLED', 'seed-v62-silence-1');

-- ---------- 10. 权限点与菜单（sys_menu 621101~621103，授 role 2/3/4） ----------
INSERT IGNORE INTO sys_menu (id, parent_id, name, path, component, perms, type, sort, status, deleted) VALUES
  (621101, 0, 'V6.2 链路与慢SQL', '/v62/trace', 'v62/Trace', 'wms:v6:trace', 1, 2101, 1, 0),
  (621102, 0, 'V6.2 死信与处置', '/v62/dlq', 'v62/Dlq', 'wms:v6:dlq', 1, 2102, 1, 0),
  (621103, 0, 'V6.2 告警与看板', '/v62/alert', 'v62/Alert', 'wms:v6:alert', 1, 2103, 1, 0);

INSERT IGNORE INTO sys_role_menu (role_id, menu_id) VALUES
  (2, 621101), (2, 621102), (2, 621103),
  (3, 621101), (3, 621102), (3, 621103),
  (4, 621101), (4, 621102), (4, 621103);

-- ---------- 11. 迁移版本记账（幂等） ----------
INSERT IGNORE INTO schema_version (version, description)
VALUES ('V6.2__observability', 'SQL 迁移：V6.2 可观测性与运维韧性（4 表 + 中文种子 + 菜单 621101~621103）');
