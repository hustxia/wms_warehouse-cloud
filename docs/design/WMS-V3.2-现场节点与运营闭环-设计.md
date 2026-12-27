# WMS-V3.2 现场节点与运营闭环 设计

> 日期：2026-12-26　依据：`docs/requirements/WMS-V3.2-现场节点与运营闭环-需求.md`、`docs/plans/WMS-V3.2-实现计划.md`
> 基线：V2.0 生产可用（e2e 259/259）、V3.1 条码与 PDA 在线作业（e2e 424/424，本批并入回归）

## 表结构（S2，已实跑迁移）

迁移文件 `docs/sql/V3.2__site_exception_alert.sql`，`db-migrate.sh` 按文件名排序执行，`schema_version` 已记 `V3.2__site_exception_alert`（2026-12-26 12:36:01）。共 12 张新表（均 `utf8mb4` + `id` + `deleted` + 审计四列）+ `sys_flow_def` 2 条流程 + `sys_role`/`sys_user`/`sys_user_role`/`sys_menu`/`sys_role_menu` 种子。

| 库 | 表 | 关键列 | 种子 |
|---|---|---|---|
| 主库 `wms_warehouse` | `wms_dock` | `dock_code(uk)/dock_name/warehouse_id/dock_type(RECEIVE/SHIP/BOTH)/status(FREE/OCCUPIED/DISABLED)/current_appointment_id` | 4 |
| 主库 | `wms_receipt_appointment` | `appoint_no(uk)/inbound_order_id/inbound_order_no/vehicle_no/dock_id/expected_arrive/actual_arrive/status(BOOKED→ARRIVED→RECEIVING→DONE/CANCELLED)/request_id(uk)` | 2 |
| 主库 | `wms_package` | `package_no(uk)/order_id/order_no/item_json/theory_weight/actual_weight/weight_tolerance_pct(默认5)/status(CREATED/WEIGHT_OK/WEIGHT_MISMATCH/PACKED/LOADED)/request_id(uk)` | 1 |
| 主库 | `wms_load_order` | `load_no(uk)/warehouse_id/carrier/vehicle_no/driver/seal_no/status(LOADING/SEALED/SHIPPED/CANCELLED)/request_id(uk)/shipped_at` | 1 |
| 主库 | `wms_load_order_item` | `load_id/order_id/order_no/package_id/staging_location/loaded_at`，`uk(load_id,order_id)` | 1 |
| 主库 | `wms_exception_order` | `exception_no(uk)/exception_type/warehouse_id/ref_order_no/title/content/reason_code/responsible/status(OPEN→ASSIGNED→IN_APPROVAL→RESOLVED→CLOSED)/approval_status(char 0/1/2/3)/request_id(uk)` | 2 |
| 主库 | `wms_exception_log` | `exception_id/action(REGISTER/ASSIGN/SUBMIT/APPROVE/REJECT/RESOLVE/CLOSE)/from_status/to_status/operator/comment` | 1 |
| 主库 | `wms_inventory_adjust` | `adjust_no(uk)/warehouse_id/sku_id/location_id/batch_no/adjust_type(INCREASE/DECREASE)/qty/reason_code/status(DRAFT→IN_APPROVAL→APPROVED→EXECUTED/REJECTED)/approval_status/request_id(uk)/execute_request_id` | 2 |
| 主库 | `wms_alert_rule` | `rule_code(uk)/rule_name/rule_type(OUT_OF_STOCK/OVER_STOCK/TASK_TIMEOUT/EXPIRY)/warehouse_id/sku_id/threshold/notify_users/enabled` | 4 |
| 主库 | `wms_alert_event` | `event_no(uk)/rule_id/rule_type/biz_key/dedup_key(uk)/title/content/level/status(OPEN/ACK/CLOSED)/notify_count` | 1 |
| 主库 | `wms_notify_message` | `msg_no(uk)/title/content/msg_type/ref_id/receiver/read_flag/read_at` | 2 |
| 主库 | `wms_stocktake_plan` | `plan_no(uk)/plan_name/warehouse_id/zone_id/cycle_type/cycle_day/blind_flag/dynamic_flag/owner_username/next_run_date/last_order_id/enabled` | 2 |

