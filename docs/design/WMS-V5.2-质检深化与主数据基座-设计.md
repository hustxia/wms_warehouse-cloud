# WMS V5.2 质检深化与主数据基座 设计

> 版本：v1.0　日期：2026-12-31　需求见 `docs/requirements/WMS-V5.2-质检深化与主数据基座-需求.md`，计划见 `docs/plans/WMS-V5.2-实现计划.md`

## 1. 口径假设与边界

- 主数据（供应商 / 客户 / 承运商 / 包装单位 / 班组 / 人员）是**全局档案**：不做 `owner_id` 隔离，不做数据权限；写操作走 `wms:v5:md` 权限点。
- 质检单带 `owner_id`：读越权 `403`，写越权 `code:40001`（沿用 `OwnerScopeGuard`）。
- 所有新表在主库 `wms_warehouse`；库存写入只经 `InventoryCoreService`（`@DS("inv")`），读库存用 `wms_inventory.wms_inventory` 显式 schema。服务类**不加 `@DS`/`@Transactional`**，避免跨库事务。
- 质检冻结**不复用 `wms_qc_hold`**：其 `uk_hold_batch(owner,warehouse,sku,batch,hold_type)` 是「一批次一类型一条」，而质检单可对同一批次反复开单。改为 `wms_qc_order.lock_state/lock_inv_id/locked_qty` 自记账，冻结/解冻用 `InventoryCoreService.lock|unlock(invId, qty, "QC_HOLD", qcNo)`，按 `qcNo` 作 `holdRef` 可精确对账。
- 出库质检不合格不直接改出库单：留 `wms_qc_order.outbound_block=1` 标记 + `qc/outbound-release` 显式解锁，下游 V5.3 订单审核/复核消费该标记。

## 2. 模块与路由归属

| 归属 | 内容 | 路径前缀 | 权限点 |
|---|---|---|---|
| `wms-master`（8142） | 六类主数据 CRUD、库位温区、温区校验 | `/wms_master/v52/**` | `wms:v5:md`（`V52ApiPerms`） |
| `wms-inventory`（8145） | 质检单主线、抽样/检验/判定/让步/免检/报告/追溯、抽样规则与检验项配置 | `/wms_inventory/v52/**` | `wms:v5:qc`（`V52ApiPerms`） |
| `wms-common` | `V52ApiPerms`（fail-closed 端点映射） | — | — |
| `wms-gateway`（8100） | 新增 `Path=/wms_master/**` → `lb://wms-master` | — | — |
| `wms-web` | `api/wms_v52.js` + `views/v52/{qc,qc-config,master}.vue` + 菜单业务域「质量管理」（3 页） | `/v52/*` | — |

## 3. 表结构（S2 实测）

迁移文件：`docs/sql/V5.2__qc_master_data.sql`（执行结果见 §7）。

| 表 | 库 | 关键列 | 唯一键 |
|---|---|---|---|
| `wms_supplier` | 主库 | supplier_code/name/contact/phone/address/status/remark | `uk_supplier_code` |
| `wms_customer` | 主库 | customer_code/name/contact/phone/address/status/remark | `uk_customer_code` |
| `wms_carrier` | 主库 | carrier_code/name/contact/phone/service_level/status/remark | `uk_carrier_code` |
| `wms_pack_unit` | 主库 | unit_code/unit_name/base_unit/conv_rate/status/remark | `uk_pack_unit_code` |
| `wms_team` | 主库 | team_code/team_name/leader/status/remark | `uk_team_code` |
| `wms_staff` | 主库 | staff_no/staff_name/team_id/phone/status/remark | `uk_staff_no` |
| `wms_qc_sampling_rule` | 主库 | rule_code/rule_name/apply_category_id/aql_level/sample_ratio/sample_table/enabled | `uk_qsr_code` |
| `wms_qc_inspect_item` | 主库 | item_code/item_name/apply_category_id/inspect_method/standard/required/enabled | `uk_qii_code` |
| `wms_qc_order` | 主库 | qc_no/owner_id/warehouse_id/sku_id/batch_no/qty/source_type/source_no/supplier_id/rule_id/rule_code/sample_qty/status/judgement/inspector/judged_by/judged_at/exempt/exempt_rule_id/lock_state/lock_inv_id/locked_qty/outbound_block/outbound_release_by/outbound_release_at/inspection_note/close_reason/request_id | `uk_qco_no` |
| `wms_qc_item` | 主库 | qc_order_id/qc_no/item_code/item_name/standard/sample_qty/defect_qty/result/remark | `uk_qci_order_item(qc_order_id,item_code)` |
| `wms_qc_concession` | 主库 | concession_no/qc_order_id/qc_no/reason/customer_agree_by/apply_by/apply_at/approve_status(0/1/2/3)/approve_by/approve_at/approve_comment | `uk_qcc_no` |
| `wms_qc_exemption` | 主库 | exemption_type(SKU/SUPPLIER)/ref_id/ref_name/reason/enabled | `uk_qce_type_ref(type,ref_id)` |
| `wms_qc_exempt_log` | 主库 | qc_order_id/qc_no/rule_id/rule_type/ref_id/reason/operator | — |

