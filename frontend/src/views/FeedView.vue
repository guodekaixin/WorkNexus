<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import {
  createComment,
  createPost,
  getPost,
  getPosts,
  getTopics,
  likePost,
  unlikePost,
} from '../api/forum'
import BaseSelect from '../components/ui/BaseSelect.vue'

const router = useRouter()

const TIER_LABELS = { TOP: '顶级', UPPER: '上级', LOWER: '下级' }
const VISIBILITY_LABELS = {
  COMPANY: '全员可见',
  DEPT: '本部门树可见',
  PRIVATE: '仅自己可见',
}
const VISIBILITY_OPTIONS = [
  { value: 'COMPANY', label: '全员可见' },
  { value: 'DEPT', label: '本部门树可见' },
  { value: 'PRIVATE', label: '仅自己可见' },
]
const COMMENT_MAX_LENGTH = 2000

function describeError(cause) {
  const code = cause && cause.code !== undefined && cause.code !== null ? String(cause.code) : ''
  const message = (cause && cause.message) || '请求失败，请稍后重试'
  return { code, message }
}

function validationError(message) {
  return { code: 'VALIDATION', message }
}

function isAuthError(cause) {
  return Boolean(cause && cause.status === 401)
}

function tierText(tier) {
  return TIER_LABELS[tier] || tier || '-'
}

function visibilityText(visibility) {
  return VISIBILITY_LABELS[visibility] || visibility || '-'
}

function formatTime(value) {
  if (value === null || value === undefined || value === '') return '-'
  const text = String(value).replace('T', ' ')
  const match = text.match(/^(\d{4})-(\d{2})-(\d{2})[ ](\d{2}):(\d{2})/)
  if (match) return `${match[2]}-${match[3]} ${match[4]}:${match[5]}`
  return text.replace(/\.\d+$/, '')
}

// Topics and filters
const topics = ref([])
const topicOptions = computed(() => [
  { value: '', label: '不选话题' },
  ...topics.value.map((topic) => ({ value: topic.id, label: topic.name })),
])
const topicsError = ref(null)
const activeTopicId = ref(null)
const keywordInput = ref('')
const appliedKeyword = ref('')

async function loadTopics() {
  topicsError.value = null
  try {
    const data = await getTopics()
    topics.value = Array.isArray(data) ? data : []
  } catch (cause) {
    topics.value = []
    if (!isAuthError(cause)) topicsError.value = describeError(cause)
  }
}

// Posts list
const posts = ref([])
const postsLoading = ref(false)
const postsLoaded = ref(false)
const listError = ref(null)
const actionError = ref(null)
let postsRequestId = 0

async function loadPosts() {
  const requestId = ++postsRequestId
  postsLoading.value = true
  listError.value = null
  actionError.value = null
  try {
    const params = { page: 1, size: 20 }
    if (activeTopicId.value !== null) params.topicId = activeTopicId.value
    if (appliedKeyword.value) params.q = appliedKeyword.value
    const data = await getPosts(params)
    if (requestId !== postsRequestId) return
    posts.value = data && Array.isArray(data.items) ? data.items : []
    postsLoaded.value = true
  } catch (cause) {
    if (requestId !== postsRequestId) return
    posts.value = []
    postsLoaded.value = true
    if (!isAuthError(cause)) listError.value = describeError(cause)
  } finally {
    if (requestId === postsRequestId) postsLoading.value = false
  }
}

function selectTopic(topicId) {
  if (activeTopicId.value === topicId) return
  activeTopicId.value = topicId
  loadPosts()
}

function handleSearch() {
  appliedKeyword.value = keywordInput.value.trim()
  loadPosts()
}

// Create post
const form = reactive({
  topicId: '',
  title: '',
  content: '',
  visibility: 'COMPANY',
})
const createBusy = ref(false)
const createError = ref(null)

