import { createRouter, createWebHistory } from 'vue-router'
import ImportsView from '../views/ImportsView.vue'
import ReviewsView from '../views/ReviewsView.vue'
import DocumentsView from '../views/DocumentsView.vue'
import TasksView from '../views/TasksView.vue'
import ChatView from '../views/ChatView.vue'
import AuditView from '../views/AuditView.vue'
import EvalView from '../views/EvalView.vue'
import AgentView from '../views/AgentView.vue'
import LoginView from '../views/LoginView.vue'
import WelcomeView from '../views/WelcomeView.vue'
import DashboardView from '../views/DashboardView.vue'
import ConsoleView from '../views/ConsoleView.vue'
import FeedView from '../views/FeedView.vue'
import InboxView from '../views/InboxView.vue'
import AssistantView from '../views/AssistantView.vue'
import { authStore, initAuth } from '../stores/auth'
import { getBootstrapState } from '../api/bootstrap'

const routes = [
  {
    path: '/welcome',
    name: 'welcome',
    component: WelcomeView,
    meta: {
      title: '欢迎',
    },
  },
  {
    path: '/login',
    name: 'login',
    component: LoginView,
    meta: {
      title: '登录',
      phase: 'W10-1',
      note: '账号口令登录（后端开启鉴权时）与演示模式本地预览。',
    },
  },
  {
    path: '/',
    name: 'dashboard',
    component: DashboardView,
    meta: {
      title: '总览',
      phase: 'W10-1',
      note: '提效看板（效率 KPI）与最近审计记录。',
    },
  },
  {
    path: '/console',
    name: 'console',
    component: ConsoleView,
    meta: {
      title: '顶级控制台',
      requiresTier: 'TOP',
    },
  },
  {
    path: '/assistant-hub',
    name: 'assistant',
    component: AssistantView,
    meta: {
      title: '助手',
    },
  },
  {
    path: '/imports',
    name: 'imports',
    component: ImportsView,
    meta: {
      title: '导入与流水线',
      phase: 'W10-2 / W10-3',
      note: '文件上传、导入登记、流水线执行、SSE 进度与步骤快照已实现。',
    },
  },
  {
    path: '/reviews',
    name: 'reviews',
    component: ReviewsView,
    meta: {
      title: '人工复核',
      phase: 'W10-4',
      note: '人工复核队列、改判与采纳 Agent 建议已实现。',
    },
  },
  {
    path: '/documents',
    name: 'documents',
    component: DocumentsView,
    meta: {
      title: '文档与 ACL',
      phase: 'W10-5',
      note: '文档分享、下发、接收/拒绝/撤销、只读查看与 ACL 到期回收已实现。',
    },
  },
  {
    path: '/tasks',
    name: 'tasks',
    component: TasksView,
    meta: {
      title: '任务书',
      phase: 'W10-6',
      note: '任务书模板、创建与发布、进度更新、回执提交、汇总与周报导出已实现。',
    },
  },
  {
    path: '/chat',
    name: 'chat',
    component: ChatView,
    meta: {
      title: '会话',
      phase: 'W10-7',
      note: '会话消息、WebSocket 实时通知与 FILE 附件下载已实现。',
    },
  },
  {
    path: '/feed',
    name: 'feed',
    component: FeedView,
    meta: {
      title: '动态',
    },
  },
  {
    path: '/inbox',
    name: 'inbox',
    component: InboxView,
    meta: {
      title: '通知',
    },
  },
  {
    path: '/audit',
    name: 'audit',
    component: AuditView,
    meta: {
      title: '审计',
      phase: 'W10-8',
      note: '审计日志查询与跨范围读取登记已实现。',
    },
  },
  {
    path: '/eval',
    name: 'eval',
    component: EvalView,
    meta: {
      title: '评测',
      phase: 'W10-8',
      note: '评测跑批与指标结果查看已实现。',
    },
  },
  {
    path: '/agent',
    name: 'agent',
    component: AgentView,
    meta: {
      title: 'Agent 与 MCP',
      phase: 'W10-9',
      note: 'MCP 控制台（initialize、tools/list、tools/call）已实现。',
    },
  },
]

const router = createRouter({
  history: createWebHistory(),
  routes,
  scrollBehavior() {
    return { top: 0 }
  },
})

initAuth()

router.beforeEach(async (to) => {
  // /welcome and /login are always reachable: welcome showcases the product,
  // login handles both first-time setup and regular sign-in.
  if (to.path === '/welcome' || to.path === '/login') return true
  if (to.meta && to.meta.requiresTier === 'TOP') {
    const tier = authStore.user && authStore.user.tier
    // Only TOP accounts may enter; demo mode and unauthenticated visitors are
    // redirected back to the dashboard route (which then applies the login flow).
    if (tier !== 'TOP') return { path: '/' }
  }
  if (authStore.isAuthenticated || authStore.demoMode) return true

  // First visit on an uninitialized system goes to /welcome; otherwise to
  // /login. If the state check fails, treat the system as initialized so the
  // login page (and its demo mode) stays reachable.
  let initialized = true
  try {
    const state = await getBootstrapState()
    initialized = Boolean(state && state.initialized)
  } catch {
    initialized = true
  }
  if (!initialized) {
    return { path: '/welcome' }
  }
  return {
    path: '/login',
    query: { redirect: to.fullPath },
  }
})

router.afterEach((to) => {
  const title = to.meta && to.meta.title
  document.title = title ? `${title} · WorkNexus 控制台` : 'WorkNexus 控制台'
})

export default router
