<#
.SYNOPSIS
    故障注入：停止 / 启动 / 查看 Kafka 容器（默认 ticket-kafka）。

.DESCRIPTION
    只用于本地或演练环境。Kafka 在本项目只承载「下单事件异步落单」（topic order-create + order-create.DLT），
    停止后的预期行为（与项目既有机制对齐）：
      * order-service 发消息失败 → 发件箱 d_order_event 保留事件 + 降级同步落库（日志「下单事件投递失败，降级同步落库」），
        接口仍返回 200，订单可见；
      * 消费者不可用 → 事件停在已投递/待重投，Outbox 巡检按指数退避重投；恢复后补消费；
      * 死信补偿（order-create.DLT）暂停，恢复后由死信监听器或发件箱超时判死兜底；
      * 其他服务不依赖 Kafka（只有 order-service 生产/消费），读接口与支付接口不受影响。

.PARAMETER Action
    stop：停止容器并等待退出；start：启动并等待 healthy；status：只看状态。

.PARAMETER ContainerName
    容器名，默认取 docker/docker-compose.yml 中的 ticket-kafka。

.PARAMETER WaitSeconds
    等待容器进入目标状态的最长秒数，默认 60（KRaft 启动比 Redis 慢，脚本内部对 healthy 会用至少 90 秒）。

.EXAMPLE
    .\tools\chaos\kafka-down.ps1 -Action stop
.EXAMPLE
    .\tools\chaos\kafka-down.ps1 -Action start
#>
[CmdletBinding()]
param(
    [ValidateSet('stop', 'start', 'status')]
    [string]$Action = 'stop',

    [string]$ContainerName = 'ticket-kafka',

    [int]$WaitSeconds = 60
)

$ErrorActionPreference = 'Stop'

function Write-Step([string]$Text) { Write-Host "[Kafka] $Text" -ForegroundColor Cyan }
function Write-Ok([string]$Text) { Write-Host "[Kafka][ OK ] $Text" -ForegroundColor Green }
function Write-Warn([string]$Text) { Write-Host "[Kafka][WARN] $Text" -ForegroundColor Yellow }
function Write-Fail([string]$Text) { Write-Host "[Kafka][FAIL] $Text" -ForegroundColor Red }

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

function Test-KafkaTopics {
    param([string]$Name)
    # compose 里 kafka 镜像为 apache/kafka:3.9.1，脚本路径固定；失败时只提示、不当作致命错误
    $topicCheck = Invoke-Docker @('exec', $Name, '/opt/kafka/bin/kafka-topics.sh',
        '--bootstrap-server', 'localhost:9092', '--list')
    if ($topicCheck.Code -eq 0) {
        $topics = ($topicCheck.Output -split "`n" | Where-Object { $_.Trim() -ne '' })
        $wanted = $topics | Where-Object { $_ -match '^order-create(\.DLT)?$' }
        Write-Ok ('Kafka 可用，topic 列表包含：' + (($wanted -join ', ') -replace '^$', '（暂无 order-create，首次下单会自动创建）'))
        return $true
    }
    Write-Warn "kafka-topics.sh 检查失败：$($topicCheck.Output)"
    return $false
}

# ---------- 0. Docker 可用性 ----------
$dockerCommand = Get-Command docker.exe -ErrorAction SilentlyContinue
if ($null -eq $dockerCommand) {
    Write-Fail '未找到 docker.exe。'
    Write-Host '处理建议：安装并启动 Docker Desktop；若 Kafka 不是容器方式运行，请改用对应服务的启停命令。'
    exit 1
}
$dockerInfo = Invoke-Docker @('info', '--format', '{{.ServerVersion}}')
if ($dockerInfo.Code -ne 0) {
    Write-Fail 'Docker 守护进程不可用，无法操作容器。'
    Write-Host '处理建议：启动 Docker Desktop 后重试；先用 docker compose -f docker/docker-compose.yml ps 确认容器状态。'
    Write-Host ("docker 输出：" + $dockerInfo.Output)
    exit 1
}

