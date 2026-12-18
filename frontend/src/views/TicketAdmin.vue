<script setup>
import { Ticket } from '@lucide/vue'
import { computed, onMounted, reactive, ref } from 'vue'
import { describeRequestError } from '../api/http'
import { ticketAdminApi } from '../api/ticketAdmin'
import { useAuth } from '../composables/useAuth'
import { formatDateTime, normalizeDateTimeForApi } from '../utils/format'

const { state: authState } = useAuth()

const tabs = [
  { key: 'purchase', label: '限购规则' },
  { key: 'risk', label: '风控规则' },
  { key: 'blacklist', label: '黑名单' },
  { key: 'backfill', label: '补票' },
  { key: 'verifiers', label: '核销员授权' },
  { key: 'users', label: '用户角色' }
]
const activeSection = ref('purchase')
const loading = ref(false)
const notice = ref('')
const error = ref('')

const purchaseDefaults = ref(null)
const purchaseOverrides = ref([])
const purchaseForm = reactive({
  programId: '',
  maxPerAccount: '',
  maxPerId: '',
  verifyEarlyMinutes: '',
  verifyLateMinutes: ''
})

const riskRules = ref([])
const riskForm = reactive(blankRiskForm())
const riskTypeOptions = [
  'NEW_ACCOUNT_LARGE_QUANTITY',
  'IP_ORDER_VELOCITY',
  'DEVICE_ACCOUNT_COUNT',
  'ID_ACCOUNT_COUNT'
]

const blacklist = ref([])
const blacklistForm = reactive({
  subjectType: 'USER',
  subjectValue: '',
  reason: '',
  expireAt: ''
})

const backfillFrom = ref('')
const backfillResult = ref(null)
const backfilling = ref(false)

const verifiers = ref([])
const verifierFilterUserId = ref('')
const verifierForm = reactive({ userId: '', programId: '0', showTimeId: '0' })

const userKeyword = ref('')
const users = ref([])
const userPage = reactive({ page: 1, size: 10, total: 0 })
const userTotalPages = computed(() => Math.max(1, Math.ceil(userPage.total / userPage.size)))
const roleOptions = [
  { value: 'USER', label: '普通用户' },
  { value: 'CHECKER', label: '核销员' },
  { value: 'ADMIN', label: '管理员' }
]

onMounted(loadCurrent)

function selectSection(key) {
  if (activeSection.value === key) return
  activeSection.value = key
  notice.value = ''
  error.value = ''
  loadCurrent()
}

async function loadCurrent() {
  if (activeSection.value === 'purchase') await loadPurchaseRules()
  else if (activeSection.value === 'risk') await loadRiskRules()
  else if (activeSection.value === 'blacklist') await loadBlacklist()
  else if (activeSection.value === 'backfill') {
    notice.value = ''
    error.value = ''
  } else if (activeSection.value === 'verifiers') await loadVerifiers()
  else if (activeSection.value === 'users') await loadUsers()
}

function optionalNumber(value) {
  if (value === '' || value === null || value === undefined) return undefined
  const number = Number(value)
  return Number.isFinite(number) ? number : undefined
}

async function loadPurchaseRules() {
  loading.value = true
  error.value = ''
  try {
    const data = await ticketAdminApi.getPurchaseRules()
    purchaseDefaults.value = data?.defaults || null
    purchaseOverrides.value = Array.isArray(data?.overrides) ? data.overrides : []
  } catch (cause) {
    error.value = describeRequestError(cause, '限购规则加载失败，请稍后重试。')
  } finally {
    loading.value = false
  }
}

function editPurchase(rule) {
  purchaseForm.programId = String(rule.programId)
  purchaseForm.maxPerAccount = rule.maxPerAccount ?? ''
  purchaseForm.maxPerId = rule.maxPerId ?? ''
  purchaseForm.verifyEarlyMinutes = rule.verifyEarlyMinutes ?? ''
  purchaseForm.verifyLateMinutes = rule.verifyLateMinutes ?? ''
}

