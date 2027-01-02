# WMS V8.0 维度收口 设计文档（多组织 / 包装换算 / 序列号规则与分配）

> 版本：V8.0（对应 `docs/plans/WMS-未完成功能梳理与10版本规划.md` §V8.0 的 M2-12、M1-11、M1-13、M10-8）
> 交付日期：2027-01-02
> 迁移脚本：`docs/sql/V8.0__org_pack_sn.sql`
> 代码落点：`wms-master`（主数据）/ `wms-inbound`（新增文件）/ `wms-outbound`（新增文件）/ `wms-web/src/views/v80_master`

---

## 1 目标与范围

### 1.1 目标（本版交付什么）

| 编号 | 事项 | 交付形态 |
| --- | --- | --- |
| M2-12 | 多组织：`wms_org` 从「表在、Java 零引用」变为可用 | 组织主数据 CRUD（单层）+ 用户组织授权（`sys_user_org`）+ 单据 `org_id` 列 + 单据查询按 org 过滤（fail-closed）+ 单据组织归属落库 + 内部端点 `/internal/org/scope` |
| M1-11 | 包装单位换算 | 新表 `wms_sku_pack_conv`（SKU × 单位 → 基本单位系数，列转行，加规则零 DDL）+ 换算 CRUD + 只读折算（主数据侧 / 入库侧各一个端点，同口径） |
| M1-13 | 序列号规则 | 新表 `wms_sn_rule`（前缀 / 位数 / 校验位 / 流水位）+ 规则 CRUD + 批量生成端点，生成结果仍写既有唯一台账 `wms_sn_registry` |
| M10-8 | 序列号分配与校验 | SN 分配端点（把在库 SN 绑到单据）+ 拣货/复核 SN 校验端点（`is_serial=0` 不生成；`is_serial=1` 少扫必拦），校验端点独立可用 |

### 1.2 不做什么（明确负向边界，避免被当成漏做）

1. **不做组织树**：`wms_org.parent_id` 恒写 0，只有单层；组织层级/汇总/合并报表不在本版。
2. **不改既有主流程的默认语义**：收货、拣货、发运、装箱复核的既有方法签名与默认行为一行不改；本版只提供**可独立调用的端点 + 支持类**，接线留给后续版本（见 §7 待接入钩子）。
3. **不动库存数量**：本版所有写操作只写组织/换算/规则/SN 台账，不写 `wms_inventory`、不写库存流水、不新增库存口径。
4. **不另建 SN 台账**：SN 的唯一台账仍是 `wms_sn_registry`；分配只改它的 `doc_no`，**不改 status**（发运时置 OUTBOUND 的既有状态机不动）。
5. **不改网关、不改根 pom、不改 `application.yml`、不改 `menu-groups.js`、不改 `router/index.js`**：新端点全部落在既有路由前缀（`/wms_master/**`、`/wms_receipt_record/**`、`/wms_outbound_order/**`）之下；前端页面需由后续统一的路由/菜单接入动作挂载。
6. **不写 e2e / 不改脚本**：`scripts/**` 零改动。
7. **不做组织维度的库存隔离**：`wms_inventory` 不加 `org_id`（属 `wms-inventory` 域，另一处正在改动）。

---

## 2 表结构

数据库：`wms_warehouse`（主库）。脚本全部幂等：建表 `IF NOT EXISTS`、加列 `information_schema` + `PREPARE`、种子 `INSERT IGNORE`；字符集 `utf8mb4`；公共审计列 `create_by / create_time / update_by / update_time / deleted` 齐备；新表主键段位 **8400xx**。

### 2.1 `wms_org`（既有表，V8.0 补 3 列）

| 列 | 类型 | 空 | 默认 | 说明 |
| --- | --- | --- | --- | --- |
| id | BIGINT | N | auto | 组织ID |
| org_code | VARCHAR(32) | N | — | 组织编码，唯一 |
| org_name | VARCHAR(128) | N | — | 组织名称 |
| parent_id | BIGINT | N | 0 | 上级组织；**V8.0 单层，恒 0** |
| **org_type** | VARCHAR(16) | N | OPERATION | 新增。`HEADQUARTER` 总部 / `OPERATION` 运营中心 |
| **is_default** | TINYINT | N | 0 | 新增。默认组织（全表至多一行为 1）；单据 `org_id` 为 NULL 时归属它 |
| **remark** | VARCHAR(255) | Y | NULL | 新增。备注 |
| status | TINYINT | N | 1 | 1 启用 / 0 停用 |
| create_by / create_time / update_by / update_time / deleted | — | — | — | 审计列 |

