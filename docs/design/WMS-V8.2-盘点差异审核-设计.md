# WMS V8.2 盘点差异审核闭环 设计

> 版本：V8.2 ｜ 范围：清单 7-9「盘点差异直接落调整单」→「差异 → 原因码 → 审批 → 调整」 ｜ 编写：后端 + 前端 + SQL
> 适用仓库：`wms_warehouse-cloud`（后端 `wms-inventory`、前端 `wms-web`）

---

## 1 目标与范围

### 1.1 目标（要做什么）

把盘点差异从「确认即调账」升级为可审计的闭环，共 5 件事：

| 编号 | 目标 | 落地位置 |
| --- | --- | --- |
| F-01 | 差异原因码**列转行字典**（新增原因码零 DDL） | 表 `wms_stocktake_diff_reason` + `V82StocktakeDiffService#reasonSave/reasonToggle/reasonPage` |
| F-02 | 差异行落表并**快照**账面量/实盘量/差异量（数量只读） | 表 `wms_stocktake_diff`（`diff_qty` 为生成列）+ `diffSync` |
| F-03 | 盘点专用 `flow_code` 挂既有 `sys_flow_def` 审批体系 | `sys_flow_def` 500082 `flow_code=wms_stocktake_diff` + `diffSubmit/diffApprove/diffReject/diffFlow` |
| F-04 | **只有审核通过**才能生成调整单；未审不得动库存 | `diffAdjust`（唯一调库存端点，内部强校验「无未审差异」） |
| F-05 | 冻结释放校验 + 差异率/原因分布并入既有盘点报表 | `POST /wms_inventory/v82/stocktake/{id}/unfreeze`（未审差异 → `code=40821`）、`GET /wms_inventory/reports/stocktake?dimension=REASON` |

**核心不变量**（本版本验收即按此看）：

1. 库存数量变动只经 `com.wms_warehouse.service.InventoryCoreService`，全仓库无 `UPDATE wms_inventory.qty_*`；本版本只有 `diffAdjust` 一个端点会触发该调用。
2. 有变动必有流水，且 `qty_after - qty_before = qty_change`（由 `InventoryCoreService` 保证，本版本只传 `ADJUST` + `ref_order_no=调整单号`）。
3. 审批（`diff/approve`、`diff/reject`）**只改状态与原因码**，返回体固定 `inventoryWrites: 0`；驳回行不生成调整单。
4. 所有写端点 `requestId` 幂等，重放返回 `replayed:true`（占位表 `wms_request_log`）。
5. 差异数量 / 账面量 / 实盘量前后端双层只读：后端 `INSERT` 不接收这三个字段，`diff_qty` 是 MySQL 生成列，任何代码写不进去。
6. 权限点按仓库既有 fail-closed 写法（`V82ApiPerms implements ApiPermContributor`，未注册 → 读写都拒绝）。

### 1.2 不做什么（明确排除，避免误期待）

- **不改既有端点返回结构**：`WmsStocktakeOrderController` / `WmsStocktakeItemController`（含 `create/freeze/count/confirm`）端点、路径、返回字段一律不动；只在其服务实现里加一个**只读守门**。
- **不动路由与菜单**：`wms-web/src/router/index.js`、`menu-groups.js` 未修改，页面靠手工路由（见 §7）。
- **不写 e2e 脚本**、不改 `scripts/**`、不改根 `pom.xml` / `application.yml` / `wms-common/**` / 其它域（inbound/outbound/master）代码与视图。
- **不做多级审批、不做会签、不做审批超时升级**：沿用 `BuiltinFlowService` 单节点审批（`warehouse_manager` 角色）。
- **不做盘点差异的分摊/金额结算**：只按数量调整，不涉及成本、财务凭证。
- **不碰 V8.1 单据级追溯**：`wms-inventory` 中由另一路并行开发新增的 `V81*` 文件不得修改/删除（本版本新增文件全部以 `V82` 前缀命名）。

---

## 2 表结构与原因码字典

> 迁移脚本：`docs/sql/V8.2__stocktake_diff_approval.sql`（`scripts/db-migrate.sh` 执行，**默认库 `wms_warehouse`**，可重复跑）。
> 为什么放主库：内置审批流 `BuiltinFlowService` 用主库连接直接 `UPDATE <table_name> SET <status_col>`，业务表必须在主库；库存域读写单独经 `V82InvBridge`（方法级 `@DS("inv")`）。

### 2.1 `wms_stocktake_diff_reason` 差异原因码字典（F-01）

