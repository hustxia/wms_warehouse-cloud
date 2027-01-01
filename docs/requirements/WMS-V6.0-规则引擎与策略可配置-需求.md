# WMS-V6.0 规则引擎与策略可配置 需求

> 版本：v1.0　日期：2027-01-01　来源：`docs/requirements/WMS-需求版本排期.md` §2.6（V6.0 规则引擎与策略可配置，12 条，P2，验证门槛）、§3 出口准则
> 范围：FIFO/FEFO 切换、拣货/波次/拆单/承运商/库位/补货/合并/优先级/路径/阶梯计费共 12 条；**策略表列转行、切换零 DDL、决策只追加留痕；不做通用规则 DSL、不做策略仿真平台**。

## 1. 背景与目标

### 1.1 门槛证据（如实记录）

排期 §2.6 与 §5 纪律第 2 条明确规定 V6.0 开工门槛为「**至少 2 条策略在 V5.x 期间被真实业务验证过**」。本轮**没有真实客户合同、真实客户规则文件或真实业务运行记录**可供举证；用户已确认沿用 V5.4 示范口径：「无真实业务验证的策略先用内置默认策略 + 可配置表落地，在需求文档 §背景 如实记录门槛与假设」，并明确要求按排期 §2.6 的 12 条交付要点与 §3 出口判据实现。

> 下述 11 个策略编码、默认动作、匹配条件、优先级及阶梯区间均为**按排期与既有 V1.0~V5.4 语义推演的内置示范口径**，不代表任何真实客户已验证规则。正式业务接入时只调整规则行参数，不改表结构与库存守恒语义。被 V5.x 真实业务验证的门槛项仍标注为**未决项**，需由主 agent 在交付报告中列明。

### 1.2 要解决的断点

到 V5.4 为止，正向/逆向/质检/作业补缺/增值加工主线已闭环，但排期 §2.6 盘点出 12 处规则硬编码与配置缺失：

- **分配口径写死 FEFO**：`WmsInventoryMapper.selectAvailableForFefo` 按效期排序，无 FIFO/近效期切换入口，切换需改 SQL 与重新发版；
- **策略散落在模板与代码**：V5.3 `wms_wave_template`、写死的订单合并条件、人工设优先级各自成表/成代码，无法统一配置与留痕；
- **单据层无拆单落点**：按可用量/效期/承运商拆单没有规则引擎业务落点与子单台账；
- **承运商与计费脱节**：V5.2 承运商档案与 V4.0 计费规则已具备，但无策略选择入口，阶梯计费仍是列式单价没有区间行；
- **作业建议无覆盖留痕**：库位分配、补货生成、拣货路径只有建议或人工动作，没有「策略命中理由 + 人工覆盖原因」的可审计记录。

目标：12 条全部有策略表行、有端点、有页面入口、有决策留痕、有 e2e 断言；核心验收「同一脚本跑 FIFO 与 FEFO 双策略都通过、策略改动零 DDL」；断言合计 ≥ 4560、门禁 20 → 21 环节、UI 36 → 38 页。

## 2. 功能点

| 编号 | 排期条目 | 功能 | 一句话说明 |
|---|---|---|---|
| F-01 | M10-5 | FIFO / FEFO 切换 | 策略表驱动候选库存排序，默认 FEFO 不改既有语义，切换只改规则行、零 DDL |
| F-02 | M10-2 | 拣货策略 | 拣货候选顺序可选 FIFO / FEFO / 近效期，按策略生成拣货建议并留痕 |
| F-03 | M10-3 | 波次策略 | 与 V5.3 `wms_wave_template` 合并为一张策略表，按承运商/订单/库区组波 |
| F-04 | M10-12 | 订单拆分规则 | 按可用量 / 效期 / 承运商拆单，输出子单与拆分理由 |
| F-05 | M4-8 | 订单拆分（单据层） | 拆单结果落 `wms_order_split_record`，子单号与来源单可追溯 |
| F-06 | M10-13 | 承运商选择规则 | 依赖 V5.2 `wms_carrier` + V4.0/V6.0 计费规则，按成本/时效选承运商 |
| F-07 | M10-4 | 库位分配策略 | 补 ABC 分区与温层隔离（`wms_location.temp_zone`），温层不符直接拒绝 |
| F-08 | M10-9 | 补货策略（执行侧） | 按策略生成 V5.3 `wms_replenish_task`，仍不自动执行 |
| F-09 | M10-11 | 订单合并规则 | 从写死条件改为可配置，与波次策略同源，支持按承运商/库区/同 SKU 合并 |
| F-10 | M10-15 | 任务优先级规则 | 从人工设优先级升级为策略可配，输出建议优先级与理由 |
| F-11 | M4-11 | 拣货路径优化 | 只给建议路径，人工可覆盖但必填原因并记入 `wms_pick_path_advice` |
| F-12 | M16-6 | 阶梯计费 | 区间阶梯列转行写入 `wms_billing_tier`，与 `wms_billing_rule` 共用，按累进区间算费 |