### 2.2 `sys_user_org`（新表：用户组织数据权限）

| 列 | 类型 | 空 | 说明 |
| --- | --- | --- | --- |
| id | BIGINT | N | 主键（种子 8403xx） |
| user_id | BIGINT | N | `sys_user.id` |
| org_id | BIGINT | N | `wms_org.id` |
| create_by / create_time / update_by / update_time / deleted | — | — | 审计列 |

索引：`UNIQUE uk_user_org(user_id, org_id)`、`KEY idx_suo_org(org_id)`。
**fail-closed 依据**：无授权行 = 无可见组织；超管（`sys_role.role_key='admin'` 或 `role_id=1`）不受限。

### 2.3 `wms_sku_pack_conv`（新表：SKU × 包装单位 → 基本单位系数）

| 列 | 类型 | 空 | 默认 | 说明 |
| --- | --- | --- | --- | --- |
| id | BIGINT | N | — | 换算行ID（种子 8401xx） |
| sku_id | BIGINT | N | 0 | SKU ID；**0 = 全 SKU 通用兜底** |
| unit_id | BIGINT | N | — | `wms_pack_unit.id` |
| unit_code | VARCHAR(64) | N | — | 单位编码快照 |
| unit_name | VARCHAR(64) | N | — | 单位名称快照 |
| base_unit | VARCHAR(32) | N | 件 | 基本单位快照 |
| conv_rate | DECIMAL(18,6) | N | — | 1 包装单位 = conv_rate 基本单位，必须 > 0 |
| status | TINYINT | N | 1 | 1 启用 / 0 停用 |
| remark | VARCHAR(255) | Y | NULL | 备注 |
| create_by / create_time / update_by / update_time / deleted | — | — | — | 审计列 |

索引：`UNIQUE uk_spc_sku_unit(sku_id, unit_id)`、`KEY idx_spc_sku(sku_id, status)`。
**列转行**：新增一种包装单位只插一行，零 DDL；`uniq(sku_id, unit_id)` 保证同 SKU 同单位只有一个系数。
**系数优先级（两侧必须同口径）**：SKU 专属行 → `sku_id=0` 通用行 → `wms_pack_unit.conv_rate`（V5.2 的单位级兜底）。

### 2.4 `wms_sn_rule`（新表：序列号规则）

| 列 | 类型 | 空 | 默认 | 说明 |
| --- | --- | --- | --- | --- |
| id | BIGINT | N | — | 规则ID（种子 8402xx） |
| rule_code | VARCHAR(64) | N | — | 规则编码，唯一 |
| rule_name | VARCHAR(128) | N | — | 规则名称 |
| sku_id | BIGINT | N | 0 | 适用 SKU；0 = 全 SKU 通用兜底 |
| prefix | VARCHAR(16) | N | SN | 前缀，`[A-Z0-9]{0,16}` |
| date_part | VARCHAR(16) | N | NONE | 日期段：`NONE` / `YYMMDD` / `YYYYMMDD` / `YYMM` |
| seq_width | TINYINT | N | 6 | **流水位**（左补 0 位宽，4~12） |
| total_len | TINYINT | N | 0 | **位数**（SN 总长；0=不校验，>0 时生成必须等长，8~32） |
| check_digit | TINYINT | N | 0 | **校验位**：1 追加 MOD10 校验位 / 0 不追加 |
| seq_next | BIGINT | N | 1 | 下一个流水号，生成时 `seq_next = seq_next + qty` 原子递增 |
| status | TINYINT | N | 1 | 1 启用 / 0 停用（同一 SKU 仅一条启用规则） |
| remark | VARCHAR(255) | Y | NULL | 备注 |
| create_by / create_time / update_by / update_time / deleted | — | — | — | 审计列 |

