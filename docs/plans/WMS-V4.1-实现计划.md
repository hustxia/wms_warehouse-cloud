# WMS V4.1 实现计划（S1 大批量任务拆分）

> 需求：`docs/requirements/WMS-V4.1-仓间调拨与单据货主隔离-需求.md`；设计：`docs/design/WMS-V4.1-仓间调拨与单据货主隔离-设计.md`。
> 范围：F-01\~F-06（后端 + 库存库/主库迁移 + wms-web 3 页 + e2e 门禁 + 文档/沉淀）。前后端同仓：后端 `wms_warehouse-cloud/`，前端 `wms_warehouse-cloud/wms-web/`。

## 1. 全局约束（所有任务共同遵守）

| 类别      | 约束                                                                                                                                                                                                                                                                                     |
| ------- | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| 命名/前缀   | 新端点统一 `/wms_inventory/v41/**`（库存服务，走既有网关 `/wms_inventory/**`，不改网关路由）；类名 `V41*`（`V41Controller` / `V41TransferService` / `V41ApiPerms` / `OwnerScopeInterceptor`）；表名 `wms_wh_transfer`、`wms_transit_stock`、`wms_transfer_diff`                                                          |
| 库与事务    | 新表全在 `wms_inventory`；V4.1 Service 方法 `@DS("inv")` + `@Transactional`（单库本地事务）；**禁止**在方法上叠加 `@DS("master")` 或访问主库（库位校验走主库数据源需独立无事务方法或直连 `JdbcTemplate` 只读，放事务外）                                                                                                                          |
| 响应契约    | 统一 `Result.ok(data)`；业务异常 `BusinessException(BizCode.BIZ_FAIL/ResultCode.FORBIDDEN)` → HTTP 200 + `body.code`（`403`/`40001`/`40004` 等沿用 `BizCode`）；`Long` 序列化字符串（`BaseEntity` 已处理，手写 VO 的金额/ID 字段用 `String.valueOf` 或同样加 `@JsonSerialize(ToStringSerializer)`）                         |
| 鉴权      | 新端点全部在 `V41ApiPerms` 注册 `METHOD path → wms:v4:*`，fail-closed；role 2/3/4 授予 `sys_menu` 500401\~500403                                                                                                                                                                                   |
| 货主      | 读/写权限判定只用 `OwnerScopeGuard.assertQueryAllowed/assertOwnerAllowed/allowedOrNull`；SQL 隔离只由 `OwnerScopeInterceptor` 一份；`admin`/后台态（无登录用户）直通                                                                                                                                               |
| 权限/数据回填 | 迁移幂等：DDL 用 information\_schema + PREPARE，回填 `UPDATE ... WHERE owner_id IS NULL`，种子 `INSERT IGNORE` + 显式 ID                                                                                                                                                                             |
| 前端      | 只用现有 token (`var(--cg-*)`) / Element UI 2.15 / Vue 2.7 Options API；页面放 `wms-web/src/views/v41/`，api 放 `src/api/wms_v41.js`，路由加在 `src/router/index.js` `/v41` 段，菜单归组登记到 `src/router/menu-groups.js`（新增业务域「调拨管理」，3 页）；表格 `:data` 用后端分页返回 `records/total`；操作成功 `$message.success`、失败交给请求层 |
| 数据口径    | 库存唯一入口 `InventoryCoreService`；流水类型：`WH_TRANSFER_OUT`（减）、`WH_TRANSFER_IN`（增）；在途只在 `wms_transit_stock`；不碰既有 `wms_transfer_order`（同仓移库）端点与语义                                                                                                                                              |
| 幂等      | 使用既有 `WmsIdempotentService.beginOrReplay(requestId, ACTION, bizNo)` + `finish(requestId, result)`（`wms_request_log`，库存库）                                                                                                                                                               |
| 并发      | 状态跃迁 `UPDATE wms_wh_transfer SET status=? ... WHERE id=? AND status=?` 影响行数=1 才算成功，否则抛 `40001`                                                                                                                                                                                         |

## 2. 任务切分与依赖顺序

