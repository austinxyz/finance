import { mount, flushPromises } from '@vue/test-utils'
import { createPinia } from 'pinia'
import { describe, it, expect, vi, beforeEach } from 'vitest'

vi.mock('../../api/expense', () => ({
  expenseDetailAPI: {
    search: vi.fn(),
    getPeriodStatus: vi.fn(),
    create: vi.fn(),
    update: vi.fn(),
    remove: vi.fn(),
    getRebuildPreview: vi.fn(),
    rebuild: vi.fn(),
    getSources: vi.fn()
  },
  expenseCategoryAPI: { getAll: vi.fn() }
}))

vi.mock('../../api/family', () => ({
  familyAPI: { getDefault: vi.fn() }
}))

vi.mock('vue-router', () => ({
  useRoute: () => ({ query: {} }),
  useRouter: () => ({ push: vi.fn() })
}))

import ExpenseDetail from '../analysis/ExpenseDetail.vue'
import { expenseDetailAPI, expenseCategoryAPI } from '../../api/expense'
import { familyAPI } from '../../api/family'

// 组件的默认期间是「今天所在的月」。写死某个月的话，测试会在跨月那天
// 集体变红，而代码一行没改 —— 随日历变红的测试等于没有测试。
const PERIOD = new Date().toISOString().slice(0, 7)

// Axios 拦截器已拆一层：组件拿到的就是 { success, data }
const ok = (data) => ({ success: true, data })

function rows(...overrides) {
  return overrides.map((o, i) => ({
    id: o.id ?? i + 1,
    txnDate: `${PERIOD}-03`,
    expensePeriod: PERIOD,
    minorCategoryId: 67,
    amount: '84.12',
    currency: 'USD',
    source: 'chase_checking',
    account: 'ChaseXXXX',
    description: 'SAMPLE GROCERY #1182',
    sourceHash: 'h1',
    occurrence: 1,
    manuallyEdited: false,
    ...o
  }))
}

const CATEGORIES = [
  {
    id: 10,
    name: '食',
    minorCategories: [{ id: 67, name: '饮食' }, { id: 68, name: '水电煤物业' }]
  },
  { id: 20, name: '住', minorCategories: [{ id: 84, name: '租房还贷' }, { id: 82, name: '学费' }] }
]

async function mountPage({ status = 'HAS_DETAIL', content = rows({}), cats = [], totals = null, majorTotals = [], pages = 1, undrillableTotals = [], undrillableByMajor = [] } = {}) {
  familyAPI.getDefault.mockResolvedValue(ok({ id: 1, name: 'Austin家' }))
  expenseCategoryAPI.getAll.mockResolvedValue(ok(cats))
  expenseDetailAPI.getPeriodStatus.mockResolvedValue(
    ok({ period: PERIOD, status, drillable: status === 'HAS_DETAIL', undrillableTotals, undrillableByMajor })
  )
  expenseDetailAPI.search.mockResolvedValue(
    ok({
      content,
      totalElements: content.length,
      totalPages: pages,
      page: 0,
      size: 50,
      totals: totals ?? [{ currency: 'USD', amount: content.length * 84.12 }],
      majorTotals
    })
  )
  expenseDetailAPI.getSources.mockResolvedValue(ok(['chase_checking', 'venmo', 'MANUAL']))

  const wrapper = mount(ExpenseDetail, { global: { plugins: [createPinia()] } })
  await flushPromises()
  return wrapper
}

