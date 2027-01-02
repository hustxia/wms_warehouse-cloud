# WMS-V6.1 一致性对账与差异工单闭环 需求

> 版本：v1.0　日期：2027-01-02　基线：main `cec2fc2`（V6.0 规则引擎与策略可配置）
> 主题：把 `scripts/reconcile.mjs` 的离线对账升级为系统内「快照 → 扫描 → 工单 → 定因取证 → 双人复核 → 冲销 → 清理闭环」的可审计链路。

## 1. 背景与要解决的断点

到 V6.0 为止，库存核心通过 `InventoryCoreService` 保证了「每次变动必写 `wms_inventory_txn`，且 `qty_after - qty_before = qty_change`」，并提供了 `scripts/reconcile.mjs` 离线核对与内部冲销端点。但缺少系统内闭环：

- **差异无台账**：离线脚本跑完只打印控制台，没有任务号、差异工单号、范围仓库/货主/批次号与快照留存；
- **差异无定因与证据**：没有原因分类与只追加证据登记，复盘无法回答「为什么偏了」；
- **冲销无审批与双人留痕**：任何人都能调内部端点直接把账面改平，缺少「提交人 ≠ 复核人」的双人制与冲销前必经复核；
- **状态无集中机与清理复核**：差异从发现到闭环没有显式状态流转，冲销后也没有复查恒等式是否真的归零。

目标：12 条功能点全部有端点、有菜单入口、有 e2e 断言；断言 ≥ 120（接口层）+ ≥ 30（UI 层）；共享文件零改动，版本专属文件独立交付。

## 2. 功能点（F-01 ~ F-12）

| 编号 | 功能 | 一句话说明 | 端点 |
|---|---|---|---|
| F-01 | 元数据 + fail-closed 权限三族 + 范围守卫 | `V61ApiPerms` 覆盖 `/wms_inventory/v61/**` 20 端点；`sys_menu` 611101~611103 授 role 2/3/4；`OwnerScopeGuard`/`WarehouseScopeGuard` 全端点接入 | `GET /meta` |
| F-02 | 在库快照采集与查询 | 按范围采集 `wms_inventory.wms_inventory` 四量与采集时间，写入 `wms_inventory_snapshot` | `POST /snapshot/capture`、`POST /snapshot/page` |
| F-03 | 差异扫描（核心恒等式） | 按仓库×货主×SKU×库位四维核对 `on_hand = baseline + Σ qty_change` 与 `qty_available = on_hand - allocated - locked`，生成任务、差异工单与快照 | `POST /run/scan`、`POST /run/page`、`GET /run/detail` |
| F-04 | 差异工单状态机 | 集中管理 `DETECTED → ANALYZED → ADJUSTING → REVIEWED → CLOSED`，非法跃迁拒绝、条件 UPDATE 影响行数=1 | `POST /diff/page`、`GET /diff/detail`、`POST /diff/transition` |
| F-05 | 差异原因分类与证据登记 | 原因码枚举 + 只追加证据留痕（追加到 `wms_reconcile_review.action='REASON'`） | `POST /diff/reason` |
| F-06 | 冲销唯一写入口 | 只能经 `InventoryCoreService.reconcileAdjust` 产生反向 `ADJUST` 流水，禁止直接 UPDATE 库存数量 | `POST /adjust/execute`、`POST /adjust/page`、`GET /adjust/detail` |
| F-07 | 冲销幂等与条件 UPDATE | 写端点 `requestId` 先判回放；重复提交返还 `replayed: true`；工单状态条件 UPDATE 影响行数=1，库存核心条件 UPDATE 防并发覆写 | 同上 |
| F-08 | 复核双人制 | 提交人与复核人不得相同；冲销前必经 `wms_reconcile_review` 中 `dual_check=1` 的只追加复核记录 | `POST /review/submit`、`POST /review/confirm` |
| F-09 | 差异趋势与汇总 | 按日期×类型×状态统计趋势，按仓库/货主统计差异数与闭环数 | `POST /stats/trend`、`POST /stats/summary` |
| F-10 | 只读 CSV 导出 | 输出 UTF-8 BOM CSV 文本与表头，过程零写库 | `POST /export/diff-csv` |
| F-11 | 只追加审计日志 | `wms_reconcile_review` 无 `deleted` 列、无改删端点，查询 SQL 不拼 `deleted = 0` | `POST /review/page` |
| F-12 | 越权守卫与清理复核 | 查询越权 403、写越权 40001；`REVIEWED → CLOSED` 复查四维恒等式归零与冲销流水合法 | `POST /diff/close` + 全端点范围守卫 |

## 3. 核心口径

### 3.1 恒等式与四维归集

按 `warehouse_id × owner_id × sku_id × location_id` 四维归集库存与流水：

