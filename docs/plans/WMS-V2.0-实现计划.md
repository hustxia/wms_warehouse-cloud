# WMS V2.0 生产可用 实现计划与执行记录

> 日期：2026-12-26　关联需求：`docs/requirements/WMS-V2.0-生产可用-需求.md`（v2.0，已回填实施落定）
> 原则：不加业务功能；业务端点契约、前端页面结构不动；未获用户明示不 commit（改动保留在工作区）。

## 一、任务拆解（S0~S9）

| 阶段 | 内容 | 状态 |
|---|---|---|
| S0 检索 | 坑库（`微服务拆分.md` #15/#16、`environment` 等）、`WMS-V1.2` 实现计划与 e2e 基线（205 条） | 完成 |
| S1 需求 | `WMS-V2.0-生产可用-需求.md` 已确认：全量 8 项、RocketMQ 事务消息、只拆库存域、DDL 允许（幂等 SQL） | 完成 |
| S2 数据模型 | `docs/sql/V2.0__wms_inventory_split.sql`（独立库 7 表 + request_log 副本 + `wms_mq_consume_log` + `schema_version` + `wms_mq_message` + `wms_mq_dead_letter` + `wms_internal_nonce`）；`db-migrate.sh` 数据搬迁 + 清旧表；`db-init.sh` 末尾自动迁移 | 完成 |
| S3 功能点 | F-01 事务消息（入库上架 / 出库拣货 / 波次确认）；F-02 双数据源 `@DS("inv")`；F-03 台账/重放端点；F-04 traceId + 健康聚合 + 指标；F-05 备份/恢复/演练脚本；F-06 CI + `verify.sh --ci`；F-07 迁移版本化；F-08 网关统一鉴权 + 服务间 HMAC 签名 + 权限缺省拒绝 | 完成 |
| S4 UI | 不改前端页面结构；`wms_biz.js` 仅透传错误文案（既有） | 无需改动 |
| S5 接口 | 业务端点路径与 `Result` 包装不变；`putaway/pick/confirmTask` 增量返回 `data.inventorySync`；新增运维端点仅 `/internal/**` 与 `/actuator/wms-health` | 完成 |
| S6 后端 | 7 模块 `mvn clean package -DskipTests` 通过（不用 `-o`，见坑库） | 完成 |
| S7 前端 | `npm run build` 通过；7 个业务页真浏览器走查 7/7 零 error | 完成 |
| S8 验证 | e2e 259/259、`reconcile.mjs --selftest` + 全库对账 0 差异、`verify.sh --ci --skip-build --with-ui` 12 环节 PASS（269s）、备份演练 PASS、负向验证 PASS | 完成 |
| S9 沉淀 | README V2.0 章、需求实施落定、本文件、坑库/知识库/项目速查/工作日志 | 完成 |

## 二、关键改造清单（文件级）

| 文件 | 改动 |
|---|---|
| `wms-common/.../mq/{InventoryEvent,InventoryEventPublisher,MqLedgerService,MqProperties,MqConst,WmsMqMessage,WmsMqMessageMapper,WmsMqDeadLetter,WmsMqDeadLetterMapper}.java` | 事务消息事件契约、生产者三段式、台账（状态机 `SENT→CONSUMED/FAILED→DEAD` + `FALLBACK`）、死信 |
| `wms-common/.../auth/{InternalAuthSigner,InternalAuthFilter}.java` | 服务间 HMAC-SHA256 签名与验签（5 分钟窗口、nonce 唯一键防重放、常量时间比较） |
| `wms-common/.../trace/{TraceContext,TraceIdFilter,TraceFeignInterceptor}.java` | MDC traceId、Feign/MQ 透传 |
| `wms-inventory/.../mq/{InventoryEventApplier,InventoryEventConsumer}.java` | `@DS("inv")` 消费应用（`INBOUND_INCREASE`/`OUTBOUND_PICK`）、消费幂等、重试与死信落表 |
| `wms-inventory/.../controller/{InternalOpsController,WmsHealthAggregateController}.java` | `/internal/mq/messages`、`/internal/mq/replay/{eventId}`、`/internal/monitor/metrics`、`/actuator/wms-health` |
| `wms-inventory/.../service/InventoryMonitorService.java` | 恒等式偏离数按五元业务键取最近流水比对（`wms_inventory_txn` 无 `inventory_id` 列） |
| `wms-inbound/.../service/impl/WmsInboundBizServiceImpl.java` | 上架改为事务消息发布 + `TransactionTemplate` 本地事务 + `recordSent` + 有界等待 `inventorySync`；MQ 关闭时回落 Feign |
| `wms-outbound/.../service/impl/{WmsOutboundBizServiceImpl,WmsWaveBizServiceImpl}.java` | 拣货 / 波次任务确认同上；事件类型统一 `OUTBOUND_PICK`，消费端复用 `InventoryAllocationService.pick` |
| `wms-gateway/.../{GatewayAuthFilter,GatewayInternalSigner,GatewayWebClientConfig,GatewayTraceFilter}.java` | 网关统一鉴权（白名单外无 Bearer→401，调 `wms-system /internal/auth/verify`，透传 `X-User-Name`）；traceId 入口与响应头补齐（`beforeCommit` 缺失才补，避免与下游回显拼成 `a, a`） |
| `wms-system/.../InternalAuthController.java` | `/internal/auth/verify` 会话校验 |
| `wms-{inbound,outbound,inventory}/.../client/InternalCallConfig.java` | 内部调用拦截器统一带签名头 |
| `scripts/{cloud-up.sh,cloud-down.sh}` | RocketMQ NameServer/Broker 拉起与预创建 topic、`--with-mq` 停止 |
| `scripts/{db-backup.sh,db-restore.sh,backup-drill.sh}` | 双库单 dump + SHA256SUMS；恢复校验；演练自带夹具（`id=91010`） |
| `scripts/{db-migrate.sh,db-init.sh}` | 版本化迁移（`schema_version`）、数据搬迁剔除生成列、清主库旧库存表；`db-init.sh` 末尾调用迁移 |
| `scripts/verify.sh` | 9 环节门禁：编译→双库体检→迁移幂等→健康聚合→网关/401 边界→e2e→对账→前端 build(+UI)→备份演练；`--ci` = 全量 + 备份演练 + 负向验证 |
| `ci/verify-pipeline.yml` | CI 流水线（prepare / build / verify），仓库无远端故放 `ci/`，GitLab 侧一行 `include` 接入 |
| `scripts/{e2e-cloud.mjs,reconcile.mjs}` | 库存域表名自动限定 `qualifyInv()`；签名头 `internalHeaders()`；e2e 新增 V2.0 段 54 条断言（共 259） |
| `wms-inventory/.../controller/InternalOpsController.java` | 重放不存在的 eventId 统一返回业务码 40400（`BizCode.NOT_FOUND`），令牌无效仍 403 |

