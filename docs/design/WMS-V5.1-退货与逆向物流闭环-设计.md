# WMS V5.1 退货与逆向物流闭环 设计

> 关联需求：`docs/requirements/WMS-V5.1-退货与逆向物流闭环-需求.md`
> 实现计划：`docs/plans/WMS-V5.1-实现计划.md`
> 迁移脚本：`docs/sql/V5.1__reverse_logistics.sql`
> 版本：v1.0　日期：2026-12-30

## 1. 口径假设与边界

1. **逆向独立成链**：退货预约（RMA）→ 退货收货单 → 质检判定 → 分流上架 → 报废/换货处置，四张新表全部落在 `wms_inventory` 库；**绝不写采购入库单 `wms_inbound_order`**，不污染采购入库统计。
2. **库存守恒**：`wms_inventory` / `wms_inventory_txn` 的唯一写入口始终是 `InventoryCoreService`。V5.1 只新增流水类型 `RETURN_IN`、`SCRAP_OUT`、`EXCHANGE_OUT` 与 `QC_FAIL` 冻结，不新增任何直接改数量的 SQL。
3. **一次收货一次处置**：`wms_return_disposal` 对 `receipt_id` 唯一。收货单在质检后一次性全额上架（良品→良品库位，不良品/待报废→不良品库位并冻结），随后一次性全额报废或换货；拆批处置留待后续版本扩展。
4. **货主强隔离**：四张表均含非空 `owner_id`；写操作 `assertOwnerAllowed`（40001），读查询走 `allowedOrNull()` 收窄 + `assertQueryAllowed`（403）；`V51ApiPerms` 全量注册、fail-closed。
5. **状态跃迁**：一律条件 `UPDATE ... WHERE id=? AND status=期望值`，校验影响行数 = 1，避免并发下重复推进。

## 2. 模块与路由归属

| 层 | 归属 | 说明 |
|---|---|---|
| 后端服务 | `wms-inventory` / `V51ReturnService` | `@DS("inv")` + 单库本地事务；主数据只读 `wms_warehouse.xxx` |
| 控制器 | `wms-inventory` / `V51Controller` | 路径 `/wms_inventory/v51/**`，网关已有 `/wms_inventory/**` 前缀，无需改路由 |
| 权限 | `wms-common` / `V51ApiPerms` | `wms:v5:rma` / `wms:v5:receipt` / `wms:v5:disposal` |
| 前端 | `wms-web/src/views/v51/{request,receipt,disposal}.vue` | 菜单业务域「逆向物流」登记在 `src/router/menu-groups.js` |

## 3. 表结构（S2 实测）

DDL 完整定义见 `docs/sql/V5.1__reverse_logistics.sql`；均为 `CREATE TABLE IF NOT EXISTS`，含 `id / deleted / create_by / create_time / update_by / update_time`，`utf8mb4`。

| 表（库） | 关键列 | 种子实测 `COUNT(*)` |
|---|---|---|
| `wms_inventory.wms_return_reason` | `reason_code` 唯一、`reason_name`、`category` | 8 |
| `wms_inventory.wms_return_request` | `rma_no`、`owner_id`、`source_order_no`、`return_type`、`plan_qty`、`reason_code`、`status`、`request_id` | 3 |
| `wms_inventory.wms_return_receipt` | `receipt_no`、`rma_id` 唯一、`owner_id`、`received_qty`、`qc_result`、`good_location_id`、`bad_location_id`、`inventory_id`、`status` | 1 |
| `wms_inventory.wms_return_disposal` | `disposal_no`、`receipt_id` 唯一、`disposal_type`、`qty`、`location_id`、`inventory_id`、`txn_type` | 0 |

主库种子：货主 `3001`、仓库 `4201`（V5.1 逆向退货仓）、库区 `420101`、库位 `420101`（良品 `V51-R-GOOD`）/ `420102`（不良品 `V51-R-BAD`）/ `420103`（待报废 `V51-R-SCRAP`）、`sys_menu` 500501~500503 并授予 role 2/3/4。

迁移执行：`bash scripts/db-migrate.sh` → `本次执行 1 个迁移，跳过 11 个`；重跑 → `本次执行 0 个迁移，跳过 12 个`（幂等）。

## 4. 功能设计（S3）

