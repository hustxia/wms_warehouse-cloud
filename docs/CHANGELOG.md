# 版本演进与更新记录

> 从 README 剥离的完整实现细节、取舍与验证记录。README 仅保留精简里程碑表与文档索引。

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
| V5.3 | 2026-12-31 | 作业补缺与审批挂载 | 主库新增 13 表（调拨申请/货主调拨/补货/下架/库位整理+明细/波次模板/拣货合并/盲收/异常升级规则+记录/仓库授权/字段审计）+ 出库单审核四列（`audit_status/audit_by/audit_at/audit_remark`）；可选出库审核节点（待审/被拒不可分配）、调拨申请审批即挂载 V4.1 调拨单、库位整理建议→确认移库、PDA 盲收（响应无数量字段）与移动退货/补货、仓库数据权限 `sys_user_warehouse`（写越权 40001/查越权 403/实时生效）、字段级审计只追加、差错率三来源口径、异常超时升级通知；`V53ApiPerms` fail-closed（含 `wms:v5:pda`）；前端「作业补缺」三页 |
| V5.4 | 2026-12-31 | 增值服务与组合加工 | `wms_inventory` 补 `owner_type` 并扩 `uk_inv`，主库新增 6 表（增值工单/耗料/收费、越库任务、寄售台账、MES 日志）；增值工单状态机与出库完工门禁、贴标换标/组套拆套/称重耗料与三口径计费、越库虚拟通道 `location_id=0` 与直通集货位（一进一出最终归零）、寄售 SQL 层隔离普通可用量与 FEFO、生产入出库独立单类型、MES 领退料双幂等、`V54ApiPerms` 三族 fail-closed；前端「增值与加工」三页 |
| V5.5 | 2027-01-01 | 对外集成与通知通道 | ERP/OMS/TMS/SRM/电商/门店/SOAP 七族独立适配层、统一推送与三层幂等（requestId / 外部单号映射 / payloadHash）、状态回传 PULL/ACK/重投、邮件短信模拟通道与三通道下发、退供应商与退客户出库；`V55ApiPerms` fail-closed；前端「对外集成」三页；按 V5.4 示范口径以模拟通道交付（309/309 接口 + 49/49 UI 断言） |
| V5.6 | 2027-01-01 | 行业扩展与硬件 | 设备档案与 `wms_printer.device_id` 关联、模拟工时与利用率、语音/PTL/RFID/称重/播种模拟作业、2D 库位图与大屏只读、冷链温控与超标告警、危化资质分区与禁忌矩阵、归档只读登记与报表目录；`V56ApiPerms` fail-closed；前端「行业与硬件」三页；模拟口径独立验收不进主线（176/176 接口 + 63/63 UI 断言） |
| V6.0 | 2027-01-01 | 规则引擎与策略可配置 | 6 张策略表列转行零 DDL、12 条策略可配置、FIFO/FEFO 双策略同脚本切换与分配、拣货路径人工覆盖留痕、波次/合并/拆单/承运商/库位/补货/优先级规则执行侧、决策留痕只追加、阶梯计费累进与满量单价试算；`V60ApiPerms` fail-closed；前端「规则引擎」三页（328/328 接口 + 43/43 UI 断言） |
| V6.1 | 2027-01-02 | 一致性对账与差异工单闭环 | 5 张主库表（对账任务/差异工单/冲销单/只追加复核/在库快照）；四维恒等式扫描、干净基线快照、五态工单与双人复核、冲销必经 `InventoryCoreService`、占用漂移零库存写入核验；`V61ApiPerms` fail-closed；前端「一致性对账」三页（357/357 接口 + 84/84 UI 断言） |
| V6.2 | 2027-01-02 | 可观测性与运维韧性 | 4 张主库表（链路跨度/慢 SQL/死信重放/告警静默）；链路树还原、慢 SQL 阈值与 TopN、死信幂等重放、告警状态机与静默窗口、健康分与只追加处置工单；`V62ApiPerms` fail-closed；前端「可观测性与运维」三页（442/442 接口 + 74/74 UI 断言，全程零库存数量写入） |
| V7.0 | 2027-01-02 | 经营分析与开放平台治理 | 5 张主库表（指标快照/报表订阅/密钥轮换历史/限流策略/SLA 统计）；7 项统一指标字典（单一库存口径）、幂等快照重算与多维看板、订阅模拟异步生成、密钥轮换与宽限期、限流策略热更新零 DDL、`*`/前缀策略优先级评分与 SLA；`V70ApiPerms` fail-closed；前端「经营分析与开放平台」三页（400/400 接口 + 69/69 UI 断言） |
| V7.1 | 2027-01-02 | 入库补强 · 出库履约 · 库存健康度 | 11 张主库表（容差规则/决策日志/收货差异/上架覆盖、承诺时效/时效口径/超时日志/短拣补拣/缺货关闭、健康度日快照/补货建议）；容差 SKU 与供应商同时命中取更严格者、只追加决策日志、差异 `OPEN→HANDLED→CLOSED`；承诺时效最小口径命中与 `NORMAL→AT_RISK→BREACHED`、补拣 `CREATED→ASSIGNED→DONE` 与缺货关闭不改订单状态；健康度评分/日快照与补货建议闭环（只生成 `CREATED` 补货任务）；三族权限 fail-closed；前端入库四页/出库三页/库存三页（424/424 接口 + 53/53 UI 断言，全程零库存数量写入） |
| V8.0 | 2027-01-02 | 维度收口：多组织 / 包装换算 / SN 规则 | `wms_org` 补列、`sys_user_org`、`wms_sku_pack_conv`、`wms_sn_rule`；单层组织与按 org fail-closed、`/internal/org/scope` HMAC 签名、包装换算三档兜底（SKU 专属→SKU 0 通用→包装单位）且主数据与入库侧同口径、MOD10/MOD0 SN 规则与生成/分配/校验（少扫多扫重复未登记串 SKU 全拦截）；前端三页（201/201 接口断言，零库存数量写入） |
| V8.1 | 2027-01-02 | 单据级追溯 | 零 DDL；入库 5 节点 / 出库 6 节点只读聚合、时间窗默认 90 天硬上限 180 天、空集语义避免越权探测、流水分页新增 `refOrderNo`/`txnType` 精确过滤；补齐 `wms:v8.1:inbound`/`wms:v8.1:outbound` 按钮权限种子；前端一页（103/103 接口断言，`readOnly=true`、零库存写入） |
| V8.2 | 2027-01-02 | 盘点差异审核闭环 | `wms_stocktake_diff_reason`/`wms_stocktake_diff`/`wms_stocktake_adjust` + 审批流 `wms_stocktake_diff`；原因码字典、差异行快照、提交/通过/驳回状态机与审批轨迹、`40821` 未审拦截、旧 `confirm` 守门、解冻后经 `InventoryCoreService` 生成调整单并写 `ADJUST` 流水、报表 `dimension=REASON` 与 `summary.diffRate`；前端两页（127/127 接口 + 64/64 V8 UI 断言；审核只改状态、调账才动库存） |

