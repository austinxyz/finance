package com.finance.app.controller.expense;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.finance.app.controller.ExpenseDetailController;
import com.finance.app.model.ExpenseDetailRecord;
import com.finance.app.security.AuthHelper;
import com.finance.app.service.PeriodDetailStatus;
import com.finance.app.service.expense.ExpenseDetailService;
import com.finance.app.service.expense.ImportDetailResult;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

// addFilters = false：这里要测的是 controller 的 HTTP 契约，不是过滤链。
// 鉴权由 AuthHelper 承担，下面逐个用例对它打桩。
@WebMvcTest(ExpenseDetailController.class)
@AutoConfigureMockMvc(addFilters = false)
@DisplayName("ExpenseDetailController — HTTP 契约")
class ExpenseDetailControllerTest {

    private static final String AUTH = "Bearer token";
    private static final Long FAMILY = 1L;
    private static final Long USER = 42L;

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;

    @MockBean private ExpenseDetailService detailService;
    @MockBean private AuthHelper authHelper;

    private void givenAuthenticated() {
        when(authHelper.getAuthorizedFamilyId(eq(AUTH), any())).thenReturn(FAMILY);
        when(authHelper.getUserIdFromAuth(AUTH)).thenReturn(USER);
    }

    // ============ 批量推送 ============

    @Test
    @DisplayName("批量推送应该把服务端的新增/跳过计数原样回报")
    void batchReturnsServerSideCounts() throws Exception {
        // Given — 跳过数只有库里知道，客户端推不出来
        givenAuthenticated();
        ExpenseDetailRecord skippedRow = new ExpenseDetailRecord();
        skippedRow.setId(7L);
        skippedRow.setSourceHash("h1");
        skippedRow.setOccurrence(1);
        skippedRow.setDescription("SAMPLE VALLEY HIGH SCH");
        when(detailService.importDetails(eq(FAMILY), eq("2026-12"), anyList(), eq(USER)))
            .thenReturn(new ImportDetailResult(2, 1, 1, 0, List.of(skippedRow)));

        Map<String, Object> body = Map.of(
            "familyId", FAMILY,
            "expensePeriod", "2026-12",
            "details", List.of(Map.of(
                "txnDate", "2026-12-03",
                "minorCategoryId", 67,
                "amount", new BigDecimal("84.12"),
                "currency", "USD",
                "source", "chase_checking",
                "sourceHash", "h2",
                "occurrence", 1)));

        mockMvc.perform(post("/expenses/details/batch")
                .header("Authorization", AUTH)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data.inserted").value(2))
            .andExpect(jsonPath("$.data.updated").value(1))
            .andExpect(jsonPath("$.data.skipped").value(1))
            .andExpect(jsonPath("$.data.skippedRows[0].description").value("SAMPLE VALLEY HIGH SCH"));
    }

    @Test
    @DisplayName("负金额的明细应该被接受 —— 退款不能被挡在门外")
    void batchAcceptsNegativeAmounts() throws Exception {
        givenAuthenticated();
        when(detailService.importDetails(any(), any(), anyList(), any()))
            .thenReturn(new ImportDetailResult(1, 0, 0, 0, List.of()));

        Map<String, Object> body = Map.of(
            "familyId", FAMILY,
            "expensePeriod", "2026-12",
            "details", List.of(Map.of(
                "txnDate", "2026-12-09",
                "minorCategoryId", 70,
                "amount", new BigDecimal("-32.50"),
                "currency", "USD",
                "source", "chase_credit",
                "sourceHash", "h9",
                "occurrence", 1)));

        mockMvc.perform(post("/expenses/details/batch")
                .header("Authorization", AUTH)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.success").value(true));
    }

    @Test
    @DisplayName("缺 familyId 应该在校验阶段就被拒")
    void batchRejectsMissingFamilyId() throws Exception {
        // @Valid 在 controller 方法体之前执行 —— 「服务端会覆盖」不等于「可以不传」
        Map<String, Object> body = Map.of(
            "expensePeriod", "2026-12",
            "details", List.of(Map.of(
                "txnDate", "2026-12-03", "minorCategoryId", 67,
                "amount", new BigDecimal("84.12"), "currency", "USD",
                "source", "chase_checking", "sourceHash", "h2", "occurrence", 1)));

        mockMvc.perform(post("/expenses/details/batch")
                .header("Authorization", AUTH)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)))
            .andExpect(status().isBadRequest());

        verifyNoInteractions(detailService);
    }