**执行证据**（2026-12-26 12:36）：`schema_version` 7 条；`wms_dock` 4 行、`sys_flow_def` 2 行（`wms_exception`、`wms_inv_adjust`，`status_col='approval_status'`，`nodes` 含 `roleCode='warehouse_manager'`）；`sys_role` 新增 `warehouse_manager`/`warehouse_operator`，`sys_user` 新增 `manager1`/`operator1`；12 个 `wms:*` 权限点已授权。

## 功能设计（S3）

| 编号 | 功能点 | 页面/位置 | 字段与操作 | 状态流转 | 验收标准 |
|---|---|---|---|---|---|
| F-01 | 月台档案与占用 | 月台管理 | `dock_code/dock_name/dock_type/status`；CRUD、状态查询 | FREE↔OCCUPIED、DISABLED | 被预约占用时不可停用；并发占用仅 1 成功 |
| F-02 | 预约收货与到货登记 | 预约收货 | `appoint_no/inbound_order_id/vehicle_no/dock_id/expected_arrive/actual_arrive`；预约、到货、收货中、完成、取消 | BOOKED→ARRIVED→RECEIVING→DONE/CANCELLED | 到货占月台条件 UPDATE；重复预约 40001；完成释放月台 |
| F-03 | 复核/打包/称重/贴标 | 打包称重 | 复用 `wms_pda_check_record`；`package_no/item_json/theory_weight/actual_weight`；理论重量 `SUM(sku.weight×qty)`，偏差超 5% 拦截；面单/装箱单渲染 | CREATED→WEIGHT_OK/WEIGHT_MISMATCH→PACKED→LOADED | 复核通过才能打包；超差禁止装车；标签含真实字段 |
| F-04 | 集货与装车 | 集货装车 | `load_no/carrier/vehicle_no/driver/seal_no`；装车明细、封签、发运（逐单签名调既有 ship） | LOADING→SEALED→SHIPPED | 复核与称重均通过才可装车；两单 `wms_shipment` 与 `SHIPPED` 正确；幂等回放 |
| F-05 | 订单池与优先级 | 订单池 | 待分配/已分配/缺货三池只读视图；`POST /{id}/priority` 人工调优先级并留操作日志 | 不改既有状态机与波次合并条件 | 三池数量与状态一致；排序变化；日志留痕 |
| F-06 | 任务看板与调度 | 任务看板调度 | 复用 `wms_task_pool`；聚合进度、重分配（条件 UPDATE）、超时回收、人员绩效只读统计 | POOL↔ASSIGNED→DONE | 聚合与任务池实数一致；超时回池；重分配后原作业员不再持有 |
| F-07 | 统一异常单 | 异常单 | `exception_type/reason_code/responsible/title/content`；登记、定责、提交审批、驳回、处理、关闭 + 日志 | OPEN→ASSIGNED→IN_APPROVAL→RESOLVED→CLOSED，驳回→OPEN | 四类异常全链路；日志完整；未定责不得提交审批 |
| F-08 | 审批挂载与库存调整单 | 库存调整单 | `sys_flow_def` 2 条流程（`approval_status`）；`wms_inventory_adjust` CRUD/提交/审批/执行（先库存后状态 + 幂等） | DRAFT→IN_APPROVAL→APPROVED→EXECUTED/REJECTED | 无角色审批 403；未审批执行被拒；执行后流水恒等式成立、`reconcile.mjs` 0 差异 |
| F-09 | 预警中心与站内通知 | 预警中心 / 站内通知 | 规则 CRUD、手动扫描（定时默认关）、事件去重、站内信未读/已读、铃铛计数 | 事件 OPEN→ACK→CLOSED | 命中产生 1 事件 1 通知；重复扫描不重复通知；已读计数正确 |
| F-10 | 盘点增强 | 盘点计划 / PDA 盲盘 | `wms_stocktake_plan` CRUD、周期生成既有盘点单、盲盘不返回账面字段、动态冻结、盈亏报表 | 计划生成未终态单则跳过 | 盲盘响应无账面字段；报表盈亏与调整一致；不重复生成 |
| F-11 | 报表扩展与统一导出 | 运营报表 | 库位利用率/缺货/异常/绩效/拣货效率/履约概览；列表与报表统一 CSV（UTF-8 BOM，≤10000 行）导出 | — | 6 端点真实数据；导出与页面同口径、BOM 存在、超限提示 |
| F-12 | 四类看板 | 运营看板 | 库存/作业进度/入出库吞吐/异常预警只读聚合，默认 60s 轮询 | — | 数值与明细一致，非空 |