async function handleCreate() {
  if (createBusy.value) return
  createError.value = null

  const title = form.title.trim()
  const content = form.content.trim()
  if (!title) {
    createError.value = validationError('标题不能为空')
    return
  }
  if (title.length > 200) {
    createError.value = validationError('标题长度不能超过 200 个字符')
    return
  }
  if (!content) {
    createError.value = validationError('正文不能为空')
    return
  }

  const payload = { title, content, visibility: form.visibility }
  if (form.topicId !== '' && form.topicId !== null && form.topicId !== undefined) {
    payload.topicId = Number(form.topicId)
  }

  createBusy.value = true
  try {
    const created = await createPost(payload)
    form.topicId = ''
    form.title = ''
    form.content = ''
    form.visibility = 'COMPANY'
    await loadPosts()
    if (created && created.id !== undefined && created.id !== null) {
      posts.value = [created, ...posts.value.filter((item) => item.id !== created.id)]
      postsLoaded.value = true
    }
    loadTopics()
  } catch (cause) {
    createError.value = describeError(cause)
  } finally {
    createBusy.value = false
  }
}

// Likes
const likeBusyIds = ref(new Set())

function isLikeBusy(postId) {
  return likeBusyIds.value.has(postId)
}

function setLikeBusy(postId, busy) {
  const next = new Set(likeBusyIds.value)
  if (busy) next.add(postId)
  else next.delete(postId)
  likeBusyIds.value = next
}

async function handleToggleLike(post) {
  if (!post || isLikeBusy(post.id)) return
  actionError.value = null
  setLikeBusy(post.id, true)
  try {
    const result = post.likedByMe ? await unlikePost(post.id) : await likePost(post.id)
    if (result) {
      post.likedByMe = Boolean(result.liked)
      if (result.likeCount !== undefined && result.likeCount !== null) {
        post.likeCount = result.likeCount
      }
    }
  } catch (cause) {
    actionError.value = describeError(cause)
  } finally {
    setLikeBusy(post.id, false)
  }
}

// Comments
const expandedIds = ref(new Set())
const commentStates = reactive({})

function isExpanded(postId) {
  return expandedIds.value.has(postId)
}

function ensureCommentState(postId) {
  if (!commentStates[postId]) {
    commentStates[postId] = {
      loading: false,
      loaded: false,
      error: null,
      items: [],
      input: '',
      sending: false,
      submitError: null,
    }
  }
  return commentStates[postId]
}

async function loadComments(post, state) {
  state.loading = true
  state.error = null
  try {
    const detail = await getPost(post.id)
    state.items = detail && Array.isArray(detail.comments) ? detail.comments : []
    state.loaded = true
    if (detail && detail.commentCount !== undefined && detail.commentCount !== null) {
      post.commentCount = detail.commentCount
    }
  } catch (cause) {
    if (!isAuthError(cause)) state.error = describeError(cause)
  } finally {
    state.loading = false
  }
}

async function toggleComments(post) {
  if (!post) return
  if (expandedIds.value.has(post.id)) {
    const next = new Set(expandedIds.value)
    next.delete(post.id)
    expandedIds.value = next
    return
  }
  const next = new Set(expandedIds.value)
  next.add(post.id)
  expandedIds.value = next
  const state = ensureCommentState(post.id)
  if (!state.loaded && !state.loading) {
    await loadComments(post, state)
  }
}

async function handleSendComment(post) {
  if (!post) return
  const state = ensureCommentState(post.id)
  if (state.sending) return
  state.submitError = null

  const raw = state.input
  if (!raw.trim()) {
    state.submitError = validationError('评论内容不能为空')
    return
  }
  if (raw.length > COMMENT_MAX_LENGTH) {
    state.submitError = validationError('评论内容不能超过 2000 个字符')
    return
  }

  state.sending = true
  try {
    const created = await createComment(post.id, { content: raw.trim() })
    if (created) {
      state.items = [...state.items, created]
    }
    state.loaded = true
    post.commentCount = (Number(post.commentCount) || 0) + 1
    state.input = ''
  } catch (cause) {
    state.submitError = describeError(cause)
  } finally {
    state.sending = false
  }
}

