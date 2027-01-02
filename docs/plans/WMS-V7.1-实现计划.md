# WMS-V7.1 实现计划

> **需求**：`docs/requirements/WMS-V7.1-入库补强与出库履约与库存健康度-需求.md`
> **设计**：`docs/design/WMS-V7.1-入库补强与出库履约与库存健康度-设计.md`
> **日期**：2027-01-02　**状态**：计划 v1.0（三线并行；代码先行，本文按实际落盘反推并给出收尾顺序）

---

## 1. 总体策略

三域按表与包天然隔离，采用**三线并行 + 集成方统一收口**：

- 三线：入库线（`wms-inbound`）、出库线（`wms-outbound`）、库存线（`wms-inventory`）各含 SQL + 后端 + 前端 + e2e。
- 收口（集成方，不分配给任何一线）：`wms-web/src/router/index.js`、`wms-web/src/router/menu-groups.js`、`scripts/verify.sh`、`scripts/ui-check-pages.mjs`、根 `pom.xml`、各模块 `application.yml`。
- 铁律四条见需求 §5，任何一线违反即返工，不做「先合再改」。

## 2. 文件边界（互斥，避免并发写冲突）

| 线 | 可写 | 禁写 |
|---|---|---|
| 入库线 | `docs/sql/V7.1__inbound_receipt_tolerance.sql`、`wms-inbound/**`、`wms-web/src/views/v71_inbound/**`、`scripts/e2e-v71-inbound.mjs` | 其余域目录、所有共享文件 |
| 出库线 | `docs/sql/V7.1__outbound_sla_repick.sql`、`wms-outbound/**`、`wms-web/src/views/v71_outbound/**`、`scripts/e2e-v71-outbound.mjs` | 同上 |
| 库存线 | `docs/sql/V7.1__inventory_health_replenish.sql`、`wms-inventory/**`、`wms-web/src/views/v71_inventory/**`、`scripts/e2e-v71-inventory.mjs` | 同上 |
| 集成方 | 路由、菜单分组、`verify.sh`、`ui-check-pages.mjs`、文档 | 三线业务代码 |

跨域需求处理：优先复用既有内部接口（`InternalInventoryController` / `InternalOpsController` / `InternalPdaController`）；确需新增内部接口时不在本轮越界实现，登记为「跨域待办」。

## 3. 任务分解

### 阶段 0：前置（已完成）

| # | 任务 | 结果 |
|---|---|---|
| 0.1 | 核对 M3/M4/M5 实际交付基线 | 清单状态列停在 V2.0 快照；三域无清单口径缺口，改按「作业断点」开题 |
| 0.2 | 冻结三域功能包与文件边界 | 见 §2 |
| 0.3 | 统一铁律与自检口径 | 编译命令、e2e 夹具规范、`requestId` 幂等、双层只读 |

### 阶段 1：三线并行实现（已完成并验证）

| # | 线 | 交付 | 落盘情况 |
|---|---|---|---|
| 1.1 | 入库 | SQL 4 表 + 权限点/菜单 710501~710504；后端 15 端点；前端 4 页 + `api.js` | ✅ |
| 1.2 | 出库 | SQL 5 表 + 权限点/菜单 721101~721103；后端 17 端点；前端 3 页 + `api.js` | ✅ 已补齐 |
| 1.3 | 库存 | SQL 2 表 + 权限点/菜单 730021~730023；后端 11 端点；前端 3 页 | ✅ |
| 1.4 | 三线 e2e 脚本 | `scripts/e2e-v71-{inbound,outbound,inventory}.mjs` + `scripts/e2e-v71-ui.mjs` | ✅ 424/424 + 53/53 |

### 阶段 2：收尾补齐（全部完成）

| # | 任务 | 产出 | 结果 |
|---|---|---|---|
| 2.1 | 修正菜单 path 冲突：出库 `/v71/fulfillment-board`，库存 `/v71/health-board`；出库组件名统一小写 | 三份 SQL 与本地 `sys_menu` 同步 | ✅ |
| 2.2 | 补出库前端 3 页：`views/v71_outbound/{sla,repick,board}.vue` | 页面 + `api.js` | ✅ |
| 2.3 | 补三条 e2e 脚本 + UI e2e（自建自清，覆盖 15 条功能点） | 4 个 `.mjs` | ✅ 162+144+118+53 |
| 2.4 | 三模块编译 + 修错 | `mvn -pl {wms-inbound,wms-outbound,wms-inventory} -am -DskipTests -q compile` | ✅ 0 error |
| 2.5 | 集成方挂载路由与菜单分组 `/v71`（按域三组） | `router/index.js`、`router/menu-groups.js` | ✅ |
| 2.6 | 前端构建 | `cd wms-web && npm run build` | ✅ Build complete |
| 2.7 | `verify.sh` 增加 6.18/9~6.20/9 三个 e2e 环节 + 8.5 UI 走查与文案回填 | `scripts/verify.sh` | ✅ 门禁 23 → 26 环节 |
| 2.8 | `ui-check-pages.mjs` 登记 10 张新页（断言关键文案与按钮） | `scripts/ui-check-pages.mjs` | ✅ 59/59 页 64 张截图 |
| 2.9 | 全链路验收：三条接口 e2e、UI e2e、页面巡检、`reconcile.mjs` | 验收证据 | ✅ 7602 断言 / 0 差异 |

