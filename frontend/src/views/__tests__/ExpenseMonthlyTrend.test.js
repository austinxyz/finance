import { mount, flushPromises } from '@vue/test-utils'
import { createPinia } from 'pinia'
import { describe, it, expect, vi, beforeEach } from 'vitest'

vi.mock('../../api/expense', () => ({
  expenseAnalysisAPI: { getMonthlySeries: vi.fn() },
  expenseCategoryAPI: { getAll: vi.fn() }
}))

vi.mock('../../api/family', () => ({
  familyAPI: { getDefault: vi.fn() }
}))

// Chart.js 在 jsdom 里拿不到 canvas 上下文；这里只验数据与交互，不验绘制
// Chart.js 在 jsdom 里拿不到 canvas 上下文；这里只验它是否被调用和拿到了什么，
// 不验绘制本身。构造函数记在 chartCalls 上 —— 「图表根本没画」是真发生过的 bug。
const chartCalls = []
const chartInstances = []
vi.mock('chart.js', () => {
  class Chart {
    constructor(canvas, config) {
      chartCalls.push({ canvas, config })
      // 实例本身也要留下来：只记 {canvas, config} 的话，
      // 「卸载时销毁了吗」这个问题在测试里根本问不出口。
      chartInstances.push(this)
      this.destroyed = false
    }
    destroy() { this.destroyed = true }
    update() {}
  }
  Chart.register = vi.fn()
  return { Chart, registerables: [] }
})

import ExpenseMonthlyTrend from '../analysis/ExpenseMonthlyTrend.vue'
import { expenseAnalysisAPI, expenseCategoryAPI } from '../../api/expense'
import { familyAPI } from '../../api/family'

const ok = (data) => ({ success: true, data })

const seriesFixture = {
  periods: ['2026-01', '2026-02', '2026-03'],
  currency: 'USD',
  series: [
    { key: 'TOTAL', label: '月总支出', values: ['100.00', '500.00', '200.00'],
      total: '800.00', average: '266.67', peakPeriod: '2026-02', peakAmount: '500.00' },
    { key: 'FIXED_DAILY', label: '日常支出', values: ['50.00', '60.00', '55.00'],
      total: '165.00', average: '55.00', peakPeriod: '2026-02', peakAmount: '60.00' }
  ]
}

async function mountPage(data = seriesFixture) {
  familyAPI.getDefault.mockResolvedValue(ok({ id: 1, name: 'Austin家' }))
  expenseCategoryAPI.getAll.mockResolvedValue(ok([
    { id: 20, name: '住', icon: '🏠', minorCategories: [{ id: 84, name: '租房还贷' }] }
  ]))
  expenseAnalysisAPI.getMonthlySeries.mockResolvedValue(ok(data))

  const wrapper = mount(ExpenseMonthlyTrend, { global: { plugins: [createPinia()] } })
  await flushPromises()
  return wrapper
}

