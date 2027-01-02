-- WMS V8.0：维度收口（多组织 / 包装单位换算 / 序列号规则与分配）
--   1) wms_org 补列（org_type / is_default / remark）+ 新增用户组织权限表 sys_user_org
--   2) 新增 wms_sku_pack_conv（SKU × 单位 → 基本单位系数，列转行、加规则零 DDL）
--   3) 新增 wms_sn_rule（序列号规则：前缀 / 位数 / 校验位 / 流水位）
--   4) 单据表补 org_id 列（可空，NULL = 默认组织 wms_org.is_default = 1 那一行）
--   5) 种子：组织 / 换算行 / SN 规则 / 用户组织授权 / 3 个权限点
-- 由 scripts/db-migrate.sh 按文件名顺序执行（默认库 wms_warehouse）；可重复跑，重跑 0 变更。
-- 铁律：只 CREATE TABLE IF NOT EXISTS / ADD COLUMN（information_schema + PREPARE）/ INSERT IGNORE；
--       本脚本不含任何库存数量写，业务库存变化仍只经 InventoryCoreService。
--       SN 生成的唯一台账仍是 wms_sn_registry（V4.0 建表），本版不另建 SN 台账。

-- ---------- 1. wms_org：全量建表（V4.0 已建则为空操作）+ 幂等补 3 列 ----------
CREATE TABLE IF NOT EXISTS wms_org (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '组织ID',
  org_code VARCHAR(32) NOT NULL COMMENT '组织编码',
  org_name VARCHAR(128) NOT NULL COMMENT '组织名称',
  parent_id BIGINT NOT NULL DEFAULT 0 COMMENT '上级组织ID(0为根;V8.0 单层,恒为 0)',
  org_type VARCHAR(16) NOT NULL DEFAULT 'OPERATION' COMMENT '组织类型:HEADQUARTER总部/OPERATION运营中心',
  is_default TINYINT NOT NULL DEFAULT 0 COMMENT '是否默认组织:1是(单据 org_id 为空时的归属)',
  status TINYINT NOT NULL DEFAULT 1 COMMENT '状态:1启用/0停用',
  remark VARCHAR(255) DEFAULT NULL COMMENT '备注',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_org_code (org_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='运营方组织';

SET @stmt = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE wms_org ADD COLUMN org_type VARCHAR(16) NOT NULL DEFAULT ''OPERATION'' COMMENT ''组织类型:HEADQUARTER总部/OPERATION运营中心''',
  'SELECT 1')
  FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'wms_org' AND COLUMN_NAME = 'org_type');
PREPARE s1 FROM @stmt; EXECUTE s1; DEALLOCATE PREPARE s1;

SET @stmt = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE wms_org ADD COLUMN is_default TINYINT NOT NULL DEFAULT 0 COMMENT ''是否默认组织:1是(单据 org_id 为空时的归属)''',
  'SELECT 1')
  FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'wms_org' AND COLUMN_NAME = 'is_default');
PREPARE s2 FROM @stmt; EXECUTE s2; DEALLOCATE PREPARE s2;

