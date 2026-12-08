<script setup>
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { RouterLink } from 'vue-router'
import { adminApi } from '../api/admin'
import { baseDataApi } from '../api/baseData'
import { channelApi } from '../api/channel'
import { customizeApi } from '../api/customize'
import { describeRequestError } from '../api/http'
import { programApi } from '../api/program'
import {
  formatDateTime,
  formatMoney,
  normalizeDateTimeForApi,
  programStatusMeta,
  toDateTimeInputValue
} from '../utils/format'

const activeSection = ref('programs')

const cities = ref([])
const categoryOptions = ref([])
const editorOptionsLoading = ref(false)
const editorOptionsError = ref('')
const editorOptionsLoaded = ref(false)

const programs = ref([])
const programLoading = ref(false)
const programError = ref('')
const programNotice = ref('')
const programKeyword = ref('')
const programBusyId = ref('')
const programPage = reactive({ page: 1, size: 10, total: 0 })
const programTotalPages = computed(() =>
  Math.max(1, Math.ceil(programPage.total / programPage.size))
)

const esStatus = ref(null)
const esLoading = ref(false)
const esError = ref('')
const reindexing = ref(false)
const reindexNotice = ref('')
const esEntries = computed(() => {
  if (!esStatus.value || typeof esStatus.value !== 'object') {
    return []
  }
  return Object.entries(esStatus.value).map(([key, value]) => ({
    key,
    value: formatEsValue(value)
  }))
})

const programEditorOpen = ref(false)
const programEditorMode = ref('create')
const editingProgramId = ref('')
const programSubmitting = ref(false)
const programFormError = ref('')
const ticketRows = ref([])
const ticketRowSeed = ref(0)
const editingCategories = ref([])
const editingCategoriesLoading = ref(false)

const programForm = reactive(createBlankProgramForm())

const rules = ref([])
const rulesLoading = ref(false)
const rulesError = ref('')
const rulesNotice = ref('')
const rulesLoaded = ref(false)
const ruleBusyId = ref('')
const pendingDeleteRuleId = ref(null)

const ruleEditorOpen = ref(false)
const ruleEditorMode = ref('create')
const editingRuleId = ref('')
const ruleSubmitting = ref(false)
const ruleFormError = ref('')
const ruleForm = reactive(createBlankRuleForm())

const channels = ref([])
const channelsLoading = ref(false)
const channelsError = ref('')
const channelsNotice = ref('')
const channelsLoaded = ref(false)
const channelBusyId = ref('')
const pendingDeleteChannelId = ref(null)

const channelEditorOpen = ref(false)
const channelEditorMode = ref('create')
const editingChannelId = ref('')
const channelSubmitting = ref(false)
const channelFormError = ref('')
const channelForm = reactive(createBlankChannelForm())

onMounted(() => {
  loadPrograms()
  loadEsStatus()
})

watch(activeSection, (section) => {
  if (section === 'rules' && !rulesLoaded.value) {
    loadRules()
  }
  if (section === 'channels' && !channelsLoaded.value) {
    loadChannels()
  }
})

function createBlankProgramForm() {
  return {
    title: '',
    subtitle: '',
    categoryId: '',
    areaId: '',
    cityName: '',
    venueName: '',
    showTime: '',
    posterUrl: '',
    description: '',
    status: 1
  }
}

async function ensureEditorOptions() {
  if (editorOptionsLoaded.value || editorOptionsLoading.value) {
    return
  }
  editorOptionsLoading.value = true
  editorOptionsError.value = ''
  const [cityResult, categoryResult] = await Promise.allSettled([
    baseDataApi.listCities(),
    programApi.listProgramCategories()
  ])

  const errors = []
  if (cityResult.status === 'fulfilled') {
    cities.value = Array.isArray(cityResult.value) ? cityResult.value : []
  } else {
    errors.push('城市列表加载失败，可手动输入城市 ID')
  }
  if (categoryResult.status === 'fulfilled') {
    categoryOptions.value = Array.isArray(categoryResult.value) ? categoryResult.value : []
  } else {
    errors.push('节目分类加载失败，可手动输入分类 ID')
  }
  editorOptionsError.value = errors.join('；')
  editorOptionsLoaded.value = errors.length === 0
  editorOptionsLoading.value = false
}

async function loadPrograms() {
  programLoading.value = true
  programError.value = ''
  try {
    const data = await programApi.listPrograms({
      page: programPage.page,
      size: programPage.size,
      sort: 'showTime',
      keyword: programKeyword.value.trim() || undefined
    })
    programs.value = Array.isArray(data?.records) ? data.records : []
    programPage.total = Number(data?.total) || 0
    programPage.page = Number(data?.page) || programPage.page
  } catch (error) {
    programs.value = []
    programPage.total = 0
    programError.value = describeRequestError(error, '节目列表加载失败，请确认节目服务已启动。')
  } finally {
    programLoading.value = false
  }
}

function searchPrograms() {
  programPage.page = 1
  loadPrograms()
}

function goProgramPage(page) {
  if (page < 1 || page > programTotalPages.value || page === programPage.page || programLoading.value) {
    return
  }
  programPage.page = page
  loadPrograms()
}

async function loadEsStatus() {
  esLoading.value = true
  esError.value = ''
  try {
    esStatus.value = await adminApi.getElasticsearchStatus()
  } catch (error) {
    esStatus.value = null
    esError.value = describeRequestError(error, 'ES 状态读取失败，请确认节目服务已启动。')
  } finally {
    esLoading.value = false
  }
}

async function reindexEs() {
  if (reindexing.value) {
    return
  }
  reindexing.value = true
  esError.value = ''
  reindexNotice.value = ''
  try {
    const count = await adminApi.reindexElasticsearch()
    reindexNotice.value = `重建完成，当前索引文档数：${count ?? 0}。`
    await loadEsStatus()
  } catch (error) {
    esError.value = describeRequestError(error, '重建索引失败，请查看节目服务日志。')
  } finally {
    reindexing.value = false
  }
}

