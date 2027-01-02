<script setup>
import { computed, onMounted, ref } from 'vue'
import { authStore } from '../stores/auth'
import { getFullPhone, getProfile, getProfileViews } from '../api/me'
import {
  getCategories, createCategory, deleteCategory,
  getTags, createTag, deleteTag,
  getDatasetSummary, freezeHoldout, unfreezeHoldout,
} from '../api/consoleContent'
import BaseSelect from '../components/ui/BaseSelect.vue'

const TIER_LABELS = { TOP: '顶级', UPPER: '上级', LOWER: '下级' }
const TAG_TYPE_LABELS = { TIME: '时间', DEPT: '部门', PROJECT: '项目', SECRECY: '保密' }
const DATA_SCOPE_LABELS = { SELF: '本人', DEPT: '本部门', DEPT_TREE: '部门及下级', ALL: '全部' }
const ROLE_LABELS = {
  CEO: '顶级负责人',
  VP: '分管副总',
  DEPT_MANAGER: '部门主管',
  STAFF: '普通员工',
}

function tagTypeText(value) {
  return TAG_TYPE_LABELS[value] || value || '-'
}

function dataScopeText(value) {
  return DATA_SCOPE_LABELS[value] || value || '-'
}

function roleText(roles) {
  if (!Array.isArray(roles) || !roles.length) return '-'
  return roles.map((role) => ROLE_LABELS[role] || role).join('、')
}

const profile = ref(null)
const fullPhone = ref(null)
const views = ref([])
const loading = ref(false)
const error = ref(null)
const notice = ref('')
const phoneBusy = ref(false)

const categories = ref([])
const categoryParentOptions = computed(() => [
  { value: '', label: '作为根分类' },
  ...categories.value.map((cat) => ({ value: String(cat.id), label: cat.name })),
])
const tags = ref([])
const dataset = ref({ total: 0, holdout: 0, frozen: 0, runs: [] })
const categoryName = ref('')
const categoryParent = ref('')
const tagName = ref('')
const adminBusy = ref(false)
const adminError = ref(null)

const isTop = computed(() => Boolean(authStore.user && authStore.user.tier === 'TOP'))

function describeError(cause) {
  return (cause && cause.message) || '请求失败，请稍后重试'
}

function formatTime(value) {
  if (!value) return '-'
  return String(value).replace('T', ' ').replace(/\.\d+$/, '')
}

async function loadMe() {
  loading.value = true
  error.value = null
  try {
    const [me, profileViews] = await Promise.all([getProfile(), getProfileViews(50)])
    profile.value = me || null
    views.value = Array.isArray(profileViews) ? profileViews : []
    if (isTop.value) {
      await loadAdminData()
    }
  } catch (cause) {
    error.value = describeError(cause)
  } finally {
    loading.value = false
  }
}

async function revealPhone() {
  phoneBusy.value = true
  error.value = null
  try {
    const data = await getFullPhone()
    fullPhone.value = (data && data.phone) || null
    notice.value = '完整手机号已解密展示，并已记入审计。'
  } catch (cause) {
    error.value = describeError(cause)
  } finally {
    phoneBusy.value = false
  }
}

async function loadAdminData() {
  try {
    const [catRows, tagRows, datasetRows] = await Promise.all([
      getCategories(), getTags(), getDatasetSummary(),
    ])
    categories.value = Array.isArray(catRows) ? catRows : []
    tags.value = Array.isArray(tagRows) ? tagRows : []
    dataset.value = datasetRows || { total: 0, holdout: 0, frozen: 0, runs: [] }
  } catch (cause) {
    adminError.value = describeError(cause)
  }
}

async function addCategory() {
  if (!categoryName.value.trim()) return
  adminBusy.value = true
  adminError.value = null
  try {
    const payload = { name: categoryName.value.trim() }
    if (categoryParent.value) payload.parentId = Number(categoryParent.value)
    await createCategory(payload)
    categoryName.value = ''
    categoryParent.value = ''
    await loadAdminData()
  } catch (cause) {
    adminError.value = describeError(cause)
  } finally {
    adminBusy.value = false
  }
}

async function removeCategory(id) {
  adminBusy.value = true
  adminError.value = null
  try {
    await deleteCategory(id)
    await loadAdminData()
  } catch (cause) {
    adminError.value = describeError(cause)
  } finally {
    adminBusy.value = false
  }
}

async function addTag() {
  if (!tagName.value.trim()) return
  adminBusy.value = true
  adminError.value = null
  try {
    await createTag({ name: tagName.value.trim() })
    tagName.value = ''
    await loadAdminData()
  } catch (cause) {
    adminError.value = describeError(cause)
  } finally {
    adminBusy.value = false
  }
}

