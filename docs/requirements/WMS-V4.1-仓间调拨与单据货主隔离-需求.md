# WMS V4.1 仓间调拨与单据级货主隔离 · 需求

> 关联：`docs/requirements/WMS-V4.0-版本需求.md`（已交付）、`docs/requirements/WMS-功能清单-版本规划.md`（模块 8「调拨与移库」V4.0 ○ 规划 7 条）、`docs/design/WMS-V4.0-规模化与协同智能-设计.md` §6 已知边界、`docs/design/WMS-V4.1-仓间调拨与单据货主隔离-设计.md`（本版设计）。
> 范围经用户确认（2026-12-29）：**V4.1 仓间调拨与单据货主隔离，前端页面同步做**。

## 0. 一页结论

V4.0 交付了多货主强隔离与 outbox，但留下两个明确缺口：① 仓间调拨整条链（申请→调拨出库→在途→调拨入库→差异）未实现，功能清单模块 8 的 7 条 V4.0 条目仍是「○ 规划」；② 货主强隔离只落在库存域（`wms_inventory` / `wms_inventory_txn`）与 V4.0 端点，V1.0~V3.3 单据表（入库/出库/拣货/打包/发货/移库/调整/分配/锁定）没有 `owner_id` 单据级隔离，货主用户能看到别人的单据。

V4.1 补齐这两块：新增 **仓间调拨单 + 在途库存 + 调拨差异单** 三张表与完整状态机（库存唯一入口扣减/增加，在途不落库位），并给 **13 张单据/库存表补 `owner_id` + 历史回填 + 统一 SQL 拦截器读/改/删隔离 + 写链路货主继承**。不做跨货主过户、不做审批流多级节点、不做财务核销。

## 1. 背景与目标

### 1.1 背景

- 仓储真实业务里，库存在多仓之间调拨是刚需（区域仓→前置仓、工厂仓→销售仓）。V1.2 只有「同仓移库」（`wms_transfer_order`：同仓、不同库位、一出一入两条流水），跨仓调拨没有「在途」这一态，就无法解释「货已离开源仓、还没到目标仓」这段时间的库存责任。
- V4.0 的 `OwnerScopeGuard` 只在 V4.0 的 24 个端点里生效；运营人员（`owner_operator`，role_id=4）打开入库单、出库单、拣货任务等列表，仍然能看到全部货主的单据——这是签约 3PL 客户的硬伤。
- 功能清单 §8 明确「跨仓在途依赖 F-02 outbox / 事务消息」与「出库 → 在途 → 入库三段」。

### 1.2 目标

1. 仓间调拨全链路可执行、可追踪、可对账：调出仓扣减 → 在途台账 → 调入仓增加；短少必须有差异单并走处理闭环。
2. 货主级用户在单据域同样做到「看不到别人的、改不动别人的」：查询列表/详情自动按 `sys_user_owner` 收窄，写操作越权 `code:40001` 且数据不变。
3. 所有库存变动仍只走 `InventoryCoreService` 唯一入口；全库对账 `reconcile.mjs` 0 差异；`e2e-v40.mjs` 等既有 3263 条断言零回归。

### 1.3 用户与场景

| 角色 | 场景 |
|---|---|
| 仓库运营（`admin` / `warehouse_manager`） | 创建并审核调拨申请、执行调出、确认到货入库、处理短少差异 |
| 货主操作员（`owner_operator`，role_id=4） | 只看自己货主的库存、调拨单与在途；可发起调拨申请；不能读/改他人货主的任何单据 |
| 运营看板使用者 | 在途库存数量按货主/调出仓/调入仓汇总，可追到具体调拨单 |

## 2. 功能点

