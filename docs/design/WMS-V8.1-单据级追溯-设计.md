# WMS V8.1 单据级追溯与全链路查询 · 设计文档

> 版本：V8.1（只读版）
> 归属模块：`wms-inventory`（后端） + `wms-web/src/views/v81_trace`（前端）
> 上游依据：`docs/plans/WMS-未完成功能梳理与10版本规划.md` §V8.1（清单 3-19：批次/SN 追溯 → 单据级链路）

---

## 1 目标与范围

### 1.1 目标

把清单 3-19 从「批次 / SN 追溯」补成**单据级链路**，且**出入库对称**：

| 链路 | 节点数 | 节点顺序 |
| --- | --- | --- |
| 入库 | 5 | 入库单 → 收货记录 → 上架任务 → 库存流水 → 当前库存 |
| 出库 | 6 | 出库单 → 库存分配 → 拣货任务 → 复核 → 打包 → 发运 |

交付四件事：

1. **入库链路端点**、**出库链路端点**：返回节点数组，每节点带时间戳、操作人、数量、单据号。
2. **流水分页增加可选过滤**：复用既有流水分页端点 `POST /wms_inventory_txn/page`（及其 `/export`），
   只新增两个**可选**入参 `refOrderNo`（关联单据号）、`txnType`（作业类型）；不传时行为与改造前完全一致。
3. **节点挂批次 / SN**：每个节点带 `batchNo` + `snList` + `snTotal`，与既有批次追溯
   （`POST /wms_inventory/v4/trace/forward`）和 SN 台账（`wms_sn_registry`）互通。
4. **召回导出复用既有 trace 导出**：前端直接调用既有 `GET /wms_inventory/v4/trace/recall-export`，
   本版**不新建**任何导出端点、不新建导出体系。

### 1.2 关键约束（已实现）

- **只读聚合，不新增业务表**：`docs/sql/V8.1__doc_trace.sql` 是**零 DDL** 文件，只做 `schema_version` 幂等记账。
- **强制时间窗 + 条数上限**：默认 90 天 / 500 行；上限 180 天 / 2000 行；超限抛明确中文错误。
- **越权返回空集**：货主 / 仓库数据权限收窄进 SQL，越权单据返回 `HTTP 200 + code 0 + nodes=[]`，不返回 500/403。
- **不改既有端点语义**：`WmsInventoryTxnController` 只在 `page` / `export` 里加了两个 `if (StringUtils.hasText(...))` 分支。

### 1.3 不做什么（明确排除）

1. **不写库存**：不改 `wms_inventory.qty_on_hand / qty_allocated / qty_locked`，不写 `wms_inventory_txn`，
   不写任何业务表（`inventoryWrites = 0` 硬编码在响应里，可被前端/测试断言）。
2. **不建新表、不建索引**：不加 DDL（见 §4.5「建议索引」由接手方评估后手工执行）。
3. **不改路由与菜单**：不改 `wms-web/src/router/index.js`、`menu-groups.js`、`scripts/**`，不插 `sys_menu`（见 §6 建议 SQL）。
4. **不写 e2e**：`scripts/e2e-*.mjs` 归整体验收方，本版不产出。
5. **不重构 V4.0 追溯**：批次追溯 / SN 台账 / 召回导出全部按原样复用，不复制一份实现。
6. **不做跨仓调拨链路**：调拨（`wms_transfer_order`）不在本版 6 节点内，避免链路发散。
7. **不承诺全量历史**：超过时间窗（>180 天）的历史链路不返回，属设计取舍，不是缺陷。

### 1.4 并发边界（与 V8.2 并存）

本版只**新增**文件，绝不修改/删除 `V82*` 与 `WmsStocktakeOrderController` / `WmsStocktakeItemController`：