async function openCreateProgram() {
  programEditorMode.value = 'create'
  editingProgramId.value = ''
  programFormError.value = ''
  Object.assign(programForm, createBlankProgramForm())
  const defaultTime = new Date()
  defaultTime.setDate(defaultTime.getDate() + 7)
  defaultTime.setHours(19, 30, 0, 0)
  programForm.showTime = toDateTimeInputValue(
    `${defaultTime.getFullYear()}-${String(defaultTime.getMonth() + 1).padStart(2, '0')}-${String(
      defaultTime.getDate()
    ).padStart(2, '0')}T${String(defaultTime.getHours()).padStart(2, '0')}:${String(
      defaultTime.getMinutes()
    ).padStart(2, '0')}`
  )
  ticketRows.value = []
  addTicketRow()
  editingCategories.value = []
  programEditorOpen.value = true
  // 先打开弹窗再加载选项，接口慢时用户至少能看到编辑器与加载提示。
  await ensureEditorOptions()
}

async function openEditProgram(program) {
  programEditorMode.value = 'edit'
  editingProgramId.value = String(program.id)
  programFormError.value = ''
  Object.assign(programForm, {
    title: program.title || '',
    subtitle: program.subtitle || '',
    categoryId: program.categoryId ? String(program.categoryId) : '',
    areaId: program.areaId ? String(program.areaId) : '',
    cityName: program.cityName || '',
    venueName: program.venueName || '',
    showTime: toDateTimeInputValue(program.showTime),
    posterUrl: program.posterUrl || '',
    description: program.description || '',
    status: Number(program.status) || 1
  })
  ticketRows.value = []
  programEditorOpen.value = true
  await ensureEditorOptions()
  loadEditingCategories(program.id)
}

async function loadEditingCategories(programId) {
  editingCategoriesLoading.value = true
  editingCategories.value = []
  try {
    const data = await programApi.listTicketCategories(programId)
    editingCategories.value = Array.isArray(data) ? data : []
  } catch {
    editingCategories.value = []
  } finally {
    editingCategoriesLoading.value = false
  }
}

function closeProgramEditor() {
  if (programSubmitting.value) {
    return
  }
  programEditorOpen.value = false
  programFormError.value = ''
}

function addTicketRow() {
  ticketRowSeed.value += 1
  ticketRows.value.push({
    key: `ticket-${ticketRowSeed.value}`,
    name: '',
    price: '',
    totalStock: '',
    remainStock: '',
    status: 1
  })
}

function removeTicketRow(index) {
  ticketRows.value.splice(index, 1)
}

function onProgramAreaChange() {
  const city = cities.value.find((item) => String(item.id) === String(programForm.areaId))
  if (city) {
    programForm.cityName = city.name
  }
}

function validateProgramForm() {
  if (!programForm.title.trim()) {
    return '请填写节目名称。'
  }
  if (!programForm.categoryId) {
    return '请选择或填写节目分类 ID。'
  }
  if (!programForm.areaId) {
    return '请选择或填写城市 ID。'
  }
  if (!programForm.showTime) {
    return '请选择开演时间。'
  }
  if (Number(programForm.status) !== 1 && Number(programForm.status) !== 2) {
    return '节目状态只支持在售或停售。'
  }

  if (programEditorMode.value === 'create') {
    if (ticketRows.value.length === 0) {
      return '请至少配置一个票档。'
    }
    for (let index = 0; index < ticketRows.value.length; index += 1) {
      const row = ticketRows.value[index]
      if (!row.name.trim()) {
        return `第 ${index + 1} 个票档缺少名称。`
      }
      const price = Number(row.price)
      const totalStock = Number(row.totalStock)
      const remainStock = row.remainStock === '' ? totalStock : Number(row.remainStock)
      if (!Number.isFinite(price) || price <= 0) {
        return `第 ${index + 1} 个票档价格必须大于 0。`
      }
      if (!Number.isInteger(totalStock) || totalStock < 0) {
        return `第 ${index + 1} 个票档总库存必须是非负整数。`
      }
      if (!Number.isInteger(remainStock) || remainStock < 0 || remainStock > totalStock) {
        return `第 ${index + 1} 个票档余量必须在 0 到总库存之间。`
      }
    }
  }

  return ''
}

function buildTicketCategoriesPayload() {
  return ticketRows.value.map((row) => {
    const totalStock = Number(row.totalStock)
    return {
      name: row.name.trim(),
      price: Number(row.price),
      totalStock,
      remainStock: row.remainStock === '' ? totalStock : Number(row.remainStock),
      status: Number(row.status)
    }
  })
}

async function submitProgram() {
  if (programSubmitting.value) {
    return
  }
  programFormError.value = ''
  const validationMessage = validateProgramForm()
  if (validationMessage) {
    programFormError.value = validationMessage
    return
  }

  programSubmitting.value = true
  try {
    const payload = {
      title: programForm.title.trim(),
      subtitle: programForm.subtitle.trim() || null,
      categoryId: String(programForm.categoryId),
      areaId: String(programForm.areaId),
      cityName: programForm.cityName.trim() || null,
      venueName: programForm.venueName.trim() || null,
      showTime: normalizeDateTimeForApi(programForm.showTime),
      posterUrl: programForm.posterUrl.trim() || null,
      description: programForm.description.trim() || null,
      status: Number(programForm.status)
    }

    if (programEditorMode.value === 'create') {
      payload.categories = buildTicketCategoriesPayload()
      await adminApi.createProgram(payload)
      programNotice.value = '节目创建成功，已同步搜索索引。'
      programPage.page = 1
    } else {
      // 现有编辑接口只更新节目基础信息；票档改动不会落库，因此不提交 categories。
      await adminApi.updateProgram(editingProgramId.value, payload)
      programNotice.value = '节目基础信息已更新。'
    }

    programEditorOpen.value = false
    await loadPrograms()
  } catch (error) {
    programFormError.value = describeRequestError(error, '保存节目失败，请检查填写内容。')
  } finally {
    programSubmitting.value = false
  }
}

