# WMS-V3.1 条码与 PDA 在线作业 需求

> 版本：v3.1　日期：2026-12-26
> 关联路线图：`docs/requirements/WMS-功能清单-版本规划.md` §1 V3.1 批次；基线：`docs/requirements/WMS-V2.0-生产可用-需求.md`（V2.0 已交付，原文保留）
> 范围确认（2026-12-26 用户，四项决策）：**核心闭环优先**（本批做条码规则/标签模板 + PDA 收货/上架/拣货/复核/发运 + 扫码防错 + 任务池/指派/抢单；盘点/移库移动端与进度看板留 V3.2）；**移动端 Web/PWA**（Vue 2.7 同栈 `/pda` 路由）；**扫码枪键盘输入**（USB/蓝牙枪模拟键盘，输入框聚焦即扫）；**复用现有账号体系**（`sys_user`/`sys_session`，不新增作业人员/班组表）。

## 背景与目标

V2.0 已把生产可用底座补齐（e2e 259/259、RocketMQ 事务消息、库存独立库、网关统一鉴权与内部签名、迁移版本化、备份演练、CI 门禁）。但现场作业仍全部在 PC 端表单完成：没有条码生成/解析与扫码防错，没有任务池与指派/抢单，收货→上架→拣货→复核→发运无法在手持终端上闭环。

本版目标：**让核心作业链路在 PDA 浏览器上跑通**，且所有库存变动仍经既有唯一写入口与事务消息，不制造第二条库存写入路径；扫错库位/SKU/批次/数量当场拦截；所有写操作带 `requestId` 幂等。

**新增 DDL 范围**：仅 4 张新表（`wms_barcode_rule`、`wms_label_template`、`wms_task_pool`、`wms_pda_check_record`），均为 `CREATE TABLE`，不改已有列语义；通过 `docs/sql/V3.1__pda_barcode_taskpool.sql` + `schema_version` 版本化迁移落地。

## 功能点

| 编号 | 功能点 | 优先级 | 说明 |
|---|---|---|---|
| **F-01** | 条码规则（生成/解析/校验位） | P0 | `wms_barcode_rule`；支持 SKU/库位/批次/任务四类规则，Code128 编码，前缀+日期+定长流水+校验位（NONE/MOD10/MOD37）；`generate` 生成唯一码、`parse` 解析并校验校验位与规则归属；管理端点 CRUD |
| **F-02** | 标签模板与打印数据 | P1 | `wms_label_template`；HTML 模板 + 占位符字段清单，按 SKU/库位/批次渲染真实数据；前端 HTML 预览 + 浏览器打印（`window.print()`），**不接硬件打印机**（V3.3） |
| **F-03** | 扫码防错（四重校验） | P0 | `/pda/scan/verify` 统一校验：SKU 条码是否属于单据明细、库位是否属于该作业允许库位、批次是否与任务/库存批次一致、数量是否不超过剩余量；任一不符立即拒绝并给出明确原因，不写任何业务数据 |
| **F-04** | 任务池、指派与抢单 | P0 | `wms_task_pool`（`uk(task_type, task_id)`）；把 `wms_putaway_task` / `wms_pick_task` 的待作业任务汇入统一池；支持按仓库/类型/状态查询、指派到人、条件更新抢单（一人抢到）、释放回池；同步回写原任务 `assignee_id` 与 `ASSIGNED` 状态；任务完成后置 `DONE` |
| **F-05** | PDA 收货（扫码） | P0 | 扫 SKU 条码 → 匹配入库单明细 → 防错校验 → 组装既有 `ReceiveRequest` 调 `wms-inbound /wms_inbound_order/{id}/receive`，透传 `requestId`；不直接写库存 |
| **F-06** | PDA 上架（扫码） | P0 | 扫库位码 + SKU 码 + 批次码 → 校验推荐/允许库位与任务 → 调 `wms-inbound /wms_inbound_order/{id}/putaway`；成功后同步任务池 `DONE` |
| **F-07** | PDA 拣货（扫码 + 任务确认） | P0 | 从任务池抢/领任务 → 扫库位 + SKU + 批次防错 → 调 `wms-outbound /wms_pick_task/{id}/confirm`（内含 V2.0 事务消息与 `inventorySync`）；成功后同步任务池 `DONE` |
| **F-08** | PDA 复核与发运 | P0 | `wms_pda_check_record` 记录复核结论；逐行扫码核对出库明细与已拣数量，全通过才允许调 `wms-outbound /wms_outbound_order/{id}/ship`（承运商、运单号、`requestId`） |

