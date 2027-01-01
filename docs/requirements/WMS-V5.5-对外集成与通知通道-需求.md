# WMS-V5.5 对外集成与通知通道 需求

> 版本：v1.0　日期：2027-01-01　来源：`docs/requirements/WMS-需求版本排期.md` §2.4（V5.5 对外集成与通知通道，10 条，P1，对接方门槛）与 §3 出口判据
> 范围：ERP / OMS / TMS / SRM / 电商平台 / 门店系统 / 老 ERP SOAP 七类对接适配层、邮件/短信通知与模板、退供/退客户退货出库；**不重写 V3.3 开放接口底座**，已有 5342 条断言零回归。

## 1. 背景与目标

### 1.1 门槛证据（如实记录）

排期 §2.4 与 §5 纪律第 2 条规定 V5.5 开工门槛为「对接方提供接口文档 + 联调环境 + 幂等键口径」，且 M17-13 邮件/短信需「先确认邮件网关与短信通道成本」。

**本轮实际门槛状态**：

| 门槛项 | 实际情况 |
|---|---|
| 真实对接方接口文档 / 编号 | **无**。未取得 ERP/OMS/TMS/SRM/电商/门店任何一方接口文档 |
| 联调环境 | **无**。无外部系统地址、凭证与网络互通环境 |
| 幂等键口径 | **无对接方书面口径**。按排期 §3 与速查 #22 采用 WMS 统一口径 `(app_code, ext_order_no, doc_type)` + `payload_hash` + `requestId` |
| 邮件网关 / 短信通道成本 | **未确认**。未采购、未开通真实网关与短信签名 |

用户已确认沿用 V5.4 示范口径：**无真实对接方/邮件网关时实现完整适配层 + 模拟通道 + 本地验收，在需求文档 §背景 如实记录门槛与假设**。因此本版交付的是可运行的适配层、统一三层幂等、可重投状态回传、模拟邮件/短信网关与送达记录、以及本地 e2e 验收；**不宣称与任何真实外部系统完成联调**。正式联调时只替换适配层内的字段映射与模拟网关实现，不改表结构与库存守恒语义。

### 1.2 要解决的断点

V3.3 已把开放接口底座（应用凭证、HMAC-SHA256 签名、外部单号映射 `wms_open_order_map`、状态回传 `wms_open_callback_task` PULL/PUSH）做完；V5.2 已建供应商/客户/承运商主数据；V5.1 只做了换货出库。排期 §2.4 仍列出 10 处缺口：

- **缺具体对接适配**：底座只提供通用下单与回传，ERP 采购入库/主数据、OMS 订单下发、TMS 发运面单与轨迹、SRM 预约与 ASN、电商平台订单与发货、门店补货/调拨、老 ERP SOAP 均没有独立适配层；
- **缺通知通道侧**：V3.2 只有站内信 `wms_notify_message`，邮件/短信两条通道、模板与送达记录缺失；
- **缺退货出库**：V5.1 处置只支持 `EXCHANGE`（换货出库），无退供应商、退回客户两类出库单据。

目标：10 条全部有表、有独立适配器、有端点、有页面入口、有按对接方独立运行的 e2e 断言；出口判据全绿（每个对接方重复推送不重复建单、状态回传可重投、邮件/短信有送达记录），断言合计 ≥ 4300、门禁 19 → 20 环节、UI 31 → 33 页。

## 2. 功能点

| 编号 | 排期条目 | 功能 | 一句话说明 |
|---|---|---|---|
| F-01 | M15-1 | ERP 集成 | 采购入库单接收/收货上架 + 主数据（SKU/供应商/客户/承运商）同步，映射复用 `wms_open_order_map` |
| F-02 | M15-2 | OMS 订单接入 | 订单下发 + 状态回传入 `wms_open_callback_task`，PULL/ACK 可重投 |
| F-03 | M15-3 | TMS 发运交接 | 发运单/面单/轨迹回传，承运商档案校验来自 V5.2 `wms_carrier` |
| F-04 | M15-5 | SRM 供应商协同 | 预约与 ASN 接收，供应商档案校验来自 V5.2 `wms_supplier` |
| F-05 | M15-6 | 电商平台集成 | 平台订单接收 + 发货回传（运单号/承运商） |
| F-06 | M15-7 | 门店系统集成 | 门店补货单与门店调拨单下发，调拨出库经库存核心 |
| F-07 | M15-12 | WebService SOAP | 仅老 ERP 场景的独立 SOAP 适配层，XML Envelope 解析/生成 + 调用日志 |
| F-08 | M17-13 | 邮件/短信通知 | 模拟网关通道 + 送达记录（只追加），支持失败重试；真实通道成本待确认 |
| F-09 | M2-10 | 消息通知通道侧 | 站内信（V3.2）+ 邮件/短信两条通道与模板，统一模板渲染与一键三通道下发 |
| F-10 | M4-4 | 退货出库 | 退供应商 / 退回客户两类单据，审批后经 `InventoryCoreService` 扣减并写流水 |

