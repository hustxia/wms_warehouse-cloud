# WMS-V3.3 集成与初始化 需求

> 版本：v3.3　日期：2026-12-27
> 关联：`docs/requirements/WMS-功能清单-版本规划.md` §1 V3.3 批次（集成与初始化）；上游批次：`WMS-V3.1-条码与PDA作业-需求.md`、`WMS-V3.2-现场节点与运营闭环-需求.md`（均已交付，e2e 814/814）。
> 范围确认（2026-12-27 用户，两项决策）：**V3.3 全量一次做**（开放接口 + 状态回传 + 打印机 + Excel 导入 + 库位利用率补齐，不分批砍范围）；**验证只做接口与文档，不自研模拟外部系统**——e2e 断言接口契约（幂等、回传任务、导入幂等、报表字段），其余手工 curl 验证。

## 背景与目标

V3.2 让现场节点与异常闭环成立，但系统对外仍是「孤岛」，初始化仍靠手工建单：

1. **没有对外入口**：ERP/OMS/TMS 想把销售单推进仓库，只能人工在 PC 端录入出库单，再点分配、拣货。外部单号与 WMS 单号没有任何映射，重复推送就是重复建单。
2. **没有状态出口**：仓库发运完成后，上游系统不知道货已出。没有回传任务、没有重试、没有拉取端点，只能打电话问。
3. **打印停在浏览器**：V1.2/V3.2 的打印是前端 `window.print()`，没有打印机档案、没有打印任务留痕，谁打了哪张单无法追溯。
4. **主数据初始化靠手敲**：仓库/库区/库位/SKU/货主 五个档案只能一条条新增，上生产前导入上千个 SKU 不可行；且没有「同一份文件重复导入」的保护。
5. **库位利用率口径不完整**：V3.2 只到「库位」粒度，缺库区维度与「容量未配置库位」的区分，管理上看不出是哪个库区满了。

本版目标：**对外能连（幂等下单、状态回传）、对内能初始化（Excel 幂等导入）、打印可追溯、库位利用率可下钻**，且不改 V1.0~V3.2 任何既有端点契约与状态机，不制造第二条库存写入路径，既有 814 条断言一条不删。

**新增 DDL 范围**：仅 `CREATE TABLE` 新表（7 张，见 S2）+ `wms_alert_rule` 之外不动任何已有列语义；经 `docs/sql/V3.3__integration_import.sql` + `schema_version` 版本化迁移，重跑 0 变更。

## 功能点

