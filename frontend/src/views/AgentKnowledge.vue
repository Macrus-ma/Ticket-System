<script setup>
import { BookOpen, RefreshCw } from '@lucide/vue'
import { computed, onMounted, reactive, ref } from 'vue'
import { agentKnowledgeApi } from '../api/agentKnowledge'
import { describeRequestError } from '../api/http'
import { formatDateTime } from '../utils/format'

const status = ref(null)
const versions = ref([])
const loading = ref(false)
const busyId = ref('')
const creating = ref(false)
const error = ref('')
const notice = ref('')

const draftForm = reactive({
  mode: 'classpath',
  description: '',
  docKey: 'uploaded-rules.md',
  title: '',
  content: ''
})

const activeVersion = computed(() => status.value?.activeVersion || null)

async function loadAll() {
  loading.value = true
  error.value = ''
  try {
    const [statusData, versionData] = await Promise.all([
      agentKnowledgeApi.status(),
      agentKnowledgeApi.listVersions()
    ])
    status.value = statusData || null
    versions.value = Array.isArray(versionData) ? versionData : []
  } catch (requestError) {
    error.value = describeRequestError(
      requestError,
      '知识库状态加载失败，请确认 Agent 服务已启动并已应用知识库表迁移。'
    )
  } finally {
    loading.value = false
  }
}

async function createDraft() {
  if (creating.value) {
    return
  }
  error.value = ''
  notice.value = ''
  const payload = { description: draftForm.description.trim() || null }
  if (draftForm.mode === 'upload') {
    const content = draftForm.content.trim()
    const docKey = draftForm.docKey.trim()
    if (!docKey) {
      error.value = '请填写文档标识（作为来源文件名）。'
      return
    }
    if (!content) {
      error.value = '请粘贴要导入的 Markdown 文档内容。'
      return
    }
    payload.documents = [
      {
        docKey,
        title: draftForm.title.trim() || null,
        content
      }
    ]
  }
  creating.value = true
  try {
    const created = await agentKnowledgeApi.createDraft(payload)
    notice.value =
      draftForm.mode === 'upload'
        ? `已创建草稿 v${created.versionNo}（${created.chunkCount} 个片段），发布后生效。`
        : `已从 classpath 导入初版草稿 v${created.versionNo}（${created.chunkCount} 个片段），发布后生效。`
    if (draftForm.mode === 'upload') {
      draftForm.content = ''
    }
    await loadAll()
  } catch (requestError) {
    error.value = describeRequestError(requestError, '创建知识库草稿失败，请检查填写内容。')
  } finally {
    creating.value = false
  }
}

async function publishVersion(version) {
  if (busyId.value) {
    return
  }
  busyId.value = `publish-${version.id}`
  error.value = ''
  notice.value = ''
  try {
    const result = await agentKnowledgeApi.publish(version.id)
    notice.value = indexNotice(`版本 v${version.versionNo} 已发布为 active`, result)
    await loadAll()
  } catch (requestError) {
    error.value = describeRequestError(requestError, '发布知识库版本失败，请稍后重试。')
  } finally {
    busyId.value = ''
  }
}

async function rollbackVersion(version) {
  if (busyId.value) {
    return
  }
  if (!window.confirm(`确认回滚到版本 v${version.versionNo}？其他实例会在一个轮询周期内自动切换。`)) {
    return
  }
  busyId.value = `rollback-${version.id}`
  error.value = ''
  notice.value = ''
  try {
    const result = await agentKnowledgeApi.rollback(version.id)
    notice.value = indexNotice(`已回滚到版本 v${version.versionNo}`, result)
    await loadAll()
  } catch (requestError) {
    error.value = describeRequestError(requestError, '回滚知识库版本失败，请稍后重试。')
  } finally {
    busyId.value = ''
  }
}

