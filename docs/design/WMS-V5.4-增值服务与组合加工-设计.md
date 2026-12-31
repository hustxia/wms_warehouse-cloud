# WMS-V5.4 增值服务与组合加工 设计

> 版本：v1.0　日期：2026-12-31　需求见 `docs/requirements/WMS-V5.4-增值服务与组合加工-需求.md`，计划见 `docs/plans/WMS-V5.4-实现计划.md`

## 1. 口径假设与边界

- **门槛口径**：本轮无真实客户合同，以用户 2026-12-31「按排期先把 V5.4 13 条都做」的授权与排期 §2.3/§3 交付要点、出口判据为准；耗料、计价、越库匹配、寄售隔离均为需求 §3 的示范口径，不宣称代表特定客户。
- **库存唯一入口**：所有数量变化经 `InventoryCoreService.increaseOnHand / decreaseOnHand`，每次必落 `wms_inventory_txn`，`qty_after - qty_before = qty_change`。
- **寄售隔离落点**：`wms_inventory.owner_type` 默认 `'OWNED'`，寄售行 `'CONSIGNMENT'`；`InventoryKey` 增加 `ownerType`（保留 7 参构造兼容所有历史调用）；Mapper 层 `selectAvailableForFefo` / `allocate` / `lockQty` 显式排除 `CONSIGNMENT`，不改 `qty_available` 生成列语义（避免重建表与既有恒等式断言回归）。
- **越库不落真实库位**：两种模式均经库存核心写「入 + 出」两条等额流水；`CROSS_DOCK` 用越库虚拟通道 `location_id = 0`（不落任何真实库位），`FLOW_THROUGH` 用指定真实集货位；同一虚拟/集货库存行最终 `qty_on_hand = 0`，恒等式与 `reconcile.mjs` 均成立。
- **工单完工门禁**：`wms_vas_work_order.ref_order_no` 指向的出库单，在分配/拣货前若存在未达 `DONE` 的增值工单则 `40001`；取消的工单不再阻塞。
- **只追加表**：`wms_vas_charge` / `wms_consignment_ledger` / `wms_mes_material_log` 无 `deleted` 列、无改删端点（坑库 #34）；查询不拼 `deleted = 0`。
- **明确不做**：加工 BOM 展开引擎、寄售结算清分（含转自有）、越库月台调度算法、MES 排程、外部对接方联调。

## 2. 模块与路由归属

| 归属 | 内容 | 路径前缀 | 权限点 |
|---|---|---|---|
| `wms-common` | `V54ApiPerms`（fail-closed）、`InventoryKey.ownerType` | — | — |
| `wms-inventory`（8145） | `V54OpsService` + `V54Controller`：增值工单/越库/寄售/生产/MES 全部端点 | `/wms_inventory/v54/**` | `wms:v5:vas` / `wms:v5:crossdock` / `wms:v5:consignment` |
| `wms-inventory`（8145） | `WmsInventory` 实体 + `WmsInventoryMapper`：`owner_type` 隔离 | — | — |
| `wms-gateway`（8100） | 复用 `/wms_inventory/**` 路由，无新增路由 | — | — |
| `wms-web` | `api/wms_v54.js` + `views/v54/{vas,crossdock,consignment}.vue` + 菜单「增值与加工」3 页 | `/v54/*` | — |

## 3. 表结构（S2 实测）

迁移 `docs/sql/V5.4__vas_crossdock_consignment.sql` 已执行：主库表数 93 → **99**（新增 6 表），`schema_version` 15 条，重复执行 0 变更；`wms_inventory` 补 `owner_type VARCHAR(24) NOT NULL DEFAULT 'OWNED'`，`uk_inv` 扩为 `(warehouse_id, owner_id, sku_id, location_id, batch_no, owner_type)`；种子 `wms_vas_work_order=2 / wms_vas_charge=2 / wms_crossdock_task=2 / wms_consignment_ledger=1 / wms_mes_material_log=1`、`sys_menu 500801~500803=3`（授 role 2/3/4）。

