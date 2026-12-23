<script setup>
import { nextTick, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { enterDemoMode, loginAction } from '../stores/auth'

const route = useRoute()
const router = useRouter()

const username = ref('')
const password = ref('')
const loading = ref(false)
const error = ref(null)
const usernameInput = ref(null)
const passwordInput = ref(null)

function resolveRedirect() {
  const target = route.query.redirect
  if (
    typeof target === 'string' &&
    target.startsWith('/') &&
    !target.startsWith('//') &&
    !target.startsWith('/login')
  ) {
    return target
  }
  return '/'
}

function focusPassword() {
  nextTick(() => {
    if (!passwordInput.value) return
    passwordInput.value.focus()
    if (typeof passwordInput.value.select === 'function') {
      passwordInput.value.select()
    }
  })
}

function describeError(cause) {
  const code = cause && cause.code !== undefined && cause.code !== null ? String(cause.code) : ''
  const message = (cause && cause.message) || '登录失败，请稍后重试'
  return { code, message }
}

async function handleSubmit() {
  if (loading.value) return
  const name = username.value.trim()
  if (!name || !password.value) {
    error.value = { code: 'VALIDATION', message: '请输入用户名和口令' }
    if (!name && usernameInput.value) {
      usernameInput.value.focus()
    } else {
      focusPassword()
    }
    return
  }

  loading.value = true
  error.value = null
  try {
    await loginAction(name, password.value)
    await router.replace(resolveRedirect())
  } catch (cause) {
    error.value = describeError(cause)
    focusPassword()
  } finally {
    loading.value = false
  }
}

async function handleDemo() {
  if (loading.value) return
  error.value = null
  enterDemoMode()
  await router.replace(resolveRedirect())
}
</script>

<template>
  <main class="login-page">
    <section class="login-card card" aria-labelledby="login-title">
      <header class="login-brand">
        <span class="brand-mark" aria-hidden="true">W</span>
        <div class="login-heading">
          <h1 id="login-title" class="login-title">登录 WorkNexus</h1>
          <p class="login-subtitle">企业智能文档协同与自动化工作台</p>
        </div>
      </header>

      <div v-if="error" class="error-banner" role="alert" aria-live="assertive">
        <span v-if="error.code" class="error-code font-mono">{{ error.code }}</span>
        <span class="error-message">{{ error.message }}</span>
      </div>

      <form class="login-form" novalidate @submit.prevent="handleSubmit">
        <div class="field">
          <label class="field-label" for="username">用户名</label>
          <input
            id="username"
            ref="usernameInput"
            v-model="username"
            class="field-input"
            type="text"
            name="username"
            autocomplete="username"
            placeholder="请输入用户名"
            :disabled="loading"
            :aria-invalid="error && !username.trim() ? 'true' : null"
          />
        </div>

        <div class="field">
          <label class="field-label" for="password">口令</label>
          <input
            id="password"
            ref="passwordInput"
            v-model="password"
            class="field-input"
            type="password"
            name="password"
            autocomplete="current-password"
            placeholder="请输入口令"
            :disabled="loading"
            :aria-invalid="error ? 'true' : null"
            aria-describedby="login-error-hint"
          />
        </div>

        <p id="login-error-hint" class="field-hint">
          账号口令登录依赖后端开启鉴权（AUTH_ENABLED=true）。
        </p>

        <button class="login-button" type="submit" :disabled="loading" :aria-busy="loading">
          {{ loading ? '登录中...' : '登录' }}
        </button>
      </form>

      <div class="divider" role="separator" aria-label="其他方式">
        <span>或</span>
      </div>

      <button class="demo-button" type="button" :disabled="loading" @click="handleDemo">
        以演示模式进入
      </button>
      <p class="demo-note">
        演示模式为未鉴权的本地预览，用于后端 AUTH_ENABLED=false 时查看控制台。
      </p>
    </section>
  </main>
</template>

<style scoped>
.login-page {
  display: flex;
  align-items: center;
  justify-content: center;
  min-height: 100vh;
  padding: 24px 16px;
  background:
    radial-gradient(circle at top left, rgba(59, 130, 246, 0.1), transparent 45%),
    var(--color-background);
}

.login-card {
  width: 100%;
  max-width: 420px;
  padding: 32px;
}

.login-brand {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 24px;
}

.brand-mark {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
  width: 42px;
  height: 42px;
  border-radius: var(--radius-md);
  background: var(--color-primary);
  color: #ffffff;
  font-size: 20px;
  font-weight: 700;
}

.login-heading {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}

.login-title {
  color: var(--color-text);
  font-size: 20px;
  font-weight: 700;
  line-height: 1.3;
}

.login-subtitle {
  color: var(--color-text-secondary);
  font-size: 13px;
}

.error-banner {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  margin-bottom: 16px;
  padding: 10px 12px;
  border: 1px solid rgba(220, 38, 38, 0.28);
  border-radius: var(--radius-md);
  background: var(--color-danger-soft);
  color: var(--color-danger);
  font-size: 13px;
  line-height: 1.45;
}

.error-code {
  flex-shrink: 0;
  padding: 1px 6px;
  border-radius: 4px;
  background: rgba(220, 38, 38, 0.14);
  font-size: 12px;
  font-weight: 600;
}

.error-message {
  min-width: 0;
  word-break: break-word;
}

.login-form {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.field {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.field-label {
  color: var(--color-text);
  font-size: 13px;
  font-weight: 600;
}

.field-input {
  width: 100%;
  min-height: 40px;
  padding: 8px 12px;
  border: 1px solid var(--color-border-strong);
  border-radius: var(--radius-md);
  background: var(--color-card);
  color: var(--color-text);
  transition:
    border-color var(--transition-base),
    box-shadow var(--transition-base);
}

.field-input::placeholder {
  color: var(--color-text-muted);
}

.field-input:hover {
  border-color: var(--color-text-muted);
}

.field-input:focus-visible {
  outline: var(--focus-ring-width) solid var(--focus-ring-color);
  outline-offset: var(--focus-ring-offset);
  border-color: var(--color-primary);
}

.field-input[aria-invalid='true'] {
  border-color: var(--color-danger);
}

.field-input:disabled {
  background: #f1f5f9;
  color: var(--color-text-muted);
  cursor: not-allowed;
}

.field-hint {
  margin-top: -6px;
  color: var(--color-text-muted);
  font-size: 12px;
}

.login-button,
.demo-button {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 100%;
  min-height: 40px;
  padding: 0 16px;
  border-radius: var(--radius-md);
  font-size: 14px;
  font-weight: 600;
  transition:
    background-color var(--transition-base),
    border-color var(--transition-base),
    color var(--transition-base);
}

.login-button {
  border: 1px solid var(--color-primary);
  background: var(--color-primary);
  color: #ffffff;
}

.login-button:hover:not(:disabled) {
  background: var(--color-primary-hover);
  border-color: var(--color-primary-hover);
}

.login-button:active:not(:disabled) {
  background: var(--color-primary-active);
}

.demo-button {
  border: 1px solid var(--color-border-strong);
  background: var(--color-card);
  color: var(--color-primary);
}

.demo-button:hover:not(:disabled) {
  background: var(--color-accent-soft);
  border-color: var(--color-accent);
}

.login-button:disabled,
.demo-button:disabled {
  opacity: 0.6;
  cursor: not-allowed;
}

.login-button:focus-visible,
.demo-button:focus-visible {
  outline: var(--focus-ring-width) solid var(--focus-ring-color);
  outline-offset: var(--focus-ring-offset);
}

.divider {
  display: flex;
  align-items: center;
  gap: 12px;
  margin: 20px 0 16px;
  color: var(--color-text-muted);
  font-size: 12px;
}

.divider::before,
.divider::after {
  content: '';
  flex: 1;
  height: 1px;
  background: var(--color-border);
}

.demo-note {
  margin-top: 10px;
  color: var(--color-text-muted);
  font-size: 12px;
  line-height: 1.5;
  text-align: center;
}

.font-mono {
  font-family: var(--font-mono);
}

@media (max-width: 479px) {
  .login-card {
    padding: 24px 20px;
  }
}
</style>