索引：`UNIQUE uk_snr_code(rule_code)`、`KEY idx_snr_sku(sku_id, status)`。

### 2.5 单据表补列

| 表 | 新增列 | 说明 |
| --- | --- | --- |
| `wms_inbound_order` | `org_id BIGINT NULL` | 组织ID；**NULL = 默认组织**（`wms_org.is_default=1`） |
| `wms_outbound_order` | `org_id BIGINT NULL` | 同上 |

### 2.6 复用表（不新建）

| 表 | 用法 |
| --- | --- |
| `wms_sn_registry` | SN 唯一台账。生成：`INSERT`（status=`IN_STOCK`）；分配：`UPDATE doc_no`；校验：只读 |
| `wms_pack_unit` | 包装单位字典，单位级 `conv_rate` 作为第三档兜底 |
| `wms_sku.is_serial` | 序列号开关：0 不生成/不校验，1 生成/必校验 |
| `wms_request_log` | 写端点 requestId 幂等记录 |

### 2.7 种子数据

| 类别 | 内容 |
| --- | --- |
| 组织 | `840001 / ORG-SH / 上海运营中心`；并把 `700001` 标为默认 + HEADQUARTER，三个组织 `parent_id=0` |
| 换算 | sku1：盒=10、**箱=12（3 箱=36 件）**、托盘=144；sku2：箱=12 |
| SN 规则 | `SNR-DEFAULT`（SN+YYMMDD+6 位流水，通用兜底）、`SNR-CHECK16`（sku1 专属，总长 16 位，末位 MOD10 校验） |
| 用户组织 | 只给已存在用户授权（admin→700001），避免悬挂行；脚本内注释给出给 `op2/op3` 授权 700002 / 840001 的现成 SQL（用于组织隔离演示） |
| 菜单/权限 | `sys_menu` 840801/840802/840803 + `sys_role_menu` 按现有角色动态授予（`SELECT r.id, m.id FROM sys_role r, sys_menu m`，不写死 role_id） |

---

## 3 接口契约

统一约定：

- 前缀 `/api/demo` 由前端 `request.js` 拼接；下表为**网关后的完整业务路径**。
- 返回 `Result{code,msg,data}`；成功 `code=0`（前端 `unwrap` 取 `data`）；业务拦截 `code=40000`。
- 所有 `id` / `*Id` 字段服务端字符串化返回（雪花与自增混用，JS 只有 53 位精度）。
- **幂等键**：写端点在 body 里带 `requestId`（前端 `newRequestId(action)` 生成），命中重放返回 `replayed:true` 且不重复落库；缺 `requestId` 直接 `40000`。

### 3.1 wms-master（组织 / 换算 / SN 规则与生成）

| # | 方法 | 完整路径 | 幂等键 | 说明 |
| --- | --- | --- | --- | --- |
| 1 | GET | `/wms_master/v80/meta` | — | 枚举 + 组织清单 + 包装单位 + SKU（含 `isSerial`）+ 当前用户组织范围 |
| 2 | GET | `/wms_master/v80/org/scope` | — | 当前用户组织范围（`mode=ALL/SCOPED`、`orgIds`、`defaultOrgId`） |
| 3 | POST | `/wms_master/v80/org/page` | — | 组织分页（受 org 范围限制） |
| 4 | POST | `/wms_master/v80/org/save` | `requestId` | 新增/编辑组织（`parent_id` 强制 0） |
| 5 | POST | `/wms_master/v80/org/delete` | `requestId` | 删除组织（默认组织、被单据引用、无权限均拦截；同时软删 `sys_user_org`） |
| 6 | POST | `/wms_master/v80/org/default` | `requestId` | 切换默认组织（先清旧默认再置新） |
| 7 | POST | `/wms_master/v80/org/doc/page` | — | 单据按 org 过滤分页（`docType=INBOUND/OUTBOUND/ALL`；**越权返回空集，不 500**） |
| 8 | POST | `/wms_master/v80/org/doc/bind` | `requestId` | 单据组织归属落库/继承（`docType` + `docId` + `orgId`） |
| 9 | POST | `/wms_master/v80/pack-conv/page` | — | 换算行分页 |
| 10 | POST | `/wms_master/v80/pack-conv/save` | `requestId` | 换算行新增/编辑（系数 > 0，保留 6 位小数） |
| 11 | POST | `/wms_master/v80/pack-conv/delete` | `requestId` | 换算行删除（软删） |
| 12 | POST | `/wms_master/v80/pack-conv/resolve` | — | 只读折算：`packQty × 系数 = baseQty`；传 `baseQty` 则反算包装数量 |
| 13 | POST | `/wms_master/v80/sn-rule/page` | — | SN 规则分页 |
| 14 | POST | `/wms_master/v80/sn-rule/save` | `requestId` | 规则新增/编辑（流水位 4~12、总长 0 或 8~32、同 SKU 仅一条启用） |
| 15 | POST | `/wms_master/v80/sn-rule/delete` | `requestId` | 规则删除（软删，已生成台账不受影响） |
| 16 | POST | `/wms_master/v80/sn/generate` | `requestId` | 按规则生成 SN 并写 `wms_sn_registry`；`is_serial=0` 返回 `generated:false` |

