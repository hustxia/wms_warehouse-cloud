# WMS V5.2 实现计划

> 版本：v1.0　日期：2026-12-31　输入：`docs/requirements/WMS-V5.2-质检深化与主数据基座-需求.md`

## 0. 全局约束（每个任务都受其约束）

1. **路径前缀**：质检族 `/wms_inventory/v52/**`（走既有网关前缀 `/wms_inventory/**`）；主数据族 `/wms_master/v52/**`（网关需新增 `Path=/wms_master/**` 路由到 `wms-master`）。
2. **权限**：`wms-common` 新增 `V52ApiPerms implements ApiPermContributor`，端点 → 权限点全量注册（fail-closed）：质检族 `wms:v5:qc`，主数据族 `wms:v5:md`；`sys_menu` 500601~500603 授予 role 2/3/4。
3. **数据源**：主数据 / 质检表都在 `wms_warehouse` 主库，`V52MasterService` / `V52QcService` **不加 `@DS`、不加 `@Transactional`**（跨库禁令，见 dev-doc 速查 #27）；库存写入只调 `InventoryCoreService`（内部 `@DS("inv")`），读库存用 `wms_inventory.wms_inventory` 显式 schema。
4. **序列化**：所有 `Map` 返回值里 `id` 与 `*Id` 一律 `String.valueOf(...)`；`BigDecimal` 原样（JSON number）；日期 `yyyy-MM-dd HH:mm:ss` 字符串。
5. **状态机**：全部用条件 UPDATE（`WHERE id=? AND status=?`）+ 影响行数校验；不做「先查后改」。
6. **幂等**：写端点接 `requestId`（`WmsIdempotentService.beginOrReplay/finish`），本次把幂等记录放主库同事务（业务表也在主库，可加 `@Transactional` 的事务只覆盖主库，库存调用不许进同一个事务方法里做多步——见 T3 说明）。
7. **前端**：`request.js` 返回完整 Result body → 一律 `r.data || r`；枚举与 API 集中在 `src/api/wms_v52.js` 作唯一真源；操作列不加 `fixed="right"`（e2e 取不到按钮）。
8. **命名**：单号前缀 `QC`；主数据编码人工可填（唯一校验），种子用 `SUP-` / `CUS-` / `CAR-` / `PU-` / `TEAM-` / `STF-`。
9. **不碰 V1.0~V5.1 的 seed 现场**：所有 e2e 夹具自带前缀 `V52-<run>` 并自清；V5.2 只**新增**列（`wms_location.temp_zone`、`wms_sku.temp_zone`，均有默认值 `NORMAL`）。

## 1. 任务切分与依赖

| 任务 | 内容 | 依赖 | 验收点 |
|---|---|---|---|
| T1 | 迁移 `docs/sql/V5.2__qc_master_data.sql`：主数据 6 表 + 质检 6 表 + `wms_location`/`wms_sku` 加 `temp_zone` + `sys_flow_def` 流程 `wms_qc_concession` + `sys_menu` 500601~500603 + 种子 | — | 执行一次成功、重跑 0 变更；`COUNT(*)` 各表有值 |
| T2 | `V52ApiPerms` + 网关 `/wms_master/**` 路由 | T1 | 编译通过 |
| T3 | `V52MasterService` + `V52MasterController`（6 档案 CRUD + 库位温区 + 温区校验） | T1,T2 | 编译通过，接口层由 e2e-v52 F-01~F-06 覆盖 |
| T4 | `V52QcService` + `V52Controller`（质检单主线 + 冻结/解冻 + 抽样规则 + 检验项 + 让步审批 + 免检 + 报告/追溯） | T1,T2 | 编译通过，接口层由 e2e-v52 F-07~F-14 覆盖 |
| T5 | 前端：`api/wms_v52.js` + `views/v52/{qc,qc-config,master}.vue` + 路由 `/v52/*` + `menu-groups.js` 新业务域「质量管理」 | T3,T4 | 生产构建通过；`ui-check-pages` 25/25 页 |
| T6 | `scripts/e2e-v52.mjs`（≥177 断言）+ `scripts/e2e-v52-ui.mjs`（真浏览器三页）；`ui-check-pages.mjs`、`verify.sh` 接线（16 → 17 环节） | T3,T4,T5 | 两层证据全绿 |
| T7 | 全量门禁 `verify.sh --ci --skip-build --with-ui`；回填设计文档 §7、README、知识库 | T6 | 17 环节 PASS，日志/知识库提交 |

