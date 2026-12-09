# 一致性断言执行器（不依赖 Docker）
#
# 从 tools\chaos\check-consistency.sql 里按布局抽取 CORE + OUTBOX 段，交给 mysql.exe 执行，
# 解析 @@ASSERT 标记与违规明细行，输出 PASS/FAIL 汇总。
#
# 为什么单独做这个：run-chaos.ps1 的完整演练需要停 Redis/Kafka 容器（依赖 Docker），
# 但在"只想核对当前数据一致性"或 CI 里没有 Docker 时，只跑断言就够。
#
# 用法：
#   .\tools\chaos\assert-consistency.ps1                     # 自动判断分片/单库
#   .\tools\chaos\assert-consistency.ps1 -Layout sharded
#   .\tools\chaos\assert-consistency.ps1 -Layout single -MySqlExe "C:\Program Files\MySQL\MySQL Server 8.0\bin\mysql.exe"
#
# 退出码：0 = 全部断言无违规；1 = 有违规或执行失败。
# 注意：违规行可能是历史遗留数据，判定是否为「本次引入」需与基线对比（见 docs/performance.md 6.3）。
#
# 本文件必须保存为 UTF-8 with BOM，否则 Windows PowerShell 5.1 会按 GBK 解析导致语法错误。

param(
    [ValidateSet('auto', 'sharded', 'single')]
    [string]$Layout = 'auto',
    [string]$MySqlExe = '',
    [string]$SqlFile = ''
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
if (-not $SqlFile) { $SqlFile = Join-Path $root 'tools\chaos\check-consistency.sql' }
if (-not (Test-Path -LiteralPath $SqlFile)) { Write-Host "找不到断言文件：$SqlFile" -ForegroundColor Red; exit 1 }

# ---------- 读取 docker\.env ----------
function Read-DotEnv([string]$path) {
    $map = @{}
    if (-not (Test-Path -LiteralPath $path)) { return $map }
    foreach ($line in Get-Content -LiteralPath $path -Encoding UTF8) {
        $text = $line.Trim()
        if (-not $text -or $text.StartsWith('#')) { continue }
        $sep = $text.IndexOf('=')
        if ($sep -lt 1) { continue }
        $map[$text.Substring(0, $sep).Trim()] = $text.Substring($sep + 1).Trim()
    }
    return $map
}
$dotEnv = Read-DotEnv (Join-Path $root 'docker\.env')
function Get-Config([string]$name, [string]$defaultValue) {
    $fromEnv = [Environment]::GetEnvironmentVariable($name)
    if ($fromEnv) { return $fromEnv }
    if ($dotEnv.ContainsKey($name) -and $dotEnv[$name]) { return $dotEnv[$name] }
    return $defaultValue
}

if (-not $MySqlExe) {
    $candidates = @(
        'C:\Program Files\MySQL\MySQL Server 8.0\bin\mysql.exe',
        'C:\Program Files\MySQL\MySQL Server 8.4\bin\mysql.exe'
    )
    foreach ($candidate in $candidates) {
        if (Test-Path -LiteralPath $candidate) { $MySqlExe = $candidate; break }
    }
}
if (-not $MySqlExe -or -not (Test-Path -LiteralPath $MySqlExe)) {
    Write-Host '找不到 mysql.exe，请用 -MySqlExe 指定路径' -ForegroundColor Red
    exit 1
}

$mysqlHost = Get-Config 'MYSQL_HOST' '127.0.0.1'
$mysqlPort = Get-Config 'MYSQL_PORT' '3306'
$mysqlUser = Get-Config 'MYSQL_USER' 'ticket'
$mysqlPassword = Get-Config 'MYSQL_PASSWORD' ''
if (-not $mysqlPassword) { Write-Host '缺少 MYSQL_PASSWORD（docker\.env 或环境变量）' -ForegroundColor Red; exit 1 }

# 注意：mysql.exe 会往 stderr 打「Using a password on the command line」警告，
# PowerShell 5.1 在 ErrorActionPreference=Stop 下会把原生命令的 stderr 当成终止错误，
# 所以这里临时放宽并把该警告过滤掉。
function Invoke-Sql([string]$sqlText) {
    $tmp = Join-Path $env:TEMP ("assert-consistency-" + [guid]::NewGuid().ToString('N') + ".sql")
    [System.IO.File]::WriteAllText($tmp, $sqlText, (New-Object System.Text.UTF8Encoding($false)))
    $previousPreference = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        $raw = & $MySqlExe -h $mysqlHost -P $mysqlPort -u $mysqlUser "--password=$mysqlPassword" `
            --default-character-set=utf8mb4 --database=ticket_program -N -B -e "source $($tmp -replace '\\','/')" 2>&1
    } finally {
        $ErrorActionPreference = $previousPreference
        Remove-Item -LiteralPath $tmp -Force -ErrorAction SilentlyContinue
    }
    return @($raw | Where-Object { "$_" -notmatch 'Using a password on the command line' })
}

# ---------- 布局判定 ----------
if ($Layout -eq 'auto') {
    $hasSharded = Invoke-Sql "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='ticket_order_0' AND table_name='d_order_event_0';"
    if ($hasSharded.Count -gt 0 -and "$($hasSharded[0])".Trim() -eq '1') {
        $Layout = 'sharded'
    } else {
        $Layout = 'single'
    }
}

# ---------- 抽取段落 ----------
$all = Get-Content -LiteralPath $SqlFile -Encoding UTF8
function Get-Section([string]$beginMarker, [string]$endMarker) {
    $begin = -1; $end = -1
    for ($i = 0; $i -lt $all.Count; $i++) {
        if ($begin -lt 0 -and $all[$i] -like "*$beginMarker*") { $begin = $i }
        elseif ($begin -ge 0 -and $all[$i] -like "*$endMarker*") { $end = $i; break }
    }
    if ($begin -lt 0 -or $end -lt 0) { return @() }
    return $all[$begin..$end]
}

if ($Layout -eq 'sharded') {
    $core = Get-Section 'LAYOUT:SHARDED-CORE BEGIN' 'LAYOUT:SHARDED-CORE END'
    $outbox = Get-Section 'LAYOUT:SHARDED-OUTBOX BEGIN' 'LAYOUT:SHARDED-OUTBOX END'
} else {
    $core = Get-Section 'LAYOUT:SINGLE-CORE BEGIN' 'LAYOUT:SINGLE-CORE END'
    $outbox = Get-Section 'LAYOUT:SINGLE-OUTBOX BEGIN' 'LAYOUT:SINGLE-OUTBOX END'
}
if ($core.Count -eq 0) { Write-Host "未在 $SqlFile 中找到 $Layout 布局的断言段" -ForegroundColor Red; exit 1 }

$sqlText = ((@($core) + @('')) + @($outbox)) -join "`r`n"
Write-Host ("执行一致性断言：布局={0}" -f $Layout) -ForegroundColor Cyan

$lines = Invoke-Sql $sqlText
if ($lines.Count -eq 0) {
    Write-Host '没有拿到断言输出：检查 MySQL 连接、库是否存在、mysql.exe 是否可用' -ForegroundColor Red
    exit 1
}

# ---------- 解析：@@ASSERT:ID 之后到下一个标记之间的非空行都是违规明细 ----------
$results = [ordered]@{}
$current = $null
foreach ($line in $lines) {
    $text = "$line".Trim()
    if ($text -match '^@@ASSERT:(.+)$') {
        $current = $matches[1].Trim()
        $results[$current] = New-Object System.Collections.Generic.List[string]
        continue
    }
    if (-not $current) { continue }
    if ($text) { $results[$current].Add($text) | Out-Null }
}

$failed = 0
foreach ($id in $results.Keys) {
    $violations = $results[$id]
    if ($violations.Count -eq 0) {
        Write-Host ("  [PASS] {0}" -f $id) -ForegroundColor Green
    } else {
        $failed++
        Write-Host ("  [FAIL] {0}  违规 {1} 行：" -f $id, $violations.Count) -ForegroundColor Red
        $violations | Select-Object -First 5 | ForEach-Object { Write-Host ("         " + $_) -ForegroundColor Yellow }
        if ($violations.Count -gt 5) { Write-Host ("         ...（还有 {0} 行）" -f ($violations.Count - 5)) -ForegroundColor Yellow }
    }
}

Write-Host ''
if ($failed -eq 0) {
    Write-Host ("CONSISTENCY_OK  断言 {0} 条，全部无违规" -f $results.Keys.Count) -ForegroundColor Green
    exit 0
}
Write-Host ("CONSISTENCY_FAILED  共 {0} 条断言有违规；若为历史数据，请与基线对比后再判定" -f $failed) -ForegroundColor Red
exit 1
