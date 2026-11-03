# 每月记账流程

每月把六个账号的账单下到 `C:\Users\lorra\finance-data\<年-月>\`，跑一次分类，确认后写库。

工具在 `tools/expense-import/`。只读查询见 `/monthly-spend` skill。

---

## 一分钟版

```powershell
# 1. 建目录（目录名就是记账期间）
mkdir C:\Users\lorra\finance-data\2026-11

# 2. 下六份账单进去（见下方清单）

# 3. 先只分类，不写库 —— 不需要密码，不联网
cd C:\Users\lorra\projects\finance
python tools\expense-import\run.py 2026-11

# 4. 有未分类就补 rules.toml，回到第 3 步，直到零未分类

# 5. 确认数字对了再写库
$env:FINANCE_USERNAME = "AustinXu"
$env:FINANCE_PASSWORD = "你的密码"
python tools\expense-import\run.py 2026-11 --post

# 6. 国内那几笔 CNY 在网页上手工录（工具不覆盖，见第二节）

# 7. 去年度实际支出页点一次「刷新」
```

---

## 第一步：下载六份账单

**目录名必须是 `YYYY-MM`**，期间从目录名推导，不用传参数。工具不会自动建目录。

**文件名随便取** —— 机构是按**表头**识别的，不是按文件名。所以下载后不用改名。

**格式只认 `.csv`，以及 BOA 的空格对齐 `.txt`。PDF 读不了** —— PDF 不会被静默丢掉，会在输出里列成「读不了的文件」，但它不顶替 CSV。

| 账号 | 在 sources.toml 里的 id | 下成 | 实际文件名长这样 |
|---|---|---|---|
| Chase 支票 | `chase_checking` | CSV | `Chase8798_Activity_20261010.csv` |
| Chase 信用卡 | `chase_card` | CSV | `Chase5198_Activity_20261010.csv` |
| BOA 支票 | `boa_checking` | CSV（.txt 也行） | `stmt-boa.csv` / `stmt-boa.txt` |
| PayPal | `paypal` | CSV | `Download-paypal.CSV` |
| Venmo | `venmo` | CSV | `VenmoStatement_October_2026.csv` |
| Robinhood 信用卡 | `robinhood_card` | CSV | `446d1974-e030-....csv` |

缺任何一家，闸门 3 会拒绝写库 —— 这是唯一能发现「某张账单忘了导」的机制。信用卡账单漏导在任何一份 CSV 里都不留痕，总额直接偏小，另外两道闸门全部放行。

### Chase（支票 + 信用卡，两个账号各下一次）

桌面浏览器登录 → 打开该账号的活动页 → 点交易列表旁边的**下载图标**（`Download account activity`，不是 `Statements & documents` 里的 PDF）→ 选日期范围 → **File Type 改成 CSV** → Download。

两个点要注意：

- **File Type 默认是 QFX / Quicken，必须手动改成 CSV。** 多个来源一致，也是最常踩的一步。
- **只有桌面站有这个按钮，手机 App 没有。**

文件名会是 `Chase<后四位>_Activity_<YYYYMMDD>.csv` —— 和你目录里 `Chase8798_Activity_20261010.csv`、`Chase5198_Activity_20261010.csv` 的形态一致，所以这条路径是对的。

### BOA 支票

桌面登录 → 打开支票账号 → 交易列表上方/旁边的下载链接 → File Type 选 CSV（有的界面写成 `Comma Delimited` 或 `Spreadsheet`）→ 选日期范围 → 下载。

BOA 的空格对齐 `.txt` 报表也能解析（9 月那次就是 `.txt`），但 **CSV 更稳** —— `.txt` 是定宽文本，靠行尾两个金额定位，格式一变就得改 parser。

> **以上两段未经官方文档核实。** 我查到的都是第三方指南，彼此在日期上限、格式选项名称上互相矛盾，没找到 Chase 或 BOA 的官方步骤页。一致的部分（下载图标的位置、要手动改 File Type）我写了，有分歧的没写。下次你实际导的时候对一下，不对就改这两段。

### ⚠️ 导出可能被静默截断

有来源称 Chase 的 CSV 导出在约 1,000 行处截断且**不报错**。我没核实这个数字，但这类失败对本流程特别危险：**截断后三道闸门全部放行** —— 来源齐全、没有未分类、没有充值缺口，只是总额偏小。和忘导一整张账单是同一类问题，而那是闸门 3 唯一能抓的东西。

你的量级暂时安全（8 月六个来源合计 108 笔），但如果哪个月交易暴增，或者你一次导多个月，核对一下导出的行数和网银页面上显示的笔数。

### 两个容易下错的

**PayPal** —— 要 **Activity → Statements → Custom → Download → CSV**。
不要下「月度对账单」那个 PDF，解析不了。

顺带一提：PayPal 的 PDF 月结单在某个月零活动时，全文只有 `0.00`。所以如果 PayPal 这个月真的一笔都没有，见下面「某个月真的没活动」。

**Robinhood** —— 要 **Settings → Documents → Export CSV to Email**。
不是券商账户那个导出入口，那个导的是交易记录不是刷卡记录。文件名是一串 uuid，不用改。

### 日期范围

下载时把范围覆盖整个月。账单常常跨期（9 月 6 日导出的文件里带着 9 月初的交易），工具按**交易自身日期**归属，非本期的会被过滤掉并**计数**报出来 —— 静默丢弃和从来没导出看起来一模一样，所以要计数。

### 某个月真的没活动

某个来源这个月一笔都没有时，在**当月目录**里放一个名为 `NO-ACTIVITY` 的文件（无扩展名），一行一个来源 id，`#` 起注释：

