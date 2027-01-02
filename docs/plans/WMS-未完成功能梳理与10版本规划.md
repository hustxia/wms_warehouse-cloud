# WMS 未完成功能梳理与 10 版本规划

> 判定基线：仓库当前代码与 `docs/sql`（截至 V7.1 交付）。被判定对象：`docs/requirements/WMS-功能清单-版本规划.md` 中状态列仍为 `○ 规划` 的 190 条能力（该清单状态列停在 V2.0 快照，未回填 V3.1~V7.1）。
> 本文只做判定与规划，不改代码、不改既有需求/设计文档。

## 1. 结论摘要

对 190 条 `○ 规划` 逐条按代码事实去伪存真，结果：

- **已交付 166 条（87.4%）**：表 + 端点（或页面/e2e）三者至少两者可查，动作落到表。
- **部分 24 条（12.6%）**：有表或适配层，但缺关键环节；缺口集中在「维度未落地（多组织/包装换算/序列号规则）」「单据级链路缺失（追溯/审核/集货/移库）」「外部依赖未就绪（对接方/硬件/邮件短信通道）」三类。
- **缺失 0 条**：清单内 190 条没有一条完全无实现；唯一被明确裁剪的「保税仓」不在这 190 条内。

一句话结论：清单里的「规划」绝大多数已在 V5.2~V7.1 落地，剩下 24 条不是「没做」而是「只做了半边」——13 条卡在外部对接方/硬件/通道，11 条是维度与链路收口没做完。因此后续 10 个版本不应再铺新功能面，而应按「先把内部收口做干净，再按外部就绪度分批开闸」的顺序收敛。

已交付批次交叉印证：V2.0 架构还债 / V3.1 PDA / V3.2 现场节点与异常预警 / V3.3 集成初始化 / V4.0 规模化 / V4.1 仓间调拨与货主隔离 / V5.1 退货逆向 / V5.2 质检与主数据 / V5.3 作业补缺 / V5.4 增值越库寄售 / V5.5 对外集成 / V5.6 行业硬件 / V6.0 策略引擎 / V6.1 对账闭环 / V6.2 可观测 / V7.0 经营分析 / V7.1 入库容差·出库履约·库存健康度。

## 2. 判定方法

三档口径：

| 判定 | 定义 |
| --- | --- |
| 已交付 | 有可用实现且可被调用：能指出 controller 方法与路径（或页面），且写操作落到具体表；表/端点/页面+e2e 三者取二 |
| 部分 | 有表或骨架，但缺关键环节：写明「差什么」，且该缺口会让清单条目承诺的业务动作无法闭环 |
| 缺失 | 无实现（本次 0 条） |

证据来源（可信度从高到低）：

1. 端点：`wms-*/src/main/java/**/*Controller.java` 的映射注解路径（568 条唯一路径），并用 `common/auth/V*ApiPerms.java` 交叉验证「是否真挂网」。
2. 表：`docs/sql/V*.sql` + `db/init_tables.sql`（172 张 wms_/sys_ 表），文件名版本号即交付批次证据。
3. 页面与验收：`wms-web/src/views/**`（80 个 vue）、`scripts/e2e-v*.mjs`（20 组），只作旁证，不单独定交付。
4. 需求文档：`docs/requirements/WMS-V*.md` 的「非目标/明确不做」段落，用于区分「未实现」与「已决策不做」。

三条硬规则：

- 有表不等于交付：必须指出入口。例 `wms_org` 有表但 Java 侧零引用，判「部分」。
- 有页面不等于闭环：要看动作是否落到表。例 PDA 只有收货/上架/拣货/复核/发运/盘点/标签七个页签，无移库，故 12-6 判「部分」。
- 通用 CRUD 只能证明「档案类」条目交付。例 1-11 包装单位有 page/save/delete，但换算关系无表、收发与计费均未使用，判「部分」。

书写约定：`/wms_master/v52/{res}/{action}` 类通用端点按具体资源书写（如 `/wms_master/v52/supplier/page`）；版本化端点写路径尾段（如 `/wms_outbound_order/v53/audit` 写作 `/v53/audit`）。

置信度说明：166 条「已交付」中 161 条置信度高（表+端点双证据齐全），5 条置信度中，已在判定表「差什么」列标注未核实点（5-16、7-7、15-15、17-8、17-9）。已脚本核对文档中出现的 121 个表名与 138 个版本化端点：除 6 个为 URL 路径串（非表名）、11 个为 BASE 常量拼接或 {res} 通用端点的书写形式外，其余全部可在仓库定位，无编造。

## 3. 逐模块判定表

列说明：`#`＝原清单「模块-编号」；`原规划`＝清单版本列；`证据`＝表名 / 端点路径 / 页面。