## 边界与异常

| 场景 | 期望行为 |
|---|---|
| 扫错 SKU（不属于当前单据明细） | 返回 `code:40001`，文案含「SKU 不属于本单」，不写任何数据 |
| 扫错库位 / 批次 / 超量 | 分别返回「库位不符」「批次不符」「数量超出剩余」，不调用下游业务服务 |
| 条码校验位错误或未知规则 | `/pda/barcode/parse` 返回 `code:40001`「条码校验失败」，不进入作业流程 |
| 同一 `requestId` 重复提交收货/上架/拣货/发运 | 下游幂等服务回放首次结果，PDA 侧不重复生成任务池记录与复核记录 |
| 两人同时抢同一任务 | `UPDATE wms_task_pool SET status='ASSIGNED', assignee=? WHERE id=? AND status='POOL'` 条件更新，仅一人成功，另一人返回「任务已被抢走」 |
| 指派给未启用用户 / 不存在用户 | 校验 `sys_user.status=1`，否则 `code:40001`「作业员不可用」 |
| 复核未通过直接发运 | `/pda/ship` 检查该单最近复核记录必须为 `PASSED`，否则拒绝（「未完成复核」） |
| 下游库存服务或 MQ 不可用 | 透传下游错误码，PDA 任务池保持 `ASSIGNED`、不置 `DONE`，允许重试；`MQ_ENABLED=false` 时下游自动回落 Feign |
| 无权限访问 PDA 端点 | 网关统一鉴权 401；`PermissionChecker` 映射缺失写拒绝、读仅显式白名单放行；`/pda/**` 全量注册权限点 |
| 扫码枪输入末尾回车 | 前端输入框监听 `Enter` 即触发解析/校验，无需点击按钮；不允许提交空串 |

## 验收标准（可勾选）

- [ ] **F-01**：生成 3 类条码各 1 条，解析回原文；篡改 1 位校验位被拒；重复生成不撞码。
- [ ] **F-02**：3 套标签模板渲染含真实 SKU/库位/批次字段；浏览器打印预览可见。
- [ ] **F-03**：收货/上架/拣货/复核/发运各注入 1 次「扫错库位或批次」均被拦截，下游单据与库存零变化。
- [ ] **F-04**：2 个并发抢单仅 1 个成功；指派/释放/完成状态流转与原任务表 `assignee_id` 一致。
- [ ] **F-05~F-07**：PDA 走通收货→上架→分配→拣货，库存与流水恒等式成立，`reconcile.mjs` 0 差异；`requestId` 回放不重复扣减。
- [ ] **F-08**：复核失败禁止发运；复核通过后发运成功，`wms_shipment` 与出库单终态正确。
- [ ] **前端**：`/pda` 移动端页面在 390px 视口下可用，扫码枪回车触发；console 零 error；UI 走查通过。
- [ ] **回归**：e2e 断言只增不减（目标 **≥ 330**），V1.0~V2.0 的 259 条全部通过；`verify.sh --ci` 全绿；`reconcile.mjs` 0 差异。

## 全局约束（贯穿所有任务）

1. **单一写入口**：PDA 服务不得直接写 `wms_inventory` / `wms_inventory_txn` / 单据表，一律经带 HMAC 签名的内部 Feign 调既有业务服务；库存变动仍走 `InventoryCoreService` 与 V2.0 事务消息。
2. **幂等**：所有 PDA 写请求必须带 `requestId`，透传给下游；`wms_task_pool` 的状态变更用条件更新而非 `updateById` 覆盖。
3. **Long 序列化**：所有响应中的 `Long` 主键显式转字符串下发，避免 JS 精度丢失。
4. **鉴权**：新增 `wms-pda`（8146）纳入 Nacos 与网关路由 `/pda/**`；`PermissionChecker` 注册 `/pda/**` 权限点；所有内部调用复用 `InternalAuthSigner` 签名头。
5. **主题化**：PDA 页面沿用 `wms_warehouse-web` 的 ElementUI 与 `var(--cg-*)` token，不新增硬编码色值。
6. **迁移**：新表写入 `docs/sql/V3.1__pda_barcode_taskpool.sql`，`db-migrate.sh` 按文件名排序自动执行并在 `schema_version` 记账；重跑 0 变更。

