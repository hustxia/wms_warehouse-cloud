# WMS-V6.0 规则引擎与策略可配置 设计

> 版本：v1.0　日期：2027-01-01　需求见 `docs/requirements/WMS-V6.0-规则引擎与策略可配置-需求.md`，计划见 `docs/plans/WMS-V6.0-实现计划.md`

## 1. 口径假设与边界

- **门槛口径（如实记录）**：排期 §2.6 要求「至少 2 条策略在 V5.x 被真实业务验证」。本轮无真实客户合同与业务运行记录，按用户确认沿用 V5.4 示范口径：以内置默认策略 + 可配置表落地，门槛项保留为未决项，交主 agent 在交付报告中列明。
- **列转行与零 DDL**：`wms_strategy_def` 是策略目录（11 个编码覆盖 12 条排期条目），`wms_strategy_rule` 是列转行规则表；新增策略、切换 FIFO/FEFO、改匹配条件只 INSERT/UPDATE 行，不改表结构；`wms_billing_tier` 同理，与 V4.0 `wms_billing_rule` 通过 `rule_id` 共用。
- **默认 FEFO 语义保护**：既有 `InventoryAllocationService` / `WmsInventoryMapper.selectAvailableForFefo` 零改动；V6.0 在 `V60StrategyService.candidates()` 中按动作排序，FEFO 排序键「效期近优先 → 无效期最后 → 批次号 → 库位号」与既有 SQL 严格一致，保证 V1.0~V5.4 断言零回归。
- **库存唯一入口**：只有 `POST /strategy/allocate` 产生占用，一律经 `InventoryCoreService.tryAllocate`（写 `wms_inventory_txn`，`qty_change=0`、占用量入 `remark`）+ `wms_allocation` 明细；其余策略只给建议/记录/任务，零库存数量变更。
- **只追加表**：`wms_strategy_decision_log` 无 `deleted` 列、无改删端点，查询不拼 `deleted = 0`（坑库 #34）。
- **数据源**：`V60StrategyService` 不加 `@DS`/`@Transactional`（默认主库）；读库存显式 `wms_inventory.wms_inventory` / `wms_inventory.wms_allocation` 前缀；写库存走 `@DS("inv")` 的 `InventoryCoreService`（速查 #27）。
- **明确不做**：通用规则 DSL、策略仿真平台、自动执行补货、自动覆盖人工优先级、自动改出库单数量。

## 2. 模块与路由归属

| 归属 | 内容 | 路径前缀 | 权限点 |
|---|---|---|---|
| `wms-inventory`（8145） | `V60StrategyService` + `V60Controller`（23 端点） | `/wms_inventory/v60/**` | `wms:v6:strategy` / `wms:v6:decision` / `wms:v6:billing` |
| `wms-inventory`（8145） | `V60ApiPerms`（`com.wms_warehouse.common.auth`，fail-closed，不改 `wms-common`） | — | — |
| `wms-gateway`（8100） | 复用 `/wms_inventory/**` 路由，无新增路由 | — | — |
| `wms-web` | `api/wms_v60.js` + `views/v60/{strategy,decision,billing}.vue` | `/v60/*`（路由与菜单交主 agent 串行追加） | — |

## 3. 表结构（S2 待主 agent 串行执行迁移后回填实测）

迁移脚本：`docs/sql/V6.0__strategy_engine.sql`（幂等，utf8mb4，主库新增 6 表；`sys_menu` 501101~501103 授 role 2/3/4）。

| 表 | 关键列 | 特性 |
|---|---|---|
| `wms_strategy_def` | `strategy_code/strategy_name/strategy_group/requirement_codes/default_action/enabled` | 11 行中文种子覆盖 12 条排期条目 |
| `wms_strategy_rule` | `strategy_code/scope_warehouse_id/scope_owner_id/rule_code/rule_name/priority/match_json/action_code/action_json/enabled` | 列转行；唯一键 `(strategy_code, scope_warehouse_id, scope_owner_id, rule_code)`；切换零 DDL |
| `wms_strategy_decision_log` | `strategy_code/rule_code/action_code/biz_type/biz_no/warehouse_id/owner_id/request_id/input_json/result_json/reason/operator/operated_at` | **只追加，无 deleted** |
| `wms_order_split_record` | `split_no/source_order_no/source_order_id/warehouse_id/owner_id/split_mode/rule_code/child_order_no/child_qty/carrier/reason` | 单据层拆单落点（M10-12/M4-8）；唯一键 `(split_no, child_order_no)` |
| `wms_pick_path_advice` | `advice_no/order_no/warehouse_id/suggested_path/location_ids/distance_m/status/override_path/override_reason` | 状态机 `SUGGESTED→ACCEPTED/OVERRIDDEN`；覆盖必填原因 |
| `wms_billing_tier` | `rule_id/owner_id/fee_type/min_qty/max_qty/unit_price/calc_mode/enabled` | `rule_id` 逻辑外键 `wms_billing_rule.id=601001`（种子中已插入该规则行，外键自洽） |