| 列 | 类型 | 说明 |
| --- | --- | --- |
| `id` | BIGINT PK | 原因码 ID |
| `reason_code` | VARCHAR(32) | 业务键，`uk_v82_reason_code(reason_code, deleted)`，格式 `^[A-Z][A-Z0-9_]{1,31}$` |
| `reason_name` | VARCHAR(64) | 展示名 |
| `diff_direction` | VARCHAR(8) | `PROFIT` 仅盘盈 / `LOSS` 仅盘亏 / `BOTH` 通用（**方向不匹配会被拒绝**） |
| `category` | VARCHAR(32) | 作业 / 系统 / 外部 / 管理 |
| `sort_no` | INT | 排序 |
| `enabled` | TINYINT | 1 启用 / 0 停用（停用只影响新差异能否选用，历史行不受影响） |
| `remark` | VARCHAR(255) | 备注 |
| `create_time/update_time/create_by/update_by/deleted` | — | 仓库通用审计列 |

**列转行 = 零 DDL**：新增原因码只是 `INSERT` 一行，不新增列/表。种子 10 条：`PICK_MISS / PUTAWAY_MISS / MIS_PLACEMENT / DAMAGE_SCRAP / RECEIPT_QTY_ERR / SYSTEM_SYNC / UNIT_CONVERT / THEFT_LOSS / SUPPLIER_SHORT / COUNT_ERR`。

### 2.2 `wms_stocktake_diff` 差异审核行（F-02）

| 列 | 类型 | 说明 |
| --- | --- | --- |
| `id` | BIGINT PK | 差异行 ID（审批 `bizId`） |
| `stocktake_id` / `stocktake_no` | BIGINT / VARCHAR(64) | 盘点单（单号冗余，便于流水与报表追溯） |
| `item_id` | BIGINT | 来源 `wms_inventory.wms_stocktake_item.id`，`uk_v82_diff_item(stocktake_id, item_id, deleted)` 保证一明细一差异行 |
| `inventory_id` / `warehouse_id` / `owner_id` / `sku_id` / `location_id` / `batch_no` | — | 定位库存的唯一键要素 |
| `system_qty` / `counted_qty` | DECIMAL(14,3) | 账面量 / 实盘量（**快照，只读**） |
| `diff_qty` | DECIMAL(14,3) **GENERATED ALWAYS AS (counted_qty - system_qty) STORED** | 差异量（生成列 → 任何代码无法写入，保证「数量只读」） |
| `reason_code` / `reason_remark` | VARCHAR | 原因码 + 说明 |
| `diff_status` | VARCHAR(16) | 业务状态，见 §3 |
| `approval_status` | VARCHAR(8) | 审批状态 `0/1/2/3`，**由 `sys_flow_def` 驱动**（`status_col=approval_status`） |
| `adjust_id` / `adjust_no` | BIGINT / VARCHAR(64) | 审核通过并调整后回填的调整单（`ref_order_no`） |
| `submit_by/submit_at/audit_by/audit_at/reject_reason` | — | 审批留痕（驳回原因必填） |
| `request_id` / `caliber` | — | 幂等键 / 口径说明 |
| `create_time/update_time/create_by/update_by/deleted` | — | 审计列 |

索引：`uk_v82_diff_item`、`idx_v82_diff_order(stocktake_id, diff_status)`、`idx_v82_diff_approval(approval_status)`、`idx_v82_diff_wh(warehouse_id, sku_id)`、`idx_v82_diff_reason(reason_code)`。

### 2.3 `wms_stocktake_adjust` 盘点调整单（F-04）

| 列 | 类型 | 说明 |
| --- | --- | --- |
| `id` / `adjust_no` | BIGINT / VARCHAR(64) | 调整单号 `STA + yyyyMMddHHmmssSSS + 3位序号`（`QtyUtils.nextNo("STA")`），`uk_v82_adjust_no` |
| `stocktake_id/stocktake_no/warehouse_id` | — | 归属 |
| `diff_count` | INT | 本次纳入调整的差异行数 |
| `profit_qty` / `loss_qty` / `net_qty` | DECIMAL(14,3) | 盘盈合计 / 盘亏合计（正数）/ 净差异 |
| `rejected_qty` | DECIMAL(14,3) | 本单已驳回差异的绝对值合计（**不调库存**，仅留痕） |
| `status` | VARCHAR(16) | 固定 `EXECUTED`（生成即执行；审批已在差异行完成） |
| `executed_at` / `request_id` / 审计列 | — | — |

