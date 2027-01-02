<script setup>
import { ref } from 'vue'
import { runEval } from '../api/eval'

const promptVersion = ref('')
const model = ref('')
const frozenOnly = ref(false)
const runBusy = ref(false)
const runError = ref(null)
const runResult = ref(null)

const metricDefs = [
  { key: 'fidelity', label: '保真度', desc: '重构后字段与原始数据的一致程度，低于最新基线超过容差 0.02 会被判定回归并拒绝本次跑批。' },
  { key: 'classifyAccuracy', label: '分类准确率', desc: '在评测集上分类结果与标注类目一致的比例。' },
  { key: 'reviewRate', label: '复核率', desc: '需要人工复核的样本占比。' },
  { key: 'agentClosureRate', label: 'Agent 闭环率', desc: 'Agent 介入后无需人工再次处理即闭环的比例。' },
  { key: 'costPerDoc', label: '单文档成本', desc: '本批次平均每个文档的模型调用成本。' },
  { key: 'p95Ms', label: 'P95 耗时', desc: '单文档处理耗时的 95 分位（毫秒）。' },
  { key: 'baselineRunId', label: '基线批次', desc: '本次对比的基线批次；首个批次没有基线。' },
]

function describeError(cause) {
  const code = cause && cause.code !== undefined && cause.code !== null ? String(cause.code) : ''
  const message = (cause && cause.message) || '请求失败，请稍后重试'
  return { code, message }
}

function validationError(message) {
  return { code: 'VALIDATION', message }
}

async function handleRun() {
  if (runBusy.value) return
  runError.value = null
  runResult.value = null
  const version = promptVersion.value.trim()
  const modelName = model.value.trim()
  if (!version) {
    runError.value = validationError('提示词版本不能为空')
    return
  }
  if (!modelName) {
    runError.value = validationError('评测模型不能为空')
    return
  }
  runBusy.value = true
  try {
    runResult.value = await runEval({
      promptVersion: version,
      model: modelName,
      holdoutOnly: Boolean(frozenOnly.value),
    })
  } catch (cause) {
    runError.value = describeError(cause)
  } finally {
    runBusy.value = false
  }
}
</script>

<template>
  <section class="eval-panel">
    <div class="two-col">
      <section class="card panel" aria-labelledby="eval-run-title">
        <h2 id="eval-run-title" class="panel-title">评测跑批</h2>
        <p class="panel-desc">从评测集取样本跑一批评测并记录各项指标；样本数为 0 或指标回归会被系统拒绝。</p>

        <div v-if="runError" class="error-banner" role="alert">
          <span v-if="runError.code" class="error-code font-mono">{{ runError.code }}</span>
          <span>{{ runError.message }}</span>
        </div>

        <form class="stack-form" @submit.prevent="handleRun">
          <div class="field-row">
            <div class="field">
              <label class="field-label" for="eval-version">提示词版本</label>
              <input
                id="eval-version"
                v-model="promptVersion"
                class="field-input ui-input"
                type="text"
                required
                aria-label="提示词版本"
              />
              <p class="field-hint">默认值即可，无需修改</p>
            </div>
            <div class="field">
              <label class="field-label" for="eval-model">评测模型</label>
              <input
                id="eval-model"
                v-model="model"
                class="field-input ui-input"
                type="text"
                required
                aria-label="评测模型名"
              />
              <p class="field-hint">默认值即可，无需修改</p>
            </div>
          </div>
          <label class="checkbox-label">
            <input v-model="frozenOnly" type="checkbox" />
            仅使用冻结评测样本（holdout）
          </label>
          <div class="form-actions">
            <button type="submit" class="btn btn-primary" :disabled="runBusy">
              {{ runBusy ? '跑批中...' : '执行评测跑批' }}
            </button>
          </div>
        </form>

        <div v-if="runResult" class="result-box" role="status">
          <dl class="meta-grid">
            <div class="meta-item">
              <dt>批次编号</dt>
              <dd class="font-mono">{{ runResult.id }}</dd>
            </div>
            <div class="meta-item">
              <dt>提示词版本</dt>
              <dd class="font-mono">{{ runResult.promptVersion }}</dd>
            </div>
            <div class="meta-item">
              <dt>评测模型</dt>
              <dd class="font-mono">{{ runResult.model }}</dd>
            </div>
            <div class="meta-item">
              <dt>样本数</dt>
              <dd class="font-mono">{{ runResult.datasetSize }}</dd>
            </div>
            <div class="meta-item">
              <dt>保真度</dt>
              <dd class="font-mono">{{ runResult.fidelity }}</dd>
            </div>
            <div class="meta-item">
              <dt>分类准确率</dt>
              <dd class="font-mono">{{ runResult.classifyAccuracy }}</dd>
            </div>
            <div class="meta-item">
              <dt>复核率</dt>
              <dd class="font-mono">{{ runResult.reviewRate }}</dd>
            </div>
            <div class="meta-item">
              <dt>Agent 闭环率</dt>
              <dd class="font-mono">{{ runResult.agentClosureRate }}</dd>
            </div>
            <div class="meta-item">
              <dt>单文档成本</dt>
              <dd class="font-mono">{{ runResult.costPerDoc }}</dd>
            </div>
            <div class="meta-item">
              <dt>P95 耗时</dt>
              <dd class="font-mono">{{ runResult.p95Ms }}</dd>
            </div>
            <div class="meta-item">
              <dt>基线批次</dt>
              <dd class="font-mono">{{ runResult.baselineRunId ?? '—' }}</dd>
            </div>
          </dl>
        </div>
      </section>

      <section class="card panel" aria-labelledby="eval-metrics-title">
        <h2 id="eval-metrics-title" class="panel-title">评测指标释义</h2>
        <p class="panel-desc">各项评测指标的含义与跑批被拒绝的常见原因说明。</p>
        <ul class="metric-list">
          <li v-for="item in metricDefs" :key="item.key" class="metric-item">
            <span class="metric-label">{{ item.label }}</span>
            <span class="metric-desc">{{ item.desc }}</span>
          </li>
        </ul>
        <div class="divider"></div>
        <ul class="metric-list">
          <li class="metric-item">
            <span class="metric-label">样本数为 0</span>
            <span class="metric-desc">评测集里没有可用样本，无法跑批。</span>
          </li>
          <li class="metric-item">
            <span class="metric-label">指标回归</span>
            <span class="metric-desc">本次保真度低于最新基线超过容差 0.02，本次跑批会被拒绝。</span>
          </li>
        </ul>
      </section>
    </div>
  </section>
