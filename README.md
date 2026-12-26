# wms_warehouse-cloud — WMS 仓储微服务系统

> **库存唯一写入口 + FEFO 批次分配 + 前后端双层只读 + 增量对账冲销**：由单体 `wms_warehouse-server` 按业务域拆出的 7 模块微服务版，单据从「能录入」升级为「有因果、不可绕过、可对账」。

[![Java](https://img.shields.io/badge/Java-21-orange.svg)](https://openjdk.org/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.2.5-green.svg)](https://spring.io/projects/spring-boot)
[![Spring Cloud](https://img.shields.io/badge/Spring%20Cloud-2023.0.3-6db33f.svg)](https://spring.io/projects/spring-cloud)
[![Vue](https://img.shields.io/badge/Vue-2.7-42b883.svg)](https://vuejs.org/)
[![MySQL](https://img.shields.io/badge/MySQL-8.0-4479a1.svg)](https://www.mysql.com/)
[![License: MIT](https://img.shields.io/badge/License-MIT-yellow.svg)](./LICENSE)

技术栈：Spring Boot 3.2.5 + Spring Cloud 2023.0.3 + Spring Cloud Alibaba 2023.0.1.3（Nacos 注册中心 + Spring Cloud Gateway + OpenFeign）+ RocketMQ 5.3.1（事务消息），MySQL 8 主库 `wms_warehouse`（21 张业务表 + sys_* + MQ 台账）与 V2.0 起拆出的库存独立库 `wms_inventory`，前端 Vue 2.7。

## 核心亮点

| 亮点 | 实现 | 价值 |
|---|---|---|
| **库存唯一写入口** | `InventoryCoreService` 六个方法独占库存写入，每次变更必落 `wms_inventory_txn` | 杜绝多服务并发改库存导致的账实不符 |
| **FEFO 批次分配** | `InventoryAllocationService` 按效期正序切片，分配→拣货→占用释放全链路 | 先到期先出，降低临期损耗 |
| **不可绕过的业务闭环** | 前后端双层只读 + 状态机 + `wms_request_log` 幂等键 + 100/150 并发防超卖 | 既防误改也防绕过，e2e **259/259** 断言通过 |
| **可证明的增量对账** | `scripts/reconcile.mjs` 对账 + `/internal/inventory/reconcile-adjust` 冲销 | 显式承认共库拆分的远程提交缺口并给出修正手段 |
| **作业域补全（V1.2）** | 同仓移库（一出一入两条 TRANSFER 流水）· 波次合并拆拣货任务 · 收发存/库龄/周转/呆滞/效期预警 · 四类单据打印 | 库位搬运与波次作业同样走库存唯一入口，报表与对账同源 |
| **生产可用（V2.0）** | 入库/拣货/波次走 RocketMQ 事务消息 · 库存域独立库 `wms_inventory` · 死信重放 · `X-Trace-Id` 全链路 · `/actuator/wms-health` · 备份恢复演练 · 网关统一鉴权 + 服务间 HMAC 签名 | 从「演示可跑」到「可观测、可恢复、可防重放」，`verify.sh --ci` 12 环节门禁 |

## 架构总览

```mermaid
flowchart TB
  WEB[wms-web · Vue 2.7 · 9040] --> GW[wms-gateway · 8100]
  subgraph SRV["Spring Cloud 微服务（Nacos 注册发现）"]
    SYS[wms-system 8141<br/>鉴权/字典/日志]
    MST[wms-master 8142<br/>仓库/库区/库位/SKU]
    INB[wms-inbound 8143<br/>收货→上架]
    OUT[wms-outbound 8144<br/>分配→拣货→发运]
    INV[wms-inventory 8145<br/>库存唯一入口/FEFO/盘点]
  end
  GW --> SYS & MST & INB & OUT & INV
  INB -- Feign /internal/** --> INV
  OUT -- Feign /internal/** --> INV
  INB & OUT -- Feign /internal/master/** --> MST
  INB & OUT -. 事务消息 .-> MQ[(RocketMQ 5.3.1<br/>WMS_INVENTORY_EVENT)]
  MQ -. 消费落库 .-> INV
  SRV --> DB[(MySQL 8 · wms_warehouse<br/>业务表 + sys_* + MQ 台账)]
  INV --> INVDB[(MySQL 8 · wms_inventory<br/>库存域 7 表 + 消费幂等)]
```

## 界面预览

| 入库单（业务闭环） | 库存（恒等式与效期） |
|---|---|
| ![入库单](docs/evidence/v1.1/入库单.png) | ![库存](docs/evidence/v1.1/库存.png) |

| V1.1 业务字段只读 | 并发验收结果 |
|---|---|
| ![业务字段只读](docs/design/ui/WMS-V1.1-业务字段只读-preview.png) | ![并发验收结果](docs/design/ui/WMS-V1.1-并发验收结果-preview.png) |

| 移库单（执行 / 打印） | 库存 · 效期预警 |
|---|---|
| ![移库单](docs/evidence/v1.2/移库单.png) | ![效期预警](docs/evidence/v1.2/库存-效期预警.png) |

| 经营报表（流水聚合） | 波次合并 |
|---|---|
| ![经营报表](docs/evidence/v1.2/库存-经营报表.png) | ![波次表](docs/evidence/v1.2/波次表.png) |

> 更多界面与证据见 `docs/evidence/v1.1/`（4 张 V1.1 实机截图）、`docs/evidence/v1.2/`（8 张 V1.2 实机截图，含打印弹窗）与 `docs/design/ui/`（4 张 V1.1 设计预览）。

## 模块

| 模块 | 端口 | 职责 | 业务表 |
|---|---|---|---|
| wms-common | - | 公共基座：Result/BaseEntity/TokenStore/AuthContextFilter/日志切面/数据权限 | - |
| wms-system | 8141 | 登录鉴权（sys_user/sys_session/验证码）、字典、操作/登录日志、内置流程 | sys_* |
| wms-master | 8142 | 基础资料 | wms_warehouse/zone/location/owner/sku |
| wms-inbound | 8143 | 入库作业 | wms_inbound_order(+item)/receipt_record/putaway_task |
| wms-outbound | 8144 | 出库作业 | wms_outbound_order(+item)/pick_task/wave/shipment |
| wms-inventory | 8145 | 库存中心 | wms_inventory/lock/txn/allocation/stocktake_*/transfer_order |
| wms-gateway | 8100 | 统一入口，按路径前缀路由（lb://服务名） | - |

## 鉴权设计（拆分零改造的关键）

单体鉴权是 **DB 会话式**：`/auth/login` 签发 token 写 `sys_session`，
各请求由 `AuthContextFilter` + `TokenStore`（内存缓存 60s + 回源查库）校验。
拆分后所有服务共库，`sys_session` 谁都能查 → **网关不鉴权、各业务服务本地校验**，
公共鉴权代码原样下沉 wms-common，一行没改。

## 业务闭环（V1.0，2026-11-07 从单体迁移）

> 版本路线图：[`docs/WMS-版本路线图.md`](./docs/WMS-版本路线图.md)（V1.0 基线 → V1.1 可信闭环 → V1.2 作业补全 → V2.0 生产可用）。

单据从「能录入」变成「有因果」：收货 → 上架 → 分配 → 拣货 → 发运，盘点的冻结 → 实盘 → 调整。
代码按**归属**拆到各服务，库存的写入口只存在于 wms-inventory 一个进程内。

| 能力 | 位置 | 说明 |
|---|---|---|
| 状态机 / 数量工具 / 错误码 | wms-common `common.statemachine` `common.util` `common.result` | 三张单据共用一套流转表，非法流转直接拒绝 |
| 幂等键（wms_request_log） | wms-common `common.idempotent` | 各服务共用一张表，重复提交返回上次结果 |
| 库存唯一入口 `InventoryCoreService` | wms-inventory | 六个方法：increase/decrease/allocate/releaseAllocate/lock/unlock，每个都写 `wms_inventory_txn` |
| FEFO 分配 / 拣货占用 | wms-inventory `InventoryAllocationService` | 分配策略与 `wms_allocation` 明细都归库存中心 |
| 盘点闭环 | wms-inventory `WmsStocktakeBizService` | 快照 → 冻结 → 实盘 → 先解冻再调整 |
| 入库闭环 | wms-inbound `WmsInboundBizService` | 收货累加、上架加库存，经 Feign 调库存服务 |
| 出库闭环 | wms-outbound `WmsOutboundBizService` | 分配/拣货/发运/取消分配，经 Feign 调库存服务 |
| 主数据内部查询 | wms-master `InternalMasterController` | 库位是否存在、SKU 是否批次管理/保质期 |

### 内部接口（网关不路由，仅内网可达）

| 接口 | 提供方 | 消费方 |
|---|---|---|
| `POST /internal/inventory/increase` `/decrease` `/allocate` `/release-allocate` `/lock` `/unlock` | wms-inventory | 入库、出库 |
| `POST /internal/inventory/allocate-item` `/pick-item` `/release-order` | wms-inventory | 出库 |
| `POST /internal/inventory/fefo-candidates` | wms-inventory | 只读排查用（看某 SKU 的候选批次与可用量） |
| `GET /internal/master/location/{id}` `/sku/{id}` `/zone/{id}/locations` | wms-master | 入库、库存 |

`/internal/**` 已加入 `AuthContextFilter` 白名单（服务间调用没有用户 token），
入口再校验请求头 `X-Internal-Token`，值取配置 `app.internal.token`（**V1.1 起不带默认值**，
本地开发值由 `scripts/cloud-up.sh` 显式注入，生产用环境变量覆盖）。
**V2.0 起进一步收紧（F-08）**：除 `/internal/health` 外，所有 `/internal/**` 还要带
`X-Internal-Caller` / `X-Internal-Timestamp` / `X-Internal-Nonce` /
`X-Internal-Signature`（HMAC-SHA256，材料为 `caller\ntimestamp\nnonce`，5 分钟时间窗，
nonce 落 `wms_internal_nonce` 唯一键防重放）；网关新增 `GatewayAuthFilter` 统一校验 Bearer
并透传 `X-User-Name`，`PermissionChecker` 映射缺失时读写都拒绝（仅显式只读白名单放行）。
网关路由表里没有 `/internal`，外部打不进来。

### 一致性边界（必须知道的取舍）

入库/出库的本地事务只覆盖自己的表，库存写入是一次**独立的远程提交**，没有 XA：

- 远程失败 → 本地事务回滚，账面一致（常态）；
- 远程成功但本地提交失败 → 会多出一笔库存。共库拆分的固有缺口，V1.1 提供
  `scripts/reconcile.mjs` 对账 **+ `/internal/inventory/reconcile-adjust` 冲销端点**修正；
- 对账口径是**增量**的：比对 `qty_on_hand` 与「该库存最近一条流水的 `qty_after`」。
  不是 `on_hand = Σ 全量流水`——seed 库存有期初量却无期初流水，按绝对值算会报假差异；
- **V2.0 起**入库上架 / 出库拣货 / 波次拣货任务确认改为 RocketMQ **事务消息**（半消息 →
  `executeLocalTransaction` 内单据 + 台账同一本地事务 → COMMIT 后 broker 投库存侧消费），
  接口响应增 `inventorySync` 表示有界等待内是否已同步确认；`wms_mq_message` 只作台账/监控/重放，
  broker 重投超 `app.mq.max-retry` 落 `wms_mq_dead_letter` 可经 `/internal/mq/replay/{eventId}` 幂等重放。
  消费端幂等表与库存写入同库同事务，仍复用库存唯一写入口。broker 不可用可设 `MQ_ENABLED=false`
  整套回落 Feign；对账脚本与 `/internal/inventory/reconcile-adjust` 仍作最终兜底。

## 启动（Windows Git Bash）

```bash
# 0. 一键建库（空库可跑、重复跑不报错；显式 utf8mb4，中文种子不会 ERROR 1366）
#    顺序：5 个 init_*.sql + dict.sql + docs/sql/V*.sql 迁移（db-migrate.sh，按 schema_version 跳过已执行），
#    V2.0 迁移含库存独立库 wms_inventory、数据搬迁与主库旧库存表清理；末尾做表数量/生成列/字典体检
bash scripts/db-init.sh
#    DB_PASS=xxx DB_USER=xxx DB_NAME=xxx 可覆盖；--with-legacy-seed 才导入生成器随机数据
#    Nacos 单机模式由 cloud-up.sh 检测，没起会自动拉起
# 1. 打包。注意先停服务：正在运行的 java 进程会锁住 target/*.jar，
#    Windows 下 spring-boot repackage 会因无法 rename 成 .original 直接失败
bash scripts/cloud-down.sh --with-web
mvn package -DskipTests
# 2. 一键启动 Nacos + RocketMQ（NameServer 9876 / Broker 10911，预创建主题）+ 6 个服务 + 前端 dev server
#    RocketMQ 5.3.1 默认装在 /d/tool/rocketmq-5.3.1（ROCKETMQ_HOME 可覆盖），数据目录 /d/tool/rocketmq-data
bash scripts/cloud-up.sh --with-web            # http://127.0.0.1:9040
# 3. 停止
bash scripts/cloud-down.sh --with-web          # 停 6 服务 + 前端，留着 Nacos / RocketMQ
bash scripts/cloud-down.sh --with-web --with-mq       # 同时停 RocketMQ（9876/10911）
bash scripts/cloud-down.sh --with-nacos --with-web --with-mq   # 全停
bash scripts/cloud-down.sh --only 8143 8144 8145    # 重启打包前只停指定端口
```

**重要：不要用对话里的后台任务托管这套环境。** 会话/对话结束时后台进程会被宿主回收，
页面会突然全部「请求失败」（代理连不上 8100，axios 无 HTTP 响应）。
把 `cloud-up.sh --with-web` 放在你自己的终端里前台保活即可；`cloud-up.sh` 会检测
已监听端口并跳过，重复执行不会起第二份。

### 页面请求失败快速排查

| 现象 | 检查 |
|---|---|
| 全部列表空 + 「无法连接后端网关（8100）」 | `netstat -ano \| grep -E ':8100\|:9040'`，没监听就跑 `bash scripts/cloud-up.sh --with-web` |
| 登录后就跳回登录页 / 401 | `sys_session` 里的 token 过期，重新登录 admin / admin123 |
| 首页「后端连通检测」失败 | 网关需有 `/health` 路由（已配），wms-system 需有 `HealthController`（已加）；直连 8141/health 与经 8100/health 各打一次对照 |
| 单个页面 404 | 前端 api 的 `/api/demo` 前缀由 `vue.config.js` 的 `pathRewrite` 剥掉，网关按 `/wms_xxx/**` 路由；对照 `wms-gateway/application.yml` |
| **带字典的页面**弹「请求失败」但接口 HTTP 200 | 看响应体是不是裸数组 `[...]`（无 `code`）。`SysDictController` 必须 `Result.ok(...)`，且 `sys_dict_data` 表要存在（灌 `db/dict.sql`）。已修，见坑库《spring-boot-3》字典只读接口条目 |
| HTTP 200 但 `code:500 服务异常` | 先看后端日志 `Caused by`；注意生成器分页是 **POST** `/page`，用 GET 探测会撞 `GET /{id}` 报 `For input string: "page"` 的假 500 |
| 网关 503 但直连服务正常 | Nacos 注册 IP/端口不对，启动参数必须带 `--spring.cloud.nacos.discovery.ip=127.0.0.1` |

`cloud-up.sh` 显式处理了两个运行时坑（都是实测踩过的）：

- 每个进程单独设 `SERVER_PORT` 并加 `--server.port`：宿主注入的 `SERVER_PORT` 会被 Spring Boot
  宽松绑定成 `server.port`，优先级高于配置，Nacos/各服务会去抢桌面端已占用的端口而启动失败；
- `--spring.cloud.nacos.discovery.ip=127.0.0.1`：多网卡机器注册到虚拟网卡 IP 时，网关按注册
  地址转发必然 503。启动后可查 `nacos/v1/ns/instance/list` 核对注册 ip/port。

登录：admin / admin123（与单体同一套种子数据）。

## 端到端验证

```bash
node scripts/e2e-cloud.mjs          # 默认跑完把 seed 现场恢复，可反复运行
node scripts/e2e-cloud.mjs --keep   # 保留结果，便于人工查库
```

需要覆盖时可用环境变量：`GATEWAY_URL` / `INVENTORY_URL` / `MYSQL_BIN` / `DB_USER` / `DB_PASS` / `DB_NAME`。

脚本只操作 V1.0 seed 的 1001 号入库单/出库单与 3 行库存，开跑前把这几行重置回初始值，
其余演示数据不碰；登录接口的验证码是图形算术题，自动化不可解，因此按集成测试同构方式
向 `sys_session` 插一条 admin 会话，`AuthContextFilter` / `PermissionChecker` 全链路仍是真实的。

覆盖内容（最新：2026-12-26 V2.0，**259/259 断言通过**；V1.0~V1.2 的 205 条一条不删）：

1. 网关路由 + 401 鉴权 + `/internal/**` 不路由 + 内部令牌 403；
2. 入库：收货 → 重复提交回放 → 越级上架拦截 → 上架新增库存/流水；
3. 出库：FEFO 分配（按数据库效期正序核对切片）→ 取消分配释放占用 → 重新分配 → 拣货扣在库 → 发运 → 重复发运回放；
4. 盘点：范围快照 → 冻结（可用量归零）→ 录实盘（生成列 diff）→ 确认调整（先解冻再盘亏）；
5. 全局一致性：每条流水 `qty_after - qty_before = qty_change`、按业务键「账面变化 = 流水合计」、
   `qty_available` 生成列恒等式、三张单据终态；
6. 并发防超卖：100 并发全成功、150 并发成功 100 / 拒绝 50 且均为「库存不足」；
7. V1.2 作业补全：移库一出一入 2 条 `TRANSFER` 流水 + 幂等回放 + 状态机拒绝 → 波次合并拆拣货任务 →
   任务确认扣减与幂等 → 5 个报表/效期端点（`days=0` 被拒）→ 四类单据打印 + 不存在返回 `40400`。
8. V2.0 生产可用（F-01~F-08 共 54 条）：三条事务消息 `inventorySync=true` + 台账 `CONSUMED` →
   独立库 `wms_inventory` 表结构与 `schema_version` 迁移记录 → 台账查询/死信重放/已消费幂等/不存在 `40400` →
   无效 token 401、无权限 403、权限映射缺失 GET 也 403 → 内部调用签名重放/篡改/过期 403、`/internal/health` 免签 →
   `X-Trace-Id` 经网关与下游一致、`/actuator/wms-health` 与 `/internal/monitor/metrics` 结构。

> 测试夹具说明：移库与效期断言各用独立库存行（`id=91002` / `EXP-E2E`），因为 V1.1 出库步骤会把
> seed 的最早效期批次拣空——用 seed 库存做移库来源会得到「可用量 0」的假失败。

## V1.1 可信闭环（2026-11-08）

本版不加业务功能，把 V1.0 的「能跑通」升级为「不可绕过、可证明、可重建」。完整需求/设计/验证证据见
`docs/requirements/WMS-V1.1-可信闭环-需求.md`、`docs/design/WMS-V1.1-可信闭环-设计.md`。

**前后端双层只读**：4 个业务页的 `status` / `qty*` / `version` / 承运信息等控件置 `disabled`，
同步删掉对应的 `rules.required`，提交前用 `src/utils/readonly.js` 剔除受保护字段；
后端在 `wms-common` 用全局 `RequestBodyAdvice` 对 4 类资源根路径的 POST/PUT
「携带受保护字段即拒绝」（`code:40001`）。主数据与业务子路径放行。

**脚本一览**

| 脚本 | 用途 |
|---|---|
| `scripts/db-init.sh` | 一键建库（空库/重复跑均通过），含 `sys_role_menu.deleted` 兼容列与菜单去重 |
| `scripts/e2e-cloud.mjs` | V1.0~V2.0 全部断言 + 100/150 并发防超卖，共 **259/259**；`E2E_REPORT_FILE` 可导出 JSON 报告 |
| `scripts/reconcile.mjs` | 增量对账；`--selftest` 自包含验证造差异→冲销→归零→清理，`--fix` 可批量修正 |
| `scripts/ui-check-pages.mjs` | 实机打开 7 页（含 V1.2 移库/波次/拣货任务），抓 console/网络错误、断言只读控件与按钮收敛，并点击打印/效期预警/经营报表弹窗核对渲染 |
| `scripts/db-migrate.sh` | 迁移版本化：按文件名执行 `docs/sql/V*.sql` 并记 `schema_version`，重跑输出「本次执行 0 个迁移」 |
| `scripts/db-backup.sh` / `db-restore.sh` / `backup-drill.sh` | 双库一份 dump + SHA256SUMS；恢复先校验；演练（备份→破坏→对账非零→恢复→0 差异）自带夹具可重复跑 |
| `scripts/verify.sh` | 一条命令串起编译→双库体检→迁移幂等→健康聚合→网关 401 边界→e2e→对账→前端 build→UI→备份演练；`--ci` 另加备份演练与负向验证（12 环节） |
| `ci/verify-pipeline.yml` | CI 流水线定义（`scripts/verify.sh --ci`），无 git remote 的环境可直接作为 Jenkins/GitLab 模板 |

```bash
bash scripts/verify.sh --ci --skip-build --with-ui   # 完整门禁（服务与前端在跑时）
bash scripts/backup-drill.sh                         # 单独做一次备份→破坏→恢复演练
bash scripts/verify.sh                               # 停服后可顺带验证编译
```

**凭据**：`application.yml` 的 `${DB_PASSWORD}` 与 Java 的 `${app.internal.token}` 无默认值，
裸跑 `java -jar` 会明确报 `Could not resolve placeholder`；只有 `cloud-up.sh` 注入本地开发值。
生产部署请用环境变量覆盖。

## 前端 V1.0 业务闭环（S7）

前端在兄弟工程 `wms_warehouse-web`，代理已指向本网关 8100。4 个生成页只在页头与表格操作列
各插入一行组件标签，业务逻辑集中在 `src/components/biz/` 的 5 个组件里，接口统一走
`src/api/wms_biz.js`（10 个业务端点 + `requestId` 幂等键生成 + 明细全量筛选）：

| 页面 | 接入动作 |
|---|---|
| 入库单 | 流程条、收货登记（逐行本次数量）、上架（逐行库位 + 数量） |
| 出库单 | 流程条、分配（结果弹窗展开 FEFO 批次切片）、取消分配、拣货、发运 |
| 盘点单 | 流程条、新建盘点单（按仓库/库位圈范围）、冻结、录实盘、确认调整 |
| 库存 | 恒等式提示面板、查看流水、效期状态列、刷新 |

`npm run build` 通过；无头浏览器实测 4 个页面均正常渲染（0 运行时错误），点击「收货」能打开
收货登记弹窗。~~V1.0 已知边界：明细按 10 页 × 200 行拉取会静默截断~~ —— **V1.1 已修**：
新增 `by-order/{orderId}` / `by-stocktake/{stocktakeId}` 三个端点，`wms_biz.js` 一次取全量，
不再有行数上限。

## V1.2 作业补全（2026-12-25）

本版把路线图 §3 的 P1 作业域从「只有表结构」补齐为「有因果、走唯一入口」，**零 DDL**（沿用 21 张业务表，
`wms_inventory_txn.txn_type` 早就预留了 `TRANSFER`）。需求与实施落定见
`docs/requirements/WMS-V1.2-作业补全-需求.md`、`docs/plans/WMS-V1.2-实现计划.md`。

| 能力 | 端点 | 关键约束 |
|---|---|---|
| 同仓移库 | `POST /wms_transfer_order/{id}/execute`（+ 手写区 `GET /{id}/print`） | 状态 `CREATED→DOING→DONE`；一次动作写「转出 `-qty` + 转入 `+qty`」两条 `TRANSFER` 流水；校验来源可用量（`在库-已分配-锁定`）、同仓不同库位；`requestId` 幂等 |
| 波次合并 | `POST /wms_wave/generate` | 按仓库（可加承运商）合并 `ALLOCATED` 出库单 → 生成波次 `WV*` → 按 `wms_allocation` 切片拆 `wms_pick_task` → 出库单转 `PICKING` |
| 拣货任务确认 | `POST /wms_pick_task/{id}/confirm` | 经 `InventoryCoreService` 扣减在库量；任务 `→DONE` 写 `pickedQty/finishedAt`；全拣则出库单 `PICKED`、波次无剩余任务则 `DONE`；幂等不重复扣减 |
| 报表与效期 | `GET /wms_inventory/reports/{summary,aging,turnover,slow-moving,expiry-alerts}` | 收发存按「仓库×SKU」**从 `wms_inventory_txn` 聚合**（与对账同源，响应带 `caliber` 口径说明）；库龄 5 桶；效期按 `idx_expiry` 出临期/过期；`days<=0` 拒绝 |
| 单据打印 | 各单据 `GET /{id}/print`（入库/出库/盘点移库） | 返回 `{docType, header, items}`；不存在返回 `40400`；前端四类单据页与拣货任务均有打印弹窗 |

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
| F-01 事务消息 | wms-common `common.mq.*`、wms-inbound/outbound 业务实现 | `TransactionMQProducer.sendMessageInTransaction` 三段式：半消息 → 本地事务（单据 + 台账同事务）→ COMMIT/ROLLBACK；库存侧 `InventoryEventApplier` 按 eventId 幂等落库，复用 `InventoryCoreService`/`InventoryAllocationService`；入库上架 / 出库拣货 / 波次确认统一事件 `INBOUND_INCREASE` / `OUTBOUND_PICK` |
| F-02 库存独立库 | `wms_inventory` schema、`docs/sql/V2.0__wms_inventory_split.sql` | 库存域 7 表 + request_log 副本 + `wms_mq_consume_log`；wms-inventory 双数据源 `master`/`inv`（`@DS("inv")`）；主库旧库存表已下掉（避免双写源） |
| F-03 重试/死信/重放 | `InventoryEventConsumer`、`InternalOpsController` | 消费失败 `RECONSUME_LATER` 重投，超 `max-retry` 落 `wms_mq_dead_letter`；`GET /internal/mq/messages`、`POST /internal/mq/replay/{eventId}`（幂等，已消费返回「无需重放」，不存在返回业务码 `40400`） |
| F-04 可观测 | `GatewayTraceFilter` / `TraceIdFilter`、`/actuator/wms-health`、`/internal/monitor/metrics` | 网关生成/透传 `X-Trace-Id`，MDC 贯穿 Feign 与 MQ；健康聚合看库存库、MQ 消费端与积压/死信；恒等式监控按五元业务键取最近流水比对（`wms_inventory_txn` 无 `inventory_id` 列） |
| F-05 备份恢复 | `scripts/db-backup.sh` `db-restore.sh` `backup-drill.sh` | 双库一份 dump + SHA256SUMS；演练（备份→破坏→对账报差异→恢复→0 差异）带夹具可重复跑 |
| F-06 CI 门禁 | `ci/verify-pipeline.yml`、`scripts/verify.sh --ci` | 建库→编译→起服务→e2e→对账→前端构建→备份演练→负向验证；任一环失败非零退出（本地实跑 12 环节 PASS） |
| F-07 迁移版本化 | `scripts/db-migrate.sh`、`schema_version` | `V*.sql` 按文件名顺序执行并记版本，重跑 0 变更；`db-init.sh` 末尾自动执行 |
| F-08 鉴权与角色 | `GatewayAuthFilter`、`InternalAuthFilter`、`InternalAuthSigner`、`PermissionChecker` | 网关统一校验 token 并透传 `X-User-Name`；服务间调用 HMAC-SHA256 签名（5 分钟窗口 + nonce 唯一键防重放）；映射缺失读写都拒绝（仅显式白名单放行） |

**RocketMQ（V2.0 新增外部依赖）**：`cloud-up.sh` 自动拉起 NameServer(9876)/Broker(10911)
（默认 `ROCKETMQ_HOME=/d/tool/rocketmq-5.3.1`、数据目录 `ROCKETMQ_DATA=/d/tool/rocketmq-data`），
启动后预创建 `WMS_INVENTORY_EVENT` 主题（仅靠 `autoCreateTopicEnable` 时首条消息要等消费端下一次
rebalance 周期才被消费，生产端有界等待会超时）；`MQ_ENABLED=false` 可在无 broker 环境整套回落 Feign；
`cloud-down.sh --with-mq` 一并停止。broker 消息不是数据源——最终一致由台账 + 对账兜底。

```bash
bash scripts/verify.sh --ci --skip-build --with-ui   # 完整门禁（需服务与前端 dev 在跑）
bash scripts/backup-drill.sh                         # 单独做一次备份→破坏→恢复演练
```

最近一次实测（2026-12-26）：e2e **259/259**（V1.0~V1.2 全部保留 + V2.0 新增 54 条）、
`reconcile.mjs --selftest` 与全库对账 0 差异、`verify.sh --ci --skip-build --with-ui`
12 个环节全绿（含 UI 7/7 页、备份演练、负向验证，269s）、`npm run build` 通过。

## 更新记录

- 2026-12-26 V2.0 生产可用（全栈流水线 S0~S9）：
  - 事务消息改造入库上架 / 出库拣货 / 波次拣货任务确认（`inventorySync` 增量字段），库存域独立库 `wms_inventory`；
  - 迁移版本化（`V2.0__wms_inventory_split` + 数据搬迁 + 清旧表）、`schema_version`、双库备份与恢复演练；
  - 网关统一鉴权 + `X-Trace-Id` 透传，服务间 HMAC 签名 + nonce 防重放，权限映射缺失 GET 不再放行；
  - `/actuator/wms-health`、`/internal/monitor/metrics`，`verify.sh --ci` 与 `ci/verify-pipeline.yml`；
  - e2e 新增 V2.0 段 54 条断言（共 259/259），一套脚本覆盖 V1.0~V2.0；前端快照同步 V1.2 打印/波次/移库页
- 2026-12-25 V1.2 作业补全（全栈流水线 S0~S9）：
  - 后端：同仓移库闭环、波次合并与拣货任务确认、5 个报表/效期只读端点、4 类单据打印端点（全部零 DDL）
  - 前端：移库执行/打印、拣货确认/打印、波次面板、效期预警与经营报表弹窗、三类单据通用打印组件
  - 验证：e2e 205/205、verify.sh 9 环节全绿、UI 7/7 页 + 12 张截图、reconcile 0 差异
  - 修复：操作日志落库字段（`sys_oper_log` 无 `oper_time`）、未命名 `@RequestParam` 运行期 500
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


---

## 关于这份源码快照

- **只含源码与文档**：已排除 `target/`、`logs/`、`*.jar`、本地备份与诊断脚本等构建产物和本机私有文件，clone 后需自行 `mvn clean package -DskipTests` 构建。
- 保留 `wms-common/src/main/resources/ip/ip2region.db`，它是运行时必需的 IP 库。
- **V1.1 起配置不带明文口令与内部令牌默认值**：`${DB_PASSWORD}` 与 `${app.internal.token}` 缺配置即启动失败，本地开发值由 `scripts/cloud-up.sh` 显式注入，生产部署请用环境变量覆盖；
- **V2.0 新增外部依赖 RocketMQ 5.3.1**：源码只带 `rocketmq-client` 依赖，不随仓库分发 broker；需本机准备发行包并用 `ROCKETMQ_HOME` 指向（或设 `MQ_ENABLED=false` 回落 Feign 跑门禁）；
- 本快照是工作区当前文件状态的一次提交，包含本地开发中的最新改动，但不含中间提交历史。

---

<!-- TRAFFIC-BOOST:START -->

## 相关项目与全仓导航

| 分组 | 仓库 |
|---|---|
| 代码生成器 | [majiang-codegen](https://github.com/hustxia/majiang-codegen) · [majiang-codegen-mcp](https://github.com/hustxia/majiang-codegen-mcp) · [codegen-from-scratch](https://github.com/hustxia/codegen-from-scratch) |
| 行业系统 | [erp_system](https://github.com/hustxia/erp_system) · [supplier_procurement](https://github.com/hustxia/supplier_procurement) · [hotel](https://github.com/hustxia/hotel) · [village_affairs](https://github.com/hustxia/village_affairs) · [property_management](https://github.com/hustxia/property_management) · [wms_warehouse-cloud](https://github.com/hustxia/wms_warehouse-cloud) · [flow_orchestrator](https://github.com/hustxia/flow_orchestrator) |
| 开源中文书 | [Anti-fraud-Guide](https://github.com/hustxia/Anti-fraud-Guide) · [love-studies](https://github.com/hustxia/love-studies) · [life-stop-loss-handbook](https://github.com/hustxia/life-stop-loss-handbook) |

> 全部 17 个仓库导航见作者主页：<https://github.com/hustxia> · 参与贡献见 [CONTRIBUTING](.github/CONTRIBUTING.md)

## 关键词

`#WMS` `#仓储管理系统` `#微服务` `#Spring Cloud` `#Spring Boot 3` `#Nacos` `#OpenFeign` `#RocketMQ` `#事务消息` `#FEFO` `#库存管理` `#盘点` `#Java 21` `#Vue` `#MySQL` `#供应链` `#warehouse-management` `#inventory-management` `#microservices`
<!-- TRAFFIC-BOOST:END -->
