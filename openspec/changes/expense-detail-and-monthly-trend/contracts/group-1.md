### Contract
- **Spec**: `数据库唯一约束 MUST 包含 currency，并以迁移 SQL 执行，MUST NOT 依赖 ddl-auto=update。` / `明细行的 amount SHALL 允许为负，用于表示退款与返现。明细 DTO MUST NOT 套用现有开支 DTO 的 @DecimalMin("0.01") 校验。`（expense-tracking、expense-detail）
- **Runtime**: `cd backend && mvn test -Dtest=ExpenseDetailRecordTest` → expected: 实体测试全绿，负金额与 BigDecimal 精度用例通过，无 Spring context 启动错误
- **Code**: D1 明细独立建表，不与 `expense_records` 合表；D2 唯一索引建在 `(family_id, source_hash, occurrence)`；索引集合在建表时定好（`(family_id, expense_period)`、`(family_id, minor_category_id)`、`(family_id, expense_period, manually_edited)`）—— 这是迁移形状决定，不是事后调优；迁移脚本先检测冲突行再加约束，不自动合并
- **Threshold**: 80
