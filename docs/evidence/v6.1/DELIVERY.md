# WMS V6.1 交付报告：一致性对账与差异工单闭环

> 分支：`feat/v6.1-reconcile-closure`（基于 main `cec2fc2`）
> 独占工作树：`D:/workspace/wms-v61`　日期：2027-01-02　共享文件改动：**0**

## 1. 交付摘要

| 项 | 数量/结果 |
|---|---|
| 新增文件 | 14 个（全部版本专属，无共享文件改动） |
| 主库新增表 | 5 张（`wms_reconcile_run` / `wms_reconcile_diff` / `wms_reconcile_adjust` / `wms_reconcile_review` / `wms_inventory_snapshot`） |
| 功能点 | F-01 ~ F-12 共 12 条，全部具备端点、菜单入口与 e2e 断言 |
| 端点数 | 20 个（`/wms_inventory/v61/**`，`V61ApiPerms` fail-closed 全覆盖） |
| 权限点 | 3 族：`wms:v6.1:run` / `wms:v6.1:diff` / `wms:v6.1:adjust` |
| 菜单 | `sys_menu` 611101~611103，授 role 2/3/4（9 行 `sys_role_menu`） |
| 前端 | `api/wms_v61.js` + `views/v61/{run,diff,adjust}.vue`（状态中文穷举 + A4 打印） |
| e2e 断言 | `e2e-v61-reconcile.mjs` 260 处断言调用（≥120）；`e2e-v61-reconcile-ui.mjs` ≥30；均 `shutdown(0)` |
| 编译结果 | `mvn -pl wms-inventory -am compile -DskipTests` → **BUILD SUCCESS，0 error** |
| 验证边界 | 本工作树仅执行编译；DDL/DML、启停服务、e2e/UI 自动化由主 agent 串行执行 |

## 2. 新增文件清单（14 个）

1. `docs/requirements/WMS-V6.1-一致性对账与差异工单闭环-需求.md`
2. `docs/plans/WMS-V6.1-一致性对账与差异工单闭环-实现计划.md`
3. `docs/sql/V6.1__reconcile_closure.sql`（5 表 + 中文种子 + 菜单 611101~611103 + `schema_version` 幂等记账）
4. `docs/design/WMS-V6.1-一致性对账与差异工单闭环-设计.md`
5. `docs/design/ui/WMS-V6.1-一致性对账与差异工单闭环.html`（主题 token 与 v60 一致，内置 A4 横向打印样式）
6. `wms-inventory/src/main/java/com/wms_warehouse/controller/V61Controller.java`（20 端点）
7. `wms-inventory/src/main/java/com/wms_warehouse/service/V61ReconcileService.java`（不加 `@DS`/`@Transactional`）
8. `wms-inventory/src/main/java/com/wms_warehouse/common/auth/V61ApiPerms.java`（`@Component` + `ApiPermContributor`）
9. `wms-web/src/api/wms_v61.js`（API + 枚举唯一真源，`Promise.resolve(...).then(r => r.data || r)`）
10. `wms-web/src/views/v61/run.vue`
11. `wms-web/src/views/v61/diff.vue`
12. `wms-web/src/views/v61/adjust.vue`
13. `scripts/e2e-v61-reconcile.mjs`
14. `scripts/e2e-v61-reconcile-ui.mjs`

（含本报告 `docs/evidence/v6.1/DELIVERY.md` 共 15 个新建文件。）

## 3. 端点清单（20 个）

| 权限族 | 方法与路径 |
|---|---|
| `wms:v6.1:run` | `GET /meta`；`POST /snapshot/capture`、`/snapshot/page`、`/run/scan`、`/run/page`；`GET /run/detail` |
| `wms:v6.1:diff` | `POST /diff/page`、`/diff/transition`、`/diff/reason`、`/stats/trend`、`/stats/summary`、`/export/diff-csv`；`GET /diff/detail` |
| `wms:v6.1:adjust` | `POST /review/submit`、`/review/confirm`、`/review/page`、`/adjust/execute`、`/adjust/page`、`/diff/close`；`GET /adjust/detail` |

统一前缀 `/wms_inventory/v61`；网关已有 `/wms_inventory/**` 路由，**无需新增网关路由**。

## 4. 共享文件需追加条目（由主 agent 串行接入）

### 4.1 `wms-web/src/router/index.js` — 新增 `/v61` 路由块（放在 `/v60` 之后、`...genRoutes` 之前）

```js
  {
    // V6.1：一致性对账与差异工单闭环（对账任务 / 差异工单 / 冲销复核）
    path: '/v61',
    component: Layout,
    meta: { title: 'V6.1 一致性对账与差异工单闭环' },
    children: [
      { path: 'run', name: 'V61Run', component: () => import('@/views/v61/run.vue'), meta: { title: '对账任务' } },
      { path: 'diff', name: 'V61Diff', component: () => import('@/views/v61/diff.vue'), meta: { title: '差异工单' } },
      { path: 'adjust', name: 'V61Adjust', component: () => import('@/views/v61/adjust.vue'), meta: { title: '冲销复核' } }
    ]
  },
```

### 4.2 `wms-web/src/router/menu-groups.js` — 在 `BUSINESS_GROUPS` 中新增分组（建议置于 `strategy-engine` 之后）

