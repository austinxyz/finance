package com.finance.app.service;

import com.finance.app.model.ExchangeRate;
import com.finance.app.repository.ExchangeRateRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Map;

@Service
public class ExchangeRateService {

    @Autowired
    private ExchangeRateRepository exchangeRateRepository;

    @Autowired
    private ExchangeRateAPIService exchangeRateAPIService;

    /**
     * 获取所有启用的汇率，按生效日期降序排列
     */
    public List<ExchangeRate> getAllActiveRates() {
        return exchangeRateRepository.findByIsActiveTrueOrderByEffectiveDateDesc();
    }

    /**
     * 获取所有汇率（包括停用的），按生效日期降序排列
     */
    public List<ExchangeRate> getAllRates() {
        return exchangeRateRepository.findAllByOrderByEffectiveDateDesc();
    }

    /**
     * 获取特定货币的所有汇率
     */
    public List<ExchangeRate> getRatesByCurrency(String currency) {
        return exchangeRateRepository.findByCurrencyOrderByEffectiveDateDesc(currency);
    }

    /**
     * 获取特定货币在指定日期或之前的最新汇率。
     *
     * <p><b>查不到时返回 1.0，而不是报错。</b>对于只是展示一个大概数字的地方这样
     * 尚可，但凡是要把金额相加的调用方都不应该用它 —— ¥5798.47 会静默变成
     * $5798.47，而算出来的合计看上去完全正常。那些地方请用 {@link #findRate}。
     */
    public BigDecimal getExchangeRate(String currency, LocalDate date) {
        return findRate(currency, date).orElse(BigDecimal.ONE);
    }

    /**
     * 查特定货币在指定日期或之前的最新汇率，查不到时返回空。
     *
     * <p>与 {@link #getExchangeRate} 的区别只有一个：它让「没有汇率」这件事
     * 可以被调用方看见。做货币折算并相加时必须用这个 —— 把缺失的汇率当成 1.0
     * 得到的是一个没人会怀疑的错数字。
     */
    public Optional<BigDecimal> findRate(String currency, LocalDate date) {
        if (currency == null || currency.equalsIgnoreCase("USD")) {
            return Optional.of(BigDecimal.ONE);
        }

        List<ExchangeRate> rates = exchangeRateRepository.findLatestRateByCurrencyAndDate(
            currency.toUpperCase(),
            date
        );

        return rates.isEmpty() ? Optional.empty() : Optional.of(rates.get(0).getRateToUsd());
    }

    /**
     * 获取特定货币的当前最新汇率
     */
    public BigDecimal getCurrentExchangeRate(String currency) {
        return getExchangeRate(currency, LocalDate.now());
    }

    /**
     * 获取特定日期的所有汇率
     */
    public List<ExchangeRate> getRatesByDate(LocalDate effectiveDate) {
        return exchangeRateRepository.findByEffectiveDateOrderByCurrency(effectiveDate);
    }

    /**
     * 创建新的汇率记录
     */
    @Transactional
    public ExchangeRate createExchangeRate(ExchangeRate exchangeRate) {
        // 检查是否已存在相同货币和日期的汇率
        Optional<ExchangeRate> existing = exchangeRateRepository.findByCurrencyAndEffectiveDate(
            exchangeRate.getCurrency(),
            exchangeRate.getEffectiveDate()
        );

        if (existing.isPresent()) {
            throw new IllegalArgumentException(
                "汇率已存在: " + exchangeRate.getCurrency() + " - " + exchangeRate.getEffectiveDate()
            );
        }

        return exchangeRateRepository.save(exchangeRate);
    }

    /**
     * 更新汇率记录
     */
    @Transactional
    public ExchangeRate updateExchangeRate(Long id, ExchangeRate updatedRate) {
        ExchangeRate existingRate = exchangeRateRepository.findById(id)
            .orElseThrow(() -> new IllegalArgumentException("汇率记录不存在: " + id));

        // 如果货币或日期发生变化，检查是否会导致重复
        if (!existingRate.getCurrency().equals(updatedRate.getCurrency()) ||
            !existingRate.getEffectiveDate().equals(updatedRate.getEffectiveDate())) {

            Optional<ExchangeRate> duplicate = exchangeRateRepository.findByCurrencyAndEffectiveDate(
                updatedRate.getCurrency(),
                updatedRate.getEffectiveDate()
            );

            if (duplicate.isPresent() && !duplicate.get().getId().equals(id)) {
                throw new IllegalArgumentException(
                    "汇率已存在: " + updatedRate.getCurrency() + " - " + updatedRate.getEffectiveDate()
                );
            }
        }

        existingRate.setCurrency(updatedRate.getCurrency());
        existingRate.setRateToUsd(updatedRate.getRateToUsd());
        existingRate.setEffectiveDate(updatedRate.getEffectiveDate());
        existingRate.setSource(updatedRate.getSource());
        existingRate.setNotes(updatedRate.getNotes());
        existingRate.setIsActive(updatedRate.getIsActive());

        return exchangeRateRepository.save(existingRate);
    }

