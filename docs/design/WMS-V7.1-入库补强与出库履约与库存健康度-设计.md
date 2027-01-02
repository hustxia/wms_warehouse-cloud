# WMS-V7.1 入库补强 · 出库履约 · 库存健康度 设计

> **定位**：本文是 V7.1 的开发设计文档（表结构 / 接口契约 / 状态机 / 幂等与只读 / 权限与菜单 / 前端页面 / e2e 设计 / 验收判据）。
> **需求**：`docs/requirements/WMS-V7.1-入库补强与出库履约与库存健康度-需求.md`（15 条功能点 A-F01~S-F05）。
> **实现计划**：`docs/plans/WMS-V7.1-实现计划.md`（三线并行拆解与文件边界）。
> **日期**：2027-01-02　**状态**：设计 v1.0（SQL 与后端、部分页面已落盘；缺口见 §10）

---

## 1. 口径假设与边界

1. **三域各自闭环**：入库写 `wms-inbound`、出库写 `wms-outbound`、库存写 `wms-inventory`，不跨域写表；跨域只读或走既有内部接口。
2. **不新增库存写入路径**：本批 11 张表全部是配置表、台账表、快照表，没有一张持有或修改 `wms_inventory.qty_*`。唯一涉及库存动作的是上架执行，复用 `wms-inbound` 既有上架链路（`WmsInboundBizService.putaway` → `InventoryCoreService`）。
3. **单向依赖**：出库补拣只建任务与状态，实际扣减由既有拣货链路完成；补货建议确认只生成 `wms_replenish_task`（V5.3 既有表），不执行补货。
4. **渐进式接入**：三条 SQL 各自幂等、各自记账 `schema_version`，可单独执行；任一域失败不影响其它两域。
5. **口径随数据落库**：健康度 `caliber`、补货 `caliber`、容差命中规则号都写入行内，历史记录不随后续口径调整漂移。

## 2. 模块与路由归属

| 归属 | 内容 | 路径前缀 | 权限点 |
|---|---|---|---|
| `wms-inbound` | `V71InboundController` + `V71InboundService`（15 端点）；`V71InboundApiPerms`（fail-closed） | `/wms_receipt_record/v71`、`/wms_putaway_task/v71` | `wms:v7.1:tolerance` / `diff` / `putaway` / `stats` |
| `wms-outbound` | `V71OutboundController` + `V71OutboundSlaService` / `V71RepickService` / `V71FulfillmentBoardService`（17 端点）；`V71OutboundApiPerms` | `/wms_outbound_order/v71` | `wms:v7.1:sla` / `repick` / `board` |
| `wms-inventory` | `V71Controller` + `V71HealthService`（11 端点）；`V71ApiPerms` | `/wms_inventory/v71` | `wms:v7.1:health` / `replenish` / `board` |
| `wms-gateway`（8100） | 复用既有三条路由前缀，**不新增路由** | — | — |
| `wms-web` | `views/v71_inbound/{tolerance,diff,putaway,dashboard}.vue` + `api.js`；`views/v71_inventory/{health,advice,board}.vue` | `/v71/*` | 随菜单权限点 |

> 端口沿用各模块既有配置（网关 8100 统一入口），本批不改 `application.yml`。

## 3. 表结构（11 张，全部 `CREATE TABLE IF NOT EXISTS` + `INSERT IGNORE` 种子）

### 3.1 入库域 `docs/sql/V7.1__inbound_receipt_tolerance.sql`（4 张）

| 表 | 关键列 | 特性 |
|---|---|---|
| `wms_receive_tolerance` | `rule_no/scope_type(SKU,SUPPLIER)/sku_id/supplier_id/over_ratio/under_ratio/block/status/request_id` | `uk(rule_no)`；新增规则零 DDL；`block=1` 拦截、`0` 仅提示 |
| `wms_receive_tolerance_log` | `order_id/item_id/expected_qty/received_qty/total_received_qty/diff_qty/direction/tolerance_min/tolerance_max/hit_rule_id/hit_scope_type/decision/block_hit/reason/operated_at` | **只追加**：无 `deleted` 列、无改删端点；`uk(log_no)` |
| `wms_receive_diff` | `diff_no/order_id/item_id/expected_qty/received_qty/diff_qty/direction(OVER,SHORT)/status(OPEN,HANDLED,CLOSED)/handler_by/handle_remark/handle_request_id` | `uk(diff_no)`；登记与处理各有独立 `request_id` |
| `wms_putaway_override_log` | `task_id/task_no/order_id/item_id/qty/suggested_location_id/actual_location_id/override_reason(必填)/operator` | 覆盖原因缺失直接拒绝 |