## 3. 示范业务口径（内置默认策略与可配置规则）

### 3.1 策略目录与规则（列转行）

- `wms_strategy_def` 11 个策略编码覆盖 12 条排期条目（`ORDER_SPLIT` 同时承载 M10-12 与 M4-8）；
- `wms_strategy_rule` 每行是一条规则：`(strategy_code, scope_warehouse_id, scope_owner_id, rule_code, priority, match_json, action_code, action_json, enabled)`；
- 命中顺序：同策略按 `enabled=1`、`priority ASC`、范围精确（仓库/货主非 0 优先于 0）排序，取首条；`match_json` 对 `carrier` 等字段做精确匹配；无启用规则则回退 `wms_strategy_def.default_action`；
- **切换零 DDL**：切换 FIFO/FEFO 只 `POST /strategy/switch` 更新规则行 `action_code` 或启用位；新增一条渠道/货主专属规则只 `POST /strategy/save` 插入一行；不改表结构、不发版。

### 3.2 FIFO / FEFO / 近效期口径（M10-5、M10-2）

候选库存统一来自 `wms_inventory.wms_inventory`（排除 `deleted=1`、`owner_type='CONSIGNMENT'`、`qty_on_hand - qty_allocated - qty_locked > 0`），按策略动作排序：

| action_code | 排序键 | 说明 |
|---|---|---|
| `FEFO` | `expiry_date ASC`（NULL 最后）→ `batch_no ASC` → `id ASC` | 与既有 `selectAvailableForFefo` 默认语义一致，确保 V1.0~V5.4 零回归 |
| `FIFO` | `production_date ASC`（NULL 最后）→ `batch_no ASC` → `id ASC`；无生产日期时按 `id ASC` | 先进先出，按入库/批次先后而不是效期 |
| `NEAR_EXPIRY` | `expiry_date ASC`（NULL 最后）→ `qty_on_hand ASC` → `id ASC` | 近效期优先，同效期先清少量批次 |

分配写动作只调用 `InventoryCoreService.tryAllocate(invId, take, orderNo)`（写 `wms_inventory_txn`，`qty_change=0` 记录占用量）并写 `wms_allocation` 明细，绝不直接 UPDATE 库存数量；每次决策写 `wms_strategy_decision_log`（含命中规则、动作、输入、结果、理由）。

### 3.3 其余策略口径

- **波次/合并（M10-3 / M10-11）**：`WAVE_STRATEGY`（`BY_CARRIER` / `BY_ORDER` / `BY_ZONE`）+ `ORDER_MERGE`（`SAME_CARRIER` / `SAME_ZONE` / `SAME_SKU`），`maxOrders` 来自 `action_json`；只输出分组建议与决策留痕，不改 V5.3 波次模板既有数据。
- **订单拆分（M10-12 / M4-8）**：按 `AVAILABLE`（逐库存行可用量）、`EXPIRY`（按不同效期批次）、`CARRIER`（按不同承运商）拆出子单号并写 `wms_order_split_record`；只生成拆分建议与单据层记录，不直接改原出库单明细数量、不动库存。
- **承运商（M10-13）**：从 `wms_carrier`（status=1）读取候选，`LOWEST_COST` 按 `wms_billing_rule` + `wms_billing_tier` 计算价格取低，`FASTEST` 按 `service_level`（SAME_DAY > EXPRESS > STANDARD）取优，`BALANCED` 综合排序；无启用承运商返回 `40001`。
- **库位（M10-4）**：`ABC_ZONE` 按 `action_json.abcZone` 过滤库区编码前缀；**温层隔离硬约束**：`wms_location.temp_zone` 与请求/规则 `tempZone` 不一致直接拒绝 `40001`，不允许「先分配再纠偏」。
- **补货（M10-9）**：`MIN_STOCK` 与 `ORDER_POINT` 计算建议补货量，按 `requestId` 幂等插入 V5.3 `wms_replenish_task`（`status='CREATED'`、`source='STRATEGY'`）；**不自动执行、不写库存**。
- **优先级（M10-15）**：`URGENT_FIRST` / `FIFO_BY_CREATE` / `EXPIRY_FIRST` 给出建议优先级与理由，不直接覆盖人工设定值。
- **路径（M4-11）**：`SNAKE` / `ZIGZAG` / `SHORTEST` 基于候选库位 `row_no/col_no` 生成建议路径与估算距离；人工覆盖必须填 `overrideReason` 并条件 UPDATE 留痕（`SUGGESTED → OVERRIDDEN/ACCEPTED` 影响行数=1）。
- **阶梯计费（M16-6）**：`wms_billing_tier` 按 `rule_id` 关联 `wms_billing_rule`；区间为半开 `[min_qty, max_qty)`，上限 NULL 表示无上限，同规则区间不得重叠；`TIERED_PROGRESSIVE` 逐区间累进（`每段量 × 该段单价`），`TIERED_FLAT` 按量落档整单单价；新增/调整档位只 INSERT/UPDATE 行，零 DDL。

