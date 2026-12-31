# WMS-V5.3 作业补缺与审批挂载 设计

> 版本：v1.0　日期：2026-12-31　需求见 `docs/requirements/WMS-V5.3-作业补缺与审批挂载-需求.md`，计划见 `docs/plans/WMS-V5.3-实现计划.md`

## 1. 口径假设与边界

- **出库单审核是「可选节点」**：`wms_outbound_order.audit_status` 默认 `'APPROVED'` → 存量单与未提交审核的单行为不变（4297 条既有断言零回归）；`submit-audit` 把 `CREATED` 且未分配的单置 `PENDING`；`allocate` 对 `PENDING`（待审核）与 `REJECTED`（已拒绝）返回 `40001`。审核不改变 `status` 字段本身，只在 `audit_status` 上管理，避免与 `DocStateMachine.OUTBOUND` 冲突。
- **调拨申请与调拨单分离**：`wms_transfer_apply` 记录申请与审批；审批通过时调 V4.1 `V41TransferService.create` + `approve` 生成并审核 `wms_wh_transfer`，回写 `transfer_id/transfer_no`。拒绝的申请不产生调拨单，故「未批准不得出库」由 V4.1 `out` 的 `APPROVED` 前置自然保证。
- **库内移动类单据（补货/下架/整理）都是「一次执行 = 一出一进」**：`decreaseOnHand(fromInvId, qty, TYPE_OUT, docNo)` + `increaseOnHand(new InventoryKey(same warehouse/owner/sku, toLocation, batch), qty, TYPE_IN, docNo)`，同一单据两类流水、数量相等；服务无 `@Transactional`（跨 `@DS("inv")` 独立事务，见速查 #27），执行前先在主库做状态条件 UPDATE 到 `DONE` 占位，再走库存；库存失败时把状态回滚为 `CREATED`（补偿），保证重试可用。
- **货主调拨**：同仓、同 SKU、同批次、同库位，`owner_id` 从 A 变 B：`decreaseOnHand(A 的库存行, null, "OWNER_TRANSFER_OUT")` + `increaseOnHand(InventoryKey(wh, B, sku, loc, batch))` → `OWNER_TRANSFER_IN`。
- **盲收**：查单响应字段白名单（不含 `expectedQty/planQty`，也不含 item 计划量），提交只回 `recordNo/receivedQty`；本轮不写库存（盲收只做收货登记，入库上架仍走既有入库单流程）。
- **仓库数据权限**：`sys_user_warehouse` 用户级授权；`WarehouseScopeGuard`（`wms-common`）实时查库：无登录态/admin 直通；普通用户无授权行即空集（fail-closed）。V5.3 所有带 `warehouseId` 的端点接入（查询越权 403、写入越权 40001，列表缺省收窄）。
- **审计**：`wms_data_audit_log` 只追加（无 `deleted` 列、无 update/delete 端点）；V5.2 `V52MasterService.persist()` 更新分支统一 diff 写审计（覆盖六类主数据），V5.3 单据写关键字段变更（状态/审批结果）。
- **差错率**：三类来源 = 异常单（`wms_exception_order`）、复核差异（`wms_pda_check_record.status='FAILED'`）、短拣（`wms_outbound_order_item.allocated_qty < order_qty` 的订单行）；返回三类条数 + 合计 + 分类明细。
- **异常升级**：规则表 `wms_escalation_rule`，执行端点扫描 `wms_exception_order.status IN ('OPEN','PENDING')` 且 `create_time < NOW() - threshold` 的未闭环单，写 `wms_escalation_log`（唯一键 `(rule_id, biz_id)` 只升一次）+ `wms_notify_message` 站内通知。

## 2. 模块与路由归属

