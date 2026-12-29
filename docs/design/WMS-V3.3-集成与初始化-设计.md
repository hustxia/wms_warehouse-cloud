# WMS-V3.3 集成与初始化 设计

> 日期：2026-12-27　依据：`docs/requirements/WMS-V3.3-集成与初始化-需求.md`（F-01~F-05）
> 表结构：`docs/sql/V3.3__integration_import.sql`（7 张新表，均已实跑，`db-migrate.sh` 重跑 SKIP）
> 基线：V3.2 已交付（e2e 814/814、`verify.sh --ci` 13 环节全绿）。本版不改 V1.0~V3.2 任何端点契约与状态机。

## 1. 模块与路由归属

| 功能 | 服务 | 新表（主库） | 网关路由 |
|---|---|---|---|
| F-01 开放接口下单/取消/查询 | wms-outbound 8144 | `wms_open_app`、`wms_open_order_map` | `/open/**` |
| F-02 状态回传与重试 | wms-outbound 8144 | `wms_open_callback_task` | `/open/**`（拉取）、内部 `/internal/open/**` |
| F-03 打印机与打印任务 | wms-pda 8146 | `wms_printer`、`wms_print_job` | `/wms_printer/**`、`/wms_print_job/**` |
| F-04 主数据 Excel 导入 | wms-master 8142 | `wms_import_batch`、`wms_import_row_result` | `/wms_master_import/**` |
| F-05 库位利用率补齐 | wms-inventory 8145 | 无 | 复用 `/wms_inventory/reports/**` |

**为什么开放接口落 wms-outbound**：下单必须立即自动分配，`WmsOutboundBizService.allocate` 在本进程内，跨服务再调一次等于多一次失败面；`wms_open_*` 表也归出库域语义。
**为什么打印落 wms-pda**：V3.1 的 `wms_label_template` 实体/Mapper 在 wms-pda，跨服务读模板表会破坏「主数据口径不散落」原则。
**为什么导入落 wms-master**：五个档案的写入口都在 wms-master，导入本质是批量 upsert，不能让出库服务改主数据。

## 2. 表结构（7 张，全部主库 `wms_warehouse`）

| 表 | 用途 | 唯一键 | 关键列 |
|---|---|---|---|
| `wms_open_app` | 外部应用凭证 | `uk_app_code`、`uk_app_key` | `app_code/app_name/app_type/app_key/app_secret/warehouse_id/callback_mode/callback_url/status` |
| `wms_open_order_map` | 外部单号 ↔ WMS 单号 | `uk_ext_order(app_code, ext_order_no, doc_type)` | `wms_doc_id/wms_doc_no/ext_status/payload_hash/request_id` |
| `wms_open_callback_task` | 回传任务 | `uk_cb_event(app_code, wms_doc_id, event)` | `event/payload/status/attempt/max_attempt/next_retry_at/last_error/delivered_at` |
| `wms_printer` | 打印机档案 | `uk_printer_code` | `warehouse_id/printer_type/connection_type/address/is_default/status` |
| `wms_print_job` | 打印任务 | `uk_job_no`、`uk_job_request` | `doc_type/doc_id/doc_no/template_code/printer_code/copies/rendered_html/status/printed_at/printed_by` |
| `wms_import_batch` | 导入批次 | `uk_batch_no`、`uk_file_type(file_md5, master_type)` | `master_type/file_name/file_md5/total/inserted/updated/skipped/failed/status/operator` |
| `wms_import_row_result` | 行级结果 | 无（`idx_row_batch`） | `batch_id/batch_no/row_no/row_key/action/message` |

种子：2 个应用（`APP-DEMO` PULL、`APP-OMS` PUSH）、3 台打印机（1 台停用）、1 条演示映射（映射到 `OB-DEMO-0001`）、3 个权限点菜单（`wms:openApp:*` / `wms:print:*` / `wms:import:*`）。

## 3. 功能设计