| #  | 任务                    | 交付物                                                                                                                                                | 依赖    | 验收点                                                                                                           |
| -- | --------------------- | -------------------------------------------------------------------------------------------------------------------------------------------------- | ----- | ------------------------------------------------------------------------------------------------------------- |
| T1 | 迁移 SQL + 种子           | `docs/sql/V4.1__inter_warehouse_transfer_owner_isolation.sql`                                                                                      | —     | 本地 `db-migrate.sh` 首次 1 个新版本、重跑 0 变更；13 张表 `owner_id` 存在；回填后不一致 SQL=0；新表 `COUNT(*)` 符合种子（调拨单 3 行、在途 0 行第一轮校验） |
| T2 | 货主隔离拦截器 + 单据 owner 写入 | `wms-common/.../OwnerScopeInterceptor.java` + `MybatisPlusConfig` 注册 + 各 biz service 写 `owner_id`（入库/出库/收货/上架/拣货/打包/发货/移库/分配/锁定/调整）+ 主单新建 owner 校验 | T1    | `mvn -q package -DskipTests` 通过；owner\_a 创建入库单后 item/receipt 等 `owner_id=2001`；owner\_b 分页看不到                 |
| T3 | V4.1 调拨后端             | `V41Controller` / `V41TransferService` / 3 实体 + Mapper / `V41ApiPerms`                                                                             | T1    | `mvn compile` 通过；接口 curl：create→approve→out→receive 返回结构见设计 S5                                                |
| T4 | V4.1 后端回归 + 新增 e2e    | `scripts/e2e-v41.mjs`（F-01\~F-06 全量断言）+ `verify.sh` 接入                                                                                             | T3    | `node scripts/e2e-v41.mjs` 全绿；`e2e-cloud` 1482/1482、`e2e-v40` 1781/1781、`reconcile` 0 差异                      |
| T5 | 前端 3 页 + 菜单 + api     | `wms-web/src/views/v41/{transfer,transit,diff}.vue`、`src/api/wms_v41.js`、路由/菜单                                                                     | T3    | `npm run build` 通过；实机走查 3 页 console error = 0；创建/审核/出库/入库/短少/差异处理 全在页面上走通                                     |
| T6 | 验证与落盘                 | 设计文档「验证记录」回填三层证据；UI 截图入 `docs/evidence/v41/`                                                                                                       | T4,T5 | 证据为本次命令真实输出；`verify.sh --ci --skip-build --with-ui` 全绿                                                        |
| T7 | 沉淀                    | dev-doc 速查/坑库、后端知识库、工作日志                                                                                                                           | T6    | 各仓库提交（提交需用户同意）                                                                                                |

## 3. 复核清单（收尾逐条勾）

- [ ] 新表/新列只有 `CREATE TABLE IF NOT EXISTS` / `ADD COLUMN`，无 `MODIFY`/`CHANGE` 或改既有列语义
- [ ] 新方法上无 `@DS("master")` + `@Transactional` 组合；主库查询（库位校验）不在库存事务内或走只读直查
- [ ] 文本块 SQL 每个拼接边界显式空格/换行（`" " + cond + "\n"`），不靠 Java 文本块尾随空格
- [ ] VO 字段与 `BeanUtils.copyProperties` 不匹配的（snake→camel 手写 map）逐字段列出，前端绑定的列后端都有返回
- [ ] `Long` 字段下发为字符串，前端用字符串比较 id
- [ ] 状态枚举前后端穷举：`CREATED/APPROVED/IN_TRANSIT/RECEIVED/DIFF_PENDING/CLOSED/CANCELLED`、`IN_TRANSIT/SETTLED`、`PENDING/RESOLVED` 都有中文文案与 tag 类型
- [ ] 幂等 replay 返回首次结果而非重新执行；`requestId` 缺失走直接执行
- [ ] 货主空集合 → 查询 `1=0`、写 `403/40001`；无登录态不拦截（定时/内部调用不受影响）
- [ ] `OwnerScopeInterceptor` 处理表别名（`FROM t alias`）时不写出 `t.col` 错误限定
- [ ] e2e-v41 独立夹具、自建自清（不依赖种子行的可变状态；种子只做只读断言或 e2e 新建数据）
- [ ] `verify.sh` 新环节失败立即非零退出；不吞错误（`set -euo pipefail` 风格）
- [ ] 文档只追加修订记录，不覆盖既有需求/设计正文