SET @stmt = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE wms_org ADD COLUMN remark VARCHAR(255) DEFAULT NULL COMMENT ''备注''',
  'SELECT 1')
  FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'wms_org' AND COLUMN_NAME = 'remark');
PREPARE s3 FROM @stmt; EXECUTE s3; DEALLOCATE PREPARE s3;

-- ---------- 2. 用户组织数据权限（一个用户可授权多个组织；无授权行 = 无组织可见，fail-closed） ----------
CREATE TABLE IF NOT EXISTS sys_user_org (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
  user_id BIGINT NOT NULL COMMENT '系统用户ID(sys_user.id)',
  org_id BIGINT NOT NULL COMMENT '组织ID(wms_org.id)',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_user_org (user_id, org_id),
  KEY idx_suo_org (org_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户组织数据权限(V8.0 M2-12)';

-- ---------- 3. SKU 包装单位换算（列转行：一行 = 一个 SKU 的一个包装单位系数，加规则零 DDL） ----------
CREATE TABLE IF NOT EXISTS wms_sku_pack_conv (
  id BIGINT NOT NULL COMMENT '换算行ID',
  sku_id BIGINT NOT NULL DEFAULT 0 COMMENT 'SKU ID(0=全 SKU 通用系数,兜底用)',
  unit_id BIGINT NOT NULL COMMENT '包装单位ID(wms_pack_unit.id)',
  unit_code VARCHAR(64) NOT NULL COMMENT '单位编码(快照,便于流水反查)',
  unit_name VARCHAR(64) NOT NULL COMMENT '单位名称(快照)',
  base_unit VARCHAR(32) NOT NULL DEFAULT '件' COMMENT '基本单位(快照)',
  conv_rate DECIMAL(18,6) NOT NULL COMMENT '换算系数:1 包装单位 = conv_rate 基本单位',
  status TINYINT NOT NULL DEFAULT 1 COMMENT '状态:1启用/0停用',
  remark VARCHAR(255) DEFAULT NULL COMMENT '备注',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_spc_sku_unit (sku_id, unit_id),
  KEY idx_spc_sku (sku_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='SKU 包装单位换算(V8.0 M1-11)';

-- ---------- 4. 序列号规则（前缀 / 位数 / 校验位 / 流水位；生成结果仍写 wms_sn_registry） ----------
CREATE TABLE IF NOT EXISTS wms_sn_rule (
  id BIGINT NOT NULL COMMENT '规则ID',
  rule_code VARCHAR(64) NOT NULL COMMENT '规则编码',
  rule_name VARCHAR(128) NOT NULL COMMENT '规则名称',
  sku_id BIGINT NOT NULL DEFAULT 0 COMMENT 'SKU ID(0=全 SKU 通用兜底)',
  prefix VARCHAR(16) NOT NULL DEFAULT 'SN' COMMENT '前缀(大写字母数字,可空串)',
  date_part VARCHAR(16) NOT NULL DEFAULT 'NONE' COMMENT '日期段:NONE/YYMMDD/YYYYMMDD/YYMM',
  seq_width TINYINT NOT NULL DEFAULT 6 COMMENT '流水位(左补 0 位宽,4~12)',
  total_len TINYINT NOT NULL DEFAULT 0 COMMENT 'SN 总位数(0=不校验;>0 时生成必须等长)',
  check_digit TINYINT NOT NULL DEFAULT 0 COMMENT '是否追加校验位:1 追加 MOD10 校验位/0 不追加',
  seq_next BIGINT NOT NULL DEFAULT 1 COMMENT '下一个流水号(生成时原子递增)',
  status TINYINT NOT NULL DEFAULT 1 COMMENT '状态:1启用/0停用',
  remark VARCHAR(255) DEFAULT NULL COMMENT '备注',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_snr_code (rule_code),
  KEY idx_snr_sku (sku_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='序列号生成规则(V8.0 M1-13)';

-- ---------- 5. 单据表补 org_id（可空，NULL = 默认组织；不动已有列语义） ----------
SET @stmt = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE wms_inbound_order ADD COLUMN org_id BIGINT DEFAULT NULL COMMENT ''组织ID(V8.0,可空;NULL=默认组织)''',
  'SELECT 1')
  FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'wms_inbound_order' AND COLUMN_NAME = 'org_id');
PREPARE s4 FROM @stmt; EXECUTE s4; DEALLOCATE PREPARE s4;