| 编号 | 功能 | 优先级 | 说明 |
|---|---|---|---|
| **F-01** | 仓间调拨单与状态机 | P0 | 新建调拨单（`wms_wh_transfer`）：货主、调出仓/库位、调入仓/库位、SKU、批次、计划数量、承运商、申请原因；状态机 `CREATED → APPROVED → IN_TRANSIT → RECEIVED`（正常收货）或 `IN_TRANSIT → DIFF_PENDING → CLOSED`（短少差异）；`CREATED/APPROVED → CANCELLED`。审核（APPROVE）、取消（CANCEL）端点；`requestId` 幂等。 |
| **F-02** | 调拨出库与在途库存 | P0 | 调拨出库（OUT）：校验调出库位可用量 ≥ 出库量 → `InventoryCoreService.decreaseOnHand`（流水类型 `WH_TRANSFER_OUT`，`ref_order_no = transfer_no`）→ 写在途台账 `wms_transit_stock`（`in_transit_qty = out_qty`，从来源库存带出 `production_date/expiry_date`）→ 调拨单 `IN_TRANSIT`。在途期间**不进入任何仓库的 `wms_inventory`**，只在在途台账上挂账。 |
| **F-03** | 调拨入库与在途核销 | P0 | 到货入库（RECEIVE）：按实收数量 `qty`（可多次分批）→ `InventoryCoreService.increaseOnHand` 在调入仓目标库位建/加库存（流水类型 `WH_TRANSFER_IN`）→ 在途台账 `received_qty += qty, in_transit_qty -= qty`；`in_transit_qty = 0` 时调拨单 `RECEIVED`、在途台账 `SETTLED`；超收（`qty > in_transit_qty`）拒绝。 |
| **F-04** | 在途短少与差异处理 | P0 | 短少确认（SHORTAGE）：在途余量 > 0 时可确认余量为短少 → 生成 `wms_transfer_diff`（`diff_qty = 剩余在途量`，`PENDING`）→ 在途台账 `SETTLED`、`diff_qty` 记账 → 调拨单 `DIFF_PENDING`；差异处理（RESOLVE，填责任方与处理说明）→ 差异单 `RESOLVED`、调拨单 `CLOSED`。短少库存不做任何补回（货已不在）。 |
| **F-05** | 调拨查询与在途汇总 | P1 | 调拨单分页（按货主/状态/调出仓/调入仓/SKU/单号/日期）、调拨单详情（含在途台账与差异单）、在途库存分页（默认只看 `in_transit_qty > 0`，可按货主/仓库/SKU/批次筛）、差异单分页、在途汇总（按货主、调出仓、调入仓聚合在途量）。全部受货主范围守卫约束。 |
| **F-06** | 单据级货主隔离 | P0 | ① 补列 `owner_id`：主库 8 张（`wms_inbound_order_item`、`wms_receipt_record`、`wms_putaway_task`、`wms_outbound_order_item`、`wms_pick_task`、`wms_package`、`wms_shipment`、`wms_inventory_adjust`）+ 库存库 3 张（`wms_transfer_order`、`wms_allocation`、`wms_inventory_lock`），历史数据从主单/库存回填（`wms_inventory_adjust` 无可靠来源，保持 NULL=仅超管可见）。② 读/改/删隔离：新增 `OwnerScopeInterceptor`（MyBatis-Plus `InnerInterceptor`，与既有 `DataScopeInterceptor` 同款 JSqlParser 改写），对已登记表在 SELECT/UPDATE/DELETE 上自动追加 `owner_id IN (...)`；无授权集合时追加 `1=0`；超管/后台系统态/无登录态不拦截。登记范围=上述 11 张 + 既有带 `owner_id` 的单据/库存/计费/质检/outbox 表（一份静态清单，单一事实源）。③ 写链路继承：单据主表新建时设置/校验 `owner_id`（非超管：显式传值必须可写，否则自动取唯一授权货主；无法确定则 `40001`）；子单据（明细/收货/上架/出库明细/拣货/打包/发货/移库/分配/锁定/调整）创建时从主单或库存继承 `owner_id`。④ 越权显式访问：V4.1 端点统一走 `OwnerScopeGuard` 抛 `403`（读）/`40001`（写）；V1.0~V3.3 主单按 id 读取/修改/删除由拦截器兜底（越权行不可见/影响 0 行）。 |

## 3. 边界与异常

