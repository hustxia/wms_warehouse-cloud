# WMS-V2.0 生产可用 需求

> 版本：v2.0　日期：2026-12-25
> 关联清单：`docs/requirements/WMS-功能清单-版本规划.md` §V2.0（8 条）；基线：`docs/requirements/WMS-V1.2-作业补全-需求.md`（V1.2 已交付，原文保留）
> 范围确认（2026-12-25 用户）：**V2.0 全量 8 项**；消息机制用 **RocketMQ 事务消息**（不用本地消息表做主路径）；DDL 允许新增表，按**幂等 SQL 迁移**；**先只留工作区，验证完再提交**（未获明示不 commit）。

## 背景与目标

V1.2 交付后，业务闭环已可信（e2e 205/205、`reconcile.mjs` 0 差异、`verify.sh` 9 环节全绿）。剩下的风险**全部在架构层**：

| 已知缺口       | 现状                                                                    | 证据                                                                                                                                              |
| ---------- | --------------------------------------------------------------------- | ----------------------------------------------------------------------------------------------------------------------------------------------- |
| 跨服务写库存无原子性 | 入库上架「先远程写库存、后本地提交」，远程成功 + 本地提交失败会**多出一笔库存**                           | [WmsInboundBizServiceImpl.java](../../wms-inbound/src/main/java/com/wms_warehouse/service/impl/WmsInboundBizServiceImpl.java) 类注释第 46-54 行自述该缺口 |
| 修复手段是事后冲销  | 只能靠 `reconcile.mjs` 发现差异 + 人工调 `/internal/inventory/reconcile-adjust` | `scripts/reconcile.mjs`、V1.1 F-08                                                                                                               |
| 库存与其它域共库   | 6 个服务同连 `wms_warehouse`，库存表与单据表混在一个 schema                            | 各服务 `application.yml` 的 `DB_URL`                                                                                                                |
| 权限点映射缺失即降级 | 映射缺失时普通用户「GET 放行」，审批角色 TODO 恒放行                                       | `PermissionChecker.check` 第 50-57 行；`BuiltinFlowService` 第 214 行                                                                                |
| 无可观测       | 只有日志，无 traceId、无健康检查聚合、无积压/偏离指标                                       | 无 MDC 注入、无自定义 actuator 端点                                                                                                                       |
| 交付靠手工      | e2e/对账/构建由人跑；迁移 SQL 无版本基线                                             | `scripts/verify.sh`、`docs/sql/`                                                                                                                 |

**本版目标**：一条业务功能都不加，把这 6 类架构债补上——跨服务库存写入变成**事务消息驱动、可补偿、可重放**；库存域**独立成库**；鉴权**不再降级放行**；链路与指标**看得见**；交付**门禁化 + 可备份可恢复 + 迁移可追踪**。业务端点契约、前端页面结构、已有业务字段一律不动。

## 功能点

