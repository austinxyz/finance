### Contract
- **Spec**: `某期间一旦有明细，该期间 expense_records 的金额 SHALL 等于该期间明细按 (minor_category_id, currency) 的聚合结果。聚合重算 MUST 在所有改动明细的路径上触发…SHALL 与改动在同一事务内完成。` / `系统 SHALL 能对任一 expense_period 回答它处于哪种状态：从未导入、有明细、曾导入但当前零笔。仅凭明细笔数 MUST NOT 作为判据。` / `手工笔 MUST NOT 具有来源哈希，MUST NOT 参与导入去重，且在任何导入操作（含强制重建）后 MUST 仍然存在。`（expense-detail）
- **Runtime**: `cd backend && mvn test -Dtest=ExpenseDetailServiceTest` → expected: 重算、三态、手工笔保留、混合币种、空数据五类用例全绿
- **Code**: D3 同步同事务按期间粒度重算，批量导入在整批写完后重算一次而非每笔一次（327 笔逐笔触发会是 327 次分组求和）；D6 折算逐笔调 `ExchangeRateService.getExchangeRate(currency, txnDate)`，每条一次（该服务有内部缓存），**禁止**注入 `ExchangeRateRepository`；构造器注入，不出现静态调用与业务逻辑内 `new`
- **Threshold**: 80
