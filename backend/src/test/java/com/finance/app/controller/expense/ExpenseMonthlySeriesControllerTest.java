package com.finance.app.controller.expense;

import com.finance.app.controller.ExpenseAnalysisController;
import com.finance.app.security.AuthHelper;
import com.finance.app.service.expense.ExpenseAnalysisService;
import com.finance.app.service.expense.MonthlySeriesResult;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.util.List;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(ExpenseAnalysisController.class)
@AutoConfigureMockMvc(addFilters = false)
@DisplayName("月度多序列端点")
class ExpenseMonthlySeriesControllerTest {

    private static final String AUTH = "Bearer token";

    @Autowired private MockMvc mockMvc;
    @MockBean private ExpenseAnalysisService expenseAnalysisService;
    @MockBean private AuthHelper authHelper;

    @Test
    @DisplayName("应该返回 {success, data} 形状，并把序列原样带出")
    void returnsEnvelopeWithSeries() throws Exception {
        when(authHelper.getAuthorizedFamilyId(eq(AUTH), any())).thenReturn(1L);
        when(expenseAnalysisService.getMonthlySeries(any())).thenReturn(
            new MonthlySeriesResult(
                List.of("2026-01", "2026-02"), "USD",
                List.of(new MonthlySeriesResult.Series(
                    "TOTAL", "月总支出",
                    List.of(new BigDecimal("100.00"), new BigDecimal("200.00")),
                    new BigDecimal("300.00"), new BigDecimal("150.00"),
                    "2026-02", new BigDecimal("200.00")))));

        mockMvc.perform(get("/expenses/analysis/monthly-series")
                .header("Authorization", AUTH)
                .param("startPeriod", "2026-01")
                .param("endPeriod", "2026-02")
                .param("series", "TOTAL"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data.currency").value("USD"))
            .andExpect(jsonPath("$.data.series[0].key").value("TOTAL"))
            .andExpect(jsonPath("$.data.series[0].peakPeriod").value("2026-02"));
    }

    @Test
    @DisplayName("缺 Authorization 应该 401，且不触碰服务")
    void rejectsMissingAuth() throws Exception {
        when(authHelper.getAuthorizedFamilyId(isNull(), any()))
            .thenThrow(new com.finance.app.exception.UnauthorizedException("未提供认证Token"));

        mockMvc.perform(get("/expenses/analysis/monthly-series")
                .param("startPeriod", "2026-01")
                .param("endPeriod", "2026-02")
                .param("series", "TOTAL"))
            .andExpect(status().isUnauthorized());

        verify(expenseAnalysisService, never()).getMonthlySeries(any());
    }

    @Test
    @DisplayName("按年模式应该展开成该年 1-12 月")
    void yearModeExpandsToTwelveMonths() throws Exception {
        when(authHelper.getAuthorizedFamilyId(eq(AUTH), any())).thenReturn(1L);
        when(expenseAnalysisService.getMonthlySeries(any())).thenReturn(
            new MonthlySeriesResult(List.of(), "USD", List.of()));

        mockMvc.perform(get("/expenses/analysis/monthly-series")
                .header("Authorization", AUTH)
                .param("year", "2026")
                .param("series", "TOTAL"))
            .andExpect(status().isOk());

        verify(expenseAnalysisService).getMonthlySeries(argThat(
            r -> "2026-01".equals(r.startPeriod()) && "2026-12".equals(r.endPeriod())));
    }
}
