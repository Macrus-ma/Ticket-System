<#
.SYNOPSIS
    故障注入：对同一支付单重复投递 Mock 支付回调，验证支付/订单链路的幂等。

.DESCRIPTION
    背景（与代码对齐）：
      * PaymentCallbackServiceImpl 按 outOrderNo 查支付单并校验渠道/金额，RefundPersistenceService.confirmPayment
        对支付单做 CAS 1->3，同时写 PAID 通知；PayOrderNotificationService 至少一次重试投递；
      * 订单服务 markPaid 是 CAS 1->3，重复通知不会重复变更状态，也不会重复确认座位。
    预期结果：
      * 每次回调都返回 code=0；
      * 支付单最终 status=3（已支付）且始终只有一个 outOrderNo；
      * 订单最终 status=3（已支付），库存只扣一次。

    用法一（推荐，带 JWT 自动查支付单）：
      $env:LT_JWT = '<登录接口返回的 token>'
      .\tools\chaos\duplicate-pay-callback.ps1 -OrderNumber <订单号> -Token $env:LT_JWT -Times 5

    用法二（已知支付单号/金额，不需要 JWT）：
      .\tools\chaos\duplicate-pay-callback.ps1 -OutOrderNo P<订单号> -Amount 180 -Times 5

.PARAMETER OrderNumber
    业务订单号，用于查询支付单和校验订单状态。

.PARAMETER Token
    下单用户 JWT。传了 OrderNumber 时必填，用于 GET 支付单/订单详情。

.PARAMETER OutOrderNo
    直接指定支付单号（形如 P+订单号）。与 OrderNumber 二选一。

.PARAMETER Amount
    回调金额，必须与支付单金额一致；传 OrderNumber 时可省略（自动取支付单金额）。

.PARAMETER TradeNumber
    渠道交易号；默认按时间生成且所有重复回调使用同一个值，模拟渠道重投同一笔交易。

.PARAMETER Times
    回调次数，默认 5，至少 2。

.PARAMETER BaseUrl
    网关地址，默认 http://localhost:8080。

.EXAMPLE
    .\tools\chaos\duplicate-pay-callback.ps1 -OrderNumber '9000000000000000010001' -Token $env:LT_JWT
#>
[CmdletBinding()]
param(
    [string]$OrderNumber = '',

    [string]$Token = '',

    [string]$OutOrderNo = '',

    [decimal]$Amount = 0,

    [string]$TradeNumber = '',

    [int]$Times = 5,

    [string]$BaseUrl = 'http://localhost:8080',

    [int]$TimeoutSec = 30
)

$ErrorActionPreference = 'Stop'

function Write-Step([string]$Text) { Write-Host "[PayDup] $Text" -ForegroundColor Cyan }
function Write-Ok([string]$Text) { Write-Host "[PayDup][ OK ] $Text" -ForegroundColor Green }
function Write-Warn([string]$Text) { Write-Host "[PayDup][WARN] $Text" -ForegroundColor Yellow }
function Write-Fail([string]$Text) { Write-Host "[PayDup][FAIL] $Text" -ForegroundColor Red }

# Windows PowerShell 5.1 对字符串 body 使用 ANSI 编码，中文字段会乱码；统一转 UTF-8 字节发送
function Send-Json {
    param(
        [string]$Method,
        [string]$Path,
        $BodyObject,
        $Headers
    )
    $params = @{
        Method      = $Method
        Uri         = "$BaseUrl$Path"
        ContentType = 'application/json; charset=utf-8'
        TimeoutSec  = $TimeoutSec
    }
    if ($null -ne $BodyObject) {
        $json = $BodyObject | ConvertTo-Json -Depth 8 -Compress
        $params.Body = [System.Text.Encoding]::UTF8.GetBytes($json)
    }
    if ($null -ne $Headers) { $params.Headers = $Headers }
    return Invoke-RestMethod @params
}

function Get-HttpErrorBody {
    param($ErrorRecord)
    $response = $ErrorRecord.Exception.Response
    if ($null -eq $response) {
        return [pscustomobject]@{ StatusCode = -1; Body = $ErrorRecord.Exception.Message }
    }
    $statusCode = -1
    try { $statusCode = [int]$response.StatusCode } catch { }
    $body = ''
    try {
        $stream = $response.GetResponseStream()
        if ($null -ne $stream) {
            $reader = New-Object System.IO.StreamReader($stream)
            $body = $reader.ReadToEnd()
            $reader.Close()
        }
    } catch {
        $body = $ErrorRecord.Exception.Message
    }
    return [pscustomobject]@{ StatusCode = $statusCode; Body = $body }
}

