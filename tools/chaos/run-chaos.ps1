<#
.SYNOPSIS
    Ticket-System 可靠性演练编排：故障注入 → 引导压测 → 恢复 → 一致性断言 → PASS/FAIL 摘要。

.DESCRIPTION
    可选组件（-Scenario）：
      redis    停止 ticket-redis → 引导压测 → 恢复 → 断言
      kafka    停止 ticket-kafka → 引导压测 → 恢复 → 断言
      callback 重复投递 Mock 支付回调 → 校验支付单/订单幂等
      all      依次执行 redis + kafka + callback（callback 需要 -OrderNumber）

    流程（与 docs/chaos.md 对齐）：
      1. 预检：网关可访问、Docker 可用、MySQL 客户端可用（可选）；
      2. 记录一致性基线（若 mysql.exe 可用），用于区分「历史脏数据」和「本次演练新增违规」；
      3. 停止组件 → 打印压测命令（或 -RunLoadTest 自动执行）→ 恢复组件并等待 healthy；
      4. 恢复后重跑一致性断言，与基线对比：只有「新增违规」才算本次演练失败；
      5. 输出每条断言的 基线/恢复后/新增 与整场 PASS/FAIL。

    -Auto：跳过交互确认与「按回车继续」，适合脚本化演练；故障窗口用 -ObserveSeconds 控制。
    未检测到 mysql.exe 时，SQL 断言标记 SKIPPED 并给出手工执行命令（不判失败）。

.PARAMETER Scenario
    all | redis | kafka | callback，默认 all。

.PARAMETER Auto
    自动模式：不等待人工确认；停故障后等待 ObserveSeconds 再恢复。

.PARAMETER BaseUrl
    网关地址，默认 http://localhost:8080。

.PARAMETER Token
    登录 JWT，用于自动执行压测（-RunLoadTest）或重复支付回调（callback 场景必填）。

.PARAMETER ProgramId
    压测用节目ID，默认 1001。

.PARAMETER CategoryId
    压测用票档ID，默认 0（由压测器自动解析）。

.PARAMETER TicketUserIds
    压测用购票人ID（逗号分隔）；-RunLoadTest 时必填。

.PARAMETER Concurrency / DurationSeconds
    自动压测的并发与时长，默认 40 / 60。

.PARAMETER ObserveSeconds
    -Auto 模式下故障窗口等待秒数，默认 30。

.PARAMETER RunLoadTest
    显示压测命令的同时，用本机 java 直接执行压测器（需要 Token + TicketUserIds）。

.PARAMETER RecoveryWaitSeconds
    组件恢复后再等待的秒数，给 Outbox 重投/缓存重连留时间，默认 10。

.PARAMETER OrderNumber
    callback 场景用的订单号（已创建支付单）。不传则 callback 标记 SKIPPED。

.PARAMETER Layout
    auto | sharded | single-db，默认 auto（按库表存在情况与最新写入时间选择）。

.PARAMETER MySqlExe
    可选：显式指定 mysql.exe 路径；默认 PATH/常见安装目录查找。

.EXAMPLE
    # 交互式：逐步确认，手工跑压测
    .\tools\chaos\run-chaos.ps1

.EXAMPLE
    # 自动模式：停 Redis 30 秒 → 恢复 → 断言（不自动压测）
    .\tools\chaos\run-chaos.ps1 -Auto -Scenario redis

.EXAMPLE
    # 自动模式并直接执行压测（需要 JWT 和购票人ID）
    .\tools\chaos\run-chaos.ps1 -Auto -Scenario redis -RunLoadTest -Token $env:LT_JWT -TicketUserIds 12
#>
[CmdletBinding()]
param(
    [ValidateSet('all', 'redis', 'kafka', 'callback')]
    [string]$Scenario = 'all',

    [switch]$Auto,

    [string]$BaseUrl = 'http://localhost:8080',

    [string]$Token = '',

    [long]$ProgramId = 1001,

    [long]$CategoryId = 0,

    [string]$TicketUserIds = '',

    [int]$Concurrency = 40,

    [int]$DurationSeconds = 60,

    [int]$ObserveSeconds = 30,

    [int]$RecoveryWaitSeconds = 10,

    [switch]$RunLoadTest,

    [string]$OrderNumber = '',

    [ValidateSet('auto', 'sharded', 'single-db')]
    [string]$Layout = 'auto',

    [string]$MySqlExe = ''
)

$ErrorActionPreference = 'Stop'
$scriptRoot = $PSScriptRoot
$repoRoot = (Resolve-Path (Join-Path $scriptRoot '..\..')).Path
$consistencySqlPath = Join-Path $scriptRoot 'check-consistency.sql'
$script:StepResults = New-Object System.Collections.ArrayList

# 子脚本（redis-down / kafka-down / duplicate-pay-callback）内部会调用 exit；
# 在同一个 PowerShell 会话里用 & 调用会把当前编排脚本一起退出，因此必须用独立进程执行。
$script:PowerShellExe = (Get-Process -Id $PID).Path
if ([string]::IsNullOrWhiteSpace($script:PowerShellExe) -or -not (Test-Path -LiteralPath $script:PowerShellExe)) {
    $fallbackPowerShell = Get-Command powershell.exe -ErrorAction SilentlyContinue
    if ($null -ne $fallbackPowerShell) { $script:PowerShellExe = $fallbackPowerShell.Source }
}

