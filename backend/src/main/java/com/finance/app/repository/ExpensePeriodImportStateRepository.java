package com.finance.app.repository;

import com.finance.app.model.ExpensePeriodImportState;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;

/**
 * 期间导入状态Repository
 */
@Repository
public interface ExpensePeriodImportStateRepository
        extends JpaRepository<ExpensePeriodImportState, Long> {

    boolean existsByFamilyIdAndExpensePeriod(Long familyId, String expensePeriod);

    Optional<ExpensePeriodImportState> findByFamilyIdAndExpensePeriod(
            Long familyId, String expensePeriod);
}