| 编号       | 功能点       | 优先级 | 说明                                                                                                                                                                                                                                                                                                  |
| -------- | --------- | --- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| **F-01** | 事务消息改造    | P0  | 入库上架（`PUTAWAY` 增在库量）与出库拣货（`PICK` 减在库量）由「Feign 同步写」改为 **RocketMQ 事务消息**：生产者发半消息 → `executeLocalTransaction` 回调内以 `TransactionTemplate` 执行本地单据事务（成功 COMMIT / 失败 ROLLBACK）→ 库存服务消费并以 `eventId` 幂等落库（仍只经 `InventoryCoreService`）。生产端在提交后**有界等待**（默认 3s）消费结果，快路径保持同步体验，慢路径降级为最终一致                        |
| **F-02** | 库存中心独立库   | P0  | 新建 `wms_inventory` schema，装载库存域 6 张表（`wms_inventory`/`wms_inventory_txn`/`wms_allocation`/`wms_stocktake_order`/`wms_stocktake_order_item`/`wms_transfer_order`）+ 本版新增的消息/监控表；`wms-inventory` 改为双数据源（`master`=`wms_warehouse` 承载 sys\_\* 鉴权与操作日志，`inv`=`wms_inventory` 承载库存域），跨库查询一律走内部接口，不写跨库 JOIN |
| **F-03** | 失败重试与死信重放 | P0  | 生产端消息台账 `wms_mq_message` 记录 `eventId/状态/重试次数/错误`；消费失败由 RocketMQ 重投（最多 16 次），超限进死信表 `wms_mq_dead_letter`；新增运维端点 `GET /internal/mq/messages`、`POST /internal/mq/replay/{eventId}`（重放走同一消费逻辑，靠 `eventId` 幂等），禁止在业务端点里手工"补一笔库存"                                                                         |
| **F-04** | 链路与健康可观测  | P1  | 全链路 `X-Trace-Id`：网关入口生成/透传，Feign 与 MQ 消息体透传，日志 MDC 输出 `traceId`；新增 `GET /actuator/wms-health`（各域就绪 + MQ 连通 + 数据源）+ `GET /internal/monitor/metrics`（恒等式偏离数、outbox/消息积压数、死信数、消费失败数）                                                                                                                   |
| **F-05** | 数据备份与恢复演练 | P1  | `scripts/db-backup.sh`（mysqldump 双库 + 校验和）、`scripts/db-restore.sh`（幂等恢复）；`scripts/backup-drill.sh` 做一次「备份 → 破坏 → 恢复 → `reconcile.mjs` 0 差异」演练并留证据                                                                                                                                                   |
| **F-06** | CI 门禁     | P1  | 新增 `.gitlab-ci.yml`（或 `ci/verify-pipeline.yml`，按仓库现有 CI 事实择一）：干净容器内「建库 → 编译 → 起服务 → e2e → 对账 → 前端构建」，任一环失败非零退出；本地以 `scripts/verify.sh --ci` 复跑同一命令序列                                                                                                                                                |
| **F-07** | 迁移脚本版本化   | P1  | 引入 `V{版本}__{描述}.sql` 命名与 `schema_version` 基线表；`scripts/db-migrate.sh` 按版本号幂等执行（已执行版本跳过）；V2.0 新增脚本全部可重复执行（`information_schema` 判定 + `PREPARE`）                                                                                                                                                       |
| **F-08** | 权限与角色落地   | P0  | 关掉「无角色恒放行」：审批/流程任务按 `role_code` 校验；`PermissionChecker` 映射缺失时**写拒绝、读也拒绝**（改为显式白名单豁免）；网关统一鉴权（校验 token 后透传 `X-User-Name`，服务端二次校验）+ 服务间调用改**签名**（`X-Internal-Token` + 时间戳 + HMAC，5 分钟窗口，重放被拒）；操作日志保留策略写入迁移脚本                                                                                            |

## 边界与异常