- 新增：`wms-inventory/.../controller/V81TraceController.java`
- 新增：`wms-inventory/.../service/V81TraceService.java`
- 新增：`wms-inventory/.../common/auth/V81ApiPerms.java`
- 改动（仅加可选入参）：`dto/WmsInventoryTxnPageDTO.java`（手写区加 `refOrderNo` / `txnType` 两个字段）、
  `controller/WmsInventoryTxnController.java`（生成区只留一行 `applyV81TraceFilters(wrapper, dto)` 调用，
  过滤实现放**手写区** `applyV81TraceFilters(...)`，重新生成代码不会丢逻辑）

---

## 2 链路节点定义

统一节点结构（后端聚合，前端只读渲染）：`nodeType / nodeLabel / seq / occurredAt / operatorId / operatorName /
qty / docNo / status / batchNo / skuId / skuName / locationId / locationCode / snList / snTotal / detail{...}`。

- `occurredAt`：节点发生时间，统一格式 `yyyy-MM-dd HH:mm:ss`；节点按该字段升序排序后重排 `seq`（1 起）。
- `qty`：数量口径见下表，`BigDecimal` 去尾零转字符串；无数量概念时 `null`。
- `operatorId`：库里是 id 的取 id（`refNameResolver.fillUsers` 回填 `operatorName`）；
  库里是用户名的（复核人 `checker`、打包人 `operator`、装车单 `create_by`）直接写 `operatorName`。
- `snList`：`wms_sn_registry` 中 `owner_id = 单据货主 AND batch_no = 该节点批次` 的前 100 条；
  `snTotal` 为同条件 `COUNT(*)`，超过 100 条只标注总数，前端提示裁剪。
- `detail`：原始字段回显（只读，前端不可改写），键名与本文档同名。
- 节点 1（入库单/出库单）的 `batchNo` 是**单据级批次摘要**：单据明细去重批次前 20 个逗号拼接，
  超过则追加「等 N 个批次」；完整去重批次清单见响应顶层 `batchNos`。其余节点 `batchNo` 为单值（行级批次）。

### 2.1 入库链（5 节点）

| seq | nodeType | nodeLabel | 取数表 | 判定条件 | 时间戳 | 操作人 | 数量 | 单据号 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 1 | `INBOUND_ORDER` | 入库单 | `wms_inbound_order`（+`wms_inbound_order_item`） | `order_no = ? AND deleted = 0`（+货主/仓库权限） | `created_at` | `operator_id` | 明细 `SUM(expected_qty)` | `order_no` |
| 2 | `RECEIPT` | 收货记录 | `wms_receipt_record` | `order_id = 单据id AND deleted = 0`，`ORDER BY received_at, id` | `received_at` | `operator_id` | `received_qty` | `order_no` |
| 3 | `PUTAWAY` | 上架任务 | `wms_putaway_task` | `order_id = 单据id AND deleted = 0` | `finished_at`，为空取 `created_at` | `assignee_id` | `done_qty`，为 0 时取 `task_qty` | `task_no` |
| 4 | `TXN` | 库存流水 | `wms_inventory.wms_inventory_txn` | `ref_order_no = 单据号 AND deleted = 0 AND created_at >= 窗口起点` | `created_at` | `operator_id` | `qty_change`（正负） | `txn_no` |
| 5 | `STOCK` | 当前库存 | `wms_inventory.wms_inventory` | `warehouse_id = 单据仓 AND owner_id = 单据货主`，且 `sku_id IN 单据SKU`、`batch_no IN 单据批次` | `update_time` | 无 | `qty_on_hand` | `order_no`（快照归属单） |

补充说明：

- 节点 4 不按 `txn_type` 过滤：入库单号自身的流水（`RECEIPT` / `PUTAWAY` / `ADJUST` 更正）都属于该单据的链路痕迹。
- 节点 5 是**快照节点**：无操作人、无历史，代表「这条链路现在的落点」。库存行按 `qty_on_hand DESC, id ASC` 取前 N。

### 2.2 出库链（6 节点）

