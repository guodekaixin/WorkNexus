<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { getBootstrapState } from '../api/bootstrap'

const router = useRouter()
const initialized = ref(null)
const stateLoaded = ref(false)

const features = [
  {
    icon: 'community',
    title: '动态社区',
    lines: ['像内部社交论坛一样发布动态与讨论。', '让跨部门经验与灵感自然流动。'],
  },
  {
    icon: 'agent',
    title: '智能体助手',
    lines: ['懂业务的 AI 伙伴随时待命。', '回答问题、起草内容、串联工作流程。'],
  },
  {
    icon: 'documents',
    title: '文档与资料',
    lines: ['统一沉淀企业文档与知识资料。', '分级授权、精准下发、安全共享。'],
  },
  {
    icon: 'tasks',
    title: '任务协同',
    lines: ['从任务书创建到进度回执全程跟踪。', '责任清晰，协作进度一目了然。'],
  },
  {
    icon: 'notify',
    title: '消息通知',
    lines: ['重要动态与任务提醒实时触达。', '不错过每一次协作与反馈。'],
  },
  {
    icon: 'console',
    title: '顶级控制台',
    lines: ['全局审计、评测与系统治理能力。', '仅顶级账户可见，掌控整体运行。'],
    badge: '仅顶级账户可见',
  },
]

const primaryCta = computed(() =>
  initialized.value
    ? { label: '进入登录', to: '/login' }
    : { label: '创建顶级账户，开启系统', to: '/login?setup=1' },
)

function goTo(path) {
  router.push(path)
}

function scrollToFeatures() {
  const target = document.getElementById('features')
  if (target && typeof target.scrollIntoView === 'function') {
    target.scrollIntoView({ behavior: 'smooth', block: 'start' })
  }
}

onMounted(async () => {
  try {
    const state = await getBootstrapState()
    initialized.value = Boolean(state && state.initialized)
  } catch {
    // Fall back to the initialized view so the regular login entry stays usable.
    initialized.value = true
  } finally {
    stateLoaded.value = true
  }
})
</script>