| 归属 | 内容 | 路径前缀 | 权限点 |
|---|---|---|---|
| `wms-inventory`（8145） | 调拨申请/审批、货主调拨、补货、下架、库位整理、拣货合并、盲收、移动端退货/补货、审计查询、差错率、异常升级、元数据 | `/wms_inventory/v53/**` | `wms:v5:ops` / `wms:v5:audit` / `wms:v5:pda` |
| `wms-outbound`（8144） | 出库单审核（提交/通过/拒绝/分页）、波次模板 CRUD 与按模板生成波次 | `/wms_outbound_order/v53/**`、`/wms_wave/v53/**` | `wms:v5:ops` |
| `wms-master`（8142） | 主数据保存写字段级审计（无新端点） | — | — |
| `wms-common` | `WarehouseScopeGuard`、`V53ApiPerms`（fail-closed） | — | — |
| `wms-gateway`（8100） | 路由复用既有前缀（`/wms_inventory/**`、`/wms_outbound_order/**`、`/wms_wave/**`），无新增路由 | — | — |
| `wms-web` | `api/wms_v53.js` + `views/v53/{approval,ops,audit}.vue` + 菜单业务域「作业补缺」3 页 | `/v53/*` | — |

## 3. 表结构（S2 实测）

迁移 `docs/sql/V5.3__operation_gap_audit.sql` 已执行：主库表数 80 → 93，`schema_version` 14 条，重复执行 0 变更；`wms_outbound_order` 补 4 列（`audit_status/audit_by/audit_at/audit_remark`）；种子 `wms_wave_template=2 / wms_escalation_rule=2 / sys_user_warehouse=4 / wms_data_audit_log=1 / sys_menu 500701~500703=3`。

| 表 | 库 | 关键列 | 唯一键 |
|---|---|---|---|
| `wms_outbound_order`（补列） | 主库 | audit_status 默认 APPROVED / audit_by / audit_at / audit_remark | — |
| `wms_transfer_apply` | 主库 | apply_no/owner_id/from_warehouse_id/to_warehouse_id/from_location_id/to_location_id/sku_id/batch_no/qty/reason/status/transfer_id/transfer_no/approve_by/approve_at/approve_remark | `uk_apply_no` |
| `wms_owner_transfer` | 主库 | transfer_no/warehouse_id/owner_id/to_owner_id/sku_id/batch_no/location_id/qty/status | `uk_owner_transfer_no` |
| `wms_replenish_task` | 主库 | task_no/owner_id/warehouse_id/sku_id/batch_no/from_location_id/to_location_id/plan_qty/moved_qty/status/source/assignee | `uk_replenish_task_no` |
| `wms_off_shelf_task` | 主库 | task_no/owner_id/warehouse_id/sku_id/batch_no/from_location_id/to_location_id/qty/status/reason | `uk_off_shelf_task_no` |
| `wms_loc_clean_order` | 主库 | order_no/owner_id/warehouse_id/from_location_id/to_location_id/clean_type/status/item_count/total_qty | `uk_loc_clean_order_no` |
| `wms_loc_clean_item` | 主库 | order_id/order_no/sku_id/batch_no/inventory_id/suggest_qty/moved_qty/status | — |
| `wms_wave_template` | 主库 | template_code/template_name/warehouse_id/carrier/wave_type/release_mode/max_orders/enabled | `uk_wave_template_code` |
| `wms_pick_merge` | 主库 | merge_no/warehouse_id/owner_id/location_id/batch_no/sku_id/task_ids/order_nos/task_count/total_qty/status | `uk_pick_merge_no` |
| `wms_blind_receive` | 主库 | record_no/inbound_order_no/warehouse_id/owner_id/sku_id/location_id/received_qty/operator | `uk_blind_receive_no` |
| `sys_user_warehouse` | 主库 | user_id/warehouse_id | `uk_user_warehouse(user_id,warehouse_id)` |
| `wms_data_audit_log` | 主库 | biz_type/biz_id/biz_no/field_name/old_value/new_value/operator/operated_at（无 deleted） | — |
| `wms_escalation_rule` | 主库 | rule_code/rule_name/source_type/threshold_minutes/escalate_to_role/notify_channel/enabled | `uk_escalation_rule_code` |
| `wms_escalation_log` | 主库 | rule_id/rule_code/source_type/biz_id/biz_no/escalated_to/notified | `uk_escalation_once(rule_id,biz_id)` |

库存流水新增类型（`wms_inventory_txn.txn_type` 无枚举约束，直接写）：`OWNER_TRANSFER_OUT/IN`、`REPLENISH_OUT/IN`、`OFF_SHELF_OUT/IN`、`LOC_CLEAN_OUT/IN`。

## 4. 功能设计（S3）