### 2.4 `sys_flow_def` 500082（F-03）

```sql
INSERT INTO sys_flow_def (id, flow_code, flow_name, table_name, status_col, nodes, enabled, remark)
SELECT 500082, 'wms_stocktake_diff', '盘点差异审核', 'wms_stocktake_diff', 'approval_status',
  '[{"from":"0","to":"1","name":"提交差异审核"},{"from":"1","to":"2","rejectTo":"3","roleCode":"warehouse_manager","name":"仓储主管审核"}]',
  1, 'V8.2：盘点差异必须审核通过才生成调整单并变动库存；停用后提交审核必须报错'
WHERE NOT EXISTS (SELECT 1 FROM sys_flow_def WHERE flow_code = 'wms_stocktake_diff');
```

- `table_name` / `status_col` 受 `BuiltinFlowService` 的标识符白名单正则约束，必须是主库真实表与列。
- **审批流未配置或 `enabled<>1` 时，`diff/submit` 在调用审批服务之前就用中文报错拒绝**（不是静默通过）：
  - 未配置：`盘点差异审核流未配置（flow_code=wms_stocktake_diff），请先在「流程定义」中创建并启用该审核流后再提交审核`
  - 已停用：`盘点差异审核流已停用（flow_code=wms_stocktake_diff），请启用后再提交审核`

---

## 3 状态机

### 3.1 两张状态表

**A. 业务状态 `diff_status`**

| 值 | 含义 | 谁能进来 |
| --- | --- | --- |
| `NEW` | 差异行已生成，未归类 | `diff/sync` |
| `REASONED` | 已打原因码，可提交 | `diff/reason` |
| `SUBMITTED` | 已提交审核（`approval_status=1`） | `diff/submit` |
| `APPROVED` | 审核通过待调整（`approval_status=2`，**库存未变**） | `diff/approve` |
| `ADJUSTING` | 调整抢占中（防并发重复调账的中间态） | `diff/adjust` 内部 |
| `ADJUSTED` | 已生成调整单并落库存流水（终态） | `diff/adjust` 内部 |
| `REJECTED` | 已驳回（`approval_status=3`，库存不变） | `diff/reject` |
| `VOID` | 已作废（差异归零或人工放弃，终态） | `diff/sync` 自动作废 |

**B. 审批状态 `approval_status`（`sys_flow_def` 驱动，本版本不自己写语义）**

| 值 | 含义 |
| --- | --- |
| `0` | 草稿（未提交） |
| `1` | 待审核 |
| `2` | 审核通过 |
| `3` | 审核驳回 |

### 3.2 合法跃迁（代码唯一来源：`V82StocktakeDiffService.DIFF_TRANSITIONS`）

```
NEW ──打原因码──▶ REASONED ──提交──▶ SUBMITTED ──通过──▶ APPROVED ──生成调整单──▶ ADJUSTING ──▶ ADJUSTED
 │                    │                  │
 │                    │                  └──驳回──▶ REJECTED ──重新打原因码──▶ REASONED
 └──差异归零──────────┴──▶ VOID（终态）
```

| 当前 | 允许目标 | 触发端点 |
| --- | --- | --- |
| `NEW` | `REASONED`, `VOID` | `diff/reason` / `diff/sync` |
| `REASONED` | `REASONED`(改原因码), `SUBMITTED`, `VOID` | `diff/reason` / `diff/submit` / `diff/sync` |
| `SUBMITTED` | `APPROVED`, `REJECTED` | `diff/approve` / `diff/reject` |
| `APPROVED` | `ADJUSTING` | `diff/adjust` |
| `ADJUSTING` | `ADJUSTED`（失败回退 `APPROVED`） | `diff/adjust` |
| `REJECTED` | `REASONED`, `VOID` | `diff/reason` / `diff/sync` |
| `ADJUSTED` / `VOID` | 无（终态） | — |

### 3.3 非法跃迁拒绝规则（一律抛业务异常，不静默跳过）