async function reindexVersion(version, reembed = false) {
  if (busyId.value) {
    return
  }
  if (reembed && !window.confirm(`确认用当前 embedding 配置重新向量化版本 v${version.versionNo}？`)) {
    return
  }
  busyId.value = `reindex-${version.id}`
  error.value = ''
  notice.value = ''
  try {
    const result = await agentKnowledgeApi.reindex(version.id, reembed)
    notice.value = indexNotice(
      reembed ? `版本 v${version.versionNo} 已重新向量化并重建索引` : `版本 v${version.versionNo} 已重建 ES/Redis 索引`,
      result
    )
    await loadAll()
  } catch (requestError) {
    error.value = describeRequestError(requestError, '重建知识库索引失败，请稍后重试。')
  } finally {
    busyId.value = ''
  }
}

function indexNotice(prefix, result) {
  const target = result?.esReused
    ? '复用已存在 ES 索引'
    : result?.esIndexed
      ? 'ES 索引已写入'
      : 'ES 未写入'
  const redis = result?.redisSnapshot ? 'Redis 快照已更新' : 'Redis 快照未更新'
  const warnings = Array.isArray(result?.warnings) && result.warnings.length
    ? `；警告：${result.warnings.join('；')}`
    : ''
  return `${prefix}（${target}，${redis}）${warnings}`
}

function statusLabel(version) {
  if (version.active) {
    return 'ACTIVE'
  }
  return version.status || 'DRAFT'
}

function statusTone(version) {
  if (version.active) {
    return 'success'
  }
  if (version.status === 'DRAFT') {
    return 'info'
  }
  return 'muted'
}

function formatIndexMetrics(version) {
  if (!version.embeddingDimensions) {
    return '尚未向量化'
  }
  return `${version.embeddingProvider || '—'} / ${version.embeddingModel || '—'} / ${version.embeddingDimensions} 维`
}

onMounted(loadAll)
</script>