## 设计决策记录（S4）

- **效果图**：`docs/design/ui/` 下 4 张：`WMS-V3.2-现场节点.html`、`WMS-V3.2-异常与审批.html`、`WMS-V3.2-预警与通知.html`、`WMS-V3.2-运营看板.html`；**用户 2026-12-26 已确认「确认，按此开发」**。
- **设计方向**：沿用 V3.1 `impeccable` 定下的「工业实用风」——深石板顶栏 `#1b2430`、项目主色 `--app-primary #e1251b` 强调条与状态色、左色条表状态、拒绝紫蓝渐变与万物皆卡片；四张效果图均为 1440px PC 后台视口，与 `wms_warehouse-web` 现有 ElementUI 侧栏/顶栏骨架一致。
- **配色与字体**：全部落在项目已有 token（`--app-primary`、`--app-primary-soft`、`--bg`、`--line`、`--text`、`--sub`）与系统中文无衬线栈，无新增硬编码冲突色。
- **架构决策**：不新增微服务；挂审批单据放主库并用独立 `approval_status` 承接 `BuiltinFlowService`；异常单/调整单/预警放 `wms-inventory`（双数据源，与 `InventoryCoreService` 同进程）；站内信放 `wms-system`；PDA 盲盘与任务调度放 `wms-pda`。

## 接口设计（S5）

统一网关前缀、统一 `{code,msg,data}`、错误「HTTP 200 + body.code」、写请求带 `requestId`、`Long` 主键转字符串、`@RequestParam`/`@PathVariable` 显式命名；新端点全部注册权限点（`ApiPermContributor`）与网关路由。

