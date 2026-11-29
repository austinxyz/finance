package com.finance.app.service;

import com.finance.app.exception.ProtectedDataException;
import com.finance.app.model.Family;
import com.finance.app.repository.FamilyRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * 数据保护服务
 * 用于检查和验证对受保护家庭数据的操作
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class DataProtectionService {

    private final FamilyRepository familyRepository;

    /**
     * 检查家庭是否受保护
     */
    public boolean isFamilyProtected(Long familyId) {
        if (familyId == null) {
            return false;
        }

        return familyRepository.findById(familyId)
            .map(family -> Boolean.TRUE.equals(family.getIsProtected()))
            .orElse(false);
    }

    /**
     * 验证删除操作
     * 如果家庭受保护且该数据类型未被声明为可删，抛出异常
     *
     * <p>没有保留只收 {@code (familyId, operation)} 的旧重载：留着它就等于留了一条
     * 绕过类型声明的默认路径，而且调用点漏改时编译器不会吭声。
     *
     * @param familyId 家庭ID
     * @param type 被删数据的类型，决定该删除是否被保护策略放行
     * @param operation 操作描述
     * @throws ProtectedDataException 如果家庭受保护且该类型禁删
     */
    public void validateDeleteOperation(Long familyId, ProtectedDataType type, String operation) {
        validateDeleteOperation(familyId, type, operation, null);
    }

    /**
     * 验证删除操作，并在走例外时留痕。
     *
     * <p>受保护家庭下删除「可删类型」<b>必须</b>带 {@link DeleteTrace}：
     * 不带则抛 {@link IllegalArgumentException} 而非静默放行。
     * 这是让痕迹无法被绕过的那道闩 —— 否则调用方只要用三参数版本，
     * 就能在不留任何记录的情况下用掉这个例外。
     *
     * @param trace 期间、笔数、操作者；仅在走例外时必需
     */
    public void validateDeleteOperation(Long familyId, ProtectedDataType type, String operation,
                                        DeleteTrace trace) {
        if (!isFamilyProtected(familyId)) {
            // 家庭没开保护，不存在「例外」，不强求 trace
            return;
        }
        if (type.isDeletableWhenProtected()) {
            requireTrace(type, trace);
            // 这一行只说「准予」。删除还没发生，随后可能抛异常或回滚 ——
            // 在这里写「已删除」就是一条可能撒谎的审计记录。
            log.info("受保护家庭删除例外准予: familyId={}, type={}, period={}, intendedCount={}, operatorUserId={}, operation={}",
                familyId, type, trace.period(), trace.recordCount(), trace.operatorUserId(), operation);
            return;
        }
        log.warn("尝试删除受保护的家庭数据: familyId={}, type={}, operation={}",
            familyId, type, operation);
        throw new ProtectedDataException(familyId, operation);
    }

    /**
     * 在删除<b>提交之后</b>记录例外的实际结果。
     *
     * <p>为什么要有这第二条：{@code validateDeleteOperation} 跑在删除之前，
     * 它只能记「准予删除，打算删 N 笔」。删除随后失败或回滚时，光有那一行就会
     * 留下一条宣称删过、实际没删的记录 —— 审计日志一旦可以这样撒谎，它就不再
     * 是证据。所以「确实删掉了」必须由调用方在事务提交后单独记一次，
     * 并带上 repository 实际返回的笔数。
     *
     * @param actualCount 实际删除的行数，取自 repository 的返回值
     */
    public void recordExemptDeleteCompleted(Long familyId, ProtectedDataType type,
                                            DeleteTrace trace, int actualCount) {
        requireTrace(type, trace);
        if (actualCount != trace.recordCount()) {
            // 对不上要么是规则变了，要么是并发改了数据，都值得有人看一眼
            log.warn("受保护家庭删除例外已删除（笔数与预期不符）: familyId={}, type={}, period={}, intendedCount={}, actualCount={}, operatorUserId={}",
                familyId, type, trace.period(), trace.recordCount(), actualCount, trace.operatorUserId());
            return;
        }
        log.info("受保护家庭删除例外已删除: familyId={}, type={}, period={}, intendedCount={}, actualCount={}, operatorUserId={}",
            familyId, type, trace.period(), trace.recordCount(), actualCount, trace.operatorUserId());
    }

    private void requireTrace(ProtectedDataType type, DeleteTrace trace) {
        if (trace == null) {
            throw new IllegalArgumentException(
                "受保护家庭下删除 " + type + " 走的是保护策略的例外，必须提供 DeleteTrace"
                    + "（期间、笔数、操作者）。不留痕的删除不被允许。");
        }
    }

    /**
     * 验证批量删除操作
     * 如果家庭受保护且该数据类型未被声明为可删，抛出异常
     *
     * @param familyId 家庭ID
     * @param type 被删数据的类型
     * @param operation 操作描述
     * @param recordCount 影响的记录数
     * @throws ProtectedDataException 如果家庭受保护、该类型禁删且影响多条记录
     */
    public void validateBatchDeleteOperation(Long familyId, ProtectedDataType type,
                                             String operation, int recordCount) {
        validateBatchDeleteOperation(familyId, type, operation, recordCount, null);
    }

    /**
     * 验证批量删除操作，并在走例外时留痕。规则同
     * {@link #validateDeleteOperation(Long, ProtectedDataType, String, DeleteTrace)}。
     */
    public void validateBatchDeleteOperation(Long familyId, ProtectedDataType type,
                                             String operation, int recordCount,
                                             DeleteTrace trace) {
        if (!isFamilyProtected(familyId) || recordCount <= 0) {
            return;
        }
        if (type.isDeletableWhenProtected()) {
            requireTrace(type, trace);
            log.info("受保护家庭批量删除例外准予: familyId={}, type={}, period={}, intendedCount={}, operatorUserId={}, operation={}",
                familyId, type, trace.period(), trace.recordCount(), trace.operatorUserId(), operation);
            return;
        }
        log.warn("尝试批量删除受保护的家庭数据: familyId={}, type={}, operation={}, recordCount={}",
            familyId, type, operation, recordCount);
        throw new ProtectedDataException(
            familyId,
            operation,
            String.format("受保护的家庭数据不允许批量删除 %d 条记录 (操作: %s)", recordCount, operation)
        );
    }

    /**
     * 记录保护验证日志
     */
    public void logProtectionCheck(Long familyId, String operation, boolean allowed) {
        if (isFamilyProtected(familyId)) {
            log.info("受保护家庭数据操作检查: familyId={}, operation={}, allowed={}",
                familyId, operation, allowed);
        }
    }
}