| 编号 | 功能点 | 页面/位置 | 字段与操作 | 状态流转 | 验收标准 |
|---|---|---|---|---|---|
| F-01 | 原因码字典 | meta / 报表 | 8 条原因码下拉与统计 | — | 下拉穷举，统计按码汇总 |
| F-02 | 退货预约 | `/v51/request` 新建弹窗 | ownerId、sourceOrderNo、returnType、warehouseId、skuId、batchNo、planQty、reasonCode、expectedAt、requestId | → CREATED | 必填校验 + 幂等重放 |
| F-03 | 审核/拒绝/取消 | `/v51/request` 行操作 | 审核/拒绝原因 | CREATED→APPROVED/REJECTED/CANCELLED | 重复审核被拒 |
| F-04 | 退货收货 | `/v51/receipt` 新建弹窗 | rmaNo、receivedQty、goodLocationId、badLocationId | 预约 APPROVED→RECEIVED；收货单 → RECEIVED | 实收 ≤ 计划；不写采购入库单 |
| F-05 | 质检判定 | `/v51/receipt` 质检弹窗 | qcResult(GOOD/DAMAGED/SCRAP)、qcNote | RECEIVED→QC_DONE | 枚举下拉，非法值 40001 |
| F-06 | 分流上架 | `/v51/receipt` 上架按钮 | 自动按 qcResult 选良品/不良品库位 | QC_DONE→PUTAWAY | 产生 RETURN_IN 流水；DAMAGED/SCRAP 附加 QC_FAIL LOCK 流水 |
| F-07 | 退货报废 | `/v51/disposal` 报废弹窗 | disposalType=SCRAP、qty、reason | PUTAWAY→SCRAPPED | 产生 SCRAP_OUT 流水，库存减少 |
| F-08 | 换货出库 | `/v51/disposal` 换货弹窗 | disposalType=EXCHANGE、qty、reason | PUTAWAY→EXCHANGED | 产生 EXCHANGE_OUT 流水，良品库存减少 |
| F-09 | 逆向追溯与原因码报表 | `/v51/disposal` 追溯区/报表卡 | rmaNo/sourceOrderNo/batchNo 查询；reasonCode 汇总 | — | 串联四表与库存流水，原因码统计数量正确 |
| F-10 | 单据级货主隔离 | 全端点 | ownerScopeGuard + V51ApiPerms | — | 读 403、写 40001、未注册端点拒绝 |

### 页面结构
- 退货预约：查询（单号/货主/状态/退货类型）+ 表格（RMA 号、货主、原出库单、类型、SKU/批次、计划量、原因码、状态）+ 按钮（新建预约、审核、拒绝、取消）
- 退货收货：查询（收货单号/RMA/状态/质检结果）+ 表格（收货单号、RMA、货主、实收、质检结果、上架量、状态）+ 按钮（收货登记、质检判定、上架）
- 逆向处置：查询（处置单号/类型/货主）+ 原因码报表卡 + 逆向追溯卡 + 按钮（报废处置、换货出库、追溯）

### 效果图
- [`ui/WMS-V5.1-逆向物流.html`](ui/WMS-V5.1-逆向物流.html)
- 确认状态：随本版本全栈交付一并确认（2026-12-30）

## 5. 接口契约（S5）

统一前缀 `/wms_inventory/v51/**`，统一响应 `{code,msg,data}`，Long ID 一律字符串下发。

| 接口 | 方法 | 路径 | 请求体 | 响应 |
|---|---|---|---|---|
| 元数据 | GET | `/v51/meta` | — | `{owners,warehouses,locations,skus,reasons}` |
| 创建预约 | POST | `/v51/request/create` | `{ownerId,sourceOrderNo,returnType,warehouseId,skuId,batchNo,planQty,reasonCode,expectedAt,requestId}` | `{id,rmaNo,status,...}` |
| 审核 | POST | `/v51/request/approve` | `{id}` | `{id,rmaNo,status}` |
| 拒绝 | POST | `/v51/request/reject` | `{id,closeReason}` | `{id,rmaNo,status}` |
| 取消 | POST | `/v51/request/cancel` | `{id,closeReason}` | `{id,rmaNo,status}` |
| 预约分页 | POST | `/v51/request/page` | `{pageNum,pageSize,rmaNo,ownerId,status,returnType}` | `{total,records}` |
| 预约详情 | GET | `/v51/request/{id}` | — | 预约行（Long→String） |
| 收货登记 | POST | `/v51/receipt/create` | `{rmaNo, receivedQty, goodLocationId, badLocationId}` | `{id,receiptNo,status,...}` |
| 质检判定 | POST | `/v51/receipt/qc` | `{id, qcResult, qcNote}` | `{id,receiptNo,qcResult,disposition}` |
| 分流上架 | POST | `/v51/receipt/putaway` | `{id}` | `{id,receiptNo,inventoryId,putawayQty,lockedQty}` |
| 收货分页 | POST | `/v51/receipt/page` | `{pageNum,pageSize,receiptNo,rmaNo,ownerId,status,qcResult}` | `{total,records}` |
| 收货详情 | GET | `/v51/receipt/{id}` | — | 收货行（Long→String） |
| 报废/换货处置 | POST | `/v51/disposal/create` | `{receiptId, disposalType, qty, reason}` | `{id,disposalNo,txnType,qty}` |
| 处置分页 | POST | `/v51/disposal/page` | `{pageNum,pageSize,disposalNo,ownerId,disposalType}` | `{total,records}` |
| 逆向追溯 | GET | `/v51/trace` | `?rmaNo=&sourceOrderNo=&batchNo=` | `{request,receipt,disposals,txns}` |
| 原因码报表 | POST | `/v51/report/reason` | `{ownerId}` | `{rows:[{reasonCode,reasonName,requests,qty}],totalQty}` |

## 6. 设计决策记录（S4）