**内部端点（服务间，网关不路由）**

| 方法 | 完整路径 | 鉴权 | 说明 |
| --- | --- | --- | --- |
| GET | `/internal/org/scope?username=&orgId=` | `X-Internal-Token` | 取指定用户组织范围；可选回 `canAccessOrg`。**空集 = 无可见组织** |

### 3.2 wms-inbound（包装换算，只读）

| # | 方法 | 完整路径 | 幂等键 | 说明 |
| --- | --- | --- | --- | --- |
| 17 | GET | `/wms_receipt_record/v80/pack/conv?skuId=` | — | 该 SKU 可用换算行（SKU 专属在前，`scope=SKU/GLOBAL`） |
| 18 | POST | `/wms_receipt_record/v80/pack/preview` | — | 折算预览：入参 `skuId/packUnitId/packQty`，出参 `baseQty/convRate/receiptHint`（只读，无写表） |

### 3.3 wms-outbound（SN 分配与校验）

| # | 方法 | 完整路径 | 幂等键 | 说明 |
| --- | --- | --- | --- | --- |
| 19 | POST | `/wms_outbound_order/v80/sn/allocate` | `requestId` | 为单据分配 SN：按 `skuId/ownerId/warehouseId` 取 `IN_STOCK` SN 绑 `doc_no`；不足则整单失败 |
| 20 | POST | `/wms_outbound_order/v80/sn/verify` | — | 拣货/复核校验（只读）：`skuId/qty/snCodes[]/docNo?/stage=PICK\|CHECK` |
| 21 | GET | `/wms_outbound_order/v80/sn/list?docNo=&skuId=` | — | 某单据已分配 SN 列表（复核页对账） |

### 3.4 请求/响应示例

```jsonc
// POST /wms_master/v80/pack-conv/resolve
{ "skuId": "1", "packUnitId": "600303", "packQty": "3" }
// →
{ "code": 0, "data": {
  "skuId": "1", "packUnitId": "600303", "unitCode": "PU-CTN", "unitName": "箱", "baseUnit": "件",
  "convRate": 12.000000, "source": "SKU", "packQty": 3, "baseQty": 36.0000,
  "readonlyFields": ["convRate", "baseQty", "packQty"] } }

// POST /wms_master/v80/sn/generate
{ "requestId": "v80-sn-gen-1735...", "skuId": "1", "ownerId": "1", "warehouseId": "1", "qty": 3 }
// →
{ "code": 0, "data": { "generated": true, "count": 3, "ruleCode": "SNR-CHECK16",
  "seqFrom": 1, "seqTo": 3, "snCodes": ["SN26010200000012", "..."], "replayed": false } }

// POST /wms_outbound_order/v80/sn/verify（少扫 → 拦截）
{ "skuId": "1", "qty": 3, "docNo": "SO-1", "stage": "PICK", "snCodes": ["SN26010200000012"] }
// → { "code": 40000, "msg": "SN 少扫：应扫 3 个，实扫 1 个，缺 2 个", "data": null }
```

