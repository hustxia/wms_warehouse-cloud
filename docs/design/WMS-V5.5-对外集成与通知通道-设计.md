# WMS-V5.5 对外集成与通知通道 设计

> 版本：v1.0　日期：2027-01-01　需求见 `docs/requirements/WMS-V5.5-对外集成与通知通道-需求.md`，计划见 `docs/plans/WMS-V5.5-实现计划.md`

## 1. 口径假设与边界

- **门槛口径（如实记录）**：本轮无真实对接方接口文档/联调环境/幂等键书面口径，无邮件网关与短信通道成本确认；用户确认按 V5.4 示范口径交付「完整适配层 + 模拟通道 + 本地验收」。因此本版是可运行的适配与模拟验收能力，**不宣称已完成真实外部联调**。
- **底座复用**：V3.3 开放接口底座（`wms_open_app` 凭证与 HMAC-SHA256 签名、`wms_open_order_map` 外部单号映射、`wms_open_callback_task` PULL/PUSH 回传、`WmsIdempotentService`）原样复用，V5.5 只写具体对接适配层，不重写底座。
- **三层幂等**：`requestId`（`wms_request_log`）→ `(app_code, ext_order_no, doc_type)`（`wms_open_order_map.uk_ext_order`）→ `payload_hash`（标准化业务载荷 SHA-256）；同单同内容返回 `replayed: true`，同单不同内容拒 `40001`。
- **库存唯一入口**：仅 ERP 采购入库收货（`ERP_PURCHASE_IN`）、门店调拨出库（`STORE_TRANSFER_OUT`）、退货出库（`RETURN_SUPPLIER_OUT`/`RETURN_CUSTOMER_OUT`）四处动库存，全部经 `InventoryCoreService` 并落 `wms_inventory_txn`，`qty_after - qty_before = qty_change`。服务层不加 `@DS`/`@Transactional`，读库存库表显式 `wms_inventory.` 前缀。
- **只追加表**：`wms_v55_notify_delivery` / `wms_v55_tms_trace` / `wms_v55_soap_log` 无 `deleted` 列、无改删端点，查询不拼 `deleted = 0`（坑库 #34）。
- **明确不做**：EDI 报文转换、跨企业结算清分、对接方 UI 定制、真实邮件/短信网关采购与联调。

## 2. 模块与路由归属

| 归属 | 内容 | 路径前缀 | 权限点 |
|---|---|---|---|
| `wms-inventory`（8145） | `V55Controller` + `V55CoreService` + `V55AdapterRegistry` + 9 个独立适配器（均在 `com.wms_warehouse.adapter`）+ `V55SoapXml` | `/wms_inventory/v55/**` | `wms:v5:integration` / `wms:v5:notify` / `wms:v5:returnout` |
| `wms-inventory`（8145） | `V55ApiPerms`（`com.wms_warehouse.common.auth`，遵守不改 `wms-common`） | — | fail-closed，39 端点全覆盖 |
| `wms-gateway`（8100） | 复用 `/wms_inventory/**` 路由；`/open/**` 仍走 V3.3 `OpenApiVerifier` | — | — |
| `wms-web` | `api/wms_v55.js` + `views/v55/{integration,notify,returnout}.vue` + `/v55/*` 路由 | `/v55/*` | — |

## 3. 表结构（迁移待主 agent 串行执行）

迁移脚本 `docs/sql/V5.5__integration_notify.sql`（幂等：全部 `CREATE TABLE IF NOT EXISTS` / `INSERT IGNORE`，中文注释，`utf8mb4`；只追加日志表无 `deleted`）。主库 `wms_warehouse` 新增 7 表，并向 V3.3 `wms_open_app` 补 9 条凭证种子（外键自洽）。