# ---------- 0. 参数校验 ----------
if ([string]::IsNullOrWhiteSpace($BaseUrl)) {
    Write-Fail 'BaseUrl 不能为空。'
    exit 2
}
$BaseUrl = $BaseUrl.TrimEnd('/')
if ([string]::IsNullOrWhiteSpace($OrderNumber) -and [string]::IsNullOrWhiteSpace($OutOrderNo)) {
    Write-Fail '必须提供 -OrderNumber（推荐）或 -OutOrderNo + -Amount。'
    Write-Host '示例：.\tools\chaos\duplicate-pay-callback.ps1 -OrderNumber 9000000000000000010001 -Token $env:LT_JWT'
    exit 2
}
if (-not [string]::IsNullOrWhiteSpace($OrderNumber) -and [string]::IsNullOrWhiteSpace($Token)) {
    Write-Fail '传 -OrderNumber 时需要通过 -Token 提供下单用户的 JWT（用于查询支付单与订单状态）。'
    Write-Host '获取方式：POST /api/user/auth/login，参考 tools/README.md；也可改用 -OutOrderNo + -Amount 直接回调。'
    exit 2
}
if ($Times -lt 2) {
    Write-Fail "-Times 至少为 2（重复回调才谈得上幂等），当前值：$Times"
    exit 2
}
if ([string]::IsNullOrWhiteSpace($TradeNumber)) {
    $TradeNumber = 'MOCKDUP-' + (Get-Date -Format 'yyyyMMddHHmmss')
}

$headers = $null
if (-not [string]::IsNullOrWhiteSpace($Token)) {
    $headers = @{ Authorization = "Bearer $Token" }
}

$script:failed = 0

# ---------- 1. 解析支付单 ----------
$payBill = $null
if (-not [string]::IsNullOrWhiteSpace($OrderNumber)) {
    Write-Step "查询订单 $OrderNumber 的支付单 ..."
    try {
        $payResponse = Send-Json -Method 'Get' -Path "/api/pay/payments/orders/$OrderNumber" -BodyObject $null -Headers $headers
        if ($payResponse.code -ne 0) {
            Write-Fail "查询支付单失败：code=$($payResponse.code) message=$($payResponse.message)"
            Write-Host '处理建议：先为订单创建支付单：POST /api/order/orders/<订单号>/pay（带同一个 JWT）；'
            Write-Host '          若订单尚未支付过，支付单 status=1 属正常，重复回调仍可验证幂等。'
            exit 1
        }
        $payBill = $payResponse.data
        if ([string]::IsNullOrWhiteSpace($OutOrderNo)) { $OutOrderNo = $payBill.outOrderNo }
        if ($Amount -le 0) { $Amount = [decimal]$payBill.amount }
    } catch {
        $errorInfo = Get-HttpErrorBody -ErrorRecord $_
        Write-Fail "查询支付单异常（HTTP $($errorInfo.StatusCode)）：$($errorInfo.Body)"
        Write-Host '处理建议：确认网关 8080 可用、JWT 未过期且是下单用户本人；也可改用 -OutOrderNo + -Amount 直接回调。'
        exit 1
    }
}

if ([string]::IsNullOrWhiteSpace($OutOrderNo)) {
    Write-Fail '未能确定支付单号 outOrderNo。请显式传 -OutOrderNo。'
    exit 2
}
if ($Amount -le 0) {
    Write-Fail '回调金额必须大于 0。请用 -Amount 指定（必须与支付单金额一致）。'
    exit 2
}

Write-Host ''
Write-Host '== 重复支付回调幂等验证 ==' -ForegroundColor Cyan
Write-Host "  网关地址 : $BaseUrl"
Write-Host "  订单号   : $(if ($OrderNumber) { $OrderNumber } else { '（未提供，跳过订单状态校验）' })"
Write-Host "  支付单号 : $OutOrderNo"
Write-Host "  回调金额 : $Amount"
Write-Host "  交易号   : $TradeNumber"
Write-Host "  回调次数 : $Times"
Write-Host ''