    /**
     * 删除汇率记录
     */
    @Transactional
    public void deleteExchangeRate(Long id) {
        ExchangeRate exchangeRate = exchangeRateRepository.findById(id)
            .orElseThrow(() -> new IllegalArgumentException("汇率记录不存在: " + id));

        exchangeRateRepository.delete(exchangeRate);
    }

    /**
     * 停用汇率记录（软删除）
     */
    @Transactional
    public ExchangeRate deactivateExchangeRate(Long id) {
        ExchangeRate exchangeRate = exchangeRateRepository.findById(id)
            .orElseThrow(() -> new IllegalArgumentException("汇率记录不存在: " + id));

        exchangeRate.setIsActive(false);
        return exchangeRateRepository.save(exchangeRate);
    }

    /**
     * 初始化默认汇率
     */
    @Transactional
    public void initializeDefaultRates() {
        LocalDate today = LocalDate.now();

        // 检查是否已有今天的汇率
        List<ExchangeRate> existingRates = exchangeRateRepository.findByEffectiveDateOrderByCurrency(today);
        if (!existingRates.isEmpty()) {
            return; // 已有数据，不需要初始化
        }

        // 创建默认汇率
        createDefaultRate("CNY", new BigDecimal("0.14"), today, "系统初始化");
        createDefaultRate("EUR", new BigDecimal("1.08"), today, "系统初始化");
        createDefaultRate("GBP", new BigDecimal("1.27"), today, "系统初始化");
        createDefaultRate("JPY", new BigDecimal("0.0067"), today, "系统初始化");
        createDefaultRate("AUD", new BigDecimal("0.65"), today, "系统初始化");
        createDefaultRate("CAD", new BigDecimal("0.72"), today, "系统初始化");
    }

    private void createDefaultRate(String currency, BigDecimal rate, LocalDate date, String source) {
        ExchangeRate exchangeRate = new ExchangeRate();
        exchangeRate.setCurrency(currency);
        exchangeRate.setRateToUsd(rate);
        exchangeRate.setEffectiveDate(date);
        exchangeRate.setSource(source);
        exchangeRate.setIsActive(true);
        exchangeRateRepository.save(exchangeRate);
    }

    /**
     * 从第三方API获取并批量保存汇率
     */
    @Transactional
    public List<ExchangeRate> fetchAndSaveRatesFromAPI(LocalDate date) {
        List<ExchangeRate> savedRates = new ArrayList<>();

        try {
            // 从API获取汇率
            Map<String, BigDecimal> rates = exchangeRateAPIService.fetchRatesForDate(date);

            // 批量保存
            for (Map.Entry<String, BigDecimal> entry : rates.entrySet()) {
                String currency = entry.getKey();
                BigDecimal rate = entry.getValue();

                // 检查是否已存在
                Optional<ExchangeRate> existing = exchangeRateRepository.findByCurrencyAndEffectiveDate(
                    currency, date
                );

                ExchangeRate exchangeRate;
                if (existing.isPresent()) {
                    // 更新现有记录
                    exchangeRate = existing.get();
                    exchangeRate.setRateToUsd(rate);
                    exchangeRate.setSource("Frankfurter API");
                    exchangeRate.setIsActive(true);
                } else {
                    // 创建新记录
                    exchangeRate = new ExchangeRate();
                    exchangeRate.setCurrency(currency);
                    exchangeRate.setRateToUsd(rate);
                    exchangeRate.setEffectiveDate(date);
                    exchangeRate.setSource("Frankfurter API");
                    exchangeRate.setIsActive(true);
                }

                savedRates.add(exchangeRateRepository.save(exchangeRate));
            }

        } catch (Exception e) {
            throw new RuntimeException("从API获取汇率失败: " + e.getMessage(), e);
        }

        return savedRates;
    }

    /**
     * 获取特定货币在日期范围内的汇率
     */
    public List<ExchangeRate> getRatesByCurrencyAndDateRange(String currency, LocalDate startDate, LocalDate endDate) {
        return exchangeRateRepository.findByCurrencyAndDateRange(currency, startDate, endDate);
    }
}