| 编号 | 功能点 | 优先级 | 说明 |
|---|---|---|---|
| **F-01** | 开放接口：应用凭证与外部下单/取消/查询 | P0 | 新表 `wms_open_app`（应用编码/名称/类型 ERP·OMS·TMS/appKey/appSecret/默认仓库/回传地址与模式/启停）+ `wms_open_order_map`（应用+外部单号 → WMS 单号映射，唯一键防重复建单）。端点 `POST /open/api/v1/outbound/orders`（下单并自动分配）、`POST /open/api/v1/outbound/orders/{extOrderNo}/cancel`、`GET /open/api/v1/outbound/orders/{extOrderNo}`；应用密钥走 HMAC-SHA256 签名头 + 时间窗 + nonce 防重放；同一 `app + extOrderNo + requestId` 重复推送返回同一 WMS 单号（`duplicated=true`），**不重复建单、不重复分配** |
| **F-02** | 状态回传与重试 | P0 | 新表 `wms_open_callback_task`（回传任务：应用/外部单号/WMS 单号/事件/状态/载荷/尝试次数/下次重试时间/结果）。出库单状态变更（已分配、已拣货、已发运、已取消）时入队；支持 `PULL`（外部系统调 `GET /open/api/v1/events` 拉取，ACK 后置成功）与 `PUSH`（POST 到 `wms_open_app.callback_url`，失败按 1/5/15/60/360 分钟退避重试，最多 5 次转 `FAILED`）；`POST /internal/open/callback/dispatch` 手动/定时触发，单条失败不影响其他条 |
| **F-03** | 打印机接入与打印任务 | P1 | 新表 `wms_printer`（打印机编码/名称/仓库/类型 标签·A4·针式/连接方式 USB·NET·SERIAL/地址/是否默认/启停）+ `wms_print_job`（打印任务：任务号/单据类型/单据号/模板/打印机/份数/渲染 HTML/状态 待打印·已打印·失败/幂等键）。端点：打印机 CRUD 与默认机设置、`POST /wms_print_job/render`（按单据 + 模板服务端渲染并落任务）、`POST /wms_print_job/{id}/printed`（回写已打印，条件 UPDATE 防重）、分页与 CSV 导出。模板复用 V3.1 `wms_label_template` 的 `${field}` 占位替换，不接硬件驱动 |
| **F-04** | 主数据 Excel 导入（幂等可校验） | P0 | 新表 `wms_import_batch`（批次：批次号/主数据类型 SKU·WAREHOUSE·ZONE·LOCATION·OWNER/文件名/文件 MD5/总行·新增·更新·跳过·失败/状态/操作人）+ `wms_import_row_result`（行结果：行号/业务键/动作 新增·更新·跳过·失败/说明）。端点：`GET /wms_master_import/template?masterType=`（下载模板 xlsx）、`POST /wms_master_import/preview`（试运行校验，逐行结果，**不落库**）、`POST /wms_master_import/commit`（按业务键 upsert）、`GET /wms_master_import/page`、`GET /wms_master_import/{batchNo}`。**同一文件 MD5 + 同一主数据类型重复提交直接回放首次批次**（`duplicated=true`），不重复写主数据 |
| **F-05** | 库位利用率报表补齐 | P1 | 在 V3.2 既有 `/wms_inventory/reports/location-utilization` 上**增量补齐**：① 新增库区维度端点 `/location-utilization/zone`（库区编码/名称/库位数/容量合计/在库合计/利用率/满库数/空库数）与对应导出 `?dimension=zone`；② 区分「容量未配置（`max_capacity<=0`）」库位，`noCapacityCount` 单列，平均利用率只统计有容量库位（**口径修正**，见 D-01）；③ 既有响应结构与字段一个不改，只新增 `zoneSummary`/`noCapacityCount` |

## 边界与异常

| 场景 | 期望行为 |
|---|---|
| 开放接口缺少签名头 / 应用不存在 / 应用已停用 | 返回 `code:40001`（应用停用文案含「已停用」），HTTP 状态仍 200；不落任何单据 |
| 签名错误 / 时间戳超出 ±5 分钟 / nonce 重复 | `code:40001`「签名校验失败」「请求已过期」「请求已重放」；同一 nonce 第二次必失败 |
| 同一外部单号重复推送（同 requestId） | 返回首次结果，`duplicated=true`，`wms_outbound_order` 行数不变 |
| 同一外部单号重复推送但内容不同（不同 requestId） | 拒绝 `40001`「外部单号已存在且内容不一致」，避免静默改单 |
| 外部下单时 SKU 编码不存在 | 整个请求拒绝 `40001`，不建单（校验先于写库） |
| 外部下单成功但库存不足 | **建单成功**（返回 `orderNo` + `allocationStatus=SHORTAGE`），分配缺口回传 `shortageQty`，不抛错；订单留在缺货池 |
| 取消已拣货/已发运的单 | 拒绝 `40001`「当前状态不允许取消」；已分配未拣货 → 先释放占用再取消，库存守恒 |
| 取消重复提交 | `requestId` 幂等回放原结果，不二次释放 |
| 回传任务 PUSH 目标不可达 | 任务保持 `PENDING` 并按退避累计 `attempt`、记录 `last_error`；到第 5 次置 `FAILED`，不阻塞其他任务 |
| 回传同一事件重复入队 | 唯一键（应用 + WMS 单号 + 事件 + 状态）挡重，重复入队 0 行 |
| 打印任务重复渲染（同 requestId） | 幂等回放原任务号，不产生第二条任务 |
| 打印引用不存在的模板 / 打印机已停用 | `40001` 明确文案；停用打印机不出现在可选列表 |
| 重复标记已打印 | 条件 UPDATE（`status='PENDING'`），0 行返回 `40001`「任务已处理」 |
| Excel 文件类型错误 / 超 2000 行 / 表头不匹配 | `40001` 文案含具体原因；不产生批次记录 |
| Excel 单元格校验失败 | 该行记 `FAILED` 并写明字段与原因，其余行正常导入；批次汇总 `failed` 数一致 |
| 同一文件重复提交 | 回放首次批次（`duplicated=true`），主数据行数不变、`wms_import_batch` 不新增 |
| 导入时业务键已存在 | 走更新（`UPDATED`），不新增重复主数据；行结果显示动作 |
| 并发导入同一文件 | 唯一键 `file_md5 + master_type` 兜底，后者拿 `40001`「该文件正在导入或已导入」 |
| 库位 `max_capacity<=0` | 不计入平均利用率，计入 `noCapacityCount`；明细行 `utilizationRate` 仍为 0 且 `status=NO_CAPACITY`（新增取值，不改 IDLE/NORMAL/FULL） |
| 导出超 10000 行 | 沿用 `CsvExport`：截断 + `X-Export-Truncated=true` 提示，不另写口径 |

