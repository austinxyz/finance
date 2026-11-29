package com.finance.app.model;

import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 「这个期间被导入过」的标记。
 *
 * <p>存在的唯一理由是把「从未导入」和「导入过但被删空」区分开 —— 两者的明细笔数
 * 都是 0，而前者的聚合是手工值要保留、后者应当归零。只靠明细表的 EXISTS 查询
 * 回答不了这个问题，因为明细被删光之后它和从未导入长得一模一样。
 */
@Entity
@Table(name = "expense_period_import_states",
    uniqueConstraints = {
        @UniqueConstraint(name = "uk_import_state_period",
            columnNames = {"family_id", "expense_period"})
    })
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ExpensePeriodImportState {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "family_id", nullable = false)
    private Long familyId;

    @Column(name = "expense_period", nullable = false, length = 7)
    private String expensePeriod;

    /** 首次导入时间。后续重跑不更新它 —— 这个字段回答的是「有没有导入过」。 */
    @CreationTimestamp
    @Column(name = "first_imported_at", nullable = false, updatable = false)
    private LocalDateTime firstImportedAt;

    @Column(name = "last_imported_at")
    private LocalDateTime lastImportedAt;
}