function Write-Title([string]$Text) {
    Write-Host ''
    Write-Host ('=' * 72) -ForegroundColor DarkCyan
    Write-Host $Text -ForegroundColor Cyan
    Write-Host ('=' * 72) -ForegroundColor DarkCyan
}
function Write-Step([string]$Text) { Write-Host "[Chaos] $Text" -ForegroundColor Cyan }
function Write-Ok([string]$Text) { Write-Host "[Chaos][ OK ] $Text" -ForegroundColor Green }
function Write-Warn([string]$Text) { Write-Host "[Chaos][WARN] $Text" -ForegroundColor Yellow }
function Write-Fail([string]$Text) { Write-Host "[Chaos][FAIL] $Text" -ForegroundColor Red }
function Write-Info([string]$Text) { Write-Host "[Chaos][INFO] $Text" }

function Add-StepResult {
    param([string]$Name, [string]$Status, [string]$Detail = '')
    [void]$script:StepResults.Add([pscustomobject]@{ Name = $Name; Status = $Status; Detail = $Detail })
}

function Invoke-ChildScript {
    param([string]$ScriptPath, [hashtable]$Parameters)

    $arguments = @('-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', $ScriptPath)
    foreach ($key in $Parameters.Keys) {
        $value = $Parameters[$key]
        if ($value -is [switch] -or $value -is [bool]) {
            if ($value) { $arguments += ('-' + $key) }
            continue
        }
        $arguments += @(('-' + $key), [string]$value)
    }
    if ([string]::IsNullOrWhiteSpace($script:PowerShellExe) -or -not (Test-Path -LiteralPath $script:PowerShellExe)) {
        Write-Fail '无法确定 PowerShell 可执行文件，无法启动子脚本。'
        return 1
    }
    $previous = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    # 子脚本的普通输出直接显示在宿主机，避免混进函数返回值；只把退出码返回给编排逻辑。
    & $script:PowerShellExe @arguments | Out-Host
    $code = $LASTEXITCODE
    $ErrorActionPreference = $previous
    return $code
}

function Show-LoadTestGuide {
    param([string]$ComponentLabel)

    $template = @'
------------------ 请在另一个终端执行压测 ------------------
# 1) 取 JWT（示例账号；密码以你的种子数据为准）
$login = Invoke-RestMethod -Method Post -Uri '[BaseUrl]/api/user/auth/login' `
    -ContentType 'application/json' -Body '{"mobile":"13900000000","password":"123456"}'
$env:LT_JWT = $login.data.token

# 2) 取一个属于该用户的购票人ID（没有就先创建一个）
$headers = @{ Authorization = "Bearer $env:LT_JWT" }
$ticketUsers = Invoke-RestMethod -Uri '[BaseUrl]/api/user/ticket-users' -Headers $headers
$env:LT_TICKET_USER_IDS = ($ticketUsers.data | Select-Object -First 1).id
if (-not $env:LT_TICKET_USER_IDS) {
    $created = Invoke-RestMethod -Method Post -Uri '[BaseUrl]/api/user/ticket-users' -Headers $headers `
        -ContentType 'application/json' -Body '{"name":"压测购票人","idType":1,"idNumber":"110101199001011234","mobile":"13900000000"}'
    $env:LT_TICKET_USER_IDS = $created.data.id
}

# 3) 压测（故障期间失败属预期，重点看错误分类与恢复后一致性）
java tools\loadtest\LoadTest.java --base-url [BaseUrl] --scenario mixed `
    --token $env:LT_JWT --program-id [ProgramId] --category-id [CategoryId] `
    --ticket-user-ids $env:LT_TICKET_USER_IDS `
    --concurrency [Concurrency] --duration-seconds [DurationSeconds] `
    --output-json tools\loadtest\result-[Component].json
-----------------------------------------------------------
'@

    $text = $template.Replace('[BaseUrl]', $BaseUrl).
        Replace('[ProgramId]', [string]$ProgramId).
        Replace('[CategoryId]', $(if ($CategoryId -gt 0) { [string]$CategoryId } else { '<自动解析>' })).
        Replace('[Concurrency]', [string]$Concurrency).
        Replace('[DurationSeconds]', [string]$DurationSeconds).
        Replace('[Component]', $ComponentLabel)

    Write-Host $text -ForegroundColor Gray
    Write-Host '提示：下单受库存与网关限流影响，失败码 40903/429 属于受控失败；重点看 500/503 与恢复后断言。' -ForegroundColor DarkYellow
}

function Invoke-LoadTestIfRequested {
    param([string]$ComponentLabel)

    if (-not $RunLoadTest) {
        return 'MANUAL'
    }
    try {
        & (Join-Path $repoRoot 'tools/use-java21.ps1')
    } catch {
        Write-Warn $_.Exception.Message
        return 'SKIPPED'
    }
    $javaExe = Join-Path $env:JAVA_HOME 'bin/java.exe'
    if ([string]::IsNullOrWhiteSpace($Token)) {
        Write-Warn '未传 -Token，无法自动压测；请手动执行上面的命令。'
        return 'SKIPPED'
    }
    if ([string]::IsNullOrWhiteSpace($TicketUserIds)) {
        Write-Warn '未传 -TicketUserIds，无法自动压测；请手动执行上面的命令。'
        return 'SKIPPED'
    }

    $loadTestArgs = @(
        'tools\loadtest\LoadTest.java',
        '--base-url', $BaseUrl,
        '--scenario', 'mixed',
        '--token', $Token,
        '--program-id', [string]$ProgramId,
        '--ticket-user-ids', $TicketUserIds,
        '--concurrency', [string]$Concurrency,
        '--duration-seconds', [string]$DurationSeconds,
        '--output-json', "tools\loadtest\result-$ComponentLabel.json"
    )
    if ($CategoryId -gt 0) {
        $loadTestArgs += @('--category-id', [string]$CategoryId)
    }

    Write-Step "自动执行压测（故障期间判定不通过是预期现象，仅采集数据）：$ComponentLabel"
    $previous = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    Push-Location $repoRoot
    & $javaExe @loadTestArgs
    $code = $LASTEXITCODE
    Pop-Location
    $ErrorActionPreference = $previous
    Write-Info "压测进程退出码：$code（0=压测判定通过，1=成功率低于阈值，均属正常采集结果）"
    return 'EXECUTED'
}

