// 固定数据。覆盖 mock 里画到的每一种行：普通、手工改动、退款、同日同值两笔、纯手工笔。
const ok = (data) => Promise.resolve({ success: true, data })

const rows = [
  { id: 1, txnDate: '2026-11-03', expensePeriod: '2026-11', minorCategoryId: 67,
    amount: '84.12', currency: 'USD', source: 'chase_checking', account: 'ChaseXXXX',
    description: 'SAMPLE GROCERY #1182', sourceHash: 'h1', occurrence: 1, manuallyEdited: false },
  { id: 2, txnDate: '2026-11-05', expensePeriod: '2026-11', minorCategoryId: 82,
    amount: '280.80', currency: 'USD', source: 'chase_checking', account: 'ChaseXXXX',
    description: 'SAMPLE VALLEY HIGH SCH', note: '秋季学期，已报销一半', sourceHash: 'h2', occurrence: 1, manuallyEdited: true },
  { id: 3, txnDate: '2026-11-09', expensePeriod: '2026-11', minorCategoryId: 81,
    amount: '-32.50', currency: 'USD', source: 'chase_credit', account: 'ChaseXXXX',
    description: 'SAMPLE RETAIL — REFUND', sourceHash: 'h3', occurrence: 1, manuallyEdited: false },
  { id: 4, txnDate: '2026-11-12', expensePeriod: '2026-11', minorCategoryId: 67,
    amount: '18.00', currency: 'USD', source: 'venmo', account: 'Venmo',
    description: 'SAMPLE CAFE', sourceHash: 'h4', occurrence: 1, manuallyEdited: false },
  { id: 5, txnDate: '2026-11-12', expensePeriod: '2026-11', minorCategoryId: 67,
    amount: '18.00', currency: 'USD', source: 'venmo', account: 'Venmo',
    description: 'SAMPLE CAFE', sourceHash: 'h4', occurrence: 2, manuallyEdited: false },
  { id: 6, txnDate: '2026-11-18', expensePeriod: '2026-11', minorCategoryId: 67,
    amount: '2000.00', currency: 'CNY', source: 'MANUAL', account: '',
    description: '国内现金开支', sourceHash: null, occurrence: 1, manuallyEdited: true }
]

export const expenseCategoryAPI = {
  getAll: () => ok([
    { id: 10, name: '食', minorCategories: [{ id: 67, name: '饮食' }] },
    { id: 20, name: '住', minorCategories: [{ id: 81, name: '生活用品' }, { id: 84, name: '租房还贷' }] },
    { id: 30, name: '子女', minorCategories: [{ id: 82, name: '学费' }] },
    { id: 40, name: '保险', minorCategories: [{ id: 90, name: '养老保险' }] },
    { id: 50, name: '人情', minorCategories: [{ id: 91, name: '亲戚往来' }] }
  ])
}

export const expenseRecordAPI = {}

export const expenseAnalysisAPI = {
  getMonthlySeries: () => ok({
    periods: ['2025-03','2025-06','2025-09','2025-12','2026-03','2026-06','2026-09','2026-11'],
    currency: 'USD',
    series: [
      { key: 'TOTAL', label: '月总支出',
        values: ['11000','12400','9800','16420','10900','16420','12100','11464'],
        total: '251330.42', average: '11968.11', peakPeriod: '2026-06', peakAmount: '16420.11' },
      { key: 'FIXED_DAILY', label: '日常支出',
        values: ['4900','5010','4880','5120','4950','4980','5412','4900'],
        total: '103884.60', average: '4946.88', peakPeriod: '2026-09', peakAmount: '5412.07' },
      { key: 'LARGE_IRREGULAR', label: '不定期大项',
        values: ['2600','3100','1900','9180','2400','7100','3200','3100'],
        total: '74220.90', average: '3534.33', peakPeriod: '2025-12', peakAmount: '9180.00' },
      { key: 'major:20', label: '住',
        values: ['3408','3408','3408','3408','3408','3408','3408','3408'],
        total: '71584.01', average: '3408.76', peakPeriod: '2026-11', peakAmount: '3408.81' }
    ]
  })
}

export const expenseDetailAPI = {
  search: () => ok({
    content: rows,
    totalElements: 327,
    totalPages: 7,
    page: 0,
    size: 50,
    // 全量合计：远大于这一页的和，正是这个字段存在的理由
    totals: [
      { currency: 'USD', amount: '11463.97' },
      { currency: 'CNY', amount: '30298.47' }
    ],
    majorTotals: [
      { majorCategoryId: 10, currency: 'USD', amount: '1363.23' },
      { majorCategoryId: 20, currency: 'USD', amount: '3762.25' },
      { majorCategoryId: 30, currency: 'USD', amount: '280.80' }
    ]
  }),
  getSources: () => ok(['boa_checking', 'chase_checking', 'chase_credit', 'venmo', 'MANUAL']),
  getPeriodStatus: (period) => ok({
    period,
    status: period === '2024-06' ? 'NEVER_IMPORTED' : 'HAS_DETAIL',
    drillable: period !== '2024-06',
    // 人民币没有 CSV，只有手工录的月度聚合 —— 明细页里看不到这笔钱
    undrillableTotals: period === '2024-06'
      ? []
      : [{ currency: 'CNY', amount: '50298.47' }],
    // 人情只有人民币，没有任何明细 —— 大类条上必须出现，并标出来
    undrillableByMajor: period === '2024-06'
      ? []
      : [
          { majorCategoryId: 20, currency: 'CNY', amount: '5798.47' },
          { majorCategoryId: 40, currency: 'CNY', amount: '4500.00' },
          { majorCategoryId: 50, currency: 'CNY', amount: '40000.00' }
        ]
  }),
  create: () => ok({ id: 9 }),
  update: () => ok({ id: 1 }),
  remove: () => ok({ deleted: 1 }),
  getRebuildPreview: (period) => ok({
    period,
    manualEditCount: 3,
    losses: [
      { id: 2, txnDate: '2026-11-05', description: 'SAMPLE VALLEY HIGH SCH', amount: '280.80', currency: 'USD' },
      { id: 7, txnDate: '2026-11-14', description: 'CHECK 146', amount: '10000.00', currency: 'USD' },
      { id: 8, txnDate: '2026-11-21', description: 'WIRE IN', amount: '26700.00', currency: 'USD' }
    ]
  }),
  rebuild: () => ok({ deleted: 10 })
}