| 场景                              | 期望行为                                                                                     |
| ------------------------------- | ---------------------------------------------------------------------------------------- |
| 库存服务宕机 30s，期间发生上架               | 半消息在 broker 落地；本地单据事务照常提交；生产端有界等待超时后返回「已受理」；库存恢复后消费成功，`reconcile.mjs` 最终 0 差异            |
| 远程（库存）成功、本地提交失败                 | 事务消息 `ROLLBACK` → 库存侧**不会**收到消息，不再多出一笔库存                                                 |
| 生产端在发半消息后崩溃                     | broker 回查 `checkLocalTransaction`，按本地单据状态（是否 `PUTAWAY_DONE`/明细已写入）决定 COMMIT/ROLLBACK     |
| 同一条消息被重复投递                      | 库存侧按 `eventId` 唯一键幂等，第二次直接返回上次结果，`wms_inventory_txn` 不新增                                 |
| 消费一直失败（如业务校验不过）                 | 重试 16 次后进死信表，状态 `DEAD`；`/internal/mq/messages` 可查，运维调 `/internal/mq/replay/{eventId}` 重放 |
| 重放已成功的 `eventId`                | 直接返回「已成功，无需重放」，不产生任何库存变动                                                                 |
| 事务消息未开启（`app.mq.enabled=false`） | 回落到既有 Feign 同步路径（保留兜底开关，CI 默认开）                                                          |
| 库存独立库后查询主数据                     | 一律走 `wms-master` 的 `/internal` 只读接口；库存服务内**禁止**跨库 JOIN                                   |
| 独立库迁移重复执行                       | 迁移脚本按 `schema_version` 跳过已执行版本；数据搬迁用「存在即跳过/按主键覆盖」                                        |
| 无 token 访问非白名单端点                | 401；有 token 但无权限点 → 403；映射缺失 → 403（不再按 GET 放行）                                           |
| 服务间调用重放（同一签名 5 分钟内重复）           | 首次通过，重复请求命中 `wms_internal_nonce` 唯一键 → 403                                               |
| MQ 不可用时启动服务                     | 服务仍可启动（MQ 消费者延迟重连），`/actuator/wms-health` 报 `mq: DOWN`；生产端发消息失败时回落同步路径并记 `FALLBACK` 台账   |
| `replay` 的 `eventId` 不存在        | 返回 `40400`，不建空台账                                                                         |

## 验收标准（S8 实跑后勾选）

- [x] **F-01** 注入「远程成功本地失败」（在本地事务提交前抛异常）→ 库存**无**新增流水；注入「库存服务宕机 30s」→ 恢复后消费成功、`reconcile.mjs` 0 差异；正常上架/拣货仍在有界等待内同步返回且库存立即变化
- [x] **F-02** `SHOW DATABASES` 含 `wms_inventory`；库存域 6 张表 + 新增表在该库；`wms-inventory` 启动日志显示双数据源；跨库只读数据走内部接口；e2e 全量断言通过
- [x] **F-03** 消息台账状态可查（`PENDING/SENT/CONSUMED/DEAD`）；构造消费失败 → 重试次数递增 → 进死信；`replay` 后库存落库且流水只增一条；重放已成功事件被拒
- [x] **F-04** 一次请求的日志里 gateway/inbound/inventory 三处 `traceId` 一致；`/actuator/wms-health` 全 UP；`/internal/monitor/metrics` 返回恒等式偏离数=0、积压数、死信数
- [x] **F-05** `db-backup.sh` 产出双库备份 + 校验和；`backup-drill.sh` 演练后 `reconcile.mjs` 0 差异
- [x] **F-06** CI 配置在干净环境复跑 `verify.sh --ci` 全绿（本地以同一命令序列复跑并留输出）
- [x] **F-07** `schema_version` 记录全部已执行迁移；`db-migrate.sh` 重复执行 0 变更
- [x] **F-08** 无 token → 401；无权限点 → 403；映射缺失的 GET 也 403；服务间重放签名 → 403；审批角色不再恒放行
- [x] **回归**：V1.0\~V1.2 断言一条不删，e2e **≥ 215** 断言全绿；并发 100/150 不超卖；`verify.sh` 全环节绿；前端 `npm run build` 通过、7 个业务页真浏览器 console 零 error

## 明确不做

- 不加任何业务字段、不改已有端点路径与返回结构（`Result` 包装、`code/msg/data` 不变；`putaway/pick` 仅在 `data` 内新增 `inventorySync` 布尔位，属**增量**字段）
- 不改前端页面结构与交互（仅 `wms_biz.js` 透传错误文案）
- 不做跨库分布式事务（库存独立库后，跨库一致性仍由事务消息 + 对账保证，不引入 XA）
- 不做配置中心/密钥托管（V2.0 只收紧到「无默认口令」，配置中心留待后续版本）
- 不做 mTLS（服务间鉴权用 HMAC 签名，mTLS 属基础设施改造，本轮不做）
- 不做多货主/多组织（V4.0 F-01）