function resetPurchase() {
  purchaseForm.programId = ''
  purchaseForm.maxPerAccount = ''
  purchaseForm.maxPerId = ''
  purchaseForm.verifyEarlyMinutes = ''
  purchaseForm.verifyLateMinutes = ''
}

async function submitPurchase() {
  error.value = ''
  notice.value = ''
  if (!/^\d+$/.test(String(purchaseForm.programId).trim())) {
    error.value = '请输入正确的节目 ID。'
    return
  }
  const payload = {
    maxPerAccount: optionalNumber(purchaseForm.maxPerAccount),
    maxPerId: optionalNumber(purchaseForm.maxPerId),
    verifyEarlyMinutes: optionalNumber(purchaseForm.verifyEarlyMinutes),
    verifyLateMinutes: optionalNumber(purchaseForm.verifyLateMinutes)
  }
  if (Object.values(payload).every(value => value === undefined)) {
    error.value = '至少填写一项覆盖值。'
    return
  }
  try {
    await ticketAdminApi.savePurchaseRule(String(purchaseForm.programId).trim(), payload)
    notice.value = `节目 ${purchaseForm.programId} 的限购覆盖已保存。`
    resetPurchase()
    await loadPurchaseRules()
  } catch (cause) {
    error.value = describeRequestError(cause, '保存限购覆盖失败，请稍后重试。')
  }
}

async function removePurchase(rule) {
  if (!window.confirm(`确认删除节目 ${rule.programId} 的限购覆盖？`)) return
  error.value = ''
  try {
    await ticketAdminApi.deletePurchaseRule(rule.programId)
    notice.value = `节目 ${rule.programId} 的限购覆盖已删除。`
    await loadPurchaseRules()
  } catch (cause) {
    error.value = describeRequestError(cause, '删除限购覆盖失败，请稍后重试。')
  }
}

function blankRiskForm() {
  return {
    id: null,
    ruleCode: '',
    ruleName: '',
    ruleType: 'NEW_ACCOUNT_LARGE_QUANTITY',
    paramsJson: '{"accountAgeDays":7,"minQuantity":4}',
    action: 'CHALLENGE',
    priority: 100,
    enabled: true,
    description: ''
  }
}

function resetRiskForm() {
  Object.assign(riskForm, blankRiskForm())
}

async function loadRiskRules() {
  loading.value = true
  error.value = ''
  try {
    const data = await ticketAdminApi.listRiskRules()
    riskRules.value = Array.isArray(data) ? data : []
  } catch (cause) {
    error.value = describeRequestError(cause, '风控规则加载失败，请稍后重试。')
  } finally {
    loading.value = false
  }
}

function editRisk(rule) {
  Object.assign(riskForm, {
    id: rule.id,
    ruleCode: rule.ruleCode || '',
    ruleName: rule.ruleName || '',
    ruleType: rule.ruleType || '',
    paramsJson: rule.paramsJson || '{}',
    action: rule.action || 'CHALLENGE',
    priority: rule.priority ?? 100,
    enabled: Boolean(rule.enabled),
    description: rule.description || ''
  })
}

async function submitRisk() {
  error.value = ''
  notice.value = ''
  if (!riskForm.ruleCode.trim() || !riskForm.ruleName.trim() || !riskForm.ruleType.trim()) {
    error.value = '规则编码、名称与类型不能为空。'
    return
  }
  try {
    JSON.parse(riskForm.paramsJson)
  } catch {
    error.value = '规则参数必须是合法 JSON。'
    return
  }
  const payload = {
    ruleCode: riskForm.ruleCode.trim(),
    ruleName: riskForm.ruleName.trim(),
    ruleType: riskForm.ruleType.trim(),
    paramsJson: riskForm.paramsJson.trim(),
    action: riskForm.action,
    priority: Number(riskForm.priority) || 0,
    enabled: Boolean(riskForm.enabled),
    description: riskForm.description.trim()
  }
  try {
    if (riskForm.id) {
      await ticketAdminApi.updateRiskRule(riskForm.id, payload)
      notice.value = `风控规则 ${payload.ruleCode} 已更新。`
    } else {
      await ticketAdminApi.createRiskRule(payload)
      notice.value = `风控规则 ${payload.ruleCode} 已创建。`
    }
    resetRiskForm()
    await loadRiskRules()
  } catch (cause) {
    error.value = describeRequestError(cause, '保存风控规则失败，请检查规则参数。')
  }
}