describe('ExpenseMonthlyTrend', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    chartCalls.length = 0
    chartInstances.length = 0
  })

  describe('一次查回全部序列', () => {
    it('切换某条线的显隐不得重新请求', async () => {
      // 契约就是这条：首次响应必须完整，显隐只是前端的事
      const wrapper = await mountPage()
      expenseAnalysisAPI.getMonthlySeries.mockClear()

      await wrapper.find('[data-testid="toggle-TOTAL"]').trigger('click')
      await flushPromises()

      expect(expenseAnalysisAPI.getMonthlySeries).not.toHaveBeenCalled()
    })

    it('勾选框切换显隐同样不得重新请求', async () => {
      // 上一版只测了图例点击，勾选框走的是另一条路 —— 那条路在重查，
      // 而契约禁止的正是这个。测试通过的理由是错的。
      const wrapper = await mountPage()
      expenseAnalysisAPI.getMonthlySeries.mockClear()

      await wrapper.find('[data-testid="select-TOTAL"]').trigger('change')
      await flushPromises()

      expect(expenseAnalysisAPI.getMonthlySeries).not.toHaveBeenCalled()
    })

    it('首次请求就把所有可画的线都要回来', async () => {
      // 少取一条，用户勾它的时候就得再跑一趟
      await mountPage()
      const params = expenseAnalysisAPI.getMonthlySeries.mock.calls[0][0]

      expect(params.series).toContain('TOTAL')
      expect(params.series).toContain('FIXED_DAILY')
      expect(params.series).toContain('LARGE_IRREGULAR')
      expect(params.series).toContain('major:20')
    })

    it('清空后再全选也不重新请求', async () => {
      const wrapper = await mountPage()
      expenseAnalysisAPI.getMonthlySeries.mockClear()

      await wrapper.findAll('button').find((b) => b.text() === '清空').trigger('click')
      await wrapper.findAll('button').find((b) => b.text() === '全选').trigger('click')
      await flushPromises()

      expect(expenseAnalysisAPI.getMonthlySeries).not.toHaveBeenCalled()
    })

    it('关掉的线在图例上标为已关闭', async () => {
      const wrapper = await mountPage()
      await wrapper.find('[data-testid="toggle-TOTAL"]').trigger('click')
      await flushPromises()

      expect(wrapper.find('[data-testid="legend-TOTAL"]').classes().join(' '))
        .toMatch(/line-through|opacity/)
    })
  })

  describe('时间轴', () => {
    it('按年模式请求该年份', async () => {
      // 默认就是按年当年，换一个年份才看得出请求带了什么
      const wrapper = await mountPage()
      expenseAnalysisAPI.getMonthlySeries.mockClear()

      await wrapper.find('[data-testid="year-select"]').setValue('2025')
      await flushPromises()

      expect(expenseAnalysisAPI.getMonthlySeries).toHaveBeenCalledWith(
        expect.objectContaining({ year: 2025 })
      )
    })

    it('自由起止模式请求起止月份', async () => {
      const wrapper = await mountPage()
      await wrapper.find('[data-testid="mode-range"]').trigger('click')
      expenseAnalysisAPI.getMonthlySeries.mockClear()

      await wrapper.find('[data-testid="start-period"]').setValue('2025-03')
      await wrapper.find('[data-testid="end-period"]').setValue('2026-11')
      await wrapper.find('[data-testid="refresh"]').trigger('click')
      await flushPromises()

      expect(expenseAnalysisAPI.getMonthlySeries).toHaveBeenCalledWith(
        expect.objectContaining({ startPeriod: '2025-03', endPeriod: '2026-11' })
      )
    })

    it('起止颠倒时本地就拦住，不发请求', async () => {
      const wrapper = await mountPage()
      await wrapper.find('[data-testid="mode-range"]').trigger('click')
      expenseAnalysisAPI.getMonthlySeries.mockClear()

      await wrapper.find('[data-testid="start-period"]').setValue('2026-11')
      await wrapper.find('[data-testid="end-period"]').setValue('2025-03')
      await wrapper.find('[data-testid="refresh"]').trigger('click')
      await flushPromises()

      expect(wrapper.find('[data-testid="range-error"]').exists()).toBe(true)
      expect(expenseAnalysisAPI.getMonthlySeries).not.toHaveBeenCalled()
    })
  })

  describe('统计', () => {
    it('逐条列出合计、月均、最高月', async () => {
      const wrapper = await mountPage()
      const row = wrapper.find('[data-testid="stat-TOTAL"]')

      expect(row.text()).toContain('800.00')
      expect(row.text()).toContain('266.67')
      expect(row.text()).toContain('2026-02')
    })

    it('月均用服务端给的值，不在前端按 12 重算', async () => {
      // 区间 3 个月：服务端给 266.67；前端若按 12 除会得到 66.67。
      // 注意 266.67 里含有 66.67 这个子串，所以要断言整段金额。
      const wrapper = await mountPage()
      const text = wrapper.find('[data-testid="stat-TOTAL"]').text()
      expect(text).toContain('$266.67')
      expect(text).not.toContain('$66.67')
    })
  })

  describe('口径说明', () => {
    it('页面必须写明月总支出是裸合计，不含资产负债调整', async () => {
      // 不写的话，用户拿它跟年度分析页的「实际支出」一对就对不上，
      // 而两者本来就不相等
      const wrapper = await mountPage()
      const note = wrapper.find('[data-testid="total-basis-note"]')

      expect(note.text()).toContain('裸合计')
      expect(note.text()).toContain('调整')
    })
  })

  describe('币种', () => {
    it('默认 All，并按服务端回报的币种标识显示', async () => {
      const wrapper = await mountPage()

      expect(expenseAnalysisAPI.getMonthlySeries).toHaveBeenCalledWith(
        expect.objectContaining({ currency: 'All' })
      )
      expect(wrapper.find('[data-testid="stat-TOTAL"]').text()).toContain('$')
    })

    it('All 下拿到数据时图表区照常渲染，不整块消失', async () => {
      // 2026-11-02 那个 bug 的形状：后端返回空 -> v-if 把整块藏掉
      const wrapper = await mountPage()
      expect(wrapper.find('[data-testid="chart-area"]').exists()).toBe(true)
    })

    it('服务端返回空序列时说明情况，而不是留一片空白', async () => {
      const wrapper = await mountPage({ periods: [], currency: 'USD', series: [] })
      expect(wrapper.find('[data-testid="empty-state"]').exists()).toBe(true)
    })
  })

  describe('错误路径', () => {
    it('查询失败时说明失败，不显示成「没有数据」', async () => {
      familyAPI.getDefault.mockResolvedValue(ok({ id: 1 }))
      expenseCategoryAPI.getAll.mockResolvedValue(ok([]))
      expenseAnalysisAPI.getMonthlySeries.mockRejectedValue(new Error('boom'))

      const wrapper = mount(ExpenseMonthlyTrend, { global: { plugins: [createPinia()] } })
      await flushPromises()

      expect(wrapper.find('[data-testid="load-error"]').exists()).toBe(true)
      expect(wrapper.find('[data-testid="empty-state"]').exists()).toBe(false)
    })

    it('取不到家庭时不发起查询', async () => {
      familyAPI.getDefault.mockRejectedValue(new Error('boom'))
      expenseCategoryAPI.getAll.mockResolvedValue(ok([]))

      const wrapper = mount(ExpenseMonthlyTrend, { global: { plugins: [createPinia()] } })
      await flushPromises()

      expect(expenseAnalysisAPI.getMonthlySeries).not.toHaveBeenCalled()
      expect(wrapper.find('[data-testid="load-error"]').exists()).toBe(true)
    })
  })

  describe('图表真的被画出来', () => {
    it('首次加载后 Chart 必须被实例化', async () => {
      // canvas 在 v-else 里：loading 还是 true 时它不在 DOM 中，
      // 这时候渲染只会静默返回，图表区永远空白 —— 这正是发生过的 bug。
      await mountPage()
      expect(chartCalls.length).toBeGreaterThan(0)
    })

    it('画出来的数据集与返回的序列一一对应', async () => {
      await mountPage()
      const last = chartCalls[chartCalls.length - 1]

      expect(last.config.data.labels).toEqual(['2026-01', '2026-02', '2026-03'])
      expect(last.config.data.datasets).toHaveLength(2)
      expect(last.config.data.datasets[0].data).toEqual([100, 500, 200])
    })

    it('关掉一条线后重画，数据集少一条', async () => {
      const wrapper = await mountPage()
      await wrapper.find('[data-testid="toggle-TOTAL"]').trigger('click')
      await flushPromises()

      const last = chartCalls[chartCalls.length - 1]
      expect(last.config.data.datasets).toHaveLength(1)
      expect(last.config.data.datasets[0].label).toBe('日常支出')
    })
  })

  describe('生命周期与失败', () => {
    it('卸载时销毁图表实例', async () => {
      const wrapper = await mountPage()
      const instance = chartInstances[chartInstances.length - 1]
      expect(instance.destroyed).toBe(false)

      wrapper.unmount()

      // 不销毁的话每次重进都会在脱离文档的 canvas 上留一个实例
      expect(instance.destroyed).toBe(true)
    })

    it('家庭接口返回 success:false 时也算失败', async () => {
      // 只接住 reject 的话这条路会一路走到「这个区间没有任何支出记录」
      familyAPI.getDefault.mockResolvedValue({ success: false, message: 'nope' })
      expenseCategoryAPI.getAll.mockResolvedValue(ok([]))

      const wrapper = mount(ExpenseMonthlyTrend, { global: { plugins: [createPinia()] } })
      await flushPromises()

      expect(wrapper.find('[data-testid="load-error"]').exists()).toBe(true)
      expect(wrapper.find('[data-testid="empty-state"]').exists()).toBe(false)
      expect(expenseAnalysisAPI.getMonthlySeries).not.toHaveBeenCalled()
    })
  })

  describe('竞态与降级', () => {
    it('先发的慢响应不得覆盖后发的快响应', async () => {
      // 连点两次刷新，第一次的响应后到 —— 屏幕上就会是旧区间的数据，
      // 而控件显示的是新区间
      const wrapper = await mountPage()

      let resolveSlow
      const slow = new Promise((r) => { resolveSlow = r })
      expenseAnalysisAPI.getMonthlySeries
        .mockReturnValueOnce(slow)
        .mockResolvedValueOnce(ok({
          periods: ['2025-01'], currency: 'USD',
          series: [{ key: 'TOTAL', label: '月总支出', values: ['999.00'],
            total: '999.00', average: '999.00', peakPeriod: '2025-01', peakAmount: '999.00' }]
        }))

      await wrapper.find('[data-testid="year-select"]').setValue('2025')
      await wrapper.find('[data-testid="year-select"]').setValue('2024')
      await flushPromises()

      resolveSlow(ok({
        periods: ['2099-01'], currency: 'USD',
        series: [{ key: 'TOTAL', label: '月总支出', values: ['1.00'],
          total: '1.00', average: '1.00', peakPeriod: '2099-01', peakAmount: '1.00' }]
      }))
      await flushPromises()

      expect(wrapper.find('[data-testid="stat-TOTAL"]').text()).toContain('999.00')
    })


    it('在途请求期间切到非法区间，不得把页面卡在加载中', async () => {
      // 占序号占在校验之前的话，提前返回会让在途响应被判作废，
      // 它的 finally 清不掉 loading —— 页面就停在「加载中…」不动了
      const wrapper = await mountPage()

      let resolveSlow
      expenseAnalysisAPI.getMonthlySeries.mockReturnValueOnce(
        new Promise((r) => { resolveSlow = r })
      )
      await wrapper.find('[data-testid="year-select"]').setValue('2025')

      await wrapper.find('[data-testid="mode-range"]').trigger('click')
      await flushPromises()

      resolveSlow(ok(seriesFixture))
      await flushPromises()

      expect(wrapper.text()).not.toContain('加载中')
    })

    it('分类取不到时给出降级提示，但图表照常', async () => {
      familyAPI.getDefault.mockResolvedValue(ok({ id: 1 }))
      expenseCategoryAPI.getAll.mockRejectedValue(new Error('boom'))
      expenseAnalysisAPI.getMonthlySeries.mockResolvedValue(ok(seriesFixture))

      const wrapper = mount(ExpenseMonthlyTrend, { global: { plugins: [createPinia()] } })
      await flushPromises()

      expect(wrapper.find('[data-testid="category-warning"]').exists()).toBe(true)
      expect(wrapper.find('[data-testid="chart-area"]').exists()).toBe(true)
    })

    it('全部隐藏时明说是隐藏了，而不是看起来没有数据', async () => {
      const wrapper = await mountPage()
      await wrapper.findAll('button').find((b) => b.text() === '清空').trigger('click')
      await flushPromises()

      expect(wrapper.find('[data-testid="all-hidden"]').exists()).toBe(true)
    })
  })
})