const assistantPrompt = ref('')

function handleAssistantSubmit() {
  const q = assistantPrompt.value.trim()
  if (!q) return
  router.push({ path: '/assistant-hub', query: { q } })
}

onMounted(() => {
  loadTopics()
  loadPosts()
})
</script>

<template>
  <section class="feed-view">
    <header class="page-header">
      <h1 class="page-title">动态</h1>
      <p class="page-subtitle">分享进展、发起讨论，@ 同事可提醒对方查看</p>
    </header>

    <div class="feed-layout">
      <div class="feed-main">
        <section class="card panel assistant-bar" aria-label="让助手帮你处理">
          <div class="assistant-bar-head">
            <h2 class="panel-title">让助手帮你处理</h2>
            <p class="panel-desc">输入一句话，交给智能体助手整理、分类并给出可确认的结果</p>
          </div>
          <div class="row assistant-bar-row">
            <input
              v-model="assistantPrompt"
              class="field-input assistant-bar-input"
              type="text"
              placeholder="例如：帮我整理这份周报里的待办事项"
              aria-label="交给助手处理的内容"
              @keydown.enter.prevent="handleAssistantSubmit"
            />
            <button
              type="button"
              class="btn btn-primary"
              :disabled="!assistantPrompt.trim()"
              @click="handleAssistantSubmit"
            >
              交给助手
            </button>
          </div>
        </section>

        <section class="card panel" aria-labelledby="feed-compose-title">
          <div class="panel-head">
            <div>
              <h2 id="feed-compose-title" class="panel-title">发布动态</h2>
              <p class="panel-desc">选择话题与可见范围，发布到团队动态流</p>
            </div>
          </div>

          <div v-if="createError" class="error-banner state-error" role="alert">
            <span v-if="createError.code" class="error-code font-mono">{{ createError.code }}</span>
            <span>{{ createError.message }}</span>
          </div>

          <form class="stack-form" @submit.prevent="handleCreate">
            <div class="field">
              <label class="field-label" for="feed-topic">话题</label>
              <BaseSelect
                id="feed-topic"
                v-model="form.topicId"
                :options="topicOptions"
                placeholder="不选话题"
              />
            </div>
            <div class="field">
              <label class="field-label" for="feed-title">标题</label>
              <input
                id="feed-title"
                v-model="form.title"
                class="field-input"
                type="text"
                maxlength="200"
                required
              />
            </div>
            <div class="field">
              <label class="field-label" for="feed-content">正文</label>
              <textarea
                id="feed-content"
                v-model="form.content"
                class="field-input field-textarea"
                rows="4"
                required
              ></textarea>
            </div>
            <fieldset class="visibility-fieldset">
              <legend class="field-label">可见范围</legend>
              <div class="radio-row">
                <label v-for="option in VISIBILITY_OPTIONS" :key="option.value" class="radio-item">
                  <input
                    v-model="form.visibility"
                    type="radio"
                    name="feed-visibility"
                    :value="option.value"
                  />
                  <span><span class="font-mono">{{ option.value }}</span> {{ option.label }}</span>
                </label>
              </div>
            </fieldset>
            <div class="form-actions">
              <button type="submit" class="btn btn-primary" :disabled="createBusy">
                {{ createBusy ? '发布中...' : '发布' }}
              </button>
            </div>
          </form>
        </section>

        <section class="card panel filter-panel" aria-label="筛选动态">
          <div class="chip-row">
            <button
              type="button"
              class="chip"
              :class="{ 'is-active': activeTopicId === null }"
              :aria-pressed="activeTopicId === null"
              @click="selectTopic(null)"
            >
              全部
            </button>
            <button
              v-for="topic in topics"
              :key="topic.id"
              type="button"
              class="chip"
              :class="{ 'is-active': activeTopicId === topic.id }"
              :aria-pressed="activeTopicId === topic.id"
              @click="selectTopic(topic.id)"
            >
              {{ topic.name }}
              <span class="chip-count font-mono">{{ topic.postCount }}</span>
            </button>
          </div>
          <div class="search-row">
            <input
              v-model="keywordInput"
              class="field-input"
              type="search"
              placeholder="搜索标题或正文"
              aria-label="搜索动态关键词"
              @keydown.enter.prevent="handleSearch"
            />
            <button type="button" class="btn" @click="handleSearch">搜索</button>
          </div>
        </section>

        <section class="feed-list" aria-label="动态列表">
          <div v-if="listError" class="error-banner state-error" role="alert">
            <span v-if="listError.code" class="error-code font-mono">{{ listError.code }}</span>
            <span>{{ listError.message }}</span>
          </div>
          <div v-if="actionError" class="error-banner state-error" role="alert">
            <span v-if="actionError.code" class="error-code font-mono">{{ actionError.code }}</span>
            <span>{{ actionError.message }}</span>
          </div>

          <p v-if="postsLoading" class="card loading-hint state-loading">加载中...</p>
          <template v-else>
            <p v-if="!posts.length" class="card empty-card state-empty">还没有动态，发布第一条吧</p>
            <article v-for="post in posts" :key="post.id" class="card post-card">
              <header class="post-head">
                <div class="post-meta">
                  <span class="post-author">{{ post.authorName || '-' }}</span>
                  <span
                    class="tier-badge"
                    :class="`tier--${(post.authorTier || '').toLowerCase()}`"
                  >
                    {{ tierText(post.authorTier) }}
                  </span>
                  <span v-if="post.topicName" class="topic-tag">{{ post.topicName }}</span>
                  <span class="visibility-badge">{{ visibilityText(post.visibility) }}</span>
                </div>
                <time class="post-time font-mono">{{ formatTime(post.createdAt) }}</time>
              </header>

              <h3 class="post-title">{{ post.title }}</h3>
              <p class="post-excerpt">{{ post.excerpt }}</p>

              <footer class="post-actions">
                <button
                  type="button"
                  class="action-btn"
                  :class="{ 'is-liked': post.likedByMe }"
                  :aria-pressed="Boolean(post.likedByMe)"
                  :disabled="isLikeBusy(post.id)"
                  @click="handleToggleLike(post)"
                >
                  {{ post.likedByMe ? '已赞' : '点赞' }}
                  <span class="font-mono">{{ post.likeCount }}</span>
                </button>
                <button
                  type="button"
                  class="action-btn"
                  :aria-expanded="isExpanded(post.id)"
                  @click="toggleComments(post)"
                >
                  评论
                  <span class="font-mono">{{ post.commentCount }}</span>
                </button>
              </footer>

              <div v-if="isExpanded(post.id)" class="comments-panel">
                <template v-if="commentStates[post.id]">
                  <div v-if="commentStates[post.id].error" class="error-banner state-error" role="alert">
                    <span v-if="commentStates[post.id].error.code" class="error-code font-mono">
                      {{ commentStates[post.id].error.code }}
                    </span>
                    <span>{{ commentStates[post.id].error.message }}</span>
                  </div>
                  <p v-if="commentStates[post.id].loading" class="empty-hint">加载中...</p>
                  <template v-else>
                    <p
                      v-if="!commentStates[post.id].items.length && !commentStates[post.id].error"
                      class="empty-hint"
                    >
                      暂无评论
                    </p>
                    <ul v-else-if="commentStates[post.id].items.length" class="comment-list">
                      <li
                        v-for="comment in commentStates[post.id].items"
                        :key="comment.id"
                        class="comment-row"
                      >
                        <span class="comment-author">{{ comment.authorName || '-' }}</span>
                        <span class="comment-tier">({{ tierText(comment.authorTier) }})</span>
                        <span class="comment-content">{{ comment.content }}</span>
                        <time class="comment-time font-mono">{{ formatTime(comment.createdAt) }}</time>
                      </li>
                    </ul>
                  </template>

                  <div
                    v-if="commentStates[post.id].submitError"
                    class="error-banner state-error"
                    role="alert"
                  >
                    <span
                      v-if="commentStates[post.id].submitError.code"
                      class="error-code font-mono"
                    >
                      {{ commentStates[post.id].submitError.code }}
                    </span>
                    <span>{{ commentStates[post.id].submitError.message }}</span>
                  </div>

                  <div class="comment-compose">
                    <textarea
                      v-model="commentStates[post.id].input"
                      class="field-input comment-input"
                      rows="2"
                      placeholder="输入 @用户名 可提醒同事"
                      aria-label="评论内容"
                    ></textarea>
                    <button
                      type="button"
                      class="btn btn-primary"
                      :disabled="commentStates[post.id].sending"
                      @click="handleSendComment(post)"
                    >
                      {{ commentStates[post.id].sending ? '发送中...' : '发送' }}
                    </button>
                  </div>
                </template>
              </div>
            </article>
          </template>
        </section>
      </div>

      <aside class="feed-side">
        <section class="card panel" aria-labelledby="feed-topics-title">
          <h2 id="feed-topics-title" class="panel-title">话题概览</h2>
          <div v-if="topicsError" class="error-banner state-error" role="alert">
            <span v-if="topicsError.code" class="error-code font-mono">{{ topicsError.code }}</span>
            <span>{{ topicsError.message }}</span>
          </div>
          <p v-if="!topics.length && !topicsError" class="empty-hint">暂无话题</p>
          <ul v-else-if="topics.length" class="topic-list">
            <li v-for="topic in topics" :key="topic.id">
              <button
                type="button"
                class="topic-overview-item"
                :class="{ 'is-active': activeTopicId === topic.id }"
                @click="selectTopic(topic.id)"
              >
                <span class="topic-overview-head">
                  <span class="topic-overview-name">{{ topic.name }}</span>
                  <span class="topic-overview-count font-mono">{{ topic.postCount }}</span>
                </span>
                <span class="topic-overview-desc">{{ topic.description || '暂无描述' }}</span>
              </button>
            </li>
          </ul>
        </section>

        <section class="card panel" aria-labelledby="feed-notice-title">
          <h2 id="feed-notice-title" class="panel-title">发布须知</h2>
          <ul class="notice-list">
            <li><strong>COMPANY 全员可见</strong>：所有登录同事均可见。</li>
            <li><strong>DEPT 本部门树可见</strong>：仅本部门及下级部门同事可见。</li>
            <li><strong>PRIVATE 仅自己可见</strong>：只有作者本人可见。</li>
            <li>评论中输入 @用户名 会向被提及的同事写入一条通知。</li>
          </ul>
        </section>
      </aside>
    </div>
  </section>
