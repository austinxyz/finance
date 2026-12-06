<template>
  <div class="p-3 md:p-6 space-y-4 md:space-y-6">
    <!-- 标题 + 期间状态 + 控制栏 -->
    <div class="bg-white rounded-lg shadow border border-gray-200 p-3 md:p-4">
      <div class="flex flex-col md:flex-row md:items-start md:justify-between gap-3">
        <div class="flex flex-wrap items-center gap-2">
          <h1 class="text-xl md:text-2xl font-bold text-gray-900">支出明细</h1>
          <span
            data-testid="period-status"
            :class="[
              'inline-block text-xs px-2 py-0.5 rounded-full whitespace-nowrap',
              periodStatus === 'HAS_DETAIL'
                ? 'bg-primary/10 text-primary'
                : 'bg-gray-100 text-gray-600'
            ]"
          >
            {{ periodStatusLabel }}
          </span>
        </div>

        <div class="flex flex-col sm:flex-row items-stretch sm:items-center gap-2 md:gap-3">
          <div class="flex items-center gap-2">
            <label class="text-xs md:text-sm font-medium text-gray-700 whitespace-nowrap">期间：</label>
            <input
              v-model="filters.period"
              data-testid="filter-period"
              type="month"
              class="flex-1 sm:flex-none px-2 md:px-3 py-1.5 border border-gray-300 rounded-lg text-xs md:text-sm focus:outline-none focus:ring-2 focus:ring-primary"
            >
          </div>
          <div class="flex items-center gap-2">
            <label class="text-xs md:text-sm font-medium text-gray-700 whitespace-nowrap">币种：</label>
            <select
              v-model="filters.currency"
              data-testid="filter-currency"
              class="flex-1 sm:flex-none px-2 md:px-3 py-1.5 border border-gray-300 rounded-lg text-xs md:text-sm focus:outline-none focus:ring-2 focus:ring-primary"
            >
              <option value="">全部币种（各自原币种显示）</option>
              <option value="USD">USD ($)</option>
              <option value="CNY">CNY (¥)</option>
            </select>
          </div>
          <button
            data-testid="filter-apply"
            class="px-3 md:px-4 py-1.5 bg-primary text-white rounded-md hover:bg-primary/90 text-xs md:text-sm font-medium whitespace-nowrap"
            @click="reload"
          >
            刷新
          </button>
          <button
            v-if="periodStatus === 'HAS_DETAIL'"
            data-testid="rebuild-open"
            class="px-3 md:px-4 py-1.5 bg-white text-red-600 border border-red-200 rounded-md hover:bg-red-50 text-xs md:text-sm font-medium whitespace-nowrap"
            @click="openRebuild"
          >
            强制重建…
          </button>
        </div>
      </div>

      <!-- 筛选条。窄屏默认收起：六个输入框摊开会占掉整屏，
           而手机上大多数时候只是来看看这个月花了多少。 -->
      <button
        data-testid="filter-toggle"
        class="md:hidden w-full mt-3 px-3 py-2 bg-white text-gray-700 border border-gray-300 rounded-md text-sm"
        @click="filtersOpen = !filtersOpen"
      >
        筛选 · 6 项 {{ filtersOpen ? '▴' : '▾' }}
      </button>

      <div
        :class="[
          'mt-3 flex-wrap items-center gap-2 bg-gray-50 border border-gray-200 rounded-lg p-2 md:p-3',
          filtersOpen ? 'flex' : 'hidden md:flex'
        ]"
      >
        <label class="text-xs md:text-sm font-medium text-gray-700">小类：</label>
        <select
          v-model.number="filters.minorCategoryId"
          data-testid="filter-minor"
          class="w-32 md:w-44 px-2 py-1.5 border border-gray-300 rounded-lg text-xs md:text-sm"
        >
          <option :value="null">全部小类</option>
          <optgroup v-for="major in categories" :key="major.id" :label="major.name">
            <option
              v-for="m in major.minorCategories || []"
              :key="m.id"
              :value="m.id"
            >{{ m.name }}</option>
          </optgroup>
        </select>
        <label class="text-xs md:text-sm font-medium text-gray-700">来源：</label>
        <select
          v-model="filters.source"
          data-testid="filter-source"
          class="w-28 md:w-40 px-2 py-1.5 border border-gray-300 rounded-lg text-xs md:text-sm"
        >
          <option value="">全部来源</option>
          <option v-for="s in sources" :key="s" :value="s">{{ s }}</option>
        </select>
        <label class="text-xs md:text-sm font-medium text-gray-700">金额：</label>
        <input
          v-model="filters.minAmount"
          data-testid="filter-min"
          type="number"
          placeholder="最小"
          class="w-20 md:w-24 px-2 py-1.5 border border-gray-300 rounded-lg text-xs md:text-sm"
        >
        <span class="text-gray-500 text-xs">—</span>
        <input
          v-model="filters.maxAmount"
          data-testid="filter-max"
          type="number"
          placeholder="最大"
          class="w-20 md:w-24 px-2 py-1.5 border border-gray-300 rounded-lg text-xs md:text-sm"
        >
        <label class="text-xs md:text-sm font-medium text-gray-700">摘要：</label>
        <input
          v-model="filters.keyword"
          data-testid="filter-keyword"
          placeholder="关键词"
          class="w-32 md:w-40 px-2 py-1.5 border border-gray-300 rounded-lg text-xs md:text-sm"
        >
        <button
          data-testid="filter-clear"
          class="px-2 md:px-3 py-1.5 bg-white text-gray-700 border border-gray-300 rounded-md hover:bg-gray-50 text-xs md:text-sm"
          @click="clearFilters"
        >
          清空
        </button>
      </div>

      <!-- 有聚合金额但没有明细支撑的部分。不说的话，用户盯着一页美元记录，
           完全看不出同月还有一笔人民币存在，而徽章还在说「可钻取」。 -->
      <p
        v-if="noteTotals.length"
        data-testid="undrillable-note"
        class="mt-3 px-3 py-2 bg-amber-50 border border-amber-200 rounded-lg text-xs md:text-sm text-amber-800"
      >
        本期还有
        <span v-for="(u, i) in noteTotals" :key="u.currency" class="font-semibold">
          {{ formatCurrency(u.amount, u.currency) }}<span v-if="i < noteTotals.length - 1">、</span>
        </span>
        不在下面这张表里 —— 这部分是手工维护的月度聚合，没有逐笔明细，无法钻取。
        分析页看到的总额包含它们。
      </p>

      <!-- 大类合计条。点一下按该大类筛明细，再点取消。
           合计本身不受选中影响 —— 否则选完就切不到别的大类了。 -->
      <div
        v-if="majorTotalGroups.length"
        data-testid="major-totals"
        class="flex flex-wrap gap-2 mt-3"
      >
        <button
          v-for="g in majorTotalGroups"
          :key="g.id"
          :data-testid="`major-total-${g.id}`"
          :class="[
            'text-left px-2 md:px-3 py-2 rounded-md border text-xs md:text-sm',
            filters.majorCategoryId === g.id
              ? 'bg-primary/10 border-primary text-primary'
              : 'bg-white border-gray-200 text-gray-700 hover:bg-gray-50'
          ]"
          @click="selectMajor(g.id)"
        >
          <span class="font-medium">{{ g.name }}</span>
          <span
            v-for="a in g.amounts"
            :key="`${a.currency}-${a.drillable}`"
            class="block font-semibold"
          >
            {{ formatCurrency(a.amount, a.currency) }}
            <span v-if="!a.drillable" class="font-normal text-[10px] text-amber-700">无明细</span>
          </span>
        </button>
      </div>

      <!-- 统计。无明细期间不显示 —— 摆一排 0 会让人以为「这个月没花钱」，
           而真相是这个月的数字在聚合里，只是没有逐笔数据。 -->
      <div v-if="periodStatus !== 'NEVER_IMPORTED'" data-testid="stats" class="grid grid-cols-2 md:grid-cols-4 gap-2 mt-3">
        <div class="bg-gray-50 rounded-md px-2 md:px-3 py-2">
          <div class="text-xs text-gray-600">笔数</div>
          <div class="text-sm md:text-base font-semibold text-gray-900">{{ totalElements }}</div>
        </div>
        <div class="bg-gray-50 rounded-md px-2 md:px-3 py-2">
          <div class="text-xs text-gray-600">合计</div>
          <div
            v-if="totals.length === 1"
            data-testid="page-total"
            class="text-sm md:text-base font-semibold text-gray-900"
          >
            {{ formatCurrency(totals[0].amount, totals[0].currency) }}
          </div>
          <div v-else data-testid="page-total" class="text-sm md:text-base font-semibold text-gray-900">
            <span v-for="(t, i) in totals" :key="t.currency">
              <span v-if="i > 0" class="text-gray-400 mx-1">·</span>{{ formatCurrency(t.amount, t.currency) }}
            </span>
            <span v-if="totals.length === 0">—</span>
          </div>
        </div>
        <div class="bg-gray-50 rounded-md px-2 md:px-3 py-2">
          <div class="text-xs text-gray-600">其中手工改动</div>
          <div class="text-sm md:text-base font-semibold text-amber-700">{{ editedCount }}</div>
        </div>
        <div class="bg-gray-50 rounded-md px-2 md:px-3 py-2">
          <div class="text-xs text-gray-600">其中纯手工笔</div>
          <div class="text-sm md:text-base font-semibold text-blue-700">{{ manualCount }}</div>
        </div>
      </div>

      <p v-if="periodStatus !== 'HAS_DETAIL'" class="mt-3 text-xs text-gray-600 bg-gray-50 rounded-md px-3 py-2">
        {{ periodStatusHint }}
      </p>
    </div>

    <!-- 明细表 -->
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

      <div v-else-if="details.length === 0" class="py-12 text-center text-gray-500 text-sm">
        {{ periodStatus === 'HAS_DETAIL' ? '该筛选条件下没有明细' : periodStatusHint }}
      </div>

      <!-- 窄屏：卡片列表。表格在 375px 下会把摘要挤成四行。 -->
      <div v-else class="md:hidden space-y-2" data-testid="detail-cards">
        <div
          v-for="row in details"
          :key="`card-${row.id}`"
          :class="['border border-gray-200 rounded-lg p-3', rowClass(row)]"
        >
          <div class="flex items-start justify-between gap-2">
            <span class="text-sm font-medium text-gray-900">{{ row.description }}</span>
            <span
              class="text-sm font-semibold whitespace-nowrap"
              :class="isRefund(row) ? 'text-primary' : 'text-gray-900'"
            >{{ formatCurrency(row.amount, row.currency) }}</span>
          </div>
          <div class="mt-1 text-xs text-gray-500">
            {{ row.txnDate }} · {{ row.source }} · {{ categoryLabel(row.minorCategoryId) }}
          </div>
          <div v-if="row.note" class="mt-1 text-xs text-gray-700 italic">{{ row.note }}</div>
          <div class="mt-2 flex items-center justify-between gap-2">
            <span>
              <span
                v-if="isManualRow(row)"
                class="inline-block text-xs px-2 py-0.5 rounded-full bg-blue-100 text-blue-700"
              >手工笔 · 重导不触碰</span>
              <span
                v-else-if="row.manuallyEdited"
                class="inline-block text-xs px-2 py-0.5 rounded-full bg-amber-100 text-amber-700"
              >手工改动 · 重导跳过</span>
              <span
                v-else-if="isRefund(row)"
                class="inline-block text-xs px-2 py-0.5 rounded-full bg-gray-100 text-gray-600"
              >退款</span>
            </span>
            <span class="whitespace-nowrap">
              <button
                class="px-2 py-1 bg-white text-gray-700 border border-gray-300 rounded text-xs"
                @click="openEdit(row)"
              >改</button>
              <button
                class="ml-1 px-2 py-1 bg-white text-red-600 border border-red-200 rounded text-xs"
                @click="removeRow(row)"
              >删</button>
            </span>
          </div>
        </div>
      </div>

      <div v-if="details.length && !loading && !loadError" class="hidden md:block overflow-auto">
        <table class="min-w-full text-xs md:text-sm">
          <thead class="bg-gray-50">
            <tr>
              <th class="px-2 py-1.5 text-left font-medium text-gray-700 whitespace-nowrap">交易日期</th>
              <th class="px-2 py-1.5 text-left font-medium text-gray-700">原始摘要</th>
              <th class="px-2 py-1.5 text-left font-medium text-gray-700 whitespace-nowrap">来源 · 账号</th>
              <th class="px-2 py-1.5 text-left font-medium text-gray-700 whitespace-nowrap">分类</th>
              <th class="px-2 py-1.5 text-right font-medium text-gray-700">金额</th>
              <th class="px-2 py-1.5 text-left font-medium text-gray-700">标记</th>
              <th class="px-2 py-1.5 text-left font-medium text-gray-700">操作</th>
            </tr>
          </thead>
          <tbody class="divide-y divide-gray-200">
            <tr
              v-for="row in details"
              :key="row.id"
              :class="rowClass(row)"
            >
              <td class="px-2 py-1.5 whitespace-nowrap text-gray-900">{{ row.txnDate }}</td>
              <td class="px-2 py-1.5 text-gray-900">
                {{ row.description }}
                <div v-if="row.note" class="text-xs text-gray-600 italic">{{ row.note }}</div>
              </td>
              <td class="px-2 py-1.5 whitespace-nowrap text-gray-600">
                {{ row.source }}
                <div class="text-gray-500">{{ row.account }}</div>
              </td>
              <td class="px-2 py-1.5 whitespace-nowrap text-gray-900">
                {{ categoryLabel(row.minorCategoryId) }}
              </td>
              <td
                :data-testid="`row-amount-${row.id}`"
                class="px-2 py-1.5 text-right whitespace-nowrap font-medium"
                :class="isRefund(row) ? 'text-primary' : 'text-gray-900'"
              >
                {{ formatCurrency(row.amount, row.currency) }}
              </td>
              <td class="px-2 py-1.5 whitespace-nowrap">
                <span
                  v-if="isManualRow(row)"
                  data-testid="badge-manual"
                  class="inline-block text-xs px-2 py-0.5 rounded-full bg-blue-100 text-blue-700"
                >手工笔 · 重导不触碰</span>
                <span
                  v-else-if="row.manuallyEdited"
                  data-testid="badge-edited"
                  class="inline-block text-xs px-2 py-0.5 rounded-full bg-amber-100 text-amber-700"
                >手工改动 · 重导跳过</span>
                <span
                  v-else-if="isRefund(row)"
                  class="inline-block text-xs px-2 py-0.5 rounded-full bg-gray-100 text-gray-600"
                >退款</span>
              </td>
              <td class="px-2 py-1.5 whitespace-nowrap">
                <button
                  :data-testid="`edit-${row.id}`"
                  class="px-2 py-1 bg-white text-gray-700 border border-gray-300 rounded hover:bg-gray-50 text-xs"
                  @click="openEdit(row)"
                >改</button>
                <button
                  :data-testid="`delete-${row.id}`"
                  class="ml-1 px-2 py-1 bg-white text-red-600 border border-red-200 rounded hover:bg-red-50 text-xs"
                  @click="removeRow(row)"
                >删</button>
              </td>
            </tr>
          </tbody>
        </table>
      </div>

      <div class="flex flex-wrap items-center justify-between gap-2 mt-3 text-xs md:text-sm text-gray-600">
        <span>第 {{ rangeStart }}–{{ rangeEnd }} 条，共 {{ totalElements }} 条 · 每页 {{ pageSize }}</span>
        <span class="flex items-center gap-2">
          <button
            data-testid="prev-page"
            :disabled="page === 0"
            class="px-2 md:px-3 py-1.5 bg-white text-gray-700 border border-gray-300 rounded-md hover:bg-gray-50 disabled:opacity-40"
            @click="goPage(page - 1)"
          >上一页</button>
          <button
            data-testid="next-page"
            :disabled="page + 1 >= totalPages"
            class="px-2 md:px-3 py-1.5 bg-white text-gray-700 border border-gray-300 rounded-md hover:bg-gray-50 disabled:opacity-40"
            @click="goPage(page + 1)"
          >下一页</button>
          <button
            v-if="periodStatus === 'HAS_DETAIL'"
            data-testid="add-detail"
            class="px-2 md:px-3 py-1.5 bg-primary text-white rounded-md hover:bg-primary/90 font-medium"
            @click="openCreate"
          >+ 手工新增一笔</button>
        </span>
      </div>
    </div>

    <!-- 操作失败提示 -->
    <p
      v-if="actionError"
      data-testid="action-error"
      class="bg-red-50 border border-red-200 text-red-600 rounded-lg px-3 py-2 text-xs md:text-sm"
    >{{ actionError }}</p>

    <!-- 删除确认。浮层而不是页面流里的一块：列表长的时候，在页底展开的
         对话框等于屏幕上什么都没发生。 -->
    <div
      v-if="pendingDelete"
      data-testid="delete-overlay"
      class="fixed inset-0 z-50 flex items-start md:items-center justify-center p-4 bg-black/40 overflow-y-auto"
    >
      <div
        data-testid="delete-dialog"
        class="bg-red-50 border border-red-200 rounded-lg p-4 max-w-md w-full my-auto max-h-full overflow-y-auto"
        @click.stop
      >
      <p class="text-xs md:text-sm text-gray-900">
        删除这一笔？<strong>{{ pendingDelete.description }}</strong>
        {{ formatCurrency(pendingDelete.amount, pendingDelete.currency) }}
      </p>
      <p class="mt-1 text-xs text-gray-600">
        删除后当月聚合会立刻重算。{{ pendingDelete.sourceHash
          ? '这一笔来自 CSV，重跑导入可以把它带回来。'
          : '这是一笔手工录入，没有任何 CSV 能把它重新生成。' }}
      </p>
      <div class="flex justify-end gap-2 mt-3">
        <button
          data-testid="delete-cancel"
          class="px-3 py-1.5 bg-white text-gray-700 border border-gray-300 rounded-md hover:bg-gray-50 text-xs md:text-sm"
          @click="pendingDelete = null"
        >取消</button>
        <button
          data-testid="delete-confirm"
          class="px-3 py-1.5 bg-white text-red-600 border border-red-200 rounded-md hover:bg-red-50 text-xs md:text-sm"
          @click="confirmDelete"
        >确认删除</button>
        </div>
      </div>
    </div>

    <!-- 编辑 / 手工新增 -->
    <div
      v-if="editing"
      data-testid="edit-overlay"
      class="fixed inset-0 z-50 flex items-start md:items-center justify-center p-4 bg-black/40 overflow-y-auto"
    >
      <!-- 背景点击不关闭：改到一半误点一下就全没了，且没有任何提示。
           要退出走「取消」。 -->
      <div
        data-testid="edit-dialog"
        class="bg-white border border-gray-300 rounded-lg shadow p-4 md:p-6 max-w-md w-full my-auto max-h-full overflow-y-auto"
        @click.stop
      >
      <h3 class="text-base font-semibold text-gray-900 mb-3">
        {{ editing.id ? '编辑这一笔' : '手工新增一笔' }}
      </h3>

      <div class="space-y-2">
        <div class="flex items-center gap-2">
          <label class="w-14 text-xs md:text-sm text-gray-700">日期</label>
          <input
            v-model="editing.txnDate"
            data-testid="edit-date"
            type="date"
            class="flex-1 px-2 py-1.5 border border-gray-300 rounded-lg text-xs md:text-sm"
          >
        </div>
        <div class="flex items-center gap-2">
          <label class="w-14 text-xs md:text-sm text-gray-700">分类</label>
          <select
            v-model.number="editing.minorCategoryId"
            data-testid="edit-minor"
            class="flex-1 px-2 py-1.5 border border-gray-300 rounded-lg text-xs md:text-sm"
          >
            <option :value="null">请选择小类</option>
            <optgroup v-for="major in categories" :key="major.id" :label="major.name">
              <option
                v-for="m in major.minorCategories || []"
                :key="m.id"
                :value="m.id"
              >{{ m.name }}</option>
            </optgroup>
          </select>
        </div>
        <div class="flex items-center gap-2">
          <label class="w-14 text-xs md:text-sm text-gray-700">金额</label>
          <input
            v-model="editing.amount"
            data-testid="edit-amount"
            type="number"
            step="0.01"
            class="flex-1 px-2 py-1.5 border border-gray-300 rounded-lg text-xs md:text-sm"
          >
          <select
            v-model="editing.currency"
            data-testid="edit-currency"
            class="px-2 py-1.5 border border-gray-300 rounded-lg text-xs md:text-sm"
          >
            <option value="USD">USD</option>
            <option value="CNY">CNY</option>
          </select>
        </div>
        <!-- 导入的笔：摘要是银行原文，是分类存疑时回去核 CSV 的唯一依据，只读。
             手工笔没有原文可保护，可以自己填。 -->
        <div v-if="editingIsImported" class="flex items-start gap-2">
          <label class="w-14 text-xs md:text-sm text-gray-700 pt-1.5">摘要</label>
          <p
            data-testid="source-description"
            class="flex-1 px-2 py-1.5 text-xs md:text-sm text-gray-600 bg-gray-50 border border-gray-200 rounded-lg break-all"
          >{{ editing.description || '（无）' }}</p>
        </div>
        <div v-else class="flex items-center gap-2">
          <label class="w-14 text-xs md:text-sm text-gray-700">摘要</label>
          <input
            v-model="editing.description"
            data-testid="edit-description"
            placeholder="这笔是什么"
            class="flex-1 px-2 py-1.5 border border-gray-300 rounded-lg text-xs md:text-sm"
          >
        </div>
        <div class="flex items-center gap-2">
          <label class="w-14 text-xs md:text-sm text-gray-700">备注</label>
          <input
            v-model="editing.note"
            data-testid="edit-note"
            placeholder="可选，自己写的说明"
            class="flex-1 px-2 py-1.5 border border-gray-300 rounded-lg text-xs md:text-sm"
          >
        </div>
      </div>

      <p v-if="editing.id" class="mt-3 text-xs text-gray-600 bg-gray-50 rounded-md px-3 py-2">
        保存后这笔会打上「手工改动」标记，以后重跑导入将跳过它。
        <strong>改金额的后果</strong>：该笔会长期与银行 CSV 不符，系统不会再提醒。
      </p>

      <div class="flex justify-end gap-2 mt-4">
        <button
          data-testid="edit-cancel"
          class="px-3 py-1.5 bg-white text-gray-700 border border-gray-300 rounded-md hover:bg-gray-50 text-xs md:text-sm"
          @click="editing = null"
        >取消</button>
        <button
          data-testid="edit-save"
          class="px-3 py-1.5 bg-primary text-white rounded-md hover:bg-primary/90 text-xs md:text-sm font-medium"
          @click="saveEdit"
        >保存</button>
        </div>
      </div>
    </div>

    <!-- 强制重建弹窗 -->
    <div
      v-if="rebuild.open"
      data-testid="rebuild-overlay"
      class="fixed inset-0 z-50 flex items-start md:items-center justify-center p-4 bg-black/40 overflow-y-auto"
    >
      <div
        data-testid="rebuild-dialog"
        class="bg-red-50 border border-red-200 rounded-lg p-4 md:p-6 max-w-xl w-full my-auto max-h-full overflow-y-auto"
        @click.stop
      >
      <h3 class="text-base font-semibold text-red-600 mb-2">
        强制重建 {{ filters.period }} 的明细
      </h3>
      <p class="text-xs md:text-sm text-gray-700">
        将删除该期间<strong>全部导入笔</strong>并从 CSV 重新导入。
        无来源哈希的手工笔不在重建范围内，重建后仍在。
      </p>

      <p
        v-if="rebuild.error && !rebuild.previewLoaded"
        data-testid="rebuild-error"
        class="mt-3 text-xs md:text-sm text-red-600"
      >{{ rebuild.error }}</p>

      <div v-else-if="rebuild.manualEditCount" class="mt-3">
        <p class="text-xs md:text-sm text-gray-900">
          以下 {{ rebuild.manualEditCount }} 笔手工改动会<strong>永久丢失</strong>：
        </p>
        <ul class="mt-1 space-y-0.5 text-xs text-gray-700 list-disc list-inside">
          <li v-for="loss in rebuild.losses" :key="loss.id">
            {{ loss.txnDate }} {{ loss.description }}
            {{ formatCurrency(loss.amount, loss.currency || 'USD') }}
          </li>
        </ul>
      </div>
      <p v-else-if="rebuild.previewLoaded" class="mt-3 text-xs md:text-sm text-gray-700">
        该期间没有手工改动，重建不会丢失任何人工判断。
      </p>

      <div class="mt-3">
        <label class="block text-xs md:text-sm text-gray-700 mb-1">
          确认请重新输入期间（{{ filters.period }}）：
        </label>
        <input
          v-model="rebuild.typed"
          data-testid="rebuild-confirm-input"
          class="w-40 px-2 py-1.5 border border-gray-300 rounded-lg text-xs md:text-sm"
        >
        <p
          v-if="rebuild.error"
          data-testid="rebuild-error"
          class="mt-1 text-xs text-red-600"
        >{{ rebuild.error }}</p>
      </div>

      <div class="flex justify-end gap-2 mt-4">
        <button
          data-testid="rebuild-cancel"
          class="px-3 py-1.5 bg-white text-gray-700 border border-gray-300 rounded-md hover:bg-gray-50 text-xs md:text-sm"
          @click="rebuild.open = false"
        >取消</button>
        <button
          data-testid="rebuild-confirm"
          class="px-3 py-1.5 bg-white text-red-600 border border-red-200 rounded-md hover:bg-red-50 text-xs md:text-sm"
          @click="confirmRebuild"
        >我明白，继续</button>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup>