# ------------------------------------------------------------------
# 预检
# ------------------------------------------------------------------

function Test-Gateway {
    try {
        $response = Invoke-RestMethod -Method Get -Uri "$BaseUrl/api/program/programs?page=1&size=1" -TimeoutSec 10
        if ($null -ne $response -and $response.code -eq 0) {
            return $true
        }
        return $false
    } catch {
        return $false
    }
}

function Test-DockerReady {
    $dockerCommand = Get-Command docker.exe -ErrorAction SilentlyContinue
    if ($null -eq $dockerCommand) {
        return '未找到 docker.exe：请安装/启动 Docker Desktop，或手动执行对应组件的启停命令。'
    }
    $previous = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    $null = & docker info 2>&1
    $code = $LASTEXITCODE
    $ErrorActionPreference = $previous
    if ($code -ne 0) {
        return 'Docker 守护进程不可用：请启动 Docker Desktop，再用 docker compose -f docker/docker-compose.yml ps 确认容器状态。'
    }
    return ''
}

# ------------------------------------------------------------------
# MySQL / 一致性断言
# ------------------------------------------------------------------

function Find-MySqlExe {
    if (-not [string]::IsNullOrWhiteSpace($MySqlExe)) {
        if (Test-Path -LiteralPath $MySqlExe) { return (Resolve-Path -LiteralPath $MySqlExe).Path }
        return $null
    }
    if (-not [string]::IsNullOrWhiteSpace($env:MYSQL_EXE) -and (Test-Path -LiteralPath $env:MYSQL_EXE)) {
        return $env:MYSQL_EXE
    }
    $command = Get-Command mysql.exe -ErrorAction SilentlyContinue
    if ($null -ne $command) { return $command.Source }
    $candidates = @(
        'C:\Program Files\MySQL\MySQL Server 8.0\bin\mysql.exe',
        'C:\Program Files\MySQL\MySQL Server 8.4\bin\mysql.exe',
        'C:\Program Files\MySQL\MySQL Server 8.1\bin\mysql.exe',
        'C:\Program Files\MariaDB 11.4\bin\mysql.exe'
    )
    foreach ($candidate in $candidates) {
        if (Test-Path -LiteralPath $candidate) { return $candidate }
    }
    return $null
}

function Read-EnvFile {
    param([string]$Path)
    $values = @{}
    if (-not (Test-Path -LiteralPath $Path)) { return $values }
    foreach ($line in [System.IO.File]::ReadAllLines($Path, [System.Text.Encoding]::UTF8)) {
        if ($line -match '^\s*#' -or $line -notmatch '=') { continue }
        $pointer = $line.IndexOf('=')
        $key = $line.Substring(0, $pointer).Trim()
        $value = $line.Substring($pointer + 1).Trim()
        if ($key) { $values[$key] = $value }
    }
    return $values
}

function Get-MySqlSettings {
    $settings = @{ Host = '127.0.0.1'; Port = 3306; User = ''; Password = '' }
    if (-not [string]::IsNullOrWhiteSpace($env:MYSQL_HOST)) { $settings.Host = $env:MYSQL_HOST }
    if (-not [string]::IsNullOrWhiteSpace($env:MYSQL_PORT)) { $settings.Port = [int]$env:MYSQL_PORT }
    if (-not [string]::IsNullOrWhiteSpace($env:MYSQL_USER)) { $settings.User = $env:MYSQL_USER }
    if (-not [string]::IsNullOrWhiteSpace($env:MYSQL_PASSWORD)) { $settings.Password = $env:MYSQL_PASSWORD }

    if ([string]::IsNullOrWhiteSpace($settings.User)) {
        $envFile = Join-Path $repoRoot 'docker\.env'
        $values = Read-EnvFile -Path $envFile
        if ($values.ContainsKey('MYSQL_USER')) { $settings.User = $values['MYSQL_USER'] }
        if ($values.ContainsKey('MYSQL_PASSWORD')) { $settings.Password = $values['MYSQL_PASSWORD'] }
        if ($values.ContainsKey('MYSQL_PORT')) { $settings.Port = [int]$values['MYSQL_PORT'] }
        if ([string]::IsNullOrWhiteSpace($settings.Host) -and $values.ContainsKey('MYSQL_HOST')) {
            $settings.Host = $values['MYSQL_HOST']
        }
    }
    if ([string]::IsNullOrWhiteSpace($settings.User)) { $settings.User = 'root' }
    return $settings
}