| # | 功能要点 | 原规划 | 判定 | 证据（表名/端点/页面） | 差什么 |
| --- | --- | --- | --- | --- | --- |
| 1-4 | 月台（dock）档案 | V3.0 | 已交付 | 表 wms_dock；/wms_dock/page；v32/dock.vue | — |
| 1-6 | 供应商档案 | V3.0 | 已交付 | 表 wms_supplier；/wms_master/v52/supplier/page；v52/master.vue | — |
| 1-7 | 客户档案 | V3.0 | 已交付 | 表 wms_customer；/wms_master/v52/customer/page；v52/master.vue | — |
| 1-8 | 承运商档案 | V3.0 | 已交付 | 表 wms_carrier；/wms_master/v52/carrier/page；/v60/carrier/select | — |
| 1-10 | 条码规则（生成/解析/校验位） | V3.0 | 已交付 | 表 wms_barcode_rule；/pda/barcode/rules、/pda/barcode/generate、/parse、/verify | — |
| 1-11 | 包装单位与换算关系 | V4.0 | 部分 | 表 wms_pack_unit；/wms_master/v52/pack-unit 的 page/save/delete | 只有档案 CRUD；缺「SKU×包装单位→基本单位」换算，收发与计费基数仍按基本单位 |
| 1-13 | 序列号规则（一物一码） | V4.0 | 部分 | 表 wms_sn_registry；/wms_inventory/v4/sn/register | 缺序列号生成规则（前缀/位数/校验位），SN 由调用方传入，「规则」未落地 |
| 1-14 | 库位类型/温区属性 | V4.0 | 已交付 | wms_location.temp_zone；/wms_master/v52/temp-check；/v56/hazmat/check | — |
| 1-15 | 作业人员/班组 | V3.0 | 已交付 | 表 wms_staff、wms_team；/wms_master/v52/staff 与 team 的 page；/pda/tasks/board | — |
| 1-16 | 设备档案（打印机/称重/RF） | V5.0 | 已交付 | 表 wms_device；/v56/device/create、/status、/printers；v56/device.vue | — |
| 2-2 | 仓库数据权限 | V4.0 | 已交付 | 表 sys_user_warehouse；/v53/wh-auth/save、/revoke、/list | — |
| 2-3 | 货主数据权限隔离 | V4.0 | 已交付 | 表 sys_user_owner；/v4/owner-scope/page；V4.1 单据级 owner_id | — |
| 2-6 | 审计追踪（前后值/不可篡改） | V4.0 | 已交付 | 表 wms_data_audit_log；/v53/audit/page、/v4/audit/page；v53/audit.vue | — |
| 2-9 | 审批流配置 | V3.0 | 已交付 | 表 sys_flow_def、sys_flow_task；/flow、/internal/flow；v53/approval.vue | 无可视化流程设计器，内置 flow_code + 种子（已决策口径） |
| 2-10 | 消息通知（站内/邮件/短信） | V3.0 | 部分 | 表 wms_notify_message、wms_v55_notify_delivery；/notify/page、/v55/notify/send | 站内信闭环；邮件/短信走 MOCK-GATEWAY 生成 mock_message_id，无真实网关 |
| 2-12 | 多组织 | V4.0 | 部分 | 表 wms_org | Java 侧零引用：无 org 主数据端点/页面；单据、权限、报表均无 org 维度 |
| 3-3 | 退货入库 | V5.0 | 已交付 | 表 wms_return_receipt；/v51/receipt/create、/qc、/putaway；v51/receipt.vue | — |
| 3-4 | 调拨入库 | V4.0 | 已交付 | 表 wms_transit_stock；/v41/transfer/receive；v41/transit.vue | — |
| 3-5 | 预约收货 | V3.0 | 已交付 | 表 wms_receipt_appointment；/wms_receipt_appointment/page | — |
| 3-6 | 到货登记 | V3.0 | 已交付 | /wms_receipt_appointment/{id}/{action}；表 wms_receipt_record | — |
| 3-7 | 月台预约 | V3.0 | 已交付 | wms_receipt_appointment 关联 wms_dock；/wms_dock/{id}/{status}；v32/dock.vue | — |
| 3-9 | 质量检验（状态与隔离） | V4.0 | 已交付 | 表 wms_qc_hold；/v4/qc/hold、/v4/qc/approve/{id}；hold 经库存 lock，可用量下降 | — |
| 3-11 | 推荐库位（上架建议） | V4.0 | 已交付 | 表 wms_putaway_advice；/v4/advice/generate、/advice/{id}/confirm；/v60/location/assign | — |
| 3-12 | 盲收 | V3.0 | 已交付 | 表 wms_blind_receive；/v53/pda/blind-receive/{inboundOrderNo}、/submit | — |
| 3-15 | 免检收货 | V5.0 | 已交付 | 表 wms_qc_exemption、wms_qc_exempt_log；/v52/exemption/save、/page | — |
| 3-16 | 入库异常登记与处理 | V3.0 | 已交付 | 表 wms_exception_order；/wms_exception_order/{id}/{action}；v32/exception.vue | — |
| 3-18 | 标签打印 | V3.0 | 已交付 | 表 wms_label_template、wms_print_job；/pda/label/render；v33/print.vue | — |
| 3-19 | 入库单据追溯 | V3.0 | 部分 | 表 wms_inventory_txn；/v4/trace/forward、/v4/trace/backward（批次/SN 级） | 无「单据→流水→上架」单据级链路端点与页面；流水分页 DTO 无单据号过滤字段 |
| 4-3 | 调拨出库 | V4.0 | 已交付 | /v41/transfer/out；v41/transfer.vue | — |
| 4-4 | 退货出库 | V5.0 | 已交付 | 表 wms_v55_return_out_order；/v55/returnout/create、/execute；v55/returnout.vue | — |
| 4-5 | 订单审核 | V3.0 | 已交付 | /v53/submit-audit、/v53/audit；v53/approval.vue | — |
| 4-8 | 订单拆分 | V5.0 | 已交付 | 表 wms_order_split_record；/v60/order/split、/v60/order/split/page | — |
| 4-10 | 拣货任务分配（指派） | V3.0 | 已交付 | /pda/tasks/assign、/pda/tasks/release；v32/task-dispatch.vue | — |
| 4-11 | 拣货路径优化 | V4.0 | 已交付 | 表 wms_pick_path_advice；/v60/pick/advise、/v60/pick/path/override | — |
| 4-12 | 复核 | V3.0 | 已交付 | 表 wms_pda_check_record；/pda/check；pda/index.vue | — |
| 4-13 | 打包 | V3.0 | 已交付 | 表 wms_package（item_json 箱内明细）；/wms_package/page；v32/pack-load.vue | — |
| 4-14 | 称重 | V3.0 | 已交付 | /wms_package/{id}/weight；表 wms_scale_reading_log、wms_package.theory_weight | — |
| 4-15 | 贴标（发货标签） | V3.0 | 已交付 | wms_label_template TPL-SHIPPING；/wms_package/{id}/label | — |
| 4-16 | 集货 | V3.0 | 部分 | 表 wms_load_order、wms_load_order_item；/wms_load_order/{id}/items、/seal；v32/pack-load.vue | 无集货位/笼车主数据与占用管理；装车单不落集货位，集货动作不可盘点 |
| 4-17 | 分拣（播种） | V5.0 | 已交付 | 表 wms_sort_wall、wms_sort_task；/v56/sort/task/create、/slot/confirm、/complete | 播种墙为模拟工位，亮灯硬件见 12-13 |
| 4-18 | 装车 | V3.0 | 已交付 | /wms_load_order/{id}/seal、/ship；表 wms_load_order.seal_no | — |
| 4-21 | 缺货处理 | V3.0 | 已交付 | 表 wms_stockout_close；/v71/repick/stockout-close、/v71/stockout/page | — |
| 4-23 | 面单打印 | V3.0 | 已交付 | wms_label_template TPL-SHIPPING；/pda/label/render；/internal/print/data 的 SHIPMENT 类型 | — |
| 4-24 | 装箱单打印 | V3.0 | 已交付 | wms_label_template TPL-PACKAGE；/internal/print/data 的 PACKAGE 类型 | — |
| 5-5 | 批次冻结（审批） | V4.0 | 已交付 | 表 wms_qc_hold；/v4/qc/hold、/v4/qc/approve/{id}、/v4/qc/expiry-lock | — |
| 5-7 | 独立库存调整单 | V3.0 | 已交付 | 表 wms_inventory_adjust；/wms_inventory_adjust/{id}/{action}、/page | — |
| 5-11 | 序列号库存 | V4.0 | 已交付 | 表 wms_sn_registry；/v4/sn/register、/v4/sn/page、/v4/sn/{snCode} | — |
| 5-15 | 安全库存预警 | V3.0 | 已交付 | 表 wms_alert_rule；/wms_alert/scan、/wms_alert_event/page；v32/alert.vue | — |
| 5-16 | 上下限预警（超储） | V3.0 | 已交付 | 表 wms_alert_rule、wms_alert_event；/wms_alert/scan；/v71/health/calc | —（置信度中：未逐行核对超储阈值取库位容量还是 SKU 上限） |
| 5-17 | 多货主库存 | V4.0 | 已交付 | wms_inventory.owner_id + V4.1 强隔离；/v4/dashboard/owner | — |
| 5-19 | 在途库存 | V4.0 | 已交付 | 表 wms_transit_stock；/v41/transit/page、/v41/transit/summary | — |
| 5-21 | 多维增量对账 | V4.0 | 已交付 | 表 wms_reconcile_run、wms_reconcile_diff、wms_reconcile_review；/v61/run/scan、/v61/diff/page | — |
| 6-2 | 下架 | V3.0 | 已交付 | 表 wms_off_shelf_task；/v53/off-shelf/create、/execute、/cancel；v53/ops.vue | — |
| 6-4 | 补货 | V4.0 | 已交付 | 表 wms_replenish_task、wms_replenish_advice；/v53/replenish/create、/execute；/v71/advice/generate | — |
| 6-6 | 复核/打包 | V3.0 | 已交付 | /pda/check；表 wms_package；/wms_package/{id}/weight | — |
| 6-8 | 任务池 | V3.0 | 已交付 | 表 wms_task_pool；/pda/tasks/pool；pda/index.vue | — |
| 6-9 | 任务分配 | V3.0 | 已交付 | /pda/tasks/assign；wms_task_pool.assignee | — |
| 6-10 | 任务抢单 | V3.0 | 已交付 | /pda/tasks/claim、/release | — |
| 6-11 | 作业进度监控 | V3.0 | 已交付 | /pda/tasks/progress、/pda/tasks/board；/wms_dashboard/progress | — |
| 6-12 | 任务异常处理 | V3.0 | 已交付 | /pda/tasks/reassign、/pda/tasks/reclaim；表 wms_exception_order | — |
| 6-13 | 库位整理 | V5.0 | 已交付 | 表 wms_loc_clean_order、wms_loc_clean_item；/v53/loc-clean/suggest、/confirm | — |
| 6-16 | 退货处理 | V5.0 | 已交付 | /v51/request/create、/v51/receipt/create；v51/request.vue | — |
| 6-17 | 报废处理 | V5.0 | 已交付 | 表 wms_return_disposal；/v51/disposal/create、/page；v51/disposal.vue | — |
| 7-3 | 周期盘点 | V3.0 | 已交付 | wms_stocktake_plan.cycle_type、cycle_day、next_run_date；/wms_stocktake_plan/{id}/generate | — |
| 7-4 | 动态盘点 | V3.0 | 已交付 | wms_stocktake_plan.dynamic_flag；/wms_stocktake_plan/{id}/generate 只冻结生成范围 | 冻结粒度为盘点单范围，非全仓 |
| 7-5 | 盘点计划 | V3.0 | 已交付 | 表 wms_stocktake_plan（owner_username 责任人）；/wms_stocktake_plan/page；v32/stocktake-plan.vue | — |
| 7-6 | 盘点任务 | V3.0 | 已交付 | /internal/pda/stocktake-count、/pda/stocktake/scan；表 wms_stocktake_item | — |
| 7-7 | 盲盘 | V3.0 | 已交付 | wms_stocktake_plan.blind_flag；/internal/pda/stocktake-count | —（置信度中：未逐行核对服务端隐藏账面数量的实现） |
| 7-9 | 差异审核 | V3.0 | 部分 | 差异落 wms_inventory_adjust；/wms_inventory_adjust/{id}/{action} | 无盘点差异审批流（sys_flow_def 无 stocktake flow_code）与差异原因码字典 |
| 7-11 | 盘点报表 | V3.0 | 已交付 | /wms_inventory/reports/stocktake、/reports/stocktake/export；v32/reports.vue | — |
| 8-2 | 货主调拨 | V4.0 | 已交付 | 表 wms_owner_transfer；/v53/owner-transfer/create、/page | — |
| 8-3 | 仓间调拨 | V4.0 | 已交付 | 表 wms_wh_transfer；/v41/transfer/create、/approve；v41/transfer.vue | — |
| 8-4 | 调拨申请 | V4.0 | 已交付 | 表 wms_transfer_apply；/v53/transfer-apply/create、/submit | — |
| 8-5 | 调拨审批 | V3.0 | 已交付 | /v53/transfer-apply/approve；sys_flow_def 调拨流程种子 | — |
| 8-6 | 调拨出库 | V4.0 | 已交付 | /v41/transfer/out；写出库流水 | — |
| 8-7 | 调拨在途 | V4.0 | 已交付 | wms_transit_stock.in_transit_qty；/v41/transit/page | — |
| 8-8 | 调拨入库 | V4.0 | 已交付 | /v41/transfer/receive | — |
| 8-11 | 调拨差异处理 | V4.0 | 已交付 | 表 wms_transfer_diff；/v41/transfer/shortage、/resolve、/v41/diff/page；v41/diff.vue | — |
| 9-1 | 来料质检 | V5.0 | 已交付 | 表 wms_qc_order、wms_qc_item；/v52/qc/create、/v52/qc/sample | — |
| 9-2 | 出库质检 | V5.0 | 已交付 | /v52/qc/outbound-release | — |
| 9-3 | 退货质检 | V5.0 | 已交付 | /v51/receipt/qc | — |
| 9-4 | 质检单 | V5.0 | 已交付 | 表 wms_qc_order、wms_qc_item；/v52/qc/page、/v52/qc/{id}；v52/qc.vue | — |
| 9-5 | 抽样规则 | V5.0 | 已交付 | 表 wms_qc_sampling_rule；/v52/sampling-rule/save、/page | — |
| 9-6 | 检验项目 | V5.0 | 已交付 | 表 wms_qc_inspect_item；/v52/inspect-item/save、/page；v52/qc-config.vue | — |
| 9-7 | 合格/不合格/让步接收 | V5.0 | 已交付 | /v52/qc/judge、/v52/qc/concession/apply、/concession/approve；表 wms_qc_concession | — |
| 9-8 | 质检状态库存锁定 | V4.0 | 已交付 | 表 wms_qc_hold；/v4/qc/hold 走库存 lock，可用量下降 | — |
| 9-9 | 不合格品隔离库位 | V4.0 | 已交付 | wms_qc_hold.location_id + 锁定禁止分配；/v4/qc/hold | 隔离库位为记录字段，库存不做实体搬移 |
| 9-10 | 质检报告与追溯 | V5.0 | 已交付 | /v52/qc/report、/v52/qc/trace | — |
| 10-1 | 上架策略 | V4.0 | 已交付 | 表 wms_strategy_def、wms_strategy_rule；/v60/strategy/save、/v60/location/assign | — |
| 10-2 | 拣货策略 | V4.0 | 已交付 | /v60/strategy/allocate、/v60/strategy/candidates；v60/strategy.vue | — |
| 10-3 | 波次策略 | V3.0 | 已交付 | 表 wms_wave_template；/v53/template/save；/v60/wave/plan | — |
| 10-4 | 库位分配策略 | V4.0 | 已交付 | /v60/location/assign；wms_location.is_mixed、temp_zone | — |
| 10-5 | FIFO/FEFO 切换 | V4.0 | 已交付 | /v60/strategy/switch、/v60/strategy/effective、/fefo-candidates | — |
| 10-8 | 序列号分配 | V4.0 | 部分 | 表 wms_sn_registry；/v4/sn/page、/v4/sn/{snCode} | 分配与拣货不按 SN 指定/校验，SN 只出现在注册与追溯环节 |
| 10-9 | 补货策略 | V4.0 | 已交付 | /v60/replenish/plan；表 wms_replenish_advice；/v71/advice/generate | — |
| 10-10 | 安全库存策略 | V3.0 | 已交付 | 表 wms_alert_rule；/v60/replenish/plan、/wms_alert/scan | — |
| 10-12 | 订单拆分规则 | V5.0 | 已交付 | /v60/order/split；表 wms_order_split_record | — |
| 10-13 | 承运商选择规则 | V5.0 | 已交付 | /v60/carrier/select；/v55/tms/waybill | — |
| 10-14 | 异常升级规则 | V3.0 | 已交付 | 表 wms_escalation_rule、wms_escalation_log；/v53/escalation/rule/save、/v53/escalation/run | — |
| 10-15 | 任务优先级规则 | V5.0 | 已交付 | /v60/priority/plan；/wms_outbound_order/{id}/priority | — |
| 11-1 | 波次模板 | V3.0 | 已交付 | 表 wms_wave_template；/v53/template/save、/v53/generate | — |
| 11-5 | 订单池管理 | V3.0 | 已交付 | /wms_outbound_order/pools；v32/order-pool.vue | — |
| 11-8 | 拣货任务合并 | V3.0 | 已交付 | 表 wms_pick_merge；/v53/pick/merge、/merge-candidates、/finish | — |
| 11-9 | 任务看板 | V3.0 | 已交付 | /pda/tasks/board；v32/task-dispatch.vue | — |
| 11-10 | 任务调度 | V3.0 | 已交付 | /pda/tasks/reassign、/reclaim、/release | — |
| 11-11 | 任务监控 | V3.0 | 已交付 | /pda/tasks/progress；/wms_dashboard/progress | — |
| 11-12 | 人员绩效统计 | V3.0 | 已交付 | /pda/tasks/performance、/pda/reports/performance | — |
| 12-1 | 移动端收货 | V3.0 | 已交付 | /pda/receive；pda/index.vue（收货页签） | — |
| 12-2 | 移动端上架 | V3.0 | 已交付 | /pda/putaway；/pda/scan/verify 推荐库位校验 | — |
| 12-3 | 移动端拣货 | V3.0 | 已交付 | /pda/pick；pda/index.vue（拣货页签） | — |
| 12-4 | 移动端复核 | V3.0 | 已交付 | /pda/check；pda/index.vue（复核发运页签） | — |
| 12-5 | 移动端盘点 | V3.0 | 已交付 | /pda/stocktake/scan、/internal/pda/stocktake-count | — |
| 12-6 | 移动端移库 | V3.0 | 部分 | 仅 PC 侧 /wms_transfer_order/{id}/execute | PDA 无移库端点与页签（pda/index.vue 仅 7 个页签），现场无法扫码移库 |
| 12-7 | 移动端补货 | V4.0 | 已交付 | /v53/pda/replenish/tasks、/scan、/confirm | — |
| 12-8 | 移动端退货 | V5.0 | 已交付 | /v53/pda/return/scan、/receive、/putaway | — |
| 12-9 | 移动端发运 | V3.0 | 已交付 | /pda/ship；/wms_load_order/{id}/seal | — |
| 12-10 | 扫码校验/防错 | V3.0 | 已交付 | /pda/scan/verify（库位+SKU+批次+数量） | — |
| 12-11 | 离线作业与数据同步 | V4.0 | 已交付 | /pda/v4/offline/sync；表 wms_internal_nonce + 幂等 requestId | — |
| 12-12 | 语音拣货 | V5.0 | 部分 | 表 wms_voice_pick_session、wms_voice_pick_step；/v56/voice/create、/confirm、/complete | 只有模拟语音指令与播报确认，无语音引擎/耳机硬件与协议回执 |
| 12-13 | 电子标签拣货（PTL） | V5.0 | 部分 | 表 wms_ptl_tag、wms_ptl_signal_log；/v56/ptl/light、/confirm、/off | 只落模拟点亮信号，无标签控制器/总线驱动与真实回执 |
| 13-3 | 库位利用率 | V3.0 | 已交付 | /wms_inventory/reports/location-utilization、/zone；对比 wms_location.max_capacity | — |
| 13-5 | 订单履约率 | V3.0 | 已交付 | /wms_outbound_order/reports/fulfillment、/export；表 wms_outbound_sla | — |
| 13-6 | 拣货效率 | V3.0 | 已交付 | /pda/reports/pick-efficiency、/export | — |
| 13-7 | 差错率 | V3.0 | 已交付 | /v53/report/error-rate；源 wms_exception_order、wms_pda_check_record | — |
| 13-8 | 人员绩效报表 | V3.0 | 已交付 | /pda/reports/performance、/performance/export | — |
| 13-9 | 设备利用率 | V5.0 | 已交付 | /v56/usage/utilization、/v56/usage/log；表 wms_device_usage_log | — |
| 13-11 | 缺货报表 | V3.0 | 已交付 | /wms_inventory/reports/shortage、/export；v32/reports.vue | — |
| 13-12 | 异常报表 | V3.0 | 已交付 | /wms_inventory/reports/exception、/export | — |
| 13-13 | 数据导出 | V3.0 | 已交付 | 各列表 /export；/v62/export/csv、/v70/export/csv、/v71/export/csv | — |
| 13-14 | 自定义报表 | V5.0 | 已交付 | 表 wms_report_definition、wms_report_export_log；/v56/report/upsert、/export | 只有报表定义目录+导出，无 BI 设计器（已决策口径） |
| 14-1 | 库存看板 | V3.0 | 已交付 | /wms_dashboard/inventory；v32/dashboard.vue | — |
| 14-2 | 作业进度看板 | V3.0 | 已交付 | /wms_dashboard/progress | — |
| 14-3 | 入库/出库/拣货实时看板 | V3.0 | 已交付 | /wms_dashboard/inbound、/outbound；/v70/dashboard | — |
| 14-4 | 异常预警看板 | V3.0 | 已交付 | /wms_dashboard/exception-alert、/pda/dashboard/exception-alert；v32/alert.vue | — |
| 14-5 | 仓库 3D/库位可视化 | V5.0 | 部分 | /v56/location/map（2D 库位图）；/v56/screen/status；v56/industry.vue | 只有 2D 平面图与大屏；无 3D 坐标主数据与 3D 渲染 |
| 14-6 | 大屏展示 | V5.0 | 已交付 | /v56/screen/status；v56/industry.vue 大屏区块 | — |
| 15-1 | ERP 集成 | V3.0 | 部分 | /v55/erp/purchase-in、/receive、/v55/erp/master/sync；表 wms_v55_integration_doc | 模拟适配器；无对接方接口文档与联调环境（15 组共同缺口） |
| 15-2 | OMS 订单接入 | V3.0 | 部分 | /v55/oms/order、/v55/oms/status；/open/api/v1/outbound/orders | 同上：无真实 OMS 报文口径与联调 |
| 15-3 | TMS 发运交接 | V3.0 | 部分 | /v55/tms/shipment、/waybill、/trace；表 wms_v55_tms_trace | 同上：运单/轨迹为模拟回传 |
| 15-5 | SRM 供应商协同 | V5.0 | 部分 | /v55/srm/appointment、/v55/srm/asn | 同上：无供应商侧接口 |
| 15-6 | 电商平台集成 | V5.0 | 部分 | /v55/ecom/order、/v55/ecom/shipping | 同上：无平台开放接口授权 |
| 15-7 | 门店系统集成 | V5.0 | 部分 | /v55/store/replenish、/store/transfer、/transfer/execute | 同上：无门店侧系统 |
| 15-8 | 条码/RFID 设备 | V5.0 | 部分 | 表 wms_rfid_read_log；/v56/rfid/read、/v56/rfid/write | 模拟 EPC 读写采集，无读写器中间件/协议驱动 |
| 15-9 | 打印机集成 | V3.0 | 已交付 | 表 wms_printer、wms_print_job；/wms_printer/page、/wms_print_job/render、/printed；v33/print.vue | — |
| 15-10 | 称重设备集成 | V5.0 | 部分 | 表 wms_scale_reading_log；/v56/scale/read | 模拟秤读数，无串口/网口协议接入 |
| 15-11 | 开放 REST API | V4.0 | 已交付 | 表 wms_open_app、wms_api_call_log；/open/api/v1/outbound/orders、/events；v33/open-api.vue | — |
| 15-12 | WebService（SOAP） | V5.0 | 已交付 | 表 wms_v55_soap_log；/v55/soap/invoke、/v55/soap/log/page | — |
| 15-13 | 消息队列 | V2.0 | 已交付 | 表 wms_mq_message、wms_mq_consume_log；/mq/messages、/mq/replay/{eventId} | — |
| 15-14 | 数据同步 | V2.0 | 已交付 | 表 wms_outbox_message；/v4/outbox/page、/enqueue、/compensate；v40/ops.vue | — |
| 15-15 | 接口日志 | V4.0 | 已交付 | 表 wms_api_call_log；/monitor/metrics、/v62/dashboard/overview | —（置信度中：无独立分页查询端点，靠监控页聚合） |
| 15-16 | 失败重试 | V2.0 | 已交付 | 表 wms_dead_letter、wms_dlq_replay；/v4/dead-letter/{id}/replay、/v62/dlq/replay；v62/dlq.vue | — |
| 16-1 | 仓储费 | V4.0 | 已交付 | 表 wms_billing_rule、wms_bill_item；/v4/billing/generate；v60/billing.vue | — |
| 16-2 | 装卸费 | V4.0 | 已交付 | /v4/billing/generate（按单据流水量取基数） | — |
| 16-3 | 拣货费 | V4.0 | 已交付 | /v4/billing/generate（按拣货行/件数） | — |
| 16-4 | 包装费 | V4.0 | 已交付 | /v4/billing/generate（按耗材/件数） | — |
| 16-5 | 货主计费规则 | V4.0 | 已交付 | 表 wms_billing_rule；/v4/billing/generate、/v60/billing/tier/save | — |
| 16-6 | 阶梯计费 | V4.0 | 已交付 | 表 wms_billing_tier；/v60/billing/tier/save、/v60/billing/tier/calc | — |
| 16-7 | 费用流水 | V4.0 | 已交付 | 表 wms_bill_item（与库存流水同源）；v40/billing-trace.vue | — |
| 16-8 | 对账单 | V4.0 | 已交付 | 表 wms_bill；/v4/billing/page、/v4/billing/{id}/export | — |
| 16-9 | 结算单 | V4.0 | 已交付 | 表 wms_bill；/v4/billing/{id}/confirm | 止于货主应收明细，发票与资金流明确不做 |
| 16-10 | 费用异常与调整 | V4.0 | 部分 | 表 wms_bill；/v4/billing/{id}/void（仅冲红） | 无费用调整单（表/端点/审批），调整只能整单冲红重出，缺逐行调整与原因码 |
| 17-1 | 收货差异 | V3.0 | 已交付 | 表 wms_receive_diff、wms_receive_tolerance、wms_exception_order | — |
| 17-2 | 上架异常 | V3.0 | 已交付 | 表 wms_exception_order、wms_putaway_override_log；/wms_exception_order/{id}/{action} | — |
| 17-3 | 拣货异常 | V3.0 | 已交付 | 表 wms_repick_task、wms_exception_order；/v71/repick/page | — |
| 17-7 | 缺货预警 | V3.0 | 已交付 | 表 wms_alert_rule、wms_alert_event；/wms_alert/scan | — |
| 17-8 | 超储预警 | V3.0 | 已交付 | /wms_alert/scan；/wms_inventory/reports/location-utilization | —（置信度中：阈值来源未逐行核对，同 5-16） |
| 17-9 | 任务超时预警 | V3.0 | 已交付 | 表 wms_escalation_rule、wms_escalation_log；/v53/escalation/run | —（置信度中：超时判定细节未逐行核对） |
| 17-10 | 异常审批 | V3.0 | 已交付 | sys_flow_def 的 flow_code=wms_exception、wms_inv_adjust；/flow、/internal/flow | — |
| 17-11 | 异常处理闭环 | V3.0 | 已交付 | 表 wms_exception_order、wms_exception_log；/wms_exception_order/{id}/{action}；v32/exception.vue | — |
| 17-12 | 消息推送 | V3.0 | 已交付 | 表 wms_notify_message；/notify/page、/notify/{id}/read、/unread-count | — |
| 17-13 | 邮件/短信通知 | V3.0 | 部分 | 表 wms_v55_notify_delivery；/v55/notify/send、/channel/push、/retry | MOCK-GATEWAY 生成 mock_message_id，无 SMTP 与短信通道，无退订/频控 |
| 17-14 | 站内通知 | V3.0 | 已交付 | 表 wms_notify_message；/notify/page、/notify/read-all、/notify/unread-count | — |
| 18-1 | 退货预约 | V5.0 | 已交付 | 表 wms_return_request（RMA）；/v51/request/create、/approve；v51/request.vue | — |
| 18-2 | 退货收货 | V5.0 | 已交付 | 表 wms_return_receipt；/v51/receipt/create | 独立类型，不写采购入库单 |
| 18-3 | 退货质检 | V5.0 | 已交付 | /v51/receipt/qc；复用 V5.2 质检表 | — |
| 18-4 | 退货上架 | V5.0 | 已交付 | /v51/receipt/putaway（良品/不良品分流库位） | — |
| 18-5 | 退货报废 | V5.0 | 已交付 | 表 wms_return_disposal；/v51/disposal/create | — |
| 18-6 | 退货换货 | V5.0 | 已交付 | /v51/disposal/create（换货处置 EXCHANGE_OUT） | — |
| 18-7 | 逆向单据追溯 | V5.0 | 已交付 | /v51/trace | — |
| 18-8 | 退货原因分析 | V5.0 | 已交付 | 表 wms_return_reason；/v51/report/reason | — |
| 19-5 | 冷链温控记录 | V5.0 | 部分 | 表 wms_temp_threshold、wms_temp_sample_log；/v56/temp/sample、/temp/threshold/upsert | 采样为模拟采集，无温度采集设备/网关接入与超标自动联动 |
| 19-6 | 危险品/特殊物料 | V5.0 | 已交付 | 表 wms_hazmat_material、wms_hazmat_incompatibility；/v56/hazmat/material/upsert、/check | — |
| 20-1 | 初始化导入（主数据） | V3.0 | 已交付 | 表 wms_import_batch、wms_import_row_result；/wms_master_import/preview、/commit；v33/import.vue | — |
| 20-3 | 条码标签模板管理 | V3.0 | 已交付 | 表 wms_label_template；/pda/label/templates、/pda/label/render | 无拖拽设计器，模板为 HTML 文本（已决策口径） |
| 20-4 | 系统监控 | V2.0 | 已交付 | /actuator、/wms-health、/v62/health/snapshot、/v62/alert/page；v62/alert.vue | — |
| 20-5 | 任务队列监控 | V2.0 | 已交付 | /v4/outbox/page、/v62/dlq/page、/v62/dlq/replay；v62/dlq.vue | — |
| 20-6 | 数据备份 | V2.0 | 已交付 | scripts/db-backup.sh、db-restore.sh、backup-drill.sh；backups/drill-* 演练产物 | — |
| 20-7 | 数据归档 | V5.0 | 部分 | 表 wms_archive_record、wms_archive_sample_txn；/v56/archive/create、/archive/page | 只有归档登记与样例流水，无流水表分区/冷表与自动归档作业 |
| 20-8 | 版本升级 | V2.0 | 已交付 | docs/sql/V*.sql 幂等迁移 + 表 schema_version；scripts/verify.sh 门禁 | — |
| 20-9 | 运维日志 | V2.0 | 已交付 | wms-common logback-spring.xml + TraceIdFilter/TraceContext；表 wms_trace_span | — |

