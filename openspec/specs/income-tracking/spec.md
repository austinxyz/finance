## Purpose

按「期间 × 分类」记录家庭月度收入。结构与 `expense-tracking` 对称，
但有两处关键差异：收入记录**预先存储 USD 折算值**（`amount_usd`），
且**投资收益分类由系统计算，禁止手工增删改**。

> **逆向说明**：本 spec 由既有实现逆向而成（`IncomeController`、`IncomeService`），
> 不是先写规范再实现的。它描述的是**当前真实行为**，未必是当初的设计意图 ——
> 修改任何一条之前，先确认它是有意为之还是历史遗留。
> 已知的脆弱点记在文末。

## Requirements

### Requirement: 两级收入分类树

系统 SHALL 以大类（`income_categories_major`）与小类
（`income_categories_minor`）两级组织收入分类，小类归属唯一大类。

小类支持按家庭查询（`GET /categories/minor?familyId=`，需
`requireFamilyAccess`），与 `expense-tracking` 的系统级分类树不同。

#### Scenario: 按大类读取小类

- **WHEN** 用户请求某大类下的小类
- **THEN** 返回该大类下的小类列表

### Requirement: 停用而非删除有记录的小类

删除小类时，系统 SHALL 先检查是否存在引用它的收入记录：
有记录则置 `is_active = false`，无记录则物理删除。

与 `expense-tracking` 的同名规则一致。

#### Scenario: 删除已被使用的小类

- **WHEN** 删除一个已有收入记录引用的小类
- **THEN** 该小类被停用而非删除，历史记录仍可查询

### Requirement: 投资收益禁止手工维护

归属「投资收益」大类的收入记录 SHALL 由系统自动计算
（来源见 `investment-analysis`），MUST NOT 允许手工创建、更新、删除或批量保存。

四条写入路径（create / update / delete / batch）SHALL 各自独立执行此检查 ——
任何一条遗漏都会让手工数据混入自动计算的结果。

#### Scenario: 手工录入投资收益被拒

- **WHEN** 用户尝试为投资收益大类下的小类创建收入记录
- **THEN** 系统拒绝并提示「投资收益由系统自动计算，不能手动录入」

#### Scenario: 批量保存中夹带投资收益

- **WHEN** 批量请求中有任一条目归属投资收益大类
- **THEN** 系统拒绝该请求

### Requirement: 收入记录按「期间 × 分类」唯一

收入记录 SHALL 以 `income_period`（`YYYY-MM`）为时间粒度，不记录具体日期。
同一家庭、同一期间、同一分类 SHALL 只有一条记录，批量保存按此查重后 upsert。

同 `expense_records`，`income_records` **不是** append-only 时间序列，
而是每期间一行的快照。

#### Scenario: 批量重复提交

- **WHEN** 同一批量请求提交两次
- **THEN** 不产生重复行，第二次为更新

### Requirement: 写入时折算并存储 USD 金额

创建或更新收入记录时，系统 SHALL 通过
`ExchangeRateService.getExchangeRate(currency, date)` 取得汇率，
将 `amount` 折算为 `amount_usd` 一并存储。

这与 `expense-tracking` 不同 —— 开支记录只存原币种，折算发生在分析层。
收入的折算在**写入时固化**，意味着事后修改历史汇率不会改变已存的
`amount_usd`。

MUST 使用 `ExchangeRateService`（带缓存），MUST NOT 直接使用
`ExchangeRateRepository`。

#### Scenario: 非 USD 收入的折算

- **WHEN** 用户录入一条 CNY 收入
- **THEN** 系统按该期间汇率折算并存入 `amount_usd`
- **AND** 原币种金额与币种代码同时保留

### Requirement: 家庭数据隔离

收入记录的访问 SHALL 限定在调用者所属家庭：

| 操作 | 权限来源 |
|---|---|
| 创建 / 更新 / 删除 / 批量保存 | `getFamilyIdFromAuth` —— 强制为调用者的家庭 |
| 按期间查询 | `requireFamilyAccess` |
| 按期间范围查询 | `getAuthorizedFamilyId`，**管理员可指定其他家庭** |

注意单期间查询与范围查询的权限模型不同：前者不允许管理员切换家庭，后者允许。
这一不一致是实现现状，非有意设计（见文末）。

#### Scenario: 跨家庭访问被拒

- **WHEN** 用户尝试访问不属于其家庭的收入记录
- **THEN** 系统拒绝

### Requirement: 受保护家庭禁止删除记录

删除收入记录前 SHALL 调用 `DataProtectionService.validateDeleteOperation`。
家庭 `is_protected = true` 时删除 MUST 被拒绝。

与资产、负债、支出共用同一道防线。

#### Scenario: 受保护家庭尝试删除

- **WHEN** 删除 `is_protected = true` 的家庭下的收入记录
- **THEN** 系统拒绝，记录保留

---

## 已知的脆弱点

以下是逆向过程中发现的、值得留意但尚未处置的实现细节。

### 投资收益靠大类**名字符串**判定

四处守卫都写成 `"Investment".equals(major.getName())` ——
用的是大类的英文名，不是 `code` 或 `id`。

把该大类改名（哪怕只是改成 `"Investments"`）会让四处守卫**同时静默失效**，
手工数据从此可以混进自动计算的收入里，且没有任何报错。

**处置建议**：改用大类 `code` 或常量 id 判定，并补一条测试锁住。

### 单期间查询与范围查询的权限模型不一致

`GET /records` 用 `requireFamilyAccess`（管理员不能切家庭），
`GET /records/range` 用 `getAuthorizedFamilyId`（管理员可以切）。

`expense-tracking` 的两个查询端点则都允许管理员切换。三者应当统一，
但需先确认哪个是期望行为。