| 编号 | 关键逻辑 | 幂等 | 状态/异常 |
|---|---|---|---|
| **F-01** 下单 | ① 验签（`OpenApiVerifier`：应用存在且启用 → 时间窗 ±5 分钟 → nonce 未用过 → HMAC 匹配）② 校验请求体（外部单号必填、明细非空、SKU 编码存在、数量>0）③ 查 `wms_open_order_map`：命中且 `payload_hash` 相同 → 直接回放（`duplicated=true`）；命中但内容不同 → `40001` ④ 未命中 → 建 `wms_outbound_order`（`ref_no=ext_order_no`，`status=CREATED`）+ 明细 → 写映射 → 调 `allocate`（`requestId="open-"+ext_order_no`）⑤ 分配异常不吞：库存不足时 allocate 会返回 `PARTIAL/CREATED` + 缺口，向下透出 `allocationStatus` | 唯一键 + `payload_hash` + `wms_request_log` 三层 | 建单一次成功；分配失败仍返回 200（业务上「单已收下、货不够」是正常态） |
| **F-01** 取消 | 仅允许 `CREATED/PARTIAL/ALLOCATED`（`DocStateMachine` 既有转移：三者均可 → `CANCELLED`）。有占用先 `cancelAllocate`（释放库存），再条件 `UPDATE ... SET status='CANCELLED' WHERE id=? AND status IN(...)`；受影响 0 行 → `40001` | 映射表存在 + `requestId` | `PICKING/PICKED/SHIPPED` 拒绝取消；取消后入队 `CANCELLED` 回传 |
| **F-01** 查询 | 按 `(app, extOrderNo)` 查映射 + 单据，返回 WMS 状态、分配/拣货/发运数量汇总、回传任务最近状态 | 只读 | 未找到 → `40001`「外部单号不存在」 |
| **F-02** 入队 | 出库单状态变化点调用 `OpenCallbackService.enqueue(appCode, order, event)`：`insert ignore` 语义（唯一键冲突即跳过）。挂点：`ship()` 成功后 `SHIPPED`；开放接口取消成功后 `CANCELLED`；`allocate()` 成功后 `ALLOCATED`（仅当该单来自开放接口，按映射反查） | 唯一键 `(app, wms_doc_id, event)` | 同一事件永不重复入队 |
| **F-02** PULL | `GET /open/api/v1/events?status=PENDING&limit=50` 按应用返回待投递任务（含载荷），`POST /open/api/v1/events/{id}/ack` 置 `SUCCESS` + `delivered_at` + 映射 `ext_status` | ACK 条件 `UPDATE ... WHERE status='PENDING'`，重复 ACK 0 行返回 `40001`「已确认」 | 外部系统按 id 去重即可 |
| **F-02** PUSH | `dispatch` 取 `status='PENDING' AND (next_retry_at IS NULL OR next_retry_at<=NOW())`，`PUSH` 应用 POST 到 `callback_url`（3s 超时）：2xx → `SUCCESS`；否则 `attempt+1`、写 `last_error`、`next_retry_at` 按 1/5/15/60/360 分钟退避，`attempt>=max_attempt` → `FAILED`。`PULL` 应用计入 `skipped` 不动 | 单条独立事务 | 逐条返回 `{taskId,result,attempt}`，单条失败不影响其他条 |
| **F-03** 打印机 | CRUD + `is_default` 互斥（设默认时同仓其他机置 0，事务内两条 UPDATE）；停用机不出现在 `options`；删除为逻辑删 | 编码唯一 | 停用机渲染 → `40001`「打印机已停用」 |
| **F-03** 渲染 | `POST /wms_print_job/render`：入参 `{docType, docId, templateCode, printerCode?, copies?, requestId}` → 取单据真实字段（出库单头+明细首行概览/包裹/发货单）→ 取模板 `content` 做 `${field}` 替换（复用 V3.1 口径，未匹配占位保留）→ 落 `wms_print_job(PENDING)` → 返回 `{jobNo, html, widthMm, heightMm, printerCode}` | `uk_job_request` 冲突 → 回放原任务 | 模板不存在/停用 → `40001` |
| **F-03** 已打印 | `POST /wms_print_job/{id}/printed`：条件 `UPDATE ... SET status='PRINTED', printed_at=NOW(), printed_by=? WHERE id=? AND status='PENDING'` | 0 行 → `40001`「任务已处理」 | — |
| **F-04** 模板 | `GET /wms_master_import/template?masterType=` 用 POI 现场生成 xlsx（表头行 + 1 行示例 + 列说明 Sheet） | 只读 | 未知类型 → `40001` |
| **F-04** 试运行 | `POST /wms_master_import/preview`（multipart `file` + `masterType`）：解析 + 逐行校验 + 与库比对（新增/更新/失败），**不写任何表** | 无 | 返回 `{totalRows, inserted, updated, failed, rows[]}` |
| **F-04** 提交 | `POST /wms_master_import/commit`：算 `file_md5` → 查 `(md5, master_type)` 已存在 → 回放该批次（`duplicated=true`，不写主数据）；否则逐行 upsert 并写批次 + 行结果；行失败不影响其他行；批次状态 `SUCCESS`（无失败）/`PARTIAL`（有失败但仍写入了行）/`FAILED`（0 行成功） | `uk_file_type` 兜底并发；批次回放 | 单行异常记 `FAILED` 行结果并继续 |
| **F-04** 校验规则 | 通用：非空、长度（编码≤64、名称≤128）、数字格式（重量/体积/容量≥0）、枚举（status 0/1、isBatch 0/1）；关联：`ZONE.warehouseCode` 必须存在、`LOCATION.zoneCode` 必须存在；行内重复编码 → 后者 `FAILED` | — | 行结果 `message` 必须含字段名 |
| **F-05** 报表补齐 | 在 `V32ReportService.locationUtilization` 增加：`noCapacityCount`、`zoneSummary[]`（按 `wms_zone` 聚合：`zoneId/zoneCode/zoneName/locationCount/usedCount/fullCount/idleCount/capacitySum/onHandSum/utilizationRate`）；新增 `locationUtilizationByZone(warehouseId)` 端点（只返回 `zoneSummary` + `summary` + `caliber` + `updatedAt`）；导出 `?dimension=zone` 复用同一方法 | 只读 | 容量 0 的库位行 `status=NO_CAPACITY`、不进平均利用率 |

