# 内部接口与核心端点速查

> 网关不路由 `/internal/**`，仅内网可达；服务间调用需 HMAC-SHA256 签名、时间戳（5 分钟窗口）与 nonce 防重放。完整端点以各服务 Controller 与 `PermissionChecker` 注册为准。

### 内部接口（网关不路由，仅内网可达）

| 接口                                                                                   | 提供方           | 消费方         |
| ------------------------------------------------------------------------------------ | ------------- | ----------- |
| `POST /internal/inventory/{increase,decrease,allocate,release-allocate,lock,unlock}` | wms-inventory | 入库、出库、PDA   |
| `POST /internal/inventory/{allocate-item,pick-item,release-order}`                   | wms-inventory | 出库          |
| `POST /internal/inventory/{reconcile-adjust,fefo-candidates}`                        | wms-inventory | 对账冲销 / 只读排查 |
| `GET /internal/master/{location,sku,zone}/**`                                        | wms-master    | 入库、库存、PDA   |
| `POST /internal/flow/**`                                                             | wms-system    | 异常单/调整单审批   |
| `GET /internal/mq/messages`、`POST /internal/mq/replay/{eventId}`                     | wms-inventory | 死信排查与幂等重放   |

| 能力     | 端点                                                                              | 关键约束                                                                                                            |
| ------ | ------------------------------------------------------------------------------- | --------------------------------------------------------------------------------------------------------------- |
| 同仓移库   | `POST /wms_transfer_order/{id}/execute`（+ 手写区 `GET /{id}/print`）                | 状态 `CREATED→DOING→DONE`；一次动作写「转出 `-qty` + 转入 `+qty`」两条 `TRANSFER` 流水；校验来源可用量（`在库-已分配-锁定`）、同仓不同库位；`requestId` 幂等 |
| 波次合并   | `POST /wms_wave/generate`                                                       | 按仓库（可加承运商）合并 `ALLOCATED` 出库单 → 生成波次 `WV*` → 按 `wms_allocation` 切片拆 `wms_pick_task` → 出库单转 `PICKING`             |
| 拣货任务确认 | `POST /wms_pick_task/{id}/confirm`                                              | 经 `InventoryCoreService` 扣减在库量；任务 `→DONE` 写 `pickedQty/finishedAt`；全拣则出库单 `PICKED`、波次无剩余任务则 `DONE`；幂等不重复扣减      |
| 报表与效期  | `GET /wms_inventory/reports/{summary,aging,turnover,slow-moving,expiry-alerts}` | 收发存按「仓库×SKU」**从 `wms_inventory_txn` 聚合**（与对账同源，响应带 `caliber` 口径说明）；库龄 5 桶；效期按 `idx_expiry` 出临期/过期；`days<=0` 拒绝  |
| 单据打印   | 各单据 `GET /{id}/print`（入库/出库/盘点移库）                                               | 返回 `{docType, header, items}`；不存在返回 `40400`；前端四类单据页与拣货任务均有打印弹窗                                                  |