</template>

<style scoped>
.feed-view {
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
.empty-hint {
  color: var(--color-text-muted);
  font-size: 12px;
  line-height: 1.5;
}

.feed-layout {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(260px, 320px);
  gap: 20px;
  align-items: start;
}

.feed-main,
.feed-side {
  display: flex;
  flex-direction: column;
  gap: 20px;
  min-width: 0;
}

.panel {
  display: flex;
  flex-direction: column;
  gap: 14px;
  padding: 20px;
  min-width: 0;
}

.panel-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
}

.assistant-bar {
  gap: 10px;
}

.assistant-bar-head {
  display: flex;
  flex-direction: column;
  gap: 4px;
  min-width: 0;
}

.assistant-bar-row {
  gap: 8px;
}

.assistant-bar-input {
  flex: 1;
  min-width: 0;
}

.assistant-bar-row .btn {
  flex-shrink: 0;
}

.panel-title {
  color: var(--color-text);
  font-size: 16px;
  font-weight: 700;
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

.field-input:hover {
  border-color: var(--color-text-muted);
}

.field-input:focus-visible {
  outline: var(--focus-ring-width) solid var(--focus-ring-color);
  outline-offset: var(--focus-ring-offset);
  border-color: var(--color-primary);
}

.field-textarea {
  min-height: 96px;
  resize: vertical;
}

.visibility-fieldset {
  display: flex;
  flex-direction: column;
  gap: 6px;
  margin: 0;
  padding: 0;
  border: 0;
  min-width: 0;
}

.visibility-fieldset legend {
  padding: 0;
  margin-bottom: 6px;
}

.radio-row {
  display: flex;
  flex-wrap: wrap;
  gap: 10px 16px;
}

.radio-item {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  color: var(--color-text-secondary);
  font-size: 13px;
  cursor: pointer;
}

.radio-item input {
  accent-color: var(--color-primary);
}

.form-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 12px;
}

