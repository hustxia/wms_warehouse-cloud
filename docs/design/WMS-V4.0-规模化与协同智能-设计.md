# WMS-V4.0 规模化与协同智能 设计

> 日期：2026-12-29　依据：`docs/requirements/WMS-V4.0-版本需求.md`（F-01~F-10）
> 迁移：`docs/sql/V4.0__multi_owner_scale.sql`（13 张新表 + 2 处非破坏补列 + 三货主种子，已实跑且重跑 SKIP）
> 基线：V3.3 已交付（e2e 1481/1481、`verify.sh --ci` 13 环节全绿）。本版不改 V1.0~V3.3 任何端点契约与状态机。

## 1. 口径假设与边界

依据需求 §8 的默认建议与当前基线：

| 项 | 口径 |
|---|---|
| 版本跨越 | V1.2/V2.0/V3.1/V3.2/V3.3 已交付，V4.0 在其上增量；F-07 的签名/回传已由 V3.3 落地，本版补限流与调用日志 |
| org 与货主 | `wms_org` 只表达运营方组织树，货主不属于 org 树 |
| SN 启用 | 按 SKU 开关（`wms_sku.is_serial`），SN 表只登记启用 SKU |
| 货主用户 | 种子三货主 2001/2002/2003 与三用户 `owner_a/owner_b/owner_c`，密码同 admin123；绑定独立角色 `owner_operator`(4) 仅授 V4.0 权限点，不削弱既有 `warehouse_operator`(3)；`admin` 全货主直通 |
| 兼容 | 无 `sys_user_owner` 授权行的用户 fail-closed（无权访问业务货主数据）；后台系统态（无登录用户）放行，保证补偿链路可用 |

## 2. 模块与路由归属

所有 V4.0 端点挂在**既有网关路由前缀**下，不改 `wms-gateway` 路由表：

| 功能 | 服务 | 端点前缀 | 新表（主库 `wms_warehouse`） |
|---|---|---|---|
| F-01 货主强隔离 | `wms-common` + `wms-inventory` | `/wms_inventory/v4/owner-scope/**` | `sys_user_owner`、`wms_org`、`wms_owner_quota` |
| F-02 outbox 补偿与死信 | `wms-inventory` | `/wms_inventory/v4/outbox/**`、`/dead-letter/**` | `wms_outbox_message`、`wms_dead_letter` |
| F-03 PDA 离线补传 | `wms-pda` | `/pda/v4/offline/sync` | 复用 `wms_request_log`、`wms_pda_check_record` |
| F-04 追溯与 SN | `wms-inventory` | `/wms_inventory/v4/trace/**`、`/sn/**` | `wms_sn_registry`（链路从流水+单据还原） |
| F-05 计费账单 | `wms-inventory` | `/wms_inventory/v4/billing/**` | `wms_billing_rule`、`wms_bill`、`wms_bill_item` |
| F-06 上架/补货建议 | `wms-inventory` | `/wms_inventory/v4/advice/**` | `wms_putaway_advice` |
| F-07 开放 API 限流 | `wms-outbound` | `/open/api/v1/**` 加固 | `wms_api_app`、`wms_api_call_log` |
| F-08 多维看板 | `wms-inventory` | `/wms_inventory/v4/dashboard/**` | 无（同源聚合） |
| F-09 质检与合规 | `wms-inventory` | `/wms_inventory/v4/qc/**` | `wms_qc_hold` |
| F-10 权限与审计 | `wms-common` + `wms-inventory` | `/wms_inventory/v4/audit/**` | 复用 `sys_oper_log`、`wms_api_call_log` |

**为什么 V4.0 业务集中在 wms-inventory**：库存唯一入口 `InventoryCoreService` 在本进程内，outbox 与库存同事务提交才能「本地成功必有消息」；追溯/看板/账单的计费基数一律来自 `wms_inventory.wms_inventory` 快照与 `wms_inventory_txn` 流水，同进程聚合保证「口径同源」，不从单据表拼第二种口径。V4.0 新表全在主库，Service 标 `@DS("master")`，用 `wms_inventory.` 跨库限定读库存域；**唯一例外是 `V40QcService`**：它跨主库管控单与 `@DS("inv")` 库存核心写，禁止加 `@DS("master")` 与 `@Transactional`，否则动态数据源会沿用外层主库连接导致库存表落到主库（按 V3.2 `V32AdjustService` 先库存后主库的两段式口径）。