| 表 | 关键列 | 特性 |
|---|---|---|
| `wms_vas_work_order` | `order_no/order_type/status/warehouse_id/owner_id/sku_id/batch_no/location_id/plan_qty/done_qty/kit_sku_id/kit_batch_no/kit_ratio/kit_location_id/label_template_code/charge_basis/unit_price/labor_hours/gross_weight/first_weight/continued_unit_price/ref_order_no` | 状态机 + 完工门禁 |
| `wms_vas_material` | `work_order_no/sku_id/batch_no/location_id/used_qty/unit_name/remark` | 完工时逐条扣料 |
| `wms_vas_charge` | `work_order_no/owner_id/charge_type/charge_basis/basis_qty/unit_price/amount` | **只追加，无 deleted**；`uk_vas_charge_order` |
| `wms_crossdock_task` | `task_no/task_mode/status/inbound_order_no/outbound_order_no/warehouse_id/owner_id/sku_id/batch_no/plan_qty/done_qty/staging_location_id` | 越库 staging 为空、流水记 0 |
| `wms_consignment_ledger` | `ledger_no/owner_id/warehouse_id/sku_id/batch_no/location_id/txn_type/qty/ref_order_no` | **只追加，无 deleted** |
| `wms_mes_material_log` | `mes_no/action/request_id/order_type/order_no/warehouse_id/owner_id/sku_id/batch_no/location_id/qty` | **只追加，无 deleted**；`uk_mes_action(mes_no,action)` + `uk_mes_request(request_id)` |

## 4. 功能设计

| 编号 | 功能点 | 页面/位置 | 字段与操作 | 状态流转 | 验收标准 |
|---|---|---|---|---|---|
| F-01 | 贴标 / 换标 | VAS 工单 | `label_template_code`、`ref_order_no`；新建→开始→完工 | `CREATED→IN_PROGRESS→DONE` | 绑模板；关联出库单在完工前分配/拣货拒 `40001`，完工后放行 |
| F-02 | 组套 / 拆套 | VAS 工单 | `kit_sku_id/kit_batch_no/kit_ratio/kit_location_id`；完工 | 同上 | `KIT` 扣原料 `plan_qty×kit_ratio` 增成品 `plan_qty`；`UNPACK` 反向；各两条流水、恒等式成立 |
| F-03 | 包装 / 称重（工单侧） | VAS 工单 | `gross_weight/first_weight/continued_unit_price`；`charge_basis=WEIGHT` | 同上 | 完工写收费 `unit_price + ceil(max(0, gross_weight−first_weight))×continued_unit_price` |
| F-04 | 简单加工 | VAS 工单 | `labor_hours`；`charge_basis=HOUR`；耗料明细 | 同上 | 完工按 `labor_hours×unit_price` 计费，耗料扣 `VAS_MATERIAL_OUT` |
| F-05 | 寄售 / VMI（台账） | 寄售与 VMI | 寄售入库/出库；台账分页 | — | 每次库存动作配一条 `wms_consignment_ledger`，数量相等 |
| F-06 | 寄售库存隔离 | 寄售与 VMI | 寄售库存查询 + FEFO/分配排除 | — | `owner_type=CONSIGNMENT` 行不出现在 FEFO、分配/冻结拒 `40001`、查询 `normalAvailable=0` |
| F-07 | 越库 | 越库与直通 | `task_mode=CROSS_DOCK`；`staging_location_id` 为空 | `CREATED→DONE/CANCELLED` | 确认写一进一出两条 `CROSS_DOCK_IN/OUT`，`location_id=0`，最终库存 0，不落真实库位 |
| F-08 | 越库（入库侧入口） | 越库与直通 | 填 `inbound_order_no` 生成任务 | — | 同仓/同货主/SKU/批次校验、数量 ≤ min(入库预期, 出库计划)，允许部分越库 |
| F-09 | 直通 | 越库与直通 | `task_mode=FLOW_THROUGH` + 真实 `staging_location_id` | 同上 | 两条 `FLOW_THROUGH_IN/OUT` 落集货位，最终库存 0 |
| F-10 | 越库作业 | 越库与直通 | 任务池分页、确认/取消 | 同上 | 条件 UPDATE 影响行数=1；取消不动库存 |
| F-11 | 生产入库 | VAS 工单·生产与 MES | `order_type=PRODUCE_IN`；创建并上架 | — | `PRODUCE_IN` 流水+主单，`PURCHASE` 统计不增加 |
| F-12 | 生产领料 | VAS 工单·生产与 MES | `order_type=PRODUCE_ISSUE`；创建并发料 | — | `PRODUCE_ISSUE` 流水+主单，`SALES` 统计不增加 |
| F-13 | MES 领退料 | VAS 工单·生产与 MES | `mes_no/action(ISSUE/RETURN)/requestId`；幂等提交 | — | 重复推送不重复建单、不重复动库存；重放带 `replayed:true`；不做排程 |

## 5. 接口契约（统一前缀 `/wms_inventory/v54`）