- 参考现有 V4.1 页面视觉基调（Element UI、白卡片 + 浅灰底、状态 Tag、表格 + 查询区），不引入新主题 token、不硬编码冲突色值。
- 三页采用「状态机操作按钮靠前、逆向追溯与原因码统计同屏」的信息架构：逆向业务用户最常问的是「退了什么、为什么退、最终怎么处理」，故把追溯与原因码报表放在处置页而非隐藏到新页面。
- 效果图按 `impeccable` 的「克制、层级清晰、避免泛 AI 渐变」方向设计，配色沿用项目既有 Element UI 语义色；未加载 `ui-ux-design-pro` 选型库（项目已有 token 约束，不需要额外色板）。

## 7. 验证记录（S8 实测回填，2026-12-30）

| 层 | 命令 / 证据 | 实测结果 |
|---|---|---|
| 迁移幂等 | `bash scripts/db-migrate.sh`（连跑两次） | 首跑执行 1 个迁移，重跑执行 0 个；`COUNT('reason')=8 / request=3 / receipt=1 / disposal=0`，四张表与种子一次到位 |
| 后端编译 | `mvn -q package -DskipTests` | 全模块编译打包通过（`wms-common` / `wms-inventory` 含新增 `V51ApiPerms`、`V51ReturnService`、`V51Controller`） |
| 后端 e2e | `node scripts/e2e-v51.mjs` | **183/183** 断言通过：F-01 预约状态机与幂等、F-02 独立收货不写 `wms_inbound_order`、F-03 质检分流（GOOD 上架 / BAD 上架即 `LOCK` 冻结）、F-04 报废先 `UNLOCK` 再 `SCRAP_OUT`、F-05 换货 `EXCHANGE_OUT`、F-06 逆向全链路追溯、F-07 原因码报表、F-08 越权 403/40001、F-09 库存守恒恒等式（`qty_on_hand = Σ qty_change`）、F-10 收尾；夹具自建自清 |
| 前端构建 | `npx vue-cli-service build --dest dist-v51-check` | 生产构建 DONE，无 error |
| 页面静态走查 | `node scripts/ui-check-pages.mjs` | **22/22 页面** console error 0、JS 异常 0、HTTP >= 400 0；截图 **27 张**，V5.1 三页落盘 `docs/evidence/v5.1/`（退货预约 / 退货收货与质检 / 逆向处置与追溯） |
| 页面交互 | `node scripts/e2e-v51-ui.mjs` | **64/64** 断言通过：真浏览器点通三页全状态机「预约创建→审核→收货登记→质检分流→上架→报废/换货处置→追溯与原因码报表」；夹具自建自清 |
| 全量回归 | `bash scripts/verify.sh --ci --skip-build --with-ui` | **通过环节 16，耗时 728s，VERIFY PASS**：`e2e-cloud` 1499/1499、`e2e-v40` 1789/1789、`e2e-v41` 222/222、`e2e-v51` 183/183、四维对账 0 差异、备份演练通过、负向验证有效、UI 22/22 页 + V4.1 33/33 + V5.1 64/64 |

实测中发现并修复的问题（均已沉淀坑库）：

1. `e2e-v51-ui.mjs` 的 `cleanup()` 按 `batch_no = '${BATCH}'` 精确匹配，而夹具批次带 `-GOOD/-BAD` 后缀 → 4 轮交互夹具残留 8 条收货单 / 12 条预约，导致后续 `e2e-v51` 分页断言「3 条实际 11 条」失败；改为 `batch_no LIKE '${BATCH}%'` 并清理历史残留后，分页断言同时改为带条件过滤（按 `rmaNo` / `disposalNo` 命中 1 条），不再依赖环境干净度。
2. Element UI `el-table` 固定列（`fixed="right"`）会把操作列渲染到独立的 table 节点，e2e 用 `row.querySelectorAll('button')` 找不到「审核」按钮；三页去掉 `fixed="right"`。同时确认这是测试可访问性约束而非视觉回退。
3. `mysql` CLI 输出带 CRLF，`.split('\n')` 后元素尾部带 `\r`，导致 `includes('420101:20.000:0.000')` 假失败；统一改为 `.split(/\r?\n/).map(x => x.trim()).filter(Boolean)`。
4. `V51ReturnService` 中 `one()` 辅助方法误写 `private static`，静态上下文引用非静态 `jdbcTemplate` 编译失败；去掉 `static` 后通过。
5. `meta()` 返回的 `reasons` 未走 `camelList`，前端/断言取不到 `reasonCode` 字段；统一改为 `camelList(reasons)`，与其余实体保持同一序列化口径。

## 8. 修订记录

| 日期 | 版本 | 变更点 |
|---|---|---|
| 2026-12-30 | v1.0 | 初稿：S0 检索对齐、S1 需求、S2 表结构与种子、S3 功能设计、S5 接口契约、S4 效果图决策 |
| 2026-12-30 | v1.1 | 回填 S8 七层验证实测记录（迁移幂等 / 编译 / e2e 183 / 交互 64 / UI 22 页 / 门禁 16 环节 728s）与 5 项实测修复；新增 `scripts/e2e-v51.mjs`、`scripts/e2e-v51-ui.mjs` 接入 `verify.sh` |
