## Purpose

按「期间 × 分类」记录家庭月度开支。分类是两级的（大类 / 小类），
金额按原币种存储，同一小类的不同币种是彼此独立的记录行。
本能力管分类树与开支记录本身；统计分析见 `expense-analysis`，
从银行账单导入见 `expense-import`。

> **逆向说明**：本 spec 由既有实现逆向而成（`ExpenseController`、
> `ExpenseBudgetController`、`ExpenseService`），不是先写规范再实现的。
> 它描述的是**当前真实行为**，未必是当初的设计意图 ——
> 修改任何一条之前，先确认它是有意为之还是历史遗留。
> 已知的实现与规范的偏离记在文末。

## Requirements

### Requirement: 两级分类树

系统 SHALL 以大类（`expense_categories_major`）与小类
（`expense_categories_minor`）两级组织开支分类。小类归属唯一大类。
小类 SHALL 携带 `expense_type`（`FIXED_DAILY` 固定日常 / `LARGE_IRREGULAR` 大额不定期），
该属性属于分类本身，而非某条记录。

分类是**系统级**的，不按家庭隔离 —— 所有家庭共用同一棵分类树。

#### Scenario: 读取分类树

- **WHEN** 任意已登录用户请求 `GET /api/expenses/categories`
- **THEN** 返回全部大类，每个大类内嵌其小类
- **AND** 每个小类携带 `isActive` 与 `expenseType`

#### Scenario: 同一大类下小类不得重名

- **WHEN** 管理员在某大类下创建或改名小类，而该名称已被同大类下的其他小类占用
- **THEN** 系统拒绝并提示「该大类下已存在同名子分类」

### Requirement: 分类变更限管理员

创建、修改、停用小类 SHALL 要求管理员身份（`AuthHelper.requireAdmin`）。
读取分类树 MUST NOT 要求管理员 —— 普通用户记账时需要它。

#### Scenario: 普通用户尝试改分类

- **WHEN** 非管理员调用小类的创建 / 修改 / 删除接口
- **THEN** 系统拒绝

### Requirement: 停用而非删除有记录的小类

删除小类时，系统 SHALL 先检查是否存在引用它的开支记录：

- **有记录** → 置 `is_active = false`（软删除），记录保留
- **无记录** → 物理删除

此行为对调用方是透明的：同一个 `DELETE` 端点，结果不同。

#### Scenario: 删除已被使用的小类

- **WHEN** 管理员删除一个已有开支记录引用的小类
- **THEN** 该小类被停用而非删除
- **AND** 历史记录仍可查询，分类名不会变成悬空引用

#### Scenario: 删除未被使用的小类

- **WHEN** 管理员删除一个无任何记录引用的小类
- **THEN** 该小类被物理删除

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

### Requirement: 批量保存按币种做幂等 upsert

`POST /api/expenses/records/batch` SHALL 按
`(familyId, expensePeriod, minorCategoryId, currency)` 查重：
命中则更新 `amount` / `expenseType` / `description`，未命中则新建。

同一请求重复提交 MUST NOT 产生重复行。

请求体的 `familyId` 带 `@NotNull` 校验，但 controller 会用
`AuthHelper.getFamilyIdFromAuth` 覆盖它 —— 客户端**必须传**（否则 `@Valid`
在方法体之前就拒绝），但传什么值不影响结果。

#### Scenario: 批量提交既有既无的小类

- **WHEN** 批量请求含 3 个小类，其中 1 个在库中已存在
- **THEN** 已存在的被更新，另外 2 个被创建
- **AND** 该期间每个（小类，币种）组合仍只有一行

#### Scenario: 缺少 familyId

- **WHEN** 请求体不含 `familyId`
- **THEN** 返回 400，校验在 controller 方法体执行前拒绝
- **AND** 覆盖逻辑没有机会运行

### Requirement: 家庭数据隔离

开支记录的访问 SHALL 限定在调用者所属家庭：

| 操作 | 权限来源 |
|---|---|
| 创建 / 批量保存 | `getFamilyIdFromAuth` —— 强制写入调用者的家庭 |
| 更新 / 删除 | `requireFamilyAccess`，校验目标记录的 `familyId` |
| 按期间 / 期间范围查询 | `getAuthorizedFamilyId`，**管理员可指定其他家庭** |

查询接口与写入接口的权限模型不同：查询允许管理员切换家庭，写入不允许。

#### Scenario: 跨家庭修改被拒

- **WHEN** 用户尝试更新或删除不属于其家庭的开支记录
- **THEN** 系统拒绝

#### Scenario: 管理员查询其他家庭

- **WHEN** 管理员查询时显式指定 `familyId`
- **THEN** 返回该家庭的记录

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

### Requirement: 按期间与期间范围查询

系统 SHALL 提供按单期间（`GET /records?period=YYYY-MM`）与
期间范围（`GET /records/range`）查询开支记录的能力。

#### Scenario: 查询空期间

- **WHEN** 查询一个没有任何记录的期间
- **THEN** 返回空列表，不报错

### Requirement: 年度预算按小类设定

系统 SHALL 支持按（家庭，年份，小类）设定预算金额
（`expense_budgets`，`ExpenseBudgetController`）。
预算的读取、批量设置、删除各自独立于开支记录。

#### Scenario: 批量设置预算

- **WHEN** 用户通过 `POST /api/expense-budgets/batch` 提交多个小类的预算
- **THEN** 这些预算被保存，可供预算执行分析使用

---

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

## 已知的实现偏离

以下是逆向过程中发现的、与项目规范或自身注释不一致之处。
**这些不是需求，是待处置项** —— 列在此处以免下次逆向重复发现。

### 死代码：`ExpenseService.calculateBaseAmount`

一个私有的币种换算方法，**零调用点**，且 `ExpenseRecord` 没有
`baseAmount` 字段可以承接它的返回值。

其中两处违反 `CLAUDE.md` 的多币种规则：

1. USD → CNY 使用**硬编码 7.0**（注释自称「固定汇率」），
   而非查询 `exchange_rates`
2. 直接注入 `ExchangeRateRepository`，而非 `ExchangeRateService` ——
   绕过缓存，正是 CLAUDE.md 明令禁止的写法

**处置建议**：删除。若确有「以 CNY 为基准币种展示」的需求，
应重新实现并遵循 `ExchangeRateService.getExchangeRate(currency, date)` 逐记录换算。

### 该能力不做币种换算

除上述死代码外，本能力**不做任何币种换算** —— 记录按原币种存储与返回。
换算发生在分析层（`expense-analysis`）。逆向时容易误以为记录层会换算。
