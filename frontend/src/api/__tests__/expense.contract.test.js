import { describe, it, expect } from 'vitest'
import * as expenseModule from '../expense'

/**
 * 组件测试把整个 API 模块 mock 掉，于是一个根本不存在的导出也能让测试全绿，
 * 而页面一挂载就炸 —— 这正是 ExpenseDetail 里 `expenseAPI` 发生过的事。
 * 这几条打的是真实模块，补上那道缝。
 */
describe('api/expense 的导出契约', () => {
  it('导出组件实际 import 的那些名字', () => {
    expect(Object.keys(expenseModule).sort()).toEqual([
      'expenseAnalysisAPI',
      'expenseCategoryAPI',
      'expenseDetailAPI',
      'expenseRecordAPI'
    ])
  })

  it('没有名为 expenseAPI 的导出 —— 它曾被误用过', () => {
    expect(expenseModule.expenseAPI).toBeUndefined()
  })

  it('expenseDetailAPI 提供明细页用到的全部方法', () => {
    const { expenseDetailAPI } = expenseModule
    for (const method of [
      'search', 'getPeriodStatus', 'create', 'update', 'remove',
      'getRebuildPreview', 'rebuild'
    ]) {
      expect(typeof expenseDetailAPI[method], `缺少 ${method}`).toBe('function')
    }
  })

  it('expenseCategoryAPI 提供 getAll', () => {
    expect(typeof expenseModule.expenseCategoryAPI.getAll).toBe('function')
  })

  it('expenseAnalysisAPI 提供月度多序列查询', () => {
    expect(typeof expenseModule.expenseAnalysisAPI.getMonthlySeries).toBe('function')
  })
})