| 编号 | 功能点 | 页面/位置 | 字段与操作 | 状态流转 | 验收标准 |
|---|---|---|---|---|---|
| F-01 | 出库单审核 | 审核审批 · 出库审核 tab | 列表：单号/仓库/状态/审核状态/审核人/审核时间；按钮「提交审核」「通过」「拒绝」 | `APPROVED→PENDING`（仅 CREATED）；`PENDING→APPROVED/REJECTED` | PENDING/REJECTED 调 `POST /wms_outbound_order/{id}/allocate` 返回 40001；通过后可分配 |
| F-02 | 调拨申请单 | 审核审批 · 调拨申请 tab | 新建（调出仓/调入仓/库位/SKU/批次/数量/理由）→ 提交 → 取消；分页筛选 status/applyNo | `CREATED→SUBMITTED→APPROVED/REJECTED`；`CREATED/SUBMITTED→CANCELLED` | 审批前不生成调拨单；乱序跃迁 40001；`requestId` 幂等 |
| F-03 | 调拨审批 | 审核审批 · 调拨申请 tab | 行内「通过」「拒绝」+ 意见 | SUBMITTED→APPROVED 同事务生成 `wms_wh_transfer` 并置 APPROVED，回写 transferNo | 通过后可调 V4.1 `out`；拒绝的单无调拨单 |
| F-04 | 货主调拨 | 库内作业 · 货主调拨 tab | 新建（仓库/库位/SKU/批次/数量/调出货主/调入货主）→ 立即执行 | CREATED→DONE | 调出库存行 `qty_on_hand` 减少 qty、`OWNER_TRANSFER_OUT` +1；调入货主新行增加 qty、`OWNER_TRANSFER_IN` +1；总量不变 |
| F-05 | 补货任务 | 库内作业 · 补货任务 tab | 新建（仓库/源库位/目标库位/SKU/批次/数量）→ 执行 → 取消；PDA 我的任务 | CREATED→DONE / CANCELLED | 执行后源库位减、目标库位增；源可用不足 40001；重复执行 40001 |
| F-06 | 库位整理 | 库内作业 · 库位整理 tab | 选源库位/目标库位 → 生成建议单（明细逐 SKU/批次）→ 确认移库 / 取消 | CREATED→CONFIRMED / CANCELLED | 确认后每条明细按建议数移库，目标库位库存 = 原 + 汇总；无可用库存不允许生成 |
| F-07 | 下架任务 | 库内作业 · 下架任务 tab | 新建（源库位→暂存位/数量/原因）→ 执行 / 取消 | CREATED→DONE / CANCELLED | 执行后源库位减、暂存位增；可用不足 40001 |
| F-08 | 波次模板 | 审计与配置 · 波次模板 tab | 模板 CRUD（编码/名称/仓库/承运商/类型/最大单数/启停）；「按模板生成波次」按钮 | — | 生成后 `wms_wave` 新增一条，orderCount ≤ maxOrders；停用模板 40001；无已分配单 40001 |
| F-09 | 拣货任务合并 | 库内作业 · 拣货合并 tab | 输入仓库/库位/批次/SKU 查询合并候选 → 生成合并单 → 完成 / 取消 | OPEN→DONE / CANCELLED | 合并单汇总 taskCount/totalQty/orderNos；源任务未全部 DONE 时完成被拒 40001 |
| F-10 | PDA 盲收 | 端点（`/pda/blind-receive/**`） | 查入库单（响应不含 expectedQty/planQty）→ 提交实收 | — | 响应 JSON 无预期数量字段；提交只回 recordNo/receivedQty；记录落 `wms_blind_receive` |
| F-11 | 移动端退货收货 | 端点（`/pda/return/**`） | 扫码查预约 → 一步收货 → 上架 | 复用 V5.1 预约/收货状态机 | 复用 V5.1 校验（非 APPROVED 40001、超计划量 40001）；收货单落库、预约转 RECEIVED |
| F-12 | 移动端补货 | 端点（`/pda/replenish/**`） | 任务列表（assignee=当前人）→ 扫码校验库位/条码 → 确认执行 | 复用 F-05 执行 | 扫码库位/条码不符 40001；确认后任务 DONE 且库存移动 |
| F-13 | 仓库数据权限 | 审计与配置 · 仓库授权 tab | 用户-仓库授权列表/保存/撤销 | — | operator1 查 warehouseId=4101 403；写入 40001；不带 warehouseId 时列表只含授权仓；admin 直通 |
| F-14 | 字段级审计追踪 | 审计与配置 · 审计追踪 tab | 列表（业务类型/单号/字段/旧值/新值/操作人/时间）；无改删入口 | 只追加 | 改主数据后同字段出现一条 old→new；同值更新不写行；改两次有两条 |
| F-15 | 差错率 | 审计与配置 · 差错率 tab | 仓库 + 天数筛选；三来源卡片 + 合计 + 明细 | — | 合计 = 异常单 + 复核差异 + 短拣；口径字段可核对 |
| F-16 | 异常升级规则 | 审计与配置 · 异常升级 tab | 规则 CRUD + 「立即扫描」按钮 | — | 超时未闭环异常单写入升级记录 + 站内通知各 1 条；再扫一次不重复 |

