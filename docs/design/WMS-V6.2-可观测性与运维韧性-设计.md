# WMS-V6.2 可观测性与运维韧性 设计

> 版本：v1.0　日期：2027-01-02　需求见 `docs/requirements/WMS-V6.2-可观测性与运维韧性-需求.md`，计划见 `docs/plans/WMS-V6.2-可观测性与运维韧性-实现计划.md`

## 1. 口径假设与边界

- **只新建版本专属文件**：独占工作树 `D:/workspace/wms-v62`、分支 `feat/v6.2-observability`；`V62ApiPerms` 放在 `wms-inventory/.../common/auth/`，不改 `wms-common`；共享文件追加条目写进 `docs/evidence/v6.2/DELIVERY.md`。
- **不写库存数量**：本版全部为只读查询或幂等台账/状态写，零处直接 UPDATE `wms_inventory.qty_*`；死信重放只把 `wms_dead_letter.status OPEN→REPLAYED` 并追加 `wms_dlq_replay` 留痕，实际补偿由既有 `InventoryCoreService` / MQ 补偿链路执行。
- **数据源与事务**：4 张新表全在主库 `wms_warehouse`；`V62ObservabilityService` **不加 `@DS`、不加 `@Transactional`**，外层事务钉住主库连接。
- **只追加表**：`wms_dlq_replay` 无 `deleted` 列、无改删端点，查询不拼 `deleted = 0`；`wms_exception_log` 处置留痕同样只 INSERT。
- **明确不做**：外部 APM / Prometheus 接入、自动执行死信补偿、自动解除静默、改库存数量、写独立文件导出。

## 2. 模块与路由归属

| 归属 | 内容 | 路径前缀 | 权限点 |
|---|---|---|---|
| `wms-inventory`（8145） | `V62ObservabilityService` + `V62Controller`（28 端点） | `/wms_inventory/v62/**` | `wms:v6:trace` / `wms:v6:dlq` / `wms:v6:alert` |
| `wms-inventory`（8145） | `V62ApiPerms`（`com.wms_warehouse.common.auth`，fail-closed） | — | — |
| `wms-gateway`（8100） | 复用 `/wms_inventory/**` 路由与 `GatewayTraceFilter`，无新增路由 | — | — |
| `wms-web` | `api/wms_v62.js` + `views/v62/{trace,dlq,alert}.vue` | `/v62/*`（路由与菜单交主 agent 追加） | — |

## 3. 表结构（主库 `wms_warehouse`）

迁移脚本 `docs/sql/V6.2__observability.sql`（幂等，utf8mb4，4 表 + 中文种子 + `sys_dict_data` 阈值种子 + `sys_menu` 621101~621103 授 role 2/3/4 + `schema_version` 记账）。

| 表 | 关键列 | 特性 |
|---|---|---|
| `wms_trace_span` | `trace_id/span_id/parent_span_id/service/method/path/http_status/duration_ms/error_msg/start_time/warehouse_id/owner_id/request_id` | 唯一键 `(trace_id, span_id)`；BFS 链路树还原，孤儿与环安全 |
| `wms_slow_sql_log` | `sql_hash/sql_text/params_summary/duration_ms/rows_examined/service/threshold_ms/recorded_at/warehouse_id/owner_id/request_id` | 阈值配置在 `sys_dict_data`（`wms_v62_slow_sql_threshold`，默认 500ms），登记时低于阈值拒绝；按 `sql_hash` 聚合 TopN |
| `wms_dlq_replay` | `message_id/topic/original_payload/replay_reason/status/replay_by/replayed_at/request_id/result_msg` | **只追加，无 deleted**，唯一键 `request_id` |
| `wms_alert_silence` | `alert_code/scope_warehouse_id/scope_owner_id/silence_from/silence_to/reason/created_by/status` | `ACTIVE/CANCELLED`；撤销条件 UPDATE 影响行数=1；无 `deleted` 列 |

复用既有表：`wms_dead_letter`（DLQ 台账）、`wms_mq_dead_letter`（MQ 死信积压）、`wms_alert_event` + `wms_alert_rule`（告警状态机与仓库范围）、`wms_escalation_log`（升级只追加留痕）、`wms_exception_order` + `wms_exception_log`（`OPS_INCIDENT` 运维工单与只追加处置留痕）、`sys_dict_type`/`sys_dict_data`（慢 SQL 阈值配置）。

## 4. 功能设计表

