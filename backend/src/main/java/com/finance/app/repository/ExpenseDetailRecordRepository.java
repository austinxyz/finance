package com.finance.app.repository;

import com.finance.app.model.ExpenseDetailRecord;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

/**
 * 支出明细Repository
 */
@Repository
public interface ExpenseDetailRecordRepository extends JpaRepository<ExpenseDetailRecord, Long> {

    /**
     * 取某期间全部明细 —— 重算聚合用。
     */
    List<ExpenseDetailRecord> findByFamilyIdAndExpensePeriod(Long familyId, String expensePeriod);

    /**
     * 钻取：某期间某小类的笔。
     */
    List<ExpenseDetailRecord> findByFamilyIdAndExpensePeriodAndMinorCategoryId(
            Long familyId, String expensePeriod, Long minorCategoryId);

    /**
     * 按身份查一笔 —— 导入 upsert 用。
     */
    Optional<ExpenseDetailRecord> findByFamilyIdAndSourceHashAndOccurrence(
            Long familyId, String sourceHash, Integer occurrence);

    /**
     * 某期间被手工改过的笔 —— 重跑导入时报告跳过数用。
     */
    List<ExpenseDetailRecord> findByFamilyIdAndExpensePeriodAndManuallyEditedTrue(
            Long familyId, String expensePeriod);

    /**
     * 某期间「被手工改过的<b>导入</b>笔」—— 强制重建会丢掉的就是这些。
     *
     * <p>必须同时要求有来源哈希：纯手工笔也带 manuallyEdited 标志，但重建
     * 永远不会删它们。把它们算进损失清单，既会吓到用户，也会让确认用的笔数对不上。
     */
    List<ExpenseDetailRecord> findByFamilyIdAndExpensePeriodAndManuallyEditedTrueAndSourceHashIsNotNull(
            Long familyId, String expensePeriod);

    /**
     * 某期间的导入笔（有来源哈希）—— 强制重建的删除范围。
     * 手工笔 sourceHash 为 null，不在其中。
     */
    List<ExpenseDetailRecord> findByFamilyIdAndExpensePeriodAndSourceHashIsNotNull(
            Long familyId, String expensePeriod);

    /**
     * 该期间是否还有明细 —— 期间三态判断的一半（另一半是「曾导入」标记）。
     */
    boolean existsByFamilyIdAndExpensePeriod(Long familyId, String expensePeriod);

    /**
     * 明细页的筛选分页查询。
     *
     * <p>每个筛选维度都用 {@code :param IS NULL OR ...} 的写法做可选，避免为
     * 六个维度的组合写出几十个方法。列逐一指名，不用 SELECT *。
     */
    @Query("SELECT d FROM ExpenseDetailRecord d " +
           "WHERE d.familyId = :familyId " +
           "AND (:expensePeriod IS NULL OR d.expensePeriod = :expensePeriod) " +
           "AND (:majorCategoryId IS NULL OR d.majorCategoryId = :majorCategoryId) " +
           "AND (:minorCategoryId IS NULL OR d.minorCategoryId = :minorCategoryId) " +
           "AND (:currency IS NULL OR d.currency = :currency) " +
           "AND (:source IS NULL OR d.source = :source) " +
           "AND (:minAmount IS NULL OR d.amount >= :minAmount) " +
           "AND (:maxAmount IS NULL OR d.amount <= :maxAmount) " +
           "AND (:keyword IS NULL OR LOWER(d.description) LIKE LOWER(CONCAT('%', :keyword, '%')) " +
           "     OR LOWER(d.note) LIKE LOWER(CONCAT('%', :keyword, '%'))) " +
           "ORDER BY d.txnDate DESC, d.id DESC")
    Page<ExpenseDetailRecord> search(@Param("familyId") Long familyId,
                                     @Param("expensePeriod") String expensePeriod,
                                     @Param("majorCategoryId") Long majorCategoryId,
                                     @Param("minorCategoryId") Long minorCategoryId,
                                     @Param("currency") String currency,
                                     @Param("source") String source,
                                     @Param("minAmount") BigDecimal minAmount,
                                     @Param("maxAmount") BigDecimal maxAmount,
                                     @Param("keyword") String keyword,
                                     Pageable pageable);

