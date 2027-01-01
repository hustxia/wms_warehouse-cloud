# WMS-V5.6 行业扩展与硬件 实现计划

> 版本：v1.0　日期：2027-01-01　需求见 `docs/requirements/WMS-V5.6-行业扩展与硬件-需求.md`

## 1. 全局约束

1. **工作树隔离**：所有操作仅限 `D:/workspace/wms-v56`，分支 `feat/v5.6-industry-hardware`；禁止改主仓、`wms-v55`、`wms-v60`。只新建版本专属文件，禁止改 `README.md`、`docs/CHANGELOG.md`、`docs/VERIFICATION.md`、排期/功能清单、`scripts/verify.sh`、`scripts/cloud-up.sh`、`scripts/db-migrate.sh`、`wms-web/src/router/menu-groups.js`、`wms-common/**` 及其他版本 SQL。需追加到共享文件的条目写进交付报告由主 agent 串行合并。
2. **门槛与纪律**：无真实硬件、无危化资质、无归档文件、无 BI 选型；按 V5.4 示范口径实现设备档案 + 独立适配层 + 模拟数据/模拟采集 + 独立验收脚本。**不进 `verify.sh` 主线断言**，主线门禁未接设备时仍全绿。
3. **数据源与事务**：19 张新表全在主库 `wms_warehouse`；`wms_printer` 补 `device_id` 列。三个 Service **不加 `@DS`、不加 `@Transactional`**（默认主库；本版零库存写，不碰 `wms_inventory` 域表）。
4. **库存铁律**：本版不写任何库存数量；如需与真实作业联动，须经 `InventoryCoreService` 并另立独立验收，本版严禁直接 `UPDATE wms_inventory` 或删改 `wms_inventory_txn`。
5. **幂等**：所有写端点统一 `requestId` + `WmsIdempotentService.beginOrReplay/finish`，先判回放再做状态校验；失败手工删 `wms_request_log` 占位再抛；重放带 `replayed: true`。
6. **状态机**：条件 UPDATE（`WHERE id=? AND status=?` 影响行数=1，否则 `40001`）；雪花 ID 全程字符串。
7. **权限**：`V56ApiPerms`（放在 `wms-inventory/.../common/auth/`，**不改 wms-common**）fail-closed 映射 `/wms_inventory/v56/**` 三族：`wms:v5:device`、`wms:v5:hardware`、`wms:v5:industry`；`sys_menu` 501001~501003 授 role 2/3/4。
8. **范围守卫**：`OwnerScopeGuard`、`WarehouseScopeGuard` 全端点接入；查询越权 403、写越权 40001。
9. **序列化与响应**：`{code,msg,data}`，业务错误 HTTP 200 + body.code；`@RequestParam`/`@PathVariable` 显式写名字；`rows()/one()` 统一 camelCase 且 `*Id` 转字符串；Java 文本块拼 SQL 补空格换行。
10. **只追加表**：7 张日志/采样表无 `deleted` 列、无改删端点，查询 SQL 不拼 `deleted = 0`。
11. **前端**：`wms-web/src/api/wms_v56.js`（API + 枚举唯一真源）+ `views/v56/{device,hardware,industry}.vue`，路由 `/v56/*` 追加在 `router/index.js`；菜单归组条目交主 agent 合并；`Promise.resolve(...).then(r => r.data || r)`；状态中文穷举；A4 打印复用 `BizA4Print.vue`。
12. **不执行命令**：不跑任何 DDL/DML、不启停服务、不跑 e2e/UI 自动化；允许 `-pl wms-inventory -am compile -DskipTests` 验证编译。

## 2. 任务切分

| 任务 | 内容 | 依赖 | 验收点 |
|---|---|---|---|
| T1 | S1 需求 + S2 计划 + S3 设计骨架 + S4 效果图 | — | 门槛与示范口径如实记录；效果图浏览器可直开 |
| T2 | `docs/sql/V5.6__industry_hardware.sql`：19 新表 + `wms_printer.device_id` + 中文种子 + 菜单权限 | T1 | 幂等语法自查（首跑/重跑由主 agent 串行执行） |
| T3 | 后端 `V56Support` + `V56DeviceService` + `V56HardwareService` + `V56IndustryService` + `V56Controller` + `V56ApiPerms` | T2 | `mvn -pl wms-inventory -am compile -DskipTests` 通过 |
| T4 | 前端 `api/wms_v56.js` + `views/v56/{device,hardware,industry}.vue` + `router/index.js` 追加路由 | T3 | 字段与 DTO/VO 对齐、枚举穷举、`r.data || r` 解包 |
| T5 | `scripts/e2e-v56-hardware.mjs`（独立验收）+ `scripts/e2e-v56-hardware-ui.mjs`（编写不执行） | T3,T4 | 脚本覆盖 13 条；不改 `verify.sh` |
| T6 | 分文件 `git add` 并提交 `feat/v5.6-industry-hardware`，输出交付报告 | T1~T5 | 工作区干净；报告列共享文件追加项与未决项 |

## 3. 表结构清单（主库 `wms_warehouse`，19 张新表）

