# wms_warehouse-cloud · 开源 WMS 仓储管理系统（Spring Cloud 微服务版）

> **不是 CRUD 演示，而是能自证正确的 WMS。**  
> 库存唯一写入口 · FEFO 批次分配 · RocketMQ 事务消息 · 服务间 HMAC 签名 · 拣货/PDA 扫码防错 · 异常审批与预警 · 运营看板 · 仓间调拨 · 退货与逆向物流闭环 · 质检抽样与主数据基座，  
> 全部由 **4297 条端到端断言 + 17 环节质量门禁**守着——改坏了会红，不是"看起来能跑"。

![Java](https://img.shields.io/badge/Java-21-orange.svg)

![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.2.5-green.svg)

![Spring Cloud](https://img.shields.io/badge/Spring%20Cloud-2023.0.3-6db33f.svg)

![Nacos](https://img.shields.io/badge/Nacos-注册中心%2B配置-1f7fd6.svg)

![RocketMQ](https://img.shields.io/badge/RocketMQ-5.3.1%20事务消息-d77310.svg)

![MySQL](https://img.shields.io/badge/MySQL-8.0-4479a1.svg)

![Vue](https://img.shields.io/badge/Vue-2.7-42b883.svg)

![e2e](https://img.shields.io/badge/e2e-4297%2F4297%20passing-brightgreen.svg)

![License](https://img.shields.io/badge/License-Apache%202.0-blue.svg)

> 由单体 `wms_warehouse-server` 按业务域拆分而来：8 个模块、80 张主库表 + 库存域独立库（`wms_inventory`），从 V1.0 到 V5.2 持续演进，  
> 每一步都留下需求、设计、迁移与实机验证证据。

> **English**: wms_warehouse-cloud — an open-source WMS built as Spring Cloud microservices (Spring Boot 3.2.5, Spring Cloud 2023, Nacos, OpenFeign, RocketMQ 5, MySQL 8, Vue). It covers receiving and put-away, FEFO batch allocation, a single inventory write entry, stocktaking, picking and PDA scanning, multi-owner isolation with billing and end-to-end traceability, inter-warehouse transfer with document-level owner isolation, a return / reverse-logistics closed loop, and a QC sampling / master-data foundation, backed by RocketMQ transactional messages, HMAC-signed internal APIs and 4,297 end-to-end assertions enforced by CI.

## 为什么值得看

| 你可能踩过的坑                   | 这个项目怎么处理                                                                                                                                           |
| ------------------------- | -------------------------------------------------------------------------------------------------------------------------------------------------- |
| 多个服务各写库存，账实不符查不出来         | 库存**只有一个写入口** `InventoryCoreService`，每次变更必落 `wms_inventory_txn`，对账脚本可增量比对并冲销                                                                       |
| Feign 调库存成功、本地事务回滚，多出一笔库存 | 入库上架 / 出库拣货 / 波次确认改 **RocketMQ 事务消息**（半消息→本地事务→投递），死信可幂等重放，`reconcile.mjs` 兜底                                                                      |
| 服务间接口裸奔，网关挡住就以为安全         | 网关统一校验 token + 透传，`/internal/**` 走 **HMAC-SHA256 签名 + nonce 防重放**，`PermissionChecker` 映射缺失读写都拒绝（fail-closed）                                       |
| 单据状态能跳步、按钮能绕过             | 状态机 + **前后端双层只读**（前端剔除受保护字段，后端 `RequestBodyAdvice` 拒绝携带），越级流转直接 `40001`                                                                            |
| 上了 PDA 就开始裸写库存            | PDA 只读主数据做防错，写操作全部走签名内部接口；SKU/库位/批次/数量**四重校验**，不符零写入                                                                                               |
| 测试靠手点，回归靠运气               | 一套 `e2e-cloud.mjs` + `e2e-v40.mjs` + `e2e-v41.mjs` + `e2e-v51.mjs` + `e2e-v52.mjs` + `verify.sh --ci`：**4297/4297** 断言、并发防超卖、负向验证、备份恢复演练，任一环失败非零退出 |

## 界面速览

| 登录页（品牌分屏 + 演示账号提示）               | 首页工作台（实时库存概览 + 作业流程 + 业务导航）          |
| -------------------------------- | ------------------------------------ |
| ![登录页](docs/evidence/ui/登录页.png) | ![首页工作台](docs/evidence/ui/首页工作台.png) |

| V3.2 运营看板（60s 轮询）                    | V3.2 现场节点（月台/预约）                        |
| ------------------------------------ | --------------------------------------- |
| ![运营看板](docs/evidence/v3.2/运营看板.png) | ![现场节点](docs/evidence/v3.2/S4-现场节点.png) |

| V3.1 PDA 扫码作业（390px 视口）                     | 入库单（收货 → 上架闭环）                     |
| ------------------------------------------- | ---------------------------------- |
| ![PDA 扫码作业](docs/evidence/v3.1/PDA扫码作业.png) | ![入库单](docs/evidence/v1.1/入库单.png) |

| 库存中心（恒等式 + 效期）                   | V3.2 运营报表（CSV 导出）                    |
| -------------------------------- | ------------------------------------ |
| ![库存](docs/evidence/v1.1/库存.png) | ![运营报表](docs/evidence/v3.2/运营报表.png) |

| V3.2 异常与审批（内置流程）                          | 波次合并（拆拣货任务）                        |
| ----------------------------------------- | ---------------------------------- |
| ![异常与审批](docs/evidence/v3.2/S4-异常与审批.png) | ![波次表](docs/evidence/v1.2/波次表.png) |

| V5.1 退货收货与质检                               | V5.1 逆向处置与追溯                               |
| ------------------------------------------ | ------------------------------------------ |
| ![退货收货与质检](docs/evidence/v5.1/退货收货与质检.png) | ![逆向处置与追溯](docs/evidence/v5.1/逆向处置与追溯.png) |

| V5.2 质检作业（建单冻结 / 抽样 / 判定 / 报告） | V5.2 主数据基座（六档案 + 温区校验） |
|---|---|
| ![质检作业](docs/evidence/v5.2/质检作业.png) | ![主数据基座](docs/evidence/v5.2/主数据基座.png) |

> 全部实机截图：`docs/evidence/v1.1/`（4 张）、`docs/evidence/v1.2/`（8 张，含打印弹窗）、`docs/evidence/v3.1/`、`docs/evidence/v3.2/`（4 张）、`docs/evidence/v3.3/`、`docs/evidence/v4.0/`、`docs/evidence/v4.1/`、`docs/evidence/v5.1/`（3 张）、`docs/evidence/v5.2/`（3 张：质检作业 / 质检基础配置 / 主数据基座）、`docs/evidence/ui/`（登录页与首页工作台，2026-12-29 菜单按业务链路改版）；交互效果图见 `docs/design/ui/*.html`。

## 核心亮点

| 亮点                     | 实现                                                                                                                                                                                                                                                                                      | 价值                                                       |
| ---------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | -------------------------------------------------------- |
| **库存唯一写入口**            | `InventoryCoreService` 六个方法（increase/decrease/allocate/releaseAllocate/lock/unlock）独占库存写入，每次必落流水                                                                                                                                                                                        | 杜绝多服务并发改库存导致账实不符                                         |
| **FEFO 批次分配**          | `InventoryAllocationService` 按效期正序切片，分配→拣货→占用释放全链路                                                                                                                                                                                                                                      | 先到期先出，降低临期损耗                                             |
| **不可绕过的业务闭环**          | 状态机 + 双层只读 + `wms_request_log` 幂等键 + 100/150 并发防超卖                                                                                                                                                                                                                                      | 既防误改也防绕过                                                 |
| **生产可用（V2.0）**         | 事务消息 · 库存域独立库 `wms_inventory` · 死信重放 · `X-Trace-Id` 全链路 · `/actuator/wms-health` · 备份恢复演练 · 网关鉴权 + HMAC 签名                                                                                                                                                                              | 从"演示可跑"到"可观测、可恢复、可防重放"                                   |
| **条码与 PDA 在线作业（V3.1）** | 条码规则（MOD10/MOD37）· 标签模板 · 扫码四重防错 · 任务池抢单互斥 · 收货/上架/拣货/复核/发运                                                                                                                                                                                                                             | 扫码枪即插即用，PDA 双端作业与后台同一套库存口径                               |
| **现场节点与运营闭环（V3.2）**    | 月台与预约收货 · 打包称重（偏差 5% 拦截）· 集货装车 · 订单三池 · 任务调度 · 异常单/调整单审批 · 预警与站内通知 · 盘点计划 · 7 张报表 + 统一 CSV · 5+2 看板                                                                                                                                                                                     | 覆盖仓内真实作业节点，异常有闭环、指标能上墙                                   |
| **集成与初始化（V3.3）**       | 开放接口（应用凭证 + HMAC 签名 + 外部单号映射 + 幂等下单/取消/查询）· 状态回传 PULL/PUSH（退避重试与人工重投）· 打印机档案与服务端模板渲染 · Excel 导入向导（preview + MD5 幂等提交）· 库位利用率补齐（`noCapacityCount`/`zoneSummary`）                                                                                                                         | 把外部系统、硬件与初始化数据接进同一套受控链路                                  |
| **规模化与协同智能（V4.0）**     | 多货主强隔离（五维库存唯一键 + `OwnerScopeGuard` 越权 403/40001）· outbox 本地消息表与死信补偿 · PDA 离线补传幂等 · 全链路正反向追溯与 SN 唯一约束 · 货主计费账单（冲红重出）· 上架/补货建议与覆盖审计 · 开放 API 限流与日志 · 质检冻结审批 · 多维看板 · 500 并发防超卖                                                                                                            | 从单仓工具升级为可多货主运营、可追溯、可计费的平台                                |
| **仓间调拨与单据货主隔离（V4.1）**  | 跨仓调拨单状态机与 `requestId` 幂等 · 调出扣减 + 独立在途台账 + 分批调入核销 · 在途短少差异与责任认定 · 13 张单据表 `owner_id` 回填与 MyBatis `OwnerScopeInterceptor` SQL 级强隔离                                                                                                                                                       | 跨仓物流有账可查，货主数据从字段级延伸到单据级                                  |
| **退货与逆向物流闭环（V5.1）**    | 退货预约状态机（创建/审核/拒绝/取消）· 独立退货收货单（不写正向入库单）· 质检分流 GOOD/BAD 与上架冻结 · 报废 / 换货处置（报废先精确解冻再扣减）· `rmaNo / sourceOrderNo / batchNo` 三路逆向追溯 · 原因码分布报表 · 全端点 `V51ApiPerms` fail-closed 与货主隔离                                                                                                           | 退货有单据可追、有问题货有处置闭环、库存守恒可验证                                |
| **质检深化与主数据基座（V5.2）**   | 主数据六档案（供应商/客户/承运商/包装单位/班组/人员）+ 库位温区与 SKU 温区隔离校验 · 质检单状态机 `CREATED→SAMPLING→JUDGED→CLOSED`（建单即按 `min(可用,送检量)` 冻结库存）· 抽样规则（品类优先 + 阶梯表/比例上取整 + clamp）与检验项模板 · 免检规则（SKU 优先于供应商，命中直判 PASS 并留痕）· 让步接收走内置审批流（角色校验失败业务码 403，通过才解冻）· 出库不合格拦截与放行 · 质检报告 / 批次追溯 / 货主隔离 · `V52ApiPerms` fail-closed | 质检从"记录结果"升级为"抽样有依据、冻结有口径、让步有审批、免检有留痕"的受控流程，主数据不再靠 SQL 维护 |
| **可证明的增量对账**           | `scripts/reconcile.mjs` + `/internal/inventory/reconcile-adjust` 冲销端点                                                                                                                                                                                                                   | 显式承认远程提交缺口并给出修正手段，而非假装没有                                 |
| **一套脚本跑完质量门禁**         | `verify.sh --ci`：建库→编译→起服务→e2e→对账→前端构建→UI 走查→备份演练→负向验证                                                                                                                                                                                                                                  | 新人 clone 后一条命令即可判断"是不是好的"                                |

## 功能全景

| 模块              | 端口   | 职责                                                                                                                                                          | 主要表                                                                                                                                                                                                                                                                                                                                                                                                                     |
| --------------- | ---- | ----------------------------------------------------------------------------------------------------------------------------------------------------------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `wms-common`    | -    | 公共基座：Result/BaseEntity/TokenStore/AuthContextFilter/日志切面/数据权限/状态机/幂等/HMAC 签名/MQ 台账/CSV 导出                                                                   | -                                                                                                                                                                                                                                                                                                                                                                                                                       |
| `wms-system`    | 8141 | 登录鉴权（图形验证码）、字典、操作/登录日志、内置审批流、站内通知                                                                                                                           | `sys_*`、`notify_*`(V3.2)                                                                                                                                                                                                                                                                                                                                                                                                |
| `wms-master`    | 8142 | 基础资料：仓库/库区/库位/货主/SKU；供应商/客户/承运商/包装单位/班组/人员、库位温区与温区校验（V5.2）                                                                                                  | `wms_warehouse/zone/location/owner/sku`、`wms_supplier/customer/carrier/pack_unit/team/staff`（V5.2）                                                                                                                                                                                                                                                                                                                      |
| `wms-inbound`   | 8143 | 入库：收货→上架；月台与预约收货（V3.2）                                                                                                                                      | `wms_inbound_order(+item)/receipt_record/putaway_task`、`wms_dock`/`wms_receipt_appointment`                                                                                                                                                                                                                                                                                                                             |
| `wms-outbound`  | 8144 | 出库：分配→拣货→发运；波次、打包称重、集货装车、订单三池（V3.2）                                                                                                                         | `wms_outbound_order(+item)/pick_task/wave/shipment`、`wms_package`/`wms_load_order`                                                                                                                                                                                                                                                                                                                                      |
| `wms-inventory` | 8145 | 库存中心：唯一写入口、FEFO、盘点；异常单/调整单/预警/盘点计划/报表/看板（V3.2）；outbox/追溯/账单/建议/质检冻结/看板（V4.0）；仓间调拨、在途与差异（V4.1）；退货预约、退货收货与质检、逆向处置与追溯（V5.1）；质检单/抽样规则/检验项/免检规则/让步审批/报告与追溯（V5.2） | `wms_inventory/lock/txn/allocation/stocktake_*/transfer_order` + 12 张 V3.2 表 + 多货主/outbox/追溯/账单/建议/质检表（V4.0）+ `wms_wh_transfer`/`wms_transit_stock`/`wms_transfer_diff`（V4.1）+ `wms_return_reason`/`wms_return_request`/`wms_return_receipt`/`wms_return_disposal`（V5.1）+ 主库 `wms_qc_sampling_rule`/`wms_qc_inspect_item`/`wms_qc_order`/`wms_qc_item`/`wms_qc_concession`/`wms_qc_exemption`/`wms_qc_exempt_log`（V5.2） |
| `wms-pda`       | 8146 | 条码/PDA 作业 + 任务池/绩效/看板（V3.1/V3.2）                                                                                                                            | `wms_barcode_rule/label_template/task_pool/pda_check_record`                                                                                                                                                                                                                                                                                                                                                            |
| `wms-gateway`   | 8100 | 统一入口，按路径前缀路由（`lb://服务名`）、统一鉴权、TraceId                                                                                                                       | -                                                                                                                                                                                                                                                                                                                                                                                                                       |

前端：Vue 2.7 + Element UI，源码在本仓库 `wms-web/`（与云仓服务同仓发布，代理指向网关 8100）；含 `/pda` 移动端 PWA、`/v32` 9 个运营页面、`/v33` 开放接口/导入/打印 3 页、`/v40` 看板/账单追溯/建议质检补偿 3 页、`/v41` 调拨 3 页、`/v51` 退货预约/退货收货与质检/逆向处置与追溯 3 页、`/v52` 质检作业/质检基础配置/主数据基座 3 页，以及按业务链路重组的 11 个业务域 43 个页面（运营总览/入库/出库/库存/调拨/逆向物流/质量管理/盘点/基础资料/监控/集成，分组真源 `wms-web/src/router/menu-groups.js`）、运营工作台首页与分屏登录页。

## 架构总览

```mermaid
flowchart TB
  WEB[wms-web · Vue 2.7 · 9040<br/>PC 后台 + /pda 移动端 + /v32 运营] --> GW[wms-gateway · 8100<br/>统一鉴权 / TraceId]

  subgraph SRV["Spring Cloud 微服务（Nacos 注册发现）"]
    SYS[wms-system 8141<br/>鉴权/字典/日志/审批流/通知]
    MST[wms-master 8142<br/>仓库/库区/库位/SKU]
    INB[wms-inbound 8143<br/>收货→上架 / 月台预约]
    OUT[wms-outbound 8144<br/>分配→拣货→发运 / 打包装车]
    INV[wms-inventory 8145<br/>库存唯一入口 / FEFO / 盘点 / 报表看板]
    PDA[wms-pda 8146<br/>条码 / 任务池 / PDA 作业]
  end

  GW --> SYS & MST & INB & OUT & INV & PDA
  INB -- "Feign /internal/**（HMAC 签名）" --> INV
  OUT -- "Feign /internal/**（HMAC 签名）" --> INV
  PDA -- "Feign /internal/**（HMAC 签名）" --> INB & OUT & INV
  INB & OUT & PDA -- "Feign /internal/master/**" --> MST
  INB & OUT -. "事务消息" .-> MQ[(RocketMQ 5.3.1<br/>WMS_INVENTORY_EVENT)]
  MQ -. "消费/幂等落库" .-> INV
  SRV --> DB[(MySQL 8 · wms_warehouse<br/>业务表 + sys_* + MQ 台账)]
  INV --> INVDB[(MySQL 8 · wms_inventory<br/>库存域 7 表 + 消费幂等)]
```

## 快速开始（Windows Git Bash / Linux 均可）

前置：JDK 21、Maven 3.9+、MySQL 8、Node 18+；Nacos 与 RocketMQ 单机由脚本自动拉起（`ROCKETMQ_HOME` 可指定，`MQ_ENABLED=false` 可整套回落 Feign）。

```bash
# 0. 一键建库：5 个 init_*.sql + 字典 + docs/sql/V*.sql 版本化迁移（schema_version 记账，重跑 0 变更）
bash scripts/db-init.sh

# 1. 打包（先停服务：运行中的 java 会锁住 target/*.jar）
bash scripts/cloud-down.sh --with-web
mvn package -DskipTests

# 1.5 前端依赖（wms-web/node_modules 不入库；clone 后首次或 verify.sh 首次构建会自动 npm ci）
(cd wms-web && npm ci)

# 2. 一键启动 Nacos + RocketMQ + 7 个服务 + 前端 dev server
bash scripts/cloud-up.sh --with-web          # http://127.0.0.1:9040

# 3. 停止
bash scripts/cloud-down.sh --with-web                          # 停服务 + 前端，保留 Nacos/MQ
bash scripts/cloud-down.sh --with-nacos --with-mq --with-web   # 全停
bash scripts/cloud-down.sh --only 8143 8144 8145               # 只停指定端口
```

登录：`admin / admin123`（与单体同一套种子数据）。

三个实测踩过的坑，脚本已内置处理：

- **别用对话里的后台任务托管环境**：会话结束进程被回收，页面会突然全部"请求失败"。把 `cloud-up.sh --with-web` 放在自己的终端前台保活，重复执行会检测端口并跳过。
- **`SERVER_PORT` 环境变量**会被 Spring Boot 宽松绑定成 `server.port` 并抢端口，脚本给每个进程显式传 `--server.port`。
- **多网卡机器**必须加 `--spring.cloud.nacos.discovery.ip=127.0.0.1`，否则网关按虚拟网卡地址转发必然 503。


## 质量门禁（"可以说可验证"的底气）

```bash
bash scripts/verify.sh --ci --skip-build --with-ui   # 17 环节门禁（服务与前端在跑时）
node scripts/e2e-cloud.mjs                          # 单独跑 e2e（V1.0~V3.3），默认恢复 seed 现场，可反复执行
node scripts/e2e-v40.mjs                            # 单独跑 e2e（V4.0 多货主/outbox/追溯/账单/建议/质检/并发）
node scripts/e2e-v41.mjs                            # 单独跑 e2e（V4.1 仓间调拨与单据级货主隔离）
node scripts/e2e-v51.mjs                            # 单独跑 e2e（V5.1 退货预约/收货质检/逆向处置/追溯/原因码报表）
node scripts/e2e-v52.mjs                            # 单独跑 e2e（V5.2 主数据档案/温区校验/质检单冻结抽样判定/让步审批/抽样规则/免检/报告追溯）
bash scripts/backup-drill.sh                        # 备份 → 破坏 → 对账报差异 → 恢复 → 0 差异
bash scripts/reconcile.mjs                          # 增量对账（货主×仓库×SKU×批次 四维，--selftest 自包含）
```



| 版本       | e2e 断言                                                                                  | `verify.sh` 环节                         | 备注                                                                          |
| -------- | --------------------------------------------------------------------------------------- | -------------------------------------- | --------------------------------------------------------------------------- |
| V1.0     | 118/118                                                                                 | -                                      | 三条业务闭环 + FEFO + 幂等回放 + 流水恒等式                                                |
| V1.1     | 134/134                                                                                 | 9 环节                                   | 双层只读、100/150 并发防超卖、增量对账与冲销                                                  |
| V1.2     | 205/205                                                                                 | 9 环节                                   | 移库/波次/拣货任务确认、报表与效期、四类单据打印                                                   |
| V2.0     | 259/259                                                                                 | 12 环节                                  | 事务消息、独立库、死信重放、可观测、备份演练、CI                                                   |
| V3.1     | 424/424                                                                                 | 13 环节                                  | 条码/标签/扫码防错/任务池/PDA 收货上架拣货复核发运                                               |
| V3.2     | 814/814                                                                                 | 13 环节                                  | 月台预约、打包称重、订单池、异常审批、预警通知、盘点计划、报表 CSV、看板                                      |
| V3.3     | 1481/1481                                                                               | 13 环节（UI 13/13 页 18 张截图）               | 开放接口签名下单、状态回传 PULL/PUSH、打印机与模板渲染、Excel 导入、库位利用率                             |
| **V4.0** | **3263/3263**（e2e-cloud 1482 + e2e-v40 1781）                                            | **14 环节全绿**（UI 16/16 页 21 张截图）         | 三货主强隔离、outbox 与死信补偿、离线补传幂等、正反向追溯与 SN、货主账单、上架建议、质检冻结、开放 API 限流、500 并发        |
| **V4.1** | **3486/3486**（e2e-cloud 1483 + e2e-v40 1781 + e2e-v41 222，另有页面交互 33/33）                 | **15 环节全绿**（UI 19/19 页 24 张截图）         | 仓间调拨状态机与幂等、在途核销与短少差异、13 张表 `owner_id` 回填与 SQL 级单据隔离、调拨三页全链路交互               |
| **V5.1** | **3693/3693**（e2e-cloud 1499 + e2e-v40 1789 + e2e-v41 222 + e2e-v51 183，另有页面交互 33 + 64） | **16 环节全绿**（UI 22/22 页 27 张截图，耗时 728s） | 退货预约状态机、独立退货收货与质检分流、报废/换货处置与冻结库存精确解冻、三路逆向追溯、原因码报表、`V51ApiPerms` fail-closed |
| **V5.2** | **4297/4297**（e2e-cloud 1484 + e2e-v40 1781 + e2e-v41 222 + e2e-v51 183 + e2e-v52 627，另有页面交互 33 + 64 + 118） | **17 环节全绿**（UI 25/25 页 30 张截图，耗时 897s） | 主数据六档案与温区隔离校验、质检单状态机 `CREATED→SAMPLING→JUDGED→CLOSED`、建单按 `min(可用,送检量)` 冻结与解冻、抽样规则/检验项模板、免检留痕、让步接收走内置审批流（角色不足 403）、出库不合格拦截与放行、报告/批次追溯、`V52ApiPerms` fail-closed |

覆盖内容（节选）：网关路由 + 401/403 边界 + `/internal/**` 不路由；收货 → 重复提交回放 → 越级上架拦截 → 上架加库存/落流水；  
FEFO 分配按数据库效期正序核对切片 → 取消分配 → 重新分配 → 拣货扣减 → 发运 → 重复发运回放；  
盘点快照 → 冻结 → 实盘 → 先解冻再调整；每条流水 `qty_after - qty_before = qty_change`、`qty_available` 生成列恒等式；  
100 并发全成功、150 并发成功 100 / 拒绝 50 且原因均为「库存不足」；HMAC 签名重放/篡改/过期全部 403。

## 关键设计

### 鉴权：拆分零改造的关键

单体鉴权是 **DB 会话式**：`/auth/login` 签发 token 写 `sys_session`，各请求由 `AuthContextFilter` + `TokenStore`（内存缓存 60s + 回源查库）校验。  
拆分后所有服务共库、`sys_session` 谁都能查 → **网关不鉴权、各业务服务本地校验**，公共鉴权代码原样下沉 `wms-common`，一行没改。  
V2.0 起进一步收紧：网关 `GatewayAuthFilter` 统一校验 Bearer 并透传 `X-User-Name`；`/internal/**` 需 `X-Internal-Caller/Timestamp/Nonce/Signature`（HMAC-SHA256，5 分钟窗口，nonce 落唯一键防重放）；`PermissionChecker` 映射缺失读写都拒绝。

### 内部接口（网关不路由，仅内网可达）

| 接口                                                                                   | 提供方           | 消费方         |
| ------------------------------------------------------------------------------------ | ------------- | ----------- |
| `POST /internal/inventory/{increase,decrease,allocate,release-allocate,lock,unlock}` | wms-inventory | 入库、出库、PDA   |
| `POST /internal/inventory/{allocate-item,pick-item,release-order}`                   | wms-inventory | 出库          |
| `POST /internal/inventory/{reconcile-adjust,fefo-candidates}`                        | wms-inventory | 对账冲销 / 只读排查 |
| `GET /internal/master/{location,sku,zone}/**`                                        | wms-master    | 入库、库存、PDA   |
| `POST /internal/flow/**`                                                             | wms-system    | 异常单/调整单审批   |
| `GET /internal/mq/messages`、`POST /internal/mq/replay/{eventId}`                     | wms-inventory | 死信排查与幂等重放   |

### 一致性边界（必须知道的取舍）

入库/出库的本地事务只覆盖自己的表，库存写入是一次**远程提交**，没有 XA：

- 远程失败 → 本地事务回滚，账面一致（常态）；
- 远程成功但本地提交失败 → 会多出一笔库存。V2.0 起改为 **RocketMQ 事务消息**（半消息 → `executeLocalTransaction` 内单据 + 台账同事务 → COMMIT 后投递），接口响应带 `inventorySync` 表示有界等待内是否已确认；`wms_mq_message` 只作台账/监控/重放，broker 不是数据源；
- 兜底仍是 `scripts/reconcile.mjs`（**增量**口径：比对 `qty_on_hand` 与该库存最近一条流水的 `qty_after`，不是 `Σ 全量流水`，否则有期初量的 seed 库存会报假差异）+ `/internal/inventory/reconcile-adjust` 冲销。

### 幂等与状态机

`wms_request_log` 幂等键在多个服务共用一张表，重复提交直接回放上次结果；`DocStateMachine` 用一套流转表覆盖入库/出库/盘点/移库/波次/拣货任务，非法流转返回 `40001` 且不产生任何写入。

## 版本演进

| 版本   | 日期         | 主题           | 关键交付                                                                                                                                                                          |
| ---- | ---------- | ------------ | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| V1.0 | 2026-11-07 | 单体拆分 + 业务闭环  | 库存唯一入口、FEFO、盘点闭环、内部接口白名单                                                                                                                                                      |
| V1.1 | 2026-11-08 | 可信闭环         | 前后端双层只读、并发防超卖、增量对账 + 冲销、一键建库、安全默认值                                                                                                                                            |
| V1.2 | 2026-12-25 | 作业补全         | 同仓移库、波次合并拆拣货任务、5 个报表/效期端点、四类单据打印（零 DDL）                                                                                                                                       |
| V2.0 | 2026-12-26 | 生产可用         | 事务消息、库存独立库、死信重放、`X-Trace-Id`、健康聚合、备份演练、CI 门禁、迁移版本化、网关鉴权 + HMAC                                                                                                                |
| V3.1 | 2026-12-26 | 条码与 PDA 在线作业 | `wms-pda`（8146）、条码规则/标签模板/扫码四重防错/任务池、PDA 收货上架拣货复核发运、390px PWA                                                                                                                 |
| V3.2 | 2026-12-27 | 现场节点与运营闭环    | 月台与预约、打包称重与集货装车、订单三池、任务调度、异常单/调整单审批、预警与站内通知、盘点计划与盲盘、7 张报表 + 统一 CSV、5+2 看板                                                                                                     |
| V3.3 | 2026-12-29 | 集成与初始化       | 开放接口签名下单/取消/查询、状态回传 PULL/PUSH 与人工重投、打印机档案与服务端模板渲染、Excel 导入向导（preview + MD5 幂等提交）、库位利用率补齐                                                                                      |
| V4.0 | 2026-12-29 | 规模化与协同智能     | 三货主强隔离与 `owner_operator` 角色、outbox 本地消息表与死信补偿、PDA 离线补传幂等、正反向全链路追溯与 SN 唯一约束、货主计费账单与冲红、上架/补货建议与覆盖审计、开放 API 限流与调用日志、质检冻结/批次审批、多维看板、500 并发防超卖、四维对账                                |
| V4.1 | 2026-12-30 | 仓间调拨与单据货主隔离  | 三张调拨新表 + 13 张表 `owner_id` 补列回填、调拨状态机与在途台账、分批入库与短少差异、`OwnerScopeInterceptor` SQL 级隔离与 `AuditMetaObjectHandler` 归属填充、前端调拨三页                                                     |
| V5.1 | 2026-12-30 | 退货与逆向物流闭环    | `wms_return_reason/request/receipt/disposal` 四张退货域表、预约→收货→质检→上架→报废/换货处置状态机、独立收货单不写正向入库单、质检不合格上架即冻结、报废先 `UNLOCK` 再 `SCRAP_OUT`、三路逆向追溯与原因码报表、`V51ApiPerms` fail-closed、前端逆向物流三页 |
| V5.2 | 2026-12-31 | 质检深化与主数据基座 | 主库新增 13 表（供应商/客户/承运商/包装单位/班组/人员 + 抽样规则/检验项/质检单/明细/让步/免检/免检日志）、库位温区与 SKU 温区隔离校验、质检单状态机与建单冻结（`LOCK/UNLOCK` 流水、`qty_change=0`）、让步接收内置审批流与角色校验、出库拦截与放行、质检报告与批次追溯、`V52ApiPerms` fail-closed、前端质量管理三页 |

## 实现细节（按版本）

> 以下为实现细节、取舍说明与历史记录，按版本顺序排列；只关心上手的读者可以跳过直接看「文档导航」。

## 业务闭环（V1.0，2026-11-07 从单体迁移）

> 版本路线图：[`docs/WMS-版本路线图.md`](./docs/WMS-版本路线图.md)（V1.0 基线 → V1.1 可信闭环 → V1.2 作业补全 → V2.0 生产可用 → V3.1 条码与 PDA 在线作业）。

单据从「能录入」变成「有因果」：收货 → 上架 → 分配 → 拣货 → 发运，盘点的冻结 → 实盘 → 调整。  
代码按**归属**拆到各服务，库存的写入口只存在于 wms-inventory 一个进程内。

| 能力                            | 位置                                                             | 说明                                                                                   |
| ----------------------------- | -------------------------------------------------------------- | ------------------------------------------------------------------------------------ |
| 状态机 / 数量工具 / 错误码              | wms-common `common.statemachine` `common.util` `common.result` | 三张单据共用一套流转表，非法流转直接拒绝                                                                 |
| 幂等键（wms_request_log）          | wms-common `common.idempotent`                                 | 各服务共用一张表，重复提交返回上次结果                                                                  |
| 库存唯一入口 `InventoryCoreService` | wms-inventory                                                  | 六个方法：increase/decrease/allocate/releaseAllocate/lock/unlock，每个都写 `wms_inventory_txn` |
| FEFO 分配 / 拣货占用                | wms-inventory `InventoryAllocationService`                     | 分配策略与 `wms_allocation` 明细都归库存中心                                                      |
| 盘点闭环                          | wms-inventory `WmsStocktakeBizService`                         | 快照 → 冻结 → 实盘 → 先解冻再调整                                                                |
| 入库闭环                          | wms-inbound `WmsInboundBizService`                             | 收货累加、上架加库存，经 Feign 调库存服务                                                             |
| 出库闭环                          | wms-outbound `WmsOutboundBizService`                           | 分配/拣货/发运/取消分配，经 Feign 调库存服务                                                          |
| 主数据内部查询                       | wms-master `InternalMasterController`                          | 库位是否存在、SKU 是否批次管理/保质期                                                                |

### 端到端脚本口径

脚本只操作 V1.0 seed 的 1001 号入库单/出库单与 3 行库存，开跑前把这几行重置回初始值，  
其余演示数据不碰；登录接口的验证码是图形算术题，自动化不可解，因此按集成测试同构方式  
向 `sys_session` 插一条 admin 会话，`AuthContextFilter` / `PermissionChecker` 全链路仍是真实的。

覆盖内容（2026-11-07 连跑两次，**118/118 断言通过**）：

1. 网关路由 + 401 鉴权 + `/internal/**` 不路由 + 内部令牌 403；
2. 入库：收货 → 重复提交回放 → 越级上架拦截 → 上架新增库存/流水；
3. 出库：FEFO 分配（按数据库效期正序核对切片）→ 取消分配释放占用 → 重新分配 → 拣货扣在库 → 发运 → 重复发运回放；
4. 盘点：范围快照 → 冻结（可用量归零）→ 录实盘（生成列 diff）→ 确认调整（先解冻再盘亏）；
5. 全局一致性：每条流水 `qty_after - qty_before = qty_change`、按业务键「账面变化 = 流水合计」、  
   `qty_available` 生成列恒等式、三张单据终态。

## V1.1 可信闭环（2026-11-08）

本版不加业务功能，把 V1.0 的「能跑通」升级为「不可绕过、可证明、可重建」。完整需求/设计/验证证据见  
`docs/requirements/WMS-V1.1-可信闭环-需求.md`、`docs/design/WMS-V1.1-可信闭环-设计.md`。

**前后端双层只读**：4 个业务页的 `status` / `qty*` / `version` / 承运信息等控件置 `disabled`，  
同步删掉对应的 `rules.required`，提交前用 `src/utils/readonly.js` 剔除受保护字段；  
后端在 `wms-common` 用全局 `RequestBodyAdvice` 对 4 类资源根路径的 POST/PUT  
「携带受保护字段即拒绝」（`code:40001`）。主数据与业务子路径放行。

**脚本一览**

| 脚本                           | 用途                                                                    |
| ---------------------------- | --------------------------------------------------------------------- |
| `scripts/db-init.sh`         | 一键建库（空库/重复跑均通过），含 `sys_role_menu.deleted` 兼容列与菜单去重                    |
| `scripts/e2e-cloud.mjs`      | V1.0 全部断言 + 100/150 并发防超卖，共 **134/134**；`E2E_REPORT_FILE` 可导出 JSON 报告 |
| `scripts/reconcile.mjs`      | 增量对账；`--selftest` 自包含验证造差异→冲销→归零→清理，`--fix` 可批量修正                     |
| `scripts/ui-check-pages.mjs` | 实机打开 4 页，抓 console/网络错误并断言只读控件与按钮收敛                                   |
| `scripts/verify.sh`          | 一条命令串起编译→库体检→e2e→对账→前端 build→UI→报告；`--negative-test` 负向验证             |

```bash
bash scripts/verify.sh --skip-build --with-ui --negative-test   # 服务在跑时的完整门禁
bash scripts/verify.sh                                          # 停服后可顺带验证编译
```

**凭据**：`application.yml` 的 `${DB_PASSWORD}` 与 Java 的 `${app.internal.token}` 无默认值，  
裸跑 `java -jar` 会明确报 `Could not resolve placeholder`；只有 `cloud-up.sh` 注入本地开发值。  
生产部署请用环境变量覆盖。

## 前端 V1.0 业务闭环（S7）

前端源码在本仓库 `wms-web/`（`cloud-up.sh` / `verify.sh` 默认 `WEB_DIR=$ROOT/wms-web`，仍可用 `WEB_DIR` 覆盖回兄弟目录），代理已指向本网关 8100。4 个生成页只在页头与表格操作列  
各插入一行组件标签，业务逻辑集中在 `src/components/biz/` 的 5 个组件里，接口统一走  
`src/api/wms_biz.js`（10 个业务端点 + `requestId` 幂等键生成 + 明细全量筛选）：

| 页面  | 接入动作                                |
| --- | ----------------------------------- |
| 入库单 | 流程条、收货登记（逐行本次数量）、上架（逐行库位 + 数量）      |
| 出库单 | 流程条、分配（结果弹窗展开 FEFO 批次切片）、取消分配、拣货、发运 |
| 盘点单 | 流程条、新建盘点单（按仓库/库位圈范围）、冻结、录实盘、确认调整    |
| 库存  | 恒等式提示面板、查看流水、效期状态列、刷新               |

`npm run build` 通过；无头浏览器实测 4 个页面均正常渲染（0 运行时错误），点击「收货」能打开  
收货登记弹窗。~~V1.0 已知边界：明细按 10 页 × 200 行拉取会静默截断~~ —— **V1.1 已修**：  
新增 `by-order/{orderId}` / `by-stocktake/{stocktakeId}` 三个端点，`wms_biz.js` 一次取全量，  
不再有行数上限。

## V1.2 作业补全（2026-12-25）

本版把路线图 §3 的 P1 作业域从「只有表结构」补齐为「有因果、走唯一入口」，**零 DDL**（沿用 21 张业务表，  
`wms_inventory_txn.txn_type` 早就预留了 `TRANSFER`）。需求与实施落定见  
`docs/requirements/WMS-V1.2-作业补全-需求.md`、`docs/plans/WMS-V1.2-实现计划.md`。

| 能力     | 端点                                                                              | 关键约束                                                                                                            |
| ------ | ------------------------------------------------------------------------------- | --------------------------------------------------------------------------------------------------------------- |
| 同仓移库   | `POST /wms_transfer_order/{id}/execute`（+ 手写区 `GET /{id}/print`）                | 状态 `CREATED→DOING→DONE`；一次动作写「转出 `-qty` + 转入 `+qty`」两条 `TRANSFER` 流水；校验来源可用量（`在库-已分配-锁定`）、同仓不同库位；`requestId` 幂等 |
| 波次合并   | `POST /wms_wave/generate`                                                       | 按仓库（可加承运商）合并 `ALLOCATED` 出库单 → 生成波次 `WV*` → 按 `wms_allocation` 切片拆 `wms_pick_task` → 出库单转 `PICKING`             |
| 拣货任务确认 | `POST /wms_pick_task/{id}/confirm`                                              | 经 `InventoryCoreService` 扣减在库量；任务 `→DONE` 写 `pickedQty/finishedAt`；全拣则出库单 `PICKED`、波次无剩余任务则 `DONE`；幂等不重复扣减      |
| 报表与效期  | `GET /wms_inventory/reports/{summary,aging,turnover,slow-moving,expiry-alerts}` | 收发存按「仓库×SKU」**从 `wms_inventory_txn` 聚合**（与对账同源，响应带 `caliber` 口径说明）；库龄 5 桶；效期按 `idx_expiry` 出临期/过期；`days<=0` 拒绝  |
| 单据打印   | 各单据 `GET /{id}/print`（入库/出库/盘点移库）                                               | 返回 `{docType, header, items}`；不存在返回 `40400`；前端四类单据页与拣货任务均有打印弹窗                                                  |

**前端接入**：`src/api/wms_biz.js` 增 10 个端点；新增 `BizTransferActions.vue`（执行移库/打印）、  
`BizPickTaskActions.vue`（确认拣货/打印）、`BizWavePanel.vue`（波次合并面板）、`BizDocPrint.vue`  
（入库/出库/盘点通用打印），`BizInventoryPanel.vue` 增「效期预警」「经营报表」两个弹窗。

**状态机**：`DocStateMachine` 增 `TRANSFER` / `WAVE` / `PICK_TASK` 三张转移表；`PICK_TASK` 允许  
`PENDING/ASSIGNED` 直接 `→DONE`（本版无独立指派环节，PDA 指派留待 V3.0）。

**顺带修掉两个既有缺陷（V1.1 遗留）**

1. `sys_oper_log` 没有 `oper_time` 列而 `OpeLog` 实体带 `operTime` → 每次写操作日志 INSERT 失败（被切面吞成 WARN，表现为操作日志表永远为空）。改为落 `create_time`，查询/清理改用 `CreateTime`。
2. 根 pom 未继承 `spring-boot-starter-parent`、无 `-parameters`，控制器里不写名字的 `@RequestParam` 反射取不到参数名 → 运行期 500。新端点全部显式命名，并补齐 `OpeLogController` / `FlowController`。

**验证证据**：e2e **205/205**；`reconcile.mjs` 0 差异；`verify.sh --skip-build --with-ui --negative-test`  
9 环节全绿；UI 实机走查 **7/7** 页（console 0 error、无 JS 异常、无 HTTP≥400），截图 12 张，  
其中 V1.2 8 张落 `docs/evidence/v1.2/`。


## V2.0 生产可用（2026-12-26）

一条业务功能都不加，补齐架构债：事务消息、库存独立库、死信重放、链路/健康可观测、
备份恢复演练、CI 门禁、迁移版本化、鉴权收紧。需求与边界见
`docs/requirements/WMS-V2.0-生产可用-需求.md`，实施记录见 `docs/plans/WMS-V2.0-实现计划.md`。

| 能力 | 位置 | 要点 |
|---|---|---|
| F-01 事务消息 | wms-common `common.mq.*`、wms-inbound/outbound 业务实现 | `TransactionMQProducer.sendMessageInTransaction` 三段式：半消息 → 本地事务（单据 + 台账同事务）→ COMMIT/ROLLBACK；库存侧 `InventoryEventApplier` 按 eventId 幂等落库，复用 `InventoryCoreService`/`InventoryAllocationService` |
| F-02 库存独立库 | `wms_inventory` schema、`docs/sql/V2.0__wms_inventory_split.sql` | 库存域 7 表 + request_log 副本 + `wms_mq_consume_log`；wms-inventory 双数据源 `master`/`inv`（`@DS("inv")`）；主库旧库存表已下掉 |
| F-03 重试/死信/重放 | `InventoryEventConsumer`、`InternalOpsController` | 消费失败 `RECONSUME_LATER` 重投，超 `max-retry` 落 `wms_mq_dead_letter`；`GET /internal/mq/messages`、`POST /internal/mq/replay/{eventId}`（幂等，已消费返回「无需重放」） |
| F-04 可观测 | `GatewayTraceFilter` / `TraceIdFilter`、`/actuator/wms-health`、`/internal/monitor/metrics` | 网关生成/透传 `X-Trace-Id`，MDC 贯穿 Feign 与 MQ；健康聚合看库存库、MQ 消费端与积压/死信 |
| F-05 备份恢复 | `scripts/db-backup.sh` `db-restore.sh` `backup-drill.sh` | 双库一份 dump + SHA256SUMS；演练（备份→破坏→对账报差异→恢复→0 差异）带夹具可重复跑 |
| F-06 CI 门禁 | `ci/verify-pipeline.yml`、`scripts/verify.sh --ci` | 建库→编译→起服务→e2e→对账→前端构建→备份演练→负向验证；任一环失败非零退出 |
| F-07 迁移版本化 | `scripts/db-migrate.sh`、`schema_version` | `V*.sql` 按文件名顺序执行并记版本，重跑 0 变更；`db-init.sh` 末尾自动执行 |
| F-08 鉴权与角色 | `GatewayAuthFilter`、`InternalAuthFilter`、`InternalAuthSigner`、`PermissionChecker` | 网关统一校验 token 并透传 `X-User-Name`；服务间调用 HMAC-SHA256 签名（5 分钟窗口 + nonce 唯一键防重放）；映射缺失读写都拒绝（仅显式白名单放行） |

**RocketMQ（V2.0 新增外部依赖）**：`cloud-up.sh` 自动拉起 NameServer(9876)/Broker(10911)
（默认 `ROCKETMQ_HOME=/d/tool/rocketmq-5.3.1`、数据目录 `ROCKETMQ_DATA=/d/tool/rocketmq-data`），
启动后预创建 `WMS_INVENTORY_EVENT` 主题；`MQ_ENABLED=false` 可在无 broker 环境整套回落 Feign；
`cloud-down.sh --with-mq` 一并停止。broker 消息不是数据源——最终一致由台账 + 对账兜底。

```bash
bash scripts/verify.sh --ci --skip-build --with-ui   # 完整门禁（需服务与前端 dev 在跑）
bash scripts/backup-drill.sh                         # 单独做一次备份→破坏→恢复演练
```

最近一次实测（2026-12-26）：e2e **259/259**（V1.0~V1.2 全部保留 + V2.0 新增 54 条）、
`reconcile.mjs --selftest` 与全库对账 0 差异、`verify.sh --ci --skip-build --with-ui`
12 个环节全绿（含 UI 7/7 页、备份演练、负向验证，269s）、`npm run build` 通过。

## V3.1 条码与 PDA 在线作业（2026-12-26）

在 V2.0 生产可用基线上新增 `wms-pda`（8146）与 `/pda/**` 移动端 Web/PWA 作业入口，扫码枪键盘输入、回车触发；
需求与边界见 `docs/requirements/WMS-V3.1-条码与PDA作业-需求.md`，实现计划见 `docs/plans/WMS-V3.1-实现计划.md`。

| 能力 | 位置 | 要点 |
|---|---|---|
| F-01 条码规则 | `wms-pda` `/pda/barcode/*` | `prefix + [yyyyMMdd] + seq + [checkDigit]`；MOD10(Luhn)/MOD37 校验位；单行条件 `UPDATE` 原子递增流水号 |
| F-02 标签模板 | `/pda/label/*` | SKU/库位/批次 3 套种子模板，HTML 模板渲染与浏览器打印 |
| F-03 扫码防错 | `/pda/scan/verify` | SKU / 库位 / 批次 / 数量四重校验，任一不符返回 `40001` 且零业务写入 |
| F-04 任务池 | `/pda/tasks/*`、`wms_task_pool` | `uk(task_type,task_id)` 绑定原任务；`WHERE status='POOL'` 条件更新保证抢单互斥；指派/释放同步回写原任务 `assignee_id` |
| F-05~F-08 PDA 作业 | `/pda/receive` `putaway` `pick` `check` `ship` | PDA 只读主数据做防错，所有库存/单据写操作经 V2.0 HMAC 签名 Feign 调 `wms-inbound`/`wms-outbound`；`requestId` 幂等回放前置；复核 `PASSED` 才允许发运 |

新增迁移 `docs/sql/V3.1__pda_barcode_taskpool.sql`（4 张表：`wms_barcode_rule`、`wms_label_template`、`wms_task_pool`、`wms_pda_check_record`），
`db-migrate.sh` 自动执行并在 `schema_version` 记账；网关新增 `/pda/** → lb://wms-pda`，`PermissionChecker` 全量注册 `/pda/**` 权限点。

```bash
bash scripts/cloud-up.sh --with-web    # 起 7 服务（含 wms-pda 8146）+ 前端 9040
bash scripts/verify.sh --ci --skip-build --with-ui   # 完整门禁（8 页 UI + 备份演练 + 负向验证）
```

最近一次实测（2026-12-26）：e2e **424/424**（V1.0~V2.0 保留 259 + V3.1 新增 165，连跑两次均通过）、
`reconcile.mjs --selftest` 与全库对账 0 差异、`verify.sh --ci --skip-build --with-ui` **13 环节全绿**（602s，UI 8/8 页 13 张截图含 PDA 390px 视口）、前端 `npm run build` 通过。

## V3.2 现场节点与运营闭环（2026-12-27）

在 V3.1 PDA 在线作业之上补齐现场节点、异常审批、预警通知、盘点增强、报表导出与实时看板。
需求与边界见 `docs/requirements/WMS-V3.2-现场节点与运营闭环-需求.md`，设计与验证记录见 `docs/design/WMS-V3.2-现场节点与运营闭环-设计.md`。

| 能力 | 位置 | 要点 |
|---|---|---|
| F-01/F-02 月台与预约 | `wms-inbound` `/wms_dock/*`、`/wms_receipt_appointment/*` | 月台 `FREE/OCCUPIED/DISABLED`；预约 `BOOKED→ARRIVED→RECEIVING→DONE/CANCELLED`；到货登记条件 UPDATE 占台，同单重复预约/月台冲突均 `40001` |
| F-03/F-04 打包装车 | `wms-outbound` `/wms_package/*`、`/wms_load_order/*` | 理论重量=`wms_sku.weight`×数量（空值兜底 1kg）；偏差超 5% 落 `WEIGHT_MISMATCH` 禁止贴标/装车；集货→封签→发运复用 `ship` 端点写 `wms_shipment` |
| F-05/F-06 订单池与调度 | `/wms_outbound_order/pools`、`/{id}/priority`；`wms-pda` `/pda/tasks/{board,reassign,reclaim,performance}` | 三池（待分配/已分配/缺货）裸数组返回 + `counts`；优先级调整写 `sys_oper_log`；重分配/超时回收条件 UPDATE 并同步原任务 |
| F-07/F-08 异常单与调整单 | `wms-inventory` `/wms_exception_order/*`、`/wms_inventory_adjust/*` | 状态机 `OPEN→ASSIGNED→IN_APPROVAL→RESOLVED→CLOSED`（驳回回 `OPEN`）；审批经 `wms-system` `BuiltinFlowService`，节点 `roleCode=warehouse_manager`；调整单审批通过后才可执行，执行经 `InventoryCoreService` 写 `wms_inventory_txn` |
| F-09 预警与通知 | `wms-inventory` `/wms_alert_rule/*`、`/wms_alert/scan`、`/wms_alert_event/*`；`wms-system` `/notify/*` | 规则类型 `OUT_OF_STOCK/OVER_STOCK/TASK_TIMEOUT/EXPIRY`；事件去重键防刷屏，恢复后重开可再通知；站内信未读计数/已读/全部已读，前端头部铃铛 60s 轮询 |
| F-10 盘点增强 | `wms-inventory` `/wms_stocktake_plan/*`、`wms-pda` `/pda/stocktake/scan` | 计划周期 `DAILY/WEEKLY/MONTHLY/ONCE`；首次生成盘点单并冻结（盲盘类型 `BLIND`），未终态不重复生成；盲盘响应不含账面/差异字段；盈亏只统计已录实盘明细 |
| F-11 报表与导出 | `wms-inventory` `/wms_inventory/reports/{location-utilization,shortage,exception,stocktake}`、`wms-pda` `/pda/reports/{performance,pick-efficiency}`、`wms-outbound` `/wms_outbound_order/reports/fulfillment` + 各 `/export` | 统一 `CsvExport`：UTF-8 BOM、CRLF、≤10000 行、`X-Export-Total/Limit/Truncated` 响应头；导出复用页面同一查询方法保证同口径 |
| F-12 看板 | `wms-inventory` `/wms_dashboard/{inventory,progress,inbound,outbound,exception-alert}`；`wms-pda` `/pda/dashboard/{tasks,exception-alert}` | 只读聚合（在库/临期、波次与任务完成率、当日 24 小时吞吐、异常/预警/未读）；前端 60s 轮询 |

新增迁移 `docs/sql/V3.2__site_exception_alert.sql`（12 张新表）+ `docs/sql/V3.2.1__shipping_label_templates.sql`（面单/装箱单模板种子、`wms_dock.current_appointment_id`），
`db-migrate.sh` 自动执行并记账；网关新增 `/wms_dock/** /wms_receipt_appointment/** /wms_package/** /wms_load_order/** /wms_exception_order/** /wms_inventory_adjust/** /wms_alert*/** /wms_stocktake_plan/** /wms_dashboard/** /notify/**` 路由及对应权限点（`wms:report:list`、`wms:dashboard:list` 等）。

```bash
bash scripts/cloud-up.sh --with-web    # 起 Nacos + MQ + 7 服务 + 前端 9040
bash scripts/verify.sh --ci --skip-build --with-ui   # 13 环节门禁（含 UI 10 页 + 备份演练 + 负向验证）
```

最近一次实测（2026-12-27）：e2e **814/814**（V1.0~V2.0 259 + V3.1 165 + V3.2 390）、`reconcile.mjs` 0 差异、
`verify.sh --ci --skip-build --with-ui` **13 环节全绿**（UI 10/10 页 15 张截图含 V3.2 运营看板/报表）、前端 `npm run build` 通过。

## V3.3 集成与初始化（2026-12-29）

补齐对外开放、状态回传、打印、初始化导入与库位利用率口径。
需求与边界见 `docs/requirements/WMS-V3.3-集成与初始化-需求.md`，设计与验证记录见 `docs/design/WMS-V3.3-集成与初始化-设计.md`。

| 能力 | 位置 | 要点 |
|---|---|---|
| F-01 开放接口 | `wms-outbound` `/open/api/v1/orders/*` | 应用凭证 + 时间窗/nonce/HMAC-SHA256 验签；外部单号映射 `wms_open_order_map`；相同 payload 幂等回放，内容不同 `40001`；下单即自动分配并透出 `allocationStatus` |
| F-02 状态回传 | `wms-outbound` `wms_open_callback_task`、内部 `/internal/open/**` | PULL/PUSH 双模式；唯一键 `uk_cb_event` 挡重；失败退避重试与人工重投；投递留痕与查询 |
| F-03 打印 | `wms-pda` `/wms_printer/*`、`/wms_print_job/*` | 打印机档案与默认机互斥；服务端渲染模板并留存 `rendered_html`；打印任务幂等键 `uk_job_request`；任务列表 CSV 导出 |
| F-04 Excel 导入 | `wms-master` `/wms_master_import/*` | POI 解析、`preview` 试运行不落库、MD5 幂等提交与行级结果 `wms_import_row_result` |
| F-05 库位利用率 | `wms-inventory` `/wms_inventory/reports/*` | 新增 `noCapacityCount`、`zoneSummary` 与库区维度导出；库区级 `idleCount = locationCount - usedCount` 与库位级同口径 |

新增迁移 `docs/sql/V3.3__integration_import.sql`（7 张新表：`wms_open_app`/`wms_open_order_map`/`wms_open_callback_task`/`wms_printer`/`wms_print_job`/`wms_import_batch`/`wms_import_row_result`），
网关新增 `/open/** /wms_printer/** /wms_print_job/** /wms_master_import/**` 路由与 `wms:openApp:* / wms:print:* / wms:import:*` 权限点。

最近一次实测（2026-12-29）：e2e **1481/1481**（V1.0~V3.2 基线 814 + V3.3 新增 667）、`reconcile.mjs` 0 差异、
`verify.sh --ci --skip-build --with-ui` **13 环节全绿**（UI 13/13 页 18 张截图）、前端 `npm run build` 通过。

## V4.0 规模化与协同智能（2026-12-29）

在 V3.3 之上引入多货主强隔离、可靠消息、离线补传、全链路追溯、计费、智能建议、质检冻结与平台级审计。
需求见 `docs/requirements/WMS-V4.0-版本需求.md`，设计与验证记录见 `docs/design/WMS-V4.0-规模化与协同智能-设计.md`。

| 能力 | 位置 | 要点 |
|---|---|---|
| F-01 多货主强隔离 | `wms-common` `OwnerScopeGuard`、`wms-inventory` `V40DashboardService` | `sys_user_owner` 绑货主 + 独立 `owner_operator` 角色；已绑货主用户只能看本货主，越权查询 403、越权写 `40001` 且库存不变；跨货主库存行独立不合并 |
| F-02 outbox 与补偿 | `wms-inventory` `V40OutboxService`、`/wms_inventory/v4/outbox/*`、`/v4/dead-letter/*` | 本地消息表同事务入队（幂等键）、定时投递与退避重试、进入死信可人工重放；补偿接口只处理存量失败消息 |
| F-03 PDA 离线补传 | `wms-pda` `/pda/v4/offline/sync` | 同一 `requestId` 200 次重复补传只产生一笔库存与流水 |
| F-04 全链路追溯 | `wms-inventory` `V40TraceService`、`/v4/trace/{forward,backward}`、`/v4/sn/*` | 正向到供应商入库单、反向到客户运单，断链显式报出；`wms_sn_registry` 唯一约束防重；召回清单 CSV 导出 |
| F-05 货主计费 | `V40BillingService`、`/v4/billing-rule/*`、`/v4/bill/*` | 仓储费按在库天数 × 在库量、操作费按流水量；重复生成返回原账单；DRAFT 可确认、DRAFT/CONFIRMED 可冲红后重出；账单明细 CSV 导出 |
| F-06 上架/补货建议 | `V40AdviceService`、`/v4/advice/*` | 只给建议不自动改库存；人工确认可覆盖推荐库位但必须填原因并写审计 |
| F-07 开放 API 增强 | `wms-outbound` `OpenApiRateGuard`、`/v4/open/app/*`、`/v4/open/call-log/*` | 按应用限流（超限 429）、调用日志落 `wms_api_call_log`；限流守卫不抢验签器职责，保持 V3.3 缺签名「HTTP 200 + 业务码」契约 |
| F-08 多维看板 | `V40DashboardService`、`/v4/dashboard/{overview,owner,trend}` | 全部指标来自库存快照与流水同源聚合，支持货主下钻（受货主范围约束） |
| F-09 质检冻结与临期 | `V40QcService`、`/v4/qc/*` | 冻结/解冻/审批走 `InventoryCoreService` 唯一写入口并落流水；采用「先锁库存、后落主控单」两段式，避免跨库事务使动态数据源失效 |
| F-10 审计与并发 | `/v4/audit/page`、500 并发用例 | 审计按货主 union 开放调用日志、建议覆盖、质检审批三源；500 并发各扣 1 件（初始 100）→ 成功 100 / 拒绝 400 / 流水 100 / 无负数无死锁 |

新增迁移 `docs/sql/V4.0__multi_owner_scale.sql`（13 张新表 + 2 处非破坏补列 + 三货主/`owner_operator` 种子）：
`wms_org`、`wms_owner_quota`、`sys_user_owner`、`wms_outbox_message`、`wms_dead_letter`、`wms_sn_registry`、`wms_billing_rule`、`wms_bill`、`wms_bill_item`、`wms_api_app`、`wms_api_call_log`、`wms_putaway_advice`、`wms_qc_hold`。
`reconcile.mjs` 升级为「货主 × 仓库 × SKU × 批次」四维增量对账；前端新增 `/v40` 三页；e2e 新增独立 `scripts/e2e-v40.mjs` 并接入 `verify.sh`。

最近一次实测（2026-12-29）：`e2e-cloud.mjs` **1482/1482** + `e2e-v40.mjs` **1781/1781**（合计 **3263/3263**）、四维对账 0 差异、
`verify.sh --ci --skip-build --with-ui` **14 环节全绿**（UI 16/16 页 21 张截图，console 零 error）、前端 `npm run build` 通过。


## V4.1 仓间调拨与单据级货主隔离（2026-12-30）

需求见 `docs/requirements/WMS-V4.1-仓间调拨与单据货主隔离-需求.md`，计划见 `docs/plans/WMS-V4.1-实现计划.md`，设计与验证记录见 `docs/design/WMS-V4.1-仓间调拨与单据货主隔离-设计.md`，效果图见 `docs/design/ui/WMS-V4.1-仓间调拨.html`。

- 新增迁移 `docs/sql/V4.1__inter_warehouse_transfer_owner_isolation.sql`：库存库新增 `wms_wh_transfer` / `wms_transit_stock` / `wms_transfer_diff`，主库 8 张 + 库存库 3 张共 11 张表补 `owner_id` 并回填历史数据；幂等重跑 0 变更，`schema_version` 11 条。
- 后端端点统一挂在 `/wms_inventory/v41/**`（13 个，`V41ApiPerms` fail-closed，`wms:v4:transfer/transit/diff` 授 role 2/3/4）：`create → approve → out → receive`（可分批）/ `shortage → resolve` / `cancel`，条件 UPDATE 保证状态跃迁原子；`requestId` 幂等回放；在途只记 `wms_transit_stock`，库存变动只经 `InventoryCoreService`（`WH_TRANSFER_OUT` / `WH_TRANSFER_IN`）。
- 单据级货主隔离：`OwnerScopeInterceptor`（MyBatis `InnerInterceptor`，登记主库 20 张 + 库存库 8 张）在 SELECT/UPDATE/DELETE 自动追加 `owner_id IN (...)`，授权空集 `1 = 0`，admin/后台态直通；`AuditMetaObjectHandler` 兜底新增归属，业务链路显式继承主单 `ownerId`。
|  |  |  |
| --- | --- | --- |
- 前端同仓 `wms-web/` 新增「调拨管理」业务域 3 页（仓间调拨单 / 在途库存 / 调拨差异）与 `src/api/wms_v41.js`；统一解包 `r.data || r`，责任方改枚举下拉；顺带修复 V4.0 三页同类解包遗漏。
- 验证：`e2e-v41.mjs` **222/222**、`e2e-v41-ui.mjs` **33/33**、`verify.sh --ci --skip-build --with-ui` **15 环节全绿**（UI 19/19 页 24 张截图，`docs/evidence/v4.1/`）。

## V5.1 退货与逆向物流闭环（2026-12-30）

需求见 `docs/requirements/WMS-V5.1-退货与逆向物流闭环-需求.md`，计划见 `docs/plans/WMS-V5.1-实现计划.md`，设计与验证记录见 `docs/design/WMS-V5.1-退货与逆向物流闭环-设计.md`，效果图见 `docs/design/ui/WMS-V5.1-逆向物流.html`。

- 新增迁移 `docs/sql/V5.1__reverse_logistics.sql`：`wms_inventory` 库新增 `wms_return_reason` / `wms_return_request` / `wms_return_receipt` / `wms_return_disposal` 四张表，种子含货主 3001、退货仓 4201 与三个逆向库位（`V51-R-GOOD` / `V51-R-BAD` / `V51-R-SCRAP`）、8 条原因码、示例预约与收货单、`sys_menu` 500501~500503；幂等重跑 0 变更。
- 预约状态机 `CREATED → APPROVED / REJECTED / CANCELLED`，审核/拒绝/取消均走条件 UPDATE（`WHERE id=? AND status=?`，影响行数 ≠ 1 即 `40001`），`requestId` 幂等回放与业务处于同一事务。
- 退货收货独立建单（`wms_return_receipt`，一预约一收货），**不写正向 `wms_inbound_order`**；收货 → 质检（GOOD / BAD）→ 上架，上架只经 `InventoryCoreService.increaseOnHand(..., "RETURN_IN", ...)`，质检不合格同时 `lock` 冻结；处置阶段报废必须先按精确数量 `unlock` 再 `decreaseOnHand("SCRAP_OUT")`，换货走 `EXCHANGE_OUT` 且仅允许 GOOD 库存。
- 查询与追溯：`GET /v51/trace?rmaNo=&sourceOrderNo=&batchNo=` 三路反查预约-收货-处置全链路，`POST /v51/report/reason` 返回各原因码的预约数与数量分布；所有接口经 `V51ApiPerms` 注册到 `wms:v5:rma / receipt / disposal` 三个权限点（未注册即拒绝）。
- 前端同仓 `wms-web/` 新增「逆向物流」业务域 3 页（退货预约 / 退货收货与质检 / 逆向处置与追溯）与 `src/api/wms_v51.js`（API + 枚举唯一来源），逆向处置页同屏展示 KPIs、全链路追溯与原因码分布。
- 验证：`e2e-v51.mjs` **183/183**、`e2e-v51-ui.mjs` **64/64**、`verify.sh --ci --skip-build --with-ui` **16 环节全绿**（UI 22/22 页 27 张截图，`docs/evidence/v5.1/`，耗时 728s）。

## V5.2 质检深化与主数据基座（2026-12-31）

需求见 `docs/requirements/WMS-V5.2-质检深化与主数据基座-需求.md`，计划见 `docs/plans/WMS-V5.2-实现计划.md`，设计与验证记录见 `docs/design/WMS-V5.2-质检深化与主数据基座-设计.md`，效果图见 `docs/design/ui/WMS-V5.2-质检与主数据.html`。

- 新增迁移 `docs/sql/V5.2__qc_master_data.sql`：主库新增 13 张表——主数据 `wms_supplier` / `wms_customer` / `wms_carrier` / `wms_pack_unit` / `wms_team` / `wms_staff`，质检域 `wms_qc_sampling_rule` / `wms_qc_inspect_item` / `wms_qc_order` / `wms_qc_item` / `wms_qc_concession` / `wms_qc_exemption` / `wms_qc_exempt_log`；种子含菜单 500601~500603（`wms:v5:qc` / `wms:v5:md` 授 role 2/3/4）与内置审批流 `sys_flow_def` 500003（`flow_code=wms_qc_concession`，节点 `roleCode=warehouse_manager`）；幂等重跑 0 变更。
- 主数据基座（`/wms_master/v52/**`）：六类档案分页/保存/删除（必填、唯一、状态 0/1、包装单位换算率、承运商服务等级、人员所属班组存在性校验，被引用的供应商/客户/班组不可删）；库位温区分页/保存（写存量表 `wms_location.temp_zone`）与 `temp-check` 温区隔离校验（SKU 温区 vs 库位温区 vs 库位现存批次温区 → 兼容 / 不一致 / 混放）。
- 质检主线（`/wms_inventory/v52/**`，`V52QcService` 默认走主库、不加 `@Transactional`，冻结/解冻调 `@DS("inv")` 的 `InventoryCoreService`）：质检单 `CREATED → SAMPLING → JUDGED → CLOSED`，`CONCESSION` 只能由让步审批写入；建单按抽样规则（品类精确优先 → 默认规则；`sampleTable` 取 ≤ 送检量的最大阶梯 → 否则 `ceil(qty×ratio)` → clamp `[1,qty]`）算抽样量，并按 `lockedQty = min(qty_available, qty)` 冻结库存（流水 `LOCK`/`UNLOCK`、`ref_order_no=qcNo`、`qty_change=0`）；抽样录入（必检项必填、样品数校验、全部校验通过才落库）；判定 PASS 解冻 / FAIL 保留冻结且 `OUTGOING` 来源置 `outbound_block=1`（`outbound-release` 人工放行）；让步申请与审批走内置流程（角色不足业务码 403 且字段不变），通过时解冻并置 `judgement=CONCESSION`；免检规则 SKU 优先于供应商，命中直接 `JUDGED/PASS/sampleQty=0` 并写 `wms_qc_exempt_log`；报告、批次追溯（货主收窄后不返回该批次流水）与货主隔离（越权读 403、越权建单 40001）。
- 权限：`V52ApiPerms` 把质检族端点映射到 `wms:v5:qc`、主数据族映射到 `wms:v5:md`，未注册端点普通用户 HTTP 403（fail-closed）。
- 前端同仓 `wms-web/` 新增「质量管理」业务域 3 页：质检作业（`/v52/qc`，KPI + 质检单表 + 抽样/判定/让步/报告/追溯弹窗）、质检基础配置（`/v52/qc-config`，抽样规则/检验项目/免检规则三个页签）、主数据基座（`/v52/master`，六档案页签 + 库位温区页签与温区校验弹窗），API 与枚举唯一来源 `src/api/wms_v52.js`。
- 验证：`e2e-v52.mjs` **627/627**、`e2e-v52-ui.mjs` **118/118**、`ui-check-pages.mjs` **25/25 页 30 张截图**、`verify.sh --ci --skip-build --with-ui` **17 环节全绿**（耗时 897s，`docs/evidence/v5.2/`）。
- 实测修复：`judge()` 条件 UPDATE 漏写 `status='JUDGED'` 致重复判定成功（补 SET 目标状态并加「重复动作 40001」断言）；`wms_location.update_by` 为存量 `bigint` 用户 ID（改 `UserContext.getUserId()`）；`sample/judge/concessionApply` 的幂等重放判定挪到状态守卫之前、失败手工释放 `wms_request_log` 占位；`sample()` 先全量校验明细再落库；`trace()` 货主收窄后批次无单时不再返回流水；前端主数据页 `entities[tab].fields` 在无表单页签（库位温区）直接 render 崩溃，改计算属性 `formFields` 兜底。

## 更新记录

- 2026-12-31 V5.2 质检深化与主数据基座：
  - 主库新增 13 张表（六类主数据 + 质检七表）与种子（菜单 500601~500603、内置审批流 `wms_qc_concession`），`docs/sql/V5.2__qc_master_data.sql` 幂等重跑 0 变更（主库表数 67 → 80）；
  - 新增 `/wms_inventory/v52/**` 质检族与 `/wms_master/v52/**` 主数据族共 42 个端点，`V52ApiPerms` fail-closed；
  - 关键约定：建单按 `min(qty_available, qty)` 冻结并按单据 `locked_qty` 解冻（`lock/unlock` 同键同引用）、让步必须走审批流、免检留痕、出库拦截独立于判定结果；
  - 新增 `scripts/e2e-v52.mjs`（627 断言）、`scripts/e2e-v52-ui.mjs`（118 断言），`verify.sh` 与 `ui-check-pages.mjs` 接入 V5.2 环节（页面数 22 → 25，门禁 16 → 17 环节）；
  - 修复实测问题：`judge()` UPDATE 漏写目标状态、`wms_location.update_by` 类型（存量表 bigint）、幂等重放先于状态守卫、`sample()` 先校验后落库、`trace()` 防跨货主泄漏、前端 `master.vue` 切 tab 时 `entities[tab].fields` 未兜底导致整页 render 崩溃。
- 2026-12-30 V5.1 退货与逆向物流闭环：
  - 四张退货域表与种子数据、16 个 `/wms_inventory/v51/**` 端点、`V51ApiPerms` fail-closed 权限点；
  - 关键约定：质检不合格库存「上架即冻结」，报废处置必须「先精确解冻再扣减」（`qty_on_hand - qty_locked >= qty` 约束下不可直接扣），库存守恒按「库存行 `qty_on_hand` = 该库位 Σ `qty_change`」断言；
  - 新增 `scripts/e2e-v51.mjs`（183 断言）、`scripts/e2e-v51-ui.mjs`（64 断言），`verify.sh` 与 `ui-check-pages.mjs` 接入 V5.1 环节（页面数 19 → 22）；
  - 修复实测问题：UI 夹具 `cleanup()` 用 `=` 未覆盖 `-GOOD/-BAD` 后缀批次导致跨 run 残留（改 `LIKE '${BATCH}%'`，分页断言加条件过滤）、Element UI 固定列按钮不被 `row.querySelectorAll` 捕获（三页去 `fixed="right"`）、`mysql` 输出 CRLF 未 trim 致断言假失败。
- 2026-12-30 V4.1 仓间调拨与单据级货主隔离：
  - 三张调拨新表 + 13 张表 `owner_id` 补列回填，`OwnerScopeInterceptor` + `AuditMetaObjectHandler` 实现单据级货主隔离；
  - 新增 `scripts/e2e-v41.mjs`（222 断言）与 `scripts/e2e-v41-ui.mjs`（33 断言），`verify.sh` 与 `ui-check-pages.mjs` 接入 V4.1 环节；
  - 修复 e2e 夹具 `cleanup()` 误删提前签发的 `sys_session`（坑库 #31）、前端未解包 `Result.data` 导致表格恒空（V4.1 三页 + V4.0 三页）、差异责任方自由文本与后端枚举不匹配三处实测问题。
- 2026-12-29 前端并入同仓 `wms-web/`：
  - 独立仓库 `wms_warehouse-web`（main `960e3bf`，95 个跟踪文件 / 1.3MB）整体导出覆盖 `wms-web/`，取代原早期快照；前端不再单独建仓，一次 clone 即含前后端；
  - `scripts/cloud-up.sh`、`scripts/verify.sh` 的 `WEB_DIR` 默认优先取 `$ROOT/wms-web`（无则回退兄弟目录 `../wms_warehouse-web`，仍支持 `WEB_DIR` 显式覆盖）；verify 前端构建环节在 `node_modules` 缺失时自动 `npm ci`；
  - 本地开发可用目录联接复用依赖（`mklink /J wms-web\node_modules ..\wms_warehouse-web\node_modules`，已被 `wms-web/.gitignore` 忽略）；
  - README 同步：前端说明改为同仓路径，快速开始补 `cd wms-web && npm ci`。
- 2026-12-29 前端交互重塑（业务菜单 / 首页工作台 / 登录页，`wms_warehouse-web`）：
  - 菜单从「按版本号分组」（V3.2 运营闭环 / V3.3 集成与初始化 / V4.0 规模化与协同智能 + wms 系统 6 个技术域）改为按业务链路归组的 8 个业务域：运营总览(4) / 入库作业(5) / 出库作业(7) / 库存管理(7) / 盘点管理(3) / 基础资料(5) / 监控预警(2) / 系统集成(3)，共 36 个页面；路由 path 全部不变（收藏夹 / e2e / 外链不受影响）；分组配置唯一真源 `src/router/menu-groups.js`，侧栏与首页业务导航同源，未登记的新页面自动落「更多功能」兜底组；
  - 页面标题业务化（入库单主表→入库单、库存事务流水表→库存流水、库存表→库存查询等），面包屑改为「业务域 / 页面业务名」，组图标按业务域着色；
  - 首页重做为运营工作台：深色问候横幅（服务健康状态 + 入库/出库/PDA 快捷入口）、库存概览 6 指标（取自 V4.0 `GET /wms_inventory/v4/dashboard/owner`：在库/可用/已分配/冻结/30 天临期/90 天呆滞，失败静默降级 `--`，60 秒轮询）、30 天周转率/流水量/在途量、作业流程 5 步（月台预约→收货入库→上架入位→拣货复核→打包发货）、8 个业务域 36 页导航卡片；
  - 登录页改为分屏设计：左侧品牌与能力展示（等距货箱 SVG + 4 项能力），右侧表单（加大输入框 + 渐变主按钮 + 演示账号提示）；≤1080px 收敛为单卡并保留品牌标识；登录字段、验证码与 `/auth/login` 契约不变；
  - `src/utils/request.js` 增加 `config.silent`：调用方自行降级（首页概览/健康检查）时不弹全局错误提示；
  - 验证：生产构建通过；`ui-check-pages.mjs` 16/16 页 0 报错（0 console error / 0 HTTP≥400）；实机核对面包屑、菜单高亮与首页导航点击跳转。
- 2026-12-29 V4.0 规模化与协同智能：
  - 新增多货主强隔离：`sys_user_owner` + `OwnerScopeGuard` + 独立 `owner_operator` 角色；库存按「货主 × 仓库 × 库位 × SKU × 批次」独立；越权查询 403、越权写 `40001` 且库存不变；
  - 新增 outbox 本地消息表（幂等入队/退避重试/死信人工重放）、PDA 离线补传幂等、正反向全链路追溯与 SN 唯一约束、货主计费账单（冲红重出）、上架/补货建议与覆盖审计、开放 API 限流与调用日志、多维看板、质检冻结/审批、三源货主审计；
  - 新增迁移 `V4.0__multi_owner_scale.sql`（13 张新表 + 2 处非破坏补列 + 三货主/角色种子）；`reconcile.mjs` 升级为四维增量对账；
  - 修复 Java 文本块尾随空格导致 SQL 拼接缺分隔（4 处）、越权显式 `ownerId` 被静默收窄、`V40QcService` 跨库事务使 `@DS("inv")` 失效、限流守卫抢在验签器前返回 401 破坏 V3.3 契约、账单冲红状态约束等问题；
  - e2e 新增独立 `scripts/e2e-v40.mjs` 1781 条断言（e2e-cloud 1482 + e2e-v40 1781 共 3263/3263），`verify.sh --ci` 14 环节全绿，UI 走查 16/16 页；500 并发成功 100 / 拒绝 400。

- 2026-12-29 V3.3 集成与初始化：
  - 新增开放接口（应用凭证 + HMAC 签名、外部单号映射、幂等下单/取消/查询）、状态回传 PULL/PUSH（唯一键挡重、退避重试、人工重投）、打印机档案与服务端模板渲染、Excel 导入向导（preview 试运行 + MD5 幂等提交 + 行级结果）、库位利用率补齐（`noCapacityCount`/`zoneSummary`）；
  - 新增迁移 `V3.3__integration_import.sql`（7 张新表）、网关路由与权限点同步注册；前端新增 `/v33` 3 页（开放接口/导入向导/打印机与任务）；
  - 修复库区级 `idleCount` 漏算 `NO_CAPACITY` 导致 `used + idle ≠ locationCount` 的口径缺陷，并修正 3 处 e2e 断言口径；
  - e2e 新增 667 条断言（共 1481/1481），`verify.sh --ci` 13 环节全绿，UI 走查 13/13 页。

- 2026-12-27 V3.2 现场节点与运营闭环：
  - 新增月台/预约、打包/称重/贴标、集货/装车、订单池、任务调度、异常单、库存调整单、预警中心、站内通知、盘点计划、7 张报表+统一 CSV 导出、5+2 个看板端点；
  - 新增迁移 `V3.2__site_exception_alert.sql` + `V3.2.1__shipping_label_templates.sql`，网关路由与权限点同步注册；
  - 前端新增 `/v32` 9 个页面、头部通知铃铛未读、`/pda` 盲盘页签；`wms_v32.js` 统一 API 封装与 CSV 下载；
  - 修复审批流水缺 id、旧表 `update_by` 写用户名、看板 SQL 占位符/列名、调整单幂等顺序、盘点盈亏统计口径、`el-progress` 百分比类型等 9 个缺陷（见设计文档 S8 缺陷表）；
  - e2e 新增 V3.2 段 390 条断言（共 814/814），`verify.sh --ci` 13 环节全绿，UI 走查 10/10。

- 2026-12-26 V3.1 条码与 PDA 在线作业：
  - 新增 `wms-pda`（8146）与 V3.1 4 张表迁移、网关路由与 `/pda/**` 权限注册；前端 `/pda` 移动端 PWA 页面；
  - 条码规则（MOD10/MOD37）、标签模板、扫码四重防错、任务池抢单/指派/释放、收货/上架/拣货/复核/发运；
  - 修复 `sys_user.status` 不存在的 500、幂等回放被防错误拦、e2e reset 对 PDA 自增库存与发货单的残留清理；
  - e2e 新增 165 条断言（共 424/424），`verify.sh --ci` 13 环节全绿。
- 2026-12-26 V2.0 生产可用：
  - 事务消息改造入库上架 / 出库拣货 / 波次拣货任务确认（`inventorySync` 增量字段），库存域独立库 `wms_inventory`；
  - 迁移版本化（`V2.0__wms_inventory_split` + 数据搬迁 + 清旧表）、`schema_version`、双库备份与演练；
  - 网关统一鉴权 + `X-Trace-Id` 透传，服务间 HMAC 签名 + nonce 防重放，权限映射缺失 GET 不再放行；
  - `/actuator/wms-health`、`/internal/monitor/metrics`，`verify.sh --ci` 与 `ci/verify-pipeline.yml`；
  - e2e 新增 V2.0 段 54 条断言（共 259/259），一套脚本覆盖 V1.0~V2.0。
- 2026-11-08 V1.1 可信闭环（全栈流水线 S0~S9，用户确认「先不提交」）：
  - 前后端双层字段只读 + 库存/盘点页操作收敛 + 明细按单查询端点
  - 并发验收（100/150 并发，e2e 134/134）、增量对账与幂等冲销、一键建库、安全默认值、门禁化
  - 实机证据：`docs/evidence/v1.1/` 4 张截图；`verify.sh --with-ui --negative-test` 9 环节全绿
- 2026-11-07 V1.0 端到端验证 + 前端接入：
  - 新增 `scripts/cloud-up.sh` / `cloud-down.sh` / `e2e-cloud.mjs`，e2e 连跑两次 118/118 通过，
    覆盖三条闭环、FEFO、幂等回放、流水恒等式与网关/内部接口边界；
  - 修复 `Map<String,Object>` 返回值里的雪花 ID：`LongIdJacksonConfig` 的
    `BeanSerializerModifier` 只作用于 POJO 属性，Map value 里的 `Long` 仍以 JSON number 下发，
    前端 JS 会静默丢精度（盘点单创建后拿 id 查不到明细）。业务结果里的 ID 一律显式
    `String.valueOf(...)`，e2e 里加了 `typeof === 'string'` 防回归断言；
  - 前端 4 个页面接入 10 个业务端点（代码在 `wms_warehouse-web`，本仓库只记录对照）。
- 2026-11-07 V1.0 业务闭环迁移：单体 `wms_warehouse-server` 里新写的收货/上架/分配/拣货/发运/盘点代码
  按归属拆入 cloud——
  - `wms-common`：BizCode、DocStateMachine、QtyUtils、WmsRequestLog + 幂等服务、内部调用 DTO（`common.api`）
  - `wms-inventory`：InventoryCoreService（库存唯一写入口）、InventoryAllocationService（FEFO 分配/拣货）、
    盘点闭环、`InternalInventoryController`
  - `wms-inbound`：入库闭环 + `InventoryClient`/`MasterClient`
  - `wms-outbound`：出库闭环 + `InventoryClient`（分配/拣货/释放整单占用）
  - `wms-master`：`InternalMasterController`（库位/SKU/库区库位查询）
  - 各服务 `@MapperScan` 增加 `com.wms_warehouse.common.idempotent`
- 2026-11-05 V8.0 拆分完成：单体零跨域引用（controller/service 均单域依赖），
  按域整体搬迁 + OpeLog/OpeLogMapper 下沉 wms-common + MapperScan 加扫 common.log 包。

## 文档导航

| 目录 | 内容 |
|---|---|
| `docs/WMS-版本路线图.md` | 版本路线图与优先级取舍 |
| `docs/requirements/` | V1.1 / V1.2 / V2.0 / V3.1 / V3.2 / V3.3 / V4.0 / V4.1 / V5.1 / V5.2 需求（含边界与非目标） |
| `docs/plans/` | 各版本实现计划与落地步骤 |
| `docs/design/` | 设计文档（状态机、一致性、缺陷表） |
| `docs/design/ui/` | V1.1 与 V3.1 / V3.2 / V4.1 / V5.1 / V5.2 交互效果图（可直接浏览器打开） |
| `docs/sql/` | `V2.0__wms_inventory_split.sql`、`V3.1__pda_barcode_taskpool.sql`、`V3.2__site_exception_alert.sql`、`V3.2.1__shipping_label_templates.sql`、`V3.3__integration_import.sql`、`V4.0__multi_owner_scale.sql`、`V4.1__inter_warehouse_transfer_owner_isolation.sql`、`V5.1__reverse_logistics.sql`、`V5.2__qc_master_data.sql` |
| `docs/evidence/` | 每个版本的实机截图证据 |
| `scripts/` | 建库/迁移/备份/恢复/演练/启动/停止/e2e/对账/UI 走查/门禁 |
| `ci/verify-pipeline.yml` | CI 流水线定义（无 git remote 的环境可直接作为 Jenkins/GitLab 模板） |

## 技术栈

| 层 | 选型 |
|---|---|
| 语言/运行时 | Java 21 |
| 框架 | Spring Boot 3.2.5、Spring Cloud 2023.0.3、Spring Cloud Alibaba 2023.0.1.3（Nacos） |
| 网关/调用 | Spring Cloud Gateway、OpenFeign（含 HMAC 签名拦截器） |
| 消息 | RocketMQ 5.3.1（事务消息、死信、幂等消费） |
| 持久层 | MyBatis-Plus、MySQL 8（`wms_warehouse` 主库 + `wms_inventory` 库存库，双数据源 `@DS`） |
| 前端 | Vue 2.7.16、Element UI 2.15、axios |
| 验证 | 自研 e2e（Node）+ 无头浏览器 UI 走查 + 对账脚本 + `verify.sh --ci` |


## 排错速查

| 现象 | 检查 |
|---|---|
| 全部列表空 + 「无法连接后端网关（8100）」 | `netstat -ano \| grep -E ':8100\|:9040'`，没监听就跑 `bash scripts/cloud-up.sh --with-web` |
| 登录后跳回登录页 / 401 | `sys_session` token 过期，重新登录 `admin / admin123` |
| 首页状态胶囊显示「服务连接异常」或库存指标为 `--` | 首页 `checkHealth/loadOverview` 静默请求 `/dev-api/health` 与 `/dev-api/api/demo/wms_inventory/v4/dashboard/owner`（失败不弹提示）；网关需有 `/health` 路由（已配）、wms-system 需有 `HealthController`（已加）、wms-inventory 需在线；直连 8141/health 与经 8100/health 各打一次对照 |
| 单个页面 404 | 前端 api 的 `/api/demo` 前缀由 `vue.config.js` 的 `pathRewrite` 剥掉，网关按 `/wms_xxx/**` 路由；对照 `wms-gateway/application.yml` |
| 带字典的页面弹「请求失败」但 HTTP 200 | 看响应体是否裸数组 `[...]`（无 `code`）：只读接口必须 `Result.ok(...)`，且 `sys_dict_data` 存在 |
| HTTP 200 但 `code:500` | 看后端日志 `Caused by`；生成器分页是 **POST** `/page`，用 GET 探测会撞 `GET /{id}` 报假 500 |
| 网关 503 但直连服务正常 | Nacos 注册 IP/端口不对，确认启动参数带 `--spring.cloud.nacos.discovery.ip=127.0.0.1` |
| `Could not resolve placeholder` | `DB_PASSWORD` / `app.internal.token` 无默认值，须由 `cloud-up.sh` 或环境变量注入（公开仓库不存明文口令） |

## 贡献与反馈

- 提交前请跑 `bash scripts/verify.sh --ci --skip-build --with-ui`，保证门禁全绿；
- Issue / PR 模板见 `.github/`，贡献约定见 [CONTRIBUTING.md](.github/CONTRIBUTING.md)；
- 发现的坑欢迎补充到 `docs/`，这个项目的每个"取舍"都有对应的记录。

## 许可证

[Apache License 2.0](./LICENSE)

---

**如果这个项目帮你少踩一个坑，点个 ⭐ Star 是最好的鼓励**，也方便你下次找到它。

<!-- TRAFFIC-BOOST:START -->

## 相关项目与全仓导航

| 分组 | 仓库 |
|---|---|
| 代码生成与 AI 工程 | [majiang-codegen](https://github.com/hustxia/majiang-codegen) · [majiang-codegen-mcp](https://github.com/hustxia/majiang-codegen-mcp) · [codegen-from-scratch](https://github.com/hustxia/codegen-from-scratch) · [agent_skill_hub](https://github.com/hustxia/agent_skill_hub) · [agent_fleet_console](https://github.com/hustxia/agent_fleet_console) |
| 企业业务系统 | [erp_system](https://github.com/hustxia/erp_system) · [supplier_procurement](https://github.com/hustxia/supplier_procurement) · [wms_warehouse-cloud](https://github.com/hustxia/wms_warehouse-cloud) · [property_management](https://github.com/hustxia/property_management) · [village_affairs](https://github.com/hustxia/village_affairs) · [hotel](https://github.com/hustxia/hotel) · [flow_orchestrator](https://github.com/hustxia/flow_orchestrator) · [Joy-Collection-Mall](https://github.com/hustxia/Joy-Collection-Mall) |
| 开源中文书 | [Java-backend](https://github.com/hustxia/Java-backend) · [Anti-fraud-Guide](https://github.com/hustxia/Anti-fraud-Guide) · [love-studies](https://github.com/hustxia/love-studies) · [life-stop-loss-handbook](https://github.com/hustxia/life-stop-loss-handbook) |

> 全部开源项目导航见作者主页：<https://github.com/hustxia> · 参与贡献见 [CONTRIBUTING](.github/CONTRIBUTING.md)
<!-- TRAFFIC-BOOST:END -->