| 接口 | 方法 | 路径 | 请求体 | 响应 `data` |
|---|---|---|---|---|
| 月台分页/增改删 | POST/PUT/DELETE | `/wms_dock/page`、`/wms_dock`、`/wms_dock/{id}` | `{id?,dockCode,dockName,warehouseId,dockType,status,remark}` | `{records,total}` / `{id}` / `{deleted}` |
| 预约分页/创建 | POST | `/wms_receipt_appointment/page`、`/wms_receipt_appointment` | `{requestId,appointNo?,inboundOrderId,inboundOrderNo,vehicleNo,dockId,expectedArrive}` | `{records,total}` / `{id,appointNo,status}` |
| 到货登记/收货中/完成/取消 | POST | `/wms_receipt_appointment/{id}/{arrive,receiving,done,cancel}` | `{requestId,dockId?,vehicleNo?,remark?}` | `{id,status,dockId,dockStatus}` |
| 包裹分页/创建/称重/贴标 | POST | `/wms_package/page`、`/wms_package`、`/wms_package/{id}/weight`、`/wms_package/{id}/label` | `{requestId,orderId,packageNo?,items:[{skuId,skuCode,qty,batchNo}],actualWeight}` | `{records,total}` / `{id,theoryWeight,status}` / `{deviationPct,status,html}` |
| 装车分页/创建/明细/封签/发运 | POST | `/wms_load_order/page`、`/wms_load_order`、`/wms_load_order/{id}/items`、`/wms_load_order/{id}/seal`、`/wms_load_order/{id}/ship` | `{requestId,loadNo?,carrier,vehicleNo,driver,sealNo,items:[{orderId,packageId?,stagingLocation?}]}` | `{records,total}` / `{id,status}` / `{shippedOrders,checkNo}` |
| 订单池视图 / 优先级 | POST | `/wms_outbound_order/pools`、`/wms_outbound_order/{id}/priority` | `{poolType?,priority}` | `{toAllocate,allocated,shortage}` / `{id,priority}` |
| 任务看板/重分配/超时回收/绩效 | POST | `/pda/tasks/board`、`/pda/tasks/reassign`、`/pda/tasks/reclaim`、`/pda/tasks/performance` | `{warehouseId?,assignee?,timeoutMinutes?}` | `{byStatus,byAssignee,byType}` / `{reclaimed,count}` / `{records}` |
| 异常单分页/登记/定责/提交/审批/驳回/处理/关闭/流程 | POST/GET | `/wms_exception_order/page`、`/wms_exception_order`、`/wms_exception_order/{id}/{assign,submit,approve,reject,resolve,close}`、`/wms_exception_order/{id}/flow` | `{requestId,exceptionType,refOrderNo,title,content,reasonCode,responsible,comment}` | `{records,total}` / `{id,status,approvalStatus}` / `{state,records}` |
| 调整单分页/创建/提交/审批/驳回/执行 | POST | `/wms_inventory_adjust/page`、`/wms_inventory_adjust`、`/wms_inventory_adjust/{id}/{submit,approve,reject,execute}` | `{requestId,warehouseId,skuId,locationId,batchNo,adjustType,qty,reasonCode,reason}` | `{records,total}` / `{id,status,approvalStatus}` / `{id,status,adjustQty}` |
| 预警规则 CRUD / 手动扫描 / 事件分页与处理 | POST/PUT/DELETE | `/wms_alert_rule/page`、`/wms_alert_rule`、`/wms_alert_rule/{id}`、`/wms_alert/scan`、`/wms_alert_event/page`、`/wms_alert_event/{id}/{ack,close}` | `{ruleCode,ruleName,ruleType,threshold,notifyUsers,enabled}` | `{records,total}` / `{results:[{ruleCode,hits}]}` |
| 站内通知分页/未读计数/已读/全部已读 | POST/GET | `/notify/page`、`/notify/unread-count`、`/notify/{id}/read`、`/notify/read-all` | `{receiver,readFlag,pageNum,pageSize}` | `{records,total}` / `{unread}` / `{updated}` |
| 盘点计划 CRUD / 生成盘点单 / 报表 | POST/PUT/DELETE/GET | `/wms_stocktake_plan/page`、`/wms_stocktake_plan`、`/wms_stocktake_plan/{id}`、`/wms_stocktake_plan/{id}/generate`、`/wms_stocktake_plan/{id}/report` | `{planNo,planName,warehouseId,cycleType,cycleDay,blindFlag,dynamicFlag,ownerUsername}` | `{records,total}` / `{orderId,stocktakeNo,created}` / `{rows,profitQty,lossQty}` |
| PDA 盲盘扫描录入 | POST | `/pda/stocktake/scan` | `{requestId,stocktakeId,skuBarcode,locationCode,batchNo,qty}` | `{itemId,passed}`（盲盘**不含** `bookQty` 字段） |
| 报表 6 端点 + 统一导出 | GET | `/wms_inventory/reports/{location-utilization,shortage,exception,stocktake}`、`/pda/reports/{performance,pick-efficiency}`、`/wms_outbound_order/reports/fulfillment`、`GET .../export` | Query 同列表条件 | `{rows,caliber}` / `text/csv; charset=utf-8`（BOM + ≤10000 行） |
| 四类看板 | GET | `/wms_dashboard/{inventory,progress,inbound,outbound,exception-alert}` | `warehouseId?` | `{rows,summary,updatedAt}` |

## 验证记录（S8，2026-12-27 实测）

| 层 | 命令 | 结果 |
|---|---|---|
| 编译 | `mvn -q -pl wms-common,wms-inventory,wms-pda,wms-outbound,wms-inbound,wms-system,wms-master,wms-gateway -am package -DskipTests` | BUILD SUCCESS（8 模块均出 jar；**注意 7 个模块的 jar 都要重打**，只打改动模块会留下旧 jar，见缺陷 2） |
| 接口 | `node scripts/e2e-cloud.mjs` | **814/814 断言通过**（V1.0~V2.0 259 + V3.1 165 + V3.2 390），V3.2 段 F00~F12 共 13 步全 PASS |
| 对账 | `node scripts/reconcile.mjs` | 0 条差异（所有有流水的库存，账面 = 最近流水 qty_after） |
| 前端 | `npm run build`（verify.sh 内执行） | DONE Build complete，dist 产出正常 |
| UI | `node scripts/ui-check-pages.mjs --token ...` | **10/10 页通过，截图 15 张**（V3.2 新增「运营看板」「运营报表」2 页，落 `docs/evidence/v3.2/`） |
| 门禁 | `bash scripts/verify.sh --ci --skip-build --with-ui` | **13 个环节全绿**（含 9/9 备份恢复演练、负向验证：改错断言门禁非零退出） |