## 实现细节（按版本）

> 以下为实现细节、取舍说明与历史记录，按版本顺序排列；只关心上手的读者可以跳过直接看「文档导航」。

## 业务闭环（V1.0，2026-11-07 从单体迁移）

> 版本路线图：[`docs/WMS-版本路线图.md`](./WMS-版本路线图.md)（V1.0 基线 → V1.1 可信闭环 → V1.2 作业补全 → V2.0 生产可用 → V3.1 条码与 PDA 在线作业）。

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

## V5.3 作业补缺与审批挂载（2026-12-31）

需求见 `docs/requirements/WMS-V5.3-作业补缺与审批挂载-需求.md`，计划见 `docs/plans/WMS-V5.3-实现计划.md`，设计与验证记录见 `docs/design/WMS-V5.3-作业补缺与审批挂载-设计.md`，效果图见 `docs/design/ui/WMS-V5.3-作业补缺.html`。

- 新增迁移 `docs/sql/V5.3__operation_gap_audit.sql`：主库 13 张新表——调拨申请 `wms_transfer_apply`、货主调拨 `wms_owner_transfer`、补货任务 `wms_replenish_task`、下架任务 `wms_off_shelf_task`、库位整理 `wms_loc_clean_order` + `wms_loc_clean_item`、波次模板 `wms_wave_template`、拣货合并 `wms_pick_merge`、盲收 `wms_blind_receive`、异常升级 `wms_escalation_rule` + `wms_escalation_log`、仓库授权 `sys_user_warehouse`、字段审计 `wms_data_audit_log`；出库单补 4 列 `audit_status`（默认 `APPROVED`，存量直通）/ `audit_by` / `audit_at` / `audit_remark`；主库表数 80 → 93。种子含菜单 500701~500703（`wms:v5:ops` / `wms:v5:audit`）与 500704（`wms:v5:pda`，type=2 纯权限项不挂菜单）授 role 2/3/4、`wms_escalation_rule` 两条示例规则、operator1/manager1 货主范围 1001（`sys_user_owner` 530205/530206）、仓库授权示例行；幂等重跑 0 变更。
- 库存侧（`/wms_inventory/v53/**`，`V53OpsService` 默认主库、不加 `@Transactional`，写库存一律经 `InventoryCoreService`，读库存库表显式 `wms_inventory.` 前缀）：`meta`（货主/仓库/授权仓范围/SKU/库位）；调拨申请 `create→submit→approve/reject/cancel`（仅 `CREATED` 可提交、仅 `SUBMITTED` 可审批，通过即调 V4.1 `create+approve` 挂载 APPROVED 调拨单并回写 `transfer_id/transfer_no`）；货主调拨（同仓同库位同批次跨货主，两货主总量守恒，写 `OWNER_TRANSFER_OUT/IN` 两条流水）；补货/下架（创建 `CREATED`，执行一出一进写 `REPLENISH_OUT/IN`、`OFF_SHELF_OUT/IN`，取消不动库存）；库位整理（按 SKU×批次生成建议明细 `CREATED`，确认逐条搬移置 `CONFIRMED`，取消不动）；拣货合并（候选同库位+同批次+同 SKU 待拣 ≥2 张，生成 `OPEN` 合并单记录 `task_ids/order_nos`，源任务全 DONE 才可 `finish`，可 `cancel`）；盲收 PDA（查单响应 JSON 不含任何数量字段，提交按实收写记录与流水，治理侧分页带 `expectedQty` 对照）；PDA 移动退货/补货（复用 V5.1 内核与校验）；仓库数据权限守卫 `WarehouseScopeGuard`（无登录/管理员直通，写越权 40001、查越权 403、列表自动收窄）；字段级审计分页（`biz_type/biz_no/field_name` 筛选）；差错率 `GET /v53/report/error-rate`（异常单 + PDA 复核失败 + 已拣小于订单量，三来源与 SQL 口径一致、`total` 守恒、不带仓收窄为授权仓）；异常升级规则保存/分页/`run`（超时未闭环异常单按规则只升一次，写升级记录 + 站内通知 `receiver=role`）；仓库授权 list/save/revoke 仅管理员。
- 出库侧（`/wms_outbound_order/v53/**`、`/wms_wave/v53/**`）：审核分页/提交审核/审核（`submit` 仅 `CREATED+APPROVED` → `PENDING`，`audit` 仅 `PENDING` → `APPROVED/REJECTED`，审核人写 `audit_by`；分配入口加审核守卫：`PENDING`/`REJECTED` 拒 40001）；波次模板分页/保存/软删（编码唯一、`maxOrders ≥ 1`、`releaseMode` 枚举）与按模板生成波次（选模板仓 `ALLOCATED` 单按单号升序取前 `maxOrders` 张，生成 `wms_wave(RELEASED)` + 每切片拣货任务，单转 `PICKING`）。
- 主数据侧：`V52MasterService.persist()` 更新分支写字段级审计（对比旧行逐字段写 `wms_data_audit_log`，BigDecimal 归一化、null→空串、截断 500、同值不写、新增不写、写失败不阻断主流程）。
- 权限：`V53ApiPerms` 映射 `/wms_inventory/v53/**`（ops/audit/pda 三族）、`/wms_outbound_order/v53/**` 与 `/wms_wave/v53/**`（ops），未注册端点普通用户 403（fail-closed）。
- 前端同仓 `wms-web/` 新增「作业补缺」业务域 3 页：审批与审核（`/v53/approval`）、库内作业（`/v53/ops`）、审计与配置（`/v53/audit`），API 与枚举唯一来源 `src/api/wms_v53.js`（状态字典 + `labelOf/typeOf`，写端点统一 `newRequestId` 幂等键）。
- 验证：`e2e-v53.mjs` **740/740**、`e2e-v53-ui.mjs` **129/129**、`ui-check-pages.mjs` **28/28 页 33 张截图**、`verify.sh --ci --skip-build --with-ui` **18 环节全绿**（耗时 1147s，`docs/evidence/v5.3/`）。
- 实测修复：`wms_outbound_order.update_by` 为存量 `bigint`（审核 UPDATE 去掉 `update_by = operator()` 改写 `audit_by`）；`wms_blind_receive` 无 `deleted` 列（分页条件改 `WHERE 1 = 1`）；`V53OpsService` 读库存库退货表补 `wms_inventory.` 前缀；`WmsWaveBizService.generate` 不返回 `waveType`（`V53WaveService.generateByTemplate` 回填）；种子补 `wms:v5:pda` 权限点与 operator1/manager1 货主授权；e2e 断言按 4 位 DECIMAL、真实单号前缀（`OF`/`PM`）、多行定位与按规则限定通知数修正。