async function removeTag(id) {
  adminBusy.value = true
  adminError.value = null
  try {
    await deleteTag(id)
    await loadAdminData()
  } catch (cause) {
    adminError.value = describeError(cause)
  } finally {
    adminBusy.value = false
  }
}

async function freeze() {
  adminBusy.value = true
  adminError.value = null
  try {
    await freezeHoldout(0.2)
    await loadAdminData()
  } catch (cause) {
    adminError.value = describeError(cause)
  } finally {
    adminBusy.value = false
  }
}

async function unfreeze() {
  adminBusy.value = true
  adminError.value = null
  try {
    await unfreezeHoldout()
    await loadAdminData()
  } catch (cause) {
    adminError.value = describeError(cause)
  } finally {
    adminBusy.value = false
  }
}

onMounted(loadMe)
</script>

<template>
  <div class="page-shell f6-me">
    <header class="page-head">
      <h1 class="page-title">个人中心</h1>
      <p class="page-subtitle">查看本人资料、手机号脱敏与解密记录、谁看过我的信息；顶级账户可在此维护分类标签与评测保留集。</p>
    </header>

    <div v-if="notice" class="f6-notice" role="status">{{ notice }}</div>
    <div v-if="error" class="state-error" role="alert">{{ error }}</div>
    <div v-if="loading" class="state-loading">加载中…</div>

    <template v-else>
      <section class="card ui-card profile-card" v-if="profile">
        <div class="row profile-head">
          <div class="avatar">{{ (profile.realName || profile.username || 'U').slice(0, 1) }}</div>
          <div>
            <h2>{{ profile.realName || profile.username }}</h2>
            <p class="muted">{{ profile.username }} · {{ TIER_LABELS[profile.tier] || profile.tier }} · {{ profile.deptName || '未分配部门' }}</p>
          </div>
          <span class="badge-tier">{{ TIER_LABELS[profile.tier] || profile.tier }}</span>
        </div>
        <div class="profile-fields">
          <div><span class="muted">手机号（脱敏）</span><strong class="mono">{{ fullPhone || profile.phoneMasked || '未登记' }}</strong></div>
          <div><span class="muted">邮箱</span><strong>{{ profile.email || '未登记' }}</strong></div>
          <div><span class="muted">角色</span><strong>{{ roleText(profile.roles) }}</strong></div>
        </div>
        <div class="row" v-if="profile.phoneMasked">
          <button type="button" class="btn btn-ghost" :disabled="phoneBusy" @click="revealPhone">
            {{ phoneBusy ? '解密中…' : '查看完整手机号（留痕）' }}
          </button>
        </div>
      </section>

      <section class="card ui-card list-card">
        <h2>谁看过我的信息</h2>
        <p class="muted card-desc">仅统计带用途声明的跨范围名片查看记录，普通本人访问不计入。</p>
        <div v-if="views.length === 0" class="state-empty">暂无他人查看你名片的记录。</div>
        <div v-else class="f6-table-wrap">
          <table class="f6-table ui-table">
            <thead><tr><th>查看人</th><th>层级</th><th>用途声明</th><th>数据范围</th><th>时间</th></tr></thead>
            <tbody>
              <tr v-for="view in views" :key="view.id">
                <td>{{ view.viewerName || `用户 #${view.viewerId}` }}</td>
                <td>{{ TIER_LABELS[view.viewerTier] || view.viewerTier || '-' }}</td>
                <td>{{ view.purpose || '-' }}</td>
                <td><span class="badge">{{ dataScopeText(view.dataScope) }}</span></td>
                <td class="muted">{{ formatTime(view.viewedAt) }}</td>
              </tr>
            </tbody>
          </table>
        </div>
      </section>

      <template v-if="isTop">
        <div v-if="adminError" class="state-error" role="alert">{{ adminError }}</div>
        <div class="admin-grid">
          <section class="card ui-card list-card">
            <h2>分类树维护</h2>
            <div class="row form-row">
              <input v-model="categoryName" class="f6-input ui-input" type="text" maxlength="64" placeholder="新分类名称" />
              <BaseSelect
                v-model="categoryParent"
                class="form-row-select"
                :options="categoryParentOptions"
                aria-label="父分类"
                placeholder="作为根分类"
              />
              <button type="button" class="btn btn-primary" :disabled="adminBusy" @click="addCategory">新增</button>
            </div>
            <div v-if="categories.length === 0" class="state-empty">暂无分类。</div>
            <ul v-else class="admin-list">
              <li v-for="cat in categories" :key="cat.id">
                <div>
                  <strong>{{ cat.parentId ? `└ ${cat.name}` : cat.name }}</strong>
                  <span class="muted"> · {{ cat.documentCount }} 篇文档</span>
                </div>
                <button type="button" class="btn btn-danger btn-sm" :disabled="adminBusy" @click="removeCategory(cat.id)">删除</button>
              </li>
            </ul>
          </section>

          <section class="card ui-card list-card">
            <h2>标签维护</h2>
            <div class="row form-row">
              <input v-model="tagName" class="f6-input ui-input" type="text" maxlength="64" placeholder="新标签名称" />
              <button type="button" class="btn btn-primary" :disabled="adminBusy" @click="addTag">新增</button>
            </div>
            <div v-if="tags.length === 0" class="state-empty">暂无标签。</div>
            <ul v-else class="admin-list">
              <li v-for="tag in tags" :key="tag.id">
                <div><strong>{{ tag.name }}</strong><span class="muted"> · {{ tagTypeText(tag.type) }} · {{ tag.documentCount }} 篇文档</span></div>
                <button type="button" class="btn btn-danger btn-sm" :disabled="adminBusy" @click="removeTag(tag.id)">删除</button>
              </li>
            </ul>
          </section>
        </div>

        <section class="card ui-card list-card">
          <div class="list-head">
            <h2>评测冻结样本（20%）</h2>
            <div class="row">
              <button type="button" class="btn btn-primary" :disabled="adminBusy" @click="freeze">冻结 20%</button>
              <button type="button" class="btn btn-ghost" :disabled="adminBusy" @click="unfreeze">解除冻结</button>
            </div>
          </div>
          <p class="muted card-desc">冻结样本用于评测验证，常规调参跑批会自动排除，只有选择「仅使用冻结评测样本」跑批时才纳入。</p>
          <div class="dataset-stats">
            <div><span class="muted">样本总数</span><strong>{{ dataset.total || 0 }}</strong></div>
            <div><span class="muted">保留集</span><strong>{{ dataset.holdout || 0 }}</strong></div>
            <div><span class="muted">已冻结</span><strong>{{ dataset.frozen || 0 }}</strong></div>
          </div>
        </section>
      </template>
    </template>
  </div>