## 4. 功能设计表

| 编号 | 功能点 | 页面/位置 | 字段与操作 | 状态流转 | 验收标准 |
|---|---|---|---|---|---|
| F-01 | FIFO / FEFO 切换 | 策略配置·切换 | `ALLOC_FIFO_FEFO`、`actionCode=FIFO/FEFO/NEAR_EXPIRY`；`POST /strategy/switch` | `wms_strategy_rule.action_code` 切换 | 同一脚本跑 FIFO 与 FEFO 各一次均通过；零 DDL；默认 FEFO 与既有语义一致 |
| F-02 | 拣货策略 | 策略配置·拣货建议 | `PICK_STRATEGY`；`POST /pick/advise` 输出候选顺序与建议路径 | — | FIFO/FEFO/近效期排序可配，决策留痕 |
| F-03 | 波次策略 | 策略配置·业务决策 | `WAVE_STRATEGY`、`BY_CARRIER/BY_ORDER/BY_ZONE`、`maxOrders`；`POST /wave/plan` | — | 与 V5.3 `wms_wave_template` 合并为一张策略表，超出 `maxOrders` 截断 |
| F-04 | 订单拆分规则 | 策略配置·业务决策 | `ORDER_SPLIT`、`AVAILABLE/EXPIRY/CARRIER`；`POST /order/split` | — | 按可用量/效期/承运商拆出子单并写理由，不动库存 |
| F-05 | 订单拆分（单据层） | 策略配置·拆单记录 | `wms_order_split_record`、`POST /order/split/page` | — | 子单号、来源单、数量、承运商可追溯，`requestId` 幂等 |
| F-06 | 承运商选择规则 | 策略配置·业务决策 | `CARRIER_SELECT`、`LOWEST_COST/FASTEST/BALANCED`；`POST /carrier/select` | — | 依赖 V5.2 `wms_carrier` + V4.0/V6.0 计费；无启用承运商 40001 |
| F-07 | 库位分配策略 | 策略配置·业务决策 | `LOCATION_ASSIGN`、`ABC_ZONE/TEMP_ISOLATION/NEAR_PICK`、`tempZone/abcZone`；`POST /location/assign` | — | 温层不符直接 40001；ABC 分区可配 |
| F-08 | 补货策略（执行侧） | 策略配置·业务决策 | `REPLENISH_RULE`、`MIN_STOCK/ORDER_POINT`；`POST /replenish/plan` | 生成 `wms_replenish_task.status=CREATED` | 按策略生成 V5.3 补货任务，`autoExecute=false`，不写库存 |
| F-09 | 订单合并规则 | 策略配置·业务决策 | `ORDER_MERGE`、`SAME_CARRIER/SAME_ZONE/SAME_SKU`、`maxOrders`；`POST /order/merge/plan` | — | 从写死条件改为可配置，至少 2 单才成组 |
| F-10 | 任务优先级规则 | 策略配置·业务决策 | `TASK_PRIORITY`、`URGENT_FIRST/FIFO_BY_CREATE/EXPIRY_FIRST`；`POST /priority/plan` | — | 输出建议优先级与理由，`overrideManual=false` |
| F-11 | 拣货路径优化 | 策略配置·拣货建议 | `PICK_PATH`、`SNAKE/ZIGZAG/SHORTEST`；`POST /pick/advise`、`POST /pick/path/override` | `SUGGESTED→OVERRIDDEN` | 只给建议；人工覆盖必填 `overrideReason`，条件 UPDATE 影响行数=1 |
| F-12 | 阶梯计费 | 阶梯计费 | `wms_billing_tier`；`POST /billing/tier/{page,save,calc}` | 区间启用/停用 | 半开区间 `[min_qty, max_qty)` 不重叠；累进/满量两口径；新增档位零 DDL；决策留痕 |

## 5. 接口契约（统一前缀 `/wms_inventory/v60`）

