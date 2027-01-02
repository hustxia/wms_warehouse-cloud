# WMS V8.0 / V8.1 / V8.2 验证报告

> 验证日期：2027-01-02 ｜ 分支：`main` ｜ 环境：JDK 21 / Maven 3.6.3 / MySQL 8 / 网关 8100 / 前端 9040
> 口径：沿用 V5.4 / V7.1 示范口径（幂等迁移 → 编译打包 → 重启服务 → 接口 e2e → 页面巡检 → UI e2e → 全库对账 → 门禁与门面回填）

## 1. 结论

| 版本 | 范围 | 接口 e2e | UI e2e | 结论 |
|---|---|---|---|---|
| **V8.0** | 维度收口：多组织 / 包装换算 / SN 规则与分配 | `scripts/e2e-v80-dimension.mjs` **201/201** | 含于 V8 UI 64/64 | 通过 |
| **V8.1** | 单据级只读追溯与流水分页过滤 | `scripts/e2e-v81-trace.mjs` **103/103** | 含于 V8 UI 64/64 | 通过 |
| **V8.2** | 盘点差异审核闭环（原因码→审批→调整单） | `scripts/e2e-v82-stocktake-diff.mjs` **127/127** | 含于 V8 UI 64/64 | 通过 |
| **合计** | 6 个新增页面 | **431/431** | **64/64** | **通过** |

- 全量页面巡检 `scripts/ui-check-pages.mjs`：**65/65 页面通过、70 张截图、console 零 error、JS 异常 0、HTTP ≥400 请求 0**。
- 全库对账 `scripts/reconcile.mjs`：**0 条差异**（所有有流水的库存账面 = 最近流水 `qty_after`）。
- 主线门禁 `scripts/verify.sh`：新增 6.21~6.23 三环节与 V8 UI e2e，环节数 **26 → 29**，累计接口断言 **7602 → 8033**。
- 数据库：主库 `wms_warehouse` **162 表**、库存独立库 `wms_inventory` **16 表**、`schema_version` **27 条**；6 条 V8 菜单与角色授权同步，菜单不带版本前缀。

## 2. 迁移与服务

三份幂等迁移已应用（`bash scripts/db-migrate.sh`）：

| 迁移 | 变更 | 表/菜单 |
|---|---|---|
| `docs/sql/V8.0__org_pack_sn.sql` | `wms_org` 补列、`sys_user_org`、`wms_sku_pack_conv`、`wms_sn_rule`、3 条菜单 | +3 表 |
| `docs/sql/V8.1__doc_trace.sql` | 零 DDL，`schema_version` 记账 + 3 条按钮权限种子（810101~810103） | +0 表 |
| `docs/sql/V8.2__stocktake_diff_approval.sql` | `wms_stocktake_diff_reason` / `wms_stocktake_diff` / `wms_stocktake_adjust`、审批流 `wms_stocktake_diff`、2 条菜单 | +3 表 |

四模块 `mvn -o -q package -pl wms-master,wms-inbound,wms-outbound,wms-inventory -am -DskipTests` 0 error；按端口 PID 停旧服务后重启 `8142/8143/8144/8145`。

前端六页挂接与菜单归组（菜单不带版本前缀）：

| 路由 | 页面 | 业务域 |
|---|---|---|
| `/v80/org` | 组织主数据 | 基础资料 |
| `/v80/pack-conv` | 包装换算 | 基础资料 |
| `/v80/sn-rule` | 序列号规则 | 基础资料 |
| `/v81/trace` | 单据级追溯 | 运营总览 |
| `/v82/stocktake-diff` | 盘点差异审核 | 盘点与调拨 |
| `/v82/stocktake-reason` | 差异原因码配置 | 盘点与调拨 |

## 3. 接口 e2e 覆盖与不变量

- **V8.0（201/201）**：组织 CRUD / 默认唯一 / 引用拦截 / 单据归属落库 / 按 org fail-closed；`/internal/org/scope` 直连 8142 + HMAC 签名与篡改签名 403；包装换算三档兜底（SKU 专属 → SKU 0 通用 → `wms_pack_unit`）与主数据 `pack-conv/resolve` / 入库 `pack/preview` 双端同口径；SN 规则 MOD10/MOD0 与生成、分配、拣货/复核校验（少扫、多扫、重复、未登记、串 SKU、VOID、已绑他单全部拦截）；全程零库存数量写入。
- **V8.1（103/103）**：`meta` 口径与权限 fail-closed（补齐按钮级权限种子后受限角色可用）；入库 5 节点 / 出库 6 节点只读聚合；时间窗默认 90 天硬上限 180 天、节点上限 500/2000、单节点 SN 100；单据不存在或越权统一返回 `code=200` + `nodeCount=0` + `emptyReason` 避免越权探测；流水分页可选 `refOrderNo`/`txnType` 过滤；`readOnly=true`、零库存写入。
- **V8.2（127/127）**：原因码字典 CRUD / 启停；差异行生成与 `sync` 幂等、生成列 `diff_qty`；未审差异解冻与调账 `40821`、旧 `confirm` 守门 `40821`；审批流停用拦截；`REASONED→SUBMITTED→APPROVED/REJECTED` 状态机与审批轨迹；审核阶段 `inventoryWrites=0`、库存与流水不变；`diff/adjust` 解冻后经 `InventoryCoreService` 调库存并写 `ADJUST` 流水（`qty_after - qty_before = qty_change`）；报表 `dimension=REASON` 与 `summary.diffRate`。

