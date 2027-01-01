# WMS-V5.6 行业扩展与硬件 需求

> 版本：v1.0　日期：2027-01-01　来源：`docs/requirements/WMS-需求版本排期.md` §2.5（V5.6 行业扩展与硬件，13 条，P2，硬件/资质门槛）
> 范围：设备档案与利用率、语音/PTL/RFID/称重/播种、2D 库位与大屏、冷链温控、危险品、归档、自定义报表目录；**全部适配层 + 模拟数据/模拟采集**，未接真实硬件。

## 1. 背景与目标

### 1.1 门槛证据（如实记录）

排期 §2.5 规定 V5.6 的开工门槛为「**硬件到位（语音/PTL/RFID/称重/温控采集）或行业资质要求（危化、医药冷链）**」，且 §2.5、§3、§5 第 4 条要求「每批独立 tag、独立验收，**不进主线断言**；未验能力不得混进主线断言，避免版本互相拖累」。

截至本轮：

- **没有任何真实硬件设备到位或接入协议/SDK/串口参数文档**；没有语音引擎、PTL 控制器、RFID 读写器、电子秤、温采集器的型号与联调环境；
- **没有危化/医药冷链经营资质证书、客户禁忌矩阵或合规 SOP**；
- **没有真实历史年度流水归档文件、外接 BI 产品或报表设计器选型结论**。

用户已确认沿用 V5.4 示范口径：**硬件未到位时做设备档案 + 模拟数据/模拟采集 + 独立验收脚本**，并在本 §背景 如实记录门槛与假设。因此本版所有设备能力均为「**独立适配层 + 模拟采集/模拟指令**」：每台设备在 `wms_device` 注册，`simulated=1` 标记模拟模式，协议层记录 `wms_ptl_signal_log` / `wms_rfid_read_log` / `wms_scale_reading_log` / `wms_temp_sample_log` / `wms_voice_pick_step`；规则（禁忌矩阵、温度上下限、归档口径）由配置种子给出，不代表任何真实客户合规结论。

**纪律**：本批不进 `scripts/verify.sh` 主线断言，以独立 tag 与独立脚本 `scripts/e2e-v56-hardware.mjs` / `scripts/e2e-v56-hardware-ui.mjs` 验收；未接设备时主线门禁仍全绿。每台设备的一份真实联调记录须在设备到位后补写，本版**不宣称完成任何真实硬件联调**。

### 1.2 要解决的断点

到 V5.4 为止，正向/逆向/质检/作业补缺/增值加工主线已闭环，但排期盘点出 13 处行业与硬件缺口：

- **硬件无注册中心**：`wms_printer` 只覆盖打印机，称重/RF/语音/PTL/温采集散落无档案，无法统计利用率；
- **作业仍纯手工作业**：语音拣货、电子标签、RFID、称重读数、播种墙无模拟操作链路，没有免手操作与协议层回执；
- **行业能力缺失**：`wms_location.temp_zone`（V5.2）与 `row_no/col_no/layer_no` 字段已在，但没有温控记录/超标告警、危化资质与禁忌矩阵，也没有 2D 库位图与大屏轮播；
- **数据生命周期与报表**：无归档只读记录与对账口径保全；自定义报表没有外接 BI 的目录与模板管理，易滑向自研设计器。

目标：13 条全部有表、有独立适配层与模拟数据、有端点、有页面入口、有独立 e2e 脚本；不动任何真实库存流水表，主线零回归。

## 2. 功能点