function Invoke-MySqlText {
    param([string]$Sql)

    $arguments = @(
        ('--host=' + $script:MySqlSettings.Host),
        ('--port=' + $script:MySqlSettings.Port),
        ('--user=' + $script:MySqlSettings.User),
        '-N', '-B', '--default-character-set=utf8mb4'
    )
    $arguments += @('--database=ticket_program', '-e', $Sql)

    $previousPwd = $env:MYSQL_PWD
    if (-not [string]::IsNullOrEmpty($script:MySqlSettings.Password)) {
        $env:MYSQL_PWD = $script:MySqlSettings.Password
    }
    $previous = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    $output = & $script:MySqlExe @arguments 2>&1
    $code = $LASTEXITCODE
    $ErrorActionPreference = $previous
    $env:MYSQL_PWD = $previousPwd
    $text = (($output | ForEach-Object { [string]$_ }) -join "`n").Trim()
    return [pscustomobject]@{ Code = $code; Text = $text }
}

function Invoke-MySqlFile {
    param([string]$Path)

    # 用 cmd 的 stdin 重定向执行脚本：避免 mysql -e "source ..." 对含空格路径的处理差异。
    $commandLine = '"{0}" --host={1} --port={2} --user={3} -N -B --default-character-set=utf8mb4 --database=ticket_program < "{4}"' -f `
        $script:MySqlExe, $script:MySqlSettings.Host, $script:MySqlSettings.Port, `
        $script:MySqlSettings.User, $Path

    $previousPwd = $env:MYSQL_PWD
    if (-not [string]::IsNullOrEmpty($script:MySqlSettings.Password)) {
        $env:MYSQL_PWD = $script:MySqlSettings.Password
    }
    $previous = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    $output = & cmd.exe /c $commandLine 2>&1
    $code = $LASTEXITCODE
    $ErrorActionPreference = $previous
    $env:MYSQL_PWD = $previousPwd
    return [pscustomobject]@{
        Code = $code
        Lines = @($output | ForEach-Object { [string]$_ })
    }
}

function Test-MySqlConnection {
    $result = Invoke-MySqlText -Sql 'SELECT 1;'
    return ($result.Code -eq 0 -and $result.Text -match '^1$')
}

function Get-SqlSection {
    param([string]$Text, [string]$Name)

    $begin = "-- ================= LAYOUT:$Name BEGIN ================="
    $endMark = "-- ================= LAYOUT:$Name END ================="
    $startIndex = $Text.IndexOf($begin)
    $endIndex = $Text.IndexOf($endMark)
    if ($startIndex -lt 0 -or $endIndex -lt 0 -or $endIndex -le $startIndex) {
        throw "check-consistency.sql 缺少布局段：$Name"
    }
    return $Text.Substring($startIndex + $begin.Length, $endIndex - $startIndex - $begin.Length)
}

function Resolve-DbLayout {
    if ($Layout -ne 'auto') {
        return [pscustomobject]@{ Name = $Layout; Reason = '由 -Layout 参数指定' }
    }

    $shardResult = Invoke-MySqlText -Sql "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = 'ticket_order_0' AND table_name IN ('d_order_0','d_order_1','d_order_2','d_order_3');"
    $singleResult = Invoke-MySqlText -Sql "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = 'ticket_order' AND table_name = 'd_order';"
    $shardCount = 0
    $singleCount = 0
    if ($shardResult.Code -eq 0) { $shardCount = [int]$shardResult.Text }
    if ($singleResult.Code -eq 0) { $singleCount = [int]$singleResult.Text }

    if ($shardCount -eq 4 -and $singleCount -eq 1) {
        $shardMax = Get-MaxCreateTime -LayoutName 'sharded'
        $singleMax = Get-MaxCreateTime -LayoutName 'single-db'
        if ($singleMax -gt $shardMax) {
            return [pscustomobject]@{ Name = 'single-db'; Reason = "两种布局都存在，单库最新写入更晚（$($singleMax.ToString('yyyy-MM-dd HH:mm:ss'))）" }
        }
        return [pscustomobject]@{ Name = 'sharded'; Reason = "两种布局都存在，按默认分片模式断言（分片最新写入 $($shardMax.ToString('yyyy-MM-dd HH:mm:ss'))）" }
    }
    if ($shardCount -eq 4) {
        return [pscustomobject]@{ Name = 'sharded'; Reason = '检测到 8 张订单分片表' }
    }
    if ($singleCount -eq 1) {
        return [pscustomobject]@{ Name = 'single-db'; Reason = '检测到单库 ticket_order.d_order' }
    }
    throw '未找到订单表：ticket_order_0/1 或 ticket_order 都不存在。请先执行 sql/04_ticket_order.sql 初始化。'
}

function Get-MaxCreateTime {
    param([string]$LayoutName)

    if ($LayoutName -eq 'sharded') {
        $sql = @"
SELECT COALESCE(MAX(create_time), '1000-01-01 00:00:00')
FROM (
    SELECT create_time FROM ticket_order_0.d_order_0
    UNION ALL SELECT create_time FROM ticket_order_0.d_order_1
    UNION ALL SELECT create_time FROM ticket_order_0.d_order_2
    UNION ALL SELECT create_time FROM ticket_order_0.d_order_3
    UNION ALL SELECT create_time FROM ticket_order_1.d_order_0
    UNION ALL SELECT create_time FROM ticket_order_1.d_order_1
    UNION ALL SELECT create_time FROM ticket_order_1.d_order_2
    UNION ALL SELECT create_time FROM ticket_order_1.d_order_3
) all_orders;
"@
    } else {
        $sql = "SELECT COALESCE(MAX(create_time), '1000-01-01 00:00:00') FROM ticket_order.d_order;"
    }
    $result = Invoke-MySqlText -Sql $sql
    if ($result.Code -ne 0 -or [string]::IsNullOrWhiteSpace($result.Text)) {
        return [datetime]'1000-01-01'
    }
    try { return [datetime]::Parse($result.Text) } catch { return [datetime]'1000-01-01' }
}