## V5.4 增值服务与组合加工（2026-12-31）

需求见 `docs/requirements/WMS-V5.4-增值服务与组合加工-需求.md`（含门槛证据：无真实客户合同/对接文档，按排期 §2.3/§3 示范业务口径落地），计划见 `docs/plans/WMS-V5.4-实现计划.md`，设计与验证记录见 `docs/design/WMS-V5.4-增值服务与组合加工-设计.md`，效果图见 `docs/design/ui/WMS-V5.4-增值与加工.html`。

- 新增迁移 `docs/sql/V5.4__vas_crossdock_consignment.sql`（幂等重跑 0 变更，主库表数 93 → 99，库存库 16 表）：`wms_inventory` 补 `owner_type VARCHAR(24) NOT NULL DEFAULT 'OWNED'`，`uk_inv` 扩为 `(warehouse_id, owner_id, sku_id, location_id, batch_no, owner_type)`；主库新增 `wms_vas_work_order`/`wms_vas_material`/`wms_vas_charge`/`wms_crossdock_task`/`wms_consignment_ledger`/`wms_mes_material_log`，其中 `wms_vas_charge`/`wms_consignment_ledger`/`wms_mes_material_log` **只追加无 `deleted` 列**。种子含菜单 500801~500803（`wms:v5:vas`/`wms:v5:crossdock`/`wms:v5:consignment`）授 role 2/3/4。
- 后端 `/wms_inventory/v54/**` 21 端点（`V54OpsService` + `V54Controller`，**不加 `@DS`/`@Transactional`**，默认主库；写库存全部经 `InventoryCoreService`，读库存库表显式 `wms_inventory.` 前缀）：`InventoryKey` 增 `ownerType` 并保留 7 参构造兼容历史调用；`WmsInventoryMapper` 在 `selectAvailableForFefo`/`allocate`/`lockQty` SQL 层排除 `CONSIGNMENT`（不改 `qty_available` 生成列，零历史回归）。
- 增值工单：`CREATED → IN_PROGRESS → DONE`，`CREATED|IN_PROGRESS → CANCELLED`，条件 UPDATE 影响行数=1；`ref_order_no` 关联出库单，存在未完工工单时 `WmsOutboundBizServiceImpl` 分配入口拒 40001；完工耗料写 `VAS_MATERIAL_OUT`，组套 KIT `plan_qty×kit_ratio` 扣原料 `KIT_OUT` + `plan_qty` 增成品 `KIT_IN`，拆套 UNPACK 反向；计价只追加 `wms_vas_charge`（PIECE `plan_qty×单价`，HOUR `labor_hours×单价`，WEIGHT `首重单价 + ceil(max(0, 实重 − 首重)) × 续重单价`）。
- 越库与直通：`CROSS_DOCK` 用虚拟通道 `location_id = 0` 经 `InventoryCoreService` 写一进一出（`CROSS_DOCK_IN/OUT`），不落真实库位；`FLOW_THROUGH` 必须指定真实集货位 `staging_location_id`（`FLOW_THROUGH_IN/OUT`）；两类任务最终库存行 `qty_on_hand = 0`，`reconcile.mjs` 0 差异；取消不改库存。
- 寄售 / VMI：`owner_type='CONSIGNMENT'` 独立库存行 + 只追加台账 `wms_consignment_ledger`；寄售查询 `normalAvailable = 0`、`consignmentQty = qtyOnHand`；FEFO/分配/冻结排除寄售行，直接传寄售库存 ID 分配拒 40001；本版不做寄售结算清分与转自有。
- 生产与 MES：`PRODUCE_IN`/`PRODUCE_ISSUE` 独立单类型不污染 `PURCHASE`/`SALES` 统计；`/mes/material` 仅 `ISSUE/RETURN` 不做排程，按 `mes_no+action` 与 `request_id` 双幂等，重复推送返回 `replayed: true`。
- 权限：`V54ApiPerms` fail-closed 映射三族端点，未注册端点普通用户 HTTP 403；`OwnerScopeGuard`/`WarehouseScopeGuard` 写越权 40001、查越权 403。
- 前端同仓 `wms-web/` 新增「增值与加工」业务域 3 页：`views/v54/{vas,crossdock,consignment}.vue` + `api/wms_v54.js`（枚举与 API 唯一真源；写端点统一 `requestId`，响应解包必须先 `Promise.resolve` 再取 `.data`），`router/menu-groups.js` 页面数 28 → 31。
- 验证：`e2e-v54.mjs` **305/305**、`e2e-v54-ui.mjs` **86/86**、`ui-check-pages.mjs` **31/31 页 36 张截图**、`reconcile.mjs` **0 条差异**、`verify.sh --ci --skip-build --with-ui` **19 环节全绿**（耗时 2206s，`docs/evidence/v5.4/`）。
- 实测修复：`V54OpsService.vasCreate` lambda 捕获可变 `firstWeight` 编译失败（补 `final firstWeightValue`）；`applyVasInventory` 读取 `rows()` 返回的 camelCase 键误用 snake_case 触发 500 NPE；`wms-web/src/api/wms_v54.js` 把 `unwrap` 套在 Promise 上导致三页静默空表（改 `Promise.resolve(...).then(r => r.data || r)`）；脚本库存表标量查询绕过 `qualifyInv`/`-N` 报 1146/NaN。

