# WMS-V3.2 实现计划（现场节点与运营闭环）

> 日期：2026-12-26　依据：`docs/requirements/WMS-V3.2-现场节点与运营闭环-需求.md`（F-01~F-12）
> 执行顺序：S2 数据模型 → S3 功能点 → S4 效果图（用户确认）→ S5 接口 → S6 后端 → S7 前端 → S8 三层验证（含 V3.1 回归）→ S9 沉淀
> 范围：用户已确认 **V3.2 全量一次交付**，**V3.1 验证并入本批回归**；提交须用户明示。

## 全局约束（所有任务受其约束，详细 10 条见需求文档，此处只列落地口径）

- **不新增微服务**：复用现有 8 模块。新表除库存域外一律主库 `wms_warehouse`；挂审批的表**必须主库**（`BuiltinFlowService` 在 wms-system 用主库 JDBC 直 UPDATE）。
- **审批状态独立列**：异常单/调整单用 `approval_status`（`'0'草稿 / '1'待审 / '2'通过 / '3'驳回`）承接流程，业务 `status` 自管；流程定义 `sys_flow_def.status_col='approval_status'`。
- **调整执行顺序（防半提交）**：先 `@DS("inv")` 库存调整 + 流水（`requestId` 幂等），成功后回主库条件 `UPDATE ... SET status='EXECUTED' WHERE id=? AND status='APPROVED'`；0 行即并发/重复 → 回放首次结果。禁止先改状态后调库存。
- **内部调用**：跨服务一律 `InternalAuthSigner` 签名头 + `requestId` 透传；`/internal/**` 不进网关。
- **序列化**：Long ID 转字符串；`@RequestParam`/`@PathVariable` 显式命名；业务端点写在 Controller 手写区子路径。
- **导出**：统一 CSV + UTF-8 BOM，与页面查询共用同一查询方法，禁止另写口径。
- **定时开关**：`app.alert.scan-enabled=false`、`app.task.reclaim-enabled=false` 默认关；手动触发端点供 e2e。

## 模块与路由归属

| 功能 | 服务 | 新表（主库除注明外） | 网关新增路由 |
|---|---|---|---|
| F-01/F-02 月台与预约 | wms-inbound 8143 | `wms_dock`、`wms_receipt_appointment` | `/wms_dock/**`、`/wms_receipt_appointment/**` |
| F-03/F-04 打包与装车 | wms-outbound 8144 | `wms_package`、`wms_load_order`、`wms_load_order_item` | `/wms_package/**`、`/wms_load_order/**` |
| F-05 订单池 | wms-outbound 8144 | 无（复用出库单） | 复用 `/wms_outbound_order/**` |
| F-06 任务看板调度 | wms-pda 8146 | 无（复用 `wms_task_pool`） | 复用 `/pda/**` |
| F-07/F-08 异常与调整 | wms-inventory 8145 | `wms_exception_order`、`wms_exception_log`、`wms_inventory_adjust` | `/wms_exception_order/**`、`/wms_inventory_adjust/**` |
| F-09 预警与通知 | 预警 wms-inventory；通知 wms-system 8141 | `wms_alert_rule`、`wms_alert_event`、`wms_notify_message` | `/wms_alert_rule/**`、`/wms_alert_event/**`、`/notify/**` |
| F-10 盘点增强 | wms-inventory 8145 | `wms_stocktake_plan`（盘点单仍写库存库 `@DS("inv")`） | `/wms_stocktake_plan/**` |
| F-11/F-12 报表与看板 | wms-inventory（库存/异常/利用率/吞吐）+ wms-pda（绩效/效率）+ wms-outbound（履约） | 无 | `/wms_dashboard/**`，其余复用 |

**理由**：异常单与调整单放 wms-inventory，是因为「调整执行」必须与 `InventoryCoreService` 同进程调用，双数据源（master/inv）都在该服务，避免跨服务两阶段提交；通知放 wms-system 因为站内信是系统域能力（铃铛/未读数全站共用）。

## 任务切分与验收点

