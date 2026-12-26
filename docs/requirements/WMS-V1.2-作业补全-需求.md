# WMS-V1.2 作业补全 需求

> 版本：v1.2　日期：2026-12-25
> 关联路线图：`docs/WMS-版本路线图.md` §3；基线：`docs/requirements/WMS-V1.1-可信闭环-需求.md`（V1.1 已交付，原文保留）
> 范围确认（2026-12-25 用户）：按路线图顺序补齐 V1.2 → V2.0 → V3.0，本轮只交付 V1.2；本机 MySQL 8 实跑三层验证；V4.0 两项设计决策已锁定（运营方与货主分离、SN 按 SKU 开关），留待 V4.0 落地。

## 背景与目标

V1.1 已让「收货→上架→分配→拣货→发运、盘点冻结→实盘→调整」不可绕过、可证明、可重建（e2e 134/134、`verify.sh` 9 环节全绿）。但路线图 §3 列出的 P1 作业域仍只有表结构、没有因果关系：

| 已预留资源 | 现状 |
|---|---|
| `wms_transfer_order` | 表存在，无移库业务端点；库位间搬运只能改主数据，不产生一出一入两条流水 |
| `wms_wave` / `wms_pick_task` | 表存在，无波次合并与任务确认端点；出库拣货仍只走单据级 `/pick` |
| `wms_inventory_txn` | 已含 `TRANSFER/MOVE` 类型与 `qty_before/after/change` 恒等式，可支撑报表与效期查询 |
| 前端 21 页 | 仅 4 页接入业务端点，其余仍为 CRUD 空壳 |

**本版目标**：把 V1.0 规划里的 P1 真正落地，且**全部经过 `InventoryCoreService`**——新增功能不制造第二条库存写入口，`qty_after - qty_before = qty_change` 恒等式在每条新路径成立。

**零 DDL**：21 张业务表与 `wms_inventory_txn.txn_type` 已预留足够字段与类型，本版不新建表、不改已有列语义；所有迁移为纯代码与只读端点，无破坏性操作。

## 功能点

| 编号 | 功能点 | 优先级 | 说明 |
|---|---|---|---|
| **F-01** | 同仓移库闭环 | P0 | 新增 `POST /internal/inventory/transfer`（库存中心）与 `POST /wms-transfer-order/execute`（网关业务端点）：校验来源库位库存充足、同仓、同 SKU 同批次；一次动作写「转出 `-qty` + 转入 `+qty`」两条 `TRANSFER` 流水，状态 `CREATED→DOING→DONE`，带 `requestId` 幂等 |
| **F-02** | 波次合并与拣货任务 | P0 | `wms-outbound` 新增 `POST /wms-wave/generate`（按仓库/承运商/路线合并已 `ALLOCATED` 出库单生成波次并拆 `wms_pick_task`）与 `POST /wms-pick-task/confirm`（任务确认走既有 `InventoryAllocationService`/`InventoryCoreService` 扣减在库，状态 `PENDING/ASSIGNED/DOING→DONE`，幂等） |
| **F-03** | 收发存与经营报表 | P1 | `wms-inventory` 新增只读端点：`GET /reports/inventory-summary`（按仓库/SKU/时间段收发存汇总，从流水聚合）、`GET /reports/aging`（库龄）、`GET /reports/turnover`（周转率）、`GET /reports/slow-moving`（呆滞料）；一律从流水与库存快照出数，不与对账口径分叉 |
| **F-04** | 单据打印数据 | P1 | `wms-inventory`/`wms-outbound` 提供 `GET /print/{docType}/{id}`（入库单/出库单/盘点单/移库单），返回单据头 + 明细 + 打印字段；前端按单据页接入打印按钮与打印视图 |
| **F-05** | 效期预警 | P1 | `GET /reports/expiry-alerts?days=30` 按 `expiry_date` 与 `idx_expiry` 返回临期/已过期库存批次与可用量；前端库存页接入预警面板 |

## 边界与异常

| 场景 | 期望行为 |
|---|---|
| 移库来源库位无该 SKU/批次或可用量不足 | 返回业务错误「库存不足」，不写任何流水，单据状态不变 |
| 移库 `from_location = to_location` 或跨仓 | 拒绝并提示「同仓移库要求来源与目标库位不同且同仓」；跨仓在途留待 V2.0 |
| 移库请求重复提交同一 `requestId` | 命中 `wms_request_log` 回放首次结果，流水仅 2 条 |
| 移库执行中库存服务异常 | 两笔流水在同一本地事务内回滚，单据回滚至 `CREATED` |
| 波次合并时存在非 `ALLOCATED` 出库单 | 跳过并计入 `skipped` 列表，不篡改单据状态 |
| 波次重复生成同一批出库单 | 已关联波次的出库单被排除；同 `requestId` 回放原波次 |
| 拣货任务确认时库存已被其他作业扣减 | 返回「库存不足」，任务保持 `DOING`，不写半条流水 |
| 拣货任务重复确认同一 `requestId` | 回放首次结果，不重复扣减 |
| 报表查询时间区间为空 | 默认近 30 天；返回结构含区间与口径说明，数字与 `reconcile.mjs` 一致 |
| 打印单据不存在或已逻辑删除 | 返回 `BizCode.NOT_FOUND`，不生成空打印页 |
| 效期预警 `days` 非正数 | 返回业务错误「预警天数必须为正整数」 |
| 效期已过但库存可用量仍大于 0 | 列入预警且标红「已过期」，只读提示，不自动冻结（冻结属 V1.1 人工业务端点能力） |

## 验收标准（S8 实跑结果，2026-12-25）