既有表加列（幂等 `information_schema + PREPARE`，默认值 `NORMAL`，不改历史语义）：

- `wms_location.temp_zone VARCHAR(16) NOT NULL DEFAULT 'NORMAL'`（NORMAL/CHILL/FROZEN/HAZMAT）
- `wms_sku.temp_zone VARCHAR(16) NOT NULL DEFAULT 'NORMAL'`（存储温区要求）

种子：供应商 3 / 客户 3 / 承运商 3 / 包装单位 4 / 班组 2 / 人员 4 / 抽样规则 3 / 检验项 5 / 免检规则 1 / 质检单 3（JUDGED-PASS / SAMPLING / JUDGED-FAIL-拦截）+ 检验项结果 5 + 让步申请 1（待审批 `approve_status='1'`）；流程定义 `wms_qc_concession`（id 500003）；`sys_menu` 500601~500603。

## 4. 功能设计（S3）

| 编号 | 功能点 | 页面 / 位置 | 字段与操作 | 状态流转 | 验收标准 |
|---|---|---|---|---|---|
| F-01 | 供应商档案 | 主数据基座 · 供应商 tab | 列表（编码/名称/联系人/电话/状态/备注）、新增/编辑弹窗、删除（被入库单引用拒绝） | status 1↔0 | 编码重复 40001；被引用删除被拒；停用后不可作为新质检单来料供应商 |
| F-02 | 客户档案 | 主数据基座 · 客户 tab | 同上（被出库单 `customer_id` 引用拒绝删除） | status 1↔0 | 同上 |
| F-03 | 承运商档案 | 主数据基座 · 承运商 tab | 列表含服务等级（STANDARD/EXPRESS/SAME_DAY） | status 1↔0 | 非法服务等级 40001 |
| F-04 | 包装单位 | 主数据基座 · 包装单位 tab | 单位编码/名称/基本单位/换算率 | status 1↔0 | 换算率 ≤0 拒；基本单位自身换算率≠1 拒 |
| F-05 | 班组与人员 | 主数据基座 · 班组/人员 tab | 班组编码/名称/组长；人员工号/姓名/班组/电话 | status 1↔0 | 工号重复 40001；班组被人员引用不可删 |
| F-06 | 温区与隔离 | 主数据基座 · 库位温区 tab | 库位温区下拉保存；「温区校验」弹窗选 SKU+库位出结论 | — | 不匹配返回 `compatible:false`；同库位混放不同温区判不兼容 |
| F-07 | 质检单主线 | 质检作业 · 新建 | 新建（货主/仓库/SKU/批次/数量/来源/来源单/供应商/是否冻结）；列表筛选 qcNo/status/judgement/sourceType/batchNo | CREATED → SAMPLING → JUDGED → CLOSED | 乱序跃迁 40001；`requestId` 幂等返回同单 |
| F-08 | 来料质检冻结 | 质检作业 · 新建（冻结开关） | `freeze=true` 时按「该批次可用量 与 送检量 取小」`lock(QC_HOLD, qcNo)` | lock_state NONE→LOCKED→RELEASED | 冻结后 `qty_locked` 增加 = locked_qty、`LOCK` 流水 +1；PASS 后 `UNLOCK` +1、`qty_locked` 回落 |
| F-09 | 出库质检拦截 | 质检作业 · 判定 FAIL(OUTGOING) | 判定弹窗；`outbound_block=1`；按钮「解除出库拦截」 | block 1→0 | FAIL 后 block=1 且记录操作人；解除后 block=0 且保留留痕 |
| F-10 | 抽样规则 | 质检基础配置 · 抽样规则 tab | 规则编码/名称/适用品类(0=默认)/AQL 等级/抽样比例/样本映射 JSON/启停 | enabled 1↔0 | 新增只插数据；按「品类精确优先→默认」匹配；停用不参与匹配 |
| F-11 | 检验项目与判定 | 质检基础配置 · 检验项目 tab / 抽样弹窗 | 检验项编码/名称/方法/标准/必检；抽样弹窗逐项填不合格数 | — | 必检项缺失 40001；有不合格项判 PASS 或有 0 不合格判 FAIL 均 40001 |
| F-12 | 让步接收 | 质检作业 · 申请让步 / 审批让步 | 申请（理由 + 客户同意人）→ `FlowClient` SUBMIT；审批弹窗通过/拒绝 + 意见 | approve_status 0→1→2/3 | 未审批时判定恒为 FAIL；通过后 judgement=CONCESSION 且解冻；拒绝维持 FAIL 与冻结 |
| F-13 | 质检报告与追溯 | 质检作业 · 报告弹窗 | 报告（表头 + 检验项 + 判定 + 让步记录 + 追溯链）可打印；追溯按批次/单号 | — | 报告字段齐全；trace 能按批次反查质检单与库存流水 |
| F-14 | 免检规则 | 质检基础配置 · 免检规则 tab / 新建质检单 | 类型 SKU/SUPPLIER + 对象 + 依据；命中直接 JUDGED/PASS | — | 命中后 exempt=1、`wms_qc_exempt_log` 有行；停用后不再免检 |