## 4. 接口契约

### 4.1 开放接口（应用签名，不走登录态）

签名头：`X-Open-App`、`X-Open-Timestamp`（毫秒）、`X-Open-Nonce`、`X-Open-Signature = HMAC-SHA256(appSecret, appCode + "\n" + timestamp + "\n" + nonce)`（十六进制小写，与 `InternalAuthSigner` 同公式）。

| 方法 | 路径 | 入参 | 出参 | 说明 |
|---|---|---|---|---|
| POST | `/open/api/v1/outbound/orders` | `{extOrderNo, warehouseId?, ownerId?, customerId?, orderType?, priority?, carrier?, remark?, requestId, items:[{skuCode, qty, batchNo?}]}` | `{extOrderNo, orderId, orderNo, status, duplicated, allocationStatus, shortageQty, callbackMode}` | 幂等下单；`warehouseId` 缺省取应用配置 |
| POST | `/open/api/v1/outbound/orders/{extOrderNo}/cancel` | `{requestId, reason?}` | `{extOrderNo, orderNo, status, released, duplicated}` | 仅未拣货可取消 |
| GET | `/open/api/v1/outbound/orders/{extOrderNo}` | — | `{extOrderNo, orderNo, status, orderType, priority, carrier, trackingNo, items:[{skuId, orderQty, allocatedQty, pickedQty, shippedQty}], callback:{status, attempt, lastError}}` | 状态查询 |
| GET | `/open/api/v1/events` | `limit?=50`、`status?=PENDING` | `{appCode, callbackMode, total, rows:[{id, event, extOrderNo, orderNo, payload, attempt, status, createdAt}]}` | PULL 拉取 |
| POST | `/open/api/v1/events/{id}/ack` | — | `{id, status, deliveredAt}` | PULL 确认 |
| POST | `/internal/open/callback/dispatch` | `?limit=50` | `{scanned, pushed, skipped, failed, results:[{taskId,result,attempt,error}]}` | 内部签名，手动/定时 |