### 3.2 出库域 `docs/sql/V7.1__outbound_sla_repick.sql`（5 张）

| 表 | 关键列 | 特性 |
|---|---|---|
| `wms_sla_policy` | `policy_code/scope_type(DEFAULT,CARRIER,CUSTOMER)/carrier/customer_id/promise_type(PICK_DONE,SHIP_OUT)/promise_minutes/at_risk_minutes/enabled/priority` | `uk(scope_type,carrier,customer_id,promise_type)`；列转行、加规则零 DDL |
| `wms_outbound_sla` | `sla_no/order_id/promise_type/promise_time/base_time/promise_minutes/at_risk_minutes/policy_code/calculated_by/status(NORMAL,AT_RISK,BREACHED)/breached_at` | `uk(order_id,promise_type)`；`promise_time` 由口径计算，只读 |
| `wms_sla_breach_log` | `sla_id/promise_type/promise_time/breached_at/delay_minutes/policy_code/operator` | **只追加**；`uk(sla_id,promise_type)` 保证重复扫描不重复落 |
| `wms_repick_task` | `repick_no/order_id/pick_task_id/sku_id/location_id/short_qty/repick_qty/status(CREATED,ASSIGNED,DONE,CANCELLED)/assignee/reason` | 状态机 + 非法跃迁拒绝 |
| `wms_stockout_close` | `repick_id/order_id/item_id/close_qty/reason/operator/request_id` | **只追加**，不把订单改为已发运 |

### 3.3 库存域 `docs/sql/V7.1__inventory_health_replenish.sql`（2 张）

| 表 | 关键列 | 特性 |
|---|---|---|
| `wms_inventory_health_snapshot` | `snapshot_date/warehouse_id/owner_id/sku_id/on_hand/available/out_qty/avg_daily_out/slow_moving_days/near_expiry_ratio/turnover_days/reconcile_diff/score/grade/caliber` | `uk(snapshot_date,warehouse_id,sku_id)`，同日重算覆盖旧值 |
| `wms_replenish_advice` | `advice_no/advice_date/warehouse_id/owner_id/sku_id/available_qty/safety_stock/suggest_qty/source(SCORE,SHORTAGE)/status(NEW,CONFIRMED,REJECTED)/confirm_by/reject_reason/task_id/task_no/caliber` | `uk(advice_date,warehouse_id,sku_id)` + `uk(advice_no)`，日幂等 |

**共同列规范**：`request_id`（幂等键）、`create_by/create_time/update_by/update_time/deleted`；三份 SQL 均以 `INSERT IGNORE INTO schema_version` 幂等记账。

## 4. 功能设计表

