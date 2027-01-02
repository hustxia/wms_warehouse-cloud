# WMS-V7.0 经营分析与开放平台治理 需求

> 版本：v1.0　日期：2027-01-02　范围：V7.0 经营指标口径统一与开放平台治理（12 条功能点，21 个端点，3 个权限族）
> 工作树：`D:/workspace/wms-v70`，分支 `feat/v7.0-analytics-openapi`（基于 main `cec2fc2`）；只新建版本专属文件，共享文件追加项写入 `docs/evidence/v7.0/DELIVERY.md` 由主 agent 串行接入。

## 1. 背景与要解决的断点

- **报表口径分裂**：V3.2 的 7 张报表各自读取单据表与库存表，吞吐、库龄、周转率、呆滞料、人效、拣货效率、货主账单汇总没有统一指标字典与按日快照，无法复核与横向对比；
- **开放平台治理缺口**：V3.3/V4.0 已具备 `wms_open_app`、`wms_api_app`、`wms_api_call_log` 与每分钟限流列，但缺少密钥轮换与宽限期、按 appId/端点的限流策略可视化与热更新、SLA 达成率统计与开发者应用健康分。

目标：补齐统一指标口径 + 快照 + 多维看板 + 报表订阅 + 开放平台密钥/限流/SLA/健康分治理，**全部只读统计 + 幂等配置动作，本版不写库存数量**，指标计算只读 `wms_inventory.wms_inventory_txn` 与 `wms_inventory.wms_inventory` 在库快照，不与单据表分裂。

## 2. 功能点（12 条，全部有端点、菜单入口、e2e 断言）

| 编号 | 功能 | 一句话说明 | 端点（前缀 `/wms_inventory/v70`） |
|---|---|---|---|
| F-01 | 元数据 + fail-closed 权限三族 + 范围守卫 | `V70ApiPerms` 覆盖全部 21 端点；`OwnerScopeGuard`/`WarehouseScopeGuard` 全端点接入；`sys_menu` 701101~701103 授 role 2/3/4 | `GET /meta`、`POST /guard/verify` |
| F-02 | 统一指标字典 | 7 项指标唯一口径真源，只取自库存流水与在库快照 | `POST /metric/dict` |
| F-03 | 指标快照生成与查询 | 按日/仓库/货主/指标码查询，同键幂等重算 | `POST /snapshot/generate`、`POST /snapshot/page` |
| F-04 | 多维经营看板 | 与快照同口径汇总（SUM/AVG），含仓库、货主、趋势维度 | `POST /dashboard` |
| F-05 | 报表订阅与导出任务 | 记录任务状态，模拟异步生成 CSV，不写库存 | `POST /subscription/page`、`POST /subscription/save`、`POST /subscription/run` |
| F-06 | 开放 API 密钥轮换 | 旧密钥宽限期、历史只追加、掩码展示不回显明文 | `POST /open/key/rotate`、`POST /open/key/history` |
| F-07 | 限流策略配置 | 按 appId/端点列转行热更新，零 DDL，生效策略解析 | `POST /open/rate/page`、`/save`、`/toggle`、`/effective` |
| F-08 | 调用统计与 SLA 达成率 | 总调用/成功/失败/平均耗时/P95/SLA 率与目标达成判定 | `POST /open/sla/page`、`POST /open/sla/calc` |
| F-09 | 应用健康分与启用/停用 | 0~100 健康分与中文等级，启用(1)/停用(0)状态机集中管理并同步 `wms_api_app` | `POST /open/app/health`、`POST /open/app/toggle` |
| F-10 | 订阅与限流状态机 | 条件 UPDATE 影响行数=1：`ENABLED⇄PAUSED`、`ENABLED→RUNNING→DONE`、`enabled 1⇄0` | `/subscription/run`、`/subscription/toggle`、`/open/rate/toggle` |
| F-11 | 只读 CSV 导出 | 5 类只读导出（UTF-8 BOM），受范围守卫收窄，不碰库存 | `GET /export/csv` |
| F-12 | 越权守卫与清理复核 | 查询越权 403、写越权 40001；夹具 `V70-%` 自建自清 | `POST /guard/verify` + 全端点守卫 |

## 3. 统一指标字典（口径唯一真源）

数据源严格限定 `wms_inventory.wms_inventory_txn`（`deleted=0`，当日 `created_at`）与 `wms_inventory.wms_inventory`（`deleted=0`，`qty_on_hand>0` 在库快照）；入库流水类型 `PUTAWAY/RECEIVE/INBOUND/RETURN_IN/INBOUND_INCREASE` 且 `qty_change>0`，出库流水类型 `PICK/SHIP/OUTBOUND/SCRAP_OUT/EXCHANGE_OUT/OUTBOUND_PICK` 且 `qty_change<0`，拣货流水 `PICK/OUTBOUND_PICK`。

