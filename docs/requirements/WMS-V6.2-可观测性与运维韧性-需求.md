# WMS-V6.2 可观测性与运维韧性 需求

> 版本：v1.0　日期：2027-01-02　分支：`feat/v6.2-observability`（基于 main `cec2fc2`）
> 主题：系统内可审计的观测与运维闭环。链路 `X-Trace-Id` 已在 V1.0~V6.0 贯通，本版补查询侧、慢 SQL 台账、死信人工重放、告警静默/状态机、健康分、运维工单与只读导出。
> 硬口径：**全部只读查询 + 幂等运维动作，不写库存数量**。

## 1. 背景与目标

到 V6.0 为止，网关 `GatewayTraceFilter`、`TraceIdFilter`、`TraceFeignInterceptor` 已让 `X-Trace-Id` 贯通各服务，`/actuator/wms-health` 与 `/internal/health` 提供单点探活，`wms_dead_letter`、`wms_alert_event`、`wms_exception_order` 已沉淀运维数据，但缺少统一的查询侧与处置闭环：

- 链路跨度没有落库表，无法按 `traceId` 还原父子调用树；
- 慢 SQL 没有阈值配置与 TopN 统计，无法定位高频/高耗时语句；
- 死信只有台账与底层 `markReplayed`，没有可审计的人工重放申请与动作留痕；
- 告警没有集中确认/升级/关闭状态机，也没有按仓库/货主/告警码的静默窗口；
- 健康快照、P95、错误率、积压与告警分类没有统一运维看板与只读 CSV 导出。

目标：新增 4 张主库表，复用既有 `wms_dead_letter`、`wms_alert_event`、`wms_exception_order`、`wms_exception_log`、`wms_escalation_log`、`sys_dict_data`、`wms_report_export_log`，提供 11 条功能点、28 个端点、3 个前端页面、3 个菜单（621101~621103）与 e2e 断言。

## 2. 功能点（F-01 ~ F-11）

| 编号 | 功能 | 一句话说明 | 主要端点 |
|---|---|---|---|
| F-01 | 元数据 + fail-closed 权限三族 + 范围守卫 | `V62ApiPerms` 覆盖 `/wms_inventory/v62/**`；`OwnerScopeGuard` + `WarehouseScopeGuard` 全端点接入，查询越权 403、写越权 40001 | `GET /meta` |
| F-02 | 链路 span 采集与链路树还原 | `wms_trace_span` 登记 span，按 traceId/service/path/状态检索，还原父子树（孤儿根与环安全） | `/trace/span/save`、`/trace/span/page`、`/trace/tree`、`/trace/span/detail` |
| F-03 | 慢 SQL 阈值配置、登记、检索与 TopN | 阈值存 `sys_dict_data`（默认 500ms），登记时低于阈值拒绝；按 `sql_hash` 聚合 TopN（次数/均值/最大/P95/扫描行） | `/slow-sql/threshold`、`/slow-sql/threshold/save`、`/slow-sql/record`、`/slow-sql/page`、`/slow-sql/top` |
| F-04 | 死信台账检索 + 幂等人工重放申请 | 检索 `wms_dead_letter`；申请时条件 UPDATE `OPEN→REPLAYED` 影响行数=1，只追加 `wms_dlq_replay` 审计行，**不改库存数量** | `/dlq/page`、`/dlq/replay`、`/dlq/replay/page`、`/dlq/replay/detail` |
| F-05 | 告警静默窗口创建/撤销与生效判定 | `wms_alert_silence` 支持 ACTIVE/CANCELLED 状态与时间窗、仓库/货主/告警码范围匹配 | `/silence/create`、`/silence/revoke`、`/silence/page`、`/silence/effective` |
| F-06 | 告警确认/升级/关闭状态机 | 集中管理 `wms_alert_event` 状态跃迁；非法跃迁 40000，条件 UPDATE 影响行数=1；升级追加 `wms_escalation_log` | `/alert/page`、`/alert/detail`、`/alert/action` |
| F-07 | 服务健康快照与健康分 | 只读聚合 span 错误率/耗时、死信积压、未闭环告警与 DB 连通性，输出 0~100 健康分与等级 | `/health/snapshot` |
| F-08 | 运维处置工单与只追加处置留痕 | 复用 `wms_exception_order`（`OPS_INCIDENT`）与 `wms_exception_log`，仅 INSERT 留痕、无改删端点 | `/ticket/create`、`/ticket/page`、`/ticket/log`、`/ticket/log/page` |
| F-09 | 运维看板 | P95 耗时、错误率、慢 SQL TopN、死信积压、告警按级别/状态分类、静默与工单统计 | `/dashboard/overview` |
| F-10 | 只读 CSV 导出 | 按 `kind` 导出 trace/slowSql/dlq/replay/alert/silence/ticket 的真实 CSV 文本，零写库 | `/export/csv` |
| F-11 | 越权守卫与清理复核 | 查询越权 403、写越权 40001；e2e 夹具 `V62-` 前缀自建自清、收尾复核归零 | 全端点 |

## 3. 新增主库表（主库 `wms_warehouse`，共 4 张）