| 编号 | 排期条目 | 功能 | 一句话说明 |
|---|---|---|---|
| F-01 | M1-16 | 设备档案注册中心 | 通用 `wms_device` 登记打印机/称重/RF/语音/PTL/温控，`wms_printer` 补 `device_id` 关联 |
| F-02 | M13-9 | 设备利用率 | 按设备/类型/期间汇总任务次数与工时，工时来自 `wms_device_usage_log` |
| F-03 | M12-12 | 语音拣货 | 模拟语音指令生成 + 播报确认 + 免手流程，会话 `CREATED→IN_PROGRESS→DONE/CANCELLED` |
| F-04 | M12-13 | 电子标签拣货 PTL | 模拟点亮/确认/熄灭协议层，标签 `IDLE/LIT/CONFIRMED/OFFLINE` + 信号日志 |
| F-05 | M15-8 | 条码 / RFID 设备 | RFID 读写器共用设备档案，模拟 EPC 读写采集与 SKU/库位绑定 |
| F-06 | M15-10 | 称重设备集成 | 模拟秤读数（毛重/皮重/净重/稳定标志）替换人工录入，落读数日志 |
| F-07 | M4-17 | 分拣（播种） | 播种墙 + 电子标签位，依赖 PTL 标签，播种任务 `CREATED→SORTING→DONE/CANCELLED` |
| F-08 | M14-5 | 2D 库位可视化 | 基于 `wms_location.row_no/col_no/layer_no` 渲染 2D 网格与库存占用，3D 后置 |
| F-09 | M14-6 | 大屏展示 | 只读轮播，复用 V3.2 看板端点 `/wms_dashboard/{inventory,progress,inbound,outbound,exception-alert}` |
| F-10 | M19-5 | 冷链温控记录 | 温区库位 + 模拟温度采样 + 上下限超标告警，落 `wms_temp_sample_log` |
| F-11 | M19-6 | 危险品/特殊物料 | 资质有效期、分区、配置给定的禁忌矩阵校验（仅规则校验，不做合规审批） |
| F-12 | M20-7 | 数据归档 | 只读归档登记 + 归档样本流水查询，归档后对账口径不变；**不动真实流水表** |
| F-13 | M13-14 | 自定义报表 | 报表定义目录 + 导出模板 + 导出记录，优先外接 BI，**不自研报表设计器** |

## 3. 示范业务口径（模拟适配层）

### 3.1 设备档案与利用率

- `device_type` 穷举：`PRINTER` / `SCALE` / `RFID_READER` / `VOICE` / `PTL_CONTROLLER` / `PTL_TAG` / `TEMP_SENSOR` / `HANDHELD`；`connection_type`：`USB` / `NET` / `SERIAL` / `SIMULATED`。
- `status` 穷举：`ONLINE`（在线）/ `OFFLINE`（离线）/ `DISABLED`（停用）；停用或离线设备不可发起模拟作业，返回 `40001`。
- `simulated=1` 为模拟采集，`simulated=0` 预留真实协议；本版不实现任何真实串口/TCP/SDK 驱动。
- `wms_printer.device_id` 允许为空，历史数据零影响；新建设备不改 `wms_printer` 既有列语义。
- 利用率口径：`utilizationRate = activeDeviceCount / totalEnabledDeviceCount`（%）；`taskCount` 与 `totalDurationSec` 只累加 `wms_device_usage_log`，同一 `taskNo` 只写一次工时，重放不重复计数。

### 3.2 模拟作业协议层（语音 / PTL / RFID / 称重 / 播种）

| 能力 | 适配层动作 | 协议日志 | 幂等/状态 |
|---|---|---|---|
| 语音拣货 | `create` 生成指令步骤 → `confirm`（spokenCode 与 expectedCode 一致）+ `complete` | `wms_voice_pick_step` 记播报与复诵 | `requestId` 幂等；`CREATED→IN_PROGRESS→DONE/CANCELLED`；复诵不一致拒 `40001` |
| PTL | `light` 点亮指定库位标签（记录 `qty`）→ `confirm` 确认 → `off` 熄灭 | `wms_ptl_signal_log`（`LIGHT/CONFIRM/OFF`） | `IDLE→LIT→CONFIRMED→IDLE`；非 `LIT` 不可确认，重复点亮幂等回放 |
| RFID | `read` 模拟 EPC 采集并按 EPC 字典映射 SKU/批次 → `write` 模拟写入 | `wms_rfid_read_log`（`READ/WRITE`） | `requestId` 幂等；未登记 EPC 可手写 SKU 但标 `unknownEpc=true` |
| 称重 | `read` 生成稳定读数 `netWeight=grossWeight−tareWeight` | `wms_scale_reading_log` | `requestId` 幂等；`netWeight<0` 或 `stable=0` 拒 `40001` |
| 播种 | 建墙 → 建播种任务（分配标签位）→ `sort` 逐位确认（校验标签已 `LIT`）→ `done` | 复用 PTL 信号日志 + `wms_sort_task_slot` | `CREATED→SORTING→DONE/CANCELLED`；条件 UPDATE 影响行数=1 |

以上均为**模拟数据与模拟采集**，不写任何 `wms_inventory` 数量、不调 `InventoryCoreService`；如需与真实拣货/出库联动，须在硬件到位后另立适配层与独立验收。

### 3.3 行业规则（配置给定）

