import request from './request'

// 支出分类相关API
export const expenseCategoryAPI = {
  // 获取所有分类（大类+子分类）
  getAll() {
    return request.get('/expenses/categories')
  },

  // 创建子分类
  createMinor(data) {
    return request.post('/expenses/categories/minor', data)
  },

  // 更新子分类
  updateMinor(id, data) {
    return request.put(`/expenses/categories/minor/${id}`, data)
  },

  // 停用子分类
  disableMinor(id) {
    return request.delete(`/expenses/categories/minor/${id}`)
  }
}

// 支出记录相关API
export const expenseRecordAPI = {
  // 获取指定期间的支出记录
  getByPeriod(familyId, period) {
    return request.get('/expenses/records', {
      params: { familyId, period }
    })
  },

  // 获取期间范围的支出记录
  getByPeriodRange(familyId, startPeriod, endPeriod) {
    return request.get('/expenses/records/range', {
      params: { familyId, startPeriod, endPeriod }
    })
  },

  // 创建支出记录
  create(data) {
    return request.post('/expenses/records', data)
  },

  // 批量保存支出记录
  batchSave(data) {
    return request.post('/expenses/records/batch', data)
  },

  // 更新支出记录
  update(id, data) {
    return request.put(`/expenses/records/${id}`, data)
  },

  // 删除支出记录
  delete(id) {
    return request.delete(`/expenses/records/${id}`)
  }
}

// 支出分析相关API
export const expenseAnalysisAPI = {
  // 获取年度大类汇总
  getAnnualMajorCategories(familyId, year, currency = 'USD') {
    return request.get('/expenses/analysis/annual/major-categories', {
      params: { familyId, year, currency }
    })
  },

  // 获取年度小类汇总
  getAnnualMinorCategories(familyId, year, majorCategoryId, currency = 'USD') {
    return request.get('/expenses/analysis/annual/minor-categories', {
      params: { familyId, year, majorCategoryId, currency }
    })
  },

  // 获取月度趋势
  getAnnualMonthlyTrend(familyId, year, minorCategoryId, currency = 'USD') {
    return request.get('/expenses/analysis/annual/monthly-trend', {
      params: { familyId, year, minorCategoryId, currency }
    })
  },

  // 获取预算执行分析
  getBudgetExecution(familyId, budgetYear, currency = 'USD') {
    return request.get('/expenses/analysis/budget-execution', {
      params: { familyId, budgetYear, currency }
    })
  },

  // 获取年度支出汇总（实际）- 包含资产/负债调整
  getAnnualSummary(familyId, year, currency = 'USD', includeTotals = true) {
    return request.get('/expenses/analysis/annual/summary', {
      params: { familyId, year, currency, includeTotals }
    })
  },

  // 刷新年度支出汇总（触发存储过程）
  refreshAnnualSummary(familyId, year) {
    return request.post('/expenses/analysis/annual/summary/calculate', null, {
      params: { familyId, year }
    })
  },

  // 获取多年度支出趋势数据
  getAnnualTrend(familyId, limit = 5, currency = 'USD') {
    return request.get('/expenses/analysis/annual/trend', {
      params: { familyId, limit, currency }
    })
  },

  // 获取各大类的多年度基础支出趋势
  getAnnualCategoryTrend(familyId, limit = 5, currency = 'USD') {
    return request.get('/expenses/analysis/annual/category-trend', {
      params: { familyId, limit, currency }
    })
  },

  // 获取年度汇总表（返回USD基准货币数据）
  getAnnualSummaryTable(familyId, limit = 5) {
    return request.get('/expenses/analysis/annual/summary-table', {
      params: { familyId, limit }
    })
  },

  // 月度多序列趋势。所有选中的线一次返回 —— 切换显隐不该重新请求。
  // series 形如 'TOTAL,FIXED_DAILY,LARGE_IRREGULAR,major:20,minor:84'
  getMonthlySeries({ familyId, year, startPeriod, endPeriod, currency = 'All', series }) {
    return request.get('/expenses/analysis/monthly-series', {
      params: { familyId, year, startPeriod, endPeriod, currency, series }
    })
  }
}

/**
 * 支出明细。
 *
 * 与 expenseAPI 的聚合接口并存：聚合是「某月某小类一个数字」，
 * 明细是构成那个数字的每一笔。有明细的期间，聚合由明细算出来。
 */
export const expenseDetailAPI = {
  // 分页查询。不传 period 时服务端默认当月 —— 明细表远大于其他表，
  // 无界查询就是一次全表扫描。要跨期间得显式 allPeriods=true。
  search(params) {
    return request.get('/expenses/details', { params })
  },

  // 期间三态：NEVER_IMPORTED / HAS_DETAIL / IMPORTED_EMPTY。
  // 「从未导入」和「被删空」的笔数都是 0，含义却相反。
  getPeriodStatus(period, familyId) {
    return request.get('/expenses/details/period-status', {
      params: { period, familyId }
    })
  },

  // 筛选器的来源选项。取自该家庭实际存在的数据 —— 按当前页取的话，
  // 没出现在这一页的来源就选不到，筛选器反而筛不全。
  getSources(familyId) {
    return request.get('/expenses/details/sources', { params: { familyId } })
  },

  // 手工新增一笔（人民币、现金等无 CSV 来源的开支）
  create(detail, familyId) {
    return request.post('/expenses/details', detail, { params: { familyId } })
  },

  // 修改一笔。服务端会打上「手工改动」标记，重跑导入将跳过它。
  update(id, detail, familyId) {
    return request.put(`/expenses/details/${id}`, detail, { params: { familyId } })
  },

  remove(id, familyId) {
    return request.delete(`/expenses/details/${id}`, { params: { familyId } })
  },

  // 重建会丢弃哪些手工改动。调用方必须先把这份清单给用户看过 ——
  // 服务端要求回显这个笔数才肯执行重建。
  getRebuildPreview(period, familyId) {
    return request.get('/expenses/details/rebuild-preview', {
      params: { period, familyId }
    })
  },

  // 强制重建。两道确认：期间逐字回显 + 将丢弃的手工改动笔数。
  rebuild({ familyId, expensePeriod, confirmedPeriod, acknowledgedManualEditCount }) {
    return request.post('/expenses/details/rebuild', {
      familyId, expensePeriod, confirmedPeriod, acknowledgedManualEditCount
    })
  }
}
