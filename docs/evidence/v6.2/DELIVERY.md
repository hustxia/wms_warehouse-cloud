# WMS-V6.2 可观测性与运维韧性 交付报告

> 分支：`feat/v6.2-observability`（基于 main `cec2fc2`）　工作树：`D:/workspace/wms-v62`
> 日期：2027-01-02　状态：新建文件全部交付，后端编译通过；DDL/DML、服务启停、e2e/UI 自动化留给主 agent 串行执行。

## 1. 交付统计

| 项目 | 数量 |
|---|---|
| 新增文件总数 | 15 |
| 新建主库表 | 4（`wms_trace_span`、`wms_slow_sql_log`、`wms_dlq_replay`、`wms_alert_silence`） |
| 功能点 | 11（F-01 ~ F-11） |
| 后端端点 | 28（路径）/ 28（`V62ApiPerms` 权限映射，fail-closed） |
| 权限三族 | `wms:v6:trace` / `wms:v6:dlq` / `wms:v6:alert` |
| 菜单 | `sys_menu` 621101~621103 授 role 2/3/4（9 条 `sys_role_menu`） |
| 前端页面 | 3（`views/v62/{trace,dlq,alert}.vue`）+ 1 API 模块 |
| e2e 断言 | `e2e-v62-observability.mjs` 164 处直接断言调用（含内部 HTTP/业务码断言 ≥ 100）；`e2e-v62-observability-ui.mjs` 33 处直接断言调用 + 交互断言（≥ 30） |
| 编译结果 | `mvn -pl wms-inventory -am compile -DskipTests` → **BUILD SUCCESS，0 error**（only existing 5 warnings） |

## 2. 新增文件清单

1. `docs/requirements/WMS-V6.2-可观测性与运维韧性-需求.md`
2. `docs/plans/WMS-V6.2-可观测性与运维韧性-实现计划.md`
3. `docs/sql/V6.2__observability.sql`（4 表 + 中文种子 + `sys_dict_data` 阈值种子 + 菜单 621101~621103 + `schema_version` 记账）
4. `docs/design/WMS-V6.2-可观测性与运维韧性-设计.md`
5. `docs/design/ui/WMS-V6.2-可观测性与运维韧性.html`
6. `wms-inventory/src/main/java/com/wms_warehouse/common/auth/V62ApiPerms.java`
7. `wms-inventory/src/main/java/com/wms_warehouse/service/V62ObservabilityService.java`
8. `wms-inventory/src/main/java/com/wms_warehouse/controller/V62Controller.java`
9. `wms-web/src/api/wms_v62.js`
10. `wms-web/src/views/v62/trace.vue`
11. `wms-web/src/views/v62/dlq.vue`
12. `wms-web/src/views/v62/alert.vue`
13. `scripts/e2e-v62-observability.mjs`
14. `scripts/e2e-v62-observability-ui.mjs`
15. `docs/evidence/v6.2/DELIVERY.md`

## 3. 共享文件需串行追加的条目（本分支零改动）

### 3.1 `wms-web/src/router/menu-groups.js`（在 `strategy-engine` 分组之后追加，key 唯一）

```js
  {
    key: 'observability-v62',
    title: '可观测性与运维',
    icon: 'el-icon-monitor',
    color: '#e1251b',
    desc: '链路与慢SQL → 死信与处置 → 告警与看板（只读查询 + 幂等运维动作）',
    pages: [
      { path: '/v62/trace', title: '链路与慢SQL' },
      { path: '/v62/dlq', title: '死信与处置' },
      { path: '/v62/alert', title: '告警与看板' }
    ]
  },
```

### 3.2 `wms-web/src/router/index.js`（在 `/v60` 路由后、genRoutes 之前追加）

```js
  {
    // V6.2：可观测性与运维韧性（链路与慢SQL / 死信与处置 / 告警与看板）
    path: '/v62',
    component: Layout,
    meta: { title: 'V6.2 可观测性与运维韧性' },
    children: [
      { path: 'trace', name: 'V62Trace', component: () => import('@/views/v62/trace.vue'), meta: { title: '链路与慢SQL' } },
      { path: 'dlq', name: 'V62Dlq', component: () => import('@/views/v62/dlq.vue'), meta: { title: '死信与处置' } },
      { path: 'alert', name: 'V62Alert', component: () => import('@/views/v62/alert.vue'), meta: { title: '告警与看板' } }
    ]
  },
```

### 3.3 `scripts/ui-check-pages.mjs`（在 V6.0 三页之后、`];` 之前追加，40 → 43 页）

