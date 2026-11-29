## MODIFIED Requirements

### Requirement: 开支记录按「期间 × 小类 × 币种」唯一

开支记录 SHALL 以 `expense_period`（`YYYY-MM`）为时间粒度，
不记录具体日期。同一家庭、同一期间、同一小类、同一币种 SHALL 只有一条记录。

数据库唯一约束 MUST 包含 `currency`，并以迁移 SQL 执行，
MUST NOT 依赖 `ddl-auto=update`。

`expense_records` **不是** append-only 时间序列 —— 它是「每期间每小类每币种一行」
的快照，靠更新维护。有明细的期间其 `amount` 由明细派生（见 `expense-detail`），
无明细的期间保留手工维护的值。`amount` SHALL 允许为负，以容纳净退款的小类。

#### Scenario: 重复创建被拒

- **WHEN** 通过 `POST /api/expenses/records` 创建一条记录，
  而该（期间，小类，币种）组合已存在
- **THEN** 系统拒绝并提示改用更新接口

#### Scenario: 同一小类的不同币种共存

- **WHEN** 某小类在 2026-12 已有一条 USD 记录
- **AND** 用户以 CNY 币种为同一小类同一期间录入
- **THEN** 两条记录并存，互不覆盖
- **AND** 数据库唯一约束不拒绝第二条

#### Scenario: 实体声明与库中实际索引不一致

- **WHEN** 比对 `ExpenseRecord` 的 `@UniqueConstraint` 与库中实际索引
- **THEN** 实体声明的三列 `uk_period_category` 在库中**并不存在**
- **AND** 库中实际生效的是四列的 `uk_family_period_category_currency`
- **AND** `ddl-auto=update` 只增不改，所以实体那行是一张从未兑现的声明
- **AND** 修正方向是把实体对齐到库中的名字与列，而不是去库里新建一个索引

#### Scenario: 净退款的小类

- **WHEN** 某小类当期明细净额为 `−50.00`
- **THEN** 该小类的聚合记录 `amount` 为 `−50.00`
- **AND** 写入不被金额下限校验拒绝

### Requirement: 受保护家庭禁止删除记录

删除开支记录前，系统 SHALL 调用
`DataProtectionService.validateDeleteOperation`。
当该家庭 `is_protected = true` 时，删除 MUST 被拒绝并抛出
`ProtectedDataException`。

此保护横跨资产、负债、收入、支出，是防止误删真实财务历史的统一防线。
**端点可用不等于策略允许** —— 依赖删除的功能必须同时确认两者。

保护策略 SHALL 按**数据类型**声明，而非一个全局布尔。
新增数据类型时 MUST 显式声明其删除策略，未声明者默认继承「受保护则禁删」。
明细类型与**由明细派生的聚合行** SHALL 被声明为允许删除 ——
它们可由 CSV 重新生成，不是手输的孤本。
用户手工维护的聚合行（无明细期间）与资产、负债、收入 MUST 保持禁删。

例外被使用时 SHALL 留痕：记录期间、笔数、操作者。

#### Scenario: 受保护家庭尝试删除

- **WHEN** 用户删除 `is_protected = true` 的家庭下、无明细期间的开支记录
- **THEN** 返回 500，消息为「受保护的家庭数据不允许执行操作: 删除支出记录」
- **AND** 记录未被删除

#### Scenario: 受保护家庭删除明细

- **WHEN** 用户删除 `is_protected = true` 的家庭下的一条支出明细
- **THEN** 删除成功
- **AND** 该期间聚合在同一事务内重算
- **AND** 系统留下含期间、笔数、操作者的记录

#### Scenario: 未声明策略的新类型

- **WHEN** 新增一种数据类型但未声明其删除策略
- **AND** 该家庭 `is_protected = true`
- **THEN** 删除被拒绝（继承默认的禁删）

## ADDED Requirements

### Requirement: 期间可查明细状态

系统 SHALL 为每个 `expense_period` 暴露其明细状态，供前端决定该期间的金额
是否可钻取、以及是否应提示「此为手工值」。

状态 MUST 能区分三种情况：从未导入、有明细、曾导入但当前零笔。
仅以明细笔数判断 MUST NOT 被接受。

#### Scenario: 查询历史期间状态

- **WHEN** 查询 2024-06 的期间状态
- **THEN** 返回「无明细」
- **AND** 前端据此隐藏钻取入口并标注金额为手工值

#### Scenario: 查询当前期间状态

- **WHEN** 查询已导入的 2026-12
- **THEN** 返回「有明细」及笔数
- **AND** 前端开放钻取入口

#### Scenario: 越权查询

- **WHEN** 用户查询不属于其家庭的期间状态
- **THEN** 拒绝访问，不泄露该家庭是否有明细