### 4.2 管理端点（登录 + 权限点）

| 方法 | 路径 | 权限点 | 说明 |
|---|---|---|---|
| POST | `/wms_open_app/page`、`GET /wms_open_app/options`、`GET /wms_open_app/{id}` | `wms:openApp:list` | 分页/下拉/详情（`app_secret` 掩码返回） |
| POST | `/wms_open_app`、`PUT /wms_open_app`、`DELETE /wms_open_app/{id}` | `wms:openApp:add/edit/remove` | CRUD（`app_secret` 为空时保留原值） |
| POST | `/wms_open_app/{id}/reset-secret` | `wms:openApp:edit` | 重置密钥，返回一次明文 |
| GET | `/wms_open_app/callback/page`、`POST /wms_open_app/callback/retry/{id}` | `wms:openApp:list` / `wms:openApp:edit` | 回传任务分页；单条重投（`FAILED/PENDING` → `attempt=0,next_retry_at=NULL`） |
| GET | `/wms_open_app/map/page` | `wms:openApp:list` | 映射查询 |
| POST | `/wms_printer/page`、`GET /wms_printer/options`、`GET /wms_printer/{id}` | `wms:print:list` | 打印机 |
| POST/PUT/DELETE | `/wms_printer`、`/wms_printer/{id}` | `wms:print:add/edit/remove` | 打印机 CRUD |
| POST | `/wms_printer/{id}/default` | `wms:print:edit` | 设默认机 |
| POST | `/wms_print_job/render` | `wms:print:add` | 渲染并建任务 |
| POST | `/wms_print_job/page`、`GET /wms_print_job/{id}`、`GET /wms_print_job/export` | `wms:print:list` | 任务分页/详情/CSV（BOM） |
| POST | `/wms_print_job/{id}/printed`、`/wms_print_job/{id}/failed` | `wms:print:edit` | 回写结果 |
| GET | `/wms_master_import/template` | `wms:import:list` | 下载模板 |
| POST | `/wms_master_import/preview`、`/wms_master_import/commit` | `wms:import:add` | 试运行 / 提交 |
| POST | `/wms_master_import/page`、`GET /wms_master_import/{batchNo}` | `wms:import:list` | 批次与行结果 |
| GET | `/wms_inventory/reports/location-utilization/zone` | `wms:report:list` | 库区维度 |
| GET | `/wms_inventory/reports/location-utilization/export?dimension=zone` | `wms:report:list` | 库区维度导出 |

### 4.3 鉴权落点（三处同步）

1. 网关 `GatewayAuthFilter.WHITE_LIST` 增 `/open`（会话校验交给应用签名）；`application.yml` 增 `/open/**` → `lb://wms-outbound`。
2. `wms-common` `AuthContextFilter.WHITE_LIST` 增 `/open`（服务内不再要求 Bearer）；开放端点自身用 `OpenApiVerifier` 验签，**不注册** `ApiPermContributor` 映射（否则会被登录态权限点二次拦截）。
3. `/internal/open/**` 前缀已由 `/internal` 白名单覆盖，复用 `InternalAuthSigner` 验签，网关不路由。

## 5. 导入模板列定义

| 类型 | 表头（顺序固定） | 业务键 | 必填 |
|---|---|---|---|
| `WAREHOUSE` | 仓库编码, 仓库名称, 地址, 联系人, 联系电话, 状态 | `warehouseCode` | 编码、名称 |
| `ZONE` | 仓库编码, 库区编码, 库区名称, 库区类型, 状态 | `zoneCode` | 前三个 |
| `LOCATION` | 仓库编码, 库区编码, 库位编码, 库位类型, 排, 列, 层, 最大容量, 是否混放, 状态 | `locationCode` | 仓库、库区、库位编码 |
| `SKU` | SKU编码, 商品名称, 条码, 规格, 单位, 重量, 体积, 保质期(天), 是否批次, 是否序列号, 状态 | `skuCode` | 编码、名称 |
| `OWNER` | 货主编码, 货主名称, 联系人, 联系电话, 状态 | `ownerCode` | 编码、名称 |