```
# 9 月 PayPal 无任何交易：账单全文唯一金额是 0.00
paypal
```

这些来源算作已覆盖，闸门 3 不再报缺，但输出里仍会单独点名 —— 它过闸靠的是你的声明，不是真有数据进来。

写错来源名会直接报错，不是静默忽略。

**为什么要显式声明**：没有账单时，「这家没活动」和「我忘了下载」在数据里长得完全一样。每月误报一次的闸门很快就没人看了，等真的缺来源时它已经拦不住。

---

## 第二步：国内的 CNY 支出要手工录

**工具完全不管这部分**，`sources.toml` 里也没有对应条目 —— 所以忘了录，三道闸门全部放行，总额偏小，没有任何机制会提醒你。这是目前流程最大的漏点。

每月固定两笔：

| 小类 | id | 金额 | 币种 |
|---|---|---|---|
| 住/租房还贷（国内房贷） | 84 | 5,798.47 | CNY |
| 保险/养老保险 | 90 | 4,500.00 | CNY |

不定期的还有：亲戚往来（91）、房产税（85）、育儿费用（65）、生活用品（81）、教育培训（103）。

在网页上按原币种 CNY 录入。**不要自己折算成 USD** —— 记录层按原币种存，折算发生在分析层。同一小类的 USD 和 CNY 是两条独立记录，互不覆盖，工具写 USD 时不会碰 CNY 行（8 月、9 月都验证过）。

---

## 第三步：分类（不写库）

```powershell
cd C:\Users\lorra\projects\finance
python tools\expense-import\run.py 2026-11
```

不加 `--post` 就**不联网、不需要密码、不写任何东西**。

输出三块：

1. **交易分类统计** —— EXPENSE / TRANSFER / INCOME / FUNDING / IGNORE 各多少笔
2. **归类开支** —— 按小类列出，这就是会 POST 的内容
3. **两个产出文件**
   - `tools/expense-import/out/review-2026-11.csv` —— 逐笔明细，核对用
   - `tools/expense-import/out/batch-preview-2026-11.json` —— 将要发送的 payload

TRANSFER 那一类是信用卡还款、账户间划转这些 —— 钱没花掉，不能计入开支。8 月有 $18,913 走这一类，两边都正确排除了。

---

## 第四步：补规则直到零未分类

三道闸门默认**全部拒绝写库**：

| 闸门 | 拦什么 | 逃生舱 |
|---|---|---|
| 1 | 有未分类交易 | `--allow-unknown` |
| 2 | 充值到 Venmo/PayPal 但没有对应账单，钱去哪不知道 | `--allow-gaps` |
| 3 | `sources.toml` 声明的来源没出现在目录里 | `--allow-missing-sources` |

每个开关都会在控制台打印它放行了什么。**平时不要用** —— 它们的用途是你已经确认过那部分无所谓，不是让流程跑通。

被拦下来就去 `tools/expense-import/rules.toml` 加规则。文件顶部有字段说明，核心几个：

```toml
[[rule]]
name = "local-restaurants"          # 必填，会写进 review.csv 便于核对
desc = '(?i)(pho mama|china mama)'  # 正则，匹配交易描述
action = "EXPENSE"                  # EXPENSE / INCOME / TRANSFER / FUNDING / IGNORE
category = 67                       # 仅 EXPENSE 需要，填 categories.toml 的小类 id
```

还有 `type_is`（机构自己的类型码）、`source_is`（只对某个 parser 生效）、`direction`（`in`/`out`，`amount_min/max` 比的是绝对值，表达不了方向）、`amount_min` / `amount_max`。

**顺序即优先级，第一条命中即生效。** 具体规则放上面，通用规则放下面。有两处顺序是关键，文件里都写了注释：

