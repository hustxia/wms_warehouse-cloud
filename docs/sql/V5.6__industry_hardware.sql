-- WMS V5.6：行业扩展与硬件（19 张主库新表 + wms_printer.device_id 补列 + 中文种子）
--   设备档案：wms_device / wms_device_usage_log（只追加）
--   模拟硬件：wms_voice_pick_session/step、wms_ptl_tag/signal_log（只追加）、
--             wms_rfid_read_log（只追加）、wms_scale_reading_log（只追加）、
--             wms_sort_wall/task/slot
--   行业能力：wms_temp_threshold/sample_log（只追加）、wms_hazmat_material/incompatibility、
--             wms_archive_record/sample_txn（只追加）、wms_report_definition/export_log（只追加）
--   权限点  ：sys_menu 501001~501003（wms:v5:device / wms:v5:hardware / wms:v5:industry）授予 role 2/3/4
-- 由 scripts/db-migrate.sh 执行（默认库 wms_warehouse）；可重复跑。
-- 铁律：只 CREATE TABLE IF NOT EXISTS / ADD COLUMN；不碰 wms_inventory 域表与真实流水表，不写任何库存数量。
-- 门槛：硬件/危化资质未到位，本版仅设备档案 + 模拟采集 + 独立验收，不进主线断言。

