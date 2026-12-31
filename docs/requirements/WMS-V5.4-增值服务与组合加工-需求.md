# WMS-V5.4 增值服务与组合加工 需求

> 版本：v1.0　日期：2026-12-31　来源：`docs/requirements/WMS-需求版本排期.md` §2.3（V5.4 增值服务与组合加工，13 条，P1，客户门槛）
> 范围：增值工单与组套/拆套、越库与直通、寄售 / VMI、生产入出库与 MES 领退料；**不引入任何外部对接方与硬件依赖**，已有 5037 条断言零回归。

## 1. 背景与目标

### 1.1 门槛证据（如实记录）

排期 §2.3 与 §5 纪律第 2 条规定 V5.4 的开工门槛为「至少 1 个客户提出 VAS / 寄售 / 越库 / MES 之一并给出耗料与计价规则」。本轮**没有真实客户合同或对接文档**；用户于 2026-12-31 明确要求「可以，按排期先把 V5.4 13 条都做」，因此本次以排期文 §2.3 的 13 条交付要点、§3 的出口判据以及下述**示范业务口径**作为需求与验收依据。

> 下述耗料、计价、匹配口径是**按排期推演的示范口径**（覆盖排期要求的「耗料与计价规则」），不代表任何特定客户合同；正式客户接入时只调整规则参数，不改本版表结构与库存守恒语义。

### 1.2 要解决的断点

到 V5.3 为止，正向/逆向/质检/作业补缺主线已闭环，但排期盘点出 13 处增值与特殊作业缺口：

- **增值无工单**：贴标/换标、包装/称重、简单加工、组套/拆套没有独立工单，组合 SKU 改库存结构无单据依据；工单未完工时不阻止关联出库；
- **越库无任务**：到货即出库、不落库位，没有从入库预约到越库任务池的入口，直通（短暂落集货位）与越库不共用模型；
- **寄售无隔离**：`wms_inventory` 只有 `owner_id` 一个维度，寄售库存与普通自有库存混算可用量，没有独立台账；
- **生产与 MES 无单类型**：生产入库、生产领料混用 `PURCHASE` / `SALES` 统计，MES 领退料没有幂等接口。

目标：13 条全部有表、有端点、有页面入口、有 e2e 断言；出口判据全绿（组套拆套库存恒等式成立、越库不落库位且有流水、寄售库存不参与普通可用量、MES 领退料幂等可重放），断言合计 ≥ 4180、门禁 18 → 19 环节、UI 28 → 31 页。

## 2. 功能点

| 编号 | 排期条目 | 功能 | 一句话说明 |
|---|---|---|---|
| F-01 | M19-1 | 贴标 / 换标工单 | 增值工单绑定标签模板，工单完工才允许关联出库单出库 |
| F-02 | M19-2 | 组套 / 拆套 | 组合 SKU 改库存结构，经 `InventoryCoreService` 一减一增写两条流水 |
| F-03 | M19-3 | 包装 / 称重（工单侧） | 工单记录首重/续重与实重数据供计价，补齐增值口径 |
| F-04 | M19-4 | 简单加工 | 工单记工时并计入计费基数 |
| F-05 | M19-7 | 寄售 / VMI（工单与台账侧） | 库存所有权与结算所有权分离，独立台账 `wms_consignment_ledger` |
| F-06 | M5-18 | 寄售库存 / VMI（库存侧） | `wms_inventory.owner_type=CONSIGNMENT` 行，不参与普通可用量与 FEFO |
| F-07 | M19-8 | 越库 | 到货即出库、不落真实库位，经库存核心写流水 |
| F-08 | M3-13 | 越库（入库侧入口） | 预约到货直接生成越库任务 |
| F-09 | M3-14 | 直通（flow-through） | 与越库共用任务模型，差异在短暂落集货位 |
| F-10 | M6-15 | 越库作业 | 越库任务池与完成确认 |
| F-11 | M3-2 | 生产入库 | 成品入库单类型 `PRODUCE_IN`，不污染采购入库统计 |
| F-12 | M4-2 | 生产领料 | 领料出库单类型 `PRODUCE_ISSUE` |
| F-13 | M15-4 | MES 集成 | 只做领退料幂等接口，不做排程 |