import { ref, reactive, computed, onMounted, watch } from 'vue'
import { expenseDetailAPI, expenseCategoryAPI } from '../../api/expense'
import { familyAPI } from '../../api/family'

// 与其他分析页一致的写法（项目里没有共享的 formatCurrency，各页各写一份）。
// 负号必须保留：退款显示成正数就变成了一笔支出。
const formatCurrency = (amount, currency = 'USD') => {
  const value = Number(amount || 0)
  const formatted = new Intl.NumberFormat('zh-CN', {
    style: 'decimal',
    minimumFractionDigits: 2,
    maximumFractionDigits: 2
  }).format(Math.abs(value))
  const symbol = currency === 'CNY' ? '¥' : '$'
  return `${value < 0 ? '-' : ''}${symbol}${formatted}`
}

const PAGE_SIZE = 50

const loading = ref(false)
const familyId = ref(null)
const details = ref([])
const categories = ref([])
const sources = ref([])
const periodStatus = ref('HAS_DETAIL')
const totalElements = ref(0)
const totalPages = ref(1)
const page = ref(0)
const pageSize = ref(PAGE_SIZE)

const currentPeriod = () => new Date().toISOString().slice(0, 7)

const filtersOpen = ref(false)

const filters = reactive({
  period: currentPeriod(),
  currency: '',
  majorCategoryId: null,
  minorCategoryId: null,
  source: '',
  minAmount: '',
  maxAmount: '',
  keyword: ''
})

