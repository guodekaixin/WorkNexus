<script setup>
import { nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'

const STORAGE_KEY = 'worknexus_onboarding_done_v1'
const router = useRouter()

const visible = ref(false)
const dialogRef = ref(null)

const steps = [
  {
    key: 'feed',
    title: '发一条动态',
    desc: '在动态流分享进展、发起讨论，@ 同事还能提醒对方查看。',
    to: '/feed',
  },
  {
    key: 'assistant',
    title: '问助手一个问题',
    desc: '上传文件、粘贴文本或直接提问，助手会整理、分类并给出可确认的结果。',
    to: '/assistant-hub',
  },
  {
    key: 'tasks',
    title: '查看我的任务',
    desc: '在任务书里查看已发布的任务、进度回执与汇总。',
    to: '/tasks',
  },
]

function markDone() {
  try {
    window.localStorage.setItem(STORAGE_KEY, '1')
  } catch {
    // Ignore storage access errors.
  }
}

function detachKeydown() {
  if (typeof window !== 'undefined') {
    window.removeEventListener('keydown', handleKeydown)
  }
}

function hide() {
  visible.value = false
  detachKeydown()
}

function close() {
  markDone()
  hide()
}

function go(to) {
  markDone()
  hide()
  router.push(to).catch(() => {})
}

function handleKeydown(event) {
  if (event.key === 'Escape') {
    event.preventDefault()
    close()
  }
}

onMounted(async () => {
  let done = null
  try {
    done = window.localStorage.getItem(STORAGE_KEY)
  } catch {
    visible.value = false
    return
  }
  if (done === '1') return
  visible.value = true
  window.addEventListener('keydown', handleKeydown)
  await nextTick()
  const primary = dialogRef.value ? dialogRef.value.querySelector('button.guide-primary') : null
  if (primary) primary.focus()
})

onBeforeUnmount(() => {
  detachKeydown()
})
</script>

<template>
  <Teleport to="body">
    <div v-if="visible" class="guide-overlay">
      <div
        ref="dialogRef"
        class="card ui-card guide-dialog"
        role="dialog"
        aria-modal="true"
        aria-labelledby="onboarding-title"
      >
        <h2 id="onboarding-title" class="guide-title">三步上手 WorkNexus</h2>
        <div class="guide-steps">
          <button
            v-for="(step, index) in steps"
            :key="step.key"
            type="button"
            class="ui-card guide-step"
            @click="go(step.to)"
          >
            <span class="guide-step-index" aria-hidden="true">{{ index + 1 }}</span>
            <span class="guide-step-body">
              <span class="guide-step-title">{{ step.title }}</span>
              <span class="guide-step-desc">{{ step.desc }}</span>
            </span>
          </button>
        </div>
        <div class="guide-actions">
          <button type="button" class="btn btn-primary guide-primary" @click="close">
            开始使用
          </button>
          <button type="button" class="btn btn-ghost guide-skip" @click="close">跳过</button>
        </div>
      </div>
    </div>
  </Teleport>
</template>

<style scoped>
.guide-overlay {
  position: fixed;
  inset: 0;
  z-index: 90;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: var(--space-4);
  overflow-y: auto;
  background: rgba(15, 23, 42, 0.45);
}

.guide-dialog {
  display: flex;
  flex-direction: column;
  gap: var(--space-4);
  width: 100%;
  max-width: 560px;
  padding: var(--space-5);
  border: 1px solid var(--color-border);
  border-radius: var(--radius-xl);
  background: var(--color-card);
  box-shadow: var(--shadow-lg);
  min-width: 0;
}

.guide-title {
  color: var(--color-text);
  font-size: 20px;
  font-weight: 700;
  line-height: 1.3;
}

.guide-steps {
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
  min-width: 0;
}

.guide-step {
  display: flex;
  align-items: flex-start;
  gap: var(--space-3);
  width: 100%;
  padding: var(--space-3);
  border: 1px solid var(--color-border);
  border-radius: var(--radius-md);
  background: var(--color-background);
  color: var(--color-text);
  text-align: left;
  transition:
    border-color var(--transition-base),
    background-color var(--transition-base),
    box-shadow var(--transition-base);
}

.guide-step:hover {
  border-color: var(--color-accent);
  background: var(--color-card);
  box-shadow: var(--shadow-sm);
}

.guide-step-index {
  flex-shrink: 0;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 26px;
  height: 26px;
  border-radius: 999px;
  background: var(--gradient-hero);
  color: var(--color-text-inverse);
  font-size: 13px;
  font-weight: 700;
  line-height: 1;
}

.guide-step-body {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}

.guide-step-title {
  color: var(--color-text);
  font-size: 14px;
  font-weight: 600;
}

.guide-step-desc {
  color: var(--color-text-muted);
  font-size: 12px;
  line-height: 1.5;
  overflow-wrap: anywhere;
}

.guide-actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--space-3);
}

.guide-skip {
  padding: 0;
  border: 0;
  background: transparent;
  color: var(--color-text-muted);
  font-size: 13px;
  text-decoration: underline;
}

.guide-skip:hover {
  color: var(--color-primary);
}

@media (max-width: 479px) {
  .guide-dialog {
    padding: var(--space-4);
  }
}
</style>