## 3. 关键设计

### F-01 货主强隔离
- `UserContext` 增 `ownerIds`（授权货主集合）与 `ownerAll`（超管/系统态直通）。
- `AuthContextFilter` 在token校验通过后加载 `OwnerScopeGuard.resolve(username)`：`admin` 角色 → `ALL`；否则读 `sys_user_owner`，无行 → 空集。
- `OwnerScopeGuard.assertOwnerAllowed(ownerId)`：系统态（`username==null`）放行；`ownerAll` 放行；否则要求 `ownerId ∈ ownerIds`，越权抛 `BusinessException(FORBIDDEN/40001, "无权访问该货主资源")`。
- `InventoryCoreServiceImpl` 所有 6 个写方法入口调用该守卫（`increaseOnHand` 校验 `key.ownerId`，其余校验目标库存行 `inv.ownerId`），保证任何绕过 Controller 的库存写入也过货主门。
- `wms_inventory` 唯一键 `uk_inv` 本就是五维「仓库×货主×SKU×库位×批次」，同仓同库位同 SKU 同批次不同货主天然两条独立记录，流水独立、恒等式独立。

### F-02 outbox 与死信
```
业务写库存(同事务) ──► wms_outbox_message(PENDING, 唯一键 event_type+biz_key)
                              │
                  compensate(): PENDING/FAILED 且 next_retry_at<=NOW()
                              ├─ 成功 ──► SENT + sent_at
                              └─ 失败 ──► attempt+1；attempt<max_attempt 按 [1,5,15,60,360] 分钟退避
                                          否则 ──► DEAD + 写 wms_dead_letter(OPEN)
人工重放死信 ──► 保留原 biz_key/幂等键，重置 PENDING、attempt=0，死信置 REPLAYED
```
补偿由内部端点 `/internal/v4/outbox/compensate` 与 `/wms_inventory/v4/outbox/compensate` 共用同一 service；`reconcile.mjs` 在补齐前后分别可见差异与归零。

### F-03 PDA 离线补传
`POST /pda/v4/offline/sync` 入参 `{actions:[{action, requestId, ...payload}]}`，按序调用 `PdaOperationService.receive/putaway/pick/check/ship`——这些方法已接 `WmsIdempotentService` 的 `requestId` 幂等回放。逐条捕获业务异常，返回 `{total, succeeded, replayed, failed, results[]}`，失败项进入终端待处理队列，不静默丢弃、不写半条流水。

### F-04 全链路追溯与 SN
- 正向：`trace/forward` 按 `(ownerId, batchNo[, skuId])` 从 `wms_inventory_txn` 取全部变动序列，关联 `wms_inbound_order`/`wms_outbound_order`/`wms_shipment` 还原「来料批次→入库单→库位→出库单→客户/运单」，上游单据已逻辑删时标注 `来源单据已删除`，不出现断链空白。
- 反向：`trace/backward` 按出库单号/运单号反查领用批次与供应商来源，逐节给出单据号、数量、时间、库位。
- `trace/recall-export`：导出召回清单 CSV（UTF-8 BOM + CRLF）。
- `wms_sn_registry.sn_code` 唯一约束拦截重复入库与同 SN 双库位；状态机 `IN_STOCK → IN_TRANSIT → OUTBOUND`，禁止非法跳转。

### F-05 计费与账单
- 规则列转行 `wms_billing_rule(owner_id, fee_type, unit_price, calc_mode)`；`owner_id=0` 为通用规则，货主专属规则优先。
- `billing/generate`：`(ownerId, periodStart, periodEnd, requestId)` 幂等。计费基数严格取自账期内流水与期末在库快照：
  - `STORAGE`：逐日快照件·天近似为期末在库量 × 账期天数（口径同源说明写入 `source_ref`）
  - `OPERATION` / `CONSUMABLE`：账期内 `wms_inventory_txn` 的收货/上架/拣货/发运流水绝对量
  - 未完结单据不计入当期账单（只统计流水已完成动作）