## 5. 接口契约（S5）

统一响应 `{code,msg,data}`；错误为 HTTP 200 + 业务码（403 越权 / 40001 业务拒绝）。写接口带 `requestId` 幂等。

### 5.1 质检族 `/wms_inventory/v52/**`（权限点 `wms:v5:qc`）

| 接口 | 方法 | 路径 | 请求体 | 响应 |
|---|---|---|---|---|
| 元数据 | GET | `/v52/meta` | — | `{enums, owners[], warehouses[], skus[], locations[], suppliers[], rules[], items[]}` |
| 新建质检单 | POST | `/v52/qc/create` | `{requestId, ownerId, warehouseId, skuId, batchNo, qty, sourceType, sourceNo?, supplierId?, freeze?, remark?}` | `{id, qcNo, status, judgement, exempt, sampleQty, ruleCode, lockState, lockedQty, lockInvId}` |
| 抽样录入 | POST | `/v52/qc/sample` | `{requestId?, qcNo, inspector?, items:[{itemCode, defectQty, result?}]}` | `{qcNo, status, itemCount, unqualifiedCount}` |
| 判定 | POST | `/v52/qc/judge` | `{requestId?, qcNo, judgement, note?, inspector?}` | `{qcNo, status, judgement, lockState, outboundBlock}` |
| 关闭 | POST | `/v52/qc/close` | `{qcNo, closeReason?}` | `{qcNo, status}` |
| 解除出库拦截 | POST | `/v52/qc/outbound-release` | `{qcNo, remark?}` | `{qcNo, outboundBlock, releasedBy, releasedAt}` |
| 申请让步 | POST | `/v52/qc/concession/apply` | `{requestId?, qcNo, reason, customerAgreeBy?}` | `{concessionId, concessionNo, approveStatus}` |
| 审批让步 | POST | `/v52/qc/concession/approve` | `{concessionId, approved, comment?}` | `{concessionId, approveStatus, judgement, lockState}` |
| 分页 | POST | `/v52/qc/page` | `{pageNum, pageSize, qcNo?, status?, judgement?, sourceType?, batchNo?, ownerId?}` | `{total, pageNum, pageSize, records[]}` |
| 详情 | GET | `/v52/qc/{id}` | — | `{...order, items[], concession, exemptLog}` |
| 质检报告 | GET | `/v52/qc/report?qcNo=` | — | `{header, items[], concession, trace[]}` |
| 追溯 | GET | `/v52/qc/trace?batchNo=&qcNo=` | — | `{orders[], txns[], holds[]}` |
| 抽样规则分页 | POST | `/v52/sampling-rule/page` | `{pageNum,pageSize,ruleCode?,enabled?}` | `{total, records[]}` |
| 抽样规则保存 | POST | `/v52/sampling-rule/save` | `{id?, ruleCode, ruleName, applyCategoryId?, aqlLevel?, sampleRatio, sampleTable?, enabled?, remark?}` | `{id, ruleCode}` |
| 抽样规则删除 | POST | `/v52/sampling-rule/delete` | `{id}` | `{id}` |
| 检验项分页 | POST | `/v52/inspect-item/page` | `{pageNum,pageSize,itemCode?,enabled?}` | `{total, records[]}` |
| 检验项保存 | POST | `/v52/inspect-item/save` | `{id?, itemCode, itemName, applyCategoryId?, inspectMethod?, standard?, required?, enabled?, remark?}` | `{id, itemCode}` |
| 检验项删除 | POST | `/v52/inspect-item/delete` | `{id}` | `{id}` |
| 免检规则分页 | POST | `/v52/exemption/page` | `{pageNum,pageSize,exemptionType?,enabled?}` | `{total, records[]}` |
| 免检规则保存 | POST | `/v52/exemption/save` | `{id?, exemptionType, refId, reason, enabled?, remark?}` | `{id}` |
| 免检规则删除 | POST | `/v52/exemption/delete` | `{id}` | `{id}` |