| 编号 | 功能点 | 页面位置 | 字段与操作 | 状态流转与验收标准 |
|---|---|---|---|---|
| A-F01 | 收货容差规则 | 收货容差页 · 规则表格 | `scopeType/skuId/supplierId/overRatio/underRatio/block/status`；`POST /tolerance`、`PUT /tolerance`、`POST /tolerance/status`、`DELETE /tolerance/{id}` | `ENABLED ⇄ DISABLED`；新增零 DDL；SKU 与供应商同时命中取更严格者 |
| A-F02 | 容差校验 | 收货容差页 · 校验面板 | `orderId/itemId/receivedQty`；`POST /tolerance/check` 返回 `decision/toleranceMin/toleranceMax/hitRule` | `ALLOW/WARN/BLOCK`；`block=1` 且超容差必须拒绝；日志落 `wms_receive_tolerance_log` |
| A-F03 | 收货差异登记 | 收货差异页 · 主从 | `register → OPEN`、`handle → HANDLED/CLOSED`（必填说明）；`POST /diff/register`、`POST /diff/handle` | `OPEN→HANDLED→CLOSED`；回退拒绝；同 `requestId` 重放 `replayed:true` |
| A-F04 | 上架覆盖 | 上架覆盖页 · 执行弹窗 | `orderId/itemId/qty/actualLocationId/overrideReason(必填)`；`POST /wms_putaway_task/v71/override/execute` | 缺原因 400；上架数量经既有链路写库存，流水恒等式成立 |
| A-F05 | 收货上架看板 | 看板页 | `POST /stats/summary`：超收、短收、拦截、未闭环差异、上架覆盖率 | 与明细同口径；库存写入 0 条 |
| O-F01 | 时效口径与承诺 | 承诺时效页 · 口径表格 + 承诺表单 | `scopeType/carrier/customerId/promiseType/promiseMinutes/atRiskMinutes`；`POST /policy/save`、`POST /sla/create` | 同单同节点唯一；`promise_time` 后端计算、前端只读 |
| O-F02 | 时效扫描与超时日志 | 承诺时效页 · 扫描按钮 + 超时明细 | `POST /sla/scan` 返回 `atRisk/breached` 计数；`POST /sla/breach/page` | `NORMAL→AT_RISK→BREACHED`；重复扫描日志行数不变 |
| O-F03 | 短拣补拣 | 短拣补拣页 · 任务表格 + 操作列 | `confirm → assign → done/cancel`；`POST /repick/{confirm,assign,done,cancel}` | `CREATED→ASSIGNED→DONE/CANCELLED`；跨状态跃迁拒绝；不直接改发运状态 |
| O-F04 | 缺货关闭 | 短拣补拣页 · 关闭弹窗 | `repickId/closeQty/reason(必填)`；`POST /repick/stockout-close` + `POST /stockout/page` | 只追加记录；重复关闭幂等；订单状态不由本动作改写 |
| O-F05 | 履约看板 | 履约看板页 | `POST /board`：待拣、在拣、短拣单数、补拣完成率、超时率 | 按仓库/波次/拣货员三维度可切 |
| S-F01 | 健康度评分 | 健康度页 · 计算面板 | `warehouseId/skuId`；`POST /health/calc` 返回各指标 + `score/grade/caliber` | 口径与扣分一致；只读库存快照与流水 |
| S-F02 | 健康度快照与趋势 | 健康度页 · 快照表 + 趋势图 | `POST /health/snapshot/recalc`、`POST /health/snapshot/page`、`POST /health/trend` | 同日同仓同 SKU 重算覆盖，无重复行 |
| S-F03 | 补货建议生成 | 补货建议页 · 生成按钮 | `POST /advice/generate`：安全库存 = 日均出库 × 安全天数，建议量 = max(0, 安全库存 − 可用量) | 同日同仓同 SKU 只一条；缺口为 0 不生成（边界除外） |
| S-F04 | 建议确认/驳回 | 补货建议页 · 操作列 | `POST /advice/confirm` → 生成 `wms_replenish_task`；`POST /advice/reject`（原因必填） | `NEW→CONFIRMED/REJECTED`；确认后库存数量 0 变化 |
| S-F05 | 看板与只读导出 | 健康看板页 · 分布 + 导出 | `POST /board/dashboard`、`POST /export/csv` | CSV 带 UTF-8 BOM，中文表头，与查询同口径 |

## 5. 接口契约（共 43 端点）

### 5.1 入库域（`/wms_receipt_record/v71` 与 `/wms_putaway_task/v71`，15 个）

| 接口 | 方法 | 路径 |
|---|---|---|
| 元数据（枚举/规则/范围） | GET | `/wms_receipt_record/v71/meta` |
| 容差分页 | POST | `/wms_receipt_record/v71/tolerance/page` |
| 容差详情 | GET | `/wms_receipt_record/v71/tolerance/detail` |
| 容差新增 | POST | `/wms_receipt_record/v71/tolerance` |
| 容差修改 | PUT | `/wms_receipt_record/v71/tolerance` |
| 容差启停 | POST | `/wms_receipt_record/v71/tolerance/status` |
| 容差删除（逻辑） | DELETE | `/wms_receipt_record/v71/tolerance/{id}` |
| 容差校验 | POST | `/wms_receipt_record/v71/tolerance/check` |
| 决策日志分页 | POST | `/wms_receipt_record/v71/tolerance/log/page` |
| 差异登记 | POST | `/wms_receipt_record/v71/diff/register` |
| 差异分页 | POST | `/wms_receipt_record/v71/diff/page` |
| 差异处理 | POST | `/wms_receipt_record/v71/diff/handle` |
| 上架覆盖执行 | POST | `/wms_putaway_task/v71/override/execute` |
| 上架覆盖分页 | POST | `/wms_putaway_task/v71/override/page` |
| 收货上架汇总 | POST | `/wms_receipt_record/v71/stats/summary` |

### 5.2 出库域（`/wms_outbound_order/v71`，17 个）