## 三、与实施过程中踩到的坑（均已写入坑库）

1. **RocketMQ 首次发送才自动建 topic → 消费端 rebalance 晚 ~10s**，`awaitConsumed` 超时降级、
   e2e 在消费完成前查库直接判失败。修法：`cloud-up.sh` 在 Broker 就绪后预创建 `WMS_INVENTORY_EVENT`
   （直接 `java -cp "<win>/conf;<win>/lib/*" ...MQAdminStartup updateTopic`，Git Bash 下 `bin/mqadmin`
   的冒号 classpath 会 `ClassNotFound`）。
2. **`mvn -o` 在本地仓库报依赖 "has not been downloaded"**：`_remote.repositories` 标记与离线校验不匹配；
   去掉 `-o` 联网解析即可（`verify.sh` 已改）。
3. **`wms_inventory_txn` 没有 `inventory_id` 列**：`identityViolations` SQL 与 `backup-drill.sh`
   都曾按它关联。统一改为五元业务键（warehouse/owner/sku/location/batch）+ `MAX(id)` 取最近流水。
4. **e2e 的 `qualifyInv()` 会改写 SQL 字符串字面量里的 `wms_inventory`**：查 `information_schema`
   的库名/表名断言改用裸 SQL 辅助函数 `sqlRawObjects/sqlRawOne`。
5. **网关与下游都写 `X-Trace-Id` 响应头 → 值变成 `a, a`**：网关改在 `beforeCommit` 里「缺失才补」。
6. **备份演练依赖「有流水的库存」**：e2e 结束会清掉演示流水，干净库上演练失败；改为脚本自带夹具
   （备份包含它、恢复后清理），可重复执行。

## 四、实跑证据（2026-12-26）

- 编译：`mvn clean package -DskipTests` 7 模块 BUILD SUCCESS；`mvn -pl wms-gateway package -DskipTests`、
  `mvn -pl wms-inventory -am package -DskipTests` 单独重建均成功。
- 启动：`cloud-up.sh` 拉起 RocketMQ（9876/10911 监听，`topic ready`）+ Nacos + 6 服务 + 前端 9040；
  `wms-inventory` 启动日志 `dynamic-datasource initial loaded [2] datasource,primary datasource named [master]`。
- 健康聚合：`GET http://127.0.0.1:8145/actuator/wms-health` →
  `{"status":"UP","inventory":{"dbUp":true,"identityViolations":0,...},"mq":{"consumerUp":true,"enabled":true,"dead":0,"sentBacklog":0,...}}`。
- e2e：`node scripts/e2e-cloud.mjs` → **259/259 断言通过**，V1.0~V1.2 原 205 条全部保留。
- 迁移幂等：`bash scripts/db-migrate.sh` 重跑 → 「本次执行 0 个迁移」，`schema_version` 5 条，
  主库残留库存域表 0，库存库 9 张表。
- 门禁：`bash scripts/verify.sh --ci --skip-build --with-ui` → 12 个环节 PASS，耗时 269s，
  含 UI 7/7 页 12 张截图、备份演练 `BACKUP DRILL PASS`、负向验证 PASS，末行 `VERIFY PASS`。
- 对账：`node scripts/reconcile.mjs --selftest` → 造差异 57/50 → 冲销（幂等回放）→ 0 差异；
  `node scripts/reconcile.mjs` → 0 条差异。

## 五、遗留与后续

- 提交：等用户明示后再 commit/push；发布克隆 `gh_boost/wms_warehouse-cloud` 同步时注意稀疏检出需 `git add --sparse`。
- F-03 的真实 16 次 broker 重投链路未放进 e2e（用合成 FAILED/死信行验证重放语义与幂等），
  后续若要端到端覆盖可加一个仅测试环境开启的故障注入开关。
- `backups/` 目录已加入 `.gitignore`，演练产物只留本地。
