-- V19: 支出明细表 + 期间导入标记 + expense_records.derived
--
-- 这份 DDL 与 ExpenseDetailRecord / ExpensePeriodImportState / ExpenseRecord
-- 的 JPA 注解一一对应。ddl-auto=update 本应自动建出来，NAS 上没建成，手动执行。
-- 全部语句可重复执行（IF NOT EXISTS / 先查后改），跑两遍无副作用。

-- ---------------------------------------------------------------
-- 1. 明细表
-- ---------------------------------------------------------------
CREATE TABLE IF NOT EXISTS expense_detail_records (
    id                  BIGINT        NOT NULL AUTO_INCREMENT,
    family_id           BIGINT        NOT NULL,
    user_id             BIGINT        NOT NULL,
    txn_date            DATE          NOT NULL,
    expense_period      VARCHAR(7)    NOT NULL,
    major_category_id   BIGINT        NOT NULL,
    minor_category_id   BIGINT        NOT NULL,
    -- 允许为负：退款与返现就是负数
    amount              DECIMAL(15,2) NOT NULL,
    currency            VARCHAR(10)   NOT NULL,
    source              VARCHAR(50)       NULL,
    account             VARCHAR(50)       NULL,
    description         VARCHAR(500)      NULL,
    raw_type            VARCHAR(50)       NULL,
    -- 手工笔为 NULL，导入永远匹配不上，因此永远不会被重跑覆盖
    source_hash         VARCHAR(64)       NULL,
    occurrence          INT           NOT NULL DEFAULT 1,
    manually_edited     BIT(1)        NOT NULL DEFAULT b'0',
    created_at          DATETIME(6)   NOT NULL,
    updated_at          DATETIME(6)       NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_detail_source (family_id, source_hash, occurrence),
    KEY idx_detail_period (family_id, expense_period),
    KEY idx_detail_minor  (family_id, minor_category_id),
    KEY idx_detail_edited (family_id, expense_period, manually_edited)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- ---------------------------------------------------------------
-- 2. 期间导入标记
--    存在的唯一理由：区分「从未导入」与「导入过但被删空」。
--    两者明细笔数都是 0，前者聚合是手工值要保留，后者应归零。
-- ---------------------------------------------------------------
CREATE TABLE IF NOT EXISTS expense_period_import_states (
    id                 BIGINT      NOT NULL AUTO_INCREMENT,
    family_id          BIGINT      NOT NULL,
    expense_period     VARCHAR(7)  NOT NULL,
    first_imported_at  DATETIME(6) NOT NULL,
    last_imported_at   DATETIME(6)     NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_import_state_period (family_id, expense_period)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- ---------------------------------------------------------------
-- 3. expense_records.derived
--    现存 1544 行全部填 0 —— 它们是手工维护的值，不是派生行。
--    重算聚合时只归零 derived=1 的行；这一点是防止手工 CNY 行被
--    导入抹掉的唯一闸门，默认值必须是 0。
-- ---------------------------------------------------------------
SET @need_derived := (
    SELECT COUNT(*) = 0
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME   = 'expense_records'
      AND COLUMN_NAME  = 'derived'
);
SET @ddl := IF(@need_derived,
    'ALTER TABLE expense_records ADD COLUMN derived BIT(1) NOT NULL DEFAULT b''0''',
    'SELECT ''derived already present'' AS note');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
