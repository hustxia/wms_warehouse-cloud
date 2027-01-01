-- WMS V5.5：对外集成与通知通道（10 条排期条目，适配器 + 模拟通道 + 退货出库）
--   对接方档案  ：wms_v55_partner（app_code 外键引用 V3.3 wms_open_app）
--   统一集成单  ：wms_v55_integration_doc（映射复用 V3.3 wms_open_order_map，回传复用 wms_open_callback_task）
--   通知模板/送达：wms_v55_message_template（M2-10 通道侧：IN_SITE/EMAIL/SMS）
--                 wms_v55_notify_delivery（M17-13 只追加，无 deleted）
--   TMS 轨迹    ：wms_v55_tms_trace（只追加，无 deleted；承运商档案来自 V5.2 wms_carrier）
--   SOAP 日志   ：wms_v55_soap_log（只追加，无 deleted；仅老 ERP 场景独立适配层）
--   退货出库    ：wms_v55_return_out_order（M4-4 退供/退客户，与 V5.1 换货出库并列）
--   权限点      ：sys_menu 500901~500903（wms:v5:integration / wms:v5:notify / wms:v5:returnout）授 role 2/3/4
-- 由 scripts/db-migrate.sh 执行（默认库 wms_warehouse）；可重复跑（CREATE TABLE IF NOT EXISTS + INSERT IGNORE）。
-- 铁律：只 CREATE TABLE IF NOT EXISTS / INSERT IGNORE；不含任何库存数量写——库存变动只经 InventoryCoreService。

-- ---------- 1. 开放应用凭证补齐（复用 V3.3 wms_open_app，不新增凭证机制） ----------
INSERT IGNORE INTO wms_open_app
  (id, app_code, app_name, app_type, app_key, app_secret, warehouse_id, callback_mode, status, remark, deleted)
VALUES
  (550001, 'APP-V55-ERP',    'V5.5 ERP 适配',    'ERP',   'ak-v55-erp',    'sk-v55-erp-secret',    1001, 'PULL', 1, 'V5.5 M15-1 采购入库与主数据同步', 0),
  (550002, 'APP-V55-OMS',    'V5.5 OMS 适配',    'OMS',   'ak-v55-oms',    'sk-v55-oms-secret',    1001, 'PULL', 1, 'V5.5 M15-2 订单下发与状态回传', 0),
  (550003, 'APP-V55-TMS',    'V5.5 TMS 适配',    'TMS',   'ak-v55-tms',    'sk-v55-tms-secret',    1001, 'PULL', 1, 'V5.5 M15-3 发运面单与轨迹回传', 0),
  (550004, 'APP-V55-SRM',    'V5.5 SRM 适配',    'SRM',   'ak-v55-srm',    'sk-v55-srm-secret',    1001, 'PULL', 1, 'V5.5 M15-5 预约与 ASN', 0),
  (550005, 'APP-V55-ECOM',   'V5.5 电商平台适配', 'ECOM',  'ak-v55-ecom',   'sk-v55-ecom-secret',   1001, 'PULL', 1, 'V5.5 M15-6 平台订单与发货回传', 0),
  (550006, 'APP-V55-STORE',  'V5.5 门店系统适配', 'STORE', 'ak-v55-store',  'sk-v55-store-secret',  1001, 'PULL', 1, 'V5.5 M15-7 门店补货与调拨单', 0),
  (550007, 'APP-V55-SOAP',   'V5.5 SOAP 适配',   'SOAP',  'ak-v55-soap',   'sk-v55-soap-secret',   1001, 'PULL', 1, 'V5.5 M15-12 老 ERP SOAP 按需接入', 0),
  (550008, 'APP-V55-NOTIFY', 'V5.5 通知通道',    'NOTIFY','ak-v55-notify', 'sk-v55-notify-secret', 1001, 'PULL', 1, 'V5.5 M17-13/M2-10 邮件短信模拟通道', 0),
  (550009, 'APP-V55-RETURN', 'V5.5 退货出库',    'RETURN','ak-v55-return', 'sk-v55-return-secret', 1001, 'PULL', 1, 'V5.5 M4-4 退供与退客户出库', 0);