## 4. 真实未完成清单（仅「部分」24 条，按域归并）

A. 维度与主数据收口（4 条，无外部依赖）

| 编号 | 条目 | 缺口一句话 |
| --- | --- | --- |
| M2-12 | 多组织 | 有 wms_org 表，Java 零引用，单据/权限/报表都无 org 维度 |
| M1-11 | 包装单位换算 | 只有档案 CRUD，无换算表，收发与计费仍按基本单位 |
| M1-13 | 序列号规则 | 有 SN 台账，无「生成规则」，SN 靠调用方传入 |
| M10-8 | 序列号分配 | 分配与拣货不按 SN 指定/校验，SN 只用于注册与追溯 |

B. 单据级链路与审核（3 条，无外部依赖）

| 编号 | 条目 | 缺口一句话 |
| --- | --- | --- |
| M3-19 | 入库单据追溯 | 只有批次/SN 级追溯，无「单据→流水→上架」单据级链路 |
| M7-9 | 盘点差异审核 | 差异直接落调整单，无盘点专用审批流与差异原因码 |
| M16-10 | 费用异常与调整 | 只能整单冲红，无逐行费用调整单 |

C. 现场作业实体与导航（2 条，无外部依赖）

| 编号 | 条目 | 缺口一句话 |
| --- | --- | --- |
| M4-16 | 集货 | 无集货位/笼车主数据，装车单不落集货位 |
| M12-6 | 移动端移库 | PDA 无移库端点与页签，只能回 PC 操作 |