    @Test
    @DisplayName("缺 Authorization 头应该被拒，且不触碰服务")
    void batchRejectsMissingAuth() throws Exception {
        when(authHelper.getAuthorizedFamilyId(isNull(), any()))
            .thenThrow(new com.finance.app.exception.UnauthorizedException("未提供认证Token"));

        Map<String, Object> body = Map.of(
            "familyId", FAMILY,
            "expensePeriod", "2026-12",
            "details", List.of(Map.of(
                "txnDate", "2026-12-03", "minorCategoryId", 67,
                "amount", new BigDecimal("84.12"), "currency", "USD",
                "source", "chase_checking", "sourceHash", "h2", "occurrence", 1)));

        mockMvc.perform(post("/expenses/details/batch")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)))
            .andExpect(status().isUnauthorized());

        verify(detailService, never()).importDetails(any(), any(), anyList(), any());
    }

    // ============ 查询 ============

    @Test
    @DisplayName("查询应该返回 {success, data} 形状")
    void searchReturnsEnvelope() throws Exception {
        givenAuthenticated();
        when(detailService.search(eq(FAMILY), any(), any(), any(), any(), any(), any(), any(), any(), anyInt(), anyInt()))
            .thenReturn(org.springframework.data.domain.Page.empty());

        mockMvc.perform(get("/expenses/details")
                .header("Authorization", AUTH)
                .param("period", "2026-12"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data").exists());
    }

    // ============ 期间状态 ============

    @Test
    @DisplayName("期间状态应该把三态如实返回")
    void periodStatusReturnsThreeStates() throws Exception {
        givenAuthenticated();
        when(detailService.getPeriodStatus(FAMILY, "2024-06"))
            .thenReturn(PeriodDetailStatus.NEVER_IMPORTED);

        mockMvc.perform(get("/expenses/details/period-status")
                .header("Authorization", AUTH)
                .param("period", "2024-06"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.status").value("NEVER_IMPORTED"));
    }

    // ============ 强制重建 ============

    @Test
    @DisplayName("重建前应该能取到将被丢弃的手工改动清单")
    void rebuildPreviewListsLosses() throws Exception {
        givenAuthenticated();
        ExpenseDetailRecord edited = new ExpenseDetailRecord();
        edited.setId(2L);
        edited.setDescription("CHECK 146");
        edited.setAmount(new BigDecimal("10000.00"));
        edited.setTxnDate(LocalDate.of(2026, 12, 14));
        when(detailService.previewRebuildLosses(FAMILY, "2026-12")).thenReturn(List.of(edited));

        mockMvc.perform(get("/expenses/details/rebuild-preview")
                .header("Authorization", AUTH)
                .param("period", "2026-12"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.manualEditCount").value(1))
            .andExpect(jsonPath("$.data.losses[0].description").value("CHECK 146"));
    }

    @Test
    @DisplayName("重建没有回显期间时应该 400，且不触碰服务")
    void rebuildRejectsMissingConfirmation() throws Exception {
        givenAuthenticated();

        Map<String, Object> body = Map.of(
            "familyId", FAMILY, "expensePeriod", "2026-12", "confirmedPeriod", "");

        mockMvc.perform(post("/expenses/details/rebuild")
                .header("Authorization", AUTH)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)))
            .andExpect(status().isBadRequest());

        verify(detailService, never()).forceRebuildPeriod(any(), any(), any(), any(), any());
    }

    // ============ 手工增删改 ============

    @Test
    @DisplayName("删除明细应该把操作者从 token 推导，不从请求体取")
    void deleteDerivesOperatorFromToken() throws Exception {
        givenAuthenticated();

        mockMvc.perform(delete("/expenses/details/5")
                .header("Authorization", AUTH))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.success").value(true));

        verify(detailService).deleteDetail(5L, FAMILY, USER);
    }

    // ============ 越权 ============

    @Test
    @DisplayName("改别家的明细应该 403，而不是悄悄改掉")
    void updateRefusesCrossFamilyRow() throws Exception {
        // Given — 调用方属于 family 1，目标明细属于 family 2。
        // 只按 id 取行、不比对家庭的话，任何有效 token 都能改任意一行。
        givenAuthenticated();
        when(detailService.updateDetail(eq(9L), eq(FAMILY), any(), any(), any(), any(), any(), eq(USER)))
            .thenThrow(new com.finance.app.exception.ForbiddenException("无权访问其他家庭的明细"));

        mockMvc.perform(put("/expenses/details/9")
                .header("Authorization", AUTH)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"amount\": 1.00}"))
            .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("删别家的明细应该 403")
    void deleteRefusesCrossFamilyRow() throws Exception {
        givenAuthenticated();
        doThrow(new com.finance.app.exception.ForbiddenException("无权访问其他家庭的明细"))
            .when(detailService).deleteDetail(9L, FAMILY, USER);

        mockMvc.perform(delete("/expenses/details/9").header("Authorization", AUTH))
            .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("改明细时必须把已认证的家庭传给服务，不能只传用户")
    void updatePassesAuthorizedFamilyToService() throws Exception {
        givenAuthenticated();
        ExpenseDetailRecord saved = new ExpenseDetailRecord();
        saved.setId(5L);
        saved.setMinorCategoryId(82L);
        when(detailService.updateDetail(eq(5L), eq(FAMILY), eq(82L), any(), any(), any(), any(), eq(USER)))
            .thenReturn(saved);

        mockMvc.perform(put("/expenses/details/5")
                .header("Authorization", AUTH)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"minorCategoryId\": 82}"))
            .andExpect(status().isOk());

        verify(detailService).updateDetail(eq(5L), eq(FAMILY), eq(82L), any(), any(), any(), any(), eq(USER));
    }

    // ============ 默认范围 ============

    @Test
    @DisplayName("不传期间时应该默认只查当月，而不是全表")
    void searchDefaultsToCurrentPeriod() throws Exception {
        // 明细表的行数远超其余任何表，一次无界查询就是一次全表扫描
        givenAuthenticated();
        when(detailService.search(any(), any(), any(), any(), any(), any(), any(), any(), any(), anyInt(), anyInt()))
            .thenReturn(org.springframework.data.domain.Page.empty());

        mockMvc.perform(get("/expenses/details").header("Authorization", AUTH))
            .andExpect(status().isOk());

        String currentPeriod = java.time.YearMonth.now().toString();
        verify(detailService).search(eq(FAMILY), eq(currentPeriod), any(), any(), any(), any(),
            any(), any(), any(), eq(0), eq(50));
    }

    @Test
    @DisplayName("显式要求跨期间查询时应该照办")
    void searchHonoursExplicitAllPeriods() throws Exception {
        givenAuthenticated();
        when(detailService.search(any(), any(), any(), any(), any(), any(), any(), any(), any(), anyInt(), anyInt()))
            .thenReturn(org.springframework.data.domain.Page.empty());

        mockMvc.perform(get("/expenses/details")
                .header("Authorization", AUTH)
                .param("allPeriods", "true"))
            .andExpect(status().isOk());

        verify(detailService).search(eq(FAMILY), isNull(), any(), any(), any(), any(),
            any(), any(), any(), eq(0), eq(50));
    }

    @Test
    @DisplayName("请求超大页时应该回报实际生效的页大小，而不是请求值")
    void searchReportsEffectivePageSize() throws Exception {
        // 原样回显会让调用方以为自己要的 500 条生效了
        givenAuthenticated();
        when(detailService.search(any(), any(), any(), any(), any(), any(), any(), any(), any(), anyInt(), anyInt()))
            .thenReturn(new org.springframework.data.domain.PageImpl<>(
                java.util.List.of(),
                org.springframework.data.domain.PageRequest.of(0, 200),
                0));

        mockMvc.perform(get("/expenses/details")
                .header("Authorization", AUTH)
                .param("size", "500"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.size").value(200));
    }
}