function Test-OutboxTables {
    param([string]$LayoutName)

    if ($LayoutName -eq 'sharded') {
        $sql = "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema IN ('ticket_order_0','ticket_order_1') AND table_name IN ('d_order_event_0','d_order_event_1','d_order_event_2','d_order_event_3');"
        $expected = 8
    } else {
        $sql = "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = 'ticket_order' AND table_name = 'd_order_event';"
        $expected = 1
    }
    $result = Invoke-MySqlText -Sql $sql
    if ($result.Code -ne 0) { return $false }
    return ([int]$result.Text -eq $expected)
}

function Convert-AssertionOutput {
    param([string[]]$Lines)

    $rows = [ordered]@{}
    $current = ''
    foreach ($line in $Lines) {
        $trim = ([string]$line).Trim()
        if ($trim -match '^@@ASSERT:([A-Z0-9]+)$') {
            $current = $Matches[1]
            if (-not $rows.Contains($current)) {
                $rows[$current] = New-Object System.Collections.ArrayList
            }
            continue
        }
        if ($current -ne '' -and $trim -ne '') {
            [void]$rows[$current].Add($trim)
        }
    }
    return $rows
}

function Invoke-ConsistencyCheck {
    param([string]$StageLabel)

    if (-not $script:MySqlReady) {
        return $null
    }
    try {
        $layoutName = $script:DbLayout.Name
        if ($layoutName -eq 'sharded') {
            $coreSection = Get-SqlSection -Text $script:ConsistencySqlText -Name 'SHARDED-CORE'
            $outboxSection = Get-SqlSection -Text $script:ConsistencySqlText -Name 'SHARDED-OUTBOX'
        } else {
            $coreSection = Get-SqlSection -Text $script:ConsistencySqlText -Name 'SINGLE-CORE'
            $outboxSection = Get-SqlSection -Text $script:ConsistencySqlText -Name 'SINGLE-OUTBOX'
        }
        $sqlText = $coreSection
        $outboxEvaluated = $false
        if ($script:OutboxAvailable) {
            $sqlText += "`n" + $outboxSection
            $outboxEvaluated = $true
        }

        $tempFile = Join-Path $env:TEMP ('ticket-consistency-' + [guid]::NewGuid().ToString('N') + '.sql')
        [System.IO.File]::WriteAllText($tempFile, $sqlText, (New-Object System.Text.UTF8Encoding($true)))
        try {
            $execution = Invoke-MySqlFile -Path $tempFile
        } finally {
            Remove-Item -LiteralPath $tempFile -Force -ErrorAction SilentlyContinue
        }

        if ($execution.Code -ne 0) {
            $errorText = (($execution.Lines) -join "`n").Trim()
            return [pscustomobject]@{
                Error = "执行一致性 SQL 失败（mysql 退出码 $($execution.Code)）：`n$errorText"
                Rows = [ordered]@{}
                OutboxEvaluated = $false
            }
        }
        return [pscustomobject]@{
            Error = ''
            Rows = Convert-AssertionOutput -Lines $execution.Lines
            OutboxEvaluated = $outboxEvaluated
        }
    } catch {
        return [pscustomobject]@{ Error = $_.Exception.Message; Rows = [ordered]@{}; OutboxEvaluated = $false }
    }
}

$script:AssertionMeta = @(
    [pscustomobject]@{ Id = 'A1'; Title = '超卖：累计扣减 > 票档总库存' },
    [pscustomobject]@{ Id = 'A1B'; Title = '超卖（严格）：净扣减 > 票档总库存' },
    [pscustomobject]@{ Id = 'A1C'; Title = '票档 remain_stock 越界' },
    [pscustomobject]@{ Id = 'A2'; Title = '已支付订单缺 PAID 支付单' },
    [pscustomobject]@{ Id = 'A2B'; Title = 'PAID 支付单对应订单缺失/状态异常' },
    [pscustomobject]@{ Id = 'A3'; Title = '有扣减流水但订单不存在（丢单）' },
    [pscustomobject]@{ Id = 'A4'; Title = '已取消/退款订单缺释放流水' },
    [pscustomobject]@{ Id = 'A5'; Title = '发件箱判死但库存未释放' }
)