    /**
     * 与 {@link #search} 同条件的按币种求和。
     *
     * <p>分页页面上的合计必须覆盖整个结果集 —— 按当前页求和的话，
     * 用户看到的是「这 50 笔的和」，而标题说的是整个期间。
     *
     * <p>币种不合并：不同币种相加得到的数既不是美元也不是人民币。
     */
    @Query("SELECT d.currency, SUM(d.amount) FROM ExpenseDetailRecord d " +
           "WHERE d.familyId = :familyId " +
           "AND (:expensePeriod IS NULL OR d.expensePeriod = :expensePeriod) " +
           "AND (:majorCategoryId IS NULL OR d.majorCategoryId = :majorCategoryId) " +
           "AND (:minorCategoryId IS NULL OR d.minorCategoryId = :minorCategoryId) " +
           "AND (:currency IS NULL OR d.currency = :currency) " +
           "AND (:source IS NULL OR d.source = :source) " +
           "AND (:minAmount IS NULL OR d.amount >= :minAmount) " +
           "AND (:maxAmount IS NULL OR d.amount <= :maxAmount) " +
           "AND (:keyword IS NULL OR LOWER(d.description) LIKE LOWER(CONCAT('%', :keyword, '%')) " +
           "     OR LOWER(d.note) LIKE LOWER(CONCAT('%', :keyword, '%'))) " +
           "GROUP BY d.currency ORDER BY d.currency")
    List<Object[]> sumByCurrency(@Param("familyId") Long familyId,
                                 @Param("expensePeriod") String expensePeriod,
                                 @Param("majorCategoryId") Long majorCategoryId,
                                 @Param("minorCategoryId") Long minorCategoryId,
                                 @Param("currency") String currency,
                                 @Param("source") String source,
                                 @Param("minAmount") BigDecimal minAmount,
                                 @Param("maxAmount") BigDecimal maxAmount,
                                 @Param("keyword") String keyword);

    /**
     * 按大类与币种求和，用于明细页顶部的大类合计条。
     *
     * <p><b>参数里没有 majorCategoryId，这是有意的。</b>合计条是导航用的：
     * 受自己影响的话，点了「食」之后条上只剩「食」一条，想看「住」得先清筛选。
     * 签名里不给这一项，就不会被误接上去。
     */
    @Query("SELECT d.majorCategoryId, d.currency, SUM(d.amount) FROM ExpenseDetailRecord d " +
           "WHERE d.familyId = :familyId " +
           "AND (:expensePeriod IS NULL OR d.expensePeriod = :expensePeriod) " +
           "AND (:minorCategoryId IS NULL OR d.minorCategoryId = :minorCategoryId) " +
           "AND (:currency IS NULL OR d.currency = :currency) " +
           "AND (:source IS NULL OR d.source = :source) " +
           "AND (:minAmount IS NULL OR d.amount >= :minAmount) " +
           "AND (:maxAmount IS NULL OR d.amount <= :maxAmount) " +
           "AND (:keyword IS NULL OR LOWER(d.description) LIKE LOWER(CONCAT('%', :keyword, '%')) " +
           "     OR LOWER(d.note) LIKE LOWER(CONCAT('%', :keyword, '%'))) " +
           "GROUP BY d.majorCategoryId, d.currency " +
           "ORDER BY d.majorCategoryId, d.currency")
    List<Object[]> sumByMajorCategory(@Param("familyId") Long familyId,
                                      @Param("expensePeriod") String expensePeriod,
                                      @Param("minorCategoryId") Long minorCategoryId,
                                      @Param("currency") String currency,
                                      @Param("source") String source,
                                      @Param("minAmount") BigDecimal minAmount,
                                      @Param("maxAmount") BigDecimal maxAmount,
                                      @Param("keyword") String keyword);

    /**
     * 该家庭实际出现过的来源，去重后按字母序。
     *
     * <p>筛选器的下拉选项取自这里而不是当前页 —— 按当前页取的话，
     * 没出现在这一页的来源就选不到，筛选器反而筛不全。
     */
    @Query("SELECT DISTINCT d.source FROM ExpenseDetailRecord d " +
           "WHERE d.familyId = :familyId AND d.source IS NOT NULL " +
           "ORDER BY d.source")
    List<String> findDistinctSources(@Param("familyId") Long familyId);
}
