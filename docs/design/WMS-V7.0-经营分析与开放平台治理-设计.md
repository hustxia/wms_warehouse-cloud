# WMS-V7.0 经营分析与开放平台治理 设计

> 版本：v1.0　日期：2027-01-02　需求见 `docs/requirements/WMS-V7.0-经营分析与开放平台治理-需求.md`，计划见 `docs/plans/WMS-V7.0-经营分析与开放平台治理-实现计划.md`

## 1. 口径假设与边界

- **统一指标口径**：7 项指标字典 `wms_metric_snapshot.source_formula` 是快照、看板、CSV 导出的唯一真源；全部只读 `wms_inventory.wms_inventory_txn` 与 `wms_inventory.wms_inventory`，**不与 `wms_inbound_order` / `wms_outbound_order` 等单据表分裂**。
- **只读统计 + 幂等配置**：本版零处 `UPDATE qty_*`；所有写端点只写主库快照/订阅/限流/应用配置与只追加轮换历史。
- **数据源**：`V70AnalyticsService` 不加 `@DS`/`@Transactional`（外层事务钉住主库连接）；读库存显式 `wms_inventory.wms_inventory` / `wms_inventory.wms_inventory_txn`。
- **只追加表**：`wms_open_key_history` 无 `deleted` 列、无改删端点，查询 SQL 不拼 `deleted = 0`（坑库 #34）。
- **幂等先于校验**：写端点先 `beginOrReplay` 判回放，再做状态/范围校验；失败手工删 `wms_request_log` 占位再抛，重放带 `replayed: true`。

## 2. 模块与路由归属

| 归属 | 内容 | 路径前缀 | 权限点 |
|---|---|---|---|
| `wms-inventory`（8145） | `V70AnalyticsService` + `V70Controller`（21 端点） | `/wms_inventory/v70/**` | `wms:v7:analytics` / `wms:v7:subscription` / `wms:v7:openapi` |
| `wms-inventory`（8145） | `V70ApiPerms`（`com.wms_warehouse.common.auth`，fail-closed，不改 `wms-common`） | — | — |
| `wms-gateway`（8100） | 复用 `/wms_inventory/**` 路由，无新增路由 | — | — |
| `wms-web` | `api/wms_v70.js` + `views/v70/{metrics,subscription,openapi}.vue` | `/v70/*`（路由与菜单交主 agent 串行追加） | — |

## 3. 表结构（主库 `wms_warehouse`）

迁移脚本：`docs/sql/V7.0__analytics_openapi.sql`（幂等，utf8mb4，主库新增 5 表；`sys_menu` 701101~701103 授 role 2/3/4；`schema_version` 记账）。

| 表 | 关键列 | 特性 |
|---|---|---|
| `wms_metric_snapshot` | `stat_date/warehouse_id/owner_id/metric_code/metric_value/unit/source_formula/generated_at/request_id` | 唯一键 `(stat_date,warehouse_id,owner_id,metric_code)` 幂等重算；7 项中文口径快照种子 |
| `wms_analytics_subscription` | `task_no/report_code/scope/granularity/receiver/format/status/last_run_at/result_summary/request_id` | 模拟异步生成，状态机条件 UPDATE |
| `wms_open_key_history` | `app_id/old_key_mask/new_key_mask/effective_from/grace_until/reason/created_by/request_id` | **只追加，无 deleted**；掩码展示不回显明文 |
| `wms_open_rate_policy` | `app_id/api_pattern/max_qps/window_sec/burst/enabled/priority/updated_at/request_id` | 列转行热更新零 DDL；唯一键 `(app_id,api_pattern)` |
| `wms_open_sla_stat` | `app_id/stat_date/api_pattern/total_calls/success_calls/fail_calls/avg_ms/p95_ms/sla_rate/target_rate` | 只读调用统计与 SLA 达成率 |

## 4. 功能设计表（四列：功能点 / 页面位置 / 字段与操作 / 验收标准）