| seq | nodeType | nodeLabel | 取数表 | 判定条件 | 时间戳 | 操作人 | 数量 | 单据号 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 1 | `OUTBOUND_ORDER` | 出库单 | `wms_outbound_order`（+`wms_outbound_order_item`） | `order_no = ? AND deleted = 0`（+权限） | `created_at` | `create_by` | 明细 `SUM(order_qty)` | `order_no` |
| 2 | `ALLOCATION` | 库存分配 | `wms_inventory.wms_allocation` | `order_id = 单据id AND deleted = 0 AND created_at >= 窗口起点` | `created_at` | 无 | `allocated_qty` | `order_no` |
| 3 | `PICK` | 拣货任务 | `wms_pick_task` | `order_id = 单据id AND deleted = 0` | `finished_at`，为空取 `created_at` | `assignee_id` | `picked_qty`，为 0 时取 `task_qty` | `task_no` |
| 4 | `CHECK` | 复核 | `wms_pda_check_record` | `(order_id = 单据id OR order_no = 单据号) AND deleted = 0` | `checked_at` | `checker`（用户名） | `checked_qty` | `check_no` |
| 5 | `PACKAGE` | 打包 | `wms_package` | `(order_id = 单据id OR order_no = 单据号) AND deleted = 0` | `create_time` | `operator`（用户名） | `item_json` 内各元素 `qty` 合计（解析失败为 `null`，`detail.itemJson` 回显原文） | `package_no` |
| 6 | `SHIPMENT` | 发运 | ①`wms_load_order_item` JOIN `wms_load_order`；②`wms_shipment` | ①`i.order_no = 单据号 AND i.deleted = 0 AND l.deleted = 0`；②`order_id = 单据id AND deleted = 0` | ①`l.shipped_at` → `i.loaded_at` → `l.create_time`；②`shipped_at` | `l.create_by`（用户名） | `null`（数量见 `detail.packageCount/totalWeight`） | `load_no` / `shipment_no` |

发运节点的**退化规则**：当装车单、发货单都不存在、且出库单 `status = SHIPPED` 时，
用出库单自身的 `updated_at / carrier / tracking_no` 生成一个 `detail.source = "wms_outbound_order（无装车单/发货单，退化为单据自身承运信息）"` 的节点，
保证「已发运的单据至少有 6 个节点类中的发运落点」，不出现链路断尾。

---

## 3 接口契约

> 统一网关前缀 `/api/demo`（前端 `BASE = '/api/demo'`），下表路径为**后端 Controller 真实路径**。
> 统一响应：`{ code, msg, data }`，`code = 0` 成功；业务失败 `code = 40000`；HTTP 恒 200。

### 3.1 元数据

`GET /wms_inventory/v81/meta` ｜ 权限点 `wms:v8.1:trace`

出参 `data`：

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `version` | String | 固定 `V8.1` |
| `readOnly` | Boolean | 固定 `true` |
| `inventoryWrites` | Integer | 固定 `0`（本版不改任何库存数量） |
| `caliber` | String | 口径文案，与本文档 §2 同源 |
| `nodeDefinitions.inbound[]` | Array | 5 个节点定义 `{seq, nodeType, nodeLabel, sourceTable, rule}` |
| `nodeDefinitions.outbound[]` | Array | 6 个节点定义，同上 |
| `limits` | Object | `defaultWindowDays=90 / maxWindowDays=180 / defaultMaxNodes=500 / maxNodesCap=2000 / snPerNode=100` |
| `sourceTables[]` | Array | 链路用到的 16 张表（含库名限定） |
| `txnPageFilters[]` | Array | 流水分页新增的可选入参说明（`refOrderNo` / `txnType`） |
| `permissions` | Object | `{trace, inbound, outbound}` 权限点 |
| `warehouses[]` / `owners[]` | Array | **已按数据权限收窄**的下拉数据 |
| `warehouseScope` / `ownerScope` | String 或 Array | `ALL` 或允许的 id 数组 |
| `currentUser` / `today` | String | 当前登录名 / 服务端今日 |