<template>
  <div class="welcome-page">
    <div class="welcome-aura" aria-hidden="true"></div>

    <header class="welcome-topbar">
      <a class="brand" href="#top" @click.prevent="scrollToFeatures">
        <span class="brand-mark" aria-hidden="true">W</span>
        <span class="brand-text">
          <span class="brand-name">WorkNexus</span>
          <span class="brand-tag">企业智能协同平台</span>
        </span>
      </a>
      <nav class="topbar-actions" aria-label="快捷入口">
        <button class="btn btn-ghost topbar-link" type="button" @click="scrollToFeatures">了解系统</button>
        <button class="btn topbar-cta" type="button" @click="goTo('/login')">进入登录</button>
      </nav>
    </header>

    <main id="top" class="welcome-main">
      <section class="hero" aria-labelledby="welcome-title">
        <p class="hero-eyebrow">
          <span class="eyebrow-dot" aria-hidden="true"></span>
          企业内部社交论坛 · 智能体助手 · 文档与任务协同
        </p>
        <h1 id="welcome-title" class="hero-title">
          让每一位员工都有一个<br class="hero-break" />懂业务的智能伙伴
        </h1>
        <p class="hero-subtitle">
          连接动态社区、智能体助手、文档与资料、任务协同与消息通知，
          让企业内部的沟通、知识与协作在同一个工作台里高效流动。
        </p>
        <div class="hero-actions">
          <button class="btn btn-primary hero-primary" type="button" :disabled="!stateLoaded" @click="goTo(primaryCta.to)">
            {{ primaryCta.label }}
          </button>
          <button class="btn hero-secondary" type="button" @click="scrollToFeatures">
            查看功能介绍
          </button>
        </div>
      </section>

      <section id="features" class="features" aria-labelledby="features-title">
        <div class="section-heading">
          <h2 id="features-title" class="section-title">一个工作台，完整覆盖协作全链路</h2>
          <p class="section-subtitle">从知识沉淀到任务闭环，从日常交流到系统治理，处处有智能体相伴。</p>
        </div>

        <ul class="feature-grid">
          <li v-for="item in features" :key="item.title" class="ui-card feature-card">
            <span class="feature-icon" aria-hidden="true">
              <svg v-if="item.icon === 'community'" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
                <path d="M17 21v-2a4 4 0 0 0-4-4H6a4 4 0 0 0-4 4v2" />
                <circle cx="9.5" cy="7" r="4" />
                <path d="M22 21v-2a4 4 0 0 0-3-3.87" />
                <path d="M16 3.13a4 4 0 0 1 0 7.75" />
              </svg>
              <svg v-else-if="item.icon === 'agent'" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
                <path d="M12 3l1.9 5.1L19 10l-5.1 1.9L12 17l-1.9-5.1L5 10l5.1-1.9L12 3z" />
                <path d="M19 16l.8 2.2L22 19l-2.2.8L19 22l-.8-2.2L16 19l2.2-.8L19 16z" />
              </svg>
              <svg v-else-if="item.icon === 'documents'" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
                <path d="M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8z" />
                <path d="M14 2v6h6" />
                <path d="M8 13h8M8 17h5" />
              </svg>
              <svg v-else-if="item.icon === 'tasks'" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
                <rect x="3" y="4" width="18" height="17" rx="2" />
                <path d="M8 2v4M16 2v4M7.5 12.5l2 2 4-4" />
                <path d="M15 15h2.5" />
              </svg>
              <svg v-else-if="item.icon === 'notify'" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
                <path d="M18 8a6 6 0 1 0-12 0c0 7-3 8-3 8h18s-3-1-3-8" />
                <path d="M13.7 21a2 2 0 0 1-3.4 0" />
              </svg>
              <svg v-else viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
                <path d="M12 2l8 4v6c0 5-3.4 8.4-8 10-4.6-1.6-8-5-8-10V6l8-4z" />
                <path d="M9 12l2 2 4-4" />
              </svg>
            </span>
            <div class="feature-body">
              <div class="feature-title-row">
                <h3 class="feature-title">{{ item.title }}</h3>
                <span v-if="item.badge" class="feature-badge">{{ item.badge }}</span>
              </div>
              <p v-for="line in item.lines" :key="line" class="feature-line">{{ line }}</p>
            </div>
          </li>
        </ul>
      </section>

      <section class="ui-card cta-panel" aria-labelledby="cta-title">
        <div class="cta-copy">
          <h2 id="cta-title" class="cta-title">
            {{ initialized ? '欢迎回来' : '准备好开启你的 WorkNexus 了吗？' }}
          </h2>
          <p class="cta-subtitle">
            {{
              initialized
                ? '使用您的账号口令登录，继续高效协作。'
                : '首次使用请先创建唯一顶级账户，随后即可登录并管理整个系统。'
            }}
          </p>
        </div>
        <div class="cta-actions">
          <button class="btn btn-primary cta-primary" type="button" :disabled="!stateLoaded" @click="goTo(primaryCta.to)">
            {{ primaryCta.label }}
          </button>
          <button v-if="initialized === false" class="btn cta-secondary" type="button" @click="goTo('/login')">
            已有账户？进入登录
          </button>
        </div>
      </section>
    </main>

    <footer class="welcome-footer">
      <span>WorkNexus · 企业智能文档协同与自动化工作台</span>
    </footer>
  </div>
</template>