- `confirm` 置 `CONFIRMED`；`void` 置 `VOID` 并逻辑删明细，允许同账期重出（`uk_bill_period` 含 `deleted`）。

### F-06 建议与执行分离
`advice/generate` 只写 `wms_putaway_advice(SUGGESTED)`：按 `wms_location` 空闲容量与库区类型推荐上架库位、按低于安全库存推荐补货来源库位。**不产生任何库存变动**。`advice/{id}/confirm` 由人填写 `actualLocationId`，与建议不同则必填 `overrideReason`，状态置 `CONFIRMED/OVERRIDDEN` 并留审计。

### F-07 开放 API 限流与审计
`OpenApiRateGuard` 在 `OpenApiVerifier` 验签之后按 `wms_api_app.rate_limit_per_min` 统计近 60 秒 `wms_api_call_log`：超限返回 HTTP 429（记录调用日志，不影响 `/internal/**`）；同时校验 `owner_scope` 允许的货主集合。

### F-08/F-09/F-10
- `dashboard/owner`：`on_hand/available/allocated/locked`、`in_transit`（在途）、效期分布、库龄、周转率、呆滞预警均从库存快照与流水聚合，支持按 `ownerId/warehouseId/skuId` 下钻。
- `qc/hold`：质检不合格隔离库位、批次冻结/解冻审批、临期自动锁定（写入 `wms_qc_hold` 并调用 `InventoryCoreService.lock/unlock`，仍守唯一入口）。
- `audit/page`：按货主检索 `sys_oper_log` 与 `wms_api_call_log`；权限点由 `V40ApiPerms` 统一注册，fail-closed。

## 4. 接口契约（摘要）

| 方法 | 路径 | 权限点 | 说明 |
|---|---|---|---|
| POST | `/wms_inventory/v4/owner-scope/page` | `wms:v4:dashboard` | 货主范围库存分页（越权 403） |
| POST | `/wms_inventory/v4/outbox/enqueue`、`/page`、`/compensate` | `wms:v4:outbox` | outbox 入队/分页/补偿 |
| POST | `/wms_inventory/v4/dead-letter/page`、`/dead-letter/{id}/replay` | `wms:v4:outbox` | 死信查询/重放 |
| POST | `/wms_inventory/v4/trace/forward`、`/trace/backward` | `wms:v4:trace` | 正反向全链路追溯 |
| GET | `/wms_inventory/v4/trace/recall-export` | `wms:v4:trace` | 召回清单 CSV |
| POST | `/wms_inventory/v4/sn/register`、`/sn/page`、`GET /sn/{snCode}` | `wms:v4:trace` | SN 登记与查询 |
| POST | `/wms_inventory/v4/billing/generate`、`/billing/page`、`/billing/{id}/confirm`、`/billing/{id}/void` | `wms:v4:billing` | 出账/确认/冲红 |
| GET | `/wms_inventory/v4/billing/{id}/export` | `wms:v4:billing` | 账单明细 CSV |
| POST | `/wms_inventory/v4/advice/generate`、`/advice/page`、`/advice/{id}/confirm` | `wms:v4:advice` | 建议生成/人工确认或覆盖 |
| GET | `/wms_inventory/v4/dashboard/owner` | `wms:v4:dashboard` | 多维经营看板 |
| POST | `/wms_inventory/v4/qc/hold`、`/qc/approve/{id}`、`/qc/page` | `wms:v4:qc` | 质检/冻结/审批 |
| POST | `/wms_inventory/v4/audit/page` | `wms:v4:owner` | 按货主审计检索 |
| POST | `/pda/v4/offline/sync` | `wms_warehouse_pda:operation` | PDA 离线队列批量补传 |

## 5. 验证计划

