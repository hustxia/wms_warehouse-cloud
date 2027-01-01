# WMS-V5.6 行业扩展与硬件 设计

> 版本：v1.0　日期：2027-01-01　需求见 `docs/requirements/WMS-V5.6-行业扩展与硬件-需求.md`，计划见 `docs/plans/WMS-V5.6-实现计划.md`

## 1. 口径假设与边界

- **门槛如实记录**：无真实硬件/协议文档、无危化/医药冷链资质、无历史归档文件、无外接 BI 选型；按用户确认的 V5.4 示范口径，实现设备档案 + 独立适配层 + 模拟数据/模拟采集 + 独立验收脚本。**本批不进 `verify.sh` 主线断言**，未接设备时主线门禁仍全绿。
- **库存零写**：本版不调用 `InventoryCoreService`，不写 `wms_inventory` / `wms_inventory_txn`；2D 库位图只读展示库存，显式 `wms_inventory.wms_inventory` schema 前缀；归档仅登记只读元数据与样本，不删改真实流水表。
- **数据源与事务**：19 张新表全在主库 `wms_warehouse`，`wms_printer` 补 `device_id`；`V56Support` / `V56DeviceService` / `V56HardwareService` / `V56IndustryService` 均**不加 `@DS`、不加 `@Transactional`**（默认主库）。
- **幂等与状态机**：所有写端点先 `requestId` 回放、再做状态校验（`WmsIdempotentService`），重放带 `replayed`；状态跃迁全部条件 UPDATE 影响行数=1。
- **只追加表（7 张无 `deleted`）**：`wms_device_usage_log`、`wms_ptl_signal_log`、`wms_rfid_read_log`、`wms_scale_reading_log`、`wms_temp_sample_log`、`wms_archive_sample_txn`、`wms_report_export_log`，查询 SQL 不拼 `deleted = 0`。
- **明确不做**：真实硬件协议驱动、AGV/自动分拣机控制、3D 库位渲染、危化合规审批、真实归档删除/分区、自研报表设计器。

## 2. 模块与路由归属

| 归属 | 内容 | 路径前缀 | 权限点 |
|---|---|---|---|
| `wms-inventory`（8145） | `V56Support` + `V56DeviceService` + `V56HardwareService` + `V56IndustryService` + `V56Controller` | `/wms_inventory/v56/**` | `wms:v5:device` / `wms:v5:hardware` / `wms:v5:industry` |
| `wms-inventory`（8145） | `V56ApiPerms`（位于模块内 `common/auth/`，**不改 wms-common**）fail-closed | — | 50 端点全覆盖 |
| `wms-gateway`（8100） | 复用 `/wms_inventory/**` 路由，无新增路由 | — | — |
| `wms-web` | `api/wms_v56.js` + `views/v56/{device,hardware,industry}.vue` + `router/index.js` 追加 `/v56/*` | `/v56/*` | `sys_menu` 501001~501003 授 role 2/3/4；菜单归组待主 agent 合并 |

## 3. 表结构（待主 agent 串行执行迁移后回填实测）

迁移文件 `docs/sql/V5.6__industry_hardware.sql`（幂等：`CREATE TABLE IF NOT EXISTS` / `information_schema + PREPARE` 条件加列，`utf8mb4`），含 19 张主库新表、`wms_printer.device_id` 补列、中文种子与 `sys_menu` 501001~501003（授 role 2/3/4）。