### 3.2 入库链路

`POST /wms_inventory/v81/trace/inbound` ｜ 权限点 `wms:v8.1:inbound`

入参（JSON body）：

| 字段 | 必填 | 类型 | 说明 |
| --- | --- | --- | --- |
| `inboundOrderNo` | 是 | String | 入库单号（精确匹配）；为空 → `40000 "入库单号不能为空（inboundOrderNo）"` |
| `windowDays` | 否 | Integer | 时间窗天数，默认 90，允许 1~180；越界 → `40000 "查询时间窗必须为 1~180 天（本次传入 X 天）"` |
| `maxNodes` | 否 | Integer | 节点条数上限，默认 500，允许 1~2000；越界 → `40000 "单次链路节点条数上限必须为 1~2000 行（本次传入 X 行）"` |
| `ownerId` | 否 | Long | 附加货主过滤（超出数据权限 → 空集） |
| `warehouseId` | 否 | Long | 附加仓库过滤（超出数据权限 → 空集） |

出参 `data`：见 §3.4「链路响应公共结构」，`orderType = INBOUND`。

### 3.3 出库链路

`POST /wms_inventory/v81/trace/outbound` ｜ 权限点 `wms:v8.1:outbound`

入参同 §3.2，单据号字段名为 `outboundOrderNo`（必填，错误文案 `出库单号不能为空（outboundOrderNo）`），
其余 `windowDays / maxNodes / ownerId / warehouseId` 完全一致。

出参 `data`：见 §3.4，`orderType = OUTBOUND`。

### 3.4 链路响应公共结构（两链路一致）

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `caliber` / `readOnly` / `inventoryWrites` | — | 同 §3.1 |
| `orderType` | String | `INBOUND` / `OUTBOUND` |
| `orderNo` | String | 查询的单据号 |
| `orderStatus` | String | 单据状态（`RECEIVED` / `SHIPPED` ...） |
| `orderTypeCode` | String | 单据业务类型（`PURCHASE` / `SALES` ...） |
| `warehouseId` / `ownerId` | String | 单据仓库 / 货主（入库另有 `supplierId`，出库另有 `customerId`） |
| `refNo` | String | 外部单号（ERP 单号） |
| `orderCreatedAt` | String | 单据创建时间 |
| `expectedQty`（入库）/ `orderQty`（出库） | String | 明细数量合计 |
| `carrier` / `trackingNo` | String | 仅出库返回 |
| `windowDays` / `windowStart` | Integer / String | 实际时间窗与窗口起点（服务端计算） |
| `maxNodes` | Integer | 实际生效的条数上限 |
| `nodeCount` | Integer | 节点实际条数 |
| `nodeTypes` | Array | 出现过的节点类型（去重，按链路顺序） |
| `batchNos` | Array | 单据明细的去重批次（最多原样返回，不截断） |
| `nodes[]` | Array | 节点数组，字段见 §2 统一节点结构 |
| `sourceTables[]` | Array | 同 §3.1 |
| `emptyReason` | String/null | 非空表示「未查到」：`入库单不存在或无权访问（越权货主/仓库一律返回空集）` / `出库单不存在或无权访问（…）` |

**空集语义**：单据不存在 **或** 越权 → `code = 0`、`nodeCount = 0`、`nodes = []`、`emptyReason` 有中文说明。
不区分「不存在」和「越权」，避免越权探测。

**超限语义**：节点数 > `maxNodes` → `code = 40000`，
文案 `链路节点数超过单次上限 500 行（实际≥501 行），请缩小时间窗（当前 90 天）后重试`（不静默截断）。

### 3.5 既有流水分页新增可选入参

`POST /wms_inventory_txn/page`、`POST /wms_inventory_txn/export`（既有端点，**仅加可选入参**）