| 指标码 | 中文名 | 单位 | 口径公式 | 看板汇总 |
|---|---|---|---|---|
| `THROUGHPUT` | 吞吐件数 | 件 | 入库正向流水量 + 出库负向流水量 | SUM |
| `INVENTORY_AGE` | 平均库龄 | 天 | `AVG(DATEDIFF(stat_date, COALESCE(production_date, DATE(create_time))))` | AVG |
| `TURNOVER_RATE` | 库存周转率 | 次 | 当日出库流水量 / 在库 `SUM(qty_on_hand)`（分母 0 记 0） | AVG |
| `SLOW_MOVING` | 呆滞料数量 | 件 | 库龄 ≥ 90 天的在库 `SUM(qty_on_hand)` | SUM |
| `LABOR_EFFICIENCY` | 人效 | 件/人·日 | 当日吞吐件数 / `COUNT(DISTINCT operator_id)`（无人记 0） | AVG |
| `PICK_EFFICIENCY` | 拣货效率 | 件/单 | 拣货流水件数 / 拣货流水笔数（无流水记 0） | AVG |
| `OWNER_BILLING_SUMMARY` | 货主账单汇总 | 元 | 在库 `SUM(qty_on_hand) × 0.10 元/件·天`（日仓储费口径） | SUM |

## 4. 主库表与权限

| 表（主库 `wms_warehouse`） | 关键列 | 特性 |
|---|---|---|
| `wms_metric_snapshot` | `stat_date/warehouse_id/owner_id/metric_code/metric_value/unit/source_formula/generated_at` | 唯一键 `(stat_date,warehouse_id,owner_id,metric_code)`，同键幂等重算 |
| `wms_analytics_subscription` | `report_code/scope/granularity/receiver/format/status/last_run_at/request_id` | 状态机 `ENABLED⇄PAUSED`、`ENABLED→RUNNING→DONE` |
| `wms_open_key_history` | `app_id/old_key_mask/new_key_mask/effective_from/grace_until/reason/created_by` | **只追加，无 deleted 列，无改删端点，查询不拼 `deleted = 0`** |
| `wms_open_rate_policy` | `app_id/api_pattern/max_qps/window_sec/burst/enabled/priority/updated_at` | 列转行热更新，零 DDL |
| `wms_open_sla_stat` | `app_id/stat_date/total_calls/success_calls/fail_calls/avg_ms/p95_ms/sla_rate` | 只读统计与 SLA 达成率 |

权限点：`wms:v7:analytics`、`wms:v7:subscription`、`wms:v7:openapi`（`V70ApiPerms` fail-closed）；菜单 `sys_menu` 701101~701103 授 role 2/3/4。

## 5. 边界与异常

| 边界 | 口径 |
|---|---|
| 库存 | **本版不写库存数量**，禁止直接 `UPDATE qty_*`；指标只读 `wms_inventory.wms_inventory` / `wms_inventory_txn` |
| 幂等 | 所有写端点 `requestId` + `WmsIdempotentService.beginOrReplay/finish`；先判回放再做状态/范围校验，失败手工删 `wms_request_log` 占位再抛；重放带 `replayed: true` |
| 数据源 | `V70AnalyticsService` 不加 `@DS`、不加 `@Transactional`（外层事务钉住主库连接） |
| 序列化 | `rows()/one()` 统一 `camel()`；`id` 与 `*Id` 一律 `String.valueOf`；`BigDecimal` 输出 `stripTrailingZeros().toPlainString()`；业务错误 HTTP 200 + body.code；`@RequestParam`/`@PathVariable` 显式写名字 |
| 只读历史 | `wms_open_key_history` 无 `deleted` 列、只追加、掩码展示不回显明文 |
| 明确不做 | 实时流式指标计算、真实异步消息队列、密钥明文回显或找回、自动执行补货/改库存、跨版本共享文件改动 |

## 6. 验收标准

- [ ] `docs/sql/V7.0__analytics_openapi.sql` 幂等重跑 0 变更，主库新增 5 表 + 中文种子 + 菜单 701101~701103 授 role 2/3/4 + `schema_version` 记账
- [ ] 21 个端点、12 条功能点均有页面入口与 e2e 断言；`e2e-v70-analytics.mjs` ≥ 120 断言、`e2e-v70-analytics-ui.mjs` ≥ 30 断言
- [ ] 7 项指标与快照、看板、CSV 导出严格同口径；全部库存相关端点只读，`reconcile.mjs` 0 差异
- [ ] `V70ApiPerms` fail-closed 全覆盖；查询越权 403、写越权 40001；夹具 `V70-%` 自建自清
- [ ] 前端三页 + `api/wms_v70.js` 编译通过，A4 打印兼容，主题 token 与 v60 一致；UI 巡检 console 0 error