SET @stmt = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE wms_outbound_order ADD COLUMN org_id BIGINT DEFAULT NULL COMMENT ''组织ID(V8.0,可空;NULL=默认组织)''',
  'SELECT 1')
  FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'wms_outbound_order' AND COLUMN_NAME = 'org_id');
PREPARE s5 FROM @stmt; EXECUTE s5; DEALLOCATE PREPARE s5;

-- ---------- 6. 种子：组织（V4.0 已有 700001 / 700002，此处补默认标记与第三个组织） ----------
INSERT IGNORE INTO wms_org (id, org_code, org_name, parent_id, org_type, is_default, status, remark) VALUES
  (840001, 'ORG-SH', '上海运营中心', 0, 'OPERATION', 0, 1, 'V8.0 演示组织：与总部/郑州并列，单层不做组织树');

UPDATE wms_org SET is_default = 1, org_type = 'HEADQUARTER' WHERE id = 700001 AND (is_default = 0 OR org_type <> 'HEADQUARTER');
UPDATE wms_org SET parent_id = 0 WHERE id IN (700001, 700002, 840001) AND parent_id <> 0;

-- ---------- 7. 种子：SKU 包装换算（sku 1：1 箱 = 12 件，用于「收 3 箱 → 流水 36」口径） ----------
INSERT IGNORE INTO wms_sku_pack_conv (id, sku_id, unit_id, unit_code, unit_name, base_unit, conv_rate, status, remark) VALUES
  (840101, 1, 600302, 'PU-BOX', '盒', '件', 10.000000, 1, 'sku1：1 盒 = 10 件（与单位级一致）'),
  (840102, 1, 600303, 'PU-CTN', '箱', '件', 12.000000, 1, 'sku1 专属：1 箱 = 12 件（覆盖单位级 120；3 箱 = 36 件）'),
  (840103, 1, 600304, 'PU-PLT', '托盘', '件', 144.000000, 1, 'sku1 专属：1 托 = 12 箱 = 144 件（覆盖单位级 1440）'),
  (840104, 2, 600303, 'PU-CTN', '箱', '件', 12.000000, 1, 'sku2：1 箱 = 12 件');

-- ---------- 8. 种子：序列号规则 ----------
INSERT IGNORE INTO wms_sn_rule (id, rule_code, rule_name, sku_id, prefix, date_part, seq_width, total_len, check_digit, seq_next, status, remark) VALUES
  (840201, 'SNR-DEFAULT', '通用序列号（SN+YYMMDD+6 位流水）', 0, 'SN', 'YYMMDD', 6, 0, 0, 1, 1, '无 SKU 专属规则时的兜底'),
  (840202, 'SNR-CHECK16', '带校验位序列号（SN+YYMMDD+7 位流水+MOD10 校验位）', 1, 'SN', 'YYMMDD', 7, 16, 1, 1, 1, 'sku1 专属：总长 16 位，末位 MOD10 校验');

-- ---------- 9. 种子：用户组织授权（只给已存在的用户授权，避免悬挂行；无授权行 = 无可见组织 fail-closed） ----------
INSERT IGNORE INTO sys_user_org (id, user_id, org_id)
SELECT 840301, u.id, 700001 FROM sys_user u WHERE u.username = 'admin' AND u.deleted = 0;

-- 演示「A 组织用户看不到 B 组织单据」时，按下面的样式给非超管用户授权（超管不受 org 限制）：
-- INSERT IGNORE INTO sys_user_org (user_id, org_id) SELECT u.id, 700002 FROM sys_user u WHERE u.username = 'op2';
-- INSERT IGNORE INTO sys_user_org (user_id, org_id) SELECT u.id, 840001 FROM sys_user u WHERE u.username = 'op3';

-- ---------- 10. 种子：V8.0 权限点（sys_menu 840801~840803；角色授予按现有角色动态给，不写死 role_id） ----------
INSERT IGNORE INTO sys_menu (id, parent_id, name, path, component, perms, type, sort, status, deleted) VALUES
  (840801, 0, '组织主数据', '/v80/org', 'v80_master/org', 'wms:v8:org', 1, 801, 1, 0),
  (840802, 0, '包装换算', '/v80/pack-conv', 'v80_master/pack-conv', 'wms:v8:pack', 1, 802, 1, 0),
  (840803, 0, '序列号规则', '/v80/sn-rule', 'v80_master/sn-rule', 'wms:v8:sn', 1, 803, 1, 0);

INSERT IGNORE INTO sys_role_menu (role_id, menu_id)
SELECT r.id, m.id FROM sys_role r, sys_menu m
WHERE r.deleted = 0 AND m.id IN (840801, 840802, 840803);