### 5.2 主数据族 `/wms_master/v52/**`（权限点 `wms:v5:md`）

| 接口 | 方法 | 路径 | 请求体 | 响应 |
|---|---|---|---|---|
| 元数据 | GET | `/v52/meta` | — | `{tempZones[], serviceLevels[], suppliers[], customers[], carriers[], packUnits[], teams[]}` |
| 供应商分页 | POST | `/v52/supplier/page` | `{pageNum,pageSize,keyword?,status?}` | `{total, records[]}` |
| 供应商保存 | POST | `/v52/supplier/save` | `{id?, supplierCode, supplierName, contact?, phone?, address?, status?, remark?}` | `{id, supplierCode}` |
| 供应商删除 | POST | `/v52/supplier/delete` | `{id}` | `{id}` |
| 客户分页/保存/删除 | POST | `/v52/customer/{page,save,delete}` | 同构（customerCode/customerName/...） | 同上 |
| 承运商分页/保存/删除 | POST | `/v52/carrier/{page,save,delete}` | 同构（carrierCode/carrierName/serviceLevel/...） | 同上 |
| 包装单位分页/保存/删除 | POST | `/v52/pack-unit/{page,save,delete}` | 同构（unitCode/unitName/baseUnit/convRate/...） | 同上 |
| 班组分页/保存/删除 | POST | `/v52/team/{page,save,delete}` | 同构（teamCode/teamName/leader/...） | 同上 |
| 人员分页/保存/删除 | POST | `/v52/staff/{page,save,delete}` | 同构（staffNo/staffName/teamId/phone/...） | 同上 |
| 库位温区分页 | POST | `/v52/location/page` | `{pageNum,pageSize,warehouseId?,tempZone?,locationCode?}` | `{total, records[{id, locationCode, warehouseId, warehouseName, tempZone, status}]}` |
| 库位温区保存 | POST | `/v52/location/save` | `{id, tempZone}` | `{id, tempZone}` |
| 温区校验 | POST | `/v52/temp-check` | `{skuId, locationId}` | `{compatible, skuTempZone, locationTempZone, existingTempZones[], message}` |

## 6. 设计决策记录（S4）

- **视角沿用 V5.1 三页风格**：白卡片 + 浅灰底（`#f5f7fb`）、`el-tabs` 组织配置类页面、状态用 `el-tag` 语义色；不引入新主题 token。效果图 `docs/design/ui/WMS-V5.2-质检与主数据.html`。
- **配置类页面用页内 tab 而非多页**：抽样规则 / 检验项目 / 免检规则同属「质检基础配置」，六类主数据同属「主数据基座」，用 tab 收敛为 3 个路由（质检作业 / 质检基础配置 / 主数据基座），菜单 3 页、页面数 22 → 25，符合排期出口准则。
- **未加载设计技能**：本轮以项目现有 V5.1 页面为视觉参考 + 既有 token 出图，未加载 `impeccable` / `ui-ux-design-pro`（沿用项目主题约束，避免单页割裂）；按技能要求如实记录此处降级。
- **幂等实现**：写端点统一 `beginOrReplay` → 业务 → `finish`，记录落主库 `wms_request_log`（与业务表同库），库存调用不进幂等判定。重放判定包在状态守卫之外（首次成功后状态已前进，重放必须能回放）；服务无 `@Transactional`，业务异常时手工删除占位，保证同 `requestId` 可重试。

## 7. 验证记录（S8 实测回填）

### 7.1 分层验证结果（2026-12-31 实测）

