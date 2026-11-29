package com.finance.app.service.liability;

import com.finance.app.dto.BatchRecordUpdateDTO;
import com.finance.app.dto.LiabilityAccountDTO;
import com.finance.app.dto.LiabilityRecordDTO;
import com.finance.app.model.LiabilityAccount;
import com.finance.app.model.LiabilityRecord;
import com.finance.app.model.LiabilityType;
import com.finance.app.repository.LiabilityAccountRepository;
import com.finance.app.repository.LiabilityRecordRepository;
import com.finance.app.repository.LiabilityTypeRepository;
import com.finance.app.service.ExchangeRateService;
import com.finance.app.service.ProtectedDataType;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class LiabilityService {

    private final LiabilityAccountRepository accountRepository;
    private final LiabilityRecordRepository recordRepository;
    private final LiabilityTypeRepository liabilityTypeRepository;
    private final com.finance.app.repository.UserRepository userRepository;
    private final com.finance.app.repository.AssetAccountRepository assetAccountRepository;
    private final ExchangeRateService exchangeRateService;
    private final com.finance.app.service.DataProtectionService dataProtectionService;

    // ========== Liability Type Operations ==========

    public List<LiabilityType> getAllLiabilityTypes() {
        return liabilityTypeRepository.findAllByOrderByDisplayOrderAsc();
    }

    // ========== Account Operations ==========

    public List<LiabilityAccountDTO> getAllAccounts(Long userId, Long familyId) {
        List<LiabilityAccount> accounts;
        // 优先级：familyId > userId > 所有账户
        if (familyId != null) {
            accounts = accountRepository.findByFamilyIdAndIsActiveTrue(familyId);
        } else if (userId != null) {
            accounts = accountRepository.findByUserIdAndIsActiveTrue(userId);
        } else {
            accounts = accountRepository.findAll().stream()
                    .filter(LiabilityAccount::getIsActive)
                    .collect(Collectors.toList());
        }
        if (accounts.isEmpty()) return List.of();

        // 批量预加载所有依赖数据，避免 N+1 查询
        List<Long> accountIds = accounts.stream().map(LiabilityAccount::getId).collect(Collectors.toList());
        Set<Long> userIds = accounts.stream().map(LiabilityAccount::getUserId).collect(Collectors.toSet());

        // 1. 批量加载用户
        Map<Long, com.finance.app.model.User> userMap = userRepository.findAllById(userIds)
                .stream().collect(Collectors.toMap(com.finance.app.model.User::getId, u -> u));

        // 2. 批量加载每个账户的最新记录
        Map<Long, LiabilityRecord> latestRecordMap = recordRepository.findLatestByAccountIds(accountIds)
                .stream().collect(Collectors.toMap(LiabilityRecord::getAccountId, r -> r, (a, b) -> a));

        // 3. 批量加载汇率（按 currency+date 去重）
        Map<String, BigDecimal> exchangeRateCache = new HashMap<>();
        latestRecordMap.values().forEach(record -> {
            String currency = record.getCurrency();
            LocalDate date = record.getRecordDate();
            if (currency != null && !currency.equalsIgnoreCase("USD") && date != null) {
                String key = currency + ":" + date;
                exchangeRateCache.computeIfAbsent(key, k -> exchangeRateService.getExchangeRate(currency, date));
            }
        });

        // 4. 批量加载关联资产账户
        Set<Long> linkedIds = accounts.stream()
                .map(LiabilityAccount::getLinkedAssetAccountId)
                .filter(id -> id != null)
                .collect(Collectors.toSet());
        Map<Long, String> linkedAccountNameMap = linkedIds.isEmpty() ? Map.of() :
                assetAccountRepository.findAllById(linkedIds).stream()
                        .collect(Collectors.toMap(
                                com.finance.app.model.AssetAccount::getId,
                                com.finance.app.model.AssetAccount::getAccountName));

        // 用预加载数据构建 DTO（无额外 DB 查询）
        return accounts.stream().map(account -> {
            LiabilityAccountDTO dto = new LiabilityAccountDTO();
            dto.setId(account.getId());
            dto.setUserId(account.getUserId());
            dto.setLiabilityTypeId(account.getLiabilityTypeId());
            dto.setAccountName(account.getAccountName());
            dto.setAccountNumber(account.getAccountNumber());
            dto.setInstitution(account.getInstitution());
            dto.setCurrency(account.getCurrency());
            dto.setInterestRate(account.getInterestRate());
            dto.setOriginalAmount(account.getOriginalAmount());
            dto.setStartDate(account.getStartDate());
            dto.setEndDate(account.getEndDate());
            dto.setMonthlyPayment(account.getMonthlyPayment());
            dto.setNotes(account.getNotes());
            dto.setIsActive(account.getIsActive());
            dto.setCreatedAt(account.getCreatedAt());
            dto.setUpdatedAt(account.getUpdatedAt());

            com.finance.app.model.User user = userMap.get(account.getUserId());
            if (user != null) {
                dto.setUserName(user.getFullName() != null ? user.getFullName() : user.getUsername());
            }

            if (account.getLiabilityType() != null) {
                dto.setLiabilityTypeName(account.getLiabilityType().getChineseName());
                dto.setLiabilityTypeCode(account.getLiabilityType().getType());
                dto.setLiabilityTypeIcon(account.getLiabilityType().getIcon());
            }

            LiabilityRecord latest = latestRecordMap.get(account.getId());
            if (latest != null) {
                dto.setLatestBalance(latest.getOutstandingBalance());
                dto.setLatestRecordDate(latest.getRecordDate());
                if (latest.getOutstandingBalance() != null && latest.getCurrency() != null) {
                    String key = latest.getCurrency() + ":" + latest.getRecordDate();
                    BigDecimal rate = exchangeRateCache.getOrDefault(key, BigDecimal.ONE);
                    dto.setLatestBalanceInBaseCurrency(latest.getOutstandingBalance().multiply(rate));
                }
            }

            dto.setLinkedAssetAccountId(account.getLinkedAssetAccountId());
            if (account.getLinkedAssetAccountId() != null) {
                dto.setLinkedAssetAccountName(linkedAccountNameMap.get(account.getLinkedAssetAccountId()));
            }

            return dto;
        }).collect(Collectors.toList());
    }

    public LiabilityAccount getAccountById(Long accountId) {
        return accountRepository.findById(accountId)
                .orElseThrow(() -> new RuntimeException("Account not found with id: " + accountId));
    }

    @Transactional
    public LiabilityAccount createAccount(LiabilityAccount account) {
        return accountRepository.save(account);
    }

    @Transactional
    public LiabilityAccount updateAccount(Long accountId, LiabilityAccount accountDetails) {
        LiabilityAccount account = getAccountById(accountId);
        account.setUserId(accountDetails.getUserId());
        account.setLiabilityTypeId(accountDetails.getLiabilityTypeId());
        account.setAccountName(accountDetails.getAccountName());
        account.setAccountNumber(accountDetails.getAccountNumber());
        account.setInstitution(accountDetails.getInstitution());
        account.setCurrency(accountDetails.getCurrency());
        account.setInterestRate(accountDetails.getInterestRate());
        account.setOriginalAmount(accountDetails.getOriginalAmount());
        account.setStartDate(accountDetails.getStartDate());
        account.setEndDate(accountDetails.getEndDate());
        account.setMonthlyPayment(accountDetails.getMonthlyPayment());
        account.setNotes(accountDetails.getNotes());
        return accountRepository.save(account);
    }

    @Transactional
    public void deleteAccount(Long accountId) {
        LiabilityAccount account = getAccountById(accountId);

        // 数据保护：检查是否属于受保护的家庭
        Long familyId = getFamilyIdByUserId(account.getUserId());
        dataProtectionService.validateDeleteOperation(familyId, ProtectedDataType.LIABILITY, "删除负债账户: " + account.getAccountName());

        // 检查是否有关联的负债记录
        boolean hasRecords = recordRepository.existsByAccountId(accountId);

        if (hasRecords) {
            // 如果有记录，只能标记为inactive（软删除）
            account.setIsActive(false);
            accountRepository.save(account);
        } else {
            // 如果没有记录，可以真正删除
            accountRepository.delete(account);
        }
    }

    // ========== Record Operations ==========

    public List<LiabilityRecordDTO> getAccountRecords(Long accountId) {
        List<LiabilityRecord> records = recordRepository.findByAccountIdOrderByRecordDateDesc(accountId);
        return records.stream().map(this::convertToRecordDTO).collect(Collectors.toList());
    }

    @Transactional
    public LiabilityRecord createRecord(LiabilityRecord record) {
        // 检查是否已存在同一日期的记录
        if (recordRepository.existsByAccountIdAndRecordDate(record.getAccountId(), record.getRecordDate())) {
            throw new RuntimeException("Record already exists for this date");
        }

        // 自动从账户获取userId
        LiabilityAccount account = getAccountById(record.getAccountId());
        record.setUserId(account.getUserId());

        return recordRepository.save(record);
    }

    public LiabilityRecordDTO getRecordById(Long recordId) {
        LiabilityRecord record = recordRepository.findById(recordId)
                .orElseThrow(() -> new RuntimeException("Record not found with id: " + recordId));
        return convertToRecordDTO(record);
    }

    @Transactional
    public LiabilityRecord updateRecord(Long recordId, LiabilityRecord recordDetails) {
        LiabilityRecord record = recordRepository.findById(recordId)
                .orElseThrow(() -> new RuntimeException("Record not found with id: " + recordId));

        // Update basic fields
        record.setRecordDate(recordDetails.getRecordDate());
        record.setOutstandingBalance(recordDetails.getOutstandingBalance());
        record.setCurrency(recordDetails.getCurrency());
        record.setPaymentAmount(recordDetails.getPaymentAmount());
        record.setPrincipalPayment(recordDetails.getPrincipalPayment());
        record.setInterestPayment(recordDetails.getInterestPayment());
        record.setNotes(recordDetails.getNotes());

        return recordRepository.save(record);
    }

    @Transactional
    public void deleteRecord(Long recordId) {
        LiabilityRecord record = recordRepository.findById(recordId)
            .orElseThrow(() -> new RuntimeException("Record not found with id: " + recordId));

        LiabilityAccount account = getAccountById(record.getAccountId());
        Long familyId = getFamilyIdByUserId(account.getUserId());
        dataProtectionService.validateDeleteOperation(familyId, ProtectedDataType.LIABILITY, "删除负债记录");

        recordRepository.deleteById(recordId);
    }

    // 检查哪些账户在指定日期已有记录
    public List<Long> checkExistingRecords(LocalDate recordDate, List<Long> accountIds) {
        List<Long> existingAccountIds = new ArrayList<>();
        for (Long accountId : accountIds) {
            if (recordRepository.existsByAccountIdAndRecordDate(accountId, recordDate)) {
                existingAccountIds.add(accountId);
            }
        }
        return existingAccountIds;
    }

    // 获取指定日期账户的之前值(离该日期最近但不晚于该日期的记录)
    public java.util.Map<String, Object> getAccountValueAtDate(Long accountId, LocalDate targetDate) {
        java.util.Map<String, Object> result = new java.util.HashMap<>();

        // 检查该日期是否已有记录
        boolean hasExactRecord = recordRepository.existsByAccountIdAndRecordDate(accountId, targetDate);
        result.put("hasExactRecord", hasExactRecord);

        if (hasExactRecord) {
            // 如果该日期已有记录,返回该记录的值
            var record = recordRepository.findByAccountIdAndRecordDate(accountId, targetDate);
            record.ifPresent(r -> {
                result.put("amount", r.getOutstandingBalance());
                result.put("recordDate", r.getRecordDate());
                result.put("currency", r.getCurrency());
            });
        } else {
            // 查找该日期之前最近的记录
            var previousRecord = recordRepository.findLatestByAccountIdBeforeOrOnDate(accountId, targetDate);
            previousRecord.ifPresent(r -> {
                result.put("amount", r.getOutstandingBalance());
                result.put("recordDate", r.getRecordDate());
                result.put("currency", r.getCurrency());
            });
        }

        return result;
    }

    // 批量更新负债记录
    @Transactional
    public List<LiabilityRecordDTO> batchUpdateRecords(BatchRecordUpdateDTO batchUpdate) {
        LocalDate recordDate = batchUpdate.getRecordDate();
        if (recordDate == null) {
            recordDate = LocalDate.now();
        }

        List<LiabilityRecord> savedRecords = new ArrayList<>();
        final LocalDate finalRecordDate = recordDate;
        boolean overwriteExisting = batchUpdate.getOverwriteExisting() != null && batchUpdate.getOverwriteExisting();

        for (BatchRecordUpdateDTO.AccountUpdate accountUpdate : batchUpdate.getAccounts()) {
            // 获取账户信息
            LiabilityAccount account = getAccountById(accountUpdate.getAccountId());

            // 检查是否已存在该日期的记录
            LiabilityRecord record = null;
            var existingRecordOpt = recordRepository.findByAccountIdAndRecordDate(
                accountUpdate.getAccountId(), finalRecordDate);

            if (existingRecordOpt.isPresent()) {
                if (overwriteExisting) {
                    // 覆盖已存在的记录
                    record = existingRecordOpt.get();
                } else {
                    // 跳过这个账户
                    continue;
                }
            }

            if (record == null) {
                // 创建新记录
                record = new LiabilityRecord();
                record.setAccountId(accountUpdate.getAccountId());
                record.setUserId(account.getUserId());
                record.setRecordDate(finalRecordDate);
            }

            // 更新记录数据 - 对于负债，使用amount字段作为余额
            record.setOutstandingBalance(accountUpdate.getAmount());

            // 设置币种
            String currency = accountUpdate.getCurrency() != null ? accountUpdate.getCurrency() : account.getCurrency();
            record.setCurrency(currency);

            // 保存记录
            LiabilityRecord saved = recordRepository.save(record);
            savedRecords.add(saved);
        }

        // 转换为DTO返回，避免序列化懒加载代理对象
        return savedRecords.stream()
                .map(this::convertToRecordDTO)
                .collect(Collectors.toList());
    }

    // ========== Helper Methods ==========

    public LiabilityAccountDTO convertAccountToDTO(LiabilityAccount account) {
        LiabilityAccountDTO dto = new LiabilityAccountDTO();
        dto.setId(account.getId());
        dto.setUserId(account.getUserId());
        dto.setLiabilityTypeId(account.getLiabilityTypeId());
        dto.setAccountName(account.getAccountName());
        dto.setAccountNumber(account.getAccountNumber());
        dto.setInstitution(account.getInstitution());
        dto.setCurrency(account.getCurrency());
        dto.setInterestRate(account.getInterestRate());
        dto.setOriginalAmount(account.getOriginalAmount());
        dto.setStartDate(account.getStartDate());
        dto.setEndDate(account.getEndDate());
        dto.setMonthlyPayment(account.getMonthlyPayment());
        dto.setNotes(account.getNotes());
        dto.setIsActive(account.getIsActive());
        dto.setCreatedAt(account.getCreatedAt());
        dto.setUpdatedAt(account.getUpdatedAt());

        // 获取用户信息
        userRepository.findById(account.getUserId())
                .ifPresent(user -> dto.setUserName(user.getFullName() != null ? user.getFullName() : user.getUsername()));

        // 获取负债类型信息
        if (account.getLiabilityType() != null) {
            dto.setLiabilityTypeName(account.getLiabilityType().getChineseName());
            dto.setLiabilityTypeCode(account.getLiabilityType().getType());
            dto.setLiabilityTypeIcon(account.getLiabilityType().getIcon());
        }

        // 获取最新余额和记录日期
        recordRepository.findLatestByAccountId(account.getId())
                .ifPresent(record -> {
                    dto.setLatestBalance(record.getOutstandingBalance());  // 原币种余额
                    dto.setLatestRecordDate(record.getRecordDate());

                    // 计算基准货币余额（USD）
                    if (record.getOutstandingBalance() != null && record.getCurrency() != null) {
                        BigDecimal rate = exchangeRateService.getExchangeRate(
                            record.getCurrency(),
                            record.getRecordDate()
                        );
                        BigDecimal balanceInUSD = record.getOutstandingBalance().multiply(rate);
                        dto.setLatestBalanceInBaseCurrency(balanceInUSD);
                    }
                });

        // 获取关联的资产账户信息
        dto.setLinkedAssetAccountId(account.getLinkedAssetAccountId());
        if (account.getLinkedAssetAccountId() != null) {
            assetAccountRepository.findById(account.getLinkedAssetAccountId())
                    .ifPresent(linkedAccount -> dto.setLinkedAssetAccountName(linkedAccount.getAccountName()));
        }

        return dto;
    }

    public LiabilityRecordDTO convertToRecordDTO(LiabilityRecord record) {
        LiabilityRecordDTO dto = new LiabilityRecordDTO();
        dto.setId(record.getId());
        dto.setAccountId(record.getAccountId());
        dto.setRecordDate(record.getRecordDate());
        dto.setOutstandingBalance(record.getOutstandingBalance());
        dto.setCurrency(record.getCurrency());
        dto.setPaymentAmount(record.getPaymentAmount());
        dto.setPrincipalPayment(record.getPrincipalPayment());
        dto.setInterestPayment(record.getInterestPayment());
        dto.setNotes(record.getNotes());

        if (record.getAccount() != null) {
            dto.setAccountName(record.getAccount().getAccountName());
        }

        return dto;
    }

    /**
     * 根据userId获取familyId
     * 用于数据保护验证
     */
    private Long getFamilyIdByUserId(Long userId) {
        if (userId == null) {
            return null;
        }
        return userRepository.findById(userId)
            .map(com.finance.app.model.User::getFamilyId)
            .orElse(null);
    }
}
