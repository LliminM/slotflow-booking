-- ============================================================
-- SlotFlow（刻约）到店套餐预约与核销履约域增量 DDL
-- 执行前提：已初始化 wayn_shop_*.sql / inventory_stock.sql / local_message.sql
-- ============================================================

-- 1. 扩展商品表：支持配置到店套餐履约规则
ALTER TABLE `shop_goods`
    ADD COLUMN `fulfillment_type` tinyint NOT NULL DEFAULT 0 COMMENT '履约类型：0-普通实物商品 1-到店套餐券',
    ADD COLUMN `valid_days` int NOT NULL DEFAULT 30 COMMENT '到店套餐购买后有效天数',
    ADD COLUMN `cancel_deadline_minutes` int NOT NULL DEFAULT 120 COMMENT '预约开始前允许取消截止分钟数',
    ADD COLUMN `no_show_grace_minutes` int NOT NULL DEFAULT 30 COMMENT '到店迟到爽约宽限分钟数',
    ADD COLUMN `applicable_store_ids` varchar(500) DEFAULT NULL COMMENT '适用门店ID列表（逗号分隔，空表示全门店通用）';

-- 2. 扩展后台用户表：绑定店员/店长所属门店实现严格数据隔离
ALTER TABLE `sys_user`
    ADD COLUMN `store_id` bigint DEFAULT NULL COMMENT '所属门店ID（店员/店长必填，总部管理员为空）';