| 场景 | 错误文案（`code`） |
| --- | --- |
| 目标状态不在 `DIFF_TRANSITIONS` 里 | `非法状态跃迁：SUBMITTED → REASONED（仅允许 APPROVED / REJECTED）`（`40001`） |
| 申报/审核/调整时状态已被并发改掉（条件 `UPDATE` 影响行数≠1） | `差异行 {id} 状态已变化（可能已被另一请求调整），请刷新后重试`（`40001`） |
| 已进入审核流程后改原因码 | `差异行 {id} 已进入审核流程，不能改原因码（当前状态：SUBMITTED）`（`40001`） |
| 提交时未打原因码 | `差异行 {id} 未打原因码，不能提交审核`（`40000`） |
| 提交时审批流未配置 / 已停用 | 见 §2.4（`40000`） |
| 驳回不填原因 | `驳回必须填写原因（rejectReason）`（`40000`） |
| 原因码方向不匹配（如用 `LOSS` 码归盘盈行） | `原因码 {code} 只适用于盘亏，差异行 {id} 为盘盈`（`40000`） |
| 原因码不存在 / 已停用 | `原因码不存在：{code}`（`40400`）/ `原因码已停用，不能用于新差异：{code}`（`40000`） |
| **存在未审差异时解冻** | `存在 {n} 条未审核完成的差异（未提交/待审核/已通过未调整），不得解冻盘点单 {no}…`（**`40821`**） |
| **存在未审差异时生成调整单** | `盘点单 {no} 还有 {n} 条未审核完成的差异，不得生成调整单（未审不得动库存）`（**`40821`**） |
| 旧 `confirm` 遇到 V8.2 差异行 | `盘点单存在 {n} 条未审核完成的差异，不得解冻或调整库存…` / `该盘点单的差异已由 V8.2 调整单处理 {n} 条，禁止再用旧确认端点调账（防重复调整）`（**`40821`**） |
| 盘亏超过在库量 | `盘亏 {q} 超过当前在库 {onHand}（盘点期间库存已变动），请重新盘点`（`40000`） |

> `40821` = `V82StocktakeDiffService.DIFF_UNREVIEWED`，HTTP 仍 200，前端/脚本判 `body.code`。

---

## 4 接口契约

网关前缀 `/wms_inventory/**`（前端 `BASE = /api/demo`）。所有响应 `Result{code,msg,data}`，业务失败 `code!=200`。

| # | 方法 | 完整路径 | 权限点 | 幂等键（action） |
| --- | --- | --- | --- | --- |
| 1 | GET | `/wms_inventory/v82/stocktake/meta` | `wms:v8.2:diff` | — |
| 2 | POST | `/wms_inventory/v82/stocktake/reason/page` | `wms:v8.2:reason` | — |
| 3 | POST | `/wms_inventory/v82/stocktake/reason/save` | `wms:v8.2:reason` | `requestId`（`V82_REASON_SAVE`） |
| 4 | POST | `/wms_inventory/v82/stocktake/reason/toggle` | `wms:v8.2:reason` | `requestId`（`V82_REASON_TOGGLE`） |
| 5 | POST | `/wms_inventory/v82/stocktake/diff/sync` | `wms:v8.2:diff` | `requestId`（`V82_DIFF_SYNC`） |
| 6 | POST | `/wms_inventory/v82/stocktake/diff/page` | `wms:v8.2:diff` | — |
| 7 | POST | `/wms_inventory/v82/stocktake/diff/reason` | `wms:v8.2:diff` | `requestId`（`V82_DIFF_REASON`） |
| 8 | POST | `/wms_inventory/v82/stocktake/diff/submit` | `wms:v8.2:diff` | `requestId`（`V82_DIFF_SUBMIT`） |
| 9 | POST | `/wms_inventory/v82/stocktake/diff/approve` | `wms:v8.2:diff` | `requestId`（`V82_DIFF_APPROVE`） |
| 10 | POST | `/wms_inventory/v82/stocktake/diff/reject` | `wms:v8.2:diff` | `requestId`（`V82_DIFF_REJECT`） |
| 11 | GET | `/wms_inventory/v82/stocktake/diff/flow?diffId={id}` | `wms:v8.2:diff` | — |
| 12 | POST | `/wms_inventory/v82/stocktake/{id}/unfreeze` | `wms:v8.2:diff` | `requestId`（`V82_STOCKTAKE_UNFREEZE`） |
| 13 | POST | `/wms_inventory/v82/stocktake/diff/adjust` | `wms:v8.2:diff` | `requestId`（`V82_DIFF_ADJUST`） |
| 14 | GET | `/wms_inventory/reports/stocktake?warehouseId&from&to&dimension` | 既有报表权限点（未改） | — |

### 4.1 关键入参与返回

