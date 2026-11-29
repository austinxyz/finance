---
Date: 2026-11-29
Change: expense-detail-and-monthly-trend
HAS_UI_SURFACE: yes
Requirements: docs/superpowers/specs/2026-11-29-expense-detail-and-monthly-trend-requirements.md
---

## Why

每笔交易只活在 `run.py` 的内存里：分类、聚合、写 `expense_records`，然后明细就丢了。
库里最细只到「某期间 × 某小类 × 某币种，一个数字」—— 看到 `食/饮食 $1,363.23`
既问不出「这里头都有啥」，也改不掉其中一笔。同时现有分析页全是**年**粒度，
没有一张能把月总支出、日常、大项、若干分类画在同一时间轴上的图。

## What Changes

- 新增支出明细层：逐笔入库（日期、金额、币种、原始摘要、来源、账号、小类、期间），
  支持手工增删改。
- **BREAKING**（对导入工具）：`run.py --post` 从「推送按小类聚合的月度金额」改为
  「推送逐笔明细」。聚合改由后端从明细重算。旧的聚合写入端点保留，供无明细的历史期间使用。
- **BREAKING**（schema）：`expense_records` 唯一键由
  `(family_id, expense_period, minor_category_id)` 改为**加入 `currency`**。
  实体约束与 `ExpenseService` 已有的 `...AndCurrency` 查询现在就是矛盾的，
  同期间同小类的 CNY/USD 并存会立刻踩爆。需迁移 SQL，不走 `ddl-auto=update`。
- `DataProtectionService` 增加**按数据类型**的删除策略维度（默认继承「受保护则禁删」），
  让明细与派生聚合行可删，其余类型行为不变。
- 新增月度趋势分析页：总支出 / 日常(`FIXED_DAILY`) / 不定期大项(`LARGE_IRREGULAR`)
  / 任选分类多条线，时间轴支持按年与自由起止月份。
- 新增明细查询页，并从分析页聚合格子钻取到明细。

## Capabilities

### New Capabilities

- `expense-detail` — 逐笔支出明细的存储、导入写入、手工增删改、查询与钻取；
  以及「明细为准、聚合派生」这条不变量本身。

### Modified Capabilities

- `expense-import` — 写入侧由聚合改为明细；新增「手工改动默认跳过」与「强制重建」。
  目录发现、规则引擎、三道闸门、`review-<period>.csv` 不变。
- `expense-analysis` — 新增多序列月度趋势查询；新增从聚合格子到明细的钻取。
- `expense-tracking` — `expense_records` 唯一键加 `currency`；
  有明细期间的金额变为派生值，期间需可查「有/无明细」状态。

## Impact

- `backend/.../model/` — 新明细实体；`ExpenseRecord` 唯一键变更（迁移 SQL）。
- `backend/.../service/expense/` — 明细服务、聚合重算、`ExpenseAnalysisService` 新增多序列查询。
- `backend/.../service/DataProtectionService.java` — 删除策略加类型维度，6 个调用点同步。
- `backend/.../controller/` — 明细 CRUD 与批量推送端点、月趋势端点。
- `tools/expense-import/` — `Txn` 加 `currency`；`apiclient` 改推明细；`aggregate_totals`
  不再是写库口径。
- `frontend/src/views/analysis/` — 两个新页面 + 路由 + Sidebar。
- 既有读侧（年度汇总、预算对比、`annual_expense_summary` 存储过程）**不改**。

## Non-goals

- 不做滚动窗口（「近 12/24 个月」一键）；自由起止已覆盖。
- 不做网页上传 CSV；解析器与规则引擎留在 Python（NAS 容器读不到 `finance-data`）。
- 不回灌历史明细；历史期间保留手工聚合值。
- 不改 `annual_expense_summary` 存储过程的算法。

## Out of Scope

- 历史期间明细回灌 — 后续一次性运维动作。
- 明细级预算、跨家庭对比、明细导出。
