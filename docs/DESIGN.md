# 关键设计：一致性、状态机与接口边界

> 内部接口、一致性取舍、幂等与状态机设计。详细版本设计见 `docs/design/`。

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