---

## 4 前端页面与交互

目录：`wms-web/src/views/v80_master/`（**不改** `src/api`、`router/index.js`、`menu-groups.js`）

| 文件 | 页面 | 建议路由 | 主要交互 |
| --- | --- | --- | --- |
| `api.js` | 接口与枚举唯一真源 | — | `ORG_TYPES/DATE_PARTS/DOC_TYPES/SN_STAGES/ENABLE_STATUSES` + 全部 21 个端点封装 + `newRequestId` |
| `org.vue` | 组织主数据 | `/v80/org`，component `v80_master/org` | 组织分页/新增/编辑/删除/设为默认；顶部展示当前用户组织范围；第二块「单据按组织过滤」可切 `INBOUND/OUTBOUND/ALL`、按组织筛选、行内「归入组织」（弹出选组织 → `org/doc/bind`）。越权时页面提示「可能无权限（fail-closed 返回空集）」而不是报错 |
| `pack-conv.vue` | 包装单位换算 | `/v80/pack-conv`，component `v80_master/pack-conv` | 换算行分页/新增/编辑/删除；下方「折算预览」同时调主数据 `pack-conv/resolve` 与入库侧 `pack/preview`，两行结果对照（不一致时给出并发改动告警） |
| `sn-rule.vue` | 序列号规则与分配 | `/v80/sn-rule`，component `v80_master/sn-rule` | 规则分页/新增/编辑/删除；左卡「按规则生成 SN」（结果只读文本域）；右卡「分配 + 拣货/复核校验」（分配结果只读、「带入已分配 SN」回填、少扫/多扫/重复/串货被拦截后保留现场） |

统一交互约定：

1. **双层只读**：`convRate`、`baseQty`、`snCodes`、`seqNext` 均由服务端计算/生成，前端只展示（输入框中 `readonly`/`disabled`，后端也不接受外部 SN 码写入）。
2. **枚举不散落**：页面所有下拉/标签都从 `api.js` 的字典渲染，后端 `V80MasterService` 里的中文穷举只作契约镜像。
3. **幂等可见**：写操作结果若 `replayed:true`，页面提示「已按 requestId 回放，未重复落库」。
4. **不新建 `src/api/*.js`**：本版接口封装放在 `views/v80_master/api.js`，避免与其他域的 api 文件冲突。

---

## 5 权限点与菜单

### 5.1 权限点

| 权限点 | 覆盖端点 | 说明 |
| --- | --- | --- |
| `wms:v8:org` | `/wms_master/v80/meta`、`/org/scope`、`/org/*`、`/org/doc/*` | 组织主数据 + 单据组织维度 |
| `wms:v8:pack` | `/wms_master/v80/pack-conv/*`、`/wms_receipt_record/v80/pack/*` | 包装单位换算（主数据 + 入库侧折算） |
| `wms:v8:sn` | `/wms_master/v80/sn-rule/*`、`/wms_master/v80/sn/generate`、`/wms_outbound_order/v80/sn/*` | 序列号规则、生成、分配、校验 |

登记位置（`ApiPermContributor`，缺登记即 fail-closed）：

- `wms-master/src/main/java/com/wms_warehouse/common/auth/V80MasterApiPerms.java`
- `wms-inbound/src/main/java/com/wms_warehouse/common/auth/V80InboundApiPerms.java`
- `wms-outbound/src/main/java/com/wms_warehouse/common/auth/V80OutboundApiPerms.java`

### 5.2 `sys_menu` 建议行（**不插到其它域，仅本脚本内种子**）

| id | parent_id | name | path | component | perms | type | sort |
| --- | --- | --- | --- | --- | --- | --- | --- |
| 840801 | 0 | V8.0 组织主数据 | /v80/org | v80_master/org | wms:v8:org | 1 | 801 |
| 840802 | 0 | V8.0 包装换算 | /v80/pack-conv | v80_master/pack-conv | wms:v8:pack | 1 | 802 |
| 840803 | 0 | V8.0 序列号规则 | /v80/sn-rule | v80_master/sn-rule | wms:v8:sn | 1 | 803 |