<template>
  <section class="page-shell">
    <div class="page-hero">
      <div>
        <h1><BookOpen :size="30" />知识库管理</h1>
        <p class="page-lead">
          管理 RAG 规则知识库不可变版本：从 classpath 导入初版或上传 Markdown 文档，发布/回滚后各实例在一个轮询周期内自动生效。
        </p>
      </div>
      <div class="admin-badge">
        <span>管理员</span>
        <small>发布与回滚会切换线上检索 evidence，请谨慎确认</small>
      </div>
    </div>

    <div v-if="notice" class="alert alert-success" role="status">
      <span class="alert-mark">✓</span>
      <span>{{ notice }}</span>
      <button type="button" class="alert-close" aria-label="关闭提示" @click="notice = ''">×</button>
    </div>
    <div v-if="error" class="alert alert-error" role="alert">
      <span class="alert-mark">!</span>
      <span>{{ error }}</span>
      <button type="button" class="alert-close" aria-label="关闭提示" @click="error = ''">×</button>
    </div>

    <section class="content-card">
      <div class="section-heading">
        <div>
          <h2>运行状态</h2>
        </div>
        <div class="section-actions">
          <button type="button" class="btn btn-ghost btn-sm" :disabled="loading" @click="loadAll">
            <RefreshCw :size="15" />{{ loading ? '读取中…' : '刷新状态' }}
          </button>
        </div>
      </div>
      <div v-if="status" class="es-facts">
        <div class="es-fact">
          <span>当前 active 版本</span>
          <strong>{{ activeVersion ? `v${activeVersion.versionNo}（${activeVersion.chunkCount} 片段）` : '未发布，使用 classpath 默认知识库' }}</strong>
        </div>
        <div class="es-fact">
          <span>版本总数</span>
          <strong>{{ status.versionCount }}</strong>
        </div>
        <div class="es-fact">
          <span>ES 多节点配置</span>
          <strong>{{ status.esConfigured ? '已配置' : '未配置（走 Redis 快照/关键词降级）' }}</strong>
        </div>
        <div class="es-fact">
          <span>索引前缀</span>
          <strong>{{ status.esIndexPrefix }}</strong>
        </div>
      </div>
      <p v-else-if="loading" class="muted-text">正在读取知识库状态…</p>
      <p v-else class="muted-text">暂无知识库状态数据。</p>
    </section>

    <section class="content-card">
      <div class="section-heading">
        <div>
          <h2>创建草稿</h2>
        </div>
      </div>
      <form class="admin-form" @submit.prevent="createDraft">
        <div class="form-grid">
          <label class="field">
            <span>草稿来源</span>
            <select v-model="draftForm.mode">
              <option value="classpath">从 classpath 导入当前默认知识库</option>
              <option value="upload">上传 Markdown 文档内容</option>
            </select>
          </label>
          <label class="field field-span-2">
            <span>版本说明</span>
            <input v-model="draftForm.description" type="text" maxlength="500" placeholder="例如：补充改签 FAQ 细则" />
          </label>
          <template v-if="draftForm.mode === 'upload'">
            <label class="field">
              <span>文档标识 / 来源名 <em>*</em></span>
              <input v-model="draftForm.docKey" type="text" maxlength="128" placeholder="例如：extra-rules.md" />
            </label>
            <label class="field">
              <span>文档标题</span>
              <input v-model="draftForm.title" type="text" maxlength="200" placeholder="可选，用于文档列表展示" />
            </label>
            <label class="field field-span-2">
              <span>Markdown 正文 <em>*</em></span>
              <textarea
                v-model="draftForm.content"
                rows="10"
                maxlength="200000"
                placeholder="使用 ## 标题与 --- 水平线切分知识片段；发布前可继续编辑草稿"
              ></textarea>
            </label>
          </template>
        </div>
        <p class="form-note">
          草稿创建后片段内容不可修改；发布时按当前 embedding 配置向量化，并写入 ES 与 Redis 快照，再原子切换 active 版本。
        </p>
        <div class="form-actions">
          <button type="submit" class="btn btn-primary" :disabled="creating">
            {{ creating ? '创建中…' : '创建草稿' }}
          </button>
        </div>
      </form>
    </section>

    <section class="content-card">
      <div class="section-heading">
        <div>
          <h2>版本列表</h2>
        </div>
      </div>
      <div v-if="loading" class="table-loading">正在加载知识库版本…</div>
      <div v-else-if="versions.length === 0" class="empty-inline">暂无知识库版本，先创建一个草稿版本。</div>
      <div v-else class="table-wrap">
        <table class="data-table">
          <thead>
            <tr>
              <th>版本</th>
              <th>状态</th>
              <th>片段数</th>
              <th>向量配置</th>
              <th>说明</th>
              <th>发布时间</th>
              <th>操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="version in versions" :key="version.id">
              <td>
                <div class="table-primary">v{{ version.versionNo }}</div>
                <div class="table-secondary">ID {{ version.id }}</div>
              </td>
              <td>
                <span class="status-pill" :class="`tone-${statusTone(version)}`">{{ statusLabel(version) }}</span>
              </td>
              <td>{{ version.chunkCount }}</td>
              <td>{{ formatIndexMetrics(version) }}</td>
              <td>{{ version.description || '—' }}</td>
              <td>{{ version.publishedAt ? formatDateTime(version.publishedAt) : '—' }}</td>
              <td>
                <div class="table-actions">
                  <button
                    v-if="version.status === 'DRAFT'"
                    type="button"
                    class="text-action"
                    :disabled="Boolean(busyId)"
                    @click="publishVersion(version)"
                  >
                    {{ busyId === `publish-${version.id}` ? '发布中…' : '发布' }}
                  </button>
                  <button
                    v-if="!version.active && version.status !== 'DRAFT'"
                    type="button"
                    class="text-action"
                    :disabled="Boolean(busyId)"
                    @click="rollbackVersion(version)"
                  >
                    {{ busyId === `rollback-${version.id}` ? '回滚中…' : '回滚到此版本' }}
                  </button>
                  <template v-if="version.status !== 'DRAFT'">
                    <button
                      type="button"
                      class="text-action"
                      :disabled="Boolean(busyId)"
                      @click="reindexVersion(version, false)"
                    >
                      {{ busyId === `reindex-${version.id}` ? '重建中…' : '重建索引' }}
                    </button>
                    <button
                      type="button"
                      class="text-action"
                      :disabled="Boolean(busyId)"
                      @click="reindexVersion(version, true)"
                    >
                      重新向量化
                    </button>
                  </template>
                </div>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </section>
  </section>
</template>