| 字段 | 必填 | 类型 | 说明 |
| --- | --- | --- | --- |
| `refOrderNo` | 否 | String | 关联单据号，**精确匹配**；空白视为不过滤 |
| `txnType` | 否 | String | 作业类型（`RECEIPT` / `PUTAWAY` / `PICK` / `SHIP` / `ADJUST` / `TRANSFER` / `MOVE`），精确匹配 |

索引提示：`wms_inventory_txn` 既有 `idx_ref_order(ref_order_no)`，单据号过滤可命中；
`txn_type` 单独过滤走 `idx_type_time` 前缀或全表小范围扫描（流水表数据量级可控）。

实现位置：过滤逻辑在 `WmsInventoryTxnController` **手写区**的 `applyV81TraceFilters(wrapper, dto)`，
`page` / `export` 的生成区各只有一行调用；`WmsInventoryTxnPageDTO` 的两个字段也写在手写区，代码重新生成不会被覆盖。

### 3.6 复用既有端点（本版不新增）

| 用途 | 端点 | 权限点 |
| --- | --- | --- |
| 批次正向追溯（节点批次下钻） | `POST /wms_inventory/v4/trace/forward`，入参 `{ownerId, batchNo, skuId?}` | `wms:v4:trace` |
| 召回导出（CSV 下载） | `GET /wms_inventory/v4/trace/recall-export?ownerId&batchNo&skuId` | `wms:v4:trace` |

---

## 4 性能与安全

### 4.1 时间窗（服务端强制）

- 默认 `DEFAULT_WINDOW_DAYS = 90`，硬上限 `MAX_WINDOW_DAYS = 180`，入参越界直接 `40000` 中文报错。
- 窗口起点 = `服务端当前时间 - windowDays`，以 `yyyy-MM-dd HH:mm:ss` 参与 SQL 比较。
- 所有「流水类」查询（`wms_inventory_txn`、`wms_allocation`）都带 `created_at >= 窗口起点`；
  单据头 / 明细 / 收货 / 上架 / 拣货 / 复核 / 打包 / 装车都按 `order_id | order_no` 精确命中唯一键或普通索引，
  不存在无条件全表扫描。

### 4.2 条数上限（双保险）

- 入参 `maxNodes` 默认 500，硬上限 2000。
- **每条子查询都带 `LIMIT maxNodes + 1`**（收 +1 只为了能判断"超了"）；聚合后若 `nodes.size() > maxNodes` 抛中文错误。
- 单节点 SN 上限 `SN_PER_NODE = 100`（`LIMIT 100` + 单独 `COUNT(*)` 出 `snTotal`），批次维度做查询缓存避免 N+1。

### 4.3 越权处理（fail-closed，返回空集）

- 货主：`OwnerScopeGuard.allowedOrNull()`；仓库：`WarehouseScopeGuard.allowedOrNull()`。
  - `null` = 不限制；空集 = 追加 `AND 1 = 0`；非空 = 追加 `AND owner_id IN (...)` / `AND warehouse_id IN (...)`。
- 权限收窄进**单据头查询**，所以越权时查不到单据 → 走 `emptyResult()` 返回空集，**不抛 403、不抛 500**。
- 入参显式传了越权 `ownerId / warehouseId` 时同样落到空集（不会因为"指定了越权货主"而报错）。
- 查询端点不放宽权限：仍走 `PermissionChecker` 的端点-权限点映射（未注册即拒绝）。

### 4.4 只读保证

- 服务层只使用 `JdbcTemplate.queryForList / queryForObject`，**没有任何 INSERT/UPDATE/DELETE**。
- 响应里 `readOnly: true`、`inventoryWrites: 0` 可被测试断言。
- 因为本版零写端点，**不需要 requestId 幂等键**（铁律 2 的适用前提不存在）；
  `docs/sql/V8.1__doc_trace.sql` 用 `INSERT IGNORE` 保证迁移可重复跑。

