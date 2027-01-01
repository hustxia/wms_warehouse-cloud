# WMS-V6.0 规则引擎与策略可配置 实现计划

> 版本：v1.0　日期：2027-01-01　需求见 `docs/requirements/WMS-V6.0-规则引擎与策略可配置-需求.md`

## 1. 全局约束

1. **只新建版本专属文件**：本工作树 `D:/workspace/wms-v60`、分支 `feat/v6.0-strategy-engine` 内独立开发；禁止修改 `README.md`、`docs/CHANGELOG.md`、`docs/VERIFICATION.md`、排期/清单文档、`scripts/verify.sh`、`scripts/cloud-up.sh`、`scripts/db-migrate.sh`、`wms-web/src/router/menu-groups.js`、`wms-web/src/router/index.js`、`wms-common/`、其他版本 SQL、既有 `InventoryAllocationService` / `WmsInventoryMapper`。需追加到共享文件的条目写进交付报告，由主 agent 串行接入。
2. **数据源与事务**：新增 6 张表全在主库 `wms_warehouse`；`V60StrategyService` **不加 `@DS`、不加 `@Transactional`**（外层包事务会把连接钉在主库，库存写入靠 `@DS("inv")` 的 `InventoryCoreService` 独立事务，见速查 #27）。读库存显式 `wms_inventory.wms_inventory` schema。
3. **库存唯一入口**：只有 `POST /strategy/allocate` 产生库存占用，一律经 `InventoryCoreService.tryAllocate`，必写 `wms_inventory_txn`（`qty_change=0`，占用量入 `remark`）+ `wms_allocation` 明细；其余 11 条策略只给建议/记录/任务，不写库存数量。
4. **不破坏既有 FEFO 语义**：不改 `InventoryAllocationService` / `WmsInventoryMapper.selectAvailableForFefo`；V6.0 的 FIFO/FEFO 切换由 `V60StrategyService` 读策略表后独立排序，默认 FEFO 排序键与既有 SQL 完全一致。
5. **幂等**：所有写端点 `requestId` + `WmsIdempotentService.beginOrReplay/finish`；先判回放再做状态/范围/数量校验，失败手工删 `wms_request_log` 占位再抛；重放带 `replayed: true`。
6. **状态机与条件 UPDATE**：`wms_pick_path_advice.status` 跃迁 `SUGGESTED → ACCEPTED/OVERRIDDEN`，条件 UPDATE 影响行数=1；策略规则最后一条启用规则禁止停用。
7. **权限**：`V60ApiPerms`（放在 `wms-inventory/.../common/auth/`，实现 `ApiPermContributor` 且 `@Component`，fail-closed）映射 `/wms_inventory/v60/**` 23 个端点到 `wms:v6:strategy` / `wms:v6:decision` / `wms:v6:billing`；`sys_menu` 501101~501103 授 role 2/3/4。
8. **范围守卫**：`OwnerScopeGuard` + `WarehouseScopeGuard` 全端点接入，查询越权 403、写越权 40001。
9. **序列化**：`rows()/one()` 统一 `camel()`，`id` 与 `*Id` 一律 `String.valueOf`；`BigDecimal` 输出 `stripTrailingZeros().toPlainString()`；业务错误 HTTP 200 + body.code；`@RequestParam`/`@PathVariable` 显式写名字。
10. **只追加表**：`wms_strategy_decision_log` 无 `deleted` 列、无改删端点，查询不拼 `deleted = 0`（坑库 #34）。
11. **前端**：`wms-web/src/api/wms_v60.js`（API + 枚举唯一真源，统一 `Promise.resolve(...).then(r => r.data || r)`）+ `views/v60/{strategy,decision,billing}.vue`；状态中文穷举；路由与菜单条目交主 agent 串行加到共享文件。
12. **验证边界**：本工作树只跑 `mvn -pl wms-inventory -am compile -DskipTests`；严禁执行 DDL/DML、启停服务、跑 e2e/UI 自动化。

## 2. 任务切分