.btn:disabled,
.action-btn:disabled {
  opacity: 0.6;
  cursor: not-allowed;
}

.filter-panel {
  gap: 12px;
}

.chip-row {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.chip {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  min-height: 30px;
  padding: 0 10px;
  border: 1px solid var(--color-border-strong);
  border-radius: 999px;
  background: var(--color-card);
  color: var(--color-text-secondary);
  font-size: 12px;
  transition:
    background-color var(--transition-base),
    border-color var(--transition-base),
    color var(--transition-base);
}

.chip:hover {
  border-color: var(--color-text-muted);
}

.chip.is-active {
  border-color: var(--color-primary);
  background: var(--color-accent-soft);
  color: var(--color-primary);
  font-weight: 600;
}

.chip-count {
  font-size: 11px;
  opacity: 0.8;
}

.search-row {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}

.search-row .field-input {
  flex: 1;
  min-width: 0;
}

.search-row .btn {
  flex-shrink: 0;
}

.feed-list {
  display: flex;
  flex-direction: column;
  gap: 12px;
  min-width: 0;
}

.loading-hint,
.empty-card {
  padding: 20px 16px;
  color: var(--color-text-muted);
  font-size: 13px;
  text-align: center;
}

.post-card {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 16px 18px;
  min-width: 0;
}

.post-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px 12px;
}