- **冷链**：`wms_temp_sample_log` 记录温区库位（`CHILL` 2~8℃、`FROZEN` −25~−18℃，阈值由种子 `wms_temp_threshold` 配置给，可按仓/温区调整）；超上下限置 `alarmFlag=1` 并可在页面筛选告警。库位必须存在且 `temp_zone` 与采样温区一致，否则拒 `40001`。
- **危险品**：`wms_hazmat_material` 登记 `sku_id` 的危化类别、资质编号与到期日、指定分区；`wms_hazmat_incompatibility` 给出配置化禁忌对（如 `FLAMMABLE↔OXIDIZER`）。`check` 校验：资质缺失/过期、分区不符、禁忌同区均返回拒绝明细；**规则完全由配置种子给，客户需按自身合规要求复核后启用**。
- **归档**：`wms_archive_record` 只登记年度归档元数据（源表名、行数、时间范围、校验和）；`wms_archive_sample_txn` 保存只读样本流水，供 `reconcile` 口径演示（`qty_after − qty_before = qty_change`）。**禁止对真实 `wms_inventory_txn` 做 DELETE / ALTER / 分区操作**。
- **自定义报表**：`wms_report_definition` 只做外接 BI 的报表目录（编码、数据源、BI 链接、导出模板、参数 JSON）；`export` 按模板生成 ASCII 表头预览/CSV 记录并写 `wms_report_export_log`。不做拖拽设计器、不做字段级自定义 SQL 执行器。

## 4. 边界与异常

| 边界 | 口径 |
|---|---|
| 权限 | `V56ApiPerms`（位于 `wms-inventory`，fail-closed）：`wms:v5:device` / `wms:v5:hardware` / `wms:v5:industry`；`sys_menu` 501001~501003 授 role 2/3/4（菜单项留待主 agent 合并 `menu-groups.js`） |
| 货主与仓库 | 复用 `OwnerScopeGuard` 与 `WarehouseScopeGuard`：查越权 403、写越权 40001 |
| 幂等 | 所有写端点 `requestId` 先判回放再做状态校验，重放带 `replayed: true` |
| 只读表 | `wms_device_usage_log`、`wms_ptl_signal_log`、`wms_rfid_read_log`、`wms_scale_reading_log`、`wms_temp_sample_log`、`wms_report_export_log`、**只追加无 `deleted`**，查询不拼 `deleted = 0` |
| 库存 | 本版零库存写，不动 `wms_inventory` / `wms_inventory_txn`；A4 打印复用 `BizA4Print.vue`，不改共享组件 |
| 明确不做 | 真实硬件协议驱动、AGV/自动分拣机控制、3D 库位渲染、真实危化合规审批、真实归档删除/分区、自研报表设计器 |

## 5. 验收标准（可勾选，硬件到位前仅模拟口径）

- [ ] `docs/sql/V5.6__industry_hardware.sql` 幂等重跑 0 变更；19 张主库新表（12 张带 `deleted` + 7 张只追加无 `deleted`）+ `wms_printer.device_id` 补列；`sys_menu` 501001~501003 授 role 2/3/4
- [ ] 设备档案支持 8 类设备注册、状态守卫与 `wms_printer` 关联；利用率按工时日志汇总且重放不重复计数
- [ ] 语音会话/PTL 点亮确认/RFID 读写/称重读数/播种墙任务全链路模拟可跑，协议日志与状态一致
- [ ] 2D 库位网格按 `row_no/col_no/layer_no` 返回坐标与占用；大屏只读聚合复用 V3.2 看板端点
- [ ] 冷链采样超标告警、危化资质/分区/禁忌矩阵校验、归档样本恒等式、报表目录与导出记录全通
- [ ] `V56ApiPerms` 三族 fail-closed，非 admin 越权 403/40001；前端 3 页 + `api/wms_v56.js` 字段逐项对齐
- [ ] `scripts/e2e-v56-hardware.mjs` 独立脚本通过，**不进 `verify.sh` 主线**；主线门禁在未接设备时仍全绿
- [ ] 设备到位后：每台设备补一份真实协议适配说明与联调记录，再决定独立 tag 验收与主线接入

## 6. 修订记录

| 日期 | 版本 | 变更点 |
|---|---|---|
| 2027-01-01 | v1.0 | 初稿：按排期 §2.5 13 条落地；门槛如实记录为「无硬件/无资质/无归档文件/无 BI 选型」，采用 V5.4 示范口径的设备档案 + 模拟采集 + 独立验收脚本，不进主线断言 |