| 表 | 关键列 | 特性 |
|---|---|---|
| `wms_v55_partner` | `app_code/partner_name/partner_type/adapter_class/doc_types/callback_mode/callback_url/status` | `app_code` FK→`wms_open_app(app_code)`；9 条对接方种子 |
| `wms_v55_integration_doc` | `doc_no/app_code/doc_type/ext_order_no/payload_hash/request_id/status/warehouse_id/owner_id/sku_id/location_id/batch_no/qty/partner_code/wms_doc_id/wms_doc_no/waybill_no/ext_status/payload` | `app_code` FK→`wms_v55_partner`；`uk(doc_no)`，`idx(app_code,ext_order_no,doc_type)` |
| `wms_v55_message_template` | `template_code/template_name/channel/title/content/status` | `channel ∈ IN_SITE/EMAIL/SMS`；`uk(template_code,channel)`；6 条种子 |
| `wms_v55_notify_delivery` | `delivery_no/channel/template_code/receiver/title/content/status/provider/mock_message_id/request_id/ref_doc_no/error_msg` | **只追加，无 deleted**；`uk(request_id)`；`MOCK-GATEWAY` |
| `wms_v55_tms_trace` | `trace_no/doc_id/waybill_no/carrier_code/trace_status/trace_location/trace_time` | **只追加，无 deleted**；`doc_id` FK→集成单；`uk(waybill_no,trace_status,trace_time)` |
| `wms_v55_soap_log` | `soap_no/doc_id/soap_action/request_xml/response_xml/status/request_id` | **只追加，无 deleted**；`doc_id` FK→集成单；禁用 XXE |
| `wms_v55_return_out_order` | `return_no/doc_id/return_type/status/source_order_no/partner_code/ext_order_no/warehouse_id/owner_id/sku_id/batch_no/location_id/qty/txn_type/inventory_id` | `doc_id` FK→集成单；状态机 + `CREATED/APPROVED/DONE/CANCELLED` |

权限种子：`sys_menu` 500901~500903（`wms:v5:integration` / `wms:v5:notify` / `wms:v5:returnout`，type=1）授 role 2/3/4。

## 4. 功能设计

| 编号 | 功能点 | 页面/位置 | 字段与操作 | 状态流转 | 验收标准 |
|---|---|---|---|---|---|
| F-01 | M15-1 ERP 集成 | 对外集成适配 | `ERP_PURCHASE_IN` 接收 + `/erp/purchase-in/receive` 收货；`ERP_MASTER` 同步 SKU/供应商/客户/承运商 | `RECEIVED→DONE` | 映射落 `wms_open_order_map`；收货写 `ERP_PURCHASE_IN` 流水；主数据按编码 upsert |
| F-02 | M15-2 OMS 订单接入 | 对外集成适配 | `OMS_ORDER` 下发 + `/oms/status` 回传 + PULL/ACK/replay | `ACCEPTED` + 事件回传 | 回调任务唯一键挡重，可重投不新建 |
| F-03 | M15-3 TMS 发运交接 | 对外集成适配 | `TMS_SHIPMENT` 发运单、`/tms/waybill` 面单、`/tms/trace` 轨迹 | `CREATED→PICKED_UP→IN_TRANSIT→DELIVERED/EXCEPTION` | 承运商校验 V5.2 `wms_carrier`，轨迹只追加、事件去重 |
| F-04 | M15-5 SRM 供应商协同 | 对外集成适配 | `SRM_APPOINT` 预约 + `SRM_ASN`（可带 `appointmentNo`） | `ACCEPTED` | 供应商校验 V5.2 `wms_supplier`，ASN 供应商须与预约一致 |
| F-05 | M15-6 电商平台集成 | 对外集成适配 | `ECOM_ORDER` 平台订单 + `/ecom/shipping` 发货回传 | `ACCEPTED→SHIPPED` | 平台编码受限枚举，发货回传写回调任务 `SHIPPED` |
| F-06 | M15-7 门店系统集成 | 对外集成适配 | `STORE_REPLENISH` 补货、`STORE_TRANSFER` 调拨 + `/store/transfer/execute` | `ACCEPTED→DONE` | 调拨执行扣库存写 `STORE_TRANSFER_OUT`，失败补偿回 `ACCEPTED` |
| F-07 | M15-12 SOAP 适配 | 对外集成适配 | `soapAction` + `xml` Envelope；`V55SoapXml` 禁用 XXE 解析 | `ACCEPTED` | 独立 `V55SoapAdapter` + 只追加 `wms_v55_soap_log`，返回 SOAP 响应 Envelope |
| F-08 | M17-13 邮件/短信通知 | 通知通道 | `channel/templateCode/receiver/params`；`/notify/send`、`/notify/retry` | `SENT/DELIVERED/FAILED` | 模拟网关写只追加送达记录；`requestId` 幂等；FAILED 可新 requestId 重试 |
| F-09 | M2-10 消息通知通道侧 | 通知通道 | 模板 CRUD + `/notify/channel/push` 一键三通道 | — | IN_SITE 写 V3.2 `wms_notify_message`，EMAIL/SMS 写送达记录 |
| F-10 | M4-4 退货出库 | 退货出库 | `returnType(SUPPLIER/CUSTOMER)` + `partnerCode/skuId/locationId/qty`；审批/出库/取消 | `CREATED→APPROVED→DONE`；`CREATED/APPROVED→CANCELLED` | 校验 V5.2 供应商/客户档案；出库写 `RETURN_SUPPLIER_OUT`/`RETURN_CUSTOMER_OUT` 流水；详情含流水 |