### 阶段 3：文档回填（已完成）

| # | 任务 | 结果 |
|---|---|---|
| 3.1 | 需求文档 | ✅ 本文同目录需求 v1.0 |
| 3.2 | 设计文档 | ✅ 设计 v1.1（11 表 / 43 端点 / 状态机 / 实测状态） |
| 3.3 | 实现计划 | ✅ 本文 |
| 3.4 | 功能清单、门面与验证文档回填 V7.1 口径 | ✅ 77 页 / 156 表 / 7602 断言 / 59 页 64 图 |

## 4. 每步验证命令

```bash
# 编译（单模块，改动后立刻跑）
mvn -pl wms-inbound  -am -DskipTests -q compile
mvn -pl wms-outbound -am -DskipTests -q compile
mvn -pl wms-inventory -am -DskipTests -q compile

# 建表（幂等）
bash scripts/db-migrate.sh

# 单域 e2e（需网关 8100 与对应服务在跑）
node scripts/e2e-v71-inbound.mjs
node scripts/e2e-v71-outbound.mjs
node scripts/e2e-v71-inventory.mjs

# 前端
cd wms-web && npm run build

# 门禁
bash scripts/verify.sh --with-ui
```

环境现状（2027-01-02 验证时）：网关 8100、业务服务 8141~8146、Nacos 8848 与前端 9040 均已启动，三条接口 e2e 与 UI e2e 已基于最新 V7.1 包实测通过。

## 5. 依赖与顺序

```mermaid
graph LR
  A[2.1 菜单path修正] --> B[2.2 出库前端3页]
  A --> C[2.3 三条e2e脚本]
  D[1.x 已落盘后端] --> E[2.4 三模块编译]
  B --> F[2.5 路由与菜单挂载]
  F --> G[2.6 前端构建]
  E --> H[2.7 verify.sh 环节]
  C --> H
  G --> I[2.8 ui-check 登记]
  H --> J[2.9 全量验收]
  I --> J
  J --> K[3.4 回填清单与排期]
```

关键点：`2.1` 必须先做，否则 `2.5` 挂载路由时两域同 path 会互相覆盖；`2.4` 与 `2.2/2.3` 无依赖，可并行。

## 6. 风险与回滚

| # | 风险 | 应对 |
|---|---|---|
| 1 | 三份 SQL 都建 `schema_version`，与既有迁移重复 | `IF NOT EXISTS` + `INSERT IGNORE`，重复执行 0 变更；在 `db-migrate.sh` 注释说明 |
| 2 | 出库补拣若直接改库存，会绕过 `InventoryCoreService` | 代码评审卡点：`wms-outbound` 内不得出现 `UPDATE wms_inventory`；补拣完成只改任务状态 |
| 3 | 健康度口径随业务调整导致历史快照不可比 | 口径写入 `caliber` 字段，历史快照不改写 |
| 4 | e2e 夹具污染既有种子现场 | 统一 `V71-<域>-<run>` 前缀 + 固定夹具 ID 段（7100xx / 7200xx / 7300xx）+ 收尾自清 |
| 5 | 一域编译失败阻塞另两域 | 三条 SQL 与三套代码互相独立，编译按模块分跑，失败域单独修 |
| 回滚 | 任一域验收不通过 | 单域回滚：删除该域 SQL 文件对应的 `schema_version` 记录并 `docker`/`db-restore` 还原该域表；代码按目录回退，不影响另两域 |

## 7. 交付物清单

- SQL：`docs/sql/V7.1__inbound_receipt_tolerance.sql`、`V7.1__outbound_sla_repick.sql`、`V7.1__inventory_health_replenish.sql`
- 后端：`V71InboundController`/`V71InboundService`/`V71InboundApiPerms`；`V71OutboundController`/`V71OutboundSlaService`/`V71RepickService`/`V71FulfillmentBoardService`/`V71OutboundApiPerms`；`V71Controller`/`V71HealthService`/`V71ApiPerms`
- 前端：`views/v71_inbound/*`（4 页 + api）、`views/v71_inventory/*`（3 页）、`views/v71_outbound/*`（3 页 + api）
- 脚本：`scripts/e2e-v71-{inbound,outbound,inventory}.mjs` + `scripts/e2e-v71-ui.mjs`
- 文档：需求 / 设计 / 实现计划（本轮补齐并回填实测口径）

## 8. 修订记录

| 日期 | 版本 | 说明 |
|---|---|---|
| 2027-01-02 | v1.0 | 首版：按已落盘产物反推三线并行计划，补齐阶段 2 收尾顺序（菜单修正→出库前端→e2e→编译→路由挂载→构建→门禁→全量验收）与风险回滚口径 |
| 2027-01-02 | v1.1 | 验证回填：阶段 2/3 全部完成，424/424 接口 + 53/53 UI + 59/59 页面巡检 + 0 差异对账实测通过 |