`sys_role_menu`：按**现有角色**动态授予（`INSERT IGNORE ... SELECT r.id, m.id FROM sys_role r, sys_menu m`），不写死 role_id。**菜单只是权限点载体，路由挂载本版未做**（见 §8 交接要点第 4 条）。

---

## 6 状态与校验规则

### 6.1 组织

| 规则 | 行为 |
| --- | --- |
| 单层 | `parent_id` 强制写 0；前端「上级组织」只读展示「0（单层，不做组织树）」 |
| 默认组织唯一 | `org/default` 先把旧默认清 0 再置 1；`is_default=1` 的组织不允许删除 |
| 删除前置 | 有 `wms_inbound_order` / `wms_outbound_order` 引用该 org 时拦截，并提示引用张数 |
| 越权 | 非超管且组织不在 `sys_user_org` 授权集：写操作 `40000`，查询返回空集 |
| fail-closed | 无任何授权行 → `allowed` 为空集 → 查询条件追加 `1 = 0`（HTTP 200 + `records:[]`，**不抛 500**） |
| NULL 归属 | 单据 `org_id IS NULL` 视为默认组织：按默认组织筛选时并上 `org_id IS NULL` |

### 6.2 包装换算

| 规则 | 行为 |
| --- | --- |
| 系数 | `convRate > 0`，最多 6 位小数；前端不可改写计算结果 |
| 唯一 | `(sku_id, unit_id)` 唯一；重复时提示「请直接编辑」 |
| 单位存在性 | `unitId` 必须命中 `wms_pack_unit`（未删除），否则 `40400` |
| 缺省不折算 | 只有**同时显式传** `packQty` 与 `packUnitId` 才折算；缺任一个即返回原数量（既有收货口径不变） |
| 三档兜底 | SKU 专属 → `sku_id=0` 通用 → `wms_pack_unit.conv_rate`，响应里用 `source=SKU/GLOBAL/UNIT` 标明 |
| 小数量化 | 折算/反算统一 `scale=4, HALF_UP` |

### 6.3 序列号

| 规则 | 行为 |
| --- | --- |
| 开关 | `wms_sku.is_serial=0`：生成返回 `generated:false`、分配返回 `allocated:false`、校验返回 `passed:true`（`required=0`）并给 `hint` |
| 规则选择 | 显式 `ruleId`/`ruleCode` → SKU 专属启用规则 → `sku_id=0` 通用启用规则；都没有则 `40000` |
| 编码结构 | `前缀 + 日期段 + 流水(左补 0 到 seq_width) + [MOD10 校验位]` |
| 位数校验 | `total_len>0` 时生成长度必须等于它，否则 `40000` 并提示「调整前缀/日期段/流水位」 |
| 流水 | `seq_next = seq_next + qty` 后回读，取 `[end-qty+1, end]`；同一事务内完成，重复跑不会重号 |
| 重复 | `wms_sn_registry.sn_code` 唯一键冲突 → `40000`「序列号重复（规则流水被回拨过）」 |
| 分配 | 只取 `status='IN_STOCK'` 且 `doc_no` 为空/同单的 SN；**不足即整单失败**，不部分分配；不改 status |
| 校验 | 重复扫 / 少扫 / 多扫 / 未登记 / 串 SKU / VOID / 已绑他单 → 全部 `40000` 拦截；通过返回 `passed:true, required, scanned` |
| 只读 | 生成与分配结果服务端产出，不接受前端回传的 SN 码 |

### 6.4 幂等

| 端点类别 | 幂等键 | 重放行为 |
| --- | --- | --- |
| 组织 save/delete/default、单据 bind、换算 save/delete、规则 save/delete、SN generate、SN allocate | body `requestId`（必填） | 回 `replayed:true` + 上次结果，不重复落库 |
| 各 page / resolve / preview / verify / list / meta / scope | 无（只读） | 幂等天然成立 |

业务失败时会清掉 `wms_request_log` 占位行，运维可用**同一 requestId 重试**。

---

## 7 待接入钩子（本版未做，接入点已定位到行）

> 原则：本版**不接线**，只交付端点与支持类。下列钩子按优先级排列，每个都写清了「改哪一行、接什么、默认语义如何保持不变」。

