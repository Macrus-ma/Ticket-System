# 支付宝渠道对账冒烟脚本（管理员）
# 前置：支付服务已按 docs/alipay-integration.md 开启 ALIPAY 并配置沙箱凭据；管理员账号可用。
# 用法：.\docs\alipay-reconcile-smoke.ps1 -AdminAccount admin@example.test -AdminPassword '你的密码'
# 可选：-From 2026-12-19T00:00:00 -To 2026-12-20T00:00:00 -Channel ALIPAY
param(
    [string]$Gateway = 'http://localhost:8080',
    [Parameter(Mandatory = $true)][string]$AdminAccount,
    [Parameter(Mandatory = $true)][string]$AdminPassword,
    [string]$Channel = 'ALIPAY',
    [string]$From = '',
    [string]$To = ''
)

$ErrorActionPreference = 'Stop'

function Send-Json($method, $path, $bodyObject, $headers) {
    $json = $bodyObject | ConvertTo-Json -Depth 8
    $bytes = [System.Text.Encoding]::UTF8.GetBytes($json)
    $params = @{
        Method      = $method
        Uri         = "$Gateway$path"
        ContentType = 'application/json; charset=utf-8'
        Body        = $bytes
        TimeoutSec  = 120
    }
    if ($headers) { $params.Headers = $headers }
    return Invoke-RestMethod @params
}

$login = Send-Json 'Post' '/api/user/auth/login' @{ account = $AdminAccount; password = $AdminPassword } $null
if ($login.code -ne 0) {
    Write-Host "[FAIL] 管理员登录失败 code=$($login.code) message=$($login.message)" -ForegroundColor Red
    exit 1
}
$headers = @{ Authorization = "Bearer $($login.data.token)" }

$body = @{ channel = $Channel }
if ($From) { $body.from = $From }
if ($To) { $body.to = $To }

Write-Host "==> 执行渠道对账 channel=$Channel（from/to 为空时支付服务默认前一自然日）" -ForegroundColor Cyan
$run = Send-Json 'Post' '/api/pay/admin/reconcile' $body $headers
if ($run.code -ne 0) {
    Write-Host "[FAIL] 对账失败 code=$($run.code) message=$($run.message)" -ForegroundColor Red
    exit 1
}

$batch = $run.data.batch
Write-Host "[ OK ] 批次 $($batch.batchNo)" -ForegroundColor Green
Write-Host "      来源=$($batch.source) 状态=$($batch.status) 本地支付=$($batch.scannedPaymentCount) 本地退款=$($batch.scannedRefundCount) 账单流水=$($batch.channelBillCount) 差异=$($batch.findingCount)"
if ($batch.errorMessage) {
    Write-Host "      说明：$($batch.errorMessage)"
}

if ($run.data.findings -and $run.data.findings.Count -gt 0) {
    Write-Host '==> 差异明细' -ForegroundColor Cyan
    $run.data.findings | ForEach-Object {
        Write-Host ("      {0} [{1}] bizNo={2} local={3}/{4} channel={5}/{6} {7}" -f `
            $_.findingType, $_.severity, $_.bizNo, $_.localStatus, $_.localAmount, `
            $_.channelStatus, $_.channelAmount, $_.detail)
    }
} else {
    Write-Host '      未发现差异。'
}

Write-Host '==> 最近对账批次' -ForegroundColor Cyan
$batches = Invoke-RestMethod -Uri "$Gateway/api/pay/admin/reconcile/batches?limit=5" -Headers $headers -TimeoutSec 30
if ($batches.code -ne 0) {
    Write-Host "[FAIL] 查询批次失败 code=$($batches.code) message=$($batches.message)" -ForegroundColor Red
    exit 1
}
$batches.data | ForEach-Object {
    Write-Host ("      {0} {1} {2} 差异={3}" -f $_.batchNo, $_.source, $_.status, $_.findingCount)
}
