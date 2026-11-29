<template>
  <div class="p-3 md:p-6 space-y-4 md:space-y-6">
    <!-- 标题 + 时间轴 + 币种 -->
    <div class="bg-white rounded-lg shadow border border-gray-200 p-3 md:p-4">
      <div class="flex flex-col md:flex-row md:items-center md:justify-between gap-3">
        <h1 class="text-xl md:text-2xl font-bold text-gray-900">月度支出趋势</h1>

        <div class="flex flex-col sm:flex-row items-stretch sm:items-center gap-2 md:gap-3">
          <div class="flex items-center gap-2">
            <label class="text-xs md:text-sm font-medium text-gray-700 whitespace-nowrap">时间轴：</label>
            <button
              data-testid="mode-year"
              :class="[
                'px-2 md:px-3 py-1.5 rounded-md border text-xs md:text-sm',
                mode === 'year'
                  ? 'border-primary bg-primary/10 text-primary'
                  : 'border-gray-300 bg-white text-gray-700 hover:bg-gray-50'
              ]"
              @click="setMode('year')"
            >按年</button>
            <button
              data-testid="mode-range"
              :class="[
                'px-2 md:px-3 py-1.5 rounded-md border text-xs md:text-sm',
                mode === 'range'
                  ? 'border-primary bg-primary/10 text-primary'
                  : 'border-gray-300 bg-white text-gray-700 hover:bg-gray-50'
              ]"
              @click="setMode('range')"
            >自由起止</button>
          </div>

          <select
            v-if="mode === 'year'"
            v-model="year"
            data-testid="year-select"
            class="px-2 md:px-3 py-1.5 border border-gray-300 rounded-lg text-xs md:text-sm focus:outline-none focus:ring-2 focus:ring-primary"
          >
            <option v-for="y in yearOptions" :key="y" :value="String(y)">{{ y }}</option>
          </select>

          <template v-else>
            <input
              v-model="startPeriod"
              data-testid="start-period"
              type="month"
              class="px-2 py-1.5 border border-gray-300 rounded-lg text-xs md:text-sm"
            >
            <span class="text-gray-500 text-xs self-center">→</span>
            <input
              v-model="endPeriod"
              data-testid="end-period"
              type="month"
              class="px-2 py-1.5 border border-gray-300 rounded-lg text-xs md:text-sm"
            >
          </template>

          <div class="flex items-center gap-2">
            <label class="text-xs md:text-sm font-medium text-gray-700 whitespace-nowrap">币种：</label>
            <select
              v-model="currency"
              data-testid="currency-select"
              class="px-2 md:px-3 py-1.5 border border-gray-300 rounded-lg text-xs md:text-sm focus:outline-none focus:ring-2 focus:ring-primary"
            >
              <option value="All">全部币种（折算为USD）</option>
              <option value="USD">USD ($)</option>
              <option value="CNY">CNY (¥)</option>
            </select>
          </div>

          <button
            data-testid="refresh"
            class="px-3 md:px-4 py-1.5 bg-primary text-white rounded-md hover:bg-primary/90 text-xs md:text-sm font-medium whitespace-nowrap"
            @click="load"
          >刷新</button>
        </div>
      </div>

      <p v-if="rangeError" data-testid="range-error" class="mt-2 text-xs md:text-sm text-red-600">
        {{ rangeError }}
      </p>
      <p
        v-if="categoryWarning"
        data-testid="category-warning"
        class="mt-2 text-xs md:text-sm text-amber-700"
      >{{ categoryWarning }}</p>

      <!-- 曲线选择 -->
      <div class="mt-3 bg-gray-50 border border-gray-200 rounded-lg p-2 md:p-3">
        <div class="flex items-center justify-between mb-2">
          <span class="text-xs md:text-sm font-medium text-gray-700">显示曲线：</span>
          <span class="flex gap-2">
            <button
              class="text-xs px-2 py-1 text-primary hover:bg-primary/10 rounded"
              @click="selectAll"
            >全选</button>
            <button
              class="text-xs px-2 py-1 text-gray-600 hover:bg-gray-200 rounded"
              @click="selectNone"
            >清空</button>
          </span>
        </div>
        <div class="flex flex-wrap gap-2">
          <label
            v-for="option in seriesOptions"
            :key="option.key"
            class="inline-flex items-center gap-1.5 px-2 md:px-3 py-1.5 bg-white border border-gray-300 rounded-md hover:bg-gray-50 cursor-pointer text-xs md:text-sm"
          >
            <input
              type="checkbox"
              :value="option.key"
              :data-testid="`select-${option.key}`"
              :checked="!hidden.includes(option.key)"
              class="w-3 h-3 md:w-4 md:h-4 text-primary focus:ring-2 focus:ring-primary rounded"
              @change="toggleVisible(option.key)"
            >
            <span v-if="option.icon" class="text-base">{{ option.icon }}</span>
            <span class="text-gray-700">{{ option.label }}</span>
          </label>
        </div>
      </div>
    </div>

    <!-- 图表 -->
    <div class="bg-white rounded-lg shadow border border-gray-200 p-3 md:p-4">
      <div v-if="loading" class="py-12 text-center text-gray-500 text-sm">加载中…</div>

      <div
        v-else-if="loadError"
        data-testid="load-error"
        class="py-12 text-center text-red-600 text-sm"
      >
        {{ loadError }}
        <button
          class="ml-2 px-2 py-1 bg-white text-gray-700 border border-gray-300 rounded text-xs"
          @click="load"
        >重试</button>
      </div>

      <div
        v-else-if="result.series.length === 0"
        data-testid="empty-state"
        class="py-12 text-center text-gray-500 text-sm"
      >
        这个区间没有任何支出记录
      </div>

      <div v-else data-testid="chart-area">
        <!-- 图例。点一下只切显隐，不重新查询。 -->
        <div class="flex flex-wrap gap-3 md:gap-4 mb-3 text-xs md:text-sm">
          <button
            v-for="s in result.series"
            :key="s.key"
            :data-testid="`toggle-${s.key}`"
            class="inline-flex items-center gap-1.5"
            @click="toggleVisible(s.key)"
          >
            <span :class="['inline-block w-3 h-0.5 rounded', swatchFor(s.key)]"></span>
            <span
              :data-testid="`legend-${s.key}`"
              :class="hidden.includes(s.key) ? 'opacity-40 line-through text-gray-500' : 'text-gray-700'"
            >{{ s.label }}{{ hidden.includes(s.key) ? '（已关闭）' : '' }}</span>
          </button>
        </div>

        <p
          v-if="visibleKeys.length === 0"
          data-testid="all-hidden"
          class="py-8 text-center text-gray-500 text-sm"
        >所有曲线都已隐藏 —— 这不是没有数据，勾选上面任意一条即可显示。</p>

        <div v-show="visibleKeys.length > 0" class="h-64 md:h-96 w-full">
          <canvas ref="chartCanvas" class="w-full h-full"></canvas>
        </div>

        <!-- 统计表 -->
        <div class="overflow-auto mt-4">
          <table class="min-w-full text-xs md:text-sm">
            <thead class="bg-gray-50">
              <tr>
                <th class="px-2 py-1.5 text-left font-medium text-gray-700">曲线</th>
                <th class="px-2 py-1.5 text-right font-medium text-gray-700">区间合计</th>
                <th class="px-2 py-1.5 text-right font-medium text-gray-700">月均</th>
                <th class="px-2 py-1.5 text-left font-medium text-gray-700">最高月</th>
              </tr>
            </thead>
            <tbody class="divide-y divide-gray-200">
              <tr
                v-for="s in result.series"
                :key="`stat-${s.key}`"
                :data-testid="`stat-${s.key}`"
                :class="hidden.includes(s.key) ? 'opacity-40' : ''"
              >
                <td class="px-2 py-1.5 whitespace-nowrap">
                  <span
                    :class="['inline-block w-3 h-0.5 rounded mr-1.5 align-middle', swatchFor(s.key)]"
                  ></span>
                  {{ s.label }}{{ hidden.includes(s.key) ? '（已关闭）' : '' }}
                </td>
                <td class="px-2 py-1.5 text-right whitespace-nowrap font-medium text-gray-900">
                  {{ formatCurrency(s.total) }}
                </td>
                <td class="px-2 py-1.5 text-right whitespace-nowrap text-gray-900">
                  {{ formatCurrency(s.average) }}
                </td>
                <td class="px-2 py-1.5 whitespace-nowrap text-gray-700">
                  {{ s.peakPeriod }} · {{ formatCurrency(s.peakAmount) }}
                </td>
              </tr>
            </tbody>
          </table>
        </div>

        <p
          data-testid="total-basis-note"
          class="mt-3 text-xs text-gray-600 bg-gray-50 rounded-md px-3 py-2"
        >
          <strong>「月总支出」= <code>expense_records</code> 的裸合计</strong>，不含资产/负债调整。
          年度分析页的「实际支出」含调整，因此两处数字<strong>本来就不相等</strong> ——
          调整额是年度概念，按月摊不出来，硬摊出的月值没有任何明细支撑。
        </p>
      </div>
    </div>
  </div>
