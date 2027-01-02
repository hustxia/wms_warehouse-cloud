# WMS-V6.1 一致性对账与差异工单闭环 设计

> 版本：v1.0　日期：2027-01-02　需求见 `docs/requirements/WMS-V6.1-一致性对账与差异工单闭环-需求.md`，计划见 `docs/plans/WMS-V6.1-一致性对账与差异工单闭环-实现计划.md`

## 1. 口径假设与边界

- **核心恒等式**：按仓库×货主×SKU×库位四维归集，`on_hand = baseline + Σ qty_change`，`baseline` 取该四维首条流水的 `qty_before`（期初为 0 时即 `on_hand = Σ qty_change`），`qty_available = on_hand - allocated - locked`。无流水的 seed 期初库存不报假差异，兼容 `scripts/reconcile.mjs` 增量口径。
- **可用量漂移**：`avail_diff` 优先取生成列恒等式偏差；若为 0 且与上一份快照 `available` 不一致，则记录占用/冻结漂移（如绕过核心直接改 `qty_allocated`）。`AVAIL_IDENTITY` 差异禁止以在库冲销修复。
- **库存唯一写入口**：冲销只调用 `InventoryCoreService.reconcileAdjust(inventoryId, target, adjustNo, remark)`，产生 `ADJUST` 流水且 `qty_after - qty_before = qty_change`；`wms_reconcile_adjust.txn_id` 指向该流水，可逐笔对账。
- **数据源与事务**：`V61ReconcileService` 不加 `@DS`/`@Transactional`（主库连接）；读库存显式 `wms_inventory.wms_inventory` / `wms_inventory.wms_inventory_txn`；库存写入靠 `@DS("inv")` 独立事务。跨库不追求分布式事务，所有业务校验与条件 UPDATE 先于库存核心调用，并在 `/diff/close` 清理复核兜底。
- **只追加表**：`wms_reconcile_review` 无 `deleted` 列、无改删端点，查询 SQL 不拼 `deleted = 0`（坑库 #34）。
- **明确不做**：自动冲销、通用对账规则 DSL、跨库分布式事务、复核记录删除/修改。

## 2. 模块与路由归属

| 归属 | 内容 | 路径前缀 | 权限点 |
|---|---|---|---|
| `wms-inventory`（8145） | `V61ReconcileService` + `V61Controller`（20 端点） | `/wms_inventory/v61/**` | `wms:v6.1:run` / `wms:v6.1:diff` / `wms:v6.1:adjust` |
| `wms-inventory`（8145） | `V61ApiPerms`（`com.wms_warehouse.common.auth`，fail-closed，不改 `wms-common`） | — | — |
| `wms-gateway`（8100） | 复用 `/wms_inventory/**` 路由，无新增路由 | — | — |
| `wms-web` | `api/wms_v61.js` + `views/v61/{run,diff,adjust}.vue` | `/v61/*`（路由与菜单交主 agent 串行追加） | — |

## 3. 表结构（迁移脚本：`docs/sql/V6.1__reconcile_closure.sql`）

主库 `wms_warehouse` 新增 5 表，全部 `CREATE TABLE IF NOT EXISTS` + `INSERT IGNORE` + `schema_version` 幂等记账；`sys_menu` 611101~611103 授 role 2/3/4。

| 表 | 关键列 | 特性 |
|---|---|---|
| `wms_reconcile_run` | `run_no/warehouse_id/owner_id/batch_no/scan_time/status/total_checked/diff_count/snapshot_count/request_id` | 范围可空=全部；唯一键 `uk_reconcile_run_no` |
| `wms_reconcile_diff` | `diff_no/run_id/warehouse_id/owner_id/sku_id/location_id/on_hand/txn_sum/allocated/locked/available/avail_diff/diff_type/reason_code/reason/evidence_json/status/adjust_no` | 四维唯一业务口径；状态机 5 态；条件 UPDATE 带旧状态 |
| `wms_reconcile_adjust` | `adjust_no/diff_id/inventory_id/direction/qty/before_qty/target_qty/txn_id/txn_no/result/request_id` | `txn_id` 逻辑指向 `wms_inventory.wms_inventory_txn.id`；唯一键 `uk_reconcile_adjust_no` |
| `wms_reconcile_review` | `review_no/diff_id/action/submit_by/reviewer_by/dual_check/reason_code/comment/evidence_json/request_id/operated_at` | **只追加，无 deleted**；`action ∈ REASON/SUBMIT/REVIEW/ADJUST_CHECK/CLOSE_CHECK` |
| `wms_inventory_snapshot` | `snapshot_no/run_id/warehouse_id/owner_id/sku_id/location_id/batch_no/inventory_id/on_hand/allocated/locked/available/captured_at/request_id` | 独立采集与扫描自动留存；作为可用量漂移基线 |

## 4. 功能设计表（F-01 ~ F-12）