| 编号 | 功能点 | 页面/位置 | 字段与操作 | 状态流转与验收标准 |
|---|---|---|---|---|
| F-01 | 元数据 + fail-closed 权限三族 + 范围守卫 | 经营指标·守卫核验 | `GET /meta`、`POST /guard/verify`；`enums/owners/warehouses/apps/warehouseScope/ownerScope` | 21 端点三族 fail-closed；查询越权 403、写越权 40001；菜单 701101~701103 授 role 2/3/4 |
| F-02 | 统一指标字典 | 经营指标·指标字典 | 7 项 `metricCode/metricName/unit/aggregation/sourceFormula` | 口径只取 `wms_inventory_txn` 与在库快照，不与单据表分裂 |
| F-03 | 指标快照生成与查询 | 经营指标·快照表单/明细 | `statDate/warehouseId/ownerId/metricCodes`；`POST /snapshot/{generate,page}` | 同键幂等重算，`recomputed` 标记，重放带 `replayed: true` |
| F-04 | 多维经营看板 | 经营指标·KPI/维度 | `POST /dashboard`；SUM/AVG 汇总、仓库/货主/趋势维度 | 与快照同口径汇总，库存写入 0 |
| F-05 | 报表订阅与导出任务 | 报表订阅·表单/任务表 | `reportCode/scope/granularity/receiver/format`；`POST /subscription/{page,save,run}` | 模拟异步生成 CSV，记录 `status/last_run_at/result_summary`，不写库存 |
| F-06 | 密钥轮换 | 开放治理·密钥轮换 | `appId/reason/graceHours`；`POST /open/key/{rotate,history}` | 旧密钥宽限期、历史只追加无 deleted、掩码展示不回显明文 |
| F-07 | 限流策略配置 | 开放治理·限流策略 | `appId/apiPattern/maxQps/windowSec/burst/enabled/priority`；`POST /open/rate/{page,save,toggle,effective}` | 列转行热更新零 DDL，按 appId/端点解析生效策略 |
| F-08 | 调用统计与 SLA 达成率 | 开放治理·SLA 明细 | `POST /open/sla/{page,calc}`；`total/success/fail/avgMs/p95Ms/slaRate` | `slaRate = success/total×100%`，与目标率比较给出达成判定 |
| F-09 | 应用健康分与启停 | 开放治理·应用健康 | `POST /open/app/{health,toggle}`；分数=SLA×50%+成功率×20+限流15+轮换15 | 中文等级穷举（优秀/良好/需关注/风险），启用/停用集中同步两表 |
| F-10 | 订阅与限流状态机 | 报表订阅 / 限流策略操作列 | `subscription/toggle`、`subscription/run`、`open/rate/toggle` | 条件 UPDATE 影响行数=1；同状态重复跃迁返回 40001 |
| F-11 | 只读 CSV 导出 | 三页导出按钮 | `GET /export/csv?type=...`；5 类只读导出，UTF-8 BOM | 中文表头、受范围守卫收窄、库存写入 0 |
| F-12 | 越权守卫与清理复核 | 经营指标·守卫核验 + e2e 收尾 | `POST /guard/verify`；`V70-%` 夹具自建自清 | 查询越权 403、写越权 40001；cleanup 按 `LIKE '${P}-%'` 归零 |

## 5. 接口契约（统一前缀 `/wms_inventory/v70`）

统一响应 `{code,msg,data}`，业务错误 HTTP 200 + body.code；写端点 `requestId` 幂等；`Long` 全字符串序列化；`@RequestParam` 显式写名字。