-- ---------- 0. wms_printer 补 device_id（与通用设备档案关联；不动既有列语义） ----------
SET @stmt = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE wms_printer ADD COLUMN device_id BIGINT DEFAULT NULL COMMENT ''关联 wms_device.id(V5.6 M1-16)''',
  'SELECT 1')
  FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'wms_printer' AND COLUMN_NAME = 'device_id');
PREPARE s560 FROM @stmt; EXECUTE s560; DEALLOCATE PREPARE s560;

UPDATE wms_printer SET device_id = 560001 WHERE printer_code = 'PRT-LABEL-01' AND device_id IS NULL;
UPDATE wms_printer SET device_id = 560002 WHERE printer_code = 'PRT-A4-01' AND device_id IS NULL;

-- ---------- 1. 设备档案（M1-16） ----------
CREATE TABLE IF NOT EXISTS wms_device (
  id BIGINT NOT NULL COMMENT '设备ID',
  device_code VARCHAR(64) NOT NULL COMMENT '设备编码',
  device_name VARCHAR(128) NOT NULL COMMENT '设备名称',
  device_type VARCHAR(24) NOT NULL COMMENT 'PRINTER/SCALE/RFID_READER/VOICE/PTL_CONTROLLER/PTL_TAG/TEMP_SENSOR/HANDHELD',
  warehouse_id BIGINT NOT NULL COMMENT '所属仓库ID',
  location_id BIGINT DEFAULT NULL COMMENT '安装库位ID',
  connection_type VARCHAR(16) NOT NULL DEFAULT 'SIMULATED' COMMENT 'USB/NET/SERIAL/SIMULATED',
  address VARCHAR(128) DEFAULT NULL COMMENT '地址(IP:端口/串口/USB名/模拟地址)',
  protocol_code VARCHAR(64) DEFAULT NULL COMMENT '适配层协议编码(模拟口径)',
  status VARCHAR(16) NOT NULL DEFAULT 'ONLINE' COMMENT 'ONLINE在线/OFFLINE离线/DISABLED停用',
  simulated TINYINT NOT NULL DEFAULT 1 COMMENT '1模拟采集/0真实设备(本版全部为1)',
  last_heartbeat DATETIME DEFAULT NULL COMMENT '最后心跳时间',
  remark VARCHAR(255) DEFAULT NULL COMMENT '备注',
  request_id VARCHAR(64) DEFAULT NULL COMMENT '幂等键',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_device_code (device_code),
  KEY idx_device_type_status (device_type, status),
  KEY idx_device_wh (warehouse_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='通用设备档案(V5.6 M1-16)';

-- ---------- 2. 设备任务工时日志（M13-9；只追加，无 deleted） ----------
CREATE TABLE IF NOT EXISTS wms_device_usage_log (
  id BIGINT NOT NULL COMMENT '工时日志ID',
  device_id BIGINT NOT NULL COMMENT '设备ID',
  device_code VARCHAR(64) NOT NULL COMMENT '设备编码快照',
  task_type VARCHAR(32) NOT NULL COMMENT 'VOICE/PTL/RFID/SCALE/SORT/TEMP/PRINT',
  task_no VARCHAR(64) NOT NULL COMMENT '任务单号',
  biz_no VARCHAR(64) DEFAULT NULL COMMENT '关联业务单号',
  start_time DATETIME NOT NULL COMMENT '开始时间',
  end_time DATETIME NOT NULL COMMENT '结束时间',
  duration_sec INT NOT NULL DEFAULT 0 COMMENT '工时(秒)',
  operator VARCHAR(64) DEFAULT NULL,
  operated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_usage_task (device_id, task_type, task_no),
  KEY idx_usage_device (device_id, start_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='设备任务工时日志(V5.6 M13-9,只追加)';

-- ---------- 3. 语音拣货会话（M12-12） ----------
CREATE TABLE IF NOT EXISTS wms_voice_pick_session (
  id BIGINT NOT NULL COMMENT '语音会话ID',
  session_no VARCHAR(64) NOT NULL COMMENT '会话号 VP-...',
  pick_task_no VARCHAR(64) NOT NULL COMMENT '关联拣货任务号',
  device_id BIGINT NOT NULL COMMENT '语音设备ID',
  warehouse_id BIGINT NOT NULL COMMENT '仓库ID',
  status VARCHAR(16) NOT NULL DEFAULT 'CREATED' COMMENT 'CREATED/IN_PROGRESS/DONE/CANCELLED',
  step_no INT NOT NULL DEFAULT 0 COMMENT '当前步骤号',
  total_steps INT NOT NULL DEFAULT 0 COMMENT '总步骤数',
  confirmed_qty DECIMAL(14,3) NOT NULL DEFAULT 0 COMMENT '已复诵确认数量',
  simulated TINYINT NOT NULL DEFAULT 1,
  remark VARCHAR(255) DEFAULT NULL,
  request_id VARCHAR(64) DEFAULT NULL,
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_voice_no (session_no),
  KEY idx_voice_status (status),
  KEY idx_voice_device (device_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='语音拣货会话(V5.6 M12-12,模拟)';

-- ---------- 4. 语音拣货指令明细（M12-12） ----------
CREATE TABLE IF NOT EXISTS wms_voice_pick_step (
  id BIGINT NOT NULL COMMENT '指令ID',
  session_no VARCHAR(64) NOT NULL COMMENT '会话号',
  step_no INT NOT NULL COMMENT '步骤号',
  instruction VARCHAR(255) NOT NULL COMMENT '模拟播报指令(中文)',
  expected_code VARCHAR(64) NOT NULL COMMENT '期望复诵码',
  spoken_code VARCHAR(64) DEFAULT NULL COMMENT '实际复诵码',
  qty DECIMAL(14,3) NOT NULL COMMENT '本步应拣数量',
  status VARCHAR(16) NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING待确认/CONFIRMED已确认/SKIPPED跳过',
  confirmed_at DATETIME DEFAULT NULL,
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_voice_step (session_no, step_no),
  KEY idx_voice_step_status (session_no, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='语音拣货指令明细(V5.6 M12-12,模拟)';

-- ---------- 5. 电子标签档案（M12-13） ----------
CREATE TABLE IF NOT EXISTS wms_ptl_tag (
  id BIGINT NOT NULL COMMENT '电子标签ID',
  tag_code VARCHAR(64) NOT NULL COMMENT '标签编码 PTL-...',
  device_id BIGINT NOT NULL COMMENT '所属 PTL 控制器设备ID',
  warehouse_id BIGINT NOT NULL COMMENT '仓库ID',
  location_id BIGINT NOT NULL COMMENT '绑定库位ID',
  status VARCHAR(16) NOT NULL DEFAULT 'IDLE' COMMENT 'IDLE空闲/LIT已点亮/CONFIRMED已确认/OFFLINE掉线',
  pick_qty DECIMAL(14,3) NOT NULL DEFAULT 0 COMMENT '点亮拣货数量',
  confirmed_qty DECIMAL(14,3) NOT NULL DEFAULT 0 COMMENT '已确认数量',
  lit_at DATETIME DEFAULT NULL,
  confirmed_at DATETIME DEFAULT NULL,
  simulated TINYINT NOT NULL DEFAULT 1,
  remark VARCHAR(255) DEFAULT NULL,
  request_id VARCHAR(64) DEFAULT NULL,
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_ptl_tag_code (tag_code),
  KEY idx_ptl_tag_status (warehouse_id, status),
  KEY idx_ptl_tag_loc (location_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='电子标签档案(V5.6 M12-13,模拟)';

-- ---------- 6. PTL 点亮/确认协议日志（只追加，无 deleted） ----------
CREATE TABLE IF NOT EXISTS wms_ptl_signal_log (
  id BIGINT NOT NULL COMMENT '协议日志ID',
  tag_code VARCHAR(64) NOT NULL COMMENT '标签编码',
  signal_type VARCHAR(16) NOT NULL COMMENT 'LIGHT点亮/CONFIRM确认/OFF熄灭',
  protocol VARCHAR(32) NOT NULL DEFAULT 'SIM-PTL-V1' COMMENT '模拟协议版本',
  payload VARCHAR(255) DEFAULT NULL COMMENT '模拟协议报文(JSON文本)',
  task_no VARCHAR(64) DEFAULT NULL COMMENT '关联任务号',
  request_id VARCHAR(64) DEFAULT NULL COMMENT '幂等键',
  operator VARCHAR(64) DEFAULT NULL,
  operated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  KEY idx_ptl_sig_tag (tag_code, operated_at),
  KEY idx_ptl_sig_req (request_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='PTL模拟协议信号日志(V5.6 M12-13,只追加)';

-- ---------- 7. RFID 读写采集日志（M15-8；只追加，无 deleted） ----------
CREATE TABLE IF NOT EXISTS wms_rfid_read_log (
  id BIGINT NOT NULL COMMENT '采集日志ID',
  device_id BIGINT NOT NULL COMMENT 'RFID 读写器设备ID',
  reader_code VARCHAR(64) NOT NULL COMMENT '读写器编码快照',
  epc VARCHAR(128) NOT NULL COMMENT '模拟电子标签 EPC',
  sku_id BIGINT DEFAULT NULL COMMENT '映射SKU(未登记可空)',
  batch_no VARCHAR(64) DEFAULT NULL COMMENT '映射批次',
  location_id BIGINT DEFAULT NULL COMMENT '读取位置库位',
  action VARCHAR(16) NOT NULL COMMENT 'READ读取/WRITE写入',
  unknown_epc TINYINT NOT NULL DEFAULT 0 COMMENT '1未在EPC字典登记',
  simulated TINYINT NOT NULL DEFAULT 1,
  request_id VARCHAR(64) DEFAULT NULL,
  operator VARCHAR(64) DEFAULT NULL,
  operated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_rfid_req (request_id),
  KEY idx_rfid_epc (epc),
  KEY idx_rfid_device (device_id, operated_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='RFID模拟读写日志(V5.6 M15-8,只追加)';

-- ---------- 8. 称重设备读数日志（M15-10；只追加，无 deleted） ----------
CREATE TABLE IF NOT EXISTS wms_scale_reading_log (
  id BIGINT NOT NULL COMMENT '读数ID',
  device_id BIGINT NOT NULL COMMENT '称重设备ID',
  scale_code VARCHAR(64) NOT NULL COMMENT '秤编码快照',
  gross_weight DECIMAL(14,3) NOT NULL COMMENT '毛重kg',
  tare_weight DECIMAL(14,3) NOT NULL DEFAULT 0 COMMENT '皮重kg',
  net_weight DECIMAL(14,3) NOT NULL COMMENT '净重kg',
  unit VARCHAR(16) NOT NULL DEFAULT 'kg',
  stable TINYINT NOT NULL DEFAULT 1 COMMENT '1稳定/0不稳定',
  biz_no VARCHAR(64) DEFAULT NULL COMMENT '关联业务单号',
  simulated TINYINT NOT NULL DEFAULT 1,
  request_id VARCHAR(64) DEFAULT NULL,
  operator VARCHAR(64) DEFAULT NULL,
  operated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_scale_req (request_id),
  KEY idx_scale_device (device_id, operated_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='称重模拟读数日志(V5.6 M15-10,只追加)';

-- ---------- 9. 播种墙（M4-17） ----------
CREATE TABLE IF NOT EXISTS wms_sort_wall (
  id BIGINT NOT NULL COMMENT '播种墙ID',
  wall_code VARCHAR(64) NOT NULL COMMENT '播种墙编码',
  wall_name VARCHAR(128) NOT NULL COMMENT '播种墙名称',
  warehouse_id BIGINT NOT NULL COMMENT '仓库ID',
  slot_count INT NOT NULL DEFAULT 8 COMMENT '格口数',
  status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE启用/DISABLED停用',
  remark VARCHAR(255) DEFAULT NULL,
  request_id VARCHAR(64) DEFAULT NULL,
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_wall_code (wall_code),
  KEY idx_wall_wh (warehouse_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='分拣播种墙(V5.6 M4-17)';

-- ---------- 10. 播种任务（M4-17，依赖 PTL 标签） ----------
CREATE TABLE IF NOT EXISTS wms_sort_task (
  id BIGINT NOT NULL COMMENT '播种任务ID',
  task_no VARCHAR(64) NOT NULL COMMENT '任务号 SORT-...',
  wall_id BIGINT NOT NULL COMMENT '播种墙ID',
  wave_no VARCHAR(64) DEFAULT NULL COMMENT '波次号',
  sku_id BIGINT NOT NULL COMMENT '播种SKU',
  plan_qty DECIMAL(14,3) NOT NULL COMMENT '计划播种数量',
  sorted_qty DECIMAL(14,3) NOT NULL DEFAULT 0 COMMENT '已播种数量',
  status VARCHAR(16) NOT NULL DEFAULT 'CREATED' COMMENT 'CREATED/SORTING/DONE/CANCELLED',
  remark VARCHAR(255) DEFAULT NULL,
  request_id VARCHAR(64) DEFAULT NULL,
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_sort_no (task_no),
  KEY idx_sort_status (status),
  KEY idx_sort_wall (wall_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='分拣播种任务(V5.6 M4-17,依赖PTL)';

-- ---------- 11. 播种格口/标签明细（M4-17） ----------
CREATE TABLE IF NOT EXISTS wms_sort_task_slot (
  id BIGINT NOT NULL COMMENT '格口明细ID',
  task_no VARCHAR(64) NOT NULL COMMENT '播种任务号',
  slot_no INT NOT NULL COMMENT '格口号',
  tag_code VARCHAR(64) NOT NULL COMMENT '绑定电子标签编码',
  order_no VARCHAR(64) NOT NULL COMMENT '目标订单号',
  sku_id BIGINT NOT NULL COMMENT 'SKU',
  plan_qty DECIMAL(14,3) NOT NULL COMMENT '目标播种数量',
  confirmed_qty DECIMAL(14,3) NOT NULL DEFAULT 0 COMMENT '已确认数量',
  status VARCHAR(16) NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING待播种/CONFIRMED已确认',
  confirmed_at DATETIME DEFAULT NULL,
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_sort_slot (task_no, slot_no),
  KEY idx_sort_slot_tag (tag_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='播种格口与电子标签明细(V5.6 M4-17)';

-- ---------- 12. 温区阈值配置（M19-5，规则由配置给） ----------
CREATE TABLE IF NOT EXISTS wms_temp_threshold (
  id BIGINT NOT NULL COMMENT '阈值ID',
  warehouse_id BIGINT NOT NULL COMMENT '仓库ID',
  temp_zone VARCHAR(16) NOT NULL COMMENT 'CHILL冷藏/FROZEN冷冻',
  min_temp DECIMAL(6,2) NOT NULL COMMENT '下限℃',
  max_temp DECIMAL(6,2) NOT NULL COMMENT '上限℃',
  enabled TINYINT NOT NULL DEFAULT 1 COMMENT '1启用/0停用',
  remark VARCHAR(255) DEFAULT NULL,
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_temp_zone (warehouse_id, temp_zone)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='冷链温区阈值配置(V5.6 M19-5)';

-- ---------- 13. 冷链温控采样日志（M19-5；只追加，无 deleted） ----------
CREATE TABLE IF NOT EXISTS wms_temp_sample_log (
  id BIGINT NOT NULL COMMENT '采样ID',
  device_id BIGINT NOT NULL COMMENT '温控采集设备ID',
  sensor_code VARCHAR(64) NOT NULL COMMENT '传感器编码快照',
  warehouse_id BIGINT NOT NULL COMMENT '仓库ID',
  location_id BIGINT NOT NULL COMMENT '温区库位ID',
  temp_zone VARCHAR(16) NOT NULL COMMENT 'CHILL/FROZEN',
  temperature DECIMAL(6,2) NOT NULL COMMENT '采样温度℃',
  threshold_min DECIMAL(6,2) NOT NULL COMMENT '当次下限℃',
  threshold_max DECIMAL(6,2) NOT NULL COMMENT '当次上限℃',
  alarm_flag TINYINT NOT NULL DEFAULT 0 COMMENT '1超标告警/0正常',
  sampled_at DATETIME NOT NULL COMMENT '采样时间',
  simulated TINYINT NOT NULL DEFAULT 1,
  request_id VARCHAR(64) DEFAULT NULL,
  operator VARCHAR(64) DEFAULT NULL,
  operated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_temp_req (request_id),
  KEY idx_temp_alarm (alarm_flag, sampled_at),
  KEY idx_temp_loc (location_id, sampled_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='冷链温控模拟采样日志(V5.6 M19-5,只追加)';

-- ---------- 14. 危险品/特殊物料资质与分区（M19-6） ----------
CREATE TABLE IF NOT EXISTS wms_hazmat_material (
  id BIGINT NOT NULL COMMENT '危化登记ID',
  sku_id BIGINT NOT NULL COMMENT 'SKU',
  hazmat_class VARCHAR(24) NOT NULL COMMENT 'FLAMMABLE易燃/CORROSIVE腐蚀/TOXIC有毒/OXIDIZER氧化/OTHER其他',
  qualification_no VARCHAR(64) DEFAULT NULL COMMENT '资质证号',
  qualification_expire DATE DEFAULT NULL COMMENT '资质到期日',
  storage_zone VARCHAR(64) NOT NULL COMMENT '指定存放分区',
  is_allowed TINYINT NOT NULL DEFAULT 1 COMMENT '1允许/0禁存',
  remark VARCHAR(255) DEFAULT NULL,
  request_id VARCHAR(64) DEFAULT NULL,
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_hazmat_sku (sku_id),
  KEY idx_hazmat_zone (storage_zone)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='危险品与特殊物料资质分区(V5.6 M19-6)';

-- ---------- 15. 危化禁忌矩阵（M19-6，规则由配置给） ----------
CREATE TABLE IF NOT EXISTS wms_hazmat_incompatibility (
  id BIGINT NOT NULL COMMENT '禁忌规则ID',
  class_a VARCHAR(24) NOT NULL COMMENT '类别A',
  class_b VARCHAR(24) NOT NULL COMMENT '类别B',
  rule_desc VARCHAR(255) NOT NULL COMMENT '禁忌说明(配置给定)',
  enabled TINYINT NOT NULL DEFAULT 1 COMMENT '1启用/0停用',
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_hazmat_pair (class_a, class_b)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='危化禁忌矩阵(V5.6 M19-6,配置给定)';

-- ---------- 16. 数据归档只读登记（M20-7） ----------
CREATE TABLE IF NOT EXISTS wms_archive_record (
  id BIGINT NOT NULL COMMENT '归档ID',
  archive_no VARCHAR(64) NOT NULL COMMENT '归档号 ARC-...',
  archive_year INT NOT NULL COMMENT '归档年度',
  source_table VARCHAR(64) NOT NULL COMMENT '源流水表名(只登记,不删改)',
  row_count INT NOT NULL DEFAULT 0 COMMENT '归档行数(登记口径)',
  min_txn_time DATETIME DEFAULT NULL COMMENT '最早流水时间',
  max_txn_time DATETIME DEFAULT NULL COMMENT '最晚流水时间',
  checksum VARCHAR(128) DEFAULT NULL COMMENT '归档校验和(模拟)',
  storage_ref VARCHAR(255) DEFAULT NULL COMMENT '归档存储引用(模拟)',
  status VARCHAR(16) NOT NULL DEFAULT 'ARCHIVED' COMMENT 'ARCHIVED已登记/VERIFIED已对账',
  reconcile_summary VARCHAR(255) DEFAULT NULL COMMENT '对账口径摘要',
  request_id VARCHAR(64) DEFAULT NULL,
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_archive_no (archive_no),
  KEY idx_archive_year (archive_year, source_table)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='数据归档只读登记(V5.6 M20-7,不动真实流水)';

-- ---------- 17. 归档只读样本流水（M20-7；只追加，无 deleted） ----------
CREATE TABLE IF NOT EXISTS wms_archive_sample_txn (
  id BIGINT NOT NULL COMMENT '样本行ID',
  archive_no VARCHAR(64) NOT NULL COMMENT '归档号',
  source_txn_id BIGINT NOT NULL COMMENT '模拟源流水ID',
  biz_key VARCHAR(255) NOT NULL COMMENT '五元业务键(仓库/货主/SKU/库位/批次)',
  qty_before DECIMAL(14,3) NOT NULL COMMENT '变更前数量',
  qty_change DECIMAL(14,3) NOT NULL COMMENT '变更数量',
  qty_after DECIMAL(14,3) NOT NULL COMMENT '变更后数量',
  txn_time DATETIME NOT NULL COMMENT '流水时间',
  ref_order_no VARCHAR(64) DEFAULT NULL COMMENT '关联单号',
  operator VARCHAR(64) DEFAULT NULL,
  operated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_archive_txn (archive_no, source_txn_id),
  KEY idx_archive_sample_key (biz_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='归档只读样本流水(V5.6 M20-7,只追加)';

-- ---------- 18. 自定义报表定义目录（M13-14，优先外接 BI） ----------
CREATE TABLE IF NOT EXISTS wms_report_definition (
  id BIGINT NOT NULL COMMENT '报表定义ID',
  report_code VARCHAR(64) NOT NULL COMMENT '报表编码',
  report_name VARCHAR(128) NOT NULL COMMENT '报表名称',
  category VARCHAR(32) NOT NULL COMMENT 'INVENTORY/OUTBOUND/INBOUND/FINANCE/CUSTOM',
  data_source VARCHAR(128) NOT NULL COMMENT '数据源口径(外接BI数据集/视图)',
  bi_url VARCHAR(255) DEFAULT NULL COMMENT '外接BI看板链接',
  export_template VARCHAR(128) NOT NULL COMMENT '导出模板编码',
  params_json VARCHAR(512) DEFAULT NULL COMMENT '查询参数模板(JSON)',
  status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE启用/DISABLED停用',
  remark VARCHAR(255) DEFAULT NULL,
  request_id VARCHAR(64) DEFAULT NULL,
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_report_code (report_code),
  KEY idx_report_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='自定义报表定义目录(V5.6 M13-14,不自研设计器)';

-- ---------- 19. 报表导出记录（只追加，无 deleted） ----------
CREATE TABLE IF NOT EXISTS wms_report_export_log (
  id BIGINT NOT NULL COMMENT '导出ID',
  report_code VARCHAR(64) NOT NULL COMMENT '报表编码',
  export_format VARCHAR(16) NOT NULL DEFAULT 'CSV' COMMENT 'CSV/XLSX(模板口径)',
  file_name VARCHAR(128) NOT NULL COMMENT '导出文件名',
  row_count INT NOT NULL DEFAULT 0 COMMENT '导出行数',
  template_code VARCHAR(128) DEFAULT NULL COMMENT '使用的导出模板',
  exported_by VARCHAR(64) DEFAULT NULL,
  exported_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  KEY idx_report_export_code (report_code, exported_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='报表导出记录(V5.6 M13-14,只追加)';

-- ---------- 20. 中文种子数据（全部模拟口径，不动真实库存与流水） ----------
INSERT IGNORE INTO wms_device
  (id, device_code, device_name, device_type, warehouse_id, location_id, connection_type, address,
   protocol_code, status, simulated, last_heartbeat, remark, create_by)
VALUES
  (560001, 'DEV-PRT-LABEL-01', '1号标签打印机', 'PRINTER', 1001, 1001, 'USB', 'USB001',
   'SIM-ESC-POS-V1', 'ONLINE', 1, NOW(), '示范：与 wms_printer.PRT-LABEL-01 关联', 'admin'),
  (560002, 'DEV-PRT-A4-01', '1号A4打印机', 'PRINTER', 1001, NULL, 'NET', '192.168.1.50:9100',
   'SIM-PCL-V1', 'ONLINE', 1, NOW(), '示范：与 wms_printer.PRT-A4-01 关联', 'admin'),
  (560003, 'DEV-VOICE-01', '1号语音拣货终端', 'VOICE', 1001, 1002, 'SIMULATED', 'SIM-VOICE-01',
   'SIM-VOICE-V1', 'ONLINE', 1, NOW(), '示范：模拟语音播报与复诵', 'admin'),
  (560004, 'DEV-PTL-CTRL-01', '1号电子标签控制器', 'PTL_CONTROLLER', 1001, 1003, 'SIMULATED', 'SIM-PTL-01',
   'SIM-PTL-V1', 'ONLINE', 1, NOW(), '示范：模拟点亮/确认协议', 'admin'),
  (560005, 'DEV-RFID-01', '1号RFID读写器', 'RFID_READER', 1001, 1004, 'SIMULATED', 'SIM-RFID-01',
   'SIM-RFID-V1', 'ONLINE', 1, NOW(), '示范：模拟 EPC 读写', 'admin'),
  (560006, 'DEV-SCALE-01', '1号电子秤', 'SCALE', 1001, 1005, 'SIMULATED', 'SIM-SCALE-01',
   'SIM-SCALE-V1', 'ONLINE', 1, NOW(), '示范：模拟称重读数替换人工录入', 'admin'),
  (560007, 'DEV-TEMP-CHILL-01', '冷藏区温度采集器', 'TEMP_SENSOR', 1001, 1001, 'SIMULATED', 'SIM-TEMP-CHILL',
   'SIM-TEMP-V1', 'ONLINE', 1, NOW(), '示范：冷藏温区库位温度采集', 'admin'),
  (560008, 'DEV-TEMP-FROZEN-01', '冷冻区温度采集器', 'TEMP_SENSOR', 1001, 1002, 'SIMULATED', 'SIM-TEMP-FROZEN',
   'SIM-TEMP-V1', 'OFFLINE', 1, NULL, '示范：离线待硬件联调', 'admin');

INSERT IGNORE INTO wms_device_usage_log
  (id, device_id, device_code, task_type, task_no, biz_no, start_time, end_time, duration_sec, operator)
VALUES
  (560201, 560003, 'DEV-VOICE-01', 'VOICE', 'VP-SEED-1', 'PICK-SEED-1',
   DATE_ADD(NOW(), INTERVAL -2 HOUR), DATE_ADD(NOW(), INTERVAL -1 HOUR), 3600, 'admin'),
  (560202, 560004, 'DEV-PTL-CTRL-01', 'PTL', 'PTL-SEED-1', 'SORT-SEED-1',
   DATE_ADD(NOW(), INTERVAL -1 HOUR), DATE_ADD(NOW(), INTERVAL -50 MINUTE), 600, 'admin');

INSERT IGNORE INTO wms_voice_pick_session
  (id, session_no, pick_task_no, device_id, warehouse_id, status, step_no, total_steps, confirmed_qty, create_by)
VALUES
  (560301, 'VP-SEED-1', 'PICK-SEED-1', 560003, 1001, 'DONE', 2, 2, 10, 'admin');

INSERT IGNORE INTO wms_voice_pick_step
  (id, session_no, step_no, instruction, expected_code, spoken_code, qty, status, confirmed_at)
VALUES
  (560311, 'VP-SEED-1', 1, '请前往 A-01-01 库位，拣取 6 件，复诵库位码', 'A-01-01', 'A-01-01', 6, 'CONFIRMED', NOW()),
  (560312, 'VP-SEED-1', 2, '请前往 A-01-02 库位，拣取 4 件，复诵库位码', 'A-01-02', 'A-01-02', 4, 'CONFIRMED', NOW());

INSERT IGNORE INTO wms_ptl_tag
  (id, tag_code, device_id, warehouse_id, location_id, status, pick_qty, confirmed_qty, create_by)
VALUES
  (560401, 'PTL-A0101', 560004, 1001, 1001, 'IDLE', 0, 0, 'admin'),
  (560402, 'PTL-A0102', 560004, 1001, 1002, 'IDLE', 0, 0, 'admin'),
  (560403, 'PTL-A0103', 560004, 1001, 1003, 'IDLE', 0, 0, 'admin');

INSERT IGNORE INTO wms_ptl_signal_log
  (id, tag_code, signal_type, protocol, payload, task_no, request_id, operator)
VALUES
  (560411, 'PTL-A0101', 'LIGHT', 'SIM-PTL-V1', '{"qty":6,"locationId":1001}', 'PTL-SEED-1', 'seed-ptl-light-1', 'admin'),
  (560412, 'PTL-A0101', 'CONFIRM', 'SIM-PTL-V1', '{"qty":6}', 'PTL-SEED-1', 'seed-ptl-confirm-1', 'admin');

INSERT IGNORE INTO wms_rfid_read_log
  (id, device_id, reader_code, epc, sku_id, batch_no, location_id, action, unknown_epc, request_id, operator)
VALUES
  (560501, 560005, 'DEV-RFID-01', 'EPC-300833B2DDD9014000000001', 1001, 'SEED-BATCH', 1001, 'READ', 0, 'seed-rfid-1', 'admin');

INSERT IGNORE INTO wms_scale_reading_log
  (id, device_id, scale_code, gross_weight, tare_weight, net_weight, unit, stable, biz_no, request_id, operator)
VALUES
  (560601, 560006, 'DEV-SCALE-01', 12.500, 2.500, 10.000, 'kg', 1, 'VAS-SEED-LABEL', 'seed-scale-1', 'admin');

INSERT IGNORE INTO wms_sort_wall
  (id, wall_code, wall_name, warehouse_id, slot_count, status, remark, create_by)
VALUES
  (560701, 'WALL-01', '1号播种墙', 1001, 8, 'ACTIVE', '示范：电子标签播种墙', 'admin');

INSERT IGNORE INTO wms_sort_task
  (id, task_no, wall_id, wave_no, sku_id, plan_qty, sorted_qty, status, create_by)
VALUES
  (560711, 'SORT-SEED-1', 560701, 'WAVE-SEED-1', 1001, 10, 6, 'SORTING', 'admin');

INSERT IGNORE INTO wms_sort_task_slot
  (id, task_no, slot_no, tag_code, order_no, sku_id, plan_qty, confirmed_qty, status)
VALUES
  (560721, 'SORT-SEED-1', 1, 'PTL-A0101', 'OUT-SEED-1', 1001, 6, 6, 'CONFIRMED'),
  (560722, 'SORT-SEED-1', 2, 'PTL-A0102', 'OUT-SEED-2', 1001, 4, 0, 'PENDING');

INSERT IGNORE INTO wms_temp_threshold
  (id, warehouse_id, temp_zone, min_temp, max_temp, enabled, remark, create_by)
VALUES
  (560801, 1001, 'CHILL', 2.00, 8.00, 1, '示范配置：冷藏 2~8℃（客户实际口径须复核）', 'admin'),
  (560802, 1001, 'FROZEN', -25.00, -18.00, 1, '示范配置：冷冻 -25~-18℃（客户实际口径须复核）', 'admin');

INSERT IGNORE INTO wms_temp_sample_log
  (id, device_id, sensor_code, warehouse_id, location_id, temp_zone, temperature,
   threshold_min, threshold_max, alarm_flag, sampled_at, request_id, operator)
VALUES
  (560811, 560007, 'DEV-TEMP-CHILL-01', 1001, 1001, 'CHILL', 4.50, 2.00, 8.00, 0,
   DATE_ADD(NOW(), INTERVAL -1 HOUR), 'seed-temp-1', 'admin'),
  (560812, 560007, 'DEV-TEMP-CHILL-01', 1001, 1001, 'CHILL', 10.20, 2.00, 8.00, 1,
   NOW(), 'seed-temp-2', 'admin');

INSERT IGNORE INTO wms_hazmat_material
  (id, sku_id, hazmat_class, qualification_no, qualification_expire, storage_zone, is_allowed, remark, create_by)
VALUES
  (560901, 1001, 'FLAMMABLE', 'HAZ-SEED-001', DATE_ADD(CURDATE(), INTERVAL 180 DAY), 'HAZ-A', 1,
   '示范配置：易燃品需资质与专属分区（客户实际口径须复核）', 'admin'),
  (560902, 1002, 'OXIDIZER', 'HAZ-SEED-002', DATE_ADD(CURDATE(), INTERVAL 180 DAY), 'HAZ-B', 1,
   '示范配置：氧化剂独立分区，与易燃品禁忌', 'admin');

INSERT IGNORE INTO wms_hazmat_incompatibility
  (id, class_a, class_b, rule_desc, enabled, create_by)
VALUES
  (560911, 'FLAMMABLE', 'OXIDIZER', '示范禁忌：易燃品与氧化剂不得同区存放', 1, 'admin'),
  (560912, 'TOXIC', 'FLAMMABLE', '示范禁忌：有毒品与易燃品不得同区存放', 1, 'admin');

INSERT IGNORE INTO wms_archive_record
  (id, archive_no, archive_year, source_table, row_count, min_txn_time, max_txn_time,
   checksum, storage_ref, status, reconcile_summary, create_by)
VALUES
  (561001, 'ARC-2025-INV-TXN', 2025, 'wms_inventory_txn', 1200,
   '2025-01-01 00:00:00', '2025-12-31 23:59:59', 'SIM-SHA256-2025', 'sim://archive/2025/wms_inventory_txn',
   'VERIFIED', '归档后 qty_after-qty_before=qty_change 口径不变（模拟样本）', 'admin');

INSERT IGNORE INTO wms_archive_sample_txn
  (id, archive_no, source_txn_id, biz_key, qty_before, qty_change, qty_after, txn_time, ref_order_no)
VALUES
  (561011, 'ARC-2025-INV-TXN', 900001, '1001/1001/1001/1001/ARCH-2025', 100.000, 20.000, 120.000,
   '2025-06-15 10:00:00', 'IN-ARCH-1'),
  (561012, 'ARC-2025-INV-TXN', 900002, '1001/1001/1001/1001/ARCH-2025', 120.000, -5.000, 115.000,
   '2025-06-16 10:00:00', 'OUT-ARCH-1');

INSERT IGNORE INTO wms_report_definition
  (id, report_code, report_name, category, data_source, bi_url, export_template, params_json, status, create_by)
VALUES
  (561101, 'RPT-INV-AGING', '库存库龄分析(外接BI)', 'INVENTORY', 'bi_dataset.inventory_aging',
   'https://bi.example.invalid/dashboard/inventory-aging', 'TPL-INV-AGING-CSV',
   '{"warehouseId":"#warehouseId#","asOfDate":"#asOfDate#"}', 'ACTIVE', 'admin'),
  (561102, 'RPT-OUT-DAILY', '出库日报(外接BI)', 'OUTBOUND', 'bi_dataset.outbound_daily',
   'https://bi.example.invalid/dashboard/outbound-daily', 'TPL-OUT-DAILY-CSV',
   '{"warehouseId":"#warehouseId#","date":"#date#"}', 'ACTIVE', 'admin'),
  (561103, 'RPT-DEV-UTIL', '设备利用率月报', 'CUSTOM', 'wms_device_usage_log',
   NULL, 'TPL-DEV-UTIL-CSV', '{"month":"#month#"}', 'ACTIVE', 'admin');

INSERT IGNORE INTO wms_report_export_log
  (id, report_code, export_format, file_name, row_count, template_code, exported_by)
VALUES
  (561111, 'RPT-INV-AGING', 'CSV', 'RPT-INV-AGING-202512.csv', 36, 'TPL-INV-AGING-CSV', 'admin');

-- ---------- 21. 权限点与菜单（501001~501003，授 role 2/3/4） ----------
INSERT IGNORE INTO sys_menu (id, parent_id, name, path, component, perms, type, sort, status, deleted) VALUES
  (501001, 0, 'V5.6 设备档案与利用率', '/v56/device', 'v56/Device', 'wms:v5:device', 1, 901, 1, 0),
  (501002, 0, 'V5.6 模拟硬件作业', '/v56/hardware', 'v56/Hardware', 'wms:v5:hardware', 1, 902, 1, 0),
  (501003, 0, 'V5.6 行业扩展', '/v56/industry', 'v56/Industry', 'wms:v5:industry', 1, 903, 1, 0);

INSERT IGNORE INTO sys_role_menu (role_id, menu_id) VALUES
  (2, 501001), (2, 501002), (2, 501003),
  (3, 501001), (3, 501002), (3, 501003),
  -- role 4（货主操作员）仅可读设备档案与利用率，不能执行硬件模拟作业/行业配置，供 fail-closed 验证
  (4, 501001);

-- ---------- 22. 2D 库位图坐标补齐（M14-5：V1.0 种子库位缺 row_no/col_no/layer_no，幂等补） ----------
UPDATE wms_location l
JOIN (
  SELECT id, ROW_NUMBER() OVER (ORDER BY id) AS rn
  FROM wms_location
  WHERE warehouse_id = 1001 AND deleted = 0
    AND (row_no IS NULL OR col_no IS NULL OR layer_no IS NULL)
) x ON x.id = l.id
SET l.row_no = ((x.rn - 1) DIV 10) + 1,
    l.col_no = ((x.rn - 1) MOD 10) + 1,
    l.layer_no = 1,
    l.update_time = NOW();
