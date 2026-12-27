# WMS-V3.1 实现计划（条码与 PDA 在线作业）

> 日期：2026-12-26　依据：`docs/requirements/WMS-V3.1-条码与PDA作业-需求.md`
> 执行顺序：S2 数据模型 → S3 功能点 → S4 UI 效果图（用户确认）→ S5 接口 → S6 后端 → S7 前端 → S8 三层验证 → S9 提交与沉淀

## 全局约束（所有任务受其约束）

- **包名/端口**：新模块 `wms-pda`，包 `com.wms_warehouse.pda`，端口 **8146**，Nacos 服务名 `wms-pda`，网关路由 `/pda/** → lb://wms-pda`。
- **单一写入口**：`wms-pda` 只写自己 4 张新表（主库 `wms_warehouse`）；所有库存/单据写操作经内部 Feign 调 `wms-inbound`(8143) / `wms-outbound`(8144) / `wms-master`(8142)，请求头带 `InternalAuthSigner.headers(...)`（HMAC-SHA256 + 5 分钟窗口 + nonce 防重放）。
- **幂等与状态**：所有写请求带 `requestId` 并透传下游；任务池抢单/指派/释放一律条件 `UPDATE ... WHERE status=?`，禁止 `updateById` 覆盖；任务池 ID 与原 `wms_putaway_task`/`wms_pick_task` 用 `uk(task_type, task_id)` 绑定。
- **序列化**：`Long` ID 在 Map 返回值中显式 `String.valueOf(...)`；统一响应 `{code,msg,data}`，错误也 HTTP 200 + body.code。
- **鉴权**：网关白名单不含 `/pda/**`；`PermissionChecker` 注册 `PdaApiPerms`，写拒绝、读仅显式白名单放行；`/internal/health` 与 `/actuator/wms-health` 保持免签。
- **迁移**：`docs/sql/V3.1__pda_barcode_taskpool.sql` 按 `db-migrate.sh` 文件名排序执行并写 `schema_version`，`CREATE TABLE IF NOT EXISTS` + 幂等种子；重跑 0 变更。
- **前端**：`wms_warehouse-web` 新增 `/pda` 路由与移动端布局，扫码枪回车触发；ElementUI + `var(--cg-*)` token，不新增硬编码色值。
- **验证**：e2e `scripts/e2e-cloud.mjs` 追加 V3.1 段（只增不减，目标 ≥330），`verify.sh --ci` 含 `wms-pda` 端口与健康检查，`ui-check-pages.mjs` 增加 PDA 页面 390px 视口检查。

## 任务切分与验收点

| 任务 | 交付单元 | 依赖 | 验收点 |
|---|---|---|---|
| T1 | `docs/sql/V3.1__pda_barcode_taskpool.sql`：4 张新表 + 幂等种子 + `schema_version` | — | 本地 MySQL 执行成功，`SELECT COUNT(*)` 各表返回种子行数；`db-migrate.sh` 重跑 0 变更 |
| T2 | `docs/design/WMS-V3.1-条码与PDA作业-设计.md`：功能点表、接口表、表结构、验证记录骨架 | T1 | 功能点编号覆盖 F-01~F-08，接口四列齐全 |
| T3 | `docs/design/ui/` PDA 效果图 HTML + 设计决策记录 | T2 | 截图正常、**用户确认**后才进 T4 |
| T4 | `wms-pda` 模块骨架：pom、启动类、配置、网关路由、`cloud-up.sh`/`cloud-down.sh`、Feign 客户端与签名拦截器、`/internal/health` | T1,T3 | `mvn clean package` 零错误；8146 监听，`/internal/health` UP，网关 `/pda/**` 转发生效 |
| T5 | 条码规则与标签模板（F-01、F-02） | T4 | 生成/解析/校验位与模板渲染接口实测通过 |
| T6 | 任务池、指派与抢单（F-04） | T4 | 并发抢单仅 1 成功，指派/释放/完成状态与原任务表一致 |
| T7 | 扫码防错 + PDA 收货/上架/拣货/复核/发运（F-03、F-05~F-08） | T5,T6 | 五类作业闭环跑通；扫错拦截；复核未通过禁止发运 |
| T8 | 前端 PDA 页面（移动端 Web/PWA） | T7 后端编译+接口通 | `npm run build` 通过；390px 视口 console 零 error；扫码枪回车触发 |
| T9 | e2e V3.1 段断言 + `verify.sh --ci` + reconcile + UI 走查 | T8 | e2e ≥330 全绿、reconcile 0 差异、`verify.sh --ci` 全绿 |
| T10 | 需求/设计文档回填、README、坑库/知识库、项目速查与工作日志 | T9 | 验证记录粘贴真实命令输出；知识库提交 |

## 复核清单（易错点，收尾逐条勾）

- [ ] 新表全部 `utf8mb4`、`id`、`deleted`、`create_by/create_time/update_by/update_time`、`ON DUPLICATE KEY UPDATE` 前无分号。
- [ ] `wms_task_pool` 条件更新受影响行数校验；并发抢单不出现两个 `ASSIGNED`。
- [ ] 条码校验位 MOD10/MOD37 实现与种子样例一致；`parse` 对非法前缀/长度/校验位均返回 `40001`。
- [ ] PDA 5 类作业全部复用既有业务端点，无直接写库存表；`requestId` 透传下游。
- [ ] `wms-pda` 所有内部 Feign 调用带 `InternalAuthSigner` 签名头（5 分钟窗口 + nonce）。
- [ ] `PermissionChecker` 已注册 `/pda/**` 全部端点，映射缺失写拒绝、读不误放行。
- [ ] 网关路由先于前端联调；`cloud-up.sh` 增加 8146 启动与健康等待。
- [ ] 前端字段绑定逐个对照后端 VO/entity；`Long` ID 按字符串处理；状态枚举中文文案齐全。
- [ ] e2e 原有 259 条一条不删；脚本 `reset()` 清理 V3.1 新表夹具，不污染 seed。

## 执行结果（S8/S9 追加，2026-12-26）

T1~T10 全部完成；上方复核清单逐条通过，其中 3 条在 S8 实测中暴露并修复（`sys_user.status` 不存在、`requestId` 回放被防错误拦、e2e reset 对 PDA 自增库存/发货单残留清理），详见 `docs/design/WMS-V3.1-条码与PDA作业-设计.md`「S8 缺陷定位与修复记录」。

实测证据：`node scripts/e2e-cloud.mjs` 连续两次 **424/424**（259 基线 + 165 新增）；`node scripts/reconcile.mjs --selftest` 与全库对账 0 差异；
`bash scripts/verify.sh --ci --skip-build --with-ui` **13 环节 PASS（602s，VERIFY PASS）**，UI 8/8 页 13 张截图含 PDA 390px 视口；前端 `npm run build` 通过。

**提交状态**：按全栈流程铁律，用户尚未明示「提交」，V3.1 业务代码与文档仅落工作区，未执行 git commit / push。