## 3. 示范业务口径（耗料与计价规则）

### 3.1 增值工单类型与状态机

- `order_type`：`LABEL`（贴标）、`RELABEL`（换标）、`PACK`（包装）、`WEIGH`（称重）、`PROCESS`（简单加工）、`KIT`（组套）、`UNPACK`（拆套）。
- 状态机：`CREATED → IN_PROGRESS → DONE`；`CREATED / IN_PROGRESS → CANCELLED`；全部条件 UPDATE（影响行数 = 1，否则 `40001`）。
- 幂等：写端点统一 `requestId` + `wms_request_log`，重放返回上次结果。
- **完工门禁**：若工单有 `ref_order_no`（关联出库单），该出库单在分配/发运前检查是否存在未达 `DONE` 的增值工单，存在则 `40001`「关联增值工单未完工，禁止出库」。

### 3.2 耗料规则

- 通用耗料：`wms_vas_material` 明细声明 `sku_id / batch_no / location_id / used_qty`；完工时按 `used_qty` 逐条 `decreaseOnHand(..., "VAS_MATERIAL_OUT", orderNo)`。
- 组套 `KIT`：按 `plan_qty × kit_ratio` 从原料库存行扣减（`KIT_OUT`），按 `plan_qty` 增加成品 `kit_sku_id` 至目标库位/批次（`KIT_IN`）；必须两笔流水，恒等式成立。
- 拆套 `UNPACK`：按 `plan_qty` 扣减成品库存行（`UNPACK_OUT`），按 `plan_qty × kit_ratio` 增加原料 `kit_sku_id`（`UNPACK_IN`）。
- 取消不动库存；库存不足直接 `40001`，不写半笔流水（库存操作各自事务，先做条件占位校验，失败补偿状态）。

### 3.3 计价规则（示范口径，只生成货主应收明细，不做资金流）

`charge_basis` 三选一，完工时按实际完成量写 `wms_vas_charge`（只追加），`amount` 保留 2 位小数：

| 口径 | 计算式 | 输入字段 |
|---|---|---|
| `PIECE` 按件 | `plan_qty × unit_price` | `unit_price` |
| `HOUR` 按工时 | `labor_hours × unit_price` | `labor_hours`、`unit_price` |
| `WEIGHT` 首重+续重 | `unit_price + ceil(max(0, gross_weight − first_weight)) × continued_unit_price` | `gross_weight`、`first_weight`、`unit_price`（首重价）、`continued_unit_price` |

> `WEIGHT` 示例：首重 1kg 单价 10，续重每 kg 2，实重 3.2kg → `10 + ceil(2.2)×2 = 16`。`gross_weight` 未填时按 `SKU.weight × plan_qty` 推导。

### 3.4 越库与直通规则

- 入口：由入库单 `inbound_order_no` + 出库单 `outbound_order_no` 生成任务，校验同仓、同货主、同 SKU、同批次、`plan_qty ≤ min(入库预期量, 出库计划量)`；允许部分越库（可多次生成直到数量用尽，任务表累计校验）。
- `mode=CROSS_DOCK`（越库）：`staging_location_id` 必须为空，**不落任何真实库位**；
- `mode=FLOW_THROUGH`（直通）：必须指定真实集货位 `staging_location_id`，短暂落集货位后出库。
- 流水口径：两种模式都经 `InventoryCoreService` 写「入 + 出」两条等额流水（`CROSS_DOCK_IN/CROSS_DOCK_OUT` 或 `FLOW_THROUGH_IN/FLOW_THROUGH_OUT`），`location_id` 分别记为越库虚拟通道 `0` 与集货位；最终库存行 `qty_on_hand = 0`，`qty_after − qty_before = qty_change` 恒等式成立。
- 状态机：`CREATED → DONE`（确认）；`CREATED → CANCELLED`。无匹配出库单时直接拒绝 `40001`，不生成越库任务。

### 3.5 寄售 / VMI 口径

