-- WMS V5.2：质检深化与主数据基座
--   主数据 6 表（主库）：wms_supplier / wms_customer / wms_carrier / wms_pack_unit / wms_team / wms_staff
--   质检 6 表（主库）：wms_qc_sampling_rule / wms_qc_inspect_item / wms_qc_order / wms_qc_item / wms_qc_concession / wms_qc_exemption
--   质检免检留痕表：wms_qc_exempt_log
--   既有表加列（默认值 NORMAL，不动历史语义）：wms_location.temp_zone、wms_sku.temp_zone
--   审批流程：sys_flow_def 500003 wms_qc_concession（让步接收审批）
--   权限点：sys_menu 500601~500603（wms:v5:qc / wms:v5:md）授予 role 2/3/4
-- 由 scripts/db-migrate.sh 执行（默认库 wms_warehouse）；可重复跑。
-- 铁律：只 CREATE TABLE IF NOT EXISTS / ADD COLUMN（information_schema + PREPARE）；不含任何库存数量写——
--       质检冻结/解冻全部经 InventoryCoreService（LOCK/UNLOCK 流水），种子不制造冻结。

-- ---------- 1. 主数据：供应商 ----------
CREATE TABLE IF NOT EXISTS wms_supplier (
  id BIGINT NOT NULL COMMENT '供应商ID',
  supplier_code VARCHAR(64) NOT NULL COMMENT '供应商编码',
  supplier_name VARCHAR(128) NOT NULL COMMENT '供应商名称',
  contact VARCHAR(64) DEFAULT NULL COMMENT '联系人',
  phone VARCHAR(32) DEFAULT NULL COMMENT '联系电话',
  address VARCHAR(255) DEFAULT NULL COMMENT '地址',
  status TINYINT NOT NULL DEFAULT 1 COMMENT '状态:1启用/0停用',
  remark VARCHAR(255) DEFAULT NULL COMMENT '备注',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_supplier_code (supplier_code),
  KEY idx_supplier_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='供应商档案(V5.2 M1-6)';

-- ---------- 2. 主数据：客户 ----------
CREATE TABLE IF NOT EXISTS wms_customer (
  id BIGINT NOT NULL COMMENT '客户ID',
  customer_code VARCHAR(64) NOT NULL COMMENT '客户编码',
  customer_name VARCHAR(128) NOT NULL COMMENT '客户名称',
  contact VARCHAR(64) DEFAULT NULL COMMENT '联系人',
  phone VARCHAR(32) DEFAULT NULL COMMENT '联系电话',
  address VARCHAR(255) DEFAULT NULL COMMENT '地址',
  status TINYINT NOT NULL DEFAULT 1 COMMENT '状态:1启用/0停用',
  remark VARCHAR(255) DEFAULT NULL COMMENT '备注',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_customer_code (customer_code),
  KEY idx_customer_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='客户档案(V5.2 M1-7)';

-- ---------- 3. 主数据：承运商 ----------
CREATE TABLE IF NOT EXISTS wms_carrier (
  id BIGINT NOT NULL COMMENT '承运商ID',
  carrier_code VARCHAR(64) NOT NULL COMMENT '承运商编码',
  carrier_name VARCHAR(128) NOT NULL COMMENT '承运商名称',
  contact VARCHAR(64) DEFAULT NULL COMMENT '联系人',
  phone VARCHAR(32) DEFAULT NULL COMMENT '联系电话',
  service_level VARCHAR(32) DEFAULT NULL COMMENT '服务等级:STANDARD/EXPRESS/SAME_DAY',
  status TINYINT NOT NULL DEFAULT 1 COMMENT '状态:1启用/0停用',
  remark VARCHAR(255) DEFAULT NULL COMMENT '备注',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_carrier_code (carrier_code),
  KEY idx_carrier_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='承运商档案(V5.2 M1-8)';

-- ---------- 4. 主数据：包装单位与换算 ----------
CREATE TABLE IF NOT EXISTS wms_pack_unit (
  id BIGINT NOT NULL COMMENT '包装单位ID',
  unit_code VARCHAR(64) NOT NULL COMMENT '单位编码',
  unit_name VARCHAR(64) NOT NULL COMMENT '单位名称',
  base_unit VARCHAR(32) NOT NULL COMMENT '基本单位',
  conv_rate DECIMAL(18,4) NOT NULL DEFAULT 1.0000 COMMENT '换算率:1包装单位=conv_rate基本单位',
  status TINYINT NOT NULL DEFAULT 1 COMMENT '状态:1启用/0停用',
  remark VARCHAR(255) DEFAULT NULL COMMENT '备注',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_pack_unit_code (unit_code),
  KEY idx_pack_unit_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='包装单位与换算(V5.2 M1-11)';

-- ---------- 5. 主数据：班组 ----------
CREATE TABLE IF NOT EXISTS wms_team (
  id BIGINT NOT NULL COMMENT '班组ID',
  team_code VARCHAR(64) NOT NULL COMMENT '班组编码',
  team_name VARCHAR(64) NOT NULL COMMENT '班组名称',
  leader VARCHAR(64) DEFAULT NULL COMMENT '班组长',
  status TINYINT NOT NULL DEFAULT 1 COMMENT '状态:1启用/0停用',
  remark VARCHAR(255) DEFAULT NULL COMMENT '备注',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_team_code (team_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='作业班组(V5.2 M1-15)';

-- ---------- 6. 主数据：作业人员 ----------
CREATE TABLE IF NOT EXISTS wms_staff (
  id BIGINT NOT NULL COMMENT '人员ID',
  staff_no VARCHAR(64) NOT NULL COMMENT '工号',
  staff_name VARCHAR(64) NOT NULL COMMENT '姓名',
  team_id BIGINT DEFAULT NULL COMMENT '所属班组ID',
  phone VARCHAR(32) DEFAULT NULL COMMENT '电话',
  status TINYINT NOT NULL DEFAULT 1 COMMENT '状态:1在职/0离职',
  remark VARCHAR(255) DEFAULT NULL COMMENT '备注',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_staff_no (staff_no),
  KEY idx_staff_team (team_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='作业人员(V5.2 M1-15)';

-- ---------- 7. 质检：抽样规则（加规则零 DDL） ----------
CREATE TABLE IF NOT EXISTS wms_qc_sampling_rule (
  id BIGINT NOT NULL COMMENT '规则ID',
  rule_code VARCHAR(64) NOT NULL COMMENT '规则编码',
  rule_name VARCHAR(128) NOT NULL COMMENT '规则名称',
  apply_category_id BIGINT NOT NULL DEFAULT 0 COMMENT '适用品类ID,0=默认兜底',
  aql_level VARCHAR(16) DEFAULT NULL COMMENT 'AQL 等级(如 1.0/2.5/4.0),可为空',
  sample_ratio DECIMAL(8,4) NOT NULL DEFAULT 0.1000 COMMENT '固定抽样比例(0,1]',
  sample_table VARCHAR(1024) DEFAULT NULL COMMENT 'AQL 批量-样本量映射JSON,如 {"1":1,"50":5}',
  enabled TINYINT NOT NULL DEFAULT 1 COMMENT '是否启用:1/0',
  remark VARCHAR(255) DEFAULT NULL COMMENT '备注',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_qsr_code (rule_code),
  KEY idx_qsr_cat (apply_category_id, enabled)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='质检抽样规则(V5.2 M9-5)';

-- ---------- 8. 质检：检验项目 ----------
CREATE TABLE IF NOT EXISTS wms_qc_inspect_item (
  id BIGINT NOT NULL COMMENT '检验项ID',
  item_code VARCHAR(64) NOT NULL COMMENT '项目编码',
  item_name VARCHAR(128) NOT NULL COMMENT '项目名称',
  apply_category_id BIGINT NOT NULL DEFAULT 0 COMMENT '适用品类ID,0=全部',
  inspect_method VARCHAR(64) DEFAULT NULL COMMENT '检验方法:目视/量具/抽样/称重',
  standard VARCHAR(255) DEFAULT NULL COMMENT '判定标准',
  required TINYINT NOT NULL DEFAULT 1 COMMENT '是否必检:1/0',
  enabled TINYINT NOT NULL DEFAULT 1 COMMENT '是否启用:1/0',
  remark VARCHAR(255) DEFAULT NULL COMMENT '备注',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_qii_code (item_code),
  KEY idx_qii_cat (apply_category_id, enabled)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='质检检验项目(V5.2 M9-6)';

-- ---------- 9. 质检：质检单 ----------
CREATE TABLE IF NOT EXISTS wms_qc_order (
  id BIGINT NOT NULL COMMENT '质检单ID',
  qc_no VARCHAR(64) NOT NULL COMMENT '质检单号 QCyyyymmddxxxx',
  owner_id BIGINT NOT NULL COMMENT '货主ID',
  warehouse_id BIGINT NOT NULL COMMENT '仓库ID',
  sku_id BIGINT NOT NULL COMMENT 'SKU ID',
  batch_no VARCHAR(64) NOT NULL DEFAULT '' COMMENT '批次号',
  qty DECIMAL(18,4) NOT NULL COMMENT '送检数量',
  source_type VARCHAR(16) NOT NULL DEFAULT 'MANUAL' COMMENT '来源:INCOMING来料/OUTGOING出库/RETURN退货/MANUAL手工',
  source_no VARCHAR(64) DEFAULT NULL COMMENT '来源单号',
  supplier_id BIGINT DEFAULT NULL COMMENT '供应商ID(来料)',
  rule_id BIGINT DEFAULT NULL COMMENT '命中的抽样规则ID',
  rule_code VARCHAR(64) DEFAULT NULL COMMENT '命中的抽样规则编码',
  sample_qty DECIMAL(18,4) NOT NULL DEFAULT 0 COMMENT '应抽样本量',
  status VARCHAR(16) NOT NULL DEFAULT 'CREATED' COMMENT '状态:CREATED/SAMPLING/JUDGED/CLOSED',
  judgement VARCHAR(16) DEFAULT NULL COMMENT '判定:PASS/FAIL/CONCESSION',
  inspector VARCHAR(64) DEFAULT NULL COMMENT '检验员',
  judged_by VARCHAR(64) DEFAULT NULL COMMENT '判定人',
  judged_at DATETIME DEFAULT NULL COMMENT '判定时间',
  exempt TINYINT NOT NULL DEFAULT 0 COMMENT '是否免检:1/0',
  exempt_rule_id BIGINT DEFAULT NULL COMMENT '命中的免检规则ID',
  lock_state VARCHAR(16) NOT NULL DEFAULT 'NONE' COMMENT '冻结状态:NONE/LOCKED/RELEASED',
  lock_inv_id BIGINT DEFAULT NULL COMMENT '被冻结的库存行ID',
  locked_qty DECIMAL(18,4) NOT NULL DEFAULT 0 COMMENT '本次实际冻结数量(解冻按此精确释放)',
  outbound_block TINYINT NOT NULL DEFAULT 0 COMMENT '出库拦截标记:1=不合格待回退分配',
  outbound_release_by VARCHAR(64) DEFAULT NULL COMMENT '解除出库拦截操作人',
  outbound_release_at DATETIME DEFAULT NULL COMMENT '解除出库拦截时间',
  inspection_note VARCHAR(255) DEFAULT NULL COMMENT '检验说明',
  close_reason VARCHAR(255) DEFAULT NULL COMMENT '关闭原因',
  request_id VARCHAR(64) DEFAULT NULL COMMENT '创建幂等键',
  remark VARCHAR(255) DEFAULT NULL COMMENT '备注',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_qco_no (qc_no),
  KEY idx_qco_owner_status (owner_id, status),
  KEY idx_qco_batch (batch_no),
  KEY idx_qco_source (source_type, source_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='质检单(V5.2 M9-4)';

-- ---------- 10. 质检：检验项结果 ----------
CREATE TABLE IF NOT EXISTS wms_qc_item (
  id BIGINT NOT NULL COMMENT '结果行ID',
  qc_order_id BIGINT NOT NULL COMMENT '质检单ID',
  qc_no VARCHAR(64) NOT NULL COMMENT '质检单号',
  item_code VARCHAR(64) NOT NULL COMMENT '项目编码',
  item_name VARCHAR(128) NOT NULL COMMENT '项目名称',
  standard VARCHAR(255) DEFAULT NULL COMMENT '判定标准(抽样时快照)',
  sample_qty DECIMAL(18,4) NOT NULL DEFAULT 0 COMMENT '本项抽检数量',
  defect_qty DECIMAL(18,4) NOT NULL DEFAULT 0 COMMENT '不合格数量',
  result VARCHAR(16) NOT NULL DEFAULT 'QUALIFIED' COMMENT '结论:QUALIFIED/UNQUALIFIED',
  remark VARCHAR(255) DEFAULT NULL COMMENT '备注',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_qci_order_item (qc_order_id, item_code),
  KEY idx_qci_no (qc_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='质检检验项结果(V5.2 M9-6)';

-- ---------- 11. 质检：让步接收（挂内置审批流 sys_flow_def.flow_code=wms_qc_concession） ----------
CREATE TABLE IF NOT EXISTS wms_qc_concession (
  id BIGINT NOT NULL COMMENT '让步单ID',
  concession_no VARCHAR(64) NOT NULL COMMENT '让步单号 CON-yyyymmddxxxx',
  qc_order_id BIGINT NOT NULL COMMENT '质检单ID',
  qc_no VARCHAR(64) NOT NULL COMMENT '质检单号',
  reason VARCHAR(255) NOT NULL COMMENT '让步理由',
  customer_agree_by VARCHAR(64) DEFAULT NULL COMMENT '客户/需求方同意人',
  apply_by VARCHAR(64) DEFAULT NULL COMMENT '申请人',
  apply_at DATETIME DEFAULT NULL COMMENT '申请时间',
  approve_status VARCHAR(8) NOT NULL DEFAULT '0' COMMENT '流程状态:0草稿/1待审批/2已通过/3已拒绝',
  approve_by VARCHAR(64) DEFAULT NULL COMMENT '审批人',
  approve_at DATETIME DEFAULT NULL COMMENT '审批时间',
  approve_comment VARCHAR(255) DEFAULT NULL COMMENT '审批意见',
  remark VARCHAR(255) DEFAULT NULL COMMENT '备注',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_qcc_no (concession_no),
  KEY idx_qcc_order (qc_order_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='质检让步接收申请与审批(V5.2 M9-7)';

-- ---------- 12. 质检：免检规则 ----------
CREATE TABLE IF NOT EXISTS wms_qc_exemption (
  id BIGINT NOT NULL COMMENT '免检规则ID',
  exemption_type VARCHAR(16) NOT NULL COMMENT '类型:SKU/SUPPLIER',
  ref_id BIGINT NOT NULL COMMENT 'SKU ID 或 供应商ID',
  ref_name VARCHAR(128) DEFAULT NULL COMMENT '对象名称(冗余便于展示)',
  reason VARCHAR(255) NOT NULL COMMENT '免检依据',
  enabled TINYINT NOT NULL DEFAULT 1 COMMENT '是否启用:1/0',
  remark VARCHAR(255) DEFAULT NULL COMMENT '备注',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_qce_type_ref (exemption_type, ref_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='免检规则(V5.2 M3-15)';

-- ---------- 13. 质检：免检命中留痕 ----------
CREATE TABLE IF NOT EXISTS wms_qc_exempt_log (
  id BIGINT NOT NULL COMMENT '留痕ID',
  qc_order_id BIGINT NOT NULL COMMENT '质检单ID',
  qc_no VARCHAR(64) NOT NULL COMMENT '质检单号',
  rule_id BIGINT NOT NULL COMMENT '命中免检规则ID',
  rule_type VARCHAR(16) NOT NULL COMMENT 'SKU/SUPPLIER',
  ref_id BIGINT NOT NULL COMMENT '命中对象ID',
  reason VARCHAR(255) DEFAULT NULL COMMENT '免检依据(快照)',
  operator VARCHAR(64) DEFAULT NULL COMMENT '操作人',
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  KEY idx_qel_qc (qc_order_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='免检命中留痕(V5.2 M3-15)';

-- ---------- 14. 既有表加列：库位温区 / SKU 存储温区（默认 NORMAL，不动历史语义） ----------
SET @stmt = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE wms_location ADD COLUMN temp_zone VARCHAR(16) NOT NULL DEFAULT ''NORMAL'' COMMENT ''温区:NORMAL/CHILL/FROZEN/HAZMAT''',
  'SELECT 1')
  FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'wms_location' AND COLUMN_NAME = 'temp_zone');
PREPARE s1 FROM @stmt; EXECUTE s1; DEALLOCATE PREPARE s1;

SET @stmt = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE wms_sku ADD COLUMN temp_zone VARCHAR(16) NOT NULL DEFAULT ''NORMAL'' COMMENT ''存储温区要求:NORMAL/CHILL/FROZEN/HAZMAT''',
  'SELECT 1')
  FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'wms_sku' AND COLUMN_NAME = 'temp_zone');
PREPARE s2 FROM @stmt; EXECUTE s2; DEALLOCATE PREPARE s2;

-- ---------- 15. 审批流程定义：让步接收 ----------
INSERT IGNORE INTO sys_flow_def (id, flow_code, flow_name, table_name, status_col, nodes, enabled, remark)
VALUES (500003, 'wms_qc_concession', '质检让步接收审批', 'wms_qc_concession', 'approve_status',
  '[{"from":"0","to":"1","name":"提交让步申请"},{"from":"1","to":"2","rejectTo":"3","roleCode":"warehouse_manager","name":"仓储主管审批"}]',
  1, 'V5.2 M9-7：让步接收必须经审批，未批准不得把判定改为 CONCESSION');

-- ---------- 16. 种子：主数据（供应商/客户/承运商/包装单位/班组/人员） ----------
INSERT IGNORE INTO wms_supplier (id, supplier_code, supplier_name, contact, phone, address, status, remark) VALUES
  (600001, 'SUP-20260001', '华东钢材有限公司', '陈立', '021-55501001', '上海市宝山区联谊路 188 号', 1, '不锈钢板材主供方'),
  (600002, 'SUP-20260002', '苏州包装材料厂', '周敏', '0512-66602002', '江苏省苏州市吴中区木渎镇', 1, '纸箱与标签耗材'),
  (600003, 'SUP-20260003', '上海紧固件贸易', '吴刚', '021-55503003', '上海市嘉定区安亭镇', 1, '标准紧固件');

INSERT IGNORE INTO wms_customer (id, customer_code, customer_name, contact, phone, address, status, remark) VALUES
  (600101, 'CUS-20260001', '杭州星辰服饰有限公司', '林娜', '0571-88801001', '浙江省杭州市滨江区', 1, '长期客户'),
  (600102, 'CUS-20260002', '南京优品商贸', '赵倩', '025-66602002', '江苏省南京市建邺区', 1, '月结客户'),
  (600103, 'CUS-20260003', '宁波海联进出口', '孙涛', '0574-77703003', '浙江省宁波市北仑区', 1, '外贸客户');

INSERT IGNORE INTO wms_carrier (id, carrier_code, carrier_name, contact, phone, service_level, status, remark) VALUES
  (600201, 'CAR-20260001', '顺丰速运', '王强', '95338', 'EXPRESS', 1, '时效件'),
  (600202, 'CAR-20260002', '京东物流', '刘洋', '950616', 'SAME_DAY', 1, '同城当日达'),
  (600203, 'CAR-20260003', '德邦物流', '李娜', '95353', 'STANDARD', 1, '大件零担');

INSERT IGNORE INTO wms_pack_unit (id, unit_code, unit_name, base_unit, conv_rate, status, remark) VALUES
  (600301, 'PU-PCS', '件', '件', 1.0000, 1, '基本单位'),
  (600302, 'PU-BOX', '盒', '件', 10.0000, 1, '1 盒 = 10 件'),
  (600303, 'PU-CTN', '箱', '件', 120.0000, 1, '1 箱 = 120 件'),
  (600304, 'PU-PLT', '托盘', '件', 1440.0000, 1, '1 托 = 12 箱 = 1440 件');

INSERT IGNORE INTO wms_team (id, team_code, team_name, leader, status, remark) VALUES
  (600401, 'TEAM-RCV', '收货班组', '张伟', 1, '收货/上架/质检'),
  (600402, 'TEAM-PICK', '拣货班组', '李静', 1, '拣货/复核/发运');

INSERT IGNORE INTO wms_staff (id, staff_no, staff_name, team_id, phone, status, remark) VALUES
  (600501, 'STF-0001', '张伟', 600401, '13800000001', 1, '收货班组长'),
  (600502, 'STF-0002', '王芳', 600401, '13800000002', 1, '质检员'),
  (600503, 'STF-0003', '李静', 600402, '13800000003', 1, '拣货班组长'),
  (600504, 'STF-0004', '刘洋', 600402, '13800000004', 1, '复核员');

-- ---------- 17. 种子：抽样规则 / 检验项目 / 免检规则 ----------
INSERT IGNORE INTO wms_qc_sampling_rule (id, rule_code, rule_name, apply_category_id, aql_level, sample_ratio, sample_table, enabled, remark) VALUES
  (600601, 'R-DEFAULT', '默认固定比例 10%', 0, NULL, 0.1000, NULL, 1, '兜底规则：无品类规则时使用'),
  (600602, 'R-AQL-1.0', 'AQL 1.0 严格检验', 0, '1.0', 0.2500, '{"1":1,"50":5,"200":20,"1000":80}', 1, '高价值来料按严格档抽样'),
  (600603, 'R-AQL-2.5', 'AQL 2.5 一般检验', 0, '2.5', 0.4000, NULL, 1, '常规来料');

INSERT IGNORE INTO wms_qc_inspect_item (id, item_code, item_name, apply_category_id, inspect_method, standard, required, enabled, remark) VALUES
  (600701, 'QI-APPEARANCE', '外观检查', 0, '目视', '表面无划伤、无锈蚀、无变形', 1, 1, '通用项'),
  (600702, 'QI-PACKAGE', '包装完好', 0, '目视', '外箱无破损、无受潮、封口完好', 1, 1, '通用项'),
  (600703, 'QI-QTY', '数量核对', 0, '计数', '实收数量与送货单一致', 1, 1, '通用项'),
  (600704, 'QI-MARK', '唛头标识', 0, '目视', '唛头清晰、SKU/批次与单据一致', 0, 1, '通用项'),
  (600705, 'QI-THICKNESS', '厚度测量', 0, '量具', '厚度偏差在 ±0.05mm 内', 0, 1, '钢材类可选');

INSERT IGNORE INTO wms_qc_exemption (id, exemption_type, ref_id, ref_name, reason, enabled, remark) VALUES
  (600801, 'SKU', 7, '润滑油(Lubricant)', '长期供货质量稳定，按年度协议免检', 1, '免检需保留留痕：wms_qc_exempt_log');

-- ---------- 18. 种子：3 张质检单 + 检验项结果 + 1 张让步申请（仅演示，不触碰库存） ----------
INSERT IGNORE INTO wms_qc_order
  (id, qc_no, owner_id, warehouse_id, sku_id, batch_no, qty, source_type, source_no, supplier_id,
   rule_id, rule_code, sample_qty, status, judgement, inspector, judged_by, judged_at, exempt,
   lock_state, locked_qty, outbound_block, inspection_note, create_by, create_time, update_time)
VALUES
  (60090001, 'QC20261230000001', 1001, 1001, 1001, 'B20261201', 6.000, 'INCOMING', 'IB-DEMO-0001', 600001,
   600601, 'R-DEFAULT', 1.000, 'JUDGED', 'PASS', '王芳', '王芳', '2026-12-30 10:20:00', 0,
   'NONE', 0.000, 0, '外观与包装合格，同意入库', 'admin', '2026-12-30 09:50:00', '2026-12-30 10:20:00'),
  (60090002, 'QC20261230000002', 1001, 1001, 1001, 'B20270601', 4.000, 'INCOMING', 'IB-DEMO-0002', 600001,
   600601, 'R-DEFAULT', 1.000, 'SAMPLING', NULL, '王芳', NULL, NULL, 0,
   'NONE', 0.000, 0, NULL, 'admin', '2026-12-30 10:40:00', '2026-12-30 10:45:00'),
  (60090003, 'QC20261230000003', 1001, 1001, 1002, '', 50.000, 'OUTGOING', 'OB-DEMO-0001', NULL,
   600601, 'R-DEFAULT', 5.000, 'JUDGED', 'FAIL', '王芳', '王芳', '2026-12-30 11:10:00', 0,
   'NONE', 0.000, 1, '抽检发现 2 件外观划伤，判定不合格', 'admin', '2026-12-30 10:58:00', '2026-12-30 11:10:00');

INSERT IGNORE INTO wms_qc_item
  (id, qc_order_id, qc_no, item_code, item_name, standard, sample_qty, defect_qty, result, remark) VALUES
  (60091001, 60090001, 'QC20261230000001', 'QI-APPEARANCE', '外观检查', '表面无划伤、无锈蚀、无变形', 1.000, 0.000, 'QUALIFIED', NULL),
  (60091002, 60090001, 'QC20261230000001', 'QI-PACKAGE', '包装完好', '外箱无破损、无受潮、封口完好', 1.000, 0.000, 'QUALIFIED', NULL),
  (60091003, 60090002, 'QC20261230000002', 'QI-APPEARANCE', '外观检查', '表面无划伤、无锈蚀、无变形', 1.000, 0.000, 'QUALIFIED', '抽样中'),
  (60091004, 60090003, 'QC20261230000003', 'QI-APPEARANCE', '外观检查', '表面无划伤、无锈蚀、无变形', 5.000, 2.000, 'UNQUALIFIED', '2 件划伤'),
  (60091005, 60090003, 'QC20261230000003', 'QI-PACKAGE', '包装完好', '外箱无破损、无受潮、封口完好', 5.000, 0.000, 'QUALIFIED', NULL);

INSERT IGNORE INTO wms_qc_concession
  (id, concession_no, qc_order_id, qc_no, reason, customer_agree_by, apply_by, apply_at, approve_status, remark) VALUES
  (60092001, 'CON20261230000001', 60090003, 'QC20261230000003', '划伤不影响装配使用，客户同意让步接收', '杭州星辰服饰-林娜', 'admin', '2026-12-30 11:20:00', '1', '待仓储主管审批');

-- ---------- 19. 种子：V5.2 权限点（sys_menu 500601~500603，授予 role 2/3/4） ----------
INSERT IGNORE INTO sys_menu (id, parent_id, name, path, component, perms, type, sort, status, deleted) VALUES
  (500601, 0, 'V5.2 质检作业', '/v52/qc', 'v52/Qc', 'wms:v5:qc', 1, 601, 1, 0),
  (500602, 0, 'V5.2 质检基础配置', '/v52/qc-config', 'v52/QcConfig', 'wms:v5:qc', 1, 602, 1, 0),
  (500603, 0, 'V5.2 主数据基座', '/v52/master', 'v52/Master', 'wms:v5:md', 1, 603, 1, 0);

INSERT IGNORE INTO sys_role_menu (role_id, menu_id) VALUES
  (2, 500601), (2, 500602), (2, 500603),
  (3, 500601), (3, 500602), (3, 500603),
  (4, 500601), (4, 500602), (4, 500603);