## 验收标准（可勾选）

- [ ] **F-01**：建应用 → 签名下单 → 出库单 + 明细落库、映射落库、自动分配成功；重复推送同 `requestId` 返回同一单号且订单数不变；改内容再推被拒；错误签名/过期时间戳/重放 nonce 三种都被拒；SKU 不存在整单拒绝。
- [ ] **F-01**：库存不足下单 → 建单成功 + `allocationStatus=SHORTAGE` + `shortageQty>0`；查询端点返回状态与映射一致。
- [ ] **F-01**：取消：已分配单 → 占用释放、状态 `CANCELLED`、回传任务入队；已拣货单取消被拒；重复取消幂等。
- [ ] **F-02**：发运后 `PULL` 能拉到 `SHIPPED` 事件、ACK 后不再返回；同一事件重复入队 0 行；PUSH 到不可达地址后 `attempt` 递增、`last_error` 非空，`dispatch` 返回逐条结果。
- [ ] **F-03**：打印机 CRUD + 默认机唯一；渲染出库单/装箱单 → 任务落库、HTML 含真实字段；重复渲染幂等；标记已打印后重复标记被拒；导出 CSV 带 BOM。
- [ ] **F-04**：下载模板 → 提交 SKU 文件（含 1 行错误）→ 批次汇总 `inserted/updated/failed` 与实际一致、`wms_sku` 行数增量正确；`preview` 不落库；同文件重复提交 `duplicated=true` 且行数不变；`LOCATION`/`WAREHOUSE` 类型同样成立。
- [ ] **F-05**：`location-utilization` 既有字段全部保留，新增 `noCapacityCount` 与 `zoneSummary`；`/location-utilization/zone` 利用率=库区在库/库区容量合计；`dimension=zone` 导出 CSV 行数=库区数+1；容量未配置库位不计入平均利用率且 `status=NO_CAPACITY`。
- [ ] **回归**：e2e 断言只增不减（V3.2 基线 814 + V3.3 新增，目标 **≥ 900**）；`reconcile.mjs` 0 差异；`verify.sh --ci` 全绿；V1.0~V3.2 断言一条不删。
- [ ] **前端**：集成配置（应用凭证/回传任务）、导入向导（模板下载/试运行/提交/批次明细）页面 `npm run build` 通过；真浏览器走查 console 零 error。

## 全局约束（贯穿所有任务）