约束：单文件 ≤ 2000 行；只解析第一个 Sheet；表头必须完全一致（失败即整单拒绝，不产生批次）。

## 6. 回传任务状态机

```
            enqueue(唯一键去重)
                    │
                    ▼
                PENDING ──PUSH 2xx / PULL ack──► SUCCESS
                    │
                    ├──PUSH 失败且 attempt<max──► PENDING（next_retry_at 退避）
                    └──attempt>=max──► FAILED（可人工 retry 回 PENDING）
```

退避分钟数组：`[1, 5, 15, 60, 360]`，第 n 次失败取 `pending[n-1]`，超出取最后一项。

## 7. 口径变更与缺陷表

| 编号 | 问题 | 处置 | 影响面 |
|---|---|---|---|
| **D-01** | V3.2 `avgUtilizationRate` 把 `max_capacity<=0` 的库位按 0 计入平均，库位越多均值越低，失真 | 改为只统计 `max_capacity>0` 的库位；此类库位单列 `noCapacityCount`，明细 `status=NO_CAPACITY` | 仅数值口径；字段不变，前端展示无需改；e2e 断言改按新口径 |
| **D-02** | V3.2 库位利用率无库区维度，看不出「哪个库区满了」 | 新增 `zoneSummary` 与 `/location-utilization/zone` 端点 | 增量 |
| **D-03** | 开放接口若允许「同外部单号不同内容」直接覆盖，等于上游可以静默改单 | 首次推送写 `payload_hash`，内容不同直接拒绝 | 上线后上游改单必须走取消 + 重下 |

## 8. 验证记录（S8 实测回填）

> 实测日期：2026-12-29；环境：MySQL 8（主库 `wms_warehouse` 54 表 + 独立库存库 `wms_inventory` 9 表）、Nacos 8848、RocketMQ 5.3.1、7 个服务 + 前端 dev 9040。

| 环节 | 命令 | 结果 |
|---|---|---|
| 后端编译 | `/c/dev/maven/bin/mvn clean package -DskipTests` | `BUILD SUCCESS`（8 模块） |
| 前端构建 | `npm run build`（CI 门禁 8/9） | 构建成功，console 无报错 |
| 迁移幂等 | `bash scripts/db-migrate.sh`（门禁 3/9） | 本次执行 0 个迁移、跳过 9 个；`schema_version` 9 条 |
| 全量 e2e | `node scripts/e2e-cloud.mjs` | **1481/1481** 断言通过（V1.0~V3.2 基线 814 + V3.3 新增 667，≥900 目标达成） |
| 增量对账 | `node scripts/reconcile.mjs --selftest` + `node scripts/reconcile.mjs` | 造差异→冲销→0 条差异；全库 0 条差异 |
| UI 实机走查 | `TOKEN=... node scripts/ui-check-pages.mjs` | **13/13** 页面通过、18 张截图（含 V3.3 三页），console error / JS 异常 / HTTP>=400 均 0 |
| CI 门禁 | `bash scripts/verify.sh --ci --skip-build --with-ui` | **13 环节全绿**（含备份→破坏→恢复→0 差异演练与负向验证），耗时 413s |

**首轮 e2e 失败与修复**（详见 `D:/workspace/dev-doc/02-坑/测试与基线.md` #29）：3 处 e2e 断言口径错误（`eq` 漏传 `expected`、`LongIdJacksonConfig` 序列化字符串与数字严格相等、批次总数断言早于多类型导入 step）+ 1 处真实业务 bug——`V32ReportService.buildZoneSummary` 只按 `status=="IDLE"` 累加 `idleCount`，漏算 V3.3 新增的 `NO_CAPACITY` 空库位，破坏库区级 `used+idle=locationCount` 守恒；已改为与库位级同口径的 `idleCount = rows.size() - usedCount`。仅停 `8145` 后 `mvn -q -pl wms-inventory -am package -DskipTests` 重打并重启即全绿。
