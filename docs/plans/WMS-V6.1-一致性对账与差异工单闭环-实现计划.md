# WMS-V6.1 一致性对账与差异工单闭环 实现计划

> 版本：v1.0　日期：2027-01-02　需求见 `docs/requirements/WMS-V6.1-一致性对账与差异工单闭环-需求.md`

## 1. 全局约束

1. **只新建版本专属文件**：独占工作树 `D:/workspace/wms-v61`、分支 `feat/v6.1-reconcile-closure`（基于 main `cec2fc2`）；禁止修改共享文件（README、CHANGELOG、VERIFICATION、ARCHITECTURE、排期/清单、`scripts/verify.sh`、`scripts/cloud-up.sh`、`scripts/db-migrate.sh`、`scripts/ui-check-pages.mjs`、`wms-web/src/router/*`、`wms-common/`、其他版本 SQL、既有 Controller/Service/Mapper）。需追加到共享文件的条目写进 `docs/evidence/v6.1/DELIVERY.md`，由主 agent 串行接入。
2. **版本前缀**：`V61` / `v61` / `611101~611103`；e2e 夹具前缀 `V61-`，自建自清，cleanup 按 `LIKE '${P}-%'`。
3. **数据源与事务**：5 张新表全在主库 `wms_warehouse`；`V61ReconcileService` **不加 `@DS`、不加 `@Transactional`**；库存写入靠 `@DS("inv")` 的 `InventoryCoreService` 独立事务；读库存显式 `wms_inventory.wms_inventory` / `wms_inventory.wms_inventory_txn`。
4. **库存唯一写入口**：冲销只调 `InventoryCoreService.reconcileAdjust`，必写 `wms_inventory_txn`，`qty_after - qty_before = qty_change`；禁止任何直接 `UPDATE wms_inventory SET qty_*`。
5. **幂等先于业务校验**：全部写端点 `requestId` + `WmsIdempotentService.beginOrReplay/finish`；先判回放再做状态/范围/数量校验；失败手工删 `wms_request_log` 占位再抛；重放带 `replayed: true`。
6. **权限三族与范围守卫**：`V61ApiPerms` 放在 `wms-inventory/src/main/java/com/wms_warehouse/common/auth/`，实现 `ApiPermContributor` + `@Component`，fail-closed 覆盖 `/wms_inventory/v61/**` 全 20 端点；`sys_menu` 611101~611103 授 role 2/3/4；`OwnerScopeGuard` + `WarehouseScopeGuard` 全端点接入，查询越权 403、写越权 40001。
7. **序列化**：`rows()/one()` 统一 `camel()`，`id` 与 `*Id` 一律 `String.valueOf`；`BigDecimal` 输出 `stripTrailingZeros().toPlainString()`；业务错误 HTTP 200 + body.code；`@RequestParam`/`@PathVariable` 显式写名字。
8. **只追加表**：`wms_reconcile_review` 无 `deleted` 列、无改删端点，查询 SQL 不拼 `deleted = 0`。
9. **前端**：`wms-web/src/api/wms_v61.js`（API + 枚举唯一真源，统一 `Promise.resolve(...).then(r => r.data || r)`）+ `views/v61/{run,diff,adjust}.vue`；状态中文穷举、A4 打印兼容、主题 token 与 v60 一致。
10. **e2e**：夹具自建自清，cleanup 按 `LIKE '${P}-%'`；成功分支必须 `shutdown(0)`；UI 脚本自建 `UI_TOKEN` 不删调用方 `TOKEN`。
11. **验证边界**：只跑 `mvn -pl wms-inventory -am compile -DskipTests`，必须 0 error；严禁执行 DDL/DML、启停服务、跑 e2e/UI 自动化（由主 agent 串行执行）。

## 2. 任务切分