async function toggleProgramStatus(program) {
  if (programBusyId.value) {
    return
  }
  const nextStatus = Number(program.status) === 1 ? 2 : 1
  programBusyId.value = String(program.id)
  programNotice.value = ''
  programError.value = ''
  try {
    await adminApi.changeProgramStatus(program.id, nextStatus)
    programNotice.value = nextStatus === 1 ? '节目已上架。' : '节目已下架。'
    await loadPrograms()
  } catch (error) {
    programError.value = describeRequestError(error, '切换节目状态失败，请稍后重试。')
  } finally {
    programBusyId.value = ''
  }
}

function formatEsValue(value) {
  if (value === null || value === undefined) {
    return '—'
  }
  if (typeof value === 'object') {
    return JSON.stringify(value)
  }
  return String(value)
}

function createBlankRuleForm() {
  return {
    name: '',
    pathsText: '',
    dimension: 'AUTO',
    limit: 100,
    windowSeconds: 60,
    priority: 0,
    enabled: true
  }
}

async function loadRules() {
  rulesLoading.value = true
  rulesError.value = ''
  try {
    const data = await customizeApi.listRules()
    rules.value = Array.isArray(data) ? data : []
    rulesLoaded.value = true
  } catch (error) {
    rules.value = []
    rulesError.value = describeRequestError(
      error,
      '限流规则加载失败，请确认定制化服务已启动并已配置网关路由。'
    )
  } finally {
    rulesLoading.value = false
  }
}

function normalizeRulePaths(rule) {
  const paths = rule?.paths
  if (Array.isArray(paths)) {
    return paths.join('\n')
  }
  if (typeof paths === 'string') {
    return paths.split(/[\n,;]+/).filter(Boolean).join('\n')
  }
  return ''
}

function isRuleEnabled(rule) {
  return rule?.enabled === true || Number(rule?.enabled) === 1
}

function openCreateRule() {
  ruleEditorMode.value = 'create'
  editingRuleId.value = ''
  ruleFormError.value = ''
  Object.assign(ruleForm, createBlankRuleForm())
  ruleEditorOpen.value = true
}

function openEditRule(rule) {
  ruleEditorMode.value = 'edit'
  editingRuleId.value = String(rule.id)
  ruleFormError.value = ''
  Object.assign(ruleForm, {
    name: rule.name || '',
    pathsText: normalizeRulePaths(rule),
    dimension: rule.dimension || 'AUTO',
    limit: Number(rule.limit ?? 100),
    windowSeconds: Number(rule.windowSeconds ?? 60),
    priority: Number(rule.priority ?? 0),
    enabled: isRuleEnabled(rule)
  })
  ruleEditorOpen.value = true
}

function closeRuleEditor() {
  if (ruleSubmitting.value) {
    return
  }
  ruleEditorOpen.value = false
  ruleFormError.value = ''
}

function parseRulePaths() {
  return ruleForm.pathsText
    .split(/\n+/)
    .map((path) => path.trim())
    .filter(Boolean)
}

async function submitRule() {
  if (ruleSubmitting.value) {
    return
  }
  ruleFormError.value = ''
  const paths = parseRulePaths()
  if (!ruleForm.name.trim()) {
    ruleFormError.value = '请填写规则名称。'
    return
  }
  if (paths.length === 0) {
    ruleFormError.value = '请至少填写一条 Ant 路径，例如 /api/order/**。'
    return
  }
  if (paths.length > 50) {
    ruleFormError.value = '单条规则最多配置 50 个 Ant 路径。'
    return
  }
  if (!['AUTO', 'USER', 'IP'].includes(ruleForm.dimension)) {
    ruleFormError.value = '限流维度只支持 AUTO / USER / IP。'
    return
  }
  if (!Number.isInteger(Number(ruleForm.limit)) || Number(ruleForm.limit) < 1) {
    ruleFormError.value = '窗口内允许请求数必须是大于 0 的整数。'
    return
  }
  if (!Number.isInteger(Number(ruleForm.windowSeconds)) || Number(ruleForm.windowSeconds) < 1) {
    ruleFormError.value = '窗口长度必须是大于 0 的整数。'
    return
  }
  if (!Number.isInteger(Number(ruleForm.priority)) || Number(ruleForm.priority) < 0) {
    ruleFormError.value = '优先级必须是大于等于 0 的整数。'
    return
  }

  ruleSubmitting.value = true
  try {
    const payload = {
      name: ruleForm.name.trim(),
      paths,
      dimension: ruleForm.dimension,
      limit: Number(ruleForm.limit),
      windowSeconds: Number(ruleForm.windowSeconds),
      priority: Number(ruleForm.priority),
      enabled: ruleForm.enabled ? 1 : 0
    }
    if (ruleEditorMode.value === 'create') {
      await customizeApi.createRule(payload)
      rulesNotice.value = '限流规则已创建，网关会在下一轮刷新时生效。'
    } else {
      await customizeApi.updateRule(editingRuleId.value, payload)
      rulesNotice.value = '限流规则已更新。'
    }
    ruleEditorOpen.value = false
    await loadRules()
  } catch (error) {
    ruleFormError.value = describeRequestError(error, '保存限流规则失败，请检查填写内容。')
  } finally {
    ruleSubmitting.value = false
  }
}

