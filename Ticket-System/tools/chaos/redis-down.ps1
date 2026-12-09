<#
.SYNOPSIS
    故障注入：停止 / 启动 / 查看 Redis 容器（默认 ticket-redis）。

.DESCRIPTION
    只用于本地或演练环境，禁止在生产执行。停止 Redis 后的预期行为（与项目既有机制对齐）：
      * 网关限流：Redis 异常时按 ticket.gateway.rate-limit.fail-open（默认 true）放行，接口不会被限流误杀；
      * 缓存：节目详情/票档缓存读取失败会回源 MySQL（日志会出现 Redis 相关 WARN），读接口通常仍可用；
      * 库存：扣减/释放 Lua、预扣 SETNX、分布式锁都依赖 Redis，下单大概率返回 50001/50300 或业务失败；
      * 延迟关单队列（ZSet）不可用，超时关单暂停，恢复后靠巡检继续；
      * 恢复后必须执行 tools/chaos/check-consistency.sql，确认没有产生丢单/超卖/未释放库存。

.PARAMETER Action
    stop：停止容器并等待退出；start：启动并等待 healthy；status：只查看状态。

.PARAMETER ContainerName
    容器名，默认取 docker/docker-compose.yml 中的 ticket-redis。

.PARAMETER WaitSeconds
    等待容器进入目标状态的最长秒数，默认 30；Kafka/Redis 首次启动较慢时可调大。

.EXAMPLE
    .\tools\chaos\redis-down.ps1 -Action stop
.EXAMPLE
    .\tools\chaos\redis-down.ps1 -Action start
#>
[CmdletBinding()]
param(
    [ValidateSet('stop', 'start', 'status')]
    [string]$Action = 'stop',

    [string]$ContainerName = 'ticket-redis',

    [int]$WaitSeconds = 30
)

$ErrorActionPreference = 'Stop'

function Write-Step([string]$Text) { Write-Host "[Redis] $Text" -ForegroundColor Cyan }
function Write-Ok([string]$Text) { Write-Host "[Redis][ OK ] $Text" -ForegroundColor Green }
function Write-Warn([string]$Text) { Write-Host "[Redis][WARN] $Text" -ForegroundColor Yellow }
function Write-Fail([string]$Text) { Write-Host "[Redis][FAIL] $Text" -ForegroundColor Red }

function Invoke-Docker {
    param([string[]]$DockerArgs)
    $previous = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    $output = & docker @DockerArgs 2>&1
    $code = $LASTEXITCODE
    $ErrorActionPreference = $previous
    return [pscustomobject]@{
        Code   = $code
        Output = (($output | ForEach-Object { [string]$_ }) -join "`n").Trim()
    }
}

function Get-ContainerState {
    param([string]$Name)
    $result = Invoke-Docker @('inspect', '--format',
        '{{.State.Status}}|{{if .State.Health}}{{.State.Health.Status}}{{else}}none{{end}}', $Name)
    if ($result.Code -ne 0) {
        return $null
    }
    $parts = $result.Output.Split('|')
    if ($parts.Length -lt 2) {
        return $null
    }
    return [pscustomobject]@{ Status = $parts[0]; Health = $parts[1] }
}

function Wait-ContainerState {
    param([string]$Name, [string[]]$ExpectedStatus, [string[]]$ExpectedHealth, [int]$TimeoutSeconds)
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    do {
        $state = Get-ContainerState -Name $Name
        if ($null -ne $state) {
            $statusOk = $ExpectedStatus -contains $state.Status
            $healthOk = ($null -eq $ExpectedHealth) -or ($ExpectedHealth -contains $state.Health)
            if ($statusOk -and $healthOk) {
                return $state
            }
        }
        Start-Sleep -Seconds 2
    } while ((Get-Date) -lt $deadline)
    return $null
}

# ---------- 0. Docker 可用性 ----------
$dockerCommand = Get-Command docker.exe -ErrorAction SilentlyContinue
if ($null -eq $dockerCommand) {
    Write-Fail '未找到 docker.exe。'
    Write-Host '处理建议：' -ForegroundColor Yellow
    Write-Host '  1) 安装并启动 Docker Desktop，确认 `docker version` 可用；'
    Write-Host '  2) 若本机 Redis 是 Windows 服务/Memurai 而不是容器，请改用服务命令，例如：'
    Write-Host '     Get-Service | Where-Object { $_.Name -match "redis|memurai" } | Stop-Service'
    Write-Host '  3) 或通过 -ContainerName 指定实际容器名。'
    exit 1
}

$dockerInfo = Invoke-Docker @('info', '--format', '{{.ServerVersion}}')
if ($dockerInfo.Code -ne 0) {
    Write-Fail 'Docker 守护进程不可用，无法操作容器。'
    Write-Host '处理建议：启动 Docker Desktop 后重试；若使用 docker compose，请先执行：'
    Write-Host '  docker compose -f docker/docker-compose.yml ps'
    Write-Host ("docker 输出：" + $dockerInfo.Output)
    exit 1
}

$state = Get-ContainerState -Name $ContainerName
if ($null -eq $state) {
    Write-Fail "未找到容器 $ContainerName。"
    Write-Host '处理建议：' -ForegroundColor Yellow
    Write-Host '  1) 确认容器名：docker compose -f docker/docker-compose.yml ps'
    Write-Host '  2) 若项目不是用 compose 启动的，请用 -ContainerName 指定实际容器名；'
    Write-Host '  3) 若根本没有 Redis 容器，本脚本不适用（可改用本机 Redis 服务命令）。'
    exit 1
}