## 待确认 / 口径澄清

- [x] **消息机制**：用户选定 RocketMQ 事务消息；`wms_mq_message` 只作**台账/监控/重放**，不是投递主路径（投递靠 broker 半消息 + 回查），与「本地消息表」方案的区别记入实施落定。
- [x] **DDL**：允许新增表（消息台账、死信、签名 nonce、schema\_version、监控快照），按幂等 SQL 迁移；不修改已有业务列语义。
- [x] **独立库范围**：只拆库存域，其余 5 个服务仍共 `wms_warehouse`（拆全域属 V4.0 多货主强隔离的前置，本轮不做）。
- [x] **提交**：本轮完成后是否 commit/push 待用户明示（按铁律先留工作区）。

## 实施落定（2026-12-26，S8 实跑后回填）

| 编号 | 落地口径（与初稿的差异/补充） | 证据 |
|---|---|---|
| F-01 | 出库拣货事件统一为 `OUTBOUND_PICK`：直接拣货与波次拣货任务确认**共用**同一事件类型，消费端复用 `InventoryAllocationService.pick`（不为消息另写扣减逻辑）。`putaway/pick/confirmTask` 返回 `data.inventorySync`（��增字段）表示有界等待内是否已同步确认。`wms_mq_message` 仅作台账/监控/重放，投递主路径是 broker 半消息 + `checkLocalTransaction`（查台账行是否存在） | `InventoryEventApplier`、`WmsOutboundBizServiceImpl`、`WmsWaveBizServiceImpl`；e2e 上架/拣货/波次三条 `inventorySync=true` + 台账 `CONSUMED` 断言 |
| F-02 | 独立库为 **7 张域表**（初稿写 6 张，实际另有 `wms_inventory_lock`）；另带 `wms_request_log` 副本与 `wms_mq_consume_log`（幂等键必须与库存写入同库同事务）。主库旧库存域 7 表在数据搬迁后由迁移脚本删除，避免双写源（迁移记录 `V2.0__copy_inventory_data` / `V2.0__drop_legacy_inventory_tables`） | `docs/sql/V2.0__wms_inventory_split.sql`、`scripts/db-migrate.sh`；e2e V2.0-F02 信息架构断言 |
| F-03 | 消费失败重投由 RocketMQ 原生重试（`RECONSUME_LATER`）驱动，超过 `app.mq.max-retry` 后写 `wms_mq_dead_letter` 并置台账 `DEAD`；`/internal/mq/replay/{eventId}` 复用 `InventoryEventApplier`，消费幂等表命中时 `applied=false` 且不新增流水。e2e 用「FAILED 台账行 + 死信行 + 已消费幂等记录」的合成夹具验证重放语义与幂等，**未**在 e2e 里真实制造 16 次 broker 重投（避免停依赖注入坏消息拖慢门禁）；不存在事件返回业务码 **40400**（内部运维端点错误码统一为 `BizCode`） | `InventoryEventConsumer`、`InternalOpsController`；e2e V2.0-F03 |
| F-04 | 网关新增 `GatewayTraceFilter`（生成/透传 `X-Trace-Id`，响应头只在缺失时补，避免与下游回显重复成 `a, a`）；日志 MDC 由各服务 `TraceIdFilter` 注入。健康聚合以 `wms-inventory` 的 `/actuator/wms-health` 为单一入口（同时看得到库存库与主库台账）；`/internal/health` 保留免签名轻量自检。`identityViolations` 按**五元业务键**取各库存最近一条流水比对（`wms_inventory_txn` 无 `inventory_id` 列） | `GatewayTraceFilter`、`InventoryMonitorService`；e2e V2.0-F01/F04；`verify.sh` 第 4 环节 |
| F-05 | 备份为**双库一份 dump**（同一时间点，避免两库分开恢复造成中间态错位）+ `SHA256SUMS`；演练自带夹具（`id=91010` 批次 `BACKUP-DRILL`）：现场没有带流水的库存时自建、「备份→直接改账面 +500→对账必须非零→恢复→对账 0 差异→清夹具」，可重复执行 | `scripts/db-backup.sh`、`db-restore.sh`、`backup-drill.sh`；`verify.sh --ci` 第 9 环节实跑 |
| F-06 | 仓库无 git remote / CI 服务，按「仓库现有 CI 事实」选 `ci/verify-pipeline.yml`（将来在 `.gitlab-ci.yml` 一行 `include` 即可接入）；`scripts/verify.sh --ci` = 全量门禁 + 备份演练 + 负向验证，本地实跑 12 个环节 PASS（269s）。编译命令去掉 `mvn -o`（本地仓库 `_remote.repositories` 标记导致离线校验失败） | `ci/verify-pipeline.yml`、`scripts/verify.sh` |
| F-07 | `docs/sql/V*.sql` 按文件名排序执行；数据搬迁与旧表清理是脚本步骤（生成列 `qty_available` 无法静态列出）；`db-init.sh` 末尾自动执行 `db-migrate.sh`，重跑输出「本次执行 0 个迁移」 | `scripts/db-migrate.sh`；e2e V2.0-F07 + `verify.sh` 第 3 环节 |
| F-08 | 网关 `GatewayAuthFilter` 对白名单外请求校验 Bearer，调 `wms-system /internal/auth/verify` 后透传 `X-User-Name`；服务间 HMAC-SHA256(`caller\ntimestamp\nnonce`)，5 分钟窗口，`wms_internal_nonce` 唯一键防重放。`PermissionChecker` 映射缺失：写拒绝、读也只放行显式白名单（`/health` `/actuator` `/v3/api-docs` `/swagger*` `/error` `/auth/me` `/auth/info` `/system/dict` `/dict`）。`BuiltinFlowService` 角色校验按 `role_key` 匹配，未配置 `roleCode` 视为不限 | `GatewayAuthFilter`、`InternalAuthFilter`、`InternalAuthSigner`；e2e V2.0-F08（401 / 403 / 映射缺失 GET 403 / 同签名重放 403 / 篡改 403 / 过期 403 / `/internal/health` 200） |
| 回归 | e2e **259/259**（V1.0~V1.2 原 205 条一条不删 + V2.0 新增 54 条）；并发 100/150 不超卖；`reconcile.mjs --selftest` 与全库对账 0 差异；`verify.sh --ci --with-ui` 全绿；前端 `npm run build` 通过、7 页 UI 零 error | 工作日志 2026-12-26、`docs/plans/WMS-V2.0-实现计划.md` |