</template>

<script setup>
import { ref, computed, onMounted, onUnmounted, nextTick, watch } from 'vue'
import { Chart, registerables } from 'chart.js'
import { expenseAnalysisAPI, expenseCategoryAPI } from '../../api/expense'
import { familyAPI } from '../../api/family'

Chart.register(...registerables)

// 与 mock 一致：总=近黑，日常=项目 primary 绿，大项=橙，分类线取蓝系
// 图表用的十六进制值与图例色块用的 Tailwind 类一一对应。
// 色块不能用内联样式（项目约定），所以这里维护一张对照表。
const SERIES_COLORS = {
  TOTAL: '#111827',
  FIXED_DAILY: 'hsl(142 76% 36%)',
  LARGE_IRREGULAR: '#ea580c'
}
const SERIES_SWATCH = {
  TOTAL: 'bg-gray-900',
  FIXED_DAILY: 'bg-primary',
  LARGE_IRREGULAR: 'bg-orange-600'
}
const CATEGORY_COLORS = ['#1d4ed8', '#7c3aed', '#be185d', '#0891b2', '#a16207']
const CATEGORY_SWATCH = ['bg-blue-700', 'bg-violet-600', 'bg-pink-700', 'bg-cyan-600', 'bg-yellow-700']

const familyId = ref(null)
const loading = ref(false)
const loadError = ref('')
const rangeError = ref('')
const categories = ref([])
const categoryWarning = ref('')

