# Finance App - Claude Code Guide

> **Context Recovery**: When resuming sessions, read this file first.
> **Project Root**: `/Users/yanzxu/claude/finance/`

## Stack

Java 17 + Spring Boot 3.2 + Vue 3 + MySQL 8.0

## Work Mode

**Default Mode**: Interactive - Ask questions and discuss approaches before implementing.

**Execution Mode**: When user adds `[执行]` prefix to their request, execute directly without asking for confirmation. Make autonomous decisions on implementation details and only report results.

Examples:
- `"添加账户分组功能"` → Interactive mode: Discuss approaches first
- `"[执行] 添加账户分组功能，支持多级分组"` → Execution mode: Implement directly using best practices

## Critical Guardrails

### Environment Setup

**NEVER commit `backend/.env`** - Contains DB credentials. Already in `.gitignore`.

**ALWAYS use `./backend/start.sh` to start backend** - Loads environment variables from `backend/.env` and starts Spring Boot in **dev profile**. Works from any directory.

**Environment Profiles**:
- **dev** (开发环境): Local development via `./backend/start.sh`
  - SQL logging enabled (`spring.jpa.show-sql=true`)
  - Debug logging enabled (`logging.level.com.finance=debug`)
  - SQL parameter binding visible
- **prod** (生产环境): Docker deployment via `docker-compose up`
  - SQL logging disabled
  - Info-level logging only
  - Minimal console output

Configuration files:
- `application.properties` - Shared config (DB, JWT, server)
- `application-dev.properties` - Development overrides
- `application-prod.properties` - Production overrides

### Backend Development

**NEVER modify JPA entities without checking existing records** - `ddl-auto=update` auto-migrates schema. For breaking changes, write migration SQL first.

**NEVER use `SELECT *`** - Specify columns in JPA queries. Database has 50+ columns across tables.

**ALWAYS use TimeService.getCurrentTimestamp()** - Ensures consistent timezone handling across time-series data.

**NEVER assume Account entities have familyId** - AssetAccount and LiabilityAccount link to User via `userId`, NOT `familyId`. To verify family access for accounts, use `AuthHelper.requireAccountAccess(authHeader, account.getUserId())`.

**Service class naming**:
- ✅ Correct: `AssetService`, `LiabilityService`, `ExpenseService`
- ❌ Wrong: `AssetAccountService`, `LiabilityAccountService`

### Frontend Development

**ALWAYS use Composition API** - No Options API. All new components use `<script setup>`.

**ALWAYS use Tailwind CSS utility classes** - Never use CSS variables or custom scoped styles. Project uses Tailwind for all styling.

**NEVER use inline styles** - Use Tailwind utility classes. See `docs/frontend-best-practices.md` for styling patterns.

**ALWAYS format currency with symbols** - Use `formatCurrency(value, currency)` helper. Never display raw numbers.

**Family API calls for non-admin users**:
- ✅ Correct: `familyAPI.getDefault()` - Gets authenticated user's family
- ❌ Wrong: `familyAPI.getAll()` - Requires admin role, will fail for regular users

### Database Operations

**Use `/mysql-exec` skill for all DB operations**:
```bash
/mysql-exec path/to/script.sql    # Execute SQL file
/mysql-exec "SELECT ..."          # Quick query
/mysql-exec                       # Interactive shell
```

**NEVER run raw `mysql` commands** - The skill handles credentials and connection.

**ALWAYS create new time-series records** - Never UPDATE existing asset/liability records. Create new records with new timestamps.

### Git Workflow

**Use `/git-commit-push` skill** - Stages, commits, and pushes in one step. Follows conventional commits format.

**NEVER force push** - This is a personal project but maintain clean history.

**ALWAYS run tests before commit** - Backend: `cd backend && mvn test`, Frontend: `npm test` (when tests exist).

## Common Anti-Patterns

❌ **Don't**: Create comprehensive documentation in CLAUDE.md for every feature
✅ **Do**: Document what Claude gets wrong. Point to external docs for details.

❌ **Don't**: Write "Never use feature X" without alternatives
✅ **Do**: Write "Never use X, prefer Y because [reason]"

❌ **Don't**: Execute complex multi-step operations manually
✅ **Do**: Use skills or write simple bash scripts