统一响应 `{code,msg,data}`，错误 HTTP 200 + body.code；写端点 `requestId` 幂等（先判回放再做状态/范围/数量校验）；`Long` 全字符串序列化；`@RequestParam` 显式写名字。

| 接口 | 方法 | 路径 | 请求体 | 响应 |
|---|---|---|---|---|
| 元数据 | GET | `/meta` | — | `{owners,warehouses,skus,locations,carriers,strategyDefs,billingRules,enums,warehouseScope,currentUser}` |
| 规则分页 | POST | `/strategy/page` | `{pageNum,pageSize,strategyCode?,ruleCode?,enabled?,warehouseId?,ownerId?}` | `{records,total}` |
| 保存规则行 | POST | `/strategy/save` | `{requestId,id?,strategyCode,scopeWarehouseId?,scopeOwnerId?,ruleCode,ruleName,priority?,match?,matchJson?,actionCode,action?,actionJson?,enabled?,remark?}` | `{id,strategyCode,ruleCode,actionCode,enabled}` |
| 启停规则 | POST | `/strategy/toggle` | `{requestId,ruleId,enabled}` | `{id,strategyCode,ruleCode,enabled}` |
| 切换生效动作 | POST | `/strategy/switch` | `{requestId,strategyCode,actionCode,scopeWarehouseId?,scopeOwnerId?,ruleCode?}` | `{strategyCode,actionCode,affectedRules}` |
| 当前生效规则 | GET | `/strategy/effective` | `?strategyCode=&warehouseId=&ownerId=&carrier=` | `{strategyCode,ruleCode,ruleName,actionCode,actionJson,priority,source}` |
| 候选库存顺序 | POST | `/strategy/candidates` | `{strategyCode?,warehouseId,ownerId,skuId,actionCode?,carrier?}` | `{strategyCode,actionCode,ruleCode,candidates,total}` |
| 策略驱动分配 | POST | `/strategy/allocate` | `{requestId,strategyCode?,warehouseId,ownerId,skuId,orderNo,orderId?,itemId?,qty,actionCode?,carrier?}` | `{strategyCode,actionCode,ruleCode,orderNo,allocatedQty,slices,decisionId}` |
| 拣货与路径建议 | POST | `/pick/advise` | `{requestId,warehouseId,ownerId,skuId,orderNo,actionCode?,carrier?}` | `{adviceNo,orderNo,pickAction,pathAction,picks,suggestedPath,distanceM,status,decisionId}` |
| 人工覆盖路径 | POST | `/pick/path/override` | `{requestId,adviceNo,overridePath,overrideReason}` | `{adviceNo,status,overridePath,overrideReason}` |
| 波次计划 | POST | `/wave/plan` | `{warehouseId?,ownerId?,orderNos?,carrier?,actionCode?}` | `{strategyCode,actionCode,ruleCode,waves,decisionId}` |
| 订单合并计划 | POST | `/order/merge/plan` | `{warehouseId?,ownerId?,orderNos?,carrier?,actionCode?}` | `{strategyCode,actionCode,ruleCode,groups,decisionId}` |
| 订单拆分 | POST | `/order/split` | `{requestId,sourceOrderNo,splitMode?}` | `{splitNo,sourceOrderNo,splitMode,ruleCode,children,decisionId}` |
| 拆单记录分页 | POST | `/order/split/page` | `{pageNum,pageSize,splitNo?,sourceOrderNo?,splitMode?,warehouseId?,ownerId?}` | `{records,total}` |
| 承运商选择 | POST | `/carrier/select` | `{warehouseId?,ownerId?,qty?,orderNo?,carrier?,actionCode?}` | `{carrierCode,carrierName,serviceLevel,estimatedCost,candidates,decisionId}` |
| 库位分配 | POST | `/location/assign` | `{warehouseId,ownerId?,tempZone,abcZone?,orderNo?,actionCode?}` | `{locationId,locationCode,tempZone,abcZone,candidateCount,decisionId}` |
| 补货任务生成 | POST | `/replenish/plan` | `{requestId,warehouseId,ownerId,skuId,fromLocationId,toLocationId,currentQty,batchNo?,actionCode?}` | `{id,taskNo,planQty,threshold,status,autoExecute,decisionId}` |
| 优先级建议 | POST | `/priority/plan` | `{warehouseId?,ownerId?,orderNo?,amount?,daysOld?,actionCode?}` | `{suggestedPriority,reason,overrideManual,decisionId}` |
| 决策留痕分页 | POST | `/decision/page` | `{pageNum,pageSize,strategyCode?,bizType?,bizNo?,requestId?,warehouseId?,ownerId?}` | `{records,total}`（只追加表，不带 deleted） |
| 决策快照 | GET | `/decision/detail` | `?id=` | 单行决策日志 |
| 阶梯区间分页 | POST | `/billing/tier/page` | `{pageNum,pageSize,ruleId?,feeType?,ownerId?}` | `{records,total}` |
| 阶梯区间保存 | POST | `/billing/tier/save` | `{requestId,id?,ruleId,ownerId?,feeType,minQty,maxQty?,unitPrice,calcMode?,enabled?,remark?}` | `{id,ruleId,minQty,maxQty,unitPrice}` |
| 阶梯试算 | POST | `/billing/tier/calc` | `{ruleId?,qty,calcMode?,orderNo?,warehouseId?,ownerId?}` | `{ruleId,qty,amount,unitPrice,segments,actionCode,decisionId}` |