- `on_hand = Σ qty_on_hand`、`allocated = Σ qty_allocated`、`locked = Σ qty_locked`、`available = Σ qty_available`；
- `txn_sum = baseline + Σ qty_change`，其中 `baseline` 为该四维首条流水的 `qty_before`（期初为 0 时即 `on_hand = Σ qty_change`）；**无流水的期初库存不报假差异**，与 `scripts/reconcile.mjs` 增量口径一致；
- `avail_diff` 取 `available - (on_hand - allocated - locked)`（纯恒等式偏差）；若为 0 且与上一份快照的 `available` 不一致，则记录占用/冻结漂移为 `avail_diff`；
- 差异类型：`ON_HAND_EXCESS`（盈库）、`ON_HAND_SHORTAGE`（亏库）、`AVAIL_IDENTITY`（可用量恒等式偏离）、`MIXED`（双重偏离）。

### 3.2 状态机（集中管理）

| 当前 | 唯一合法目标 | 前置条件 |
|---|---|---|
| `DETECTED` | `ANALYZED` | — |
| `ANALYZED` | `ADJUSTING` | 已登记原因与证据 + `wms_reconcile_review` 存在 `action='REVIEW' AND dual_check=1` 且提交人≠复核人 |
| `ADJUSTING` | `REVIEWED` | **只能由 `/adjust/execute` 完成**：经 `InventoryCoreService` 写 ADJUST 流水 + 调整单落库 + 条件 UPDATE 影响行数=1 |
| `REVIEWED` | `CLOSED` | `/diff/close` 清理复核：四维 `on_hand = txn_sum`、`available = on_hand - allocated - locked`，且 SUCCESS 调整单关联合法 ADJUST 流水 |

任何跨级、回退、重复跃迁均返回 `HTTP 200 + body.code=40001`。`AVAIL_IDENTITY` 差异禁止以在库冲销方式修复，必须先修复占用/冻结量。

### 3.3 双人制与只追加

- `/review/submit`：`submit_by = UserContext.username`，`reviewer` 必填且与提交人不同；追加 `SUBMIT` 行；
- `/review/confirm`：以当前登录人作为复核人，必须存在匹配其身份的 `SUBMIT` 行且 `submit_by ≠ reviewer`；追加 `REVIEW` 行并置 `dual_check=1`；
- `wms_reconcile_review` 仅 INSERT，无 `deleted` 列、无改删端点，所有查询不带 `deleted = 0`。

## 4. 边界与异常

| 边界 | 口径 |
|---|---|
| 数据源与事务 | `V61ReconcileService` 不加 `@DS`、不加 `@Transactional`（主库连接）；库存写走 `@DS("inv")` 的 `InventoryCoreService` 独立事务；读库存显式 `wms_inventory.wms_inventory` / `wms_inventory.wms_inventory_txn` |
| 幂等 | 全部写端点带 `requestId` + `WmsIdempotentService.beginOrReplay/finish`；先判回放再做状态/范围/数量校验；失败手工删 `wms_request_log` 占位再抛；重放带 `replayed: true` |
| 权限与范围 | `V61ApiPerms`（`wms-inventory/.../common/auth`，`@Component` + `ApiPermContributor`，fail-closed）；`sys_menu` 611101~611103 授 role 2/3/4；查询越权 403、写越权 40001 |
| 序列化 | `rows()/one()` 统一 `camel()`；`id` 与 `*Id` 一律 `String.valueOf`；`BigDecimal` 输出 `stripTrailingZeros().toPlainString()`；错误 HTTP 200 + body.code；`@RequestParam`/`@PathVariable` 显式写名字 |
| 明确不做 | 自动执行冲销（必经双人复核与显式端点）、通用对账规则 DSL、跨库分布式事务、删除/修改复核留痕 |

## 5. 验收标准

- [ ] `docs/sql/V6.1__reconcile_closure.sql` 幂等重跑 0 变更；主库新增 5 表、中文种子、`sys_menu` 611101~611103 授 role 2/3/4、`schema_version` 记账；
- [ ] `V61ApiPerms` fail-closed 全覆盖 20 端点；三族权限可用；未注册端点 403；
- [ ] 12 条功能点全部具备端点、菜单入口与 e2e 断言；
- [ ] 冲销 100% 经 `InventoryCoreService.reconcileAdjust`，必写 `wms_inventory_txn` 且 `qty_after - qty_before = qty_change`，`wms_reconcile_adjust.txn_id` 可回溯；
- [ ] 双人复核生效：同人提交/复核被拒、缺复核直接冲销被拒；
- [ ] `wms_reconcile_review` 无 `deleted` 列、查询 SQL 不拼 `deleted = 0`；
- [ ] `scripts/e2e-v61-reconcile.mjs` ≥ 120 断言、`scripts/e2e-v61-reconcile-ui.mjs` ≥ 30 断言；夹具自建自清、成功分支 `shutdown(0)`；
- [ ] `mvn -pl wms-inventory -am compile -DskipTests` 0 error；共享文件零改动。
