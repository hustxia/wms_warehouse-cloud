# WMS-V4.1 仓间调拨与单据级货主隔离 设计

> 日期：2026-12-29　依据：`docs/requirements/WMS-V4.1-仓间调拨与单据货主隔离-需求.md`（F-01~F-06）
> 迁移：`docs/sql/V4.1__inter_warehouse_transfer_owner_isolation.sql`（3 张新表在库存库 + 主库 8 张 / 库存库 3 张补 `owner_id` + 回填 + 种子；已实跑，`schema_version` 11 条）
> 基线：V4.0 已交付（`e2e-cloud` 1482、`e2e-v40` 1781、`verify.sh` 14 环节全绿）。本版不改 V1.0~V4.0 任何端点路径、字段语义与状态机。

## 1. 口径假设与边界

| 项 | 口径 |
|---|---|
| 归属服务 | 新表与全部 V4.1 端点都放 `wms-inventory`（库存唯一入口 `InventoryCoreService` 在本进程），临时挂在既有网关路由 `/wms_inventory/**` 下，**不改网关路由表** |
| 跨库读写 | 三张新表与 `wms_inventory`/`wms_inventory_txn`/`wms_request_log` 同库 → 单库本地事务；库位/仓库/SKU 校验用 `wms_warehouse.wms_location` 等**显式 schema 限定只读**（同一 MySQL 实例，`@DS("inv")` 连接可读），不切数据源、不引入跨库事务 |
| 库存变动 | 只走 `InventoryCoreService.decreaseOnHand` / `increaseOnHand`；流水类型 `WH_TRANSFER_OUT` / `WH_TRANSFER_IN`；在途不写 `wms_inventory`，只在 `wms_transit_stock` |
| 单据级隔离读/改/删 | `OwnerScopeInterceptor`（MyBatis-Plus `InnerInterceptor`）对登记表在 SELECT/UPDATE/DELETE 自动追加 `owner_id IN (...)`；授权集合为空追加 `1 = 0`；`admin`（`ownerAll`）与无登录态（定时/内部调用）直通 |
| 子单据 owner 继承 | ① 业务服务内显式从主单/库存带入（收货记录、上架任务、拣货任务、发货单、分配、冻结、同仓移库单、打包、调整单）；② 通用 CRUD 新增走 `AuditMetaObjectHandler` 的 `ownerId` 自动填充：未登录/超管不填；非超管且仅一个授权货主时自动带入；显式填入未授权货主抛 `40001` |
| 兼容 | 既有 e2e 一律以 `admin` 跑（`ownerAll=true` 直通），`e2e-v40` 的 `owner_a/b/c` 只走 V4.0 的 JdbcTemplate 端点（不吃 MyBatis 拦截器），既有断言零回归；`reconcile.mjs` 只核对 `wms_inventory` 与流水，在途不入库不影响口径 |
| 幂等 | 复用 `WmsIdempotentService.beginOrReplay(requestId, action, orderNo)` / `finish`；`requestId` 为空时直接执行（兼容手工 curl） |

## 2. 模块与路由归属

| 功能 | 服务 | 端点前缀 | 表 |
|---|---|---|---|
| F-01/F-02/F-03/F-04 调拨单与状态机、出库、入库、短少、差异 | `wms-inventory` | `/wms_inventory/v41/transfer/**` | `wms_wh_transfer`、`wms_transit_stock`、`wms_transfer_diff`（库存库） |
| F-05 在途/差异/汇总查询 | `wms-inventory` | `/wms_inventory/v41/transit/**`、`/v41/diff/**` | 同上 |
| F-06 单据级货主隔离 | `wms-common` + 各业务服务 | 无新端点，既有 `/wms_inbound_order/**` 等自动生效 | 主库 8 张 + 库存库 3 张补 `owner_id` |

**表归属**（全部 `wms_inventory` 库）：`wms_wh_transfer`（调拨单，`uk_wht_no`）、`wms_transit_stock`（在途台账，`uk_transit_transfer` 一张调拨单一条）、`wms_transfer_diff`（差异单，`uk_tdiff_transfer` 一张调拨单至多一条）。

## 3. 关键设计

### F-01 调拨单与状态机

