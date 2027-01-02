# WMS-V6.2 可观测性与运维韧性 实现计划

> 版本：v1.0　日期：2027-01-02　需求见 `docs/requirements/WMS-V6.2-可观测性与运维韧性-需求.md`

## 1. 全局约束

1. **只新建版本专属文件**：独占工作树 `D:/workspace/wms-v62`、分支 `feat/v6.2-observability`（基于 main `cec2fc2`）；禁止修改 `README.md`、`README.en.md`、`docs/CHANGELOG.md`、`docs/VERIFICATION.md`、`docs/ARCHITECTURE.md`、排期/清单文档、`scripts/verify.sh`、`scripts/cloud-up.sh`、`scripts/db-migrate.sh`、`scripts/ui-check-pages.mjs`、`wms-web/src/router/menu-groups.js`、`wms-web/src/router/index.js`、`wms-common/`、其他版本 SQL、既有 Controller/Service/Mapper。共享文件追加条目写进 `docs/evidence/v6.2/DELIVERY.md`，由主 agent 串行接入。
2. **版本前缀**：`V62` / `v62` / 菜单 `621101~621103`，夹具前缀 `V62-`。
3. **数据源与事务**：4 张新表全在主库 `wms_warehouse`；`V62ObservabilityService` **不加 `@DS`、不加 `@Transactional`**（外层事务钉住主库连接）；如需读 `wms_inventory.wms_inventory` 显式 schema 前缀。
4. **库存硬不变量**：本版不写库存数量，任何运维动作都不直接 UPDATE `wms_inventory.qty_*`；重放/补偿只登记台账与结果，由既有 `InventoryCoreService` / MQ 补偿链路执行。
5. **幂等先于业务校验**：所有写端点 `requestId` + `WmsIdempotentService.beginOrReplay/finish`；先判回放再做状态/范围校验，失败手工删 `wms_request_log` 占位再抛；重放带 `replayed: true`。
6. **权限与范围**：`V62ApiPerms` 放在 `wms-inventory/.../common/auth/`，实现 `ApiPermContributor` + `@Component`，fail-closed 覆盖 `/wms_inventory/v62/**` 全部 28 端点；`OwnerScopeGuard` + `WarehouseScopeGuard` 全端点接入，查询越权 403、写越权 40001。
7. **序列化与错误**：`rows()/one()` 统一 `camel()`，`id` 与 `*Id` 一律 `String.valueOf(...)`；`BigDecimal` 输出 `stripTrailingZeros().toPlainString()`；业务错误 HTTP 200 + body.code；`@RequestParam`/`@PathVariable` 显式写名字。
8. **只追加表**：`wms_dlq_replay` 无 `deleted` 列、无改删端点，查询 SQL 不拼 `deleted = 0`；`wms_exception_log` 仅 INSERT。
9. **前端**：`wms-web/src/api/wms_v62.js`（API + 枚举唯一真源，统一 `Promise.resolve(...).then(r => r.data || r)`）+ `wms-web/src/views/v62/{trace,dlq,alert}.vue`；状态中文穷举；A4 打印兼容；样式与主题 token 与 v60 一致。
10. **验证边界**：只跑 `cd /d/workspace/wms-v62 && /d/tool/apache-maven-3.6.3/bin/mvn -pl wms-inventory -am compile -DskipTests`，必须 0 error；严禁执行 DDL/DML、启停服务、跑 e2e/UI 自动化（交主 agent 串行执行）。

## 2. 任务切分