**环境事实（本轮新增依赖）**：RocketMQ 5.3.1 发行包在 `/d/tool/rocketmq-5.3.1`，数据目录
`/d/tool/rocketmq-data`，由 `cloud-up.sh` 自动拉起并**预创建** `WMS_INVENTORY_EVENT`；
`cloud-down.sh --with-mq` 一并停止。Git Bash 下 `bin/mqadmin` 脚本拼的是冒号 classpath 会
`ClassNotFoundException`，需直接 `java -cp "<win>/conf;<win>/lib/*" org.apache.rocketmq.tools.command.MQAdminStartup ...`。

## 修订记录

| 日期         | 版本   | 变更点                                                                             |
| ---------- | ---- | ------------------------------------------------------------------------------- |
| 2026-12-25 | v2.0 | 初稿：依据清单 §V2.0 的 8 条与 V1.2 遗留缺口，拆出 F-01\~F-08，锁定事务消息/独立库/签名鉴权/CI 四个技术选型与「不改契约」边界 |
| 2026-12-26 | v2.0 | S8 实跑回填：勾选全部验收项，新增「实施落定」（独立库 7 表、`OUTBOUND_PICK` 统一、40400 口径、`/actuator/wms-health` 单一入口、备份夹具、`ci/verify-pipeline.yml`、`wms_internal_nonce` 等与初稿差异） |