**#5 `diff/sync`**：入参 `{stocktakeId, requestId}`；要求盘点单 `status='FROZEN'`。
返回 `{stocktakeId, stocktakeNo, generatedCount, skippedCount, voidedCount, openCount, caliber, inventoryWrites:0}`。
已存在差异行（哪怕还是 `NEW`）一律**跳过不刷新**：差异数量是审核依据，不能事后改写。

**#7 `diff/reason`**：入参 `{diffId | diffIds[], reasonCode, remark, requestId}`。
返回 `{markedCount, reasonCode, reasonName, rows[], inventoryWrites:0}`。

**#8 `diff/submit`**：入参 `{diffIds[] , comment, requestId}` 或 `{stocktakeId, comment, requestId}`（整单提交所有 `REASONED` 行）。
返回 `{submittedCount, diffIds[], diffStatus:'SUBMITTED', approvalStatus:'1', flowCode, inventoryWrites:0}`。

**#9 `diff/approve`**：入参 `{diffId|diffIds[], comment, requestId}`。返回 `{approvedCount, diffIds[], diffStatus:'APPROVED', approvalStatus:'2', adjustRequired:true, adjustHint, inventoryWrites:0}`。

**#10 `diff/reject`**：入参 `{diffIds[], rejectReason, requestId}`。返回 `{rejectedCount, diffIds[], diffStatus:'REJECTED', approvalStatus:'3', rejectReason, inventoryWrites:0}`。

**#12 `unfreeze`**：入参 `{requestId}`；未审差异 → `code=40821`。成功返回 `{stocktakeId, stocktakeNo, releasedCount, pendingDiffCount:0, inventoryWrites:0}`。

**#13 `diff/adjust`**（唯一改库存）：入参 `{stocktakeId, requestId}`。
返回 `{stocktakeId, stocktakeNo, adjustId, adjustNo, status:'EXECUTED', adjustedCount, profitQty, lossQty, netQty, rejectedQty, releasedLockCount, orderClosed, rows[], caliber, inventoryWrites:n}`。
内部顺序固定：**校验无未审差异 → 解冻（必须先于调账）→ 逐行 `InventoryCoreService` 调库存（ADJUST + `ref_order_no=adjustNo`）→ 插入调整单 → 行状态 `ADJUSTED` → 盘点单 `FROZEN→CONFIRMED`**。

**#14 报表**：`dimension` 可选，只有 `REASON` 才追加 `reasonDistribution / reasonTotals / reasonCaliber / dimension`；不论是否给维度，`summary.diffRate` 是新增字段（`(|盘盈|+|盘亏|)/账面量`）。既有 `total/summary.{stocktakeCount,confirmedCount,profitQty,lossQty,netDiffQty}/rows/caliber/updatedAt` 语义与取值不变。

---

## 5 与既有盘点流程的接入点

只改两处，都是「加一行调用 / 加一个可选入参」，不改任何既有端点的返回结构。

### 5.1 旧「确认调整」守门（防未审动库存、防重复调账）

文件：`wms-inventory/src/main/java/com/wms_warehouse/service/impl/WmsStocktakeBizServiceImpl.java`
方法：`confirm(Long stocktakeId, String requestId)`
位置：`DocStateMachine.require(DocStateMachine.STOCKTAKE, order.getStatus(), "确认调整", "FROZEN")` **之后**、「第一步：先解冻」的 for 循环**之前**：

```java
v82StocktakeDiffService.assertLegacyConfirmAllowed(stocktakeId);
```

- 该盘点单**没有**任何 `wms_stocktake_diff` 行（未启用 V8.2 的旧盘点单）→ 直接放行，旧行为 100% 不变。
- 有差异行时按其状态拒绝：有未审（`NEW/REASONED/SUBMITTED/APPROVED`）→ `40821`；已 `ADJUSTED` → `40821`（防重复调账）。
- 新增注入：`@Autowired private V82StocktakeDiffService v82StocktakeDiffService;`（同文件字段区）。
- 表不存在（迁移未执行）→ 守门方法捕获异常并放行，避免旧盘点在未迁移环境被误拦（见 §8 降级项）。

### 5.2 盘点报表加可选维度

- `controller/V32ReportController.java#stocktakeReport`：新增 `@RequestParam(value="dimension", required=false) String dimension`，改为调用 4 参重载。
- `service/V32ReportService.java`：原 `stocktakeReport(warehouseId, from, to)` **保留**为一行委托 `return stocktakeReport(warehouseId, from, to, null);`（导出端点 `stocktake/export` 仍用 3 参，输出不变）；4 参重载内追加 `summary.diffRate` 与 `dimension=REASON` 时的 `stocktakeDiffDimension(...)`（跨库 `wms_stocktake_diff` JOIN `wms_inventory.wms_stocktake_order`）。

