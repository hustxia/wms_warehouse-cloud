# WMS-V7.0 经营分析与开放平台治理 交付报告

> 工作树：`D:/workspace/wms-v70`　分支：`feat/v7.0-analytics-openapi`（基于 main `cec2fc2`）
> 硬约束：只新建版本专属文件，共享文件零改动；本版不写库存数量，只读统计 + 幂等配置动作。

## 1. 新增文件清单（14 个）

| # | 文件 | 说明 |
|---|---|---|
| 1 | `docs/requirements/WMS-V7.0-经营分析与开放平台治理-需求.md` | 12 条功能点、7 项指标口径、边界与验收标准 |
| 2 | `docs/plans/WMS-V7.0-经营分析与开放平台治理-实现计划.md` | 任务切分、表结构、状态机与复核清单 |
| 3 | `docs/sql/V7.0__analytics_openapi.sql` | 5 表 + 中文种子 + `sys_menu` 701101~701103 + `schema_version` 记账 |
| 4 | `docs/design/WMS-V7.0-经营分析与开放平台治理-设计.md` | 四列功能设计表、21 端点契约、设计决策 |
| 5 | `docs/design/ui/WMS-V7.0-经营分析与开放平台治理.html` | 三页效果图，主题 token 与 v60 一致 |
| 6 | `wms-inventory/src/main/java/com/wms_warehouse/controller/V70Controller.java` | 21 端点统一入口 |
| 7 | `wms-inventory/src/main/java/com/wms_warehouse/service/V70AnalyticsService.java` | 指标口径/快照/看板/订阅/开放治理服务（无 `@DS`、无 `@Transactional`） |
| 8 | `wms-inventory/src/main/java/com/wms_warehouse/common/auth/V70ApiPerms.java` | 3 权限族 fail-closed，`ApiPermContributor` + `@Component` |
| 9 | `wms-web/src/api/wms_v70.js` | API + 枚举唯一真源，`Promise.resolve(...).then(r => r.data \|\| r)` |
| 10 | `wms-web/src/views/v70/metrics.vue` | 经营指标与多维看板（A4 打印兼容） |
| 11 | `wms-web/src/views/v70/subscription.vue` | 报表订阅与导出任务（A4 打印兼容） |
| 12 | `wms-web/src/views/v70/openapi.vue` | 密钥轮换/限流/SLA/健康分（A4 打印兼容） |
| 13 | `scripts/e2e-v70-analytics.mjs` | 接口层 e2e，夹具 `V70-<run>` 自建自清 |
| 14 | `scripts/e2e-v70-analytics-ui.mjs` | UI 交互 e2e，自建 `UI_TOKEN` 不删调用方 `TOKEN`，成功 `shutdown(0)` |
| 15 | `docs/evidence/v7.0/DELIVERY.md` | 本交付报告 |

## 2. 统计数字

| 指标 | 数值 |
|---|---|
| 主库新增表 | 5（`wms_metric_snapshot`、`wms_analytics_subscription`、`wms_open_key_history`、`wms_open_rate_policy`、`wms_open_sla_stat`） |
| 统一指标 | 7（吞吐、库龄、周转率、呆滞料、人效、拣货效率、货主账单汇总） |
| 功能点 | 12（F-01~F-12，全部有端点、菜单入口与 e2e 断言） |
| 端点数 | 21（GET 3 + POST 18） |
| 权限族 | 3（`wms:v7:analytics` / `wms:v7:subscription` / `wms:v7:openapi`） |
| 菜单与授权 | `sys_menu` 701101~701103 × role 2/3/4 = 9 行 |
| 前端文件 | 1 API + 3 Vue 页面 |
| e2e 断言 | `e2e-v70-analytics.mjs` 静态显式 `ok/eq/includes` 174 处（含 helper 实测约 328 条）≥120；`e2e-v70-analytics-ui.mjs` 显式 `ok/eqDb` 36 处（含 helper 实测约 80 条）≥30 |
| 编译结果 | `cd /d/workspace/wms-v70 && /d/tool/apache-maven-3.6.3/bin/mvn -pl wms-inventory -am compile -DskipTests` → **BUILD SUCCESS，0 error** |
| e2e / DDL / 服务启停 | 本工作树**未执行**（按硬约束交主 agent 串行执行） |

## 3. 端点清单（21）

`GET /wms_inventory/v70/meta`、`GET /export/csv`、`POST /metric/dict`、`POST /snapshot/generate`、`POST /snapshot/page`、`POST /dashboard`、`POST /guard/verify`、`POST /subscription/{page,save,run,toggle}`、`POST /open/key/{rotate,history}`、`POST /open/rate/{page,save,toggle,effective}`、`POST /open/sla/{page,calc}`、`POST /open/app/{health,toggle}`。