状态：`CREATED → APPROVED → IN_TRANSIT → RECEIVED`（正常）/ `IN_TRANSIT → DIFF_PENDING → CLOSED`（短少）；`CREATED|APPROVED → CANCELLED`。

- 创建校验顺序：`ownerId` 货主守卫（非超管缺省取唯一授权货主，显式越权 `40001`）→ 调出仓 ≠ 调入仓（B1）→ 两个库位存在且分别属于调出/调入仓（B2，`wms_warehouse.wms_location`）→ `planQty > 0`（B3）。
- 状态跃迁一律 `UPDATE wms_wh_transfer SET status=?, ... WHERE id=? AND status=?` 并校验影响行数 = 1（B7），并发/重复只成功一次；失败抛 `40001` 并带当前状态与允许动作。
- 单号 `WT` + `yyyyMMddHHmmss` + 3 位序列；主键 `IdWorker.getId()`（雪花，下发为字符串）。

### F-02 调拨出库与在途

`out` 仅允许 `APPROVED`：
1. 按五维业务键（调出仓 × 货主 × SKU × 调出库位 × 批次）定位 `wms_inventory` 行，不存在 → `40001`；`可用 = on_hand - allocated - locked < plan_qty` → `40001`（文案带可用量与需要量）。
2. `inventoryCoreService.decreaseOnHand(invId, planQty, "WH_TRANSFER_OUT", transferNo, ...)`：条件 UPDATE 扣减 + 写一条 `qty_change = -planQty` 的流水（`qty_after` 为扣后量）。
3. 写 `wms_transit_stock`：`out_qty = plan_qty`、`in_transit_qty = plan_qty`、`status = IN_TRANSIT`，`production_date/expiry_date` 从来源库存行带出（供调入仓 FEFO）。
4. 调拨单 `out_qty = plan_qty`、`status = IN_TRANSIT`、`out_at = NOW()`。
全部在同一条 `@Transactional` 内（`@DS("inv")`），任一步失败整单回滚。

### F-03 调拨入库与在途核销

`receive` 仅允许 `IN_TRANSIT`，`qty > 0`，`qty ≤ in_transit_qty`（超收 `40001`）：
1. `increaseOnHand(new InventoryKey(调入仓, 货主, SKU, 目标库位, 批次, productionDate, expiryDate), qty, "WH_TRANSFER_IN", transferNo, ...)` → 调入仓目标库位建/加库存并写流水。
2. 在途台账条件更新：`received_qty += qty, in_transit_qty -= qty`（`WHERE transfer_id=? AND in_transit_qty >= qty`），归零时 `status = SETTLED, settled_at = NOW()`。
3. 调拨单：`in_qty += qty`（`WHERE id=? AND status='IN_TRANSIT'`）；在途归零则 `status = RECEIVED`。分批入库时每次一条 `WH_TRANSFER_IN` 流水。

### F-04 在途短少与差异

- `shortage` 仅允许 `IN_TRANSIT` 且 `in_transit_qty > 0`：在途台账 `diff_qty = in_transit_qty, in_transit_qty = 0, status = SETTLED`（条件 `WHERE transfer_id=? AND in_transit_qty > 0`，重复确认影响 0 行 → `40001`）；生成 `wms_transfer_diff`（`diff_qty` = 原在途余量、`diff_type = SHORTAGE`、`status = PENDING`）；调拨单 `diff_qty = 余量, status = DIFF_PENDING`。**不做库存补回**。
- `resolve` 仅允许 `DIFF_PENDING`：差异单 `status = RESOLVED`（`responsible`/`resolution`/`resolved_by`/`resolved_at`），调拨单 `status = CLOSED`。

### F-05 查询

全部 `JdbcTemplate` 手写 SQL（与 V4.0 一致），显式货主条件：`allowedOrNull()` 为 null（超管/系统）不限；否则 `owner_id IN (...)`，空集 `1 = 0`；请求体显式传 `ownerId` 时先 `assertQueryAllowed(ownerId)`（越权读 `403`）。列表以 `LEFT JOIN wms_warehouse.wms_owner/wms_warehouse/wms_sku/wms_location` 带出名称便于展示；Long 主键/外键统一 `String.valueOf` 下发。

### F-06 单据级货主隔离

**登记表（单一静态清单，`OwnerScopeInterceptor.TABLES`）**：