async function toggleRisk(rule) {
  error.value = ''
  try {
    await ticketAdminApi.setRiskRuleEnabled(rule.id, !rule.enabled)
    notice.value = `风控规则 ${rule.ruleCode} 已${rule.enabled ? '停用' : '启用'}。`
    await loadRiskRules()
  } catch (cause) {
    error.value = describeRequestError(cause, '切换风控规则状态失败。')
  }
}

async function removeRisk(rule) {
  if (!window.confirm(`确认删除风控规则 ${rule.ruleCode}？`)) return
  error.value = ''
  try {
    await ticketAdminApi.deleteRiskRule(rule.id)
    notice.value = `风控规则 ${rule.ruleCode} 已删除。`
    await loadRiskRules()
  } catch (cause) {
    error.value = describeRequestError(cause, '删除风控规则失败。')
  }
}

async function loadBlacklist() {
  loading.value = true
  error.value = ''
  try {
    const data = await ticketAdminApi.listBlacklist()
    blacklist.value = Array.isArray(data) ? data : []
  } catch (cause) {
    error.value = describeRequestError(cause, '黑名单加载失败，请稍后重试。')
  } finally {
    loading.value = false
  }
}

async function submitBlacklist() {
  error.value = ''
  notice.value = ''
  if (!blacklistForm.subjectValue.trim()) {
    error.value = '请输入黑名单对象。'
    return
  }
  try {
    await ticketAdminApi.addBlacklist({
      subjectType: blacklistForm.subjectType,
      subjectValue: blacklistForm.subjectValue.trim(),
      reason: blacklistForm.reason.trim(),
      expireAt: blacklistForm.expireAt
        ? normalizeDateTimeForApi(blacklistForm.expireAt)
        : null
    })
    notice.value = '黑名单已保存。'
    blacklistForm.subjectValue = ''
    blacklistForm.reason = ''
    blacklistForm.expireAt = ''
    await loadBlacklist()
  } catch (cause) {
    error.value = describeRequestError(cause, '加入黑名单失败，请稍后重试。')
  }
}

async function removeBlacklistItem(item) {
  if (!window.confirm(`确认将 ${item.subjectValue} 移出黑名单？`)) return
  error.value = ''
  try {
    await ticketAdminApi.removeBlacklist(item.id)
    notice.value = '已移出黑名单。'
    await loadBlacklist()
  } catch (cause) {
    error.value = describeRequestError(cause, '移出黑名单失败。')
  }
}

async function runBackfill() {
  if (backfilling.value) return
  backfilling.value = true
  error.value = ''
  notice.value = ''
  backfillResult.value = null
  try {
    const payload = backfillFrom.value
      ? { fromPayTime: normalizeDateTimeForApi(backfillFrom.value) }
      : {}
    backfillResult.value = await ticketAdminApi.backfill(payload)
    notice.value = '补票巡检已执行完成。'
  } catch (cause) {
    error.value = describeRequestError(cause, '补票任务执行失败，请稍后重试。')
  } finally {
    backfilling.value = false
  }
}

async function loadVerifiers() {
  loading.value = true
  error.value = ''
  try {
    const data = await ticketAdminApi.listVerifiers(verifierFilterUserId.value.trim() || undefined)
    verifiers.value = Array.isArray(data) ? data : []
  } catch (cause) {
    error.value = describeRequestError(cause, '核销员授权列表加载失败。')
  } finally {
    loading.value = false
  }
}

function filterVerifiers() {
  loadVerifiers()
}

