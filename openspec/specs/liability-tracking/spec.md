## Purpose

记录家庭各成员的负债账户及其余额历史。结构与 `asset-tracking` 同构 ——
账户归属用户、记录按「账户 × 日期」唯一、同样受
`DataProtectionService` 保护。

差异在于负债记录额外拆分**还款构成**（本金 / 利息），
这是资产侧没有的维度。

> **逆向说明**：本 spec 由既有实现逆向而成（`LiabilityController`、
> `LiabilityService`），描述的是当前真实行为。
> 与 `asset-tracking` 重合的部分不再重复陈述，只写差异与负债特有的约束。

## Requirements

### Requirement: 沿用资产侧的账户与记录语义

以下约束与 `asset-tracking` 完全一致，此处 SHALL 同样成立：

- 账户通过 `user_id` 关联用户，**不持有 `family_id`**；
  权限校验用 `AuthHelper.requireAccountAccess(authHeader, account.getUserId())`
- `liability_records` 以 `(account_id, record_date)` 为唯一键，
  同日期重复创建被拒（`Record already exists for this date`）
- 余额变化通过新日期新增记录表达；`PUT /records/{id}` 仅用于更正录入错误
- 批量录入支持 `overwriteExisting` 开关，不覆盖时静默跳过
- `POST /records/batch/check` 预检某日期下已有记录的账户
- 删除账户或记录前 SHALL 调用
  `DataProtectionService.validateDeleteOperation`
- 金额按原币种存储，跨账户求和须逐条经
  `ExchangeRateService.getExchangeRate` 折算为 USD

#### Scenario: 同日期重复创建被拒

- **WHEN** 为某负债账户创建记录，而该账户在该日期已有记录
- **THEN** 系统拒绝

#### Scenario: 受保护家庭尝试删除

- **WHEN** 删除 `is_protected = true` 的家庭成员的负债记录
- **THEN** 系统拒绝

### Requirement: 记录携带还款构成

`LiabilityRecord` SHALL 以 `outstanding_balance` 记录该日期的未偿余额，
并可选携带当期还款的拆分：

| 字段 | 含义 |
|---|---|
| `payment_amount` | 当期还款总额 |
| `principal_payment` | 其中偿还本金的部分 |
| `interest_payment` | 其中支付利息的部分 |

这三个字段是**该次还款的属性**，不是余额的属性 ——
余额是时点值，还款是期间值，同一条记录上承载了两种语义。

系统 MUST NOT 自行推导三者的一致性（如校验
`principal + interest == payment`），当前实现不做此校验。

#### Scenario: 记录一次房贷还款

- **WHEN** 用户录入某日期的负债记录，填写余额与还款拆分
- **THEN** 四个金额字段一并保存
- **AND** 系统不校验本金与利息之和是否等于还款总额

#### Scenario: 只记余额不记还款

- **WHEN** 用户只填 `outstanding_balance`
- **THEN** 记录保存成功，还款字段为空

### Requirement: 按日期回溯余额

系统 SHALL 支持查询某负债账户在指定日期的余额
（`GET /accounts/{accountId}/value-at-date`）。

与资产侧不同，负债**没有** `values-at-date/batch` 批量版本 ——
需要批量回溯时只能逐个账户查询。

#### Scenario: 目标日期无记录

- **WHEN** 查询某账户在一个没有记录的日期的余额
- **THEN** 返回此前最近一条记录的值，并附带该记录的实际日期

---

## 与资产侧的能力缺口

资产有 `POST /records/values-at-date/batch`，负债没有对应端点。

这可能是有意的（负债账户数量少，逐个查够用），也可能只是没做。
若某个功能需要批量回溯负债余额，按现状会退化成 N 次请求 ——
届时应先确认是补端点还是接受。