const rebuild = reactive({
  open: false,
  losses: [],
  manualEditCount: 0,
  typed: '',
  error: '',
  previewLoaded: false
})

// 三态的文案差别是有意的：「从未导入」与「被删空」的笔数都是 0，
// 含义却相反 —— 前者的聚合是用户手输的值，后者应当为零。
const hasUndrillable = computed(() => undrillableTotals.value.length > 0)

const periodStatusLabel = computed(() => {
  if (periodStatus.value === 'HAS_DETAIL') {
    if (details.value.length === 0 && totalElements.value === 0) {
      return '有明细 · 当前 0 笔'
    }
    // 「可钻取」对有 CSV 的那部分成立，对手工聚合那部分不成立。
    // 一概说可钻取，用户就看不出这一页少了一块。
    return hasUndrillable.value
      ? '部分有明细 · 另有金额不可钻取'
      : '有明细 · 聚合派生 · 可钻取'
  }
  if (periodStatus.value === 'IMPORTED_EMPTY') return '有明细 · 当前 0 笔'
  return '无明细 · 聚合为手工值 · 不可钻取'
})

const periodStatusHint = computed(() => {
  if (periodStatus.value === 'NEVER_IMPORTED') {
    return '该期间在启用明细之前，聚合金额是当时手工填的，没有逐笔数据。'
  }
  if (periodStatus.value === 'IMPORTED_EMPTY') {
    return '该期间导入过但当前没有明细，聚合金额为零。'
  }
  return ''
})