.post-meta {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px 8px;
  min-width: 0;
}

.post-author {
  color: var(--color-text);
  font-size: 13px;
  font-weight: 600;
  overflow-wrap: anywhere;
}

.tier-badge,
.visibility-badge,
.topic-tag {
  display: inline-flex;
  align-items: center;
  padding: 1px 8px;
  border-radius: 999px;
  font-size: 11px;
  font-weight: 600;
  line-height: 1.6;
  white-space: nowrap;
}

.tier-badge {
  background: #f1f5f9;
  color: var(--color-text-secondary);
}

.tier-badge.tier--top {
  background: rgba(220, 38, 38, 0.1);
  color: var(--color-danger);
}

.tier-badge.tier--upper {
  background: rgba(217, 119, 6, 0.12);
  color: var(--color-warning);
}

.tier-badge.tier--lower {
  background: rgba(22, 163, 74, 0.12);
  color: var(--color-success);
}

.topic-tag {
  background: var(--color-accent-soft);
  color: var(--color-primary);
}

.visibility-badge {
  background: var(--color-background);
  color: var(--color-text-muted);
  border: 1px solid var(--color-border);
}

.post-time {
  color: var(--color-text-muted);
  font-size: 12px;
  white-space: nowrap;
}

.post-title {
  color: var(--color-text);
  font-size: 15px;
  font-weight: 600;
  line-height: 1.4;
  overflow-wrap: anywhere;
}

.post-excerpt {
  color: var(--color-text-secondary);
  font-size: 13px;
  line-height: 1.6;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}

.post-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  padding-top: 8px;
  border-top: 1px solid var(--color-border);
}

.action-btn {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  min-height: 30px;
  padding: 0 10px;
  border: 1px solid var(--color-border);
  border-radius: var(--radius-md);
  background: var(--color-card);
  color: var(--color-text-secondary);
  font-size: 12px;
  transition:
    background-color var(--transition-base),
    border-color var(--transition-base),
    color var(--transition-base);
}

