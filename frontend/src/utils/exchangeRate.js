// Exchange rate utilities. Base currency is USD.
//
// Rates come from the exchange_rates table via the API. The table below is a
// fallback for the window before the fetch resolves, and for when it fails.
//
// It used to be the only source, and it drifted: CNY sat at 0.14 (7.14 per USD)
// while the database held 0.1493 (6.70). Every CNY total on the batch update
// pages was 6.7% low, and nothing failed — the figures were just wrong. Hence
// the fallback warns every time it is used. A stale rate that announces itself
// is recoverable; one that looks authoritative is not.

import { ref } from 'vue'

import { exchangeRateAPI } from '@/api/exchangeRate'

/** Last-resort rates. Approximate by construction — see the note above. */
const FALLBACK_RATES = {
  'USD': 1.0,
  'CNY': 0.1495,   // ≈ 6.69 CNY per USD
  'EUR': 1.08,
  'GBP': 1.27,
  'JPY': 0.0067,   // ≈ 150 JPY per USD
  'HKD': 0.13,     // ≈ 7.8 HKD per USD
  'AUD': 0.65,
  'CAD': 0.72,
  'SGD': 0.74,
  'KRW': 0.00075   // ≈ 1330 KRW per USD
}

/**
 * Newest live rate per currency, or null before a successful load.
 *
 * A ref rather than a plain object so that computed properties calling
 * getExchangeRate() re-evaluate when the rates arrive. Without it, a total
 * computed during the initial render would keep its fallback value for the
 * life of the page.
 */
const liveRates = ref(null)

/** In-flight request, so several pages mounting at once share one fetch. */
let pending = null

/**
 * Reduce the endpoint's rows to the newest rate per currency.
 *
 * `/exchange-rates` returns every active row — many dates per currency, in no
 * guaranteed order. Taking the last row seen would pin whichever date happened
 * to sort last.
 */
function newestByCurrency(rows) {
  const newest = {}
  const latestDate = {}

  for (const row of rows) {
    const code = row?.currency?.toUpperCase()
    const rate = Number(row?.rateToUsd)
    // Skipped rather than cached. Note Number(null) is 0 and passes
    // Number.isFinite, so the check has to be for a positive rate: caching 0
    // would render every amount in that currency as $0.00 — worse than stale,
    // because a zero looks like a real balance.
    if (!code || !Number.isFinite(rate) || rate <= 0) continue

    const date = row.effectiveDate || ''
    if (latestDate[code] === undefined || date > latestDate[code]) {
      latestDate[code] = date
      newest[code] = rate
    }
  }

  return newest
}

/**
 * Fetch live rates once and cache them. Never throws: a page that cannot reach
 * the API should still render, using the fallback table and saying so.
 *
 * @returns {Promise<void>}
 */
export async function loadExchangeRates() {
  if (liveRates.value) return
  if (pending) return pending

  pending = (async () => {
    try {
      const response = await exchangeRateAPI.getAllActive()
      const rows = response?.success ? response.data : null
      if (!Array.isArray(rows) || rows.length === 0) return

      const rates = newestByCurrency(rows)
      if (Object.keys(rates).length > 0) {
        liveRates.value = rates
      }
    } catch (error) {
      console.error('获取汇率失败，改用内置汇率（可能已过期）:', error)
    } finally {
      pending = null
    }
  })()

  return pending
}

/**
 * Rate converting one unit of `currency` into USD.
 *
 * Synchronous, because it is called from computed properties. Call
 * loadExchangeRates() on mount to make it return live values.
 *
 * @param {string} currency
 * @returns {number}
 */
export function getExchangeRate(currency) {
  if (!currency) return 1.0

  const code = currency.toUpperCase()
  if (code === 'USD') return 1.0

  const live = liveRates.value?.[code]
  if (live !== undefined) return live

  const fallback = FALLBACK_RATES[code]
  if (fallback === undefined) {
    console.warn(`未知币种 ${currency}，按 1.0 处理 —— 金额不会被折算`)
    return 1.0
  }

  console.warn(`${code} 使用内置汇率 ${fallback}（约 ${(1 / fallback).toFixed(2)} 每美元），可能已过期`)
  return fallback
}

/**
 * @param {number} amount
 * @param {string} currency
 * @returns {number} amount in USD
 */
export function convertToBaseCurrency(amount, currency) {
  if (!amount || amount === 0) return 0
  return amount * getExchangeRate(currency)
}

/** @returns {Array<string>} */
export function getSupportedCurrencies() {
  return Object.keys(FALLBACK_RATES)
}

/**
 * @param {string} currency
 * @returns {string}
 */
export function getCurrencySymbol(currency) {
  const symbols = {
    'CNY': '¥',
    'USD': '$',
    'EUR': '€',
    'GBP': '£',
    'JPY': '¥',
    'HKD': 'HK$',
    'AUD': 'A$',
    'CAD': 'C$',
    'SGD': 'S$',
    'KRW': '₩'
  }
  return symbols[currency] || currency + ' '
}
