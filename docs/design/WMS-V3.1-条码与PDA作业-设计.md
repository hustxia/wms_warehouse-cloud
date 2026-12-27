# WMS-V3.1 条码与 PDA 在线作业 设计

> 日期：2026-12-26　依据：`docs/requirements/WMS-V3.1-条码与PDA作业-需求.md`、`docs/plans/WMS-V3.1-实现计划.md`
> 原则：`wms-pda` 只写自己 4 张主库表；库存/单据写操作经内部签名 Feign 调既有业务服务；扫码防错只读主库主数据，不绕过唯一写入口。

## 表结构（S2 已执行）

迁移文件：`docs/sql/V3.1__pda_barcode_taskpool.sql`（`CREATE TABLE IF NOT EXISTS` + 幂等种子），由 `scripts/db-migrate.sh` 执行并写 `schema_version`。本地库执行实测：

```text
本次执行 1 个迁移，跳过 5 个。
主库表数 35 / 库存库表数 9 / schema_version 记录 6 / 主库残留库存域表 0
wms_barcode_rule 3 / wms_label_template 3 / wms_task_pool 6 / wms_pda_check_record 2
重复执行：本次执行 0 个迁移，跳过 6 个。
```

| 表 | 关键列 | 唯一约束 | 说明 |
|---|---|---|---|
| `wms_barcode_rule` | `rule_code, doc_type, prefix, seq_len, barcode_type, check_digit, include_date, date_format, current_seq, status` | `uk_rule_code` | 校验位 `NONE/MOD10/MOD37`；`current_seq` 用条件更新递增 |
| `wms_label_template` | `template_code, doc_type, width_mm, height_mm, content, field_spec, status` | `uk_template_code` | HTML 模板 + `${field}` 占位符；`field_spec` JSON 字段清单 |
| `wms_task_pool` | `pool_no, task_type, task_id, task_no, order_id, warehouse_id, sku_id, location_id, batch_no, task_qty, status, assignee, priority, claimed_at, finished_at` | `uk_pool_no`, `uk_task(task_type,task_id)` | 状态 `POOL/ASSIGNED/DOING/DONE/CANCELLED`；抢单/指派必须条件更新 |
| `wms_pda_check_record` | `check_no, order_id, order_no, checker, request_id, checked_qty, status, detail_json, checked_at` | `uk_check_no`, `uk_request` | 状态 `PASSED/FAILED`；发运前必须存在最近 `PASSED` 记录 |

## 功能设计（S3）

| 编号 | 功能点 | 位置 | 字段与操作 | 状态流转 | 验收标准 |
|---|---|---|---|---|---|
| F-01 | 条码规则 | `wms-pda` `/pda/barcode/*` + PDA「条码规则」页 | `ruleCode/ruleName/docType/prefix/seqLen/barcodeType/checkDigit/includeDate/dateFormat`；生成、解析、CRUD | `status 1/0` | 3 类规则生成解析一致；篡改校验位被拒；并发生成不撞码 |
| F-02 | 标签模板 | `/pda/label/*` + PDA「标签模板」页 | `templateCode/templateName/docType/widthMm/heightMm/content/fieldSpec`；渲染 HTML 并打印 | `status 1/0` | 3 套模板渲染含真实 SKU/库位/批次；浏览器打印预览可见 |
| F-03 | 扫码防错 | `/pda/scan/verify` | `action/orderId/skuBarcode/locationCode/batchNo/qty/itemId/taskId`；四重校验 | — | 扫错 SKU/库位/批次/超量均返回 `40001` 与原因，下游零变化 |
| F-04 | 任务池/指派/抢单 | `/pda/tasks/*` + PDA「任务池」页 | `poolId/taskType/assignee/warehouseId/status`；同步、指派、抢单、释放、进度 | `POOL→ASSIGNED→DOING→DONE/CANCELLED` | 2 并发抢单仅 1 成功；原任务 `assignee_id` 同步 |
| F-05 | PDA 收货 | `/pda/receive` + PDA「收货」页 | `requestId/orderId/skuBarcode/batchNo/qty/expiryDate`；扫码回车提交 | 入库单 `CREATED→RECEIVING→RECEIVED` | 调既有 receive；`requestId` 回放不重复写流水 |
| F-06 | PDA 上架 | `/pda/putaway` + PDA「上架」页 | `requestId/orderId/skuBarcode/locationCode/batchNo/qty/poolId` | 入库单 `→PUTAWAY_DONE`；池 `→DONE` | 库位防错生效；上架后库存与流水恒等式成立 |
| F-07 | PDA 拣货 | `/pda/pick` + PDA「拣货」页 | `requestId/taskId/skuBarcode/locationCode/batchNo/qty/poolId` | 任务 `PENDING/ASSIGNED/DOING→DONE`；池 `→DONE` | 调 `/wms_pick_task/{id}/confirm`，`inventorySync=true` |
| F-08 | PDA 复核与发运 | `/pda/check`、`/pda/ship` + PDA「复核发运」页 | `requestId/orderId/scans[]`；`carrier/trackingNo` | 复核 `PASSED/FAILED`；出库单 `→SHIPPED` | 复核失败禁止发运；通过后 `wms_shipment` 与单据终态正确 |