## 5. 接口契约（S5）

统一响应 `{code,msg,data}`；错误 HTTP 200 + 业务码（403 越权查询 / 40001 业务拒绝）；写端点带 `requestId` 幂等。

### 5.1 `wms-inventory` `/wms_inventory/v53/**`

| 接口 | 方法 | 路径 | 请求体 | 响应 | 权限点 |
|---|---|---|---|---|---|
| 元数据 | GET | `/v53/meta` | — | `{enums,owners[],warehouses[],skus[],locations[],warehouseScope[]}` | ops |
| 调拨申请创建 | POST | `/v53/transfer-apply/create` | `{requestId,ownerId,fromWarehouseId,toWarehouseId,fromLocationId,toLocationId,skuId,batchNo?,qty,reason?}` | `{id,applyNo,status,qty}` | ops |
| 调拨申请提交 | POST | `/v53/transfer-apply/submit` | `{requestId,id}` | `{id,applyNo,status}` | ops |
| 调拨申请取消 | POST | `/v53/transfer-apply/cancel` | `{requestId,id,reason?}` | `{id,status}` | ops |
| 调拨申请审批 | POST | `/v53/transfer-apply/approve` | `{requestId,id,approved,remark?}` | `{id,applyNo,status,transferId?,transferNo?}` | ops |
| 调拨申请分页 | POST | `/v53/transfer-apply/page` | `{pageNum,pageSize,applyNo?,status?,ownerId?,warehouseId?}` | `{total,records[]}` | ops |
| 调拨申请详情 | GET | `/v53/transfer-apply/{id}` | — | `{...apply}` | ops |
| 货主调拨 | POST | `/v53/owner-transfer/create` | `{requestId,warehouseId,locationId,skuId,batchNo?,qty,ownerId,toOwnerId,remark?}` | `{id,transferNo,status,qty,fromInventoryId,toInventoryId}` | ops |
| 货主调拨分页 | POST | `/v53/owner-transfer/page` | `{pageNum,pageSize,transferNo?,ownerId?}` | `{total,records[]}` | ops |
| 补货创建 | POST | `/v53/replenish/create` | `{requestId,ownerId,warehouseId,skuId,batchNo?,fromLocationId,toLocationId,qty}` | `{id,taskNo,status}` | ops |
| 补货执行 | POST | `/v53/replenish/execute` | `{requestId,taskNo}` | `{taskNo,status,movedQty}` | ops |
| 补货取消 | POST | `/v53/replenish/cancel` | `{requestId,taskNo,reason?}` | `{taskNo,status}` | ops |
| 补货分页 | POST | `/v53/replenish/page` | `{pageNum,pageSize,status?,taskNo?,warehouseId?}` | `{total,records[]}` | ops |
| 下架创建 | POST | `/v53/off-shelf/create` | `{requestId,ownerId,warehouseId,skuId,batchNo?,fromLocationId,toLocationId,qty,reason?}` | `{id,taskNo,status}` | ops |
| 下架执行 | POST | `/v53/off-shelf/execute` | `{requestId,taskNo}` | `{taskNo,status,qty}` | ops |
| 下架取消 | POST | `/v53/off-shelf/cancel` | `{requestId,taskNo,reason?}` | `{taskNo,status}` | ops |
| 下架分页 | POST | `/v53/off-shelf/page` | `{pageNum,pageSize,status?,taskNo?}` | `{total,records[]}` | ops |
| 整理建议 | POST | `/v53/loc-clean/suggest` | `{requestId,ownerId,warehouseId,fromLocationId,toLocationId,cleanType?}` | `{id,orderNo,status,itemCount,totalQty,items[]}` | ops |
| 整理确认 | POST | `/v53/loc-clean/confirm` | `{requestId,id}` | `{id,orderNo,status,movedQty,itemCount}` | ops |
| 整理取消 | POST | `/v53/loc-clean/cancel` | `{requestId,id,reason?}` | `{id,status}` | ops |
| 整理分页 | POST | `/v53/loc-clean/page` | `{pageNum,pageSize,status?,orderNo?}` | `{total,records[]}` | ops |
| 整理详情 | GET | `/v53/loc-clean/{id}` | — | `{...order,items[]}` | ops |
| 拣货合并候选 | POST | `/v53/pick/merge-candidates` | `{warehouseId?,locationId?,batchNo?,skuId?}` | `{groups:[{locationId,locationCode,batchNo,skuId,skuCode,taskCount,totalQty,taskIds,orderNos}]}` | ops |
| 拣货合并生成 | POST | `/v53/pick/merge` | `{requestId,warehouseId,locationId,batchNo?,skuId}` | `{id,mergeNo,status,taskCount,totalQty}` | ops |
| 拣货合并完成 | POST | `/v53/pick/merge/finish` | `{requestId,mergeNo}` | `{mergeNo,status}` | ops |
| 拣货合并取消 | POST | `/v53/pick/merge/cancel` | `{requestId,mergeNo,reason?}` | `{mergeNo,status}` | ops |
| 拣货合并分页 | POST | `/v53/pick/merge/page` | `{pageNum,pageSize,status?,mergeNo?}` | `{total,records[]}` | ops |
| 盲收查单 | GET | `/v53/pda/blind-receive/{inboundOrderNo}` | — | `{inboundOrderNo,warehouseId,warehouseName,ownerId,skuId,skuCode,skuName,status,items:[{itemId,skuId,skuCode}]}`（**无任何数量字段**） | pda |
| 盲收提交 | POST | `/v53/pda/blind-receive/submit` | `{requestId,inboundOrderNo,skuId,locationId?,receivedQty}` | `{recordNo,receivedQty}` | pda |
| 盲收记录分页 | POST | `/v53/pda/blind-receive/page` | `{pageNum,pageSize,inboundOrderNo?}` | `{total,records[]}` | audit |
| 退货预约扫码 | GET | `/v53/pda/return/scan?rmaNo=` | — | `{rmaNo,status,ownerId,warehouseId,skuId,skuCode,skuName,batchNo,planQty,reasonCode}` | pda |
| 移动端退货收货 | POST | `/v53/pda/return/receive` | `{requestId,rmaNo,receivedQty,goodLocationId?,badLocationId?}` | `{receiptNo,rmaNo,status,receivedQty}` | pda |
| 移动端退货上架 | POST | `/v53/pda/return/putaway` | `{requestId,receiptNo,locationId,qcResult}` | `{receiptNo,status,putawayQty}` | pda |
| PDA 补货任务 | GET | `/v53/pda/replenish/tasks?status=` | — | `{records:[{taskNo,skuCode,skuName,batchNo,fromLocationCode,toLocationCode,planQty,status}]}`（assignee=当前人） | pda |
| PDA 补货扫码 | POST | `/v53/pda/replenish/scan` | `{taskNo,locationCode,skuCode}` | `{taskNo,matched,planQty,fromLocationCode}` | pda |
| PDA 补货确认 | POST | `/v53/pda/replenish/confirm` | `{requestId,taskNo}` | `{taskNo,status,movedQty}` | pda |
| 异常升级规则保存 | POST | `/v53/escalation/rule/save` | `{id?,ruleCode,ruleName,thresholdMinutes,escalateToRole?,enabled?}` | `{id,ruleCode}` | audit |
| 异常升级规则分页 | POST | `/v53/escalation/rule/page` | `{pageNum,pageSize,enabled?}` | `{total,records[]}` | audit |
| 异常升级扫描 | POST | `/v53/escalation/run` | `{now?}` | `{scannedRules,escalated,items[]}` | audit |
| 字段审计分页 | POST | `/v53/audit/page` | `{pageNum,pageSize,bizType?,bizNo?,fieldName?}` | `{total,records[]}` | audit |
| 差错率报表 | GET | `/v53/report/error-rate?warehouseId=&days=` | — | `{days,exceptionOrders,checkDiff,shortPick,total,details:{exceptions[],checkDiffs[],shortPicks[]}}` | audit |
| 仓库授权列表 | POST | `/v53/wh-auth/list` | `{userId?}` | `{records:[{userId,username,warehouseId,warehouseCode,warehouseName}]}` | audit |
| 仓库授权保存 | POST | `/v53/wh-auth/save` | `{userId,warehouseIds[]}` | `{userId,count}` | audit |
| 仓库授权撤销 | POST | `/v53/wh-auth/revoke` | `{userId,warehouseId}` | `{userId,warehouseId}` | audit |

