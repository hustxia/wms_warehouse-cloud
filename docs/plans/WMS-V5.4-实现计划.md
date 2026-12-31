# WMS-V5.4 增值服务与组合加工 实现计划

> 版本：v1.0　日期：2026-12-31　需求见 `docs/requirements/WMS-V5.4-增值服务与组合加工-需求.md`

## 1. 全局约束

1. **数据源与事务**：新增 6 张表全在主库 `wms_warehouse`；库存侧 `wms_inventory.owner_type` 补列（默认 `'OWNED'`）。`V54OpsService` **不加 `@DS`、不加 `@Transactional`**（沿用 V5.2/V5.3：外层包事务会把连接钉在主库，库存写入靠 `@DS("inv")` 的 `InventoryCoreService` 独立事务，见速查 #27）。读库存一律 `wms_inventory.wms_inventory` 显式 schema。
2. **库存唯一入口**：工单耗料/组套拆套/越库直通/寄售出入库/生产入出库/MES 领退料，一切数量变化只经 `InventoryCoreService.increaseOnHand` / `decreaseOnHand`，每次必落 `wms_inventory_txn`；新流水类型 `VAS_MATERIAL_OUT`、`KIT_OUT/IN`、`UNPACK_OUT/IN`、`CROSS_DOCK_IN/OUT`、`FLOW_THROUGH_IN/OUT`、`CONSIGN_IN/OUT`、`PRODUCE_IN`、`PRODUCE_ISSUE`。
3. **寄售隔离（核心改动面）**：`InventoryKey` 增加 `ownerType`（默认 `'OWNED'`，保留旧 7 参构造兼容调用方），`WmsInventory` 加 `ownerType`；`WmsInventoryMapper` 的 `upsertIncrease`/`selectByBizKey` 带 `owner_type`，`selectAvailableForFefo`/`allocate`/`lockQty` 的 WHERE 排除 `'CONSIGNMENT'`；**不改 `qty_available` 生成列语义**，避免重建表与既有恒等式断言回归。
4. **幂等**：写端点统一 `requestId` + `WmsIdempotentService.beginOrReplay/finish`，失败手工删 `wms_request_log` 占位再抛；MES 另加 `mes_no` 唯一键双幂等。
5. **状态机**：全部条件 UPDATE（`WHERE id=? AND status=?` 影响行数 = 1，否则 `40001`）；库存扣减失败时把已占位状态补偿回原状态使可重试。
6. **权限**：`V54ApiPerms`（`wms-common`，fail-closed）映射 `/wms_inventory/v54/**` 三族：`wms:v5:vas`、`wms:v5:crossdock`、`wms:v5:consignment`；`sys_menu` 500801~500803（type=2 纯权限项）+ 500804~500806 菜单授 role 2/3/4。
7. **仓库/货主范围**：`WarehouseScopeGuard` 与 `OwnerScopeGuard` 全端点接入；查询越权 403、写越权 40001。
8. **序列化**：`rows()/one()` 统一 `camel()`，`id` 与 `*Id` 一律 `String.valueOf`；`BigDecimal` 输出 `stripTrailingZeros().toPlainString()`。
9. **只追加表**：`wms_vas_charge`、`wms_consignment_ledger`、`wms_mes_material_log` 无 `deleted` 列、无改删端点，查询不拼 `deleted = 0`（坑库 #34）。
10. **前端**：`wms-web/src/api/wms_v54.js`（API + 枚举唯一真源）、`views/v54/{vas,crossdock,consignment}.vue`、路由 `/v54/*`、`menu-groups.js` 新增业务域「增值与加工」3 页（页面数 28 → 31）；统一 `r.data || r` 解包，操作列不加 `fixed="right"`。

## 2. 任务切分