| # | 边界 | 口径 |
|---|---|---|
| B1 | 调出仓 = 调入仓 | 拒绝 `code:40001`，「仓间调拨要求调出仓与调入仓不同」（同仓同库位搬移仍走 V1.2 同仓移库） |
| B2 | 调出/入库位必须属于对应仓库 | 由主数据校验（调出库位 ∈ 调出仓、调入库位 ∈ 调入仓），不属于则 `40001` |
| B3 | 调拨数量 | `plan_qty > 0`；出库量 = `plan_qty`（不接受部分出库）；入库可分批、累计不超过 `out_qty` |
| B4 | 来源库存不存在 / 可用量不足 | 拒绝 `code:40001`；`qty_available = on_hand - allocated - locked`，不足不产生任何流水 |
| B5 | 状态机非法跃迁 | 拒绝 `code:40001`，文案指明当前状态与允许动作（沿用 `DocStateMachine` 风格） |
| B6 | 幂等 | `create` / `out` / `receive` / `shortage` / `resolve` 带 `requestId`；同 `requestId` 回放首次结果，不重复扣减/增加/建差异；不传 `requestId` 时直接执行（兼容） |
| B7 | 并发 | 出库扣减走 `InventoryCoreService` 条件更新（防超扣）；调拨单状态跃迁用「UPDATE ... WHERE status=期望值」条件校验，重复/并发只成功一次 |
| B8 | 货主越权 | 货主用户访问他人调拨单/在途/差异 → 读 `403`，写 `40001`；列表只返回授权货主数据；无授权为空列表 |
| B9 | 历史数据 | 补列回填后仍为 NULL 的历史单据，`owner_operator` 不可见（fail-closed），`admin` 不受影响 |
| B10 | 在途与对账 | 在途量不进 `wms_inventory`，故 `reconcile.mjs`（按仓库库存行核对流水）天然不受影响；对账口径 = `wms_transit_stock` 自身 `in_transit_qty = out_qty - received_qty - diff_qty` 恒等式纳入 e2e 断言 |
| B11 | 权限点 | 新增权限 `wms:v4:transfer`（调拨单读写与全部动作）/`wms:v4:transit`（在途查询）/`wms:v4:diff`（差异查询与处理），在 `V41ApiPerms` 注册（fail-closed）；授予 role 2/3/4 |
| B12 | 下游失败 | 不引入新 MQ；在途状态即事实，不依赖回调。跨库（master↔inv）不写事务：V4.1 新表全部放库存库 `wms_inventory`，单库本地事务完成「库存 + 在途 + 调拨单」联动 |

## 4. 验收标准（开工前为待验，S8 实测后勾选）

### 4.1 仓间调拨（F-01~F-05）

- [ ] **F-01** 创建调拨单返回 `code:0` 与 `transferNo`；同 `requestId` 重放返回同一单号且 `wms_wh_transfer` 行数不变；`fromWarehouseId == toWarehouseId` → `40001`；非法跃迁（CREATED 直接 out）→ `40001`。
- [ ] **F-02** 调拨出库后：调出库位该库存 `qty_on_hand` 精确减少 `plan_qty`；新增 1 条 `WH_TRANSFER_OUT` 流水且 `qty_after = 原在库 - out_qty`；`wms_transit_stock.in_transit_qty = out_qty`；调拨单 `IN_TRANSIT`；可用量不足时出库失败且库存与流水不变。
- [ ] **F-03** 分批入库（如 60 + 40 = 100）后：调入库位 `qty_on_hand = 100`；各写 1 条 `WH_TRANSFER_IN` 流水；在途台账 `received_qty=100,in_transit_qty=0,status=SETTLED`；调拨单 `RECEIVED`；超收（101）拒绝。
- [ ] **F-04** 出库 100 → 收货 90 → 短少确认：生成 1 张 `PENDING` 差异单 `diff_qty=10`；在途台账 `in_transit_qty=0,diff_qty=10,status=SETTLED`；调拨单 `DIFF_PENDING`；重复短少确认 → `40001`；差异处理完成后差异单 `RESOLVED`、调拨单 `CLOSED`。
- [ ] **F-05** 分页/详情/在途/差异/汇总五类查询各返回预期行；主库/在途台账中 `wms_transit_stock.in_transit_qty = out_qty - received_qty - diff_qty` 恒等式全部成立（SQL 抽查 0 条不满足）。

### 4.2 单据货主隔离（F-06）

- [ ] 13 张表 `owner_id` 列存在；回填后属于已关联主单/库存的行 `owner_id` 非空且与主单一致（SQL 抽查 0 条不一致）。
- [ ] 货主 A（`owner_a`，绑定 2001）创建的入库单、出库单，`owner_b` 分页查询不含该单；按 id 访问 `owner_b` 得到 HTTP 200 + `code:403`（V4.1 风格）或不可见/0 行影响（V1.x 风格），且数据未被修改。
- [ ] 货主 A 创建入库单/出库单后，其明细、收货记录、上架任务、拣货任务、打包、发货等子单据 `owner_id = 2001`（写链路继承生效，DB 断言）。
- [ ] `admin` 仍能查询到全部货主单据（既有 1482 + 1781 断言零回归）。
- [ ] 货主 A 调用 V4.1 调拨端点操作货主 B 的调拨单 → 读 `403`、写 `40001`，在途/库存不变。

### 4.3 回归与门禁