## V6.1 一致性对账与差异工单闭环（2027-01-02）

需求 `docs/requirements/WMS-V6.1-一致性对账与差异工单闭环-需求.md`、计划 `docs/plans/WMS-V6.1-一致性对账与差异工单闭环-实现计划.md`、迁移 `docs/sql/V6.1__reconcile_closure.sql`。

- 主库新增 5 表（`wms_reconcile_run`/`wms_reconcile_diff`/`wms_reconcile_adjust`/`wms_reconcile_review`/`wms_inventory_snapshot`），菜单 611101~611103 授 role 2/3/4；`wms_reconcile_review` 只追加无 `deleted` 列。
- `/wms_inventory/v61/**` 20 端点（`V61ReconcileService` + `V61Controller`，不加 `@DS`/`@Transactional`；写库存全经 `InventoryCoreService`），`V61ApiPerms` 三族 fail-closed，`OwnerScopeGuard`/`WarehouseScopeGuard` 查越权 403、写越权 40001。
- 核心口径：`qty_available` 生成列恒等式使 `identityGap` 恒为 0，在库偏离时不重复计可用量偏差；占用/冻结漂移只与 `diff_count=0 AND status='FINISHED'` 的干净基线快照对比；流水视角账面量锚定流水链末端 `qty_after`，不用 `baseline + SUM(qty_change)`；冲销必经双人复核（`operator1 → manager1`，提交人与复核人不得相同），占用漂移修复后走 `ADJUST_CHECK` 零库存写入核验。
- 前端 `views/v61/{run,diff,adjust}.vue` + `api/wms_v61.js` 三页，五态中文穷举在页面可见；验证：`e2e-v61-reconcile.mjs` **357/357**、`e2e-v61-reconcile-ui.mjs` **84/84**。
- 实测修复：迁移种子误写不存在的 `remark` 列（1054）、生成列恒等式重复计差、旧演示流水污染全库恒等式断言、缺少 `requestId` 误传、DECIMAL `-7.000` 字符串比较、`statsTrend` 漏仓库货主过滤、运行中 jar 锁 `target/*.jar` 须按 `netstat` 端口停服。

