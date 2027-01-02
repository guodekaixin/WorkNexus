<script setup>
import { computed, onMounted, ref } from 'vue'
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
import { getMyFiles, getSharedWithMe } from '../api/library'
import { authStore } from '../stores/auth'
import BaseSelect from './ui/BaseSelect.vue'

const mineBoxOptions = [
  { value: '', label: '收到（默认）' },
  { value: 'sent', label: '发出（sent）' },
]

const DIST_STATUS_LABELS = {
  PENDING: '待接受',
  ACCEPTED: '已接受',
  REJECTED: '已拒绝',
  REVOKED: '已撤回',
}
const DIST_DIRECTION_LABELS = {
  DOWNWARD: '向下级下发',
  PEER: '同级或跨部门',
}
const DOC_STATUS_LABELS = {
  ACTIVE: '生效中',
  ARCHIVED: '已归档',
  DISABLED: '已停用',
  DELETED: '已删除',
}

function distStatusText(status) {
  return DIST_STATUS_LABELS[status] || status || '—'
}

function distDirectionText(direction) {
  return DIST_DIRECTION_LABELS[direction] || direction || '—'
}

function docStatusText(status) {
  return DOC_STATUS_LABELS[status] || status || '—'
}

const myFiles = ref([])
const documentOptions = computed(() => {
  const list = Array.isArray(myFiles.value) ? myFiles.value : []
  const seen = new Set()
  const options = []
  for (const file of list) {
    if (!file || typeof file !== 'object') continue
    const rawId = file.documentId
    if (rawId === null || rawId === undefined || rawId === '') continue
    const id = String(rawId)
    if (seen.has(id) || parsePositiveInt(id) === null) continue
    seen.add(id)
    const title = typeof file.title === 'string' ? file.title.trim() : ''
    options.push({ value: id, label: title || `文档 #${id}` })
  }
  return options
})
const hasDocumentOptions = computed(() => documentOptions.value.length > 0)

async function loadMyFiles() {
  try {
    // documentId 只出现在共享给我的文档行里；我的文件列表是 file_asset 编号，不能当文档编号用
    const [files, shared] = await Promise.all([getMyFiles(), getSharedWithMe()])
    const merged = []
    if (Array.isArray(shared)) merged.push(...shared)
    if (Array.isArray(files)) merged.push(...files)
    myFiles.value = merged
  } catch {
    myFiles.value = []
  }
}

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
      message: '请填写有效的文档编号、目标用户编号和授权人用户编号（均为正整数）',
    }
    return
  }
  if (expiresAt && !EXPIRES_PATTERN.test(expiresAt)) {
    shareError.value = {
      code: 'VALIDATION',
      message: '到期时间格式不正确，请按 2027-12-31 23:59:59 的格式填写',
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
    viewError.value = { code: 'VALIDATION', message: '请填写有效的文档编号和用户编号（均为正整数）' }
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
      message: '请填写有效的文档编号和下发人用户编号（均为正整数）',
    }
    return
  }
  if (!targetUserIds) {
    distError.value = {
      code: 'VALIDATION',
      message: '接收人编号需填写为正整数，多人用逗号分隔，例如 103,104',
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
    mineError.value = { code: 'VALIDATION', message: '请填写有效的用户编号' }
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
    actionError.value = { code: 'VALIDATION', message: '请填写操作人用户编号（接收或拒绝填接收人编号，撤回填下发人编号）' }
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
  loadMyFiles()
  const currentUserId = authStore.user && authStore.user.userId
  if (currentUserId === undefined || currentUserId === null || currentUserId === '') return
  const value = String(currentUserId)
  if (!shareTargetUserId.value) shareTargetUserId.value = value
  if (!shareGrantedBy.value) shareGrantedBy.value = value
  if (!viewUserId.value) viewUserId.value = value
  if (!distSourceOwnerId.value) distSourceOwnerId.value = value
  if (!mineUserId.value) mineUserId.value = value
  if (!actionUserId.value) actionUserId.value = value
})
</script>