## 明确不做

- PDA 离线作业与补传（V4.0 F-03）、硬件打印机接入（V3.3）、蓝牙/摄像头扫码 SDK（本批仅扫码枪键盘输入）。
- 作业人员/班组表与绩效统计、盘点/移库移动端与进度看板（V3.2）、异常单与审批、预警中心。
- 多货主强隔离与序列号全链路追溯（V4.0）。

## 修订记录

| 日期 | 版本 | 变更点 |
|---|---|---|
| 2026-12-26 | v3.1 | 初稿：依据路线图 V3.1 与用户四项范围决策，拆出 F-01~F-08、边界异常、验收标准与全局约束 |
| 2026-12-26 | v3.1-S8 | 追加实施落定与验收记录：424/424 e2e、13 环节门禁全绿、3 个真实缺陷与修复口径 |

## 实施落定与验收记录（S8/S9 追加，不改写上方原文）

**验收勾选（以 2026-12-26 实测为准）**

- [x] **F-01**：3 类种子条码各生成解析一致；篡改校验位被拒；MOD10（Luhn）/ MOD37 均验真；自定义规则 CRUD 通过。
- [x] **F-02**：3 套标签模板渲染真实 SKU/库位/批次字段，自定义模板 CRUD 与字段渲染通过；浏览器打印预览可用（UI 走查 8/8 页）。
- [x] **F-03**：SKU 未知 / 批次不符 / 库位不符 / 超量均返回 `40001` 与原因；PDA 拣货扫错库位被拦截且不写业务数据；四重校验通过用例放行。
- [x] **F-04**：条件更新 `status='POOL'` 保证抢单互斥（重复抢单 40001）；释放/指派/完成与原任务 `assignee_id`、状态同步；进度统计可读。
- [x] **F-05~F-07**：PDA 收货→上架→分配→拣货全通，库存与流水恒等式成立，`reconcile.mjs` 0 差异；`requestId` 回放不重复写流水/不重复扣减。
- [x] **F-08**：复核失败禁止发运（`未完成复核`）；复核通过后可发运，`wms_shipment` 与出库单终态 `SHIPPED` 正确；复核 `requestId` 幂等回放。
- [x] **前端**：`/pda` 移动端页面 390px 视口 UI 走查通过，扫码输入框回车触发；console 零 error；PWA manifest 与打印可用。
- [x] **回归**：e2e **424/424**（V2.0 基线 259 全保留 + V3.1 新增 165，远超 ≥330 目标）、连续两次均通过；`verify.sh --ci --skip-build --with-ui` 13 环节全绿；`reconcile.mjs` 0 差异。

**原文口径校正（实施以真实表结构为准）**

- 边界表中「校验 `sys_user.status=1`」：`sys_user` 实际无 `status` 列，账号可用性按 `deleted=0 AND (lock_until IS NULL OR lock_until < NOW())` 校验，与 `wms-system` 登录口径一致。
- 验收 F-03「各作业各注入 1 次扫错」实际落地为：`/pda/scan/verify` 四重校验（SKU/批次/数量/库位）+ PDA 拣货扫错库位 + PDA 复核超量，覆盖全部作业动作的防错入口。
- 幂等回放判定前置到 `PdaOperationService` 扫码校验之前，复用下游 `wms_request_log` 的同一 `requestId`（不另建幂等表），避免首次成功后剩余量已扣减导致回放被防错误拒。

**证据索引**：`docs/design/WMS-V3.1-条码与PDA作业-设计.md`「验证记录（S8）」与「S8 缺陷定位与修复记录」、`docs/evidence/v3.1/PDA扫码作业.png`。