| 接口 | 方法 | 路径 |
|---|---|---|
| 元数据 | GET | `/meta` |
| 时效口径分页 / 保存 | POST | `/policy/page`、`/policy/save` |
| 承诺创建 / 分页 / 详情 | POST·POST·GET | `/sla/create`、`/sla/page`、`/sla/detail` |
| 时效扫描 / 超时明细 | POST | `/sla/scan`、`/sla/breach/page` |
| 短拣确认 / 派工 / 完成 / 取消 | POST | `/repick/confirm`、`/repick/assign`、`/repick/done`、`/repick/cancel` |
| 补拣分页 / 详情 | POST·GET | `/repick/page`、`/repick/detail` |
| 缺货关闭 / 关闭记录分页 | POST | `/repick/stockout-close`、`/stockout/page` |
| 履约看板 | POST | `/board` |

### 5.3 库存域（`/wms_inventory/v71`，11 个）

| 接口 | 方法 | 路径 |
|---|---|---|
| 元数据 | GET | `/meta` |
| 健康度计算 | POST | `/health/calc` |
| 快照重算 / 分页 / 趋势 | POST | `/health/snapshot/recalc`、`/health/snapshot/page`、`/health/trend` |
| 建议生成 / 分页 / 确认 / 驳回 | POST | `/advice/generate`、`/advice/page`、`/advice/confirm`、`/advice/reject` |
| 健康看板 / 只读导出 | POST | `/board/dashboard`、`/export/csv` |

## 6. 关键设计决策

### 6.1 容差命中优先级（冻结口径）

1. 取该 入库单行 命中的全部 `ENABLED` 规则（`scope_type=SKU` 精确匹配 `sku_id`、`scope_type=SUPPLIER` 精确匹配 `supplier_id`）。
2. 无命中 → 按默认 `0%/0%` 且 `block=1`（严格口径，任何差异拦截）。
3. 有命中 → **更严格者生效**：先比 `block`（`1` 优先），再比 `over_ratio`/`under_ratio`（更小者优先）。
4. 判定：累计实收 `>` 预期 ×(1+`over_ratio`/100) 或 `<` 预期 ×(1−`under_ratio`/100) 时，`block=1 → BLOCK`、`block=0 → WARN`；否则 `ALLOW`。

### 6.2 健康度评分口径（写入 `caliber`，历史快照不漂移）

`score = 100 − 呆滞扣分 − 临期扣分 − 周转扣分 − 账实扣分`，下限 0：

| 维度 | 取数 | 扣分规则 |
|---|---|---|
| 呆滞 | 最早入库日 → 快照日 | ≥90 天扣 15；≥60 天扣 8；≥30 天扣 3 |
| 临期 | 30 天内到期在库量 / 在库量 | ≥30% 扣 15；≥10% 扣 8；>0 扣 3 |
| 周转 | 可用量 / 日均出库量（无出库记 9999） | ≥90 天扣 10；≥45 天扣 5 |
| 账实 | V6.1 未闭环差异 `SUM(ABS(avail_diff))` | >0 扣 10 |

等级：`≥80 HEALTHY`、`60~79 WATCH`、`<60 RISK`。

### 6.3 幂等与只读

- 所有写端点以 `request_id` 落行并建索引；同 `requestId` 重放返回 `replayed: true`，行数与库存均不变。
- 承诺时效的 `promise_time`、补货建议的 `available_qty/safety_stock/suggest_qty`、容差的 `expected_qty/received_qty`、上架的 `suggested_location_id` **全部后端计算**，前端禁用输入，后端不接收改写。
- 只追加台账（`wms_receive_tolerance_log`、`wms_sla_breach_log`、`wms_stockout_close`）不提供改删端点。

### 6.4 状态机（非法跃迁一律拒绝，返回中文原因）

```
差异单    OPEN ──handle──> HANDLED ──close──> CLOSED
          OPEN ──close──> CLOSED            （不允许 CLOSED/HANDLED 回退）

补拣任务  CREATED ──assign──> ASSIGNED ──done──> DONE
          CREATED/ASSIGNED ──cancel──> CANCELLED（DONE 后不可取消）

承诺时效  NORMAL ──scan──> AT_RISK ──scan──> BREACHED（单向，不回退）

补货建议  NEW ──confirm──> CONFIRMED
          NEW ──reject──> REJECTED          （CONFIRMED/REJECTED 不可再改）

容差规则  ENABLED ⇄ DISABLED（启停可逆）
```

## 7. 权限点与菜单