## 2. 关键设计口径（写代码前定死）

- **不复用 `wms_qc_hold`**：其 `uk_hold_batch(owner,warehouse,sku,batch,hold_type)` 决定「同一批次同一类型只能一条」，而质检单会对同一批次反复开单（来料一次、退货一次、复检一次）。改为在 `wms_qc_order` 上记 `lock_state/locked_qty/lock_inv_id`，冻结走 `InventoryCoreService.lock(invId, qty, "QC_HOLD", qcNo)`，解冻用同一 `lockType + holdRef` 与**记录的** `locked_qty`（不按当前可用量重算）。
- **冻结数量**：冻结「该批次当时可用量」与「单据 qty」取小；判定 PASS 解冻 `locked_qty`，FAIL 保持冻结，让步通过后解冻。
- **抽样数量**：规则 `sample_ratio`（0~1）或 `aql_level`（AQL 表内置映射：AQL1.0→0.25、AQL2.5→0.5、AQL4.0→0.8 之类按批量的简化表，落 `sample_table` 字段 JSON 文本，避免硬编码）；无匹配规则用内置默认（比例 0.1，向上取整，至少 1，最多不超过 qty）。
- **判定一致性**：检验项存在 `result='UNQUALIFIED'` 时只能 FAIL；全部 `QUALIFIED` 时只能 PASS；未录检验项时允许按 `sampleQty` 默认合格。
- **让步接收状态机**：`wms_qc_concession.approve_status` 走 `sys_flow_def.flow_code='wms_qc_concession'`（0 草稿 → 1 待审 → 2 通过 / 3 拒绝），提交/审批/驳回都调 `FlowClient.call`，不自己写 `sys_flow_task`。
- **免检**：`wms_qc_exemption`（`exemption_type` = SKU / SUPPLIER，`ref_id`、`reason`、`enabled`）；命中后质检单直接 `JUDGED` + `PASS` + `exempt=1` + `exempt_rule_id`，并写 `wms_qc_exempt_log`。
- **出库质检拦截**：`OUTGOING` 判定 FAIL → `qc_order.outbound_block=1`，`qc/outbound-release` 显式解除（写 `outbound_block_by/at`）。V5.2 不改 V3.2/V4.0 出库代码，拦截以单据标记 + 查询可见 + 接口解锁为出口（下游接入在 V5.3 订单审核/复核串联时消费该标记）。

## 3. 复核清单（收尾逐条勾）

- [ ] 所有新端点都在 `V52ApiPerms` 注册（漏一个 = 401/403）
- [ ] 每个 `Map` 返回的 `id/*Id` 已 `String.valueOf`
- [ ] 质检写接口 `requestId` 幂等仍先于状态校验（V3.2 幂等顺序铁律）
- [ ] 冻结/解冻都带 `lockType="QC_HOLD"` 与 `qcNo` 作为 holdRef，条数与库存 `qty_locked` 对得上
- [ ] 前端三页 `r.data || r` 解包；枚举全部来自 `wms_v52.js`
- [ ] 前端表格操作列无 `fixed`
- [ ] e2e 夹具 `cleanup()` 用 `LIKE 'V52-<run>%'` 前缀清理，token 在 cleanup 之后签发
- [ ] `mysql` 输出一律 `split(/\r?\n/).map(trim)`
- [ ] `verify.sh` 章节号顺序与结论文案同步（17 环节 / 25 页）
- [ ] 设计文档 §7 贴的是真实输出，不是转述

## 修订记录

| 日期 | 版本 | 变更点 |
|---|---|---|
| 2026-12-31 | v1.0 | 初稿：全局约束 9 条、T1~T7 切分、7 条关键口径、复核清单 10 条 |