## V6.2 可观测性与运维韧性（2027-01-02）

需求/计划见 `docs/requirements|docs/plans` 对应 V6.2 文档，迁移 `docs/sql/V6.2__observability.sql`。

- 主库新增 4 表（`wms_trace_span`/`wms_slow_sql_log`/`wms_dlq_replay`/`wms_alert_silence`），菜单 621101~621103；`/wms_inventory/v62/**` 28 端点（`V62ObservabilityService` + `V62Controller`），`V62ApiPerms` 三族 fail-closed。
- 链路树与慢 SQL TopN 阈值（阈值写 `sys_dict_data`）、死信幂等重放与只追加审计、告警状态机与静默窗口生效判定、健康分与只追加处置工单、只读 CSV；全程零库存数量写入。
- 前端 `views/v62/{trace,dlq,alert}.vue` + `api/wms_v62.js` 三页；验证：`e2e-v62-observability.mjs` **442/442**、`e2e-v62-observability-ui.mjs` **74/74**。
- 实测修复：`wms_alert_rule` 无 `owner_id` 改用 `0 AS rule_owner_id` 与参数化过滤；`traceId+spanId` 重复登记补业务校验；`assertWriteScope` 改 `Long` 避免 null 拆箱 NPE；`sys_dict_data.create_by` 为 bigint 移除字符串写入；`queryInt` 改 `queryForList` 避免空结果异常；`messageNo` 精确匹配；查询端点补范围守卫。

