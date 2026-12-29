-- WMS V3.3：集成与初始化（开放接口应用与外部单号映射 / 状态回传任务 / 打印机与打印任务 / 主数据导入批次 / 库位利用率补齐不涉表）
-- 由 scripts/db-migrate.sh 按文件名顺序执行，成功后在 schema_version 记账；可重复跑（CREATE TABLE IF NOT EXISTS + 种子去重）。
-- 只新增表与种子，不改已有列语义；本文件不含任何库存写（库存数量变化仍只经 InventoryCoreService）。
-- 全部新表在主库 wms_warehouse：V3.3 无库存域表。

-- ---------- 1. 开放接口应用凭证（ERP/OMS/TMS） ----------
CREATE TABLE IF NOT EXISTS wms_open_app (
  id BIGINT NOT NULL COMMENT '应用ID',
  app_code VARCHAR(64) NOT NULL COMMENT '应用编码(外部系统标识,签名头X-Open-App)',
  app_name VARCHAR(128) NOT NULL COMMENT '应用名称',
  app_type VARCHAR(16) NOT NULL DEFAULT 'ERP' COMMENT '类型:ERP/OMS/TMS',
  app_key VARCHAR(64) NOT NULL COMMENT '接入 Key',
  app_secret VARCHAR(128) NOT NULL COMMENT '接入密钥(HMAC-SHA256 签名材料)',
  warehouse_id BIGINT DEFAULT NULL COMMENT '默认仓库ID(下单未指定时使用)',
  callback_mode VARCHAR(8) NOT NULL DEFAULT 'PULL' COMMENT '回传模式:PULL拉取/PUSH推送',
  callback_url VARCHAR(512) DEFAULT NULL COMMENT 'PUSH 回传地址',
  status TINYINT NOT NULL DEFAULT 1 COMMENT '状态:1启用/0停用',
  remark VARCHAR(255) DEFAULT NULL COMMENT '备注',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_app_code (app_code),
  UNIQUE KEY uk_app_key (app_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='开放接口应用凭证';

INSERT INTO wms_open_app (id, app_code, app_name, app_type, app_key, app_secret, warehouse_id, callback_mode, status, remark) VALUES
  (610001, 'APP-DEMO', '演示 ERP 系统', 'ERP', 'ak-demo', 'sk-demo-secret', 1001, 'PULL', 1, '演示用应用：PULL 模式，无回传地址'),
  (610002, 'APP-OMS', '演示 OMS 系统', 'OMS', 'ak-oms', 'sk-oms-secret', 1001, 'PUSH', 1, '演示用应用：PUSH 模式，未配地址时 dispatch 记失败重试')
ON DUPLICATE KEY UPDATE
  app_name = VALUES(app_name), app_type = VALUES(app_type), warehouse_id = VALUES(warehouse_id),
  callback_mode = VALUES(callback_mode), status = VALUES(status), remark = VALUES(remark), deleted = 0;

-- ---------- 2. 外部单号映射（重复推送不重复建单的唯一键） ----------
CREATE TABLE IF NOT EXISTS wms_open_order_map (
  id BIGINT NOT NULL COMMENT '映射ID',
  app_code VARCHAR(64) NOT NULL COMMENT '应用编码',
  ext_order_no VARCHAR(64) NOT NULL COMMENT '外部单号(ERP销售单号)',
  doc_type VARCHAR(16) NOT NULL DEFAULT 'OUTBOUND' COMMENT '单据类型:OUTBOUND',
  wms_doc_id BIGINT NOT NULL COMMENT 'WMS 单据ID',
  wms_doc_no VARCHAR(64) NOT NULL COMMENT 'WMS 单据号',
  ext_status VARCHAR(32) DEFAULT NULL COMMENT '最近一次回传/映射状态',
  payload_hash VARCHAR(64) DEFAULT NULL COMMENT '首次推送内容摘要(同单不同内容可拦截)',
  request_id VARCHAR(64) NOT NULL COMMENT '首次推送的幂等键',
  remark VARCHAR(255) DEFAULT NULL COMMENT '备注',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_ext_order (app_code, ext_order_no, doc_type),
  KEY idx_map_doc (wms_doc_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='开放接口外部单号映射';

INSERT INTO wms_open_order_map (id, app_code, ext_order_no, doc_type, wms_doc_id, wms_doc_no, ext_status, request_id, remark)
SELECT 620001, 'APP-DEMO', 'EXT-DEMO-0001', 'OUTBOUND', o.id, o.order_no, o.status, 'seed-open-map-1', '演示：外部单号映射到演示出库单'
FROM wms_outbound_order o
WHERE o.order_no = 'OB-DEMO-0001' AND o.deleted = 0
  AND NOT EXISTS (SELECT 1 FROM wms_open_order_map m
                  WHERE m.app_code = 'APP-DEMO' AND m.ext_order_no = 'EXT-DEMO-0001' AND m.doc_type = 'OUTBOUND');

-- ---------- 3. 状态回传任务（PULL/PUSH + 退避重试） ----------
CREATE TABLE IF NOT EXISTS wms_open_callback_task (
  id BIGINT NOT NULL COMMENT '任务ID',
  app_code VARCHAR(64) NOT NULL COMMENT '应用编码',
  ext_order_no VARCHAR(64) NOT NULL COMMENT '外部单号',
  doc_type VARCHAR(16) NOT NULL DEFAULT 'OUTBOUND' COMMENT '单据类型',
  wms_doc_id BIGINT NOT NULL COMMENT 'WMS 单据ID',
  wms_doc_no VARCHAR(64) NOT NULL COMMENT 'WMS 单据号',
  event VARCHAR(32) NOT NULL COMMENT '事件(取WMS状态):ALLOCATED/PICKED/SHIPPED/CANCELLED',
  payload TEXT COMMENT '回传载荷(JSON)',
  status VARCHAR(16) NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING待投递/SUCCESS成功/FAILED永久失败',
  attempt TINYINT NOT NULL DEFAULT 0 COMMENT '已尝试次数',
  max_attempt TINYINT NOT NULL DEFAULT 5 COMMENT '最大尝试次数',
  next_retry_at DATETIME DEFAULT NULL COMMENT '下次重试时间(退避)',
  last_error VARCHAR(512) DEFAULT NULL COMMENT '最后一次错误',
  last_attempt_at DATETIME DEFAULT NULL COMMENT '最后尝试时间',
  delivered_at DATETIME DEFAULT NULL COMMENT '投递/拉取确认时间',
  request_id VARCHAR(64) DEFAULT NULL COMMENT '幂等键',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_cb_event (app_code, wms_doc_id, event),
  KEY idx_cb_status (status, next_retry_at),
  KEY idx_cb_app (app_code, ext_order_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='开放接口状态回传任务';

-- ---------- 4. 打印机档案 ----------
CREATE TABLE IF NOT EXISTS wms_printer (
  id BIGINT NOT NULL COMMENT '打印机ID',
  printer_code VARCHAR(64) NOT NULL COMMENT '打印机编码',
  printer_name VARCHAR(128) NOT NULL COMMENT '打印机名称',
  warehouse_id BIGINT NOT NULL COMMENT '所属仓库ID',
  printer_type VARCHAR(16) NOT NULL DEFAULT 'LABEL' COMMENT '类型:LABEL标签/A4/A4纸/DOT_MATRIX针式',
  connection_type VARCHAR(16) NOT NULL DEFAULT 'USB' COMMENT '连接方式:USB/NET/SERIAL',
  address VARCHAR(128) DEFAULT NULL COMMENT '地址(IP:端口/串口/USB名)',
  is_default TINYINT NOT NULL DEFAULT 0 COMMENT '是否默认机:1是/0否',
  status TINYINT NOT NULL DEFAULT 1 COMMENT '状态:1启用/0停用',
  remark VARCHAR(255) DEFAULT NULL COMMENT '备注',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_printer_code (printer_code),
  KEY idx_printer_wh (warehouse_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='打印机档案';

INSERT INTO wms_printer (id, printer_code, printer_name, warehouse_id, printer_type, connection_type, address, is_default, status, remark) VALUES
  (630001, 'PRT-LABEL-01', '标签打印机1号', 1001, 'LABEL', 'USB', 'USB001', 1, 1, '演示：默认标签机'),
  (630002, 'PRT-A4-01', 'A4 打印机1号', 1001, 'A4', 'NET', '192.168.1.50:9100', 0, 1, '演示：网络打印机'),
  (630003, 'PRT-DOT-01', '针式打印机1号', 1001, 'DOT_MATRIX', 'SERIAL', 'COM3', 0, 0, '演示：已停用')
ON DUPLICATE KEY UPDATE
  printer_name = VALUES(printer_name), warehouse_id = VALUES(warehouse_id), printer_type = VALUES(printer_type),
  connection_type = VALUES(connection_type), address = VALUES(address), is_default = VALUES(is_default),
  status = VALUES(status), remark = VALUES(remark), deleted = 0;

-- ---------- 5. 打印任务 ----------
CREATE TABLE IF NOT EXISTS wms_print_job (
  id BIGINT NOT NULL COMMENT '任务ID',
  job_no VARCHAR(64) NOT NULL COMMENT '打印任务号',
  doc_type VARCHAR(24) NOT NULL COMMENT '单据类型:OUTBOUND/INBOUND/PACKAGE/SHIPMENT',
  doc_id BIGINT NOT NULL COMMENT '单据ID',
  doc_no VARCHAR(64) DEFAULT NULL COMMENT '单据号',
  template_code VARCHAR(64) NOT NULL COMMENT '标签模板编码',
  printer_code VARCHAR(64) DEFAULT NULL COMMENT '打印机编码(不传取默认机)',
  copies INT NOT NULL DEFAULT 1 COMMENT '份数',
  rendered_html MEDIUMTEXT COMMENT '服务端渲染后的 HTML',
  status VARCHAR(16) NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING待打印/PRINTED已打印/FAILED失败',
  fail_reason VARCHAR(512) DEFAULT NULL COMMENT '失败原因',
  request_id VARCHAR(64) NOT NULL COMMENT '幂等键',
  printed_at DATETIME DEFAULT NULL COMMENT '打印时间',
  printed_by VARCHAR(64) DEFAULT NULL COMMENT '打印人',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_job_no (job_no),
  UNIQUE KEY uk_job_request (request_id),
  KEY idx_job_doc (doc_type, doc_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='打印任务';

-- 打印任务不预置种子：任务由真实渲染产生，避免演示数据干扰头数与追溯。

-- ---------- 6. 主数据导入批次 ----------
CREATE TABLE IF NOT EXISTS wms_import_batch (
  id BIGINT NOT NULL COMMENT '批次ID',
  batch_no VARCHAR(64) NOT NULL COMMENT '导入批次号',
  master_type VARCHAR(24) NOT NULL COMMENT '主数据类型:SKU/WAREHOUSE/ZONE/LOCATION/OWNER',
  file_name VARCHAR(255) DEFAULT NULL COMMENT '文件名',
  file_md5 CHAR(32) NOT NULL COMMENT '文件内容 MD5(重复提交回放首次批次)',
  total_rows INT NOT NULL DEFAULT 0 COMMENT '总行数',
  inserted_rows INT NOT NULL DEFAULT 0 COMMENT '新增行数',
  updated_rows INT NOT NULL DEFAULT 0 COMMENT '更新行数',
  skipped_rows INT NOT NULL DEFAULT 0 COMMENT '跳过行数',
  failed_rows INT NOT NULL DEFAULT 0 COMMENT '失败行数',
  status VARCHAR(16) NOT NULL DEFAULT 'RUNNING' COMMENT 'RUNNING导入中/SUCCESS全成功/PARTIAL部分失败/FAILED全失败',
  operator VARCHAR(64) DEFAULT NULL COMMENT '操作人',
  started_at DATETIME DEFAULT NULL COMMENT '开始时间',
  finished_at DATETIME DEFAULT NULL COMMENT '结束时间',
  remark VARCHAR(255) DEFAULT NULL COMMENT '备注',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_batch_no (batch_no),
  UNIQUE KEY uk_file_type (file_md5, master_type),
  KEY idx_batch_type (master_type, create_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='主数据导入批次';

-- ---------- 7. 导入行结果 ----------
CREATE TABLE IF NOT EXISTS wms_import_row_result (
  id BIGINT NOT NULL COMMENT '行结果ID',
  batch_id BIGINT NOT NULL COMMENT '批次ID',
  batch_no VARCHAR(64) NOT NULL COMMENT '批次号',
  row_no INT NOT NULL COMMENT 'Excel 行号(含表头行号,从2开始)',
  row_key VARCHAR(128) DEFAULT NULL COMMENT '业务键(编码/单号)',
  action VARCHAR(16) NOT NULL COMMENT '动作:CREATED新增/UPDATED更新/SKIPPED跳过/FAILED失败',
  message VARCHAR(512) DEFAULT NULL COMMENT '说明/错误原因',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  KEY idx_row_batch (batch_id, row_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='主数据导入行结果';

-- ---------- 8. 权限点菜单与授权 ----------
INSERT INTO sys_menu (id, parent_id, name, path, component, perms, type, sort, status)
SELECT 500201, 0, '开放接口配置', '', '', 'wms:openApp:*', 2, 13, 1
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'wms:openApp:*');
INSERT INTO sys_menu (id, parent_id, name, path, component, perms, type, sort, status)
SELECT 500202, 0, '打印管理', '', '', 'wms:print:*', 2, 14, 1
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'wms:print:*');
INSERT INTO sys_menu (id, parent_id, name, path, component, perms, type, sort, status)
SELECT 500203, 0, '主数据导入', '', '', 'wms:import:*', 2, 15, 1
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'wms:import:*');

-- 仓储主管（role_id=2）授予全部 wms 权限点；作业员（role_id=3）只授予打印
INSERT INTO sys_role_menu (role_id, menu_id)
SELECT 2, m.id FROM sys_menu m WHERE m.perms LIKE 'wms:%'
  AND NOT EXISTS (SELECT 1 FROM sys_role_menu rm WHERE rm.role_id = 2 AND rm.menu_id = m.id);
INSERT INTO sys_role_menu (role_id, menu_id)
SELECT 3, m.id FROM sys_menu m WHERE m.perms IN ('wms:print:*')
  AND NOT EXISTS (SELECT 1 FROM sys_role_menu rm WHERE rm.role_id = 3 AND rm.menu_id = m.id);