async function submitVerifier() {
  error.value = ''
  notice.value = ''
  if (!/^\d+$/.test(String(verifierForm.userId).trim())) {
    error.value = '请输入正确的核销员用户 ID。'
    return
  }
  try {
    await ticketAdminApi.grantVerifier({
      userId: String(verifierForm.userId).trim(),
      programId: optionalNumber(verifierForm.programId) ?? 0,
      showTimeId: optionalNumber(verifierForm.showTimeId) ?? 0
    })
    notice.value = '核销员授权已保存，目标用户需重新登录并获得 CHECKER 角色后生效。'
    verifierForm.userId = ''
    await loadVerifiers()
  } catch (cause) {
    error.value = describeRequestError(cause, '授予核销员权限失败。')
  }
}

async function disableVerifier(item) {
  if (!window.confirm(`确认停用用户 ${item.userId} 的这条核销授权？`)) return
  error.value = ''
  try {
    await ticketAdminApi.disableVerifier(item.id)
    notice.value = '核销授权已停用。'
    await loadVerifiers()
  } catch (cause) {
    error.value = describeRequestError(cause, '停用核销授权失败。')
  }
}

async function loadUsers() {
  loading.value = true
  error.value = ''
  try {
    const data = await ticketAdminApi.searchUsers({
      keyword: userKeyword.value.trim() || undefined,
      page: userPage.page,
      size: userPage.size
    })
    users.value = Array.isArray(data?.records) ? data.records : []
    userPage.total = Number(data?.total) || 0
    userPage.page = Number(data?.page) || userPage.page
  } catch (cause) {
    error.value = describeRequestError(cause, '用户列表加载失败，请稍后重试。')
  } finally {
    loading.value = false
  }
}

function searchUsers() {
  userPage.page = 1
  loadUsers()
}

function goUserPage(page) {
  if (page < 1 || page > userTotalPages.value || page === userPage.page || loading.value) return
  userPage.page = page
  loadUsers()
}

function isCurrentUser(user) {
  return String(authState.user?.id) === String(user.id)
}

async function changeUserRole(user, role) {
  if (role === user.role) return
  error.value = ''
  notice.value = ''
  try {
    await ticketAdminApi.changeUserRole(user.id, role)
    notice.value = `用户 ${user.id} 角色已更新为 ${role}，该用户需重新登录后生效。`
    await loadUsers()
  } catch (cause) {
    const message = describeRequestError(cause, '调整用户角色失败。')
    await loadUsers()
    error.value = message
  }
}
</script>