## 6. 设计决策（含 S4 效果图）

- **S4 效果图**：`docs/design/ui/WMS-V6.0-规则引擎与策略可配置.html`。**设计决策：S4 降级不加载设计技能**，沿用项目既有主题 token（`--app-primary:#e1251b`、`--bg:#f5f7fb`、`--line:#edf0f6`、`Microsoft YaHei` + Element UI 组件体系）与 V5.2~V5.4 后台骨架，页面为「策略配置 / 决策留痕 / 阶梯计费」三页，突出「同一份脚本 FIFO/FEFO 双策略对照」的可核对表格；不引入与新主题冲突的色值。
- **为什么 `V60ApiPerms` 放在 `wms-inventory`**：硬约束禁止修改 `wms-common`，而 `PermissionChecker` 通过 `List<ApiPermContributor>` 收集所有 `@Component` 实现；同模块内 `V32OpsApiPerms` 已是先例，故放在 `wms-inventory/.../common/auth/V60ApiPerms.java`，同样 fail-closed 且零共享文件改动。
- **为什么策略切换不改 `InventoryAllocationService`**：历史 5037+ 断言依赖既有 FEFO SQL；V6.0 通过新 Service 按规则行排序候选库存、复用 `InventoryCoreService.tryAllocate`，既满足「切换零 DDL / 双策略 e2e」，又保证历史链路零回归。主 agent 如需把 V6.0 策略接入既有分配链路，挂接点见交付报告。
- **为什么 `wms_billing_tier` 通过 `rule_id` 关联**：V4.0 `wms_billing_rule` 已有 `(owner_id, fee_type)` 唯一键与单价列；用 `rule_id` 挂区间行，既「与计费规则表共用」，又不改既有表，新增档位零 DDL。

## 7. 验证记录（S8 主 agent 串行实测回填）

- **S2 迁移幂等**：`docs/sql/V6.0__strategy_engine.sql` 修复 `wms_billing_tier.calc_mode VARCHAR(24)` 后执行成功；重跑 0 迁移；主库 131 表、库存库 16 表、`schema_version` 18。
- **S6 后端编译与健康**：全模块 `mvn clean package -DskipTests` **BUILD SUCCESS**；网关与 6 个业务服务正常监听。
- **S8 接口层**：`node scripts/e2e-v60-strategy.mjs` → **328/328 断言通过**（同一脚本跑 FIFO/FEFO 双策略、切换零 DDL、12 条策略列转行、决策留痕与阶梯计费）。
- **S8 UI 层**：`TOKEN=... node scripts/e2e-v60-strategy-ui.mjs` → **43/43 断言通过**（策略切换与分配、拣货与路径覆盖、波次/合并/拆单/承运商/库位/补货/优先级、决策详情、阶梯试算 ¥14.00）；`ui-check-pages.mjs` 40 页含 V6.0 三页 console 零 error。
- **实测修复**：`V60StrategyService.idempotent()` 回放补 `replayed=true`、决策详情等方法统一驼峰 `rows().get(0)`；前端 `billing.vue` 默认试算规则优先命中带阶梯区间的 V6.0 规则（601001）；`menu-groups.js` V5.5 分组 key 改 `v55-integration` 消除 `/_group/integration` Vue 重复键告警。

## 8. 修订记录

| 日期 | 版本 | 变更点 |
|---|---|---|
| 2027-01-01 | v1.0 | 初稿：S1 需求（门槛如实记录为示范口径）、S2 6 表迁移、S3 12 条功能设计、S4 效果图决策、S5 23 端点契约、S6 后端与前端实现 |