<template>
  <section class="share-panel">
    <div class="two-col">
      <section class="card panel" aria-labelledby="share-title">
        <h2 id="share-title" class="panel-title">文档分享</h2>
        <p class="panel-desc">给指定同事授予只读权限，到期后自动失效，并写入审计记录。</p>

        <div v-if="shareError" class="error-banner" role="alert">
          <span v-if="shareError.code" class="error-code font-mono">{{ shareError.code }}</span>
          <span>{{ shareError.message }}</span>
        </div>
        <div v-if="shareResult" class="success-banner" role="status">
          分享成功，授权编号 <span class="font-mono">{{ shareResult.aclId }}</span>
        </div>

        <form class="stack-form" @submit.prevent="handleShare">
          <div class="field-row">
            <div class="field">
              <label class="field-label" for="share-doc">文档编号</label>
              <template v-if="hasDocumentOptions">
                <BaseSelect
                  id="share-doc"
                  v-model="shareDocId"
                  :options="documentOptions"
                  placeholder="从我的文档中选择"
                />
                <input
                  v-model="shareDocId"
                  class="field-input ui-input"
                  type="number"
                  min="1"
                  aria-label="或手动填写文档编号"
                  placeholder="也可手动填写文档编号"
                />
              </template>
              <input v-else id="share-doc" v-model="shareDocId" class="field-input ui-input" type="number" min="1" required placeholder="例如 3128" />
            </div>
            <div class="field">
              <label class="field-label" for="share-target">目标用户编号</label>
              <input id="share-target" v-model="shareTargetUserId" class="field-input ui-input" type="number" min="1" required placeholder="默认当前登录用户，可改" />
            </div>
          </div>
          <div class="field-row">
            <div class="field">
              <label class="field-label" for="share-granted">授权人用户编号</label>
              <input id="share-granted" v-model="shareGrantedBy" class="field-input ui-input" type="number" min="1" required placeholder="默认当前登录用户，可改" />
            </div>
            <div class="field">
              <label class="field-label" for="share-expires">到期时间（可留空）</label>
              <input id="share-expires" v-model="shareExpiresAt" class="field-input ui-input" type="text" placeholder="留空表示长期有效，格式如 2027-12-31 23:59:59" />
              <p class="form-hint">留空表示长期有效。</p>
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
        <p class="panel-desc">查看某位同事当前是否仍可查看这份文档。</p>

        <div v-if="viewError" class="error-banner" role="alert">
          <span v-if="viewError.code" class="error-code font-mono">{{ viewError.code }}</span>
          <span>{{ viewError.message }}</span>
        </div>
        <div v-if="viewResult" class="view-result" role="status">
          <dl class="meta-grid">
            <div class="meta-item"><dt>文档编号</dt><dd class="font-mono">{{ viewResult.id }}</dd></div>
            <div class="meta-item"><dt>标题</dt><dd>{{ viewResult.title }}</dd></div>
            <div class="meta-item"><dt>文档类型</dt><dd class="font-mono">{{ viewResult.docType ?? '—' }}</dd></div>
            <div class="meta-item"><dt>状态</dt><dd>{{ docStatusText(viewResult.status) }}</dd></div>
            <div class="meta-item"><dt>分类编号</dt><dd class="font-mono">{{ viewResult.categoryId ?? '—' }}</dd></div>
            <div class="meta-item"><dt>数据记录编号</dt><dd class="font-mono">{{ viewResult.dataRecordId ?? '—' }}</dd></div>
            <div class="meta-item"><dt>置信度</dt><dd class="font-mono">{{ viewResult.confidence ?? '—' }}</dd></div>
            <div class="meta-item meta-item--wide"><dt>内容</dt><dd class="font-mono payload-text">{{ viewResult.payload ?? '—' }}</dd></div>
          </dl>
        </div>

        <form class="stack-form" @submit.prevent="handleView">
          <div class="field-row">
            <div class="field">
              <label class="field-label" for="view-doc">文档编号</label>
              <template v-if="hasDocumentOptions">
                <BaseSelect
                  id="view-doc"
                  v-model="viewDocId"
                  :options="documentOptions"
                  placeholder="从我的文档中选择"
                />
                <input
                  v-model="viewDocId"
                  class="field-input ui-input"
                  type="number"
                  min="1"
                  aria-label="或手动填写文档编号"
                  placeholder="也可手动填写文档编号"
                />
              </template>
              <input v-else id="view-doc" v-model="viewDocId" class="field-input ui-input" type="number" min="1" required />
            </div>
            <div class="field">
              <label class="field-label" for="view-user">用户编号</label>
              <input id="view-user" v-model="viewUserId" class="field-input ui-input" type="number" min="1" required placeholder="默认当前登录用户，可改" />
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
        <p class="panel-desc">按组织方向下发给同事；下级不能向上级下发，生成的下发记录需对方接收。</p>

        <div v-if="distError" class="error-banner" role="alert">
          <span v-if="distError.code" class="error-code font-mono">{{ distError.code }}</span>
          <span>{{ distError.message }}</span>
        </div>
        <div v-if="distResult" class="success-banner" role="status">
          下发已创建，下发编号 <span class="font-mono">{{ (distResult.ids || []).join(', ') || '—' }}</span>
        </div>

        <form class="stack-form" @submit.prevent="handleDistribute">
          <div class="field-row">
            <div class="field">
              <label class="field-label" for="dist-doc">文档编号</label>
              <template v-if="hasDocumentOptions">
                <BaseSelect
                  id="dist-doc"
                  v-model="distDocId"
                  :options="documentOptions"
                  placeholder="从我的文档中选择"
                />
                <input
                  v-model="distDocId"
                  class="field-input ui-input"
                  type="number"
                  min="1"
                  aria-label="或手动填写文档编号"
                  placeholder="也可手动填写文档编号"
                />
              </template>
              <input v-else id="dist-doc" v-model="distDocId" class="field-input ui-input" type="number" min="1" required />
            </div>
            <div class="field">
              <label class="field-label" for="dist-owner">下发人用户编号</label>
              <input id="dist-owner" v-model="distSourceOwnerId" class="field-input ui-input" type="number" min="1" required placeholder="默认当前登录用户，可改" />
            </div>
          </div>
          <div class="field">
            <label class="field-label" for="dist-targets">接收人编号（多人用逗号分隔）</label>
            <input id="dist-targets" v-model="distTargetIds" class="field-input ui-input" type="text" required placeholder="例如 103,104" />
            <p class="form-hint">填写接收人用户编号，多人用逗号或空格分隔，例如 103,104。</p>
          </div>
          <label class="checkbox-label">
            <input v-model="distWithCopy" type="checkbox" />
            同时复制副本文档
          </label>
          <div class="form-actions">
            <button type="submit" class="btn btn-primary" :disabled="distBusy">
              {{ distBusy ? '提交中...' : '发起下发' }}
            </button>
          </div>
        </form>

        <div class="divider"></div>

        <h3 class="sub-title">授权到期回收</h3>
        <p class="panel-desc">把已过期的只读授权批量标记为失效，并逐条写入审计记录。</p>
        <div v-if="expireError" class="error-banner" role="alert">
          <span v-if="expireError.code" class="error-code font-mono">{{ expireError.code }}</span>
          <span>{{ expireError.message }}</span>
        </div>
        <div v-if="expireResult" class="success-banner" role="status">
          已回收过期授权，回收数量 <span class="font-mono">{{ expireResult.expiredCount }}</span>
        </div>
        <div class="form-actions">
          <button type="button" class="btn" :disabled="expireBusy" @click="handleExpire">
            {{ expireBusy ? '执行中...' : '执行到期回收' }}
          </button>
        </div>
      </section>
    </div>

    <section class="card panel" aria-labelledby="mine-title">
      <h2 id="mine-title" class="panel-title">我的下发</h2>
      <p class="panel-desc">查询我收到或我发出的下发记录，并在这里接收、拒绝或撤回。</p>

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
          <label class="field-label" for="mine-user">用户编号</label>
          <input id="mine-user" v-model="mineUserId" class="field-input field-input--compact ui-input" type="number" min="1" required placeholder="如 103" />
        </div>
        <div class="field">
          <label class="field-label" for="mine-box">查询范围</label>
          <BaseSelect
            id="mine-box"
            v-model="mineBox"
            class="field-input--compact"
            :options="mineBoxOptions"
            placeholder="收到（默认）"
            compact
          />
        </div>
        <div class="field">
          <label class="field-label" for="action-user">操作人用户编号</label>
          <input id="action-user" v-model="actionUserId" class="field-input field-input--compact ui-input" type="number" min="1" placeholder="默认当前登录用户，可改" />
        </div>
        <button type="submit" class="btn" :disabled="mineLoading">
          {{ mineLoading ? '查询中...' : '查询列表' }}
        </button>
      </form>
      <p class="form-hint">查询范围选默认是查看我收到的下发，选发出是查看我发出的下发。</p>

      <p v-if="!mineLoading && !mineItems.length" class="empty-hint">暂无下发记录，填写用户编号后点击查询即可查看。</p>
      <div v-else class="table-scroll">
        <table class="dense-table ui-table">
          <thead>
            <tr>
              <th scope="col">编号</th>
              <th scope="col">文档编号</th>
              <th scope="col">下发人编号</th>
              <th scope="col">接收人编号</th>
              <th scope="col">下发方向</th>
              <th scope="col">是否复制副本</th>
              <th scope="col">副本文档编号</th>
              <th scope="col">授权编号</th>
              <th scope="col">状态</th>
              <th scope="col">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="item in mineItems" :key="item.id">
              <td class="font-mono">{{ item.id }}</td>
              <td class="font-mono">{{ item.documentId }}</td>
              <td class="font-mono">{{ item.sourceOwnerId }}</td>
              <td class="font-mono">{{ item.targetUserId }}</td>
              <td>{{ distDirectionText(item.direction) }}</td>
              <td>{{ item.withCopy ? '是' : '否' }}</td>
              <td class="font-mono">{{ item.copyDocumentId ?? '—' }}</td>
              <td class="font-mono">{{ item.aclId ?? '—' }}</td>
              <td><span class="status-badge">{{ distStatusText(item.status) }}</span></td>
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
.share-panel {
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
