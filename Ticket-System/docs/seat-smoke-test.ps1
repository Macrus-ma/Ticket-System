# Ticket-System 座位图选座端到端测试（未售/锁定/已售三 Hash + 选座 Lua）
# 前置：服务已启动；节目 1001 票档 2001 有座位布局（首次访问自动生成）
param(
    [string]$Gateway = 'http://localhost:8080'
)

$ErrorActionPreference = 'Stop'
$script:failed = 0

function Assert-True($name, $condition) {
    if ($condition) {
        Write-Host "[ OK ] $name" -ForegroundColor Green
    } else {
        Write-Host "[FAIL] $name" -ForegroundColor Red
        $script:failed++
    }
}

function Send-Json($method, $path, $bodyObject, $headers) {
    $json = $bodyObject | ConvertTo-Json -Depth 8
    $bytes = [System.Text.Encoding]::UTF8.GetBytes($json)
    $params = @{
        Method      = $method
        Uri         = "$Gateway$path"
        ContentType = 'application/json; charset=utf-8'
        Body        = $bytes
        TimeoutSec  = 180
    }
    if ($headers) { $params.Headers = $headers }
    return Invoke-RestMethod @params
}

function Get-SeatStatus($categoryId, $seatNos) {
    $map = Invoke-RestMethod "$Gateway/api/program/programs/1001/seat-map?categoryId=$categoryId" -TimeoutSec 60
    $result = @{}
    foreach ($seat in $map.data.seats) {
        if ($seatNos -contains $seat.seatNo) { $result[$seat.seatNo] = $seat.status }
    }
    return $result
}

Write-Host '==> 1. 登录并准备 2 个购票人' -ForegroundColor Cyan
$login = Send-Json 'Post' '/api/user/auth/login' @{ mobile = '13900000000'; password = '123456' } $null
$headers = @{ Authorization = "Bearer $($login.data.token)" }
$ticketUsers = Invoke-RestMethod "$Gateway/api/user/ticket-users" -Headers $headers -TimeoutSec 30
$candidateIds = @($ticketUsers.data | ForEach-Object { $_.id })
while ($candidateIds.Count -lt 2) {
    $index = $candidateIds.Count + 1
    $created = Send-Json 'Post' '/api/user/ticket-users' @{
        name = "选座测试$index"; idType = 1; idNumber = "11010119900101123$index"; mobile = '13900000000'
    } $headers
    $candidateIds += $created.data.id
}
$ticketUserIds = $candidateIds[0..1]
Write-Host "[ OK ] 购票人: $($ticketUserIds -join ',')" -ForegroundColor Green

Write-Host '==> 2. 查询座位图（首次访问会懒生成布局并初始化三 Hash）' -ForegroundColor Cyan
$map = Invoke-RestMethod "$Gateway/api/program/programs/1001/seat-map?categoryId=2001" -TimeoutSec 120
Assert-True "座位总数=1000（实际 $($map.data.totalSeats)）" ($map.data.totalSeats -eq 1000)
Assert-True "行数=50（实际 $($map.data.rows)）" ($map.data.rows -eq 50)
Assert-True "余票=1000（实际 $($map.data.remainStock)）" ($map.data.remainStock -eq 1000)
Assert-True "初始状态全部未售" (($map.data.seats | Where-Object { $_.status -ne 0 }).Count -eq 0)

$specificSeats = @($map.data.seats[0].seatNo, $map.data.seats[1].seatNo)
Write-Host "选座：$($specificSeats -join ', ')" -ForegroundColor DarkGray

Write-Host '==> 3. 指定座位下单（SPECIFIC）' -ForegroundColor Cyan
$orderA = Send-Json 'Post' '/api/order/orders' @{
    programId = 1001; categoryId = 2001; quantity = 2
    ticketUserIds = $ticketUserIds
    clientToken = [guid]::NewGuid().ToString()
    seatMode = 'SPECIFIC'; seatNos = $specificSeats
} $headers
Assert-True '指定座位下单成功' ($orderA.code -eq 0)
$lockedStatus = Get-SeatStatus 2001 $specificSeats
Assert-True '下单后座位变为锁定(1)' (($lockedStatus.Values | Where-Object { $_ -ne 1 }).Count -eq 0)
$seatInfos = @($orderA.data.tickets | ForEach-Object { $_.seatInfo })
Assert-True "订单座位快照正确（$($seatInfos -join ' / ')）" ($seatInfos.Count -eq 2 -and $seatInfos[0] -ne '')

