<script setup>
import { TicketCheck } from '@lucide/vue'
import { Html5Qrcode } from 'html5-qrcode'
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { describeRequestError } from '../api/http'
import { ticketApi } from '../api/ticket'
import { useAuth } from '../composables/useAuth'
import { formatDateTime } from '../utils/format'

const { isAdmin } = useAuth()

const qrContent = ref('')
const ticketCode = ref('')
const holderName = ref('')
const idLast4 = ref('')
const verifying = ref(false)
const verifyError = ref('')
const verifyNotice = ref('')
const verifyResult = ref(null)

const scannerOpen = ref(false)
const scannerError = ref('')
let scanner = null
const scannerElementId = 'checker-qr-reader'

const revokeCode = ref('')
const revokeReason = ref('')
const revoking = ref(false)
const revokeError = ref('')
const revokeNotice = ref('')

const records = ref([])
const recordsLoading = ref(false)
const recordsError = ref('')
const recordResultFilter = ref('')
const recordPage = reactive({ page: 1, size: 10, total: 0 })
const recordTotalPages = computed(() =>
  Math.max(1, Math.ceil(recordPage.total / recordPage.size))
)

const resultOptions = [
  { value: '', label: '全部结果' },
  { value: 'SUCCESS', label: 'SUCCESS' },
  { value: 'ALREADY_USED', label: '已核销' },
  { value: 'ID_MISMATCH', label: '信息不匹配' },
  { value: 'OUT_OF_WINDOW', label: '超出时间窗' },
  { value: 'NO_PERMISSION', label: '无权限' },
  { value: 'NOT_FOUND', label: '查无此票' },
  { value: 'INVALID_STATUS', label: '状态不可核销' },
  { value: 'REVERSED', label: '已撤销' }
]

onMounted(() => {
  loadRecords()
})

onBeforeUnmount(() => {
  stopScanner()
})

async function startScanner() {
  if (scanner) return
  scannerError.value = ''
  if (!navigator.mediaDevices?.getUserMedia) {
    scannerError.value = '当前浏览器不支持摄像头扫码，请手工输入票码或二维码内容。'
    return
  }
  scannerOpen.value = true
  await nextTick()
  let instance
  try {
    instance = new Html5Qrcode(scannerElementId)
    scanner = instance
    await instance.start(
      { facingMode: 'environment' },
      { fps: 10, qrbox: { width: 240, height: 240 } },
      (decodedText) => {
        qrContent.value = decodedText
        verifyNotice.value = '已识别入场二维码，请补全观演人信息后核销。'
        stopScanner()
      },
      () => {}
    )
  } catch (error) {
    scanner = null
    scannerOpen.value = false
    try {
      instance?.clear?.()
    } catch {
      // 清理失败不影响手工输入核销
    }
    scannerError.value = `摄像头启动失败：${error?.message || '请检查浏览器摄像头权限，或使用手工输入。'}`
  }
}

async function stopScanner() {
  const instance = scanner
  scanner = null
  if (instance) {
    try {
      await instance.stop()
    } catch {
      // 摄像头可能已经停止
    }
    try {
      instance.clear()
    } catch {
      // 忽略清理异常
    }
  }
  scannerOpen.value = false
}

async function verify() {
  if (verifying.value) return
  verifyError.value = ''
  verifyNotice.value = ''
  verifyResult.value = null
  const qr = qrContent.value.trim()
  const code = ticketCode.value.trim()
  if (!qr && !code) {
    verifyError.value = '请扫码或输入票码。'
    return
  }
  if (!holderName.value.trim()) {
    verifyError.value = '请输入观演人姓名。'
    return
  }
  if (idLast4.value.trim().length !== 4) {
    verifyError.value = '请输入证件号后 4 位。'
    return
  }
  verifying.value = true
  try {
    verifyResult.value = await ticketApi.verifyTicket({
      qrContent: qr || undefined,
      ticketCode: code || undefined,
      holderName: holderName.value.trim(),
      idLast4: idLast4.value.trim()
    })
    verifyNotice.value = '核销成功。'
    holderName.value = ''
    idLast4.value = ''
    qrContent.value = ''
    ticketCode.value = ''
    await loadRecords()
  } catch (error) {
    verifyError.value = describeRequestError(error, '核销失败，请核对票面与观演人信息。')
    await loadRecords()
  } finally {
    verifying.value = false
  }
}

