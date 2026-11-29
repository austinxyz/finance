package com.finance.app.service.expense;

import com.finance.app.repository.ExpensePeriodImportStateRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 拦住对「已由明细接管的期间」的聚合写入。
 *
 * <p>没有这道闸门，「聚合 = 明细聚合」只是一句口号：有人在批量更新页上直接改了
 * 某个月的分类金额，下一次重算又把它改回去。中间那段时间屏幕上的数字没有任何
 * 明细支撑，而且两边都不会报错 —— 这正是最难发现的那种不一致。
 *
 * <p>做成独立组件而不是塞进 {@code ExpenseService}，是为了让
 * {@code ExpenseService} 不必依赖 {@code ExpenseDetailService}（那会构成循环）。
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class DetailBackedPeriodGuard {

    private final ExpensePeriodImportStateRepository importStateRepository;

    /**
     * 该期间若已由明细接管，拒绝这次聚合写入。
     *
     * @param operation 操作描述，进错误信息，让用户知道是哪个动作被拦下
     */
    public void requireNotDetailBacked(Long familyId, String period, String operation) {
        if (familyId == null || period == null || period.isBlank()) {
            return;
        }
        if (!importStateRepository.existsByFamilyIdAndExpensePeriod(familyId, period)) {
            return;
        }
        log.warn("拦截对已接管期间的聚合写入: familyId={}, period={}, operation={}",
                familyId, period, operation);
        throw new IllegalStateException(
                "期间 " + period + " 已由明细接管，其聚合金额由明细自动算出，不能直接修改"
                        + "（操作: " + operation + "）。请改为修改对应的支出明细。");
    }
}