| 层 | 命令 / 方式 | 结果 |
|---|---|---|
| S2 迁移幂等 | `bash scripts/db-migrate.sh` 重复执行 `V5.2__qc_master_data.sql` | 首次建 13 表 + 种子；重复执行 0 变更；主库表数 67 → 80（含 `schema_version` 第 13 条 `V5.2__qc_master_data`） |
| 后端编译 / 打包 | `mvn -q -pl wms-inventory -am -DskipTests package`、`mvn -q -pl wms-master -am -DskipTests package`、`mvn -q -pl wms-common -am -DskipTests package` | 通过（先 `cloud-down.sh --only 8145/8142` 再打包） |
| 后端接口 e2e | `node scripts/e2e-v52.mjs` | **627/627 断言通过**（F-01~F-14） |
| 前端交互 e2e | `TOKEN=<admin 会话> node scripts/e2e-v52-ui.mjs` | **118/118 断言通过**（三页全状态机） |
| 页面走查 | `node scripts/ui-check-pages.mjs` | **25/25 页通过，30 张截图**（V5.2 三页：`docs/evidence/v5.2/{质检作业,质检基础配置,主数据基座}.png`），console / JS / HTTP≥400 错误均为 0 |
| 全量门禁 | `bash scripts/verify.sh --ci --skip-build --with-ui` | **VERIFY PASS，17 个环节通过，耗时 897s**；e2e 合计 4297/4297（e2e-cloud 1484 + e2e-v40 1781 + e2e-v41 222 + e2e-v51 183 + e2e-v52 627），页面交互 33/33 + 64/64 + 118/118，备份演练与负向验证通过 |

### 7.2 e2e-v52 覆盖（F-01~F-14）

| 需求 | 关键断言（节选） |
|---|---|
| F-01 权限与元数据 | `operator1` 访问未注册资源 HTTP 403（业务码 403）、已授权资源 200；admin 访问未知资源 40000；`meta` 返回六档案/质检状态/来源/来源类型/判定枚举 |
| F-02 供应商档案 | 必填、状态 0/1、编码唯一；停用供应商建质检单被拒；建单失败后 `wms_request_log` 占位已释放，同 `requestId` 重试成功；`sampleQty='1'` 字符串归一化 |
| F-03 客户/承运商/包装单位 | 必填与唯一、包装单位换算率必须 > 0、承运商服务等级枚举校验 |
| F-04 班组与人员 | 人员保存后 `teamName` 回填；有人员的班组不可删；重复删除返回 40400 |
| F-05 库位温区 | `location/save` 更新 `temp_zone`（审计列 `update_by` 写用户 ID）；`temp-check` 三种结果：温区兼容 / 不一致 / 混放 |
| F-06 质检单创建 | 必填校验、来源类型枚举、SKU 温区与库位温区冲突拦截、冻结数量取 `min(qty_available, qty)`（INV1 200 行建 120 冻结 → `lockedQty=120`） |
| F-07 冻结 | 建单后 `lock_state=LOCKED`、`wms_inventory.qty_locked=120.000`、库存流水新增 1 条 `LOCK`（`qty_change=0`、`ref_order_no=qcNo`） |
| F-08 抽样与判定（PASS 线） | 非法抽样明细不改状态（明细校验先于落库）；抽样幂等重放返回 `replayed:true`；直接判定 `CONCESSION` 被拒；全合格判 FAIL 被拒；PASS 判定后解冻 `qty_locked=0.000`、`UNLOCK` 流水 1 条、状态 `JUDGED`；重复判定 40001；关闭后重复关闭 40001 |
| F-09 让步审批 | FAIL 判定保留冻结；让步申请幂等；内置流 `SUBMIT` 任务落库；`operator1` 角色不足返回业务码 403 且让步字段不变；admin 审批通过后 `approve_status='2'`、`judgement='CONCESSION'`、`lock_state='RELEASED'`、`UNLOCK` 1 条、`qty_available` 恢复 50.000；处于审批中的单不可关闭 |
| F-10 抽样规则 | 品类规则精确优先于默认规则；`sampleTable` 100→5、30→1、300→20；停用 A 后回落 B 比例 0.3（33→10）；删除后回落默认规则（50→5）；停用/删除后建单使用新规则 |
| F-11 检验项目模板 | 扩展 4 项后抽样弹窗/校验按新模板执行（必检项必填） |
| F-12 出库不合格拦截 | `OUTGOING` 来源判定 FAIL → `outbound_block=1`；`outbound-release` 后清 0 并写放行人与时间 |
| F-13 报告 / 追溯 / 分页 / 守恒 | 报告字段完整；按状态/判定/来源过滤分页 total 正确；批次追溯链路节点齐全；库存行 `qty_on_hand = Σ qty_change` 守恒；工程删除全部软删可复核 |
| F-14 免检规则 | SKU 级免检：建单即 `exempt=1 status=JUDGED judgement=PASS sampleQty=0`，`wms_qc_exempt_log` 1 条，不冻结；停用后建单走正常 CREATED；供应商级免检生效；SKU 免检优先于供应商（`rule_id` 命中 SKU 规则） |
| 货主隔离 | `owner_b` 读详情/报告 403；`trace` 返回 `orders=0, txns=0`（跨货主批次不泄漏流水）；越权建单 40001；列表 total 0 |

