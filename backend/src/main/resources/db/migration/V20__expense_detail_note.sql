-- V20: expense_detail_records.note
--
-- 用户备注。与 description（银行原文）分开存：description 是分类存疑时
-- 回去核 CSV 的唯一依据，写了就找不回来。导入的更新路径不碰 note。
--
-- 可重复执行。

SET @need_note := (
    SELECT COUNT(*) = 0
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME   = 'expense_detail_records'
      AND COLUMN_NAME  = 'note'
);
SET @ddl := IF(@need_note,
    'ALTER TABLE expense_detail_records ADD COLUMN note VARCHAR(500) NULL AFTER raw_type',
    'SELECT ''note already present'' AS note');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