</template>

<style scoped>
.f6-me {
  min-width: 0;
}
.profile-card,
.list-card {
  padding: var(--space-4);
}
.profile-head {
  gap: var(--space-3);
  margin-bottom: var(--space-4);
}
.profile-head h2 {
  margin: 0;
  font-size: 18px;
}
.profile-head p {
  margin: 4px 0 0;
  font-size: 12px;
}
.profile-head .badge-tier {
  margin-left: auto;
}
.avatar {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 44px;
  height: 44px;
  border-radius: 50%;
  background: var(--gradient-hero);
  color: var(--color-text-inverse);
  font-size: 18px;
  font-weight: 700;
}
.profile-fields {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: var(--space-3);
  margin-bottom: var(--space-4);
}
.profile-fields > div {
  display: flex;
  flex-direction: column;
  gap: 4px;
  font-size: 13px;
}
.profile-fields .muted {
  font-size: 11px;
}
.list-card h2 {
  margin: 0;
  font-size: 15px;
}
.card-desc {
  margin: 6px 0 var(--space-3);
  font-size: 12px;
}
.f6-table-wrap {
  width: 100%;
  overflow-x: auto;
}
.f6-notice {
  padding: var(--space-3);
  border: 1px solid color-mix(in srgb, var(--color-success) 30%, transparent);
  border-radius: var(--radius-md);
  background: color-mix(in srgb, var(--color-success) 8%, transparent);
  color: var(--color-success);
  font-size: 13px;
}
.admin-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--space-4);
}
.form-row {
  flex-wrap: wrap;
  margin: var(--space-3) 0;
}
.form-row .f6-input {
  flex: 1 1 120px;
}
.form-row .form-row-select {
  flex: 1 1 120px;
  width: auto;
  min-width: 120px;
}
.admin-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin: 0;
  padding: 0;
  list-style: none;
  font-size: 13px;
}
.admin-list li {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-2);
  padding: 8px 10px;
  border: 1px solid var(--color-border);
  border-radius: var(--radius-md);
}
.btn-sm {
  min-height: 28px;
  padding: 0 10px;
  font-size: 12px;
}
.list-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-2);
}
.dataset-stats {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: var(--space-3);
}
.dataset-stats > div {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: var(--space-3);
  border: 1px solid var(--color-border);
  border-radius: var(--radius-md);
  font-size: 13px;
}
.dataset-stats .muted {
  font-size: 11px;
}
@media (max-width: 900px) {
  .admin-grid {
    grid-template-columns: 1fr;
  }
  .profile-fields {
    grid-template-columns: 1fr;
  }
}
</style>