<template>
  <section class="page-shell">
    <div class="page-hero">
      <div>
        <h1><Ticket :size="30" />票务与权限管理</h1>
        <p class="page-lead">维护节目限购、风控规则、黑名单、补票、核销员授权与用户角色。</p>
      </div>
      <div class="admin-badge">
        <span>管理员</span>
        <small>操作会直接写入服务端，请谨慎确认</small>
      </div>
    </div>

    <div class="admin-tabs" role="tablist" aria-label="票务管理功能">
      <button
        v-for="tab in tabs"
        :key="tab.key"
        type="button"
        class="admin-tab"
        :class="{ active: activeSection === tab.key }"
        role="tab"
        :aria-selected="activeSection === tab.key"
        @click="selectSection(tab.key)"
      >
        {{ tab.label }}
      </button>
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

    <template v-if="activeSection === 'purchase'">
      <section v-if="purchaseDefaults" class="content-card">
        <div class="section-heading"><div><h2>全局默认规则</h2></div></div>
        <div class="es-facts">
          <div class="es-fact"><span>每账号每场限购</span><strong>{{ purchaseDefaults.maxPerAccount }} 张</strong></div>
          <div class="es-fact"><span>每证件每场限购</span><strong>{{ purchaseDefaults.maxPerId }} 张</strong></div>
          <div class="es-fact"><span>开演前核销窗口</span><strong>{{ purchaseDefaults.verifyEarlyMinutes }} 分钟</strong></div>
          <div class="es-fact"><span>开演后核销窗口</span><strong>{{ purchaseDefaults.verifyLateMinutes }} 分钟</strong></div>
        </div>
      </section>

      <section class="content-card">
        <div class="section-heading">
          <div><h2>节目级覆盖</h2></div>
          <div class="section-actions">
            <button type="button" class="btn btn-ghost btn-sm" :disabled="loading" @click="loadPurchaseRules">
              {{ loading ? '加载中…' : '刷新' }}
            </button>
          </div>
        </div>
        <form class="admin-form" @submit.prevent="submitPurchase">
          <div class="form-grid">
            <label class="field"><span>节目 ID</span><input v-model="purchaseForm.programId" type="text" inputmode="numeric" placeholder="必填" /></label>
            <label class="field"><span>每账号限购</span><input v-model="purchaseForm.maxPerAccount" type="number" min="1" max="6" placeholder="留空使用默认" /></label>
            <label class="field"><span>每证件限购</span><input v-model="purchaseForm.maxPerId" type="number" min="1" max="6" placeholder="留空使用默认" /></label>
            <label class="field"><span>开演前核销(分钟)</span><input v-model="purchaseForm.verifyEarlyMinutes" type="number" min="0" max="1440" placeholder="留空使用默认" /></label>
            <label class="field"><span>开演后核销(分钟)</span><input v-model="purchaseForm.verifyLateMinutes" type="number" min="0" max="1440" placeholder="留空使用默认" /></label>
          </div>
          <div class="form-actions">
            <button type="submit" class="btn btn-primary btn-sm">保存覆盖</button>
            <button type="button" class="btn btn-ghost btn-sm" @click="resetPurchase">清空</button>
          </div>
        </form>
      </section>

      <section class="content-card">
        <div class="section-heading"><div><h2>已配置覆盖</h2></div></div>
        <div v-if="loading" class="table-loading">正在加载限购覆盖…</div>
        <div v-else-if="purchaseOverrides.length === 0" class="empty-inline">暂无节目覆盖，全部使用全局默认。</div>
        <div v-else class="table-wrap">
          <table class="data-table">
            <thead><tr><th>节目 ID</th><th>每账号</th><th>每证件</th><th>开演前核销</th><th>开演后核销</th><th>操作</th></tr></thead>
            <tbody>
              <tr v-for="rule in purchaseOverrides" :key="rule.programId">
                <td>{{ rule.programId }}</td>
                <td>{{ rule.maxPerAccount ?? '默认' }}</td>
                <td>{{ rule.maxPerId ?? '默认' }}</td>
                <td>{{ rule.verifyEarlyMinutes ?? '默认' }}</td>
                <td>{{ rule.verifyLateMinutes ?? '默认' }}</td>
                <td><div class="table-actions"><button type="button" class="text-action" @click="editPurchase(rule)">编辑</button><button type="button" class="text-action text-danger" @click="removePurchase(rule)">删除</button></div></td>
              </tr>
            </tbody>
          </table>
        </div>
      </section>
    </template>

    <template v-else-if="activeSection === 'risk'">
      <section class="content-card">
        <div class="section-heading">
          <div><h2>{{ riskForm.id ? '编辑风控规则' : '新增风控规则' }}</h2></div>
          <div class="section-actions"><button type="button" class="btn btn-ghost btn-sm" :disabled="loading" @click="loadRiskRules">{{ loading ? '加载中…' : '刷新' }}</button></div>
        </div>
        <form class="admin-form" @submit.prevent="submitRisk">
          <div class="form-grid">
            <label class="field"><span>规则编码</span><input v-model="riskForm.ruleCode" type="text" maxlength="64" placeholder="例如 IP_ORDER_VELOCITY" /></label>
            <label class="field"><span>规则名称</span><input v-model="riskForm.ruleName" type="text" maxlength="100" /></label>
            <label class="field"><span>规则类型</span><input v-model="riskForm.ruleType" type="text" list="risk-rule-types" /></label>
            <label class="field"><span>动作</span><select v-model="riskForm.action"><option value="ALLOW">ALLOW</option><option value="CHALLENGE">CHALLENGE</option><option value="REJECT">REJECT</option></select></label>
            <label class="field"><span>优先级</span><input v-model="riskForm.priority" type="number" /></label>
            <label class="field field-check"><span>启用</span><input v-model="riskForm.enabled" type="checkbox" /></label>
            <label class="field field-wide"><span>参数 JSON</span><input v-model="riskForm.paramsJson" type="text" /></label>
            <label class="field field-wide"><span>说明</span><input v-model="riskForm.description" type="text" maxlength="255" /></label>
          </div>
          <datalist id="risk-rule-types"><option v-for="type in riskTypeOptions" :key="type" :value="type" /></datalist>
          <div class="form-actions">
            <button type="submit" class="btn btn-primary btn-sm">{{ riskForm.id ? '保存修改' : '新增规则' }}</button>
            <button type="button" class="btn btn-ghost btn-sm" @click="resetRiskForm">重置</button>
          </div>
        </form>
      </section>
      <section class="content-card">
        <div class="section-heading"><div><h2>风控规则列表</h2></div></div>
        <div v-if="loading" class="table-loading">正在加载风控规则…</div>
        <div v-else-if="riskRules.length === 0" class="empty-inline">暂无风控规则。</div>
        <div v-else class="table-wrap">
          <table class="data-table">
            <thead><tr><th>规则</th><th>类型</th><th>动作</th><th>参数</th><th>优先级</th><th>状态</th><th>操作</th></tr></thead>
            <tbody>
              <tr v-for="rule in riskRules" :key="rule.id">
                <td><div class="table-primary">{{ rule.ruleName }}</div><div class="table-secondary">{{ rule.ruleCode }}</div></td>
                <td>{{ rule.ruleType }}</td>
                <td>{{ rule.action }}</td>
                <td><code class="param-code">{{ rule.paramsJson }}</code></td>
                <td>{{ rule.priority }}</td>
                <td><span class="status-pill" :class="rule.enabled ? 'tone-success' : 'tone-muted'">{{ rule.enabled ? '启用' : '停用' }}</span></td>
                <td><div class="table-actions"><button type="button" class="text-action" @click="editRisk(rule)">编辑</button><button type="button" class="text-action" @click="toggleRisk(rule)">{{ rule.enabled ? '停用' : '启用' }}</button><button type="button" class="text-action text-danger" @click="removeRisk(rule)">删除</button></div></td>
              </tr>
            </tbody>
          </table>
        </div>
      </section>
    </template>

    <template v-else-if="activeSection === 'blacklist'">
      <section class="content-card">
        <div class="section-heading"><div><h2>加入黑名单</h2></div><div class="section-actions"><button type="button" class="btn btn-ghost btn-sm" :disabled="loading" @click="loadBlacklist">{{ loading ? '加载中…' : '刷新' }}</button></div></div>
        <p class="section-hint">USER/IP 填原值；DEVICE/ID 填原始标识，服务端会哈希后保存。重复加入会更新原因与过期时间。</p>
        <form class="admin-form" @submit.prevent="submitBlacklist">
          <div class="form-grid">
            <label class="field"><span>对象类型</span><select v-model="blacklistForm.subjectType"><option value="USER">USER（用户）</option><option value="IP">IP</option><option value="DEVICE">DEVICE（设备）</option><option value="ID">ID（证件）</option></select></label>
            <label class="field"><span>对象值</span><input v-model="blacklistForm.subjectValue" type="text" maxlength="255" /></label>
            <label class="field"><span>原因</span><input v-model="blacklistForm.reason" type="text" maxlength="255" /></label>
            <label class="field"><span>过期时间（可选）</span><input v-model="blacklistForm.expireAt" type="datetime-local" /></label>
          </div>
          <div class="form-actions"><button type="submit" class="btn btn-primary btn-sm">加入黑名单</button></div>
        </form>
      </section>
      <section class="content-card">
        <div class="section-heading"><div><h2>黑名单列表</h2></div></div>
        <div v-if="loading" class="table-loading">正在加载黑名单…</div>
        <div v-else-if="blacklist.length === 0" class="empty-inline">暂无黑名单记录。</div>
        <div v-else class="table-wrap">
          <table class="data-table">
            <thead><tr><th>类型</th><th>对象值</th><th>原因</th><th>过期时间</th><th>状态</th><th>操作</th></tr></thead>
            <tbody>
              <tr v-for="item in blacklist" :key="item.id">
                <td>{{ item.subjectType }}</td>
                <td><code>{{ item.subjectValue }}</code></td>
                <td>{{ item.reason || '—' }}</td>
                <td>{{ item.expireAt ? formatDateTime(item.expireAt) : '长期' }}</td>
                <td><span class="status-pill" :class="item.enabled ? 'tone-success' : 'tone-muted'">{{ item.enabled ? '生效' : '已失效' }}</span></td>
                <td><button type="button" class="text-action text-danger" @click="removeBlacklistItem(item)">移出</button></td>
              </tr>
            </tbody>
          </table>
        </div>
      </section>
    </template>

    <template v-else-if="activeSection === 'backfill'">
      <section class="content-card">
        <div class="section-heading"><div><h2>历史已支付订单补票</h2></div></div>
        <p class="section-hint">补齐支付成功事件丢失或历史订单缺失的电子票；不填开始时间时默认回看最近 24 小时。已进入自动退款流程的订单不会被补票。</p>
        <form class="admin-form" @submit.prevent="runBackfill">
          <div class="form-grid">
            <label class="field"><span>支付时间起点（可选）</span><input v-model="backfillFrom" type="datetime-local" /></label>
          </div>
          <div class="form-actions">
            <button type="submit" class="btn btn-primary btn-sm" :disabled="backfilling">{{ backfilling ? '补票任务执行中…' : '执行补票' }}</button>
          </div>
        </form>
        <div v-if="backfillResult" class="es-facts">
          <div class="es-fact"><span>扫描订单</span><strong>{{ backfillResult.scanned }}</strong></div>
          <div class="es-fact"><span>补票成功</span><strong>{{ backfillResult.issued }}</strong></div>
          <div class="es-fact"><span>发起自动退款</span><strong>{{ backfillResult.refundRequested }}</strong></div>
          <div class="es-fact"><span>跳过</span><strong>{{ backfillResult.skipped }}</strong></div>
          <div class="es-fact"><span>失败</span><strong>{{ backfillResult.failed }}</strong></div>
        </div>
      </section>
    </template>

    <template v-else-if="activeSection === 'verifiers'">
      <section class="content-card">
        <div class="section-heading"><div><h2>授予核销权限</h2></div><div class="section-actions"><button type="button" class="btn btn-ghost btn-sm" :disabled="loading" @click="loadVerifiers">{{ loading ? '加载中…' : '刷新' }}</button></div></div>
        <p class="section-hint">只能给 CHECKER/ADMIN 角色授权；节目 ID 与场次 ID 填 0 表示不限定。修改用户角色后对方需重新登录。</p>
        <form class="admin-form" @submit.prevent="submitVerifier">
          <div class="form-grid">
            <label class="field"><span>核销员用户 ID</span><input v-model="verifierForm.userId" type="text" inputmode="numeric" /></label>
            <label class="field"><span>节目 ID（0 不限）</span><input v-model="verifierForm.programId" type="text" inputmode="numeric" /></label>
            <label class="field"><span>场次 ID（0 不限）</span><input v-model="verifierForm.showTimeId" type="text" inputmode="numeric" /></label>
          </div>
          <div class="form-actions"><button type="submit" class="btn btn-primary btn-sm">保存授权</button></div>
        </form>
      </section>
      <section class="content-card">
        <div class="section-heading">
          <div><h2>核销员授权列表</h2></div>
          <form class="inline-search" @submit.prevent="filterVerifiers"><input v-model="verifierFilterUserId" type="search" placeholder="按用户 ID 筛选" /><button type="submit" class="btn btn-ghost btn-sm">筛选</button></form>
        </div>
        <div v-if="loading" class="table-loading">正在加载授权…</div>
        <div v-else-if="verifiers.length === 0" class="empty-inline">暂无核销员授权。</div>
        <div v-else class="table-wrap">
          <table class="data-table">
            <thead><tr><th>用户 ID</th><th>节目 ID</th><th>场次 ID</th><th>状态</th><th>授权人</th><th>操作</th></tr></thead>
            <tbody>
              <tr v-for="item in verifiers" :key="item.id">
                <td>{{ item.userId }}</td>
                <td>{{ Number(item.programId) === 0 ? '不限' : item.programId }}</td>
                <td>{{ Number(item.showTimeId) === 0 ? '不限' : item.showTimeId }}</td>
                <td><span class="status-pill" :class="item.enabled ? 'tone-success' : 'tone-muted'">{{ item.enabled ? '生效' : '已停用' }}</span></td>
                <td>{{ item.createdBy }}</td>
                <td><button v-if="item.enabled" type="button" class="text-action text-danger" @click="disableVerifier(item)">停用</button></td>
              </tr>
            </tbody>
          </table>
        </div>
      </section>
    </template>

    <template v-else>
      <section class="content-card">
        <div class="section-heading">
          <div><h2>用户搜索与角色管理</h2></div>
          <form class="inline-search" @submit.prevent="searchUsers">
            <input v-model="userKeyword" type="search" placeholder="手机号/昵称/邮箱/用户ID" maxlength="100" />
            <button type="submit" class="btn btn-ghost btn-sm" :disabled="loading">搜索</button>
          </form>
        </div>
        <p class="section-hint">调整角色会立即撤销目标用户的全部登录会话，对方必须重新登录才会拿到新角色声明；不能修改当前登录账号的角色。</p>
        <div v-if="loading" class="table-loading">正在加载用户…</div>
        <div v-else-if="users.length === 0" class="empty-inline">没有匹配的用户。</div>
        <div v-else class="table-wrap">
          <table class="data-table">
            <thead><tr><th>用户 ID</th><th>昵称</th><th>手机号 / 邮箱</th><th>角色</th><th>状态</th></tr></thead>
            <tbody>
              <tr v-for="user in users" :key="user.id">
                <td>{{ user.id }}</td>
                <td class="table-primary">{{ user.nickName || '—' }}</td>
                <td><div>{{ user.mobile || '—' }}</div><div class="table-secondary">{{ user.email || '—' }}</div></td>
                <td>
                  <select
                    :value="user.role"
                    :disabled="isCurrentUser(user)"
                    aria-label="用户角色"
                    @change="changeUserRole(user, $event.target.value)"
                  >
                    <option v-for="option in roleOptions" :key="option.value" :value="option.value">{{ option.label }}</option>
                  </select>
                  <span v-if="isCurrentUser(user)" class="muted-text"> 当前登录账号</span>
                </td>
                <td><span class="status-pill" :class="Number(user.status) === 1 ? 'tone-success' : 'tone-muted'">{{ Number(user.status) === 1 ? '启用' : '禁用' }}</span></td>
              </tr>
            </tbody>
          </table>
        </div>
        <nav v-if="userTotalPages > 1" class="pagination" aria-label="用户分页">
          <button type="button" class="page-button" :disabled="userPage.page <= 1 || loading" @click="goUserPage(userPage.page - 1)">上一页</button>
          <span class="pagination-summary">第 {{ userPage.page }} / {{ userTotalPages }} 页</span>
          <button type="button" class="page-button" :disabled="userPage.page >= userTotalPages || loading" @click="goUserPage(userPage.page + 1)">下一页</button>
        </nav>
      </section>
    </template>
  </section>
</template>

<style scoped>
.field-wide {
  grid-column: 1 / -1;
}

.field-check {
  align-items: flex-start;
}

.param-code {
  display: inline-block;
  max-width: 260px;
  white-space: normal;
  word-break: break-all;
}
</style>