## 4. UI 实机验证

- 页面巡检：65/65 页通过、70 张截图（新增 `docs/evidence/v8.0/` 3 张、`v8.1/` 1 张、`v8.2/` 2 张）；首轮冷启动 2 页加载超时， `--wait 6000` 后复跑全绿，另移除仅条件渲染的按钮断言。
- V8 UI 交互 e2e（`TOKEN=... node scripts/e2e-v80-ui.mjs`，**64/64**）：
  - V8.0：新增组织 → 落库校验；新增 SKU 换算行 12 → 折算 2 盒 = 24 件；新增 SN 规则 → 生成 2 个 SN → 分配 → 带入 → 校验通过，零库存写入。
  - V8.1：按入库单号查询链路，回显单号，零库存写入。
  - V8.2：生成差异行 → 打原因码 → 原因分布与差异率 → 提交审核；新增原因码并停用，状态落库核对。

## 5. 验证中发现并修复的真实缺陷

| # | 现象 | 根因 | 修复 |
|---|---|---|---|
| 1 | `V80MasterService#doc/bind` 500：`Incorrect integer value: 'admin' for column 'update_by'` | 单据表 `update_by` 为 `bigint`，服务写入用户名字符串 | 改写 `UserContext.getUserId()` |
| 2 | V8.1 受限角色查链路 403 | `sys_menu` 缺 `wms:v8.1:inbound`/`wms:v8.1:outbound` 按钮权限种子 | `V8.1__doc_trace.sql` 补 810102/810103 与角色授权 |
| 3 | `V82StocktakeDiffService` 多处 500：`Incorrect integer value: 'admin' for column 'create_by'/'update_by'` | 三张 V8.2 表审计列为 `bigint`，服务误写用户名 | 新增 `userId()` 并替换所有 `create_by/update_by`；保留 `submit_by/audit_by` 的 `varchar` 用户名语义 |
| 4 | 首次写端点响应缺 `replayed: false` | `idempotent()` 仅回放分支写 `replayed=true` | 首次结果补 `result.put("replayed", false)` 后再 `finish` |
| 5 | 审核通过后 `diff/adjust` 恒报 `40821`「还有 2 条未审核完成」 | 复用 `pendingDiffCount`（含「已通过未调整」的 APPROVED 行） | 拆出 `unreviewedDiffCount`（仅 `NEW/REASONED/SUBMITTED`）；`pendingDiffCount` 保留给解冻与旧确认守门 |
| 6 | `diff/adjust` 500：`Unknown column 'ref_no'`、`Unknown column 'inventory_id'` | 流水表实际列为 `ref_order_no`，按库存维度键定位而非 `inventory_id` | `V82InvBridge.adjustTxnExists` 改按 `ref_order_no` + 仓/货主/SKU/库位/批次判重，并同步修正设计文档列名 |
| 7 | 冻结锁解冻报「锁定量不足 20」 | e2e 夹具库存行 `qty_locked=0` 与锁行 `locked_qty=20` 不一致 | 夹具补齐 `qty_locked=20`；同时确认解冻会写 1 条 `UNLOCK` 流水（`qty_change=0`） |

## 6. 回填清单

- `scripts/verify.sh`：新增 6.21~6.23 环节、8.5 UI 文案与 V8 UI e2e 调用。
- `scripts/ui-check-pages.mjs`：登记 V8 六页，`65/65` 页巡检。
- `scripts/e2e-v80-ui.mjs`：新增 V8 六页 UI 交互 e2e。
- 门面与文档：`README.md`、`README.en.md`、`docs/VERIFICATION.md`、`docs/VERIFICATION-V8.md`、`docs/CHANGELOG.md`、`docs/ARCHITECTURE.md`、`docs/requirements/WMS-功能清单-业务域版.md`、三份 V8 设计文档实施状态。