-- 3. 连锁门店表
CREATE TABLE IF NOT EXISTS `shop_store` (
    `id` bigint NOT NULL AUTO_INCREMENT COMMENT '门店ID',
    `store_code` varchar(32) NOT NULL COMMENT '门店编码',
    `name` varchar(100) NOT NULL COMMENT '门店名称',
    `city` varchar(50) DEFAULT '' COMMENT '所在城市',
    `address` varchar(255) NOT NULL COMMENT '门店详细地址',
    `phone` varchar(32) DEFAULT '' COMMENT '联系电话',
    `longitude` decimal(10, 6) NOT NULL COMMENT '经度（用于 Redis GEO）',
    `latitude` decimal(10, 6) NOT NULL COMMENT '纬度（用于 Redis GEO）',
    `business_hours` varchar(64) DEFAULT '11:00-22:00' COMMENT '营业时间说明',
    `status` tinyint NOT NULL DEFAULT 1 COMMENT '状态：1-营业中 0-停用',
    `del_flag` tinyint(1) NOT NULL DEFAULT 0 COMMENT '逻辑删除：0-正常 1-删除',
    `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_store_code` (`store_code`),
    KEY `idx_store_status` (`status`, `del_flag`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='连锁门店基础档案表';

-- 4. 门店日常时段模板表（用于一键放号/每日定时放号）
CREATE TABLE IF NOT EXISTS `shop_store_slot_template` (
    `id` bigint NOT NULL AUTO_INCREMENT COMMENT '模板ID',
    `store_id` bigint NOT NULL COMMENT '门店ID',
    `slot_code` varchar(32) NOT NULL COMMENT '时段编码，如 LUNCH_1130 / DINNER_1900',
    `slot_name` varchar(64) NOT NULL COMMENT '时段名称，如 午市11:30 / 晚市黄金档19:00',
    `start_time` time NOT NULL COMMENT '时段开始时间',
    `end_time` time NOT NULL COMMENT '时段结束时间',
    `day_type` tinyint NOT NULL DEFAULT 0 COMMENT '日期类型：0-全周通用 1-工作日 2-周末节假日',
    `default_capacity` int NOT NULL DEFAULT 20 COMMENT '默认开放接待名额（桌数/份数）',
    `status` tinyint NOT NULL DEFAULT 1 COMMENT '状态：1-启用 0-停用',
    `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_store_slot_day` (`store_id`, `slot_code`, `day_type`),
    KEY `idx_template_store` (`store_id`, `status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='门店分时排班模板表';

-- 5. 门店分日分时容量池表（核心并发扣减表）
CREATE TABLE IF NOT EXISTS `shop_store_slot` (
    `id` bigint NOT NULL AUTO_INCREMENT COMMENT '时段容量ID',
    `store_id` bigint NOT NULL COMMENT '门店ID',
    `slot_date` date NOT NULL COMMENT '可预约日期',
    `slot_code` varchar(32) NOT NULL COMMENT '时段编码',
    `slot_name` varchar(64) NOT NULL COMMENT '时段展示名',
    `start_time` time NOT NULL COMMENT '开始时间',
    `end_time` time NOT NULL COMMENT '结束时间',
    `total_capacity` int NOT NULL DEFAULT 0 COMMENT '总接待名额',
    `booked_count` int NOT NULL DEFAULT 0 COMMENT '已预约占用名额',
    `status` tinyint NOT NULL DEFAULT 1 COMMENT '状态：1-开放预约 0-已关停',
    `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_store_date_time` (`store_id`, `slot_date`, `start_time`),
    KEY `idx_store_date_status` (`store_id`, `slot_date`, `status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='门店分日分时接待容量池表';

-- 6. 顾客套餐权益券表（支付成功后由本地消息异步幂等发放）
CREATE TABLE IF NOT EXISTS `shop_package_entitlement` (
    `id` bigint NOT NULL AUTO_INCREMENT COMMENT '权益ID',
    `entitlement_no` varchar(64) NOT NULL COMMENT '唯一权益券编号',
    `order_id` bigint NOT NULL COMMENT '来源订单ID',
    `order_sn` varchar(64) NOT NULL COMMENT '来源订单号',
    `order_goods_id` bigint NOT NULL COMMENT '来源订单商品明细ID',
    `item_seq` int NOT NULL DEFAULT 1 COMMENT '同明细购买多份时的序号（从1开始）',
    `user_id` bigint NOT NULL COMMENT '归属用户ID',
    `goods_id` bigint NOT NULL COMMENT '套餐商品ID',
    `goods_name` varchar(128) NOT NULL COMMENT '套餐商品名称快照',
    `applicable_store_ids` varchar(500) DEFAULT NULL COMMENT '适用门店ID快照（空表示全门店通用）',
    `cancel_deadline_minutes` int NOT NULL DEFAULT 120 COMMENT '允许取消截止分钟数快照',
    `no_show_grace_minutes` int NOT NULL DEFAULT 30 COMMENT '爽约宽限分钟数快照',
    `status` varchar(20) NOT NULL DEFAULT 'UNUSED' COMMENT '状态：UNUSED/WAITLISTED/RESERVED/VERIFIED/REFUNDING/REFUNDED/EXPIRED',
    `expire_time` datetime NOT NULL COMMENT '权益到期时间',
    `version` int NOT NULL DEFAULT 0 COMMENT '乐观锁版本号',
    `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_entitlement_no` (`entitlement_no`),
    UNIQUE KEY `uk_order_goods_seq` (`order_goods_id`, `item_seq`),
    KEY `idx_user_status` (`user_id`, `status`),
    KEY `idx_order_id` (`order_id`),
    KEY `idx_expire_status` (`status`, `expire_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='顾客到店套餐权益券表';

-- 7. 门店分时预约单表
CREATE TABLE IF NOT EXISTS `shop_reservation` (
    `id` bigint NOT NULL AUTO_INCREMENT COMMENT '预约单ID',
    `reservation_no` varchar(64) NOT NULL COMMENT '预约单号',
    `entitlement_id` bigint NOT NULL COMMENT '关联套餐权益ID',
    `user_id` bigint NOT NULL COMMENT '预约顾客ID',
    `store_id` bigint NOT NULL COMMENT '预约门店ID',
    `slot_id` bigint NOT NULL COMMENT '预约时段容量ID',
    `slot_date` date NOT NULL COMMENT '预约日期快照',
    `slot_start_time` time NOT NULL COMMENT '预约开始时间快照',
    `slot_end_time` time NOT NULL COMMENT '预约结束时间快照',
    `verify_code` varchar(32) NOT NULL COMMENT '唯一到店核销码',
    `status` varchar(20) NOT NULL DEFAULT 'RESERVED' COMMENT '状态：RESERVED/CANCELED/VERIFIED/NO_SHOW',
    `source_type` varchar(24) NOT NULL DEFAULT 'DIRECT' COMMENT '预约来源：DIRECT-主动预约 WAITLIST_PROMOTE-候补转正',
    `cancel_reason` varchar(255) DEFAULT NULL COMMENT '取消原因',
    `cancel_time` datetime DEFAULT NULL COMMENT '取消时间',
    `verify_time` datetime DEFAULT NULL COMMENT '核销时间',
    `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_reservation_no` (`reservation_no`),
    UNIQUE KEY `uk_verify_code` (`verify_code`),
    KEY `idx_entitlement_status` (`entitlement_id`, `status`),
    KEY `idx_store_date_status` (`store_id`, `slot_date`, `status`),
    KEY `idx_slot_status` (`slot_id`, `status`),
    KEY `idx_user_create` (`user_id`, `create_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='顾客门店分时预约单表';

-- 8. 约满候补排队记录表（与 Redis ZSet 协同实现顺延转正）
CREATE TABLE IF NOT EXISTS `shop_waitlist_record` (
    `id` bigint NOT NULL AUTO_INCREMENT COMMENT '候补ID',
    `waitlist_no` varchar(64) NOT NULL COMMENT '候补单号',
    `entitlement_id` bigint NOT NULL COMMENT '关联套餐权益ID',
    `user_id` bigint NOT NULL COMMENT '排队顾客ID',
    `store_id` bigint NOT NULL COMMENT '目标门店ID',
    `slot_id` bigint NOT NULL COMMENT '目标时段ID',
    `status` varchar(20) NOT NULL DEFAULT 'WAITING' COMMENT '状态：WAITING/PROMOTED/CANCELED/EXPIRED',
    `join_time_millis` bigint NOT NULL COMMENT '加入候补毫秒时间戳（与 Redis ZSet score 一致）',
    `promoted_reservation_id` bigint DEFAULT NULL COMMENT '转正后生成的预约单ID',
    `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_waitlist_no` (`waitlist_no`),
    KEY `idx_slot_status_join` (`slot_id`, `status`, `join_time_millis`),
    KEY `idx_entitlement_wait` (`entitlement_id`, `status`),
    KEY `idx_user_wait` (`user_id`, `status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='约满候补排队记录表';

-- 9. 一次性到店核销流水表（唯一键兜底并发防重核销）
CREATE TABLE IF NOT EXISTS `shop_verification_flow` (
    `id` bigint NOT NULL AUTO_INCREMENT COMMENT '流水ID',
    `verify_flow_key` varchar(80) NOT NULL COMMENT '幂等流水键（VERIFY:{reservationId}）',
    `reservation_id` bigint NOT NULL COMMENT '预约单ID',
    `entitlement_id` bigint NOT NULL COMMENT '权益券ID',
    `order_id` bigint NOT NULL COMMENT '来源订单ID',
    `store_id` bigint NOT NULL COMMENT '核销门店ID',
    `clerk_user_id` bigint NOT NULL COMMENT '操作核销的店员用户ID',
    `verify_code` varchar(32) NOT NULL COMMENT '核销码快照',
    `verify_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '核销时间',
    `remark` varchar(255) DEFAULT NULL COMMENT '备注',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_verify_flow_key` (`verify_flow_key`),
    KEY `idx_store_verify_time` (`store_id`, `verify_time`),
    KEY `idx_clerk_verify_time` (`clerk_user_id`, `verify_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='门店一次性核销幂等流水表';

-- 10. 名额与缓存对账异常日志表
CREATE TABLE IF NOT EXISTS `shop_slot_reconcile_log` (
    `id` bigint NOT NULL AUTO_INCREMENT COMMENT '对账日志ID',
    `store_id` bigint NOT NULL COMMENT '门店ID',
    `slot_id` bigint NOT NULL COMMENT '时段容量ID',
    `slot_date` date NOT NULL COMMENT '时段日期',
    `diff_type` varchar(32) NOT NULL COMMENT '差异类型：DB_BOOKED_MISMATCH / REDIS_REMAIN_DRIFT',
    `expected_value` int NOT NULL COMMENT '期望值',
    `actual_value` int NOT NULL COMMENT '实际值',
    `repaired` tinyint(1) NOT NULL DEFAULT 0 COMMENT '是否已自动修复：0-否 1-是',
    `detail` varchar(255) DEFAULT NULL COMMENT '差异详情说明',
    `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    KEY `idx_reconcile_slot_time` (`slot_id`, `create_time`),
    KEY `idx_reconcile_type` (`diff_type`, `repaired`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='门店分时名额与缓存对账异常日志表';

-- 11. 初始化示范连锁门店与标准排班模板数据（便于本地启动即演示）
INSERT IGNORE INTO `shop_store` (`id`, `store_code`, `name`, `city`, `address`, `phone`, `longitude`, `latitude`, `business_hours`, `status`)
VALUES
    (1, 'SF-HZ-001', '刻约炙烤·万象城旗舰店', '杭州', '上城区富春路701号万象城L4', '0571-88001001', 120.214500, 30.251200, '11:00-22:00', 1),
    (2, 'SF-HZ-002', '刻约炙烤·湖滨银泰店', '杭州', '上城区延安路258号湖滨银泰in77', '0571-88001002', 120.163100, 30.254600, '11:00-22:30', 1),
    (3, 'SF-HZ-003', '刻约炙烤·城西嘉里店', '杭州', '拱墅区延安路385号嘉里中心L3', '0571-88001003', 120.162800, 30.262400, '11:00-22:00', 1);

INSERT IGNORE INTO `shop_store_slot_template` (`store_id`, `slot_code`, `slot_name`, `start_time`, `end_time`, `day_type`, `default_capacity`, `status`)
VALUES
    (1, 'LUNCH_1130', '午市第一档 11:30-13:00', '11:30:00', '13:00:00', 0, 20, 1),
    (1, 'DINNER_1730', '晚市早场 17:30-19:00', '17:30:00', '19:00:00', 0, 20, 1),
    (1, 'DINNER_1900', '晚市黄金档 19:00-20:30', '19:00:00', '20:30:00', 0, 20, 1),
    (2, 'LUNCH_1130', '午市第一档 11:30-13:00', '11:30:00', '13:00:00', 0, 15, 1),
    (2, 'DINNER_1730', '晚市早场 17:30-19:00', '17:30:00', '19:00:00', 0, 15, 1),
    (2, 'DINNER_1900', '晚市黄金档 19:00-20:30', '19:00:00', '20:30:00', 0, 18, 1),
    (3, 'LUNCH_1130', '午市第一档 11:30-13:00', '11:30:00', '13:00:00', 0, 15, 1),
    (3, 'DINNER_1900', '晚市黄金档 19:00-20:30', '19:00:00', '20:30:00', 0, 15, 1);
