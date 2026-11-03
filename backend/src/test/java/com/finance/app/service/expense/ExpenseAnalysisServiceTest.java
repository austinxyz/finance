package com.finance.app.service.expense;

import com.finance.app.model.AnnualExpenseSummary;
import com.finance.app.model.ExchangeRate;
import com.finance.app.model.ExpenseCategoryMajor;
import com.finance.app.repository.AnnualExpenseSummaryRepository;
import com.finance.app.repository.ExchangeRateRepository;
import com.finance.app.repository.ExpenseCategoryMajorRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("ExpenseAnalysisService - 大类年度趋势")
class ExpenseAnalysisServiceTest {

    @Mock
    private ExpenseCategoryMajorRepository majorCategoryRepository;

    @Mock
    private AnnualExpenseSummaryRepository annualExpenseSummaryRepository;

    @Mock
    private ExchangeRateRepository exchangeRateRepository;

    @InjectMocks
    private ExpenseAnalysisService service;

    private static ExpenseCategoryMajor major(long id, String code, String name) {
        ExpenseCategoryMajor m = new ExpenseCategoryMajor();
        m.setId(id);
        m.setCode(code);
        m.setName(name);
        return m;
    }

    private static AnnualExpenseSummary summary(int year, long majorId, String currency,
                                                String base, String actual) {
        AnnualExpenseSummary s = new AnnualExpenseSummary();
        s.setFamilyId(1L);
        s.setSummaryYear(year);
        s.setMajorCategoryId(majorId);
        s.setCurrency(currency);
        s.setBaseExpenseAmount(new BigDecimal(base));
        s.setActualExpenseAmount(new BigDecimal(actual));
        return s;
    }

    private static ExchangeRate rate(String currency, String rateToUsd) {
        ExchangeRate r = new ExchangeRate();
        r.setCurrency(currency);
        r.setRateToUsd(new BigDecimal(rateToUsd));
        r.setEffectiveDate(LocalDate.of(2026, 1, 1));
        r.setIsActive(true);
        return r;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> yearly(Map<String, Object> category) {
        return (List<Map<String, Object>>) category.get("yearlyData");
    }

    @Test
    @DisplayName("currency=USD 时只统计 USD 记录")
    void usdOnly() {
        when(majorCategoryRepository.findAll()).thenReturn(List.of(major(1L, "HOUSING", "住")));
        when(annualExpenseSummaryRepository.findByFamilyIdAndMajorCategoryIdNot(1L, 0L))
                .thenReturn(List.of(
                        summary(2026, 1L, "USD", "100", "100"),
                        summary(2026, 1L, "CNY", "700", "700")));

        List<Map<String, Object>> result = service.getAnnualCategoryTrend(1L, 5, "USD");

        assertEquals(1, result.size());
        assertEquals(0, new BigDecimal("100")
                .compareTo((BigDecimal) yearly(result.get(0)).get(0).get("baseExpense")));
    }

    @Test
    @DisplayName("currency=All 时折算各币种为 USD 并相加，不返回空列表")
    void allCurrenciesConvertedAndSummed() {
        when(majorCategoryRepository.findAll()).thenReturn(List.of(major(1L, "HOUSING", "住")));
        when(annualExpenseSummaryRepository.findByFamilyIdAndMajorCategoryIdNot(1L, 0L))
                .thenReturn(List.of(
                        summary(2026, 1L, "USD", "100", "120"),
                        summary(2026, 1L, "CNY", "700", "700")));
        when(exchangeRateRepository.findByIsActiveTrueOrderByEffectiveDateDesc())
                .thenReturn(List.of(rate("CNY", "0.1495")));

        List<Map<String, Object>> result = service.getAnnualCategoryTrend(1L, 5, "All");

        assertEquals(1, result.size(), "All 不应返回空列表");
        List<Map<String, Object>> years = yearly(result.get(0));
        assertEquals(1, years.size(), "同一年的多币种记录应合并为一个数据点");
        // 100 USD + 700 CNY * 0.1495 = 204.65
        assertEquals(0, new BigDecimal("204.65")
                        .compareTo((BigDecimal) years.get(0).get("baseExpense")),
                "baseExpense 应为折算后的合计");
        // 120 USD + 700 CNY * 0.1495 = 224.65
        assertEquals(0, new BigDecimal("224.65")
                        .compareTo((BigDecimal) years.get(0).get("actualExpense")),
                "actualExpense 应为折算后的合计");
        assertEquals("USD", result.get(0).get("currency"), "All 的展示货币为 USD");
    }
}