- [ ] `mvn clean package -DskipTests` 零错误（8 模块）。
- [ ] `db-migrate.sh` 幂等：首次执行新增 1 个版本（`schema_version` 11 条），再次执行 0 变更。
- [ ] `node scripts/e2e-v40.mjs` 1781/1781、`node scripts/e2e-cloud.mjs` 1482/1482 零回归；新增 `scripts/e2e-v41.mjs` 全绿并接入 `verify.sh`。
- [ ] `node scripts/reconcile.mjs` 0 条差异；`verify.sh --ci --skip-build --with-ui` 全绿；UI 走查老页面 + 3 个新页面 console 零 error。

## 5. 数据模型增量原则

- 只允许 `CREATE TABLE IF NOT EXISTS` 与 `ADD COLUMN`（information_schema 判定 + PREPARE），不修改既有列语义、不改生成列。
- 新表全部放库存库 `wms_inventory`（`wms_wh_transfer`、`wms_transit_stock`、`wms_transfer_diff`），与 `wms_transfer_order`/`wms_stocktake_order` 同域，保证「扣减库存 + 记在途 + 改单据状态」单库本地事务，不跨库。
- 主库只做 `ADD COLUMN owner_id BIGINT NULL`（8 张）+ 历史回填 `UPDATE`（幂等：仅回填 `owner_id IS NULL`）。
- 种子数据：专用两个调拨仓（4101 华北 / 4102 华南）+ 各 2 库位 + 货主 1001 的 SKU 1 库存（500，`batch_no='V41-SEED-01'`，带配对 `INIT` 流水）+ 3 张调拨单（2 张 CREATED、1 张已取消）+ 3 个 `sys_menu` 权限点（500401~500403）授予 role 2/3/4。种子用显式 ID + `INSERT IGNORE`，避开 V4.0 测试用的货主 2001~2003 与既有仓库 ID。

## 6. 贯穿全版的铁律（沿用 V4.0 十条）

1. 库存变动只走 `InventoryCoreService`；流水 = 事实，没有流水等于没发生。
2. `qty_available = on_hand - allocated - locked` 恒等式不得破坏；在途只在在途台账。
3. 跨库不写事务；新表与库存同库。
4. 业务异常 HTTP 200 + `body.code`；越权读 `403`、越权写 `40001`；`Long` 主键序列化为字符串。
5. 前沿不改：路由 path 与既有字段语义不动；新端点在 `/wms_inventory/v41/**` 下（网关 `/wms_inventory/**` 已覆盖，无需改路由）。
6. 权限 fail-closed：新端点必须在 `V41ApiPerms` 注册，无权限返回既有拒绝契约。
7. 文本块 SQL 显式拼空格/换行（坑 82 之后的 SQL 拼接坑）。
8. 单一实现：货主范围判定只走 `UserContext`/`OwnerScopeGuard`；隔离 SQL 只走 `OwnerScopeInterceptor` 一份。

## 7. 明确不做（V4.1 范围外）

- 跨货主过户（货主 A 的库存转成货主 B 名下）、货主调拨结算定价。
- 调拨申请的多级审批流（`flow` 审批链）、调拨运费计费（留 V5.2 增值计费）。
- 调拨在途的自动在途到期预警、自动核销定时任务（留后续版本，`in_transit` 台账已具备数据基础）。
- 波次（`wms_wave`）/装车单（`wms_load_order`）/盘点单/移库单的 `owner_id` 隔离（这些表跨货主混装或本期成本高，列入 V4.2 候选；本期登记清单不含它们）。
- 新数据库引擎、新中间件或真实 MQ 在途消息。

## 8. 待确认 / 口径澄清（开工前默认口径，已按此实现）

- [x] 调拨数量是否允许部分出库：默认**否**（出库量 = `plan_qty`），入库允许分批。理由：调拨单申请量就是发运量，部分发运应拆单。
- [x] 在途库存是否进 `wms_inventory` 的 `qty_locked`：默认**否**，放独立 `wms_transit_stock` 台账；理由：在途不属于任何仓库的库位，写进仓库库存行会污染"仓库×库位"维度与 FEFO。
- [x] 冒收（实收 > 发出）如何处理：默认**拒绝**（`40001`），差异仅支持短少；超额到货走人工调整单。
- [x] `wms_inventory_adjust` 历史行无法确定货主：默认置 NULL，仅超管可见。
- [x] 前端范围：3 个新菜单页（调拨单 / 在途库存 / 调拨差异），并在调拨单页内做审核/出库/入库/短少/差异处理操作；旧页面不改版式，只随拦截器自动过滤数据。

## 9. 修订记录

| 日期 | 版本 | 变更点 |
|---|---|---|
| 2026-12-29 | v1.0 | 初稿：立项 V4.1（仓间调拨三段 + 在途/差异 + 单据级货主隔离 F-06），范围经用户确认含前端页面 |