1. 迁移幂等：`db-migrate.sh` 重跑 0 变更；`schema_version` 10 条，主库 67 表。
2. 后端全量编译 8 模块、前端 `npm run build`。
3. e2e 新增 V4.0 断言块（三货主不串账、越权 403/40001、outbox 补偿与死信、离线重复 requestId 不重复流水、正反向追溯不断链、SN 唯一约束、账单幂等/冲红重出、建议覆盖审计、质检冻结、500 并发防超卖），总数只增不减。
4. `reconcile.mjs` 扩展「货主 × 仓库 × SKU × 批次」四维增量对账，`--selftest` 与全库 0 差异。
5. `verify.sh --ci --skip-build --with-ui` 全绿（含 UI 新增 V4.0 页面、备份演练与负向验证）。

## 6. 验证记录（S8 实测回填，2026-12-29）

| 环节 | 命令 | 实测结果 |
|---|---|---|
| 迁移幂等 | `bash scripts/db-migrate.sh` | 本次执行 0 个、跳过 10 个；`schema_version` 10 条，主库 67 表、库存库 9 表、主库残留库存域表 0 |
| 后端编译 | `/c/dev/maven/bin/mvn clean package -DskipTests` | 8 模块 BUILD SUCCESS |
| 前端构建 | `npm run build -- --dest dist-v40` | DONE Build complete（42s） |
| 基线回归 | `node scripts/e2e-cloud.mjs` | **1482/1482**（含 V1.0~V3.3 与 100/150 并发） |
| V4.0 验收 | `node scripts/e2e-v40.mjs` | **1781/1781**（F-01~F-10、三货主隔离、200 次离线补传回放、500 并发成功 100/拒绝 400/流水 100） |
| 四维对账 | `node scripts/reconcile.mjs --selftest && node scripts/reconcile.mjs` | 造差异→冲销幂等→0 条差异；全库 0 条差异 |
| UI 实机 | `verify.sh --ci --skip-build --with-ui` | **16/16 页通过、21 张截图**（新增 V4.0 三页，console 零 error，PDA 390px） |
| 备份与负向 | 同上 | 备份→破坏被发现→恢复→对账 0 差异；故意改错断言门禁非零退出 |
| 门禁汇总 | `bash scripts/verify.sh --ci --skip-build --with-ui` | **VERIFY PASS，14 环节全绿**，耗时 478s |

**验证期间发现并修复的真实缺陷**（均非断言口径问题）：

1. `V40DashboardService` Java 文本块结尾 `WHERE ` 尾随空格被 javac 剥离，拼接后变成 `WHEREi.deleted = 0` / `0GROUP BY`；4 处改为显式 `" " + where + "\n"`。
2. `appendOwnerCond` 对已有货主授权的用户「静默收窄」忽略显式 `ownerId`，掩盖越权请求；改为先 `assertQueryAllowed` 再拼接。
3. `V40QcService` 误加 `@DS("master")` + `@Transactional`，导致库存核心 `@DS("inv")` 失效、SQL 落到主库；按 V3.2 `V32AdjustService` 两段式口径移除跨库事务，先锁库存再落主库管控单。
4. `V40BillingService.voidBill` 只允许 DRAFT 冲红，与「确认后可冲红重出」口径冲突；扩展为 DRAFT/CONFIRMED 均可冲红。
5. `V40DashboardService.auditPage` 只查 `wms_api_call_log`（owner_id 为空），漏掉建议覆盖与质检审批；改为三源 union，并补 `apiPath` 别名供前端表格展示。
6. `OpenApiRateGuard` 在验签器前返 401，破坏 V3.3「缺签名头 HTTP 200 + 业务码」契约；改为只做限流与日志，鉴权交还 `OpenApiVerifier`。
7. 独立角色 `owner_operator`(4) 授予 V4.0 权限点，不削弱既有 `warehouse_operator`(3)；新增货主用户绑定该角色。

**已知边界（与需求原文的差异，后续版本继续）**：本版货主强隔离落在库存域与 V4.0 端点（`sys_user_owner` + `OwnerScopeGuard`），`wms_inbound_order` / `wms_outbound_order` 等 V1.0~V3.3 单据表尚未补 `owner_id` 单据级隔离；F-02 的故障注入采用 outbox `simulateFail` + 退避 + 死信重放，未做真实「库存服务宕机 30s」进程级演练。