| 编号 | 功能点 | 页面/位置 | 字段与操作 | 状态流转 | 验收标准 |
|---|---|---|---|---|---|
| F-01 | 元数据与守卫 | trace.vue 头部 | `GET /meta`；`V62ApiPerms` 三族 + 双范围守卫 | — | 28 端点 fail-closed 全覆盖；查询越权 403、写越权 40001 |
| F-02 | 链路 span 与树 | trace.vue·链路跨度 | `trace/span/{save,page,detail}`、`trace/tree` | 只追加登记 | 按 traceId/service/path 检索，三层树还原，环安全 |
| F-03 | 慢 SQL | trace.vue·慢SQL/阈值 | `slow-sql/{threshold,threshold/save,record,page,top}` | 阈值配置 | 低于阈值拒绝 40000；TopN 输出 count/avg/P95/扫描行 |
| F-04 | 死信重放 | dlq.vue·死信/重放审计 | `dlq/{page,replay,replay/page,replay/detail}` | `OPEN→REPLAYED` 条件 UPDATE=1 | 幂等回放带 `replayed:true`；追加 `wms_dlq_replay`；不动库存 |
| F-05 | 告警静默 | alert.vue·静默窗口 | `silence/{create,revoke,page,effective}` | `ACTIVE→CANCELLED` 条件 UPDATE=1 | 时间窗 + alertCode/仓库/货主匹配生效判定 |
| F-06 | 告警状态机 | alert.vue·告警事件 | `alert/{page,detail,action}` | `OPEN→ACK→ESCALATED→CLOSED`；`ACK/ESCALATED→CLOSED`；`ESCALATED→ACK` | 非法跃迁 40000；条件 UPDATE=1；升级追加 `wms_escalation_log` |
| F-07 | 健康快照 | trace.vue·阈值与健康 | `health/snapshot` | 只读 0~100 健康分 | HEALTHY/WARN/DEGRADED；DB 连通性与积压只读聚合 |
| F-08 | 运维工单与留痕 | dlq.vue·工单 | `ticket/{create,page,log,log/page}` | 工单 OPEN；留痕只追加 | `wms_exception_log` 仅 INSERT，无改删端点 |
| F-09 | 运维看板 | alert.vue·看板 | `dashboard/overview` | 只读聚合 | P95、错误率、慢SQL TopN、死信积压、告警分类齐全 |
| F-10 | 只读 CSV 导出 | 三页导出按钮 | `export/csv`（8 种 kind） | 只读，零写库 | 返回 UTF-8 BOM CSV 文本 + 行数 |
| F-11 | 越权与清理复核 | 全端点 | 双范围守卫 + e2e 夹具自建自清 | — | `V62-` 前缀 cleanup 归零 |

## 5. 接口契约（统一前缀 `/wms_inventory/v62`，共 28 个端点）

统一响应 `{code,msg,data}`，错误 HTTP 200 + body.code；写端点 `requestId` 幂等（先判回放再做状态/范围校验，失败清占位再抛，重放 `replayed: true`）；`id` 与 `*Id` 全字符串序列化；`@RequestParam` 显式写名字。

