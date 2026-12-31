# WMS-V5.3 作业补缺与审批挂载 实现计划

> 版本：v1.0　日期：2026-12-31　需求见 `docs/requirements/WMS-V5.3-作业补缺与审批挂载-需求.md`

## 1. 全局约束

1. **数据源**：新增 12 张表 + 1 张表补列全部在主库 `wms_warehouse`；`V53OpsService` **不加 `@DS`、不加 `@Transactional`**（与 V5.2 同口径：库存写入靠 `@DS("inv")` 的 `InventoryCoreService` 独立事务，外层包事务会把连接钉在主库，见 dev-doc 速查 #27）。读库存一律 `wms_inventory.wms_inventory` 显式 schema。
2. **库存唯一入口**：货主调拨/补货/下架/库位整理一切数量变化只经 `InventoryCoreService.increaseOnHand` / `decreaseOnHand`，每次必落 `wms_inventory_txn`；新流水类型 `OWNER_TRANSFER_OUT/IN`、`REPLENISH_OUT/IN`、`OFF_SHELF_OUT/IN`、`LOC_CLEAN_OUT/IN`。
3. **幂等**：写端点统一走 `idempotent(requestId, action, supplier)` 包装（`beginOrReplay` → 业务 → `finish`，失败删占位）；重放判定包在状态守卫之外。
4. **状态机**：所有跃迁条件 UPDATE（`WHERE id=? AND status=?` 影响行数=1，否则 `40001`）。
5. **权限**：`V53ApiPerms`（`wms-common`，fail-closed）覆盖三个前缀：`/wms_inventory/v53/**`（wms-inventory 承载大部分）、`/wms_outbound_order/v53/**`（出库审核）、`/wms_wave/v53/**`（波次模板）；权限点 `wms:v5:ops` / `wms:v5:audit` / `wms:v5:pda`（`sys_menu` 500701~500703 授 role 2/3/4）。
6. **仓库数据权限**：`WarehouseScopeGuard`（`wms-common`，仿 `OwnerScopeGuard`）：`allowedOrNull()`（admin/后台态 null，普通用户查 `sys_user_warehouse`，无行即空集）、`assertQueryWarehouse(id)`→403、`assertWriteWarehouse(id)`→40001、`narrow(warehouseId, allowed)` 收窄。V5.3 所有带 `warehouseId` 的端点接入。
7. **序列化**：`rows()/one()` 统一 `camel()`，`id` 与 `*Id` 一律 `String.valueOf`；`BigDecimal` 输出 `stripTrailingZeros().toPlainString()`。
8. **审计只追加**：`wms_data_audit_log` 无 `deleted` 列、无改删端点；V5.2 `V52MasterService.persist()` 更新分支挂 diff 写入（一处接入覆盖六类主数据）。
9. **兼容既有**：`wms_outbound_order.audit_status` 默认 `'APPROVED'`；`WmsOutboundBizServiceImpl.allocate` 仅对 `PENDING/REJECTED` 拒绝，其余路径零改动。
10. **前端**：`wms-web/src/api/wms_v53.js`（API + 枚举唯一真源）、`views/v53/{approval,ops,audit}.vue`、路由 `/v53/*`、`menu-groups.js` 新增业务域 `ops`「作业补缺」3 页（页面数 25 → 28）；统一 `r.data || r` 解包，操作列不加 `fixed`。

## 2. 任务切分

| 任务 | 内容 | 依赖 | 验收点 |
|---|---|---|---|
| T1 | 迁移 `docs/sql/V5.3__operation_gap_audit.sql`：12 新表 + `wms_outbound_order` 补 4 列 + 菜单 500701~500703 + 种子 | — | `db-migrate.sh` 首跑 1 个、重跑 0 个；`COUNT(*)` 有行 |
| T2 | `WarehouseScopeGuard` + `V53ApiPerms`（wms-common） | T1 | `mvn -q -pl wms-common -am package` 通过 |
| T3 | wms-inventory：`V53OpsService` + `V53Controller`（F-02~F-12 端点 + 元数据 + 报表） | T2 | 编译通过，接口可调 |
| T4 | wms-outbound：实体加 `auditStatus` + `allocate` 守卫 + `V53OutboundController/Service`（F-01）+ `V53WaveController/Service`（F-08 模板 CRUD 与按模板生成） | T2 | 编译通过，接口可调 |
| T5 | wms-master：`persist()` 更新分支写字段级审计（F-14） | T1 | 编译通过，主数据改动出现审计行 |
| T6 | 前端：`api/wms_v53.js` + 三页 + 路由 + 菜单 | T3,T4 | `vue-cli-service build` 通过 |
| T7 | `scripts/e2e-v53.mjs` + `scripts/e2e-v53-ui.mjs` + `ui-check-pages.mjs` / `verify.sh` 接入 | T3,T4,T5,T6 | 接口/交互 e2e 通过 |
| T8 | 全量门禁 + 设计文档 §7 回填 + README + 三库沉淀 + 工作日志 | T7 | `verify.sh` VERIFY PASS |

## 3. 状态机汇总

| 单据 | 状态跃迁 |
|---|---|
| 出库单审核（`wms_outbound_order.audit_status`） | `APPROVED → PENDING`（提交审核，仅 CREATED 且未分配）→ `APPROVED` / `REJECTED`（审批） |
| 调拨申请 `wms_transfer_apply.status` | `CREATED → SUBMITTED → APPROVED / REJECTED`；`CREATED/SUBMITTED → CANCELLED` |
| 货主调拨 `wms_owner_transfer.status` | `CREATED → DONE`（库存同时减/增） |
| 补货任务 `wms_replenish_task.status` | `CREATED → DONE`；`CREATED → CANCELLED` |
| 下架任务 `wms_off_shelf_task.status` | `CREATED → DONE`；`CREATED → CANCELLED` |
| 库位整理 `wms_loc_clean_order.status` | `CREATED → CONFIRMED`；`CREATED → CANCELLED` |
| 拣货合并 `wms_pick_merge.status` | `OPEN → DONE`；`OPEN → CANCELLED` |

## 4. 复核清单

- [ ] 所有库存写入都走 `InventoryCoreService`，没有直接 `UPDATE qty_*`
- [ ] 跨货主调拨：`assertOwnerAllowed(fromOwner)` 与 `assertOwnerAllowed(toOwner)` 都做
- [ ] 审计日志更新为同值字段不写行；`biz_id` 字符串化
- [ ] `V53ApiPerms` 中三个前缀的每个端点都有映射（漏一个即 403 fail-closed，e2e 全量命中）
- [ ] 前端字段与后端返回逐字段核对（`records`、`total`、状态枚举穷举）
- [ ] e2e 夹具自建自清，`cleanup()` 用 `LIKE '${BATCH}%'` 前缀（坑库 #32）
- [ ] 页面操作列不加 `fixed="right"`（坑库 #32）