## V7.0 经营分析与开放平台治理（2027-01-02）

需求/计划见 `docs/requirements|docs/plans` 对应 V7.0 文档，迁移 `docs/sql/V7.0__analytics_openapi.sql`。

- 主库新增 5 表（`wms_metric_snapshot`/`wms_analytics_subscription`/`wms_open_key_history`/`wms_open_rate_policy`/`wms_open_sla_stat`），菜单 701101~701103；`/wms_inventory/v70/**` 21 端点（`V70AnalyticsService` + `V70Controller`），`V70ApiPerms` 三族 fail-closed。
- 7 项指标统一取自 `wms_inventory.wms_inventory_txn` 与在库快照，快照按 `(stat_date, warehouse_id, owner_id, metric_code)` 唯一键幂等重算；报表订阅模拟异步生成；开放 API 密钥轮换（历史只追加、掩码不回显、宽限期）、限流策略热更新零 DDL、SLA 达成率与应用健康分；只读库存口径。
- 前端 `views/v70/{metrics,subscription,openapi}.vue` + `api/wms_v70.js` 三页；验证：`e2e-v70-analytics.mjs` **400/400**、`e2e-v70-analytics-ui.mjs` **69/69**。
- 实测修复：指标公式补齐 schema 表名；查询端点补范围守卫；限流生效策略评分初值 `best=-1` 导致通配 `*` 得分 `0-priority < -1` 永不命中（改 `Integer.MIN_VALUE` + `(exact?100000:0)+(999-priority)`）；e2e 改用专用夹具仓库货主 `791001` 避免与 seed 存量库存混算，固定快照移至前一日避免撞唯一键，回放复用同一 `requestId`。

## V7.1 入库补强 · 出库履约 · 库存健康度（2027-01-02）

需求/设计/计划见 `docs/requirements|docs/design|docs/plans` 对应 V7.1 文档，迁移 `docs/sql/V7.1__{inbound_receipt_tolerance,outbound_sla_repick,inventory_health_replenish}.sql`。

- 主库新增 11 表与 10 条菜单（710501~710504 / 721101~721103 / 730021~730023），43 个端点分三域落 `wms-inbound` / `wms-outbound` / `wms-inventory`，权限 `V71InboundApiPerms` / `V71OutboundApiPerms` / `V71ApiPerms` fail-closed。
- 入库域：容差规则按 `block=1` 优先、容差和更小者优先取严；预期量/累计实收/建议库位一律后端按入库单明细回显；决策日志只追加；差异 `OPEN→HANDLED→CLOSED`（含 `OPEN→CLOSED` 直接闭环）；上架覆盖必填原因且不改既有库存核心写入链路。
- 出库域：承诺时效 `baseTime + MIN(命中规则 promise_minutes)`，剩余分钟 `≤ at_risk_minutes` 判 `AT_RISK`、`≤ 0` 判 `BREACHED` 并只追加超时日志；短拣补拣 `CREATED→ASSIGNED→DONE`、`CREATED/ASSIGNED→CANCELLED`；缺货关闭只追加 `wms_stockout_close`、补拣置 `CANCELLED`、订单行可选置 `PARTIAL`，出库单状态一行不改。
- 库存域：健康度 `score = 100 - 呆滞扣分 - 临期扣分 - 周转扣分 - 账实扣分`，口径写入 `caliber` 保证历史快照不漂移；只读 `wms_inventory.wms_inventory` / `wms_inventory.wms_inventory_txn` 与 `wms_reconcile_diff`；补货建议 `safetyStock = ceil(近N天出库量/N) × safetyDays`，确认只调用 `V53OpsService.insertReplenishTask` 生成 `CREATED` 补货任务，不执行补货、不改库存数量。
- 前端 `views/v71_{inbound,outbound,inventory}/` 共 10 页与 2 份 `api.js`，挂接 `/v71` 路由并按 10 大业务域归组；验证：`e2e-v71-inbound.mjs` **162/162**、`e2e-v71-outbound.mjs` **144/144**、`e2e-v71-inventory.mjs` **118/118**、`e2e-v71-ui.mjs` **53/53**，页面巡检 **59/59 页 64 张截图 console 零 error**。
- 实测修复：菜单 path 冲突（出库 `/v71/fulfillment-board`、库存 `/v71/health-board`）与组件大小写；容差 `resolveRule` 从 SKU 直接优先改最严格优先；幂等回放 `stringifyIds` 防 19 位雪花 ID 精度丢失；看板 `statsSummary` 补 `diffArgs`；补拣 `allowedActions`/`allowedTargets` 动作名与目标状态分离；缺货关闭放行 `repickNo` 且 `update_by` 写 `UserContext.getUserId()`；e2e 幂等回放复用同一 `requestId`、DECIMAL 数值比较与 `source=SCORE/SHORTAGE` 口径对齐。