const mode = ref('year')
const year = ref(String(new Date().getFullYear()))
const startPeriod = ref('')
const endPeriod = ref('')
const currency = ref('All')

// 契约要的是「一次请求带回全部序列，之后切换显隐纯前端」。
// 所以请求的是所有可画的线，勾选框和图例都只改 hidden —— 两者都不重查。
const hidden = ref([])

const allSeriesKeys = computed(() => seriesOptions.value.map((o) => o.key))
const visibleKeys = computed(() =>
  allSeriesKeys.value.filter((k) => !hidden.value.includes(k))
)

const result = ref({ periods: [], currency: 'USD', series: [] })

const chartCanvas = ref(null)
let chart = null

const yearOptions = computed(() => {
  const now = new Date().getFullYear()
  return Array.from({ length: 10 }, (_, i) => now - i)
})

const seriesOptions = computed(() => [
  { key: 'TOTAL', label: '月总支出' },
  { key: 'FIXED_DAILY', label: '日常支出 · FIXED_DAILY' },
  { key: 'LARGE_IRREGULAR', label: '不定期大项 · LARGE_IRREGULAR' },
  ...categories.value.map((c) => ({
    key: `major:${c.id}`,
    label: `${c.name}（大类）`,
    icon: c.icon
  }))
])

const categoryIndexOf = (key) =>
  result.value.series
    .filter((s) => !SERIES_COLORS[s.key])
    .findIndex((s) => s.key === key)

const colorFor = (key) => {
  if (SERIES_COLORS[key]) return SERIES_COLORS[key]
  const index = categoryIndexOf(key)
  return CATEGORY_COLORS[(index < 0 ? 0 : index) % CATEGORY_COLORS.length]
}

const swatchFor = (key) => {
  if (SERIES_SWATCH[key]) return SERIES_SWATCH[key]
  const index = categoryIndexOf(key)
  return CATEGORY_SWATCH[(index < 0 ? 0 : index) % CATEGORY_SWATCH.length]
}

// 金额按服务端回报的币种格式化 —— All 时它回的是 USD，因为值已经折算过
const formatCurrency = (amount) => {
  // 缺字段渲染成 $0.00 会把「没拿到」说成「是零」
  if (amount === null || amount === undefined || amount === '') return '—'
  const value = Number(amount)
  if (Number.isNaN(value)) return '—'
  const formatted = new Intl.NumberFormat('zh-CN', {
    style: 'decimal',
    minimumFractionDigits: 2,
    maximumFractionDigits: 2
  }).format(Math.abs(value))
  const symbol = result.value.currency === 'CNY' ? '¥' : '$'
  return `${value < 0 ? '-' : ''}${symbol}${formatted}`
}

const setMode = (next) => {
  mode.value = next
  rangeError.value = ''
}

/** 勾选框与图例是同一件事：只切显隐，绝不重查。 */
const toggleVisible = (key) => {
  hidden.value = hidden.value.includes(key)
    ? hidden.value.filter((k) => k !== key)
    : [...hidden.value, key]
  renderChart()
}