1. **库存唯一写入口**：任何数量变化只经 `InventoryCoreService`；V3.3 开放接口下单只调 `WmsOutboundBizService.allocate`（其内部走库存服务），不得直接写 `wms_inventory`。
2. **不改既有契约**：V1.0~V3.2 端点路径/请求体/响应字段/状态机一律不改；`/wms_inventory/reports/location-utilization` 只做「新增字段」，`avgUtilizationRate` 口径修正需在设计文档缺陷表登记并同步 e2e 断言口径。
3. **幂等**：写入库的受限端点全部带 `requestId`；开放接口以 `(app_code, ext_order_no, doc_type)` 唯一键 + `wms_request_log` 双保险；状态变更一律条件 UPDATE（带旧状态）并校验受影响行数。
4. **鉴权三层分离**：`/open/**` 走**应用密钥 HMAC 签名**（网关白名单放行会话校验，服务端拦截器验签），不进 `PermissionChecker` 映射；管理端点（应用凭证/打印机/导入批次）走既有登录 + 权限点；`/internal/**` 继续 `InternalAuthSigner` 签名，网关不路由。
5. **序列化与响应**：`Long` 主键显式转字符串；统一 `{code,msg,data}`，错误也是 HTTP 200 + `body.code`；`@RequestParam`/`@PathVariable` 显式写名字（根 pom 无 `-parameters`）。
6. **双库**：V3.3 新表全部主库 `wms_warehouse`（无库存域表）；库存读取经 `@DS("inv")` 查询类，禁止跨库事务假统一。
7. **迁移**：全部新表写入 `docs/sql/V3.3__integration_import.sql`，`CREATE TABLE IF NOT EXISTS` + `ON DUPLICATE KEY UPDATE` 种子，`db-migrate.sh` 重跑 0 变更；新表一律 `utf8mb4` + `id` + `deleted` + 审计四列。
8. **不模拟外部系统**：不回传侧建 mock 服务；`PUSH` 目标地址在 e2e 里用不可达地址验证重试，`PULL` 用真实端点验证可取。
9. **打印不接硬件**：仅服务端渲染 + 任务留痕 + 浏览器打印；不引入打印机 SDK / 串口驱动。
10. **主题化**：前端沿用 ElementUI 与 `:root` 主题变量，不新增硬编码色值。

## 明确不做

- 外部系统 mock 服务、真实 ERP/OMS/TMS 联调环境、Webhook 订阅管理界面（V4.0 F-07 开放 API 平台化）。
- 打印硬件驱动、电子标签、称重设备（V5.0）；打印队列分机与耗材管理。
- Excel 导入的字段映射可视化配置（固定模板表头）、多 Sheet、CSV 导入、图片/附件导入。
- 导入撤销/回滚（只做批次留痕与行结果，纠错靠再导一次）。
- 多货主隔离、序列号、计费（V4.0）；库位补货策略与 2D 库位图（V4.0）。
- 回传签名（对外推送到客户系统时的对端验签）——本版只做我方发出的幂等重试，回传载荷不签名。

## 待确认（不阻塞开工，S8 前必须实测覆盖）

- [ ] 开放接口签名字符串口径：本版取 `appCode\ntimestamp\nnonce`（与 `InternalAuthSigner` 同公式，便于复用与审计），**不含 body**；如需防篡改 body，需在 V4.0 随开放 API 平台引入 body 摘要。
- [ ] 回传模式默认值：`PULL`（避免无外部地址时任务永久失败），`PUSH` 需在应用配置里显式开启。
- [ ] 名称/地点：`wms_printer` 是否需要在 V4.0 升级为「打印服务节点」，本版只做档案与任务。

## 修订记录

| 日期 | 版本 | 变更点 |
|---|---|---|
| 2026-12-27 | v3.3 | 初稿：按版本规划 V3.3 批次展开 F-01~F-05；用户确认全量一次做、验证只做接口与文档（不自研模拟外部系统）；定下开放接口签名口径、回传 PULL/PUSH 双模式、导入 MD5 幂等、库位利用率增量补齐与口径修正 |