| 任务 | 内容 | 依赖 | 验收点 |
|---|---|---|---|
| T1 | S1 需求 + 计划 + S2 幂等迁移 `docs/sql/V6.1__reconcile_closure.sql`（5 表 + 中文种子 + 611101~611103 + schema_version） | — | `CREATE TABLE IF NOT EXISTS` / `INSERT IGNORE` / 外键自洽 |
| T2 | `V61ApiPerms`（fail-closed 三族）+ `V61ReconcileService` + `V61Controller`（20 端点、12 功能点） | T1 | 编译 0 error；状态机集中管理；幂等先判回放 |
| T3 | S4 设计说明 + A4/主题一致效果图 `docs/design/ui/WMS-V6.1-一致性对账与差异工单闭环.html` | T1,T2 | 浏览器直开、沿用 `--app-primary:#e1251b` 等 token |
| T4 | 前端 `api/wms_v61.js` + `views/v61/{run,diff,adjust}.vue` | T2 | 枚举中文穷举、A4 打印样式、`r.data || r` |
| T5 | `scripts/e2e-v61-reconcile.mjs`（≥120 断言）+ `scripts/e2e-v61-reconcile-ui.mjs`（≥30 断言） | T2,T4 | 夹具自建自清、`shutdown(0)`、UI_TOKEN 独立 |
| T6 | `docs/evidence/v6.1/DELIVERY.md` + 分文件 `git add` 提交到 `feat/v6.1-reconcile-closure` | T5 | `git status` clean，列出共享文件挂接条目 |

## 3. 表结构清单（主库 `wms_warehouse`）

| 表 | 用途 | 关键字段 | 特殊 |
|---|---|---|---|
| `wms_reconcile_run` | 对账任务 | `run_no/warehouse_id/owner_id/batch_no/scan_time/status/total_checked/diff_count/snapshot_count` | 范围可空表示全部 |
| `wms_reconcile_diff` | 差异明细与工单 | `diff_no/run_id/warehouse_id/owner_id/sku_id/location_id/on_hand/txn_sum/avail_diff/diff_type/reason_code/status/adjust_no` | 集中状态机 5 态 |
| `wms_reconcile_adjust` | 冲销调整单 | `adjust_no/diff_id/inventory_id/direction/qty/txn_id/txn_no/result/request_id` | `txn_id` 指向库存核心 ADJUST 流水 |
| `wms_reconcile_review` | 复核与证据 | `review_no/diff_id/action/submit_by/reviewer_by/dual_check/reason_code/comment/evidence_json` | **只追加，无 deleted** |
| `wms_inventory_snapshot` | 在库快照 | `snapshot_no/run_id/warehouse_id/owner_id/sku_id/location_id/on_hand/allocated/locked/available/captured_at` | 快照作为可用量漂移基线 |

## 4. 端点清单（20 个，`/wms_inventory/v61`）

| 方法 | 路径 | 权限族 |
|---|---|---|
| GET | `/meta` | `wms:v6.1:run` |
| POST | `/snapshot/capture`、`/snapshot/page`、`/run/scan`、`/run/page` | `wms:v6.1:run` |
| GET | `/run/detail` | `wms:v6.1:run` |
| POST | `/diff/page`、`/diff/transition`、`/diff/reason`、`/stats/trend`、`/stats/summary`、`/export/diff-csv` | `wms:v6.1:diff` |
| GET | `/diff/detail` | `wms:v6.1:diff` |
| POST | `/review/submit`、`/review/confirm`、`/review/page`、`/adjust/execute`、`/adjust/page`、`/diff/close` | `wms:v6.1:adjust` |
| GET | `/adjust/detail` | `wms:v6.1:adjust` |

## 5. 复核清单

- [ ] 零处直接 `UPDATE wms_inventory SET qty_*`，冲销全走 `InventoryCoreService.reconcileAdjust`
- [ ] 所有写端点先判幂等回放，再做状态/范围/数量校验，失败删占位
- [ ] `V61ApiPerms` fail-closed 覆盖 20 个端点，`sys_menu` 611101~611103 授 role 2/3/4
- [ ] `wms_reconcile_review` 无 `deleted` 列，查询 SQL 不拼 `deleted = 0`，无改删端点
- [ ] `ANALYZED → ADJUSTING` 必经 `dual_check=1` 复核；提交人≠复核人
- [ ] 状态机集中管理，非法跃迁拒绝；条件 UPDATE 影响行数=1
- [ ] 前端 API 统一 `Promise.resolve(...).then(r => r.data || r)`，状态中文穷举，A4 打印兼容
- [ ] e2e 夹具自建自清、成功分支 `shutdown(0)`、UI_TOKEN 不删调用方 TOKEN
