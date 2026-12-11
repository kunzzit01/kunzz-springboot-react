-- =============================================================================
-- 进出货删除 PIN（2026-12-11 新增功能，任务 2026-12-11-delete-pin）
--
-- 什么时候需要跑：升级到含 StockDeletePinService 的后端版本后，在目标库执行一次本文件。
--   不执行：人事管理页面设置 PIN 会报错，进出货一律删不了（提示「尚未设置删除 PIN」）。
--
-- 幂等：CREATE TABLE IF NOT EXISTS，重复执行无副作用。
--
-- 设计说明：
--   * system_settings：通用键值表。删除 PIN 存在 setting_key = 'stock_delete_pin'，
--     setting_value 只存 BCrypt 摘要，明文不落库。
--   * stock_delete_pin_fails：每个账号连续输错 PIN 的次数。输对清零；满 3 次后端自动取消
--     该账号库存权限里的「删除人」（views 里的 delete），并把次数清零，等人事部重新勾回。
--   * 时间列用 epoch 毫秒（BIGINT），避开 JVM 与数据库时区不一致的问题（同 user_devices）。
-- =============================================================================

USE u690174784_kunzz;

CREATE TABLE IF NOT EXISTS `system_settings` (
  `setting_key`   varchar(64)  NOT NULL,
  `setting_value` varchar(255) DEFAULT NULL,
  `updated_by`    varchar(100) DEFAULT NULL COMMENT '最后修改人显示名',
  `updated_at_ms` bigint(20)   DEFAULT NULL COMMENT '最后修改时间（epoch 毫秒）',
  PRIMARY KEY (`setting_key`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='系统级设置（键值）';

CREATE TABLE IF NOT EXISTS `stock_delete_pin_fails` (
  `user_id`         int(11)    NOT NULL COMMENT 'users.id',
  `fail_count`      int(11)    NOT NULL DEFAULT 0,
  `last_fail_at_ms` bigint(20) DEFAULT NULL,
  PRIMARY KEY (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='进出货删除 PIN 连续输错次数';