| 编号 | 功能点 | 页面/位置 | 字段与操作 | 状态流转 | 验收标准 |
|---|---|---|---|---|---|
| F-01 | 元数据与权限范围 | 对账任务·页头 | `GET /meta` 返回三族枚举、主数据与范围；`V61ApiPerms` fail-closed | — | 20 端点全覆盖；未注册端点 403；查询越权 403、写越权 40001 |
| F-02 | 在库快照采集与查询 | 对账任务·快照采集 | `POST /snapshot/capture`、`POST /snapshot/page`；记录四量与 `captured_at` | — | 快照行数与库存行一致；可用量=在库-已分配-锁定 |
| F-03 | 差异扫描 | 对账任务·发起扫描 | `POST /run/scan`、`/run/page`、`GET /run/detail` | 生成 `DETECTED` 工单 | `on_hand = txn_sum` 与 `available` 恒等式双核对；四维归集；无假差异 |
| F-04 | 工单状态机 | 差异工单·操作列 | `POST /diff/page`、`GET /diff/detail`、`POST /diff/transition` | `DETECTED→ANALYZED→ADJUSTING→REVIEWED→CLOSED` | 集中 `TRANSITIONS` 管理；非法跃迁 40001；条件 UPDATE 影响行数=1 |
| F-05 | 原因分类与证据登记 | 差异工单·原因证据弹窗 | `POST /diff/reason`；7 个中文原因码 + 证据 JSON | — | 追加 `REASON` 行到只追加表；仅 DETECTED/ANALYZED 允许 |
| F-06 | 冲销唯一写入口 | 冲销复核·执行冲销 | `POST /adjust/execute`、`/adjust/page`、`GET /adjust/detail` | `ADJUSTING→REVIEWED` | 仅调 `InventoryCoreService.reconcileAdjust`；必写 `wms_inventory_txn` 且前后差=qty_change |
| F-07 | 冲销幂等与条件 UPDATE | 冲销复核·执行冲销 | 全局 `requestId` + `WmsIdempotentService`；工单 `WHERE status=旧状态` | 幂等重放 | 重放带 `replayed: true` 且无重复流水；并发冲突条件 UPDATE 影响行数≠1 拒绝 |
| F-08 | 双人制复核 | 冲销复核·提交/确认 | `POST /review/submit`、`/review/confirm` | 追加 `SUBMIT` / `REVIEW(dual_check=1)` | 提交人≠复核人；缺 `REVIEW(dual_check=1)` 拒绝进入 ADJUSTING 与冲销 |
| F-09 | 趋势与汇总 | 差异工单·趋势汇总卡 | `POST /stats/trend`、`/stats/summary` | — | 按日期/类型/状态与仓库/货主分组可核对 |
| F-10 | 只读 CSV 导出 | 差异工单·导出按钮 | `POST /export/diff-csv` | — | UTF-8 BOM + 中文表头；导出过程零写库 |
| F-11 | 只追加审计日志 | 冲销复核·日志页签 | `POST /review/page` | — | 表无 `deleted` 列；查询 SQL 不拼 `deleted = 0`；无改删端点 |
| F-12 | 越权守卫与清理复核 | 差异工单·清理闭环 | `POST /diff/close` + 全端点范围守卫 | `REVIEWED→CLOSED` | 复查恒等式归零与 ADJUST 流水合法；越权 403/40001；夹具清理归零 |

## 5. 接口契约（统一前缀 `/wms_inventory/v61`）

统一响应 `{code,msg,data}`，错误 HTTP 200 + body.code；写端点 `requestId` 幂等（先判回放再做状态/范围/数量校验）；`id` 与 `*Id` 全字符串；`BigDecimal` 输出 `stripTrailingZeros().toPlainString()`；`@RequestParam` 显式写名字。