### 3.4 状态机

| 对象 | 状态跃迁 |
|---|---|
| `wms_strategy_rule.enabled` | `1 ⇄ 0`；同一策略至少保留 1 条启用规则（最后一条禁止停用，40001） |
| `wms_pick_path_advice.status` | `SUGGESTED → ACCEPTED / OVERRIDDEN`（条件 UPDATE 影响行数=1，覆盖必填原因） |

## 4. 边界与异常

| 边界 | 口径 |
|---|---|
| 权限 | `V60ApiPerms`（`wms-inventory` 内 `ApiPermContributor`，fail-closed）：`wms:v6:strategy` / `wms:v6:decision` / `wms:v6:billing`；`sys_menu` 501101~501103 授 role 2/3/4 |
| 货主与仓库 | 复用 `OwnerScopeGuard`、`WarehouseScopeGuard`：查询越权 403、写越权 40001；策略规则范围非 0 时按范围校验 |
| 数量 | 全部正数校验；库存不足返回 `40001`，不做半笔分配；`qty_available` 生成列不写 |
| 幂等 | 所有写端点 `requestId` + `wms_request_log`：先判回放再做状态/规则校验，失败清占位再抛；重放带 `replayed: true` |
| 只读表 | `wms_strategy_decision_log` 无 `deleted` 列、只追加，查询不拼 `deleted = 0`（坑库 #34） |
| 数据源 | `V60StrategyService` 不加 `@DS`、不加 `@Transactional`（默认主库）；读库存显式 `wms_inventory.wms_inventory`；写库存只走 `InventoryCoreService` |
| 序列化 | `id` 与 `*Id` 全程字符串；`BigDecimal` 输出 `stripTrailingZeros().toPlainString()`；错误 HTTP 200 + body.code |
| 明确不做 | 通用规则 DSL、策略仿真平台、自动执行补货、自动覆盖人工优先级、自动改出库单数量、策略跨库同步 |

## 5. 验收标准（可勾选）

- [ ] `docs/sql/V6.0__strategy_engine.sql` 幂等重跑 0 变更，主库新增 6 表、中文种子与 `sys_menu` 501101~501103 授 role 2/3/4；`wms_billing_tier.rule_id` 指向的 `wms_billing_rule.id=601001` 存在
- [ ] 同一脚本 `scripts/e2e-v60-strategy.mjs` 分别切到 FIFO 与 FEFO 各跑一次，两轮均通过；策略切换仅更新规则行、零 DDL
- [ ] 默认 FEFO 排序与既有 `selectAvailableForFefo` 语义一致；`InventoryAllocationService` / `WmsInventoryMapper` 零改动，既有断言零回归
- [ ] 任一策略命中都在 `wms_strategy_decision_log` 留痕（规则编码、动作、输入、结果、理由），只追加无改删
- [ ] 拣货策略、波次/合并策略、订单拆分（单据层落 `wms_order_split_record`）、承运商选择、库位 ABC/温层隔离、补货任务生成、任务优先级、路径建议与人工覆盖原因、阶梯计费区间行均有端点与断言
- [ ] 分配只走 `InventoryCoreService.tryAllocate`，有分配必有流水；`reconcile.mjs` 0 差异
- [ ] `V60ApiPerms` fail-closed 全覆盖，非 admin 持权限点可用、越权 403/40001
- [ ] 前端三页（`views/v60/{strategy,decision,billing}.vue`）+ `api/wms_v60.js` 编译通过，38 页 UI 巡检 console 0 error
- [ ] `e2e-v60-strategy.mjs` + `e2e-v60-strategy-ui.mjs` 通过，总断言 ≥ 4560，`verify.sh` 21 环节全绿，UI 36 → 38 页

## 6. 修订记录

| 日期 | 版本 | 变更点 |
|---|---|---|
| 2027-01-01 | v1.0 | 初稿：按排期 §2.6 12 条落地，门槛证据如实记录为「无真实业务验证、沿用 V5.4 示范口径」，明确 11 个策略编码、列转行规则、FIFO/FEFO/近效期排序与边界 |