$state = Get-ContainerState -Name $ContainerName
if ($null -eq $state) {
    Write-Fail "未找到容器 $ContainerName。"
    Write-Host '处理建议：' -ForegroundColor Yellow
    Write-Host '  1) 确认容器名：docker compose -f docker/docker-compose.yml ps'
    Write-Host '  2) 本机若使用外置/嵌入 Kafka，请用 -ContainerName 指定实际容器名；'
    Write-Host '  3) 若没有 Kafka 容器，本脚本不适用。'
    exit 1
}

switch ($Action) {
    'status' {
        Write-Ok "容器 $ContainerName 状态：$($state.Status)，health=$($state.Health)"
        if ($state.Status -eq 'running') {
            Test-KafkaTopics -Name $ContainerName | Out-Null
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
            Write-Host "处理建议：手动执行 docker stop $ContainerName 并检查 Docker 权限。"
            exit 1
        }
        $stopped = Wait-ContainerState -Name $ContainerName -ExpectedStatus @('exited', 'dead', 'created') `
            -ExpectedHealth $null -TimeoutSeconds $WaitSeconds
        if ($null -eq $stopped) {
            Write-Fail "等待容器进入停止状态超时（${WaitSeconds}s）。"
            exit 1
        }
        Write-Ok "Kafka 已停止（status=$($stopped.Status)）。"
        Write-Host ''
        Write-Host '故障期间预期现象：' -ForegroundColor Yellow
        Write-Host '  - 下单接口仍返回 200：发件箱存事件后降级同步落库（查 order-service 日志「降级同步落库」）；'
        Write-Host '  - d_order_event.status 出现 0/1（待投递/待消费），恢复后 Outbox 巡检重投；'
        Write-Host '  - 不应出现「库存已扣但订单查不到」：恢复后由 A3/A5 断言验证，超时事件会被判死并释放库存。'
        Write-Host ''
        Write-Host '恢复命令：' -ForegroundColor Yellow
        Write-Host "  .\tools\chaos\kafka-down.ps1 -Action start"
        Write-Host '恢复后建议等待 15~30 秒让发件箱重投，再执行：'
        Write-Host '  .\tools\chaos\run-chaos.ps1 -Auto -Scenario kafka'
        exit 0
    }
    'start' {
        if ($state.Status -eq 'running') {
            Write-Ok "容器 $ContainerName 已是 running（health=$($state.Health)）。"
            if ($state.Health -eq 'healthy' -or $state.Health -eq 'none') {
                Test-KafkaTopics -Name $ContainerName | Out-Null
            }
            exit 0
        }
        Write-Step "正在启动容器 $ContainerName ..."
        $start = Invoke-Docker @('start', $ContainerName)
        if ($start.Code -ne 0) {
            Write-Fail "docker start 失败：$($start.Output)"
            Write-Host '处理建议：检查容器是否被删除，必要时重建：'
            Write-Host '  docker compose -f docker/docker-compose.yml up -d kafka'
            exit 1
        }
        $running = Wait-ContainerState -Name $ContainerName -ExpectedStatus @('running') `
            -ExpectedHealth $null -TimeoutSeconds $WaitSeconds
        if ($null -eq $running) {
            Write-Fail "等待容器 running 超时（${WaitSeconds}s）。请查看：docker logs --tail 100 $ContainerName"
            exit 1
        }
        if ($running.Health -ne 'none') {
            Write-Step '等待 Kafka healthcheck 通过（kafka-topics --list，KRaft 首次启动约需 20~60s）...'
            $healthy = Wait-ContainerState -Name $ContainerName -ExpectedStatus @('running') `
                -ExpectedHealth @('healthy') -TimeoutSeconds ([Math]::Max($WaitSeconds, 90))
            if ($null -eq $healthy) {
                Write-Fail '等待 healthy 超时。请查看：docker inspect --format "{{json .State.Health}}" ' + $ContainerName
                exit 1
            }
            $running = $healthy
        }
        Write-Ok "Kafka 容器已恢复（status=$($running.Status)，health=$($running.Health)）。"
        if (-not (Test-KafkaTopics -Name $ContainerName)) {
            Write-Warn 'topic 检查未通过，但应用可能仍可用；建议查看 order-service 日志确认「发件箱重投」是否恢复。'
        }
        Write-Host '建议再等 15~30 秒让发件箱完成重投，然后执行：' -ForegroundColor Yellow
        Write-Host '  .\tools\chaos\run-chaos.ps1 -Auto -Scenario kafka'
        exit 0
    }
}
