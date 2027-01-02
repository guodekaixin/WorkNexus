<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { RouterLink, useRoute, useRouter } from 'vue-router'
import { authStore, logoutAction } from '../stores/auth'
import { getUnreadCount } from '../api/notifications'
import OnboardingGuide from './OnboardingGuide.vue'

const route = useRoute()
const router = useRouter()

const displayName = computed(() => {
  if (authStore.demoMode) return '演示模式'
  return (authStore.user && authStore.user.username) || '未登录'
})

const tierLabel = computed(() => {
  if (authStore.demoMode) return '演示'
  const tier = authStore.user && authStore.user.tier
  const labels = { TOP: '顶级', UPPER: '上级', LOWER: '下级' }
  return labels[tier] || ''
})

async function handleLogout() {
  logoutAction()
  // Let the auth-state watcher's session-expiry redirect settle first so the
  // explicit logout navigation lands on /login without a redirect query.
  await nextTick()
  await router.replace('/login')
}

const navGroups = [
  {
    label: '工作台',
    items: [
      { to: '/', label: '总览' },
      { to: '/assistant-hub', label: '助手' },
      { to: '/pipeline', label: '流水线' },
    ],
  },
  {
    label: '协同',
    items: [
      { to: '/feed', label: '动态' },
      { to: '/inbox', label: '通知' },
      { to: '/chat', label: '会话' },
      { to: '/tasks', label: '任务书' },
    ],
  },
  {
    label: '我的',
    items: [
      { to: '/library', label: '我的资料' },
      { to: '/my-tasks', label: '我的任务' },
      { to: '/me', label: '个人中心' },
    ],
  },
]

const visibleNavGroups = computed(() => {
  if (!(authStore.user && authStore.user.tier === 'TOP')) return navGroups
  return [
    ...navGroups,
    {
      label: '顶级管理',
      items: [{ to: '/console', label: '顶级控制台' }],
    },
  ]
})

const pageTitle = computed(() => (route.meta && route.meta.title) || '总览')

const UNREAD_CHANGED_EVENT = 'worknexus:unread-changed'
const unreadCount = ref(0)
let unreadRequestId = 0

function normalizeUnreadCount(value) {
  const num = Number(value)
  return Number.isFinite(num) && num > 0 ? Math.floor(num) : 0
}

async function refreshUnreadCount() {
  const requestId = ++unreadRequestId
  try {
    const data = await getUnreadCount()
    if (requestId !== unreadRequestId) return
    unreadCount.value = normalizeUnreadCount(data && data.unreadCount)
  } catch {
    if (requestId === unreadRequestId) unreadCount.value = 0
  }
}

function handleUnreadChanged(event) {
  unreadRequestId += 1
  const value = event && event.detail ? event.detail.unreadCount : 0
  unreadCount.value = normalizeUnreadCount(value)
}

const drawerOpen = ref(false)

function isActive(path) {
  return route.path === path
}

function toggleDrawer() {
  drawerOpen.value = !drawerOpen.value
}

function closeDrawer() {
  drawerOpen.value = false
}

watch(
  () => route.fullPath,
  () => {
    closeDrawer()
    refreshUnreadCount()
  },
)

const HEALTH_INTERVAL_MS = 30000
const HEALTH_TIMEOUT_MS = 5000

const health = ref('checking')
const healthLabels = {
  checking: '检测中',
  online: '后端在线',
  degraded: '后端异常',
  offline: '后端离线',
}
const healthLabel = computed(() => healthLabels[health.value] || healthLabels.offline)

let healthTimer = null
let healthAbort = null
let unmounted = false

async function checkHealth() {
  if (unmounted) return
  if (healthAbort) healthAbort.abort()
  const controller = new AbortController()
  healthAbort = controller
  const timeout = setTimeout(() => controller.abort(), HEALTH_TIMEOUT_MS)
  try {
    const response = await fetch('/actuator/health', {
      headers: { Accept: 'application/json' },
      signal: controller.signal,
    })
    if (controller !== healthAbort) return
    if (!response.ok) {
      health.value = 'offline'
      return
    }
    const data = await response.json().catch(() => null)
    if (controller !== healthAbort || unmounted) return
    health.value = data && data.status === 'UP' ? 'online' : 'degraded'
  } catch {
    if (controller === healthAbort && !unmounted) {
      health.value = 'offline'
    }
  } finally {
    clearTimeout(timeout)
  }
}