- `wms_inventory.owner_type` 默认 `'OWNED'`，寄售入库写 `'CONSIGNMENT'` 行（`CONSIGN_IN` 流水）并登记 `wms_consignment_ledger`；寄售出库按精确库存行 `decreaseOnHand(..., "CONSIGN_OUT", ...)` 并登记台账。
- **寄售行不参与普通可用量**：`selectAvailableForFefo`、分配、冻结的 SQL 均排除 `owner_type='CONSIGNMENT'`；寄售查询接口对寄售行返回 `normalAvailable = 0` 与独立 `consignmentQty`。
- 本版**不做寄售结算清分与所有权转自有**，只做独立库存行 + 独立台账。

### 3.6 生产入出库与 MES 领退料

- 生产入库：`PRODUCE_IN` 入库单 + `PRODUCE_IN` 流水，不与 `PURCHASE` 混算；
- 生产领料：`PRODUCE_ISSUE` 出库单 + `PRODUCE_ISSUE` 流水，不与 `SALES` 混算；
- MES 领退料：`POST /v54/mes/material`，`action=ISSUE`（领料）/ `RETURN`（退料），带 `mes_no` 与 `requestId`，落 `wms_mes_material_log`（只追加）；重复推送按 `requestId` 与 `mes_no` 双幂等，**不重复建单、不重复动库存**。不做排程。

## 4. 边界与异常

| 边界 | 口径 |
|---|---|
| 权限 | `V54ApiPerms` fail-closed：`wms:v5:vas` / `wms:v5:crossdock` / `wms:v5:consignment`；`sys_menu` 500801~500803（type=2 纯权限项）+ 3 个菜单项授 role 2/3/4 |
| 货主与仓库 | 复用 `OwnerScopeGuard` 与 `WarehouseScopeGuard`：查越权 403、写越权 40001；operator1 货主 1001、仓库 1001 |
| 数量 | 全部 `QtyUtils.requirePositive`；扣减/占用一律条件 UPDATE + 影响行数检查 |
| 并发 | 状态跃迁与库存扣减均由条件 UPDATE 保护，无先查后改 |
| 幂等 | 所有写端点先 `beginOrReplay`，失败手工删占位再抛；重放带 `replayed: true` |
| 只读表 | `wms_vas_charge`、`wms_consignment_ledger`、`wms_mes_material_log` 无 `deleted` 列、只追加，查询不拼 `deleted = 0`（坑库 #34） |
| 明确不做 | 加工 BOM 展开引擎、寄售结算清分、越库月台调度算法、MES 排程、外部对接方联调 |

## 5. 验收标准（可勾选）

- [ ] `docs/sql/V5.4__vas_crossdock_consignment.sql` 幂等重跑 0 变更，`wms_inventory.owner_type` 存在且默认 `'OWNED'`，主库新增 6 张表
- [ ] 增值工单全状态机可跑；贴标/换标绑标签模板；工单未完工时关联出库单被拒 `40001`；完工后放行
- [ ] 组套、拆套各写两条流水，`qty_after − qty_before = qty_change`、总库存守恒；取消不动库存
- [ ] `PIECE/HOUR/WEIGHT` 三种计价写入 `wms_vas_charge`，金额与公式一致；`wms_vas_material` 耗料扣减命中流水
- [ ] 越库不落真实库位（location_id=0）且有一进一出两条流水；直通落集货位；最终库存行归零且对账 0 差异
- [ ] 寄售入库 `owner_type='CONSIGNMENT'`、台账一致、普通 FEFO 与分配拒绝寄售行、寄售查询 `normalAvailable=0`
- [ ] 生产入库/领料按 `order_type` 独立统计；MES 领退料重复推送幂等可重放、库存不重复变化
- [ ] `V54ApiPerms` 全覆盖，非 admin 持权限点可用、越权 403/40001
- [ ] 前端三页（`views/v54/{vas,crossdock,consignment}.vue`）+ `api/wms_v54.js` 编译通过，31 页 UI 巡检 console 0 error
- [ ] `e2e-v54.mjs` + `e2e-v54-ui.mjs` 通过，总断言 ≥ 4180，`verify.sh` 19 环节全绿，`reconcile.mjs` 0 差异

## 6. 修订记录

| 日期 | 版本 | 变更点 |
|---|---|---|
| 2026-12-31 | v1.0 | 初稿：按排期 §2.3 13 条落地，门槛证据按用户要求如实记录为「按排期示范口径」，明确耗料/计价/越库/寄售/MES 全部规则与边界 |
