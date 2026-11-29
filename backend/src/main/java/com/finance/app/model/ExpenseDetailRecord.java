package com.finance.app.model;

import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 一笔支出明细。
 *
 * <p>与 {@link ExpenseRecord} 的关系：明细是真相，{@code expense_records} 的
 * 月度金额由明细按 (minor_category_id, currency) 聚合派生。有明细的期间两者
 * 必须一致；没有明细的历史期间，{@code expense_records} 保留手工维护的值。
 *
 * <p>这张表<b>不是</b> append-only 时间序列 —— 与 asset_records /
 * liability_records 不同，明细可改可删，改完由服务在同一事务内重算当期聚合。
 */
@Entity
@Table(name = "expense_detail_records",
    uniqueConstraints = {
        // 身份 = 内容哈希 + 文件内序号。序号不可省：同一天同一商户同一金额
        // 刷两笔是真实存在的，纯哈希会把它们当成一笔，第二笔静默消失。
        @UniqueConstraint(name = "uk_detail_source",
            columnNames = {"family_id", "source_hash", "occurrence"})
    },
    indexes = {
        // 最热的查询：按期间取全部明细（重算聚合、明细页默认视图）
        @Index(name = "idx_detail_period", columnList = "family_id,expense_period"),
        // 钻取：某期间某小类的笔
        @Index(name = "idx_detail_minor", columnList = "family_id,minor_category_id"),
        // 重跑导入时挑出要跳过的笔
        @Index(name = "idx_detail_edited", columnList = "family_id,expense_period,manually_edited")
    })
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ExpenseDetailRecord {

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

    // ============ 时间 ============

    /**
     * 交易自身的日期。期间由它推导，不取所在目录名。
     */
    @Column(name = "txn_date", nullable = false)
    private LocalDate txnDate;

    /**
     * 记账期间 yyyy-MM，由 {@link #txnDate} 推导后冗余存储，便于按期间建索引。
     */
    @Column(name = "expense_period", nullable = false, length = 7)
    private String expensePeriod;

    // ============ 分类 ============

    @Column(name = "major_category_id", nullable = false)
    private Long majorCategoryId;

    @Column(name = "minor_category_id", nullable = false)
    private Long minorCategoryId;

    // ============ 金额 ============

    /**
     * 金额。<b>允许为负</b> —— 退款与返现就是负数。
     * 明细 DTO 不得套用其他开支 DTO 的 {@code @DecimalMin("0.01")}，
     * 那条校验会把每一笔退款挡在系统之外。
     */
    @Column(nullable = false, precision = 15, scale = 2)
    private BigDecimal amount;

    /**
     * 原币种存储，不在写入时折算。折算发生在读侧。
     */
    @Column(nullable = false, length = 10)
    private String currency = "USD";

    // ============ 来源 ============

    /**
     * 解析器 id，如 chase_checking；手工笔为 MANUAL。
     */
    @Column(length = 50)
    private String source;

    /**
     * 账号标签，如 ChaseXXXX。
     */
    @Column(length = 50)
    private String account;

    /**
     * 机构给出的原始摘要，原样保留以便人工复核分类是否正确。
     */
    @Column(length = 500)
    private String description;

    /**
     * 机构自己的类型码，如 LOAN_PMT。
     */
    @Column(name = "raw_type", length = 50)
    private String rawType;

    /**
     * 用户自己写的备注。与 {@link #description} 分开存：description 是银行原文，
     * 是分类存疑时回去核 CSV 的唯一依据，写了就找不回来。
     *
     * <p>导入的更新路径不碰这个字段 —— CSV 里没有它，顺手清空用户不会收到提示。
     */
    @Column(length = 500)
    private String note;

    /**
     * SHA-256(source|account|txn_date|amount|description)。
     * 手工笔为 null —— 匹配不上任何哈希，导入永远不会碰它们。
     */
    @Column(name = "source_hash", length = 64)
    private String sourceHash;

    /**
     * 该来源文件内相同哈希的出现次序，从 1 起。
     * 由导入端按<b>文件内出现顺序</b>计算，不按入库顺序 —— 重新下载的 CSV
     * 行序不保证稳定，按入库顺序算会让部分重导产生重复行。
     */
    @Column(nullable = false)
    private Integer occurrence = 1;

    // ============ 标记 ============

    /**
     * 是否被人改过。为 true 时重跑导入默认跳过这一笔，保留改后的版本。
     */
    @Column(name = "manually_edited", nullable = false)
    private Boolean manuallyEdited = false;

    // ============ 审计 ============

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at")
    private LocalDateTime updatedAt;
}
