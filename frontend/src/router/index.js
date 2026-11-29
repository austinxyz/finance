import { createRouter, createWebHistory } from 'vue-router';
import MainLayout from '../components/MainLayout.vue';
import Dashboard from '../views/Dashboard.vue';
import Login from '../views/Login.vue';

const routes = [
  {
    path: '/login',
    name: 'Login',
    component: Login,
    meta: {
      requiresAuth: false,
      title: '登录'
    }
  },
  {
    path: '/',
    component: MainLayout,
    meta: {
      requiresAuth: true
    },
    children: [
      {
        path: '',
        redirect: '/dashboard'
      },
      {
        path: 'dashboard',
        name: 'Dashboard',
        component: Dashboard,
        meta: {
          title: '财务概览',
          description: '查看您的整体财务状况'
        }
      },
      // 资产管理
      {
        path: 'assets/batch-update',
        name: 'BatchUpdate',
        component: () => import('../views/assets/BatchUpdate.vue'),
        meta: {
          title: '批量更新',
          description: '批量更新资产金额'
        }
      },
      {
        path: 'assets/history',
        name: 'AssetHistory',
        component: () => import('../views/assets/AccountHistory.vue'),
        meta: {
          title: '账户与记录',
          description: '管理账户和查看历史记录'
        }
      },
      // 负债管理
      {
        path: 'liabilities/accounts/:id',
        name: 'LiabilityAccountDetail',
        component: () => import('../views/liabilities/LiabilityDetail.vue'),
        meta: {
          title: '负债详情',
          description: '查看负债账户记录'
        }
      },
      {
        path: 'liabilities/batch-update',
        name: 'LiabilityBatchUpdate',
        component: () => import('../views/liabilities/LiabilityBatchUpdate.vue'),
        meta: {
          title: '批量更新负债',
          description: '批量更新负债余额'
        }
      },
      {
        path: 'liabilities/history',
        name: 'LiabilityHistory',
        component: () => import('../views/liabilities/LiabilityHistory.vue'),
        meta: {
          title: '账户与记录',
          description: '管理账户和查看历史记录'
        }
      },
      // 投资管理
      {
        path: 'investments/records',
        name: 'InvestmentRecords',
        component: () => import('../views/investments/InvestmentRecords.vue'),
        meta: {
          title: '分类与记录',
          description: '管理投资账户，按大类查看投资趋势和交易记录'
        }
      },
      {
        path: 'investments/batch-entry',
        name: 'InvestmentBatchEntry',
        component: () => import('../views/investments/InvestmentBatchEntry.vue'),
        meta: {
          title: '批量录入',
          description: '按月批量录入投资交易'
        }
      },
      // 投资计算工具
      {
        path: 'investments/property-calculator',
        name: 'PropertyInvestmentCalculator',
        component: () => import('../views/investments/PropertyInvestmentCalculator.vue'),
        meta: {
          title: '房产投资计算器',
          description: '分析租金回报、税务抵扣与综合财富回报率'
        }
      },
      // 收入管理
      {
        path: 'incomes/categories',
        name: 'IncomeCategories',
        component: () => import('../views/incomes/IncomeCategories.vue'),
        meta: {
          title: '分类与记录',
          description: '管理收入分类，查看历史记录和趋势'
        }
      },
      {
        path: 'incomes/batch-update',
        name: 'IncomeBatchUpdate',
        component: () => import('../views/incomes/IncomeBatchUpdate.vue'),
        meta: {
          title: '批量录入',
          description: '按月批量录入家庭收入'
        }
      },
      // 支出管理
      {
        path: 'expenses/categories',
        name: 'ExpenseCategories',
        component: () => import('../views/expenses/ExpenseCategories.vue'),
        meta: {
          title: '分类与记录',
          description: '管理支出分类，查看历史记录和趋势'
        }
      },
      {
        path: 'expenses/batch-update',
        name: 'ExpenseBatchUpdate',
        component: () => import('../views/expenses/ExpenseBatchUpdate.vue'),
        meta: {
          title: '批量录入',
          description: '按月批量录入家庭支出'
        }
      },
      {
        path: 'expenses/budget',
        name: 'ExpenseBudget',
        component: () => import('../views/expenses/ExpenseBudget.vue'),
        meta: {
          title: '年度预算',
          description: '设定家庭年度支出预算'
        }
      },
      // 数据分析
      {
        path: 'analysis/trend',
        name: 'TrendAnalysis',
        component: () => import('../views/analysis/TrendAnalysis.vue'),
        meta: {
          title: '趋势分析',
          description: '查看资产变化趋势'
        }
      },
      {
        path: 'analysis/annual-trend',
        name: 'AnnualTrend',
        component: () => import('../views/analysis/AnnualTrend.vue'),
        meta: {
          title: '年度趋势',
          description: '查看家庭财务年度变化趋势'
        }
      },
      {
        path: 'analysis/allocation',
        name: 'AssetAllocation',
        component: () => import('../views/analysis/AssetAllocation.vue'),
        meta: {
          title: '资产配置',
          description: '分析资产配置结构'
        }
      },
      {
        path: 'analysis/metrics',
        name: 'FinancialMetrics',
        component: () => import('../views/analysis/FinancialMetrics.vue'),
        meta: {
          title: '财务指标',
          description: '查看关键财务指标'
        }
      },
      {
        path: 'analysis/expense-annual',
        name: 'ExpenseAnnual',
        component: () => import('../views/analysis/ExpenseAnnual.vue'),
        meta: {
          title: '年度支出分析',
          description: '分析年度支出结构和趋势'
        }
      },
      {
        path: 'analysis/income-annual',
        name: 'IncomeAnnual',
        component: () => import('../views/analysis/IncomeAnnual.vue'),
        meta: {
          title: '年度收入分析',
          description: '分析年度收入结构和趋势'
        }
      },
      {
        path: 'analysis/cashflow',
        name: 'CashFlowAnalysis',
        component: () => import('../views/analysis/CashFlowAnalysis.vue'),
        meta: {
          title: '现金流整合视图',
          description: '收支对比分析、储蓄率趋势、现金流量表'
        }
      },
      {
        path: 'analysis/expense-annual-actual',
        name: 'ExpenseAnnualActual',
        component: () => import('../views/analysis/ExpenseAnnualActual.vue'),
        meta: {
          title: '年度支出（实际）',
          description: '经资产负债调整后的实际年度支出'
        }
      },
      {
        path: 'analysis/expense-budget',
        name: 'ExpenseBudgetAnalysis',
        component: () => import('../views/analysis/ExpenseBudgetAnalysis.vue'),
        meta: {
          title: '预算执行分析',
          description: '对比预算与实际支出'
        }
      },
      {
        path: 'analysis/expense-annual-trend',
        name: 'ExpenseAnnualTrend',
        component: () => import('../views/analysis/ExpenseAnnualTrend.vue'),
        meta: {
          title: '支出年度趋势',
          description: '查看支出年度变化趋势及同比增长率'
        }
      },
      {
        path: 'analysis/expense-detail',
        name: 'ExpenseDetail',
        component: () => import('../views/analysis/ExpenseDetail.vue'),
        meta: {
          title: '支出明细',
          description: '逐笔查看、修改与手工补录支出明细'
        }
      },
      {
        path: 'analysis/expense-monthly-trend',
        name: 'ExpenseMonthlyTrend',
        component: () => import('../views/analysis/ExpenseMonthlyTrend.vue'),
        meta: {
          title: '月度支出趋势',
          description: '月总支出、日常、不定期大项与任选分类的逐月对比'
        }
      },
      {
        path: 'analysis/investment-annual',
        name: 'InvestmentAnalysis',
        component: () => import('../views/analysis/InvestmentAnalysis.vue'),
        meta: {
          title: '年度投资分析',
          description: '分析年度投资结构和净投入情况'
        }
      },
      {
        path: 'analysis/risk',
        name: 'RiskAssessment',
        component: () => import('../views/analysis/RiskAssessment.vue'),
        meta: {
          title: '风险评估',
          description: '评估财务风险状况'
        }
      },
      {
        path: 'analysis/optimization',
        name: 'OptimizationRecommendations',
        component: () => import('../views/analysis/OptimizationRecommendations.vue'),
        meta: {
          title: '优化建议',
          description: '获取个性化财务优化建议'
        }
      },
      {
        path: 'analysis/runway',
        name: 'RunwayAnalysis',
        component: () => import('../views/analysis/RunwayAnalysis.vue'),
        meta: {
          title: '资金跑道',
          description: '测算流动资产能维持多久的生活'
        }
      },
      {
        path: 'analysis/runway-reports',
        name: 'RunwayReportList',
        component: () => import('../views/analysis/RunwayReportList.vue'),
        meta: {
          title: '历史跑道报告',
          description: '查看和管理已保存的资金跑道分析报告'
        }
      },
      {
        path: 'analysis/runway-reports/:id',
        name: 'RunwayReportView',
        component: () => import('../views/analysis/RunwayReportView.vue'),
        meta: {
          title: '跑道报告详情',
          description: '查看历史跑道报告'
        }
      },
      {
        path: 'analysis/runway-trend',
        name: 'RunwayTrend',
        component: () => import('../views/analysis/RunwayTrend.vue'),
        meta: {
          title: '资金跑道趋势',
          description: '把已保存的跑道报告汇总成趋势线'
        }
      },
      // 设置 - 普通用户
      {
        path: 'settings/my-family',
        name: 'MyFamily',
        component: () => import('../views/settings/MyFamily.vue'),
        meta: {
          title: '我的家庭',
          description: '查看您的家庭信息'
        }
      },
      {
        path: 'settings/profile',
        name: 'ProfileSettings',
        component: () => import('../views/settings/ProfileSettings.vue'),
        meta: {
          title: '个人设置',
          description: '管理您的个人信息和账户设置'
        }
      },
      // 设置 - 管理员专用
      {
        path: 'settings/family',
        name: 'FamilyManagement',
        component: () => import('../views/settings/FamilyManagement.vue'),
        meta: {
          title: '家庭配置',
          description: '管理家庭财务信息和家庭成员'
        }
      },
      {
        path: 'settings/users',
        name: 'UserManagement',
        component: () => import('../views/settings/UserManagement.vue'),
        meta: {
          title: '用户管理',
          description: '管理系统用户'
        }
      },
      {
        path: 'settings/backup',
        name: 'BackupManagement',
        component: () => import('../views/admin/BackupManagement.vue'),
        meta: {
          title: '备份管理',
          description: '管理数据库备份和恢复'
        }
      },
      {
        path: 'settings/system',
        name: 'SystemSettings',
        component: () => import('../views/admin/SystemSettings.vue'),
        meta: {
          title: '系统设置',
          description: '管理员系统配置'
        }
      },
      // 工具
      {
        path: 'tools/exchange-rates',
        name: 'ExchangeRateManagement',
        component: () => import('../views/tools/ExchangeRateManagement.vue'),
        meta: {
          title: '汇率管理',
          description: '管理基于日期的汇率'
        }
      }
    ]
  }
];

const router = createRouter({
  history: createWebHistory(),
  routes
});

// Navigation guard for authentication
router.beforeEach((to, from, next) => {
  const token = localStorage.getItem('token')
  const isAuthenticated = !!token

  // Check if route requires authentication (default to true if not specified)
  const requiresAuth = to.matched.some(record =>
    record.meta.requiresAuth !== false
  )

  if (requiresAuth && !isAuthenticated) {
    // Redirect to login if route requires auth but user is not authenticated
    next('/login')
  } else if (to.path === '/login' && isAuthenticated) {
    // Redirect to dashboard if user is already authenticated and tries to access login
    next('/dashboard')
  } else {
    // Allow navigation
    next()
  }
})

export default router;
