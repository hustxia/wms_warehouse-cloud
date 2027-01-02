# wms_warehouse-cloud · 开源 WMS 仓储管理系统

**Spring Boot 3 + Spring Cloud + Nacos + RocketMQ + Vue 微服务版 · 库存可自证正确**

[中文](README.md) | [English](README.en.md)

> 关键词：WMS 仓储管理系统 · 库存管理 · 多货主强隔离 · FEFO 效期分配 · 批次与序列号追溯 · 收货上架 · 波次拣货 · 盘点差异审核 · Java 21 · Spring Boot 3 · Spring Cloud Alibaba · Nacos · RocketMQ 事务消息 · MyBatis-Plus · Vue · 微服务

📌 [解决什么问题](#这是什么--解决什么问题) · [核心闭环](#核心闭环与不变量) · [功能模块](#功能模块) · [核心能力](#核心能力) · [界面速览](#界面速览) · [快速开始](#快速开始) · [架构速览](#架构速览) · [质量门禁](#质量门禁) · [文档](#文档) · [适合谁](#适合谁与不适合谁) · [贡献](#贡献与反馈) · [作者与捐赠](#作者与联系) · [许可证](#许可证)

![Java](https://img.shields.io/badge/Java-21-orange.svg) ![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.2.5-green.svg) ![Spring Cloud](https://img.shields.io/badge/Spring%20Cloud-2023.0.3-6db33f.svg) ![Nacos](https://img.shields.io/badge/Nacos-注册中心%2B配置-1f7fd6.svg) ![RocketMQ](https://img.shields.io/badge/RocketMQ-5.3.1%20事务消息-d77310.svg) ![MySQL](https://img.shields.io/badge/MySQL-8.0-4479a1.svg) ![e2e](https://img.shields.io/badge/e2e-8033%2F8033%20passing-brightgreen.svg) ![Gate](https://img.shields.io/badge/Gate-29%2F29%20VERIFY%20PASS-brightgreen.svg) ![UI](https://img.shields.io/badge/UI-65%2F65%20pages-brightgreen.svg) ![License](https://img.shields.io/badge/License-Apache%202.0-blue.svg)

---

> **面向需要生产级库存一致性的 Java 微服务团队。**
>
> 不是 CRUD 演示：库存唯一写入口、FEFO 批次分配、RocketMQ 事务消息、HMAC 服务间签名、多货主 SQL 级隔离、PDA 扫码防错、逆向物流与质检闭环、增值加工与寄售隔离，以及可配置的策略引擎与对外适配——全部由 **8033 条端到端断言 + 29 环节质量门禁**守着，改坏即红，而不是"看起来能跑"。

**为什么值得 Star**：① 库存只有一个写入口，任何数量变化都能用流水恒等式与对账脚本自证；② 一键启动整套 8 服务 + 双库 + 83 个功能页，全中文设计与验证文档；③ 每个版本都有可复现的 e2e 与实机截图，不是"截图工程"。

## 这是什么 / 解决什么问题

由单体 `wms_warehouse-server` 按业务域拆分而来：**8 个 Spring Cloud 微服务（含网关）、162 张主库表 + 16 张库存独立库表、版本化 SQL 迁移、83 个 Vue 功能页**，按 **10 大业务域**组织侧栏导航，覆盖预约到货、收货上架、分配拣货发运、盘点调拨、退货逆向、质检主数据、增值加工、越库直通与寄售 VMI。

| 你可能踩过的坑 | 这个项目怎么处理 |
|---|---|
| 多个服务各写库存，账实不符查不出来 | 库存**只有一个写入口** `InventoryCoreService`，每次变更必落 `wms_inventory_txn`；`reconcile.mjs` 可按业务键双向核对并冲销 |
| Feign 调库存成功、本地事务回滚，多出一笔库存 | 入库上架 / 出库拣货改 **RocketMQ 事务消息**（半消息→本地事务→投递），死信可幂等重放，outbox 兜底 |
| 服务间接口裸奔，网关挡住就以为安全 | `/internal/**` 走 **HMAC-SHA256 签名 + nonce 防重放**，`PermissionChecker` 与各版本 `ApiPerms` 映射缺失读写都拒绝（fail-closed） |
| 单据状态能跳步、按钮能绕过、重复提交写两笔 | 状态机 + 前后端双层只读 + `requestId` 幂等先于业务校验，越级流转与重复提交直接 `40001` |
| 19 位雪花 ID 转 Number 丢精度、下拉回显裸数字 | `LongIdJacksonConfig` 保护 Bean 属性，Map 返回值显式 `String.valueOf(id)`，ID 全程字符串 |
| 测试靠手点，回归靠运气 | 一套 e2e + UI 实机走查 + 对账 + 备份演练 + 负向验证 + `verify.sh --ci`：改坏任何关键链路，门禁非零退出 |

## 核心闭环与不变量

一票货从进仓到出仓，数据只沿一条主线流动，每一步都受可验证的硬约束保护：

```mermaid
flowchart LR
  A[月台预约] --> B[收货 / 批次登记] --> C[上架入位] --> D[(库存 + 流水)]
  D --> E[FEFO / FIFO 分配] --> F[波次拣货] --> G[打包发运]
  D --> H[盘点 / 调拨 / 增值加工] --> D
  G --> I[退货逆向 / 质检分流] --> D
```

| 硬不变量 | 落地位置 | 怎么自证 |
|---|---|---|
| **库存唯一写入口**：任何数量变动只经 `InventoryCoreService`，每次必落 `wms_inventory_txn` | `wms-inventory` | 每条流水 `qty_after - qty_before = qty_change`；`node scripts/reconcile.mjs` 双向核对业务键与流水合计 |
| **幂等先于业务校验**：写端点先判 `requestId` 回放，再做状态/剩余量校验 | `WmsIdempotentServiceImpl` 与 V5.5/V6.0 独立封装 | 重复提交、回传重投、离线补传均回放同一结果，不写第二笔库存 |
| **最终一致可补偿**：不用 XA，半消息→本地事务→投递，死信可幂等重放 | RocketMQ 事务消息 + `V40OutboxService` | `bash scripts/backup-drill.sh` 破坏→检出→恢复 0 差异；100/150 与 500 并发防超卖 |
| **权限 fail-closed + 货主 SQL 级隔离**：映射缺失读写都拒绝；五维库存键 + `OwnerScopeInterceptor` | `PermissionChecker` / `V51~V60ApiPerms` | 越权读 403、写 `40001`；`/internal/**` HMAC-SHA256 + nonce 防重放 |
| **雪花 ID 全程字符串**：Bean 与 Map 响应都不下发 JSON number | `LongIdJacksonConfig` + Map 显式 `String.valueOf(id)` | 编辑弹窗名称回显、主从同事务保存、PDA 任务池无精度丢失 |

## 功能模块

按仓储业务链路排列为 **10 大业务域 / 83 个功能页**（分组真源 `wms-web/src/router/menu-groups.js`，路由 path 不变；逐页清单见 [WMS-功能清单-业务域版.md](docs/requirements/WMS-功能清单-业务域版.md)）：

| 业务域 | 主要功能 |
| --- | --- |
| 运营总览 | 运营看板、多货主看板、经营指标、运营报表、报表订阅、账单与追溯、单据级追溯 |
| 基础资料 | 仓库、库区、库位、货主、商品 SKU、主数据基座、主数据导入、组织主数据、包装换算、序列号规则 |
| 入库作业 | 月台与预约、入库单、收货记录、上架任务、收货容差 / 收货差异 / 上架覆盖 / 收货上架看板 |
| 库存与库内作业 | 库存查询、库存流水、库存锁定、分配明细、移库单、库内作业、异常与调整单、库存健康度 / 补货建议 / 健康看板 |
| 出库与发运 | 出库单、订单池调度、波次管理、拣货任务、打包与装车、发货单、承诺时效 / 短拣补拣 / 履约看板 |
| 盘点与调拨 | 盘点计划、盘点单、盘点明细、仓间调拨单、在途库存、调拨差异、盘点差异审核、差异原因码配置 |
| 质检与增值服务 | 质检作业、质检基础配置、审批与审核、建议·质检·补偿、增值与组合加工、越库与直通、寄售与 VMI |
| 逆向物流 | 退货预约、退货收货与质检、逆向处置与追溯、退货出库 |
| 集成与设备 | 开放接口与回传、打印机与任务、对外集成适配、通知通道、设备档案与利用率、模拟硬件作业、行业扩展、开放治理 |
| 规则与运维 | 策略配置、决策留痕、阶梯计费、对账任务、差异工单、冲销复核、预警与通知、任务看板调度、链路与慢SQL、死信与处置、告警与看板、审计与配置 |

## 核心能力

### 生产级核心底座（V1.0 ~ V5.4，主线门禁全覆盖）

| 能力 | 一句话价值 | 细节 |
|---|---|---|
| **库存唯一写入口 + FEFO** | 六个方法独占库存写入，按效期正序切片，先到期先出；V6.0 起可按策略切 FIFO/FEFO | [ARCHITECTURE.md](docs/ARCHITECTURE.md) |
| **事务消息与可增量对账** | 不用 XA，也能保证单据与库存最终一致，且能查出并冲销差异 | [DESIGN.md](docs/DESIGN.md) |
| **PDA 扫码四重防错** | SKU / 库位 / 批次 / 数量任一不符零写入，离线补传幂等；条码校验位 36 进制取模 | [CHANGELOG.md](docs/CHANGELOG.md) |
| **多货主强隔离与单据级权限** | 五维库存键 + MyBatis `OwnerScopeInterceptor` SQL 级隔离，越权 403/40001 | [DESIGN.md](docs/DESIGN.md) |
| **逆向物流与质检闭环** | 退货预约→收货→质检分流→报废/换货；质检建单冻结、抽样有依据、让步走审批 | [CHANGELOG.md](docs/CHANGELOG.md) |
| **审批挂载与库内作业补缺** | 出库可选审核节点、调拨申请审批即挂载调拨单、补货/下架/整理/货主调拨/拣货合并、仓库数据权限、字段级审计与差错率 | [CHANGELOG.md](docs/CHANGELOG.md) |
| **增值加工与寄售隔离** | 增值工单完工门禁、组套拆套一减一增、越库虚拟通道与直通集货位、寄售 `owner_type` SQL 层隔离、生产与 MES 双幂等 | [CHANGELOG.md](docs/CHANGELOG.md) |
| **统一打印与名称回填** | 所有单据 A4 统一打印（离屏 iframe `srcdoc`）；外键在页面与详情页显示业务名称而非裸 ID | [CHANGELOG.md](docs/CHANGELOG.md) |

### 场景扩展与可配置（V5.5 ~ V8.2）

| 版本 | 能力 | 交付口径与实测 |
|---|---|---|
| **V5.5 对外集成与通知通道** | ERP/OMS/TMS/SRM/电商/门店/SOAP 七族独立适配层、三层幂等、状态回传 PULL/ACK/重投、邮件短信模拟通道、退供与退客户出库 | 示范口径（无真实对接方/邮件短信网关）；309/309 接口 + 49/49 UI 断言 |
| **V5.6 行业扩展与硬件** | 设备档案与模拟工时、语音/PTL/RFID/称重/播种模拟作业、冷链温控与超标告警、危化禁忌矩阵、2D 库位图与报表目录 | 模拟口径（未接真实硬件/行业资质）；独立验收 176/176 接口 + 63/63 UI，不进主线门禁 |
| **V6.0 规则引擎与策略可配置** | 6 张策略表列转行零 DDL、12 条策略可配置、FIFO/FEFO 双策略同脚本切换、决策留痕只追加、阶梯计费累进与满量单价 | 主线门禁覆盖；328/328 接口 + 43/43 UI 断言 |
| **V6.1 一致性对账与差异工单闭环** | 四维恒等式扫描、干净基线快照、五态工单状态机、双人复核与库存核心唯一冲销入口、只追加复核轨迹与清理复核闭环 | 主线门禁覆盖；357/357 接口 + 84/84 UI 断言；不新增库存写入口 |
| **V6.2 可观测性与运维韧性** | 链路跨度树与慢 SQL TopN 阈值告警、死信幂等重放、告警状态机与静默窗口、健康分与只追加处置工单、只读 CSV | 主线门禁覆盖；442/442 接口 + 74/74 UI 断言；全程零库存数量写入 |
| **V7.0 经营分析与开放平台治理** | 7 项统一指标字典（单一库存口径）、快照幂等重算与多维看板、报表订阅、开放 API 密钥轮换与宽限期、限流策略热更新零 DDL、SLA 与健康分 | 主线门禁覆盖；400/400 接口 + 69/69 UI 断言；只读库存口径 |
| **V7.1 入库补强 · 出库履约 · 库存健康度** | 收货容差规则与最严格优先校验、差异闭环与上架覆盖留痕；承诺时效与超时日志、短拣补拣状态机与缺货关闭；健康度评分/日快照、补货建议闭环与只读 CSV | 主线门禁覆盖；424/424 接口（162+144+118）+ 53/53 UI 断言；11 张新表、10 个页面，全程零库存数量写入 |
| **V8.0 维度收口** | 单层多组织与按 org fail-closed、SKU 专属→SKU 0 通用→包装单位三档换算、SN 规则与生成/分配/校验 | 主线门禁覆盖；201/201 接口断言；3 张新表、3 个页面；`/internal/org/scope` HMAC 签名，零库存数量写入 |
| **V8.1 单据级追溯** | 入库 5 节点 / 出库 6 节点只读聚合、时间窗与上限、空集语义、流水分页 `refOrderNo`/`txnType` 精确过滤 | 主线门禁覆盖；103/103 接口断言；零 DDL、1 个页面；`readOnly=true`、零库存写入 |
| **V8.2 盘点差异审核闭环** | 原因码字典、差异快照、提交/通过/驳回状态机与内置审批流、40821 未审拦截、解冻后经 `InventoryCoreService` 生成调整单、报表 `dimension=REASON` | 主线门禁覆盖；127/127 接口 + 64/64 V8 UI 断言；3 张新表、2 个页面；审核只改状态，调账才动库存 |

> 一条命令跑完全部门禁：`bash scripts/verify.sh --ci` → 建库 → 编译 → e2e → 对账 → 前端构建 → UI 走查 → 备份演练 → 负向验证。详见 [VERIFICATION.md](docs/VERIFICATION.md)。

## 界面速览

<img src="docs/evidence/ui/首页工作台.png" width="85%" alt="首页工作台：实时库存概览与作业流程导航">

> 首页工作台：库存概览 6 指标、30 天周转/流水/在途、五步作业流程与 10 大业务域导航。

<details>
<summary>更多实机截图（运营看板、入库单、质检作业、退货逆向、对外集成、规则引擎、对账冲销、开放治理、收货容差、履约与健康看板等）</summary>

| 场景 | 截图 |
|---|---|
| 登录页（品牌分屏 + 演示账号提示） | ![登录页](docs/evidence/ui/登录页.png) |
| V3.2 运营看板（60s 轮询） | ![运营看板](docs/evidence/v3.2/运营看板.png) |
| 入库单（收货 → 上架闭环） | ![入库单](docs/evidence/v1.1/入库单.png) |
| 库存中心（恒等式 + 效期） | ![库存](docs/evidence/v1.1/库存.png) |
| V5.1 退货收货与质检 | ![退货收货与质检](docs/evidence/v5.1/退货收货与质检.png) |
| V5.2 质检作业（冻结 / 抽样 / 判定 / 报告） | ![质检作业](docs/evidence/v5.2/质检作业.png) |
| V5.3 审批与审核（出库审核 + 调拨申请挂载调拨单） | ![审批与审核](docs/evidence/v5.3/审批与审核.png) |
| V5.3 审计与配置（波次模板 / 升级规则 / 授权 / 审计 / 差错率） | ![审计与配置](docs/evidence/v5.3/审计与配置.png) |
| V5.4 增值与组合加工（工单 / 收费 / 生产 MES） | ![增值与组合加工](docs/evidence/v5.4/增值与组合加工.png) |
| V5.4 越库与直通（虚拟通道 / 集货位） | ![越库与直通](docs/evidence/v5.4/越库与直通.png) |
| V5.4 寄售与 VMI（所有权隔离 / 独立台账） | ![寄售与VMI](docs/evidence/v5.4/寄售与VMI.png) |
| V5.5 对外集成适配（七族适配 / 回传重投） | ![对外集成适配](docs/evidence/v5.5/对外集成适配.png) |
| V5.5 通知通道（邮件短信模拟 / 三通道下发） | ![通知通道](docs/evidence/v5.5/通知通道.png) |
| V5.6 设备档案与利用率（模拟采集） | ![设备档案与利用率](docs/evidence/v5.6/设备档案与利用率.png) |
| V5.6 模拟硬件作业（语音 / PTL / RFID / 称重） | ![模拟硬件作业](docs/evidence/v5.6/模拟硬件作业.png) |
| V5.6 行业扩展（2D 库位 / 冷链 / 危化 / 归档） | ![行业扩展](docs/evidence/v5.6/行业扩展.png) |
| V6.0 策略配置（FIFO/FEFO 列转行零 DDL） | ![策略配置](docs/evidence/v6.0/策略配置.png) |
| V6.0 决策留痕（只追加日志） | ![决策留痕](docs/evidence/v6.0/决策留痕.png) |
| V6.0 阶梯计费（区间累进 / 金额试算） | ![阶梯计费](docs/evidence/v6.0/阶梯计费.png) |
| V6.1 对账任务（四维恒等式扫描） | ![对账任务](docs/evidence/v6.1/对账任务.png) |
| V6.1 冲销复核（双人复核 / 只追加审计） | ![冲销复核](docs/evidence/v6.1/冲销复核.png) |
| V6.2 链路与慢 SQL（只读追踪） | ![链路与慢SQL](docs/evidence/v6.2/链路与慢SQL.png) |
| V6.2 告警与看板（状态机 / 静默窗口） | ![告警与看板](docs/evidence/v6.2/告警与看板.png) |
| V7.0 经营指标（统一指标字典） | ![经营指标](docs/evidence/v7.0/经营指标.png) |
| V7.0 开放治理（密钥轮换 / 限流 SLA） | ![开放治理](docs/evidence/v7.0/开放治理.png) |
| 收货容差（最严格优先 / 只追加决策日志） | ![收货容差](docs/evidence/v7.1/收货容差.png) |
| 短拣补拣（状态机 / 缺货关闭） | ![短拣补拣](docs/evidence/v7.1/短拣补拣.png) |
| 健康看板（等级分布 / 只读 CSV） | ![健康看板](docs/evidence/v7.1/健康看板.png) |
| 组织主数据（多组织收口 / 单据归属） | ![组织主数据](docs/evidence/v8.0/组织主数据.png) |
| 单据级追溯（入库 5 / 出库 6 节点只读聚合） | ![单据级追溯](docs/evidence/v8.1/单据级追溯.png) |
| 盘点差异审核（原因码→审批→调整单） | ![盘点差异审核](docs/evidence/v8.2/盘点差异审核.png) |

> 全部实机截图见 `docs/evidence/`（`v1.1` / `v1.2` / `v3.1` / `v3.2` / `v3.3` / `v4.0` / `v4.1` / `v5.1` / `v5.2` / `v5.3` / `v5.4` / `v5.5` / `v5.6` / `v6.0` / `v6.1` / `v6.2` / `v7.0` / `v7.1` / `v8.0` / `v8.1` / `v8.2` / `ui`，累计 74 张，其中 `v8.0` 3 张、`v8.1` 1 张、`v8.2` 2 张；65 页 UI 走查产出 70 张）；交互效果图见 `docs/design/ui/*.html`。

</details>

## 快速开始

> ⏱️ 前置：**JDK 21 · Maven 3.9+ · MySQL 8 · Node 18+**  
> Nacos 与 RocketMQ 由脚本自动拉起，无需手动安装；`MQ_ENABLED=false` 可整套回落 Feign。

```bash
git clone https://github.com/hustxia/wms_warehouse-cloud.git
cd wms_warehouse-cloud
bash scripts/db-init.sh
mvn package -DskipTests
(cd wms-web && npm ci)
bash scripts/cloud-up.sh --with-web          # http://127.0.0.1:9040
```

**预期结果**：Nacos `8848`、网关 `8100`、6 个业务服务 `8141~8146`、前端 `9040` 端口监听；浏览器打开 <http://127.0.0.1:9040>，使用 `admin / admin123` 登录，应看到首页工作台与库存概览指标。

```bash
bash scripts/cloud-down.sh --with-web                          # 停服务 + 前端
bash scripts/cloud-down.sh --with-nacos --with-mq --with-web   # 全停
```

> ⚠️ 启动前先知道三个坑：
> 1. `cloud-up.sh --with-web` 请在**自己的终端前台运行**，勿交给会话后台任务托管（会话结束进程被回收，页面会突然"请求失败"）；
> 2. **多网卡机器**必须加 `--spring.cloud.nacos.discovery.ip=127.0.0.1`，否则网关按虚拟网卡地址转发必然 503；
> 3. 数据库口令与内部签名密钥无默认值，由 `cloud-up.sh` 注入本地开发值，生产部署请用环境变量覆盖。

想确认"是不是好的"，再跑一次门禁：

```bash
bash scripts/verify.sh --ci --skip-build --with-ui   # 29 环节，当前 8033/8033 断言全绿（65/65 页面，70 张截图）
```

## 架构速览

```mermaid
flowchart TB
  WEB[wms-web · Vue 2.7 · 9040<br/>PC 后台 + /pda 移动端] --> GW[wms-gateway · 8100<br/>统一鉴权 / TraceId]
  subgraph SRV["Spring Cloud 微服务（Nacos 注册发现）"]
    SYS[wms-system 8141<br/>鉴权/字典/审批流/通知]
    MST[wms-master 8142<br/>仓库/库位/SKU/主数据]
    INB[wms-inbound 8143<br/>收货→上架 / 月台预约]
    OUT[wms-outbound 8144<br/>分配→拣货→发运]
    INV[wms-inventory 8145<br/>库存唯一入口 / FEFO / 质检 / 逆向]
    PDA[wms-pda 8146<br/>条码 / 任务池 / PDA 作业]
  end
  GW --> SYS & MST & INB & OUT & INV & PDA
  INB & OUT & PDA -- "Feign /internal/**（HMAC 签名）" --> INV
  INB & OUT -. "事务消息" .-> MQ[(RocketMQ 5.3.1)]
  MQ -. "幂等消费" .-> INV
  SRV --> DB[(MySQL 8 · wms_warehouse<br/>业务主库 162 表（V8.2 口径）)]
  INV --> INVDB[(MySQL 8 · wms_inventory<br/>库存域独立库 16 表)]
```

## 质量门禁

| 项目 | 当前实测 |
|---|---|
| 全量门禁 | `bash scripts/verify.sh --ci --skip-build --with-ui` → **VERIFY PASS**，29 环节全绿 |
| 接口 e2e 断言 | **8033/8033**（V5.5 基线 5651 + V6.0 328 + V6.1 357 + V6.2 442 + V7.0 400 + V7.1 424 + V8.0 201 + V8.1 103 + V8.2 127） |
| UI 实机走查 | **65/65 页面、70 张截图、console 零 error**；下拉/主从弹窗 **34/34** |
| 版本页面交互 | V4.1 33/33 · V5.1 64/64 · V5.2 118/118 · V5.3 129/129 · V5.4 86/86 · V5.5 49/49 · V6.0 43/43 · V6.1 84/84 · V6.2 74/74 · V7.0 69/69 · V7.1 53/53 · V8.0/8.1/8.2 64/64 |
| V5.6 独立验收 | 接口 **176/176** + UI **63/63**（模拟口径，不进主线） |
| 备份 / 负向验证 | 备份→破坏被发现→恢复 **0 差异**；故意改错断言门禁确实变红 |

## 文档

**推荐阅读路径**：[README.md](README.md)（核心与上手）→ [ARCHITECTURE.md](docs/ARCHITECTURE.md)（模块与拓扑）→ [DESIGN.md](docs/DESIGN.md)（一致性、幂等、状态机）→ [VERIFICATION.md](docs/VERIFICATION.md)（验证口径）→ [CHANGELOG.md](docs/CHANGELOG.md)（版本取舍与修复）。

| 文档 | 内容 |
|---|---|
| [CHANGELOG.md](docs/CHANGELOG.md) | V1.0 → V8.2 版本演进、实现细节、实测修复与更新记录 |
| [ARCHITECTURE.md](docs/ARCHITECTURE.md) | 模块职责、服务拓扑、鉴权与统一技术栈 |
| [DESIGN.md](docs/DESIGN.md) | 一致性边界、幂等、状态机与内部接口约束 |
| [VERIFICATION.md](docs/VERIFICATION.md) | e2e 命令、断言规模与各版本验证证据 |
| [VERIFICATION-V8.md](docs/VERIFICATION-V8.md) | V8.0 / V8.1 / V8.2 专项验证报告（431 接口 + 64 UI 断言与实测修复） |
| [API.md](docs/API.md) | 内部接口与核心端点速查 |
| [WMS-功能清单-业务域版.md](docs/requirements/WMS-功能清单-业务域版.md) | 10 大业务域 / 83 个功能页逐页清单，与侧栏菜单一一对应 |
| [DEPLOYMENT.md](docs/DEPLOYMENT.md) | 一键启动、凭据、常见坑与排错速查 |
| `docs/requirements/` · `docs/plans/` · `docs/design/` | 各版本需求、计划与设计文档 |
| `docs/sql/` · `docs/evidence/` · `docs/design/ui/` | 版本化迁移、实机截图与交互效果图 |
| `ci/verify-pipeline.yml` | CI 流水线定义（可作 Jenkins/GitLab 模板） |

### 精简里程碑

| 版本 | 主题 |
|---|---|
| V1.0 ~ V1.2 | 业务闭环、双层只读、并发防超卖、作业补全 |
| V2.0 | 生产可用：事务消息、库存独立库、死信重放、CI 门禁 |
| V3.1 ~ V3.3 | 条码与 PDA、现场节点与运营闭环、开放接口与初始化 |
| V4.0 ~ V4.1 | 多货主强隔离、全链路追溯与计费、仓间调拨与单据级隔离 |
| V5.1 ~ V5.2 | 退货逆向物流闭环、质检深化与主数据基座 |
| V5.3 | 作业补缺与审批挂载：出库审核、调拨申请挂载、库内作业、仓库数据权限、字段级审计、差错率、异常升级 |
| V5.4 | 增值服务与组合加工：增值工单完工门禁、组套拆套与计价、越库虚拟通道/直通、寄售 VMI 隔离、生产入出库与 MES 双幂等 |
| V5.5 | 对外集成与通知通道：ERP/OMS/TMS/SRM/电商/门店/SOAP 七族适配、邮件短信模拟通道、退供与退客户、三层幂等与回传重投（示范口径） |
| V5.6 | 行业扩展与硬件：设备档案与模拟工时、语音/PTL/RFID/称重/播种模拟作业、冷链温控与危化禁忌、2D 库位图与报表目录（模拟口径，独立验收不进主线） |
| V6.0 | 规则引擎与策略可配置：12 条策略列转行零 DDL、FIFO/FEFO 双策略切换、决策留痕只追加与阶梯计费 |
| V6.1 | 一致性对账与差异工单闭环：四维恒等式扫描、干净基线快照、五态工单与双人复核、库存核心唯一冲销入口 |
| V6.2 | 可观测性与运维韧性：链路树与慢 SQL、死信幂等重放、告警状态机与静默、处置工单与只读导出（零库存写） |
| V7.0 | 经营分析与开放平台治理：7 项统一指标字典、快照幂等重算与多维看板、报表订阅、密钥轮换与限流热更新 |
| V7.1 | 入库补强 · 出库履约 · 库存健康度：收货容差与差异闭环、承诺时效与短拣补拣、健康度评分与补货建议（零库存数量写入） |
| V8.0 | 维度收口：单层多组织与按 org fail-closed、包装换算三档兜底、SN 规则与生成/分配/校验 |
| V8.1 | 单据级追溯：入库 5 / 出库 6 节点只读聚合、时间窗与上限、空集语义与流水分页过滤（零 DDL） |
| V8.2 | 盘点差异审核闭环：原因码字典 → 差异快照 → 审批流 → 解冻后经库存核心生成调整单，报表 REASON 维度 |

## 适合谁与不适合谁

**适合**：

- 需要生产级库存一致性保障的 Java 微服务团队；
- 正在做 WMS 选型，想看真实工程取舍与可验证证据的技术决策者；
- 想学习 Nacos + RocketMQ 事务消息 + 多货主隔离 + 门禁化验证的开发者。

**不适合**：

- 只需要简单 CRUD 演示的读者；
- 不希望引入 Nacos / RocketMQ / 双库等微服务基础设施的场景。

## 贡献与反馈

- 提交前请跑 `bash scripts/verify.sh --ci --skip-build --with-ui`，保证门禁全绿；
- 发现 Bug 或有建模建议，欢迎提 [Issue](https://github.com/hustxia/wms_warehouse-cloud/issues) / PR，模板见 `.github/`，约定见 [CONTRIBUTING.md](.github/CONTRIBUTING.md)；
- 每个设计"取舍"都在 `docs/` 留了记录，欢迎补充踩坑与验证证据。

## 作者与联系

- **作者**：夏玉红（GitHub [@hustxia](https://github.com/hustxia)），独立开发者，专注 Java 微服务与企业级业务系统开源；
- **GitHub 主页**：<https://github.com/hustxia>（项目更新都会在主页同步，欢迎关注）；
- **邮箱**：<hustxiayuhong@126.com>（Bug 反馈、技术交流、合作咨询均可；来信请尽量写清问题描述、运行环境（JDK / MySQL 版本）与复现步骤，中文邮件即可）；
- **Issue / PR**：<https://github.com/hustxia/wms_warehouse-cloud/issues>，提交前先跑一遍 `bash scripts/verify.sh --ci --skip-build --with-ui` 保证门禁全绿。

## 项目捐赠

本项目基于 Apache License 2.0 长期免费开源，不设商业版，也不藏核心功能。如果它帮你少踩了坑、省下了时间，欢迎通过以下方式支持作者持续维护：

- **GitHub Sponsors**：<https://github.com/sponsors/hustxia>（可按月或一次性赞助）；
- **不花钱的支持同样重要**：点一个 ⭐ **Star**、把遇到的问题提成 **Issue**、修一个 Bug 提 **PR**、把项目推荐给正好需要的同事。

> 捐赠完全自愿，不附带任何服务承诺，也不影响 Issue / PR 的正常处理；赞助将用于测试环境与持续维护投入。

## 许可证

本项目基于 [Apache License 2.0](./LICENSE) 开源。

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