async function revoke() {
  if (!isAdmin.value || revoking.value) return
  revokeError.value = ''
  revokeNotice.value = ''
  const value = revokeCode.value.trim()
  if (!value) {
    revokeError.value = '请输入或扫描要撤销核销的票码/二维码内容。'
    return
  }
  const payload = { reason: revokeReason.value.trim() || undefined }
  if (value.startsWith('TKT1.')) {
    payload.qrContent = value
  } else {
    payload.ticketCode = value
  }
  revoking.value = true
  try {
    await ticketApi.revokeVerify(payload)
    revokeNotice.value = '核销已撤销，电子票恢复为可入场并已记录审计日志。'
    revokeCode.value = ''
    revokeReason.value = ''
    await loadRecords()
  } catch (error) {
    revokeError.value = describeRequestError(error, '撤销核销失败，请确认满足开演前且核销后 30 分钟内。')
  } finally {
    revoking.value = false
  }
}

async function loadRecords() {
  recordsLoading.value = true
  recordsError.value = ''
  try {
    const data = await ticketApi.listVerifyRecords({
      page: recordPage.page,
      size: recordPage.size,
      result: recordResultFilter.value || undefined
    })
    records.value = Array.isArray(data?.records) ? data.records : []
    recordPage.total = Number(data?.total) || 0
    recordPage.page = Number(data?.page) || recordPage.page
  } catch (error) {
    records.value = []
    recordPage.total = 0
    recordsError.value = describeRequestError(error, '核销记录加载失败，请稍后重试。')
  } finally {
    recordsLoading.value = false
  }
}

function filterRecords() {
  recordPage.page = 1
  loadRecords()
}

function goRecordPage(page) {
  if (page < 1 || page > recordTotalPages.value || page === recordPage.page || recordsLoading.value) {
    return
  }
  recordPage.page = page
  loadRecords()
}

function actionLabel(action) {
  return Number(action) === 2 ? '撤销' : '核销'
}

function resultLabel(result) {
  const map = {
    SUCCESS: '成功',
    ALREADY_USED: '已核销',
    ID_MISMATCH: '信息不匹配',
    OUT_OF_WINDOW: '超出时间窗',
    NO_PERMISSION: '无权限',
    NOT_FOUND: '查无此票',
    INVALID_STATUS: '状态不可核销',
    REVERSED: '已撤销'
  }
  return map[result] || result || '—'
}
</script>

