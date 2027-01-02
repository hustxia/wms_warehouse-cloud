-- WMS V7.1：库存健康度与补货建议（主库 wms_warehouse）
--   wms_inventory_health_snapshot 库存健康度快照（按日 + 仓库×SKU 幂等重算：呆滞天数/临期占比/周转天数/账实差异/评分/等级）
--   wms_replenish_advice          补货建议（安全库存缺口 + 健康度评分驱动，NEW/CONFIRMED/REJECTED 状态机）
--   权限点：sys_menu 730021~730023（wms:v7.1:health / wms:v7.1:replenish / wms:v7.1:board）授予 role 2/3/4
-- 由 scripts/db-migrate.sh 按文件名顺序执行（默认库 wms_warehouse），成功后在 schema_version 记账；可重复跑。
-- 铁律：只 CREATE TABLE IF NOT EXISTS / INSERT IGNORE；本文件不写任何库存数量。
-- 口径：健康度只读 wms_inventory.wms_inventory、wms_inventory.wms_inventory_txn 与 V6.1 wms_reconcile_diff；
--       补货建议确认只生成 wms_replenish_task（不自动执行补货、不改库存数量）。

CREATE TABLE IF NOT EXISTS schema_version (
  version VARCHAR(64) NOT NULL, description VARCHAR(200) NOT NULL,
  applied_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, PRIMARY KEY (version)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='数据库迁移版本记录';

-- ---------- 1. 库存健康度快照（同日同仓同SKU 唯一，重算覆盖旧值不留重复行） ----------
CREATE TABLE IF NOT EXISTS wms_inventory_health_snapshot (
  id BIGINT NOT NULL COMMENT '健康度快照ID',
  snapshot_date DATE NOT NULL COMMENT '快照日期(统计日)',
  warehouse_id BIGINT NOT NULL COMMENT '仓库ID',
  owner_id BIGINT NOT NULL DEFAULT 0 COMMENT '主导货主ID(同仓同SKU可用量最大者,0=无归属)',
  sku_id BIGINT NOT NULL COMMENT 'SKU ID',
  on_hand DECIMAL(14,3) NOT NULL DEFAULT 0.000 COMMENT '在库量合计',
  available DECIMAL(14,3) NOT NULL DEFAULT 0.000 COMMENT '可用量合计(=在库-已分配-锁定)',
  out_qty DECIMAL(14,3) NOT NULL DEFAULT 0.000 COMMENT '近N天出库量(取负向出库流水)',
  avg_daily_out DECIMAL(14,3) NOT NULL DEFAULT 0.000 COMMENT '日均出库量(=近N天出库量/N)',
  slow_moving_days INT NOT NULL DEFAULT 0 COMMENT '呆滞天数(最早入库日距快照日)',
  near_expiry_ratio DECIMAL(8,2) NOT NULL DEFAULT 0.00 COMMENT '临期占比%(30天内到期在库量/在库量)',
  turnover_days DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT '周转天数(=可用量/日均出库量,无出库记9999)',
  reconcile_diff DECIMAL(14,3) NOT NULL DEFAULT 0.000 COMMENT '账实差异(V6.1 未闭环差异 SUM(ABS(avail_diff)))',
  score INT NOT NULL DEFAULT 100 COMMENT '健康度评分0-100',
  grade VARCHAR(16) NOT NULL DEFAULT 'HEALTHY' COMMENT '等级:HEALTHY/WATCH/RISK',
  caliber VARCHAR(1024) NOT NULL COMMENT '评分口径快照(与接口 caliber 同文案)',
  request_id VARCHAR(64) DEFAULT NULL COMMENT '幂等键',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  create_by VARCHAR(64) DEFAULT NULL COMMENT '创建人',
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  update_by VARCHAR(64) DEFAULT NULL COMMENT '更新人',
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  deleted TINYINT NOT NULL DEFAULT 0 COMMENT '逻辑删除:0正常 1删除',
  PRIMARY KEY (id),
  UNIQUE KEY uk_health_snapshot_day (snapshot_date, warehouse_id, sku_id),
  KEY idx_health_snapshot_query (snapshot_date, grade, warehouse_id),
  KEY idx_health_snapshot_request (request_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='V7.1 库存健康度快照(按日重算覆盖,只读库存口径)';

-- ---------- 2. 补货建议（同仓同SKU同日唯一，重复生成幂等） ----------
CREATE TABLE IF NOT EXISTS wms_replenish_advice (
  id BIGINT NOT NULL COMMENT '补货建议ID',
  advice_no VARCHAR(64) NOT NULL COMMENT '补货建议号',
  advice_date DATE NOT NULL COMMENT '建议日期(日幂等粒度)',
  warehouse_id BIGINT NOT NULL COMMENT '仓库ID',
  owner_id BIGINT NOT NULL COMMENT '货主ID(确认时生成补货任务的货主)',
  sku_id BIGINT NOT NULL COMMENT 'SKU ID',
  available_qty DECIMAL(14,3) NOT NULL DEFAULT 0.000 COMMENT '生成时仓库可用量(业务只读,后端只回显不接收改写)',
  safety_stock DECIMAL(14,3) NOT NULL DEFAULT 0.000 COMMENT '安全库存(=日均出库量×安全天数,业务只读)',
  suggest_qty DECIMAL(14,3) NOT NULL DEFAULT 0.000 COMMENT '建议补货量(=安全库存-可用量,>0,业务只读)',
  source VARCHAR(16) NOT NULL DEFAULT 'SHORTAGE' COMMENT '来源:SCORE(健康度评分驱动)/SHORTAGE(安全库存缺口)',
  status VARCHAR(16) NOT NULL DEFAULT 'NEW' COMMENT '状态:NEW/CONFIRMED/REJECTED',
  confirm_by VARCHAR(64) DEFAULT NULL COMMENT '确认/驳回人',
  confirm_at DATETIME DEFAULT NULL COMMENT '确认/驳回时间',
  reject_reason VARCHAR(255) DEFAULT NULL COMMENT '驳回原因(驳回必填)',
  task_id BIGINT DEFAULT NULL COMMENT '确认后生成的补货任务ID(wms_replenish_task.id)',
  task_no VARCHAR(64) DEFAULT NULL COMMENT '确认后生成的补货任务号',
  caliber VARCHAR(512) DEFAULT NULL COMMENT '生成口径说明',
  request_id VARCHAR(64) DEFAULT NULL COMMENT '幂等键',
  remark VARCHAR(255) DEFAULT NULL COMMENT '备注',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  create_by VARCHAR(64) DEFAULT NULL COMMENT '创建人',
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  update_by VARCHAR(64) DEFAULT NULL COMMENT '更新人',
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  deleted TINYINT NOT NULL DEFAULT 0 COMMENT '逻辑删除:0正常 1删除',
  PRIMARY KEY (id),
  UNIQUE KEY uk_replenish_advice_day (advice_date, warehouse_id, sku_id),
  UNIQUE KEY uk_replenish_advice_no (advice_no),
  KEY idx_replenish_advice_status (status, source, warehouse_id, sku_id),
  KEY idx_replenish_advice_request (request_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='V7.1 补货建议(安全库存缺口,确认只生成补货任务不改库存)';

-- ---------- 3. 中文种子（示范口径，9999 为示范虚拟维度；不写任何库存数量） ----------
INSERT IGNORE INTO wms_inventory_health_snapshot
  (id, snapshot_date, warehouse_id, owner_id, sku_id, on_hand, available, out_qty, avg_daily_out,
   slow_moving_days, near_expiry_ratio, turnover_days, reconcile_diff, score, grade, caliber,
   request_id, create_by)
VALUES
  (730001, '2026-12-31', 9999, 9999, 9999, 0.000, 0.000, 0.000, 0.000,
   0, 0.00, 9999.00, 0.000, 100, 'HEALTHY',
   'score=100-呆滞扣分-临期扣分-周转扣分-账实扣分；示范：无库存无出库无差异，满分健康（口径同 /wms_inventory/v71/health/calc 的 caliber）',
   'seed-v71-health', 'admin');

INSERT IGNORE INTO wms_replenish_advice
  (id, advice_no, advice_date, warehouse_id, owner_id, sku_id, available_qty, safety_stock, suggest_qty,
   source, status, caliber, request_id, remark, create_by)
VALUES
  (730011, 'V71-SEED-ADVICE-001', '2026-12-31', 9999, 9999, 9999, 0.000, 0.000, 0.000,
   'SHORTAGE', 'NEW',
   '安全库存=日均出库量×7天；建议量=max(0,安全库存-仓库可用量)；同仓同SKU同日只一条（示范：缺口为 0 的边界样例）',
   'seed-v71-advice', '示范：补货建议待确认（确认只生成 wms_replenish_task，不执行补货、不改库存）', 'admin');

-- ---------- 4. 权限点与菜单（sys_menu 730021~730023，授 role 2/3/4） ----------
INSERT IGNORE INTO sys_menu (id, parent_id, name, path, component, perms, type, sort, status, deleted) VALUES
  (730021, 0, 'V7.1 库存健康度', '/v71/health', 'v71_inventory/health', 'wms:v7.1:health', 1, 7101, 1, 0),
  (730022, 0, 'V7.1 补货建议', '/v71/advice', 'v71_inventory/advice', 'wms:v7.1:replenish', 1, 7102, 1, 0),
  (730023, 0, 'V7.1 健康看板', '/v71/health-board', 'v71_inventory/board', 'wms:v7.1:board', 1, 7103, 1, 0);

INSERT IGNORE INTO sys_role_menu (role_id, menu_id) VALUES
  (2, 730021), (2, 730022), (2, 730023),
  (3, 730021), (3, 730022), (3, 730023),
  (4, 730021), (4, 730022), (4, 730023);

-- ---------- 5. schema_version 幂等记账（db-migrate.sh 亦会记账，INSERT IGNORE 保证重复跑 0 变更） ----------
INSERT IGNORE INTO schema_version (version, description)
VALUES ('V7.1__inventory_health_replenish', 'SQL 迁移：V7.1 库存健康度与补货建议（2 主库表 + 中文种子 + 菜单 730021~730023）');