| 库 | 表 |
|---|---|
| 主库 `wms_warehouse` | `wms_inbound_order`、`wms_inbound_order_item`、`wms_receipt_record`、`wms_putaway_task`、`wms_outbound_order`、`wms_outbound_order_item`、`wms_pick_task`、`wms_package`、`wms_shipment`、`wms_inventory_adjust`、`wms_bill`、`wms_bill_item`、`wms_billing_rule`、`wms_qc_hold`、`wms_putaway_advice`、`wms_outbox_message`、`wms_dead_letter`、`wms_sn_registry`、`wms_api_app`、`wms_api_call_log` |
| 库存库 `wms_inventory` | `wms_inventory`、`wms_inventory_txn`、`wms_transfer_order`、`wms_allocation`、`wms_inventory_lock`、`wms_wh_transfer`、`wms_transit_stock`、`wms_transfer_diff` |

不在清单：`wms_wave`、`wms_load_order`、`wms_stocktake_*`（跨货主混装/成本高，需求 §7 明确不做）。

**拦截器行为**（`OwnerScopeInterceptor implements InnerInterceptor`，注册在 `DataScopeInterceptor` 之前）：

```
username == null（后台系统态/无登录）或 UserContext.isOwnerAll()（admin）→ 放行
allowed = UserContext.getOwnerIds()
条件 = allowed 为空 ? "1 = 0" : "<qualifier>.owner_id IN (a, b, ...)"
SELECT：仅改写顶层 PlainSelect（fromItem 为登记表）；UPDATE/DELETE：where 追加条件
放行时解析失败（JSqlParser 异常）打 warn 不改写，避免怪 SQL 放大成 500
```

- 别名处理：`FROM t alias` 时条件列限定为 `alias.owner_id`，无别名用 `t.owner_id`（重写后由 JSqlParser 统一输出）。
- `getById` → `owner_operator` 访问它人单据返回 `null`（不可见）；`updateById`/`deleteById` 影响 0 行，数据不变。
- **为什么读/改用拦截器而不是逐控制器改**：生成式 CRUD 控制器（`wms_inbound_order` 等 8 个模块几十个端点）重新生成会覆盖手写区之外的内容，拦截器在 SQL 层统一收口，生成器重跑不丢隔离；且 `wms_inbound_order` 导出、`getById`、`page`、`update`、`delete` 一次覆盖。

**写链路 owner 继承**：

| 表 | 写入点 | 取值 |
|---|---|---|
| `wms_inbound_order` / `wms_outbound_order` | 通用 CRUD 新增 | `AuditMetaObjectHandler`：显式值须在授权集合内（否则 `40001`）；未填且仅一个授权货主时自动带入 |
| `wms_inbound_order_item`、`wms_outbound_order_item` 等子单据（通用 CRUD 新增） | 同上（实体补 `ownerId` 字段） | 同上（子表也由该用户创建，授权货主一致） |
| `wms_receipt_record`、`wms_putaway_task` | `WmsInboundBizServiceImpl.receive/putaway` | 显式 `order.getOwnerId()` |
| `wms_pick_task`、`wms_shipment` | `WmsOutboundBizServiceImpl.pick/ship` | 显式 `order.getOwnerId()` |
| `wms_allocation` | `InventoryAllocationServiceImpl.allocate` | 显式 `inv.getOwnerId()` |
| `wms_inventory_lock` | `WmsStocktakeBizServiceImpl` 冻结建锁 | 显式 `inv.getOwnerId()` |
| `wms_transfer_order` | `WmsTransferBizServiceImpl.execute`（为空时回填） | 来源库存 `inv.getOwnerId()` |
| `wms_package` | `V32PackLoadService.createPackage`（JdbcTemplate） | 主单 `wms_outbound_order.owner_id` |
| `wms_inventory_adjust` | `V32AdjustService.create`（JdbcTemplate） | 目标库存行 `owner_id`（不存在则 NULL，超管可见） |

## 4. 接口契约（摘要）

全部 POST 为 JSON in / `Result.ok(data)` out；业务失败 HTTP 200 + `body.code`（`40001` 业务拒绝、`403` 越权读、`404` 机业务码 `40400`）。