const selectAll = () => {
  hidden.value = []
  renderChart()
}

const selectNone = () => {
  hidden.value = [...allSeriesKeys.value]
  renderChart()
}

// 只认最后一次请求的结果。连点刷新时先发的慢响应后到，会把新区间的
// 数据覆盖成旧的 —— 而控件上显示的还是新区间，对不上且看不出原因。
let requestSeq = 0

const load = async () => {
  if (!familyId.value) return

  // 先校验再占序号。反过来的话，一次提前返回会让在途响应被判作废，
  // 而它的 finally 又清不掉 loading —— 页面就永远停在「加载中…」。
  rangeError.value = ''
  if (mode.value === 'range') {
    if (!startPeriod.value || !endPeriod.value) {
      // 刚切过来还没选月份，这不是错误，只是还没填
      return
    }
    if (startPeriod.value > endPeriod.value) {
      // 本地就拦住：这个错不需要一次往返才能发现
      rangeError.value = `起始月不得晚于结束月：${startPeriod.value} 晚于 ${endPeriod.value}`
      return
    }
  }

  const seq = ++requestSeq
  loading.value = true
  loadError.value = ''
  try {
    const params = {
      familyId: familyId.value,
      currency: currency.value,
      // 全部都要：少取一条线，用户勾它的时候就得再跑一趟
      series: allSeriesKeys.value.join(',')
    }
    if (mode.value === 'year') {
      params.year = Number(year.value)
    } else {
      params.startPeriod = startPeriod.value
      params.endPeriod = endPeriod.value
    }

    const res = await expenseAnalysisAPI.getMonthlySeries(params)
    if (seq !== requestSeq) {
      return
    }
    if (res && res.success) {
      result.value = res.data
    } else {
      loadError.value = '查询失败，下面显示的不是这个区间的真实情况'
    }
  } catch (error) {
    if (seq !== requestSeq) {
      return
    }
    // 静默清空会显示成「这个区间没有支出」—— 与真相相反
    loadError.value = '查询失败，下面显示的不是这个区间的真实情况'
  } finally {
    if (seq === requestSeq) {
      loading.value = false
    }
  }

  if (seq !== requestSeq) {
    return
  }

  // 必须等 loading 落下、canvas 真的进了 DOM 之后再画。
  // canvas 在 v-else 里，loading 为真时它根本不存在，
  // 这时候调 renderChart 只会静默返回 —— 图表永远是空的，而测试看不出来。
  await nextTick()
  renderChart()
}

const renderChart = () => {
  if (!chartCanvas.value) return
  if (chart) {
    chart.destroy()
    chart = null
  }

  const visible = result.value.series.filter((s) => !hidden.value.includes(s.key))

  chart = new Chart(chartCanvas.value, {
    type: 'line',
    data: {
      labels: result.value.periods,
      datasets: visible.map((s) => ({
        label: s.label,
        data: s.values.map((v) => Number(v)),
        borderColor: colorFor(s.key),
        backgroundColor: colorFor(s.key),
        borderWidth: 2,
        tension: 0.1,
        pointRadius: 2
      }))
    },
    options: {
      responsive: true,
      maintainAspectRatio: false,
      plugins: { legend: { display: false } },
      scales: { y: { beginAtZero: true } }
    }
  })
}

// 只有真正改变数据的东西才重查：时间轴、年份、币种。
// 显隐不在其中 —— 那是契约明确禁止重查的。
watch([mode, year, currency], () => {
  load()
})

onUnmounted(() => {
  // 不销毁的话，每次重新进这个页面都会在一个已脱离文档的 canvas 上
  // 留下一个实例，页面会越用越慢
  if (chart) {
    chart.destroy()
    chart = null
  }
})

onMounted(async () => {
  try {
    const familyRes = await familyAPI.getDefault()
    if (familyRes && familyRes.success) {
      familyId.value = familyRes.data.id
    } else {
      // 不抛异常的失败同样是失败。只接住 reject 的话，这条路会一路走到
      // 「这个区间没有任何支出记录」—— 又一个把失败画成零的地方。
      loadError.value = '无法确定当前家庭，页面没有加载任何数据'
      return
    }
  } catch (error) {
    loadError.value = '无法确定当前家庭，页面没有加载任何数据'
    return
  }

  try {
    const catRes = await expenseCategoryAPI.getAll()
    if (catRes && catRes.success) {
      categories.value = catRes.data || []
    }
  } catch (error) {
    categories.value = []
    categoryWarning.value = '分类清单没能加载，只能按总额/日常/大项三条线查看'
  }

  await load()
})
</script>
