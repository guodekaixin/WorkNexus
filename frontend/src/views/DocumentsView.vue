<script setup>
import { onMounted, ref } from 'vue'
import {
  acceptDistribution,
  distributeDocument,
  expireAcl,
  listMyDistributions,
  rejectDistribution,
  revokeDistribution,
  shareDocument,
  viewDocument,
} from '../api/documents'

const shareDocId = ref('')
const shareTargetUserId = ref('')
const shareGrantedBy = ref('')
const shareExpiresAt = ref('')
const shareBusy = ref(false)
const shareError = ref(null)
const shareResult = ref(null)

const viewDocId = ref('')
const viewUserId = ref('')
const viewBusy = ref(false)
const viewError = ref(null)
const viewResult = ref(null)

const expireBusy = ref(false)
const expireError = ref(null)
const expireResult = ref(null)

const distDocId = ref('')
const distSourceOwnerId = ref('')
const distTargetIds = ref('')
const distWithCopy = ref(false)
const distBusy = ref(false)
const distError = ref(null)
const distResult = ref(null)

const mineUserId = ref('')
const mineBox = ref('')
const mineLoading = ref(false)
const mineError = ref(null)
const mineItems = ref([])

const actionUserId = ref('')
const actionBusy = ref(false)
const actionError = ref(null)
const actionResult = ref(null)

function describeError(cause) {
  const code = cause && cause.code !== undefined && cause.code !== null ? String(cause.code) : ''
  const message = (cause && cause.message) || '请求失败，请稍后重试'
  return { code, message }
}

function parsePositiveInt(raw) {
  const text = String(raw ?? '').trim()
  if (!/^\d+$/.test(text)) return null
  const value = Number(text)
  return Number.isSafeInteger(value) && value > 0 ? value : null
}

function parseTargetIds(raw) {
  const parts = String(raw ?? '')
    .split(/[,\s，]+/)
    .map((item) => item.trim())
    .filter(Boolean)
  if (!parts.length) return null
  const ids = []
  for (const part of parts) {
    const value = parsePositiveInt(part)
    if (value === null) return null
    ids.push(value)
  }
  return ids
}

const EXPIRES_PATTERN = /^\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}$/

async function handleShare() {
  if (shareBusy.value) return
  shareError.value = null
  shareResult.value = null
  const documentId = parsePositiveInt(shareDocId.value)
  const targetUserId = parsePositiveInt(shareTargetUserId.value)
  const grantedBy = parsePositiveInt(shareGrantedBy.value)
  const expiresAt = shareExpiresAt.value.trim()
  if (documentId === null || targetUserId === null || grantedBy === null) {
    shareError.value = {
      code: 'VALIDATION',
      message: 'documentId、targetUserId、grantedBy 必须为正整数',
    }
    return
  }
  if (expiresAt && !EXPIRES_PATTERN.test(expiresAt)) {
    shareError.value = {
      code: 'VALIDATION',
      message: 'expiresAt 格式必须为 yyyy-MM-dd HH:mm:ss',
    }
    return
  }
  shareBusy.value = true
  try {
    shareResult.value = await shareDocument(documentId, {
      targetUserId,
      grantedBy,
      expiresAt: expiresAt || null,
    })
  } catch (cause) {
    shareError.value = describeError(cause)
  } finally {
    shareBusy.value = false
  }
}

async function handleView() {
  if (viewBusy.value) return
  viewError.value = null
  viewResult.value = null
  const documentId = parsePositiveInt(viewDocId.value)
  const userId = parsePositiveInt(viewUserId.value)
  if (documentId === null || userId === null) {
    viewError.value = { code: 'VALIDATION', message: 'documentId 与 userId 必须为正整数' }
    return
  }
  viewBusy.value = true
  try {
    viewResult.value = await viewDocument(documentId, userId)
  } catch (cause) {
    viewError.value = describeError(cause)
  } finally {
    viewBusy.value = false
  }
}