| 表 | 关键列 | 特性 |
|---|---|---|
| `wms_device` | `device_code/device_name/device_type/warehouse_id/location_id/connection_type/address/protocol_code/status/simulated/last_heartbeat` | `uk_device_code` + deleted |
| `wms_device_usage_log` | `device_id/device_code/task_type/task_no/biz_no/start_time/end_time/duration_sec` | **只追加**，`uk_usage_task(device_id,task_type,task_no)` |
| `wms_voice_pick_session` | `session_no/pick_task_no/device_id/warehouse_id/status/step_no/total_steps/confirmed_qty` | 状态机 + deleted |
| `wms_voice_pick_step` | `session_no/step_no/instruction/expected_code/spoken_code/qty/status/confirmed_at` | `uk_voice_step` + deleted |
| `wms_ptl_tag` | `tag_code/device_id/warehouse_id/location_id/status/pick_qty/confirmed_qty/lit_at/confirmed_at` | 状态机 + deleted |
| `wms_ptl_signal_log` | `tag_code/signal_type/protocol/payload/task_no/request_id` | **只追加** |
| `wms_rfid_read_log` | `device_id/reader_code/epc/sku_id/batch_no/location_id/action/unknown_epc/request_id` | **只追加**，`uk_rfid_req` |
| `wms_scale_reading_log` | `device_id/scale_code/gross_weight/tare_weight/net_weight/stable/biz_no/request_id` | **只追加**，`uk_scale_req` |
| `wms_sort_wall` | `wall_code/wall_name/warehouse_id/slot_count/status` | `uk_wall_code` + deleted |
| `wms_sort_task` | `task_no/wall_id/wave_no/sku_id/plan_qty/sorted_qty/status` | 状态机 + deleted |
| `wms_sort_task_slot` | `task_no/slot_no/tag_code/order_no/plan_qty/confirmed_qty/status` | `uk_sort_slot` + deleted |
| `wms_temp_threshold` | `warehouse_id/temp_zone/min_temp/max_temp/enabled` | `uk_temp_zone` + deleted |
| `wms_temp_sample_log` | `device_id/sensor_code/warehouse_id/location_id/temp_zone/temperature/threshold_min/threshold_max/alarm_flag/sampled_at` | **只追加**，`uk_temp_req` |
| `wms_hazmat_material` | `sku_id/hazmat_class/qualification_no/qualification_expire/storage_zone/is_allowed` | `uk_hazmat_sku` + deleted |
| `wms_hazmat_incompatibility` | `class_a/class_b/rule_desc/enabled` | `uk_hazmat_pair` + deleted |
| `wms_archive_record` | `archive_no/archive_year/source_table/row_count/checksum/storage_ref/status/reconcile_summary` | `uk_archive_no` + deleted |
| `wms_archive_sample_txn` | `archive_no/source_txn_id/biz_key/qty_before/qty_change/qty_after/txn_time` | **只追加**，`uk_archive_txn` |
| `wms_report_definition` | `report_code/report_name/category/data_source/bi_url/export_template/params_json/status` | `uk_report_code` + deleted |
| `wms_report_export_log` | `report_code/export_format/file_name/row_count/template_code/exported_by` | **只追加** |

## 4. 功能设计