const isManualRow = (row) => !row.sourceHash

// 有来源哈希 = 这一笔来自银行 CSV，摘要是原文，不可改。
// 新增时 editing 没有 sourceHash，走手工分支。
const editingIsImported = computed(() => Boolean(editing.value && editing.value.sourceHash))
const isRefund = (row) => Number(row.amount) < 0

const rowClass = (row) => {
  if (isManualRow(row)) return 'bg-blue-50/40'
  if (row.manuallyEdited) return 'bg-amber-50/40'
  return ''
}

const editedCount = computed(
  () => details.value.filter((r) => r.manuallyEdited && r.sourceHash).length
)
const manualCount = computed(() => details.value.filter(isManualRow).length)
// 整个筛选结果的合计，由服务端算。前端只有当前页 —— 按页求和会在分页时
// 给出一个偏小的数，而标题说的是整个期间，且无从看出它是偏小的。
//
// 币种分开不合并：把 ¥2000 和 $100 加成 2100 再标成 USD，是一个
// 看上去完全正常的错数字 —— 折算要用汇率，而前端这里没有汇率。
const totals = ref([])
// 大类合计条。服务端算这一条时刻意忽略 majorCategoryId —— 选中「住」之后
// 条上仍要有「食」，否则想换个大类得先清筛选。
const majorTotals = ref([])
// 该期间有聚合金额、却没有任何明细支撑的部分。人民币开支从来没有 CSV，
// 一直是手工录的月度聚合，所以它在这一页上根本不存在。
const undrillableTotals = ref([])
// 同一笔钱按大类摊开。大类条只读明细表，只有人民币的大类（2026-11 的
// 人情 ¥40,000）在条上完全不存在，而那是当月最大的一项。
const undrillableByMajor = ref([])

