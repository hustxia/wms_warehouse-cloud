# WMS-V5.5 对外集成与通知通道 实现计划

> 版本：v1.0　日期：2027-01-01　需求见 `docs/requirements/WMS-V5.5-对外集成与通知通道-需求.md`

## 1. 全局约束

1. **只新建版本专属文件**：不动 `README.md`、`docs/CHANGELOG.md`、`docs/VERIFICATION.md`、排期/清单、`scripts/verify.sh`、`scripts/cloud-up.sh`、`scripts/db-migrate.sh`、`wms-web/src/router/menu-groups.js`、`wms-common/**`、其他版本 SQL。需要追加到共享文件的条目写进交付报告由主 agent 串行合并。
2. **数据源与事务**：7 张新表全在主库 `wms_warehouse`；`V55CoreService` 与所有适配器**不加 `@DS`、不加 `@Transactional`**（默认主库；写库存走 `@DS("inv")` 的 `InventoryCoreService` 独立事务，见速查 #27）。读库存显式 `wms_inventory.wms_inventory` schema。
3. **库存唯一入口**：ERP 采购入库收货、门店调拨执行、退货出库执行只经 `InventoryCoreService.increaseOnHand/decreaseOnHand`，每次必落 `wms_inventory_txn`；状态占位失败时补偿回原状态使可重试。
4. **三层幂等**：`requestId`（`WmsIdempotentService` + `wms_request_log`）→ `(app_code, ext_order_no, doc_type)`（`wms_open_order_map` 唯一键）→ `payload_hash`（SHA-256 标准化载荷）；同单不同内容拒 `40001`。所有写端点先判回放再做状态/数量校验。
5. **回传可重投**：复用 `wms_open_callback_task`（唯一键 `(app_code, wms_doc_id, event)`），PULL + ACK + replay 不重复建任务。
6. **权限**：`V55ApiPerms` 放 `wms-inventory/src/main/java/com/wms_warehouse/common/auth/`（遵守不改 `wms-common`），fail-closed 映射 `/wms_inventory/v55/**`：`wms:v5:integration` / `wms:v5:notify` / `wms:v5:returnout`；`sys_menu` 500901~500903 授 role 2/3/4。
7. **范围守卫**：`OwnerScopeGuard` 与 `WarehouseScopeGuard` 全端点接入；查越权 403、写越权 40001。
8. **序列化**：`rows()/one()` 统一 camelCase，`id` 与 `*Id` 一律 `String.valueOf`；`BigDecimal` 输出 `stripTrailingZeros().toPlainString()`；雪花 ID 全程字符串；返回体 `{code,msg,data}` 且业务错误 HTTP 200 + body.code。
9. **只追加表**：`wms_v55_notify_delivery` / `wms_v55_tms_trace` / `wms_v55_soap_log` 无 `deleted` 列、无改删端点，查询不拼 `deleted = 0`（坑库 #34）。
10. **前端**：`wms-web/src/api/wms_v55.js`（API + 枚举唯一真源）、`views/v55/{integration,notify,returnout}.vue`、`/v55/*` 路由；`Promise.resolve(...).then(r => r.data || r)` 响应解包；状态中文穷举；A4 打印复用 `BizA4Print.vue` 不改共享组件；菜单项由主 agent 串行追加到 `menu-groups.js`。
11. **文本块 SQL**：Java 文本块拼 SQL 显式补空格换行（坑库 #26）；`@RequestParam`/`@PathVariable` 显式写名字（速查 #5）。

## 2. 任务切分

| 任务 | 内容 | 依赖 | 验收点 |
|---|---|---|---|
| T1 | 迁移 `docs/sql/V5.5__integration_notify.sql`：7 新表 + `wms_open_app` 9 凭证 + 种子 + 菜单 500901~500903（本 agent 只写脚本，主 agent 串行执行） | — | `db-migrate.sh` 首跑 1 个、重跑 0 个；外键与种子自洽 |
| T2 | `V55ApiPerms` + `V55CoreService`（三层幂等、回调任务、范围守卫、元数据与查询）+ `V55Controller` | T1 | `mvn -pl wms-inventory -am compile -DskipTests` 通过 |
| T3 | 9 个独立适配器（`V55PartnerAdapter` + `V55AdapterRegistry` + Erp/Oms/Tms/Srm/Ecom/Store/Soap/Notify/ReturnOut）+ `V55SoapXml` 工具 | T2 | 编译通过；按 `appCode+docType` 路由覆盖 10 条排期 |
| T4 | 前端 `api/wms_v55.js` + 三页 `views/v55/*.vue` + UI 效果图 `docs/design/ui/...html` | T3 | 字段与后端 DTO/VO 逐字段核对；枚举中文穷举 |
| T5 | `scripts/e2e-v55-integration.mjs`（按对接方独立分组）+ `scripts/e2e-v55-integration-ui.mjs`（编写不执行） | T3,T4 | 语法检查通过；断言覆盖三层幂等与回传重投（主 agent 串行实跑） |
| T6 | 主 agent 串行执行迁移、构建、三层验证、回填设计 §7 与共享文件 | T5 | 门禁 20 环节、断言 ≥ 4300、UI 33 页、对账 0 差异 |