| 编号 | 功能点 | 页面/位置 | 字段与操作 | 状态流转 | 验收标准 |
|---|---|---|---|---|---|
| F-01 | 设备档案注册中心 | `/v56/device` 设备档案 | `deviceCode/deviceName/deviceType/warehouseId/locationId/connectionType/address/protocolCode`；注册、启停、工时明细、打印机关联 | `ONLINE↔OFFLINE`，`*→DISABLED` | 8 类设备可注册；停用设备拒绝模拟作业；`wms_printer.device_id` 自洽 |
| F-02 | 设备利用率 | `/v56/device` 利用率与工时 | `taskType/taskNo/durationSec`；工时登记与按设备汇总 | — | `utilizationRate = 有任务启用设备/启用设备`；重复任务号不重复计工时 |
| F-03 | 语音拣货 | `/v56/hardware` 语音拣货 | `pickTaskNo/deviceId/steps[]`；创建、复诵确认、明细、取消、完工 | `CREATED→IN_PROGRESS→DONE`；`CREATED/IN_PROGRESS→CANCELLED` | 复诵码不符拒 `40001`；全步骤确认自动 `DONE`；工时入日志 |
| F-04 | 电子标签 PTL | `/v56/hardware` 电子标签 | `tagCode/deviceId/locationId/pickQty`；点亮/确认/熄灭 + 信号日志 | `IDLE→LIT→CONFIRMED→IDLE` | 非 `LIT` 拒确认；每次信号写 `wms_ptl_signal_log` |
| F-05 | RFID 读写 | `/v56/hardware` RFID 与称重 | `deviceId/epc/action(READ/WRITE)/skuId/batchNo` | — | 共用设备档案；未登记 EPC 标 `unknownEpc=true`；按 `requestId` 幂等 |
| F-06 | 称重读数 | `/v56/hardware` RFID 与称重 | `deviceId/grossWeight/tareWeight/netWeight/stable` | — | `netWeight=gross−tare`；`stable=0` 或净重为负拒 `40001` |
| F-07 | 分拣播种 | `/v56/hardware` 分拣播种 | `wallId/waveNo/skuId/planQty/slots[]`；逐格口确认、完工、取消 | `CREATED→SORTING→DONE`；`*→CANCELLED` | 确认前校验标签 `LIT`，联动 PTL 确认与信号日志 |
| F-08 | 2D 库位可视化 | `/v56/industry` 2D 库位与大屏 | `warehouseId/zoneId/layerNo`；按 `row_no/col_no/layer_no` 网格 | — | 返回坐标、温区、在库量、占用标记；3D 后置 |
| F-09 | 大屏展示 | `/v56/industry` 2D 库位与大屏 | 复用 V3.2 `dashboard*` 五端点 + `/screen/status` | — | 只读轮播，不写业务数据 |
| F-10 | 冷链温控记录 | `/v56/industry` 冷链温控 | `deviceId/locationId/tempZone/temperature`；阈值 upsert + 采样 + 分页 | — | 库位 `temp_zone` 不一致拒 `40001`；超阈值 `alarmFlag=1` |
| F-11 | 危险品/特殊物料 | `/v56/industry` 危险品与特殊物料 | `skuId/hazmatClass/qualificationNo/qualificationExpire/storageZone`；禁忌矩阵 + 同区校验 | — | 缺资质/过期/分区不符/禁忌冲突逐项列出；规则配置给定 |
| F-12 | 数据归档 | `/v56/industry` 数据归档 | `archiveYear/sourceTable/rowCount`；只读样本流水 | — | 样本恒等式 `qty_after−qty_before=qty_change`；不动真实流水表 |
| F-13 | 自定义报表 | `/v56/industry` 自定义报表目录 | `reportCode/category/dataSource/biUrl/exportTemplate`；目录 + 导出模板 + A4 打印 | — | A4 打印复用 `BizA4Print.vue`；不自研设计器、不执行自定义 SQL |

## 5. 接口契约（统一前缀 `/wms_inventory/v56`，共 50 端点）

统一响应 `{code,msg,data}`，业务错误 HTTP 200 + body.code；`requestId` 为所有写端点幂等键；`Long` 全字符串序列化；`@RequestParam`/`@PathVariable` 显式命名。