function Show-ConsistencyComparison {
    param($Baseline, $Post)

    $totalNew = 0
    $failing = 0
    $skipped = 0

    Write-Host ''
    Write-Host '一致性断言明细（0 行 = 通过；只把「恢复后比基线新增」判为本次失败）' -ForegroundColor Cyan
    Write-Host ('  {0,-6} {1,-34} {2,6} {3,8} {4,6}  {5}' -f 'ID', '断言', '基线', '恢复后', '新增', '结论')
    Write-Host ('  ' + ('-' * 78))

    foreach ($meta in $script:AssertionMeta) {
        $id = $meta.Id
        $baselineCount = 0
        $postCount = 0
        if ($null -ne $Baseline -and $null -ne $Baseline.Rows -and $Baseline.Rows.Contains($id)) {
            $baselineCount = $Baseline.Rows[$id].Count
        }
        $evaluated = $true
        if ($null -eq $Post) {
            $evaluated = $false
        } elseif ($id -eq 'A5' -and -not $Post.OutboxEvaluated) {
            $evaluated = $false
        } elseif (-not $Post.Rows.Contains($id)) {
            # mysql 输出里没有该 marker，说明 SQL 没执行到（例如段缺失），按未评估处理
            $evaluated = $false
        } else {
            $postCount = $Post.Rows[$id].Count
        }

        if (-not $evaluated) {
            $skipped++
            Write-Host ('  {0,-6} {1,-34} {2,6} {3,8} {4,6}  SKIPPED' -f $id, $meta.Title, $baselineCount, '-', '-') -ForegroundColor Yellow
            continue
        }

        $newCount = $postCount - $baselineCount
        if ($newCount -lt 0) { $newCount = 0 }
        $totalNew += $newCount
        $status = 'PASS'
        $color = 'Green'
        if ($postCount -gt 0 -and $newCount -gt 0) {
            $status = 'FAIL'
            $color = 'Red'
            $failing++
        } elseif ($postCount -gt 0) {
            $status = 'WARN（历史违规，无新增）'
            $color = 'Yellow'
        }
        Write-Host ('  {0,-6} {1,-34} {2,6} {3,8} {4,6}  {5}' -f $id, $meta.Title, $baselineCount, $postCount, $newCount, $status) -ForegroundColor $color

        if ($postCount -gt 0 -and $newCount -gt 0) {
            $sampleRows = $Post.Rows[$id] | Select-Object -First 3
            foreach ($row in $sampleRows) {
                $display = if ($row.Length -gt 180) { $row.Substring(0, 180) + '...' } else { $row }
                Write-Host ('      现场：' + $display) -ForegroundColor DarkYellow
            }
        }
    }

    return [pscustomobject]@{
        TotalNew = $totalNew
        Failing = $failing
        Skipped = $skipped
    }
}

# ------------------------------------------------------------------
# 主流程
# ------------------------------------------------------------------

Write-Title 'Ticket-System 可靠性演练编排（本地/测试环境专用）'

if ([string]::IsNullOrWhiteSpace($BaseUrl)) {
    Write-Fail 'BaseUrl 不能为空。'
    exit 2
}
$BaseUrl = $BaseUrl.TrimEnd('/')

$selected = @()
if ($Scenario -eq 'all') { $selected = @('redis', 'kafka', 'callback') } else { $selected = @($Scenario) }

Write-Host "场景选择 : $Scenario（$($selected -join ', ')）"
Write-Host "网关地址 : $BaseUrl"
Write-Host "自动模式 : $(if ($Auto) { '是（不等待人工确认，故障窗口 ' + $ObserveSeconds + 's）' } else { '否（每步等待确认）' })"
Write-Host "压测参数 : concurrency=$Concurrency duration=${DurationSeconds}s programId=$ProgramId categoryId=$(if ($CategoryId -gt 0) { $CategoryId } else { '自动解析' })"
Write-Host ''
Write-Host '计划步骤：'
Write-Host '  1) 预检网关 / Docker / MySQL'
Write-Host '  2) 记录一致性基线'
foreach ($component in $selected) {
    if ($component -eq 'redis') { Write-Host '  3) Redis 故障：stop → 引导压测 → start → 等待重连' }
    if ($component -eq 'kafka') { Write-Host '  4) Kafka 故障：stop → 引导压测 → start → 等待 Outbox 重投' }
    if ($component -eq 'callback') { Write-Host '  5) 重复支付回调：连续 N 次 Mock 回调 → 校验支付单/订单幂等' }
}
Write-Host '  6) 恢复后一致性断言（A1~A5）并对比基线'
Write-Host ''

# 1) 网关预检
if (-not (Test-Gateway)) {
    Write-Fail "网关不可访问或节目接口非 code=0：$BaseUrl/api/program/programs?page=1&size=1"
    Write-Host '处理建议：先启动 eureka/gateway 与 program 服务（或 docker compose up -d），确认浏览器/curl 能返回 {"code":0,...}。'
    exit 2
}
Write-Ok '网关预检通过'
Add-StepResult -Name '网关预检' -Status 'PASS'

# Docker 预检（仅注入组件需要）
$needDocker = ($selected -contains 'redis') -or ($selected -contains 'kafka')
if ($needDocker) {
    $dockerProblem = Test-DockerReady
    if ($dockerProblem -ne '') {
        Write-Fail $dockerProblem
        Add-StepResult -Name 'Docker 预检' -Status 'FAIL' -Detail $dockerProblem
        exit 2
    }
    Write-Ok 'Docker 预检通过'
    Add-StepResult -Name 'Docker 预检' -Status 'PASS'
}

# MySQL 预检
$script:MySqlExe = Find-MySqlExe
$script:MySqlReady = $false
$script:MySqlSettings = $null
$script:DbLayout = $null
$script:OutboxAvailable = $false
$script:ConsistencySqlText = ''

