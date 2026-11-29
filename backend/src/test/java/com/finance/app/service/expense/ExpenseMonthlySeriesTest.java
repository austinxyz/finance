package com.finance.app.service.expense;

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
import com.finance.app.service.expense.MonthlySeriesRequest;
import com.finance.app.service.expense.MonthlySeriesResult;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("ExpenseAnalysisService — 月度多序列")
class ExpenseMonthlySeriesTest {

    private static final Long FAMILY = 1L;

    @Mock private ExpenseRecordRepository expenseRecordRepository;
    @Mock private ExpenseCategoryMajorRepository majorCategoryRepository;
    @Mock private ExpenseBudgetRepository expenseBudgetRepository;
    @Mock private ExpenseCategoryMinorRepository minorCategoryRepository;
    @Mock private ExchangeRateRepository exchangeRateRepository;
    @Mock private AnnualExpenseSummaryRepository annualExpenseSummaryRepository;
    @Mock private ExchangeRateService exchangeRateService;

    @InjectMocks private ExpenseAnalysisService service;

    // ============ fixtures ============

    private static ExpenseCategoryMajor majorCat(long id, String name) {
        ExpenseCategoryMajor m = new ExpenseCategoryMajor();
        m.setId(id);
        m.setName(name);
        return m;
    }

    private static ExpenseCategoryMinor minorCat(long id, String name) {
        ExpenseCategoryMinor m = new ExpenseCategoryMinor();
        m.setId(id);
        m.setName(name);
        return m;
    }

    private ExpenseRecord record(String period, Long minorId, Long majorId,
                                 String amount, String currency, String expenseType) {
        ExpenseRecord r = new ExpenseRecord();
        r.setFamilyId(FAMILY);
        r.setExpensePeriod(period);
        r.setMinorCategoryId(minorId);
        r.setMajorCategoryId(majorId);
        r.setAmount(new BigDecimal(amount));
        r.setCurrency(currency);
        r.setExpenseType(expenseType);
        return r;
    }

    private Map<String, List<BigDecimal>> byKey(MonthlySeriesResult result) {
        return result.series().stream().collect(Collectors.toMap(
            MonthlySeriesResult.Series::key, MonthlySeriesResult.Series::values));
    }

    // ============ 多序列一次返回 ============

    @Test
    @DisplayName("四条线应该在一次请求里全部返回")
    void returnsEverySelectedSeriesInOneCall() {
        when(majorCategoryRepository.findById(20L)).thenReturn(Optional.of(majorCat(20L, "住")));
        // 前端切换某条线的显隐不得触发重新查询，所以首次响应必须是完整的
        when(expenseRecordRepository.findByFamilyIdAndPeriodRange(FAMILY, "2026-01", "2026-02"))
            .thenReturn(List.of(
                record("2026-01", 67L, 10L, "100.00", "USD", "FIXED_DAILY"),
                record("2026-01", 84L, 20L, "3408.81", "USD", "LARGE_IRREGULAR"),
                record("2026-02", 67L, 10L, "120.00", "USD", "FIXED_DAILY")));

        MonthlySeriesResult result = service.getMonthlySeries(new MonthlySeriesRequest(
            FAMILY, "2026-01", "2026-02", "USD",
            List.of("TOTAL", "FIXED_DAILY", "LARGE_IRREGULAR", "major:20")));

        Map<String, List<BigDecimal>> series = byKey(result);
        assertEquals(4, series.size());
        assertEquals(0, new BigDecimal("3508.81").compareTo(series.get("TOTAL").get(0)));
        assertEquals(0, new BigDecimal("100.00").compareTo(series.get("FIXED_DAILY").get(0)));
        assertEquals(0, new BigDecimal("3408.81").compareTo(series.get("LARGE_IRREGULAR").get(0)));
        assertEquals(0, new BigDecimal("3408.81").compareTo(series.get("major:20").get(0)));
    }