describe('ExpenseDetail', () => {
  beforeEach(() => vi.clearAllMocks())

  describe('期间三态', () => {
    it('有明细时显示可钻取，并带 primary token', async () => {
      const wrapper = await mountPage({ status: 'HAS_DETAIL' })
      const badge = wrapper.find('[data-testid="period-status"]')

      expect(badge.text()).toContain('有明细')
      expect(badge.text()).toContain('可钻取')
      expect(badge.classes().join(' ')).toMatch(/bg-primary/)
    })

    it('从未导入时说「无明细 · 聚合为手工值」，不说「0 笔」', async () => {
      // 「从未导入」与「被删空」的笔数都是 0，含义却相反 ——
      // 前者的数字是用户手输的，后者该是零。页面必须把两者说清楚。
      const wrapper = await mountPage({ status: 'NEVER_IMPORTED', content: [] })
      const badge = wrapper.find('[data-testid="period-status"]')

      expect(badge.text()).toContain('无明细')
      expect(badge.text()).toContain('手工值')
      expect(badge.text()).not.toContain('0 笔')
    })

    it('曾导入但被删空时显示「有明细 · 当前 0 笔」', async () => {
      const wrapper = await mountPage({ status: 'IMPORTED_EMPTY', content: [] })
      expect(wrapper.find('[data-testid="period-status"]').text()).toContain('当前 0 笔')
    })

    it('不可钻取的期间不显示手工新增入口', async () => {
      // 往未接管的期间加明细会被服务端拒绝，不该把按钮摆在那里
      const wrapper = await mountPage({ status: 'NEVER_IMPORTED', content: [] })
      expect(wrapper.find('[data-testid="add-detail"]').exists()).toBe(false)
    })
  })

  describe('明细行', () => {
    it('手工改动的笔带「重导跳过」标记', async () => {
      const wrapper = await mountPage({
        content: rows({ manuallyEdited: true, description: 'SAMPLE VALLEY HIGH SCH' })
      })
      expect(wrapper.find('[data-testid="badge-edited"]').text()).toContain('重导跳过')
    })

    it('纯手工笔带「重导不触碰」标记', async () => {
      const wrapper = await mountPage({
        content: rows({ sourceHash: null, source: 'MANUAL', manuallyEdited: true })
      })
      expect(wrapper.find('[data-testid="badge-manual"]').text()).toContain('重导不触碰')
    })

    it('退款以负号显示，不被当成支出', async () => {
      const wrapper = await mountPage({
        content: rows({ amount: '-32.50', description: 'SAMPLE RETAIL — REFUND' })
      })
      expect(wrapper.find('[data-testid="row-amount-1"]').text()).toMatch(/-|−/)
    })

    it('金额带货币符号，不显示裸数字', async () => {
      const wrapper = await mountPage({ content: rows({ currency: 'CNY', amount: '2000.00' }) })
      expect(wrapper.find('[data-testid="row-amount-1"]').text()).toContain('¥')
    })
  })

  describe('筛选', () => {
    it('改筛选条件会带着它重新查询', async () => {
      const wrapper = await mountPage()
      expenseDetailAPI.search.mockClear()

      await wrapper.find('[data-testid="filter-keyword"]').setValue('CAFE')
      await wrapper.find('[data-testid="filter-apply"]').trigger('click')
      await flushPromises()

      expect(expenseDetailAPI.search).toHaveBeenCalledWith(
        expect.objectContaining({ keyword: 'CAFE' })
      )
    })
  })

  describe('强制重建', () => {
    it('未完成确认前不得发起重建', async () => {
      const wrapper = await mountPage()
      expenseDetailAPI.getRebuildPreview.mockResolvedValue(
        ok({ period: PERIOD, manualEditCount: 1, losses: [{ id: 2, description: 'CHECK 146' }] })
      )

      await wrapper.find('[data-testid="rebuild-open"]').trigger('click')
      await flushPromises()

      expect(expenseDetailAPI.rebuild).not.toHaveBeenCalled()
    })

    it('重建弹窗必须先列出将丢弃的手工改动', async () => {
      // 不可撤销，而手工改动正是用户花心思做出的判断
      const wrapper = await mountPage()
      expenseDetailAPI.getRebuildPreview.mockResolvedValue(
        ok({ period: PERIOD, manualEditCount: 1, losses: [{ id: 2, description: 'CHECK 146' }] })
      )

      await wrapper.find('[data-testid="rebuild-open"]').trigger('click')
      await flushPromises()

      const dialog = wrapper.find('[data-testid="rebuild-dialog"]')
      expect(dialog.text()).toContain('CHECK 146')
      expect(dialog.text()).toContain('永久丢失')
    })

    it('期间回显不一致时说明原因，而不是把按钮灰掉不解释', async () => {
      const wrapper = await mountPage()
      expenseDetailAPI.getRebuildPreview.mockResolvedValue(
        ok({ period: PERIOD, manualEditCount: 0, losses: [] })
      )
      await wrapper.find('[data-testid="rebuild-open"]').trigger('click')
      await flushPromises()

      await wrapper.find('[data-testid="rebuild-confirm-input"]').setValue('2026-10')
      await wrapper.find('[data-testid="rebuild-confirm"]').trigger('click')
      await flushPromises()

      expect(wrapper.find('[data-testid="rebuild-error"]').text()).toContain(PERIOD)
      expect(expenseDetailAPI.rebuild).not.toHaveBeenCalled()
    })

    it('回显不符时即便触发点击也不得发起重建', async () => {
      // disabled 属性只是装饰 —— 它拦不住程序化触发，也拦不住浏览器扩展。
      // 真正的闸门必须在处理函数里。
      const wrapper = await mountPage()
      expenseDetailAPI.getRebuildPreview.mockResolvedValue(
        ok({ period: PERIOD, manualEditCount: 0, losses: [] })
      )
      await wrapper.find('[data-testid="rebuild-open"]').trigger('click')
      await flushPromises()

      await wrapper.find('[data-testid="rebuild-confirm-input"]').setValue('2026-10')
      await wrapper.find('[data-testid="rebuild-confirm"]').trigger('click')
      await flushPromises()

      expect(expenseDetailAPI.rebuild).not.toHaveBeenCalled()
    })

    it('回显正确后重建会带上服务端给的手工改动笔数', async () => {
      // 那个数只能从预览拿到，服务端据此确认调用方看过清单
      const wrapper = await mountPage()
      expenseDetailAPI.getRebuildPreview.mockResolvedValue(
        ok({ period: PERIOD, manualEditCount: 3, losses: [] })
      )
      expenseDetailAPI.rebuild.mockResolvedValue(ok({ deleted: 10 }))

      await wrapper.find('[data-testid="rebuild-open"]').trigger('click')
      await flushPromises()
      await wrapper.find('[data-testid="rebuild-confirm-input"]').setValue(PERIOD)
      await wrapper.find('[data-testid="rebuild-confirm"]').trigger('click')
      await flushPromises()

      expect(expenseDetailAPI.rebuild).toHaveBeenCalledWith(
        expect.objectContaining({ acknowledgedManualEditCount: 3, confirmedPeriod: PERIOD })
      )
    })
  })

  describe('编辑与手工新增', () => {
    it('编辑弹窗说清改金额的后果', async () => {
      // 改了金额这笔就会长期与银行 CSV 不符，而且系统不会再提醒 ——
      // 这是用户要知道了才按的
      const wrapper = await mountPage()
      await wrapper.find('[data-testid="edit-1"]').trigger('click')
      await flushPromises()

      const dialog = wrapper.find('[data-testid="edit-dialog"]')
      expect(dialog.text()).toContain('手工改动')
      expect(dialog.text()).toContain('改金额的后果')
    })

    it('保存修改会调用 update 并带上已改的分类', async () => {
      const wrapper = await mountPage({ cats: CATEGORIES })
      expenseDetailAPI.update.mockResolvedValue(ok({ id: 1 }))

      await wrapper.find('[data-testid="edit-1"]').trigger('click')
      await wrapper.find('[data-testid="edit-minor"]').setValue(82)
      await wrapper.find('[data-testid="edit-save"]').trigger('click')
      await flushPromises()

      expect(expenseDetailAPI.update).toHaveBeenCalledWith(
        1, expect.objectContaining({ minorCategoryId: 82 }), 1
      )
    })

    it('手工新增默认人民币 —— 这条路径存在就是为了没有 CSV 的开支', async () => {
      const wrapper = await mountPage()
      await wrapper.find('[data-testid="add-detail"]').trigger('click')
      await flushPromises()

      expect(wrapper.find('[data-testid="edit-currency"]').element.value).toBe('CNY')
    })

    it('手工新增会带上当前期间', async () => {
      const wrapper = await mountPage()
      expenseDetailAPI.create.mockResolvedValue(ok({ id: 9 }))

      await wrapper.find('[data-testid="add-detail"]').trigger('click')
      await wrapper.find('[data-testid="edit-amount"]').setValue('2000')
      await wrapper.find('[data-testid="edit-save"]').trigger('click')
      await flushPromises()

      expect(expenseDetailAPI.create).toHaveBeenCalledWith(
        expect.objectContaining({ expensePeriod: expect.any(String), currency: 'CNY' }), 1
      )
    })
  })

  describe('错误路径', () => {
    it('查询失败时说明加载失败，不显示「没有明细」', async () => {
      // 静默清空和「这个月真的没花钱」长得一模一样
      familyAPI.getDefault.mockResolvedValue(ok({ id: 1 }))
      expenseCategoryAPI.getAll.mockResolvedValue(ok([]))
      expenseDetailAPI.getPeriodStatus.mockResolvedValue(
        ok({ period: PERIOD, status: 'HAS_DETAIL', drillable: true })
      )
      expenseDetailAPI.search.mockRejectedValue(new Error('network'))

      const wrapper = mount(ExpenseDetail, { global: { plugins: [createPinia()] } })
      await flushPromises()

      expect(wrapper.find('[data-testid="load-error"]').exists()).toBe(true)
      expect(wrapper.text()).not.toContain('该筛选条件下没有明细')
    })

    it('预览失败时不得宣称「没有手工改动」', async () => {
      // 这是一个不可撤销的删除确认 —— 在这里显示假零最危险
      const wrapper = await mountPage()
      expenseDetailAPI.getRebuildPreview.mockRejectedValue(new Error('boom'))

      await wrapper.find('[data-testid="rebuild-open"]').trigger('click')
      await flushPromises()

      const dialog = wrapper.find('[data-testid="rebuild-dialog"]')
      expect(dialog.text()).not.toContain('没有手工改动')
      expect(wrapper.find('[data-testid="rebuild-error"]').exists()).toBe(true)
    })

    it('预览失败后不得让用户确认重建', async () => {
      const wrapper = await mountPage()
      expenseDetailAPI.getRebuildPreview.mockRejectedValue(new Error('boom'))

      await wrapper.find('[data-testid="rebuild-open"]').trigger('click')
      await flushPromises()
      await wrapper.find('[data-testid="rebuild-confirm-input"]').setValue(PERIOD)
      await wrapper.find('[data-testid="rebuild-confirm"]').trigger('click')
      await flushPromises()

      expect(expenseDetailAPI.rebuild).not.toHaveBeenCalled()
    })

    it('改了期间之后旧的损失清单必须失效', async () => {
      // 否则会带着上一个期间的笔数去重建这一个期间 ——
      // 笔数碰巧相同时，服务端那道闸门也拦不住
      const wrapper = await mountPage()
      expenseDetailAPI.getRebuildPreview.mockResolvedValue(
        ok({ period: PERIOD, manualEditCount: 3, losses: [] })
      )
      await wrapper.find('[data-testid="rebuild-open"]').trigger('click')
      await flushPromises()

      await wrapper.find('[data-testid="filter-period"]').setValue('2026-10')
      await flushPromises()

      expect(wrapper.find('[data-testid="rebuild-dialog"]').exists()).toBe(false)
    })

    it('重建被服务端拒绝时明说未执行', async () => {
      const wrapper = await mountPage()
      expenseDetailAPI.getRebuildPreview.mockResolvedValue(
        ok({ period: PERIOD, manualEditCount: 0, losses: [] })
      )
      expenseDetailAPI.rebuild.mockRejectedValue(new Error('rejected'))

      await wrapper.find('[data-testid="rebuild-open"]').trigger('click')
      await flushPromises()
      await wrapper.find('[data-testid="rebuild-confirm-input"]').setValue(PERIOD)
      await wrapper.find('[data-testid="rebuild-confirm"]').trigger('click')
      await flushPromises()

      expect(wrapper.find('[data-testid="rebuild-error"]').text()).toContain('未执行')
    })

    it('保存失败时明说这一笔没被改动', async () => {
      const wrapper = await mountPage()
      expenseDetailAPI.update.mockRejectedValue(new Error('boom'))

      await wrapper.find('[data-testid="edit-1"]').trigger('click')
      await wrapper.find('[data-testid="edit-save"]').trigger('click')
      await flushPromises()

      expect(wrapper.find('[data-testid="action-error"]').text()).toContain('没有被改动')
    })
  })

  describe('跨币种与无明细期间', () => {
    it('合计按币种分开，不把人民币加进美元', async () => {
      const wrapper = await mountPage({
        content: [
          ...rows({ id: 1, amount: '100.00', currency: 'USD' }),
          ...rows({ id: 2, amount: '2000.00', currency: 'CNY' })
        ],
        totals: [
          { currency: 'USD', amount: '100.00' },
          { currency: 'CNY', amount: '2000.00' }
        ]
      })
      const total = wrapper.find('[data-testid="page-total"]').text()

      expect(total).toContain('$')
      expect(total).toContain('¥')
      expect(total).not.toContain('2100')
    })

    it('无明细期间不摆一排 0 的统计', async () => {
      // 一排 0 看着像「这个月没花钱」，真相是数字在聚合里
      const wrapper = await mountPage({ status: 'NEVER_IMPORTED', content: [] })
      expect(wrapper.find('[data-testid="stats"]').exists()).toBe(false)
    })
  })

  describe('初始化失败', () => {
    it('取不到家庭时说明原因，不显示「没有明细」', async () => {
      familyAPI.getDefault.mockRejectedValue(new Error('boom'))
      expenseCategoryAPI.getAll.mockResolvedValue(ok([]))

      const wrapper = mount(ExpenseDetail, { global: { plugins: [createPinia()] } })
      await flushPromises()

      expect(wrapper.find('[data-testid="load-error"]').text()).toContain('家庭')
      expect(expenseDetailAPI.search).not.toHaveBeenCalled()
    })

    it('分类取不到时降级显示，明细照常加载', async () => {
      // 分类只影响名称，不该因此整页不可用
      familyAPI.getDefault.mockResolvedValue(ok({ id: 1 }))
      expenseCategoryAPI.getAll.mockRejectedValue(new Error('boom'))
      expenseDetailAPI.getPeriodStatus.mockResolvedValue(
        ok({ period: PERIOD, status: 'HAS_DETAIL', drillable: true })
      )
      expenseDetailAPI.search.mockResolvedValue(
        ok({ content: rows({}), totalElements: 1, totalPages: 1, page: 0, size: 50 })
      )

      const wrapper = mount(ExpenseDetail, { global: { plugins: [createPinia()] } })
      await flushPromises()

      expect(expenseDetailAPI.search).toHaveBeenCalled()
      expect(wrapper.find('[data-testid="load-error"]').exists()).toBe(false)
    })

    it('改筛选条件后回到第一页', async () => {
      const wrapper = await mountPage()
      expenseDetailAPI.search.mockClear()

      await wrapper.find('[data-testid="filter-keyword"]').setValue('CAFE')
      await wrapper.find('[data-testid="filter-apply"]').trigger('click')
      await flushPromises()

      expect(expenseDetailAPI.search).toHaveBeenCalledWith(
        expect.objectContaining({ page: 0 })
      )
    })

    it('换期间会重新查询，而不是留着上个期间的表', async () => {
      const wrapper = await mountPage()
      expenseDetailAPI.search.mockClear()

      await wrapper.find('[data-testid="filter-period"]').setValue('2026-10')
      await flushPromises()

      expect(expenseDetailAPI.search).toHaveBeenCalledWith(
        expect.objectContaining({ period: '2026-10' })
      )
    })
  })

  describe('备注与下拉选择', () => {
    async function mountWithCats(row = {}) {
      return mountPage({ content: rows(row), cats: CATEGORIES })
    }

    it('小类用下拉选择，按大类分组', async () => {
      const wrapper = await mountWithCats()
      await wrapper.find('[data-testid="edit-1"]').trigger('click')
      await flushPromises()

      const select = wrapper.find('[data-testid="edit-minor"]')
      expect(select.element.tagName).toBe('SELECT')
      // 光有 option 不够：没分组的话「饮食」和「租房还贷」平铺在一起，
      // 同名小类分不清属于哪个大类
      const groups = select.findAll('optgroup')
      expect(groups.map((g) => g.attributes('label'))).toEqual(['食', '住'])
      expect(select.findAll('option').map((o) => o.text())).toContain('饮食')
    })

    it('来源筛选用下拉，选项来自服务端去重列表', async () => {
      const wrapper = await mountWithCats()

      const select = wrapper.find('[data-testid="filter-source"]')
      expect(select.element.tagName).toBe('SELECT')
      const values = select.findAll('option').map((o) => o.attributes('value'))
      expect(values).toContain('chase_checking')
      expect(values).toContain('MANUAL')
      expect(values[0]).toBe('')
    })

    it('备注与银行摘要是两个字段，摘要对导入笔只读', async () => {
      const wrapper = await mountWithCats({ description: 'SAMPLE GROCERY #1182' })
      await wrapper.find('[data-testid="edit-1"]').trigger('click')
      await flushPromises()

      // 摘要是回去核 CSV 的唯一依据，不能让它被备注覆盖
      expect(wrapper.find('[data-testid="edit-description"]').exists()).toBe(false)
      expect(wrapper.find('[data-testid="source-description"]').text())
        .toContain('SAMPLE GROCERY #1182')
      expect(wrapper.find('[data-testid="edit-note"]').exists()).toBe(true)
    })

    it('只改备注时不得回传摘要，否则服务端会把这一笔冻结', async () => {
      const wrapper = await mountWithCats()
      expenseDetailAPI.update.mockResolvedValue(ok({ id: 1 }))

      await wrapper.find('[data-testid="edit-1"]').trigger('click')
      await flushPromises()
      await wrapper.find('[data-testid="edit-note"]').setValue('公司团建，可报销')
      await wrapper.find('[data-testid="edit-save"]').trigger('click')
      await flushPromises()

      const payload = expenseDetailAPI.update.mock.calls[0][1]
      expect(payload.note).toBe('公司团建，可报销')
      // description 带上就等于「改过摘要」，服务端据此打手工标记，
      // 这一笔以后再也不吃 CSV 的更正了
      expect(payload.description).toBeUndefined()
    })

    it('手工新增时摘要可填，因为没有银行原文要保护', async () => {
      const wrapper = await mountWithCats()
      await wrapper.find('[data-testid="add-detail"]').trigger('click')
      await flushPromises()

      expect(wrapper.find('[data-testid="edit-description"]').exists()).toBe(true)
    })

    it('列表里要能看到备注', async () => {
      const wrapper = await mountWithCats({ note: '已报销' })
      expect(wrapper.text()).toContain('已报销')
    })
  })

  describe('合计覆盖整个筛选结果', () => {
    it('显示服务端给的全量合计，而不是当前页之和', async () => {
      // 当前页只有 1 笔 84.12，而整个期间是 11463.97。
      // 按页求和的话，标题说的是这个期间，数字说的是这 50 笔 —— 对不上
      const wrapper = await mountPage({
        content: rows({}),
        totals: [{ currency: 'USD', amount: '11463.97' }]
      })

      expect(wrapper.find('[data-testid="page-total"]').text()).toContain('11,463.97')
      expect(wrapper.text()).not.toContain('本页合计')
    })

    it('多币种分开列，不相加', async () => {
      const wrapper = await mountPage({
        content: rows({}),
        totals: [
          { currency: 'USD', amount: '11463.97' },
          { currency: 'CNY', amount: '30298.47' }
        ]
      })

      const text = wrapper.find('[data-testid="page-total"]').text()
      expect(text).toContain('11,463.97')
      expect(text).toContain('30,298.47')
      // 41762.44 = 把人民币当美元加进去，一个看上去完全正常的错数字
      expect(text).not.toContain('41,762')
    })

    it('服务端没给合计时显示「—」，不退回本页求和', async () => {
      // 退回本页求和会在分页时给出一个偏小的数，且无从看出它是偏小的
      const wrapper = await mountPage({ content: rows({}), totals: [] })

      expect(wrapper.find('[data-testid="page-total"]').text()).toContain('—')
    })
  })

  describe('大类合计与钻取', () => {
    const MAJORS = [
      { majorCategoryId: 10, currency: 'USD', amount: '1363.23' },
      { majorCategoryId: 20, currency: 'USD', amount: '3408.81' },
      { majorCategoryId: 20, currency: 'CNY', amount: '5798.47' }
    ]

    const mountWithMajors = () =>
      mountPage({ cats: CATEGORIES, majorTotals: MAJORS })

    it('按大类列出合计，用大类名而不是 id', async () => {
      const wrapper = await mountWithMajors()
      const bar = wrapper.find('[data-testid="major-totals"]')

      expect(bar.text()).toContain('食')
      expect(bar.text()).toContain('住')
      expect(bar.text()).not.toContain('major')
      expect(bar.text()).not.toContain('#10')
    })

    it('同一大类的多币种各列一行，不相加', async () => {
      const wrapper = await mountWithMajors()
      const housing = wrapper.find('[data-testid="major-total-20"]')

      expect(housing.text()).toContain('3,408.81')
      expect(housing.text()).toContain('5,798.47')
      // 9207.28 = 把人民币当美元加进去
      expect(housing.text()).not.toContain('9,207')
    })

    it('点大类会按它筛明细', async () => {
      const wrapper = await mountWithMajors()
      expenseDetailAPI.search.mockClear()

      await wrapper.find('[data-testid="major-total-20"]').trigger('click')
      await flushPromises()

      expect(expenseDetailAPI.search.mock.calls[0][0].majorCategoryId).toBe(20)
    })

    it('点大类时回到第一页', async () => {
      // 停在第 3 页再筛出只有 2 页的结果，会显示一张空表 ——
      // 看上去就是「这个大类没有明细」。所以必须先离开第 0 页再点。
      const wrapper = await mountPage({
        cats: CATEGORIES,
        majorTotals: MAJORS,
        content: rows({}),
        pages: 3
      })
      await wrapper.find('[data-testid="next-page"]').trigger('click')
      await flushPromises()
      expect(expenseDetailAPI.search.mock.calls.at(-1)[0].page).toBe(1)

      expenseDetailAPI.search.mockClear()
      await wrapper.find('[data-testid="major-total-20"]').trigger('click')
      await flushPromises()

      expect(expenseDetailAPI.search.mock.calls[0][0].page).toBe(0)
    })

    it('选中后其余大类仍在条上，可以直接切过去', async () => {
      const wrapper = await mountWithMajors()
      await wrapper.find('[data-testid="major-total-20"]').trigger('click')
      await flushPromises()

      expect(wrapper.find('[data-testid="major-total-10"]').exists()).toBe(true)
    })

    it('再点一次取消筛选', async () => {
      const wrapper = await mountWithMajors()
      await wrapper.find('[data-testid="major-total-20"]').trigger('click')
      await flushPromises()
      expenseDetailAPI.search.mockClear()

      await wrapper.find('[data-testid="major-total-20"]').trigger('click')
      await flushPromises()

      expect(expenseDetailAPI.search.mock.calls[0][0].majorCategoryId).toBeUndefined()
    })

    it('清空筛选时一并清掉选中的大类', async () => {
      const wrapper = await mountWithMajors()
      await wrapper.find('[data-testid="major-total-20"]').trigger('click')
      await flushPromises()
      expenseDetailAPI.search.mockClear()

      await wrapper.find('[data-testid="filter-clear"]').trigger('click')
      await flushPromises()

      expect(expenseDetailAPI.search.mock.calls[0][0].majorCategoryId).toBeUndefined()
    })
  })

  describe('对话框是浮层，不在页面底部', () => {
    const overlayOf = (wrapper, name) => wrapper.find(`[data-testid="${name}-overlay"]`)

    it('编辑框浮在视口里，不用滚到页底才看得见', async () => {
      // 一屏 50 笔的时候，点第 3 行的「改」，编辑框出现在页面最底下 ——
      // 屏幕上什么都没变，看着像没反应
      const wrapper = await mountPage({ cats: CATEGORIES })
      await wrapper.find('[data-testid="edit-1"]').trigger('click')
      await flushPromises()

      const overlay = overlayOf(wrapper, 'edit')
      expect(overlay.exists()).toBe(true)
      expect(overlay.classes()).toContain('fixed')
    })

    it('删除确认同样是浮层', async () => {
      const wrapper = await mountPage({ cats: CATEGORIES })
      await wrapper.find('[data-testid="delete-1"]').trigger('click')
      await flushPromises()

      expect(overlayOf(wrapper, 'delete').classes()).toContain('fixed')
    })

    it('重建弹窗同样是浮层', async () => {
      const wrapper = await mountPage({ cats: CATEGORIES })
      expenseDetailAPI.getRebuildPreview.mockResolvedValue(
        ok({ manualEditCount: 0, losses: [] })
      )
      await wrapper.find('[data-testid="rebuild-open"]').trigger('click')
      await flushPromises()

      expect(overlayOf(wrapper, 'rebuild').classes()).toContain('fixed')
    })

    it('内容过高时在浮层内部滚动，而不是撑出视口', async () => {
      const wrapper = await mountPage({ cats: CATEGORIES })
      await wrapper.find('[data-testid="edit-1"]').trigger('click')
      await flushPromises()

      // 不限高的话，小屏上「保存」按钮会被顶到视口外，而浮层本身不滚
      expect(wrapper.find('[data-testid="edit-dialog"]').classes())
        .toEqual(expect.arrayContaining(['overflow-y-auto']))
    })

    it('点浮层背景不丢弃已填的内容', async () => {
      // 改了一半误点背景就全没了，而且没有任何提示
      const wrapper = await mountPage({ cats: CATEGORIES })
      await wrapper.find('[data-testid="edit-1"]').trigger('click')
      await flushPromises()
      await wrapper.find('[data-testid="edit-note"]').setValue('写到一半')

      await overlayOf(wrapper, 'edit').trigger('click')
      await flushPromises()

      expect(wrapper.find('[data-testid="edit-dialog"]').exists()).toBe(true)
      expect(wrapper.find('[data-testid="edit-note"]').element.value).toBe('写到一半')
    })
  })

  describe('没有明细支撑的那部分钱', () => {
    const CNY_ONLY = [{ currency: 'CNY', amount: '50298.47' }]

    it('明说这个期间还有钱不在这张表里', async () => {
      // 人民币从来没有 CSV，是手工录的月度聚合。不说的话，用户盯着一页
      // 美元记录，完全看不出同月还有 ¥50,298.47 存在
      const wrapper = await mountPage({ undrillableTotals: CNY_ONLY })
      const note = wrapper.find('[data-testid="undrillable-note"]')

      expect(note.exists()).toBe(true)
      expect(note.text()).toContain('50,298.47')
    })

    it('没有这种钱时不摆一条提示', async () => {
      // 每个月都挂一条「本期无遗漏」是纯噪声，看久了就会连真的那条一起忽略
      const wrapper = await mountPage({ undrillableTotals: [] })
      expect(wrapper.find('[data-testid="undrillable-note"]').exists()).toBe(false)
    })

    it('多币种各列各的，不相加', async () => {
      const wrapper = await mountPage({
        undrillableTotals: [
          { currency: 'CNY', amount: '50298.47' },
          { currency: 'USD', amount: '100.00' }
        ]
      })
      const text = wrapper.find('[data-testid="undrillable-note"]').text()

      expect(text).toContain('50,298.47')
      expect(text).toContain('100.00')
      expect(text).not.toContain('50,398')
    })

    it('徽章不得在有遗漏时说「可钻取」', async () => {
      // 这就是这条提示存在的理由：徽章原本对美元成立、对人民币不成立，
      // 而用户只看得到徽章
      const wrapper = await mountPage({ undrillableTotals: CNY_ONLY })
      const badge = wrapper.find('[data-testid="period-status"]').text()

      // 「不可钻取」里含有「可钻取」，所以 not.toContain 在这里恒假 ——
      // 断的必须是那句无条件的说法本身没出现
      expect(badge).not.toContain('聚合派生 · 可钻取')
      expect(badge).toContain('不可钻取')
    })

    it('没有遗漏时徽章照常说「可钻取」', async () => {
      const wrapper = await mountPage({ undrillableTotals: [] })
      expect(wrapper.find('[data-testid="period-status"]').text()).toContain('可钻取')
    })
  })

  describe('无明细的钱也要落在大类条上', () => {
    const CATS2 = [
      ...CATEGORIES,
      { id: 7, name: '人情', minorCategories: [{ id: 91, name: '亲戚往来' }] }
    ]
    const UNDRILLABLE = [
      { majorCategoryId: 20, currency: 'CNY', amount: '5798.47' },
      { majorCategoryId: 7, currency: 'CNY', amount: '40000.00' }
    ]
    const DRILLABLE = [{ majorCategoryId: 20, currency: 'USD', amount: '3408.81' }]

    const mountBar = () =>
      mountPage({
        cats: CATS2,
        majorTotals: DRILLABLE,
        undrillableByMajor: UNDRILLABLE,
        undrillableTotals: [{ currency: 'CNY', amount: '45798.47' }]
      })

    it('只有人民币的大类也要出现在条上', async () => {
      // 2026-11 的人情 ¥40,000 没有任何明细，是当月最大一项。
      // 条上没有它，用户看到的是一份静默少了最大一块的分布
      const wrapper = await mountBar()
      const bar = wrapper.find('[data-testid="major-totals"]')

      expect(bar.text()).toContain('人情')
      expect(bar.text()).toContain('40,000.00')
    })

    it('同一大类的明细金额与无明细金额并列，不相加', async () => {
      const wrapper = await mountBar()
      const housing = wrapper.find('[data-testid="major-total-20"]')

      expect(housing.text()).toContain('3,408.81')
      expect(housing.text()).toContain('5,798.47')
      expect(housing.text()).not.toContain('9,207')
    })

    it('无明细的那部分金额要标出来', async () => {
      // 不标的话，点进去得到一张空表，看着就是「这个大类没花钱」
      const wrapper = await mountBar()
      expect(wrapper.find('[data-testid="major-total-7"]').text()).toContain('无明细')
    })

    it('选中带无明细金额的大类时，提示收窄到这个大类', async () => {
      const wrapper = await mountBar()
      await wrapper.find('[data-testid="major-total-7"]').trigger('click')
      await flushPromises()

      const note = wrapper.find('[data-testid="undrillable-note"]').text()
      expect(note).toContain('40,000.00')
      // 期间总额里还含着住的 ¥5,798.47，选中人情后不该再提它
      expect(note).not.toContain('45,798.47')
    })

    it('未选中任何大类时，提示说的是整个期间', async () => {
      const wrapper = await mountBar()
      expect(wrapper.find('[data-testid="undrillable-note"]').text()).toContain('45,798.47')
    })
  })
})
