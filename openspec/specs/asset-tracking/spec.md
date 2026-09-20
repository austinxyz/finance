## Purpose

记录家庭各成员的资产账户及其估值历史。账户分 8 种类型、支持多币种；
估值记录以「账户 × 日期」为粒度，通过在新日期新增记录来表达价值变化。

`liability-tracking` 与本能力结构同构，差异见该 spec。

> **逆向说明**：本 spec 由既有实现逆向而成（`AssetController`、`AssetService`），
> 不是先写规范再实现的。它描述的是**当前真实行为**。
> 其中一条与 `CLAUDE.md` 的措辞存在出入，已在文末说明。

## Requirements

### Requirement: 账户归属用户，不归属家庭

`AssetAccount` SHALL 通过 `user_id` 关联到用户，**不持有 `family_id`**。
家庭维度的归集靠「用户属于哪个家庭」间接得到。

因此账户级的权限校验 MUST 使用
`AuthHelper.requireAccountAccess(authHeader, account.getUserId())`，
而非按 `familyId` 校验 —— 后者在这里无字段可用。

#### Scenario: 访问他人账户被拒

- **WHEN** 用户访问不属于自己、也不在同一家庭的资产账户
- **THEN** 系统拒绝

#### Scenario: 按家庭列出账户

- **WHEN** 请求 `GET /accounts?familyId=`
- **THEN** 通过 `getAuthorizedFamilyId` 解析家庭后返回该家庭成员的账户
- **AND** 管理员可指定其他家庭

### Requirement: 估值记录按「账户 × 日期」唯一

`asset_records` SHALL 以 `(account_id, record_date)` 为唯一键。
同一账户同一日期 MUST NOT 存在两条记录。

价值变化通过**在新日期新增记录**表达，而不是修改旧日期记录的金额 ——
旧记录是那一天的事实，改它等于篡改历史。

#### Scenario: 同日期重复创建被拒

- **WHEN** 为某账户创建记录，而该账户在该日期已有记录
- **THEN** 系统拒绝，提示 `Record already exists for this date`

#### Scenario: 更正录错的记录

- **WHEN** 某日期的记录金额录错，用户通过 `PUT /records/{id}` 更正
- **THEN** 该记录被更新
- **AND** 这是**更正**，不是表达价值变化；表达变化应新建其他日期的记录

### Requirement: 批量录入支持覆盖开关

`POST /records/batch` SHALL 接受一个 `recordDate` 与一组账户值，
并通过 `overwriteExisting` 决定遇到已存在记录时的行为：

- `true` → 更新该记录
- `false` → **跳过**该账户，继续处理其余账户

跳过是静默的，调用方需自行比对返回的记录数与提交数。

#### Scenario: 不覆盖时跳过已有记录

- **WHEN** 批量提交 5 个账户，其中 2 个在该日期已有记录，`overwriteExisting = false`
- **THEN** 3 个被创建，2 个被跳过
- **AND** 返回的记录列表只含被写入的那些

### Requirement: 批量录入前可预检冲突

`POST /records/batch/check` SHALL 返回给定日期下**已存在记录**的账户 id 列表，
供前端在提交前提示用户。

#### Scenario: 预检返回冲突账户

- **WHEN** 查询某日期下一组账户的冲突情况
- **THEN** 返回其中已有记录的账户 id

### Requirement: 按日期回溯账户价值

系统 SHALL 支持查询某账户在指定日期的价值
（`GET /accounts/{id}/value-at-date`）与批量版本
（`POST /records/values-at-date/batch`）。

返回值 SHALL 携带实际取用的 `recordDate` —— 若目标日期无记录，
取用的是此前最近的一条，调用方需要知道数据实际有多旧。

#### Scenario: 目标日期无记录

- **WHEN** 查询某账户在一个没有记录的日期的价值
- **THEN** 返回此前最近一条记录的值，并附带该记录的实际日期

### Requirement: 受保护家庭禁止删除

删除资产账户或资产记录前 SHALL 调用
`DataProtectionService.validateDeleteOperation`。
家庭 `is_protected = true` 时删除 MUST 被拒绝。

与负债、收入、支出共用同一道防线。

#### Scenario: 受保护家庭尝试删除账户

- **WHEN** 删除 `is_protected = true` 的家庭成员的资产账户
- **THEN** 系统拒绝

### Requirement: 多币种按原币种存储

资产记录 SHALL 同时存储原币种金额与币种代码。
任何跨账户的求和 MUST 先逐条折算为 USD 再相加，
折算 MUST 通过 `ExchangeRateService.getExchangeRate(currency, date)`，
MUST NOT 直接使用 `ExchangeRateRepository`（绕过缓存）。

折算发生在分析层（见 `asset-analysis`），记录层不做折算。

#### Scenario: 混合币种的账户总额

- **WHEN** 某家庭同时持有 USD 与 CNY 账户
- **THEN** 总额按各自记录日期的汇率逐条折算为 USD 后求和

---

## 与 CLAUDE.md 措辞的出入

`CLAUDE.md` 写的是「asset_records 是 append-only，**永不更新**，
始终新建记录」。

实现里 `PUT /records/{id}` 是存在且可用的，`batchUpdateRecords` 也支持
`overwriteExisting = true`。

两者并不矛盾，但措辞容易误导：

- **表达价值变化** → 必须新建记录（新日期），这是 CLAUDE.md 想说的
- **更正录错的数字** → 更新那条记录是正确做法，新建一条反而会留下错误数据

建议把 CLAUDE.md 那句改成「永远用新日期的新记录表达变化；更新仅用于更正录入错误」，
以免下次有人按字面理解，把更正也做成新增。