统一响应 `{code,msg,data}`，错误 HTTP 200 + body.code；`requestId` 为所有写端点必填幂等键；`Long` 全字符串序列化。

| 接口 | 方法 | 路径 | 请求体 | 响应 |
|---|---|---|---|---|
| 元数据 | GET | `/meta` | — | `{owners,warehouses,allowedWarehouses,skus,locations,enums}` |
| 建增值工单 | POST | `/vas/create` | `{requestId,orderType,warehouseId,ownerId,skuId,batchNo,locationId,planQty,kitSkuId?,kitBatchNo?,kitRatio?,kitLocationId?,labelTemplateCode?,chargeBasis,unitPrice,laborHours?,grossWeight?,firstWeight?,continuedUnitPrice?,refOrderNo?,materials?[]}` | `{id,orderNo,status}` |
| 开始工单 | POST | `/vas/start` | `{requestId,orderNo}` | `{orderNo,status}` |
| 完工工单 | POST | `/vas/finish` | `{requestId,orderNo,actualQty?,grossWeight?,laborHours?}` | `{orderNo,status,chargeAmount,txnCount}` |
| 取消工单 | POST | `/vas/cancel` | `{requestId,orderNo,reason?}` | `{orderNo,status}` |
| 工单分页 | POST | `/vas/page` | `{pageNum,pageSize,orderNo?,orderType?,status?,warehouseId?,ownerId?}` | `{records,total}` |
| 工单详情 | GET | `/vas/detail?orderNo=` | — | `{order,items,materials,charges}` |
| 收费分页 | POST | `/vas/charge/page` | `{pageNum,pageSize,workOrderNo?,ownerId?}` | `{records,total}` |
| 创建越库任务 | POST | `/crossdock/create` | `{requestId,taskMode,inboundOrderNo,outboundOrderNo,warehouseId,ownerId,skuId,batchNo,planQty,stagingLocationId?,remark?}` | `{id,taskNo,status}` |
| 确认越库任务 | POST | `/crossdock/confirm` | `{requestId,taskNo}` | `{taskNo,status,txnCount}` |
| 取消越库任务 | POST | `/crossdock/cancel` | `{requestId,taskNo,reason?}` | `{taskNo,status}` |
| 越库分页 | POST | `/crossdock/page` | `{pageNum,pageSize,taskNo?,taskMode?,status?,warehouseId?}` | `{records,total}` |
| 寄售入库 | POST | `/consignment/in` | `{requestId,warehouseId,ownerId,skuId,batchNo,locationId,qty,refOrderNo?,remark?}` | `{ledgerNo,inventoryId,qty}` |
| 寄售出库 | POST | `/consignment/out` | `{requestId,inventoryId,qty,refOrderNo?,remark?}` | `{ledgerNo,qty}` |
| 寄售台账分页 | POST | `/consignment/page` | `{pageNum,pageSize,ownerId?,warehouseId?,txnType?,ledgerNo?}` | `{records,total}` |
| 寄售库存查询 | POST | `/consignment/stock` | `{pageNum,pageSize,ownerId?,warehouseId?,skuId?}` | `{records（含 ownerType,consignmentQty,normalAvailable=0）,total}` |
| 生产入库 | POST | `/produce/receipt` | `{requestId,warehouseId,ownerId,skuId,batchNo,locationId,qty,refNo?,remark?}` | `{orderNo,orderType,inventoryId}` |
| 生产领料 | POST | `/produce/issue` | `{requestId,warehouseId,ownerId,skuId,batchNo,locationId,qty,refNo?,remark?}` | `{orderNo,orderType,inventoryId}` |
| 生产单分页 | POST | `/produce/page` | `{pageNum,pageSize,orderType?,warehouseId?,ownerId?,orderNo?}` | `{records,total}` |
| MES 领退料 | POST | `/mes/material` | `{requestId,mesNo,action(ISSUE/RETURN),warehouseId,ownerId,skuId,batchNo,locationId,qty,refNo?}` | `{orderNo,orderType,action,replayed?}` |
| MES 日志分页 | POST | `/mes/log/page` | `{pageNum,pageSize,mesNo?,action?,warehouseId?}` | `{records,total}` |

## 6. 设计决策（含 S4 效果图）

