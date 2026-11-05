# wms_warehouse-cloud — WMS 仓储微服务版（V8）

由单体 `wms_warehouse-server`（代码生成器产物，21 张业务表）拆分而来。
技术栈：Spring Boot 3.2.5 + Spring Cloud 2023.0.3 + Spring Cloud Alibaba 2023.0.1.3
（Nacos 注册中心 + Spring Cloud Gateway + OpenFeign），数据库与单体共用 `wms_warehouse` 库。

## 模块

| 模块 | 端口 | 职责 | 业务表 |
|---|---|---|---|
| wms-common | - | 公共基座：Result/BaseEntity/TokenStore/AuthContextFilter/日志切面/数据权限 | - |
| wms-system | 8141 | 登录鉴权（sys_user/sys_session/验证码）、字典、操作/登录日志、内置流程 | sys_* |
| wms-master | 8142 | 基础资料 | wms_warehouse/zone/location/owner/sku |
| wms-inbound | 8143 | 入库作业 | wms_inbound_order(+item)/receipt_record/putaway_task |
| wms-outbound | 8144 | 出库作业 | wms_outbound_order(+item)/pick_task/wave/shipment |
| wms-inventory | 8145 | 库存中心 | wms_inventory/lock/txn/allocation/stocktake_*/transfer_order |
| wms-gateway | 8100 | 统一入口，按路径前缀路由（lb://服务名） | - |

## 鉴权设计（拆分零改造的关键）

单体鉴权是 **DB 会话式**：`/auth/login` 签发 token 写 `sys_session`，
各请求由 `AuthContextFilter` + `TokenStore`（内存缓存 60s + 回源查库）校验。
拆分后所有服务共库，`sys_session` 谁都能查 → **网关不鉴权、各业务服务本地校验**，
公共鉴权代码原样下沉 wms-common，一行没改。

## 启动

```bash
# 0. 依赖：MySQL(3306)、Nacos(8848, standalone)
# Nacos 首次启动：startup.cmd -m standalone
# 1. 打包
mvn package -DskipTests
# 2. 一键启动（Windows Git Bash）
./start-all.sh
# 3. 前端（wms_warehouse-web 代理已指向网关 8100）
cd ../wms_warehouse-web && npm run serve   # http://localhost:9040
```

登录：admin / admin123（与单体同一套种子数据）。

## 更新记录

- 2026-11-05 V8.0 拆分完成：单体零跨域引用（controller/service 均单域依赖），
  按域整体搬迁 + OpeLog/OpeLogMapper 下沉 wms-common + MapperScan 加扫 common.log 包。
