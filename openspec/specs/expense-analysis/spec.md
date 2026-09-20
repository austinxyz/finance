## Purpose

在 `expense-tracking` 记录之上做统计：年度大类/小类汇总、月度趋势、
预算执行对比、年度总结与跨年趋势。所有金额按目标币种折算后呈现。

> **逆向说明**：本 spec 由既有实现逆向而成（`ExpenseAnalysisController`、
> `ExpenseAnalysisService`），描述的是当前真实行为。
> 其中**汇率处理**有三处与 `CLAUDE.md` 的多币种规则不符，
> 逐条列在文末 —— 它们是待处置项，不是需求。

## Requirements

### Requirement: 年度分类汇总

系统 SHALL 提供按年度的大类汇总（`GET /annual/major-categories`）与
小类汇总（`GET /annual/minor-categories`），金额按请求指定的币种折算。

#### Scenario: 查询年度大类汇总

- **WHEN** 用户请求某年度的大类汇总
- **THEN** 返回各大类的合计金额，已折算为目标币种

#### Scenario: 空年度

- **WHEN** 查询一个没有任何开支记录的年度
- **THEN** 返回空结果，不报错

### Requirement: 月度趋势覆盖全部 12 个月

`GET /annual/monthly-trend` SHALL 返回该年度 1–12 月的序列，
**无记录的月份也要出现在结果中**（金额为零），而不是被略过。

缺月被略过会让前端图表的横轴断裂，也看不出「那个月真的没花钱」
与「那个月的数据没录」的区别。

#### Scenario: 年中才开始记账

- **WHEN** 某年度只有 7–12 月有记录
- **THEN** 返回 12 个月的序列，1–6 月金额为零

### Requirement: 预算执行对比

`GET /budget-execution` SHALL 把 `expense_budgets` 里设定的年度预算
与实际开支逐小类对比，给出执行率。

#### Scenario: 未设预算的小类

- **WHEN** 某小类有开支但没有设定预算
- **THEN** 该小类仍出现在结果中，预算侧为零

### Requirement: 年度总结可增量重算

系统 SHALL 提供年度总结的读取（`GET /annual/summary`）与
**显式重算**（`POST /annual/summary/calculate`）。

总结是**物化**的（`annual_expense_summary` 表），不是每次查询实时算 ——
因此底层记录变更后，总结不会自动跟进，需要显式触发重算。

#### Scenario: 记录变更后读取总结

- **WHEN** 开支记录被修改，但未触发重算
- **THEN** `GET /annual/summary` 返回的仍是上次重算的结果

### Requirement: 年度总结含资产负债调整项

年度总结 SHALL 在基础开支之外携带调整项：

| 字段 | 含义 |
|---|---|
| `baseExpenseAmount` | 基础开支 |
| `specialExpenseAmount` | 特殊开支 |
| `assetAdjustment` | 资产调整 |
| `liabilityAdjustment` | 负债调整 |
| `actualExpenseAmount` | 实际开支 |

所有五项 SHALL 按同一转换率一并折算，不得只折算其中一部分。

#### Scenario: 以非 USD 币种查看年度总结

- **WHEN** 用户以 CNY 查看年度总结
- **THEN** 五个金额字段全部按同一转换率折算

### Requirement: 跨年趋势与分类趋势

系统 SHALL 提供年度总额的跨年趋势（`GET /annual/trend`）、
分类的跨年趋势（`GET /annual/category-trend`）
与年度汇总表（`GET /annual/summary-table`）。

#### Scenario: 跨年分类趋势

- **WHEN** 用户查询某小类近几年的变化
- **THEN** 返回该小类逐年的金额序列

---

## 汇率处理：三处与项目规则不符

`CLAUDE.md` 的多币种规则要求：**逐记录**用
`ExchangeRateService.getExchangeRate(currency, date)` 折算，
**不得**直接使用 `ExchangeRateRepository`。本能力三处违反。

### 1. 汇率缺失时静默按 1.0 处理 —— 最危险的一处

```java
BigDecimal rate = rateMap.get(currency);
if (rate == null) {
    // If rate not found, use 1.0 (no conversion)
    rate = BigDecimal.ONE;
}
```

某币种在该年度找不到汇率时，`convertToUSD` 把它**当作 USD 原样返回**。
一笔 1000 CNY 的开支会被计成 1000 USD —— 虚高约 7 倍，
且**没有任何报错、日志或标记**，结果看上去完全正常。

这是本项目里最典型的「数字错了但看不出来」的失真。

**处置建议**：缺汇率时抛异常或在响应中显式标记该币种未折算，
让调用方知道这个数不可信。当前的静默兜底比报错更糟。

### 2. 直接使用 `ExchangeRateRepository`

`loadExchangeRates` 注入并调用 `exchangeRateRepository`，
而非 `ExchangeRateService` —— 绕过后者的缓存，
正是 `CLAUDE.md` 明令禁止的写法。

### 3. 按**年末**单一汇率折算全年，而非逐记录按其期间折算

`loadExchangeRates(year)` 取每个币种在该年 12-31 之前最近的一条汇率，
全年所有月份共用这一个值。

`CLAUDE.md` 要求的是逐记录按该记录自身的日期取汇率
（开支记录的日期由 `expensePeriod` 解析得到，`YearMonth.atEndOfMonth()`）。

年内汇率波动较大时，两种算法的结果会明显不同。
当前做法在「年度汇总」语境下有其合理性（全年用同一口径便于跨类比较），
但它是一个**未被记录的设计选择**，还是**实现偏差**，需要确认。

---

## 与 expense-tracking 的分工

- 记录层（`expense-tracking`）：只存原币种，不折算
- 分析层（本能力）：折算发生在这里

例外是 `income-tracking` —— 收入在**写入时**就把 `amount_usd` 固化了，
与开支的处理方式不同。做跨收支的分析时要留意这个不对称。
