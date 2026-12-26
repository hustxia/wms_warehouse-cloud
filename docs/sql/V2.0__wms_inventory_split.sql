-- ============================================================
-- V2.0 生产可用：库存域独立库 + 消息台账 + 迁移基线 + 服务间签名 nonce
--
-- 幂等：可重复执行。所有 DDL 用 IF NOT EXISTS / information_schema 判定，
--       不使用 DELIMITER / 存储过程（JDBC 与 mysql 客户端都能跑）。
-- 执行：bash scripts/db-migrate.sh（按 schema_version 记录版本，重复执行 0 变更）
--       本脚本仅建结构与空表；库存域历史数据的搬迁由 db-migrate.sh 的
--       copy_table 步骤完成（要剔除生成列 qty_available，SQL 静态写不死）。
--
-- 归属划分（F-02）
--   主库 wms_warehouse：sys_* 系统表、业务单据表（入库/出库/波次/发运/主数据）、
--                       wms_request_log（入库/出库侧幂等键）、消息台账、nonce
--   库存库 wms_inventory：库存/流水/占用/冻结/盘点/移库 7 张域表 +
--                       本服务自己的 wms_request_log 副本 + 消费幂等表
--
-- 为什么 wms_request_log 在两边都有（不是重复设计）：
--   幂等键必须与业务写入在同一个本地事务里，否则失败会永久占键。
--   库存服务独立库后，盘点/移库/冲销的占位写必须落在 wms_inventory 库；
--   入库/出库的占位写留在主库。两个服务的 requestId 天然不重叠（前缀不同），
--   因此按库分表不会互相干扰，也不存在双写对不齐的问题。
-- ============================================================

CREATE DATABASE IF NOT EXISTS wms_inventory
    DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;

-- ---------- 1. 库存域 7 张表：结构跟随主库（CREATE TABLE ... LIKE 保留索引/生成列/注释） ----------
CREATE TABLE IF NOT EXISTS wms_inventory.wms_inventory        LIKE wms_warehouse.wms_inventory;
CREATE TABLE IF NOT EXISTS wms_inventory.wms_inventory_txn    LIKE wms_warehouse.wms_inventory_txn;
CREATE TABLE IF NOT EXISTS wms_inventory.wms_inventory_lock   LIKE wms_warehouse.wms_inventory_lock;
CREATE TABLE IF NOT EXISTS wms_inventory.wms_allocation       LIKE wms_warehouse.wms_allocation;
CREATE TABLE IF NOT EXISTS wms_inventory.wms_stocktake_order  LIKE wms_warehouse.wms_stocktake_order;
CREATE TABLE IF NOT EXISTS wms_inventory.wms_stocktake_item   LIKE wms_warehouse.wms_stocktake_item;
CREATE TABLE IF NOT EXISTS wms_inventory.wms_transfer_order   LIKE wms_warehouse.wms_transfer_order;

-- ---------- 2. 库存库内的幂等键副本（库存服务自己的动作） ----------
CREATE TABLE IF NOT EXISTS wms_inventory.wms_request_log LIKE wms_warehouse.wms_request_log;

-- ---------- 3. 消费幂等表（必须与库存写入同库同事务） ----------
CREATE TABLE IF NOT EXISTS wms_inventory.wms_mq_consume_log (
    id           BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    event_id     VARCHAR(64)  NOT NULL                COMMENT '事件唯一号（生产端生成）',
    event_type   VARCHAR(32)  NOT NULL                COMMENT '事件类型：INBOUND_INCREASE/OUTBOUND_PICK',
    result_json  TEXT                                 COMMENT '消费结果快照，重复投递原样返回',
    consumed_at  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '消费时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_event (event_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='消息消费幂等表（库存库）';

-- ---------- 4. 迁移版本基线（主库） ----------
CREATE TABLE IF NOT EXISTS schema_version (
    version     VARCHAR(64)  NOT NULL COMMENT '版本号：V2.0 起',
    description VARCHAR(200) NOT NULL COMMENT '迁移说明',
    applied_at  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '执行时间',
    PRIMARY KEY (version)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='迁移版本基线';

-- ---------- 5. 消息台账（主库；生产端与消费端都写，跨库不参与本地事务） ----------
CREATE TABLE IF NOT EXISTS wms_mq_message (
    id           BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    event_id     VARCHAR(64)  NOT NULL                COMMENT '事件唯一号（事务消息的业务键）',
    event_type   VARCHAR(32)  NOT NULL                COMMENT 'INBOUND_INCREASE/OUTBOUND_PICK',
    topic        VARCHAR(128) NOT NULL                COMMENT '主题',
    biz_key      VARCHAR(64)  NOT NULL DEFAULT ''     COMMENT '业务键（单据号/出库单号）',
    payload      MEDIUMTEXT                           COMMENT '事件体 JSON（重放用）',
    status       VARCHAR(16)  NOT NULL                COMMENT 'SENT/CONSUMED/FAILED/DEAD/FALLBACK',
    retry_count  INT          NOT NULL DEFAULT 0      COMMENT '消费重试次数',
    error_msg    VARCHAR(1000)                        COMMENT '最近一次失败原因',
    trace_id     VARCHAR(64)  NOT NULL DEFAULT ''     COMMENT '链路 ID',
    create_time  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '写入时间',
    update_time  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '状态更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_event (event_id),
    KEY idx_status (status),
    KEY idx_biz (biz_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='事务消息台账（生产端写入，消费端回写状态）';

-- ---------- 6. 死信表（重试超限后落这里，供运维重放） ----------
CREATE TABLE IF NOT EXISTS wms_mq_dead_letter (
    id          BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    event_id    VARCHAR(64)  NOT NULL                COMMENT '事件唯一号',
    event_type  VARCHAR(32)  NOT NULL                COMMENT '事件类型',
    payload     MEDIUMTEXT                           COMMENT '事件体 JSON',
    error_msg   VARCHAR(1000)                        COMMENT '最终失败原因',
    retry_count INT          NOT NULL DEFAULT 0      COMMENT '累计重试次数',
    replayed    TINYINT      NOT NULL DEFAULT 0      COMMENT '是否已重放：0 否 1 是',
    create_time DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '入库时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_event (event_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='消息死信（超限）';

-- ---------- 7. 服务间调用签名 nonce（防重放，5 分钟窗口） ----------
CREATE TABLE IF NOT EXISTS wms_internal_nonce (
    nonce       VARCHAR(64)  NOT NULL COMMENT '一次性随机串',
    caller      VARCHAR(64)  NOT NULL DEFAULT '' COMMENT '调用方服务名',
    create_time DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '首次使用时间',
    PRIMARY KEY (nonce),
    KEY idx_create (create_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='服务间签名 nonce（防重放）';
