import { createApp } from 'vue'
import { createPinia } from 'pinia'

import App from './App.vue'
import router from './router'
import './styles/index.css'
import { useUiStore } from './stores/ui'

const app = createApp(App)
const pinia = createPinia()

app.use(pinia)

// 初始化 UI 偏好（theme/density/sidebar），尽早应用到 <html> 上。
useUiStore(pinia).init()

// 应用壳立即挂载；首屏会话恢复由路由守卫等待，避免白屏。
app.use(router)
app.mount('#app')