## 3. 表结构清单（主库 `wms_warehouse`）

| 表 | 用途 | 关键字段 | 特殊 |
|---|---|---|---|
| `wms_v55_partner` | 对接方档案/适配层注册 | `app_code/partner_name/partner_type/adapter_class/doc_types/callback_mode` | `app_code` FK→`wms_open_app` |
| `wms_v55_integration_doc` | 统一集成单据 | `doc_no/app_code/doc_type/ext_order_no/payload_hash/request_id/status/warehouse_id/owner_id/partner_code/wms_doc_id/wms_doc_no/waybill_no/ext_status/payload` | `app_code` FK→`wms_v55_partner`；映射复用 `wms_open_order_map`，回传复用 `wms_open_callback_task` |
| `wms_v55_message_template` | 通知模板（M2-10） | `template_code/channel/template_name/title/content/status` | `channel ∈ IN_SITE/EMAIL/SMS`，`uk(template_code,channel)` |
| `wms_v55_notify_delivery` | 邮件/短信送达记录（M17-13） | `delivery_no/channel/template_code/receiver/title/content/status/provider/mock_message_id/request_id/ref_doc_no` | **只追加，无 deleted**；`uk(request_id)` |
| `wms_v55_tms_trace` | TMS 轨迹回传（M15-3） | `trace_no/doc_id/waybill_no/carrier_code/trace_status/trace_location/trace_time` | **只追加，无 deleted**；`doc_id` FK→集成单 |
| `wms_v55_soap_log` | SOAP 调用日志（M15-12） | `soap_no/doc_id/soap_action/request_xml/response_xml/status/request_id` | **只追加，无 deleted**；`doc_id` FK→集成单 |
| `wms_v55_return_out_order` | 退货出库单（M4-4） | `return_no/doc_id/return_type/status/source_order_no/partner_code/warehouse_id/owner_id/sku_id/batch_no/location_id/qty/txn_type/inventory_id` | 状态机 + `doc_id` FK→集成单 |

## 4. 状态机汇总

| 单据 | 状态跃迁 |
|---|---|
| `wms_v55_integration_doc.status` | `RECEIVED → ACCEPTED / DONE / REJECTED / CANCELLED` |
| `wms_v55_return_out_order.status` | `CREATED → APPROVED → DONE`；`CREATED / APPROVED → CANCELLED` |
| `wms_open_callback_task.status` | `PENDING → SUCCESS`（PULL ACK）；`PUSH` 失败 `[1,5,15,60,360]` 分钟退避最多 5 次转 `FAILED`（复用 V3.3） |

## 5. 复核清单

- [ ] 零处直接 `UPDATE wms_inventory SET qty_*`，全走 `InventoryCoreService`
- [ ] 三层幂等顺序正确：先 `requestId` 回放、再 `(app_code, ext_order_no, doc_type)`、最后 `payload_hash`；同单不同内容 `40001`
- [ ] `wms_open_order_map` 与 `wms_open_callback_task` 复用 V3.3 底座，未重写
- [ ] 只追加表查询 SQL 不带 `deleted = 0`
- [ ] `V55ApiPerms` 覆盖 `/wms_inventory/v55/**` 每个端点（fail-closed）
- [ ] 前端 API 层无对 Promise 直接 `.data`；表格/表单字段与后端字段逐字段一致
- [ ] e2e 按对接方独立分组，夹具自建自清，cleanup 按 `LIKE '${P}%'` 前缀（坑库 #32）
- [ ] 未修改任何共享文件；交付报告列出需主 agent 追加的菜单/权限/verify 条目
