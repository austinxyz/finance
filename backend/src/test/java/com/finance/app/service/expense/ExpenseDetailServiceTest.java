package com.finance.app.service.expense;

import com.finance.app.exception.ForbiddenException;
import com.finance.app.model.ExpenseCategoryMinor;
import com.finance.app.model.ExpenseDetailRecord;
import com.finance.app.model.ExpenseRecord;
import com.finance.app.repository.ExpenseCategoryMinorRepository;
import com.finance.app.repository.ExpenseDetailRecordRepository;
import com.finance.app.repository.ExpensePeriodImportStateRepository;
import com.finance.app.repository.ExpenseRecordRepository;
import com.finance.app.service.DataProtectionService;
import com.finance.app.service.DeleteTrace;
import com.finance.app.service.ExchangeRateService;
import com.finance.app.service.PeriodDetailStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("ExpenseDetailService — 明细为准，聚合派生")
class ExpenseDetailServiceTest {

    private static final Long FAMILY = 1L;
    private static final Long USER = 42L;
    private static final String PERIOD = "2026-12";

    @Mock private ExpenseDetailRecordRepository detailRepository;
    @Mock private ExpenseRecordRepository recordRepository;
    @Mock private ExpenseCategoryMinorRepository minorRepository;
    @Mock private ExpensePeriodImportStateRepository importStateRepository;
    @Mock private ExchangeRateService exchangeRateService;
    @Mock private DataProtectionService dataProtectionService;

    @InjectMocks private ExpenseDetailService service;

    // ============ fixtures ============

    private ExpenseDetailRecord detail(Long id, Long minorId, String amount, String currency) {
        ExpenseDetailRecord d = new ExpenseDetailRecord();
        d.setId(id);
        d.setFamilyId(FAMILY);
        d.setUserId(USER);
        d.setExpensePeriod(PERIOD);
        d.setTxnDate(LocalDate.of(2026, 12, 3));
        d.setMajorCategoryId(10L);
        d.setMinorCategoryId(minorId);
        d.setAmount(new BigDecimal(amount));
        d.setCurrency(currency);
        d.setSourceHash("hash" + id);
        d.setOccurrence(1);
        return d;
    }

    private ExpenseCategoryMinor minorOfMajor(Long id, Long majorId) {
        ExpenseCategoryMinor m = new ExpenseCategoryMinor();
        m.setId(id);
        m.setMajorCategoryId(majorId);
        m.setExpenseType("FIXED_DAILY");
        return m;
    }

    private ExpenseCategoryMinor minor(Long id, String expenseType) {
        ExpenseCategoryMinor m = new ExpenseCategoryMinor();
        m.setId(id);
        m.setMajorCategoryId(10L);
        m.setExpenseType(expenseType);
        return m;
    }

    private void givenMinorCategories(Long... ids) {
        for (Long id : ids) {
            when(minorRepository.findById(id)).thenReturn(Optional.of(minor(id, "FIXED_DAILY")));
        }
    }

    /** 导入路径批量取小类，与逐个 findById 是两条不同的查询。 */
    private void givenMinorCategoriesBatch(Long... ids) {
        List<ExpenseCategoryMinor> found = new java.util.ArrayList<>();
        for (Long id : ids) {
            found.add(minor(id, "FIXED_DAILY"));
        }
        when(minorRepository.findAllById(any())).thenReturn(found);
    }

    private ExpenseRecord aggregate(Long minorId, String currency, String amount, boolean derived) {
        ExpenseRecord r = new ExpenseRecord();
        r.setFamilyId(FAMILY);
        r.setExpensePeriod(PERIOD);
        r.setMinorCategoryId(minorId);
        r.setCurrency(currency);
        r.setAmount(new BigDecimal(amount));
        r.setDerived(derived);
        return r;
    }

    /** 捕获写回 expense_records 的聚合行，按 (minorId, currency) 索引 */
    private Map<String, ExpenseRecord> captureAggregates() {
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<ExpenseRecord>> captor = ArgumentCaptor.forClass(List.class);
        verify(recordRepository).saveAll(captor.capture());
        return captor.getValue().stream().collect(Collectors.toMap(
            r -> r.getMinorCategoryId() + "/" + r.getCurrency(), Function.identity()));
    }

    // ============ 3.2 重算 ============