D. 可视化与数据治理（2 条，无外部依赖）

| 编号 | 条目 | 缺口一句话 |
| --- | --- | --- |
| M14-5 | 3D 库位可视化 | 只有 2D 库位图，无 3D 坐标与渲染 |
| M20-7 | 数据归档 | 有归档登记表，无分区/冷表与自动归档作业 |

E. 外部依赖·硬件（5 条，需硬件就绪）：M12-12 语音拣货、M12-13 PTL、M15-8 RFID、M15-10 称重、M19-5 冷链温控。共同缺口＝只到模拟信号层，无协议驱动与真实回执。

F. 外部依赖·通道（2 条，需通道就绪）：M17-13 邮件/短信、M2-10 消息通知（邮件/短信侧）。共同缺口＝MOCK-GATEWAY，无 SMTP/短信服务商。

G. 外部依赖·对接方（6 条，需 ERP/OMS/TMS/SRM/电商/门店就绪）：M15-1、M15-2、M15-3、M15-5、M15-6、M15-7。共同缺口＝适配层与三层幂等已就绪，缺对接方接口文档、报文映射口径与联调环境。

## 5. 10 个版本规划

说明：条目以「清单编号」为主，`新增` 表示该版为闭环必须补的工程项（原清单未列）。A~D 组（11 条）按内部收口排为 V8.0~V9.1，E/F/G 组（13 条）按外部就绪度排为 V10.0~V11.0。