const majorName = (id) => {
  const major = categories.value.find((m) => m.id === id)
  return major ? major.name : `#${id}`
}

// 一个大类可能有多个币种，各算一行 —— 合成一行就得折算，
// 而前端这里没有汇率。
const majorTotalGroups = computed(() => {
  const byMajor = new Map()
  const push = (row, drillable) => {
    const list = byMajor.get(row.majorCategoryId) || []
    list.push({ ...row, drillable })
    byMajor.set(row.majorCategoryId, list)
  }
  for (const row of majorTotals.value) push(row, true)
  // 无明细的那部分也要出现，并且标出来 —— 不标的话点进去是一张空表，
  // 看着就是「这个大类没花钱」
  for (const row of undrillableByMajor.value) push(row, false)
  return [...byMajor.entries()].map(([id, amounts]) => ({
    id,
    name: majorName(id),
    amounts
  }))
})

// 选中某个大类时，提示收窄到它；没选中则说整个期间。
const noteTotals = computed(() => {
  if (!filters.majorCategoryId) return undrillableTotals.value
  const byCurrency = new Map()
  for (const row of undrillableByMajor.value) {
    if (row.majorCategoryId !== filters.majorCategoryId) continue
    byCurrency.set(row.currency,
      (byCurrency.get(row.currency) || 0) + Number(row.amount || 0))
  }
  return [...byCurrency.entries()].map(([currency, amount]) => ({ currency, amount }))
})

