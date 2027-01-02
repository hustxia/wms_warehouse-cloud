# WMS-V7.0 经营分析与开放平台治理 实现计划

> 版本：v1.0　日期：2027-01-02　需求见 `docs/requirements/WMS-V7.0-经营分析与开放平台治理-需求.md`

## 1. 全局约束

1. **独占工作树与文件边界**：`D:/workspace/wms-v70`、分支 `feat/v7.0-analytics-openapi`（基于 main `cec2fc2`）。只新建版本专属文件；禁止修改 `README.md`、`README.en.md`、`docs/CHANGELOG.md`、`docs/VERIFICATION.md`、`docs/ARCHITECTURE.md`、排期与功能清单、`scripts/verify.sh`、`scripts/cloud-up.sh`、`scripts/db-migrate.sh`、`scripts/ui-check-pages.mjs`、`wms-web/src/router/{menu-groups,index}.js`、`wms-common/`、其他版本 SQL、既有 Controller/Service/Mapper。需追加到共享文件的条目写进 `docs/evidence/v7.0/DELIVERY.md`，由主 agent 串行接入。
2. **版本前缀**：`V70` / `v70` / 菜单 `701101~701103`；e2e 夹具前缀 `V70-`（UI 夹具 `V70-UI-<run>`）。
3. **库存硬不变量**：本版不写库存数量，禁止直接 `UPDATE qty_*`；指标只读 `wms_inventory.wms_inventory`、`wms_inventory.wms_inventory_txn` 与主库快照表，不与单据表分裂。
4. **幂等先于业务校验**：所有写端点 `requestId` + `WmsIdempotentService.beginOrReplay/finish`；先判回放再做状态/范围校验，失败手工删 `wms_request_log` 占位再抛；重放带 `replayed: true`。
5. **权限与范围**：`V70ApiPerms` 置于 `wms-inventory/src/main/java/com/wms_warehouse/common/auth/`，实现 `ApiPermContributor` + `@Component`，fail-closed 覆盖 `/wms_inventory/v70/**` 全部 21 端点；`OwnerScopeGuard` + `WarehouseScopeGuard` 全端点接入，查询越权 403、写越权 40001。
6. **服务分层**：`V70AnalyticsService` 不加 `@DS`、不加 `@Transactional`（外层事务钉住主库连接）；读库存显式 `wms_inventory.wms_inventory` schema。
7. **序列化**：`rows()/one()` 统一 `camel()`，`id` 与 `*Id` 一律 `String.valueOf(...)`；`BigDecimal` 输出 `stripTrailingZeros().toPlainString()`；业务错误 HTTP 200 + body.code；`@RequestParam`/`@PathVariable` 显式写名字。
8. **只追加表**：`wms_open_key_history` 无 `deleted` 列、无改删端点，查询 SQL 不拼 `deleted = 0`，掩码展示不回显明文。
9. **前端**：`wms-web/src/api/wms_v70.js`（API + 枚举唯一真源，统一 `Promise.resolve(...).then(r => r.data || r)`）+ `wms-web/src/views/v70/{metrics,subscription,openapi}.vue`；状态中文穷举，A4 打印兼容，样式与主题 token 与 v60 一致。
10. **验证边界**：本工作树只跑 `mvn -pl wms-inventory -am compile -DskipTests`（必须 0 error）；严禁执行 DDL/DML、启停服务、跑 e2e/UI 自动化（由主 agent 串行执行）。

## 2. 任务切分

| 任务 | 内容 | 依赖 | 验收点 |
|---|---|---|---|
| T1 | S1 需求 + S2 幂等迁移 `docs/sql/V7.0__analytics_openapi.sql`（5 表 + 中文种子 + 701101~701103 + schema_version） | — | `CREATE TABLE IF NOT EXISTS` / `INSERT IGNORE`，外键逻辑自洽 |
| T2 | `V70ApiPerms`（3 权限族 fail-closed）+ `V70AnalyticsService` + `V70Controller`（21 端点） | T1 | `mvn -pl wms-inventory -am compile -DskipTests` 0 error |
| T3 | S4 效果图 + 设计文档 | T1,T2 | 浏览器直开、主题 token 与 v60 一致、四列功能设计表齐全 |
| T4 | 前端 `api/wms_v70.js` + `views/v70/{metrics,subscription,openapi}.vue` | T2 | 字段逐项对齐 DTO/VO、枚举中文穷举、`r.data \|\| r`、A4 打印 |
| T5 | `scripts/e2e-v70-analytics.mjs`（≥120 断言）+ `scripts/e2e-v70-analytics-ui.mjs`（≥30 断言） | T2,T4 | 夹具 `LIKE '${P}-%'` 自建自清；UI 自建 `UI_TOKEN` 不删 `TOKEN`；成功 `shutdown(0)` |
| T6 | 分文件 `git add` 并提交到 `feat/v7.0-analytics-openapi` + 交付报告 | T5 | `git status` clean，列出共享文件追加条目 |

## 3. 表结构（主库 `wms_warehouse`）

| 表 | 用途 | 关键字段 | 特殊 |
|---|---|---|---|
| `wms_metric_snapshot` | 统一指标快照 | `stat_date/warehouse_id/owner_id/metric_code/metric_value/unit/source_formula/generated_at/request_id` | 唯一键幂等重算，7 项中文口径种子 |
| `wms_analytics_subscription` | 报表订阅与导出任务 | `task_no/report_code/scope/granularity/receiver/format/status/last_run_at/result_summary/request_id` | 模拟异步生成，不写库存 |
| `wms_open_key_history` | 密钥轮换历史 | `app_id/old_key_mask/new_key_mask/effective_from/grace_until/reason/created_by/request_id` | **只追加，无 deleted** |
| `wms_open_rate_policy` | 限流策略 | `app_id/api_pattern/max_qps/window_sec/burst/enabled/priority/updated_at` | 列转行热更新零 DDL |
| `wms_open_sla_stat` | 调用统计与 SLA | `app_id/stat_date/api_pattern/total_calls/success_calls/fail_calls/avg_ms/p95_ms/sla_rate/target_rate` | 只读统计 |

## 4. 状态机汇总

| 对象 | 状态跃迁 | 实现 |
|---|---|---|
| `wms_analytics_subscription.status` | `ENABLED ⇄ PAUSED`；执行 `ENABLED → RUNNING → DONE` | 条件 UPDATE 影响行数=1 |
| `wms_open_rate_policy.enabled` | `1 ⇄ 0` | 条件 UPDATE 影响行数=1 |
| `wms_open_app` / `wms_api_app.status` | `1(启用) ⇄ 0(停用)` 集中管理并同步两表 | 条件 UPDATE 影响行数=1 |

## 5. 复核清单

- [ ] 零处直接 `UPDATE wms_inventory SET qty_*`；指标只读库存流水与在库快照，无单据表 JOIN
- [ ] 只追加表 `wms_open_key_history` 无 `deleted` 列，查询 SQL 不带 `deleted = 0`，不回显明文
- [ ] `V70ApiPerms` fail-closed 覆盖 21 个端点；`sys_menu` 701101~701103 授 role 2/3/4
- [ ] 所有写端点 `requestId` 幂等先判回放再做状态/范围校验，失败删占位，重放带 `replayed: true`
- [ ] 前端 API 统一 `Promise.resolve(...).then(r => r.data || r)`；A4 打印兼容；`V70-%` 夹具清理复核