### V8.0 维度收口：组织 / 包装换算 / 序列号
- 目标：把多组织、包装单位换算、序列号规则与分配四个维度从「表」升级为可调用能力，先解决单据与库存的维度正确性。
- 包含条目：2-12（org 主数据端点与页面）、2-12（单据 org_id 落库与继承）、2-12（查询与权限按 org 过滤，fail-closed）、1-11（SKU×单位→基本单位换算表）、1-11（收货/上架/拣货/计费基数按换算生效）、1-13（序列号规则表：前缀/位数/校验位 + 生成端点）、10-8（分配与拣货按 SN 指定）、10-8（拣货/复核按 SN 校验，不符拦截）。
- 关键设计约束：org 空值按「默认组织」处理，除数据回填外不改语义；换算只做乘法折算，不引入第二套库存数量口径；SN 仍以 wms_sn_registry 为唯一台账。
- 出口准则：① 同一 SKU 配 1×12 换算后收 3 箱，流水数量为 36 且可反查箱数；② 建两个 org 各一名用户，A 组织用户查 B 组织单据返回空集而非 500；③ is_serial 关闭的 SKU 走分配不生成 SN，开启后少扫一个 SN 被拦截；④ 迁移脚本重跑 0 变更。
- 前置依赖：无（V4.1 的 owner_id 单据隔离可作实现模板）。
- 不做什么：不做跨组织库存调拨与组织间结算；不做多币种；不改 owner 维度语义。