## V8.0 / V8.1 / V8.2 维度收口 · 单据级追溯 · 盘点差异审核（2027-01-02）

需求/设计/计划见 `docs/requirements|docs/design|docs/plans` 对应 V8 文档，迁移 `docs/sql/V8.0__org_pack_sn.sql` / `V8.1__doc_trace.sql` / `V8.2__stocktake_diff_approval.sql`。

- **V8.0 维度收口**：`wms_org` 补列、`sys_user_org`、`wms_sku_pack_conv`、`wms_sn_rule`；单层组织 `parent_id=0` 与按 org fail-closed 过滤、`/internal/org/scope` HMAC 服务间签名；包装换算 SKU 专属 → SKU 0 通用 → `wms_pack_unit` 三档兜底且主数据 `pack-conv/resolve` 与入库侧 `pack/preview` 同口径；SN 规则 MOD10/MOD0 与生成/分配/校验（少扫、多扫、重复、未登记、串 SKU、VOID、已绑他单全部拦截）。接口 e2e **201/201**，零库存数量写入。
- **V8.1 单据级追溯**：零 DDL 只读聚合既有表，入库 5 节点 / 出库 6 节点；时间窗默认 90 天硬上限 180 天、节点上限默认 500 硬上限 2000、单节点 SN 上限 100；单据不存在或越权统一返回 `code=200` + `nodeCount=0` + `emptyReason` 中文说明避免越权探测；既有流水分页新增可选 `refOrderNo`/`txnType` 精确过滤。接口 e2e **103/103**，`readOnly=true`、零库存写入。
- **V8.2 盘点差异审核闭环**：`wms_stocktake_diff_reason`/`wms_stocktake_diff`/`wms_stocktake_adjust` 三表 + 审批流 `flow_code=wms_stocktake_diff`（`status_col=approval_status`）；业务状态 `NEW/REASONED/SUBMITTED/APPROVED/REJECTED/ADJUSTED/VOID`；提交/通过/驳回只改状态与原因码（`inventoryWrites=0`），仅 `diff/adjust` 解冻后经 `InventoryCoreService` 调库存并写 `ADJUST` 流水；旧 `WmsStocktakeBizServiceImpl#confirm` 加守门 `assertLegacyConfirmAllowed` 防绕过；报表新增 `dimension=REASON` 与 `summary.diffRate`。接口 e2e **127/127**。
- 前端 `views/v80_master/` 3 页、`v81_trace/` 1 页、`v82_stocktake/` 2 页挂接 `/v80`~`/v82` 路由并按 10 大业务域归组，**菜单不带版本前缀**；V8 UI 交互 e2e **64/64**，全量页面巡检 **65/65 页 70 张截图、console 零 error**，`reconcile.mjs` 0 差异。
- 实测修复：`V80MasterService#doc/bind` 与 `V82StocktakeDiffService` 把 `bigint` 审计列 `create_by/update_by` 误写用户名字符串 → 统一写 `UserContext.getUserId()`（`submit_by`/`audit_by` 保持 `varchar` 用户名）；`idempotent()` 首次调用补 `replayed=false`；`diffAdjust` 的未审计数从 `pendingDiffCount`（含 APPROVED）拆出 `unreviewedDiffCount`，避免「审核通过永远无法生成调整单」；`V82InvBridge.adjustTxnExists` 从不存在的 `ref_no`/`inventory_id` 改为 `ref_order_no` + 库存维度键；V8.1 补齐 `wms:v8.1:inbound`/`wms:v8.1:outbound` 按钮权限种子。

## 更新记录

- 2027-01-02 V8.0 / V8.1 / V8.2 验证闭环：
  - 三份幂等迁移应用后主库 156 → **162 表**、库存库 16 表、`schema_version` 27 条，6 条菜单与角色授权同步；
  - 主线门禁接口 e2e 7602 → **8033**（+201/+103/+127），页面交互 59 → **65 页 70 张截图**（V8 UI 64/64），门禁 26 → **29 环节**；
  - 关键不变量保持：库存唯一写入口 `InventoryCoreService`、幂等先于业务校验、权限 fail-closed、雪花 ID 字符串、只追加表无 `deleted`、迁移幂等；`reconcile.mjs` 0 差异。

