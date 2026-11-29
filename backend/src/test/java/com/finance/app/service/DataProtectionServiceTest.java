package com.finance.app.service;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.finance.app.exception.ProtectedDataException;
import com.finance.app.model.Family;
import com.finance.app.repository.FamilyRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("DataProtectionService — 按数据类型的删除策略")
class DataProtectionServiceTest {

    @Mock
    private FamilyRepository familyRepository;

    @InjectMocks
    private DataProtectionService service;

    private void givenProtectedFamily(Long familyId) {
        Family family = new Family();
        family.setId(familyId);
        family.setIsProtected(true);
        when(familyRepository.findById(familyId)).thenReturn(Optional.of(family));
    }

    private void givenUnprotectedFamily(Long familyId) {
        Family family = new Family();
        family.setId(familyId);
        family.setIsProtected(false);
        when(familyRepository.findById(familyId)).thenReturn(Optional.of(family));
    }

    @Test
    @DisplayName("受保护家庭下，删除手工维护的聚合开支记录应该被拒绝")
    void shouldRejectDeletingManualAggregateWhenProtected() {
        // Given — 无明细期间的聚合行是用户手输的孤本，没有任何东西能重新生成它。
        givenProtectedFamily(1L);

        // When / Then
        assertThrows(ProtectedDataException.class, () ->
            service.validateDeleteOperation(1L, ProtectedDataType.EXPENSE_RECORD, "删除支出记录"));
    }

    @Test
    @DisplayName("受保护家庭下，删除支出明细应该被放行")
    void shouldAllowDeletingExpenseDetailWhenProtected() {
        // Given — 明细由 CSV 重新导入即可恢复，不是孤本。
        givenProtectedFamily(1L);

        // When / Then
        assertDoesNotThrow(() ->
            service.validateDeleteOperation(1L, ProtectedDataType.EXPENSE_DETAIL, "删除支出明细",
                new DeleteTrace("2026-12", 1, 42L)));
    }

    @Test
    @DisplayName("受保护家庭下，删除由明细派生的聚合行应该被放行")
    void shouldAllowDeletingDerivedAggregateWhenProtected() {
        // Given — 规则改动淘汰小类后，派生行必须能被清掉，否则库里会留一个
        // 没有任何交易支撑的数字，直接违反「聚合 = 明细聚合」。
        givenProtectedFamily(1L);

        // When / Then
        assertDoesNotThrow(() ->
            service.validateDeleteOperation(
                1L, ProtectedDataType.DERIVED_EXPENSE_AGGREGATE, "清除派生聚合行",
                new DeleteTrace("2026-12", 3, 42L)));
    }

    @Test
    @DisplayName("受保护家庭下，资产、负债、收入应该保持禁删")
    void shouldKeepAssetLiabilityIncomeProtected() {
        givenProtectedFamily(1L);

        assertThrows(ProtectedDataException.class, () ->
            service.validateDeleteOperation(1L, ProtectedDataType.ASSET, "删除资产"));
        assertThrows(ProtectedDataException.class, () ->
            service.validateDeleteOperation(1L, ProtectedDataType.LIABILITY, "删除负债"));
        assertThrows(ProtectedDataException.class, () ->
            service.validateDeleteOperation(1L, ProtectedDataType.INCOME, "删除收入"));
    }

    @Test
    @DisplayName("未声明可删的类型应该继承默认的禁删")
    void shouldDefaultToDenyForTypesThatDoNotDeclareDeletable() {
        // 这是该枚举自身的契约，不经过 service：新增类型时不写声明，就得到禁删，
        // 而不是悄悄获得删除权限。
        // Then — 除明细与派生聚合外的每个类型都必须禁删
        for (ProtectedDataType type : ProtectedDataType.values()) {
            boolean expectedDeletable =
                type == ProtectedDataType.EXPENSE_DETAIL
                    || type == ProtectedDataType.DERIVED_EXPENSE_AGGREGATE;
            assertEquals(expectedDeletable, type.isDeletableWhenProtected(),
                "类型 " + type + " 的删除策略与预期不符");
        }
    }

