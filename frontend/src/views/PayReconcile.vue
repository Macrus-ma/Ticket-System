<script setup>
import { RefreshCw, ReceiptText } from '@lucide/vue'
import { onMounted, ref } from 'vue'
import { describeRequestError } from '../api/http'
import { payApi } from '../api/pay'
import { formatDateTime, formatMoney } from '../utils/format'

const batches = ref([])
const selected = ref(null)
const loading = ref(false)
const detailLoading = ref(false)
const error = ref('')

const sourceLabels = {
  BILL: '日账单',
  BILL_FALLBACK: '账单降级查单',
  QUERY_ONLY: '逐笔查单'
}

const statusLabels = {
  RUNNING: '执行中',
  SUCCESS: '成功',
  PARTIAL: '部分完成',
  FAILED: '失败'
}

onMounted(loadBatches)

async function loadBatches() {
  loading.value = true
  error.value = ''
  try {
    batches.value = (await payApi.listReconcileBatches()) || []
    if (batches.value.length && !selected.value) {
      await selectBatch(batches.value[0].batchNo)
    }
  } catch (requestError) {
    error.value = describeRequestError(requestError, '加载对账批次失败，请稍后重试。')
  } finally {
    loading.value = false
  }
}

async function selectBatch(batchNo) {
  detailLoading.value = true
  error.value = ''
  try {
    selected.value = await payApi.getReconcileReport(batchNo)
  } catch (requestError) {
    error.value = describeRequestError(requestError, '加载对账差异失败，请稍后重试。')
  } finally {
    detailLoading.value = false
  }
}

function label(map, value) {
  return map[value] || value || '—'
}
</script>

<template>
  <section class="page-shell reconcile-page">
    <div class="page-hero">
      <div>
        <h1><ReceiptText :size="30" />渠道对账</h1>
        <p class="page-lead">
          只读查看 T+1 渠道对账批次与差异明细；主对账只报告差异，不自动修改支付或退款状态。
        </p>
      </div>
      <div class="section-actions">
        <button type="button" class="btn btn-ghost btn-sm" :disabled="loading" @click="loadBatches">
          <RefreshCw :size="16" />刷新
        </button>
      </div>
    </div>

    <div v-if="error" class="reconcile-error" role="alert">{{ error }}</div>

    <div class="reconcile-panel">
      <h2>最近对账批次</h2>
      <div v-if="loading" class="reconcile-empty">正在加载对账批次…</div>
      <div v-else-if="!batches.length" class="reconcile-empty">暂无对账批次。</div>
      <div v-else class="reconcile-table-wrap">
        <table class="reconcile-table">
          <thead>
            <tr>
              <th>批次号</th>
              <th>渠道</th>
              <th>来源</th>
              <th>对账窗口</th>
              <th>状态</th>
              <th>本地支付/退款</th>
              <th>账单流水</th>
              <th>差异数</th>
              <th>完成时间</th>
              <th>操作</th>
            </tr>
          </thead>
          <tbody>
            <tr
              v-for="batch in batches"
              :key="batch.batchNo"
              :class="{ selected: selected?.batch?.batchNo === batch.batchNo }"
            >
              <td class="mono">{{ batch.batchNo }}</td>
              <td>{{ batch.channel }}</td>
              <td>{{ label(sourceLabels, batch.source) }}</td>
              <td class="window">{{ formatDateTime(batch.windowStart) }} ~ {{ formatDateTime(batch.windowEnd) }}</td>
              <td>
                <span class="status-chip" :class="`status-${batch.status?.toLowerCase()}`">
                  {{ label(statusLabels, batch.status) }}
                </span>
              </td>
              <td>{{ batch.scannedPaymentCount }} / {{ batch.scannedRefundCount }}</td>
              <td>{{ batch.channelBillCount }}</td>
              <td>{{ batch.findingCount }}</td>
              <td>{{ formatDateTime(batch.finishedAt) }}</td>
              <td>
                <button
                  type="button"
                  class="btn btn-ghost btn-sm"
                  :disabled="detailLoading"
                  @click="selectBatch(batch.batchNo)"
                >
                  查看差异
                </button>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
      <p v-if="selected?.batch?.errorMessage" class="reconcile-note">{{ selected.batch.errorMessage }}</p>
    </div>

    <div v-if="selected" class="reconcile-panel">
      <h2>
        差异明细
        <span class="batch-tag">{{ selected.batch.batchNo }}</span>
      </h2>
      <div v-if="detailLoading" class="reconcile-empty">正在加载差异明细…</div>
      <div v-else-if="!selected.findings?.length" class="reconcile-empty">本批次未发现差异。</div>
      <div v-else class="reconcile-table-wrap">
        <table class="reconcile-table findings-table">
          <thead>
            <tr>
              <th>类型</th>
              <th>级别</th>
              <th>业务单号</th>
              <th>订单号</th>
              <th>本地状态</th>
              <th>渠道状态</th>
              <th>本地金额</th>
              <th>渠道金额</th>
              <th>说明</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="finding in selected.findings" :key="finding.id">
              <td>
                <div class="finding-label">{{ finding.findingLabel || finding.findingType }}</div>
                <div class="finding-code">{{ finding.findingType }}</div>
              </td>
              <td>
                <span class="severity-chip" :class="`severity-${finding.severity?.toLowerCase()}`">
                  {{ finding.severity }}
                </span>
              </td>
              <td class="mono">{{ finding.bizNo }}</td>
              <td class="mono">{{ finding.orderNumber || '—' }}</td>
              <td>{{ finding.localStatus || '—' }}</td>
              <td>{{ finding.channelStatus || '—' }}</td>
              <td>{{ finding.localAmount == null ? '—' : formatMoney(finding.localAmount) }}</td>
              <td>{{ finding.channelAmount == null ? '—' : formatMoney(finding.channelAmount) }}</td>
              <td class="detail-cell">{{ finding.detail }}</td>
            </tr>
          </tbody>
        </table>
      </div>
    </div>

    <p class="reconcile-hint">
      如需补跑指定窗口，请由管理员调用 <code>POST /api/pay/admin/reconcile</code>；本页不提供自动修复操作。
    </p>
  </section>