```js
  {
    key: 'reconcile-closure',
    title: '一致性对账',
    icon: 'el-icon-s-check',
    color: '#dc2626',
    desc: '对账任务与快照 → 差异工单闭环 → 双人复核与冲销',
    pages: [
      { path: '/v61/run', title: '对账任务' },
      { path: '/v61/diff', title: '差异工单' },
      { path: '/v61/adjust', title: '冲销复核' }
    ]
  },
```

### 4.3 `scripts/db-migrate.sh` — 无需改动（按 `docs/sql/V*.sql` 自动发现，会自动执行 `V6.1__reconcile_closure.sql` 并写 `schema_version`）

执行后预期：`schema_version` 新增 `V6.1__reconcile_closure`；主库 +5 表、`sys_menu` +3 条、`sys_role_menu` +9 条；重跑 0 变更。

### 4.4 `scripts/verify.sh` — 新增接口环节与 UI 环节

在 `6.14/9` V6.0 环节之后追加：

```bash
section "6.15/9 e2e（V6.1 一致性对账与差异工单闭环：F-01~F-12）"
( cd "$ROOT" && node scripts/e2e-v61-reconcile.mjs )
pass "V6.1 全量断言通过（四维恒等式、工单状态机、双人复核、库存核心冲销、只追加审计与清理闭环）"
```

在 `--with-ui` 分支的 `e2e-v60-strategy-ui.mjs` 之后追加：

```bash
  if [ "$ui_rc" = "0" ]; then
    ( cd "$ROOT" && TOKEN="$ui_token" node scripts/e2e-v61-reconcile-ui.mjs ) || ui_rc=$?
  fi
```

同步把 UI 走查标题与 `pass` 文案中的页数 `40/40` → `43/43`，补 `V6.1 三页（xx/xx）`（实测后回填断言数），截图数按实测更新。

### 4.5 `scripts/ui-check-pages.mjs` — 追加 3 页巡检条目（放在 V6.0 三页之后）

```js
  // ---- V6.1 新增：对账任务 / 差异工单 / 冲销复核 ----
  { name: '对账任务', path: '/v61/run', dir: 'v6.1', noEditDialog: true,
    expectText: ['V6.1 对账任务与在库快照', '发起差异扫描', '采集在库快照'],
    expectButtons: ['发起差异扫描', '采集在库快照', '查询', '重置'] },
  { name: '差异工单', path: '/v61/diff', dir: 'v6.1', noEditDialog: true,
    expectText: ['V6.1 差异工单闭环', '已发现差异', '差异已闭环'],
    expectButtons: ['查询', '重置', '导出 CSV(只读)', '打印(A4)'] },
  { name: '冲销复核', path: '/v61/adjust', dir: 'v6.1', noEditDialog: true,
    expectText: ['V6.1 冲销复核与只追加审计', '提交人与复核人不得相同'],
    expectButtons: ['提交复核', '复核确认(当前登录人)', '执行冲销', '查询', '重置'] },
```

### 4.6 文档类共享文件

- `README.md` / `README.en.md`：版本路线补 V6.1 一致性对账与差异工单闭环，端点数 20、5 张主库表、菜单 611101~611103；
- `docs/CHANGELOG.md`：新增 V6.1 条目；
- `docs/VERIFICATION.md`：门禁环节 +1（21 → 22）、UI 巡检 40 → 43 页、V6.1 接口与 UI 实测断言数；
- `docs/ARCHITECTURE.md`：主库新增 5 表、库存唯一写入口沿用 `InventoryCoreService.reconcileAdjust`、只追加复核表口径；
- `docs/requirements/WMS-需求版本排期.md` / `docs/requirements/WMS-功能清单-版本规划.md`：按 V6.1 功能点 F-01~F-12 与 20 端点补齐对应条目。

## 5. 关键不变量自检

- [x] 冲销仅经 `InventoryCoreService.reconcileAdjust`，必写 `wms_inventory_txn` 且 `qty_after - qty_before = qty_change`；`wms_reconcile_adjust.txn_id` 可回溯；`AVAIL_IDENTITY` 走零库存写入核验路径；
- [x] 全部写端点 `requestId` + `beginOrReplay/finish`，先判回放再做状态/范围/数量校验，失败删 `wms_request_log` 占位，重放带 `replayed: true`；
- [x] `V61ApiPerms` 在 `wms-inventory`，fail-closed 覆盖 20 端点；`OwnerScopeGuard` + `WarehouseScopeGuard` 全端点接入（查询 403 / 写 40001）；
- [x] `V61ReconcileService` 无 `@DS`、无 `@Transactional`；读库存显式 `wms_inventory.wms_inventory` / `wms_inventory.wms_inventory_txn`；
- [x] `rows()/one()` 统一 `camel()`，`id` 与 `*Id` 一律 `String.valueOf`，`BigDecimal` 输出 `stripTrailingZeros().toPlainString()`；`@RequestParam` 显式写参数名；
- [x] `wms_reconcile_review` 无 `deleted` 列、无改删端点、查询 SQL 不拼 `deleted = 0`；
- [x] e2e 夹具自建自清、cleanup 按 `LIKE '${P}-%'`，成功分支 `shutdown(0)`；UI 脚本自建 `UI_TOKEN` / `UI_TOKEN_MGR`，不删调用方 `TOKEN`；
- [x] 共享文件 0 改动。