- [x] **F-01** 移库一笔：来源库存 `-qty`、目标库存 `+qty`，`wms_inventory_txn` 恰好新增 2 条 `TRANSFER` 流水且 `qty_after - qty_before = qty_change`；重复 `requestId` 回放且流水不增；非法状态/跨仓/同库位均被拒 —— e2e 2 步 PASS
- [x] **F-02** 波次合并已分配出库单生成 1 个波次与对应 `wms_pick_task`；任务确认后出库库存按流水扣减、任务 `DONE`；重复确认不重复扣减 —— e2e 2 步 PASS（本次合并 1 张单、1 条任务）
- [x] **F-03** 4 个报表端点返回 `code:200`，收发存汇总按仓库×SKU 从 `wms_inventory_txn` 聚合，口径字段回传 `caliber`；库龄 5 桶、周转、呆滞均返回行 —— e2e PASS
- [x] **F-04** 4 类单据打印端点返回单据头 + 明细，不存在单据返回 `40400`；前端 4 类单据页均接入打印弹窗 —— e2e PASS + UI 走查 PASS
- [x] **F-05** 效期预警按 `days=30` 返回临期/过期批次，`daysLeft` 与 `expiry_date` 逐行核对一致；`days=0` 被拒 —— e2e PASS
- [x] **V1.1 回归**：e2e **205/205** 断言全绿（V1.1 原 134 条未删减，仅把两处依赖「当天日期」的 FEFO 断言改为与日期无关的不变量）；并发 100/150 不超卖；`reconcile.mjs` 0 差异；`verify.sh` 9 环节全绿
- [x] **前端**：`npm run build` 通过；7 个业务页真浏览器 console 零 error、无 JS 异常、无 HTTP ≥ 400（`scripts/ui-check-pages.mjs`，截图 12 张落 `docs/evidence/v1.2/`）
- [x] **六条铁律**：新增写端点全部经 `InventoryCoreService` + `requestId` 幂等；状态转移集中在 `DocStateMachine`；雪花 ID 下发字符串

## 待确认 / 口径澄清

- [x] **跨仓在途**：`wms_transfer_order` 只有单一 `warehouse_id`，跨仓在途需新增在途表或列，属破坏性结构变更，本版不做；V2.0 结合库存独立库一起设计。
- [x] **零 DDL**：21 张业务表字段与 `txn_type` 枚举已满足 V1.2，本版不改表结构。
- [x] **报表口径**：收发存汇总按「流水聚合」而非单据表拼，避免与 V1.1 对账口径分叉。
- [x] **提交**：本轮开发完成后是否提交推送 `main`，待用户明示（按铁律先留工作区）。

## 实施落定（与初稿的差异，以代码为准）

| 项 | 初稿设想 | 实际落地 | 原因 |
|---|---|---|---|
| 移库端点 | `POST /internal/inventory/transfer` + `POST /wms-transfer-order/execute` | 只用 `POST /wms_transfer_order/{id}/execute` | 移库是「单据驱动的作业」，把库存写入封装在库存中心内部，网关侧不暴露第二个库存写入口；内部只保留只读切片端点 |
| 波次/任务端点 | `/wms-wave/generate`、`/wms-pick-task/confirm` | `/wms_wave/generate`、`/wms_pick_task/{id}/confirm` | 与生成器表名风格（下划线）对齐，避免同义路径两套命名 |
| 幂等参数 | 路径/头传递 | 统一放请求体 `requestId` | 与 V1.1 已有业务端点保持同一调用形态，前端 `newRequestId()` 复用 |
| 打印端点 | `GET /print/{docType}/{id}` | 各单据控制器手写区 `GET /{id}/print`，返回 `{docType, header, items}` | 挂在各自模块内，避免跨服务聚合；网关按既有路由直接转发 |
| 报表端点 | `/reports/inventory-summary` 等 | `/wms_inventory/reports/summary|aging|turnover|slow-moving|expiry-alerts` | 与生成器控制器前缀 `/wms_inventory` 一致 |
| 拣货任务状态机 | `PENDING→ASSIGNED/DOING→DONE` | 允许 `PENDING/ASSIGNED` 直接 `→DONE` | V1.2 无独立「指派」环节，现场可直接确认；指派留待 V3.0 PDA 作业 |
| 报表无流水时 | — | 收发存汇总返回空行（口径为流水聚合），不退回快照 | 与对账口径保持唯一来源，空数据即「本区间无流水」 |
| 移库来源定位 | 按库存业务键（含货主） | 按「仓库+库位+SKU+批次」四要素定位，货主取来源行 | `wms_transfer_order` 无 `owner_id` 列；多货主强隔离属 V4.0 |

**顺带修掉的两个既有缺陷（V1.1 遗留，非本版引入）**

1. `sys_oper_log` 表无 `oper_time` 列，而 `OpeLog` 实体带 `operTime` → 每次写操作日志 `INSERT` 失败（被 `LogAspect` 吞成 WARN，表现为「操作日志表永远为空」）。改为落 `BaseEntity.createTime`，查询/清理改用 `OpeLog::getCreateTime`。
2. 根 pom 未继承 `spring-boot-starter-parent`、未开 `-parameters`，控制器上不写名字的 `@RequestParam` 反射取不到参数名 → 运行时 `IllegalArgumentException`（表现为 500）。新端点一律显式 `@RequestParam("name")`，并顺手补齐 `OpeLogController`/`FlowController` 的同类写法。

## 修订记录

| 日期 | 版本 | 变更点 |
|---|---|---|
| 2026-12-25 | v1.2 | 初稿：依据路线图 §3 拆出 F-01~F-05，明确零 DDL、六条铁律与 V1.1 回归门禁 |
| 2026-12-25 | v1.2.1 | S8 实跑后补「实施落定」章节（端点命名/幂等形态/状态机口径/两个既有缺陷），勾选全部验收项并写入实测数字（205/205、7/7、0 差异） |