</template>

<style scoped>
.reconcile-page {
  display: flex;
  flex-direction: column;
  gap: 20px;
}

.reconcile-panel {
  background: #fff;
  border: 1px solid #e8e8e8;
  border-radius: 16px;
  padding: 20px;
  box-shadow: 0 8px 26px rgba(31, 35, 41, 0.04);
}

.reconcile-panel h2 {
  display: flex;
  align-items: center;
  gap: 10px;
  margin: 0 0 14px;
  font-size: 18px;
}

.batch-tag {
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  font-size: 12px;
  color: #7a5b18;
  background: #fff6df;
  border-radius: 999px;
  padding: 3px 10px;
}

.reconcile-table-wrap {
  overflow-x: auto;
}

.reconcile-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 13px;
  white-space: nowrap;
}

.reconcile-table th,
.reconcile-table td {
  padding: 10px 12px;
  border-bottom: 1px solid #f0f0f0;
  text-align: left;
  vertical-align: top;
}

.reconcile-table th {
  color: #6b7280;
  font-weight: 600;
  background: #fafafa;
}

.reconcile-table tbody tr.selected {
  background: #fffaf0;
}

.reconcile-table .mono {
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  font-size: 12px;
}

.reconcile-table .window {
  white-space: normal;
  min-width: 190px;
}

.findings-table {
  white-space: normal;
}

.findings-table .detail-cell {
  min-width: 240px;
  color: #4b5563;
  line-height: 1.6;
}

.finding-label {
  font-weight: 600;
  color: #1f2329;
}

.finding-code {
  margin-top: 3px;
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  font-size: 11px;
  color: #9ca3af;
}

.status-chip,
.severity-chip {
  display: inline-block;
  border-radius: 999px;
  padding: 2px 9px;
  font-size: 12px;
  font-weight: 600;
}

.status-success { color: #166534; background: #dcfce7; }
.status-partial { color: #92400e; background: #fef3c7; }
.status-failed { color: #991b1b; background: #fee2e2; }
.status-running { color: #1e40af; background: #dbeafe; }
.severity-error { color: #991b1b; background: #fee2e2; }
.severity-warn { color: #92400e; background: #fef3c7; }
.severity-info { color: #1e40af; background: #dbeafe; }

.reconcile-empty {
  padding: 26px;
  text-align: center;
  color: #8a8f98;
  background: #fafafa;
  border-radius: 12px;
}

.reconcile-error {
  padding: 12px 16px;
  color: #991b1b;
  background: #fef2f2;
  border: 1px solid #fecaca;
  border-radius: 12px;
}

.reconcile-note {
  margin: 12px 0 0;
  color: #92400e;
  font-size: 13px;
}

.reconcile-hint {
  margin: 0;
  color: #6b7280;
  font-size: 13px;
}

.reconcile-hint code {
  color: #374151;
  background: #f3f4f6;
  padding: 2px 6px;
  border-radius: 6px;
}
</style>
