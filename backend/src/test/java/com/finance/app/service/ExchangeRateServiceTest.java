package com.finance.app.service;

import com.finance.app.model.ExchangeRate;
import com.finance.app.repository.ExchangeRateRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("ExchangeRateService — 查不到汇率时的两种语义")
class ExchangeRateServiceTest {

    private static final LocalDate DATE = LocalDate.of(2026, 12, 31);

    @Mock private ExchangeRateRepository exchangeRateRepository;
    @InjectMocks private ExchangeRateService service;

    private ExchangeRate rate(String currency, String rateToUsd) {
        ExchangeRate r = new ExchangeRate();
        r.setCurrency(currency);
        r.setRateToUsd(new BigDecimal(rateToUsd));
        return r;
    }

    @Test
    @DisplayName("findRate 查不到时应该返回空，而不是 1.0")
    void findRateReturnsEmptyWhenThereIsNoRate() {
        // 这条是整件事的根：getExchangeRate 查不到时返回 1.0，于是
        // ¥5798.47 静默变成 $5798.47。要让调用方能发现这件事，
        // 必须有一个方法把「没有」如实说出来。
        when(exchangeRateRepository.findLatestRateByCurrencyAndDate(eq("CNY"), any()))
            .thenReturn(List.of());

        assertTrue(service.findRate("CNY", DATE).isEmpty(),
            "查不到汇率时 findRate 必须返回空；返回 1.0 会让折算结果看上去完全正常");
    }

    @Test
    @DisplayName("findRate 查到时应该返回那个汇率")
    void findRateReturnsTheRateWhenPresent() {
        when(exchangeRateRepository.findLatestRateByCurrencyAndDate(eq("CNY"), any()))
            .thenReturn(List.of(rate("CNY", "0.1495")));

        assertEquals(0, new BigDecimal("0.1495").compareTo(service.findRate("CNY", DATE).orElseThrow()));
    }

    @Test
    @DisplayName("USD 不查库，直接 1.0")
    void usdIsAPassThrough() {
        assertEquals(0, BigDecimal.ONE.compareTo(service.findRate("USD", DATE).orElseThrow()));
    }

    @Test
    @DisplayName("getExchangeRate 保持旧行为：查不到给 1.0")
    void getExchangeRateKeepsTheLenientFallback() {
        // 既有调用方依赖这个行为，本次不改它 —— 只是新增了一个能说「没有」的入口
        when(exchangeRateRepository.findLatestRateByCurrencyAndDate(eq("CNY"), any()))
            .thenReturn(List.of());

        assertEquals(0, BigDecimal.ONE.compareTo(service.getExchangeRate("CNY", DATE)));
    }
}