| 域 | 菜单 ID | 名称 | 路由 path | 组件 | 权限点 |
|---|---|---|---|---|---|
| 入库 | 710501~710504 | V7.1 收货容差 / 收货差异 / 上架覆盖 / 收货上架看板 | `/v71/tolerance`、`/v71/receive-diff`、`/v71/putaway-override`、`/v71/inbound-dashboard` | `v71_inbound/*` | `wms:v7.1:tolerance` / `diff` / `putaway` / `stats` |
| 出库 | 721101~721103 | V7.1 承诺时效 / 短拣补拣 / 履约看板 | `/v71/sla`、`/v71/repick`、`/v71/board` | `v71_outbound/*` | `wms:v7.1:sla` / `repick` / `board` |
| 库存 | 730021~730023 | V7.1 库存健康度 / 补货建议 / 健康看板 | `/v71/health`、`/v71/advice`、`/v71/board` | `v71_inventory/*` | `wms:v7.1:health` / `replenish` / `board` |

三族权限点均授 `role 2/3/4`，后端由 `V71InboundApiPerms` / `V71OutboundApiPerms` / `V71ApiPerms` 做 fail-closed 校验（未登记端点默认拒）。

## 8. 前端页面设计

| 页面 | 文件 | 结构要点 |
|---|---|---|
| 收货容差 | `views/v71_inbound/tolerance.vue` | 规则表格 + 新增/编辑弹窗 + 校验面板（返回 `decision` 与容差上下限，结果只读回显） |
| 收货差异 | `views/v71_inbound/diff.vue` | 主表（差异单）+ 处理弹窗（说明必填）+ 状态标签（OPEN/HANDLED/CLOSED） |
| 上架覆盖 | `views/v71_inbound/putaway.vue` | 执行表单（实际库位可选、建议库位只读、覆盖原因必填）+ 留痕分页 |
| 收货上架看板 | `views/v71_inbound/dashboard.vue` | 5 个统计卡 + 口径说明 |
| 库存健康度 | `views/v71_inventory/health.vue` | 计算面板（指标 + 评分 + caliber）+ 快照表 + 趋势 |
| 补货建议 | `views/v71_inventory/advice.vue` | 生成按钮 + 建议表 + 确认/驳回（驳回原因必填，确认后回显任务号） |
| 健康看板 | `views/v71_inventory/board.vue` | 等级分布 + 缺口 TopN + 导出按钮 |
| 承诺时效 / 短拣补拣 / 履约看板 | `views/v71_outbound/*` | **未落盘**，见 §10 待办 |

统一约定：Element UI 2.x；业务字段 `disabled`；写操作按钮带 `requestId`（前端生成 `${prefix}-${action}-${随机}`）；错误提示直接展示后端中文 `message`。

## 9. e2e 设计

三份脚本各自独立、自建自清、夹具前缀 `V71-<域>-<run>`，不触碰既有种子现场：

| 脚本 | 覆盖 | 关键断言 |
|---|---|---|
| `scripts/e2e-v71-inbound.mjs` | A-F01~A-F05 | 容差命中优先级（SKU 与供应商同时命中取严）；`block=1` 超容差被拒且日志 `BLOCK`；同 `requestId` 重放 `replayed:true` 且日志行数不变；差异单 `OPEN→HANDLED→CLOSED` 与回退拒绝；上架缺原因 400；上架后流水恒等式成立；看板与明细同口径 |
| `scripts/e2e-v71-outbound.mjs` | O-F01~O-F05 | 口径按 `CARRIER/CUSTOMER/DEFAULT` 优先级命中；`NORMAL→AT_RISK→BREACHED` 单向且重复扫描日志不重复；`CREATED→ASSIGNED→DONE` 与跨状态拒绝；缺货关闭只追加且订单状态不变；看板统计与明细一致 |
| `scripts/e2e-v71-inventory.mjs` | S-F01~S-F05 | 评分口径与扣分一致；同日重算覆盖无重复行；建议量 = max(0, 安全库存 − 可用量)；确认后 `wms_replenish_task` 有行而 `wms_inventory.qty_*` 无变化；驳回必填原因；CSV 带 BOM 且行数与查询一致 |

实测断言：入库 **162/162**、出库 **144/144**、库存 **118/118**（合计 424/424）；另 `scripts/e2e-v71-ui.mjs` **53/53** 覆盖三域真实页面交互。

## 10. 实施状态（2027-01-02 验证完成）

