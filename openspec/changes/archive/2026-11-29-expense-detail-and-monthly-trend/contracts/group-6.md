### Contract
- **Spec**: `所有被选中的序列 MUST 在一次请求中全部返回 —— 前端切换某条线的显隐 MUST NOT 触发重新查询。` / `All MUST 表示「把各币种折算为 USD 后相加」，MUST NOT 被实现为对 currency 字段的等值过滤。All 时响应中回报的币种标识 SHALL 为 USD。` / `自由起止 MUST 返回起止之间的每一个月份，含两端，跨年处不断开、不重排。` / `月均 SHALL 以区间内的月份数为除数，而非固定 12。`（expense-analysis）
- **Runtime**: `cd backend && mvn test -Dtest=ExpenseAnalysisServiceTest+ExpenseAnalysisControllerTest` → expected: 多序列、All 折算、跨年连续、起止颠倒 400、空区间返回全零序列五类用例全绿，且既有两个用例不回归
- **Code**: D5 月总支出为 `expense_records` 裸合计，**不含**资产负债调整 —— 调整额是年度概念，按月摊出的值没有明细支撑也无法钻取；D6 折算每条记录调一次 `ExchangeRateService.getExchangeRate(currency, date)`，禁止 `ExchangeRateRepository`；`expense_type` 取自小类定义不逐笔覆盖，否则「日常支出」这条线的口径无法定义
- **Threshold**: 80