### 4.5 建议索引（不在本版自动执行）

现状已够用：`wms_inventory_txn` 有 `idx_ref_order(ref_order_no)`、`idx_type_time(txn_type, created_at)`、`idx_sku_time`；
`wms_inventory` 有 `uk_inv(warehouse_id, owner_id, sku_id, location_id, batch_no)`；
`wms_allocation` 有 `idx_order(order_id)`；`wms_pick_task` / `wms_putaway_task` / `wms_receipt_record` 均有 `idx_order(order_id)`；
`wms_pda_check_record` 有 `idx_order(order_id, checked_at)`；`wms_load_order_item` 有 `idx_load_item_order(order_id)`。

仅在**流水量级 > 千万行**且慢查询实测命中不到索引时，再手工执行（MySQL 无 `CREATE INDEX IF NOT EXISTS`，硬加会破坏迁移幂等，故不进迁移文件）：

```sql
-- 候选 1：单据号 + 时间窗组合（当前 idx_ref_order 单列已可命中，收益取决于单号流水行数分布）
ALTER TABLE wms_inventory.wms_inventory_txn ADD INDEX idx_txn_ref_time (ref_order_no, created_at);
-- 候选 2：分配按单据 + 时间窗（当前 idx_order 单列已可命中）
ALTER TABLE wms_inventory.wms_allocation ADD INDEX idx_alloc_order_time (order_id, created_at);
-- 候选 3：SN 按货主 + 批次分页（现状 idx_sn_owner_sku(owner_id, sku_id, status) 只能用到 owner_id 前缀，批次过滤要回表）
ALTER TABLE wms_sn_registry ADD INDEX idx_sn_owner_batch (owner_id, batch_no, id);
```

---

## 5 前端页面与交互

### 5.1 文件

| 文件 | 说明 |
| --- | --- |
| `wms-web/src/views/v81_trace/index.vue` | 单据级追溯查询页（单页双链路） |
| `wms-web/src/views/v81_trace/api.js` | 本版 3 个端点 + 复用 V4.0 的批次追溯 / 召回导出 |

### 5.2 建议路由（需接手方另行添加，本版不改路由文件）

在 `wms-web/src/router/index.js` 的 `routes` 数组里（`...genRoutes` 之前）追加：

```js
{
  path: '/v81',
  component: Layout,
  meta: { title: '单据级追溯与全链路查询' },
  children: [
    { path: 'trace', name: 'V81Trace', component: () => import('@/views/v81_trace/index.vue'), meta: { title: '单据级追溯' } }
  ]
}
```

最终访问路径 `/v81/trace`。若走 `sys_menu` 动态菜单（见 §6），`component` 填 `v81_trace/index`。

### 5.3 交互流程

1. 进页面 `created` 拉 `/wms_inventory/v81/meta`：填充仓库/货主下拉（已是权限收窄后的数据）、时间窗、节点上限、节点定义表。
2. 顶部双链路切换（入库 / 出库）→ 输入单据号 → 「查询链路」：按订单类型调用对应端点，参数 = 单据号 + `windowDays` + `maxNodes` +（可选 warehouseId / ownerId）。
3. 四个 KPI：链路节点数 / 涉及批次数 / 时间窗 / 节点上限。
4. 单据快照行：状态、单据类型、创建时间、仓库、货主、供应商或客户、预计/订单数量、时间窗起点。
5. **链路时间线**（`el-timeline`）：每节点展示节点名、时间、单据号、数量、操作人、状态、批次、SKU、库位；有 SN 时展示前 100 条与总数；`detail` 以「中文标签=值」拼接，供核对。
6. **节点明细表**：同上信息表格化，末列「互通」按钮：
   - `批次追溯` → `POST /wms_inventory/v4/trace/forward`（货主取链路 header 的 `ownerId`，批次/ SKU 取当前节点），弹窗展示流水级正向追溯。
   - `召回导出` → `GET /wms_inventory/v4/trace/recall-export`（`responseType: blob`），下载 `wms-v4-recall-<批次>.csv`。