### 5.3 不涉及的既有代码

- `WmsStocktakeOrderController` / `WmsStocktakeItemController`：本版本**未新增端点**（V8.2 全部端点收在新文件 `V82StocktakeController`），因为既有 `create/freeze/count/confirm` 语义与新闭环不同，混在一起会误导调用方。
- 库存域：`V82InvBridge` 只做「解冻 / 读库存行 / 读流水是否存在 / 盘点单收口（状态位）」，**不写任何数量**。

---

## 6 前端页面与交互

目录：`wms-web/src/views/v82_stocktake/`

| 文件 | 作用 |
| --- | --- |
| `api.js` | 13 个端点封装 + 枚举唯一来源（`DIFF_STATUS/APPROVAL_STATUS/DIRECTIONS`）+ `labelOf/typeOf/optionOf`；写接口自动注入 `requestId`（`newRequestId`） |
| `diff.vue` | 差异审核主页面：KPI（待归类/审核中/待调整/已调整/驳回）、生成差异行、筛选列表（多选批量）、打原因码、提交审核、审核通过、驳回、生成调整单、审批轨迹抽屉、差异率与原因分布 |
| `reason.vue` | 差异原因码配置页：列表 + 新增/编辑 + 启停用；表单校验原因码格式与方向 |

交互要点：

1. **业务字段只读**：列表把账面量/实盘量/差异量标注「(只读)」，所有弹窗里这三列都是 `disabled` 的 `el-input`（后端也不接收）。
2. **审批流未就绪强提示**：`meta.flowReady=false` 时顶部红色 `el-alert` 提示，且「提交审核」按钮直接置灰；即便绕过前端，后端也会用中文错误拒绝。
3. **批量操作**：勾选后「打原因码 / 提交审核 / 审核通过 / 驳回」按 `diffIds` 批量执行；未勾选时「提交审核」按 `stocktakeId` 整单提交。
4. **驳回原因必填**：前端拦截 + 后端二次校验。
5. **生成调整单前二次确认**：文案明确「会先解冻，再按已审核通过差异调库存并写 ADJUST 流水；驳回与未审行不动库存」。
6. **40821 的处理**：解冻/调整被拒时，`request.js` 拦截器弹出后端中文文案（含未审条数），用户可在列表里按「未审完」筛选补齐。

---

## 7 权限点与菜单建议

### 7.1 权限点（`V82ApiPerms`，fail-closed）

| 权限点 | 覆盖端点 | 说明 |
| --- | --- | --- |
| `wms:v8.2:diff` | #1 meta、#5~#13（差异生成/归类/提交/审核/驳回/轨迹/解冻/调整） | 差异审核页必需 |
| `wms:v8.2:reason` | #2~#4（原因码分页/保存/启停用） | 原因码配置页必需 |

- `meta` 归 `wms:v8.2:diff`，因此**同时需要用两个页面的人要同时授两个权限点**（菜单建议一次性打包授予）。
- 审批节点角色沿用 `sys_flow_def.nodes.roleCode='warehouse_manager'`（与 V3.2/V5.2 审批一致），审批通过/驳回时 `FlowService` 会校验角色。

### 7.2 菜单与路由建议（**本版本不落库、不改路由文件**）

| 建议 | 值 |
| --- | --- |
| 父菜单 | 库存管理 → 盘点（既有父级） |
| 菜单 1 | 名称「盘点差异审核」，`path=v82-stocktake-diff`，`component=@/views/v82_stocktake/diff`，`perms=wms:v8.2:diff`，`sort=95` |
| 菜单 2 | 名称「差异原因码配置」，`path=v82-stocktake-reason`，`component=@/views/v82_stocktake/reason`，`perms=wms:v8.2:reason`，`sort=96` |
| 角色授予 | `admin`、`warehouse_manager`（含审批）；只做归类不做审批的岗位仅给 `wms:v8.2:diff` |

> 待办（交给有菜单权限的版本去落）：`sys_menu` 插入 + `router/index.js` 与 `menu-groups.js` 注册；本版本按约束未改这两个文件，页面已可直接通过手工路由访问。

---

## 8 交接要点（给接手方 WorkBuddy）

### 8.1 命令

