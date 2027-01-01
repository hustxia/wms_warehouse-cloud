-- WMS V6.0：规则引擎与策略可配置（列转行策略表 + 决策留痕 + 阶梯计费）
--   wms_strategy_def         策略目录（12 条排期条目 → 11 个策略编码）
--   wms_strategy_rule        策略规则（列转行：新增/切换策略只 INSERT/UPDATE，零 DDL）
--   wms_strategy_decision_log 策略决策留痕（只追加：无 deleted 列，无改删端点）
--   wms_order_split_record   订单拆分单据层落点（M10-12 / M4-8）
--   wms_pick_path_advice     拣货路径建议与人工覆盖留痕（M4-11）
--   wms_billing_tier         阶梯计费区间行（M16-6，与 wms_billing_rule 共用）
--   权限点  ：sys_menu 501101~501103（wms:v6:strategy / wms:v6:decision / wms:v6:billing）授予 role 2/3/4
-- 由 scripts/db-migrate.sh 执行（默认库 wms_warehouse）；可重复跑。
-- 铁律：只 CREATE TABLE IF NOT EXISTS / INSERT IGNORE；不写任何库存数量。

-- ---------- 1. 策略目录（每个策略编码一行，规则明细在 wms_strategy_rule 列转行） ----------
CREATE TABLE IF NOT EXISTS wms_strategy_def (
  id BIGINT NOT NULL COMMENT '策略目录ID',
  strategy_code VARCHAR(64) NOT NULL COMMENT '策略编码:ALLOC_FIFO_FEFO/PICK_STRATEGY/...',
  strategy_name VARCHAR(128) NOT NULL COMMENT '策略中文名',
  strategy_group VARCHAR(32) NOT NULL COMMENT '策略域:INVENTORY/OUTBOUND/WAVE/BILLING',
  requirement_codes VARCHAR(128) NOT NULL COMMENT '对应排期条目编号(逗号分隔)',
  default_action VARCHAR(32) NOT NULL COMMENT '默认动作编码',
  description VARCHAR(255) DEFAULT NULL COMMENT '策略说明',
  enabled TINYINT NOT NULL DEFAULT 1 COMMENT '1启用/0停用',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_strategy_code (strategy_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='策略目录(V6.0 规则引擎)';

-- ---------- 2. 策略规则（列转行：策略改动零 DDL） ----------
CREATE TABLE IF NOT EXISTS wms_strategy_rule (
  id BIGINT NOT NULL COMMENT '规则ID',
  strategy_code VARCHAR(64) NOT NULL COMMENT '策略编码(逻辑外键 wms_strategy_def.strategy_code)',
  scope_warehouse_id BIGINT NOT NULL DEFAULT 0 COMMENT '适用仓库ID(0=全部仓库)',
  scope_owner_id BIGINT NOT NULL DEFAULT 0 COMMENT '适用货主ID(0=全部货主)',
  rule_code VARCHAR(64) NOT NULL COMMENT '规则编码(同策略内唯一)',
  rule_name VARCHAR(128) NOT NULL COMMENT '规则中文名',
  priority INT NOT NULL DEFAULT 100 COMMENT '优先级(数字越小越优先)',
  match_json VARCHAR(512) DEFAULT NULL COMMENT '匹配条件JSON(如 {"carrier":"CAR-20260001"})',
  action_code VARCHAR(32) NOT NULL COMMENT '动作编码:FIFO/FEFO/NEAR_EXPIRY/...',
  action_json VARCHAR(512) DEFAULT NULL COMMENT '动作参数JSON(如 {"abcZone":"A","tempZone":"NORMAL"})',
  enabled TINYINT NOT NULL DEFAULT 1 COMMENT '1启用/0停用',
  remark VARCHAR(255) DEFAULT NULL,
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_strategy_rule (strategy_code, scope_warehouse_id, scope_owner_id, rule_code),
  KEY idx_strategy_enabled (strategy_code, enabled, priority)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='策略规则列转行(V6.0)';

-- ---------- 3. 策略决策留痕（只追加：无 deleted 列，不提供改删端点） ----------
CREATE TABLE IF NOT EXISTS wms_strategy_decision_log (
  id BIGINT NOT NULL COMMENT '决策日志ID',
  strategy_code VARCHAR(64) NOT NULL COMMENT '策略编码',
  rule_code VARCHAR(64) DEFAULT NULL COMMENT '命中规则编码',
  action_code VARCHAR(32) NOT NULL COMMENT '命中动作编码',
  biz_type VARCHAR(32) NOT NULL COMMENT '业务类型:ALLOCATE/PICK/WAVE/SPLIT/CARRIER/LOCATION/REPLENISH/MERGE/PRIORITY/PATH/BILLING',
  biz_no VARCHAR(64) DEFAULT NULL COMMENT '关联业务单号',
  warehouse_id BIGINT DEFAULT NULL COMMENT '仓库ID',
  owner_id BIGINT DEFAULT NULL COMMENT '货主ID',
  request_id VARCHAR(64) DEFAULT NULL COMMENT '幂等键',
  input_json VARCHAR(1024) DEFAULT NULL COMMENT '决策输入JSON',
  result_json VARCHAR(1024) DEFAULT NULL COMMENT '决策结果JSON',
  reason VARCHAR(255) DEFAULT NULL COMMENT '决策理由',
  operator VARCHAR(64) DEFAULT NULL,
  operated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  KEY idx_decision_strategy (strategy_code, operated_at),
  KEY idx_decision_biz (biz_type, biz_no),
  KEY idx_decision_request (request_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='策略决策留痕(V6.0,只追加)';

-- ---------- 4. 订单拆分单据层记录（M10-12 / M4-8） ----------
CREATE TABLE IF NOT EXISTS wms_order_split_record (
  id BIGINT NOT NULL COMMENT '拆分记录ID',
  split_no VARCHAR(64) NOT NULL COMMENT '拆单批次号',
  source_order_no VARCHAR(64) NOT NULL COMMENT '来源出库单号',
  source_order_id BIGINT DEFAULT NULL COMMENT '来源出库单ID',
  warehouse_id BIGINT NOT NULL COMMENT '仓库ID',
  owner_id BIGINT NOT NULL COMMENT '货主ID',
  split_mode VARCHAR(24) NOT NULL COMMENT 'AVAILABLE/EXPIRY/CARRIER',
  strategy_code VARCHAR(64) NOT NULL DEFAULT 'ORDER_SPLIT',
  rule_code VARCHAR(64) DEFAULT NULL COMMENT '命中规则编码',
  child_order_no VARCHAR(64) NOT NULL COMMENT '拆出子单号',
  child_qty DECIMAL(14,3) NOT NULL COMMENT '子单数量',
  carrier VARCHAR(64) DEFAULT NULL COMMENT '子单承运商',
  reason VARCHAR(255) DEFAULT NULL COMMENT '拆分理由',
  request_id VARCHAR(64) DEFAULT NULL,
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_split_no_child (split_no, child_order_no),
  KEY idx_split_source (source_order_no),
  KEY idx_split_request (request_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='订单拆分单据层记录(V6.0 M10-12/M4-8)';

-- ---------- 5. 拣货路径建议与人工覆盖留痕（M4-11） ----------
CREATE TABLE IF NOT EXISTS wms_pick_path_advice (
  id BIGINT NOT NULL COMMENT '路径建议ID',
  advice_no VARCHAR(64) NOT NULL COMMENT '建议单号',
  order_no VARCHAR(64) NOT NULL COMMENT '关联出库单号',
  warehouse_id BIGINT NOT NULL COMMENT '仓库ID',
  strategy_code VARCHAR(64) NOT NULL DEFAULT 'PICK_PATH',
  rule_code VARCHAR(64) DEFAULT NULL COMMENT '命中规则编码',
  suggested_path VARCHAR(512) NOT NULL COMMENT '建议路径(库位编码序列 > 分隔)',
  location_ids VARCHAR(512) DEFAULT NULL COMMENT '建议库位ID序列(逗号分隔)',
  distance_m DECIMAL(14,2) NOT NULL DEFAULT 0 COMMENT '建议路径估算距离(米)',
  status VARCHAR(16) NOT NULL DEFAULT 'SUGGESTED' COMMENT 'SUGGESTED/ACCEPTED/OVERRIDDEN',
  override_path VARCHAR(512) DEFAULT NULL COMMENT '人工覆盖路径',
  override_reason VARCHAR(255) DEFAULT NULL COMMENT '人工覆盖原因(必填)',
  request_id VARCHAR(64) DEFAULT NULL,
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_pick_path_no (advice_no),
  KEY idx_pick_path_order (order_no),
  KEY idx_pick_path_request (request_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='拣货路径建议与覆盖留痕(V6.0 M4-11)';

-- ---------- 6. 阶梯计费区间行（M16-6，与 V4.0 wms_billing_rule 共用） ----------
CREATE TABLE IF NOT EXISTS wms_billing_tier (
  id BIGINT NOT NULL COMMENT '阶梯区间ID',
  rule_id BIGINT NOT NULL COMMENT '计费规则ID(逻辑外键 wms_billing_rule.id)',
  owner_id BIGINT NOT NULL DEFAULT 0 COMMENT '货主ID(0=通用)',
  fee_type VARCHAR(16) NOT NULL COMMENT '计费项(与 wms_billing_rule.fee_type 一致)',
  min_qty DECIMAL(14,3) NOT NULL COMMENT '区间下限(含)',
  max_qty DECIMAL(14,3) DEFAULT NULL COMMENT '区间上限(不含,NULL=无上限)',
  unit_price DECIMAL(14,4) NOT NULL COMMENT '本区间单价',
  calc_mode VARCHAR(16) NOT NULL DEFAULT 'TIERED_PROGRESSIVE' COMMENT 'TIERED_PROGRESSIVE/满量阶梯单价',
  enabled TINYINT NOT NULL DEFAULT 1 COMMENT '1启用/0停用',
  remark VARCHAR(255) DEFAULT NULL,
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_billing_tier (rule_id, min_qty),
  KEY idx_billing_tier_rule (rule_id, enabled)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='阶梯计费区间行(V6.0 M16-6,与计费规则表共用)';

-- ---------- 7. 中文种子：策略目录（11 个策略编码覆盖 12 条排期条目） ----------
INSERT IGNORE INTO wms_strategy_def
  (id, strategy_code, strategy_name, strategy_group, requirement_codes, default_action, description, create_by)
VALUES
  (600001, 'ALLOC_FIFO_FEFO', '库存分配先进先出切换', 'INVENTORY', 'M10-5', 'FEFO',
   '按批次/效期/入库先后切换分配口径，默认保持既有 FEFO 语义，切换零 DDL', 'admin'),
  (600002, 'PICK_STRATEGY', '拣货策略', 'OUTBOUND', 'M10-2', 'FEFO',
   '拣货候选顺序可选 FIFO/FEFO/近效期，决策留痕', 'admin'),
  (600003, 'WAVE_STRATEGY', '波次策略', 'WAVE', 'M10-3', 'BY_CARRIER',
   '与 V5.3 波次模板合并为一张策略表，按承运商/订单/库区组波', 'admin'),
  (600004, 'ORDER_SPLIT', '订单拆分规则', 'OUTBOUND', 'M10-12,M4-8', 'AVAILABLE',
   '按可用量/效期/承运商拆单，单据层落 wms_order_split_record', 'admin'),
  (600005, 'CARRIER_SELECT', '承运商选择规则', 'OUTBOUND', 'M10-13', 'LOWEST_COST',
   '基于 V5.2 承运商档案与 V4.0/V6.0 计费规则选承运商', 'admin'),
  (600006, 'LOCATION_ASSIGN', '库位分配策略', 'INVENTORY', 'M10-4', 'ABC_ZONE',
   '补 ABC 分区与温层隔离，温层不符直接拒绝', 'admin'),
  (600007, 'REPLENISH_RULE', '补货策略执行侧', 'INVENTORY', 'M10-9', 'MIN_STOCK',
   '按策略生成 V5.3 补货任务，仍不自动执行', 'admin'),
  (600008, 'ORDER_MERGE', '订单合并规则', 'WAVE', 'M10-11', 'SAME_CARRIER',
   '把写死的合并条件改为可配置，与波次模板同源', 'admin'),
  (600009, 'TASK_PRIORITY', '任务优先级规则', 'OUTBOUND', 'M10-15', 'URGENT_FIRST',
   '从人工设优先级升级为策略可配，仅给计算建议', 'admin'),
  (600010, 'PICK_PATH', '拣货路径优化', 'OUTBOUND', 'M4-11', 'SNAKE',
   '只给建议路径，人工可覆盖并记原因', 'admin'),
  (600011, 'BILLING_TIER', '阶梯计费', 'BILLING', 'M16-6', 'TIERED_PROGRESSIVE',
   '区间阶梯列转行，与 wms_billing_rule 共用', 'admin');

-- ---------- 8. 中文种子：策略规则（列转行，新增规则无需 DDL） ----------
INSERT IGNORE INTO wms_strategy_rule
  (id, strategy_code, scope_warehouse_id, scope_owner_id, rule_code, rule_name, priority,
   match_json, action_code, action_json, enabled, remark, create_by)
VALUES
  (600101, 'ALLOC_FIFO_FEFO', 0, 0, 'DEFAULT-FEFO', '默认近效期先出(FEFO)', 100,
   NULL, 'FEFO', '{"order":"expiry_asc"}', 1, '与 V1.0~V5.4 默认 FEFO 语义一致', 'admin'),
  (600102, 'ALLOC_FIFO_FEFO', 0, 0, 'ALT-FIFO', '备选先进先出(FIFO)', 200,
   NULL, 'FIFO', '{"order":"id_asc"}', 0, '切换时只改启用位或动作编码，零 DDL', 'admin'),
  (600103, 'PICK_STRATEGY', 0, 0, 'PICK-FEFO', '拣货默认近效期优先', 100,
   NULL, 'FEFO', NULL, 1, '示范口径：近效期批次优先拣货', 'admin'),
  (600104, 'WAVE_STRATEGY', 1001, 0, 'WAVE-CARRIER', '按承运商合并波次', 100,
   NULL, 'BY_CARRIER', '{"maxOrders":20}', 1, '合并 V5.3 TPL-NORMAL 模板口径', 'admin'),
  (600105, 'WAVE_STRATEGY', 0, 0, 'WAVE-ORDER', '按订单顺序波次', 200,
   NULL, 'BY_ORDER', '{"maxOrders":50}', 1, '合并 V5.3 TPL-ALL 模板口径', 'admin'),
  (600106, 'ORDER_SPLIT', 0, 0, 'SPLIT-AVAILABLE', '按可用量拆单', 100,
   NULL, 'AVAILABLE', NULL, 1, '可用量不足时按可用量拆分子单', 'admin'),
  (600107, 'ORDER_SPLIT', 0, 0, 'SPLIT-EXPIRY', '按效期拆单', 200,
   NULL, 'EXPIRY', NULL, 1, '不同效期批次分拆子单', 'admin'),
  (600108, 'ORDER_SPLIT', 0, 0, 'SPLIT-CARRIER', '按承运商拆单', 300,
   NULL, 'CARRIER', NULL, 1, '不同承运商分拆子单', 'admin'),
  (600109, 'CARRIER_SELECT', 0, 0, 'CARRIER-COST', '成本优先选承运商', 100,
   NULL, 'LOWEST_COST', NULL, 1, '按阶梯/计费规则取最低成本承运商', 'admin'),
  (600110, 'CARRIER_SELECT', 0, 0, 'CARRIER-FAST', '时效优先选承运商', 200,
   NULL, 'FASTEST', NULL, 1, 'EXPRESS/SAME_DAY 优先', 'admin'),
  (600111, 'LOCATION_ASSIGN', 0, 0, 'LOC-ABC-TEMP', 'ABC分区与温层隔离', 100,
   NULL, 'ABC_ZONE', '{"abcZone":"A","tempZone":"NORMAL"}', 1, '温层必须一致，否则拒绝分配', 'admin'),
  (600112, 'REPLENISH_RULE', 0, 0, 'REPL-MIN', '低于最小库存生成补货任务', 100,
   NULL, 'MIN_STOCK', '{"minQty":10}', 1, '仅生成 V5.3 补货任务，不自动执行', 'admin'),
  (600113, 'ORDER_MERGE', 0, 0, 'MERGE-CARRIER', '同承运商同仓合并', 100,
   NULL, 'SAME_CARRIER', '{"maxOrders":20}', 1, '可配置合并条件，替代写死判断', 'admin'),
  (600114, 'TASK_PRIORITY', 0, 0, 'PRIO-URGENT', '加急订单优先', 100,
   NULL, 'URGENT_FIRST', '{"urgentThreshold":80}', 1, '按订单金额/时效计算建议优先级', 'admin'),
  (600115, 'PICK_PATH', 0, 0, 'PATH-SNAKE', 'S 形拣货路径建议', 100,
   NULL, 'SNAKE', NULL, 1, '只给建议路径，人工覆盖必须记原因', 'admin'),
  (600116, 'BILLING_TIER', 0, 0, 'TIER-STEP', '按量阶梯累进计费', 100,
   NULL, 'TIERED_PROGRESSIVE', NULL, 1, '区间阶梯列转行，与 wms_billing_rule 共用', 'admin');

-- ---------- 9. 中文种子：计费规则行 + 阶梯区间（演示口径，外键自洽） ----------
INSERT IGNORE INTO wms_billing_rule
  (id, owner_id, fee_type, fee_name, unit_price, calc_mode, status, create_by)
VALUES
  (601001, 0, 'TIER_STORAGE', '阶梯仓储费(件·天)', 0.1000, 'QTY_DAY', 1, 'admin');

INSERT IGNORE INTO wms_billing_tier
  (id, rule_id, owner_id, fee_type, min_qty, max_qty, unit_price, calc_mode, remark, create_by)
VALUES
  (601101, 601001, 0, 'TIER_STORAGE', 0.000, 100.000, 0.1000, 'TIERED_PROGRESSIVE', '[0,100) 首档单价', 'admin'),
  (601102, 601001, 0, 'TIER_STORAGE', 100.000, 500.000, 0.0800, 'TIERED_PROGRESSIVE', '[100,500) 第二档单价', 'admin'),
  (601103, 601001, 0, 'TIER_STORAGE', 500.000, NULL, 0.0600, 'TIERED_PROGRESSIVE', '[500,+∞) 第三档单价', 'admin');

-- ---------- 10. 中文种子：订单拆分与路径建议示范单（不写库存数量） ----------
INSERT IGNORE INTO wms_order_split_record
  (id, split_no, source_order_no, source_order_id, warehouse_id, owner_id, split_mode,
   strategy_code, rule_code, child_order_no, child_qty, carrier, reason, request_id, create_by)
VALUES
  (602001, 'V60-SEED-SPLIT', 'OUT-SEED-V60', 0, 1001, 1001, 'AVAILABLE',
   'ORDER_SPLIT', 'SPLIT-AVAILABLE', 'OUT-SEED-V60-A', 5, 'CAR-20260001',
   '示范：按可用量拆分', 'seed-v60-split-1', 'admin');

INSERT IGNORE INTO wms_pick_path_advice
  (id, advice_no, order_no, warehouse_id, strategy_code, rule_code, suggested_path,
   location_ids, distance_m, status, request_id, create_by)
VALUES
  (603001, 'V60-SEED-PATH', 'OUT-SEED-V60', 1001, 'PICK_PATH', 'PATH-SNAKE',
   'A-01-01 > A-01-02 > A-02-02', '1001,1002,1003', 42.50, 'SUGGESTED', 'seed-v60-path-1', 'admin');

-- ---------- 11. 权限点与菜单（sys_menu 501101~501103，授 role 2/3/4） ----------
INSERT IGNORE INTO sys_menu (id, parent_id, name, path, component, perms, type, sort, status, deleted) VALUES
  (501101, 0, 'V6.0 策略配置', '/v60/strategy', 'v60/Strategy', 'wms:v6:strategy', 1, 1101, 1, 0),
  (501102, 0, 'V6.0 决策留痕', '/v60/decision', 'v60/Decision', 'wms:v6:decision', 1, 1102, 1, 0),
  (501103, 0, 'V6.0 阶梯计费', '/v60/billing', 'v60/Billing', 'wms:v6:billing', 1, 1103, 1, 0);

INSERT IGNORE INTO sys_role_menu (role_id, menu_id) VALUES
  (2, 501101), (2, 501102), (2, 501103),
  (3, 501101), (3, 501102), (3, 501103),
  (4, 501101), (4, 501102), (4, 501103);