- **S4 效果图**：`docs/design/ui/WMS-V5.4-增值与加工.html`。已加载 `impeccable` 定设计方向：**工业实用风（industrial pragmatic）**——面向仓库现场与运营人员，信息密度优先、克制留白、无渐变与毛玻璃、状态色承载层级，记忆点是「同一笔作业必有配对流水」的可核对表格；配色与字体严格落到项目既有主题 token（`--app-primary:#e1251b`、`--bg:#f5f7fb`、`--line:#edf0f6`、`Microsoft YaHei` + Element UI 组件体系），不引入与主题冲突的新色值；页面骨架沿用 V5.2/V5.3 的 `el-card`/`el-tabs`/`el-table` 后台结构，业务域标识沿用项目主色。未加载 `ui-ux-design-pro` 选型库，因配色/字体已由项目 token 锁死。
- **为什么寄售不改生成列**：`qty_available` 是 `STORED` 生成列，改表达式会触发表重建并牵动全部既有库存恒等式断言；在 Mapper SQL 层排除寄售行同样满足「寄售库存不参与普通可用量」，且零历史回归。
- **为什么越库用 `location_id=0` 虚拟通道**：若越库完全不写流水会破坏「有变动必有流水」铁律；若写流水不落库存行会破坏 `qty_after - qty_before = qty_change` 与 `reconcile.mjs`。用虚拟通道经 `InventoryCoreService` 一进一出，既「不落真实库位」又保证流水自洽。

## 7. 验证记录（S8 实测回填）

- **S2 迁移幂等**：`bash scripts/db-migrate.sh` 首跑执行 1 个迁移（主库表数 93 → 99，库存库 16，`schema_version` 15）；重跑 0 变更，种子条数 2 / 0 / 2 / 2 / 1 / 1、`sys_menu` 500801~500803 = 3 条并授 role 2/3/4。
- **S6 后端编译与健康**：全量 `mvn -q -o -DskipTests package` 8 模块 BUILD SUCCESS；停 8144/8145 重打 `-pl wms-inventory,wms-outbound -am` 后重启，网关与 `wms-health` 全 UP。
- **S8 接口层**：`node scripts/e2e-v54.mjs` **305/305 断言通过**（F-01 元数据与三族 fail-closed、F-02 贴标与完工门禁、F-03 组套、F-04 拆套、F-05 称重与耗料、F-06 加工与取消、F-07 越库虚拟通道、F-08 直通集货位、F-09 寄售隔离与 FEFO 排除、F-10 生产入出库、F-11 MES 双幂等、F-12 越权与状态守卫、F-13 清理复核）。
- **S8 UI 层**：`ui-check-pages.mjs` **31/31 页 36 张截图**（三页 console 0 error / HTTP 0 4xx，截图落 `docs/evidence/v5.4/`）；`TOKEN=... node scripts/e2e-v54-ui.mjs` **86/86 断言通过**（LABEL/KIT 工单新建→开始→完工与明细弹窗、生产入库/领料与 MES 幂等重放、越库确认与直通集货位守卫/取消、寄售入库→寄售出库→台账与 MES 页签）。
- **对账与全量门禁**：`node scripts/reconcile.mjs` **0 条差异**；`bash scripts/verify.sh --ci --skip-build --with-ui` **19 环节全绿、耗时 2206s**（含备份演练、负向验证、UI 31 页 36 图 + V4.1 33 / V5.1 64 / V5.2 118 / V5.3 129 / V5.4 86 交互；接口 e2e 合计 5342 断言）。
- **实测修复**（详见坑库 #35）：`V54OpsService.vasCreate` lambda 捕获可变 `firstWeight` 编译失败 → 用 `final firstWeightValue`；`applyVasInventory` 按 camelCase 键读取 `rows()` 返回值（误用 `sku_id/location_id` 触发 500 NPE）；`wms-web/src/api/wms_v54.js` 把 `unwrap` 作用在 Promise 上造成三页静默空表 → 改 `Promise.resolve(...).then(r => r.data || r)`；e2e 脚本跨库标量查询须经 `qualifyInv()` 且 `-N` 无表头、DECIMAL 金额用 `Number()` 数值比较。

## 8. 修订记录

| 日期 | 版本 | 变更点 |
|---|---|---|
| 2026-12-31 | v1.0 | 初稿：S1 需求（含门槛证据与示范业务口径）、S2 表结构实测、S3 功能点 F-01~F-13、S4 效果图决策、S5 21 端点契约 |
| 2026-12-31 | v1.1 | S7/S8 回填：三页前端与「增值与加工」菜单、UI 效果图与实机截图、305/305 接口断言 + 86/86 交互断言 + 31/31 页 36 图 + 19 环节门禁与实测修复 |