</template>

<style scoped>
.eval-panel {
  display: flex;
  flex-direction: column;
  gap: 20px;
}

.page-header {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.page-title {
  color: var(--color-text);
  font-size: 22px;
  font-weight: 700;
}

.page-subtitle,
.panel-desc {
  color: var(--color-text-muted);
  font-size: 12px;
  line-height: 1.5;
}

.two-col {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 20px;
  align-items: start;
}

.panel {
  display: flex;
  flex-direction: column;
  gap: 14px;
  padding: 20px;
  min-width: 0;
}

.panel-title {
  color: var(--color-text);
  font-size: 16px;
  font-weight: 700;
}

.divider {
  height: 1px;
  background: var(--color-border);
}

.stack-form {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.field {
  display: flex;
  flex-direction: column;
  gap: 6px;
  min-width: 0;
}

.field-row {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}

.field-label {
  color: var(--color-text);
  font-size: 13px;
  font-weight: 600;
}

.field-hint {
  margin: 0;
  color: var(--color-text-muted);
  font-size: 12px;
  line-height: 1.5;
}

.field-input {
  width: 100%;
  min-height: 38px;
  padding: 8px 12px;
  border: 1px solid var(--color-border-strong);
  border-radius: var(--radius-md);
  background: var(--color-card);
  color: var(--color-text);
  transition:
    border-color var(--transition-base),
    box-shadow var(--transition-base);
}

.field-input:hover {
  border-color: var(--color-text-muted);
}

.field-input:focus-visible {
  outline: var(--focus-ring-width) solid var(--focus-ring-color);
  outline-offset: var(--focus-ring-offset);
  border-color: var(--color-primary);
}

.checkbox-label {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  color: var(--color-text-secondary);
  font-size: 13px;
  cursor: pointer;
}

.form-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 12px;
}

.error-banner {
  display: flex;
  align-items: flex-start;
  gap: 8px;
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

.result-box {
  padding: 12px;
  border: 1px solid var(--color-border);
  border-radius: var(--radius-md);
  background: var(--color-background);
}

.meta-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 8px 12px;
  margin: 0;
}

.meta-item {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}

.meta-item dt {
  color: var(--color-text-muted);
  font-size: 11px;
}

.meta-item dd {
  margin: 0;
  color: var(--color-text);
  font-size: 12px;
  word-break: break-word;
}

.metric-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
  margin: 0;
  padding: 0;
  list-style: none;
}

.metric-item {
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding: 8px 10px;
  border: 1px solid var(--color-border);
  border-radius: var(--radius-md);
  background: var(--color-background);
}

.metric-key {
  color: var(--color-primary);
  font-size: 12px;
  font-weight: 600;
}

.metric-label {
  color: var(--color-text);
  font-size: 12px;
  font-weight: 600;
}

.metric-desc {
  color: var(--color-text-muted);
  font-size: 12px;
  line-height: 1.5;
}

.font-mono {
  font-family: var(--font-mono);
}

@media (max-width: 1023px) {
  .two-col {
    grid-template-columns: minmax(0, 1fr);
  }
}

@media (max-width: 639px) {
  .field-row,
  .meta-grid {
    grid-template-columns: minmax(0, 1fr);
  }

  .panel {
    padding: 16px;
  }
}
</style>