    @Test
    @DisplayName("某月某条线没有数据时应该是 0，而不是跳过那个月")
    void missingMonthBecomesZeroRatherThanAGap() {
        // 跳过的话曲线会错位：2026-02 的值被画到 2026-01 的位置上
        when(expenseRecordRepository.findByFamilyIdAndPeriodRange(FAMILY, "2026-01", "2026-03"))
            .thenReturn(List.of(record("2026-02", 67L, 10L, "100.00", "USD", "FIXED_DAILY")));

        MonthlySeriesResult result = service.getMonthlySeries(new MonthlySeriesRequest(
            FAMILY, "2026-01", "2026-03", "USD", List.of("TOTAL")));

        assertEquals(List.of("2026-01", "2026-02", "2026-03"), result.periods());
        List<BigDecimal> total = byKey(result).get("TOTAL");
        assertEquals(3, total.size());
        assertEquals(0, BigDecimal.ZERO.compareTo(total.get(0)));
        assertEquals(0, new BigDecimal("100.00").compareTo(total.get(1)));
        assertEquals(0, BigDecimal.ZERO.compareTo(total.get(2)));
    }

    @Test
    @DisplayName("整个区间没有数据时应该返回全零序列，而不是空数组")
    void emptyRangeReturnsZeroesNotAnEmptyArray() {
        // 空数组会让前端以为接口坏了
        when(expenseRecordRepository.findByFamilyIdAndPeriodRange(FAMILY, "2026-01", "2026-02"))
            .thenReturn(List.of());

        MonthlySeriesResult result = service.getMonthlySeries(new MonthlySeriesRequest(
            FAMILY, "2026-01", "2026-02", "USD", List.of("TOTAL")));

        assertEquals(2, result.periods().size());
        assertEquals(List.of(BigDecimal.ZERO, BigDecimal.ZERO), byKey(result).get("TOTAL"));
    }

    // ============ 币种 ============

    @Test
    @DisplayName("All 应该把各币种折算为 USD 相加，不得丢掉人民币")
    void allConvertsAndSumsRatherThanFiltering() {
        // 等值过滤会让 All 匹配不到任何记录，返回空列表，
        // 前端的 v-if 随即把整块图藏掉 —— 2026-11-02 刚发生过一次
        when(expenseRecordRepository.findByFamilyIdAndPeriodRange(FAMILY, "2026-01", "2026-01"))
            .thenReturn(List.of(
                record("2026-01", 67L, 10L, "100.00", "USD", "FIXED_DAILY"),
                record("2026-01", 67L, 10L, "700.00", "CNY", "FIXED_DAILY")));
        when(exchangeRateService.findRate(eq("CNY"), any(LocalDate.class)))
            .thenReturn(Optional.of(new BigDecimal("0.1495")));

        MonthlySeriesResult result = service.getMonthlySeries(new MonthlySeriesRequest(
            FAMILY, "2026-01", "2026-01", "All", List.of("TOTAL")));

        // 100 + 700 * 0.1495 = 204.65
        assertEquals(0, new BigDecimal("204.65").compareTo(byKey(result).get("TOTAL").get(0)));
        assertEquals("USD", result.currency(), "All 时回报的币种标识应为 USD，前端要靠它取货币符号");
    }

    @Test
    @DisplayName("指定单一币种时只统计该币种，不折算")
    void singleCurrencyFiltersWithoutConverting() {
        when(expenseRecordRepository.findByFamilyIdAndPeriodRange(FAMILY, "2026-01", "2026-01"))
            .thenReturn(List.of(
                record("2026-01", 67L, 10L, "100.00", "USD", "FIXED_DAILY"),
                record("2026-01", 67L, 10L, "700.00", "CNY", "FIXED_DAILY")));

        MonthlySeriesResult result = service.getMonthlySeries(new MonthlySeriesRequest(
            FAMILY, "2026-01", "2026-01", "CNY", List.of("TOTAL")));

        assertEquals(0, new BigDecimal("700.00").compareTo(byKey(result).get("TOTAL").get(0)));
        assertEquals("CNY", result.currency());
    }

    // ============ 时间轴 ============

    @Test
    @DisplayName("跨年区间应该连续返回每一个月，不断开不重排")
    void crossYearRangeIsContinuous() {
        when(expenseRecordRepository.findByFamilyIdAndPeriodRange(FAMILY, "2025-11", "2026-02"))
            .thenReturn(List.of());

        MonthlySeriesResult result = service.getMonthlySeries(new MonthlySeriesRequest(
            FAMILY, "2025-11", "2026-02", "USD", List.of("TOTAL")));

        assertEquals(List.of("2025-11", "2025-12", "2026-01", "2026-02"), result.periods());
    }