<style scoped>
.welcome-page {
  position: relative;
  min-height: 100vh;
  overflow-x: hidden;
  background:
    radial-gradient(circle at 12% 8%, rgba(59, 130, 246, 0.16), transparent 42%),
    radial-gradient(circle at 88% 4%, rgba(30, 64, 175, 0.14), transparent 38%),
    radial-gradient(circle at 50% 100%, rgba(59, 130, 246, 0.1), transparent 45%),
    linear-gradient(180deg, #f8fafc 0%, #eef4ff 100%);
  color: var(--color-text);
}

.welcome-aura {
  position: absolute;
  top: -220px;
  left: 50%;
  width: 880px;
  height: 520px;
  transform: translateX(-50%);
  border-radius: 50%;
  background: radial-gradient(closest-side, rgba(59, 130, 246, 0.22), transparent);
  filter: blur(24px);
  pointer-events: none;
  animation: aura-float 9s ease-in-out infinite;
}

@keyframes fade-up {
  from {
    opacity: 0;
    translate: 0 18px;
  }

  to {
    opacity: 1;
    translate: 0 0;
  }
}

@keyframes aura-float {
  0%,
  100% {
    transform: translateX(-50%) translateY(0);
  }

  50% {
    transform: translateX(-50%) translateY(-14px);
  }
}

.hero-eyebrow,
.hero-title,
.hero-subtitle,
.hero-actions {
  animation: fade-up 0.6s ease both;
}

.hero-eyebrow {
  animation-delay: 0ms;
}

.hero-title {
  animation-delay: 80ms;
}

.hero-subtitle {
  animation-delay: 160ms;
}

.hero-actions {
  animation-delay: 240ms;
}

.cta-panel {
  animation: fade-up 0.6s ease both;
}

.welcome-topbar {
  position: relative;
  z-index: 2;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  max-width: 1120px;
  margin: 0 auto;
  padding: 20px 24px;
}

.brand {
  display: inline-flex;
  align-items: center;
  gap: 12px;
  color: var(--color-text);
}

.brand-mark {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 40px;
  height: 40px;
  border-radius: var(--radius-md);
  background: linear-gradient(135deg, var(--color-primary), var(--color-accent));
  color: #ffffff;
  font-size: 20px;
  font-weight: 700;
  box-shadow: 0 6px 18px rgba(30, 64, 175, 0.28);
}

.brand-text {
  display: flex;
  flex-direction: column;
  line-height: 1.25;
}

.brand-name {
  font-size: 16px;
  font-weight: 700;
  letter-spacing: 0.01em;
}

.brand-tag {
  color: var(--color-text-muted);
  font-size: 12px;
}

.topbar-actions {
  display: flex;
  align-items: center;
  gap: 10px;
}

.topbar-link,
.topbar-cta,
.hero-primary,
.hero-secondary,
.cta-primary,
.cta-secondary {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-height: 38px;
  padding: 0 18px;
  border-radius: var(--radius-md);
  font-size: 14px;
  font-weight: 600;
  transition:
    background-color var(--transition-base),
    border-color var(--transition-base),
    color var(--transition-base),
    transform var(--transition-base),
    box-shadow var(--transition-base);
}

.topbar-link {
  border: 1px solid transparent;
  background: transparent;
  color: var(--color-text-secondary);
}

.topbar-link:hover {
  background: rgba(255, 255, 255, 0.7);
  color: var(--color-primary);
}

.topbar-cta {
  border: 1px solid var(--color-border-strong);
  background: rgba(255, 255, 255, 0.72);
  color: var(--color-primary);
  backdrop-filter: blur(8px);
}

.topbar-cta:hover {
  background: var(--color-card);
  border-color: var(--color-accent);
  box-shadow: 0 6px 16px rgba(30, 64, 175, 0.12);
}

.welcome-main {
  position: relative;
  z-index: 1;
  max-width: 1120px;
  margin: 0 auto;
  padding: 24px 24px 48px;
}

.hero {
  display: flex;
  flex-direction: column;
  align-items: center;
  padding: 56px 0 64px;
  text-align: center;
}

.hero-eyebrow {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 22px;
  padding: 6px 14px;
  border: 1px solid rgba(59, 130, 246, 0.28);
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.68);
  color: var(--color-primary);
  font-size: 12px;
  font-weight: 600;
  letter-spacing: 0.01em;
  backdrop-filter: blur(8px);
}

.eyebrow-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: var(--color-accent);
  box-shadow: 0 0 0 4px rgba(59, 130, 246, 0.16);
}

.hero-title {
  max-width: 860px;
  color: var(--color-text);
  font-size: clamp(32px, 5vw, 56px);
  font-weight: 800;
  line-height: 1.18;
  letter-spacing: -0.02em;
}

.hero-subtitle {
  max-width: 680px;
  margin-top: 20px;
  color: var(--color-text-secondary);
  font-size: clamp(15px, 1.6vw, 18px);
  line-height: 1.75;
}

.hero-actions {
  display: flex;
  flex-wrap: wrap;
  justify-content: center;
  gap: 12px;
  margin-top: 32px;
}

.hero-primary,
.cta-primary {
  border: 1px solid var(--color-primary);
  background: linear-gradient(135deg, var(--color-primary), var(--color-accent));
  color: #ffffff;
  box-shadow: 0 10px 24px rgba(30, 64, 175, 0.26);
}

.hero-primary:hover:not(:disabled),
.cta-primary:hover:not(:disabled) {
  transform: translateY(-2px);
  box-shadow: 0 14px 30px rgba(30, 64, 175, 0.32);
}

.hero-secondary,
.cta-secondary {
  border: 1px solid var(--color-border-strong);
  background: rgba(255, 255, 255, 0.75);
  color: var(--color-text);
  backdrop-filter: blur(8px);
}

.hero-secondary:hover,
.cta-secondary:hover {
  transform: translateY(-2px);
  border-color: var(--color-accent);
  background: var(--color-card);
}

.hero-primary:disabled,
.cta-primary:disabled {
  opacity: 0.6;
  cursor: wait;
}

.section-heading {
  margin-bottom: 28px;
  text-align: center;
}

.section-title {
  color: var(--color-text);
  font-size: clamp(22px, 2.6vw, 30px);
  font-weight: 700;
  letter-spacing: -0.01em;
}

.section-subtitle {
  margin-top: 10px;
  color: var(--color-text-secondary);
  font-size: 15px;
}