| 接口 | 方法 | 路径 | 请求体/参数 | 响应 |
|---|---|---|---|---|
| 元数据 | GET | `/meta` | — | `{owners,warehouses,skus,locations,warehouseScope,currentUser,enums}` |
| 快照采集 | POST | `/snapshot/capture` | `{requestId,warehouseId?,ownerId?,skuId?,locationId?,batchNo?}` | `{snapshotNo,captured,capturedAt}` |
| 快照分页 | POST | `/snapshot/page` | `{pageNum,pageSize,snapshotNo?,runId?,warehouseId?,ownerId?,skuId?,locationId?}` | `{records,total}` |
| 差异扫描 | POST | `/run/scan` | `{requestId,warehouseId?,ownerId?,batchNo?,remark?}` | `{runId,runNo,status,totalChecked,diffCount,snapshotCount,diffs}` |
| 任务分页 | POST | `/run/page` | `{pageNum,pageSize,runNo?,status?,batchNo?,warehouseId?,ownerId?}` | `{records,total}` |
| 任务详情 | GET | `/run/detail` | `?id=` | 任务行 + `diffs` + `snapshots` |
| 工单分页 | POST | `/diff/page` | `{pageNum,pageSize,runNo?,diffNo?,status?,diffType?,reasonCode?,adjustNo?}` | `{records,total}` |
| 工单详情 | GET | `/diff/detail` | `?id=` | 工单行 + `reviews` + `adjusts` |
| 状态跃迁 | POST | `/diff/transition` | `{requestId,diffId,targetStatus,comment?}` | `{diffId,diffNo,fromStatus,status}` |
| 原因证据 | POST | `/diff/reason` | `{requestId,diffId,reasonCode,reason,evidence}` | `{diffId,reviewId,reasonCode,evidenceLogged}` |
| 提交复核 | POST | `/review/submit` | `{requestId,diffId,reviewer,comment?,evidence?}` | `{reviewId,submitBy,reviewerBy,reviewerAssigned}` |
| 复核确认 | POST | `/review/confirm` | `{requestId,diffId,comment?,evidence?}` | `{reviewId,submitBy,reviewerBy,dualCheck,preAdjustReviewPassed}` |
| 复核日志 | POST | `/review/page` | `{pageNum,pageSize,diffId?,action?,submitBy?,reviewerBy?,requestId?}` | `{records,total}`（只追加，不带 deleted） |
| 执行冲销 | POST | `/adjust/execute` | `{requestId,diffId,direction?,qty?,remark?}` | `{adjustId,adjustNo,txnId,txnNo,before,after,qtyChange,status}` |
| 冲销分页 | POST | `/adjust/page` | `{pageNum,pageSize,adjustNo?,diffId?,inventoryId?,result?}` | `{records,total}` |
| 冲销详情 | GET | `/adjust/detail` | `?id=` | 调整单行 + `txn` 流水快照 |
| 清理复核闭环 | POST | `/diff/close` | `{requestId,diffId,comment?}` | `{diffId,status:'CLOSED',clean,onHandGap,identityGap}` |
| 差异趋势 | POST | `/stats/trend` | `{days?,warehouseId?,ownerId?}` | `{byDay,byType,total}` |
| 仓库货主汇总 | POST | `/stats/summary` | `{warehouseId?,ownerId?}` | `{byWarehouse,byOwner,totalDiff}` |
| CSV 导出 | POST | `/export/diff-csv` | `{runNo?,status?,diffType?,warehouseId?,ownerId?}` | `{fileName,contentType,readOnly,headers,rowCount,csv}` |

## 6. 设计决策（含 S4 效果图）

- **S4 效果图**：`docs/design/ui/WMS-V6.1-一致性对账与差异工单闭环.html`。沿用项目主题 token（`--app-primary:#e1251b`、`--bg:#f5f7fb`、`--line:#edf0f6`、`Microsoft YaHei` + Element UI 体系）与 v60 后台骨架，三页「对账任务 / 差异工单 / 冲销复核」，内置 `@media print` A4 横向打印样式，不引入与新主题冲突的色值。
- **为什么 `V61ApiPerms` 放在 `wms-inventory`**：硬约束禁止修改 `wms-common`，`PermissionChecker` 通过 `List<ApiPermContributor>` 收集所有 `@Component` 实现；同模块 `V60ApiPerms` 已是先例，fail-closed 且零共享文件改动。
- **为什么用 `baseline + Σ qty_change`**：seed 库存自带期初量却无期初流水，纯绝对值 `Σ qty_change` 会在干净库上报大量假差异；以四维首条流水 `qty_before` 为期初基线既保持「增量恒等式」语义，又让夹具（首条流水 `qty_before=0`）严格满足 `on_hand = Σ qty_change`。
- **为什么冲销前复核而不是冲销后**：把 `dual_check=1` 的只追加 `REVIEW` 行作为 `ANALYZED → ADJUSTING` 与 `/adjust/execute` 双重门禁，确保「冲销前必经复核」；冲销后再追加 `ADJUST_CHECK` 与 `CLOSE_CHECK` 行，形成完整只追加证据链。

## 7. 验证记录（S8 主 agent 串行实测回填）

- **S2 迁移幂等**：待主 agent 执行 `bash scripts/db-migrate.sh` 后回填（预期主库 +5 表、菜单 611101~611103、`schema_version` 新增 `V6.1__reconcile_closure`）。
- **S6 后端编译**：本工作树仅执行 `mvn -pl wms-inventory -am compile -DskipTests` → BUILD SUCCESS（0 error）。
- **S8 接口层**：待主 agent 执行 `node scripts/e2e-v61-reconcile.mjs` 后回填（≥120 断言）。
- **S8 UI 层**：待主 agent 追加 `/v61/*` 路由与菜单后执行 `TOKEN=... node scripts/e2e-v61-reconcile-ui.mjs` 回填（≥30 断言）。

## 8. 修订记录

| 日期 | 版本 | 变更点 |
|---|---|---|
| 2027-01-02 | v1.0 | 初稿：5 主库表、20 端点、12 功能点、集中状态机、双人复核与只追加审计、S4 效果图 |
