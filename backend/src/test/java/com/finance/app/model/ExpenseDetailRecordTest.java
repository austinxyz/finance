package com.finance.app.model;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("ExpenseDetailRecord 实体")
class ExpenseDetailRecordTest {

    @Test
    @DisplayName("应该能持有负金额，用于退款与返现")
    void shouldHoldNegativeAmountForRefunds() {
        // Given — 一笔退款。现有三个开支 DTO 都带 @DecimalMin("0.01")，
        // 明细若照抄会把每一笔退款挡在系统之外。
        ExpenseDetailRecord record = new ExpenseDetailRecord();

        // When
        record.setAmount(new BigDecimal("-32.50"));

        // Then
        assertEquals(0, new BigDecimal("-32.50").compareTo(record.getAmount()));
        assertTrue(record.getAmount().signum() < 0);
    }

    @Test
    @DisplayName("应该保留 BigDecimal 的两位小数精度")
    void shouldPreserveTwoDecimalScale() {
        // Given
        ExpenseDetailRecord record = new ExpenseDetailRecord();

        // When
        record.setAmount(new BigDecimal("280.80"));

        // Then — scale 必须保住，否则金额在往返中会变成 280.8
        assertEquals(2, record.getAmount().scale());
        assertEquals("280.80", record.getAmount().toPlainString());
    }

    @Test
    @DisplayName("应该默认 occurrence 为 1")
    void shouldDefaultOccurrenceToOne() {
        // Given — occurrence 是同日同额同商户两笔的区分位。默认 1 让单笔
        // 交易不必显式赋值，而第二笔必须显式写 2。
        ExpenseDetailRecord record = new ExpenseDetailRecord();

        // Then
        assertEquals(1, record.getOccurrence());
    }

    @Test
    @DisplayName("应该默认不是手工改动")
    void shouldDefaultToNotManuallyEdited() {
        // Given — 导入写入的笔默认未被人改过；重跑导入据此决定是否跳过。
        ExpenseDetailRecord record = new ExpenseDetailRecord();

        // Then
        assertFalse(record.getManuallyEdited());
    }

    @Test
    @DisplayName("应该默认币种为 USD")
    void shouldDefaultCurrencyToUsd() {
        // Given — 现有全部解析器都产 USD；手工笔由用户显式指定。
        ExpenseDetailRecord record = new ExpenseDetailRecord();

        // Then
        assertEquals("USD", record.getCurrency());
    }

    @Test
    @DisplayName("应该能持有非 USD 币种的原始金额，不折算")
    void shouldHoldForeignCurrencyAmountUnconverted() {
        // Given — 人民币手工笔以原币种入库，折算发生在读侧。
        ExpenseDetailRecord record = new ExpenseDetailRecord();

        // When
        record.setCurrency("CNY");
        record.setAmount(new BigDecimal("2000.00"));

        // Then
        assertEquals("CNY", record.getCurrency());
        assertEquals(0, new BigDecimal("2000.00").compareTo(record.getAmount()));
    }

    @Test
    @DisplayName("手工笔应该没有来源哈希")
    void manualRecordShouldHaveNoSourceHash() {
        // Given — 无 source_hash 是「手工笔」的判据：导入去重按哈希匹配，
        // 匹配不上就永远不会碰这一笔。
        ExpenseDetailRecord record = new ExpenseDetailRecord();
        record.setSource("MANUAL");

        // Then
        assertNull(record.getSourceHash());
    }

    @Test
    @DisplayName("应该按交易日期而非目录期间记录 txnDate")
    void shouldRecordTransactionDate() {
        // Given — expense-import spec 要求按交易自身日期归属期间；
        // 明细必须同时保留原始交易日，否则归属无从复核。
        ExpenseDetailRecord record = new ExpenseDetailRecord();
        LocalDate txnDate = LocalDate.of(2026, 12, 3);

        // When
        record.setTxnDate(txnDate);
        record.setExpensePeriod("2026-12");

        // Then
        assertEquals(txnDate, record.getTxnDate());
        assertEquals("2026-12", record.getExpensePeriod());
    }
}