| 任务 | 内容 | 依赖 | 验收点 |
|---|---|---|---|
| T1 | S1 需求 + S2 幂等迁移 `docs/sql/V6.2__observability.sql`（4 表 + 中文种子 + 621101~621103 + schema_version） | — | `CREATE TABLE IF NOT EXISTS` / `INSERT IGNORE` / 字典 `WHERE NOT EXISTS`，可重复跑 |
| T2 | `V62ApiPerms` fail-closed + `V62ObservabilityService` + `V62Controller`（28 端点） | T1 | `mvn -pl wms-inventory -am compile -DskipTests` 0 error |
| T3 | S4 效果图 `docs/design/ui/WMS-V6.2-可观测性与运维韧性.html` + `docs/design/WMS-V6.2-可观测性与运维韧性-设计.md` | T1,T2 | 沿用 v60 主题 token，三页与对接表齐全 |
| T4 | 前端 `api/wms_v62.js` + `views/v62/{trace,dlq,alert}.vue` | T2 | 字段逐项对齐 VO、枚举穷举、`r.data \|\| r`、A4 打印兼容 |
| T5 | `scripts/e2e-v62-observability.mjs`（≥100 断言）+ `scripts/e2e-v62-observability-ui.mjs`（≥30 断言） | T2,T4 | 自建自清、成功 `shutdown(0)`、UI_TOKEN 隔离（不执行） |
| T6 | 分文件 `git add` 并提交到 `feat/v6.2-observability` + `docs/evidence/v6.2/DELIVERY.md` | T5 | `git status` clean，列出共享文件挂接条目 |

## 3. 表结构清单（主库 `wms_warehouse`）

| 表 | 用途 | 关键字段 | 特殊 |
|---|---|---|---|
| `wms_trace_span` | 链路跨度登记 | `trace_id/span_id/parent_span_id/service/method/path/http_status/duration_ms/error_msg/start_time` | 唯一键 `(trace_id, span_id)`，链路树还原 |
| `wms_slow_sql_log` | 慢 SQL 登记与 TopN | `sql_hash/sql_text/params_summary/duration_ms/rows_examined/service/threshold_ms/recorded_at` | 阈值配置在 `sys_dict_data`（`wms_v62_slow_sql_threshold`） |
| `wms_dlq_replay` | 死信重放申请与结果 | `message_id/topic/original_payload/replay_reason/status/replay_by/replayed_at/request_id` | **只追加，无 deleted**，唯一键 `request_id` |
| `wms_alert_silence` | 告警静默窗口 | `alert_code/scope_warehouse_id/scope_owner_id/silence_from/silence_to/reason/created_by/status` | `ACTIVE/CANCELLED`，条件 UPDATE 影响行数=1 |

复用既有表：`wms_dead_letter`（DLQ 台账）、`wms_mq_dead_letter`（MQ 死信积压计数）、`wms_alert_event`（告警状态机）、`wms_escalation_log`（升级留痕）、`wms_exception_order` + `wms_exception_log`（运维工单与只追加处置留痕）、`wms_api_call_log`（只读健康参考）、`sys_dict_type`/`sys_dict_data`（慢 SQL 阈值配置）、`sys_menu`/`sys_role_menu`。

## 4. 状态机汇总

| 对象 | 状态跃迁 |
|---|---|
| `wms_alert_event.status` | `OPEN→ACK`、`ACK→ESCALATED`、`ESCALATED→ACK`、`ACK→CLOSED`、`ESCALATED→CLOSED`（条件 UPDATE 影响行数=1） |
| `wms_dead_letter.status` | `OPEN→REPLAYED`（条件 UPDATE 影响行数=1，追加 `wms_dlq_replay`） |
| `wms_alert_silence.status` | `ACTIVE→CANCELLED`（条件 UPDATE 影响行数=1） |

## 5. 复核清单

- [ ] 零处直接 `UPDATE wms_inventory SET qty_*`，全端点只读或台账/状态写
- [ ] `wms_dlq_replay` 无 `deleted` 列、无改删端点，查询 SQL 不带 `deleted = 0`
- [ ] `V62ApiPerms` 覆盖 `/wms_inventory/v62/**` 全部 28 端点（fail-closed）
- [ ] 所有写端点 `requestId` 幂等先判回放再做状态/范围校验，重放带 `replayed: true`
- [ ] `OwnerScopeGuard` + `WarehouseScopeGuard` 全端点接入，查询 403 / 写 40001
- [ ] `V62ObservabilityService` 无 `@DS`、无 `@Transactional`
- [ ] 前端 API 统一 `Promise.resolve(...).then(r => r.data || r)`，三页状态中文穷举、A4 打印兼容
- [ ] e2e 夹具自建自清，cleanup 按 `LIKE '${P}-%'` 前缀；成功分支 `shutdown(0)`；UI_TOKEN 不删 TOKEN