const selectMajor = async (id) => {
  // 再点一次取消。筛着筛着忘了自己筛过，是这类条最常见的困惑。
  filters.majorCategoryId = filters.majorCategoryId === id ? null : id
  // 不回首页的话，停在第 3 页再筛出只有 2 页的结果会显示一张空表 ——
  // 看上去就是「这个大类没有明细」。
  page.value = 0
  await load()
}

const rangeStart = computed(() => (totalElements.value === 0 ? 0 : page.value * pageSize.value + 1))
const rangeEnd = computed(() =>
  Math.min((page.value + 1) * pageSize.value, totalElements.value)
)

const categoryLabel = (minorCategoryId) => {
  const minor = categories.value
    .flatMap((major) => (major.minorCategories || []).map((m) => ({ ...m, major })))
    .find((m) => m.id === minorCategoryId)
  return minor ? `${minor.major.name} / ${minor.name}` : `#${minorCategoryId}`
}

const searchParams = () => {
  const params = { familyId: familyId.value, page: page.value, size: pageSize.value }
  if (filters.period) params.period = filters.period
  if (filters.currency) params.currency = filters.currency
  if (filters.majorCategoryId) params.majorCategoryId = filters.majorCategoryId
  if (filters.minorCategoryId) params.minorCategoryId = filters.minorCategoryId
  if (filters.source) params.source = filters.source
  if (filters.minAmount !== '') params.minAmount = filters.minAmount
  if (filters.maxAmount !== '') params.maxAmount = filters.maxAmount
  if (filters.keyword) params.keyword = filters.keyword
  return params
}