if ([string]::IsNullOrWhiteSpace($script:MySqlExe)) {
    Write-Warn '未找到 mysql.exe，SQL 断言将标记 SKIPPED（不影响故障注入与压测）。'
    Write-Host '  手工执行方式：安装 MySQL 客户端后执行 .\tools\chaos\run-chaos.ps1，或参考 check-consistency.sql 头部的命令。' -ForegroundColor DarkYellow
    Add-StepResult -Name 'MySQL 预检' -Status 'SKIPPED' -Detail '未找到 mysql.exe'
} else {
    Write-Info "使用 mysql 客户端：$($script:MySqlExe)"
    $script:MySqlSettings = Get-MySqlSettings
    if (Test-MySqlConnection) {
        $script:MySqlReady = $true
        try {
            $script:DbLayout = Resolve-DbLayout
            $script:OutboxAvailable = Test-OutboxTables -LayoutName $script:DbLayout.Name
            $script:ConsistencySqlText = [System.IO.File]::ReadAllText($consistencySqlPath, [System.Text.Encoding]::UTF8)
            Write-Ok "MySQL 可用，布局=$($script:DbLayout.Name)（$($script:DbLayout.Reason)），Outbox 表=$($script:OutboxAvailable)"
            Add-StepResult -Name 'MySQL 预检' -Status 'PASS'
        } catch {
            Write-Fail "数据库布局检测失败：$($_.Exception.Message)"
            $script:MySqlReady = $false
            Add-StepResult -Name 'MySQL 预检' -Status 'FAIL' -Detail $_.Exception.Message
        }
    } else {
        Write-Warn 'mysql 客户端存在但连接失败（账号/密码/端口不对），SQL 断言将标记 SKIPPED。'
        Write-Host '  可用环境变量覆盖：MYSQL_HOST / MYSQL_PORT / MYSQL_USER / MYSQL_PASSWORD；' -ForegroundColor DarkYellow
        Write-Host '  或修改 docker/.env 中的 MYSQL_* 后重试；也可用 -MySqlExe 指定客户端路径。' -ForegroundColor DarkYellow
        Add-StepResult -Name 'MySQL 预检' -Status 'SKIPPED' -Detail '连接失败'
    }
}

# 2) 基线
$baseline = $null
if ($script:MySqlReady) {
    Write-Step '记录一致性基线 ...'
    $baseline = Invoke-ConsistencyCheck -StageLabel '基线'
    if ($null -ne $baseline -and -not [string]::IsNullOrWhiteSpace($baseline.Error)) {
        Write-Fail $baseline.Error
        Add-StepResult -Name '基线一致性' -Status 'FAIL'
    } else {
        $baselineRows = 0
        if ($null -ne $baseline -and $null -ne $baseline.Rows) {
            foreach ($key in $baseline.Rows.Keys) { $baselineRows += $baseline.Rows[$key].Count }
        }
        if ($baselineRows -eq 0) {
            Write-Ok '基线一致性：0 行违规'
        } else {
            Write-Warn "基线已存在 $baselineRows 行违规（历史数据），本次演练只把「比基线新增」判为失败。"
            Write-Host '  建议在干净数据上演练，或先清理历史脏数据：' -ForegroundColor DarkYellow
            Write-Host '    手工执行 check-consistency.sql 查看现场，再按 d_stock_log 修数。' -ForegroundColor DarkYellow
        }
        Add-StepResult -Name '基线一致性' -Status 'PASS' -Detail "违规行 $baselineRows"
    }
} else {
    Write-Warn '跳过基线一致性（mysql 不可用）'
    Add-StepResult -Name '基线一致性' -Status 'SKIPPED'
}

# 交互确认
if (-not $Auto) {
    Write-Host ''
    $answer = Read-Host '即将停止演练组件容器并引导压测（本地/测试环境）。输入 Y 继续，其他键退出'
    if ($answer -ne 'Y' -and $answer -ne 'y') {
        Write-Warn '已取消演练。'
        exit 0
    }
}

function Invoke-ComponentChaos {
    param([string]$Component)

    if ($Component -eq 'redis') {
        $stopScript = Join-Path $scriptRoot 'redis-down.ps1'
        $startScript = Join-Path $scriptRoot 'redis-down.ps1'
        $displayName = 'Redis'
        $componentLabel = 'redis'
    } else {
        $stopScript = Join-Path $scriptRoot 'kafka-down.ps1'
        $startScript = Join-Path $scriptRoot 'kafka-down.ps1'
        $displayName = 'Kafka'
        $componentLabel = 'kafka'
    }

    Write-Title "$displayName 故障注入"
    Write-Step "1/3 停止 $displayName 容器 ..."
    $stopCode = Invoke-ChildScript -ScriptPath $stopScript -Parameters @{ Action = 'stop' }
    if ($stopCode -ne 0) {
        Write-Fail "$displayName 停止失败，跳过本组件后续步骤。请按上面提示排查（Docker/权限/容器名）。"
        Add-StepResult -Name "$displayName 故障注入" -Status 'FAIL'
        return
    }
    Add-StepResult -Name "$displayName 故障注入" -Status 'PASS'

    try {
        Write-Step "2/3 引导压测（$displayName 已停止）..."
        Show-LoadTestGuide -ComponentLabel $componentLabel
        $loadStatus = Invoke-LoadTestIfRequested -ComponentLabel $componentLabel
        if ($Auto) {
            Write-Info "-Auto 模式：等待 $ObserveSeconds 秒作为故障窗口（如已手工/自动完成压测可忽略）。"
            Start-Sleep -Seconds $ObserveSeconds
        } elseif ($loadStatus -eq 'MANUAL') {
            $null = Read-Host '压测完成后按回车恢复组件'
        }
        Add-StepResult -Name "$displayName 压测阶段" -Status $loadStatus
    } catch {
        Write-Fail "$displayName 压测阶段失败：$($_.Exception.Message)"
        Add-StepResult -Name "$displayName 压测阶段" -Status 'FAIL'
    } finally {
        Write-Step "3/3 恢复 $displayName 容器并等待健康 ..."
        $startCode = Invoke-ChildScript -ScriptPath $startScript -Parameters @{ Action = 'start' }
        if ($startCode -ne 0) {
            Write-Fail "$displayName 恢复失败！请立即手工恢复：.\tools\chaos\$componentLabel-down.ps1 -Action start"
            Add-StepResult -Name "$displayName 恢复" -Status 'FAIL'
        } else {
            Add-StepResult -Name "$displayName 恢复" -Status 'PASS'
        }
    }

    if ($startCode -ne 0) {
        return
    }

    if ($RecoveryWaitSeconds -gt 0) {
        Write-Info "等待 $RecoveryWaitSeconds 秒，让应用重连 / Outbox 重投 / 延迟队列恢复 ..."
        Start-Sleep -Seconds $RecoveryWaitSeconds
    }
}

