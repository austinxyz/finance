package com.finance.app.service.protection;

import com.finance.app.service.ProtectedDataType;
import com.finance.app.exception.ProtectedDataException;
import com.finance.app.model.*;
import com.finance.app.repository.*;
import com.finance.app.service.DataProtectionService;
import com.finance.app.service.PropertyRecordService;
import com.finance.app.service.RunwayReportService;
import com.finance.app.service.expense.ExpenseBudgetService;
import com.finance.app.service.investment.InvestmentTransactionService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 保护边界回归测试：受保护家庭的数据不能通过任何删除路径被删除。
 * 覆盖此前完全绕过 DataProtectionService 的四条路径。
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("Delete protection boundary")
class DeleteProtectionBoundaryTest {

    /** @Nested 类不共享外层的 @Mock，所以每个嵌套类各自声明一个。 */
    private static void protect(DataProtectionService mock, Long familyId) {
        doThrow(new ProtectedDataException(familyId, "删除"))
            .when(mock).validateDeleteOperation(
                eq(familyId), any(ProtectedDataType.class), anyString());
    }

    @Nested
    @DisplayName("RunwayReportService.deleteReport")
    class RunwayReportDelete {
        @Mock private DataProtectionService dataProtectionService;
        @Mock private RunwayReportRepository runwayReportRepository;
        @Mock private ExpenseCategoryMajorRepository expenseCategoryMajorRepository;
        @InjectMocks private RunwayReportService service;

        @Test
        @DisplayName("受保护家庭的报告不能删除")
        void blocksProtectedFamily() {
            RunwayReport report = new RunwayReport();
            report.setId(5L);
            report.setFamilyId(1L);
            when(runwayReportRepository.findById(5L)).thenReturn(Optional.of(report));
            protect(dataProtectionService, 1L);

            assertThrows(ProtectedDataException.class, () -> service.deleteReport(5L, 1L));
            verify(runwayReportRepository, never()).delete(any());
        }
    }

    @Nested
    @DisplayName("ExpenseBudgetService.deleteBudget")
    class BudgetDelete {
        @Mock private DataProtectionService dataProtectionService;
        @Mock private ExpenseBudgetRepository budgetRepository;
        @Mock private ExpenseCategoryMajorRepository majorCategoryRepository;
        @Mock private ExpenseCategoryMinorRepository minorCategoryRepository;
        @InjectMocks private ExpenseBudgetService service;

        @Test
        @DisplayName("受保护家庭的预算不能删除")
        void blocksProtectedFamily() {
            ExpenseBudget budget = new ExpenseBudget();
            budget.setId(7L);
            budget.setFamilyId(1L);
            when(budgetRepository.findById(7L)).thenReturn(Optional.of(budget));
            protect(dataProtectionService, 1L);

            assertThrows(ProtectedDataException.class, () -> service.deleteBudget(7L));
            verify(budgetRepository, never()).deleteById(anyLong());
        }
    }

    @Nested
    @DisplayName("InvestmentTransactionService.deleteTransaction")
    class InvestmentTransactionDelete {
        @Mock private DataProtectionService dataProtectionService;
        @Mock private InvestmentTransactionRepository transactionRepository;
        @Mock private AssetAccountRepository assetAccountRepository;
        @Mock private UserRepository userRepository;
        @Mock private AssetRecordRepository assetRecordRepository;
        @Mock private com.finance.app.service.ExchangeRateService exchangeRateService;
        @InjectMocks private InvestmentTransactionService service;

        @Test
        @DisplayName("受保护家庭的投资交易不能删除")
        void blocksProtectedFamily() {
            InvestmentTransaction tx = new InvestmentTransaction();
            tx.setId(9L);
            tx.setAccountId(3L);
            AssetAccount account = new AssetAccount();
            account.setId(3L);
            account.setUserId(2L);
            User user = new User();
            user.setId(2L);
            user.setFamilyId(1L);

            when(transactionRepository.findById(9L)).thenReturn(Optional.of(tx));
            when(assetAccountRepository.findById(3L)).thenReturn(Optional.of(account));
            when(userRepository.findById(2L)).thenReturn(Optional.of(user));
            protect(dataProtectionService, 1L);

            assertThrows(ProtectedDataException.class, () -> service.deleteTransaction(9L));
            verify(transactionRepository, never()).deleteById(anyLong());
        }
    }

    @Nested
    @DisplayName("PropertyRecordService.delete")
    class PropertyDelete {
        @Mock private DataProtectionService dataProtectionService;
        @Mock private PropertyRecordRepository propertyRecordRepository;
        @Mock private AssetAccountRepository assetAccountRepository;
        @Mock private UserRepository userRepository;
        @InjectMocks private PropertyRecordService service;

        @Test
        @DisplayName("受保护家庭的房产记录不能删除")
        void blocksProtectedFamily() {
            PropertyRecord record = new PropertyRecord();
            record.setId(4L);
            record.setAssetAccountId(3L);
            AssetAccount account = new AssetAccount();
            account.setId(3L);
            account.setUserId(2L);
            User user = new User();
            user.setId(2L);
            user.setFamilyId(1L);

            when(propertyRecordRepository.findById(4L)).thenReturn(Optional.of(record));
            when(assetAccountRepository.findById(3L)).thenReturn(Optional.of(account));
            when(userRepository.findById(2L)).thenReturn(Optional.of(user));
            protect(dataProtectionService, 1L);

            assertThrows(ProtectedDataException.class, () -> service.delete(4L));
            verify(propertyRecordRepository, never()).deleteById(anyLong());
        }
    }
}
