-- V3.2.1：F-03 面单 / 装箱单标签模板（复用 V3.1 wms_label_template，新增 SHIPPING / PACKAGE 类型）
INSERT INTO wms_label_template
  (id, template_code, template_name, doc_type, width_mm, height_mm, content, field_spec, status)
SELECT 320004, 'TPL-SHIPPING', '出库面单', 'SHIPPING', 100, 60,
  '<div class="wms-label"><strong>面单 ${orderNo}</strong><div>承运商：${carrier}</div><div>运单号：${trackingNo}</div><div>封签：${sealNo}</div><div>车牌：${vehicleNo}</div></div>',
  '["orderNo","carrier","trackingNo","sealNo","vehicleNo"]', 1
WHERE NOT EXISTS (SELECT 1 FROM wms_label_template WHERE template_code = 'TPL-SHIPPING');

INSERT INTO wms_label_template
  (id, template_code, template_name, doc_type, width_mm, height_mm, content, field_spec, status)
SELECT 320005, 'TPL-PACKAGE', '装箱单', 'PACKAGE', 80, 50,
  '<div class="wms-label"><strong>箱号 ${packageNo}</strong><div>出库单：${orderNo}</div><div>理论重量：${theoryWeight} kg</div><div>实测重量：${actualWeight} kg</div><div>打包人：${operator}</div></div>',
  '["packageNo","orderNo","theoryWeight","actualWeight","operator"]', 1
WHERE NOT EXISTS (SELECT 1 FROM wms_label_template WHERE template_code = 'TPL-PACKAGE');
