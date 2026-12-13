import axios from 'axios'

const request = axios.create({
  baseURL: '/api',
  timeout: 30000  // 30 seconds for large trend analysis queries
})

// 请求拦截器
request.interceptors.request.use(
  config => {
    const timestamp = Date.now()

    // JWT 走 X-App-Token，不走 Authorization。
    // Authorization 留给公网入口的 Basic 密码 —— 覆盖它会让浏览器丢掉外层凭据，
    // 每个 API 调用都被挡在密码层外（401 + 重新弹框）。前端容器的 nginx 会把这个头
    // 翻译回 `Authorization: Bearer`，后端不受影响。详见 docs/public-access.md。
    const token = localStorage.getItem('token')
    if (token) {
      config.headers['X-App-Token'] = token
    }

    // Enhanced logging with full URL and params
    const method = config.method?.toUpperCase()
    const url = config.url
    const params = config.params || {}
    const hasToken = !!token

    // Construct full URL with query string for display
    const queryString = Object.keys(params).length > 0
      ? '?' + Object.entries(params).map(([k, v]) => `${k}=${v}`).join('&')
      : ''
    const fullUrl = `${url}${queryString}`


    return config
  },
  error => {
    return Promise.reject(error)
  }
)

// 响应拦截器
request.interceptors.response.use(
  response => {
    return response.data
  },
  error => {
    // Handle 401 Unauthorized - redirect to login
    if (error.response?.status === 401) {
      // Clear auth data
      localStorage.removeItem('token')
      localStorage.removeItem('user')

      // Redirect to login if not already there
      if (window.location.pathname !== '/login') {
        window.location.href = '/login'
      }
    }

    return Promise.reject(error)
  }
)

export default request