## 5. 接口契约（统一前缀 `/wms_inventory/v55`）

统一响应 `{code,msg,data}`，业务错误 HTTP 200 + body.code；所有写端点 `requestId` 必填；`Long`/雪花 ID 全程字符串；`@RequestParam` 显式命名。

| 接口 | 方法 | 路径 | 请求体 / 响应 |
|---|---|---|---|
| 元数据 | GET | `/meta` | — / `{owners,warehouses,skus,locations,suppliers,customers,carriers,partners,templates,enums,warehouseScope,currentUser}` |
| 统一适配分发 | POST | `/adapter/push` | `{requestId,appCode?,docType,extOrderNo,...}` / `{docNo,docId,status,replayed?}` |
| 集成单分页/详情 | POST / GET | `/doc/page` · `/doc/detail?docNo=` | `{appCode,docType,status,extOrderNo,...}` / `{records,total}`；详情含 `callbacks`、`maps` |
| 对接方分页 | POST | `/partner/page` | `{appCode,partnerType,pageNum,pageSize}` / `{records,total}` |
| 回传拉取/确认/重投/分页 | POST | `/callback/pull` · `/callback/ack` · `/callback/replay` · `/callback/page` | `{appCode,limit}` / `{taskId,status}` / `{appCode,docNo,event}` / `{...}`；重投仅返回既有任务 |
| ERP 采购入库 | POST | `/erp/purchase-in` · `/erp/purchase-in/receive` | 接收 `{warehouseId,ownerId,skuId,locationId,qty,supplierCode,extOrderNo}` / `{docNo,status}`；收货 `{requestId,docNo}` / `{docNo,status,inventoryId,qty,txnType}` |
| ERP 主数据同步 | POST | `/erp/master/sync` | `{requestId,masterType,masterCode,masterName,extOrderNo,...}` / `{docNo,status,masterType,masterCode}` |
| OMS 订单/状态 | POST | `/oms/order` · `/oms/status` | `{warehouseId,ownerId,skuId,qty,extOrderNo}` / `{docNo,callback}`；回传 `{docNo,event,requestId}` / `{docNo,event,callback}` |
| TMS 发运/面单/轨迹 | POST | `/tms/shipment` · `/tms/waybill` · `/tms/trace` · `/tms/trace/page` | 发运 `{carrierCode,warehouseId,ownerId,extOrderNo,waybillNo?}` / `{docNo,waybillNo,callback?}`；轨迹 `{waybillNo,traceStatus,traceTime?,traceLocation?}` / 只追加轨迹行 |
| SRM 预约/ASN | POST | `/srm/appointment` · `/srm/asn` | 预约 `{supplierCode,warehouseId,appointmentTime,dockNo,extOrderNo}`；ASN `{supplierCode,warehouseId,ownerId,skuId,qty,appointmentNo?,extOrderNo}` |
| 电商订单/发货 | POST | `/ecom/order` · `/ecom/shipping` | `{platformCode,warehouseId,ownerId,skuId,qty,extOrderNo}`；发货 `{docNo|extOrderNo,waybillNo,carrierCode}` / `{docNo,callback}` |
| 门店补货/调拨/执行 | POST | `/store/replenish` · `/store/transfer` · `/store/transfer/execute` | `{storeCode,toStoreCode?,warehouseId,ownerId,skuId,locationId,batchNo,qty,extOrderNo}`；执行 `{requestId,docNo}` / `{docNo,status,inventoryId,qty,txnType}` |
| SOAP 调用/日志 | POST | `/soap/invoke` · `/soap/log/page` | `{requestId,soapAction,xml}` / `{docNo,status,soapAction,responseXml}`；日志分页按 `soapAction/status/requestId` |
| 通知发送/送达/重试 | POST | `/notify/send` · `/notify/delivery/page` · `/notify/retry` | `{channel,templateCode,receiver,params,refDocNo}` / `{deliveryNo,status,renderedTitle,renderedContent}`；重试 `{deliveryNo,mockStatus?}` |
| 模板分页/保存/三通道下发 | POST | `/notify/template/page` · `/notify/template/save` · `/notify/channel/push` | 模板 `{templateCode,templateName,channel,title,content,status}`；下发 `{channel,templateCode,receiver,receivers?,params}`（`receivers` 为各通道独立接收人映射，ALL 时必填 EMAIL/SMS）/ `{results,channelCount}` |
| 退货出库 | POST / GET | `/returnout/create` · `/approve` · `/execute` · `/cancel` · `/page` · `/detail?returnNo=` | 建单 `{returnType,partnerCode,warehouseId,ownerId,skuId,locationId,batchNo,qty,sourceOrderNo,extOrderNo}` / `{returnNo,status,txnType}`；详情含 `integrationDoc`、`txns` |