- 2027-01-02 V7.1 入库补强 · 出库履约 · 库存健康度：
  - 三份幂等迁移应用后主库 145 → **156 表**、库存库 16 表、`schema_version` 24 条；
  - 主线门禁接口 e2e 7178 → **7602**（+162/+144/+118），页面交互 49 → **59 页 64 张截图**（V7.1 UI 53/53），门禁 23 → **26 环节**；
  - 关键不变量保持：库存唯一写入口 `InventoryCoreService`、幂等先于业务校验、权限 fail-closed、雪花 ID 字符串、只追加表无 `deleted`、迁移幂等；`reconcile.mjs` 0 差异。

- 2027-01-02 V6.1/V6.2/V7.0 三版本并行开发与主线整合：
  - 按版本分 3 个 agent 在独立 worktree/branch 并行交付，主线串行合并 `e4e8534` / `ee0168d` / `8a7b5e6`，并串行挂接路由、菜单、页面巡检与 `verify.sh`；
  - 三份幂等迁移 `V6.1`/`V6.2`/`V7.0` 应用后主库 145 表、库存库 16 表、`schema_version` 21 条，重跑 0 变更；
  - 主线门禁接口 e2e 5979 → **7178**（+357/+442/+400），页面交互 40 → **49 页 54 张截图**（V6.1 84/84、V6.2 74/74、V7.0 69/69）；
  - 关键不变量保持：库存唯一写入口 `InventoryCoreService`、幂等先于业务校验、权限 fail-closed、雪花 ID 字符串、只追加表无 `deleted`、迁移幂等；坑库沉淀见 `D:/workspace/dev-doc/02-坑/`。
- 2026-12-31 V5.4 增值服务与组合加工：
  - 主库新增 6 表、`wms_inventory.owner_type` 扩唯一键（93 → 99 表）；菜单 500801~500803 授 role 2/3/4；
  - 新增 `/wms_inventory/v54/**` 21 端点与 `V54ApiPerms` fail-closed；出库分配入口加增值工单完工门禁；
  - 关键约定：越库虚拟通道 `location_id=0` 与直通集货位一进一出最终归零；寄售行只在 Mapper SQL 层排除、不改生成列；只追加表查询不拼 `deleted=0`；MES 领退料 `mes_no+action` 与 `request_id` 双幂等；
  - 新增 `scripts/e2e-v54.mjs`（305 断言）、`scripts/e2e-v54-ui.mjs`（86 断言），`verify.sh` 与 `ui-check-pages.mjs` 接入 V5.4（页面数 28 → 31，门禁 18 → 19 环节）；
  - 修复实测问题：lambda 捕获非 final 变量、`rows()` camelCase 键、前端 API 对 Promise 直接 `.data` 静默空表、跨库标量 SQL 漏 `qualifyInv`/`-N`。
- 2026-12-31 V5.3 作业补缺与审批挂载：
  - 主库新增 13 张表与出库单审核四列（`docs/sql/V5.3__operation_gap_audit.sql`，主库表数 80 → 93）；种子补 `wms:v5:pda` 权限项（500704，type=2）与 operator1/manager1 货主范围；
  - 新增 `/wms_inventory/v53/**`、`/wms_outbound_order/v53/**`、`/wms_wave/v53/**` 共 47 端点，`V53ApiPerms` fail-closed；
  - 关键约定：出库单默认 `audit_status=APPROVED` 直通、`PENDING/REJECTED` 不可分配；调拨申请通过即挂载 V4.1 调拨单；新表/老表审计列类型不一致（老表 `update_by` 为 bigint，写审核人用 `audit_by`）；无 `deleted` 列的表（盲收/审计/升级记录/整理明细）查询不拼 `deleted=0`；跨库读表显式 `wms_inventory.` 前缀；
  - 新增 `scripts/e2e-v53.mjs`（740 断言）、`scripts/e2e-v53-ui.mjs`（129 断言），`verify.sh` 与 `ui-check-pages.mjs` 接入 V5.3 环节（页面数 25 → 28，门禁 17 → 18 环节）；
  - 修复实测问题：出库审核 UPDATE 误写 `update_by`（bigint → 1366）、盲收分页引用不存在的 `deleted` 列、`V53OpsService` 漏 `wms_inventory.` 前缀（PDA 退货扫码/上架 500）、波次模板生成回缺 `waveType`、非 admin 调 PDA 403 与 operator1 货主范围 403（补种子）。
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
