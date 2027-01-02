# 架构总览与技术栈

> 模块职责、服务拓扑与选型说明。

## 功能全景

| 模块              | 端口   | 职责                                                                                                                                                          | 主要表                                                                                                                                                                                                                                                                                                                                                                                                                     |
| --------------- | ---- | ----------------------------------------------------------------------------------------------------------------------------------------------------------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `wms-common`    | -    | 公共基座：Result/BaseEntity/TokenStore/AuthContextFilter/日志切面/数据权限/状态机/幂等/HMAC 签名/MQ 台账/CSV 导出                                                                   | -                                                                                                                                                                                                                                                                                                                                                                                                                       |
| `wms-system`    | 8141 | 登录鉴权（图形验证码）、字典、操作/登录日志、内置审批流、站内通知                                                                                                                           | `sys_*`、`notify_*`(V3.2)                                                                                                                                                                                                                                                                                                                                                                                                |
| `wms-master`    | 8142 | 基础资料：仓库/库区/库位/货主/SKU；供应商/客户/承运商/包装单位/班组/人员、库位温区与温区校验（V5.2）；多组织、包装换算三档兜底与 SN 规则（V8.0）                                                                                                  | `wms_warehouse/zone/location/owner/sku`、`wms_supplier/customer/carrier/pack_unit/team/staff`（V5.2）、V8.0 `wms_org`/`sys_user_org`/`wms_sku_pack_conv`/`wms_sn_rule`                                                                                                                                                                                                                                                                                                                      |
| `wms-inbound`   | 8143 | 入库：收货→上架；月台与预约收货（V3.2）；收货容差规则与最严格优先校验、差异闭环、上架覆盖留痕、收货上架看板（V7.1）；包装换算只读折算与预览（V8.0）                                                                                                                                      | `wms_inbound_order(+item)/receipt_record/putaway_task`、`wms_dock`/`wms_receipt_appointment`、V7.1 `wms_receive_tolerance`/`wms_receive_tolerance_log`/`wms_receive_diff`/`wms_putaway_override_log`                                                                                                                                                                                                                                                                                                                             |
| `wms-outbound`  | 8144 | 出库：分配→拣货→发运；波次、打包称重、集货装车、订单三池（V3.2）；承诺时效与超时日志、短拣补拣状态机、缺货关闭、履约看板（V7.1）；SN 分配与拣货/复核校验（V8.0）                                                                                                                         | `wms_outbound_order(+item)/pick_task/wave/shipment`、`wms_package`/`wms_load_order`、V7.1 `wms_outbound_sla`/`wms_sla_policy`/`wms_sla_breach_log`/`wms_repick_task`/`wms_stockout_close`                                                                                                                                                                                                                                                                                                                                      |
| `wms-inventory` | 8145 | 库存中心：唯一写入口、FEFO、盘点；异常单/调整单/预警/盘点计划/报表/看板（V3.2）；outbox/追溯/账单/建议/质检冻结/看板（V4.0）；仓间调拨、在途与差异（V4.1）；退货预约、退货收货与质检、逆向处置与追溯（V5.1）；质检单/抽样规则/检验项/免检规则/让步审批/报告与追溯（V5.2）；增值工单/组套拆套/越库直通/寄售 VMI/生产入出库/MES 领退料（V5.4）；七族对外适配与通知通道/退货出库（V5.5）；设备档案与模拟硬件、冷链危化与行业扩展（V5.6）；策略列转行/FIFO-FEFO 双策略/决策留痕/阶梯计费（V6.0）；一致性对账与差异工单闭环（V6.1）；链路/慢SQL/死信重放/告警静默/处置工单（V6.2）；统一指标字典/快照重算/报表订阅/开放密钥轮换/限流热更新/SLA（V7.0）；健康度评分/日快照/补货建议闭环与只读 CSV（V7.1）；单据级只读追溯与流水分页过滤（V8.1）；盘点差异原因码/审批流/调整单闭环与 `dimension=REASON` 报表（V8.2） | `wms_inventory/lock/txn/allocation/stocktake_*/transfer_order` + 12 张 V3.2 表 + 多货主/outbox/追溯/账单/建议/质检表（V4.0）+ `wms_wh_transfer`/`wms_transit_stock`/`wms_transfer_diff`（V4.1）+ `wms_return_reason`/`wms_return_request`/`wms_return_receipt`/`wms_return_disposal`（V5.1）+ 主库 `wms_qc_sampling_rule`/`wms_qc_inspect_item`/`wms_qc_order`/`wms_qc_item`/`wms_qc_concession`/`wms_qc_exemption`/`wms_qc_exempt_log`（V5.2）；V5.3 补货/下架/整理/货主调拨/盲收/拣货合并/波次模板/异常升级/仓库授权/字段审计/差错率 + `wms_transfer_apply`/`wms_replenish_task`/`wms_off_shelf_task`/`wms_loc_clean_order`/`wms_owner_transfer`/`wms_pick_merge`/`wms_wave_template`/`wms_blind_receive`/`wms_escalation_rule`/`wms_escalation_log`/`wms_data_audit_log`/`sys_user_warehouse`（V5.3）；V5.4 `wms_vas_work_order`/`wms_vas_material`/`wms_vas_charge`/`wms_crossdock_task`/`wms_consignment_ledger`/`wms_mes_material_log` + `wms_inventory.owner_type`（V5.4）；V6.1 `wms_reconcile_run`/`wms_reconcile_diff`/`wms_reconcile_adjust`/`wms_reconcile_review`/`wms_inventory_snapshot`；V6.2 `wms_trace_span`/`wms_slow_sql_log`/`wms_dlq_replay`/`wms_alert_silence`；V7.0 `wms_metric_snapshot`/`wms_analytics_subscription`/`wms_open_key_history`/`wms_open_rate_policy`/`wms_open_sla_stat`；V7.1 `wms_inventory_health_snapshot`/`wms_replenish_advice`；V8.2 `wms_stocktake_diff_reason`/`wms_stocktake_diff`/`wms_stocktake_adjust`（V8.2 口径主库累计 162 表，库存库 16 表；V8.1 零 DDL） |
| `wms-pda`       | 8146 | 条码/PDA 作业 + 任务池/绩效/看板（V3.1/V3.2）                                                                                                                            | `wms_barcode_rule/label_template/task_pool/pda_check_record`                                                                                                                                                                                                                                                                                                                                                            |
| `wms-gateway`   | 8100 | 统一入口，按路径前缀路由（`lb://服务名`）、统一鉴权、TraceId                                                                                                                       | -                                                                                                                                                                                                                                                                                                                                                                                                                       |