## 接口设计（S5）

统一网关前缀 `/pda/** → lb://wms-pda`；统一响应 `{code,msg,data}`，业务错误也是 HTTP 200 + `code:40001`；所有写请求带 `requestId`；`Long` 主键转字符串下发。

| 接口 | 方法 | 路径 | 请求体 | 响应 `data` |
|---|---|---|---|---|
| 条码规则分页 | POST | `/pda/barcode/rules/page` | `{pageNum,pageSize,docType,status}` | `{records,total}` |
| 新增/修改/删除规则 | POST/PUT/DELETE | `/pda/barcode/rules`、`/pda/barcode/rules/{id}` | `{id?,ruleCode,ruleName,docType,prefix,seqLen,barcodeType,checkDigit,includeDate,dateFormat,status}` | `{id}` / `{updated}` / `{deleted}` |
| 生成条码 | POST | `/pda/barcode/generate` | `{ruleCode}` | `{barcode,ruleCode,docType,seq}` |
| 解析条码 | POST | `/pda/barcode/parse` | `{barcode}` | `{ruleCode,docType,payload,seq,checkDigitValid}` |
| 标签模板分页/增改删 | POST/PUT/DELETE | `/pda/label/templates/page`、`/pda/label/templates`、`/pda/label/templates/{id}` | `{id?,templateCode,templateName,docType,widthMm,heightMm,content,fieldSpec,status}` | `{records,total}` / `{id}` |
| 渲染标签 | POST | `/pda/label/render` | `{templateCode,fields:{...}}` | `{templateCode,widthMm,heightMm,html,fields}` |
| 扫码防错 | POST | `/pda/scan/verify` | `{action,orderId,skuBarcode,locationCode,batchNo,qty,itemId?,taskId?}` | `{passed:true,matched:{skuId,skuCode,locationId,batchNo,itemId,remainQty}}` |
| 任务池查询 | POST | `/pda/tasks/pool` | `{pageNum,pageSize,warehouseId,taskType,status,assignee}` | `{records,total}` |
| 同步待作业任务 | POST | `/pda/tasks/sync` | `{}` | `{added,putaway,pick}` |
| 指派任务 | POST | `/pda/tasks/assign` | `{requestId,poolId,assignee}` | `{poolId,status,assignee}` |
| 抢单 | POST | `/pda/tasks/claim` | `{requestId,poolId,assignee}` | `{poolId,status,assignee}` |
| 释放任务 | POST | `/pda/tasks/release` | `{requestId,poolId}` | `{poolId,status:'POOL'}` |
| 任务进度统计 | POST | `/pda/tasks/progress` | `{warehouseId?}` | `{total,byStatus,byType,byAssignee}` |
| PDA 收货 | POST | `/pda/receive` | `{requestId,orderId,skuBarcode,batchNo,qty,expiryDate?}` | `{orderId,receivedQty}` |
| PDA 上架 | POST | `/pda/putaway` | `{requestId,orderId,skuBarcode,locationCode,batchNo,qty,poolId?}` | `{orderId,putawayQty,inventorySync,poolStatus}` |
| PDA 拣货 | POST | `/pda/pick` | `{requestId,taskId,skuBarcode,locationCode,batchNo,qty,poolId?}` | `{taskId,pickedQty,inventorySync,poolStatus}` |
| PDA 复核 | POST | `/pda/check` | `{requestId,orderId,scans:[{skuBarcode,batchNo,qty}]}` | `{checkNo,status,checkedQty,mismatches}` |
| PDA 发运 | POST | `/pda/ship` | `{requestId,orderId,carrier,trackingNo}` | `{orderId,status:'SHIPPED',checkNo}` |

## 设计决策记录（S4）

- **效果图**：`docs/design/ui/WMS-V3.1-PDA-扫码作业.html`（390px 手持终端视口，4 屏：任务池抢单、扫码收货、扫错库位拦截、标签预览与复核发运），**用户 2026-12-26 已确认**。
- **加载技能与设计方向**：`impeccable`（定方向「工业实用风」：深石板顶栏 `#1b2430` + 朱红细条、扫码框用项目主色 `var(--app-primary)` `#e1251b` 加粗 2px 描边与柔光环、大触控按钮、左色条表任务状态、拒绝紫蓝渐变/毛玻璃/万物皆卡片）；配色与字体沿用项目 `App.vue` 的 `--app-primary` 与系统中文无衬线栈，无新增硬编码主题冲突色。
- **形态**：移动端 Web/PWA（Vue 2.7 同栈 `/pda` 路由），扫码枪键盘输入；不引入摄像头 SDK 与小程序工程（用户 2026-12-26 确认）。
- **单一写入口**：`wms-pda` 只读主库主数据做防错，所有写操作经 `InternalAuthSigner` 签名的 Feign 调既有服务，库存变动仍走 `InventoryCoreService` + V2.0 事务消息；复核记录是本模块唯一业务写入表之一。
- **任务池原子性**：抢单用 `UPDATE wms_task_pool SET status='ASSIGNED', assignee=?, claimed_at=NOW() WHERE id=? AND deleted=0 AND status='POOL'`，按 `affectedRows==1` 判定成功，避免分布式锁。
- **校验位**：MOD10 采用 Luhn 算法；MOD37 采用 36 进制加权和取模；规则解析先匹配 `prefix` 与长度，再验校验位。