- 代收代付的对冲规则必须排在 `zelle-small-inbound-assumed-meal` 之前，那条把 100 以下入账一律当饭钱冲抵饮食
- 看备注判断用途的规则必须排在 `zelle-meal-share` 之前，那条把 `austin` 当餐饮关键词，但那是人名不是「吃饭」的意思

改完规则不用改代码，直接重跑。

---

## 第五步：写库

```powershell
$env:FINANCE_USERNAME = "AustinXu"
$env:FINANCE_PASSWORD = "你的密码"
python tools\expense-import\run.py 2026-11 --post
```

`$env:` 只在当前 PowerShell 窗口有效，关了就没了。不是 `export`。

**`FINANCE_API_BASE` 必须设。** 默认值是 `http://localhost:8080/api`，只在本机跑后端时才对。平时用 NAS 上那套，不设就会报：

```
无法连接 http://localhost:8080/api/auth/login: [WinError 10061]
```

| 写哪个 | 说明 |
|---|---|
| `http://10.0.0.20:8080/api` | **推荐**，直连后端 |
| `http://10.0.0.20:3000/api` | 也通，前端 nginx 代理过去，多一跳 |

`3000` 是前端端口，不是 API 端口。compose 里的映射：`backend 8080:8080`、`frontend 3000:80`。

只有在本机调试时才需要起本地后端：

```bash
./backend/start.sh
```

**应用账号 ≠ 数据库账号。** `FINANCE_USERNAME` 是 `users.username`（如 `AustinXu`），不是 `backend/.env` 里的 `DB_USER`（如 `austinxu`），大小写也可能不同。

写入是按 `(familyId, expensePeriod, minorCategoryId, currency)` 幂等 upsert —— 重复跑不会产生重复行，金额一致时连 `updated_at` 都不动。

**陈旧行只报告不删除。** 某个小类上次有、这次没有了，工具会列出来让你手工处理 —— 不会自己删。family 1 开着 `is_protected`，`DataProtectionService` 拒绝一切删除操作，端点存在不等于策略允许。

---

## 第六步：刷新年度汇总

`annual_expense_summary` 是**物化**表，底层记录变了它不会自动跟。写完库必须去年度实际支出页点一次「刷新」，否则页面一直显示上次物化的结果 —— 而旧数看起来完全正常，没有任何提示说它是哪天算的。

这个坑真实踩过：9 月录的两笔 CNY 子女支出，页面上一直只显示 USD 部分，看着像折算 bug，实际是汇总表停在 CNY 录入之前那次物化上。

---

## 只想看一眼花了多少

不写库、不碰数据库：

```powershell
cd C:\Users\lorra\projects\finance\tools\expense-import
python spend.py 2026-11                # 单月
python spend.py 2026-11 --vs 2026-10   # 环比
```

和 `run.py` 的区别：`run.py` 为写库而生，闸门默认拒绝；`spend.py` 从不拦，给数字 + 明确标注缺什么。只读问题不该被闸门挡住。

输出最后一块「可信度」是重点 —— **只引总额不看它，是唯一能用错这个工具的方式。**

---

## 常见坑

**后端新端点返回 400/404** —— 跑着的后端是旧构建。用 `./backend/start.sh` 重启。

**400「Invalid request content」但字段看着都对** —— `@Valid` 在 controller 方法体**之前**执行。`familyId` 带 `@NotNull`，即使第一行就覆盖它，不传照样在校验阶段被拒。「服务端会覆盖」≠「客户端可以不传」。

**后端错误信息读不到** —— 失败响应把原因放在 `message` 字段，不是 `error`。

**DELETE 返回 500「受保护的家庭数据不允许执行操作」** —— `families.is_protected = 1` 时拒绝一切删除。family 1 开着这个标志。

**批量更新页的汇率** —— 已改为读 `exchange_rates` 实时汇率。只有接口拿不到时才退回内置表，并且每次都会 warn。HKD / SGD / KRW 库里还没有汇率，这三个仍走内置表。

---

## 文件位置速查

| 东西 | 路径 |
|---|---|
| 账单目录 | `C:\Users\lorra\finance-data\<YYYY-MM>\` |
| 零活动声明 | `C:\Users\lorra\finance-data\<YYYY-MM>\NO-ACTIVITY` |
| 分类规则 | `tools/expense-import/rules.toml` |
| 小类 id 对照 | `tools/expense-import/categories.toml` |
| 来源清单 | `tools/expense-import/sources.toml` |
| 逐笔核对 | `tools/expense-import/out/review-<YYYY-MM>.csv` |
| 工具说明 | `tools/expense-import/README.md` |

账单放在**仓库外**是故意的 —— 里面有账号、余额、商户名。放外面意味着 `.gitignore` 写错、误用 `git add -f`、或备份工具扫目录，都不会把它们带进版本库。

改路径：`--root <路径>` 或环境变量 `FINANCE_DATA_ROOT`。
