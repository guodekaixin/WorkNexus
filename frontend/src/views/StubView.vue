<script setup>
import { computed } from 'vue'
import { useRoute } from 'vue-router'

const route = useRoute()

const title = computed(() => (route.meta && route.meta.title) || '页面')
const phase = computed(() => (route.meta && route.meta.phase) || 'W10')
const note = computed(() => (route.meta && route.meta.note) || '')
</script>

<template>
  <section class="stub-view">
    <header class="stub-header">
      <span class="stub-phase">{{ phase }}</span>
      <h1 class="stub-title">{{ title }}</h1>
      <p class="stub-note">{{ note }}</p>
    </header>

    <div class="card stub-card">
      <p class="stub-card-title">页面占位</p>
      <p class="stub-card-text">
        当前为 W10-0 前端骨架占位视图，功能实现计划在 {{ phase }} 阶段完成。
      </p>
    </div>
  </section>
</template>

<style scoped>
.stub-view {
  display: flex;
  flex-direction: column;
  gap: 20px;
}

.stub-header {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.stub-phase {
  align-self: flex-start;
  padding: 2px 10px;
  border-radius: 999px;
  background: var(--color-accent-soft);
  color: var(--color-primary);
  font-size: 12px;
  font-weight: 600;
}

.stub-title {
  font-size: 24px;
  font-weight: 700;
  color: var(--color-text);
}

.stub-note {
  max-width: 720px;
  color: var(--color-text-secondary);
  font-size: 14px;
}

.stub-card {
  padding: 24px;
}

.stub-card-title {
  margin-bottom: 8px;
  font-size: 15px;
  font-weight: 600;
  color: var(--color-text);
}

.stub-card-text {
  color: var(--color-text-secondary);
  font-size: 14px;
}
</style>
