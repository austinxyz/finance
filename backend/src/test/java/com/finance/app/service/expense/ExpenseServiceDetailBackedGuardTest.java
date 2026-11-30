package com.finance.app.service.expense;

import com.finance.app.dto.expense.BatchExpenseRecordRequest;
import com.finance.app.repository.ExchangeRateRepository;
import com.finance.app.repository.ExpenseCategoryMajorRepository;
import com.finance.app.repository.ExpenseCategoryMinorRepository;
import com.finance.app.repository.ExpensePeriodImportStateRepository;
import com.finance.app.repository.ExpenseRecordRepository;
import com.finance.app.service.DataProtectionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;

/**
 * 已由明细接管的期间，不能再走旧的聚合写入路径。
 *
 * <p>否则「聚合 = 明细聚合」这条不变量会被绕过：有人在界面上直接改了某个月的
 * 分类金额，下一次重算又把它改回去，中间那段时间显示的数字没有任何明细支撑，
 * 而且两边都不会报错。
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("ExpenseService — 已接管期间的写入闸门")
class ExpenseServiceDetailBackedGuardTest {

    @Mock
    private ExpensePeriodImportStateRepository importStateRepository;

    @InjectMocks
    private DetailBackedPeriodGuard guard;

    // 批量保存那条用例要走真正的服务方法，所以这里装一套 ExpenseService。
    @Mock private ExpenseCategoryMajorRepository majorCategoryRepository;
    @Mock private ExpenseCategoryMinorRepository minorCategoryRepository;
    @Mock private ExpenseRecordRepository expenseRecordRepository;
    @Mock private ExchangeRateRepository exchangeRateRepository;
    @Mock private DataProtectionService dataProtectionService;

    private ExpenseService expenseService;

    @BeforeEach
    void wireService() {
        expenseService = new ExpenseService(majorCategoryRepository, guard,
                minorCategoryRepository, expenseRecordRepository,
                exchangeRateRepository, dataProtectionService);
    }

    @Test
    @DisplayName("已接管的期间应该拒绝聚合写入，并指路到明细")
    void rejectsAggregateWriteOnDetailBackedPeriod() {
        when(importStateRepository.existsByFamilyIdAndExpensePeriod(1L, "2026-12")).thenReturn(true);

        IllegalStateException e = assertThrows(IllegalStateException.class,
            () -> guard.requireNotDetailBacked(1L, "2026-12", "批量保存开支记录"));

        assertTrue(e.getMessage().contains("2026-12"), "应点名期间，实际: " + e.getMessage());
        assertTrue(e.getMessage().contains("明细"), "应指路到明细，实际: " + e.getMessage());
    }

    @Test
    @DisplayName("未接管的期间应该照常放行 —— 历史数据仍靠手工维护")
    void allowsAggregateWriteOnNonBackedPeriod() {
        when(importStateRepository.existsByFamilyIdAndExpensePeriod(1L, "2024-06")).thenReturn(false);

        assertDoesNotThrow(() -> guard.requireNotDetailBacked(1L, "2024-06", "批量保存开支记录"));
    }

    @Test
    @DisplayName("期间为空时不应该抛空指针")
    void nullPeriodIsNotAnError() {
        assertDoesNotThrow(() -> guard.requireNotDetailBacked(1L, null, "批量保存开支记录"));
    }

    @Test
    @DisplayName("批量保存真的会过闸门 —— 调的是 ExpenseService，不是闸门本身")
    void batchSaveExpenseRecordsGoesThroughTheGuard() {
        // 三个写入路径里，批量保存是最容易被当成「只是填个表」的那个 ——
        // 它恰恰是批量更新页背后的接口，不挡住它，整月的派生数字都能被覆盖。
        //
        // 直接断言 guard.requireNotDetailBacked 抛错，证明的只是闸门会抛错，
        // 不是 batchSaveExpenseRecords 会去调它 —— 把那行调用删掉，
        // 那种测试照样全绿。所以这里走真正的服务方法。
        when(importStateRepository.existsByFamilyIdAndExpensePeriod(1L, "2026-12")).thenReturn(true);

        BatchExpenseRecordRequest request = new BatchExpenseRecordRequest();
        request.setFamilyId(1L);
        request.setExpensePeriod("2026-12");
        request.setRecords(List.of());

        IllegalStateException e = assertThrows(IllegalStateException.class,
            () -> expenseService.batchSaveExpenseRecords(request));

        assertTrue(e.getMessage().contains("2026-12"), "应点名期间，实际: " + e.getMessage());
        // 闸门必须在任何写入之前拦住 —— 拦在中途会留下半批记录
        verifyNoInteractions(expenseRecordRepository);
    }
}