❌ **Don't**: Update CLAUDE.md with temporary workarounds
✅ **Do**: Fix the underlying issue and document the pattern

❌ **Don't**: Run `cd backend && mvn spring-boot:run` directly
✅ **Do**: Use `./backend/start.sh` which handles environment variables correctly

## Architecture Quick Reference

```
backend/
  src/main/java/com/finance/app/
    controller/     # REST endpoints
    service/        # Business logic
    repository/     # Data access (Spring Data JPA)
    model/          # JPA entities
    dto/            # Data transfer objects
    config/         # Spring configuration

frontend/
  src/
    components/     # Reusable UI components
    views/          # Page components (lazy-loaded routes)
    router/         # Vue Router config
    api/            # Axios client + API calls
```

**Time-Series Data Model**: Asset/Liability accounts have multiple records with timestamps. Never update - always create new records.

**Multi-Currency**: All amounts stored in original currency + converted to USD. Use `ExchangeRateService` for conversions.

## Development Workflow

```bash
# 1. Backend development (开发环境 - dev profile)
./backend/start.sh              # Loads .env, sets profile=dev, starts Spring Boot
                                 # Features: SQL logging, debug logs, auto-reload

# 2. Frontend development
cd frontend
npm run dev                     # HMR at localhost:3000

# 3. Database changes
/mysql-exec path/to/migration.sql

# 4. Commit changes
/git-commit-push
```

## Production Deployment (生产环境)

```bash
# Docker部署自动使用 prod profile
docker-compose up -d            # SPRING_PROFILES_ACTIVE=prod
                                 # Features: No SQL logging, info logs only

# 查看日志
docker-compose logs -f backend
```

## When Things Go Wrong

**"No Java compiler available"** → Ensure Java 17 is installed: `brew install openjdk@17`

**"URL must start with 'jdbc'"** → Environment variables not loaded. Use `./backend/start.sh` instead of running `mvn` directly.

**Backend won't start** → Check `backend/.env` exists and has valid credentials. Required variables: `DB_HOST`, `DB_PORT`, `DB_NAME`, `DB_USER`, `DB_PASSWORD`, `JWT_SECRET`.

**JPA schema mismatch** → Check `backend/.env` credentials. You may be pointing to wrong DB.

**Frontend proxy errors** → Ensure backend is running on port 8080. Check `vite.config.js` proxy settings.

**Currency conversion errors** → Verify exchange rate exists for the date. Use `ExchangeRateService.getOrFetchRate()`.

**Tests failing** → Check if time-series logic creates records instead of updating. Common mistake.

**New backend endpoint returns 400/404 after you added it** → The running backend is stale (still serving the old build). Restart with `./backend/start.sh`. Symptom for a new sub-path under a `@GetMapping("/{id}")` controller: request falls through to `/{id}` and 400s with `Failed to convert 'id' with value: '<subpath>'`. The mapping is fine — the JVM just hasn't reloaded it.

**API 客户端收到 400 "Invalid request content"，但字段看着都对** → `@Valid` 在
controller 方法体**之前**执行。`BatchExpenseRecordRequest.familyId` 带 `@NotNull`，
即使 controller 第一行就 `request.setFamilyId(authHelper.getFamilyIdFromAuth(...))` 覆盖它，
不传照样在校验阶段被拒。"服务端会覆盖" ≠ "客户端可以不传"。
`familyId` 从 `GET /api/family/default` 取（注意是单数 `/family`）。

**DELETE 返回 500「受保护的家庭数据不允许执行操作」** → `families.is_protected` 为 1 时，
`DataProtectionService` 拒绝**一切**删除（资产/负债/收入/支出全覆盖）。
family 1（Austin家）开着这个标志。**端点存在 ≠ 策略允许** —— 写依赖删除的功能前，
除了确认端点在，还要确认它对目标 family 没被策略拒绝。

**后端错误信息读不到** → 失败响应把原因放在 `message` 字段，不是 `error`。
只读 `error` 会把整个响应 dict 打出来，真正那行原因反而被埋掉。

