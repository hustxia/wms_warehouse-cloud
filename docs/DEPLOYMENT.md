# 启动、运维与排错

> 本地一键启动、常见坑与排错速查。

## 快速开始（Windows Git Bash / Linux 均可）

前置：JDK 21、Maven 3.9+、MySQL 8、Node 18+；Nacos 与 RocketMQ 单机由脚本自动拉起（`ROCKETMQ_HOME` 可指定，`MQ_ENABLED=false` 可整套回落 Feign）。

```bash
# 0. 一键建库：5 个 init_*.sql + 字典 + docs/sql/V*.sql 版本化迁移（schema_version 记账，重跑 0 变更）
bash scripts/db-init.sh

# 1. 打包（先停服务：运行中的 java 会锁住 target/*.jar）
bash scripts/cloud-down.sh --with-web
mvn package -DskipTests

# 1.5 前端依赖（wms-web/node_modules 不入库；clone 后首次或 verify.sh 首次构建会自动 npm ci）
(cd wms-web && npm ci)

# 2. 一键启动 Nacos + RocketMQ + 7 个服务 + 前端 dev server
bash scripts/cloud-up.sh --with-web          # http://127.0.0.1:9040

# 3. 停止
bash scripts/cloud-down.sh --with-web                          # 停服务 + 前端，保留 Nacos/MQ
bash scripts/cloud-down.sh --with-nacos --with-mq --with-web   # 全停
bash scripts/cloud-down.sh --only 8143 8144 8145               # 只停指定端口
```

登录：`admin / admin123`（与单体同一套种子数据）。

三个实测踩过的坑，脚本已内置处理：

- **别用对话里的后台任务托管环境**：会话结束进程被回收，页面会突然全部"请求失败"。把 `cloud-up.sh --with-web` 放在自己的终端前台保活，重复执行会检测端口并跳过。
- **`SERVER_PORT` 环境变量**会被 Spring Boot 宽松绑定成 `server.port` 并抢端口，脚本给每个进程显式传 `--server.port`。
- **多网卡机器**必须加 `--spring.cloud.nacos.discovery.ip=127.0.0.1`，否则网关按虚拟网卡地址转发必然 503。

## 排错速查

| 现象 | 检查 |
|---|---|
| 全部列表空 + 「无法连接后端网关（8100）」 | `netstat -ano \| grep -E ':8100\|:9040'`，没监听就跑 `bash scripts/cloud-up.sh --with-web` |
| 登录后跳回登录页 / 401 | `sys_session` token 过期，重新登录 `admin / admin123` |
| 首页状态胶囊显示「服务连接异常」或库存指标为 `--` | 首页 `checkHealth/loadOverview` 静默请求 `/dev-api/health` 与 `/dev-api/api/demo/wms_inventory/v4/dashboard/owner`（失败不弹提示）；网关需有 `/health` 路由（已配）、wms-system 需有 `HealthController`（已加）、wms-inventory 需在线；直连 8141/health 与经 8100/health 各打一次对照 |
| 单个页面 404 | 前端 api 的 `/api/demo` 前缀由 `vue.config.js` 的 `pathRewrite` 剥掉，网关按 `/wms_xxx/**` 路由；对照 `wms-gateway/application.yml` |
| 带字典的页面弹「请求失败」但 HTTP 200 | 看响应体是否裸数组 `[...]`（无 `code`）：只读接口必须 `Result.ok(...)`，且 `sys_dict_data` 存在 |
| HTTP 200 但 `code:500` | 看后端日志 `Caused by`；生成器分页是 **POST** `/page`，用 GET 探测会撞 `GET /{id}` 报假 500 |
| 网关 503 但直连服务正常 | Nacos 注册 IP/端口不对，确认启动参数带 `--spring.cloud.nacos.discovery.ip=127.0.0.1` |
| `Could not resolve placeholder` | `DB_PASSWORD` / `app.internal.token` 无默认值，须由 `cloud-up.sh` 或环境变量注入（公开仓库不存明文口令） |

**凭据**：`application.yml` 的 `${DB_PASSWORD}` 与 Java 的 `${app.internal.token}` 无默认值，  
裸跑 `java -jar` 会明确报 `Could not resolve placeholder`；只有 `cloud-up.sh` 注入本地开发值。  
生产部署请用环境变量覆盖。