| 表 | 关键列 | 特性 |
|---|---|---|
| `wms_trace_span` | `trace_id/span_id/parent_span_id/service/method/path/http_status/duration_ms/error_msg/start_time/warehouse_id/owner_id/request_id` | 唯一键 `(trace_id, span_id)`；只追加登记 |
| `wms_slow_sql_log` | `sql_hash/sql_text/params_summary/duration_ms/rows_examined/service/threshold_ms/recorded_at/warehouse_id/owner_id/request_id` | 阈值快照 + TopN 聚合键 `sql_hash` |
| `wms_dlq_replay` | `message_id/topic/original_payload/replay_reason/status/replay_by/replayed_at/request_id/result_msg` | **只追加**：无 `deleted` 列、无改删端点、查询不拼 `deleted = 0`；唯一键 `request_id` |
| `wms_alert_silence` | `alert_code/scope_warehouse_id/scope_owner_id/silence_from/silence_to/reason/created_by/status` | `ACTIVE/CANCELLED`，撤销条件 UPDATE 影响行数=1；无 `deleted` 列 |

## 4. 状态机与判据

| 对象 | 状态跃迁 | 约束 |
|---|---|---|
| `wms_alert_event.status` | `OPEN --ACK--> ACK --ESCALATE--> ESCALATED --CLOSE--> CLOSED`；`ACK --CLOSE--> CLOSED`；`ESCALATED --ACK--> ACK`（再确认） | 其余跃迁一律 40000；条件 UPDATE `WHERE id=? AND status=?` 影响行数=1 |
| `wms_dead_letter.status` | `OPEN --REPLAY--> REPLAYED` | 条件 UPDATE 影响行数=1；每次申请追加 `wms_dlq_replay` 审计行 |
| `wms_alert_silence.status` | `ACTIVE --REVOKE--> CANCELLED` | 条件 UPDATE 影响行数=1；生效判定要求 `NOW() BETWEEN silence_from AND silence_to` 且 alert_code/仓库/货主匹配 |

健康分公式（只读）：`100 - min(50, errorRate*100*0.5) - min(20, slowRate*100*0.2) - min(15, deadBacklog) - min(15, openAlerts)`，四舍五入取整并 clamp 到 `[0,100]`；`>=85 HEALTHY`、`>=60 WARN`、其余 `DEGRADED`。

## 5. 边界与不变量

| 边界 | 口径 |
|---|---|
| 库存数量 | **本版零处直接 UPDATE `wms_inventory.qty_*`**；不涉及库存占用/释放；补偿动作仅登记台账与结果，由既有 `InventoryCoreService` / MQ 补偿链路执行 |
| 幂等 | 所有写端点 `requestId` + `WmsIdempotentService.beginOrReplay/finish`；先判回放再做状态/范围校验；失败手工删 `wms_request_log` 占位再抛；重放带 `replayed: true` |
| 权限 | `V62ApiPerms` 放在 `wms-inventory/.../common/auth/`，实现 `ApiPermContributor` + `@Component`，fail-closed 覆盖 `/wms_inventory/v62/**` 全部 28 端点；三族 `wms:v6:trace` / `wms:v6:dlq` / `wms:v6:alert`；菜单 621101~621103 授 role 2/3/4 |
| 范围守卫 | `OwnerScopeGuard` + `WarehouseScopeGuard` 全端点接入，查询越权 403、写越权 40001 |
| 服务分层 | `V62ObservabilityService` **不加 `@DS`、不加 `@Transactional`**（外层事务钉住主库连接） |
| 序列化 | `rows()/one()` 统一 `camel()`，`id` 与 `*Id` 一律 `String.valueOf(...)`；`BigDecimal` 输出 `stripTrailingZeros().toPlainString()`；业务错误 HTTP 200 + body.code；`@RequestParam`/`@PathVariable` 显式写名字 |
| 只追加表 | `wms_dlq_replay` 无 `deleted` 列、无改删端点，查询 SQL 不拼 `deleted = 0`；处置留痕 `wms_exception_log` 同样只 INSERT |
| 前端 | `wms-web/src/api/wms_v62.js`（API + 枚举唯一真源，统一 `Promise.resolve(...).then(r => r.data || r)`）+ `views/v62/{trace,dlq,alert}.vue`；状态中文穷举；A4 打印兼容，沿用 `--app-primary:#e1251b` 与 v60 token |
| e2e | 夹具前缀 `V62-`，自建自清，cleanup 按 `LIKE '${P}-%'`；成功分支 `shutdown(0)`；UI 脚本自建 `UI_TOKEN` 不删调用方 `TOKEN` |

## 6. 验收标准

- [ ] 4 张主库表 + 中文种子 + 菜单 621101~621103 + `schema_version` 记账，SQL 幂等重跑 0 变更
- [ ] 28 个端点全部在 `V62ApiPerms` fail-closed 覆盖，11 条功能点均有端点、菜单入口与 e2e 断言
- [ ] e2e `scripts/e2e-v62-observability.mjs` ≥100 断言、`scripts/e2e-v62-observability-ui.mjs` ≥30 断言，脚本成功正常退出
- [ ] `mvn -pl wms-inventory -am compile -DskipTests` 0 error；零处直接写库存数量

## 7. 修订记录

| 日期 | 版本 | 变更点 |
|---|---|---|
| 2027-01-02 | v1.0 | 初稿：4 表 + 11 功能点 + 28 端点 + 硬不变量与验收口径 |