### V8.1 单据级追溯与全链路查询（含出库侧对称）
- 目标：把 3-19 从「批次追溯」补成「单据级链路」，出入库对称。
- 包含条目：3-19（入库单→收货→上架→流水→库存 链路端点）、3-19（追溯页面与节点用时列）、`新增`（出库单→分配→拣货→复核→打包→发运 对称链路）、`新增`（流水分页增加单据号/作业类型过滤）、`新增`（链路节点挂批次/SN 并与批次追溯互通）、`新增`（召回导出复用既有 trace 导出）、`新增`（权限点与菜单）。
- 关键设计约束：只读聚合，不新增业务表；单次链路查询强制时间窗 + 条数上限，禁止全表扫描。
- 出口准则：① 任取一张已发运出库单，链路接口返回 ≥5 个节点且每节点带时间戳；② 1 万流水数据量下链路查询 P95 < 800ms；③ 越权货主查询返回空集；④ e2e 断言链路节点数与表内节点数一致。
- 前置依赖：V8.0（org/SN 维度稳定后链路字段不再变）。
- 不做什么：不做跨系统（ERP/TMS）链路串联，那属 V11.0。

### V8.2 盘点差异审核闭环
- 目标：7-9 从「差异直接调整」升级为「差异→原因码→审批→调整」闭环。
- 包含条目：7-9（差异原因码字典）、7-9（盘点专用 flow_code 挂 sys_flow_def）、7-9（审核通过才生成调整单，未审不得动库存）、`新增`（盘点冻结释放校验：有未审差异不得解冻）、`新增`（差异率与原因分布并入 /reports/stocktake 口径）、`新增`（e2e：驳回后库存不变）。
- 关键设计约束：库存数量变化仍只经 InventoryCoreService；审批只改状态与原因码，不改数量。
- 出口准则：① 造 10 条盘亏差异，驳回 3 条，库存只按 7 条变化；② 存在未审差异时解冻接口返回业务错误码；③ 差异原因分布报表合计等于差异条数；④ 审批流停用后提交审核给出明确报错而非静默通过。
- 前置依赖：V8.0（审批与权限维度）、V8.1（差异可追溯到单据）。
- 不做什么：不做盘点任务自动重排；不做多级会签。

