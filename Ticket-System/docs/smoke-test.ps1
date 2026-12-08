# Ticket-System 端到端冒烟测试
# 用法：先启动全部服务，再在项目根目录执行  .\docs\smoke-test.ps1
param(
    [string]$Gateway = 'http://localhost:8080'
)

$ErrorActionPreference = 'Stop'
$script:failed = 0

function Assert-Ok($name, $response) {
    if ($null -eq $response) {
        Write-Host "[FAIL] $name 无响应" -ForegroundColor Red
        $script:failed++
        return $false
    }
    if ($response.code -ne 0) {
        Write-Host ("[FAIL] {0} code={1} message={2}" -f $name, $response.code, $response.message) -ForegroundColor Red
        $script:failed++
        return $false
    }
    Write-Host "[ OK ] $name" -ForegroundColor Green
    return $true
}

# Windows PowerShell 5.1 对字符串 body 使用 ANSI 编码，中文会乱码；统一转成 UTF-8 字节发送
function Send-Json($method, $path, $bodyObject, $headers) {
    $json = $bodyObject | ConvertTo-Json -Depth 6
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

Write-Host '==> 1. 登录普通用户' -ForegroundColor Cyan
$login = Send-Json 'Post' '/api/user/auth/login' @{ mobile = '13900000000'; password = '123456' } $null
if (-not (Assert-Ok '登录' $login)) { exit 1 }
$token = $login.data.token
$headers = @{ Authorization = "Bearer $token" }

Write-Host '==> 2. 节目列表 / 详情 / 票档' -ForegroundColor Cyan
Assert-Ok '节目列表' (Invoke-RestMethod "$Gateway/api/program/programs?page=1&size=10" -TimeoutSec 30) | Out-Null
Assert-Ok '节目详情' (Invoke-RestMethod "$Gateway/api/program/programs/1001" -TimeoutSec 30) | Out-Null
$categories = Invoke-RestMethod "$Gateway/api/program/programs/1001/categories" -TimeoutSec 30
Assert-Ok '票档列表' $categories | Out-Null
$categoryId = $categories.data[0].id

Write-Host '==> 3. 添加购票人' -ForegroundColor Cyan
$ticketUser = Send-Json 'Post' '/api/user/ticket-users' @{ name = '张三'; idType = 1; idNumber = '110101199001011234'; mobile = '13900000000' } $headers
Assert-Ok '添加购票人' $ticketUser | Out-Null
$ticketUserId = $ticketUser.data.id

Write-Host '==> 4. 下单 + 幂等验证' -ForegroundColor Cyan
$clientToken = [guid]::NewGuid().ToString()
$orderBody = @{ programId = 1001; categoryId = $categoryId; quantity = 1; ticketUserIds = @($ticketUserId); clientToken = $clientToken }
$order = Send-Json 'Post' '/api/order/orders' $orderBody $headers
Assert-Ok '创建订单' $order | Out-Null
$orderNumber = $order.data.orderNumber
$order2 = Send-Json 'Post' '/api/order/orders' $orderBody $headers
if ($order2.data.orderNumber -eq $orderNumber) {
    Write-Host '[ OK ] 幂等：重复下单返回同一订单号' -ForegroundColor Green
} else {
    Write-Host '[FAIL] 幂等失败：重复下单生成了不同订单号' -ForegroundColor Red
    $script:failed++
}

Write-Host '==> 5. 创建支付单 + Mock 回调' -ForegroundColor Cyan
$pay = Invoke-RestMethod -Method Post -Uri "$Gateway/api/order/orders/$orderNumber/pay" -Headers $headers -ContentType 'application/json; charset=utf-8' -Body ([System.Text.Encoding]::UTF8.GetBytes('{}')) -TimeoutSec 60
Assert-Ok '创建支付单' $pay | Out-Null
$callback = Send-Json 'Post' '/api/pay/callback/mock' @{ outOrderNo = $pay.data.outOrderNo; tradeNumber = "MOCK$(Get-Date -Format 'yyyyMMddHHmmss')"; amount = $pay.data.amount } $null
Assert-Ok '支付回调' $callback | Out-Null

Start-Sleep -Seconds 2
$paidOrder = Invoke-RestMethod -Uri "$Gateway/api/order/orders/$orderNumber" -Headers $headers -TimeoutSec 30
if ($paidOrder.data.status -eq 3) {
    Write-Host '[ OK ] 订单状态已变更为已支付(3)' -ForegroundColor Green
} else {
    Write-Host "[FAIL] 订单状态异常：$($paidOrder.data.status)" -ForegroundColor Red
    $script:failed++
}

Write-Host '==> 6. 新建订单并取消，校验状态流转' -ForegroundColor Cyan
$orderBody2 = @{ programId = 1001; categoryId = $categoryId; quantity = 1; ticketUserIds = @($ticketUserId); clientToken = [guid]::NewGuid().ToString() }
$orderB = Send-Json 'Post' '/api/order/orders' $orderBody2 $headers
Assert-Ok '创建订单B' $orderB | Out-Null
$cancel = Send-Json 'Post' "/api/order/orders/$($orderB.data.orderNumber)/cancel" @{} $headers
Assert-Ok '取消订单B' $cancel | Out-Null
Start-Sleep -Seconds 2
$afterCancel = Invoke-RestMethod -Uri "$Gateway/api/order/orders/$($orderB.data.orderNumber)" -Headers $headers -TimeoutSec 30
if ($afterCancel.data.status -eq 2) {
    Write-Host '[ OK ] 取消后订单状态为已取消(2)' -ForegroundColor Green
} else {
    Write-Host "[FAIL] 取消失败：状态 $($afterCancel.data.status)" -ForegroundColor Red
    $script:failed++
}

Write-Host '==> 7. AI 助手（assistant / rule / ops）' -ForegroundColor Cyan
foreach ($type in @('assistant', 'rule', 'ops')) {
    $message = switch ($type) {
        'assistant' { '我在北京，推荐几场演唱会' }
        'rule' { '退票政策是什么' }
        default { '现在有哪些微服务' }
    }
    try {
        $chat = Send-Json 'Post' '/api/agent/chat/sync' @{ type = $type; message = $message } $headers
        if ($chat.code -eq 0) { Write-Host "[ OK ] AI $type 可用" -ForegroundColor Green }
        else { Write-Host "[ OK ] AI $type 降级提示：$($chat.message)" -ForegroundColor Yellow }
    } catch {
        Write-Host "[WARN] AI $type 接口异常：$($_.Exception.Message)" -ForegroundColor Yellow
    }
}

Write-Host ''
if ($script:failed -eq 0) {
    Write-Host '全部冒烟用例通过 ✔' -ForegroundColor Green
    exit 0
} else {
    Write-Host "存在 $($script:failed) 个失败用例 ✘" -ForegroundColor Red
    exit 1
}