    @Test
    @DisplayName("改一笔明细的分类后，两个小类的聚合各自增减，总和不变")
    void recalculateShiftsAmountBetweenCategoriesKeepingTotal() {
        // Given — 原本 食/饮食(67) 两笔共 $364.92；其中 $280.80 那笔改挂 子女/学费(82)
        givenMinorCategories(67L, 82L);
        when(detailRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(List.of(
            detail(1L, 67L, "84.12", "USD"),
            detail(2L, 82L, "280.80", "USD")));
        when(recordRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(List.of());

        // When
        service.recalculateAggregate(FAMILY, PERIOD);

        // Then
        Map<String, ExpenseRecord> rows = captureAggregates();
        assertEquals(0, new BigDecimal("84.12").compareTo(rows.get("67/USD").getAmount()));
        assertEquals(0, new BigDecimal("280.80").compareTo(rows.get("82/USD").getAmount()));
        BigDecimal total = rows.values().stream()
            .map(ExpenseRecord::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
        assertEquals(0, new BigDecimal("364.92").compareTo(total), "总和不应因重分类而变化");
    }

    @Test
    @DisplayName("退款应该在小类内对冲，聚合可以为负")
    void refundsNetWithinCategoryAndMayGoNegative() {
        // Given — 某小类当期只有一笔退款
        givenMinorCategories(70L);
        when(detailRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(List.of(
            detail(1L, 70L, "-50.00", "USD")));
        when(recordRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(List.of());

        // When
        service.recalculateAggregate(FAMILY, PERIOD);

        // Then — 不得截断为 0
        assertEquals(0, new BigDecimal("-50.00").compareTo(captureAggregates().get("70/USD").getAmount()));
    }

    // ============ 3.4 混合币种 ============

    @Test
    @DisplayName("混合币种应该生成两行，人民币以原币种入库不折算")
    void mixedCurrencyProducesOneRowPerCurrency() {
        // Given — 同一小类 20 笔 USD 合计 $100，外加一笔 CNY ¥2000
        givenMinorCategories(67L);
        when(detailRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(List.of(
            detail(1L, 67L, "100.00", "USD"),
            detail(2L, 67L, "2000.00", "CNY")));
        when(recordRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(List.of());

        // When
        service.recalculateAggregate(FAMILY, PERIOD);

        // Then
        Map<String, ExpenseRecord> rows = captureAggregates();
        assertEquals(2, rows.size(), "两种币种应是两行");
        assertEquals(0, new BigDecimal("100.00").compareTo(rows.get("67/USD").getAmount()));
        assertEquals(0, new BigDecimal("2000.00").compareTo(rows.get("67/CNY").getAmount()),
            "CNY 应以原币种 2000 入库，不在写入时折算");
    }

    @Test
    @DisplayName("聚合写入不应该调用汇率服务 —— 折算属于读侧")
    void recalculateMustNotConvertCurrency() {
        givenMinorCategories(67L);
        when(detailRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(List.of(
            detail(1L, 67L, "2000.00", "CNY")));
        when(recordRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(List.of());

        service.recalculateAggregate(FAMILY, PERIOD);

        verifyNoInteractions(exchangeRateService);
    }

    @Test
    @DisplayName("跨币种求 USD 合计时应该逐条取交易日汇率，不直接相加 amount")
    void totalInUsdConvertsPerRecordAtTransactionDate() {
        // Given — $100 + ¥2000，CNY 当日汇率 0.1495
        LocalDate txnDate = LocalDate.of(2026, 12, 3);
        when(detailRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(List.of(
            detail(1L, 67L, "100.00", "USD"),
            detail(2L, 67L, "2000.00", "CNY")));
        when(exchangeRateService.findRate("CNY", txnDate)).thenReturn(Optional.of(new BigDecimal("0.1495")));

        // When
        BigDecimal total = service.totalInUsd(FAMILY, PERIOD);

        // Then — 100 + 2000*0.1495 = 399.00
        assertEquals(0, new BigDecimal("399.00").compareTo(total), "实际: " + total);
        verify(exchangeRateService).findRate("CNY", txnDate);
    }

    // ============ 3.6 空数据 ============

    @Test
    @DisplayName("某小类最后一笔被删后，它的聚合应该归零而不是保留旧值")
    void aggregateGoesToZeroWhenLastDetailRemoved() {
        // Given — 库里还留着上一轮的 娱乐/娱乐健身(91) $500，本次明细里已经没有它
        givenMinorCategories(67L);
        ExpenseRecord stale = aggregate(91L, "USD", "500.00", true);
        when(detailRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(List.of(
            detail(1L, 67L, "84.12", "USD")));
        when(recordRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(List.of(stale));

        // When
        service.recalculateAggregate(FAMILY, PERIOD);

        // Then — 这正是旧的「只报告不删除」留下无明细支撑数字的那个口子
        assertEquals(0, BigDecimal.ZERO.compareTo(stale.getAmount()),
            "被淘汰的小类应归零，实际: " + stale.getAmount());
    }

    @Test
    @DisplayName("整期没有明细时重算不应该抛异常")
    void recalculateOnEmptyPeriodDoesNotThrow() {
        when(detailRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(List.of());
        when(recordRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(List.of());

        assertDoesNotThrow(() -> service.recalculateAggregate(FAMILY, PERIOD));
    }

    // ============ 3.7 删除走保护策略 ============

    @Test
    @DisplayName("删除明细应该带 DeleteTrace 过保护策略，并在成功后留痕")
    void deleteDetailGoesThroughProtectionWithTrace() {
        // Given
        ExpenseDetailRecord d = detail(1L, 67L, "84.12", "USD");
        when(detailRepository.findById(1L)).thenReturn(Optional.of(d));
        when(detailRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(List.of());
        when(recordRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(List.of());

        // When
        service.deleteDetail(1L, FAMILY, USER);

        // Then — 删除前过策略，删除后留痕
        ArgumentCaptor<DeleteTrace> trace = ArgumentCaptor.forClass(DeleteTrace.class);
        verify(dataProtectionService).validateDeleteOperation(
            eq(FAMILY), any(), anyString(), trace.capture());
        assertEquals(PERIOD, trace.getValue().period());
        assertEquals(USER, trace.getValue().operatorUserId());
        verify(detailRepository).delete(d);
        verify(dataProtectionService).recordExemptDeleteCompleted(
            eq(FAMILY), any(), any(DeleteTrace.class), eq(1));
    }

    @Test
    @DisplayName("删除明细后应该重算当期聚合")
    void deleteDetailTriggersRecalculation() {
        ExpenseDetailRecord d = detail(1L, 67L, "84.12", "USD");
        when(detailRepository.findById(1L)).thenReturn(Optional.of(d));
        when(detailRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(List.of());
        when(recordRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(List.of());

        service.deleteDetail(1L, FAMILY, USER);

        verify(detailRepository).findByFamilyIdAndExpensePeriod(FAMILY, PERIOD);
        verify(recordRepository).saveAll(any());
    }

    // ============ 3.8 期间三态 ============

    @Test
    @DisplayName("从未导入的期间应该返回 NEVER_IMPORTED，而不是「0 笔」")
    void neverImportedPeriodReportsNeverImported() {
        when(importStateRepository.existsByFamilyIdAndExpensePeriod(FAMILY, "2024-06")).thenReturn(false);
        when(detailRepository.existsByFamilyIdAndExpensePeriod(FAMILY, "2024-06")).thenReturn(false);

        assertEquals(PeriodDetailStatus.NEVER_IMPORTED, service.getPeriodStatus(FAMILY, "2024-06"));
    }

    @Test
    @DisplayName("有明细的期间应该返回 HAS_DETAIL")
    void periodWithDetailReportsHasDetail() {
        when(detailRepository.existsByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(true);

        assertEquals(PeriodDetailStatus.HAS_DETAIL, service.getPeriodStatus(FAMILY, PERIOD));
    }

    @Test
    @DisplayName("曾导入但被删空的期间应该与从未导入区分开")
    void importedThenEmptiedIsDistinctFromNeverImported() {
        // Given — 两者明细笔数都是 0，但含义相反：一个该归零，一个该保留手工值
        when(importStateRepository.existsByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(true);
        when(detailRepository.existsByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(false);

        assertEquals(PeriodDetailStatus.IMPORTED_EMPTY, service.getPeriodStatus(FAMILY, PERIOD));
    }

    // ============ 3.10 手工笔 ============

    @Test
    @DisplayName("手工新增的笔不应该有来源哈希")
    void manuallyCreatedDetailHasNoSourceHash() {
        when(importStateRepository.existsByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(true);
        givenMinorCategories(67L);
        when(detailRepository.save(any(ExpenseDetailRecord.class)))
            .thenAnswer(inv -> inv.getArgument(0));
        when(detailRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(List.of());
        when(recordRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(List.of());

        ExpenseDetailRecord input = detail(null, 67L, "2000.00", "CNY");
        input.setSourceHash(null);

        ExpenseDetailRecord saved = service.createManualDetail(input, USER);

        assertNull(saved.getSourceHash(), "手工笔不应有来源哈希，否则会参与导入去重");
        assertEquals("MANUAL", saved.getSource());
    }

    @Test
    @DisplayName("修改一笔明细应该打上手工改动标记")
    void updatingDetailMarksItManuallyEdited() {
        givenMinorCategories(82L);
        ExpenseDetailRecord existing = detail(1L, 67L, "84.12", "USD");
        when(detailRepository.findById(1L)).thenReturn(Optional.of(existing));
        when(detailRepository.save(any(ExpenseDetailRecord.class)))
            .thenAnswer(inv -> inv.getArgument(0));
        when(detailRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(List.of());
        when(recordRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(List.of());

        ExpenseDetailRecord updated = service.updateDetail(1L, FAMILY, 82L, new BigDecimal("280.80"), "USD", "改成学费", null, USER);

        assertTrue(updated.getManuallyEdited(), "改过的笔必须打标记，否则重跑导入会覆盖它");
        assertEquals(82L, updated.getMinorCategoryId());
    }

    @Test
    @DisplayName("修改明细后应该重算当期聚合")
    void updatingDetailTriggersRecalculation() {
        givenMinorCategories(82L);
        ExpenseDetailRecord existing = detail(1L, 67L, "84.12", "USD");
        when(detailRepository.findById(1L)).thenReturn(Optional.of(existing));
        when(detailRepository.save(any(ExpenseDetailRecord.class)))
            .thenAnswer(inv -> inv.getArgument(0));
        when(detailRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(List.of());
        when(recordRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(List.of());

        service.updateDetail(1L, FAMILY, 82L, new BigDecimal("280.80"), "USD", null, null, USER);

        verify(recordRepository).saveAll(any());
    }

    // ============ 手工聚合行不得被重算抹掉 ============

    @Test
    @DisplayName("重算不得清零手工维护的聚合行")
    void recalculateMustNotZeroManualAggregateRows() {
        // Given — 2024-06 是启用明细之前的期间，这是其中两行手输值。
        // 手输的孤本没有任何东西能重新生成，归零就是永久丢失。
        ExpenseRecord manualA = aggregate(67L, "USD", "1200.00", false);
        ExpenseRecord manualB = aggregate(91L, "USD", "500.00", false);
        when(detailRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(List.of());
        when(recordRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD))
            .thenReturn(List.of(manualA, manualB));

        service.recalculateAggregate(FAMILY, PERIOD);

        assertEquals(0, new BigDecimal("1200.00").compareTo(manualA.getAmount()),
            "手工聚合行被抹掉了，实际: " + manualA.getAmount());
        assertEquals(0, new BigDecimal("500.00").compareTo(manualB.getAmount()),
            "手工聚合行被抹掉了，实际: " + manualB.getAmount());
    }

    @Test
    @DisplayName("重算写出的聚合行应该标记为派生")
    void recalculatedRowsAreMarkedDerived() {
        givenMinorCategories(67L);
        when(detailRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(List.of(
            detail(1L, 67L, "84.12", "USD")));
        when(recordRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(List.of());

        service.recalculateAggregate(FAMILY, PERIOD);

        assertTrue(captureAggregates().get("67/USD").getDerived(),
            "派生行必须打标记，否则下次重算分不清它能不能被清零");
    }

    @Test
    @DisplayName("往从未导入的期间手工加明细应该被拒绝，而不是悄悄双计")
    void manualDetailOnNeverImportedPeriodIsRefused() {
        // 该期间已有手输聚合。加一笔明细要么抹掉它们，要么与之并存造成双计，
        // 两种都不对，所以拒绝，让用户先显式接管这个期间。
        when(importStateRepository.existsByFamilyIdAndExpensePeriod(FAMILY, "2024-06")).thenReturn(false);

        ExpenseDetailRecord input = detail(null, 67L, "2000.00", "CNY");
        input.setExpensePeriod("2024-06");

        IllegalStateException e = assertThrows(IllegalStateException.class,
            () -> service.createManualDetail(input, USER));
        assertTrue(e.getMessage().contains("2024-06"), "错误信息应点名期间，实际: " + e.getMessage());
    }

    // ============ 导入与强制重建 ============

    @Test
    @DisplayName("批量导入应该整批写完后只重算一次")
    void batchImportRecalculatesOnceAfterWholeBatch() {
        givenMinorCategoriesBatch(67L, 68L);
        // 327 笔逐笔触发重算会是 327 次分组求和
        when(detailRepository.saveAll(any())).thenAnswer(inv -> inv.getArgument(0));
        when(detailRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(List.of());
        when(recordRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(List.of());
        when(importStateRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD))
            .thenReturn(Optional.empty());

        service.importDetails(FAMILY, PERIOD, List.of(
            detailWithHash(67L, "10.00", "h1"),
            detailWithHash(67L, "20.00", "h2"),
            detailWithHash(68L, "30.00", "h3")), USER);

        verify(recordRepository, times(1)).saveAll(any());
    }

    @Test
    @DisplayName("导入应该跳过手工改动过的笔，并把跳过数报回来")
    void importSkipsManuallyEditedRows() {
        givenMinorCategoriesBatch(67L);
        ExpenseDetailRecord edited = detail(1L, 82L, "280.80", "USD");
        edited.setManuallyEdited(true);
        edited.setSourceHash("h1");
        when(detailRepository.saveAll(any())).thenAnswer(inv -> inv.getArgument(0));
        // 既有明细一次查回；导入循环在内存里按 (哈希, 序号) 匹配。
        // 第一次调用是导入的预读，第二次是重算。
        when(detailRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD))
            .thenReturn(List.of(edited), List.of());
        when(recordRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(List.of());
        when(importStateRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD))
            .thenReturn(Optional.empty());

        ImportDetailResult result = service.importDetails(FAMILY, PERIOD, List.of(
            detailWithHash(67L, "280.80", "h1"),
            detailWithHash(67L, "12.00", "h2")), USER);

        assertEquals(1, result.skipped(), "被改过的那笔应被跳过");
        assertEquals(1, result.inserted(), "另一笔应正常写入");
        assertEquals(82L, edited.getMinorCategoryId(), "手工改动的分类不得被 CSV 覆盖回去");
        assertEquals(1, result.skippedRows().size());
    }

    @Test
    @DisplayName("导入应该把期间标记为已导入，让 IMPORTED_EMPTY 可达")
    void importMarksPeriodImported() {
        givenMinorCategoriesBatch(67L);
        when(detailRepository.saveAll(any())).thenAnswer(inv -> inv.getArgument(0));
        when(detailRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(List.of());
        when(recordRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(List.of());
        when(importStateRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD))
            .thenReturn(Optional.empty());

        service.importDetails(FAMILY, PERIOD, List.of(detailWithHash(67L, "10.00", "h1")), USER);

        verify(importStateRepository).save(any());
    }

    @Test
    @DisplayName("强制重建只删导入笔，纯手工笔必须留下")
    void forceRebuildKeepsManualRows() {
        ExpenseDetailRecord imported1 = detail(1L, 67L, "10.00", "USD");
        ExpenseDetailRecord imported2 = detail(2L, 67L, "20.00", "USD");
        imported2.setManuallyEdited(true);
        when(detailRepository.findByFamilyIdAndExpensePeriodAndSourceHashIsNotNull(FAMILY, PERIOD))
            .thenReturn(List.of(imported1, imported2));
        // imported2 被改过，预览里就是这一笔
        when(detailRepository.findByFamilyIdAndExpensePeriodAndManuallyEditedTrueAndSourceHashIsNotNull(FAMILY, PERIOD))
            .thenReturn(List.of(imported2));
        when(detailRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(List.of());
        when(recordRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(List.of());

        int deleted = service.forceRebuildPeriod(FAMILY, PERIOD, PERIOD, 1, USER);

        // 删的只能是「有来源哈希」的那批 —— 手工笔 sourceHash 为 null，查询就不会返回它们
        assertEquals(2, deleted);
        verify(detailRepository).deleteAll(List.of(imported1, imported2));
        verify(detailRepository, never()).deleteAll(argThat(
            (Iterable<ExpenseDetailRecord> rows) -> {
                for (ExpenseDetailRecord r : rows) {
                    if (r.getSourceHash() == null) {
                        return true;
                    }
                }
                return false;
            }));
    }

    @Test
    @DisplayName("强制重建应该带 DeleteTrace 过保护策略并留痕实际笔数")
    void forceRebuildGoesThroughProtectionWithTrace() {
        ExpenseDetailRecord imported1 = detail(1L, 67L, "10.00", "USD");
        when(detailRepository.findByFamilyIdAndExpensePeriodAndSourceHashIsNotNull(FAMILY, PERIOD))
            .thenReturn(List.of(imported1));
        when(detailRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(List.of());
        when(recordRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(List.of());

        service.forceRebuildPeriod(FAMILY, PERIOD, PERIOD, 0, USER);

        verify(dataProtectionService).validateBatchDeleteOperation(
            eq(FAMILY), any(), anyString(), eq(1), any(DeleteTrace.class));
        verify(dataProtectionService).recordExemptDeleteCompleted(
            eq(FAMILY), any(), any(DeleteTrace.class), eq(1));
    }

    private ExpenseDetailRecord detailWithHash(Long minorId, String amount, String hash) {
        ExpenseDetailRecord d = detail(null, minorId, amount, "USD");
        d.setSourceHash(hash);
        return d;
    }

    // ============ 已接管期间里的遗留行 ============

    @Test
    @DisplayName("已接管的期间里，手输的遗留行不得被归零")
    void detailBackedPeriodLeavesLegacyHandEnteredRowsAlone() {
        // Given — 这个期间在首次导入之前有手输聚合（derived=false，生产库里现存行
        // 全是这样）。导入之后它已由明细接管，C1 对整个期间生效：
        // 任何无明细支撑的行都不能留着旧值。
        givenMinorCategories(67L);
        ExpenseRecord legacy = aggregate(91L, "USD", "500.00", false);
        when(detailRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(List.of(
            detail(1L, 67L, "84.12", "USD")));
        when(recordRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD))
            .thenReturn(List.of(legacy));

        service.recalculateAggregate(FAMILY, PERIOD);

        assertEquals(0, new BigDecimal("500.00").compareTo(legacy.getAmount()),
            "手输的遗留行不归重算管，实际: " + legacy.getAmount());
    }

    @Test
    @DisplayName("期间被删空后，派生行归零；手输的遗留行保持不动")
    void emptiedPeriodZeroesDerivedRowsOnly() {
        ExpenseRecord handEntered = aggregate(91L, "USD", "500.00", false);
        ExpenseRecord derived = aggregate(67L, "USD", "84.12", true);
        when(detailRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(List.of());
        when(recordRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD))
            .thenReturn(List.of(handEntered, derived));

        service.recalculateAggregate(FAMILY, PERIOD);

        assertEquals(0, BigDecimal.ZERO.compareTo(derived.getAmount()), "派生行应归零");
        assertEquals(0, new BigDecimal("500.00").compareTo(handEntered.getAmount()),
            "手输行不归重算管，必须原样保留");
    }

    // ============ 强制重建的确认闸门 ============

    @Test
    @DisplayName("强制重建没有正确回显期间时应该拒绝执行")
    void forceRebuildRefusesWithoutMatchingConfirmation() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
            () -> service.forceRebuildPeriod(FAMILY, PERIOD, "2026-11", 0, USER));
        assertTrue(e.getMessage().contains(PERIOD), "错误信息应点名期间，实际: " + e.getMessage());
        verifyNoInteractions(dataProtectionService);
        verify(detailRepository, never()).deleteAll(any());
    }

    @Test
    @DisplayName("重建前应该能拿到将被丢弃的手工改动清单")
    void previewRebuildListsManualEditsAboutToBeLost() {
        ExpenseDetailRecord edited = detail(2L, 67L, "20.00", "USD");
        edited.setManuallyEdited(true);
        when(detailRepository.findByFamilyIdAndExpensePeriodAndManuallyEditedTrueAndSourceHashIsNotNull(FAMILY, PERIOD))
            .thenReturn(List.of(edited));

        List<ExpenseDetailRecord> losses = service.previewRebuildLosses(FAMILY, PERIOD);

        assertEquals(1, losses.size(), "调用方要先把这份清单给用户看过才能重建");
        assertEquals(2L, losses.get(0).getId());
    }

    // ============ 批内重复与缺汇率 ============

    @Test
    @DisplayName("同一批里出现重复的 (哈希, 序号) 应该被拒绝，而不是撞唯一键")
    void importRejectsDuplicateIdentityWithinOneBatch() {
        ExpenseDetailRecord a = detailWithHash(67L, "10.00", "dup");
        ExpenseDetailRecord b = detailWithHash(67L, "20.00", "dup");

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
            () -> service.importDetails(FAMILY, PERIOD, List.of(a, b), USER));
        assertTrue(e.getMessage().contains("dup"), "错误信息应点名重复的身份，实际: " + e.getMessage());
    }

    @Test
    @DisplayName("取不到汇率时应该报错，而不是当成 1:1 把人民币按美元算")
    void missingExchangeRateFailsLoudly() {
        LocalDate txnDate = LocalDate.of(2026, 12, 3);
        when(detailRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(List.of(
            detail(1L, 67L, "2000.00", "CNY")));
        when(exchangeRateService.findRate("CNY", txnDate)).thenReturn(Optional.empty());

        IllegalStateException e = assertThrows(IllegalStateException.class,
            () -> service.totalInUsd(FAMILY, PERIOD));
        assertTrue(e.getMessage().contains("CNY"), "错误信息应点名币种，实际: " + e.getMessage());
    }

    // ============ 归属校验 ============

    @Test
    @DisplayName("改别家的明细应该被拒")
    void updateRefusesRowOfAnotherFamily() {
        // 明细 id 是连续数字，只按 id 取行就等于让人能枚举改掉别家的记录
        ExpenseDetailRecord other = detail(9L, 67L, "84.12", "USD");
        other.setFamilyId(2L);
        when(detailRepository.findById(9L)).thenReturn(Optional.of(other));

        assertThrows(ForbiddenException.class,
            () -> service.updateDetail(9L, FAMILY, 82L, null, null, null, null, USER));
        verify(detailRepository, never()).save(any());
    }

    @Test
    @DisplayName("删别家的明细应该被拒，且不过保护策略")
    void deleteRefusesRowOfAnotherFamily() {
        ExpenseDetailRecord other = detail(9L, 67L, "84.12", "USD");
        other.setFamilyId(2L);
        when(detailRepository.findById(9L)).thenReturn(Optional.of(other));

        assertThrows(ForbiddenException.class, () -> service.deleteDetail(9L, FAMILY, USER));
        verifyNoInteractions(dataProtectionService);
        verify(detailRepository, never()).delete(any());
    }

    @Test
    @DisplayName("不存在的 id 与别家的 id 应该给同一句话，不泄露存在性")
    void missingAndForeignIdsAreIndistinguishable() {
        when(detailRepository.findById(404L)).thenReturn(Optional.empty());
        ExpenseDetailRecord other = detail(9L, 67L, "84.12", "USD");
        other.setFamilyId(2L);
        when(detailRepository.findById(9L)).thenReturn(Optional.of(other));

        String missing = assertThrows(ForbiddenException.class,
            () -> service.deleteDetail(404L, FAMILY, USER)).getMessage();
        String foreign = assertThrows(ForbiddenException.class,
            () -> service.deleteDetail(9L, FAMILY, USER)).getMessage();

        assertEquals(missing.replace("404", "X"), foreign.replace("9", "X"),
            "两种情况的措辞应当一致");
    }

    // ============ 大类由服务端从小类推导 ============

    @Test
    @DisplayName("导入的笔没带大类时，应该由服务端从小类推出来")
    void importDerivesMajorCategoryFromMinor() {
        // majorCategoryId 在实体上是 NOT NULL。导入端推上来的载荷里没有这个字段
        // （也不该有 —— 小类到大类的映射是服务端的事实），不推导的话每一行都会
        // 在 flush 时炸掉，而且 controller 层把 service mock 掉的测试看不见。
        givenMinorCategoriesBatch(67L);
        when(detailRepository.saveAll(any())).thenAnswer(inv -> inv.getArgument(0));
        when(detailRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(List.of());
        when(recordRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(List.of());
        when(importStateRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD))
            .thenReturn(Optional.empty());

        ExpenseDetailRecord incoming = detailWithHash(67L, "84.12", "h1");
        incoming.setMajorCategoryId(null);

        service.importDetails(FAMILY, PERIOD, List.of(incoming), USER);

        assertEquals(10L, incoming.getMajorCategoryId(),
            "大类应由小类推出，否则 NOT NULL 约束会让整批导入失败");
    }

    @Test
    @DisplayName("小类不存在时导入应该报错，而不是写一行大类为空的记录")
    void importRejectsUnknownMinorCategory() {
        when(minorRepository.findAllById(any())).thenReturn(List.of());

        ExpenseDetailRecord incoming = detailWithHash(999L, "84.12", "h1");
        incoming.setMajorCategoryId(null);

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
            () -> service.importDetails(FAMILY, PERIOD, List.of(incoming), USER));
        assertTrue(e.getMessage().contains("999"), "错误信息应点名小类，实际: " + e.getMessage());
    }

    @Test
    @DisplayName("更新既有笔时不得用空大类覆盖掉原值")
    void importDoesNotOverwriteMajorCategoryWithNull() {
        ExpenseDetailRecord existing = detail(1L, 67L, "10.00", "USD");
        existing.setSourceHash("h1");
        givenMinorCategoriesBatch(67L);
        when(detailRepository.saveAll(any())).thenAnswer(inv -> inv.getArgument(0));
        when(detailRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD))
            .thenReturn(List.of(existing), List.of());
        when(recordRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(List.of());
        when(importStateRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD))
            .thenReturn(Optional.empty());

        ExpenseDetailRecord incoming = detailWithHash(67L, "99.00", "h1");
        incoming.setMajorCategoryId(null);

        service.importDetails(FAMILY, PERIOD, List.of(incoming), USER);

        assertEquals(10L, existing.getMajorCategoryId(), "原有大类不应被空值覆盖");
    }

    @Test
    @DisplayName("重建时手工改动笔数对不上应该拒绝 —— 证明调用方没看过清单")
    void forceRebuildRefusesWrongManualEditCount() {
        ExpenseDetailRecord edited = detail(2L, 67L, "20.00", "USD");
        edited.setManuallyEdited(true);
        when(detailRepository.findByFamilyIdAndExpensePeriodAndManuallyEditedTrueAndSourceHashIsNotNull(FAMILY, PERIOD))
            .thenReturn(List.of(edited));

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
            () -> service.forceRebuildPeriod(FAMILY, PERIOD, PERIOD, 0, USER));

        assertTrue(e.getMessage().contains("1"), "应告知实际笔数，实际: " + e.getMessage());
        verify(detailRepository, never()).deleteAll(any());
    }

    @Test
    @DisplayName("笔数对得上时重建应该放行")
    void forceRebuildProceedsWithMatchingCount() {
        ExpenseDetailRecord edited = detail(2L, 67L, "20.00", "USD");
        edited.setManuallyEdited(true);
        edited.setSourceHash("h2");
        when(detailRepository.findByFamilyIdAndExpensePeriodAndManuallyEditedTrueAndSourceHashIsNotNull(FAMILY, PERIOD))
            .thenReturn(List.of(edited));
        when(detailRepository.findByFamilyIdAndExpensePeriodAndSourceHashIsNotNull(FAMILY, PERIOD))
            .thenReturn(List.of(edited));
        when(detailRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(List.of());
        when(recordRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(List.of());

        assertEquals(1, service.forceRebuildPeriod(FAMILY, PERIOD, PERIOD, 1, USER));
    }

    @Test
    @DisplayName("重建损失清单不得包含纯手工笔 —— 重建根本不删它们")
    void previewExcludesPureManualRows() {
        // createManualDetail 会把手工笔标成 manuallyEdited，但重建只删有来源哈希的笔。
        // 按标志取清单会把手工笔列成「将丢失」，既吓人又让确认笔数对不上。
        service.previewRebuildLosses(FAMILY, PERIOD);

        verify(detailRepository)
            .findByFamilyIdAndExpensePeriodAndManuallyEditedTrueAndSourceHashIsNotNull(FAMILY, PERIOD);
        verify(detailRepository, never())
            .findByFamilyIdAndExpensePeriodAndManuallyEditedTrue(FAMILY, PERIOD);
    }

    @Test
    @DisplayName("导入既有明细应该一次查回，不逐行查")
    void importLoadsExistingDetailsInOneQuery() {
        givenMinorCategoriesBatch(67L);
        when(detailRepository.saveAll(any())).thenAnswer(inv -> inv.getArgument(0));
        when(detailRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(List.of());
        when(recordRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(List.of());
        when(importStateRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD))
            .thenReturn(Optional.empty());

        service.importDetails(FAMILY, PERIOD, List.of(
            detailWithHash(67L, "10.00", "h1"),
            detailWithHash(67L, "20.00", "h2"),
            detailWithHash(67L, "30.00", "h3")), USER);

        // 一个月几百笔时，逐行 findBy 就是几百次往返
        verify(detailRepository, never())
            .findByFamilyIdAndSourceHashAndOccurrence(any(), any(), any());
    }

    // ============ 陈旧明细 ============

    @Test
    @DisplayName("本次 CSV 里没有的导入笔应该被清掉 —— 否则它继续计入聚合")
    void importRemovesRowsNoLongerInTheCsv() {
        // 规则从「餐饮」改成 IGNORE 之后，那笔交易不再出现在推送里。
        // 不清掉的话它还躺在明细里，聚合照算，而且没有任何地方会提一句。
        givenMinorCategoriesBatch(67L);
        ExpenseDetailRecord stale = detail(9L, 67L, "50.00", "USD");
        stale.setSourceHash("gone");
        ExpenseDetailRecord kept = detail(1L, 67L, "10.00", "USD");
        kept.setSourceHash("h1");
        when(detailRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD))
            .thenReturn(List.of(stale, kept), List.of());
        when(detailRepository.saveAll(any())).thenAnswer(inv -> inv.getArgument(0));
        when(recordRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(List.of());
        when(importStateRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD))
            .thenReturn(Optional.empty());

        ImportDetailResult result = service.importDetails(
            FAMILY, PERIOD, List.of(detailWithHash(67L, "10.00", "h1")), USER);

        verify(detailRepository).deleteAll(List.of(stale));
        assertEquals(1, result.removed());
    }

    @Test
    @DisplayName("手工笔和手工改动过的笔不算陈旧，不得被清掉")
    void importKeepsManualAndEditedRowsThatAreNotInTheCsv() {
        givenMinorCategoriesBatch(67L);
        ExpenseDetailRecord manual = detail(8L, 67L, "2000.00", "CNY");
        manual.setSourceHash(null);           // 纯手工笔：本来就不在 CSV 里
        ExpenseDetailRecord edited = detail(9L, 82L, "280.80", "USD");
        edited.setSourceHash("edited");
        edited.setManuallyEdited(true);       // 人改过：不能因为规则变了就抹掉判断
        when(detailRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD))
            .thenReturn(List.of(manual, edited), List.of());
        when(detailRepository.saveAll(any())).thenAnswer(inv -> inv.getArgument(0));
        when(recordRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(List.of());
        when(importStateRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD))
            .thenReturn(Optional.empty());

        ImportDetailResult result = service.importDetails(
            FAMILY, PERIOD, List.of(detailWithHash(67L, "10.00", "h1")), USER);

        verify(detailRepository, never()).deleteAll(any());
        assertEquals(0, result.removed());
    }

    // ============ 导入不得抹掉 CSV 覆盖不到的手输值 ============

    @Test
    @DisplayName("已接管期间里，CSV 覆盖不到的币种手输值必须保留")
    void detailBackedPeriodKeepsHandEnteredRowsInCurrenciesTheCsvCannotCover() {
        // 真实数据：每个月的房贷都有一行 CNY 5798.47 和一行 USD 3408.81。
        // CSV 只有 USD。若把「无明细支撑」一律归零，一次导入就会抹掉用户
        // 十年的人民币记录 —— 而没有任何 CSV 能把它生成回来。
        ExpenseRecord handEnteredCny = aggregate(84L, "CNY", "5798.47", false);
        ExpenseRecord derivedUsd = aggregate(84L, "USD", "3408.81", true);
        when(detailRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(List.of(
            detail(1L, 84L, "3408.81", "USD")));
        when(recordRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD))
            .thenReturn(List.of(handEnteredCny, derivedUsd));

        service.recalculateAggregate(FAMILY, PERIOD);

        assertEquals(0, new BigDecimal("5798.47").compareTo(handEnteredCny.getAmount()),
            "CSV 覆盖不到的手输人民币值被抹掉了，实际: " + handEnteredCny.getAmount());
    }

    @Test
    @DisplayName("上一次导入留下的派生行，本次没有明细时应该归零")
    void derivedRowsFromAPreviousImportAreStillZeroed() {
        // 规则改动淘汰了某个小类 —— 这一行是上次重算写出来的，归它管。
        givenMinorCategories(67L);
        ExpenseRecord previouslyDerived = aggregate(91L, "USD", "500.00", true);
        when(detailRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(List.of(
            detail(1L, 67L, "84.12", "USD")));
        when(recordRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD))
            .thenReturn(List.of(previouslyDerived));

        service.recalculateAggregate(FAMILY, PERIOD);

        assertEquals(0, BigDecimal.ZERO.compareTo(previouslyDerived.getAmount()),
            "派生行应归零，实际: " + previouslyDerived.getAmount());
    }

    // ============ 备注 ============

    @Test
    @DisplayName("备注应该存下来，且不碰银行原始摘要")
    void noteIsStoredWithoutTouchingBankDescription() {
        // description 是对账依据 —— 分类存疑时要靠它回去核 CSV。
        // 备注写进 description 就把这个依据覆盖了，且无法恢复。
        ExpenseDetailRecord existing = detail(1L, 67L, "84.12", "USD");
        existing.setDescription("SAMPLE * COFFEE #881");
        when(detailRepository.findById(1L)).thenReturn(Optional.of(existing));
        when(detailRepository.save(any(ExpenseDetailRecord.class)))
            .thenAnswer(inv -> inv.getArgument(0));
        when(detailRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(List.of());
        when(recordRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(List.of());

        ExpenseDetailRecord updated = service.updateDetail(
            1L, FAMILY, null, null, null, null, "公司团建，可报销", USER);

        assertEquals("公司团建，可报销", updated.getNote());
        assertEquals("SAMPLE * COFFEE #881", updated.getDescription(), "原始摘要不得被备注覆盖");
    }

    @Test
    @DisplayName("只改备注不得打上手工改动标记")
    void noteOnlyEditDoesNotFreezeTheRow() {
        // 打了标记，这一笔就永远不吃 CSV 的更正了。加个备注不该有这种后果——
        // 备注是附加信息，和银行数据不冲突。
        ExpenseDetailRecord existing = detail(1L, 67L, "84.12", "USD");
        when(detailRepository.findById(1L)).thenReturn(Optional.of(existing));
        when(detailRepository.save(any(ExpenseDetailRecord.class)))
            .thenAnswer(inv -> inv.getArgument(0));
        when(detailRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(List.of());
        when(recordRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(List.of());

        ExpenseDetailRecord updated = service.updateDetail(
            1L, FAMILY, null, null, null, null, "报销中", USER);

        assertFalse(updated.getManuallyEdited(),
            "只加备注不改金额分类，重跑导入仍应能更正这一笔");
    }

    @Test
    @DisplayName("备注连同金额一起改时，仍然要打手工改动标记")
    void noteAlongsideAmountStillFreezesTheRow() {
        givenMinorCategories(82L);
        ExpenseDetailRecord existing = detail(1L, 67L, "84.12", "USD");
        when(detailRepository.findById(1L)).thenReturn(Optional.of(existing));
        when(detailRepository.save(any(ExpenseDetailRecord.class)))
            .thenAnswer(inv -> inv.getArgument(0));
        when(detailRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(List.of());
        when(recordRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(List.of());

        ExpenseDetailRecord updated = service.updateDetail(
            1L, FAMILY, 82L, new BigDecimal("90.00"), "USD", null, "顺手写个备注", USER);

        assertTrue(updated.getManuallyEdited(), "改了金额就是手工改动，备注不改变这一点");
    }

    @Test
    @DisplayName("重跑导入不得抹掉备注")
    void reimportKeepsTheNote() {
        // 导入只更新来自 CSV 的字段。备注是 CSV 里没有的东西，
        // 被顺手清空的话用户不会收到任何提示。
        givenMinorCategoriesBatch(67L);
        ExpenseDetailRecord existing = detail(1L, 67L, "84.12", "USD");
        existing.setNote("已报销");
        existing.setSourceHash("h1");
        when(detailRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD))
            .thenReturn(List.of(existing));
        when(recordRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD)).thenReturn(List.of());
        when(detailRepository.saveAll(any())).thenAnswer(inv -> inv.getArgument(0));

        ExpenseDetailRecord incoming = detail(null, 67L, "99.99", "USD");
        incoming.setSourceHash("h1");
        incoming.setDescription("SAMPLE * UPDATED");
        service.importDetails(FAMILY, PERIOD, List.of(incoming), USER);

        assertEquals("已报销", existing.getNote(), "导入更新不得清掉备注");
        assertEquals(0, new BigDecimal("99.99").compareTo(existing.getAmount()), "金额照常更新");
    }

    // ============ 全量合计 ============

    @Test
    @DisplayName("合计应该覆盖整个筛选结果，不止当前页")
    void totalsCoverTheWholeFilteredSet() {
        // 分页时按当前页求和，用户看到的是「这 50 笔的和」，
        // 标题却在说这个期间 —— 数字对不上，且看不出为什么。
        when(detailRepository.sumByCurrency(
                eq(FAMILY), eq(PERIOD), isNull(), isNull(), isNull(), isNull(),
                isNull(), isNull(), isNull()))
            .thenReturn(List.<Object[]>of(
                new Object[]{"USD", new BigDecimal("11463.97")},
                new Object[]{"CNY", new BigDecimal("30298.47")}));

        List<CurrencyTotal> totals = service.sumSearch(
            FAMILY, PERIOD, null, null, null, null, null, null, null);

        assertEquals(2, totals.size());
        assertEquals("USD", totals.get(0).currency());
        assertEquals(0, new BigDecimal("11463.97").compareTo(totals.get(0).amount()));
        assertEquals("CNY", totals.get(1).currency());
        assertEquals(0, new BigDecimal("30298.47").compareTo(totals.get(1).amount()));
    }

    @Test
    @DisplayName("合计不得把不同币种加在一起")
    void totalsNeverMixCurrencies() {
        // 把 ¥30298 当成 $30298 加进去，得到的数既不是美元也不是人民币，
        // 而且看上去完全正常
        when(detailRepository.sumByCurrency(
                eq(FAMILY), eq(PERIOD), isNull(), isNull(), isNull(), isNull(),
                isNull(), isNull(), isNull()))
            .thenReturn(List.<Object[]>of(
                new Object[]{"USD", new BigDecimal("100.00")},
                new Object[]{"CNY", new BigDecimal("700.00")}));

        List<CurrencyTotal> totals = service.sumSearch(
            FAMILY, PERIOD, null, null, null, null, null, null, null);

        assertEquals(List.of("USD", "CNY"), totals.stream().map(CurrencyTotal::currency).toList());
    }

    @Test
    @DisplayName("空串筛选项在求和时同样当作没筛")
    void blankFiltersAreNotTreatedAsEmptyMatchesWhenSumming() {
        // search 里已经处理了这一点。求和走另一条查询，漏了的话
        // 合计会是 0 而列表有行 —— 两个数字自相矛盾。
        when(detailRepository.sumByCurrency(
                eq(FAMILY), eq(PERIOD), isNull(), isNull(), isNull(), isNull(),
                isNull(), isNull(), isNull()))
            .thenReturn(List.<Object[]>of(new Object[]{"USD", new BigDecimal("1.00")}));

        List<CurrencyTotal> totals = service.sumSearch(
            FAMILY, PERIOD, null, null, "", "", null, null, "  ");

        assertEquals(1, totals.size());
    }

    // ============ 大类合计 ============

    @Test
    @DisplayName("大类合计按大类与币种分组")
    void majorTotalsGroupByCategoryAndCurrency() {
        when(detailRepository.sumByMajorCategory(
                eq(FAMILY), eq(PERIOD), isNull(), isNull(), isNull(),
                isNull(), isNull(), isNull()))
            .thenReturn(List.<Object[]>of(
                new Object[]{10L, "USD", new BigDecimal("1363.23")},
                new Object[]{20L, "CNY", new BigDecimal("5798.47")},
                new Object[]{20L, "USD", new BigDecimal("3408.81")}));

        List<MajorCategoryTotal> totals = service.sumByMajor(
            FAMILY, PERIOD, null, null, null, null, null, null);

        assertEquals(3, totals.size());
        assertEquals(10L, totals.get(0).majorCategoryId());
        assertEquals("USD", totals.get(0).currency());
        assertEquals(0, new BigDecimal("5798.47").compareTo(totals.get(1).amount()));
    }

    @Test
    @DisplayName("大类合计不受「已选大类」影响，否则选中后就切不到别的大类")
    void majorTotalsIgnoreTheSelectedMajorFilter() {
        // 合计条是导航用的。受自己影响的话，点了「食」之后条上只剩「食」一条，
        // 想看「住」得先清筛选 —— 这个入口就失去了意义。
        when(detailRepository.sumByMajorCategory(
                any(), any(), any(), any(), any(), any(), any(), any()))
            .thenReturn(List.<Object[]>of(
                new Object[]{10L, "USD", new BigDecimal("1.00")},
                new Object[]{20L, "USD", new BigDecimal("2.00")}));

        List<MajorCategoryTotal> totals = service.sumByMajor(
            FAMILY, PERIOD, null, null, null, null, null, null);

        assertEquals(2, totals.size(), "选中一个大类时，其余大类仍要在条上");
        // 签名里根本没有 majorCategoryId 这一项 —— 传不进去就不会被误用
    }

    @Test
    @DisplayName("大类合计同样把空串当作没筛")
    void majorTotalsTreatBlankFiltersAsAbsent() {
        when(detailRepository.sumByMajorCategory(
                eq(FAMILY), eq(PERIOD), isNull(), isNull(), isNull(),
                isNull(), isNull(), isNull()))
            .thenReturn(List.<Object[]>of(new Object[]{10L, "USD", new BigDecimal("1.00")}));

        List<MajorCategoryTotal> totals = service.sumByMajor(
            FAMILY, PERIOD, null, "", "", null, null, "  ");

        assertEquals(1, totals.size());
    }

    // ============ 无明细支撑的聚合行 ============

    @Test
    @DisplayName("列出该期间没有明细支撑的聚合行，按币种汇总")
    void listsAggregateRowsThatHaveNoDetailBehindThem() {
        // 人民币开支从来没有 CSV，一直是手工录的月度聚合。明细页只读明细表，
        // 于是整整 ¥50,298.47 在那一页上不存在 —— 而徽章还写着「可钻取」。
        when(recordRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD))
            .thenReturn(List.of(
                aggregate(67L, "USD", "1889.40", true),
                aggregate(84L, "CNY", "5798.47", false),
                aggregate(90L, "CNY", "4500.00", false),
                aggregate(91L, "CNY", "40000.00", false)));
        when(minorRepository.findAllById(any())).thenReturn(List.of(
            minorOfMajor(67L, 3L), minorOfMajor(84L, 4L),
            minorOfMajor(90L, 6L), minorOfMajor(91L, 7L)));

        List<CurrencyTotal> totals = service.undrillableTotals(FAMILY, PERIOD);

        assertEquals(1, totals.size(), "只报没有明细支撑的那些");
        assertEquals("CNY", totals.get(0).currency());
        assertEquals(0, new BigDecimal("50298.47").compareTo(totals.get(0).amount()));
    }

    @Test
    @DisplayName("派生行不算无支撑 —— 它们正是明细算出来的")
    void derivedRowsAreNotReportedAsUndrillable() {
        // 把派生行也列进去，提示会说「这些钱看不到明细」，
        // 而它们恰恰是明细本身算出来的 —— 提示就成了纯噪声
        when(recordRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD))
            .thenReturn(List.of(
                aggregate(67L, "USD", "1889.40", true),
                aggregate(84L, "USD", "3408.81", true)));

        assertTrue(service.undrillableTotals(FAMILY, PERIOD).isEmpty());
    }

    @Test
    @DisplayName("不同币种分开列，不相加")
    void undrillableTotalsKeepCurrenciesApart() {
        when(recordRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD))
            .thenReturn(List.of(
                aggregate(84L, "CNY", "5798.47", false),
                aggregate(80L, "USD", "100.00", false)));
        when(minorRepository.findAllById(any())).thenReturn(List.of(
            minorOfMajor(84L, 4L), minorOfMajor(80L, 10L)));

        List<CurrencyTotal> totals = service.undrillableTotals(FAMILY, PERIOD);

        assertEquals(List.of("CNY", "USD"),
            totals.stream().map(CurrencyTotal::currency).sorted().toList());
    }

    // ============ 无明细支撑的部分落到大类 ============

    @Test
    @DisplayName("无明细支撑的金额要归到它自己的大类，按大类与币种分组")
    void undrillableAmountsAreAttributedToTheirMajorCategory() {
        // 11 月的 ¥40,000 人情全是手工聚合，没有任何美元明细 ——
        // 大类合计条只读明细表，于是整个「人情」大类在条上不存在，
        // 而它是当月最大的一项
        when(recordRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD))
            .thenReturn(List.of(
                aggregate(67L, "USD", "1889.40", true),
                aggregate(84L, "CNY", "5798.47", false),
                aggregate(91L, "CNY", "40000.00", false)));
        when(minorRepository.findAllById(any())).thenReturn(List.of(
            minorOfMajor(84L, 4L), minorOfMajor(91L, 7L)));

        List<MajorCategoryTotal> rows = service.undrillableByMajor(FAMILY, PERIOD);

        assertEquals(2, rows.size());
        assertEquals(4L, rows.get(0).majorCategoryId());
        assertEquals(0, new BigDecimal("5798.47").compareTo(rows.get(0).amount()));
        assertEquals(7L, rows.get(1).majorCategoryId());
        assertEquals(0, new BigDecimal("40000.00").compareTo(rows.get(1).amount()));
    }

    @Test
    @DisplayName("派生行不出现在无支撑清单里")
    void derivedRowsAreNotAttributedAsUndrillable() {
        when(recordRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD))
            .thenReturn(List.of(aggregate(67L, "USD", "1889.40", true)));

        assertTrue(service.undrillableByMajor(FAMILY, PERIOD).isEmpty());
        verifyNoInteractions(minorRepository);
    }

    @Test
    @DisplayName("同一大类的不同币种各占一行")
    void undrillableByMajorKeepsCurrenciesApart() {
        // 合成一行就得折算，而不折算直接相加会得到一个既不是美元
        // 也不是人民币的数
        when(recordRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD))
            .thenReturn(List.of(
                aggregate(84L, "CNY", "5798.47", false),
                aggregate(81L, "USD", "100.00", false)));
        when(minorRepository.findAllById(any())).thenReturn(List.of(
            minorOfMajor(84L, 4L), minorOfMajor(81L, 4L)));

        List<MajorCategoryTotal> rows = service.undrillableByMajor(FAMILY, PERIOD);

        assertEquals(2, rows.size(), "同一大类两个币种，不能合成一行");
        assertEquals(List.of("CNY", "USD"),
            rows.stream().map(MajorCategoryTotal::currency).sorted().toList());
    }

    @Test
    @DisplayName("同一大类同一币种的多行要合并")
    void undrillableByMajorMergesRowsOfTheSameMajorAndCurrency() {
        when(recordRepository.findByFamilyIdAndExpensePeriod(FAMILY, PERIOD))
            .thenReturn(List.of(
                aggregate(84L, "CNY", "5798.47", false),
                aggregate(86L, "CNY", "4201.53", false)));
        when(minorRepository.findAllById(any())).thenReturn(List.of(
            minorOfMajor(84L, 4L), minorOfMajor(86L, 4L)));

        List<MajorCategoryTotal> rows = service.undrillableByMajor(FAMILY, PERIOD);

        assertEquals(1, rows.size());
        assertEquals(0, new BigDecimal("10000.00").compareTo(rows.get(0).amount()));
    }
}