| 接口 | 方法 | 路径 | 请求体 | 响应 |
|---|---|---|---|---|
| 元数据 | GET | `/meta` | — | `{owners,warehouses,locations,skus,enums,currentUser,simulatedOnly}` |
| 注册设备 | POST | `/device/create` | `{requestId,deviceCode,deviceName,deviceType,warehouseId,locationId?,connectionType?,address?,protocolCode?,remark?}` | `{id,deviceCode,deviceType,status,simulated}` |
| 设备状态 | POST | `/device/status` | `{requestId,deviceId,status(ONLINE/OFFLINE/DISABLED)}` | `{deviceId,status}` |
| 设备分页 | POST | `/device/page` | `{pageNum,pageSize,deviceCode?,deviceType?,status?}` | `{records,total}` |
| 设备详情 | GET | `/device/detail?deviceId=` | — | `{device,usageLogs}` |
| 打印机关联 | POST | `/device/printers` | `{pageNum,pageSize,printerCode?}` | `{records,total}`（含 `deviceId/deviceCode`） |
| 工时登记 | POST | `/usage/log` | `{requestId,deviceId,taskType,taskNo,bizNo?,durationSec}` | `{deviceId,taskType,taskNo,durationSec}` |
| 利用率汇总 | POST | `/usage/utilization` | `{warehouseId?,deviceType?,taskType?}` | `{totalDeviceCount,enabledDeviceCount,onlineDeviceCount,activeDeviceCount,onlineRate,utilizationRate,taskCount,totalDurationSec,byDevice[]}` |
| 建语音会话 | POST | `/voice/create` | `{requestId,pickTaskNo,deviceId,warehouseId?,steps?[]}` | `{id,sessionNo,status,totalSteps,instructions}` |
| 语音确认 | POST | `/voice/confirm` | `{requestId,sessionNo,stepNo,spokenCode}` | `{sessionNo,stepNo,status,confirmedQty}` |
| 语音完工 | POST | `/voice/complete` | `{requestId,sessionNo}` | `{sessionNo,status}` |
| 语音取消 | POST | `/voice/cancel` | `{requestId,sessionNo,reason?}` | `{sessionNo,status}` |
| 语音分页/详情 | POST / GET | `/voice/page`、`/voice/detail?sessionNo=` | `{pageNum,pageSize,status?}` / — | `{records,total}` / `{session,steps}` |
| 电子标签建档 | POST | `/ptl/tag/create` | `{requestId,tagCode,deviceId,warehouseId?,locationId}` | `{id,tagCode,status}` |
| 点亮/确认/熄灭 | POST | `/ptl/light`、`/ptl/confirm`、`/ptl/off` | `{requestId,tagCode,pickQty?,confirmedQty?,taskNo?}` | `{tagCode,status,...}` |
| 标签/信号分页 | POST | `/ptl/tag/page`、`/ptl/signal/page` | `{pageNum,pageSize,status?}` / `{tagCode?,signalType?}` | `{records,total}` |
| RFID 读写 | POST | `/rfid/read`、`/rfid/write` | `{requestId,deviceId,epc,skuId?,batchNo?,locationId?}` | `{deviceId,epc,action,skuId,unknownEpc}` |
| RFID 日志 | POST | `/rfid/page` | `{pageNum,pageSize,epc?,action?}` | `{records,total}` |
| 称重读数/日志 | POST | `/scale/read`、`/scale/page` | `{requestId,deviceId,grossWeight,tareWeight?,bizNo?}` / 分页 | `{id,deviceId,grossWeight,tareWeight,netWeight,stable}` / `{records,total}` |
| 播种墙/任务/格口 | POST | `/sort/wall/create`、`/sort/task/create`、`/sort/slot/confirm`、`/sort/complete`、`/sort/cancel`、`/sort/page` | 见 `V56Controller`；格口需标签已 `LIT` | `{taskNo,status,...}` / `{records,total}` |
| 播种详情 | GET | `/sort/detail?taskNo=` | — | `{task,slots}` |
| 2D 库位图 | POST | `/location/map` | `{warehouseId,zoneId?,layerNo?}` | `{warehouseId,dimension:"2D",total,occupiedCount,layers[],cells[]}` |
| 大屏状态 | GET | `/screen/status` | — | `{deviceCount,onlineDeviceCount,tempAlarmCount,hazmatExpiringCount,archiveCount,dashboardEndpoints}` |
| 温区阈值/采样/日志 | POST | `/temp/threshold/upsert`、`/temp/sample`、`/temp/sample/page` | `{requestId,warehouseId,tempZone,minTemp,maxTemp}` / `{requestId,deviceId,locationId,tempZone,temperature,sampledAt?}` / 分页 | `{tempZone,minTemp,maxTemp}` / `{temperature,alarmFlag,...}` / `{records,total}` |
| 危化资质/禁忌/校验 | POST | `/hazmat/material/upsert`、`/hazmat/rule/upsert`、`/hazmat/check`、`/hazmat/page`、`/hazmat/rule/page` | `{requestId,skuId,hazmatClass,qualificationNo?,qualificationExpire?,storageZone}` / `{skuIds[],storageZone}` / 分页 | `{skuId,...}` / `{allowed,issues[],matrix[]}` / `{records,total}` |
| 归档登记/样本/分页 | POST | `/archive/create`、`/archive/sample/add`、`/archive/page`、`/archive/sample/page` | `{requestId,archiveYear,sourceTable,rowCount?}` / `{requestId,archiveNo,sourceTxnId,bizKey,qtyBefore,qtyChange,qtyAfter,txnTime}` / 分页 | `{archiveNo,status}` / `{reconcileOk:true}` / `{records,total}` |
| 报表目录/导出/分页 | POST | `/report/upsert`、`/report/export`、`/report/page`、`/report/export/page` | `{requestId,reportCode,reportName,category,dataSource,biUrl?,exportTemplate,paramsJson?,status?}` / `{requestId,reportCode,exportFormat?}` / 分页 | `{reportCode,status}` / `{fileName,templateCode,header,rowCount,note}` / `{records,total}` |