# ---------- 2. 连续投递重复回调 ----------
$callbackBody = @{
    outOrderNo  = $OutOrderNo
    tradeNumber = $TradeNumber
    amount      = $Amount
}
$successCalls = 0
for ($index = 1; $index -le $Times; $index++) {
    try {
        $response = Send-Json -Method 'Post' -Path '/api/pay/callback/mock' -BodyObject $callbackBody -Headers $null
        if ($response.code -eq 0) {
            $successCalls++
            Write-Ok ("第 {0}/{1} 次回调：HTTP 200 code=0 message={2}" -f $index, $Times, $response.message)
        } else {
            $script:failed++
            Write-Fail ("第 {0}/{1} 次回调：HTTP 200 code={2} message={3}" -f $index, $Times, $response.code, $response.message)
        }
    } catch {
        $errorInfo = Get-HttpErrorBody -ErrorRecord $_
        $script:failed++
        Write-Fail ("第 {0}/{1} 次回调异常：HTTP {2} body={3}" -f $index, $Times, $errorInfo.StatusCode, $errorInfo.Body)
    }
    Start-Sleep -Milliseconds 150
}

# ---------- 3. 校验最终状态 ----------
Write-Host ''
Write-Step '校验支付单与订单最终状态 ...'

if (-not [string]::IsNullOrWhiteSpace($OrderNumber)) {
    try {
        $finalPay = Send-Json -Method 'Get' -Path "/api/pay/payments/orders/$OrderNumber" -BodyObject $null -Headers $headers
        if ($finalPay.code -eq 0) {
            if ($finalPay.data.status -eq 3) {
                Write-Ok '支付单最终 status=3（已支付），重复回调未破坏支付单状态。'
            } else {
                $script:failed++
                Write-Fail "支付单最终 status=$($finalPay.data.status)，期望 3（已支付）。"
            }
            if ($finalPay.data.outOrderNo -ne $OutOrderNo) {
                $script:failed++
                Write-Fail "支付单号发生变化：$($finalPay.data.outOrderNo) != $OutOrderNo（疑似重复创建支付单）。"
            }
        } else {
            $script:failed++
            Write-Fail "复核支付单失败：code=$($finalPay.code) message=$($finalPay.message)"
        }
    } catch {
        $errorInfo = Get-HttpErrorBody -ErrorRecord $_
        $script:failed++
        Write-Fail "复核支付单异常（HTTP $($errorInfo.StatusCode)）：$($errorInfo.Body)"
    }

    try {
        $finalOrder = Send-Json -Method 'Get' -Path "/api/order/orders/$OrderNumber" -BodyObject $null -Headers $headers
        if ($finalOrder.code -eq 0) {
            if ($finalOrder.data.status -eq 3) {
                Write-Ok '订单最终 status=3（已支付）。'
            } else {
                $script:failed++
                Write-Fail "订单最终 status=$($finalOrder.data.status)，期望 3（已支付）。"
            }
        } else {
            $script:failed++
            Write-Fail "复核订单失败：code=$($finalOrder.code) message=$($finalOrder.message)"
        }
    } catch {
        $errorInfo = Get-HttpErrorBody -ErrorRecord $_
        $script:failed++
        Write-Fail "复核订单异常（HTTP $($errorInfo.StatusCode)）：$($errorInfo.Body)"
        Write-Host '提示：若订单是异步落单刚返回 pending，请等待 1~2 秒后重试本步骤。'
    }
}

# ---------- 4. 汇总 ----------
Write-Host ''
if ($script:failed -eq 0 -and $successCalls -eq $Times) {
    if ([string]::IsNullOrWhiteSpace($OrderNumber)) {
        Write-Host "PASS：$Times 次重复回调全部返回 code=0；因未提供 -OrderNumber，未校验支付单/订单最终状态。" -ForegroundColor Green
        Write-Host '如需完整验证，请补 -OrderNumber 与 -Token 重跑本脚本。' -ForegroundColor Yellow
    } else {
        Write-Host "PASS：$Times 次重复回调全部返回 code=0，支付单/订单保持已支付，未产生重复状态变更。" -ForegroundColor Green
    }
    Write-Host '建议再跑一次一致性断言，确认没有重复扣减库存：.\tools\chaos\run-chaos.ps1 -Auto -Scenario callback'
    exit 0
} else {
    Write-Host "FAIL：成功回调 $successCalls/$Times，失败断言 $($script:failed) 个。请查看上面日志。" -ForegroundColor Red
    Write-Host '排查方向：支付单状态机、订单 markPaid CAS、distributed lock 的 Redis 连接、订单是否已取消（取消后支付会触发自动退款）。'
    exit 1
}