```js
  // ---- V6.2 新增：链路与慢SQL / 死信与处置 / 告警与看板 ----
  { name: '链路与慢SQL', path: '/v62/trace', dir: 'v6.2', noEditDialog: true,
    expectText: ['V6.2 链路追踪与慢 SQL', '链路树还原', '不写库存数量'],
    expectButtons: ['查询', '重置', '还原链路树', '登记跨度', '导出CSV'] },
  { name: '死信与处置', path: '/v62/dlq', dir: 'v6.2', noEditDialog: true,
    expectText: ['V6.2 死信重放与运维处置', '只追加、无 deleted 列'],
    expectButtons: ['查询', '重置', '申请人工重放', '新建处置工单'] },
  { name: '告警与看板', path: '/v62/alert', dir: 'v6.2', noEditDialog: true,
    expectText: ['V6.2 告警状态机与运维看板', '告警分类'],
    expectButtons: ['查询', '重置', '导出CSV'] },
```

### 3.4 `scripts/verify.sh`

- 在 6.14/9 e2e 环节之后追加 6.15/9：
  `section "6.15/9 e2e（V6.2 可观测性与运维韧性：11 功能点 / 28 端点）"`；
  `( cd "$ROOT" && node scripts/e2e-v62-observability.mjs )`；
  `pass "V6.2 全量断言通过（链路树、慢SQL阈值TopN、死信幂等重放、告警状态机与静默、健康分、工单、只读CSV）"`。
- 在 8.5 UI 实机走查说明追加「V6.2 链路/死信/告警三页」；在 UI e2e 序列追加
  `( cd "$ROOT" && TOKEN="$ui_token" node scripts/e2e-v62-observability-ui.mjs ) || ui_rc=$?`；
  在 pass 文案追加「V6.2 三页（≥30/≥30）」与「43/43 页 console 零 error」。
- 门禁环节数：21 → 22。

### 3.5 `scripts/db-migrate.sh`

- **无需修改**：脚本按 `docs/sql/V*.sql` 排序自动发现 `V6.2__observability`，执行后自动写 `schema_version('V6.2__observability', 'SQL 迁移：V6.2 可观测性与运维韧性（4 表 + 中文种子 + 菜单 621101~621103）')`。执行后主库表数预期 +4，菜单 +3，role 2/3/4 授权 +9。

### 3.6 其他共享文档

- `docs/requirements/WMS-需求版本排期.md`、`docs/requirements/WMS-功能清单-版本规划.md`：追加 V6.2 可观测性与运维韧性 11 条功能点（F-01~F-11）。
- `README.md` / `README.en.md`、`docs/CHANGELOG.md`、`docs/VERIFICATION.md`、`docs/ARCHITECTURE.md`：追加 V6.2 主题、4 表、28 端点、菜单 621101~621103、22 环节门禁与 43 页 UI 口径。

## 4. 硬不变量复核

- [x] 零处直接 `UPDATE wms_inventory.qty_*`；重放只条件更新 `wms_dead_letter.status` 并追加 `wms_dlq_replay`，不动库存数量
- [x] 所有写端点 `requestId` + `beginOrReplay/finish`，先判回放再做状态/范围校验，失败手工删占位，重放带 `replayed: true`
- [x] `V62ApiPerms` 覆盖 `/wms_inventory/v62/**` 全部 28 端点（fail-closed），`OwnerScopeGuard` + `WarehouseScopeGuard` 全端点接入（查 403 / 写 40001）
- [x] `V62ObservabilityService` 无 `@DS`、无 `@Transactional`
- [x] `rows()/one()` 统一 `camel()`，`id`/`*Id` 全 `String.valueOf`；`BigDecimal` 用 `stripTrailingZeros().toPlainString()`；`@RequestParam` 显式写名字
- [x] `wms_dlq_replay` 无 `deleted` 列、无改删端点，查询不拼 `deleted = 0`；`wms_exception_log` 只 INSERT
- [x] 前端 `wms_v62.js` 统一 `Promise.resolve(...).then(r => r.data || r)`，状态中文穷举，A4 打印兼容，token 与 v60 一致
- [x] e2e 夹具 `V62-` 前缀自建自清，成功分支 `shutdown(0)`/`process.exit(0)`；UI 脚本自建 `UI_TOKEN` 不删调用方 `TOKEN`

## 5. 主 agent 串行验证顺序建议

1. 按 3.5 执行 `bash scripts/db-migrate.sh`，确认主库表数 +4、`schema_version` +1、菜单 621101~621103 生效。
2. 接入 3.1~3.4 共享文件条目后重新构建前端与后端。
3. `node scripts/e2e-v62-observability.mjs`（≥100 断言）。
4. `TOKEN=<admin_session> node scripts/e2e-v62-observability-ui.mjs`（≥30 断言）与 `node scripts/ui-check-pages.mjs`（43 页 console 零 error）。
5. `bash scripts/verify.sh` 全量 22 环节回归。