```bash
# 0) 迁移（默认库 wms_warehouse；可重复跑）
bash scripts/db-migrate.sh

# 1) 编译（0 error 才算过；wms-common 未 install 时加 -am）
C:\dev\maven\bin\mvn.cmd -o -q -pl wms-inventory -am -DskipTests compile
C:\dev\maven\bin\mvn.cmd -o -q -pl wms-system -am -DskipTests compile   # 审批流在 wms-system，改动批次建议一起编

# 2) 起服务（库/端口按本机 .env 或默认）
#    wms-system / wms-inventory / 网关 8100 / 前端 8080
```

冒烟（真实链路，按顺序）：

```bash
# 前置：造一张盘点单并冻结、录实盘（走既有 /wms_stocktake_order/create、/{id}/freeze、/wms_stocktake_item/{id}/count）
# 1 生成差异行（10 条差异）
curl -X POST localhost:8100/wms_inventory/v82/stocktake/diff/sync -H 'Content-Type: application/json' \
  -d '{"stocktakeId":"<id>","requestId":"t-sync-1"}'
# 2 批量打原因码
curl -X POST localhost:8100/wms_inventory/v82/stocktake/diff/reason -H 'Content-Type: application/json' \
  -d '{"stocktakeId":"<id>","diffIds":["<d1>","<d2>"],"reasonCode":"PICK_MISS","requestId":"t-reason-1"}'
# 3 未审就解冻 → 期望 code=40821（不静默通过）
curl -X POST localhost:8100/wms_inventory/v82/stocktake/<id>/unfreeze -H 'Content-Type: application/json' -d '{"requestId":"t-unfreeze-1"}'
# 4 提交 / 通过 / 驳回（10 条：通过 7 条、驳回 3 条）
curl -X POST localhost:8100/wms_inventory/v82/stocktake/diff/submit -H 'Content-Type: application/json' -d '{"stocktakeId":"<id>","requestId":"t-submit-1"}'
curl -X POST localhost:8100/wms_inventory/v82/stocktake/diff/approve -H 'Content-Type: application/json' -d '{"diffIds":["<7 个 id>"],"requestId":"t-approve-1"}'
curl -X POST localhost:8100/wms_inventory/v82/stocktake/diff/reject  -H 'Content-Type: application/json' -d '{"diffIds":["<3 个 id>"],"rejectReason":"原因码不成立","requestId":"t-reject-1"}'
# 5 生成调整单（此时才动库存；只有 7 条生效）
curl -X POST localhost:8100/wms_inventory/v82/stocktake/diff/adjust -H 'Content-Type: application/json' -d '{"stocktakeId":"<id>","requestId":"t-adjust-1"}'
# 6 幂等重放：同 requestId 再打一次 → replayed=true 且库存不再变化
# 7 审批流停用验证：UPDATE sys_flow_def SET enabled=0 WHERE flow_code='wms_stocktake_diff';
#    再提交 → 期望 40000 + "盘点差异审核流已停用…"；验完记得置回 1
```

### 8.2 要验什么（断言清单）

1. **数量只读**：请求里塞 `diffQty/systemQty/countedQty` 不改变任何值（`diff_qty` 是生成列，`INSERT` 语句里根本没有这些列）。
2. **未审不动库存**：提交后、审批前，`wms_inventory.qty_on_hand` 与 `wms_inventory_txn` 均无新增；`diff/adjust` 被 `40821` 拒绝。
3. **驳回不动库存**：驳回 3 条后调整单 `rejected_qty` = 3 条差异绝对值合计，库存只按 7 条变化。
4. **流水恒等式**：`SELECT ref_order_no, SUM(qty_change) FROM wms_inventory_txn WHERE txn_type='ADJUST' AND ref_order_no='<adjustNo>' GROUP BY ref_order_no` 与调整单 `net_qty` 一致；每条流水 `qty_after - qty_before = qty_change`。
5. **幂等**：同 `requestId` 重放返回 `replayed:true`，库存/流水条数不变（关键：`diff/adjust` 有「同 adjustNo + 同 inventory 已有 ADJUST 流水则不再调账」的跨库判据）。
6. **审批流未配置/停用**：两种情形 `diff/submit` 都必须返回中文明确错误，且**没有任何差异行**变成 `SUBMITTED`。
7. **解冻校验**：有未审差异时 `unfreeze` 返回 `40821` 且冻结行（`wms_inventory_lock.status=1`）仍在。
8. **报表不回归**：`GET /wms_inventory/reports/stocktake`（不传 `dimension`）字段与改动前逐字段一致（只多一个 `summary.diffRate`）；`dimension=REASON` 时 `reasonTotals.diffCount` 等于差异条数（不含 `VOID`），`UNSET` 分组不隐藏未归类差异。
9. **旧盘点单不回归**：没有任何差异行的盘点单走旧 `confirm` 仍然成功（守门放行）。
10. **权限 fail-closed**：无 `wms:v8.2:diff`/`wms:v8.2:reason` 的用户访问任一 V8.2 端点都必须被拒（不是 200）。

