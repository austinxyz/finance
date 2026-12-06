package com.finance.app.service.expense;

import com.finance.app.model.ExpenseCategoryMinor;
import com.finance.app.model.ExpenseDetailRecord;
import com.finance.app.model.ExpensePeriodImportState;
import com.finance.app.model.ExpenseRecord;
import com.finance.app.repository.ExpenseCategoryMinorRepository;
import com.finance.app.repository.ExpenseDetailRecordRepository;
import com.finance.app.repository.ExpensePeriodImportStateRepository;
import com.finance.app.repository.ExpenseRecordRepository;
import com.finance.app.exception.ForbiddenException;
import com.finance.app.service.DataProtectionService;
import com.finance.app.service.DeleteTrace;
import com.finance.app.service.ExchangeRateService;
import com.finance.app.service.PeriodDetailStatus;
import com.finance.app.service.ProtectedDataType;
import jakarta.transaction.Transactional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import java.util.HashSet;
import java.util.Set;
import java.util.Optional;

/**
 * 支出明细服务。
 *
 * <p>核心不变量：<b>明细为准，聚合派生。</b>某期间一旦有明细，
 * {@code expense_records} 的金额就必须等于该期间明细按
 * {@code (minor_category_id, currency)} 的聚合结果。任何改动明细的方法
 * 都在同一事务内把当期聚合重算一遍 —— 漏掉一条路径，两边就会开始漂移，
 * 而漂移在数据上看不出来。
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ExpenseDetailService {

    private final ExpenseDetailRecordRepository detailRepository;
    private final ExpenseRecordRepository recordRepository;
    private final ExpenseCategoryMinorRepository minorRepository;
    private final ExpensePeriodImportStateRepository importStateRepository;
    private final ExchangeRateService exchangeRateService;
    private final DataProtectionService dataProtectionService;

    // ============ 重算 ============

    /**
     * 按明细重算某期间的聚合。
     *
     * <p>两件事：把本期明细分组求和写回去；把本期<b>不再出现</b>的旧聚合行归零。
     * 第二件同样要紧 —— 规则改动淘汰掉一个小类之后，若只写新值不清旧行，
     * 库里就留着一个没有任何交易支撑的数字。
     *
     * <p>聚合按原币种分行，这里<b>不折算</b>。折算属于读侧。
     */
    @Transactional
    public void recalculateAggregate(Long familyId, String period) {
        List<ExpenseDetailRecord> details =
                detailRepository.findByFamilyIdAndExpensePeriod(familyId, period);

        // (minorCategoryId, currency) -> 合计。LinkedHashMap 让写回顺序稳定，便于看日志。
        Map<String, BigDecimal> sums = new LinkedHashMap<>();
        Map<String, ExpenseDetailRecord> samples = new LinkedHashMap<>();
        for (ExpenseDetailRecord d : details) {
            String key = key(d.getMinorCategoryId(), d.getCurrency());
            sums.merge(key, d.getAmount(), BigDecimal::add);
            samples.putIfAbsent(key, d);
        }

        Map<String, ExpenseRecord> existing = new HashMap<>();
        for (ExpenseRecord r : recordRepository.findByFamilyIdAndExpensePeriod(familyId, period)) {
            existing.put(key(r.getMinorCategoryId(), r.getCurrency()), r);
        }

        List<ExpenseRecord> toSave = new ArrayList<>();

        for (Map.Entry<String, BigDecimal> e : sums.entrySet()) {
            ExpenseRecord row = existing.remove(e.getKey());
            if (row == null) {
                row = newAggregateRow(familyId, period, samples.get(e.getKey()));
            }
            row.setAmount(e.getValue());
            row.setDerived(true);
            toSave.add(row);
        }

        // 只归零**派生行**，也就是之前由重算写出来的那些。
        //
        // 不能按「期间是否已接管」一刀切。真实数据里每个月的房贷都有一行
        // CNY 5798.47 和一行 USD 3408.81，而 CSV 只有 USD —— 那行人民币是
        // 用户手输的，没有任何 CSV 能把它生成回来。按期间一刀切的话，
        // 一次导入就会把它连同十年的同类记录一起抹平。
        //
        // 也不能因此就不清理：规则改动淘汰掉的小类，其派生行必须归零，
        // 否则库里留着一个没有交易支撑的数字。两者的界线正是 derived 标志：
        // 这一行是不是重算写出来的，就归不归重算管。
        for (ExpenseRecord stale : existing.values()) {
            if (!Boolean.TRUE.equals(stale.getDerived())) {
                continue;
            }
            if (BigDecimal.ZERO.compareTo(stale.getAmount()) == 0) {
                continue;
            }
            log.info("期间 {} 的小类 {}/{} 已无明细支撑，聚合归零（原值 {}）",
                period, stale.getMinorCategoryId(), stale.getCurrency(), stale.getAmount());
            stale.setAmount(BigDecimal.ZERO);
            stale.setDerived(true);
            toSave.add(stale);
        }

        recordRepository.saveAll(toSave);
    }

    private ExpenseRecord newAggregateRow(Long familyId, String period, ExpenseDetailRecord sample) {
        YearMonth ym = YearMonth.parse(period);
        ExpenseRecord row = new ExpenseRecord();
        row.setFamilyId(familyId);
        row.setUserId(sample.getUserId());
        row.setExpensePeriod(period);
        row.setExpenseYear(ym.getYear());
        row.setExpenseMonth(ym.getMonthValue());
        row.setMajorCategoryId(sample.getMajorCategoryId());
        row.setMinorCategoryId(sample.getMinorCategoryId());
        row.setCurrency(sample.getCurrency());
        row.setExpenseType(expenseTypeOf(sample.getMinorCategoryId()));
        return row;
    }

    /**
     * 开支类型取自小类定义，不逐笔覆盖 —— 同一小类的笔若能分属不同类型，
     * 「日常支出」这条趋势线的口径就无从定义。
     */
    private String expenseTypeOf(Long minorCategoryId) {
        return minorRepository.findById(minorCategoryId)
                .map(ExpenseCategoryMinor::getExpenseType)
                .orElseGet(() -> {
                    // 静默兜底会让一整条「日常支出」趋势线悄悄算错口径
                    log.warn("小类 {} 不存在，开支类型回退为 FIXED_DAILY —— 请检查分类数据", minorCategoryId);
                    return "FIXED_DAILY";
                });
    }

    private String key(Long minorCategoryId, String currency) {
        return minorCategoryId + "/" + currency;
    }

    // ============ 折算（读侧） ============

    /**
     * 某期间明细折算为 USD 的合计。
     *
     * <p>逐条按<b>该笔自己的交易日</b>取汇率再相乘，绝不直接相加不同币种的
     * {@code amount}。{@code ExchangeRateService} 内部有缓存，循环里一条一调是安全的；
     * 不要为了"省查询"换成 {@code ExchangeRateRepository}，那会绕开缓存。
     */
    public BigDecimal totalInUsd(Long familyId, String period) {
        BigDecimal total = BigDecimal.ZERO;
        for (ExpenseDetailRecord d : detailRepository.findByFamilyIdAndExpensePeriod(familyId, period)) {
            total = total.add(toUsd(d));
        }
        return total;
    }

    private BigDecimal toUsd(ExpenseDetailRecord d) {
        if ("USD".equals(d.getCurrency())) {
            return d.getAmount();
        }
        // 用 findRate 而不是 getExchangeRate：后者查不到汇率时返回 1.0，
        // ¥2000 就会静默变成 $2000 混进合计里，而且合计看上去完全正常。
        BigDecimal rate = exchangeRateService.findRate(d.getCurrency(), d.getTxnDate())
                .orElseThrow(() -> new IllegalStateException(
                        "缺少 " + d.getCurrency() + " 在 " + d.getTxnDate()
                                + " 的汇率，无法折算明细 id=" + d.getId()));
        return d.getAmount().multiply(rate);
    }

    // ============ 查询 ============

    /**
     * 明细分页查询。六个筛选维度各自可选。
     *
     * <p>分页是强制的，不提供"取全部"的入口 —— 明细表的行数远超其余任何表。
     */
    public Page<ExpenseDetailRecord> search(Long familyId, String period,
                                            Long majorCategoryId, Long minorCategoryId,
                                            String currency, String source,
                                            BigDecimal minAmount, BigDecimal maxAmount,
                                            String keyword, int page, int size) {
        return detailRepository.search(familyId, blankToNull(period), majorCategoryId,
                minorCategoryId, blankToNull(currency), blankToNull(source),
                minAmount, maxAmount, blankToNull(keyword),
                PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 200)));
    }

    /**
     * 与 {@link #search} 同条件的全量合计，按币种分开。
     *
     * <p>前端只拿得到当前页，算不出整个结果集的和。
     */
    @Transactional
    public List<CurrencyTotal> sumSearch(Long familyId, String period,
                                         Long majorCategoryId, Long minorCategoryId,
                                         String currency, String source,
                                         BigDecimal minAmount, BigDecimal maxAmount,
                                         String keyword) {
        return detailRepository.sumByCurrency(familyId, blankToNull(period), majorCategoryId,
                        minorCategoryId, blankToNull(currency), blankToNull(source),
                        minAmount, maxAmount, blankToNull(keyword))
                .stream()
                .map(row -> new CurrencyTotal((String) row[0], (BigDecimal) row[1]))
                .collect(Collectors.toList());
    }

    /**
     * 该期间有聚合金额、却没有任何明细支撑的部分，按币种汇总。
     *
     * <p>存在的理由：人民币开支从来没有 CSV，一直是手工录的月度聚合。
     * 明细页只读明细表，于是那些钱在那一页上完全不存在 —— 而期间徽章
     * 还在说「可钻取」。不报出来，用户看到的是一份静默缺了一块的清单。
     *
     * <p>只报 {@code derived = false} 的行：派生行正是明细算出来的，
     * 把它们也列进去，提示就成了纯噪声。
     */
    @Transactional
    public List<CurrencyTotal> undrillableTotals(Long familyId, String period) {
        // 从按大类的那份派生，而不是另算一遍 —— 两处各算各的，
        // 迟早会在某个边角上对不上，而两个都显示在同一页上。
        Map<String, BigDecimal> byCurrency = new LinkedHashMap<>();
        for (MajorCategoryTotal row : undrillableByMajor(familyId, period)) {
            byCurrency.merge(row.currency(), row.amount(), BigDecimal::add);
        }
        return byCurrency.entrySet().stream()
                .map(e -> new CurrencyTotal(e.getKey(), e.getValue()))
                .collect(Collectors.toList());
    }

    /**
     * 无明细支撑的金额，归到它自己的大类，按 (大类, 币种) 分组。
     *
     * <p>大类合计条只读明细表。人民币开支没有明细，于是整个「人情」大类
     * 在条上不存在 —— 而 2026-11 它是当月最大的一项（¥40,000）。
     *
     * <p>币种不合并：同一大类的两个币种各占一行，合成一行就得折算。
     */
    @Transactional
    public List<MajorCategoryTotal> undrillableByMajor(Long familyId, String period) {
        List<ExpenseRecord> rows = recordRepository
                .findByFamilyIdAndExpensePeriod(familyId, period).stream()
                .filter(r -> !Boolean.TRUE.equals(r.getDerived()))
                .collect(Collectors.toList());
        if (rows.isEmpty()) {
            return List.of();
        }

        Set<Long> minorIds = rows.stream()
                .map(ExpenseRecord::getMinorCategoryId)
                .collect(Collectors.toSet());
        Map<Long, Long> minorToMajor = minorRepository.findAllById(minorIds).stream()
                .collect(Collectors.toMap(ExpenseCategoryMinor::getId,
                        ExpenseCategoryMinor::getMajorCategoryId));

        Map<String, MajorCategoryTotal> merged = new LinkedHashMap<>();
        for (ExpenseRecord r : rows) {
            Long majorId = minorToMajor.get(r.getMinorCategoryId());
            if (majorId == null) {
                // 归不到大类就不报。条上凭空多出一个「#null」比少一行更难懂
                log.warn("期间 {} 的聚合行小类 {} 查不到大类，未计入无支撑清单",
                        period, r.getMinorCategoryId());
                continue;
            }
            BigDecimal amount = r.getAmount() == null ? BigDecimal.ZERO : r.getAmount();
            String key = majorId + "#" + r.getCurrency();
            MajorCategoryTotal prev = merged.get(key);
            merged.put(key, prev == null
                    ? new MajorCategoryTotal(majorId, r.getCurrency(), amount)
                    : new MajorCategoryTotal(majorId, r.getCurrency(),
                            prev.amount().add(amount)));
        }
        return merged.values().stream()
                .sorted(Comparator.comparing(MajorCategoryTotal::majorCategoryId)
                        .thenComparing(MajorCategoryTotal::currency))
                .collect(Collectors.toList());
    }

    /**
     * 大类合计条。不接受 majorCategoryId —— 见
     * {@link ExpenseDetailRecordRepository#sumByMajorCategory}。
     */
    @Transactional
    public List<MajorCategoryTotal> sumByMajor(Long familyId, String period,
                                               Long minorCategoryId, String currency,
                                               String source, BigDecimal minAmount,
                                               BigDecimal maxAmount, String keyword) {
        return detailRepository.sumByMajorCategory(familyId, blankToNull(period), minorCategoryId,
                        blankToNull(currency), blankToNull(source),
                        minAmount, maxAmount, blankToNull(keyword))
                .stream()
                .map(row -> new MajorCategoryTotal(
                        (Long) row[0], (String) row[1], (BigDecimal) row[2]))
                .collect(Collectors.toList());
    }

    /** 空串当作"没筛这一项"，否则 `currency=""` 会筛出零行而不是不筛。 */
    private String blankToNull(String s) {
        return (s == null || s.isBlank()) ? null : s;
    }

    // ============ 期间状态 ============

    /**
     * 期间三态。见 {@link PeriodDetailStatus} 关于为什么不能只数笔数。
     */
    public PeriodDetailStatus getPeriodStatus(Long familyId, String period) {
        boolean everImported = importStateRepository.existsByFamilyIdAndExpensePeriod(familyId, period);
        boolean hasDetail = detailRepository.existsByFamilyIdAndExpensePeriod(familyId, period);

        if (hasDetail) {
            return PeriodDetailStatus.HAS_DETAIL;
        }
        return everImported ? PeriodDetailStatus.IMPORTED_EMPTY : PeriodDetailStatus.NEVER_IMPORTED;
    }

    /** 记下「这个期间导入过」。首次导入时间只写一次。 */
    @Transactional
    public void markPeriodImported(Long familyId, String period) {
        ExpensePeriodImportState state = importStateRepository
                .findByFamilyIdAndExpensePeriod(familyId, period)
                .orElseGet(() -> {
                    ExpensePeriodImportState s = new ExpensePeriodImportState();
                    s.setFamilyId(familyId);
                    s.setExpensePeriod(period);
                    return s;
                });
        // 时间戳由 @CreationTimestamp / @UpdateTimestamp 写，与项目其余实体一致
        importStateRepository.save(state);
    }

    /** 该期间是否已由明细接管。未接管的期间，聚合仍是用户手输的值。 */
    public boolean isDetailBacked(Long familyId, String period) {
        return importStateRepository.existsByFamilyIdAndExpensePeriod(familyId, period);
    }


    // ============ 导入 ============

    /**
     * 批量导入明细。
     *
     * <p>按 {@code (source_hash, occurrence)} upsert，<b>不是整期替换</b> ——
     * 整期替换会把用户的手工改动一起抹掉。
     *
     * <p>已被手工改动过的笔<b>跳过</b>：保留库里改后的版本，不写入 CSV 侧的值。
     * 跳过的笔数与清单一起返回，命令行据此告诉用户是哪几笔。
     *
     * <p>重算在<b>整批写完之后只跑一次</b>。逐笔触发的话，一个月 327 笔就是
     * 327 次分组求和。
     */
    @Transactional
    public ImportDetailResult importDetails(Long familyId, String period,
                                            List<ExpenseDetailRecord> incoming,
                                            Long operatorUserId) {
        // 同一批里出现两条相同身份，saveAll 会直撞唯一键，报出来的错看不出是
        // 哪两行。先在这里挡住并点名。
        Set<String> seen = new HashSet<>();
        for (ExpenseDetailRecord row : incoming) {
            String identity = row.getSourceHash() + "#" + row.getOccurrence();
            if (!seen.add(identity)) {
                throw new IllegalArgumentException(
                    "同一批导入里出现重复的身份 " + identity
                        + " —— occurrence 应按来源文件内出现次序递增");
            }
        }

        // 小类一次取回。逐行查的话，一个月几百笔就是几百次往返，
        // 而整批用到的小类通常只有十几个。
        Map<Long, Long> minorToMajor = resolveMajorCategories(incoming);

        // 既有明细同样一次取回，按 (哈希, 序号) 在内存里匹配。
        // 逐行 findBy 的话，327 笔就是 327 次往返。
        Map<String, ExpenseDetailRecord> existingByIdentity = detailRepository
                .findByFamilyIdAndExpensePeriod(familyId, period).stream()
                .filter(d -> d.getSourceHash() != null)
                .collect(Collectors.toMap(
                        d -> d.getSourceHash() + "#" + d.getOccurrence(),
                        d -> d,
                        (a, b) -> a));

        List<ExpenseDetailRecord> toSave = new ArrayList<>();
        List<ExpenseDetailRecord> skipped = new ArrayList<>();
        int inserted = 0;
        int updated = 0;

        for (ExpenseDetailRecord row : incoming) {
            ExpenseDetailRecord match = existingByIdentity.get(
                    row.getSourceHash() + "#" + row.getOccurrence());

            // 大类由服务端从小类推出，不从载荷取 —— 小类到大类的映射是服务端的
            // 事实，而且 majorCategoryId 在实体上是 NOT NULL，漏了整批都写不进去。
            Long majorCategoryId = minorToMajor.get(row.getMinorCategoryId());

            if (match == null) {
                row.setFamilyId(familyId);
                row.setExpensePeriod(period);
                row.setUserId(operatorUserId);
                row.setMajorCategoryId(majorCategoryId);
                toSave.add(row);
                inserted++;
                continue;
            }

            ExpenseDetailRecord existing = match;
            if (Boolean.TRUE.equals(existing.getManuallyEdited())) {
                // 人改过的判断优先于 CSV。改的是分类还是金额一视同仁。
                skipped.add(existing);
                continue;
            }

            existing.setMinorCategoryId(row.getMinorCategoryId());
            existing.setMajorCategoryId(majorCategoryId);
            existing.setAmount(row.getAmount());
            existing.setCurrency(row.getCurrency());
            existing.setDescription(row.getDescription());
            existing.setTxnDate(row.getTxnDate());
            existing.setExpensePeriod(period);
            toSave.add(existing);
            updated++;
        }

        detailRepository.saveAll(toSave);

        // 本次推送是该期间 CSV 的全貌。库里还留着、而这次没推上来的导入笔已经
        // 不再是开支（通常是规则把它改判成 IGNORE 或 TRANSFER 了）—— 留着它
        // 就是让一笔不算开支的交易继续计入聚合，而且没有任何地方会提一句。
        //
        // 两类不动：纯手工笔（本来就不来自 CSV），以及被人改过的笔
        // （规则变了不该抹掉人的判断，要清只能走显式的强制重建）。
        Set<String> incomingIdentities = incoming.stream()
                .map(r -> r.getSourceHash() + "#" + r.getOccurrence())
                .collect(Collectors.toSet());
        List<ExpenseDetailRecord> stale = existingByIdentity.entrySet().stream()
                .filter(e -> !incomingIdentities.contains(e.getKey()))
                .map(Map.Entry::getValue)
                .filter(d -> !Boolean.TRUE.equals(d.getManuallyEdited()))
                .collect(Collectors.toList());

        if (!stale.isEmpty()) {
            log.info("期间 {} 有 {} 笔导入明细已不在 CSV 中，一并清除", period, stale.size());
            detailRepository.deleteAll(stale);
        }

        markPeriodImported(familyId, period);
        recalculateAggregate(familyId, period);

        if (!skipped.isEmpty()) {
            log.info("期间 {} 导入跳过 {} 笔手工改动", period, skipped.size());
        }
        return new ImportDetailResult(inserted, updated, skipped.size(), stale.size(), skipped);
    }

    /**
     * 由小类推出大类。小类不存在时报错而不是写一行大类为空的记录 ——
     * 后者会在 flush 时以数据库约束错误的形式爆出来，信息里看不出是哪一笔。
     */
    private Map<Long, Long> resolveMajorCategories(List<ExpenseDetailRecord> rows) {
        Set<Long> minorIds = rows.stream()
                .map(ExpenseDetailRecord::getMinorCategoryId)
                .collect(Collectors.toSet());
        Map<Long, Long> map = minorRepository.findAllById(minorIds).stream()
                .collect(Collectors.toMap(ExpenseCategoryMinor::getId,
                        ExpenseCategoryMinor::getMajorCategoryId));
        for (Long id : minorIds) {
            if (!map.containsKey(id)) {
                throw new IllegalArgumentException("小类不存在: " + id + "，无法确定所属大类");
            }
        }
        return map;
    }

    private Long majorCategoryOf(Long minorCategoryId) {
        return minorRepository.findById(minorCategoryId)
                .map(ExpenseCategoryMinor::getMajorCategoryId)
                .orElseThrow(() -> new IllegalArgumentException(
                        "小类不存在: " + minorCategoryId + "，无法确定所属大类"));
    }

    /**
     * 强制重建将丢弃的手工改动清单。
     *
     * <p>调用方 MUST 先把这份清单给用户看过。重建不可撤销，而手工改动恰恰是
     * 用户花心思做出的判断 —— 不列出来就执行，等于让人闭着眼睛签字。
     */
    public List<ExpenseDetailRecord> previewRebuildLosses(Long familyId, String period) {
        // 只列真会被删的：有来源哈希、且被人改过的笔。纯手工笔同样带
        // manuallyEdited 标志，但重建不碰它们 —— 列进来是在报一笔不存在的损失。
        return detailRepository
                .findByFamilyIdAndExpensePeriodAndManuallyEditedTrueAndSourceHashIsNotNull(
                        familyId, period);
    }

    /**
     * 强制重建一个期间的导入明细。
     *
     * <p>只删<b>有来源哈希</b>的笔。纯手工笔（人民币、现金）没有哈希，
     * 不在这个集合里，重建后仍在 —— 它们没有任何 CSV 能重新生成。
     *
     * @param confirmedPeriod 用户重新输入的期间，必须与 period 逐字相同
     * @param acknowledgedManualEditCount 调用方确认的将丢弃的手工改动笔数，
     *        取自 {@link #previewRebuildLosses}；对不上则拒绝执行
     * @return 实际删除的笔数
     */
    @Transactional
    public int forceRebuildPeriod(Long familyId, String period, String confirmedPeriod,
                                  Integer acknowledgedManualEditCount, Long operatorUserId) {
        // 两道确认，都放在真正执行删除的这一层而不是只放在 controller ——
        // 规格约束的是这个能力本身，换一个调用入口不该就能绕过它。

        // 一：重新输入期间。挡住手滑点到。
        if (!period.equals(confirmedPeriod)) {
            throw new IllegalArgumentException(
                "强制重建需要重新输入期间以确认：期望 " + period + "，收到 " + confirmedPeriod);
        }

        // 二：回显将丢弃的手工改动笔数。这个数只能从 previewRebuildLosses 拿到，
        // 猜不出来 —— 于是「必须先看过那份清单」从一句约定变成了可强制的前提。
        int actualManualEdits = previewRebuildLosses(familyId, period).size();
        if (acknowledgedManualEditCount == null
                || acknowledgedManualEditCount != actualManualEdits) {
            throw new IllegalArgumentException(
                "强制重建需要确认将丢弃的手工改动笔数：实际 " + actualManualEdits
                    + "，收到 " + acknowledgedManualEditCount
                    + "。请先调用重建预览查看这些笔，再带着该笔数重试。");
        }

        List<ExpenseDetailRecord> imported = detailRepository
                .findByFamilyIdAndExpensePeriodAndSourceHashIsNotNull(familyId, period);

        if (imported.isEmpty()) {
            return 0;
        }

        DeleteTrace trace = new DeleteTrace(period, imported.size(), operatorUserId);
        dataProtectionService.validateBatchDeleteOperation(
                familyId, ProtectedDataType.EXPENSE_DETAIL,
                "强制重建期间明细", imported.size(), trace);

        detailRepository.deleteAll(imported);
        dataProtectionService.recordExemptDeleteCompleted(
                familyId, ProtectedDataType.EXPENSE_DETAIL, trace, imported.size());

        recalculateAggregate(familyId, period);
        return imported.size();
    }

    // ============ 手工增删改 ============

    /**
     * 取一笔明细，并确认它属于调用方的家庭。
     *
     * <p>只按 id 取行是越权的入口：明细 id 是连续的数字，任何持有效 token 的人
     * 都能枚举并改掉、删掉别家的记录。保护策略挡不住这件事 —— 明细按设计就是
     * 可删类型，策略放行的是「这类数据可删」，不是「谁都能删谁的」。
     *
     * <p>错误信息对「不存在」和「不属于你」给同一句话，避免把别家 id 的存在性
     * 泄露出去。
     */
    private ExpenseDetailRecord requireOwnedByFamily(Long id, Long familyId) {
        ExpenseDetailRecord d = detailRepository.findById(id)
                .orElseThrow(() -> new ForbiddenException("明细不存在或无权访问: id=" + id));
        if (familyId == null || !familyId.equals(d.getFamilyId())) {
            log.warn("越权访问明细被拒: id={}, 属于 family={}, 调用方 family={}",
                    id, d.getFamilyId(), familyId);
            throw new ForbiddenException("明细不存在或无权访问: id=" + id);
        }
        return d;
    }

    /**
     * 手工新增一笔。无来源哈希 —— 导入去重按哈希匹配，匹配不上就永远不会碰它。
     */
    @Transactional
    public ExpenseDetailRecord createManualDetail(ExpenseDetailRecord input, Long operatorUserId) {
        String period = input.getExpensePeriod() != null
                ? input.getExpensePeriod()
                : YearMonth.from(input.getTxnDate()).toString();
        if (!isDetailBacked(input.getFamilyId(), period)) {
            // 该期间的聚合还是用户手输的值。此时加一笔明细，要么在重算时抹掉
            // 那些值，要么与它们并存造成双计 —— 两种都不对。接管必须是一次
            // 显式的、用户知道代价的操作。
            throw new IllegalStateException(
                "期间 " + period + " 尚未由明细接管，其聚合金额是手工维护的值。"
                    + "先对该期间执行导入或显式接管，再添加手工明细。");
        }

        input.setMajorCategoryId(majorCategoryOf(input.getMinorCategoryId()));
        input.setSource("MANUAL");
        // note 原样保留 —— 手工笔的备注来自调用方
        input.setSourceHash(null);
        input.setOccurrence(1);
        input.setManuallyEdited(true);
        input.setUserId(operatorUserId);
        input.setExpensePeriod(period);

        ExpenseDetailRecord saved = detailRepository.save(input);
        recalculateAggregate(saved.getFamilyId(), saved.getExpensePeriod());
        return saved;
    }

    /** 该家庭出现过的来源，供筛选器下拉。 */
    @Transactional
    public List<String> listSources(Long familyId) {
        return detailRepository.findDistinctSources(familyId);
    }

    /**
     * 修改一笔。打上手工改动标记 —— 重跑导入据此跳过它，保留这次的判断。
     */
    @Transactional
    public ExpenseDetailRecord updateDetail(Long id, Long familyId, Long minorCategoryId,
                                            BigDecimal amount, String currency,
                                            String description, String note,
                                            Long operatorUserId) {
        ExpenseDetailRecord d = requireOwnedByFamily(id, familyId);

        // 只写备注不算与银行数据冲突，所以不打标记。打了的话，加一条备注就等于
        // 让这一笔永远不再接受 CSV 的更正 —— 用户不会预料到这个后果。
        boolean conflictsWithSource = false;

        if (minorCategoryId != null) {
            // 先推导再赋值：小类不存在时报错，而不是改了小类却留着旧大类 ——
            // 那会让这一笔在两个大类之间处于矛盾状态，且不报错。
            Long majorCategoryId = majorCategoryOf(minorCategoryId);
            d.setMinorCategoryId(minorCategoryId);
            d.setMajorCategoryId(majorCategoryId);
            conflictsWithSource = true;
        }
        if (amount != null) {
            d.setAmount(amount);
            conflictsWithSource = true;
        }
        if (currency != null) {
            d.setCurrency(currency);
            conflictsWithSource = true;
        }
        if (description != null) {
            d.setDescription(description);
            conflictsWithSource = true;
        }
        if (note != null) {
            d.setNote(note);
        }
        if (conflictsWithSource) {
            d.setManuallyEdited(true);
        }

        ExpenseDetailRecord saved = detailRepository.save(d);
        recalculateAggregate(saved.getFamilyId(), saved.getExpensePeriod());
        return saved;
    }

    /**
     * 删除一笔。过保护策略（带可追溯上下文），删成功后另记一条实际结果。
     */
    @Transactional
    public void deleteDetail(Long id, Long familyId, Long operatorUserId) {
        ExpenseDetailRecord d = requireOwnedByFamily(id, familyId);

        DeleteTrace trace = new DeleteTrace(d.getExpensePeriod(), 1, operatorUserId);
        dataProtectionService.validateDeleteOperation(
                d.getFamilyId(), ProtectedDataType.EXPENSE_DETAIL, "删除支出明细", trace);

        detailRepository.delete(d);
        dataProtectionService.recordExemptDeleteCompleted(
                d.getFamilyId(), ProtectedDataType.EXPENSE_DETAIL, trace, 1);

        recalculateAggregate(d.getFamilyId(), d.getExpensePeriod());
    }
}