| 接口 | 方法 | 路径 | 请求 | 响应 |
|---|---|---|---|---|
| 元数据 | GET | `/meta` | — | `{version,enums,metricDict,owners,warehouses,apps,warehouseScope,ownerScope,currentUser}` |
| 指标字典 | POST | `/metric/dict` | `{metricCode?,warehouseId?,ownerId?}` | `{total,dict,sourceTables,caliberNote}` |
| 快照生成 | POST | `/snapshot/generate` | `{requestId,statDate,warehouseId?,ownerId?,metricCodes?}` | `{statDate,generatedCount,rows,replayed?,inventoryWrites}` |
| 快照分页 | POST | `/snapshot/page` | `{statDate?,statDateFrom?,statDateTo?,warehouseId?,ownerId?,metricCode?}` | `{total,pageNum,pageSize,records}` |
| 经营看板 | POST | `/dashboard` | `{statDate?,warehouseId?,ownerId?}` | `{statDate,snapshotCount,metricSummary,byWarehouse,byOwner,trend,inventoryWrites}` |
| 订阅分页 | POST | `/subscription/page` | `{reportCode?,scope?,granularity?,status?,receiver?}` | `{total,records}` |
| 订阅保存 | POST | `/subscription/save` | `{requestId,id?,reportCode,scope,granularity,receiver,format,warehouseId?,ownerId?}` | `{id,taskNo,reportCode,status}` |
| 订阅执行 | POST | `/subscription/run` | `{requestId,subscriptionId,mockRows?}` | `{id,status,stateTransition,generatedRows,exportFile}` |
| 订阅启停 | POST | `/subscription/toggle` | `{requestId,subscriptionId,status}` | `{id,previousStatus,status}` |
| 密钥轮换 | POST | `/open/key/rotate` | `{requestId,appId,reason,graceHours?,newKey?}` | `{historyId,appId,oldKeyMask,newKeyMask,graceUntil,plaintextReturned:false}` |
| 轮换历史 | POST | `/open/key/history` | `{appId?,reason?,createdBy?}` | `{total,records}`（只追加，无 deleted） |
| 限流分页 | POST | `/open/rate/page` | `{appId?,apiPattern?,enabled?}` | `{total,records}` |
| 限流保存 | POST | `/open/rate/save` | `{requestId,id?,appId,apiPattern,maxQps,windowSec,burst,enabled,priority}` | `{id,appId,apiPattern,maxQps,zeroDdl:true}` |
| 限流启停 | POST | `/open/rate/toggle` | `{requestId,policyId,enabled}` | `{id,appId,enabled,zeroDdl:true}` |
| 生效策略 | POST | `/open/rate/effective` | `{appId?,apiPath?}` | `{source,policyId,apiPattern,maxQps,windowSec,burst}` |
| SLA 分页 | POST | `/open/sla/page` | `{appId?,statDate?,apiPattern?}` | `{total,records}` |
| SLA 计算 | POST | `/open/sla/calc` | `{appId?,statDate?,targetRate?}` | `{totalCalls,successCalls,failCalls,avgMs,p95Ms,slaRate,achieved}` |
| 应用健康 | POST | `/open/app/health` | `{appId?,statDate?}` | `{total,apps:[{appId,status,healthScore,healthLevel,...}]}` |
| 应用启停 | POST | `/open/app/toggle` | `{requestId,appId,status}` | `{appId,previousStatus,status,statusLabel,stateMachine}` |
| 只读导出 | GET | `/export/csv` | `?type=&statDate=&warehouseId=&ownerId=&appId=&reportCode=` | `{type,fileName,charset,header,rowCount,content,readonly:true}` |
| 守卫核验 | POST | `/guard/verify` | `{mode,warehouseId?,ownerId?}` | `{mode,warehouseScope,ownerScope,allowed:true,cleanupPrefix}` |

## 6. 设计决策（含 S4 效果图）

- **S4 效果图**：`docs/design/ui/WMS-V7.0-经营分析与开放平台治理.html`。沿用项目既有主题 token（`--app-primary:#e1251b`、`--bg:#f5f7fb`、`--line:#edf0f6`、`Microsoft YaHei` + Element UI 组件体系）与 V6.0 后台骨架，三页「经营指标 / 报表订阅 / 开放治理」，不引入与新主题冲突的色值。
- **为什么 `V70ApiPerms` 放在 `wms-inventory`**：硬约束禁止修改 `wms-common`，而 `PermissionChecker` 通过 `List<ApiPermContributor>` 收集 `@Component`；`V60ApiPerms` 已是先例。
- **为什么指标只读库存双表**：V3.2 七张报表口径分散在单据表；统一回退到库存流水与在库快照后，快照、看板与 CSV 导出完全同口径且本版零库存写入，避免与既有单据/库存守恒语义冲突。
- **为什么密钥轮换只记掩码**：`wms_open_key_history` 只追加且无 `deleted`；明文密钥仅用于更新 `wms_open_app.app_key/app_secret`，响应与历史表只保留掩码，避免密钥泄露面扩大。

## 7. 验证记录（S8 主 agent 串行实测回填）

- **S2 迁移幂等**：待主 agent 串行执行 `scripts/db-migrate.sh` 后回填实测主库/库存库表数与 `schema_version`。
- **S6 后端编译**：本工作树 `mvn -pl wms-inventory -am compile -DskipTests` → **BUILD SUCCESS（0 error）**。
- **S8 接口层**：待主 agent 执行 `node scripts/e2e-v70-analytics.mjs` 后回填断言数。
- **S8 UI 层**：待主 agent 执行 `TOKEN=... node scripts/e2e-v70-analytics-ui.mjs` 与 `ui-check-pages.mjs` 后回填断言数与页面数。

## 8. 修订记录

| 日期 | 版本 | 变更点 |
|---|---|---|
| 2027-01-02 | v1.0 | 初稿：S1 需求、S2 5 表迁移、S3 12 条功能四列设计表、S4 效果图、S5 21 端点契约、S6 后端与前端实现 |