switch ($Action) {
    'status' {
        Write-Ok "容器 $ContainerName 状态：$($state.Status)，health=$($state.Health)"
        if ($state.Status -eq 'running') {
            $ping = Invoke-Docker @('exec', $ContainerName, 'redis-cli', 'ping')
            if ($ping.Output -match 'PONG') {
                Write-Ok 'redis-cli ping -> PONG（未启用密码）'
            } elseif ($ping.Output -match 'NOAUTH') {
                Write-Ok 'redis-cli ping -> NOAUTH，说明服务在监听但需要密码（正常）'
            } else {
                Write-Warn ("redis-cli ping 输出：" + $ping.Output)
            }
        }
        exit 0
    }
    'stop' {
        if ($state.Status -ne 'running') {
            Write-Warn "容器 $ContainerName 当前不是 running（$($state.Status)），无需重复停止。"
            exit 0
        }
        Write-Step "正在停止容器 $ContainerName ..."
        $stop = Invoke-Docker @('stop', $ContainerName)
        if ($stop.Code -ne 0) {
            Write-Fail "docker stop 失败：$($stop.Output)"
            Write-Host '处理建议：确认当前用户有 Docker 权限；或手动执行：'
            Write-Host "  docker stop $ContainerName"
            exit 1
        }
        $stopped = Wait-ContainerState -Name $ContainerName -ExpectedStatus @('exited', 'dead', 'created') `
            -ExpectedHealth $null -TimeoutSeconds $WaitSeconds
        if ($null -eq $stopped) {
            Write-Fail "等待容器进入停止状态超时（${WaitSeconds}s）。"
            exit 1
        }
        Write-Ok "Redis 已停止（status=$($stopped.Status)）。"
        Write-Host ''
        Write-Host '故障期间预期现象：' -ForegroundColor Yellow
        Write-Host '  - 读接口：缓存回源 MySQL，多数仍 200，但延迟会升高；'
        Write-Host '  - 写接口：下单/取消/支付回调涉及分布式锁与库存 Lua，会出现 50001/50300 或业务失败；'
        Write-Host '  - 网关限流 fail-open=true 时放行，不会因 Redis 故障全站 429（可查网关 WARN 日志验证）。'
        Write-Host ''
        Write-Host '恢复命令：' -ForegroundColor Yellow
        Write-Host "  .\tools\chaos\redis-down.ps1 -Action start"
        Write-Host '恢复后执行一致性断言：'
        Write-Host '  .\tools\chaos\run-chaos.ps1 -Auto -Scenario redis'
        exit 0
    }
    'start' {
        if ($state.Status -eq 'running') {
            Write-Ok "容器 $ContainerName 已是 running（health=$($state.Health)），无需重复启动。"
            exit 0
        }
        Write-Step "正在启动容器 $ContainerName ..."
        $start = Invoke-Docker @('start', $ContainerName)
        if ($start.Code -ne 0) {
            Write-Fail "docker start 失败：$($start.Output)"
            Write-Host '处理建议：检查容器是否被删除（docker ps -a），必要时用 compose 重建：'
            Write-Host '  docker compose -f docker/docker-compose.yml up -d redis'
            exit 1
        }
        $running = Wait-ContainerState -Name $ContainerName -ExpectedStatus @('running') `
            -ExpectedHealth $null -TimeoutSeconds $WaitSeconds
        if ($null -eq $running) {
            Write-Fail "等待容器 running 超时（${WaitSeconds}s）。请查看日志：docker logs --tail 100 $ContainerName"
            exit 1
        }
        # 有 healthcheck 时继续等 healthy（compose 中 redis 使用 redis-cli ping 做健康检查）
        if ($running.Health -ne 'none') {
            Write-Step '等待 Redis 健康检查通过 ...'
            $healthy = Wait-ContainerState -Name $ContainerName -ExpectedStatus @('running') `
                -ExpectedHealth @('healthy') -TimeoutSeconds ([Math]::Max($WaitSeconds, 60))
            if ($null -eq $healthy) {
                Write-Fail '等待 healthy 超时，请查看：docker inspect --format "{{json .State.Health}}" ' + $ContainerName
                exit 1
            }
            $running = $healthy
        }
        $ping = Invoke-Docker @('exec', $ContainerName, 'redis-cli', 'ping')
        if ($ping.Output -match 'PONG') {
            Write-Ok "Redis 已恢复（status=$($running.Status)），redis-cli ping -> PONG"
        } elseif ($ping.Output -match 'NOAUTH') {
            Write-Ok "Redis 已恢复（status=$($running.Status)），redis-cli ping -> NOAUTH（需要密码，属正常）"
        } else {
            Write-Warn ("Redis 容器已 running，但 ping 输出异常：" + $ping.Output)
            Write-Host '可继续观察：docker logs --tail 100 ' + $ContainerName
        }
        Write-Host '建议再等 5~10 秒让应用重连，然后执行：' -ForegroundColor Yellow
        Write-Host '  .\tools\chaos\run-chaos.ps1 -Auto -Scenario redis'
        exit 0
    }
}