const loadError = ref('')

// 换了期间，上一个期间的损失清单就不作数了。留着它会让用户带着
// 另一个期间的笔数去确认 —— 笔数碰巧相同时服务端那道闸门也拦不住。
watch(() => filters.period, async () => {
  rebuild.open = false
  rebuild.previewLoaded = false
  rebuild.losses = []
  rebuild.manualEditCount = 0
  page.value = 0
  // 不重查的话，表格和期间状态还停在上一个期间 —— 连「强制重建」
  // 按钮的显隐都是按旧状态算的
  await load()
})

/** 条件变了就回到第一页：留在第 3 页上收窄筛选，会看到「没有明细」而笔数非零。 */
const reload = async () => {
  page.value = 0
  await load()
}

const load = async () => {
  loading.value = true
  loadError.value = ''
  try {
    const [statusRes, searchRes] = await Promise.all([
      expenseDetailAPI.getPeriodStatus(filters.period, familyId.value),
      expenseDetailAPI.search(searchParams())
    ])

    if (statusRes && statusRes.success) {
      periodStatus.value = statusRes.data.status
      undrillableTotals.value = statusRes.data.undrillableTotals || []
      undrillableByMajor.value = statusRes.data.undrillableByMajor || []
    }
    if (searchRes && searchRes.success) {
      details.value = searchRes.data.content || []
      totalElements.value = searchRes.data.totalElements || 0
      totalPages.value = searchRes.data.totalPages || 1
      // 服务端会把页大小夹到上限，回报的才是实际生效的值
      pageSize.value = searchRes.data.size || PAGE_SIZE
      // 没给就留空显示「—」。退回本页求和会在分页时给出一个偏小的数，
      // 而且无从看出它是偏小的。
      totals.value = searchRes.data.totals || []
      majorTotals.value = searchRes.data.majorTotals || []
    }
  } catch (error) {
    // 静默清空是最坏的失败方式：页面会显示「没有明细」，
    // 而真相是这次没查成 —— 和「这个月真的没花钱」长得一模一样。
    details.value = []
    totals.value = []
    majorTotals.value = []
    undrillableTotals.value = []
    undrillableByMajor.value = []
    loadError.value = '加载失败，下面显示的不是这个期间的真实情况'
  } finally {
    loading.value = false
  }
}

const goPage = async (next) => {
  if (next < 0 || next >= totalPages.value) return
  page.value = next
  await load()
}

const clearFilters = async () => {
  filters.currency = ''
  filters.majorCategoryId = null
  filters.minorCategoryId = null
  filters.source = ''
  filters.minAmount = ''
  filters.maxAmount = ''
  filters.keyword = ''
  page.value = 0
  await load()
}