### V8.3 现场作业实体：集货位/笼车 + PDA 移库
- 目标：4-16、12-6 两条现场断点补齐，让「集货—装车」与「库内移库」在 PDA 上闭环。
- 包含条目：4-16（集货位主数据与占用状态）、4-16（笼车/容器编号与绑定）、4-16（装车单关联集货位，装载前必须集货确认）、12-6（PDA 移库端点：源库位扫码→目标库位→确认）、12-6（PDA 移库页签）、12-6（复用 /pda/scan/verify 四重校验）。
- 关键设计约束：移库只走库内移库单类型，不改调拨口径；集货位作为库位的一种类型，不新建平行主数据体系。
- 出口准则：① 装车单未集货确认时 seal 返回业务错误；② PDA 移库后源/目标库位数量守恒且流水类型唯一；③ 扫描非本任务库位被拦截；④ e2e 覆盖集货→封签→发运三步。
- 前置依赖：V8.0（SN/换算影响扫码校验口径）。
- 不做什么：不做 AGV/叉车定位；不做集货位自动推荐优化算法。

### V8.4 计费闭环补强：费用调整单
- 目标：16-10 从「整单冲红」补成「逐行调整 + 审批 + 冲红联动」。
- 包含条目：16-10（费用调整单表与端点）、16-10（调整审批挂 sys_flow_def）、16-10（调整与冲红联动，禁止重复冲红）、`新增`（对账差异→计费勾稽查询）、`新增`（调整明细导出与账期口径统一）。
- 关键设计约束：账单金额 = 原始明细 + 调整明细，冲红不改历史行；调整单必须带原因码。
- 出口准则：① 一张账单加 2 条调整后金额等于手工核算值；② 已冲红账单再冲红返回业务错误；③ 调整单未审批不计入账单；④ 导出金额与页面金额逐位一致。
- 前置依赖：V8.2（审批与原因码复用）。
- 不做什么：不做发票与资金流；不做跨货主结算清分。

### V9.0 3D 库位可视化
- 目标：14-5 从 2D 平面图补成 3D 视图，服务于现场找位与容量管理。
- 包含条目：14-5（库位 3D 坐标主数据：排/列/层 + 尺寸）、14-5（3D 渲染页面：占用率着色、点击下钻）、`新增`（与 /reports/location-utilization 同源的数据接口）、`新增`（大屏联动，复用 /v56/screen/status）、`新增`（库区 >2000 库位时的降采样渲染约束）。
- 关键设计约束：3D 坐标只是 wms_location 的扩展列，不建第二套库位模型；渲染数据一次拉取 + 本地缓存。
- 出口准则：① 1000 库位仓库首屏渲染 < 3s；② 点击任一库位显示 SKU/批次/占用率且与利用率报表一致；③ 坐标缺失的库位不导致页面报错（降级为 2D）。
- 前置依赖：V8.0（维度稳定）；无外部依赖。
- 不做什么：不做 3D 漫游/路径导航；不做设备实时定位。

### V9.1 数据生命周期与归档治理
- 目标：20-7 从「归档登记表」补成「可执行归档 + 查询路由」。
- 包含条目：20-7（归档策略配置：表/保留期/批次）、20-7（自动归档作业，按年/月切分）、20-7（冷表/分区与查询路由）、`新增`（归档前后行数与金额恒等式校验）、`新增`（归档恢复演练并入 scripts/backup-drill.sh）、`新增`（归档只读查询页面）。
- 关键设计约束：归档只搬历史流水，不动在库库存与近 90 天流水；任何归档动作写 wms_archive_record 且可回滚。
- 出口准则：① 归档 1 年前流水后在库库存与账实恒等式 0 偏差；② 归档期间线上出库单创建/发运零失败；③ 冷表查询能返回归档区间数据；④ 重跑归档作业幂等 0 变更。
- 前置依赖：V8.4（账期口径固定后再归档，避免金额口径漂移）。
- 不做什么：不做跨库分片；不做实时数仓同步。