| 任务 | 内容 | 依赖 | 验收点 |
|---|---|---|---|
| T1 | `V54ApiPerms`（wms-common）+ 库存核心 `ownerType` 契约与 FEFO/分配排除寄售 | — | `mvn -q -pl wms-common -am package`、`mvn -q -pl wms-inventory -am package` 通过 |
| T2 | 迁移 `docs/sql/V5.4__vas_crossdock_consignment.sql`：6 新表 + `wms_inventory.owner_type` + 唯一键扩展 + 菜单/权限种子 | T1 | `db-migrate.sh` 首跑 1 个、重跑 0 个；`COUNT(*)` 有行 |
| T3 | `V54OpsService` + `V54Controller`：VAS 工单（耗料/组套拆套/计价/完工门禁）、越库直通、寄售、生产与 MES（40+ 端点） | T1,T2 | 编译通过、`e2e-v54.mjs` 端点全通 |
| T4 | 前端 `api/wms_v54.js` + 三页 + 路由 + 菜单 | T3 | `npm run build` 通过 |
| T5 | `scripts/e2e-v54.mjs` + `scripts/e2e-v54-ui.mjs` + `ui-check-pages.mjs` / `verify.sh` 接入 | T3,T4 | 接口/交互 e2e 通过，门禁 19 环节 |
| T6 | 全量门禁 + 设计 §7 回填 + 效果图 + README/CHANGELOG/VERIFICATION/排期同步 + 三库沉淀 + 工作日志 | T5 | `verify.sh` VERIFY PASS |

## 3. 表结构清单（主库 `wms_warehouse`）

| 表 | 用途 | 关键字段 | 特殊 |
|---|---|---|---|
| `wms_vas_work_order` | 增值工单 | `order_no/order_type/status/warehouse_id/owner_id/sku_id/batch_no/location_id/plan_qty/done_qty/kit_sku_id/kit_ratio/label_template_code/charge_basis/unit_price/labor_hours/gross_weight/first_weight/continued_unit_price/ref_order_no` | 状态机 + 完工门禁 |
| `wms_vas_material` | 增值工单耗料明细 | `work_order_no/sku_id/batch_no/location_id/used_qty/unit/remark` | 随工单完工扣料 |
| `wms_vas_charge` | 增值收费明细 | `work_order_no/owner_id/charge_type/basis/basis_qty/unit_price/amount` | **只追加，无 deleted** |
| `wms_crossdock_task` | 越库/直通任务 | `task_no/mode/inbound_order_no/outbound_order_no/warehouse_id/owner_id/sku_id/batch_no/plan_qty/done_qty/staging_location_id/status` | 越库 staging 为空、流水记 location_id=0 |
| `wms_consignment_ledger` | 寄售/VMI 台账 | `ledger_no/owner_id/warehouse_id/sku_id/batch_no/txn_type/qty/ref_order_no` | **只追加，无 deleted** |
| `wms_mes_material_log` | MES 领退料幂等日志 | `mes_no/action/request_id/warehouse_id/owner_id/sku_id/qty/order_no` | **只追加，无 deleted**，`uk_mes_no(mes_no,action)` |

库存库 `wms_inventory`：`ADD COLUMN owner_type VARCHAR(24) NOT NULL DEFAULT 'OWNED'`；唯一键 `uk_inv` 扩展为含 `owner_type`（幂等判断 statistics 列数）。

## 4. 状态机汇总

| 单据 | 状态跃迁 |
|---|---|
| 增值工单 `wms_vas_work_order.status` | `CREATED → IN_PROGRESS → DONE`；`CREATED/IN_PROGRESS → CANCELLED` |
| 越库任务 `wms_crossdock_task.status` | `CREATED → DONE`；`CREATED → CANCELLED` |

## 5. 复核清单

- [ ] 零处直接 `UPDATE wms_inventory SET qty_*`，全走 `InventoryCoreService`
- [ ] 寄售排除落在 Mapper SQL（FEFO + allocate + lockQty），非只在 Service 层过滤
- [ ] 只追加表查询 SQL 不带 `deleted = 0`
- [ ] `V54ApiPerms` 覆盖 `/wms_inventory/v54/**` 每个端点（fail-closed 实测）
- [ ] `InventoryKey` 保留 7 参构造，历史调用方零改动、既有 5037 断言零回归
- [ ] 越库流水一进一出且最终 `qty_on_hand = 0`，`reconcile.mjs` 0 差异
- [ ] e2e 夹具自建自清，cleanup 按 `LIKE '${BATCH}%'` 前缀（坑库 #32）
- [ ] 前端字段与后端返回逐字段核对、状态枚举穷举