async function handleExpire() {
  if (expireBusy.value) return
  expireError.value = null
  expireResult.value = null
  expireBusy.value = true
  try {
    expireResult.value = await expireAcl()
  } catch (cause) {
    expireError.value = describeError(cause)
  } finally {
    expireBusy.value = false
  }
}

async function handleDistribute() {
  if (distBusy.value) return
  distError.value = null
  distResult.value = null
  const documentId = parsePositiveInt(distDocId.value)
  const sourceOwnerId = parsePositiveInt(distSourceOwnerId.value)
  const targetUserIds = parseTargetIds(distTargetIds.value)
  if (documentId === null || sourceOwnerId === null) {
    distError.value = {
      code: 'VALIDATION',
      message: 'documentId 与 sourceOwnerId 必须为正整数',
    }
    return
  }
  if (!targetUserIds) {
    distError.value = {
      code: 'VALIDATION',
      message: 'targetUserIds 必须为逗号分隔的正整数列表',
    }
    return
  }
  distBusy.value = true
  try {
    distResult.value = await distributeDocument(documentId, {
      sourceOwnerId,
      targetUserIds,
      withCopy: distWithCopy.value,
    })
  } catch (cause) {
    distError.value = describeError(cause)
  } finally {
    distBusy.value = false
  }
}

async function loadMine() {
  mineError.value = null
  const userId = parsePositiveInt(mineUserId.value)
  if (userId === null) {
    mineError.value = { code: 'VALIDATION', message: '请填写有效的 userId' }
    mineItems.value = []
    return
  }
  mineLoading.value = true
  try {
    mineItems.value = await listMyDistributions(userId, mineBox.value)
  } catch (cause) {
    mineError.value = describeError(cause)
    mineItems.value = []
  } finally {
    mineLoading.value = false
  }
}

async function handleAction(kind, item) {
  if (actionBusy.value) return
  actionError.value = null
  actionResult.value = null
  const actionUser = parsePositiveInt(actionUserId.value)
  if (actionUser === null) {
    actionError.value = { code: 'VALIDATION', message: '请填写操作人 userId（接收/拒绝为接收人，撤回为下发人）' }
    return
  }
  actionBusy.value = true
  try {
    if (kind === 'accept') {
      await acceptDistribution(item.id, actionUser)
      actionResult.value = `下发 #${item.id} 已接收`
    } else if (kind === 'reject') {
      await rejectDistribution(item.id, actionUser)
      actionResult.value = `下发 #${item.id} 已拒绝`
    } else {
      await revokeDistribution(item.id, actionUser)
      actionResult.value = `下发 #${item.id} 已撤销`
    }
    await loadMine()
  } catch (cause) {
    actionError.value = describeError(cause)
  } finally {
    actionBusy.value = false
  }
}

onMounted(() => {
  shareGrantedBy.value = '101'
})
</script>