## 6. 设计决策（含 S4 效果图）

- **S4 效果图**：`docs/design/ui/WMS-V5.5-对外集成与通知通道.html`。**设计决策：S4 降级不加载设计技能**，沿用项目既有主题 token（`--app-primary:#e1251b`、`--bg:#f5f7fb`、`--line:#edf0f6`、`Microsoft YaHei` + Element UI 后台骨架），与 V5.4 效果图同构，保持三页骨架与 KPI / 表格 / 弹窗的可核对结构，不引入与主题冲突的新色值。
- **独立适配层而非单一大 Service**：排期 §2.4 明确「每个对接方一份适配设计 + 独立脚本」，故每对接方一个 `@Component` 实现 `V55PartnerAdapter`，由 `V55AdapterRegistry` 按 `appCode+docType` 路由；共同的三层幂等与回调底座下沉到 `V55CoreService`，避免重复实现。
- **集成单先落库再执行适配动作**：`acceptDoc` 先插 `wms_v55_integration_doc` 再回调 `DocAction`，使 `wms_v55_soap_log`、`wms_v55_return_out_order` 等带 `doc_id` 外键的依赖表引用自洽。
- **模拟网关确定性**：`MOCK-GATEWAY` 不连真实 SMTP/短信服务，用 `payloadHash(channel+receiver+requestId)` 生成 `mock_message_id`，并支持 `params.mockStatus=FAILED` 触发失败与重试验收；真实通道成本待确认，正式接入时仅替换适配器内的网关调用。

## 7. 验证记录（S8 主 agent 串行实测回填）

- **S2 迁移幂等**：`bash scripts/db-migrate.sh` 首跑成功、重跑 0 迁移；主库 131 表、库存库 16 表、`schema_version` 18；`sys_menu` 权限点 500901~500903 与外键自洽。
- **S6 后端编译与健康**：全模块 `mvn clean package -DskipTests` **BUILD SUCCESS**；网关 8100 与 6 个业务服务端口均正常监听。
- **静态检查**：`node --check scripts/e2e-v55-integration.mjs`、`node --check scripts/e2e-v55-integration-ui.mjs`、`node --check wms-web/src/api/wms_v55.js` 全部通过；`V55ApiPerms` 与 `V55Controller` 39 个端点一一对应。
- **S8 接口层**：`node scripts/e2e-v55-integration.mjs` → **309/309 断言通过**（ERP/OMS/TMS/SRM/ECOM/STORE/SOAP/NOTIFY/RETURN 九族适配、三层幂等、回传重投与邮件短信模拟通道）。
- **S8 UI 层**：`TOKEN=... node scripts/e2e-v55-integration-ui.mjs` → **49/49 断言通过**（三页按钮/弹窗/A4 打印预览/状态机与清理复核）；`ui-check-pages.mjs` 40 页含 V5.5 三页 console 零 error。
- **实测修复**：`V55AdapterRegistry` 未知对接方文案、`V55CoreService` 同单不同内容 40001、`V55TmsAdapter.appendTrace` 轨迹时间幂等、`V55NotifyAdapter` mockStatus 空值 NPE、前端 `integration.vue` ERP 采购入库 `partnerCode → supplierCode` 映射、`e2e-v55-integration-ui.mjs` 清理复核跨库限定。

## 8. 修订记录

| 日期 | 版本 | 变更点 |
|---|---|---|
| 2027-01-01 | v1.0 | 初稿：S1 需求（门槛如实记录）、S2 7 表结构与种子、S3 功能点 F-01~F-10、S4 效果图决策、S5 39 端点契约；S8 验证记录待主 agent 串行执行后回填 |
