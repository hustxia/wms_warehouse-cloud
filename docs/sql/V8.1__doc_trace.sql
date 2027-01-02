-- WMS V8.1：单据级追溯与全链路查询（只读版）
--   本版【零 DDL】：不建业务表、不改既有表结构、不写任何库存数量。
--   链路节点全部由既有表只读聚合（入库 5 节点 / 出库 6 节点），因此迁移文件只做 schema_version 幂等记账，
--   让 scripts/db-migrate.sh 的版本链保持连续，避免「文件缺失」被误判为漏跑迁移。
--
--   读的表（全部既有，均未改动）：
--     主库 wms_warehouse：wms_inbound_order / wms_inbound_order_item / wms_receipt_record / wms_putaway_task
--                        wms_outbound_order / wms_outbound_order_item / wms_pick_task
--                        wms_pda_check_record / wms_package / wms_load_order / wms_load_order_item
--                        wms_shipment / wms_sn_registry
--     库存库 wms_inventory：wms_inventory_txn / wms_inventory / wms_allocation
--
--   为什么不在本文件加索引：CREATE INDEX 在 MySQL 没有 IF NOT EXISTS 幂等写法，硬加会让重复跑报错；
--   且 wms_inventory_txn 已存在 idx_ref_order(ref_order_no) / idx_type_time / idx_sku_time，
--   链路查询的流水分支天然命中 idx_ref_order。建议的复合索引写在
--   docs/design/WMS-V8.1-单据级追溯-设计.md「4.5 建议索引」章节，由接手方评估数据量后手工执行。
--
--   菜单/权限点：本文件末尾统一登记 810101「单据级追溯」菜单；接口权限点
--   wms:v8.1:trace / wms:v8.1:inbound / wms:v8.1:outbound 由 V81ApiPerms 注册（fail-closed）。
--
--   由 scripts/db-migrate.sh 按文件名顺序执行（默认库 wms_warehouse），成功后在 schema_version 记账；可重复跑。
--   铁律：本文件只有 CREATE TABLE IF NOT EXISTS / INSERT IGNORE，不写任何业务数据与库存数量。

CREATE TABLE IF NOT EXISTS schema_version (
  version VARCHAR(64) NOT NULL, description VARCHAR(200) NOT NULL,
  applied_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, PRIMARY KEY (version)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='数据库迁移版本记录';

-- ---------- schema_version 幂等记账（零 DDL 版本；重复跑 0 变更） ----------
INSERT IGNORE INTO schema_version (version, description)
VALUES ('V8.1__doc_trace', 'SQL 迁移：V8.1 单据级追溯与全链路查询（零 DDL，只读聚合既有表；仅记账）');

-- ---------- 菜单与权限点：单据级追溯（统一接入，菜单不带版本前缀） ----------
INSERT IGNORE INTO sys_menu (id, parent_id, name, path, component, perms, type, sort, status, deleted) VALUES
  (810101, 0,      '单据级追溯',   '/v81/trace', 'v81_trace/index', 'wms:v8.1:trace',    1, 8101, 1, 0),
  (810102, 810101, '入库链路查询', '',           '',                'wms:v8.1:inbound',  2, 8102, 1, 0),
  (810103, 810101, '出库链路查询', '',           '',                'wms:v8.1:outbound', 2, 8103, 1, 0);

INSERT IGNORE INTO sys_role_menu (role_id, menu_id)
SELECT r.id, m.id FROM sys_role r, sys_menu m
WHERE r.deleted = 0 AND m.id IN (810101, 810102, 810103);