<template>
  <section class="documents-view">
    <header class="page-header">
      <h1 class="page-title">文档与 ACL</h1>
      <p class="page-subtitle">文档分享授权、只读查看、下发接收/拒绝/撤销与 ACL 到期回收</p>
    </header>

    <div class="two-col">
      <section class="card panel" aria-labelledby="share-title">
        <h2 id="share-title" class="panel-title">文档分享（READ_ONLY ACL）</h2>
        <p class="panel-desc">POST /api/documents/{id}/share：给指定个人授予只读权限并写 SHARE_GRANT 审计。</p>

        <div v-if="shareError" class="error-banner" role="alert">
          <span v-if="shareError.code" class="error-code font-mono">{{ shareError.code }}</span>
          <span>{{ shareError.message }}</span>
        </div>
        <div v-if="shareResult" class="success-banner" role="status">
          分享成功：aclId=<span class="font-mono">{{ shareResult.aclId }}</span>
        </div>

        <form class="stack-form" @submit.prevent="handleShare">
          <div class="field-row">
            <div class="field">
              <label class="field-label" for="share-doc">documentId</label>
              <input id="share-doc" v-model="shareDocId" class="field-input" type="number" min="1" required placeholder="例如 3128" />
            </div>
            <div class="field">
              <label class="field-label" for="share-target">targetUserId</label>
              <input id="share-target" v-model="shareTargetUserId" class="field-input" type="number" min="1" required placeholder="例如 103" />
            </div>
          </div>
          <div class="field-row">
            <div class="field">
              <label class="field-label" for="share-granted">grantedBy</label>
              <input id="share-granted" v-model="shareGrantedBy" class="field-input" type="number" min="1" required />
            </div>
            <div class="field">
              <label class="field-label" for="share-expires">expiresAt（可空）</label>
              <input id="share-expires" v-model="shareExpiresAt" class="field-input" type="text" placeholder="yyyy-MM-dd HH:mm:ss" />
            </div>
          </div>
          <div class="form-actions">
            <button type="submit" class="btn btn-primary" :disabled="shareBusy">
              {{ shareBusy ? '提交中...' : '授予只读权限' }}
            </button>
          </div>
        </form>

        <div class="divider"></div>

        <h3 class="sub-title">只读查看</h3>
        <p class="panel-desc">GET /api/documents/{id}/view：校验未过期 ACTIVE ACL，否则返回 40302。</p>

        <div v-if="viewError" class="error-banner" role="alert">
          <span v-if="viewError.code" class="error-code font-mono">{{ viewError.code }}</span>
          <span>{{ viewError.message }}</span>
        </div>
        <div v-if="viewResult" class="view-result" role="status">
          <dl class="meta-grid">
            <div class="meta-item"><dt>id</dt><dd class="font-mono">{{ viewResult.id }}</dd></div>
            <div class="meta-item"><dt>title</dt><dd>{{ viewResult.title }}</dd></div>
            <div class="meta-item"><dt>docType</dt><dd class="font-mono">{{ viewResult.docType ?? '—' }}</dd></div>
            <div class="meta-item"><dt>status</dt><dd class="font-mono">{{ viewResult.status }}</dd></div>
            <div class="meta-item"><dt>categoryId</dt><dd class="font-mono">{{ viewResult.categoryId ?? 'null' }}</dd></div>
            <div class="meta-item"><dt>dataRecordId</dt><dd class="font-mono">{{ viewResult.dataRecordId ?? 'null' }}</dd></div>
            <div class="meta-item"><dt>confidence</dt><dd class="font-mono">{{ viewResult.confidence ?? 'null' }}</dd></div>
            <div class="meta-item meta-item--wide"><dt>payload</dt><dd class="font-mono payload-text">{{ viewResult.payload ?? '—' }}</dd></div>
          </dl>
        </div>

        <form class="stack-form" @submit.prevent="handleView">
          <div class="field-row">
            <div class="field">
              <label class="field-label" for="view-doc">documentId</label>
              <input id="view-doc" v-model="viewDocId" class="field-input" type="number" min="1" required />
            </div>
            <div class="field">
              <label class="field-label" for="view-user">userId</label>
              <input id="view-user" v-model="viewUserId" class="field-input" type="number" min="1" required />
            </div>
          </div>
          <div class="form-actions">
            <button type="submit" class="btn" :disabled="viewBusy">
              {{ viewBusy ? '查询中...' : '只读查看' }}
            </button>
          </div>
        </form>
      </section>

      <section class="card panel" aria-labelledby="dist-title">
        <h2 id="dist-title" class="panel-title">文档下发</h2>
        <p class="panel-desc">
          POST /api/documents/{id}/distribute：按组织树与角色树校验方向（禁止下级向上级，40303），生成 PENDING 下发记录。
        </p>

        <div v-if="distError" class="error-banner" role="alert">
          <span v-if="distError.code" class="error-code font-mono">{{ distError.code }}</span>
          <span>{{ distError.message }}</span>
        </div>
        <div v-if="distResult" class="success-banner" role="status">
          下发已创建：ids=<span class="font-mono">{{ (distResult.ids || []).join(', ') || '[]' }}</span>
        </div>

        <form class="stack-form" @submit.prevent="handleDistribute">
          <div class="field-row">
            <div class="field">
              <label class="field-label" for="dist-doc">documentId</label>
              <input id="dist-doc" v-model="distDocId" class="field-input" type="number" min="1" required />
            </div>
            <div class="field">
              <label class="field-label" for="dist-owner">sourceOwnerId（下发人）</label>
              <input id="dist-owner" v-model="distSourceOwnerId" class="field-input" type="number" min="1" required placeholder="boss=101" />
            </div>
          </div>
          <div class="field">
            <label class="field-label" for="dist-targets">targetUserIds（逗号分隔）</label>
            <input id="dist-targets" v-model="distTargetIds" class="field-input" type="text" required placeholder="下级=103" />
          </div>
          <label class="checkbox-label">
            <input v-model="distWithCopy" type="checkbox" />
            同时复制副本文档（withCopy）
          </label>
          <div class="form-actions">
            <button type="submit" class="btn btn-primary" :disabled="distBusy">
              {{ distBusy ? '提交中...' : '发起下发' }}
            </button>
          </div>
        </form>

        <div class="divider"></div>

        <h3 class="sub-title">ACL 到期回收</h3>
        <p class="panel-desc">POST /api/documents/acl/expire：把已过期 ACTIVE 授权批量置 EXPIRED 并逐条写 ACL_EXPIRE 审计。</p>
        <div v-if="expireError" class="error-banner" role="alert">
          <span v-if="expireError.code" class="error-code font-mono">{{ expireError.code }}</span>
          <span>{{ expireError.message }}</span>
        </div>
        <div v-if="expireResult" class="success-banner" role="status">
          已回收过期授权：expiredCount=<span class="font-mono">{{ expireResult.expiredCount }}</span>
        </div>
        <div class="form-actions">
          <button type="button" class="btn" :disabled="expireBusy" @click="handleExpire">
            {{ expireBusy ? '执行中...' : '触发 ACL 到期回收' }}
          </button>
        </div>
      </section>
    </div>

    <section class="card panel" aria-labelledby="mine-title">
      <h2 id="mine-title" class="panel-title">我的下发</h2>
      <p class="panel-desc">
        GET /api/distributions/mine：box 留空查我收到的，填 sent 查我发出的；接收/拒绝需接收人 userId，撤回需下发人 userId。
      </p>

      <div v-if="mineError" class="error-banner" role="alert">
        <span v-if="mineError.code" class="error-code font-mono">{{ mineError.code }}</span>
        <span>{{ mineError.message }}</span>
      </div>
      <div v-if="actionError" class="error-banner" role="alert">
        <span v-if="actionError.code" class="error-code font-mono">{{ actionError.code }}</span>
        <span>{{ actionError.message }}</span>
      </div>
      <div v-if="actionResult" class="success-banner" role="status">{{ actionResult }}</div>

      <form class="query-bar" @submit.prevent="loadMine">
        <div class="field">
          <label class="field-label" for="mine-user">userId</label>
          <input id="mine-user" v-model="mineUserId" class="field-input field-input--compact" type="number" min="1" required placeholder="如 103" />
        </div>
        <div class="field">
          <label class="field-label" for="mine-box">box</label>
          <select id="mine-box" v-model="mineBox" class="field-input field-input--compact">
            <option value="">收到（默认）</option>
            <option value="sent">发出（sent）</option>
          </select>
        </div>
        <div class="field">
          <label class="field-label" for="action-user">操作人 userId</label>
          <input id="action-user" v-model="actionUserId" class="field-input field-input--compact" type="number" min="1" placeholder="接收人/下发人" />
        </div>
        <button type="submit" class="btn" :disabled="mineLoading">
          {{ mineLoading ? '查询中...' : '查询列表' }}
        </button>
      </form>

      <p v-if="!mineLoading && !mineItems.length" class="empty-hint">暂无下发记录，填写 userId 后点击查询。</p>
      <div v-else class="table-scroll">
        <table class="dense-table">
          <thead>
            <tr>
              <th scope="col">id</th>
              <th scope="col">documentId</th>
              <th scope="col">sourceOwnerId</th>
              <th scope="col">targetUserId</th>
              <th scope="col">direction</th>
              <th scope="col">withCopy</th>
              <th scope="col">copyDocumentId</th>
              <th scope="col">aclId</th>
              <th scope="col">status</th>
              <th scope="col">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="item in mineItems" :key="item.id">
              <td class="font-mono">{{ item.id }}</td>
              <td class="font-mono">{{ item.documentId }}</td>
              <td class="font-mono">{{ item.sourceOwnerId }}</td>
              <td class="font-mono">{{ item.targetUserId }}</td>
              <td class="font-mono">{{ item.direction }}</td>
              <td class="font-mono">{{ item.withCopy ? 'true' : 'false' }}</td>
              <td class="font-mono">{{ item.copyDocumentId ?? '—' }}</td>
              <td class="font-mono">{{ item.aclId ?? '—' }}</td>
              <td><span class="status-badge">{{ item.status }}</span></td>
              <td class="row-actions">
                <template v-if="item.status === 'PENDING'">
                  <button type="button" class="link-button" :disabled="actionBusy" @click="handleAction('accept', item)">接收</button>
                  <button type="button" class="link-button" :disabled="actionBusy" @click="handleAction('reject', item)">拒绝</button>
                </template>
                <button
                  v-else-if="item.status === 'ACCEPTED'"
                  type="button"
                  class="link-button"
                  :disabled="actionBusy"
                  @click="handleAction('revoke', item)"
                >
                  撤销
                </button>
                <span v-else class="form-hint">已结束</span>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </section>
  </section>