| 接口 | 方法 | 路径 | 关键请求 | 权限点 |
|---|---|---|---|---|
| 元数据 | GET | `/meta` | — | `wms:v6:trace` |
| 跨度登记 | POST | `/trace/span/save` | `requestId,traceId,spanId,parentSpanId?,service,method,path,httpStatus?,durationMs,errorMsg?,warehouseId?,ownerId?,startTime?` | `wms:v6:trace` |
| 跨度分页 | POST | `/trace/span/page` | `traceId?,service?,path?,method?,httpStatus?,errorOnly?,warehouseId?,ownerId?,pageNum,pageSize` | `wms:v6:trace` |
| 链路树 | GET | `/trace/tree` | `?traceId=&warehouseId=&ownerId=` | `wms:v6:trace` |
| 跨度详情 | GET | `/trace/span/detail` | `?id=` | `wms:v6:trace` |
| 慢SQL阈值 | GET | `/slow-sql/threshold` | `?service=&warehouseId=&ownerId=` | `wms:v6:trace` |
| 阈值保存 | POST | `/slow-sql/threshold/save` | `requestId,thresholdMs,service?` | `wms:v6:trace` |
| 慢SQL登记 | POST | `/slow-sql/record` | `requestId,sqlHash,sqlText,paramsSummary?,durationMs,rowsExamined?,service?,warehouseId?,ownerId?` | `wms:v6:trace` |
| 慢SQL分页 | POST | `/slow-sql/page` | `sqlHash?,service?,minDurationMs?,warehouseId?,ownerId?` | `wms:v6:trace` |
| 慢SQL TopN | POST | `/slow-sql/top` | `topN?,service?,warehouseId?,ownerId?` | `wms:v6:trace` |
| 死信分页 | POST | `/dlq/page` | `status?,source?,messageNo?,bizKey?,ownerId?` | `wms:v6:dlq` |
| 死信重放 | POST | `/dlq/replay` | `requestId,messageId,replayReason,topic?,warehouseId?,ownerId?` | `wms:v6:dlq` |
| 重放分页 | POST | `/dlq/replay/page` | `messageId?,status?,replayBy?,warehouseId?,ownerId?` | `wms:v6:dlq` |
| 重放详情 | GET | `/dlq/replay/detail` | `?id=` | `wms:v6:dlq` |
| 告警分页 | POST | `/alert/page` | `status?,level?,ruleType?,eventNo?,warehouseId?,ownerId?` | `wms:v6:alert` |
| 告警详情 | GET | `/alert/detail` | `?id=` | `wms:v6:alert` |
| 告警处置 | POST | `/alert/action` | `requestId,alertId,action(ACK/ESCALATE/CLOSE),reason?` | `wms:v6:alert` |
| 静默创建 | POST | `/silence/create` | `requestId,alertCode?,scopeWarehouseId?,scopeOwnerId?,silenceFrom,silenceTo,reason` | `wms:v6:alert` |
| 静默撤销 | POST | `/silence/revoke` | `requestId,id` | `wms:v6:alert` |
| 静默分页 | POST | `/silence/page` | `status?,alertCode?,activeOnly?,scopeWarehouseId?,scopeOwnerId?` | `wms:v6:alert` |
| 生效判定 | POST | `/silence/effective` | `alertCode?,warehouseId?,ownerId?,atTime?` | `wms:v6:alert` |
| 健康快照 | POST | `/health/snapshot` | `service?,warehouseId?,ownerId?` | `wms:v6:alert` |
| 工单创建 | POST | `/ticket/create` | `requestId,title,content?,priority?,warehouseId?,ownerId?,refOrderNo?` | `wms:v6:dlq` |
| 工单分页 | POST | `/ticket/page` | `status?,title?,warehouseId?` | `wms:v6:dlq` |
| 追加留痕 | POST | `/ticket/log` | `requestId,ticketId,action?,comment,toStatus?` | `wms:v6:dlq` |
| 留痕分页 | POST | `/ticket/log/page` | `ticketId?,action?` | `wms:v6:dlq` |
| 运维看板 | POST | `/dashboard/overview` | `topN?,warehouseId?,ownerId?` | `wms:v6:alert` |
| CSV 导出 | POST | `/export/csv` | `kind(TRACE/SLOW_SQL/DLQ/REPLAY/ALERT/SILENCE/TICKET/TICKET_LOG),limit?,warehouseId?,ownerId?` | `wms:v6:trace` |

## 6. 设计决策

- **S4 效果图降级不加载设计技能**：沿用项目主题 token（`--app-primary:#e1251b`、`--bg:#f5f7fb`、`--line:#edf0f6`、`Microsoft YaHei` + Element UI 组件体系）与 v60 骨架，`docs/design/ui/WMS-V6.2-可观测性与运维韧性.html` 可浏览器直开。
- **为什么 `V62ApiPerms` 放在 wms-inventory**：禁止改 `wms-common`，而 `PermissionChecker` 通过 `List<ApiPermContributor>` 自动收集 `@Component`；`V60ApiPerms` 是同口径先例。
- **为什么阈值配置存 `sys_dict_data`**：硬约束只新建 4 张主库表；复用已有字典表存 `wms_v62_slow_sql_threshold`，默认 500ms，避免第 5 张表且支持按服务粒度配置。
- **为什么工单复用 `wms_exception_order` + `wms_exception_log`**：`exception_type='OPS_INCIDENT'` 与既有异常单据同源，处置留痕只 INSERT，无新增表、无改删端点。
- **为什么重放只追加 `wms_dlq_replay`**：申请与结果都落在唯一 `request_id` 的审计行，`wms_dead_letter` 只做一次条件状态跃迁，任何后续补偿仍走既有 MQ 链路，库存数量零变更。

## 7. 验证记录（S8 主 agent 串行实测回填）

- S2 迁移与 S6 编译、S8 接口层 / UI 层实测结果由主 agent 串行执行后回填。

## 8. 修订记录

| 日期 | 版本 | 变更点 |
|---|---|---|
| 2027-01-02 | v1.0 | 初稿：4 表 + 11 功能点 + 28 端点契约 + 三页效果图决策 |
