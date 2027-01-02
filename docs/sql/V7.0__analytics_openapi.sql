-- WMS V7.0：经营分析与开放平台治理（统一指标口径 + 快照 + 报表订阅 + 开放 API 密钥轮换/限流/SLA）
--   wms_metric_snapshot       统一指标快照（7 项指标，口径只取自 wms_inventory.wms_inventory_txn 与在库快照）
--   wms_analytics_subscription 报表订阅与导出任务（记录任务状态，模拟异步生成，不写库存）
--   wms_open_key_history      开放 API 密钥轮换历史（只追加：无 deleted 列，无改删端点，掩码不回显明文）
--   wms_open_rate_policy      限流策略（列转行，按 appId/端点热更新，零 DDL）
--   wms_open_sla_stat         开放 API 调用统计与 SLA 达成率
--   权限点  ：sys_menu 701101~701103（wms:v7:analytics / wms:v7:subscription / wms:v7:openapi）授予 role 2/3/4
-- 由 scripts/db-migrate.sh 按文件名顺序执行（默认库 wms_warehouse），成功后在 schema_version 记账；可重复跑。
-- 铁律：只 CREATE TABLE IF NOT EXISTS / INSERT IGNORE；全部只读统计 + 幂等配置动作，不写任何库存数量。

-- ---------- 1. 统一指标快照 ----------
CREATE TABLE IF NOT EXISTS wms_metric_snapshot (
  id BIGINT NOT NULL COMMENT '快照ID',
  stat_date DATE NOT NULL COMMENT '统计日期',
  warehouse_id BIGINT NOT NULL DEFAULT 0 COMMENT '仓库ID(0=全部仓库)',
  owner_id BIGINT NOT NULL DEFAULT 0 COMMENT '货主ID(0=全部货主)',
  metric_code VARCHAR(48) NOT NULL COMMENT '指标编码:THROUGHPUT/INVENTORY_AGE/TURNOVER_RATE/SLOW_MOVING/LABOR_EFFICIENCY/PICK_EFFICIENCY/OWNER_BILLING_SUMMARY',
  metric_value DECIMAL(18,4) NOT NULL DEFAULT 0 COMMENT '指标数值(按 unit 解释)',
  unit VARCHAR(24) NOT NULL COMMENT '计量单位:件/天/次/元/(件/人·日)/(件/单)',
  source_formula VARCHAR(512) NOT NULL COMMENT '指标口径公式(统一取自库存流水与在库快照)',
  generated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '生成/重算时间',
  request_id VARCHAR(64) DEFAULT NULL COMMENT '幂等键',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_metric_snapshot (stat_date, warehouse_id, owner_id, metric_code),
  KEY idx_snapshot_query (metric_code, stat_date, warehouse_id, owner_id),
  KEY idx_snapshot_request (request_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='V7.0 统一经营指标快照(只读库存口径)';

-- ---------- 2. 报表订阅与导出任务 ----------
CREATE TABLE IF NOT EXISTS wms_analytics_subscription (
  id BIGINT NOT NULL COMMENT '订阅任务ID',
  task_no VARCHAR(64) NOT NULL COMMENT '任务编号',
  report_code VARCHAR(48) NOT NULL COMMENT '报表编码(对应 V3.2 七张报表与 V7.0 经营看板)',
  scope VARCHAR(24) NOT NULL COMMENT '统计范围:WAREHOUSE/OWNER/ALL',
  granularity VARCHAR(16) NOT NULL DEFAULT 'DAILY' COMMENT '粒度:DAILY/WEEKLY/MONTHLY',
  receiver VARCHAR(128) NOT NULL COMMENT '接收人/订阅邮箱',
  format VARCHAR(16) NOT NULL DEFAULT 'CSV' COMMENT '导出格式:CSV',
  warehouse_id BIGINT DEFAULT NULL COMMENT '仓库范围(NULL=全部)',
  owner_id BIGINT DEFAULT NULL COMMENT '货主范围(NULL=全部)',
  status VARCHAR(16) NOT NULL DEFAULT 'ENABLED' COMMENT '状态机:ENABLED/RUNNING/DONE/PAUSED',
  last_run_at DATETIME DEFAULT NULL COMMENT '最近一次模拟生成时间',
  result_summary VARCHAR(255) DEFAULT NULL COMMENT '最近一次生成摘要',
  request_id VARCHAR(64) DEFAULT NULL COMMENT '幂等键',
  remark VARCHAR(255) DEFAULT NULL,
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_subscription_no (task_no),
  KEY idx_subscription_query (report_code, status, warehouse_id, owner_id),
  KEY idx_subscription_request (request_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='V7.0 报表订阅与导出任务(模拟异步生成,不写库存)';

-- ---------- 3. 开放 API 密钥轮换历史（只追加：无 deleted 列） ----------
CREATE TABLE IF NOT EXISTS wms_open_key_history (
  id BIGINT NOT NULL COMMENT '轮换历史ID',
  app_id BIGINT NOT NULL COMMENT '应用ID(逻辑外键 wms_open_app.id)',
  app_code VARCHAR(64) NOT NULL COMMENT '应用编码',
  old_key_mask VARCHAR(64) NOT NULL COMMENT '旧密钥掩码(不存明文)',
  new_key_mask VARCHAR(64) NOT NULL COMMENT '新密钥掩码(不存明文)',
  effective_from DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '新密钥生效时间',
  grace_until DATETIME NOT NULL COMMENT '旧密钥宽限期截止时间',
  reason VARCHAR(255) NOT NULL COMMENT '轮换原因',
  created_by VARCHAR(64) DEFAULT NULL COMMENT '操作人',
  request_id VARCHAR(64) DEFAULT NULL COMMENT '幂等键',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  KEY idx_key_history_app (app_id, created_at),
  KEY idx_key_history_request (request_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='V7.0 开放API密钥轮换历史(只追加,掩码展示)';

-- ---------- 4. 限流策略（列转行，热更新零 DDL） ----------
CREATE TABLE IF NOT EXISTS wms_open_rate_policy (
  id BIGINT NOT NULL COMMENT '策略ID',
  app_id BIGINT NOT NULL COMMENT '应用ID(逻辑外键 wms_open_app.id)',
  app_code VARCHAR(64) NOT NULL COMMENT '应用编码',
  api_pattern VARCHAR(128) NOT NULL DEFAULT '*' COMMENT '端点匹配模式(*=全部,支持前缀*)',
  max_qps INT NOT NULL DEFAULT 60 COMMENT '窗口内最大调用次数(0=不限)',
  window_sec INT NOT NULL DEFAULT 60 COMMENT '滑动窗口秒数',
  burst INT NOT NULL DEFAULT 10 COMMENT '突发容量',
  enabled TINYINT NOT NULL DEFAULT 1 COMMENT '1启用/0停用',
  priority INT NOT NULL DEFAULT 100 COMMENT '优先级(数字越小越优先)',
  remark VARCHAR(255) DEFAULT NULL,
  request_id VARCHAR(64) DEFAULT NULL COMMENT '幂等键',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_open_rate_app_pattern (app_id, api_pattern),
  KEY idx_open_rate_query (app_id, enabled, priority)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='V7.0 开放API限流策略(列转行,零DDL)';

-- ---------- 5. 调用统计与 SLA ----------
CREATE TABLE IF NOT EXISTS wms_open_sla_stat (
  id BIGINT NOT NULL COMMENT '统计ID',
  app_id BIGINT NOT NULL COMMENT '应用ID(逻辑外键 wms_open_app.id)',
  app_code VARCHAR(64) NOT NULL COMMENT '应用编码',
  stat_date DATE NOT NULL COMMENT '统计日期',
  api_pattern VARCHAR(128) NOT NULL DEFAULT '*' COMMENT '端点聚合粒度(*=全端点)',
  total_calls INT NOT NULL DEFAULT 0 COMMENT '总调用次数',
  success_calls INT NOT NULL DEFAULT 0 COMMENT '成功调用次数',
  fail_calls INT NOT NULL DEFAULT 0 COMMENT '失败调用次数',
  avg_ms DECIMAL(12,2) NOT NULL DEFAULT 0 COMMENT '平均耗时(毫秒)',
  p95_ms DECIMAL(12,2) NOT NULL DEFAULT 0 COMMENT 'P95 耗时(毫秒)',
  sla_rate DECIMAL(8,2) NOT NULL DEFAULT 100 COMMENT 'SLA 达成率(百分比)',
  target_rate DECIMAL(8,2) NOT NULL DEFAULT 99 COMMENT 'SLA 目标率(百分比)',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_open_sla_day (app_id, stat_date, api_pattern),
  KEY idx_open_sla_date (stat_date, app_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='V7.0 开放API调用统计与SLA达成率';

-- ---------- 6. 中文种子：7 项统一指标口径字典快照（2026-12-31 示范基线，全仓全货主） ----------
INSERT IGNORE INTO wms_metric_snapshot
  (id, stat_date, warehouse_id, owner_id, metric_code, metric_value, unit, source_formula, request_id, create_by)
VALUES
  (701001, '2026-12-31', 0, 0, 'THROUGHPUT', 0.0000, '件',
   'SUM(正向入库流水 qty_change) + SUM(负向出库流水 -qty_change)，仅 wms_inventory.wms_inventory_txn', 'seed-v70-metric', 'admin'),
  (701002, '2026-12-31', 0, 0, 'INVENTORY_AGE', 0.0000, '天',
   'AVG(DATEDIFF(stat_date, COALESCE(production_date, DATE(create_time))))，仅 wms_inventory.wms_inventory 在库快照', 'seed-v70-metric', 'admin'),
  (701003, '2026-12-31', 0, 0, 'TURNOVER_RATE', 0.0000, '次',
   '当日出库流水量 / 在库快照 qty_on_hand 合计，仅 wms_inventory_txn 与 wms_inventory', 'seed-v70-metric', 'admin'),
  (701004, '2026-12-31', 0, 0, 'SLOW_MOVING', 0.0000, '件',
   'SUM(qty_on_hand) WHERE 库龄 >= 90 天，仅 wms_inventory.wms_inventory 在库快照', 'seed-v70-metric', 'admin'),
  (701005, '2026-12-31', 0, 0, 'LABOR_EFFICIENCY', 0.0000, '件/人·日',
   '当日吞吐件数 / COUNT(DISTINCT operator_id)，仅 wms_inventory.wms_inventory_txn', 'seed-v70-metric', 'admin'),
  (701006, '2026-12-31', 0, 0, 'PICK_EFFICIENCY', 0.0000, '件/单',
   '拣货流水件数 / 拣货流水笔数，仅 wms_inventory.wms_inventory_txn', 'seed-v70-metric', 'admin'),
  (701007, '2026-12-31', 0, 0, 'OWNER_BILLING_SUMMARY', 0.0000, '元',
   '在库快照 SUM(qty_on_hand) × 0.10 元/件·天 日仓储费口径，仅 wms_inventory.wms_inventory', 'seed-v70-metric', 'admin');

-- ---------- 7. 中文种子：报表订阅与导出任务 ----------
INSERT IGNORE INTO wms_analytics_subscription
  (id, task_no, report_code, scope, granularity, receiver, format, warehouse_id, owner_id, status, request_id, remark, create_by)
VALUES
  (702001, 'V70-SEED-SUB-001', 'INVENTORY_AGE', 'WAREHOUSE', 'DAILY', 'ops@wms.local', 'CSV', 1001, NULL, 'ENABLED',
   'seed-v70-sub', '示范：每日库龄报表订阅（模拟异步生成，不写库存）', 'admin'),
  (702002, 'V70-SEED-SUB-002', 'TURNOVER_RATE', 'OWNER', 'WEEKLY', 'owner-a@wms.local', 'CSV', NULL, 1001, 'PAUSED',
   'seed-v70-sub', '示范：货主周转率周报订阅', 'admin');

-- ---------- 8. 中文种子：开放 API 密钥轮换历史（只追加，仅掩码） ----------
INSERT IGNORE INTO wms_open_key_history
  (id, app_id, app_code, old_key_mask, new_key_mask, effective_from, grace_until, reason, created_by, request_id)
VALUES
  (703001, 610001, 'APP-DEMO', 'ak-****-m1', 'ak-****-d3', '2026-12-01 00:00:00', '2026-12-02 00:00:00',
   '示范：季度密钥轮换，旧密钥宽限 24 小时', 'admin', 'seed-v70-key');

-- ---------- 9. 中文种子：限流策略（列转行热更新，零 DDL） ----------
INSERT IGNORE INTO wms_open_rate_policy
  (id, app_id, app_code, api_pattern, max_qps, window_sec, burst, enabled, priority, remark, request_id, create_by)
VALUES
  (704001, 610001, 'APP-DEMO', '*', 60, 60, 10, 1, 100, '示范：默认全端点 60 QPS/分钟', 'seed-v70-rate', 'admin'),
  (704002, 610001, 'APP-DEMO', '/wms/open/inbound*', 30, 60, 5, 1, 50, '示范：入库开放端点加严限流', 'seed-v70-rate', 'admin'),
  (704003, 610002, 'APP-OMS', '*', 120, 60, 20, 1, 100, '示范：OMS 默认 120 QPS/分钟', 'seed-v70-rate', 'admin'),
  (704004, 610002, 'APP-OMS', '/wms/open/outbound*', 40, 60, 8, 0, 60, '示范：出库端点策略预留（停用）', 'seed-v70-rate', 'admin');

-- ---------- 10. 中文种子：调用统计与 SLA ----------
INSERT IGNORE INTO wms_open_sla_stat
  (id, app_id, app_code, stat_date, api_pattern, total_calls, success_calls, fail_calls, avg_ms, p95_ms, sla_rate, target_rate, create_by)
VALUES
  (705001, 610001, 'APP-DEMO', '2026-12-31', '*', 1000, 992, 8, 42.50, 186.00, 99.20, 99.00, 'admin'),
  (705002, 610002, 'APP-OMS', '2026-12-31', '*', 2000, 1960, 40, 55.80, 240.50, 98.00, 99.00, 'admin');

-- ---------- 11. 权限点与菜单（sys_menu 701101~701103，授 role 2/3/4） ----------
INSERT IGNORE INTO sys_menu (id, parent_id, name, path, component, perms, type, sort, status, deleted) VALUES
  (701101, 0, 'V7.0 经营指标', '/v70/metrics', 'v70/Metrics', 'wms:v7:analytics', 1, 1201, 1, 0),
  (701102, 0, 'V7.0 报表订阅', '/v70/subscription', 'v70/Subscription', 'wms:v7:subscription', 1, 1202, 1, 0),
  (701103, 0, 'V7.0 开放治理', '/v70/openapi', 'v70/Openapi', 'wms:v7:openapi', 1, 1203, 1, 0);

INSERT IGNORE INTO sys_role_menu (role_id, menu_id) VALUES
  (2, 701101), (2, 701102), (2, 701103),
  (3, 701101), (3, 701102), (3, 701103),
  (4, 701101), (4, 701102), (4, 701103);

-- ---------- 12. schema_version 幂等记账（db-migrate.sh 亦会 INSERT IGNORE 记账） ----------
INSERT IGNORE INTO schema_version (version, description) VALUES
  ('V7.0__analytics_openapi', 'SQL 迁移：V7.0 经营分析与开放平台治理 5 表 + 中文种子 + 菜单 701101~701103');