| 方法 | 路径 | 权限点 | 入参 | 出参（data） |
|---|---|---|---|---|
| POST | `/wms_inventory/v41/transfer/create` | `wms:v4:transfer` | `requestId?, ownerId?, fromWarehouseId, toWarehouseId, fromLocationId, toLocationId, skuId, batchNo?, planQty, carrier?, applyReason?, remark?` | `id, transferNo, status, ownerId, planQty` |
| POST | `/wms_inventory/v41/transfer/approve` | `wms:v4:transfer` | `requestId?, id` | `id, transferNo, status` |
| POST | `/wms_inventory/v41/transfer/cancel` | `wms:v4:transfer` | `requestId?, id, reason?` | `id, transferNo, status, closeReason` |
| POST | `/wms_inventory/v41/transfer/out` | `wms:v4:transfer` | `requestId?, id` | `id, transferNo, status, outQty, inventoryId, txnNo` |
| POST | `/wms_inventory/v41/transfer/receive` | `wms:v4:transfer` | `requestId?, id, qty, toLocationId?` | `id, transferNo, status, inQty, inTransitQty, transitStatus, inventoryId, txnNo` |
| POST | `/wms_inventory/v41/transfer/shortage` | `wms:v4:transfer` | `requestId?, id, responsible?, resolution?` | `id, transferNo, status, diffId, diffNo, diffQty` |
| POST | `/wms_inventory/v41/transfer/resolve` | `wms:v4:diff` | `requestId?, id, responsible?, resolution` | `id, transferNo, status, diffId, diffStatus` |
| POST | `/wms_inventory/v41/transfer/page` | `wms:v4:transfer` | `pageNum, pageSize, ownerId?, status?, fromWarehouseId?, toWarehouseId?, skuId?, transferNo?, startDate?, endDate?` | `records[], total` |
| GET | `/wms_inventory/v41/transfer/{id}` | `wms:v4:transfer` | — | `{...调拨单, transit: {...}|null, diff: {...}|null}` |
| GET | `/wms_inventory/v41/meta` | `wms:v4:transfer` | — | `owners[], warehouses[], locations[], skus[]`（owners 已按授权范围收窄） |
| POST | `/wms_inventory/v41/transit/page` | `wms:v4:transit` | `pageNum, pageSize, ownerId?, fromWarehouseId?, toWarehouseId?, skuId?, batchNo?, status?, onlyInTransit?（默认 true）` | `records[], total` |
| GET | `/wms_inventory/v41/transit/summary` | `wms:v4:transit` | query: `ownerId?` | `rows[{ownerId, ownerName, fromWarehouseId, fromWarehouseName, toWarehouseId, toWarehouseName, transferCount, inTransitQty}], totalInTransit` |
| POST | `/wms_inventory/v41/diff/page` | `wms:v4:diff` | `pageNum, pageSize, ownerId?, status?, transferNo?` | `records[], total` |

分页返回统一 `{records, total}`（`pageNum` 默认 1、`pageSize` 默认 20、上限 200）。调拨单列表字段：`id, transferNo, ownerId, ownerName, fromWarehouseId, fromWarehouseName, toWarehouseId, toWarehouseName, fromLocationId, fromLocationCode, toLocationId, toLocationCode, skuId, skuCode, skuName, batchNo, planQty, outQty, inQty, diffQty, status, carrier, applyReason, closeReason, remark, approveAt, outAt, inAt, closedAt, createTime`。

权限点注册（`V41ApiPerms implements ApiPermContributor`，fail-closed）：`wms:v4:transfer` 16 个端点中 10 个（含 meta 与 detail）、`wms:v4:transit` 2 个、`wms:v4:diff` 2 个（diff/page、resolve）；种子 `sys_menu` 500401~500403 已授 role 2/3/4。

## 5. 设计决策记录