7. `emptyReason` 非空时用 `el-alert` 黄色提示（越权/不存在统一为「空集」），不弹错误。
8. 超限/参数错误由请求拦截器统一弹 `code 40000` 的中文提示（页面不重复提示）。

### 5.4 前端只读约定

- 页面上**没有任何**写操作按钮（无新增/修改/删除/确认/调整），只有查询与导出。
- 所有业务字段来自后端聚合结果，页面不派生、不覆盖数量与批次。

---

## 6 权限点与菜单建议

### 6.1 权限点（已注册，fail-closed）

`V81ApiPerms implements ApiPermContributor`（放 `wms-inventory/.../common/auth/`，不改 `wms-common`）：

| 权限点 | 覆盖端点 |
| --- | --- |
| `wms:v8.1:trace` | `GET /wms_inventory/v81/meta` |
| `wms:v8.1:inbound` | `POST /wms_inventory/v81/trace/inbound` |
| `wms:v8.1:outbound` | `POST /wms_inventory/v81/trace/outbound` |

导出不新增权限点：召回导出走既有 `wms:v4:trace`（`/wms_inventory/v4/trace/recall-export`），避免出现第二套导出权限。

### 6.2 菜单建议（本版不写入 SQL，需接手方执行）

```sql
-- 菜单：单据级追溯（type=1 菜单页，type=2 按钮级权限），id 段 810101~810103 与既有版本不冲突
INSERT IGNORE INTO sys_menu (id, parent_id, name, path, component, perms, type, sort, status, deleted) VALUES
  (810101, 0,      '单据级追溯',     '/v81/trace', 'v81_trace/index', 'wms:v8.1:trace',    1, 8101, 1, 0),
  (810102, 810101, '入库链路查询',   '',           '',                'wms:v8.1:inbound',  2, 8102, 1, 0),
  (810103, 810101, '出库链路查询',   '',           '',                'wms:v8.1:outbound', 2, 8103, 1, 0);

INSERT IGNORE INTO sys_role_menu (role_id, menu_id) VALUES
  (1, 810101), (1, 810102), (1, 810103),
  (2, 810101), (2, 810102), (2, 810103),
  (3, 810101), (3, 810102), (3, 810103),
  (4, 810101), (4, 810102), (4, 810103);
```

> 注意：`sys_role_menu` 的 role 段请按现场实际角色补（上面 1~4 为演示口径）。若角色只给 `wms:v8.1:inbound`，
> 页面 `meta` 仍可加载（`wms:v8.1:trace` 需一并授予，否则下拉为空、页面顶部提示 403 由拦截器弹出）。

---

## 7 交接要点（给接手方 WorkBuddy）

### 7.1 命令

```bash
# 后端编译（wms-common 未 install 到本地仓库时，必须带 -am 才能解析同仓依赖）
& "C:\dev\maven\bin\mvn.cmd" -o -pl wms-inventory -am -DskipTests compile
# 离线不可用就去掉 -o：
& "C:\dev\maven\bin\mvn.cmd" -pl wms-inventory -am -DskipTests compile

# 迁移（零 DDL 版本，仅记账；可重复跑）
bash scripts/db-migrate.sh

# 前端（统一由验收方跑，本版未执行）
cd wms_web && npm run build
```

### 7.2 要验什么（按顺序）

1. **编译零错误**：上面 compile 必须 `BUILD SUCCESS`。
2. **权限点已注册**：启动后调 `GET /api/demo/wms_inventory/v81/meta`，
   - 无 token → 401；
   - 有 token 但无 `wms:v8.1:trace` → 403（fail-closed 生效）。