### 7.3 实测缺陷与修复（均为本轮发现并修复后复测通过）

| # | 现象 | 根因 | 修复 | 复测 |
|---|---|---|---|---|
| 1 | 「已判定再判应返回 40001」实际 200，且解冻/拦截标志可被反复覆盖 | `judge()` 的条件 UPDATE 的 SET 漏写 `status='JUDGED'`，`WHERE status='SAMPLING'` 仍命中 | SET 首项补 `status = 'JUDGED'`，保留 `WHERE id=? AND status='SAMPLING'` | e2e「重复判定 40001」通过；UI 判定后列表状态为已判定 |
| 2 | `location/save` 500：`Incorrect integer value: 'admin' for column 'update_by'` | `wms_location` 是 V1.0 存量表，`update_by` 为 `bigint` 用户 ID；V5.2 新表才是 `varchar(64)` 用户名 | 该处审计列改写 `UserContext.getUserId()`（与 `wms_sku` 等存量表一致） | 温区保存与 `temp-check` 三态全通过 |
| 3 | 同 `requestId` 重放 `sample/judge/concessionApply` 被拒（「当前状态不允许…」） | 幂等回放判定写在状态守卫之后，首次成功后状态已前进 | `idempotent(reqId, action, supplier)` 包在状态守卫之外；本服务无 `@Transactional`，失败时手工 `DELETE FROM wms_request_log` 释放占位 | 重放回 `replayed:true` 且不重复写流水；失败后同 `requestId` 重试成功 |
| 4 | 非法抽样明细导致订单已进 `SAMPLING` 但明细未写入 | 先 UPDATE 订单状态、后校验/插入明细 | `sample()` 先对全部明细执行只校验的 `prepareItem()` 组装待插列表，全部合法后才条件 UPDATE 并插入 | 非法明细时订单仍为 `CREATED` |
| 5 | 货主用户按批次追溯可能探知无权限订单的库存流水 | 收窄后 `orders` 为空时仍按 `batchNo` 查库存流水 | `trace()` 中若按货主收窄后 `orders.isEmpty()` 则置 `batch=null`，不返回库存流水 | `owner_b` trace 返回 `orders=0 txns=0` |
| 6 | 主数据页切到「库位温区」页签后点「温区校验」无反应，弹窗挂载失败 | 模板 `v-for="f in entities[tab].fields"`，`entities.location` 无 `fields` → `Cannot read properties of undefined`，整个组件 render 失败 | 新增计算属性 `formFields () { return (this.entities[this.tab] || {}).fields || [] }`，模板改遍历 `formFields` | UI 交互脚本温区校验弹窗显示「温区兼容」 |

### 7.4 复现方式

```bash
cd /d/workspace/codegen-demo-target/wms_warehouse-cloud
node scripts/e2e-v52.mjs                              # 627 断言（独立夹具，自动清理）
TOKEN=<admin 会话 token> node scripts/e2e-v52-ui.mjs   # 118 断言（真浏览器三页全状态机）
node scripts/ui-check-pages.mjs                       # 25 页走查 + 截图到 docs/evidence/
bash scripts/verify.sh --ci --skip-build --with-ui    # 17 环节全量门禁（服务与前端在跑时）
```

## 8. 修订记录

| 日期 | 版本 | 变更点 |
|---|---|---|
| 2026-12-31 | v1.0 | 初稿：S0 检索对齐、S1 需求、S2 表结构（已实测建表）、S3 功能设计、S5 接口契约 42 端点、S4 设计决策 |
| 2026-12-31 | v1.1 | S8 实测回填 §7：迁移幂等/打包/e2e-v52 627、e2e-v52-ui 118、走查 25 页 30 图、全量门禁 17 环节 897s、4297/4297；补 §7.3 六项实测缺陷与修复（judge 漏写目标状态、存量表审计列类型、幂等重放先于状态守卫、sample 先校验后落库、trace 防跨货主泄漏、前端 formFields 兜底） |
