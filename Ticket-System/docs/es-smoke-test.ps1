# Ticket-System Elasticsearch 搜索端到端测试
# 前置：服务已启动且 ES 可用（默认 http://localhost:9200）
param(
    [string]$Gateway = 'http://localhost:8080',
    [string]$Elasticsearch = 'http://localhost:9200',
    [string]$IndexName = 'ticket_program'
)

$ErrorActionPreference = 'Stop'
$script:failed = 0

function Assert-True($name, $condition) {
    if ($condition) { Write-Host "[ OK ] $name" -ForegroundColor Green }
    else { Write-Host "[FAIL] $name" -ForegroundColor Red; $script:failed++ }
}

function Send-Json($method, $path, $bodyObject, $headers) {
    $json = $bodyObject | ConvertTo-Json -Depth 8
    $bytes = [System.Text.Encoding]::UTF8.GetBytes($json)
    $params = @{
        Method = $method; Uri = "$Gateway$path"
        ContentType = 'application/json; charset=utf-8'; Body = $bytes; TimeoutSec = 120
    }
    if ($headers) { $params.Headers = $headers }
    return Invoke-RestMethod @params
}

function Search-Programs($query) {
    return Invoke-RestMethod "$Gateway/api/program/programs?$query" -TimeoutSec 60
}

Write-Host '==> 1. 管理员登录' -ForegroundColor Cyan
$login = Send-Json 'Post' '/api/user/auth/login' @{ mobile = '13800000000'; password = 'Admin@123456' } $null
Assert-True '管理员登录' ($login.code -eq 0)
$headers = @{ Authorization = "Bearer $($login.data.token)" }

Write-Host '==> 2. ES 状态与全量重建' -ForegroundColor Cyan
$status = Invoke-RestMethod "$Gateway/api/program/admin/es/status" -Headers $headers -TimeoutSec 30
Assert-True "ES 已启用且可用（$($status.data | ConvertTo-Json -Compress)）" ($status.data.enabled -eq $true -and $status.data.available -eq $true)
$reindex = Invoke-RestMethod -Method Post "$Gateway/api/program/admin/es/reindex" -Headers $headers -TimeoutSec 120
Assert-True "全量重建索引（count=$($reindex.data)）" ($reindex.data -ge 3)

Write-Host '==> 3. 中文关键词 / 城市 / 分类 / 排序 / 分页' -ForegroundColor Cyan
$byKeyword = Search-Programs ('keyword=' + [uri]::EscapeDataString('周杰伦'))
Assert-True '关键词「周杰伦」命中 1 条' ($byKeyword.data.total -eq 1)
$byCity = Search-Programs 'cityId=2'
Assert-True '城市过滤（上海）命中 1 条' ($byCity.data.total -eq 1)
$byCategory = Search-Programs 'categoryId=3'
Assert-True '分类过滤（儿童亲子）命中 1 条' ($byCategory.data.total -eq 1)
$byPrice = Search-Programs 'sort=priceAsc&size=10'
$prices = @($byPrice.data.records | ForEach-Object { [double]$_.minPrice })
$sorted = @($prices | Sort-Object)
Assert-True '价格升序排序正确' (($prices -join ',') -eq ($sorted -join ','))
$paged = Search-Programs 'page=1&size=2'
Assert-True "分页返回 2 条且 total>=3（实际 total=$($paged.data.total)）" ($paged.data.records.Count -eq 2 -and $paged.data.total -ge 3)
$empty = Search-Programs ('keyword=' + [uri]::EscapeDataString('不存在的演出'))
Assert-True '无结果关键词 total=0' ($empty.data.total -eq 0)

Write-Host '==> 4. 新增节目后索引实时同步' -ForegroundColor Cyan
# 每次运行使用唯一标记，保证脚本可重复执行
$marker = 'ESTEST' + (Get-Date -Format 'HHmmss') + (Get-Random -Maximum 999)
$newProgram = Send-Json 'Post' '/api/program/admin/programs' @{
    title = "ES同步测试-$marker"; subtitle = '自动化测试'; categoryId = 2; areaId = 5
    cityName = '杭州市'; venueName = '杭州大剧院'; showTime = '2027-02-01T19:30:00'
    description = '验证新增节目立即进入 Elasticsearch 索引'; minPrice = 120; maxPrice = 240; status = 1
} $headers
Assert-True '新增节目成功' ($newProgram.code -eq 0)
Start-Sleep -Seconds 1
$found = Search-Programs ('keyword=' + [uri]::EscapeDataString($marker))
Assert-True '新增节目可被搜索到' ($found.data.total -eq 1)

Write-Host '==> 5. 下架后搜索不可见，上架后恢复' -ForegroundColor Cyan
Send-Json 'Post' "/api/program/admin/programs/$($newProgram.data)/status?status=2" @{} $headers | Out-Null
Start-Sleep -Seconds 1
$offSale = Search-Programs ('keyword=' + [uri]::EscapeDataString($marker))
Assert-True '下架后搜索 total=0' ($offSale.data.total -eq 0)
Send-Json 'Post' "/api/program/admin/programs/$($newProgram.data)/status?status=1" @{} $headers | Out-Null
Start-Sleep -Seconds 1
$onSale = Search-Programs ('keyword=' + [uri]::EscapeDataString($marker))
Assert-True '重新上架后恢复搜索' ($onSale.data.total -eq 1)

Write-Host '==> 6. 直接校验 ES 索引文档数' -ForegroundColor Cyan
$esCount = Invoke-RestMethod "$Elasticsearch/$IndexName/_count" -TimeoutSec 30
Assert-True "ES 索引文档数=$($esCount.count)（>=4）" ($esCount.count -ge 4)

Write-Host ''
if ($script:failed -eq 0) {
    Write-Host 'Elasticsearch 搜索全部用例通过 ✔' -ForegroundColor Green
    exit 0
} else {
    Write-Host "存在 $($script:failed) 个失败用例 ✘" -ForegroundColor Red
    exit 1
}
