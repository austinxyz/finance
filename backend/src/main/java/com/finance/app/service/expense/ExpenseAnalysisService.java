package com.finance.app.service.expense;

import com.finance.app.dto.expense.AnnualExpenseSummaryDTO;
import com.finance.app.dto.expense.BudgetExecutionDTO;
import com.finance.app.dto.expense.ExpenseAnnualMajorCategoryDTO;
import com.finance.app.dto.expense.ExpenseAnnualMinorCategoryDTO;
import com.finance.app.dto.expense.ExpenseMonthlyTrendDTO;
import com.finance.app.model.AnnualExpenseSummary;
import com.finance.app.model.ExchangeRate;
import com.finance.app.model.ExpenseBudget;
import com.finance.app.model.ExpenseCategoryMajor;
import com.finance.app.model.ExpenseCategoryMinor;
import com.finance.app.model.ExpenseRecord;
import com.finance.app.repository.AnnualExpenseSummaryRepository;
import com.finance.app.repository.ExchangeRateRepository;
import com.finance.app.repository.ExpenseBudgetRepository;
import com.finance.app.repository.ExpenseCategoryMajorRepository;
import com.finance.app.repository.ExpenseCategoryMinorRepository;
import com.finance.app.repository.ExpenseRecordRepository;
import com.finance.app.service.ExchangeRateService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.transaction.Transactional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class ExpenseAnalysisService {

    @Autowired
    private ExpenseRecordRepository expenseRecordRepository;

    @Autowired
    private ExpenseCategoryMajorRepository majorCategoryRepository;

    @Autowired
    private ExpenseBudgetRepository expenseBudgetRepository;

    @Autowired
    private ExpenseCategoryMinorRepository minorCategoryRepository;

    @Autowired
    private ExchangeRateRepository exchangeRateRepository;

    @Autowired
    private AnnualExpenseSummaryRepository annualExpenseSummaryRepository;

    @Autowired
    private ExchangeRateService exchangeRateService;

    @PersistenceContext
    private EntityManager entityManager;

    /**
     * 获取年度大类汇总
     */
    public List<ExpenseAnnualMajorCategoryDTO> getAnnualMajorCategorySummary(Long familyId, Integer year, String currency) {
        // 1. 构建起止期间
        String startPeriod = year + "-01";
        String endPeriod = year + "-12";

        // 2. 查询所有记录
        List<ExpenseRecord> records = expenseRecordRepository.findByFamilyIdAndExpensePeriodBetween(
                familyId, startPeriod, endPeriod);

        // 3. 加载汇率（如果currency="All"）
        Map<String, BigDecimal> rateMap = new HashMap<>();
        if ("All".equalsIgnoreCase(currency)) {
            rateMap = loadExchangeRates(year);
        }

        // 4. 按大类分组并汇总
        Map<Long, BigDecimal> majorCategoryTotals = new HashMap<>();
        Map<String, BigDecimal> finalRateMap = rateMap;  // 用于lambda

        for (ExpenseRecord record : records) {
            // 过滤货币（如果不是"All"模式）
            if (!"All".equalsIgnoreCase(currency) && !currency.equals(record.getCurrency())) {
                continue;
            }

            Long majorId = record.getMinorCategory().getMajorCategory().getId();
            BigDecimal amount;

            if ("All".equalsIgnoreCase(currency)) {
                // All模式：转换为USD
                amount = convertToUSD(record.getAmount(), record.getCurrency(), finalRateMap);
            } else {
                // 特定货币模式：直接累加
                amount = record.getAmount();
            }

            majorCategoryTotals.merge(majorId, amount, BigDecimal::add);
        }

        // 5. 构建DTO列表
        List<ExpenseAnnualMajorCategoryDTO> result = new ArrayList<>();
        for (Map.Entry<Long, BigDecimal> entry : majorCategoryTotals.entrySet()) {
            ExpenseCategoryMajor major = majorCategoryRepository.findById(entry.getKey())
                    .orElse(null);
            if (major != null) {
                result.add(new ExpenseAnnualMajorCategoryDTO(
                        major.getId(),
                        major.getName(),
                        major.getIcon(),
                        major.getCode(),
                        entry.getValue(),
                        "All".equalsIgnoreCase(currency) ? "USD" : currency
                ));
            }
        }

        // 6. 按金额降序排序
        result.sort((a, b) -> b.getTotalAmount().compareTo(a.getTotalAmount()));

        return result;
    }

    /**
     * 获取年度小类汇总（某个大类下）
     */
    public List<ExpenseAnnualMinorCategoryDTO> getAnnualMinorCategorySummary(Long familyId, Integer year,
                                                                             Long majorCategoryId, String currency) {
        // 1. 构建起止期间
        String startPeriod = year + "-01";
        String endPeriod = year + "-12";

        // 2. 查询所有记录
        List<ExpenseRecord> records = expenseRecordRepository.findByFamilyIdAndExpensePeriodBetween(
                familyId, startPeriod, endPeriod);

        // 3. 过滤出该大类下的记录
        records = records.stream()
                .filter(r -> r.getMinorCategory().getMajorCategory().getId().equals(majorCategoryId))
                .collect(Collectors.toList());

        // 4. 加载汇率（如果currency="All"）
        Map<String, BigDecimal> rateMap = new HashMap<>();
        if ("All".equalsIgnoreCase(currency)) {
            rateMap = loadExchangeRates(year);
        }

        // 5. 按小类分组并汇总
        Map<Long, BigDecimal> minorCategoryTotals = new HashMap<>();
        Map<String, BigDecimal> finalRateMap = rateMap;

        for (ExpenseRecord record : records) {
            // 过滤货币
            if (!"All".equalsIgnoreCase(currency) && !currency.equals(record.getCurrency())) {
                continue;
            }

            Long minorId = record.getMinorCategory().getId();
            BigDecimal amount;

            if ("All".equalsIgnoreCase(currency)) {
                amount = convertToUSD(record.getAmount(), record.getCurrency(), finalRateMap);
            } else {
                amount = record.getAmount();
            }

            minorCategoryTotals.merge(minorId, amount, BigDecimal::add);
        }

        // 6. 构建DTO列表
        List<ExpenseAnnualMinorCategoryDTO> result = new ArrayList<>();
        for (Map.Entry<Long, BigDecimal> entry : minorCategoryTotals.entrySet()) {
            ExpenseCategoryMinor minor = minorCategoryRepository.findById(entry.getKey())
                    .orElse(null);
            if (minor != null) {
                ExpenseCategoryMajor major = minor.getMajorCategory();
                result.add(new ExpenseAnnualMinorCategoryDTO(
                        minor.getId(),
                        minor.getName(),
                        major.getId(),
                        major.getName(),
                        major.getIcon(),
                        minor.getExpenseType(),
                        entry.getValue(),
                        "All".equalsIgnoreCase(currency) ? "USD" : currency
                ));
            }
        }

        // 7. 按金额降序排序
        result.sort((a, b) -> b.getTotalAmount().compareTo(a.getTotalAmount()));

        return result;
    }

    /**
     * 获取月度趋势（某个小类的12个月数据）
     */
    public List<ExpenseMonthlyTrendDTO> getAnnualMonthlyTrend(Long familyId, Integer year,
                                                              Long minorCategoryId, String currency) {
        // 1. 加载汇率（如果currency="All"）
        Map<String, BigDecimal> rateMap = new HashMap<>();
        if ("All".equalsIgnoreCase(currency)) {
            rateMap = loadExchangeRates(year);
        }

        // 2. 构建12个月的结果
        List<ExpenseMonthlyTrendDTO> result = new ArrayList<>();
        Map<String, BigDecimal> finalRateMap = rateMap;

        for (int month = 1; month <= 12; month++) {
            String period = String.format("%d-%02d", year, month);

            // 查询该月该小类的所有记录
            List<ExpenseRecord> records = expenseRecordRepository.findByFamilyIdAndExpensePeriodAndMinorCategoryId(
                    familyId, period, minorCategoryId);

            BigDecimal monthTotal = BigDecimal.ZERO;

            for (ExpenseRecord record : records) {
                // 过滤货币
                if (!"All".equalsIgnoreCase(currency) && !currency.equals(record.getCurrency())) {
                    continue;
                }

                BigDecimal amount;
                if ("All".equalsIgnoreCase(currency)) {
                    amount = convertToUSD(record.getAmount(), record.getCurrency(), finalRateMap);
                } else {
                    amount = record.getAmount();
                }

                monthTotal = monthTotal.add(amount);
            }

            result.add(new ExpenseMonthlyTrendDTO(
                    month,
                    period,
                    monthTotal,
                    "All".equalsIgnoreCase(currency) ? "USD" : currency
            ));
        }

        return result;
    }


    // ============ 月度多序列 ============

    /**
     * 一次返回若干条月度序列。
     *
     * <p>所有被选中的线一次查回：前端切换显隐不得触发重新查询，所以首次响应
     * 必须是完整的。
     *
     * <p><b>「月总支出」是 {@code expense_records} 的裸合计</b>，不含资产/负债
     * 调整。调整额是年度概念，按月摊出的值没有任何明细支撑、也无法钻取，
     * 与年度分析页的「实际支出」因此本来就不相等 —— 这一点要在页面上写明。
     */
    public MonthlySeriesResult getMonthlySeries(MonthlySeriesRequest request) {
        List<String> periods = monthsBetween(request.startPeriod(), request.endPeriod());
        boolean convertAll = "All".equalsIgnoreCase(request.currency());

        List<SeriesSpec> specs = request.seriesKeys().stream()
                .map(this::parseSeriesKey)
                .collect(Collectors.toList());

        // period -> seriesKey -> 累计
        // (币种@月份) -> 汇率，一次请求内只查一次
        Map<String, BigDecimal> rateCache = new HashMap<>();

        Map<String, Map<String, BigDecimal>> sums = new LinkedHashMap<>();
        for (String period : periods) {
            Map<String, BigDecimal> row = new LinkedHashMap<>();
            for (SeriesSpec spec : specs) {
                row.put(spec.key(), BigDecimal.ZERO);
            }
            sums.put(period, row);
        }

        List<ExpenseRecord> records = expenseRecordRepository.findByFamilyIdAndPeriodRange(
                request.familyId(), request.startPeriod(), request.endPeriod());

        for (ExpenseRecord r : records) {
            Map<String, BigDecimal> row = sums.get(r.getExpensePeriod());
            if (row == null) {
                continue;
            }

            BigDecimal amount;
            if (convertAll) {
                amount = toUsd(r, rateCache);
            } else if (!request.currency().equals(r.getCurrency())) {
                continue;
            } else {
                amount = r.getAmount();
            }

            for (SeriesSpec spec : specs) {
                if (spec.matches(r)) {
                    row.merge(spec.key(), amount, BigDecimal::add);
                }
            }
        }

        List<MonthlySeriesResult.Series> series = new ArrayList<>();
        for (SeriesSpec spec : specs) {
            List<BigDecimal> values = periods.stream()
                    .map(p -> sums.get(p).get(spec.key()))
                    .collect(Collectors.toList());
            series.add(buildSeries(spec, periods, values));
        }

        return new MonthlySeriesResult(periods, convertAll ? "USD" : request.currency(), series);
    }

    private MonthlySeriesResult.Series buildSeries(SeriesSpec spec, List<String> periods,
                                                   List<BigDecimal> values) {
        BigDecimal total = values.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        // 除数是区间月份数，不是固定 12 —— 跨年区间按 12 平均会算出没有意义的数
        BigDecimal average = total.divide(
                BigDecimal.valueOf(periods.size()), 2, RoundingMode.HALF_UP);

        String peakPeriod = null;
        BigDecimal peakAmount = null;
        for (int i = 0; i < values.size(); i++) {
            if (peakAmount == null || values.get(i).compareTo(peakAmount) > 0) {
                peakAmount = values.get(i);
                peakPeriod = periods.get(i);
            }
        }

        return new MonthlySeriesResult.Series(
                spec.key(), spec.label(), values, total, average, peakPeriod, peakAmount);
    }

    /**
     * 折算为 USD。
     *
     * <p>用 {@code findRate} 而不是 {@code getExchangeRate}：后者查不到汇率时
     * 返回 1.0，于是 ¥5798.47 会静默变成 $5798.47 —— 曲线上看不出任何异常。
     *
     * <p>汇率按 (币种, 月份) 在一次请求内记忆化。一个月几百条记录逐条查，
     * 就是几百次往返，而它们用的是同一个汇率。
     */
    private BigDecimal toUsd(ExpenseRecord r, Map<String, BigDecimal> rateCache) {
        if ("USD".equals(r.getCurrency())) {
            return r.getAmount();
        }
        String cacheKey = r.getCurrency() + "@" + r.getExpensePeriod();
        BigDecimal rate = rateCache.computeIfAbsent(cacheKey, k -> {
            LocalDate date = YearMonth.parse(r.getExpensePeriod()).atEndOfMonth();
            return exchangeRateService.findRate(r.getCurrency(), date)
                    .orElseThrow(() -> new IllegalStateException(
                            "缺少 " + r.getCurrency() + " 在 " + date
                                    + " 的汇率，无法折算 —— 折算结果会悄悄少算这部分开支"));
        });
        return r.getAmount().multiply(rate);
    }

    private static List<String> monthsBetween(String start, String end) {
        YearMonth from = YearMonth.parse(start);
        YearMonth to = YearMonth.parse(end);
        if (from.isAfter(to)) {
            throw new IllegalArgumentException(
                    "起始月不得晚于结束月：" + start + " 晚于 " + end);
        }
        List<String> periods = new ArrayList<>();
        for (YearMonth m = from; !m.isAfter(to); m = m.plusMonths(1)) {
            periods.add(m.toString());
        }
        return periods;
    }

    /**
     * 一条线的定义。无法识别的标识<b>报错</b>而不是返回一条全零线 ——
     * 后者会在图上画出一条「这个分类没花钱」的假曲线。
     */
    private record SeriesSpec(String key, String label, java.util.function.Predicate<ExpenseRecord> matches) {
        boolean matches(ExpenseRecord r) {
            return matches.test(r);
        }
    }

    private SeriesSpec parseSeriesKey(String key) {
        if ("TOTAL".equals(key)) {
            return new SeriesSpec(key, "月总支出", r -> true);
        }
        if ("FIXED_DAILY".equals(key) || "LARGE_IRREGULAR".equals(key)) {
            return new SeriesSpec(key,
                    "FIXED_DAILY".equals(key) ? "日常支出" : "不定期大项",
                    r -> key.equals(r.getExpenseType()));
        }
        // 分类必须真的存在。指向一个不存在的 id 时画一条全零线，看上去就是
        // 「这个分类这几个月没花钱」—— 比报错难发现得多。
        if (key.startsWith("major:")) {
            Long id = parseIdOrThrow(key);
            // 取实体而不是 existsById：label 要的是分类名。回填 key 的话图例和
            // 汇总表会显示「major:1」，而勾选框上写的是「子女（大类）」，对不上。
            String name = majorCategoryRepository.findById(id)
                    .map(ExpenseCategoryMajor::getName)
                    .orElseThrow(() -> new IllegalArgumentException(
                            "大类不存在: " + id + "（序列标识 " + key + "）"));
            return new SeriesSpec(key, name, r -> id.equals(r.getMajorCategoryId()));
        }
        if (key.startsWith("minor:")) {
            Long id = parseIdOrThrow(key);
            String name = minorCategoryRepository.findById(id)
                    .map(ExpenseCategoryMinor::getName)
                    .orElseThrow(() -> new IllegalArgumentException(
                            "小类不存在: " + id + "（序列标识 " + key + "）"));
            return new SeriesSpec(key, name, r -> id.equals(r.getMinorCategoryId()));
        }
        throw new IllegalArgumentException(
                "无法识别的序列标识: " + key
                        + "（可用 TOTAL / FIXED_DAILY / LARGE_IRREGULAR / major:<id> / minor:<id>）");
    }

    private static Long parseIdOrThrow(String key) {
        try {
            return Long.valueOf(key.substring(key.indexOf(':') + 1));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("无法识别的序列标识: " + key);
        }
    }

    /**
     * 加载指定年份的所有汇率
     */
    private Map<String, BigDecimal> loadExchangeRates(Integer year) {
        Map<String, BigDecimal> rateMap = new HashMap<>();

        // 查询该年末的汇率（12-31）
        LocalDate yearEnd = LocalDate.of(year, 12, 31);

        // 获取所有活跃的汇率
        List<ExchangeRate> rates = exchangeRateRepository.findByIsActiveTrueOrderByEffectiveDateDesc();

        // 找每个货币在该年末或之前最近的汇率
        Set<String> processedCurrencies = new HashSet<>();
        for (ExchangeRate rate : rates) {
            if (rate.getEffectiveDate().isAfter(yearEnd)) {
                continue;  // 跳过该年之后的汇率
            }
            if (processedCurrencies.contains(rate.getCurrency())) {
                continue;  // 已经有更近的汇率了
            }
            rateMap.put(rate.getCurrency(), rate.getRateToUsd());
            processedCurrencies.add(rate.getCurrency());
        }

        // 手动添加USD基准货币
        rateMap.put("USD", BigDecimal.ONE);

        // Note: Default rates for all currencies should be in DB (e.g., 2000-01-01 for CNY)
        // No hardcoded fallback needed here

        return rateMap;
    }

    /**
     * 转换为USD
     */
    private BigDecimal convertToUSD(BigDecimal amount, String currency, Map<String, BigDecimal> rateMap) {
        if ("USD".equals(currency)) {
            return amount;
        }

        BigDecimal rate = rateMap.get(currency);
        if (rate == null) {
            // If rate not found, use 1.0 (no conversion)
            // Note: Default rates should be in DB (e.g., 2000-01-01 for CNY)
            rate = BigDecimal.ONE;
        }

        return amount.multiply(rate);
    }

    /**
     * 获取预算执行分析
     */
    public List<BudgetExecutionDTO> getBudgetExecution(Long familyId, Integer budgetYear, String currency) {
        // 1. 查询该年所有预算
        List<ExpenseBudget> budgets = expenseBudgetRepository.findByFamilyIdAndBudgetYear(familyId, budgetYear);

        // 2. 查询该年所有实际支出
        String startPeriod = budgetYear + "-01";
        String endPeriod = budgetYear + "-12";
        List<ExpenseRecord> records = expenseRecordRepository.findByFamilyIdAndExpensePeriodBetween(
                familyId, startPeriod, endPeriod);

        // 3. 加载汇率（如果currency="All"）
        Map<String, BigDecimal> rateMap = new HashMap<>();
        if ("All".equalsIgnoreCase(currency)) {
            rateMap = loadExchangeRates(budgetYear);
        }

        // 4. 按小类+货币分组统计实际支出
        Map<String, BigDecimal> actualTotals = new HashMap<>();
        Map<String, Long> minorCategoryIds = new HashMap<>();  // 记录每个key对应的小类ID
        Map<String, BigDecimal> finalRateMap = rateMap;

        for (ExpenseRecord record : records) {
            // 过滤货币
            if (!"All".equalsIgnoreCase(currency) && !currency.equals(record.getCurrency())) {
                continue;
            }

            String key = record.getMinorCategory().getId() + "_" + record.getCurrency();
            minorCategoryIds.put(key, record.getMinorCategory().getId());

            BigDecimal amount;

            if ("All".equalsIgnoreCase(currency)) {
                amount = convertToUSD(record.getAmount(), record.getCurrency(), finalRateMap);
            } else {
                amount = record.getAmount();
            }

            actualTotals.merge(key, amount, BigDecimal::add);
        }

        // 5. 构建预算执行结果
        List<BudgetExecutionDTO> result = new ArrayList<>();
        Set<String> processedKeys = new HashSet<>();  // 记录已处理的小类+货币组合

        // 先处理有预算的项目
        for (ExpenseBudget budget : budgets) {
            // 过滤货币
            if (!"All".equalsIgnoreCase(currency) && !currency.equals(budget.getCurrency())) {
                continue;
            }

            // 加载小类和大类信息
            ExpenseCategoryMinor minor = minorCategoryRepository.findById(budget.getMinorCategoryId())
                    .orElse(null);
            if (minor == null) {
                continue;  // 小类不存在，跳过
            }
            ExpenseCategoryMajor major = minor.getMajorCategory();

            // 计算预算金额
            BigDecimal budgetAmount;
            if ("All".equalsIgnoreCase(currency)) {
                budgetAmount = convertToUSD(budget.getBudgetAmount(), budget.getCurrency(), finalRateMap);
            } else {
                budgetAmount = budget.getBudgetAmount();
            }

            // 查找实际金额
            String key = minor.getId() + "_" + budget.getCurrency();
            BigDecimal actualAmount = actualTotals.getOrDefault(key, BigDecimal.ZERO);
            processedKeys.add(key);  // 标记已处理

            // 计算差异和执行率
            BigDecimal variance = actualAmount.subtract(budgetAmount);
            BigDecimal executionRate = BigDecimal.ZERO;
            if (budgetAmount.compareTo(BigDecimal.ZERO) > 0) {
                executionRate = actualAmount.divide(budgetAmount, 4, RoundingMode.HALF_UP)
                        .multiply(new BigDecimal("100"));
            }

            result.add(new BudgetExecutionDTO(
                    minor.getId(),
                    minor.getName(),
                    major.getId(),
                    major.getName(),
                    major.getIcon(),
                    minor.getExpenseType(),
                    budgetAmount,
                    actualAmount,
                    variance,
                    executionRate,
                    "All".equalsIgnoreCase(currency) ? "USD" : currency
            ));
        }

        // 5.5. 处理没有预算但有实际支出的项目
        for (Map.Entry<String, BigDecimal> entry : actualTotals.entrySet()) {
            String key = entry.getKey();
            if (processedKeys.contains(key)) {
                continue;  // 已经处理过了
            }

            Long minorId = minorCategoryIds.get(key);
            if (minorId == null) {
                continue;
            }

            // 加载小类和大类信息
            ExpenseCategoryMinor minor = minorCategoryRepository.findById(minorId).orElse(null);
            if (minor == null) {
                continue;
            }
            ExpenseCategoryMajor major = minor.getMajorCategory();

            BigDecimal actualAmount = entry.getValue();
            BigDecimal budgetAmount = BigDecimal.ZERO;  // 没有预算
            BigDecimal variance = actualAmount;  // 差异 = 实际金额
            BigDecimal executionRate = BigDecimal.ZERO;  // 无预算时执行率为0

            result.add(new BudgetExecutionDTO(
                    minor.getId(),
                    minor.getName(),
                    major.getId(),
                    major.getName(),
                    major.getIcon(),
                    minor.getExpenseType(),
                    budgetAmount,
                    actualAmount,
                    variance,
                    executionRate,
                    "All".equalsIgnoreCase(currency) ? "USD" : currency
            ));
        }

        // 6. 排序：先按大类ID，再按小类ID
        result.sort((a, b) -> {
            int majorCompare = a.getMajorCategoryId().compareTo(b.getMajorCategoryId());
            if (majorCompare != 0) {
                return majorCompare;
            }
            return a.getMinorCategoryId().compareTo(b.getMinorCategoryId());
        });

        return result;
    }

    /**
     * 获取年度支出汇总(包含资产/负债调整)
     * 从annual_expense_summary表查询预计算的汇总数据
     */
    public List<AnnualExpenseSummaryDTO> getAnnualExpenseSummaryWithAdjustments(
            Long familyId, Integer year, String currency, boolean includeTotals) {

        // annual_expense_summary stores USD-converted summaries
        // If user selects CNY, we convert USD amounts to CNY using year-end exchange rate
        List<AnnualExpenseSummary> summaries = annualExpenseSummaryRepository
                .findMajorCategorySummary(familyId, year);

        List<AnnualExpenseSummaryDTO> result = new ArrayList<>();

        // Determine display currency and conversion rate
        String displayCurrency = "All".equalsIgnoreCase(currency) ? "USD" : currency;
        BigDecimal conversionRate = BigDecimal.ONE;

        // If CNY is selected, get year-end exchange rate to convert USD to CNY
        if ("CNY".equalsIgnoreCase(currency)) {
            LocalDate yearEnd = LocalDate.of(year, 12, 31);
            List<ExchangeRate> rates = exchangeRateRepository.findByIsActiveTrueOrderByEffectiveDateDesc();

            for (ExchangeRate rate : rates) {
                if ("CNY".equals(rate.getCurrency()) && !rate.getEffectiveDate().isAfter(yearEnd)) {
                    // CNY to USD rate is stored, we need USD to CNY rate (inverse)
                    if (rate.getRateToUsd().compareTo(BigDecimal.ZERO) > 0) {
                        conversionRate = BigDecimal.ONE.divide(rate.getRateToUsd(), 4, RoundingMode.HALF_UP);
                    }
                    break;
                }
            }

            // If no rate found (should not happen with 2000-01-01 default rate in DB)
            // Use 1.0 as fallback to avoid division by zero
            if (conversionRate.compareTo(BigDecimal.ONE) == 0) {
                conversionRate = BigDecimal.ONE;
            }
        }

        for (AnnualExpenseSummary summary : summaries) {
            // 获取大类信息
            ExpenseCategoryMajor major = summary.getMajorCategory();

            AnnualExpenseSummaryDTO dto = new AnnualExpenseSummaryDTO();
            dto.setSummaryYear(summary.getSummaryYear());
            dto.setMajorCategoryId(summary.getMajorCategoryId());
            dto.setMajorCategoryName(major != null ? major.getName() : null);
            dto.setMajorCategoryIcon(major != null ? major.getIcon() : null);
            dto.setMajorCategoryCode(major != null ? major.getCode() : null);
            dto.setMinorCategoryId(null);
            dto.setMinorCategoryName(null);

            // Convert amounts if needed
            dto.setBaseExpenseAmount(summary.getBaseExpenseAmount().multiply(conversionRate));
            dto.setSpecialExpense(summary.getSpecialExpenseAmount().multiply(conversionRate));
            dto.setAssetAdjustment(summary.getAssetAdjustment().multiply(conversionRate));
            dto.setLiabilityAdjustment(summary.getLiabilityAdjustment().multiply(conversionRate));
            dto.setActualExpenseAmount(summary.getActualExpenseAmount().multiply(conversionRate));
            dto.setCurrency(displayCurrency);
            dto.setAdjustmentDetails(summary.getAdjustmentDetails());

            result.add(dto);
        }

        // 如果需要总计,添加总计记录
        if (includeTotals) {
            AnnualExpenseSummary totalSummary = annualExpenseSummaryRepository
                    .findTotalSummary(familyId, year);

            if (totalSummary != null) {
                AnnualExpenseSummaryDTO totalDTO = new AnnualExpenseSummaryDTO();
                totalDTO.setSummaryYear(totalSummary.getSummaryYear());
                totalDTO.setMajorCategoryId(null);
                totalDTO.setMajorCategoryName("总计");
                totalDTO.setMajorCategoryIcon(null);
                totalDTO.setMajorCategoryCode("TOTAL");

                // Convert amounts if needed
                totalDTO.setBaseExpenseAmount(totalSummary.getBaseExpenseAmount().multiply(conversionRate));
                totalDTO.setSpecialExpense(totalSummary.getSpecialExpenseAmount().multiply(conversionRate));
                totalDTO.setAssetAdjustment(totalSummary.getAssetAdjustment().multiply(conversionRate));
                totalDTO.setLiabilityAdjustment(totalSummary.getLiabilityAdjustment().multiply(conversionRate));
                totalDTO.setActualExpenseAmount(totalSummary.getActualExpenseAmount().multiply(conversionRate));
                totalDTO.setCurrency(displayCurrency);
                totalDTO.setAdjustmentDetails(totalSummary.getAdjustmentDetails());

                result.add(totalDTO);
            }
        }

        return result;
    }

    /**
     * 计算年度支出汇总（运行存储过程）
     */
    @Transactional
    public void calculateAnnualExpenseSummary(Long familyId, Integer year) {
        try {
            // 调用存储过程 calculate_annual_expense_summary_v3
            entityManager.createNativeQuery("CALL calculate_annual_expense_summary_v3(:familyId, :year)")
                    .setParameter("familyId", familyId)
                    .setParameter("year", year)
                    .executeUpdate();

            // 刷新实体管理器
            entityManager.flush();
            entityManager.clear();
        } catch (Exception e) {
            throw new RuntimeException("计算年度支出汇总失败: " + e.getMessage(), e);
        }
    }

    /**
     * 获取多年度支出趋势分析
     * 返回最近N年的年度总支出(基础和实际)及同比增长率
     */
    public List<Map<String, Object>> getAnnualExpenseTrend(Long familyId, Integer limit, String currency) {
        // 1. 获取最近N年的年度汇总数据
        List<AnnualExpenseSummary> summaries = annualExpenseSummaryRepository
                .findByFamilyIdOrderByYearDesc(familyId);

        if (summaries.isEmpty()) {
            return new ArrayList<>();
        }

        // 2. 限制年份数量
        if (limit != null && limit > 0 && summaries.size() > limit) {
            summaries = summaries.subList(0, limit);
        }

        // 3. 按年份升序排列（从旧到新）
        summaries.sort(Comparator.comparing(AnnualExpenseSummary::getSummaryYear));

        // 4. 加载汇率（用于货币转换）
        Map<Integer, Map<String, BigDecimal>> exchangeRatesByYear = new HashMap<>();
        for (AnnualExpenseSummary summary : summaries) {
            if (!currency.equals(summary.getCurrency())) {
                exchangeRatesByYear.put(summary.getSummaryYear(), loadExchangeRates(summary.getSummaryYear()));
            }
        }

        // 5. 构建结果列表
        List<Map<String, Object>> result = new ArrayList<>();
        BigDecimal prevBaseExpense = null;
        BigDecimal prevActualExpense = null;

        for (int i = 0; i < summaries.size(); i++) {
            AnnualExpenseSummary summary = summaries.get(i);
            Map<String, Object> yearData = new HashMap<>();

            // 转换货币
            BigDecimal baseExpense = summary.getBaseExpenseAmount();
            BigDecimal specialExpense = summary.getSpecialExpenseAmount();
            BigDecimal assetAdjustment = summary.getAssetAdjustment();
            BigDecimal liabilityAdjustment = summary.getLiabilityAdjustment();
            BigDecimal actualExpense = summary.getActualExpenseAmount();

            if (!currency.equals(summary.getCurrency())) {
                Map<String, BigDecimal> rates = exchangeRatesByYear.get(summary.getSummaryYear());
                baseExpense = convertCurrency(baseExpense, summary.getCurrency(), currency, rates);
                specialExpense = convertCurrency(specialExpense, summary.getCurrency(), currency, rates);
                assetAdjustment = convertCurrency(assetAdjustment, summary.getCurrency(), currency, rates);
                liabilityAdjustment = convertCurrency(liabilityAdjustment, summary.getCurrency(), currency, rates);
                actualExpense = convertCurrency(actualExpense, summary.getCurrency(), currency, rates);
            }

            // 计算总调整值（资产调整 + 负债调整）
            BigDecimal totalAdjustment = (assetAdjustment != null ? assetAdjustment : BigDecimal.ZERO)
                    .add(liabilityAdjustment != null ? liabilityAdjustment : BigDecimal.ZERO);

            // 基本信息
            yearData.put("year", summary.getSummaryYear());
            yearData.put("baseExpense", baseExpense);
            yearData.put("specialExpense", specialExpense != null ? specialExpense : BigDecimal.ZERO);
            yearData.put("assetAdjustment", assetAdjustment != null ? assetAdjustment : BigDecimal.ZERO);
            yearData.put("liabilityAdjustment", liabilityAdjustment != null ? liabilityAdjustment : BigDecimal.ZERO);
            yearData.put("totalAdjustment", totalAdjustment);
            yearData.put("actualExpense", actualExpense);
            yearData.put("currency", currency);

            // 计算同比增长（与前一年比较）
            if (prevBaseExpense != null && prevBaseExpense.compareTo(BigDecimal.ZERO) != 0) {
                BigDecimal baseChange = baseExpense.subtract(prevBaseExpense);
                BigDecimal baseChangePct = baseChange.divide(prevBaseExpense, 4, RoundingMode.HALF_UP)
                        .multiply(new BigDecimal("100"));
                yearData.put("yoyBaseChange", baseChange);
                yearData.put("yoyBaseChangePct", baseChangePct);
            } else {
                yearData.put("yoyBaseChange", null);
                yearData.put("yoyBaseChangePct", null);
            }

            if (prevActualExpense != null && prevActualExpense.compareTo(BigDecimal.ZERO) != 0) {
                BigDecimal actualChange = actualExpense.subtract(prevActualExpense);
                BigDecimal actualChangePct = actualChange.divide(prevActualExpense, 4, RoundingMode.HALF_UP)
                        .multiply(new BigDecimal("100"));
                yearData.put("yoyActualChange", actualChange);
                yearData.put("yoyActualChangePct", actualChangePct);
            } else {
                yearData.put("yoyActualChange", null);
                yearData.put("yoyActualChangePct", null);
            }

            prevBaseExpense = baseExpense;
            prevActualExpense = actualExpense;

            result.add(yearData);
        }

        return result;
    }

    /**
     * 货币转换辅助方法
     */
    private BigDecimal convertCurrency(BigDecimal amount, String fromCurrency, String toCurrency,
                                       Map<String, BigDecimal> rates) {
        if (amount == null || fromCurrency.equals(toCurrency)) {
            return amount;
        }

        // 先转为USD
        BigDecimal amountInUSD = amount;
        if (!"USD".equals(fromCurrency)) {
            BigDecimal fromRate = rates.getOrDefault(fromCurrency, BigDecimal.ONE);
            amountInUSD = amount.multiply(fromRate);
        }

        // 再转为目标货币
        if (!"USD".equals(toCurrency)) {
            BigDecimal toRate = rates.getOrDefault(toCurrency, BigDecimal.ONE);
            return amountInUSD.divide(toRate, 2, RoundingMode.HALF_UP);
        }

        return amountInUSD;
    }

    /**
     * 获取各大类的多年度基础支出趋势
     * 返回每个大类最近N年的基础支出数据
     */
    public List<Map<String, Object>> getAnnualCategoryTrend(Long familyId, Integer limit, String currency) {
        // 1. 获取所有大类
        List<ExpenseCategoryMajor> majorCategories = majorCategoryRepository.findAll();

        // 2. 获取年度汇总数据（大类级别）
        List<AnnualExpenseSummary> allSummaries = annualExpenseSummaryRepository
                .findByFamilyIdAndMajorCategoryIdNot(familyId, 0L); // 排除总计记录

        // "All" 表示所有币种折算为 USD 后合计；具体币种则只统计该币种的记录。
        // 过去这里对 "All" 也做等值过滤，结果一条都匹配不上，整条曲线在页面上消失。
        final boolean convertAll = "All".equalsIgnoreCase(currency);

        if (!convertAll) {
            allSummaries = allSummaries.stream()
                    .filter(s -> currency.equals(s.getCurrency()))
                    .collect(Collectors.toList());
        }

        if (allSummaries.isEmpty()) {
            return new ArrayList<>();
        }

        // 3. 限制年份数量 - 获取最近的N个年份
        List<Integer> allYearsList = allSummaries.stream()
                .map(AnnualExpenseSummary::getSummaryYear)
                .distinct()
                .sorted((a, b) -> b - a) // 降序
                .collect(Collectors.toList());

        if (limit != null && limit > 0 && allYearsList.size() > limit) {
            allYearsList = allYearsList.subList(0, limit);
        }

        final List<Integer> allYears = allYearsList; // 创建final变量供lambda使用

        // 4. 按大类分组数据
        Map<Long, List<AnnualExpenseSummary>> summariesByCategory = allSummaries.stream()
                .filter(s -> allYears.contains(s.getSummaryYear()))
                .collect(Collectors.groupingBy(AnnualExpenseSummary::getMajorCategoryId));

        // 5. 构建结果列表
        List<Map<String, Object>> result = new ArrayList<>();
        // 汇率按年缓存，避免每个大类重复查一遍
        Map<Integer, Map<String, BigDecimal>> ratesByYear = new HashMap<>();

        for (ExpenseCategoryMajor major : majorCategories) {
            List<AnnualExpenseSummary> categorySummaries = summariesByCategory.get(major.getId());
            if (categorySummaries == null || categorySummaries.isEmpty()) {
                continue; // 该大类没有数据，跳过
            }

            // 按年份排序（从旧到新）
            categorySummaries.sort(Comparator.comparing(AnnualExpenseSummary::getSummaryYear));

            // 按年份汇总。单币种下每年只有一条记录，合计等于那条记录；
            // "All" 下每年每币种一条，必须折算后相加，否则会丢掉人民币那部分。
            Map<Integer, BigDecimal> baseByYear = new LinkedHashMap<>();
            Map<Integer, BigDecimal> actualByYear = new LinkedHashMap<>();
            for (AnnualExpenseSummary summary : categorySummaries) {
                Integer year = summary.getSummaryYear();
                BigDecimal base = summary.getBaseExpenseAmount() != null
                        ? summary.getBaseExpenseAmount() : BigDecimal.ZERO;
                BigDecimal actual = summary.getActualExpenseAmount() != null
                        ? summary.getActualExpenseAmount() : BigDecimal.ZERO;

                if (convertAll) {
                    Map<String, BigDecimal> rates = ratesByYear
                            .computeIfAbsent(year, this::loadExchangeRates);
                    base = convertToUSD(base, summary.getCurrency(), rates);
                    actual = convertToUSD(actual, summary.getCurrency(), rates);
                }

                baseByYear.merge(year, base, BigDecimal::add);
                actualByYear.merge(year, actual, BigDecimal::add);
            }

            List<Map<String, Object>> yearlyData = new ArrayList<>();
            for (Map.Entry<Integer, BigDecimal> entry : baseByYear.entrySet()) {
                Map<String, Object> yearData = new HashMap<>();
                yearData.put("year", entry.getKey());
                yearData.put("baseExpense", entry.getValue());
                yearData.put("actualExpense", actualByYear.get(entry.getKey()));
                yearlyData.add(yearData);
            }

            // 构建大类数据
            Map<String, Object> categoryData = new HashMap<>();
            categoryData.put("majorCategoryId", major.getId());
            categoryData.put("majorCategoryName", major.getName());
            categoryData.put("majorCategoryIcon", major.getIcon());
            categoryData.put("majorCategoryCode", major.getCode());
            // "All" 的金额已折算为 USD，报回 "All" 会让前端拿不到可用的货币符号
            categoryData.put("currency", convertAll ? "USD" : currency);
            categoryData.put("yearlyData", yearlyData);

            result.add(categoryData);
        }

        // 6. 按大类ID排序
        result.sort((a, b) -> {
            Long idA = (Long) a.get("majorCategoryId");
            Long idB = (Long) b.get("majorCategoryId");
            return idA.compareTo(idB);
        });

        return result;
    }

    /**
     * 获取年度汇总表（返回USD基准货币数据）
     * 横坐标：年份
     * 纵坐标：大类支出项 + 总计
     * 数据格式：实际支出（基础支出），同比为实际百分比（基础百分比）
     */
    public Map<String, Object> getAnnualSummaryTable(Long familyId, Integer limit) {
        // 始终返回USD基准货币数据
        String currency = "USD";
        // 1. 获取所有大类
        List<ExpenseCategoryMajor> majorCategories = majorCategoryRepository.findAll();

        // 2. 获取年度汇总数据，只获取指定货币的数据
        List<AnnualExpenseSummary> allSummaries = annualExpenseSummaryRepository
                .findByFamilyIdAndCurrency(familyId, currency);

        if (allSummaries.isEmpty()) {
            Map<String, Object> result = new HashMap<>();
            result.put("years", new ArrayList<>());
            result.put("categories", new ArrayList<>());
            result.put("rows", new ArrayList<>());
            return result;
        }

        // 3. 获取年份列表（最近N年，降序）
        List<Integer> years = allSummaries.stream()
                .map(AnnualExpenseSummary::getSummaryYear)
                .distinct()
                .sorted((a, b) -> b - a) // 降序
                .limit(limit != null && limit > 0 ? limit : 999)
                .collect(Collectors.toList());

        // 4. 构建大类列表（按display_order排序）
        List<Map<String, Object>> categories = majorCategories.stream()
                .sorted(Comparator.comparing(ExpenseCategoryMajor::getSortOrder))
                .map(cat -> {
                    Map<String, Object> categoryMap = new HashMap<>();
                    categoryMap.put("id", cat.getId());
                    categoryMap.put("name", cat.getName());
                    categoryMap.put("icon", cat.getIcon());
                    categoryMap.put("code", cat.getCode());
                    categoryMap.put("color", cat.getColor());
                    return categoryMap;
                })
                .collect(Collectors.toList());

        // 5. 构建数据行（每年一行）
        List<Map<String, Object>> rows = new ArrayList<>();

        for (int i = 0; i < years.size(); i++) {
            Integer currentYear = years.get(i);
            Integer previousYear = i < years.size() - 1 ? years.get(i + 1) : null;

            Map<String, Object> row = new HashMap<>();
            row.put("year", currentYear);

            // 该年总计数据（major_category_id IS NULL 表示总计）
            AnnualExpenseSummary totalSummary = allSummaries.stream()
                    .filter(s -> s.getSummaryYear().equals(currentYear) && s.getMajorCategoryId() == null)
                    .findFirst()
                    .orElse(null);

            // 上一年总计数据（用于计算同比）
            AnnualExpenseSummary previousTotalSummary = null;
            if (previousYear != null) {
                previousTotalSummary = allSummaries.stream()
                        .filter(s -> s.getSummaryYear().equals(previousYear) && s.getMajorCategoryId() == null)
                        .findFirst()
                        .orElse(null);
            }

            // 构建各大类数据
            Map<String, Map<String, Object>> categoryDataMap = new HashMap<>();
            for (ExpenseCategoryMajor category : majorCategories) {
                AnnualExpenseSummary currentCategorySummary = allSummaries.stream()
                        .filter(s -> s.getSummaryYear().equals(currentYear) &&
                                    s.getMajorCategoryId() != null &&
                                    s.getMajorCategoryId().equals(category.getId()))
                        .findFirst()
                        .orElse(null);

                AnnualExpenseSummary previousCategorySummary = null;
                if (previousYear != null) {
                    previousCategorySummary = allSummaries.stream()
                            .filter(s -> s.getSummaryYear().equals(previousYear) &&
                                        s.getMajorCategoryId() != null &&
                                        s.getMajorCategoryId().equals(category.getId()))
                            .findFirst()
                            .orElse(null);
                }

                Map<String, Object> categoryData = new HashMap<>();

                if (currentCategorySummary != null) {
                    categoryData.put("actualExpense", currentCategorySummary.getActualExpenseAmount());
                    categoryData.put("baseExpense", currentCategorySummary.getBaseExpenseAmount());
                    categoryData.put("specialExpense", currentCategorySummary.getSpecialExpenseAmount());
                    categoryData.put("specialExpenseDetails", currentCategorySummary.getSpecialExpenseDetails());
                    categoryData.put("assetAdjustment", currentCategorySummary.getAssetAdjustment());
                    categoryData.put("liabilityAdjustment", currentCategorySummary.getLiabilityAdjustment());

                    // 计算同比
                    if (previousCategorySummary != null &&
                        previousCategorySummary.getActualExpenseAmount() != null &&
                        previousCategorySummary.getActualExpenseAmount().compareTo(BigDecimal.ZERO) != 0) {

                        BigDecimal actualChange = currentCategorySummary.getActualExpenseAmount()
                                .subtract(previousCategorySummary.getActualExpenseAmount());
                        BigDecimal actualChangePct = actualChange
                                .divide(previousCategorySummary.getActualExpenseAmount(), 4, BigDecimal.ROUND_HALF_UP)
                                .multiply(new BigDecimal("100"));

                        categoryData.put("actualChangePct", actualChangePct);

                        // 基础支出同比：检查除数是否为零
                        if (previousCategorySummary.getBaseExpenseAmount() != null &&
                            previousCategorySummary.getBaseExpenseAmount().compareTo(BigDecimal.ZERO) != 0) {
                            BigDecimal baseChange = currentCategorySummary.getBaseExpenseAmount()
                                    .subtract(previousCategorySummary.getBaseExpenseAmount());
                            BigDecimal baseChangePct = baseChange
                                    .divide(previousCategorySummary.getBaseExpenseAmount(), 4, BigDecimal.ROUND_HALF_UP)
                                    .multiply(new BigDecimal("100"));
                            categoryData.put("baseChangePct", baseChangePct);
                        } else {
                            categoryData.put("baseChangePct", null);
                        }
                    } else {
                        categoryData.put("actualChangePct", null);
                        categoryData.put("baseChangePct", null);
                    }
                } else {
                    categoryData.put("actualExpense", BigDecimal.ZERO);
                    categoryData.put("baseExpense", BigDecimal.ZERO);
                    categoryData.put("specialExpense", BigDecimal.ZERO);
                    categoryData.put("specialExpenseDetails", null);
                    categoryData.put("assetAdjustment", BigDecimal.ZERO);
                    categoryData.put("liabilityAdjustment", BigDecimal.ZERO);
                    categoryData.put("actualChangePct", null);
                    categoryData.put("baseChangePct", null);
                }

                categoryDataMap.put(category.getCode(), categoryData);
            }

            row.put("categoryData", categoryDataMap);

            // 总计数据
            Map<String, Object> totalData = new HashMap<>();
            if (totalSummary != null) {
                totalData.put("actualExpense", totalSummary.getActualExpenseAmount());
                totalData.put("baseExpense", totalSummary.getBaseExpenseAmount());
                totalData.put("specialExpense", totalSummary.getSpecialExpenseAmount());
                totalData.put("assetAdjustment", totalSummary.getAssetAdjustment());
                totalData.put("liabilityAdjustment", totalSummary.getLiabilityAdjustment());
                totalData.put("adjustmentDetails", totalSummary.getAdjustmentDetails());

                if (previousTotalSummary != null &&
                    previousTotalSummary.getActualExpenseAmount() != null &&
                    previousTotalSummary.getActualExpenseAmount().compareTo(BigDecimal.ZERO) != 0) {

                    BigDecimal actualChange = totalSummary.getActualExpenseAmount()
                            .subtract(previousTotalSummary.getActualExpenseAmount());
                    BigDecimal actualChangePct = actualChange
                            .divide(previousTotalSummary.getActualExpenseAmount(), 4, BigDecimal.ROUND_HALF_UP)
                            .multiply(new BigDecimal("100"));

                    totalData.put("actualChangePct", actualChangePct);

                    // 基础支出同比：检查除数是否为零
                    if (previousTotalSummary.getBaseExpenseAmount() != null &&
                        previousTotalSummary.getBaseExpenseAmount().compareTo(BigDecimal.ZERO) != 0) {
                        BigDecimal baseChange = totalSummary.getBaseExpenseAmount()
                                .subtract(previousTotalSummary.getBaseExpenseAmount());
                        BigDecimal baseChangePct = baseChange
                                .divide(previousTotalSummary.getBaseExpenseAmount(), 4, BigDecimal.ROUND_HALF_UP)
                                .multiply(new BigDecimal("100"));
                        totalData.put("baseChangePct", baseChangePct);
                    } else {
                        totalData.put("baseChangePct", null);
                    }
                } else {
                    totalData.put("actualChangePct", null);
                    totalData.put("baseChangePct", null);
                }
            } else {
                totalData.put("actualExpense", BigDecimal.ZERO);
                totalData.put("baseExpense", BigDecimal.ZERO);
                totalData.put("specialExpense", BigDecimal.ZERO);
                totalData.put("assetAdjustment", BigDecimal.ZERO);
                totalData.put("liabilityAdjustment", BigDecimal.ZERO);
                totalData.put("adjustmentDetails", null);
                totalData.put("actualChangePct", null);
                totalData.put("baseChangePct", null);
            }

            row.put("total", totalData);
            rows.add(row);
        }

        // 6. 组装结果
        Map<String, Object> result = new HashMap<>();
        result.put("years", years);
        result.put("categories", categories);
        result.put("rows", rows);
        result.put("currency", currency);

        return result;
    }
}