function handleKeydown(event) {
  if (event.key === 'Escape') closeDrawer()
}

onMounted(() => {
  refreshUnreadCount()
  checkHealth()
  healthTimer = setInterval(checkHealth, HEALTH_INTERVAL_MS)
  window.addEventListener('keydown', handleKeydown)
  window.addEventListener(UNREAD_CHANGED_EVENT, handleUnreadChanged)
})

onBeforeUnmount(() => {
  unmounted = true
  clearInterval(healthTimer)
  if (healthAbort) healthAbort.abort()
  window.removeEventListener('keydown', handleKeydown)
  window.removeEventListener(UNREAD_CHANGED_EVENT, handleUnreadChanged)
})
</script>

<template>
  <div class="app-shell">
    <a class="skip-link" href="#main-content">跳到主要内容</a>

    <button
      v-if="drawerOpen"
      type="button"
      class="drawer-backdrop"
      aria-label="关闭导航菜单"
      @click="closeDrawer"
    ></button>

    <aside id="app-sidebar" class="sidebar" :class="{ 'is-open': drawerOpen }" aria-label="侧边导航">
      <div class="brand">
        <span class="brand-mark" aria-hidden="true">W</span>
        <div class="brand-text">
          <span class="brand-name">WorkNexus</span>
          <span class="brand-subtitle">企业协同平台</span>
        </div>
      </div>

      <nav class="sidebar-nav" aria-label="主导航">
        <div v-for="group in visibleNavGroups" :key="group.label" class="nav-group">
          <p class="nav-group-label">{{ group.label }}</p>
          <ul class="nav-list">
            <li v-for="item in group.items" :key="item.to">
              <RouterLink
                :to="item.to"
                class="nav-link"
                :class="{ 'is-active': isActive(item.to) }"
                :aria-current="isActive(item.to) ? 'page' : null"
                @click="closeDrawer"
              >
                <span class="nav-link-label">{{ item.label }}</span>
                <span
                  v-if="item.to === '/inbox' && unreadCount > 0"
                  class="nav-badge"
                  :aria-label="`${unreadCount} 条未读通知`"
                >
                  {{ unreadCount }}
                </span>
              </RouterLink>
            </li>
          </ul>
        </div>
      </nav>

      <p class="sidebar-footer">WorkNexus 企业协同平台</p>
    </aside>

    <div class="shell-body">
      <header class="topbar">
        <button
          type="button"
          class="menu-toggle"
          :aria-expanded="drawerOpen"
          aria-controls="app-sidebar"
          aria-label="切换导航菜单"
          @click="toggleDrawer"
        >
          <span class="menu-toggle-bar" aria-hidden="true"></span>
          <span class="menu-toggle-bar" aria-hidden="true"></span>
          <span class="menu-toggle-bar" aria-hidden="true"></span>
        </button>

        <span class="topbar-title">{{ pageTitle }}</span>

        <div class="health" :class="`health--${health}`" role="status" aria-live="polite">
          <span class="health-dot" aria-hidden="true"></span>
          <span class="health-label">{{ healthLabel }}</span>
        </div>

        <div class="user-area">
          <span v-if="tierLabel" class="user-tier">{{ tierLabel }}</span>
          <span class="user-name" :title="displayName">{{ displayName }}</span>
          <button
            type="button"
            class="logout-button"
            aria-label="退出登录"
            @click="handleLogout"
          >
            退出
          </button>
        </div>
      </header>

      <main id="main-content" class="main-content" tabindex="-1">
        <slot />
      </main>
    </div>

    <OnboardingGuide v-if="authStore.isAuthenticated && !authStore.demoMode" />
  </div>
</template>