.action-btn:hover {
  background: #f1f5f9;
  border-color: var(--color-border-strong);
}

.action-btn.is-liked {
  border-color: var(--color-primary);
  background: var(--color-accent-soft);
  color: var(--color-primary);
  font-weight: 600;
}

.comments-panel {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding-top: 10px;
  border-top: 1px solid var(--color-border);
  min-width: 0;
}

.comment-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin: 0;
  padding: 0;
  list-style: none;
}

.comment-row {
  padding: 8px 10px;
  border-radius: var(--radius-md);
  background: var(--color-background);
  color: var(--color-text-secondary);
  font-size: 12px;
  line-height: 1.55;
  overflow-wrap: anywhere;
}

.comment-author {
  color: var(--color-text);
  font-weight: 600;
}

.comment-tier {
  margin: 0 4px 0 2px;
  color: var(--color-text-muted);
}

.comment-content {
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}

.comment-time {
  display: inline-block;
  margin-left: 6px;
  color: var(--color-text-muted);
  font-size: 11px;
  white-space: nowrap;
}

.comment-compose {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  min-width: 0;
}

.comment-input {
  flex: 1;
  min-width: 0;
  min-height: 60px;
  resize: vertical;
}

.comment-compose .btn {
  flex-shrink: 0;
}

.topic-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin: 0;
  padding: 0;
  list-style: none;
}

.topic-overview-item {
  display: flex;
  flex-direction: column;
  gap: 4px;
  width: 100%;
  padding: 10px 12px;
  border: 1px solid var(--color-border);
  border-radius: var(--radius-md);
  background: var(--color-background);
  color: var(--color-text);
  text-align: left;
  transition:
    background-color var(--transition-base),
    border-color var(--transition-base);
}

.topic-overview-item:hover {
  border-color: var(--color-accent);
}

.topic-overview-item.is-active {
  border-color: var(--color-primary);
  background: var(--color-accent-soft);
}

.topic-overview-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  min-width: 0;
}

.topic-overview-name {
  color: var(--color-text);
  font-size: 13px;
  font-weight: 600;
  overflow-wrap: anywhere;
}

.topic-overview-count {
  color: var(--color-text-muted);
  font-size: 12px;
  flex-shrink: 0;
}

.topic-overview-desc {
  color: var(--color-text-muted);
  font-size: 12px;
  line-height: 1.45;
  overflow-wrap: anywhere;
}

.notice-list {
  display: flex;
  flex-direction: column;
  gap: 6px;
  margin: 0;
  padding-left: 18px;
  color: var(--color-text-secondary);
  font-size: 12px;
  line-height: 1.55;
}

.notice-list li {
  overflow-wrap: anywhere;
}

.notice-list strong {
  color: var(--color-text);
}

.error-banner {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  min-width: 0;
  padding: 10px 12px;
  border: 1px solid rgba(220, 38, 38, 0.28);
  border-radius: var(--radius-md);
  background: var(--color-danger-soft);
  color: var(--color-danger);
  font-size: 13px;
  line-height: 1.45;
  overflow-wrap: anywhere;
}

.error-banner span {
  min-width: 0;
  overflow-wrap: anywhere;
}

.error-code {
  flex-shrink: 0;
  padding: 1px 6px;
  border-radius: 4px;
  background: rgba(220, 38, 38, 0.14);
  font-size: 12px;
  font-weight: 600;
}

.font-mono {
  font-family: var(--font-mono);
}

@media (max-width: 1023px) {
  .feed-layout {
    grid-template-columns: minmax(0, 1fr);
  }
}

@media (max-width: 639px) {
  .panel {
    padding: 16px;
  }

  .post-card {
    padding: 14px;
  }

  .comment-compose {
    flex-direction: column;
    align-items: stretch;
  }

  .comment-compose .btn {
    width: 100%;
  }
}
</style>