## 验证记录（S8，2026-12-26 实测）

| 层 | 命令 | 结果 |
|---|---|---|
| 编译（8 模块） | `/c/dev/maven/bin/mvn -q clean package -DskipTests` | `BUILD SUCCESS`，新增 `wms-pda.jar`，8146 `/internal/health` `status=UP` |
| 接口（e2e） | `node scripts/e2e-cloud.mjs`（连续两次） | **424/424** 断言通过（V1.0~V2.0 保留 259 + V3.1 新增 165），②次同样 424/424，reset 幂等 |
| 对账 | `node scripts/reconcile.mjs --selftest` + `node scripts/reconcile.mjs` | `SELFTEST PASS`，全库对账 **0 条差异** |
| 前端构建 | `cd ../wms_warehouse-web && npm run build` | `Build complete`，含 `/pda` 路由与 PWA manifest |
| 完整门禁 | `bash scripts/verify.sh --ci --skip-build --with-ui` | **13 环节 PASS，602s，末行 `VERIFY PASS`**；含 UI **8/8 页 13 张截图**（PDA 390px 视口、console 零 error）、备份演练（`BACKUP DRILL PASS`）、负向验证 PASS |

关键现场输出摘录：

```text
  PASS  V3.1-F01 条码规则：生成/解析/MOD10 与 MOD37 校验位/自定义规则 CRUD  (284ms)
  PASS  V3.1-F02 标签模板：3 套模板渲染真实字段 + 模板 CRUD  (119ms)
  PASS  V3.1-F04 任务池：同步待作业任务、抢单互斥、释放、指派与进度  (3498ms)
  PASS  V3.1-F03 扫码防错：SKU / 库位 / 批次 / 数量四重校验与通过  (107ms)
  PASS  V3.1-F05/F06 PDA 收货与上架：经既有业务端点 + requestId 幂等 + 池任务完成  (5527ms)
  PASS  V3.1-F07 PDA 拣货：任务池抢单 + 扫错拦截 + 事务消息扣减 + 幂等  (3923ms)
  PASS  V3.1-F08 PDA 复核与发运：复核失败禁止发运，通过后发运落单  (817ms)
  PASS  V3.1-F08 PDA 鉴权与内部签名：401/403 + HMAC 合法与重放拒绝 + /internal/health  (956ms)
结果：424/424 断言通过
结果：8/8 页面通过，截图 13 张
VERIFY PASS
```

## S8 缺陷定位与修复记录

| # | 现象 | 根因 | 修复（真实代码） |
|---|---|---|---|
| 1 | `POST /pda/tasks/claim` 返回 500：`Unknown column 'status' in 'where clause'` | `TaskPoolService.checkUser()` 假设 `sys_user.status=1`，但 `sys_user` 用 `lock_until` 表达锁定，无 `status` 列 | `wms-pda/.../TaskPoolService.java`：`WHERE username=? AND deleted=0 AND (lock_until IS NULL OR lock_until < NOW())` |
| 2 | 同一 `requestId` 重放收货返回 `40001 数量超出剩余：剩余 0，提交 10` | `PdaOperationService` 先 `scanService.verify()` 再调下游幂等服务，首次成功后剩余量已扣减，回放被防错误拦 | `PdaOperationService` 新增 `replayOrNull(requestId)`（`idempotentService.findFinished`），在 `receive/putaway/pick/ship` 入口先于扫码校验判定回放 |
| 3 | V1.0 FEFO 回归出现「库存 91051 占用量期望 6 实际 10」；V3.1-F08 发货单「期望 1 实际 2」 | e2e `reset()` 只按固定 id 91004 / 订单 1001 清理，PDA 上架新建自增库存行（批次 `PDA-*`）与 90004 发货单残留污染后续回归 | `scripts/e2e-cloud.mjs reset()` 增补 `DELETE FROM wms_inventory WHERE id = 91004 OR batch_no LIKE 'PDA-%'` 与 `DELETE FROM wms_shipment WHERE order_id = 90004` |
| 4 | e2e 侧断言误报 | `eq()` 只做数值比较，字符串断言误用 `eq`；F03 通过用例误选 `PUTAWAY`（未收货剩余 0）；分配表列名误写 `qty` | 字符串断言改 `ok(String(...) === ...)`；F03 改 `RECEIVE`；`SELECT id, allocated_qty FROM wms_allocation` |

设计决策补充：PDA 幂等回放改为**共用下游 `wms_request_log` 的 `requestId`**，而非在 `wms-pda` 另建幂等表，保证「PDA 幂等」与「业务服务幂等」是同一份事实，避免双写漂移；`wms-pda` 已在 `@MapperScan` 纳入 `com.wms_warehouse.common.idempotent` 与 `com.wms_warehouse.common.mq`。