foreach ($component in $selected) {
    if ($component -eq 'redis' -or $component -eq 'kafka') {
        Invoke-ComponentChaos -Component $component
    }
    if ($component -eq 'callback') {
        Write-Title '重复支付回调幂等验证'
        if ([string]::IsNullOrWhiteSpace($OrderNumber)) {
            Write-Warn '未传 -OrderNumber，跳过重复回调场景。'
            Write-Host '  用法：先创建并支付一笔订单，再执行：' -ForegroundColor DarkYellow
            Write-Host '    .\tools\chaos\run-chaos.ps1 -Scenario callback -OrderNumber <订单号> -Token $env:LT_JWT' -ForegroundColor DarkYellow
            Add-StepResult -Name '重复支付回调' -Status 'SKIPPED' -Detail '缺少 -OrderNumber'
        } elseif ([string]::IsNullOrWhiteSpace($Token)) {
            Write-Warn 'callback 场景需要 -Token（下单用户 JWT），已跳过。'
            Add-StepResult -Name '重复支付回调' -Status 'SKIPPED' -Detail '缺少 -Token'
        } else {
            $callbackScript = Join-Path $scriptRoot 'duplicate-pay-callback.ps1'
            $callbackCode = Invoke-ChildScript -ScriptPath $callbackScript -Parameters @{
                OrderNumber = $OrderNumber
                Token       = $Token
                BaseUrl     = $BaseUrl
                Times       = 5
            }
            if ($callbackCode -eq 0) {
                Add-StepResult -Name '重复支付回调' -Status 'PASS'
            } else {
                Add-StepResult -Name '重复支付回调' -Status 'FAIL'
            }
        }
    }
}

# 6) 恢复后一致性断言
$post = $null
$comparison = $null
if ($script:MySqlReady) {
    Write-Title '恢复后一致性断言'
    Write-Step '等待 2 秒让延迟队列/Outbox 的补偿动作收口 ...'
    Start-Sleep -Seconds 2
    $post = Invoke-ConsistencyCheck -StageLabel '恢复后'
    if ($null -ne $post -and -not [string]::IsNullOrWhiteSpace($post.Error)) {
        Write-Fail $post.Error
        Add-StepResult -Name '恢复后一致性' -Status 'FAIL' -Detail 'SQL 执行失败'
    } else {
        $comparison = Show-ConsistencyComparison -Baseline $baseline -Post $post
        if ($comparison.TotalNew -eq 0) {
            Write-Ok '一致性断言：恢复后未新增违规。'
            Add-StepResult -Name '恢复后一致性' -Status 'PASS' -Detail "新增违规 0 行，跳过 $($comparison.Skipped) 条"
        } else {
            Write-Fail "一致性断言：新增 $($comparison.TotalNew) 行违规，$($comparison.Failing) 条断言失败。"
            Add-StepResult -Name '恢复后一致性' -Status 'FAIL' -Detail "新增违规 $($comparison.TotalNew) 行"
        }
    }
} else {
    Write-Warn '跳过恢复后一致性断言（mysql 不可用）。'
    Add-StepResult -Name '恢复后一致性' -Status 'SKIPPED' -Detail 'mysql 不可用'
}

# 汇总
Write-Title '演练结果摘要'
$failCount = 0
$passCount = 0
$skipCount = 0
foreach ($stepResult in $script:StepResults) {
    $color = 'Gray'
    switch ($stepResult.Status) {
        'PASS' { $color = 'Green'; $passCount++ }
        'FAIL' { $color = 'Red'; $failCount++ }
        'SKIPPED' { $color = 'Yellow'; $skipCount++ }
        default { $color = 'Cyan' }
    }
    $detail = $stepResult.Detail
    if ([string]::IsNullOrWhiteSpace($detail)) { $detail = '' }
    Write-Host ('  {0,-22} {1,-10} {2}' -f $stepResult.Name, $stepResult.Status, $detail) -ForegroundColor $color
}
Write-Host ''
if ($failCount -eq 0) {
    Write-Host "整场判定：PASS（$passCount 项通过，$skipCount 项跳过，0 项失败）" -ForegroundColor Green
    if ($skipCount -gt 0) {
        Write-Host '注意：跳过项（如 mysql 缺失）意味着「未验证」，不等于通过。请在具备环境后补跑。' -ForegroundColor Yellow
    }
    exit 0
} else {
    Write-Host "整场判定：FAIL（$failCount 项失败，$passCount 项通过，$skipCount 项跳过）" -ForegroundColor Red
    Write-Host '请按失败步骤的提示排查；若组件未恢复，先执行 .\tools\chaos\redis-down.ps1 -Action start / kafka-down.ps1 -Action start。'
    exit 1
}