.feature-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 20px;
  margin: 0;
  padding: 0;
  list-style: none;
}

.feature-card {
  display: flex;
  align-items: flex-start;
  gap: 16px;
  padding: 24px;
  border: 1px solid rgba(255, 255, 255, 0.85);
  border-radius: var(--radius-lg);
  background: rgba(255, 255, 255, 0.68);
  box-shadow:
    0 1px 2px rgba(15, 23, 42, 0.05),
    0 14px 36px rgba(15, 23, 42, 0.06);
  backdrop-filter: blur(14px);
  transition:
    transform var(--transition-base),
    box-shadow var(--transition-base),
    border-color var(--transition-base);
  animation: fade-up 0.55s ease both;
}

.feature-card:nth-child(1) {
  animation-delay: 0ms;
}

.feature-card:nth-child(2) {
  animation-delay: 60ms;
}

.feature-card:nth-child(3) {
  animation-delay: 120ms;
}

.feature-card:nth-child(4) {
  animation-delay: 180ms;
}

.feature-card:nth-child(5) {
  animation-delay: 240ms;
}

.feature-card:nth-child(6) {
  animation-delay: 300ms;
}

.feature-card:hover {
  transform: translateY(-3px);
  border-color: rgba(59, 130, 246, 0.38);
  box-shadow:
    0 2px 4px rgba(15, 23, 42, 0.06),
    0 20px 44px rgba(30, 64, 175, 0.14);
}

.feature-icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
  width: 46px;
  height: 46px;
  border-radius: var(--radius-md);
  background: linear-gradient(135deg, rgba(59, 130, 246, 0.16), rgba(30, 64, 175, 0.12));
  color: var(--color-primary);
}

.feature-icon svg {
  width: 24px;
  height: 24px;
}

.feature-body {
  display: flex;
  flex-direction: column;
  gap: 6px;
  min-width: 0;
}

.feature-title-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.feature-title {
  color: var(--color-text);
  font-size: 16px;
  font-weight: 700;
}

.feature-badge {
  padding: 2px 8px;
  border-radius: 999px;
  background: var(--color-accent-soft);
  color: var(--color-primary);
  font-size: 11px;
  font-weight: 600;
  white-space: nowrap;
}

.feature-line {
  color: var(--color-text-secondary);
  font-size: 13px;
  line-height: 1.6;
}

.cta-panel {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 24px;
  margin-top: 56px;
  padding: 32px;
  border: 1px solid rgba(255, 255, 255, 0.85);
  border-radius: var(--radius-lg);
  background:
    linear-gradient(135deg, rgba(255, 255, 255, 0.86), rgba(238, 244, 255, 0.78));
  box-shadow: 0 18px 48px rgba(15, 23, 42, 0.08);
  backdrop-filter: blur(16px);
}

.cta-copy {
  min-width: 0;
}

.cta-title {
  color: var(--color-text);
  font-size: 22px;
  font-weight: 700;
}

.cta-subtitle {
  margin-top: 8px;
  color: var(--color-text-secondary);
  font-size: 14px;
  line-height: 1.6;
}

.cta-actions {
  display: flex;
  flex-shrink: 0;
  flex-wrap: wrap;
  gap: 12px;
}

.welcome-footer {
  position: relative;
  z-index: 1;
  padding: 24px 24px 36px;
  color: var(--color-text-muted);
  font-size: 12px;
  text-align: center;
}

button:focus-visible,
a:focus-visible {
  outline: var(--focus-ring-width) solid var(--focus-ring-color);
  outline-offset: var(--focus-ring-offset);
}

@media (max-width: 980px) {
  .feature-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .cta-panel {
    flex-direction: column;
    align-items: flex-start;
  }
}

@media (max-width: 640px) {
  .welcome-topbar {
    padding: 16px;
  }

  .brand-tag {
    display: none;
  }

  .topbar-link {
    padding: 0 10px;
  }

  .welcome-main {
    padding: 8px 16px 36px;
  }

  .hero {
    padding: 36px 0 44px;
  }

  .hero-break {
    display: none;
  }

  .feature-grid {
    grid-template-columns: 1fr;
    gap: 14px;
  }

  .cta-panel {
    padding: 24px 20px;
  }

  .cta-actions {
    width: 100%;
    flex-direction: column;
  }

  .cta-primary,
  .cta-secondary {
    width: 100%;
  }
}

@media (prefers-reduced-motion: reduce) {
  .welcome-aura,
  .hero-eyebrow,
  .hero-title,
  .hero-subtitle,
  .hero-actions,
  .feature-card,
  .cta-panel {
    animation: none;
    transition: none;
  }
}
</style>