## 4. 共享文件需追加条目（由主 agent 串行接入，本分支未改动）

### 4.1 `scripts/db-migrate.sh`
- 无需改脚本逻辑：按 `docs/sql/V*.sql` 文件名顺序自动执行 `V7.0__analytics_openapi.sql` 并以 `INSERT IGNORE` 记账；迁移后 `schema_version` 新增 `V7.0__analytics_openapi` 1 条，主库表数 +5。

### 4.2 `wms-web/src/router/menu-groups.js`（在「经营分析」或新增「V7.0 经营分析与开放平台」分组追加）
```js
{ path: '/v70/metrics', title: '经营指标' },
{ path: '/v70/subscription', title: '报表订阅' },
{ path: '/v70/openapi', title: '开放治理' }
```

### 4.3 `wms-web/src/router/index.js`
```js
// V7.0：经营分析与开放平台治理（经营指标 / 报表订阅 / 开放治理）
{
  path: '/v70',
  meta: { title: 'V7.0 经营分析与开放平台治理' },
  children: [
    { path: 'metrics', name: 'V70Metrics', component: () => import('@/views/v70/metrics.vue'), meta: { title: '经营指标' } },
    { path: 'subscription', name: 'V70Subscription', component: () => import('@/views/v70/subscription.vue'), meta: { title: '报表订阅' } },
    { path: 'openapi', name: 'V70Openapi', component: () => import('@/views/v70/openapi.vue'), meta: { title: '开放治理' } }
  ]
}
```

### 4.4 `scripts/ui-check-pages.mjs`（追加 3 页，UI 巡检 40 → 43 页）
```js
{ name: '经营指标', path: '/v70/metrics', dir: 'v7.0', noEditDialog: true,
  expectText: ['V7.0 经营指标与多维看板', '统一指标字典', 'A4 打印兼容'] },
{ name: '报表订阅', path: '/v70/subscription', dir: 'v7.0', noEditDialog: true,
  expectText: ['V7.0 报表订阅与导出任务', '模拟异步生成'] },
{ name: '开放治理', path: '/v70/openapi', dir: 'v7.0', noEditDialog: true,
  expectText: ['V7.0 开放平台治理', '密钥轮换'] }
```

### 4.5 `scripts/verify.sh`
- 在 `6.14/9 e2e` 之后追加 `6.15/9 e2e（V7.0 经营分析与开放平台治理：统一指标口径 + 开放平台治理）`：`( cd "$ROOT" && node scripts/e2e-v70-analytics.mjs )`；门禁 23 → 24 环节。
- 在 `8.5 UI 实机走查` 标题与 pass 文案追加 `V7.0 经营指标/订阅/开放治理三页`，并在 `e2e-v60-strategy-ui.mjs` 后追加 `( cd "$ROOT" && TOKEN="$ui_token" node scripts/e2e-v70-analytics-ui.mjs ) || ui_rc=$?`；UI 巡检 40 → 43 页，截图 45 → 48 张。

### 4.6 `docs/CHANGELOG.md` / `docs/VERIFICATION.md` / `README.md` / `README.en.md` / `docs/ARCHITECTURE.md` / 排期与清单
- CHANGELOG 新增 V7.0 行（5 表、7 项统一指标、21 端点、密钥轮换/限流/SLA/健康分、三页前端与 e2e 断言数）；
- VERIFICATION 新增 `node scripts/e2e-v70-analytics.mjs` 与 `TOKEN=... node scripts/e2e-v70-analytics-ui.mjs`，统计表追加 V7.0 行（守门 24 环节、UI 43/43 页）；
- README 中英文门面与 ARCHITECTURE、需求排期/功能清单按主 agent 实际实测数字接入。

## 5. 主 agent 串行验证顺序

1. `bash scripts/db-migrate.sh` → 主库 +5 表，`schema_version` +1；确认幂等重跑 0 变更；
2. `mvn clean package -DskipTests` → 全模块编译通过，启动/热更网关与 wms-inventory；
3. 接入 §4 共享文件条目并重建前端；
4. `node scripts/e2e-v70-analytics.mjs`（≥120 断言）；
5. `TOKEN=<admin-token> node scripts/e2e-v70-analytics-ui.mjs`（≥30 断言）与 `ui-check-pages.mjs`（43 页 console 0 error）；
6. `bash scripts/verify.sh` 全绿与 `node scripts/reconcile.mjs` 0 差异（本版零库存写入）。