### S8 缺陷定位与修复记录（均为实跑暴露，非猜测）

| # | 现象 | 根因 | 修复 |
|---|---|---|---|
| 1 | `wms-inventory` 起不来：`BeanDefinitionOverrideException: 'wms-system.FeignClientSpecification'` | 新增的 `NotifyClient` 与既有 `FlowClient` 同用 `@FeignClient(name = "wms-system")`，默认按 name 生成同一个 Feign 上下文 bean | `NotifyClient` 加 `contextId = "notifyClient"`（`wms-inventory/.../client/NotifyClient.java`） |
| 2 | `/wms_dock` 等 V3.2 端点 404（`No static resource wms_dock`） | 只重打了 common/inventory/pda/outbound/gateway，`wms-inbound/master/system` 的 jar 还是 12-26 的旧包 | 停服务后 7 个模块统一 `package`，确认 jar 内含 `V32DockController` / `V32NotifyController` |
| 3 | `POST /wms_outbound_order/{id}/priority` 500：`Incorrect integer value: 'admin' for column 'update_by'` | `wms_outbound_order.update_by` 是 `bigint`，V3.2 新表才是 `varchar(64)`，代码把用户名写进了旧表 | 旧表统一写 `UserContext.getUserId()`；操作日志 `oper_name` 仍写用户名 |
| 4 | 异常单/调整单提交审批 500：`Field 'id' doesn't have a default value`（`sys_flow_task`） | `sys_flow_task.id` 无自增，`BuiltinFlowService.move()` 插入未带 id | 补 `IdWorker.getId()` 作为主键 |
| 5 | `/wms_dashboard/progress`、`/exception-alert` 500：`No value specified for parameter 2`；随后 progress 又报 `Unknown column 'warehouse_id'` | `(? IS NULL OR warehouse_id=?)` 两个占位符只传了一个 `warehouseId`；`wms_pick_task` 表无 `warehouse_id` 列 | 补齐两个参数；拣货任务按仓过滤改为 `LEFT JOIN wms_outbound_order o ON o.id=t.order_id` 用 `o.warehouse_id` |
| 6 | 调整单执行幂等重放返回 `40001 调整单未审批通过` | `execute()` 先校验 `status=APPROVED`，再判断 `execute_request_id` 回放；首次成功后状态已是 `EXECUTED`，重放必然被状态校验拦住 | 幂等重放判定前置到状态校验之前（与 V3.1 PDA 幂等同一铁律） |
| 7 | 盘点计划盈亏报表盘亏 129（期望 0） | `wms_stocktake_item.diff_qty` 是生成列 `ifnull(counted_qty,0) - system_qty`，未录实盘的明细天然是负差异，报表把 PENDING 明细算成了盘亏 | 计划报表与 `/reports/stocktake` 都只统计 `counted_qty IS NOT NULL` 的明细，口径说明同步更新 |
| 8 | 前端订单池三池恒为空 | 后端 `pools` 返回裸数组，`order-pool.vue` 按 `{records}` 取 | 统一用 `Array.isArray(x) ? x : x.records || []` 兼容 |
| 9 | UI 走查「运营报表」页 console error 11 条：`Invalid prop: percentage Expected Number got String "5%"` | `el-progress` 只接受 0~100 的 Number，页面把 `pct()` 返回的带 `%` 字符串传了进去 | 新增 `pctNum()` 返回 clamp 后的 Number 供进度条，文本列仍用 `pct()` |

> 证据：`docs/evidence/v3.2/运营看板.png`、`docs/evidence/v3.2/运营报表.png`；e2e 报告写入前端 `public/e2e-report.json`（由 verify.sh 注入）。