<style scoped>
.app-shell {
  min-height: 100vh;
  background: var(--color-background);
}

.skip-link {
  position: fixed;
  top: -100px;
  left: 16px;
  z-index: 100;
  padding: 8px 16px;
  border-radius: var(--radius-md);
  background: var(--color-primary);
  color: #ffffff;
  transition: top var(--transition-base);
}

.skip-link:focus {
  top: 12px;
}

.drawer-backdrop {
  display: none;
}

.sidebar {
  position: fixed;
  top: 0;
  bottom: 0;
  left: 0;
  z-index: 60;
  display: flex;
  flex-direction: column;
  width: var(--sidebar-width);
  overflow-y: auto;
  background: var(--sidebar-bg);
  color: var(--sidebar-text);
  transition: transform var(--transition-base);
}

.sidebar :focus-visible {
  outline-color: var(--focus-ring-color-on-dark);
}

.brand {
  position: relative;
  isolation: isolate;
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 20px 20px 16px;
  overflow: hidden;
}

.brand::before {
  content: '';
  position: absolute;
  inset: 0;
  z-index: -1;
  background: var(--gradient-hero);
  opacity: 0.24;
}

.brand-mark {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 36px;
  height: 36px;
  border-radius: var(--radius-md);
  background: var(--gradient-hero);
  box-shadow: var(--shadow-md);
  color: var(--color-text-inverse);
  font-size: 18px;
  font-weight: 700;
}

.brand-text {
  display: flex;
  flex-direction: column;
  line-height: 1.25;
}

.brand-name {
  color: #ffffff;
  font-size: 17px;
  font-weight: 700;
  letter-spacing: 0.01em;
}

.brand-subtitle {
  color: var(--sidebar-text-muted);
  font-size: 12px;
}

.sidebar-nav {
  flex: 1;
  display: flex;
  flex-direction: column;
  gap: 20px;
  padding: 8px 12px 16px;
}

.nav-group-label {
  margin: 0 8px 6px;
  color: var(--sidebar-text-muted);
  font-size: 11px;
  font-weight: 700;
  letter-spacing: 0.08em;
}

.nav-list {
  display: flex;
  flex-direction: column;
  gap: 2px;
  margin: 0;
  padding: 0;
  list-style: none;
}

.nav-link {
  position: relative;
  display: flex;
  align-items: center;
  padding: 9px 12px 9px 16px;
  border-radius: var(--radius-md);
  color: var(--sidebar-text);
  font-size: 14px;
  transition:
    background-color var(--transition-base),
    color var(--transition-base),
    box-shadow var(--transition-base);
}

.nav-link:hover {
  background: var(--sidebar-bg-hover);
  color: #ffffff;
}

.nav-link:active {
  background: #273449;
}

.nav-link:focus-visible {
  background: var(--sidebar-bg-hover);
  color: #ffffff;
}

.nav-link.is-active {
  background: var(--sidebar-bg-active);
  color: #ffffff;
  font-weight: 600;
}

.nav-link.is-active::before {
  content: '';
  position: absolute;
  top: 6px;
  bottom: 6px;
  left: 0;
  width: 3px;
  border-radius: 0 2px 2px 0;
  background: var(--gradient-hero);
}

.nav-link-label {
  min-width: 0;
  overflow-wrap: anywhere;
}

.nav-badge {
  flex-shrink: 0;
  display: inline-flex;
  margin-left: 8px;
  align-items: center;
  justify-content: center;
  min-width: 18px;
  height: 18px;
  padding: 0 5px;
  border-radius: var(--radius-sm);
  background: var(--color-primary);
  color: var(--color-text-inverse);
  font-size: 11px;
  font-weight: 700;
  line-height: 1;
}

.sidebar-footer {
  padding: 16px 20px;
  border-top: 1px solid rgba(148, 163, 184, 0.16);
  color: var(--sidebar-text-muted);
  font-size: 12px;
}

.shell-body {
  display: flex;
  flex-direction: column;
  min-height: 100vh;
  margin-left: var(--sidebar-width);
}