const openRebuild = async () => {
  rebuild.open = true
  rebuild.typed = ''
  rebuild.error = ''
  rebuild.losses = []
  rebuild.manualEditCount = 0
  // 拿不到清单之前，「有没有手工改动」是未知而不是零。
  // 在一个不可撤销的删除确认里把未知显示成零，是这一页最危险的失败方式。
  rebuild.previewLoaded = false

  try {
    const res = await expenseDetailAPI.getRebuildPreview(filters.period, familyId.value)
    if (res && res.success) {
      rebuild.losses = res.data.losses || []
      rebuild.manualEditCount = res.data.manualEditCount || 0
      rebuild.previewLoaded = true
    } else {
      rebuild.error = '取不到将丢弃的清单，暂时无法重建'
    }
  } catch (error) {
    rebuild.error = '取不到将丢弃的清单，暂时无法重建 —— 请稍后重试'
  }
}

const confirmRebuild = async () => {
  // 闸门在这里，不在按钮的 disabled 上 —— disabled 只是装饰，拦不住
  // 程序化触发。笔数取自预览：服务端据此确认调用方看过那份清单。
  if (!rebuild.previewLoaded) {
    rebuild.error = '还没看到将丢弃的清单，不能重建'
    return
  }
  if (rebuild.typed !== filters.period) {
    rebuild.error = `请完整输入 ${filters.period} 以确认重建`
    return
  }
  rebuild.error = ''

  try {
    await expenseDetailAPI.rebuild({
      familyId: familyId.value,
      expensePeriod: filters.period,
      confirmedPeriod: rebuild.typed,
      acknowledgedManualEditCount: rebuild.manualEditCount
    })
  } catch (error) {
    // 服务端会在手工改动笔数对不上时拒绝 —— 比如另一个标签页刚改过一笔。
    // 不说话的话，弹窗就那么开着，用户不知道删没删。
    // 重拉清单，但不要用 openRebuild —— 它会把这条消息冲掉，
    // 而用户最需要知道的恰恰是「这次没有执行」
    try {
      const res = await expenseDetailAPI.getRebuildPreview(filters.period, familyId.value)
      if (res && res.success) {
        rebuild.losses = res.data.losses || []
        rebuild.manualEditCount = res.data.manualEditCount || 0
      }
    } catch (ignored) {
      rebuild.previewLoaded = false
    }
    rebuild.error = '重建未执行：服务端拒绝了这次请求，请重新核对将丢弃的清单后再试'
    return
  }

  rebuild.open = false
  await load()
}

const editing = ref(null)

const openEdit = (row) => {
  editing.value = { ...row }
}

const openCreate = () => {
  editing.value = {
    txnDate: `${filters.period}-01`,
    currency: 'CNY',
    amount: '',
    minorCategoryId: null,
    description: '',
    note: ''
  }
}

const actionError = ref('')

const saveEdit = async () => {
  actionError.value = ''
  const payload = {
    txnDate: editing.value.txnDate,
    minorCategoryId: editing.value.minorCategoryId,
    amount: editing.value.amount,
    currency: editing.value.currency,
    note: editing.value.note ?? ''
  }
  // 导入笔的摘要是只读的，原样回传等于告诉服务端「我改了摘要」——
  // 它据此打手工改动标记，这一笔以后再也不吃 CSV 的更正。
  if (!editingIsImported.value) {
    payload.description = editing.value.description
  }
  try {
    if (editing.value.id) {
      await expenseDetailAPI.update(editing.value.id, payload, familyId.value)
    } else {
      await expenseDetailAPI.create({ ...payload, expensePeriod: filters.period }, familyId.value)
    }
    editing.value = null
    await load()
  } catch (error) {
    // 静默失败最糟：用户以为存上了
    actionError.value = '保存失败，这一笔没有被改动'
  }
}

const pendingDelete = ref(null)

const removeRow = (row) => {
  // 删除不可撤销，而这一笔可能正是用户花心思改过的那一笔
  pendingDelete.value = row
}

const confirmDelete = async () => {
  const row = pendingDelete.value
  if (!row) return
  try {
    await expenseDetailAPI.remove(row.id, familyId.value)
    pendingDelete.value = null
    await load()
  } catch (error) {
    actionError.value = '删除失败，明细未被改动'
  }
}

onMounted(async () => {
  try {
    // 非管理员用 getDefault —— getAll 需要管理员角色
    const familyRes = await familyAPI.getDefault()
    if (familyRes && familyRes.success) {
      familyId.value = familyRes.data.id
    }
  } catch (error) {
    // 取不到家庭就什么都查不了。不说的话页面会显示「没有明细」，
    // 又是一个把失败画成零的地方 —— 这一页已经栽在这上面三次。
    loadError.value = '无法确定当前家庭，页面没有加载任何数据'
    loading.value = false
    return
  }

  try {
    const catRes = await expenseCategoryAPI.getAll()
    if (catRes && catRes.success) {
      categories.value = catRes.data || []
    }
  } catch (error) {
    // 分类取不到只影响名称显示，明细照常能看 —— 降级而不是中止
    categories.value = []
  }

  try {
    const srcRes = await expenseDetailAPI.getSources(familyId.value)
    if (srcRes && srcRes.success) {
      sources.value = srcRes.data || []
    }
  } catch (error) {
    // 取不到来源列表，筛选器少一个维度而已，明细照常看
    sources.value = []
  }

  await load()
})
</script>
