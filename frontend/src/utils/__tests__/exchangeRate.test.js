/**
 * The hardcoded table this module shipped with drifted to 7.14 CNY/USD while
 * the exchange_rates table held 6.70 — a 6.7% error on every CNY total the
 * batch update pages displayed. Nothing failed; the numbers were simply wrong.
 *
 * So these tests pin down two things the old module could not express: that a
 * live rate wins over the baked-in one, and that falling back is loud.
 */

import { beforeEach, describe, expect, it, vi } from 'vitest'

const getAllActive = vi.fn()
vi.mock('@/api/exchangeRate', () => ({
  exchangeRateAPI: {
    getAllActive: (...args) => getAllActive(...args)
  }
}))

let mod

beforeEach(async () => {
  vi.resetModules()
  getAllActive.mockReset()
  vi.restoreAllMocks()
  mod = await import('../exchangeRate.js')
})

const rate = (currency, rateToUsd, effectiveDate) => ({ currency, rateToUsd, effectiveDate })

describe('getExchangeRate before any load', () => {
  it('uses the built-in rate so a page renders rather than showing nothing', () => {
    expect(mod.getExchangeRate('CNY')).toBeCloseTo(0.1495, 4)
  })

  it('warns, because a built-in rate is a guess with a shelf life', () => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {})
    mod.getExchangeRate('CNY')
    expect(warn).toHaveBeenCalled()
  })

  it('treats USD as 1 without warning', () => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {})
    expect(mod.getExchangeRate('USD')).toBe(1.0)
    expect(warn).not.toHaveBeenCalled()
  })
})

describe('loadExchangeRates', () => {
  it('prefers the live rate over the built-in one', async () => {
    getAllActive.mockResolvedValue({
      success: true,
      data: [rate('CNY', 0.14930721, '2026-09-19')]
    })
    await mod.loadExchangeRates()
    expect(mod.getExchangeRate('CNY')).toBe(0.14930721)
  })

  it('keeps the newest rate per currency, not the last row returned', async () => {
    /** The endpoint returns every active row in no guaranteed order. Picking
     *  by array position would silently pin an old rate. */
    getAllActive.mockResolvedValue({
      success: true,
      data: [
        rate('CNY', 0.1370, '2024-12-31'),
        rate('CNY', 0.14930721, '2026-09-19'),
        rate('CNY', 0.1429, '2025-12-31')
      ]
    })
    await mod.loadExchangeRates()
    expect(mod.getExchangeRate('CNY')).toBe(0.14930721)
  })

  it('handles several currencies independently', async () => {
    getAllActive.mockResolvedValue({
      success: true,
      data: [
        rate('CNY', 0.1493, '2026-09-19'),
        rate('EUR', 1.16, '2026-09-18'),
        rate('EUR', 1.10, '2025-01-01')
      ]
    })
    await mod.loadExchangeRates()
    expect(mod.getExchangeRate('CNY')).toBe(0.1493)
    expect(mod.getExchangeRate('EUR')).toBe(1.16)
  })

  it('stops warning once a live rate is in hand', async () => {
    getAllActive.mockResolvedValue({ success: true, data: [rate('CNY', 0.1493, '2026-09-19')] })
    await mod.loadExchangeRates()
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {})
    mod.getExchangeRate('CNY')
    expect(warn).not.toHaveBeenCalled()
  })

  it('still warns for a currency the live data does not cover', async () => {
    getAllActive.mockResolvedValue({ success: true, data: [rate('CNY', 0.1493, '2026-09-19')] })
    await mod.loadExchangeRates()
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {})
    expect(mod.getExchangeRate('JPY')).toBeCloseTo(0.0067, 4)
    expect(warn).toHaveBeenCalled()
  })

  it('falls back to the built-in table when the request throws', async () => {
    getAllActive.mockRejectedValue(new Error('network down'))
    vi.spyOn(console, 'error').mockImplementation(() => {})
    await expect(mod.loadExchangeRates()).resolves.not.toThrow()
    expect(mod.getExchangeRate('CNY')).toBeCloseTo(0.1495, 4)
  })

  it('falls back when the response reports failure', async () => {
    getAllActive.mockResolvedValue({ success: false, error: 'nope' })
    await mod.loadExchangeRates()
    expect(mod.getExchangeRate('CNY')).toBeCloseTo(0.1495, 4)
  })

  it('ignores rows with no usable rate instead of poisoning the cache', async () => {
    getAllActive.mockResolvedValue({
      success: true,
      data: [rate('CNY', null, '2026-09-19'), rate('CNY', 0.1429, '2025-12-31')]
    })
    await mod.loadExchangeRates()
    expect(mod.getExchangeRate('CNY')).toBe(0.1429)
  })

  it('fetches once even when several pages ask concurrently', async () => {
    getAllActive.mockResolvedValue({ success: true, data: [rate('CNY', 0.1493, '2026-09-19')] })
    await Promise.all([mod.loadExchangeRates(), mod.loadExchangeRates(), mod.loadExchangeRates()])
    expect(getAllActive).toHaveBeenCalledTimes(1)
  })
})

describe('convertToBaseCurrency', () => {
  it('multiplies by the live rate', async () => {
    getAllActive.mockResolvedValue({ success: true, data: [rate('CNY', 0.14930721, '2026-09-19')] })
    await mod.loadExchangeRates()
    expect(mod.convertToBaseCurrency(800000, 'CNY')).toBeCloseTo(119445.77, 2)
  })

  it('returns 0 for an empty amount', () => {
    expect(mod.convertToBaseCurrency(0, 'CNY')).toBe(0)
  })
})

describe('unknown currency', () => {
  it('returns 1.0 and warns rather than throwing mid-render', () => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {})
    expect(mod.getExchangeRate('XYZ')).toBe(1.0)
    expect(warn).toHaveBeenCalled()
  })
})