<template>
  <section class="page-shell checker-page">
    <div class="page-hero">
      <div>
        <h1><TicketCheck :size="30" />核销台</h1>
        <p class="page-lead">扫描入场二维码或输入票码，核对观演人姓名与证件后 4 位完成实名核销。</p>
      </div>
      <div class="admin-badge">
        <span>{{ isAdmin ? '管理员' : '核销员' }}</span>
        <small>核销与撤销都会写入审计记录</small>
      </div>
    </div>

    <div class="checker-layout">
      <section class="content-card checker-main">
        <div class="section-heading">
          <div><h2>扫码 / 输入核销</h2></div>
          <div class="section-actions">
            <button v-if="!scannerOpen" type="button" class="btn btn-primary btn-sm" @click="startScanner">开启摄像头扫码</button>
            <button v-else type="button" class="btn btn-ghost btn-sm" @click="stopScanner">停止扫码</button>
          </div>
        </div>
        <p class="section-hint">摄像头扫码需要浏览器权限；也为您保留手工输入。二维码内容由服务端验签后再查票。</p>
        <div v-if="scannerError" class="alert alert-warning" role="status">
          <span class="alert-mark">!</span><span>{{ scannerError }}</span>
        </div>
        <div v-if="scannerOpen" class="checker-scanner">
          <div :id="scannerElementId" class="qr-reader"></div>
        </div>
        <div v-if="verifyNotice" class="alert alert-success" role="status">
          <span class="alert-mark">✓</span><span>{{ verifyNotice }}</span>
        </div>
        <div v-if="verifyError" class="alert alert-error" role="alert">
          <span class="alert-mark">!</span><span>{{ verifyError }}</span>
        </div>

        <form class="admin-form" @submit.prevent="verify">
          <div class="form-grid">
            <label class="field field-wide">
              <span>二维码内容（扫码后自动填入，也可手工粘贴）</span>
              <input v-model="qrContent" type="text" autocomplete="off" placeholder="TKT1.票码.签名" />
            </label>
            <label class="field"><span>票码（也可手工输入）</span><input v-model="ticketCode" type="text" autocomplete="off" placeholder="16 位票码" /></label>
            <label class="field"><span>观演人姓名</span><input v-model="holderName" type="text" autocomplete="off" maxlength="50" /></label>
            <label class="field"><span>证件后 4 位</span><input v-model="idLast4" type="text" autocomplete="off" maxlength="4" /></label>
          </div>
          <div class="form-actions">
            <button type="submit" class="btn btn-primary" :disabled="verifying">
              <span v-if="verifying" class="spinner spinner-small" aria-hidden="true"></span>
              {{ verifying ? '核销中…' : '确认核销' }}
            </button>
            <button type="button" class="btn btn-ghost" :disabled="verifying" @click="qrContent = ''; ticketCode = ''; holderName = ''; idLast4 = ''; verifyError = ''; verifyNotice = ''; verifyResult = null">清空</button>
          </div>
        </form>

        <div v-if="verifyResult" class="content-card verify-result">
          <h3>核销成功</h3>
          <div class="verify-facts">
            <div><span>票码</span><strong>{{ verifyResult.ticketCode }}</strong></div>
            <div><span>演出</span><strong>{{ verifyResult.programTitle }}</strong></div>
            <div><span>场次</span><strong>{{ formatDateTime(verifyResult.showTime) }}</strong></div>
            <div><span>场馆</span><strong>{{ verifyResult.venueName || '—' }}</strong></div>
            <div><span>票档 / 座位</span><strong>{{ verifyResult.categoryName }} · {{ verifyResult.seatInfo || '未指定座位' }}</strong></div>
            <div><span>观演人</span><strong>{{ verifyResult.holderName }}</strong></div>
            <div><span>核销时间</span><strong>{{ formatDateTime(verifyResult.verifiedAt) }}</strong></div>
          </div>
        </div>
      </section>

      <aside class="checker-side">
        <section v-if="isAdmin" class="content-card">
          <div class="section-heading"><div><h2>撤销核销（管理员）</h2></div></div>
          <p class="section-hint">仅允许在开演前且距原核销不超过 30 分钟内撤销；写入审计日志，不恢复限购额度。</p>
          <div v-if="revokeNotice" class="alert alert-success" role="status">
            <span class="alert-mark">✓</span><span>{{ revokeNotice }}</span>
          </div>
          <div v-if="revokeError" class="alert alert-error" role="alert">
            <span class="alert-mark">!</span><span>{{ revokeError }}</span>
          </div>
          <form class="admin-form" @submit.prevent="revoke">
            <label class="field"><span>票码或二维码内容</span><input v-model="revokeCode" type="text" autocomplete="off" placeholder="票码或 TKT1..." /></label>
            <label class="field"><span>撤销原因（审计）</span><input v-model="revokeReason" type="text" maxlength="255" /></label>
            <div class="form-actions">
              <button type="submit" class="btn btn-danger-ghost btn-sm" :disabled="revoking">{{ revoking ? '撤销中…' : '撤销核销' }}</button>
            </div>
          </form>
        </section>

        <section class="content-card checker-records">
          <div class="section-heading">
            <div><h2>核销记录</h2></div>
            <form class="inline-search" @submit.prevent="filterRecords">
              <select v-model="recordResultFilter" aria-label="按结果筛选" @change="filterRecords">
                <option v-for="option in resultOptions" :key="option.value" :value="option.value">{{ option.label }}</option>
              </select>
              <button type="button" class="btn btn-ghost btn-sm" :disabled="recordsLoading" @click="loadRecords">{{ recordsLoading ? '加载中…' : '刷新' }}</button>
            </form>
          </div>
          <div v-if="recordsError" class="alert alert-error" role="alert">
            <span class="alert-mark">!</span><span>{{ recordsError }}</span>
          </div>
          <div v-if="recordsLoading" class="table-loading">正在加载核销记录…</div>
          <div v-else-if="records.length === 0" class="empty-inline">暂无核销记录。</div>
          <div v-else class="table-wrap">
            <table class="data-table">
              <thead><tr><th>时间</th><th>操作</th><th>结果</th><th>票码 / 订单</th><th>说明</th></tr></thead>
              <tbody>
                <tr v-for="log in records" :key="log.id">
                  <td>{{ formatDateTime(log.createTime) }}</td>
                  <td>{{ actionLabel(log.action) }}</td>
                  <td>
                    <span class="status-pill" :class="log.result === 'SUCCESS' ? 'tone-success' : log.result === 'REVERSED' ? 'tone-info' : 'tone-warning'">
                      {{ resultLabel(log.result) }}
                    </span>
                  </td>
                  <td><div class="table-primary">{{ log.ticketCode || '—' }}</div><div class="table-secondary">{{ log.orderNumber || '—' }}</div></td>
                  <td>{{ log.reason || log.failureCode || '—' }}</td>
                </tr>
              </tbody>
            </table>
          </div>
          <nav v-if="recordTotalPages > 1" class="pagination" aria-label="核销记录分页">
            <button type="button" class="page-button" :disabled="recordPage.page <= 1 || recordsLoading" @click="goRecordPage(recordPage.page - 1)">上一页</button>
            <span class="pagination-summary">第 {{ recordPage.page }} / {{ recordTotalPages }} 页</span>
            <button type="button" class="page-button" :disabled="recordPage.page >= recordTotalPages || recordsLoading" @click="goRecordPage(recordPage.page + 1)">下一页</button>
          </nav>
        </section>
      </aside>
    </div>
  </section>
</template>

<style scoped>
.checker-layout {
  display: grid;
  grid-template-columns: minmax(0, 1.05fr) minmax(0, 0.95fr);
  gap: 18px;
  align-items: start;
}

.checker-side {
  display: grid;
  gap: 18px;
}

.field-wide {
  grid-column: 1 / -1;
}

.checker-scanner {
  margin: 12px 0;
  padding: 10px;
  border: 1px solid var(--line-soft);
  border-radius: 14px;
  background: var(--surface-alt);
}

.qr-reader {
  width: 100%;
  min-height: 220px;
}

.verify-result {
  margin-top: 16px;
  padding: 16px;
  border: 1px solid var(--line-soft);
}

.verify-result h3 {
  margin: 0 0 10px;
}

.verify-facts {
  display: grid;
  gap: 8px;
}

.verify-facts div {
  display: flex;
  justify-content: space-between;
  gap: 12px;
  font-size: 13px;
}

.verify-facts span {
  color: var(--muted);
}

@media (max-width: 960px) {
  .checker-layout {
    grid-template-columns: 1fr;
  }
}
</style>