</template>

<style scoped>
.documents-view {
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
.panel-desc,
.empty-hint,
.form-hint {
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

.sub-title {
  color: var(--color-text);
  font-size: 14px;
  font-weight: 600;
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

.field-input--compact {
  width: 180px;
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

.query-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-end;
  gap: 12px;
}

.error-banner,
.success-banner {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  padding: 10px 12px;
  border-radius: var(--radius-md);
  font-size: 13px;
  line-height: 1.45;
}

.error-banner {
  border: 1px solid rgba(220, 38, 38, 0.28);
  background: var(--color-danger-soft);
  color: var(--color-danger);
}

.success-banner {
  border: 1px solid rgba(22, 163, 74, 0.28);
  background: rgba(22, 163, 74, 0.08);
  color: var(--color-success);
}

.error-code {
  flex-shrink: 0;
  padding: 1px 6px;
  border-radius: 4px;
  background: rgba(220, 38, 38, 0.14);
  font-size: 12px;
  font-weight: 600;
}

.view-result {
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

.meta-item--wide {
  grid-column: 1 / -1;
}

.payload-text {
  max-height: 140px;
  overflow: auto;
  white-space: pre-wrap;
}

.table-scroll {
  overflow-x: auto;
}

.dense-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 12px;
}

.dense-table th,
.dense-table td {
  padding: 6px 8px;
  border-bottom: 1px solid var(--color-border);
  text-align: left;
  white-space: nowrap;
}

.dense-table th {
  color: var(--color-text-muted);
  font-size: 11px;
  font-weight: 600;
  background: var(--color-background);
}

.dense-table tbody tr:hover {
  background: #f8fafc;
}

.status-badge {
  display: inline-block;
  padding: 2px 8px;
  border: 1px solid var(--color-border-strong);
  border-radius: var(--radius-md);
  color: var(--color-text-secondary);
  font-size: 11px;
  font-family: var(--font-mono);
}

.row-actions {
  display: flex;
  gap: 10px;
}

.link-button {
  padding: 0;
  border: 0;
  background: transparent;
  color: var(--color-primary);
  font-size: 12px;
  font-weight: 500;
}

.link-button:hover:not(:disabled) {
  text-decoration: underline;
}

.link-button:disabled {
  color: var(--color-text-muted);
  cursor: not-allowed;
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

  .field-input--compact {
    width: 100%;
  }

  .panel {
    padding: 16px;
  }
}
</style>