| 编号 | 主流程 | 接入点（文件:行） | 接入内容 | 不接时的现状 |
| --- | --- | --- | --- | --- |
| **H-1** | 入库收货装箱折算 | `wms-inbound/.../service/impl/WmsInboundBizServiceImpl.java:131`（`receive` 内 `QtyUtils.requirePositive(reqItem.getReceivedQty(), "收货数量")`） | `ReceiveRequest.Item` 加**可选** `packQty` / `packUnitId` 两个字段；在该行之后把 `qty` 替换为 `packSupport.resolveReceiveQty(skuId, qty, packQty, packUnitId)`。不传两个新字段时返回值恒等于 `qty`，既有断言（如「收 3 箱 → 流水 3」）不受影响 | 收货数量恒按基本单位处理；折算只能通过 `POST /wms_receipt_record/v80/pack/preview` 预检 |
| **H-2** | 拣货 SN 必扫 | `wms-outbound/.../service/impl/WmsOutboundBizServiceImpl.java:256`（拣货明细 `QtyUtils.requirePositive(reqItem.getPickedQty(), "拣货数量")`） | `PickRequest.Item` 加**可选** `snCodes`；在该行之前调用 `V80OutboundSnService.verify({skuId, qty, docNo, stage:"PICK", snCodes})`。`snCodes` 为空 且 `is_serial=0` 时直接放行（现行为） | 拣货不看 SN，`is_serial=1` 也能少扫过账 |
| **H-3** | 复核/装箱 SN 校验 | `wms-outbound/.../service/V32PackLoadService.java:267`（查 `wms_pda_check_record` 的那条 SQL 之前） | 在写复核记录前调用同一 `verify(..., stage:"CHECK")`；通过后才允许写 `wms_pda_check_record` | 复核与 SN 无关 |
| **H-4** | 建单继承组织 | `wms-inbound/.../controller/WmsInboundOrderController.java:151-155`（通用 `@PostMapping` + `service.save(entity)`）、`:229`（`save-with-children`）；出库同名位置 `WmsOutboundOrderController.java:155-159`、`:249` | 落库前 **`org_id == null` 时**填当前用户组织（范围唯一则填它，多个则填 `defaultOrgId`，无授权则不填=默认组织）；已有值不覆盖 | 单据 `org_id` 恒 NULL → 全部算默认组织；需要手动调 `POST /wms_master/v80/org/doc/bind` 补 |
| **H-5** | 出库发运 SN 状态机 | `wms-outbound/.../WmsOutboundBizServiceImpl.java`（`ship` 方法内更新 SN 状态的既有逻辑处） | 把本单已分配 SN 由 `IN_STOCK` 置 `OUTBOUND`（本版 deliberately 未碰，避免与既有发运逻辑抢状态） | 已分配 SN 的 status 保持 `IN_STOCK`，`doc_no` 已绑定，不影响既有发运 |
| **H-6** | 库存组织维度 | `wms-inventory`（另一设备/Agent 负责域） | `wms_inventory` / 流水加 `org_id` 并按 org 过滤 | 库存仍无组织维度；组织只作用于单据与 SN |

---

## 8 交接要点（给接手方 WorkBuddy）

### 8.1 跑什么命令

```powershell
# 1) 迁移（幂等，可重复跑；走既有脚本，勿手工改库）
bash scripts/db-migrate.sh          # 或按既有方式执行 docs/sql/V8.0__org_pack_sn.sql

# 2) 编译（本机离线仓库没有安装 wms-common 时用 -am 一起编，否则 -pl 单模块即可）
$env:MAVEN_OPTS="-Dfile.encoding=UTF-8"
& "C:\dev\maven\bin\mvn.cmd" -o -q -pl wms-master -am -DskipTests compile
& "C:\dev\maven\bin\mvn.cmd" -o -q -pl wms-system -am -DskipTests compile
& "C:\dev\maven\bin\mvn.cmd" -o -q -pl wms-inbound -am -DskipTests compile
& "C:\dev\maven\bin\mvn.cmd" -o -q -pl wms-outbound -am -DskipTests compile

# 3) 前端（由 DRI 统一构建，本版未跑）
cd wms-web; npm run build
```

