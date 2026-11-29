package com.finance.app.model;

import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 支出记录实体
 * 对应表：expense_records
 */
@Entity
@Table(name = "expense_records",
    uniqueConstraints = {
        // currency 是约束的一部分：同一期间同一小类可以同时有 USD 行与 CNY 行。
        // ExpenseService.batchSaveExpenseRecords 一直按 ...AndCurrency 查重。
        //
        // 名字与列都对齐生产库里实际存在的索引
        // uk_family_period_category_currency。此前这里写的是三列的
        // uk_period_category —— 那个名字的索引在库里从来没有存在过，
        // ddl-auto=update 只增不改，所以实体声明一直是一张没兑现的声明，
        // 真正在生效的是库里这个四列索引。
        // 见 db/migration/V1__expense_records_uk_add_currency.sql
        @UniqueConstraint(name = "uk_family_period_category_currency",
            columnNames = {"family_id", "expense_period", "minor_category_id", "currency"})
    })
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ExpenseRecord {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /**
     * 家庭ID
     */
    @Column(name = "family_id", nullable = false)
    private Long familyId;

    /**
     * 记录人ID
     */
    @Column(name = "user_id", nullable = false)
    private Long userId;

    // ============ 期间与分类 ============

    /**
     * 支出年份
     */
    @Column(name = "expense_year", nullable = false)
    private Integer expenseYear;

    /**
     * 支出月份
     */
    @Column(name = "expense_month", nullable = false)
    private Integer expenseMonth;

    /**
     * 支出期间（YYYY-MM格式）
     */
    @Column(name = "expense_period", nullable = false, length = 7)
    private String expensePeriod;

    /**
     * 大类ID
     */
    @Column(name = "major_category_id", nullable = false)
    private Long majorCategoryId;

    /**
     * 子分类ID
     */
    @Column(name = "minor_category_id", nullable = false)
    private Long minorCategoryId;

    // ============ 金额 ============

    /**
     * 支出金额（原币种）
     */
    @Column(nullable = false, precision = 18, scale = 2)
    private BigDecimal amount;

    /**
     * 货币代码
     */
    @Column(nullable = false, length = 10)
    private String currency = "USD";

    // ============ 类型与说明 ============

    /**
     * 支出类型：FIXED_DAILY(固定日常), LARGE_IRREGULAR(大额不定期)
     */
    @Column(name = "expense_type", nullable = false, length = 20)
    private String expenseType;

    /**
     * 说明
     */
    @Column(columnDefinition = "TEXT")
    private String description;

    // ============ 审计字段 ============

    /**
     * 这一行是不是由明细派生出来的。
     *
     * <p>标记用途：删除策略据此判断这一行是不是可由明细重新生成的
     * （见 {@code ProtectedDataType.DERIVED_EXPENSE_AGGREGATE}），以及在界面上
     * 区分「这个数字是算出来的」还是「当年手输的」。
     *
     * <p><b>它不是重算的闸门。</b>某一行该不该被归零，取决于它所在的<b>期间</b>
     * 是否已由明细接管 —— 按行标志判断会让首次导入之前就躺在那里的遗留行
     * （生产库现存行的该字段全是 false）变成永远清不掉的孤儿。
     */
    @Column(nullable = false)
    private Boolean derived = false;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    // ============ 关联关系 ============

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "family_id", insertable = false, updatable = false)
    private Family family;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", insertable = false, updatable = false)
    private User user;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "major_category_id", insertable = false, updatable = false)
    private ExpenseCategoryMajor majorCategory;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "minor_category_id", insertable = false, updatable = false)
    private ExpenseCategoryMinor minorCategory;
}