## 3. 业务口径（示范口径，按排期推演）

### 3.1 独立适配层与统一入口

按对接方各建一个 `@Component` 适配器（`V55ErpAdapter` / `V55OmsAdapter` / `V55TmsAdapter` / `V55SrmAdapter` / `V55EcomAdapter` / `V55StoreAdapter` / `V55SoapAdapter` / `V55NotifyAdapter` / `V55ReturnOutAdapter`），由 `V55AdapterRegistry` 按 `appCode + docType` 路由；`wms_v55_partner` 为注册中心（`app_code` 外键引用 V3.3 `wms_open_app`）。`POST /wms_inventory/v55/adapter/push` 为统一分发入口，各业务端点按对接方直调其适配器。

### 3.2 三层幂等（重复推送不重复建单）

1. **requestId**：所有写端点必填，经 `WmsIdempotentService.beginOrReplay/finish` 写 `wms_request_log`；失败手工删占位再抛以便重试；
2. **外部单号唯一键**：`(app_code, ext_order_no, doc_type)` 复用 `wms_open_order_map.uk_ext_order`，并同步写 `wms_v55_integration_doc`；
3. **内容摘要**：`payload_hash` 为标准化业务载荷的 SHA-256；同单同内容返回上次结果并带 `replayed: true`，**同单不同内容拒 `40001`「外部单号已存在且内容不一致」**，不静默改单。

### 3.3 状态回传可重投

复用 `wms_open_callback_task`（唯一键 `(app_code, wms_doc_id, event)`，PULL 默认 + ACK，PUSH 失败按 `[1,5,15,60,360]` 分钟退避最多 5 次）。`POST /wms_inventory/v55/callback/replay` 对同一 `(app_code, docNo, event)` 重投只返回既有任务不新建；`GET /wms_inventory/v55/callback/pull` 按 `PENDING` 拉取，ACK 后置 `SUCCESS/delivered_at`。

### 3.4 库存口径（唯一写入口）

本版只有四处发生真实库存变化，全部经 `InventoryCoreService`（`@DS("inv")` 独立事务），新流水类型固定：

| 场景 | 流水类型 | 动作 |
|---|---|---|
| ERP 采购入库收货 | `ERP_PURCHASE_IN` | `increaseOnHand(key, qty, ...)`，状态 `RECEIVED→DONE` |
| 门店调拨出库执行 | `STORE_TRANSFER_OUT` | `decreaseOnHand(inventoryId, qty, ...)`，状态 `ACCEPTED→DONE` |
| 退货出库（退供/退客户） | `RETURN_SUPPLIER_OUT` / `RETURN_CUSTOMER_OUT` | `decreaseOnHand(inventoryId, qty, ...)`，状态 `APPROVED→DONE` |

其余对接（OMS/TMS/SRM/电商/SOAP）只接收单据与回传状态，不直接改库存；任何库存异常时把已占位状态补偿回原状态使可重试，不写半笔流水。

### 3.5 通知通道与模板

- 模板 `wms_v55_message_template`：`channel ∈ {IN_SITE, EMAIL, SMS}`，内容支持 `${key}` 占位符；种子 6 条覆盖库存预警/订单发货/退货出库；
- 模拟网关 `MOCK-GATEWAY`：不连真实 SMTP/短信服务，按 `receiver` 格式与模板状态生成确定性 `mock_message_id` 与 `status ∈ {SENT, DELIVERED, FAILED}`；每次投递写只追加 `wms_v55_notify_delivery`（无 `deleted`）；
- `requestId` 幂等：重复发送不重复写送达记录；`POST /wms_inventory/v55/notify/channel/push` 同时对站内信（`wms_notify_message`）与 EMAIL/SMS 分发并返回各通道结果。
- **真实邮件网关与短信通道成本待确认**，本版不采购、不配置真实凭证。

### 3.6 退货出库状态机