> 注：`wms-inbound/.../V71InboundService.java` 曾带 UTF-8 BOM 导致 `javac` 报「非法字符 '\ufeff'」，本版已去掉这 3 个字节（语义零变更）。后续新增 Java 文件请保存为 **UTF-8 无 BOM**。

### 8.2 验什么（建议顺序）

1. **组织隔离**：给普通用户只授 700001，用其账号调 `POST /wms_master/v80/org/doc/page`（`orgId=700002`）→ 期望 `code=0, total=0`（**不是** 40000/500）。
2. **默认组织**：`org_id IS NULL` 的入库单在按默认组织筛选时应出现。
3. **换算口径**：`POST /wms_master/v80/pack-conv/resolve {skuId:1, packUnitId:600303, packQty:3}` → `baseQty=36`；同参调 `/wms_receipt_record/v80/pack/preview` 结果必须一致。
4. **缺省不折算**：去掉 `packQty/packUnitId` 后既有收货链路结果应与 V7.1 完全相同（回归重点）。
5. **SN 生成**：对 `is_serial=1` 的 SKU 生成 3 个 → `wms_sn_registry` 多 3 行且 `sn_code` 符合规则；同 `requestId` 重放 → `replayed:true` 且行数不变。
6. **SN 拦截**：`verify` 传 2 个 SN / qty=3 → `40000 SN 少扫…`；重复同一 SN → `40000 SN 重复扫描…`；`is_serial=0` 的 SKU → `passed:true, required:0`。
7. **幂等**：任意写端点用同一 `requestId` 连发两次，第二次 `replayed:true` 且库内不增行。
8. **流水不变**：本版不改库存数量，跑完后 `wms_inventory` 与流水应与跑前一致（除 H-1..H-6 未接线的预期差异）。

### 8.3 别碰什么

1. **别改既有方法签名与默认语义**：`WmsInboundBizServiceImpl.receive/putaway`、`WmsOutboundBizServiceImpl.pick/ship` 只允许「加可选入参 + 在其后追加钩子调用」，不允许改默认数量口径。
2. **别绕开 `InventoryCoreService`**：库存数量变更必须走它；且 `qty_after - qty_before = qty_change`。
3. **别改 `wms-inventory/**`**：另一 Agent 正在改，含库存组织维度（H-6）。
4. **别手改路由/菜单**：`wms-web/src/router/index.js`、`menu-groups.js` 属统一接入动作；本版只给了 `sys_menu` 建议行（§5.2）。
5. **别改网关 / 根 pom / `application.yml` / `scripts/**`**：新端点已落在既有路由前缀下，无需改配置。
6. **别另建 SN 台账或改 `wms_sn_registry.status` 语义**；分配只写 `doc_no`。
7. **别把换算系数写死在前端**：只能读 `api.js` → 后端 `resolve/preview`。

---

## 9 修订记录

| 版本 | 日期 | 修订人 | 说明 |
| --- | --- | --- | --- |
| V8.0 | 2027-01-02 | WMS 后端 Agent | 首版：M2-12 多组织（组织 CRUD / 用户组织授权 / 单据 org_id 与 fail-closed 过滤 / 归属落库 / `/internal/org/scope`）、M1-11 包装换算（`wms_sku_pack_conv` + CRUD + 双端折算）、M1-13 序列号规则（`wms_sn_rule` + 生成）、M10-8 序列号分配与拣货/复核校验；三个前端页面 + `api.js`；H-1~H-6 待接入钩子（本版不接线） |
| V8.0 验证 | 2027-01-02 | WMS 主线整合 | 已实施并验证：三份迁移之一 `V8.0__org_pack_sn.sql` 应用，3 页挂接 `/v80` 与菜单（不带版本前缀）；`V80MasterService#doc/bind` 审计 `update_by` 修正写 `UserContext.getUserId()`；`scripts/e2e-v80-dimension.mjs` **201/201**；V8 UI e2e 覆盖组织/换算/规则/生成/分配/校验全绿；全程零库存数量写入 |