| 项 | 状态 | 说明 |
|---|---|---|
| 三份 SQL 迁移 | ✅ 已落盘并应用 | 11 张主库表 + 10 条菜单，主库 145 → 156 表，`schema_version` 24 条 |
| 入库后端（15 端点） | ✅ 编译并实测通过 | `V71InboundController` / `V71InboundService` / `V71InboundApiPerms`；e2e 162/162 |
| 出库后端（17 端点） | ✅ 编译并实测通过 | `V71OutboundController` + 3 个 service + `V71OutboundApiPerms`；e2e 144/144 |
| 库存后端（11 端点） | ✅ 编译并实测通过 | `V71Controller` / `V71HealthService` / `V71ApiPerms`；e2e 118/118 |
| 前端页面（10 页 + 2 份 api） | ✅ 构建并巡检通过 | `views/v71_{inbound,outbound,inventory}/*`，`npm run build` 成功 |
| 前端路由与菜单挂载 | ✅ 已接入 | `router/index.js`、`router/menu-groups.js` 挂接 `/v71/*` 并按 10 大业务域归组 |
| `verify.sh` 环节 | ✅ 已接入 | 6.18/9~6.20/9 三条接口 e2e + 8.5 UI 走查 `e2e-v71-ui.mjs`（门禁 23 → 26 环节） |
| `ui-check-pages.mjs` | ✅ 已登记 | 10 张新页纳入巡检，全局 **59/59 页 64 张截图、console 零 error** |

**已修复的实测问题**：

1. 菜单 path 冲突：出库 `721103` 与库存 `730023` 已改 `/v71/fulfillment-board` 与 `/v71/health-board` 并同步本地库；出库组件名统一小写 `v71_outbound/sla|repick|board`。
2. 容差规则 `resolveRule` 从 SKU 直接优先修正为「`block=1` 优先、容差和更小者优先」的最严格优先口径；幂等回放 `stringifyIds` 防 19 位雪花 ID 精度丢失；看板 `statsSummary` 补 `diffArgs`。
3. 补拣 `allowedActions` 与 `allowedTargets` 分离；缺货关闭放行 `repickNo` 且 `update_by` 写 `UserContext.getUserId()`；确认建议只生成 `CREATED` 补货任务，不改库存数量。
4. 三份 SQL 的 `CREATE TABLE IF NOT EXISTS schema_version` 幂等无害，与 `db-migrate.sh` 自动扫描 `docs/sql/V*.sql` 的记账机制兼容。

## 11. 验收判据与验证命令

```bash
# 1) 后端编译（三模块）
mvn -pl wms-inbound -am -DskipTests -q compile
mvn -pl wms-outbound -am -DskipTests -q compile
mvn -pl wms-inventory -am -DskipTests -q compile

# 2) 建表（幂等，可重复跑）
bash scripts/db-migrate.sh

# 3) 三条接口 e2e + UI e2e（需先起网关与三服务）
node scripts/e2e-v71-inbound.mjs
node scripts/e2e-v71-outbound.mjs
node scripts/e2e-v71-inventory.mjs
TOKEN=... node scripts/e2e-v71-ui.mjs

# 4) 前端构建与页面走查
cd wms-web && npm run build
cd .. && bash scripts/verify.sh --with-ui
```

出口判据（全部满足才算完成）：三模块编译 0 error；三条 e2e 全绿（162+144+118=424）；UI e2e 53/53；前端 build 成功且 10 张新页 console 零 error（全局 59/59 页 64 张截图）；`reconcile.mjs` 0 差异；`wms_inventory.qty_*` 在 e2e 结束后与开始前一致（既有单据链路自身的变动除外）。**以上判据已于 2027-01-02 全部实测通过。**

## 12. 修订记录

| 日期 | 版本 | 说明 |
|---|---|---|
| 2027-01-02 | v1.0 | 首版：依据已落盘 SQL（11 表）、后端（43 端点 / 11 类）、前端（7 页）反推设计；补齐容差优先级、健康度口径、状态机、幂等与只读、权限菜单、e2e 设计与实施状态（含 6 项缺口与 3 个已知缺陷） |
| 2027-01-02 | v1.1 | 验证回填：补齐出库 3 页与 `/v71` 10 页路由菜单、修正菜单 path/组件大小写与后端实测缺陷；三条接口 e2e 424/424、UI e2e 53/53、页面巡检 59/59，接入 `verify.sh` 与门面口径 7602 断言 / 156 表 |