| # | 决策 | 理由 |
|---|---|---|
| D1 | 三张新表放库存库而不是主库 | 「扣除调出库存 + 写在途 + 改调拨单状态」必须原子，放一库才能本地事务；`@DS("master")+@Transactional` 会让 `@DS("inv")` 失效（坑 30） |
| D2 | 在途不进 `wms_inventory.qty_locked` | 在途不属于任何库位，写进仓库库存行会污染「仓库×库位」维度与 FEFO 候选（V4.0 已用 `locked_qty` 做质检冻结，语义不混用） |
| D3 | 出库量恒等于 `plan_qty`，入库可分批 | 部分发运应拆单，避免一张单两种口径；到货分批是常态 |
| D4 | 隔离用 JSqlParser 拦截器而非改生成控制器 | 生成器覆盖写风险；清单化表名，新增表只改一处；与 `DataScopeInterceptor` 同款模式（作用域独立：`owner_id` vs `user_id`） |
| D5 | 子单据 owner 显式继承优先、MetaObjectHandler 兜底 | 业务链路里主单对象已加载，显式赋值可读可测；通用 CRUD 没有主单上下文才走填充 |
| D6 | `wms_package`/`wms_inventory_adjust` 不走 MyBatis | 两张表由 `V32PackLoadService`/`V32AdjustService` 用 JdbcTemplate 直写，直接在 INSERT 补 `owner_id` 列取值来源 |
| D7 | `resolve` 归 `wms:v4:diff` | 差异处理是差异角色动作；调拨员只操作调拨单本身 |

## 6. 验证计划

1. 迁移：`bash scripts/db-migrate.sh` 重跑 0 变更，`schema_version` 11 条；13 张表 `owner_id` 存在；回填不一致 SQL = 0。
2. 后端：`mvn clean package -DskipTests` 8 模块通过。
3. e2e：新增 `scripts/e2e-v41.mjs`（F-01~F-06，独立夹具 `v41-<run>` 自建自清）；既有 `e2e-cloud` 1482、`e2e-v40` 1781 零回归；`reconcile.mjs` 0 差异。
4. 前端：`wms-web` 生产构建通过；新增 3 页（调拨单 / 在途库存 / 调拨差异）接入 `ui-check-pages.mjs`；实机走查 0 console error。
5. 门禁：`verify.sh --ci --skip-build --with-ui` 全绿。

## 7. 验证记录（S8 实测回填，2026-12-30）

| 层 | 命令 / 证据 | 实测结果 |
|---|---|---|
| 迁移幂等 | `bash scripts/db-migrate.sh` | 本次执行 0 个迁移，跳过 11 个；`schema_version` 11 条；主库残留库存域表 0 |
| 后端 e2e | `node scripts/e2e-v41.mjs` | **222/222** 断言通过（F-01 状态机与幂等、F-02 出库与在途、F-03 分批入库、F-04 短少与差异、F-05 查询与恒等式、F-06 13 表 owner_id / 回填 / 写链路继承 / 拦截器与端点越权）；夹具自建自清 |
| 全量回归 | `bash scripts/verify.sh --ci --skip-build --with-ui` | **15 个环节全绿**：`e2e-cloud` 1483/1483、`e2e-v40` 1781/1781、`e2e-v41` 222/222、`reconcile` 0 条差异、备份→破坏被发现→恢复→对账 0 差异、负向验证有效；耗时 577s |
| 前端 | `npm run build` + `node scripts/ui-check-pages.mjs` | 生产构建通过；**19/19 页面** console error 0、JS 异常 0、HTTP >= 400 0、失败请求 0，截图 **24 张**（V4.1 三页在 `docs/evidence/v4.1/`） |
| 页面交互 | `node scripts/e2e-v41-ui.mjs` | **33/33** 断言通过：真浏览器点通「新建→审核→出库→分批入库(12+8)→登记短少→在途汇总核对→差异处理」全链路；独立库存与调拨夹具自建自清 |

实测中发现的三个真实问题（均已修复并沉淀）：① e2e 模块顶层提前签发 `sys_session` 被夹具 `cleanup()` 按前缀误删 → 401（坑库 #31）；② 前端页面未解包 `Result.data` 导致接口 200 有数据而表格恒空（V4.1 三页 + 顺带修复 V4.0 三页）；③ 差异责任方为后端枚举 `CARRIER/WAREHOUSE/OWNER/UNKNOWN`，改为 `<el-select>` + api 层单一真源 `RESPONSIBLES`。

## 8. 修订记录

| 日期 | 版本 | 变更点 |
|---|---|---|
| 2026-12-29 | v1.0 | 初稿：F-01~F-06 设计、13 端点契约、登记表清单、D1~D7 决策 |
| 2026-12-30 | v1.1 | 回填 S8 三层验证记录与实测修复项；补 `scripts/e2e-v41-ui.mjs` 页面交互验收 |