    @Test
    @DisplayName("起止颠倒应该被拒绝")
    void reversedRangeIsRejected() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
            () -> service.getMonthlySeries(new MonthlySeriesRequest(
                FAMILY, "2026-11", "2025-03", "USD", List.of("TOTAL"))));
        assertTrue(e.getMessage().contains("2026-11"), "错误信息应点名区间，实际: " + e.getMessage());
    }

    // ============ 统计 ============

    @Test
    @DisplayName("月均的除数应该是区间月份数，不是固定 12")
    void averageDividesByRangeLengthNotTwelve() {
        when(expenseRecordRepository.findByFamilyIdAndPeriodRange(FAMILY, "2026-01", "2026-03"))
            .thenReturn(List.of(
                record("2026-01", 67L, 10L, "300.00", "USD", "FIXED_DAILY")));

        MonthlySeriesResult result = service.getMonthlySeries(new MonthlySeriesRequest(
            FAMILY, "2026-01", "2026-03", "USD", List.of("TOTAL")));

        MonthlySeriesResult.Series total = result.series().get(0);
        assertEquals(0, new BigDecimal("300.00").compareTo(total.total()));
        // 300 / 3 = 100，不是 300 / 12 = 25
        assertEquals(0, new BigDecimal("100.00").compareTo(total.average()));
    }

    @Test
    @DisplayName("最高月应该与序列里的最大点一致")
    void peakMatchesTheLargestPoint() {
        when(expenseRecordRepository.findByFamilyIdAndPeriodRange(FAMILY, "2026-01", "2026-03"))
            .thenReturn(List.of(
                record("2026-01", 67L, 10L, "100.00", "USD", "FIXED_DAILY"),
                record("2026-02", 67L, 10L, "500.00", "USD", "FIXED_DAILY"),
                record("2026-03", 67L, 10L, "200.00", "USD", "FIXED_DAILY")));

        MonthlySeriesResult.Series total = service.getMonthlySeries(new MonthlySeriesRequest(
            FAMILY, "2026-01", "2026-03", "USD", List.of("TOTAL"))).series().get(0);

        assertEquals("2026-02", total.peakPeriod());
        assertEquals(0, new BigDecimal("500.00").compareTo(total.peakAmount()));
    }

    // ============ 口径 ============

    @Test
    @DisplayName("日常与大项的口径取自记录上的 expense_type")
    void dailyAndIrregularSplitFollowsExpenseType() {
        when(expenseRecordRepository.findByFamilyIdAndPeriodRange(FAMILY, "2026-01", "2026-01"))
            .thenReturn(List.of(
                record("2026-01", 67L, 10L, "100.00", "USD", "FIXED_DAILY"),
                record("2026-01", 82L, 30L, "280.80", "USD", "LARGE_IRREGULAR")));

        Map<String, List<BigDecimal>> series = byKey(service.getMonthlySeries(
            new MonthlySeriesRequest(FAMILY, "2026-01", "2026-01", "USD",
                List.of("FIXED_DAILY", "LARGE_IRREGULAR"))));

        assertEquals(0, new BigDecimal("100.00").compareTo(series.get("FIXED_DAILY").get(0)));
        assertEquals(0, new BigDecimal("280.80").compareTo(series.get("LARGE_IRREGULAR").get(0)));
    }

    @Test
    @DisplayName("勾选的小类应该各成一条线")
    void selectedMinorCategoriesEachGetTheirOwnSeries() {
        when(minorCategoryRepository.findById(67L)).thenReturn(Optional.of(minorCat(67L, "饮食")));
        when(minorCategoryRepository.findById(84L)).thenReturn(Optional.of(minorCat(84L, "租房还贷")));
        when(expenseRecordRepository.findByFamilyIdAndPeriodRange(FAMILY, "2026-01", "2026-01"))
            .thenReturn(List.of(
                record("2026-01", 67L, 10L, "100.00", "USD", "FIXED_DAILY"),
                record("2026-01", 84L, 20L, "3408.81", "USD", "LARGE_IRREGULAR")));

        Map<String, List<BigDecimal>> series = byKey(service.getMonthlySeries(
            new MonthlySeriesRequest(FAMILY, "2026-01", "2026-01", "USD",
                List.of("minor:67", "minor:84"))));

        assertEquals(0, new BigDecimal("100.00").compareTo(series.get("minor:67").get(0)));
        assertEquals(0, new BigDecimal("3408.81").compareTo(series.get("minor:84").get(0)));
    }

    @Test
    @DisplayName("无法识别的序列标识应该被拒绝，而不是悄悄返回一条全零线")
    void unknownSeriesKeyIsRejected() {
        // 悄悄给一条全零线的话，前端会画出一条「这个分类没花钱」的假曲线
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
            () -> service.getMonthlySeries(new MonthlySeriesRequest(
                FAMILY, "2026-01", "2026-01", "USD", List.of("nonsense:1"))));
        assertTrue(e.getMessage().contains("nonsense:1"), "实际: " + e.getMessage());
    }

    @Test
    @DisplayName("缺汇率时必须报错，不能把人民币按 1:1 当成美元")
    void missingRateFailsLoudlyInsteadOfConvertingOneToOne() {
        // ExchangeRateService.getExchangeRate 在查不到汇率时返回 BigDecimal.ONE，
        // 不是 null。照着 null 判断就等于没判断：¥5798.47 会静默变成 $5798.47，
        // 而月度曲线上看不出任何异常。
        when(expenseRecordRepository.findByFamilyIdAndPeriodRange(FAMILY, "2026-01", "2026-01"))
            .thenReturn(List.of(record("2026-01", 84L, 20L, "5798.47", "CNY", "LARGE_IRREGULAR")));
        when(exchangeRateService.findRate(eq("CNY"), any(LocalDate.class)))
            .thenReturn(Optional.empty());

        IllegalStateException e = assertThrows(IllegalStateException.class,
            () -> service.getMonthlySeries(new MonthlySeriesRequest(
                FAMILY, "2026-01", "2026-01", "All", List.of("TOTAL"))));
        assertTrue(e.getMessage().contains("CNY"), "错误信息应点名币种，实际: " + e.getMessage());
    }

    @Test
    @DisplayName("同一币种同一月份的汇率一次请求里只查一次")
    void rateIsLookedUpOncePerCurrencyAndMonth() {
        when(expenseRecordRepository.findByFamilyIdAndPeriodRange(FAMILY, "2026-01", "2026-01"))
            .thenReturn(List.of(
                record("2026-01", 67L, 10L, "100.00", "CNY", "FIXED_DAILY"),
                record("2026-01", 68L, 10L, "200.00", "CNY", "FIXED_DAILY"),
                record("2026-01", 69L, 10L, "300.00", "CNY", "FIXED_DAILY")));
        when(exchangeRateService.findRate(eq("CNY"), any(LocalDate.class)))
            .thenReturn(Optional.of(new BigDecimal("0.1495")));

        service.getMonthlySeries(new MonthlySeriesRequest(
            FAMILY, "2026-01", "2026-01", "All", List.of("TOTAL")));

        // 一个月几百条记录时，逐条查汇率就是几百次往返
        verify(exchangeRateService, times(1)).findRate(eq("CNY"), any(LocalDate.class));
    }

    @Test
    @DisplayName("指向不存在的小类应该被拒绝，而不是画一条全零的假曲线")
    void nonexistentCategoryIdIsRejected() {
        when(minorCategoryRepository.findById(999L)).thenReturn(Optional.empty());

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
            () -> service.getMonthlySeries(new MonthlySeriesRequest(
                FAMILY, "2026-01", "2026-01", "USD", List.of("minor:999"))));
        assertTrue(e.getMessage().contains("999"), "实际: " + e.getMessage());
    }

    @Test
    @DisplayName("跨月时同一币种应该按月各取一次汇率，不能复用上个月的")
    void rateIsNotSharedAcrossMonths() {
        // 只测单月的话，把 period 从缓存键里去掉也照样绿 —— 而那会让 12 月的
        // 开支按 1 月的汇率折算，整条曲线悄悄偏掉。
        LocalDate jan = YearMonth.parse("2026-01").atEndOfMonth();
        LocalDate feb = YearMonth.parse("2026-02").atEndOfMonth();
        when(expenseRecordRepository.findByFamilyIdAndPeriodRange(FAMILY, "2026-01", "2026-02"))
            .thenReturn(List.of(
                record("2026-01", 67L, 10L, "1000.00", "CNY", "FIXED_DAILY"),
                record("2026-02", 67L, 10L, "1000.00", "CNY", "FIXED_DAILY")));
        when(exchangeRateService.findRate("CNY", jan)).thenReturn(Optional.of(new BigDecimal("0.1400")));
        when(exchangeRateService.findRate("CNY", feb)).thenReturn(Optional.of(new BigDecimal("0.1600")));

        List<BigDecimal> total = byKey(service.getMonthlySeries(new MonthlySeriesRequest(
            FAMILY, "2026-01", "2026-02", "All", List.of("TOTAL")))).get("TOTAL");

        assertEquals(0, new BigDecimal("140.00").compareTo(total.get(0)), "1 月应按 0.14 折算");
        assertEquals(0, new BigDecimal("160.00").compareTo(total.get(1)), "2 月应按 0.16 折算");
    }

    @Test
    @DisplayName("指向不存在的大类同样应该被拒绝")
    void nonexistentMajorCategoryIdIsRejected() {
        when(majorCategoryRepository.findById(888L)).thenReturn(Optional.empty());

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
            () -> service.getMonthlySeries(new MonthlySeriesRequest(
                FAMILY, "2026-01", "2026-01", "USD", List.of("major:888"))));
        assertTrue(e.getMessage().contains("888"), "实际: " + e.getMessage());
    }

    @Test
    @DisplayName("月总支出不得读年度汇总里的调整额")
    void totalDoesNotReachIntoAdjustments() {
        // 调整额是年度概念，按月摊出的值没有明细支撑也无法钻取
        when(expenseRecordRepository.findByFamilyIdAndPeriodRange(FAMILY, "2026-01", "2026-01"))
            .thenReturn(List.of(record("2026-01", 67L, 10L, "100.00", "USD", "FIXED_DAILY")));

        service.getMonthlySeries(new MonthlySeriesRequest(
            FAMILY, "2026-01", "2026-01", "USD", List.of("TOTAL")));

        verifyNoInteractions(annualExpenseSummaryRepository);
    }

    // ============ 曲线名称 ============

    @Test
    @DisplayName("大类曲线的名称应该是大类名，不是 major:<id>")
    void majorSeriesIsLabelledWithCategoryName() {
        // 图例和汇总表直接显示服务端给的 label。回填 key 的话，用户看到的是
        // 「major:1」—— 勾选框上明明写着「子女（大类）」，对不上。
        ExpenseCategoryMajor m = new ExpenseCategoryMajor();
        m.setId(1L);
        m.setName("子女");
        when(majorCategoryRepository.findById(1L)).thenReturn(Optional.of(m));
        when(expenseRecordRepository.findByFamilyIdAndPeriodRange(FAMILY, "2026-01", "2026-01"))
            .thenReturn(List.of(record("2026-01", 65L, 1L, "100.00", "USD", "FIXED_DAILY")));

        MonthlySeriesResult result = service.getMonthlySeries(new MonthlySeriesRequest(
            FAMILY, "2026-01", "2026-01", "USD", List.of("major:1")));

        MonthlySeriesResult.Series s = result.series().get(0);
        assertEquals("major:1", s.key(), "key 不变，前端靠它配色和切显隐");
        assertEquals("子女", s.label());
    }

    @Test
    @DisplayName("小类曲线的名称应该是小类名")
    void minorSeriesIsLabelledWithCategoryName() {
        ExpenseCategoryMinor mc = new ExpenseCategoryMinor();
        mc.setId(84L);
        mc.setName("租房还贷");
        when(minorCategoryRepository.findById(84L)).thenReturn(Optional.of(mc));
        when(expenseRecordRepository.findByFamilyIdAndPeriodRange(FAMILY, "2026-01", "2026-01"))
            .thenReturn(List.of(record("2026-01", 84L, 20L, "3408.81", "USD", "LARGE_IRREGULAR")));

        MonthlySeriesResult result = service.getMonthlySeries(new MonthlySeriesRequest(
            FAMILY, "2026-01", "2026-01", "USD", List.of("minor:84")));

        assertEquals("租房还贷", result.series().get(0).label());
    }
}