    @Test
    @DisplayName("未受保护的家庭，任何类型都可以删除")
    void shouldAllowEverythingWhenFamilyNotProtected() {
        givenUnprotectedFamily(2L);

        assertDoesNotThrow(() ->
            service.validateDeleteOperation(2L, ProtectedDataType.ASSET, "删除资产"));
    }

    @Test
    @DisplayName("批量删除明细在受保护家庭下也应该被放行")
    void shouldAllowBatchDeletingDetailsWhenProtected() {
        // Given — 强制重建一次要删掉整个期间的导入笔。
        givenProtectedFamily(1L);

        // When / Then
        assertDoesNotThrow(() ->
            service.validateBatchDeleteOperation(
                1L, ProtectedDataType.EXPENSE_DETAIL, "强制重建期间明细", 327,
                new DeleteTrace("2026-12", 327, 42L)));
    }

    // ============ 例外路径的留痕 ============

    private ListAppender<ILoggingEvent> logCapture;

    private ListAppender<ILoggingEvent> attachLogCapture() {
        Logger logger = (Logger) LoggerFactory.getLogger(DataProtectionService.class);
        logCapture = new ListAppender<>();
        logCapture.start();
        logger.addAppender(logCapture);
        return logCapture;
    }

    @AfterEach
    void detachLogCapture() {
        // 不摘的话这个 appender 会留在 logger 上，继续吃掉同一 JVM 里后续测试的
        // 日志事件 —— 测试之间就不再独立了
        if (logCapture != null) {
            ((Logger) LoggerFactory.getLogger(DataProtectionService.class)).detachAppender(logCapture);
            logCapture.stop();
            logCapture = null;
        }
    }

    @Test
    @DisplayName("例外被用到时，日志应该记下期间、笔数与操作者")
    void shouldRecordPeriodCountAndOperatorWhenExemptionUsed() {
        // Given — 放宽删除权限的配套控制就是这条痕迹。只记 familyId 和一句
        // 自由文本，等于放宽了权限却查不出谁在什么时候删了哪个期间的多少笔。
        givenProtectedFamily(1L);
        ListAppender<ILoggingEvent> logs = attachLogCapture();

        // When
        // 笔数取 7，与 familyId=1 区分开，否则断言分不清命中的是哪个数
        service.validateDeleteOperation(1L, ProtectedDataType.EXPENSE_DETAIL, "删除支出明细",
            new DeleteTrace("2026-12", 7, 42L));

        // Then
        String rendered = logs.list.stream()
            .map(ILoggingEvent::getFormattedMessage)
            .reduce("", (a, b) -> a + "\n" + b);
        // 断言要带字段名。只写 contains("1") 的话，日志里的 familyId=1 就能让它
        // 白过 —— 那种断言删掉实现也照样绿。
        assertTrue(rendered.contains("period=2026-12"), "日志应含期间，实际: " + rendered);
        assertTrue(rendered.contains("operatorUserId=42"), "日志应含操作者，实际: " + rendered);
        assertTrue(rendered.contains("intendedCount=7"), "日志应含笔数，实际: " + rendered);
        assertTrue(rendered.contains("type=EXPENSE_DETAIL"), "日志应含数据类型，实际: " + rendered);
    }

    @Test
    @DisplayName("校验阶段的日志不应该宣称删除已经发生")
    void validationLogShouldNotClaimDeletionHappened() {
        // Given — 校验跑在删除之前。删除可能随后抛异常或回滚，那时一条写着
        // 「已删除 N 笔」的日志就是假记录，而审计日志一旦可以说谎就没有价值。
        givenProtectedFamily(1L);
        ListAppender<ILoggingEvent> logs = attachLogCapture();

        // When
        service.validateDeleteOperation(1L, ProtectedDataType.EXPENSE_DETAIL, "删除支出明细",
            new DeleteTrace("2026-12", 7, 42L));

        // Then — 这一行记的是「准予」，笔数是意图而非结果
        String rendered = logs.list.stream()
            .map(ILoggingEvent::getFormattedMessage)
            .reduce("", (a, b) -> a + "\n" + b);
        assertTrue(rendered.contains("intendedCount=7"),
            "校验阶段应记 intendedCount 而非 recordCount，实际: " + rendered);
        assertFalse(rendered.contains("已删除"),
            "校验阶段不得宣称删除已发生，实际: " + rendered);
    }