前端：Vue 2.7 + Element UI，源码在本仓库 `wms-web/`（与云仓服务同仓发布，代理指向网关 8100）；共 83 个可见功能页（另有 2 张主从明细页不占侧栏、路由可直达），含 `/pda` 移动端 PWA 与 `/v32`~`/v82` 各版本业务页，按仓储业务链路重组为 **10 大业务域**（运营总览 / 基础资料 / 入库作业 / 库存与库内作业 / 出库与发运 / 盘点与调拨 / 质检与增值服务 / 逆向物流 / 集成与设备 / 规则与运维；分组真源 `wms-web/src/router/menu-groups.js`，逐页清单见 `docs/requirements/WMS-功能清单-业务域版.md`；UI 实机巡检覆盖 65 个关键业务页、70 张截图）、运营工作台首页与分屏登录页。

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
  INV --> INVDB[(MySQL 8 · wms_inventory<br/>库存域 16 表 + 消费幂等)]
```

## 关键设计

## 鉴权：拆分零改造的关键

单体鉴权是 **DB 会话式**：`/auth/login` 签发 token 写 `sys_session`，各请求由 `AuthContextFilter` + `TokenStore`（内存缓存 60s + 回源查库）校验。  
拆分后所有服务共库、`sys_session` 谁都能查 → **网关不鉴权、各业务服务本地校验**，公共鉴权代码原样下沉 `wms-common`，一行没改。  
V2.0 起进一步收紧：网关 `GatewayAuthFilter` 统一校验 Bearer 并透传 `X-User-Name`；`/internal/**` 需 `X-Internal-Caller/Timestamp/Nonce/Signature`（HMAC-SHA256，5 分钟窗口，nonce 落唯一键防重放）；`PermissionChecker` 映射缺失读写都拒绝。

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