| 表 | 用途 | 关键字段 | 特性 |
|---|---|---|---|
| `wms_device` | M1-16 设备档案 | `device_code/device_name/device_type/warehouse_id/location_id/connection_type/address/protocol_code/status/simulated/last_heartbeat` | `uk_device_code` + deleted |
| `wms_device_usage_log` | M13-9 任务工时 | `device_id/task_type/task_no/biz_no/start_time/end_time/duration_sec` | **只追加，无 deleted** |
| `wms_voice_pick_session` | M12-12 语音会话 | `session_no/pick_task_no/device_id/status/step_no/total_steps/confirmed_qty` | 状态机 + deleted |
| `wms_voice_pick_step` | M12-12 语音指令 | `session_no/step_no/instruction/expected_code/spoken_code/qty/status` | deleted |
| `wms_ptl_tag` | M12-13 电子标签 | `tag_code/device_id/location_id/status/pick_qty/confirmed_qty/simulated` | 状态机 + deleted |
| `wms_ptl_signal_log` | M12-13 协议日志 | `tag_code/signal_type/protocol/payload/request_id` | **只追加，无 deleted** |
| `wms_rfid_read_log` | M15-8 RFID 采集 | `device_id/reader_code/epc/sku_id/batch_no/location_id/action/unknown_epc` | **只追加，无 deleted** |
| `wms_scale_reading_log` | M15-10 称重读数 | `device_id/scale_code/gross_weight/tare_weight/net_weight/stable/simulated` | **只追加，无 deleted** |
| `wms_sort_wall` | M4-17 播种墙 | `wall_code/wall_name/warehouse_id/slot_count/status` | deleted |
| `wms_sort_task` | M4-17 播种任务 | `task_no/wall_id/wave_no/sku_id/plan_qty/sorted_qty/status` | 状态机 + deleted |
| `wms_sort_task_slot` | M4-17 播种位 | `task_no/slot_no/tag_code/order_no/plan_qty/confirmed_qty/status` | deleted |
| `wms_temp_threshold` | M19-5 温区阈值配置 | `warehouse_id/temp_zone/min_temp/max_temp/enabled` | deleted |
| `wms_temp_sample_log` | M19-5 温控采样 | `device_id/sensor_code/location_id/temp_zone/temperature/alarm_flag` | **只追加，无 deleted** |
| `wms_hazmat_material` | M19-6 危化资质分区 | `sku_id/hazmat_class/qualification_no/qualification_expire/storage_zone` | `uk_sku_id` + deleted |
| `wms_hazmat_incompatibility` | M19-6 禁忌矩阵 | `class_a/class_b/rule_desc/enabled` | `uk_pair` + deleted |
| `wms_archive_record` | M20-7 归档登记 | `archive_no/archive_year/source_table/row_count/checksum/status/reconcile_summary` | deleted |
| `wms_archive_sample_txn` | M20-7 归档只读样本 | `archive_no/source_txn_id/biz_key/qty_before/qty_after/qty_change` | **只追加，无 deleted** |
| `wms_report_definition` | M13-14 报表目录 | `report_code/report_name/data_source/bi_url/export_template/params_json/status` | deleted |
| `wms_report_export_log` | M13-14 导出记录 | `report_code/export_format/file_name/row_count/exported_by` | **只追加，无 deleted** |

既有表补列：`wms_printer ADD COLUMN device_id BIGINT DEFAULT NULL`（幂等判断 information_schema）。

## 4. 状态机汇总

| 单据 | 状态跃迁 |
|---|---|
| `wms_device.status` | `ONLINE ↔ OFFLINE`；`ONLINE/OFFLINE → DISABLED` |
| `wms_voice_pick_session.status` | `CREATED → IN_PROGRESS → DONE`；`CREATED/IN_PROGRESS → CANCELLED` |
| `wms_voice_pick_step.status` | `PENDING → CONFIRMED/SKIPPED` |
| `wms_ptl_tag.status` | `IDLE → LIT → CONFIRMED → IDLE`；`* → OFFLINE`（模拟掉线） |
| `wms_sort_task.status` | `CREATED → SORTING → DONE`；`CREATED/SORTING → CANCELLED` |

## 5. 独立验收与复核清单

- [ ] 独立验收：`node scripts/e2e-v56-hardware.mjs`（硬件样式脚本，不进 `verify.sh`）、`TOKEN=... node scripts/e2e-v56-hardware-ui.mjs`
- [ ] 零处库存写、零处真实流水表 DDL/DML；`reconcile.mjs` 与主线门禁不受影响
- [ ] `wms-common/**` 与共享脚本零改动；`V56ApiPerms` 覆盖 `/wms_inventory/v56/**` 每个端点
- [ ] 7 张只追加表查询不带 `deleted = 0`
- [ ] Java 文本块拼 SQL 无 `WHERE` 尾空格陷阱；`@RequestParam`/`@PathVariable` 显式命名
- [ ] 前端字段与后端返回逐字段核对、状态中文穷举、A4 打印复用 `BizA4Print.vue`
- [ ] 硬件到位后逐台补真实接入协议说明 + 联调记录，再考虑独立 tag 验收
