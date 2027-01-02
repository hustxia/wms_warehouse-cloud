-- ============================================================
-- V8.2 盘点差异审核闭环
-- 目标：清单 7-9 从「差异直接落调整单」升级为「差异 → 原因码 → 审批 → 调整」闭环。
-- 内容：
--   主库 3 表：wms_stocktake_diff_reason（原因码字典，列转行配置，加原因码零 DDL）
--              wms_stocktake_diff（差异审核行，approval_status 由 sys_flow_def 驱动）
--              wms_stocktake_adjust（盘点调整单：审核通过后才生成）
--   审批流程：sys_flow_def 500082 flow_code=wms_stocktake_diff
-- 由 scripts/db-migrate.sh 执行（默认库 wms_warehouse）；可重复跑。
-- 铁律：本文件不含任何库存数量写（无 INSERT/UPDATE wms_inventory.qty_*）；
--       库存变动只经 InventoryCoreService，且只在「审核通过」后由服务层发起。
-- ============================================================

-- ---------- 1. 差异原因码字典（列转行：新增原因码 = 插一行，不改表结构） ----------
CREATE TABLE IF NOT EXISTS wms_stocktake_diff_reason (
  id             BIGINT       NOT NULL                COMMENT '原因码ID',
  reason_code    VARCHAR(32)  NOT NULL                COMMENT '原因码（业务键，大写+下划线）',
  reason_name    VARCHAR(64)  NOT NULL                COMMENT '原因名称',
  diff_direction VARCHAR(8)   NOT NULL DEFAULT 'BOTH' COMMENT '适用方向：PROFIT 仅盘盈 / LOSS 仅盘亏 / BOTH 通用',
  category       VARCHAR(32)           DEFAULT NULL   COMMENT '分类：作业/系统/外部/管理',
  sort_no        INT          NOT NULL DEFAULT 100    COMMENT '排序号（小的在前）',
  enabled        TINYINT      NOT NULL DEFAULT 1      COMMENT '1 启用 / 0 停用（停用不影响历史差异行）',
  remark         VARCHAR(255)          DEFAULT NULL   COMMENT '备注',
  `create_time`  DATETIME              DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `update_time`  DATETIME              DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  `create_by`    BIGINT                DEFAULT NULL   COMMENT '创建人',
  `update_by`    BIGINT                DEFAULT NULL   COMMENT '更新人',
  `deleted`      TINYINT      NOT NULL DEFAULT 0      COMMENT '逻辑删除',
  PRIMARY KEY (id),
  UNIQUE KEY uk_v82_reason_code (reason_code, deleted),
  KEY idx_v82_reason_enabled (enabled)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='盘点差异原因码字典(V8.2)';

-- ---------- 2. 差异审核行（一行 = 某盘点明细的差异；账面/实盘/差异数量前后端只读） ----------
CREATE TABLE IF NOT EXISTS wms_stocktake_diff (
  id              BIGINT        NOT NULL                COMMENT '差异行ID',
  stocktake_id    BIGINT        NOT NULL                COMMENT '盘点单ID',
  stocktake_no    VARCHAR(64)   NOT NULL                COMMENT '盘点单号（冗余，便于报表与流水追溯）',
  item_id         BIGINT        NOT NULL                COMMENT '盘点明细ID（wms_inventory.wms_stocktake_item.id）',
  inventory_id    BIGINT        NOT NULL                COMMENT '库存ID',
  warehouse_id    BIGINT        NOT NULL                COMMENT '仓库ID',
  owner_id        BIGINT                 DEFAULT NULL   COMMENT '货主ID',
  sku_id          BIGINT        NOT NULL                COMMENT 'SKU ID',
  location_id     BIGINT        NOT NULL                COMMENT '库位ID',
  batch_no        VARCHAR(64)   NOT NULL DEFAULT ''     COMMENT '批次号',
  system_qty      DECIMAL(14,3) NOT NULL                COMMENT '账面量（快照，只读）',
  counted_qty     DECIMAL(14,3) NOT NULL                COMMENT '实盘量（快照，只读）',
  diff_qty        DECIMAL(14,3) GENERATED ALWAYS AS (counted_qty - system_qty) STORED COMMENT '差异量 = 实盘-账面（生成列，任何代码不可写）',
  reason_code     VARCHAR(32)            DEFAULT NULL   COMMENT '差异原因码（取自 wms_stocktake_diff_reason）',
  reason_remark   VARCHAR(255)           DEFAULT NULL   COMMENT '原因说明',
  diff_status     VARCHAR(16)   NOT NULL DEFAULT 'NEW'
                  COMMENT '业务状态：NEW/REASONED/SUBMITTED/APPROVED/ADJUSTING/ADJUSTED/REJECTED/VOID',
  approval_status VARCHAR(8)    NOT NULL DEFAULT '0'
                  COMMENT '审批状态（sys_flow_def 驱动）：0草稿/1待审/2通过/3驳回',
  adjust_id       BIGINT                 DEFAULT NULL   COMMENT '盘点调整单ID（审核通过后回填）',
  adjust_no       VARCHAR(64)            DEFAULT NULL   COMMENT '盘点调整单号（库存流水 ref_no）',
  submit_by       VARCHAR(64)            DEFAULT NULL   COMMENT '提交审核人',
  submit_at       DATETIME               DEFAULT NULL   COMMENT '提交审核时间',
  audit_by        VARCHAR(64)            DEFAULT NULL   COMMENT '审核人',
  audit_at        DATETIME               DEFAULT NULL   COMMENT '审核时间',
  reject_reason   VARCHAR(255)           DEFAULT NULL   COMMENT '驳回原因（驳回必填）',
  request_id      VARCHAR(64)            DEFAULT NULL   COMMENT '最近一次写操作的幂等键',
  caliber         VARCHAR(512)           DEFAULT NULL   COMMENT '口径说明',
  `create_time`   DATETIME               DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `update_time`   DATETIME               DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  `create_by`     BIGINT                 DEFAULT NULL   COMMENT '创建人',
  `update_by`     BIGINT                 DEFAULT NULL   COMMENT '更新人',
  `deleted`       TINYINT       NOT NULL DEFAULT 0      COMMENT '逻辑删除',
  PRIMARY KEY (id),
  UNIQUE KEY uk_v82_diff_item (stocktake_id, item_id, deleted),
  KEY idx_v82_diff_order (stocktake_id, diff_status),
  KEY idx_v82_diff_approval (approval_status),
  KEY idx_v82_diff_wh (warehouse_id, sku_id),
  KEY idx_v82_diff_reason (reason_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='盘点差异审核行(V8.2)';

-- ---------- 3. 盘点调整单（只在审核通过后生成；库存流水 ref_no = adjust_no） ----------
CREATE TABLE IF NOT EXISTS wms_stocktake_adjust (
  id            BIGINT        NOT NULL                COMMENT '调整单ID',
  adjust_no     VARCHAR(64)   NOT NULL                COMMENT '调整单号 STAyyyymmddHHmmssxxx（库存流水 ref_no）',
  stocktake_id  BIGINT        NOT NULL                COMMENT '盘点单ID',
  stocktake_no  VARCHAR(64)   NOT NULL                COMMENT '盘点单号',
  warehouse_id  BIGINT        NOT NULL                COMMENT '仓库ID',
  diff_count    INT           NOT NULL DEFAULT 0      COMMENT '纳入调整的差异行数',
  profit_qty    DECIMAL(14,3) NOT NULL DEFAULT 0      COMMENT '盘盈合计',
  loss_qty      DECIMAL(14,3) NOT NULL DEFAULT 0      COMMENT '盘亏合计',
  net_qty       DECIMAL(14,3) NOT NULL DEFAULT 0      COMMENT '净差异（盘盈-盘亏）',
  rejected_qty  DECIMAL(14,3) NOT NULL DEFAULT 0      COMMENT '本次未纳入的已驳回差异合计（绝对值）',
  status        VARCHAR(16)   NOT NULL DEFAULT 'EXECUTED'
                COMMENT '状态：EXECUTED（生成即执行，审批已在差异行完成）',
  remark        VARCHAR(255)           DEFAULT NULL   COMMENT '备注',
  executed_at   DATETIME               DEFAULT NULL   COMMENT '执行时间',
  request_id    VARCHAR(64)            DEFAULT NULL   COMMENT '幂等键',
  `create_time` DATETIME               DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `update_time` DATETIME               DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  `create_by`   BIGINT                 DEFAULT NULL   COMMENT '创建人',
  `update_by`   BIGINT                 DEFAULT NULL   COMMENT '更新人',
  `deleted`     TINYINT       NOT NULL DEFAULT 0      COMMENT '逻辑删除',
  PRIMARY KEY (id),
  UNIQUE KEY uk_v82_adjust_no (adjust_no, deleted),
  KEY idx_v82_adjust_order (stocktake_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='盘点调整单(V8.2)';

-- ---------- 4. 原因码种子（新增原因码只需再 INSERT 一行，零 DDL） ----------
INSERT IGNORE INTO wms_stocktake_diff_reason
  (id, reason_code, reason_name, diff_direction, category, sort_no, enabled, remark)
VALUES
  (580001, 'PICK_MISS',      '拣货漏记/多发',     'LOSS',   '作业', 10, 1, '出库拣货未及时过账导致账面偏高'),
  (580002, 'PUTAWAY_MISS',   '上架漏记',           'PROFIT', '作业', 20, 1, '收货上架未过账导致账面偏低'),
  (580003, 'MIS_PLACEMENT',  '错放库位',           'BOTH',   '作业', 30, 1, 'SKU 放错库位，同单内可能同时出现盘盈与盘亏'),
  (580004, 'DAMAGE_SCRAP',   '破损报废未登记',     'LOSS',   '作业', 40, 1, '实物已报废但未走报废单'),
  (580005, 'RECEIPT_QTY_ERR','收货数量录入错误',   'BOTH',   '作业', 50, 1, '收货环节数量录错'),
  (580006, 'SYSTEM_SYNC',    '系统同步延迟/重复过账', 'BOTH', '系统', 60, 1, '跨系统同步异常，需核对流水'),
  (580007, 'UNIT_CONVERT',   '单位换算错误',       'BOTH',   '系统', 70, 1, '箱/件换算系数配错'),
  (580008, 'THEFT_LOSS',     '丢失/被盗',         'LOSS',   '管理', 80, 1, '需配合安防核查'),
  (580009, 'SUPPLIER_SHORT', '供应商短装',         'LOSS',   '外部', 90, 1, '到货即短装，向供应商索赔'),
  (580010, 'COUNT_ERR',      '盘点录入错误',       'BOTH',   '作业', 100, 1, '复盘点确认后使用');

-- ---------- 5. 审批流程定义：盘点差异审核（盘点专用 flow_code） ----------
-- 状态语义沿用 V3.2/V5.2：approval_status '0'草稿 → submit '1'待审 → approve '2'通过 / reject '3'驳回
-- table_name/status_col 必须是主库真实表与列（BuiltinFlowService 直接 UPDATE 该列，且做白名单正则校验）
INSERT INTO sys_flow_def (id, flow_code, flow_name, table_name, status_col, nodes, enabled, remark)
SELECT 500082, 'wms_stocktake_diff', '盘点差异审核', 'wms_stocktake_diff', 'approval_status',
  '[{"from":"0","to":"1","name":"提交差异审核"},{"from":"1","to":"2","rejectTo":"3","roleCode":"warehouse_manager","name":"仓储主管审核"}]',
  1, 'V8.2：盘点差异必须审核通过才生成调整单并变动库存；停用后提交审核必须报错'
WHERE NOT EXISTS (SELECT 1 FROM sys_flow_def WHERE flow_code = 'wms_stocktake_diff');

-- ---------- 6. 菜单与权限点（统一接入，菜单不带版本前缀） ----------
INSERT IGNORE INTO sys_menu (id, parent_id, name, path, component, perms, type, sort, status, deleted) VALUES
  (820101, 0, '盘点差异审核', '/v82/stocktake-diff', 'v82_stocktake/diff', 'wms:v8.2:diff', 1, 8201, 1, 0),
  (820102, 0, '差异原因码配置', '/v82/stocktake-reason', 'v82_stocktake/reason', 'wms:v8.2:reason', 1, 8202, 1, 0);

INSERT IGNORE INTO sys_role_menu (role_id, menu_id)
SELECT r.id, m.id FROM sys_role r, sys_menu m
WHERE r.deleted = 0 AND m.id IN (820101, 820102);