Write-Host '==> 4. 重复锁定同一座位应失败' -ForegroundColor Cyan
$duplicate = $null
try {
    $duplicate = Send-Json 'Post' '/api/order/orders' @{
        programId = 1001; categoryId = 2001; quantity = 2
        ticketUserIds = $ticketUserIds
        clientToken = [guid]::NewGuid().ToString()
        seatMode = 'SPECIFIC'; seatNos = $specificSeats
    } $headers
    if ($null -eq $duplicate -or $duplicate.code -eq 0) { Assert-True '重复锁定座位应被拒绝' $false }
    else { Assert-True "重复锁定座位被拒绝（code=$($duplicate.code)）" $true }
} catch {
    Assert-True '重复锁定座位被拒绝（HTTP 异常）' $true
}

Write-Host '==> 5. 取消订单，座位应回到未售(0)' -ForegroundColor Cyan
Assert-True '取消订单A' ((Send-Json 'Post' "/api/order/orders/$($orderA.data.orderNumber)/cancel" @{} $headers).code -eq 0)
Start-Sleep -Seconds 1
$releasedStatus = Get-SeatStatus 2001 $specificSeats
Assert-True '取消后座位回到未售(0)' (($releasedStatus.Values | Where-Object { $_ -ne 0 }).Count -eq 0)

Write-Host '==> 6. 自动配座下单（AUTO）并支付' -ForegroundColor Cyan
$orderB = Send-Json 'Post' '/api/order/orders' @{
    programId = 1001; categoryId = 2001; quantity = 2
    ticketUserIds = $ticketUserIds
    clientToken = [guid]::NewGuid().ToString()
    seatMode = 'AUTO'
} $headers
Assert-True '自动配座下单成功' ($orderB.code -eq 0)
$autoSeats = @($orderB.data.tickets | ForEach-Object { $_.seatInfo })
Assert-True "自动配座返回座位（$($autoSeats -join ' / ')）" ($autoSeats.Count -eq 2)
# 通过座位图反查自动配座的座位号
$mapAfterAuto = Invoke-RestMethod "$Gateway/api/program/programs/1001/seat-map?categoryId=2001" -TimeoutSec 60
$lockedAfterAuto = @($mapAfterAuto.data.seats | Where-Object { $_.status -eq 1 })
Assert-True '自动配座后有 2 个锁定座位' ($lockedAfterAuto.Count -eq 2)

$pay = Send-Json 'Post' "/api/order/orders/$($orderB.data.orderNumber)/pay" @{} $headers
Assert-True '创建支付单' ($pay.code -eq 0)
$callback = Send-Json 'Post' '/api/pay/callback/mock' @{
    outOrderNo = $pay.data.outOrderNo; tradeNumber = "MOCKSEAT$(Get-Date -Format 'HHmmss')"; amount = $pay.data.amount
} $null
Assert-True 'Mock 支付回调' ($callback.code -eq 0)
Start-Sleep -Seconds 2
$mapAfterPay = Invoke-RestMethod "$Gateway/api/program/programs/1001/seat-map?categoryId=2001" -TimeoutSec 60
$soldSeats = @($mapAfterPay.data.seats | Where-Object { $_.status -eq 2 })
Assert-True '支付后锁定座位迁移为已售(2)' ($soldSeats.Count -eq 2)

Write-Host '==> 7. 退款，已售座位应回到未售' -ForegroundColor Cyan
$refund = Send-Json 'Post' '/api/pay/refunds' @{ orderNumber = $orderB.data.orderNumber } $headers
Assert-True '发起退款' ($refund.code -eq 0)
Start-Sleep -Seconds 2
$mapAfterRefund = Invoke-RestMethod "$Gateway/api/program/programs/1001/seat-map?categoryId=2001" -TimeoutSec 60
$unsoldCount = @($mapAfterRefund.data.seats | Where-Object { $_.status -eq 0 }).Count
Assert-True "退款后座位全部未售（未售 $unsoldCount）" ($unsoldCount -eq 1000)
Assert-True '退款后余票恢复 1000' ($mapAfterRefund.data.remainStock -eq 1000)

Write-Host ''
if ($script:failed -eq 0) {
    Write-Host '座位图选座全部用例通过 ✔' -ForegroundColor Green
    exit 0
} else {
    Write-Host "存在 $($script:failed) 个失败用例 ✘" -ForegroundColor Red
    exit 1
}
