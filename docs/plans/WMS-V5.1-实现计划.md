# WMS V5.1 实现计划：退货与逆向物流闭环

> 关联需求：`docs/requirements/WMS-V5.1-退货与逆向物流闭环-需求.md`
> 日期：2026-12-30

## 全局约束（所有任务受其约束）

1. **库存唯一入口**：任何 `qty_on_hand / qty_locked` 变动只经 `InventoryCoreService`（`increaseOnHand` / `decreaseOnHand` / `lock` / `unlock`），同事务写 `wms_inventory_txn`；绝不 `updateById` 直接改数量。
2. **单库本地事务**：V5.1 四张表全部建在 `wms_inventory` 库，`V51ReturnService` 标 `@DS("inv")` + `@Transactional`；主库基础资料以 `wms_warehouse.xxx` 显式 schema 只读，禁止外层 `@DS("master")` 跨库事务。
3. **单据级货主隔离**：四张表均含非空 `owner_id`；写操作 `ownerScopeGuard.assertOwnerAllowed`，读查询按 `allowedOrNull()` 收窄或 `assertQueryAllowed` 403。
4. **fail-closed 权限**：`V51ApiPerms` 端点-权限点全量注册（3 个权限点：`wms:v5:rma`、`wms:v5:receipt`、`wms:v5:disposal`），未注册端点默认拒绝。
5. **状态机条件 UPDATE**：所有跃迁 `WHERE id=? AND status=期望值`，校验影响行数 = 1；幂等键走 `WmsIdempotentService`。
6. **序列化与响应**：Long ID 一律 `String.valueOf` 下发；统一 `Result.ok(...)` `{code,msg,data}`；前端统一 `r.data || r` 解包。
7. **SQL 文本块**：Java 文本块末尾拼接 `WHERE`/`AND`/`ORDER BY` 前必须显式补空格（坑库 `测试与基线.md` #28）。
8. **前端单一真源**：枚举与菜单分组放 `src/api/wms_v51.js` 与 `src/router/menu-groups.js`，侧栏/面包屑/首页导航同源。
9. **验证门禁**：编译 → 接口 e2e → 真浏览器页面交互 → UI 走查 → `verify.sh --ci --skip-build --with-ui` 全绿，证据写入设计文档 §7。

## 任务切分与验收点

| 任务 | 交付单元 | 依赖 | 验收点 |
|---|---|---|---|
| T1 | `docs/sql/V5.1__reverse_logistics.sql`：四张表 + 8 条原因码 + 演示预约/收货种子 + 3 个权限点 | — | `bash scripts/db-migrate.sh` 成功且重跑幂等；`SELECT COUNT(*)` 四表有返回 |
| T2 | `V51ReturnService` + `V51Controller` + `V51ApiPerms` | T1 | `mvn -pl wms-inventory -am compile` 零错误；meta/分页/创建端点返回 200 |
| T3 | `scripts/e2e-v51.mjs`（接口全状态机、越权、幂等、库存守恒、对账） | T2 | `node scripts/e2e-v51.mjs` 全断言通过，夹具自建自清 |
| T4 | UI 效果图 `docs/design/ui/WMS-V5.1-逆向物流.html` + 设计文档 | T1 | 浏览器可打开、含真实种子数据风格中文示例 |
| T5 | `wms-web/src/api/wms_v51.js`、3 页 `views/v51/*`、路由与菜单分组 | T2,T4 | `npm run build` 通过；3 页字段与后端返回逐项核对 |
| T6 | `scripts/ui-check-pages.mjs` 扩 3 页、`scripts/e2e-v51-ui.mjs`、`scripts/verify.sh` 接入 | T3,T5 | 19→22 页 UI 走查零 error；页面交互全通；`verify.sh --ci` 全绿 |
| T7 | 设计文档 §7 验证记录、README V5.1、三库沉淀与工作日志 | T6 | 文档数据与实际命令输出一致；三库已提交 |

## 状态机汇总

```text
退货预约 wms_return_request:
  CREATED ──approve──> APPROVED ──receipt/create──> RECEIVED
     ├── reject ──> REJECTED
     └── cancel ──> CANCELLED

退货收货 wms_return_receipt:
  RECEIVED ──qc──> QC_DONE ──putaway──> PUTAWAY
                               ├── disposal/create SCRAP ──> SCRAPPED
                               └── disposal/create EXCHANGE ──> EXCHANGED

库存流水（InventoryCoreService 唯一写入口）:
  上架良品   -> RETURN_IN   (+qty, 良品库位)
  上架不良品 -> RETURN_IN   (+qty, 不良品库位) + LOCK (QC_FAIL 冻结)
  报废       -> SCRAP_OUT   (-qty, 不良品/待报废库位)
  换货       -> EXCHANGE_OUT(-qty, 良品库位)
```

## 复核清单（收尾逐条勾）

- [ ] 四张新表全部 `utf8mb4`，含 `id/deleted/create_by/create_time/update_by/update_time`
- [ ] 迁移脚本仅 `CREATE TABLE IF NOT EXISTS` / `INSERT IGNORE`，不改已有列语义
- [ ] 每个端点在 `V51ApiPerms` 注册且授予 role 2/3/4
- [ ] 所有 `Long` 字段转字符串，前端枚举下拉穷举全部状态
- [ ] 所有写操作有 `ownerScopeGuard` 校验，所有列表有 owner 范围收窄
- [ ] 所有状态跃迁条件 UPDATE 校验影响行数
- [ ] e2e 夹具清理不误删 `sys_session`（坑库 #31）
- [ ] 前端页面解包 `r.data || r`（前端知识库 2026-12-30）
- [ ] `reconcile.mjs` 0 差异，UI console 0 error