### 5.2 `wms-outbound` `/wms_outbound_order/v53/**` 与 `/wms_wave/v53/**`

| 接口 | 方法 | 路径 | 请求体 | 响应 |
|---|---|---|---|---|
| 出库单提交审核 | POST | `/wms_outbound_order/v53/submit-audit` | `{requestId,orderNo}` | `{orderNo,auditStatus}` |
| 出库单审核 | POST | `/wms_outbound_order/v53/audit` | `{requestId,orderNo,approved,remark?}` | `{orderNo,auditStatus,auditBy,auditAt}` |
| 出库单审核分页 | POST | `/wms_outbound_order/v53/page` | `{pageNum,pageSize,auditStatus?,orderNo?,warehouseId?}` | `{total,records[{id,orderNo,status,auditStatus,auditBy,auditAt,auditRemark,warehouseId,ownerId}]}` |
| 波次模板保存 | POST | `/wms_wave/v53/template/save` | `{id?,templateCode,templateName,warehouseId,carrier?,waveType?,releaseMode?,maxOrders?,enabled?}` | `{id,templateCode}` |
| 波次模板分页 | POST | `/wms_wave/v53/template/page` | `{pageNum,pageSize,warehouseId?,enabled?}` | `{total,records[]}` |
| 波次模板删除 | POST | `/wms_wave/v53/template/delete` | `{id}` | `{id}` |
| 按模板生成波次 | POST | `/wms_wave/v53/generate` | `{requestId,templateCode}` | `{waveNo,orderCount,waveType,templateCode}` |