| 任务 | 交付单元 | 依赖 | 验收点 |
|---|---|---|---|
| T1 | `docs/sql/V3.2__site_exception_alert.sql`：12 张新表 + 种子（月台/预约/异常原因码/预警规则/盘点计划）+ `sys_flow_def` 2 条流程 + 业务角色种子与授权 | — | 本地执行成功，各表 `COUNT(*)` 有种子；`db-migrate.sh` 重跑全 SKIP；`sys_flow_def` 2 行且 nodes JSON 可解析 |
| T2 | `docs/design/WMS-V3.2-现场节点与运营闭环-设计.md`：表结构 + 功能设计 + 接口设计 + 状态机 + 验证记录骨架 | T1 | F-01~F-12 每点有编号/位置/字段/状态/验收；接口四列齐全 |
| T3 | `docs/design/ui/` V3.2 效果图（预约月台、复核打包、装车、异常与审批、预警通知、盘点计划、四类看板） | T2 | 截图正常，**用户确认**后进 T4 |
| T4 | 异常单 + 审批挂载（F-07、F-08 上半）：异常 CRUD/定责/提交/审批/驳回/关闭 + 内部 Feign 调 wms-system `/flow` + 权限点 | T1,T3 | 编译零错误；登记→定责→审批→关闭全链路接口通；无角色用户审批 403 |
| T5 | 独立库存调整单（F-08 下半）：调整单 CRUD/审批/执行 + 幂等与恒等式 | T4 | 未审批执行被拒；审批后执行成功，流水 `qty_after-qty_before=qty_change`；重复执行不重复调整；reconcile 0 差异 |
| T6 | 预警中心 + 站内通知（F-09）：规则 CRUD、扫描（手动+定时开关）、事件去重、通知未读/已读 | T4 | 缺货命中产生 1 事件 1 通知；重复扫描不重复；未读数与已读正确 |
| T7 | 月台与预约收货（F-01/F-02） | T1,T3 | 月台 CRUD；预约→到货→收货→释放；并发登记仅 1 成功；重复预约被拒 |
| T8 | 复核打包称重贴标 + 集货装车（F-03/F-04） | T7 可并行（仅依赖 T1,T3） | 理论重量与偏差拦截；未复核/未称重禁止装车；装车发运后两单 `SHIPPED` 且 shipment 正确；幂等回放 |
| T9 | 订单池与优先级 + 任务看板调度（F-05/F-06） | T4 | 三池数量与状态一致；优先级调整留痕；超时回收与重分配生效；看板数与任务池一致 |
| T10 | 盘点增强（F-10）：计划 CRUD/周期生成/盲盘/动态冻结/盘点报表 | T4 | 计划生成盘点单不重复；盲盘响应无账面字段；报表盈亏与调整一致 |
| T11 | 报表扩展 + 统一导出 + 四类看板（F-11/F-12） | T5,T6,T9 | 6 个报表端点真实数据；CSV 带 BOM 且与页面同口径；超 10000 行提示；四看板数值与明细一致 |
| T12 | 前端：8+ 页面（月台/预约/打包/装车/订单池/异常/调整/预警/通知/盘点计划/看板）+ api + 路由 + PDA 盘点 | T5~T11 后端接口通 | `npm run build` 通过；字段与后端逐一核对；状态枚举中文齐全 |
| T13 | e2e 追加 V3.1 段与 V3.2 段（只增不减，目标 ≥380）+ `verify.sh --ci` + reconcile + UI 走查 | T12 | 全绿输出落盘；V1.0~V2.0 的 259 条全过 |
| T14 | 文档回填（V3.1 验收勾选 + V3.2 验证记录）+ 坑库/知识库/项目速查 + 工作日志 | T13 | 验证记录为真实命令输出；提交须用户明示 |

## 复核清单（易错点，收尾逐条勾）

- [ ] 新表全部 `utf8mb4`、`id`、`deleted`、审计四列；种子 `ON DUPLICATE KEY UPDATE` 前无分号；重跑 0 变更。
- [ ] `sys_flow_def.nodes` JSON 中节点 `from/to/rejectTo/roleCode` 与 `approval_status` 取值一致；`table_name/status_col` 过 `^[A-Za-z0-9_]{1,64}$` 白名单。
- [ ] 审批角色校验实测「无角色 403」，不是靠 admin 直通蒙混；e2e 需造一个无该角色的用户。
- [ ] 调整执行顺序为「先库存后状态」，并发执行仅一次库存变动；`wms_inventory_txn` 恒等式成立。
- [ ] 所有状态变更用条件 UPDATE 并校验受影响行数（月台占用、抢单、装车、调整执行、异常关闭）。
- [ ] 库存域读写 `@DS("inv")` 标在 service 方法/类，不在 mapper；主库新表走默认 master。
- [ ] 盲盘是**不返回字段**而非返回 0；PC 端不受影响。
- [ ] 预警事件去重键（规则+业务键+未恢复）唯一，重复扫描不产生新通知。
- [ ] 导出与列表共用查询方法；CSV 写 BOM；超 10000 行拒绝。
- [ ] 新端点权限点全注册；网关路由与鉴权白名单同步；`/internal/**` 不进网关。
- [ ] e2e 夹具只删本脚本写入的数据，不污染 seed；V3.1 既有夹具清理逻辑保留。
- [ ] 前端字段绑定逐个对照后端实体/VO；Long ID 字符串；状态枚举穷举中文文案。

## 风险与对策

| 风险 | 对策 |
|---|---|
| 单批范围大，回归失败难定位 | 按 T4→T11 每任务先编译 + 单任务接口自测，再进下一任务；e2e 分段可独立运行 |
| 审批在 wms-system、业务在 wms-inventory 的状态一致性 | 审批只改 `approval_status`；业务状态推进前必读回审批状态；失败可重试，幂等键贯穿 |
| 看板/报表 SQL 口径与对账不一致 | 数量类一律以 `wms_inventory_txn` 与库存表现为准，禁止以单据表反推库存 |
| 定时任务在测试期刷屏或假绿 | 默认关闭 + 手动触发；e2e 只调手动端点 |