`CREATED → APPROVED → DONE`；`CREATED / APPROVED → CANCELLED`。全部条件 UPDATE（`WHERE id=? AND status=?` 影响行数 = 1，否则 `40001`）。`returnType=SUPPLIER` 校验 V5.2 `wms_supplier`、流水 `RETURN_SUPPLIER_OUT`；`returnType=CUSTOMER` 校验 V5.2 `wms_customer`、流水 `RETURN_CUSTOMER_OUT`。与 V5.1 换货出库（处置 `EXCHANGE`）并列，不复用/不污染 V5.1 处置单。

## 4. 边界与异常

| 边界 | 口径 |
|---|---|
| 权限 | `V55ApiPerms`（`wms-inventory` 内 fail-closed，不改 `wms-common`）映射 `/wms_inventory/v55/**`：`wms:v5:integration` / `wms:v5:notify` / `wms:v5:returnout`；`sys_menu` 500901~500903 授 role 2/3/4 |
| 签名底座 | 复用 V3.3 `/open/**` 的 `OpenApiVerifier` 与 `wms_open_app` 凭证（HMAC-SHA256 `appCode\ntimestamp\nnonce`）；V5.5 `/wms_inventory/v55/**` 为适配器受理入口，走会话鉴权 + `V55ApiPerms`，可携带同口径签名头但本地模拟验收不强制 |
| 货主与仓库 | 复用 `OwnerScopeGuard` 与 `WarehouseScopeGuard`：查越权 403、写越权 40001 |
| 数量 | 全部 `QtyUtils`/正数校验（`> 0`）；扣减按精确库存行，条件 UPDATE + 影响行数检查 |
| 并发 | 状态跃迁一律条件 UPDATE，无先查后改；唯一键挡并发同单推送 |
| 幂等 | 所有写端点先 `beginOrReplay` 再业务校验；同单不同内容 `40001` |
| 只追加表 | `wms_v55_notify_delivery` / `wms_v55_tms_trace` / `wms_v55_soap_log` 无 `deleted` 列、无改删端点，查询不拼 `deleted = 0`（坑库 #34） |
| SOAP 安全 | 禁用 XML 外部实体（XXE：`disallow-doctype-decl`），只解析受控 SOAP Envelope |
| 明确不做 | EDI 报文转换、跨企业结算清分、对接方 UI 定制、真实邮件/短信网关采购与联调、通用规则引擎 |

## 5. 验收标准（可勾选）

- [ ] `docs/sql/V5.5__integration_notify.sql` 幂等重跑 0 变更；7 张新表 + 9 条 `wms_open_app` 凭证 + 对接方/模板/集成单/映射/轨迹/送达/SOAP/退货出库种子外键自洽；`sys_menu` 500901~500903 授 role 2/3/4
- [ ] 7 个对接方独立适配器存在且 `POST /wms_inventory/v55/adapter/push` 能按 `appCode+docType` 路由；每个对接方重复推送不重复建单，同单不同内容拒 `40001`
- [ ] OMS/电商状态回传入 `wms_open_callback_task`，PULL/ACK 与 replay 可重投不新建任务
- [ ] ERP 采购入库收货、门店调拨执行、退货出库执行各经 `InventoryCoreService` 写对应流水，`qty_after − qty_before = qty_change`
- [ ] TMS 承运商校验命中 V5.2 `wms_carrier`，SRM 供应商校验命中 V5.2 `wms_supplier`；轨迹/面单回传落只追加表
- [ ] SOAP 适配层解析 Envelope、写只追加 SOAP 日志、禁用 XXE；模板三通道与一键下发写 `wms_notify_message` + `wms_v55_notify_delivery`
- [ ] 邮件/短信送达记录只追加、按 `requestId` 幂等、失败可重试；真实通道成本未决项在需求 §1.1 如实记录
- [ ] `V55ApiPerms` 全覆盖 `/wms_inventory/v55/**`，非 admin 持权限点可用、越权 403/40001
- [ ] 前端三页（`views/v55/{integration,notify,returnout}.vue`）+ `api/wms_v55.js` 编译通过，33 页 UI 巡检 console 0 error
- [ ] `scripts/e2e-v55-integration.mjs` 通过，按对接方独立分组可单跑，总断言 ≥ 4300，`verify.sh` 20 环节全绿，`reconcile.mjs` 0 差异

## 6. 修订记录

| 日期 | 版本 | 变更点 |
|---|---|---|
| 2027-01-01 | v1.0 | 初稿：按排期 §2.4 10 条落地，§1.1 如实记录无真实对接方/联调环境/邮件网关与短信成本未决；明确三层幂等、回传可重投、适配层划分与退货出库口径 |