## 6. 设计决策（含 S4 效果图）

- **设计决策（S4 降级）**：按任务要求 S4 不加载设计技能，效果图 `docs/design/ui/WMS-V5.6-行业扩展与硬件.html` 沿用项目既有页面风格与主题 token（`--app-primary:#e1251b`、`--bg:#f5f7fb`、`--line:#edf0f6`、`Microsoft YaHei` + Element UI 后台结构），不引入新色值；3 页后台骨架与 V5.4 对齐。
- **为什么 `V56ApiPerms` 放在 wms-inventory 而非 wms-common**：硬约束禁止修改 `wms-common/**`；项目已有 `V32OpsApiPerms` 放在 wms-inventory 的先例，`WmsInventoryApplication` 组件扫描可加载，且 50 个 V56 端点全在本服务，fail-closed 生效范围一致。
- **为什么归档用只读登记 + 样本流水**：真实按年归档/分区会删改 `wms_inventory_txn`，破坏主线对账与铁律；只读元数据 + 样本恒等式校验可在不动真实流水的前提下验证「归档后对账口径不变」，真实归档须在设备/合规到位后另立独立脚本。
- **为什么自定义报表不做设计器**：排期 §5 明确「避免自研报表设计器」；本版只登记外接 BI 数据集与导出模板，导出仅生成模板表头与记录，不执行用户自定义 SQL。

## 7. 验证记录（S8 主 agent 串行实测回填，独立验收不进主线）

- **S2 迁移幂等**：`docs/sql/V5.6__industry_hardware.sql` 合并后执行成功；含 2D 库位坐标补齐 UPDATE 与 role 4 仅授 501001 的 fail-closed 收紧；重跑 0 迁移。
- **S6 编译与健康**：全模块 `mvn clean package -DskipTests` **BUILD SUCCESS**；网关与 6 个业务服务正常监听；前端三页 + API/路由语法检查通过。
- **S8 接口层（独立验收）**：`node scripts/e2e-v56-hardware.mjs` → **176/176 断言通过**（F-01~F-15；零库存流水写入与清理复核通过）。
- **S8 UI 层（独立验收）**：`TOKEN=... node scripts/e2e-v56-hardware-ui.mjs` → **63/63 断言通过**（设备注册/停用启用、语音会话、PTL、称重、播种、2D 图、冷链超标采样、危化禁忌、归档与报表目录）。
- **实测修复**：`V56DeviceService.deviceCreate` 幂等重放先判、`deviceStatus` 允许 `DISABLED → ONLINE`、前端 `hardware.vue` 补 `v56Devices: []` 使 Vue 2 computed 响应式生效、UI 脚本使用独立 `v56-ui-<run>` 会话令牌避免误删调用方 token。
- **主线门禁**：未接真实硬件时主线门禁不受影响；V5.6 独立验收按既定纪律不进 `verify.sh` 主线断言。

## 8. 修订记录

| 日期 | 版本 | 变更点 |
|---|---|---|
| 2027-01-01 | v1.0 | 初稿：S1 需求（门槛如实记录）、S2 表结构、S3 功能设计 F-01~F-13、S5 50 端点契约、S6 设计决策与 S4 降级说明；S7 验证记录留待主 agent 串行执行后回填 |