async function toggleRule(rule) {
  if (ruleBusyId.value) {
    return
  }
  ruleBusyId.value = String(rule.id)
  rulesNotice.value = ''
  rulesError.value = ''
  const nextEnabled = !isRuleEnabled(rule)
  try {
    await customizeApi.changeEnabled(rule.id, nextEnabled)
    rule.enabled = nextEnabled ? 1 : 0
    rulesNotice.value = nextEnabled ? '规则已启用。' : '规则已停用。'
  } catch (error) {
    rulesError.value = describeRequestError(error, '切换规则状态失败，请稍后重试。')
  } finally {
    ruleBusyId.value = ''
  }
}

function askDeleteRule(rule) {
  pendingDeleteRuleId.value = String(rule.id)
}

async function confirmDeleteRule(rule) {
  if (ruleBusyId.value) {
    return
  }
  ruleBusyId.value = String(rule.id)
  rulesNotice.value = ''
  rulesError.value = ''
  try {
    await customizeApi.deleteRule(rule.id)
    pendingDeleteRuleId.value = null
    rulesNotice.value = '限流规则已删除。'
    await loadRules()
  } catch (error) {
    rulesError.value = describeRequestError(error, '删除规则失败，请稍后重试。')
  } finally {
    ruleBusyId.value = ''
  }
}

function createBlankChannelForm() {
  return {
    code: '',
    name: '',
    signPublicKey: '',
    tokenSecret: '',
    status: 1
  }
}

async function loadChannels() {
  channelsLoading.value = true
  channelsError.value = ''
  try {
    const data = await channelApi.listChannels()
    channels.value = Array.isArray(data) ? data : []
    channelsLoaded.value = true
  } catch (error) {
    channels.value = []
    channelsError.value = describeRequestError(
      error,
      '渠道列表加载失败，请确认基础数据服务已启动并已配置渠道管理路由。'
    )
  } finally {
    channelsLoading.value = false
  }
}

function openCreateChannel() {
  channelEditorMode.value = 'create'
  editingChannelId.value = ''
  channelFormError.value = ''
  Object.assign(channelForm, createBlankChannelForm())
  channelEditorOpen.value = true
}

function openEditChannel(channel) {
  channelEditorMode.value = 'edit'
  editingChannelId.value = String(channel.id)
  channelFormError.value = ''
  Object.assign(channelForm, {
    code: channel.code || '',
    name: channel.name || '',
    signPublicKey: channel.signPublicKey || '',
    tokenSecret: '',
    status: Number(channel.status) === 0 ? 0 : 1
  })
  channelEditorOpen.value = true
}

function closeChannelEditor() {
  if (channelSubmitting.value) {
    return
  }
  channelEditorOpen.value = false
  channelFormError.value = ''
}

async function submitChannel() {
  if (channelSubmitting.value) {
    return
  }
  channelFormError.value = ''
  const code = channelForm.code.trim()
  const name = channelForm.name.trim()
  const signPublicKey = channelForm.signPublicKey.trim()
  if (!code) {
    channelFormError.value = '请填写渠道编码。'
    return
  }
  if (!/^[A-Za-z0-9_-]{1,20}$/.test(code)) {
    channelFormError.value = '渠道编码只能包含字母、数字、下划线和短横线，最长 20 位。'
    return
  }
  if (!name) {
    channelFormError.value = '请填写渠道名称。'
    return
  }
  if (signPublicKey && (!signPublicKey.includes('BEGIN PUBLIC KEY') || !signPublicKey.includes('END PUBLIC KEY'))) {
    channelFormError.value = '验签公钥需为 PEM 格式（包含 BEGIN/END PUBLIC KEY 标记）。'
    return
  }

  channelSubmitting.value = true
  try {
    const payload = {
      code,
      name,
      signPublicKey: signPublicKey || null,
      status: Number(channelForm.status)
    }
    const tokenSecret = channelForm.tokenSecret.trim()
    if (tokenSecret) {
      payload.tokenSecret = tokenSecret
    }
    if (channelEditorMode.value === 'create') {
      await channelApi.createChannel(payload)
      channelsNotice.value = '渠道已创建。启用渠道会立即写入网关验签缓存。'
    } else {
      await channelApi.updateChannel(editingChannelId.value, payload)
      channelsNotice.value = '渠道已更新。'
    }
    channelEditorOpen.value = false
    await loadChannels()
  } catch (error) {
    channelFormError.value = describeRequestError(error, '保存渠道失败，请检查填写内容。')
  } finally {
    channelSubmitting.value = false
  }
}

function askDeleteChannel(channel) {
  pendingDeleteChannelId.value = String(channel.id)
}

async function confirmDeleteChannel(channel) {
  if (channelBusyId.value) {
    return
  }
  channelBusyId.value = String(channel.id)
  channelsNotice.value = ''
  channelsError.value = ''
  try {
    await channelApi.deleteChannel(channel.id)
    pendingDeleteChannelId.value = null
    channelsNotice.value = '渠道已删除，验签缓存已同步移除。'
    await loadChannels()
  } catch (error) {
    channelsError.value = describeRequestError(error, '删除渠道失败，请稍后重试。')
  } finally {
    channelBusyId.value = ''
  }
}
</script>