## 6. 设计决策记录（S4）

- **视角沿用 V5.2 三页风格**：白卡片 + 浅灰底（`#f5f7fb`）、`el-tabs` 组织多主题页、状态 `el-tag` 语义色、操作列不固定；不引入新主题 token。效果图 `docs/design/ui/WMS-V5.3-作业补缺.html`。
- **三页收敛**：审批类（出库审核/调拨申请）一页，库内作业类（补货/下架/整理/货主调拨/拣货合并）一页，治理与配置类（波次模板/异常升级/仓库授权/审计追踪/差错率）一页 → 页面数 25 → 28，菜单新增「作业补缺」业务域 3 页。
- **未加载设计技能**：本轮以项目既有 V5.1/V5.2 页面为视觉参考与既有 token 出图（如实记录降级）。
- **PDA 三项只做端点**：盲收/移动退货/移动补货属于 `/pda` 移动端领域，本轮交付端点与 e2e（避免与 V3.1 PDA 页面耦合），后台三页不承载移动端独有交互。

## 7. 验证记录（S8 实测回填）

- **接口层**：`node scripts/e2e-v53.mjs` **740/740 断言通过**（F-01~F-16 共 16 步 + 收尾清理复核；约 2 分 55 秒）。覆盖：出库单审核节点（提交/通过/拒绝/重复动作 40001/待审或已拒不可分配/fail-closed）、调拨申请 → 审批挂载 V4.1 调拨单（草拟→待审→通过/拒绝/取消、幂等重放、审批通过自动建 APPROVED 调拨单）、货主调拨（同仓跨货主守恒 + 幂等）、补货/下架/库位整理（一出一进/多进流水、状态守卫、取消不动库存）、波次模板（maxOrders 上限、停用拒用、软删）、拣货合并（候选分组 ≥2 张、完成/取消守卫）、盲收（查单 JSON 无任何数量字段）、PDA 移动退货/补货（复用 V5.1/V5.3 内核）、仓库数据权限（授权/撤销实时生效、写越权 40001、查越权 403、仅管理员可维护）、字段级审计（改主数据写 old→new、同值不记、同字段两次两条）、差错率（三来源与 SQL 口径逐一相等、合计守恒、越权 403、不带仓收窄为授权仓）、异常升级规则（超时写升级记录+站内通知各 1 条、再次扫描不重复）。收尾清理复核 25+ 张表夹具归零、两库 `wms_request_log` 清空、`sys_session` 清空、临时授权收回。
- **前端构建**：`cd wms-web && npm run build` 通过（V5.3 三页 + `api/wms_v53.js` 无 lint/编译错误）。
- **UI 走查（截图为证）**：`ui-check-pages.mjs` **28/28 页通过，33 张截图**（V5.3 三页 `docs/evidence/v5.3/{审批与审核,库内作业,审计与配置}.png`，console error 0 / JS 异常 0 / HTTP ≥ 400 0 / 失败请求 0）；`e2e-v53-ui.mjs` 真浏览器三页交互 **129/129 断言通过**（提交审核→拒绝走 `$prompt` 填意见 / 提交审核→通过；调拨申请新建→提交→审批通过挂载调拨单；补货与下架新建→执行；整理建议→明细弹窗→确认移库；货主调拨保存并执行；候选查询→生成合并单→取消；波次模板新增→按模板生成波次→编辑 maxOrders→删除；异常升级新增规则→立即扫描；仓库授权授权→筛选→撤销；审计追踪按 `SKU-1001/shelf_life` 查种子审计 180→365；差错率四卡片数字与 SQL 口径逐一相等、明细子页签 3 个）。
- **全量门禁**：`bash scripts/verify.sh --ci --skip-build --with-ui` **18 个环节全绿、耗时 1147s**（含备份演练、负向验证、UI 28 页 33 图 + V4.1 33 / V5.1 64 / V5.2 118 / V5.3 129 交互）。各 e2e 合计 **5037 断言**：e2e-cloud 1484 + V4.0 1781 + V4.1 222 + V5.1 183 + V5.2 627 + V5.3 740；`reconcile.mjs` 0 条差异。
- **实测修复**（均已提交并沉淀坑库 #34）：
  1. `wms_outbound_order.update_by` 是存量 `bigint`，`V53OutboundService.submitAudit/audit` 的 UPDATE 去掉 `update_by = operator()`，审核人写 `audit_by`（varchar）；
  2. `wms_blind_receive` 无 `deleted` 列 → `V53OpsService.blindPage` 条件改 `WHERE 1 = 1`（另三张无 `deleted` 表：`wms_data_audit_log`、`wms_escalation_log`、`wms_loc_clean_item`）；
  3. `V53OpsService` 默认主库，PDA 退货扫码/上架读库存库表补 `wms_inventory.` 前缀；
  4. `WmsWaveBizService.generate` 不返回 `waveType`，`V53WaveService.generateByTemplate` 回填契约字段；
  5. 种子补 `sys_menu` 500704（`wms:v5:pda`，type=2 纯权限项，授 role 2/3/4）与 `sys_user_owner` 530205/530206（operator1/manager1 → 货主 1001），确保非 admin 可用且 fail-closed 语义成立；
  6. e2e 断言口径修正：DECIMAL 落库 4 位小数（`Number()` 比较）、任务号前缀以服务端为准（下架 `OF`、合并 `PM`）、多行同用户按多片段定位行、异常升级通知数按本规则 `content LIKE` 限定（多规则命中同一异常单各升一次是 `uk_escalation_once(rule_id,biz_id)` 设计）。

## 8. 修订记录

| 日期 | 版本 | 变更点 |
|---|---|---|
| 2026-12-31 | v1.0 | 初稿：S1 需求、S2 表结构与种子、S3 功能设计 F-01~F-16、S5 全部端点契约、S4 效果图决策 |
| 2026-12-31 | v1.1 | S8 回填：§7 验证记录（e2e 740/740、UI 129/129、门禁 18 环节 1147s、实测修复 6 项）；效果图落盘 `docs/design/ui/WMS-V5.3-作业补缺.html` |