**某个分析图表整块消失（不是空数据提示，是整块不见）** → 大多是
`currency` 的 `"All"` 没被服务端处理。页面默认币种是 `All`，而
`annual_expense_summary.currency` 只存具体币种（`USD`/`CNY`）。服务端若写
`filter(s -> currency.equals(s.getCurrency()))`，`All` 一条都匹配不上 → 返回 `[]`
→ 前端 `v-if="xxx.length > 0"` 把整块藏掉。正确做法是像
`getAnnualExpenseTrend` 那样**折算后相加**，而不是等值过滤。
改默认币种前，先确认每个下游接口都有 `All` 分支。

**登录 401 但密码没错** → 应用账号（`users.username`，如 `AustinXu`）
与数据库账号（`backend/.env` 的 `DB_USER`，如 `austinxu`）是两回事，大小写也可能不同。

**新实体在 NAS 上报「Table doesn't exist」，本地却没事** → `ddl-auto=update`
在 NAS 上**没有建表**（原因未查明，疑似 DB 用户缺 CREATE 权限）。应用照常启动 ——
Hibernate 建表失败不致命，只在启动日志里留一行。部署带新实体的版本后，
先 `docker-compose logs backend | grep -i "GenerationTarget\|Unsuccessful"`，
别等接口 400 才发现。补救：手写 DDL 放 `backend/src/main/resources/db/migration/`
（跟已有的 `V19`/`V20` 编号走，仓库 `.gitignore` 屏蔽 `*.sql`，提交要 `git add -f`）。

**重算聚合时只能归零 `expense_records.derived = 1` 的行** → `derived = 0` 是
手工维护的值。真实数据里每个月的房贷既有一行 CNY 也有一行 USD，而 CSV 只有 USD；
按「这个期间已被明细接管」一刀切归零，会把那些 CNY 行抹掉
（2026-10 一个月就是 ¥30,298.47），且不报错、不可恢复。

**只改备注不该打 `manually_edited`** → 那个标记的含义是「这一笔与银行数据不一致，
重跑导入时跳过」。备注跟银行数据不冲突，打了等于写条注释就把这一笔永久冻结在
当前值上。前端也不能把只读的 `description` 原样回传 —— 服务端只看字段非空，
分不清「没改」和「改成了一样的值」。

**`@Transactional(readOnly = true)` 编译不过** → 本项目导入的是
`jakarta.transaction.Transactional`，它没有 `readOnly`。要么用
`org.springframework.transaction.annotation.Transactional`，要么别写这个属性。

**公网入口开着时，登录后每个 API 调用都 401 并弹框** → 外层 Basic 密码和应用 JWT
抢同一个 `Authorization` 头。浏览器拿到 Basic 凭据后会自动给同源请求带上，axios 若用
`Bearer <jwt>` 覆盖它，`deploy/proxy` 的 `auth_basic` 就看不到 Basic。所以前端用
`X-App-Token` 发 JWT，`frontend/nginx.conf` 顶部的 map 再翻译回 `Authorization: Bearer`
（有就换、没有就透传，LAN 直连和导入工具不受影响）。后端 153 处 `@RequestHeader("Authorization")`
一处都没动。**要加任何新的前端请求头之前，先想清楚它会不会撞上代理层已经占用的头。**

## External Documentation

For detailed information not covered by these guardrails:

- **Feature requirements**: `requirement/需求说明.md`
- **API contracts**: `requirement/API文档.md`
- **Frontend patterns**: `docs/frontend-best-practices.md`
- **API explorer**: http://localhost:8080/api/swagger-ui/index.html (when backend running)

## Skills Available

- `/mysql-exec` - Database operations (SQL files/queries/shell)
- `/git-commit-push` - Atomic git workflow
- `/docker-build-push` - Multi-arch Docker images (amd64/arm64)
- `/catchup` - Resume session by reading changed files (after `/clear`)

**Note**: `/setup-java` skill exists but is NOT needed for normal development. Use `./backend/start.sh` instead.

## Context Management

**Session getting slow?** Use this workflow:

1. `/clear` - Clear conversation history
2. `/catchup` - Auto-reads all changed files in current git branch
3. Continue working

**For complex multi-day features**:

1. Ask Claude to document progress in `docs/wip/[feature-name].md`
2. `/clear` to reset
3. Tell Claude to read the WIP doc and continue

**Never use `/compact`** - It's opaque and error-prone. Use `/clear` + `/catchup` instead.