    @Test
    @DisplayName("删除成功后应该另记一条带实际笔数的痕迹")
    void shouldRecordActualCountAfterDeleteSucceeds() {
        // Given — 这条才是「确实删掉了」的证据，由调用方在删除提交后调用。
        ListAppender<ILoggingEvent> logs = attachLogCapture();

        // When
        service.recordExemptDeleteCompleted(1L, ProtectedDataType.EXPENSE_DETAIL,
            new DeleteTrace("2026-12", 7, 42L), 5);

        // Then
        String rendered = logs.list.stream()
            .map(ILoggingEvent::getFormattedMessage)
            .reduce("", (a, b) -> a + "\n" + b);
        assertTrue(rendered.contains("已删除"), "应记录删除已完成，实际: " + rendered);
        assertTrue(rendered.contains("actualCount=5"), "应记实际笔数，实际: " + rendered);
        assertTrue(rendered.contains("intendedCount=7"), "应同时保留意图笔数，实际: " + rendered);
        assertTrue(rendered.contains("operatorUserId=42"), "应记操作者，实际: " + rendered);
    }

    @Test
    @DisplayName("实际笔数与意图不符时应该在日志里显式标出")
    void shouldFlagWhenActualCountDiffersFromIntended() {
        // Given — 对不上不该静悄悄过去：要么规则变了，要么并发改了数据，
        // 两种都值得有人看一眼。
        ListAppender<ILoggingEvent> logs = attachLogCapture();

        // When
        service.recordExemptDeleteCompleted(1L, ProtectedDataType.EXPENSE_DETAIL,
            new DeleteTrace("2026-12", 7, 42L), 5);

        // Then
        boolean warned = logs.list.stream()
            .anyMatch(e -> e.getLevel().toString().equals("WARN"));
        assertTrue(warned, "意图 7 实际 5，应有 WARN 级日志");
    }

    @Test
    @DisplayName("可删类型走不带留痕的方法应该被拒绝，而不是静默放行")
    void shouldRefuseExemptDeleteWithoutTrace() {
        // Given — 这是让留痕无法被绕过的那道闩：可删类型若不带 trace，
        // 不是「放行但没日志」，而是直接拒绝。
        givenProtectedFamily(1L);

        // When / Then
        assertThrows(IllegalArgumentException.class, () ->
            service.validateDeleteOperation(1L, ProtectedDataType.EXPENSE_DETAIL, "删除支出明细"));
    }

    @Test
    @DisplayName("留痕缺操作者应该被拒绝，而不是记一行 null")
    void shouldRejectTraceWithoutOperator() {
        // DeleteTrace 自身的契约，构造期就拒，不经过 service
        assertThrows(IllegalArgumentException.class, () -> new DeleteTrace("2026-12", 1, (Long) null));
    }

    @Test
    @DisplayName("留痕缺期间应该被拒绝")
    void shouldRejectTraceWithoutPeriod() {
        assertThrows(IllegalArgumentException.class, () -> new DeleteTrace(null, 1, 42L));
    }

    @Test
    @DisplayName("未受保护的家庭走例外路径不需要留痕")
    void shouldNotRequireTraceWhenFamilyNotProtected() {
        // Given — 家庭没开保护时根本没有「例外」可言，不该为此强求 trace。
        givenUnprotectedFamily(2L);

        assertDoesNotThrow(() ->
            service.validateDeleteOperation(2L, ProtectedDataType.EXPENSE_DETAIL, "删除支出明细"));
    }

    @Test
    @DisplayName("批量删除资产在受保护家庭下仍应被拒绝")
    void shouldRejectBatchDeletingAssetsWhenProtected() {
        givenProtectedFamily(1L);

        assertThrows(ProtectedDataException.class, () ->
            service.validateBatchDeleteOperation(1L, ProtectedDataType.ASSET, "批量删除资产", 5));
    }
}