### V10.0 真实硬件接入（需硬件就绪）
- 目标：把 12-12、12-13、15-8、15-10、19-5 从模拟信号层升级为真实设备接入；需对接方/硬件就绪。
- 包含条目：`新增`（设备协议网关：串口/TCP/SDK 驱动框架，替代 simulated 分支）、12-13（PTL 控制器协议与点亮回执）、12-12（语音引擎与耳机端免手确认）、15-8（RFID 读写器中间件与 EPC 绑定）、15-10（电子秤协议读数替换人工录入）、19-5（温度采集网关 + 超标自动联动预警）、`新增`（离线降级：设备不可用回退人工并留痕）。
- 关键设计约束：模拟分支必须保留可切换，不得硬编码设备地址；所有设备事件落日志表并保留 90 天。
- 出口准则：① 断网/拔线时作业自动回退人工并记录降级事件；② 同一 PTL/秤命令重发不产生重复信号行；③ 温度超标 1 分钟内生成 wms_alert_event；④ 现场 1 台真实设备连续 8 小时作业无丢包。
- 前置依赖：V8.3（现场作业链路稳定）、V9.1（日志归档策略就绪）。
- 不做什么：不做硬件采购与选型决策；不做 AGV/机器人调度。

### V10.1 通知通道真实化（需通道就绪）
- 目标：17-13、2-10 的邮件/短信侧从 MOCK-GATEWAY 换成真实通道；需邮件网关与短信服务商就绪。
- 包含条目：17-13（SMTP 邮件通道接入与模板渲染）、17-13（短信服务商通道接入）、2-10（通知编排：站内/邮件/短信分级与降级）、2-10（退订与频控）、`新增`（送达回执与失败重试退避）、`新增`（通道成本与配额看板）。
- 关键设计约束：凭证只走配置中心/环境变量，禁止入库与入日志；发送失败必须落 wms_v55_notify_delivery 并可重试。
- 出口准则：① 同一事件按分级策略只发一条邮件，重复触发不重复发送；② 通道不可用时自动降级为站内信且留痕；③ 退订用户不再收到该类邮件；④ 发送失败重试 3 次后进死信并可人工重放。
- 前置依赖：V10.0（设备告警也需通知通道，先通道后硬件告警联动收尾）。
- 不做什么：不做营销类群发；不做短信内容审核流程定制。

### V11.0 对外集成对接就绪（需对接方就绪）
- 目标：把 15-1、15-2、15-3、15-5、15-6、15-7 六个模拟适配器接到真实对接方；需对接方接口文档 + 联调环境 + 幂等键书面口径。
- 包含条目：15-1（ERP：采购入库下发与入库回传）、15-2（OMS：订单下发与状态回传）、15-3（TMS：发运交接/面单/轨迹回传）、15-5（SRM：预约与 ASN）、15-6（电商：平台订单与发货回传）、15-7（门店：补货与调拨）、`新增`（统一回调重投与对账报表）、`新增`（按对接方独立开关与灰度）。
- 关键设计约束：沿用 (app_code, ext_order_no, doc_type) + payload_hash 三层幂等；每对接方独立适配器互不耦合；一个对接方未就绪不影响其他方上线。
- 出口准则：① ERP 订单下发 100 单，重放同 requestId 不产生重复入库单；② 任一方回调失败可重投且状态最终一致；③ 单个对接方开关关闭时其余对接方 100% 正常；④ 每日对账报表差异条数为 0 才允许扩量。
- 前置依赖：V8.1（单据级追溯是联调排障前提）、V10.1（失败告警需要通道）。
- 不做什么：不做 EDI 报文转换；不做跨企业结算清分；不做对接方 UI 定制。

## 6. 排序原则与依赖链

排序原则（优先级递减）：

1. 先修维度，再修链路：org/换算/SN 是所有单据与报表的分母，口径不定就做链路等于返工。
2. 先内部收口，再外部开闸：13 条外部依赖项（E/F/G 组）一律排在 V10.0 之后，避免「对接方就绪」阻塞内部闭环。
3. 先可二值验收，再谈体验：每版出口准则都能用 e2e 断言或 SQL 计数判定。
4. 一版一条主链：每版只收敛一条主链上的缺口，禁止把硬件、通道、对接方混进同一版。

依赖链（→ 表示必须先完成）：

- V8.0 → V8.1 → V8.2 → V8.4 → V9.1（维度→追溯→审核→计费口径→归档）
- V8.0 → V8.3（扫码校验口径依赖换算/SN）
- V8.0 → V9.0（3D 依赖库位与利用率口径）
- V8.3 → V10.0（硬件接入依赖现场作业链路稳定）
- V8.1 → V11.0（联调排障依赖单据级追溯）
- V10.1 → V11.0（对接方失败告警需要真实通知通道）
- V9.1 与 V10.0 无依赖关系，可并行

可并行组：{V8.1, V8.3}、{V9.0, V9.1}、{V10.0, V10.1}（各自前置满足后）。

## 7. 风险与待确认

1. 判定口径风险：166 条「已交付」中有 5 条置信度中（5-16、7-7、15-15、17-8、17-9）。若要求「已交付＝有独立 e2e 断言且页面可用」，其中部分需降级为「部分」并追加到相应版本。需拍板：已交付是否强制要求「有独立 e2e 断言」。
2. 外部就绪度风险：V10.0/V10.1/V11.0 共 13 条占未完成清单的 54%，全部依赖外部方。需拍板：是否允许这三版长期挂起，先只做 V8.x/V9.x 的 11 条内部收口。
3. 多组织范围风险：2-12 是穿透性改动（单据、权限、报表、库存查询全链路）。需拍板：org 是「运营方内部组织」单层，还是需要组织树与组织间调拨；后者会显著扩大 V8.0 工作量。
4. 数据归档窗口风险：V9.1 需确认历史数据保留期（当前 backups/drill-* 只保留 1 个月演练产物），若客户要求 3 年以上在线可查，冷表查询路由需提前设计。
5. 硬件验收风险：V10.0 出口准则依赖真实设备连续 8 小时可用，属现场条件，可能无法在 CI 门禁内二值判定。

## 8. 修订记录

| 版本 | 日期 | 说明 |
| --- | --- | --- |
| v1.0 | 2027-01-02 | 首版：190 条逐条判定（已交付 166 / 部分 24 / 缺失 0），输出 10 个版本（V8.0、V8.1、V8.2、V8.3、V8.4、V9.0、V9.1、V10.0、V10.1、V11.0）与依赖链 |