3. **入库链路 5 节点**：找一张 `RECEIVED` / `PUTAWAY_DONE` 的入库单（如 `db/init_tables.sql` 的演示单），
   `POST /wms_inventory/v81/trace/inbound {"inboundOrderNo":"<单号>"}`：
   - `nodeCount >= 4`，`nodeTypes` 至少包含 `INBOUND_ORDER`、`RECEIPT`、`PUTAWAY`；
   - 若该单产生过流水，`TXN` 节点存在；若库存表有对应批次，`STOCK` 节点存在；
   - 每个节点 `occurredAt` 非空、`qty` 有值（PACKAGE/SHIPMENT 允许 `null`）、`docNo` 非空。
4. **出库链路 6 节点**：拿已发运出库单（`status=SHIPPED`，且有装车单/发货单更佳）：
   - `nodeTypes` 覆盖 `OUTBOUND_ORDER → ALLOCATION → PICK → CHECK → PACKAGE → SHIPMENT`；
   - `SHIPMENT` 节点 `detail.source` 为 `wms_load_order` / `wms_shipment` / 退化文案之一。
5. **越权返回空集**：用只有某货主权限的账号查别的货主的单据号 →
   `code=0`、`nodeCount=0`、`emptyReason` 有中文说明，**HTTP 200 且不是 403/500**。
6. **上限报错**：`{"inboundOrderNo":"...","windowDays":365}` → `code=40000`，msg 含「查询时间窗必须为 1~180 天」；
   `{"...","maxNodes":5000}` → msg 含「单次链路节点条数上限必须为 1~2000 行」。
7. **流水可选过滤**：`POST /wms_inventory_txn/page {"pageNum":1,"pageSize":10,"refOrderNo":"<单号>"}` 只回该单流水；
   不传 `refOrderNo`/`txnType` 时结果与改造前一致（行数、顺序不变）。
8. **只读回归**：调链路前后对比 `wms_inventory.qty_on_hand / qty_allocated / qty_locked` 与
   `wms_inventory_txn` 行数，必须**完全没变**。
9. **前端页面**：`/v81/trace` 能加载、双链路切换、时间线与明细表渲染、批次追溯弹窗、召回导出下载出 CSV。

### 7.3 别碰什么

- **别改** `wms-web/src/router/index.js`、`menu-groups.js`、`scripts/**`、根 `pom.xml`、各 `application.yml`（本版刻意留白，改动需单独评审）。
- **别动** V4.0 追溯实现（`V40Controller` / `V40TraceService`）、SN 台账写入口（`registerSn`）。
- **别动** `wms-common/**`、`wms-inbound/**`、`wms-outbound/**`、`wms-master/**`：本版一行未改。
- **别动** `V82*` 与 `WmsStocktakeOrderController` / `WmsStocktakeItemController`（并行开发的盘点差异审核）。
- **别在迁移文件里加索引/建表**：`V8.1__doc_trace.sql` 是零 DDL 版本，加 DDL 会破坏「重复跑幂等」。
- **别把越权改成抛 403**：空集是需求（反越权探测），改了就违约。
- **别放宽时间窗/条数上限**：默认 90 天 / 500 行是性能护栏，需要放大走配置评审。

---

## 8 修订记录

| 版本 | 日期 | 变更 | 作者 |
| --- | --- | --- | --- |
| V8.1 | 2027-01-02 | 初版：单据级追溯（入库 5 节点 / 出库 6 节点）、流水分页可选 `refOrderNo`+`txnType`、节点挂批次/SN、召回导出复用 V4.0、零 DDL + `schema_version` 记账、3 个只读端点 + 3 个权限点 | 开发 agent（V8.1） |
| V8.1 验证 | 2027-01-02 | 已实施并验证：`V8.1__doc_trace.sql` 零 DDL 应用，补齐 `wms:v8.1:inbound`/`wms:v8.1:outbound` 按钮权限种子（810102/810103），`/v81/trace` 挂接菜单；`scripts/e2e-v81-trace.mjs` **103/103**；`readOnly=true`、全程零库存写入 | WMS 主线整合 |