### 8.3 别碰什么

- ❌ `wms-inventory/**/V81*.java`（V8.1 单据级追溯，另一路并行开发；本版本零改动）
- ❌ `wms-web/src/router/index.js`、`src/layout/**/menu-groups.js`（本版本按约束未加路由/菜单）
- ❌ `scripts/**`、根 `pom.xml`、`application.yml`、`wms-common/**`、`wms-inbound/**`、`wms-outbound/**`、`wms-master/**`
- ❌ 既有 `WmsStocktakeOrderController` / `WmsStocktakeItemController` 的端点与返回结构（本次一行未改）
- ❌ 其它域 SQL/视图；`docs/sql/V8.2__stocktake_diff_approval.sql` 只做 `CREATE TABLE IF NOT EXISTS` / `INSERT IGNORE` / `INSERT … WHERE NOT EXISTS`，不改既有表结构

### 8.4 已知降级 / 待改进（如实记录）

1. **跨库无分布式事务**：差异表/调整单在主库，库存与流水在 `wms_inventory` 库。`diff/adjust` 的顺序是「解冻 → 调库存 → 落状态」，若在调库存与落状态之间宕机，差异行会停在 `ADJUSTING`（调整单已写、库存已变）。已用**两重判据**收敛风险：① 状态抢占 `APPROVED → ADJUSTING`（条件 `UPDATE`，影响行数≠1 即拒绝）；② 同 `adjustNo + inventoryId` 已存在 `ADJUST` 流水则跳过调账。极端场景仍需人工核对 `ADJUSTING` 行（可查 `SELECT * FROM wms_stocktake_diff WHERE diff_status='ADJUSTING'`）。
2. **旧 `confirm` 守门在表缺失时放行**：迁移未执行（`wms_stocktake_diff` 不存在）时 `assertLegacyConfirmAllowed` 捕获异常后放行，以保证未迁移环境的旧盘点流程不被拦。**上线必须先跑迁移**，否则等于没启用 V8.2 守门。
3. **一个差异行一条审批实例**：驳回 3 条就要 3 次驳回（前端已批量）。若后续要做「整单一次审批」，需扩展 `sys_flow_def` 绑定到单头并新增单头状态列，属新版本范围。
4. **原因码方向校验只在打码时做**：历史行原因码若被后台直接改库，方向不匹配不会被发现（无触发器）。
5. **报表原因分布依赖迁移**：`wms_stocktake_diff` 不存在时 `stocktakeDiffDimension` 返回空 Map（报表其它字段不受影响）。
6. **未做前端 build 验证**：按任务要求前端由统一流程构建；本次已自查模板/方法/import 一致（`api.js` 的 13 个接口与后端路径逐一对齐）。

---

## 9 修订记录

| 版本 | 日期 | 内容 |
| --- | --- | --- |
| V8.2 | 2027-01-02 | 首版：差异原因码字典（列转行）+ 差异行快照（生成列只读）+ 盘点专用 `flow_code=wms_stocktake_diff` 审批 + 审核通过才生成调整单/调库存 + 解冻校验（`40821`）+ 报表 `dimension=REASON` 维度；新增 `V82StocktakeController`/`V82StocktakeDiffService`/`V82InvBridge`/`V82ApiPerms`，仅改 `WmsStocktakeBizServiceImpl#confirm` 一行守门与报表可选维度 |
| V8.2 验证 | 2027-01-02 | 已实施并验证（流水列名按实际 `wms_inventory_txn.ref_order_no` 修正）：`V8.2__stocktake_diff_approval.sql` 应用，两页挂接 `/v82` 与菜单；修复三表 `bigint` 审计列误写用户名、`idempotent()` 首次缺 `replayed=false`、`diffAdjust` 误把 APPROVED 计入未审、`adjustTxnExists` 列名错误；`scripts/e2e-v82-stocktake-diff.mjs` **127/127**，V8 UI 覆盖差异审核与原因码配置全绿，审核阶段零库存写入、调账流水恒等式成立 |