| 任务 | 内容 | 依赖 | 验收点 |
|---|---|---|---|
| T1 | S1 需求 + S2 幂等迁移 `docs/sql/V6.0__strategy_engine.sql`（6 表 + 中文种子 + 501101~501103） | — | 脚本幂等（`CREATE TABLE IF NOT EXISTS` / `INSERT IGNORE`），外键自洽 |
| T2 | `V60ApiPerms` fail-closed + `V60StrategyService` + `V60Controller`（23 端点） | T1 | `mvn -pl wms-inventory -am compile -DskipTests` 通过 |
| T3 | S4 效果图 `docs/design/ui/WMS-V6.0-规则引擎与策略可配置.html` + `docs/design/...-设计.md` | T1,T2 | 浏览器直开、沿用项目主题 token、四列设计表齐全 |
| T4 | 前端 `api/wms_v60.js` + `views/v60/{strategy,decision,billing}.vue` | T2 | 字段逐项对齐 DTO/VO、枚举穷举、`r.data \|\| r` |
| T5 | `scripts/e2e-v60-strategy.mjs`（同一脚本 FIFO/FEFO 各一次）+ `scripts/e2e-v60-strategy-ui.mjs` | T2,T4 | 脚本编写完成（不执行，交主 agent 串行验证） |
| T6 | 分文件 `git add` 并提交到 `feat/v6.0-strategy-engine`，工作区干净 + 交付报告 | T5 | `git status` clean，列出共享文件追加条目与挂接点 |

## 3. 表结构清单（主库 `wms_warehouse`）

| 表 | 用途 | 关键字段 | 特殊 |
|---|---|---|---|
| `wms_strategy_def` | 策略目录 | `strategy_code/strategy_name/strategy_group/requirement_codes/default_action/enabled` | 11 行中文种子覆盖 12 条 |
| `wms_strategy_rule` | 策略规则（列转行） | `strategy_code/scope_warehouse_id/scope_owner_id/rule_code/priority/match_json/action_code/action_json/enabled` | 策略切换零 DDL |
| `wms_strategy_decision_log` | 决策留痕 | `strategy_code/rule_code/action_code/biz_type/biz_no/request_id/input_json/result_json/reason` | **只追加，无 deleted** |
| `wms_order_split_record` | 拆单单据层记录 | `split_no/source_order_no/split_mode/rule_code/child_order_no/child_qty/carrier/reason` | M10-12 / M4-8 |
| `wms_pick_path_advice` | 拣货路径建议与覆盖 | `advice_no/order_no/suggested_path/distance_m/status/override_path/override_reason` | 覆盖必填原因 |
| `wms_billing_tier` | 阶梯计费区间行 | `rule_id/fee_type/min_qty/max_qty/unit_price/calc_mode` | `rule_id` 关联 `wms_billing_rule.id=601001` |

## 4. 状态机汇总

| 对象 | 状态跃迁 |
|---|---|
| `wms_strategy_rule.enabled` | `1 ⇄ 0`（每策略至少 1 条启用规则） |
| `wms_pick_path_advice.status` | `SUGGESTED → ACCEPTED / OVERRIDDEN`（条件 UPDATE 影响行数=1） |

## 5. 复核清单

- [ ] 零处直接 `UPDATE wms_inventory SET qty_*`，全走 `InventoryCoreService`
- [ ] 默认 FEFO 排序键与 `WmsInventoryMapper.selectAvailableForFefo` 一致，既有文件零改动
- [ ] 只追加表 `wms_strategy_decision_log` 查询 SQL 不带 `deleted = 0`
- [ ] `V60ApiPerms` 覆盖 `/wms_inventory/v60/**` 全部 23 个端点（fail-closed）
- [ ] 策略切换只更新规则行，e2e 双策略 FIFO/FEFO 由同一脚本执行，零 DDL
- [ ] 所有写端点 `requestId` 幂等先判回放再做状态校验
- [ ] 前端 API 统一 `Promise.resolve(...).then(r => r.data || r)`，字段与后端 VO 逐字段核对
- [ ] e2e 夹具自建自清，cleanup 按 `LIKE '${P}-%'` 前缀（坑库 #32）