<template>
  <section class="page-shell">
    <div class="page-hero page-hero-compact">
      <div>
        <p class="eyebrow">ADMIN CONSOLE</p>
        <h1>管理后台</h1>
        <p class="page-lead">维护节目与票档、检查搜索索引、配置网关限流规则与开放渠道。</p>
      </div>
      <div class="admin-badge">
        <span>ADMIN</span>
        <small>操作会直接写入服务端，请谨慎确认</small>
      </div>
    </div>

    <div class="admin-tabs" role="tablist" aria-label="管理功能">
      <button
        type="button"
        class="admin-tab"
        :class="{ active: activeSection === 'programs' }"
        role="tab"
        :aria-selected="activeSection === 'programs'"
        @click="activeSection = 'programs'"
      >
        节目与搜索
      </button>
      <button
        type="button"
        class="admin-tab"
        :class="{ active: activeSection === 'rules' }"
        role="tab"
        :aria-selected="activeSection === 'rules'"
        @click="activeSection = 'rules'"
      >
        限流规则
      </button>
      <button
        type="button"
        class="admin-tab"
        :class="{ active: activeSection === 'channels' }"
        role="tab"
        :aria-selected="activeSection === 'channels'"
        @click="activeSection = 'channels'"
      >
        渠道管理
      </button>
    </div>

    <template v-if="activeSection === 'programs'">
      <div v-if="programNotice" class="alert alert-success" role="status">
        <span class="alert-mark">✓</span>
        <span>{{ programNotice }}</span>
        <button type="button" class="alert-close" aria-label="关闭提示" @click="programNotice = ''">×</button>
      </div>
      <div v-if="programError" class="alert alert-error" role="alert">
        <span class="alert-mark">!</span>
        <span>{{ programError }}</span>
        <button type="button" class="alert-close" aria-label="关闭提示" @click="programError = ''">×</button>
      </div>

      <section class="content-card es-card">
        <div class="section-heading">
          <div>
            <p class="eyebrow">ELASTICSEARCH</p>
            <h2>搜索索引</h2>
          </div>
          <div class="section-actions">
            <button type="button" class="btn btn-ghost btn-sm" :disabled="esLoading" @click="loadEsStatus">
              {{ esLoading ? '读取中…' : '刷新状态' }}
            </button>
            <button type="button" class="btn btn-primary btn-sm" :disabled="reindexing" @click="reindexEs">
              {{ reindexing ? '重建中…' : '重建全部索引' }}
            </button>
          </div>
        </div>
        <div v-if="reindexNotice" class="alert alert-success" role="status">
          <span class="alert-mark">✓</span>
          <span>{{ reindexNotice }}</span>
        </div>
        <div v-if="esError" class="alert alert-error" role="alert">
          <span class="alert-mark">!</span>
          <span>{{ esError }}</span>
        </div>
        <div v-if="esLoading" class="muted-text">正在读取 ES 状态…</div>
        <div v-else-if="esEntries.length" class="es-facts">
          <div v-for="entry in esEntries" :key="entry.key" class="es-fact">
            <span>{{ entry.key }}</span>
            <strong>{{ entry.value }}</strong>
          </div>
        </div>
        <p v-else class="muted-text">暂无 ES 状态数据。</p>
      </section>

      <section class="content-card">
        <div class="section-heading">
          <div>
            <p class="eyebrow">PROGRAMS</p>
            <h2>节目管理</h2>
          </div>
          <div class="section-actions">
            <form class="inline-search" @submit.prevent="searchPrograms">
              <input v-model="programKeyword" type="search" placeholder="按节目名称搜索" maxlength="100" />
              <button type="submit" class="btn btn-ghost btn-sm" :disabled="programLoading">搜索</button>
            </form>
            <button type="button" class="btn btn-primary btn-sm" @click="openCreateProgram">+ 新增节目</button>
          </div>
        </div>

        <div v-if="programLoading" class="table-loading">正在加载节目…</div>
        <div v-else-if="programs.length === 0" class="empty-inline">暂无节目，点击「新增节目」创建第一场演出。</div>
        <div v-else class="table-wrap">
          <table class="data-table">
            <thead>
              <tr>
                <th>节目</th>
                <th>城市 / 场馆</th>
                <th>开演时间</th>
                <th>价格</th>
                <th>状态</th>
                <th>操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="program in programs" :key="program.id">
                <td>
                  <div class="table-primary">{{ program.title }}</div>
                  <div class="table-secondary">{{ program.categoryName || '未分类' }}</div>
                </td>
                <td>
                  <div>{{ program.cityName || '—' }}</div>
                  <div class="table-secondary">{{ program.venueName || '—' }}</div>
                </td>
                <td>{{ formatDateTime(program.showTime) }}</td>
                <td>
                  {{ formatMoney(program.minPrice) }}
                  <template v-if="Number(program.maxPrice) > Number(program.minPrice)">
                    - {{ formatMoney(program.maxPrice) }}
                  </template>
                </td>
                <td>
                  <span class="status-pill" :class="`tone-${programStatusMeta(program.status).tone}`">
                    {{ programStatusMeta(program.status).label }}
                  </span>
                </td>
                <td>
                  <div class="table-actions">
                    <button type="button" class="text-action" @click="openEditProgram(program)">编辑</button>
                    <button
                      type="button"
                      class="text-action"
                      :disabled="Boolean(programBusyId)"
                      @click="toggleProgramStatus(program)"
                    >
                      {{ programBusyId === String(program.id) ? '处理中…' : Number(program.status) === 1 ? '下架' : '上架' }}
                    </button>
                    <RouterLink class="text-action" :to="{ name: 'program-detail', params: { id: program.id } }">
                      查看
                    </RouterLink>
                  </div>
                </td>
              </tr>
            </tbody>
          </table>
        </div>

        <nav v-if="programTotalPages > 1" class="pagination" aria-label="管理节目分页">
          <button
            type="button"
            class="page-button"
            :disabled="programPage.page <= 1 || programLoading"
            @click="goProgramPage(programPage.page - 1)"
          >
            上一页
          </button>
          <span class="pagination-summary">第 {{ programPage.page }} / {{ programTotalPages }} 页</span>
          <button
            type="button"
            class="page-button"
            :disabled="programPage.page >= programTotalPages || programLoading"
            @click="goProgramPage(programPage.page + 1)"
          >
            下一页
          </button>
        </nav>
      </section>
    </template>

    <template v-else-if="activeSection === 'rules'">
      <div v-if="rulesNotice" class="alert alert-success" role="status">
        <span class="alert-mark">✓</span>
        <span>{{ rulesNotice }}</span>
        <button type="button" class="alert-close" aria-label="关闭提示" @click="rulesNotice = ''">×</button>
      </div>
      <div v-if="rulesError" class="alert alert-error" role="alert">
        <span class="alert-mark">!</span>
        <span>{{ rulesError }}</span>
        <button type="button" class="alert-close" aria-label="关闭提示" @click="rulesError = ''">×</button>
      </div>

      <section class="content-card">
        <div class="section-heading">
          <div>
            <p class="eyebrow">RATE LIMIT</p>
            <h2>网关限流规则</h2>
          </div>
          <div class="section-actions">
            <button type="button" class="btn btn-ghost btn-sm" :disabled="rulesLoading" @click="loadRules">
              {{ rulesLoading ? '加载中…' : '刷新' }}
            </button>
            <button type="button" class="btn btn-primary btn-sm" @click="openCreateRule">+ 新增规则</button>
          </div>
        </div>

        <p class="section-hint">
          规则按 priority 升序匹配，第一条命中的规则生效。停用规则后网关会在下一轮刷新时移除。
        </p>

        <div v-if="rulesLoading" class="table-loading">正在加载限流规则…</div>
        <div v-else-if="rules.length === 0" class="empty-inline">暂无自定义限流规则，网关会使用默认规则。</div>
        <div v-else class="table-wrap">
          <table class="data-table">
            <thead>
              <tr>
                <th>规则名</th>
                <th>Ant 路径</th>
                <th>维度</th>
                <th>限额 / 窗口</th>
                <th>优先级</th>
                <th>状态</th>
                <th>操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="rule in rules" :key="rule.id">
                <td class="table-primary">{{ rule.name }}</td>
                <td>
                  <div class="path-list">
                    <span v-for="path in rule.paths || []" :key="path" class="path-chip">{{ path }}</span>
                    <span v-if="!rule.paths?.length" class="muted-text">—</span>
                  </div>
                </td>
                <td>{{ rule.dimension || 'AUTO' }}</td>
                <td>{{ rule.limit }} 次 / {{ rule.windowSeconds }} 秒</td>
                <td>{{ rule.priority ?? 0 }}</td>
                <td>
                  <button
                    type="button"
                    class="switch"
                    :class="{ active: isRuleEnabled(rule) }"
                    role="switch"
                    :aria-checked="isRuleEnabled(rule)"
                    :disabled="Boolean(ruleBusyId)"
                    @click="toggleRule(rule)"
                  >
                    <span></span>
                  </button>
                </td>
                <td>
                  <div class="table-actions">
                    <template v-if="pendingDeleteRuleId === String(rule.id)">
                      <button
                        type="button"
                        class="text-action text-danger"
                        :disabled="Boolean(ruleBusyId)"
                        @click="confirmDeleteRule(rule)"
                      >
                        确认删除
                      </button>
                      <button type="button" class="text-action" @click="pendingDeleteRuleId = null">取消</button>
                    </template>
                    <template v-else>
                      <button type="button" class="text-action" @click="openEditRule(rule)">编辑</button>
                      <button type="button" class="text-action text-danger" @click="askDeleteRule(rule)">删除</button>
                    </template>
                  </div>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </section>
    </template>

    <template v-else>
      <div v-if="channelsNotice" class="alert alert-success" role="status">
        <span class="alert-mark">✓</span>
        <span>{{ channelsNotice }}</span>
        <button type="button" class="alert-close" aria-label="关闭提示" @click="channelsNotice = ''">×</button>
      </div>
      <div v-if="channelsError" class="alert alert-error" role="alert">
        <span class="alert-mark">!</span>
        <span>{{ channelsError }}</span>
        <button type="button" class="alert-close" aria-label="关闭提示" @click="channelsError = ''">×</button>
      </div>

      <section class="content-card">
        <div class="section-heading">
          <div>
            <p class="eyebrow">CHANNELS</p>
            <h2>开放渠道管理</h2>
          </div>
          <div class="section-actions">
            <button type="button" class="btn btn-ghost btn-sm" :disabled="channelsLoading" @click="loadChannels">
              {{ channelsLoading ? '加载中…' : '刷新' }}
            </button>
            <button type="button" class="btn btn-primary btn-sm" @click="openCreateChannel">+ 新增渠道</button>
          </div>
        </div>

        <p class="section-hint">
          渠道密钥不会在列表中回显。启用渠道会立即写入网关验签缓存，禁用或删除会立即移除。
        </p>

        <div v-if="channelsLoading" class="table-loading">正在加载渠道…</div>
        <div v-else-if="channels.length === 0" class="empty-inline">暂无渠道配置。</div>
        <div v-else class="table-wrap">
          <table class="data-table">
            <thead>
              <tr>
                <th>名称</th>
                <th>编码</th>
                <th>验签公钥</th>
                <th>状态</th>
                <th>操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="channel in channels" :key="channel.id">
                <td class="table-primary">{{ channel.name }}</td>
                <td><code>{{ channel.code }}</code></td>
                <td>
                  <span v-if="channel.signPublicKey" class="status-pill tone-success">已配置</span>
                  <span v-else class="status-pill tone-muted">未配置</span>
                </td>
                <td>
                  <span class="status-pill" :class="Number(channel.status) === 0 ? 'tone-muted' : 'tone-success'">
                    {{ Number(channel.status) === 0 ? '禁用' : '启用' }}
                  </span>
                </td>
                <td>
                  <div class="table-actions">
                    <template v-if="pendingDeleteChannelId === String(channel.id)">
                      <button
                        type="button"
                        class="text-action text-danger"
                        :disabled="Boolean(channelBusyId)"
                        @click="confirmDeleteChannel(channel)"
                      >
                        确认删除
                      </button>
                      <button type="button" class="text-action" @click="pendingDeleteChannelId = null">取消</button>
                    </template>
                    <template v-else>
                      <button type="button" class="text-action" @click="openEditChannel(channel)">编辑</button>
                      <button type="button" class="text-action text-danger" @click="askDeleteChannel(channel)">删除</button>
                    </template>
                  </div>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </section>
    </template>

    <div v-if="programEditorOpen" class="modal-backdrop" @click.self="closeProgramEditor">
      <div class="modal modal-wide" role="dialog" aria-modal="true" aria-labelledby="program-editor-title">
        <div class="modal-head">
          <div>
            <p class="eyebrow">{{ programEditorMode === 'create' ? 'NEW PROGRAM' : 'EDIT PROGRAM' }}</p>
            <h2 id="program-editor-title">{{ programEditorMode === 'create' ? '新增节目' : '编辑节目' }}</h2>
          </div>
          <button type="button" class="icon-button" aria-label="关闭" @click="closeProgramEditor">×</button>
        </div>

        <div v-if="editorOptionsLoading" class="modal-loading">
          <span class="spinner"></span>
          正在加载城市与分类选项…
        </div>
        <div v-if="editorOptionsError" class="alert alert-warning" role="status">
          <span class="alert-mark">!</span>
          <span>{{ editorOptionsError }}</span>
          <button type="button" class="text-action" @click="editorOptionsLoaded = false; ensureEditorOptions()">重试</button>
        </div>

        <form class="admin-form" @submit.prevent="submitProgram">
          <div class="form-grid">
            <label class="field field-span-2">
              <span>节目名称 <em>*</em></span>
              <input v-model="programForm.title" type="text" placeholder="例如：暗恋桃花源" maxlength="200" />
            </label>
            <label class="field field-span-2">
              <span>副标题</span>
              <input v-model="programForm.subtitle" type="text" placeholder="一句话介绍演出" maxlength="200" />
            </label>

            <label class="field">
              <span>节目分类 ID <em>*</em></span>
              <select v-if="categoryOptions.length" v-model="programForm.categoryId">
                <option value="">请选择分类</option>
                <option v-for="category in categoryOptions" :key="category.id" :value="category.id">
                  {{ category.name }}
                </option>
              </select>
              <input v-else v-model="programForm.categoryId" type="text" inputmode="numeric" placeholder="输入分类 ID" />
            </label>

            <label class="field">
              <span>城市 <em>*</em></span>
              <select v-if="cities.length" v-model="programForm.areaId" @change="onProgramAreaChange">
                <option value="">请选择城市</option>
                <option v-for="city in cities" :key="city.id" :value="city.id">{{ city.name }}</option>
              </select>
              <input v-else v-model="programForm.areaId" type="text" inputmode="numeric" placeholder="输入城市 ID" />
            </label>

            <label class="field">
              <span>城市名称</span>
              <input v-model="programForm.cityName" type="text" placeholder="选择城市后自动填充" maxlength="50" />
            </label>
            <label class="field">
              <span>场馆名称</span>
              <input v-model="programForm.venueName" type="text" placeholder="例如：城市剧院 · 大剧场" maxlength="100" />
            </label>

            <label class="field">
              <span>开演时间 <em>*</em></span>
              <input v-model="programForm.showTime" type="datetime-local" />
            </label>
            <label class="field">
              <span>状态</span>
              <select v-model.number="programForm.status">
                <option :value="1">在售</option>
                <option :value="2">停售</option>
              </select>
            </label>

            <label class="field field-span-2">
              <span>海报地址</span>
              <input v-model="programForm.posterUrl" type="url" placeholder="https://..." maxlength="500" />
            </label>

            <label class="field field-span-2">
              <span>节目介绍</span>
              <textarea v-model="programForm.description" rows="4" placeholder="演出简介、主创信息等"></textarea>
            </label>
          </div>

          <div v-if="programEditorMode === 'create'" class="ticket-editor">
            <div class="ticket-editor-head">
              <div>
                <h3>票档</h3>
                <p>至少配置一个票档；余量留空时默认等于总库存。</p>
              </div>
              <button type="button" class="btn btn-ghost btn-sm" @click="addTicketRow">+ 添加票档</button>
            </div>
            <div v-if="ticketRows.length === 0" class="empty-inline">请添加票档。</div>
            <div v-for="(row, index) in ticketRows" :key="row.key" class="ticket-row">
              <input v-model="row.name" type="text" placeholder="票档名，如 VIP 区" maxlength="50" />
              <input v-model="row.price" type="number" min="0.01" step="0.01" placeholder="价格" />
              <input v-model="row.totalStock" type="number" min="0" step="1" placeholder="总库存" />
              <input v-model="row.remainStock" type="number" min="0" step="1" placeholder="余量（可空）" />
              <select v-model.number="row.status">
                <option :value="1">在售</option>
                <option :value="0">停售</option>
              </select>
              <button type="button" class="text-action text-danger" @click="removeTicketRow(index)">移除</button>
            </div>
          </div>

          <div v-else class="readonly-block">
            <h3>现有票档（只读）</h3>
            <p class="form-note">
              当前后端编辑接口只更新节目基础信息，票档与库存不会因为本表单被修改。
            </p>
            <div v-if="editingCategoriesLoading" class="muted-text">正在读取票档…</div>
            <div v-else-if="editingCategories.length" class="chip-list">
              <span v-for="category in editingCategories" :key="category.id" class="info-chip">
                {{ category.name }} · {{ formatMoney(category.price) }} · 余 {{ category.remainStock }}
              </span>
            </div>
            <p v-else class="muted-text">暂无票档数据。</p>
          </div>

          <div v-if="programFormError" class="alert alert-error" role="alert">
            <span class="alert-mark">!</span>
            <span>{{ programFormError }}</span>
          </div>

          <div class="modal-actions">
            <button type="submit" class="btn btn-primary" :disabled="programSubmitting">
              {{ programSubmitting ? '保存中…' : '保存节目' }}
            </button>
            <button type="button" class="btn btn-ghost" :disabled="programSubmitting" @click="closeProgramEditor">
              取消
            </button>
          </div>
        </form>
      </div>
    </div>

    <div v-if="ruleEditorOpen" class="modal-backdrop" @click.self="closeRuleEditor">
      <div class="modal" role="dialog" aria-modal="true" aria-labelledby="rule-editor-title">
        <div class="modal-head">
          <div>
            <p class="eyebrow">{{ ruleEditorMode === 'create' ? 'NEW RULE' : 'EDIT RULE' }}</p>
            <h2 id="rule-editor-title">{{ ruleEditorMode === 'create' ? '新增限流规则' : '编辑限流规则' }}</h2>
          </div>
          <button type="button" class="icon-button" aria-label="关闭" @click="closeRuleEditor">×</button>
        </div>

        <form class="admin-form" @submit.prevent="submitRule">
          <label class="field">
            <span>规则名称 <em>*</em></span>
            <input v-model="ruleForm.name" type="text" placeholder="例如：order-create" maxlength="64" />
          </label>

          <label class="field">
            <span>Ant 路径 <em>*</em> <small class="field-hint">每行一个，例如 /api/order/**</small></span>
            <textarea v-model="ruleForm.pathsText" rows="4" placeholder="/api/order/**&#10;/api/pay/**"></textarea>
          </label>

          <div class="form-grid">
            <label class="field">
              <span>限流维度</span>
              <select v-model="ruleForm.dimension">
                <option value="AUTO">AUTO（登录按用户，未登录按 IP）</option>
                <option value="USER">USER（按用户）</option>
                <option value="IP">IP（按客户端 IP）</option>
              </select>
            </label>
            <label class="field">
              <span>窗口内请求数 <em>*</em></span>
              <input v-model="ruleForm.limit" type="number" min="1" step="1" />
            </label>
            <label class="field">
              <span>窗口长度（秒）<em>*</em></span>
              <input v-model="ruleForm.windowSeconds" type="number" min="1" step="1" />
            </label>
            <label class="field">
              <span>优先级 <small class="field-hint">数字越小越先匹配</small></span>
              <input v-model="ruleForm.priority" type="number" min="0" step="1" />
            </label>
          </div>

          <label class="checkbox-row">
            <input v-model="ruleForm.enabled" type="checkbox" />
            <span>启用该规则</span>
          </label>

          <div v-if="ruleFormError" class="alert alert-error" role="alert">
            <span class="alert-mark">!</span>
            <span>{{ ruleFormError }}</span>
          </div>

          <div class="modal-actions">
            <button type="submit" class="btn btn-primary" :disabled="ruleSubmitting">
              {{ ruleSubmitting ? '保存中…' : '保存规则' }}
            </button>
            <button type="button" class="btn btn-ghost" :disabled="ruleSubmitting" @click="closeRuleEditor">
              取消
            </button>
          </div>
        </form>
      </div>
    </div>

    <div v-if="channelEditorOpen" class="modal-backdrop" @click.self="closeChannelEditor">
      <div class="modal" role="dialog" aria-modal="true" aria-labelledby="channel-editor-title">
        <div class="modal-head">
          <div>
            <p class="eyebrow">{{ channelEditorMode === 'create' ? 'NEW CHANNEL' : 'EDIT CHANNEL' }}</p>
            <h2 id="channel-editor-title">{{ channelEditorMode === 'create' ? '新增渠道' : '编辑渠道' }}</h2>
          </div>
          <button type="button" class="icon-button" aria-label="关闭" @click="closeChannelEditor">×</button>
        </div>

        <form class="admin-form" @submit.prevent="submitChannel">
          <div class="form-grid">
            <label class="field">
              <span>渠道编码 <em>*</em></span>
              <input v-model="channelForm.code" type="text" placeholder="例如：pc-web" maxlength="20" />
            </label>
            <label class="field">
              <span>渠道名称 <em>*</em></span>
              <input v-model="channelForm.name" type="text" placeholder="例如：PC 官网" maxlength="50" />
            </label>
          </div>

          <label class="field">
            <span>验签公钥 <small class="field-hint">PEM 格式，可留空</small></span>
            <textarea
              v-model="channelForm.signPublicKey"
              rows="4"
              placeholder="-----BEGIN PUBLIC KEY-----&#10;...&#10;-----END PUBLIC KEY-----"
            ></textarea>
          </label>

          <label class="field">
            <span>{{ channelEditorMode === 'edit' ? '重置渠道密钥' : '渠道密钥' }} <small class="field-hint">敏感字段，不会回显</small></span>
            <input
              v-model="channelForm.tokenSecret"
              type="password"
              autocomplete="new-password"
              :placeholder="channelEditorMode === 'edit' ? '留空会清除已有密钥，如需保留请重新填写' : '留空表示暂不配置'"
              maxlength="255"
            />
          </label>
          <p v-if="channelEditorMode === 'edit'" class="form-note text-warning">
            渠道密钥不会通过接口返回。编辑时留空提交会清除当前已保存的密钥，请确认影响后再保存。
          </p>

          <label class="field">
            <span>状态</span>
            <select v-model.number="channelForm.status">
              <option :value="1">启用</option>
              <option :value="0">禁用</option>
            </select>
          </label>

          <div v-if="channelFormError" class="alert alert-error" role="alert">
            <span class="alert-mark">!</span>
            <span>{{ channelFormError }}</span>
          </div>

          <div class="modal-actions">
            <button type="submit" class="btn btn-primary" :disabled="channelSubmitting">
              {{ channelSubmitting ? '保存中…' : '保存渠道' }}
            </button>
            <button type="button" class="btn btn-ghost" :disabled="channelSubmitting" @click="closeChannelEditor">
              取消
            </button>
          </div>
        </form>
      </div>
    </div>
  </section>
</template>