-- ---------- 2. 对接方档案（独立适配层的注册中心） ----------
CREATE TABLE IF NOT EXISTS wms_v55_partner (
  id BIGINT NOT NULL COMMENT '对接方ID',
  app_code VARCHAR(64) NOT NULL COMMENT '应用编码(V3.3 wms_open_app.app_code)',
  partner_name VARCHAR(128) NOT NULL COMMENT '对接方名称',
  partner_type VARCHAR(16) NOT NULL COMMENT 'ERP/OMS/TMS/SRM/ECOM/STORE/SOAP/NOTIFY/RETURN',
  adapter_class VARCHAR(128) NOT NULL COMMENT '独立适配器类名',
  doc_types VARCHAR(255) NOT NULL COMMENT '支持的单据类型逗号分隔',
  callback_mode VARCHAR(8) NOT NULL DEFAULT 'PULL' COMMENT 'PULL/PUSH(复用 V3.3 回传语义)',
  callback_url VARCHAR(512) DEFAULT NULL COMMENT 'PUSH 目标地址',
  status TINYINT NOT NULL DEFAULT 1 COMMENT '1启用/0停用',
  remark VARCHAR(255) DEFAULT NULL,
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_v55_partner_app (app_code),
  CONSTRAINT fk_v55_partner_app FOREIGN KEY (app_code) REFERENCES wms_open_app (app_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='V5.5 对接方档案与适配层注册';

-- ---------- 3. 统一集成单据主表 ----------
CREATE TABLE IF NOT EXISTS wms_v55_integration_doc (
  id BIGINT NOT NULL COMMENT '集成单据ID',
  doc_no VARCHAR(64) NOT NULL COMMENT 'WMS 集成单号 V55-...',
  app_code VARCHAR(64) NOT NULL COMMENT '对接方应用编码',
  doc_type VARCHAR(16) NOT NULL COMMENT 'ERP_PURCHASE_IN/ERP_MASTER/OMS_ORDER/TMS_SHIPMENT/SRM_APPOINT/SRM_ASN/ECOM_ORDER/STORE_REPLENISH/STORE_TRANSFER/SOAP_LEGACY_IN/RETURN_OUT_SUP/RETURN_OUT_CUST',
  ext_order_no VARCHAR(64) NOT NULL COMMENT '对接方外部单号',
  payload_hash VARCHAR(64) NOT NULL COMMENT '首次推送内容 SHA-256 摘要',
  request_id VARCHAR(64) NOT NULL COMMENT '首次推送幂等键',
  status VARCHAR(16) NOT NULL DEFAULT 'RECEIVED' COMMENT 'RECEIVED/ACCEPTED/DONE/REJECTED/CANCELLED',
  warehouse_id BIGINT DEFAULT NULL COMMENT '仓库ID',
  owner_id BIGINT DEFAULT NULL COMMENT '货主ID',
  sku_id BIGINT DEFAULT NULL COMMENT '主SKU(有库存动作时必填)',
  location_id BIGINT DEFAULT NULL COMMENT '库位(有库存动作时必填)',
  batch_no VARCHAR(64) NOT NULL DEFAULT '' COMMENT '批次',
  qty DECIMAL(14,3) DEFAULT NULL COMMENT '数量(有库存动作时必填)',
  partner_code VARCHAR(64) DEFAULT NULL COMMENT '供应商/承运商/客户/门店/平台编码',
  wms_doc_id BIGINT DEFAULT NULL COMMENT '落点 WMS 单据ID(或本集成单ID)',
  wms_doc_no VARCHAR(64) DEFAULT NULL COMMENT '落点 WMS 单据号',
  waybill_no VARCHAR(64) DEFAULT NULL COMMENT 'TMS/电商面单号',
  ext_status VARCHAR(32) DEFAULT NULL COMMENT '最近一次回传状态',
  payload TEXT COMMENT '标准化载荷(JSON)',
  remark VARCHAR(255) DEFAULT NULL,
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_v55_doc_no (doc_no),
  KEY idx_v55_doc_ext (app_code, ext_order_no, doc_type),
  KEY idx_v55_doc_status (status),
  KEY idx_v55_doc_waybill (waybill_no),
  CONSTRAINT fk_v55_doc_partner FOREIGN KEY (app_code) REFERENCES wms_v55_partner (app_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='V5.5 对外集成单据主表';

-- ---------- 4. 通知模板（M2-10：站内信已有 V3.2，补 EMAIL/SMS 两条通道与模板） ----------
CREATE TABLE IF NOT EXISTS wms_v55_message_template (
  id BIGINT NOT NULL COMMENT '模板ID',
  template_code VARCHAR(64) NOT NULL COMMENT '模板编码',
  template_name VARCHAR(128) NOT NULL COMMENT '模板名称',
  channel VARCHAR(16) NOT NULL COMMENT 'IN_SITE/EMAIL/SMS',
  title VARCHAR(128) NOT NULL COMMENT '标题/短信签名前缀',
  content VARCHAR(1024) NOT NULL COMMENT '模板内容，支持 ${key} 占位符',
  status TINYINT NOT NULL DEFAULT 1 COMMENT '1启用/0停用',
  remark VARCHAR(255) DEFAULT NULL,
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_v55_tpl_channel (template_code, channel),
  KEY idx_v55_tpl_channel (channel)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='V5.5 通知模板(站内信/邮件/短信)';

-- ---------- 5. 通知送达记录（M17-13：只追加，无 deleted 列） ----------
CREATE TABLE IF NOT EXISTS wms_v55_notify_delivery (
  id BIGINT NOT NULL COMMENT '送达记录ID',
  delivery_no VARCHAR(64) NOT NULL COMMENT '送达流水号',
  channel VARCHAR(16) NOT NULL COMMENT 'EMAIL/SMS',
  template_code VARCHAR(64) NOT NULL COMMENT '模板编码',
  receiver VARCHAR(256) NOT NULL COMMENT '收件邮箱/手机号',
  title VARCHAR(128) NOT NULL COMMENT '渲染后标题',
  content VARCHAR(1024) NOT NULL COMMENT '渲染后内容',
  status VARCHAR(16) NOT NULL DEFAULT 'SENT' COMMENT 'SENT/DELIVERED/FAILED(模拟通道)',
  provider VARCHAR(64) NOT NULL DEFAULT 'MOCK-GATEWAY' COMMENT '通道提供方:MOCK-GATEWAY',
  mock_message_id VARCHAR(64) DEFAULT NULL COMMENT '模拟网关消息ID',
  request_id VARCHAR(64) NOT NULL COMMENT '幂等键',
  ref_doc_no VARCHAR(64) DEFAULT NULL COMMENT '关联业务单号',
  error_msg VARCHAR(512) DEFAULT NULL,
  operator VARCHAR(64) DEFAULT NULL,
  operated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_v55_delivery_no (delivery_no),
  UNIQUE KEY uk_v55_delivery_req (request_id),
  KEY idx_v55_delivery_channel (channel, status, operated_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='V5.5 邮件/短信送达记录(只追加)';

-- ---------- 6. TMS 轨迹回传（只追加，无 deleted 列；承运商档案来自 V5.2） ----------
CREATE TABLE IF NOT EXISTS wms_v55_tms_trace (
  id BIGINT NOT NULL COMMENT '轨迹ID',
  trace_no VARCHAR(64) NOT NULL COMMENT '轨迹编号',
  doc_id BIGINT DEFAULT NULL COMMENT '关联集成单据ID',
  waybill_no VARCHAR(64) NOT NULL COMMENT '运单号',
  carrier_code VARCHAR(64) NOT NULL COMMENT '承运商编码(wms_carrier)',
  trace_status VARCHAR(32) NOT NULL COMMENT 'CREATED/PICKED_UP/IN_TRANSIT/DELIVERED/EXCEPTION',
  trace_location VARCHAR(128) DEFAULT NULL COMMENT '轨迹地点',
  trace_time DATETIME NOT NULL COMMENT '轨迹时间',
  remark VARCHAR(255) DEFAULT NULL,
  operator VARCHAR(64) DEFAULT NULL,
  operated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_v55_trace_no (trace_no),
  UNIQUE KEY uk_v55_trace_event (waybill_no, trace_status, trace_time),
  KEY idx_v55_trace_waybill (waybill_no, trace_time),
  CONSTRAINT fk_v55_trace_doc FOREIGN KEY (doc_id) REFERENCES wms_v55_integration_doc (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='V5.5 TMS 发运轨迹回传(只追加)';

-- ---------- 7. SOAP 调用日志（M15-12：只追加，无 deleted 列） ----------
CREATE TABLE IF NOT EXISTS wms_v55_soap_log (
  id BIGINT NOT NULL COMMENT 'SOAP 日志ID',
  soap_no VARCHAR(64) NOT NULL COMMENT 'SOAP 调用编号',
  doc_id BIGINT DEFAULT NULL COMMENT '关联集成单据ID',
  soap_action VARCHAR(128) NOT NULL COMMENT 'SOAPAction',
  request_xml TEXT NOT NULL COMMENT '请求 SOAP Envelope',
  response_xml TEXT NOT NULL COMMENT '响应 SOAP Envelope',
  status VARCHAR(16) NOT NULL COMMENT 'SUCCESS/REJECTED',
  request_id VARCHAR(64) NOT NULL COMMENT '幂等键',
  operator VARCHAR(64) DEFAULT NULL,
  operated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_v55_soap_no (soap_no),
  KEY idx_v55_soap_req (request_id),
  CONSTRAINT fk_v55_soap_doc FOREIGN KEY (doc_id) REFERENCES wms_v55_integration_doc (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='V5.5 老 ERP SOAP 适配日志(只追加)';

-- ---------- 8. 退货出库单（M4-4：退供/退客户，与 V5.1 换货出库并列） ----------
CREATE TABLE IF NOT EXISTS wms_v55_return_out_order (
  id BIGINT NOT NULL COMMENT '退货出库单ID',
  return_no VARCHAR(64) NOT NULL COMMENT '退货出库单号 RO-...',
  doc_id BIGINT DEFAULT NULL COMMENT '关联集成单据ID',
  return_type VARCHAR(16) NOT NULL COMMENT 'SUPPLIER退供应商/CUSTOMER退回客户',
  status VARCHAR(16) NOT NULL DEFAULT 'CREATED' COMMENT 'CREATED/APPROVED/DONE/CANCELLED',
  source_order_no VARCHAR(64) DEFAULT NULL COMMENT '来源单据号',
  partner_code VARCHAR(64) DEFAULT NULL COMMENT '供应商编码/客户编码(V5.2档案)',
  ext_order_no VARCHAR(64) DEFAULT NULL COMMENT '对接方外部单号',
  warehouse_id BIGINT NOT NULL COMMENT '仓库ID',
  owner_id BIGINT NOT NULL COMMENT '货主ID',
  sku_id BIGINT NOT NULL COMMENT 'SKU',
  batch_no VARCHAR(64) NOT NULL DEFAULT '' COMMENT '批次',
  location_id BIGINT NOT NULL COMMENT '库位',
  qty DECIMAL(14,3) NOT NULL COMMENT '退货出库数量',
  txn_type VARCHAR(24) NOT NULL COMMENT 'RETURN_SUPPLIER_OUT/RETURN_CUSTOMER_OUT',
  inventory_id BIGINT DEFAULT NULL COMMENT '扣减的库存行ID',
  remark VARCHAR(255) DEFAULT NULL,
  request_id VARCHAR(64) DEFAULT NULL,
  create_by VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) DEFAULT NULL,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_v55_return_no (return_no),
  KEY idx_v55_return_status (status),
  KEY idx_v55_return_type (return_type),
  CONSTRAINT fk_v55_return_doc FOREIGN KEY (doc_id) REFERENCES wms_v55_integration_doc (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='V5.5 退货出库单(退供/退客户,M4-4)';

-- ---------- 9. 种子：对接方档案（外键自洽，引用第 1 步 wms_open_app） ----------
INSERT IGNORE INTO wms_v55_partner
  (id, app_code, partner_name, partner_type, adapter_class, doc_types, callback_mode, status, remark, create_by)
VALUES
  (550100, 'APP-V55-ERP',    'ERP 企业资源计划',   'ERP',    'V55ErpAdapter',       'ERP_PURCHASE_IN,ERP_MASTER',        'PULL', 1, 'M15-1 采购入库单+主数据同步，映射复用 wms_open_order_map', 'admin'),
  (550101, 'APP-V55-OMS',    'OMS 订单管理',       'OMS',    'V55OmsAdapter',       'OMS_ORDER',                         'PULL', 1, 'M15-2 订单下发+状态回传', 'admin'),
  (550102, 'APP-V55-TMS',    'TMS 运输管理',       'TMS',    'V55TmsAdapter',       'TMS_SHIPMENT',                      'PULL', 1, 'M15-3 发运单/面单/轨迹回传，承运商来自 V5.2', 'admin'),
  (550103, 'APP-V55-SRM',    'SRM 供应商协同',     'SRM',    'V55SrmAdapter',       'SRM_APPOINT,SRM_ASN',               'PULL', 1, 'M15-5 预约与 ASN，依赖 V5.2 供应商档案', 'admin'),
  (550104, 'APP-V55-ECOM',   '电商平台',           'ECOM',   'V55EcomAdapter',      'ECOM_ORDER',                        'PULL', 1, 'M15-6 平台订单与发货回传', 'admin'),
  (550105, 'APP-V55-STORE',  '门店系统',           'STORE',  'V55StoreAdapter',     'STORE_REPLENISH,STORE_TRANSFER',    'PULL', 1, 'M15-7 门店补货/调拨单', 'admin'),
  (550106, 'APP-V55-SOAP',   '老 ERP WebService',  'SOAP',   'V55SoapAdapter',      'SOAP_LEGACY_IN',                    'PULL', 1, 'M15-12 仅老 ERP 场景按需实现，独立适配层', 'admin'),
  (550107, 'APP-V55-NOTIFY', '邮件/短信通知通道',  'NOTIFY', 'V55NotifyAdapter',    'NOTIFY_SEND',                       'PULL', 1, 'M17-13/M2-10 模拟通道+模板+送达记录', 'admin'),
  (550108, 'APP-V55-RETURN', '退货出库',           'RETURN', 'V55ReturnOutAdapter', 'RETURN_OUT_SUP,RETURN_OUT_CUST',    'PULL', 1, 'M4-4 退供/退客户两类单据', 'admin');

-- ---------- 10. 种子：模板（IN_SITE 站内信 + EMAIL/SMS 两条新通道） ----------
INSERT IGNORE INTO wms_v55_message_template
  (id, template_code, template_name, channel, title, content, status, remark, create_by)
VALUES
  (550201, 'TPL_STOCK_ALERT',   '库存不足预警',   'IN_SITE', '库存预警：${skuCode}', 'SKU ${skuCode} 可用量 ${available} 低于阈值 ${threshold}', 1, 'V3.2 站内信通道', 'admin'),
  (550202, 'TPL_STOCK_ALERT',   '库存不足预警',   'EMAIL',   '【WMS预警】库存不足：${skuCode}', '您好，SKU ${skuCode} 当前可用量 ${available}，低于阈值 ${threshold}，请及时补货。', 1, '示范邮件模板', 'admin'),
  (550203, 'TPL_STOCK_ALERT',   '库存不足预警',   'SMS',     '【云仓WMS】库存预警', 'SKU ${skuCode} 可用量 ${available} 低于阈值 ${threshold}，请补货。', 1, '示范短信模板', 'admin'),
  (550204, 'TPL_ORDER_SHIPPED', '订单发货通知',   'EMAIL',   '【WMS发货】订单 ${extOrderNo} 已发运', '订单 ${extOrderNo} 已发运，运单号 ${waybillNo}，承运商 ${carrierCode}。', 1, 'OMS/电商发货回传模板', 'admin'),
  (550205, 'TPL_ORDER_SHIPPED', '订单发货通知',   'SMS',     '【云仓WMS】订单已发货', '订单 ${extOrderNo} 已发运，运单号 ${waybillNo}。', 1, 'OMS/电商发货回传模板', 'admin'),
  (550206, 'TPL_RETURN_OUT',    '退货出库通知',   'EMAIL',   '【WMS退货】${returnNo} 已出库', '退货单 ${returnNo}（类型 ${returnType}）已出库，数量 ${qty}。', 1, 'M4-4 退货出库通知', 'admin');

-- ---------- 11. 种子：示范集成单 + 映射（与 wms_open_order_map / 回传任务自洽） ----------
INSERT IGNORE INTO wms_v55_integration_doc
  (id, doc_no, app_code, doc_type, ext_order_no, payload_hash, request_id, status,
   warehouse_id, owner_id, partner_code, wms_doc_id, wms_doc_no, ext_status, payload, remark, create_by)
VALUES
  (550301, 'V55-SEED-ERP-IN', 'APP-V55-ERP', 'ERP_PURCHASE_IN', 'ERP-PO-SEED-001',
   'seed-erp-purchase-in-hash', 'seed-v55-erp-purchase-in-1', 'RECEIVED',
   1001, 1001, 'SUP-20260001', 550301, 'V55-SEED-ERP-IN', 'RECEIVED',
   '{"skuId":1001,"qty":10}', '示范：ERP 采购入库单待收货', 'admin'),
  (550302, 'V55-SEED-TMS-SHIP', 'APP-V55-TMS', 'TMS_SHIPMENT', 'TMS-SHIP-SEED-001',
   'seed-tms-shipment-hash', 'seed-v55-tms-shipment-1', 'DONE',
   1001, 1001, 'CAR-20260001', 550302, 'V55-SEED-TMS-SHIP', 'CREATED',
   '{"carrierCode":"CAR-20260001","waybillNo":"WB-SEED-001"}', '示范：TMS 发运交接', 'admin');

INSERT IGNORE INTO wms_open_order_map
  (id, app_code, ext_order_no, doc_type, wms_doc_id, wms_doc_no, ext_status, payload_hash, request_id, remark, create_by, deleted)
VALUES
  (550401, 'APP-V55-ERP', 'ERP-PO-SEED-001', 'ERP_PURCHASE_IN', 550301, 'V55-SEED-ERP-IN', 'RECEIVED', 'seed-erp-purchase-in-hash', 'seed-v55-erp-purchase-in-1', 'V5.5 示范映射', 'admin', 0),
  (550402, 'APP-V55-TMS', 'TMS-SHIP-SEED-001', 'TMS_SHIPMENT', 550302, 'V55-SEED-TMS-SHIP', 'CREATED', 'seed-tms-shipment-hash', 'seed-v55-tms-shipment-1', 'V5.5 示范映射', 'admin', 0);

INSERT IGNORE INTO wms_v55_tms_trace
  (id, trace_no, doc_id, waybill_no, carrier_code, trace_status, trace_location, trace_time, remark, operator)
VALUES
  (550501, 'TR-SEED-001', 550302, 'WB-SEED-001', 'CAR-20260001', 'CREATED', '上海仓', '2026-12-31 10:00:00', '示范：发运单创建', 'admin');

INSERT IGNORE INTO wms_v55_notify_delivery
  (id, delivery_no, channel, template_code, receiver, title, content, status, provider, mock_message_id, request_id, ref_doc_no, operator)
VALUES
  (550601, 'DLV-SEED-001', 'EMAIL', 'TPL_STOCK_ALERT', 'ops@example.com', '【WMS预警】库存不足：SKU1001',
   '您好，SKU 1001 当前可用量 5，低于阈值 10，请及时补货。', 'SENT', 'MOCK-GATEWAY', 'MOCK-SEED-001',
   'seed-v55-notify-1', 'V55-SEED-ERP-IN', 'admin');

INSERT IGNORE INTO wms_v55_soap_log
  (id, soap_no, doc_id, soap_action, request_xml, response_xml, status, request_id, operator)
VALUES
  (550701, 'SOAP-SEED-001', NULL, 'urn:wms:CreatePurchaseIn',
   '<soap:Envelope><soap:Body><PurchaseIn/></soap:Body></soap:Envelope>',
   '<soap:Envelope><soap:Body><PurchaseInResponse><Result>ACCEPTED</Result></soap:Body></soap:Envelope>',
   'SUCCESS', 'seed-v55-soap-1', 'admin');

INSERT IGNORE INTO wms_v55_return_out_order
  (id, return_no, doc_id, return_type, status, source_order_no, partner_code, ext_order_no,
   warehouse_id, owner_id, sku_id, batch_no, location_id, qty, txn_type, remark, create_by)
VALUES
  (550801, 'RO-SEED-SUP', NULL, 'SUPPLIER', 'DONE', 'IN-SEED-1', 'SUP-20260001', 'ERP-RET-SEED-001',
   1001, 1001, 1001, 'V55-SEED', 1001, 1, 'RETURN_SUPPLIER_OUT', '示范：退供应商已出库', 'admin');

-- ---------- 12. 权限点与菜单（sys_menu 500901~500903，授 role 2/3/4） ----------
INSERT IGNORE INTO sys_menu (id, parent_id, name, path, component, perms, type, sort, status, deleted) VALUES
  (500901, 0, 'V5.5 对外集成适配', '/v55/integration', 'v55/Integration', 'wms:v5:integration', 1, 901, 1, 0),
  (500902, 0, 'V5.5 通知通道',     '/v55/notify',      'v55/Notify',      'wms:v5:notify',      1, 902, 1, 0),
  (500903, 0, 'V5.5 退货出库',     '/v55/returnout',   'v55/Returnout',   'wms:v5:returnout',   1, 903, 1, 0);

INSERT IGNORE INTO sys_role_menu (role_id, menu_id) VALUES
  (2, 500901), (2, 500902), (2, 500903),
  (3, 500901), (3, 500902), (3, 500903),
  (4, 500901), (4, 500902), (4, 500903);