.topbar {
  position: sticky;
  top: 0;
  z-index: 40;
  display: flex;
  align-items: center;
  gap: 12px;
  height: var(--topbar-height);
  padding: 0 24px;
  background: rgba(255, 255, 255, 0.82);
  backdrop-filter: blur(8px);
  -webkit-backdrop-filter: blur(8px);
  border-bottom: 1px solid var(--color-border);
}

.menu-toggle {
  display: none;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 4px;
  width: 40px;
  height: 40px;
  padding: 0;
  border: 1px solid var(--color-border);
  border-radius: var(--radius-md);
  background: var(--color-card);
  transition:
    background-color var(--transition-base),
    border-color var(--transition-base);
}

.menu-toggle:hover {
  background: #f1f5f9;
  border-color: var(--color-border-strong);
}

.menu-toggle:active {
  background: #e2e8f0;
}

.menu-toggle:focus-visible {
  border-color: var(--color-primary);
}

.menu-toggle-bar {
  display: block;
  width: 18px;
  height: 2px;
  border-radius: 2px;
  background: var(--color-text);
}

.topbar-title {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  color: var(--color-text);
  font-size: 18px;
  font-weight: 600;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.health {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  padding: 6px 12px;
  border: 1px solid var(--color-border);
  border-radius: 999px;
  background: var(--color-background);
  color: var(--color-text-secondary);
  font-size: 13px;
  white-space: nowrap;
}

.health-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: var(--color-text-muted);
}

.health--online .health-dot {
  background: var(--color-success);
}

.health--degraded .health-dot {
  background: var(--color-warning);
}

.health--offline .health-dot {
  background: var(--color-danger);
}

.user-area {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
  padding-left: 12px;
  border-left: 1px solid var(--color-border);
}

.user-tier {
  display: inline-flex;
  align-items: center;
  padding: 2px 8px;
  border-radius: 999px;
  background: var(--color-accent-soft);
  color: var(--color-primary);
  font-size: 12px;
  font-weight: 600;
  white-space: nowrap;
}

.user-name {
  max-width: 160px;
  overflow: hidden;
  color: var(--color-text);
  font-size: 13px;
  font-weight: 600;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.logout-button {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-height: 32px;
  padding: 0 12px;
  border: 1px solid var(--color-border);
  border-radius: var(--radius-md);
  background: var(--color-card);
  color: var(--color-text-secondary);
  font-size: 13px;
  white-space: nowrap;
  transition:
    background-color var(--transition-base),
    border-color var(--transition-base),
    color var(--transition-base);
}

.logout-button:hover {
  background: var(--color-danger-soft);
  border-color: var(--color-danger);
  color: var(--color-danger);
}

.logout-button:active {
  background: var(--color-danger-soft);
}

.logout-button:focus-visible {
  outline: var(--focus-ring-width) solid var(--focus-ring-color);
  outline-offset: var(--focus-ring-offset);
}

.main-content {
  flex: 1;
  width: 100%;
  max-width: 1440px;
  margin: 0 auto;
  padding: 24px;
}

.main-content:focus {
  outline: none;
}

@media (max-width: 767px) {
  .sidebar {
    transform: translateX(-100%);
  }

  .sidebar.is-open {
    transform: translateX(0);
  }

  .shell-body {
    margin-left: 0;
  }

  .menu-toggle {
    display: inline-flex;
  }

  .topbar {
    padding: 0 16px;
  }

  .main-content {
    padding: 16px;
  }

  .user-name {
    max-width: 88px;
  }

  .drawer-backdrop {
    position: fixed;
    inset: 0;
    z-index: 50;
    display: block;
    padding: 0;
    border: 0;
    background: rgba(15, 23, 42, 0.45);
    cursor: pointer;
  }
}

@media (max-width: 479px) {
  .topbar {
    gap: 8px;
    padding: 0 12px;
  }

  .menu-toggle {
    width: 36px;
    height: 36px;
  }

  .health {
    gap: 6px;
    padding: 4px 8px;
  }

  .user-area {
    gap: 6px;
    padding-left: 8px;
  }
}
</style>
