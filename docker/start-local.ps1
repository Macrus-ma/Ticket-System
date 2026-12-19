# Ticket-System 本地一键启动（不使用 Docker，需本机已有 MySQL、Redis 与 RabbitMQ）
# 用法：.\docker\start-local.ps1             # 先做一次增量 mvn install，再启动全部服务
#       .\docker\start-local.ps1 -SkipBuild  # 确认框架/API 模块没改动时跳过安装，启动更快
# 注意：该脚本会为每个服务打开一个隐藏窗口，日志写到项目根目录 logs\ 下
#
# 密钥来源（优先级：命令行参数 > 环境变量 > docker\.env）：
# MYSQL_PASSWORD / JWT_SECRET / DATA_KEY 必填。
#   真实值请放在 docker\.env（已被 .gitignore 忽略），不要写回本文件。
param(
    [string]$MySqlHost,
    [string]$MySqlPort,
    [string]$MySqlUser,
    [string]$MySqlPassword,
    [string]$RedisHost,
    [string]$RedisPort,
    [string]$RedisPassword,
    [string]$RabbitMqHost,
    [string]$RabbitMqPort,
    [string]$RabbitMqUser,
    [string]$RabbitMqPassword,
    [string]$JwtSecret,
    [string]$DataKey,
    [string]$AiBaseUrl,
    [string]$AiApiKey,
    [string]$AiModel,
    [string]$NacosServerAddr,
    # 首次启动时把 docker\nacos\config 下的默认配置发布到 Nacos（会覆盖 Nacos 里同名 dataId）
    [switch]$SeedConfig,
    # 跳过启动前的依赖安装（仅在确认框架/API 模块没有改动、想快速重启时使用）
    [switch]$SkipBuild
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root
$logDir = Join-Path $root 'logs'
New-Item -ItemType Directory -Force -Path $logDir | Out-Null

# 预安装依赖与各服务的 spring-boot:run 都走同一个 Maven 可执行文件
$mavenCmd = 'E:\Maven\apache-maven-3.9.15\bin\mvn.cmd'
if (-not (Test-Path -LiteralPath $mavenCmd)) {
    Write-Host ("找不到 Maven：{0}；请安装 Maven 或修改本脚本里的 `$mavenCmd。" -f $mavenCmd) -ForegroundColor Red
    exit 1
}

# ---------- 配置读取：参数 > 环境变量 > docker\.env，绝不内联默认密钥 ----------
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

$dotEnv = Read-DotEnv (Join-Path $PSScriptRoot '.env')

function Resolve-Config([string]$paramValue, [string]$envName, [string]$defaultValue) {
    if ($paramValue) { return $paramValue }
    if ($envName) {
        $fromEnv = [Environment]::GetEnvironmentVariable($envName)
        if ($fromEnv) { return $fromEnv }
        if ($dotEnv.ContainsKey($envName) -and $dotEnv[$envName]) { return $dotEnv[$envName] }
    }
    return $defaultValue
}

$MySqlHost = Resolve-Config $MySqlHost 'MYSQL_HOST' '127.0.0.1'
$MySqlPort = Resolve-Config $MySqlPort 'MYSQL_PORT' '3306'
$MySqlUser = Resolve-Config $MySqlUser 'MYSQL_USER' 'ticket'
$MySqlPassword = Resolve-Config $MySqlPassword 'MYSQL_PASSWORD' ''
$RedisHost = Resolve-Config $RedisHost 'REDIS_HOST' '127.0.0.1'
$RedisPort = Resolve-Config $RedisPort 'REDIS_PORT' '6379'
$RedisPassword = Resolve-Config $RedisPassword 'REDIS_PASSWORD' ''
$RabbitMqHost = Resolve-Config $RabbitMqHost 'RABBITMQ_HOST' '127.0.0.1'
$RabbitMqPort = Resolve-Config $RabbitMqPort 'RABBITMQ_PORT' '5672'
$RabbitMqUser = Resolve-Config $RabbitMqUser 'RABBITMQ_USER' 'ticket'
$RabbitMqPassword = Resolve-Config $RabbitMqPassword 'RABBITMQ_PASSWORD' ''
$JwtSecret = Resolve-Config $JwtSecret 'JWT_SECRET' ''
$DataKey = Resolve-Config $DataKey 'DATA_KEY' ''
$AiBaseUrl = Resolve-Config $AiBaseUrl 'AI_BASE_URL' 'https://api.deepseek.com'
$AiApiKey = Resolve-Config $AiApiKey 'AI_API_KEY' ''
$AiModel = Resolve-Config $AiModel 'AI_MODEL' 'deepseek-chat'
# 配置中心是可选依赖：Nacos 不可用时服务会用本地 application.yml 启动（import 写了 optional:）
$NacosServerAddr = Resolve-Config $NacosServerAddr 'NACOS_SERVER_ADDR' '127.0.0.1:8848'
$TicketIdHmacKey = Resolve-Config '' 'TICKET_ID_HMAC_KEY' ''
$TicketQrSigningKey = Resolve-Config '' 'TICKET_QR_SIGNING_KEY' ''

$missing = @()
if (-not $MySqlPassword) { $missing += 'MYSQL_PASSWORD' }
if (-not $JwtSecret) { $missing += 'JWT_SECRET' }
if (-not $DataKey) { $missing += 'DATA_KEY' }
if (-not $TicketIdHmacKey) { $missing += 'TICKET_ID_HMAC_KEY' }
if (-not $TicketQrSigningKey) { $missing += 'TICKET_QR_SIGNING_KEY' }
if (-not $RabbitMqPassword) { $missing += 'RABBITMQ_PASSWORD' }
if ($missing.Count -gt 0) {
    Write-Host ("缺少必填配置：{0}" -f ($missing -join ', ')) -ForegroundColor Red
    Write-Host '处理方法：复制 docker\.env.example 为 docker\.env 并填写真实值（该文件已被 .gitignore 忽略）。' -ForegroundColor Yellow
    Write-Host '临时方案：$env:JWT_SECRET=''...''; .\docker\start-local.ps1' -ForegroundColor Yellow
    exit 1
}
# 强度提醒只警告不阻断：泄露过的密钥必须轮换，长度只是最低要求
if ($JwtSecret.Length -lt 32) { Write-Host 'WARN: JWT_SECRET 建议至少 32 字符' -ForegroundColor Yellow }
if ($DataKey.Length -lt 40) { Write-Host 'WARN: DATA_KEY 应为 32 字节的 Base64（约 44 字符）' -ForegroundColor Yellow }
if ($TicketIdHmacKey.Length -lt 32) { Write-Host 'WARN: TICKET_ID_HMAC_KEY 至少 32 字符' -ForegroundColor Yellow }
if ($TicketQrSigningKey.Length -lt 32) { Write-Host 'WARN: TICKET_QR_SIGNING_KEY 至少 32 字符' -ForegroundColor Yellow }

# 使用本机 Maven 默认仓库；如需指定仓库，请在运行前自行设置 MAVEN_OPTS
& (Join-Path $root 'tools/use-java21.ps1')

$identityDir = Join-Path $root '.service-identities'
$identityTool = Join-Path $root 'ticket-framework/ticket-common-core/src/main/java/com/ticket/common/core/util/ServiceIdentityKeys.java'
& (Join-Path $env:JAVA_HOME 'bin/java.exe') $identityTool $identityDir
if ($LASTEXITCODE -ne 0) { throw '服务身份密钥生成失败' }
$env:TICKET_SERVICE_IDENTITY_PUBLIC_KEYS = Join-Path $identityDir 'public'

# 公共环境变量（子进程继承）
$env:MYSQL_HOST = $MySqlHost
$env:MYSQL_PORT = $MySqlPort
$env:MYSQL_USER = $MySqlUser
$env:MYSQL_PASSWORD = $MySqlPassword
$env:REDIS_HOST = $RedisHost
$env:REDIS_PORT = $RedisPort
$env:REDIS_PASSWORD = $RedisPassword
$env:RABBITMQ_HOST = $RabbitMqHost
$env:RABBITMQ_PORT = $RabbitMqPort
$env:RABBITMQ_USER = $RabbitMqUser
$env:RABBITMQ_PASSWORD = $RabbitMqPassword
$env:RABBITMQ_VHOST = Resolve-Config '' 'RABBITMQ_VHOST' '/'
$env:EUREKA_URL = 'http://localhost:8761/eureka/'
$env:JWT_SECRET = $JwtSecret
$env:DATA_KEY = $DataKey
$env:SERVER_ADDRESS = '127.0.0.1'
$env:BROWSER_ORIGINS = Resolve-Config '' 'BROWSER_ORIGINS' 'http://localhost:5173,http://127.0.0.1:5173'
$env:SESSION_COOKIE_SECURE = Resolve-Config '' 'SESSION_COOKIE_SECURE' 'false'
$env:AI_BASE_URL = $AiBaseUrl
$env:AI_API_KEY = $AiApiKey
$env:AI_MODEL = $AiModel
$env:NACOS_SERVER_ADDR = $NacosServerAddr
$env:TICKET_ID_HMAC_KEY = $TicketIdHmacKey
$env:TICKET_QR_SIGNING_KEY = $TicketQrSigningKey

# ---------- 依赖预检：MySQL / Redis 没起来时服务会全部启动失败，先给出明确原因 ----------
function Test-TcpReachable([string]$targetHost, [int]$targetPort, [int]$timeoutMs = 1500) {
    $client = New-Object System.Net.Sockets.TcpClient
    try {
        $task = $client.ConnectAsync($targetHost, $targetPort)
        return ($task.Wait($timeoutMs) -and $client.Connected)
    } catch {
        return $false
    } finally {
        $client.Dispose()
    }
}

if (-not (Test-TcpReachable $MySqlHost ([int]$MySqlPort))) {
    Write-Host ("MySQL 连不上：{0}:{1}，请先启动 MySQL 8.4 并执行 sql\ 下的初始化脚本。" -f $MySqlHost, $MySqlPort) -ForegroundColor Red
    exit 1
}
if (-not (Test-TcpReachable $RedisHost ([int]$RedisPort))) {
    Write-Host ("Redis 连不上：{0}:{1}，请先启动 Redis 7.4。" -f $RedisHost, $RedisPort) -ForegroundColor Red
    exit 1
}
if (-not (Test-TcpReachable $RabbitMqHost ([int]$RabbitMqPort))) {
    Write-Host ("RabbitMQ 连不上：{0}:{1}，请先启动 RabbitMQ 4（可从 docker-compose 的 rabbitmq 服务或本机安装启动），账号密码与 docker/.env 的 RABBITMQ_USER/RABBITMQ_PASSWORD 保持一致。" -f $RabbitMqHost, $RabbitMqPort) -ForegroundColor Red
    exit 1
}

# ---------- Nacos 配置中心预检（不是必填依赖，没起来也能跑） ----------
$nacosBase = $NacosServerAddr.TrimEnd('/')
if ($nacosBase -notmatch '^https?://') { $nacosBase = "http://$nacosBase" }
$nacosReady = $false
try {
    $nacosHealth = Invoke-RestMethod "$nacosBase/nacos/v1/console/health/readiness" -TimeoutSec 3
    $nacosReady = ("$nacosHealth" -match 'OK')
} catch { $nacosReady = $false }
if ($nacosReady) {
    Write-Host ("Nacos 配置中心可用：{0}" -f $nacosBase) -ForegroundColor Green
    if ($SeedConfig) {
        Write-Host '发布 docker\nacos\config 下的默认配置 ...' -ForegroundColor Cyan
        & powershell -NoProfile -ExecutionPolicy Bypass -File (Join-Path $root 'tools\nacos\seed-config.ps1') -ServerAddr $NacosServerAddr
    } else {
        Write-Host '提示：首次运行建议先发布默认配置：powershell -File tools\nacos\seed-config.ps1（或加 -SeedConfig 自动发布）' -ForegroundColor DarkGray
    }
} else {
    Write-Host ("WARN: Nacos 不可用（{0}），服务将使用本地 application.yml 启动（optional 降级）。" -f $nacosBase) -ForegroundColor Yellow
}

# ---------- 本地仓库依赖安装 ----------
# 每个服务都是 mvn -pl <module> spring-boot:run 单独启动的，内部模块（ticket-common-*、ticket-*-api 等）
# 必须已经在本地 Maven 仓库里。模块新增/改名后没 install，会在 import 阶段就报
# "Could not resolve dependencies"，结果所有服务端口都不监听、健康检查全"未就绪"。
# 所以启动前统一做一次增量 install；源码没变时通常只要几十秒。
if (-not $SkipBuild) {
    Write-Host '安装内部依赖模块（mvn -B -DskipTests install）...' -ForegroundColor Cyan
    & $mavenCmd -B -DskipTests install
    if ($LASTEXITCODE -ne 0) {
        Write-Host '依赖安装失败：先修编译/依赖问题，服务无法启动。' -ForegroundColor Red
        exit 1
    }
}

function Start-Service-Module([string]$module, [string]$logName) {
    $identityFile = Join-Path $identityDir "private/$module.key"
    $env:TICKET_SERVICE_IDENTITY_PRIVATE_KEY = if (Test-Path -LiteralPath $identityFile) { $identityFile } else { '' }
    $out = Join-Path $logDir "$logName.log"
    $err = Join-Path $logDir "$logName.err.log"
    Write-Host "启动 $module ..." -ForegroundColor Cyan
    $runArgs = @('-B', '-q', '-pl', "ticket-services/$module", 'spring-boot:run')
    if ($module -eq 'ticket-pay-service') { $runArgs += '-Dspring-boot.run.profiles=local' }
    Start-Process -FilePath $mavenCmd `
        -ArgumentList $runArgs `
        -RedirectStandardOutput $out -RedirectStandardError $err -WindowStyle Hidden
}

function Test-ServiceHealthy([int]$port) {
    try {
        $resp = Invoke-RestMethod "http://localhost:$port/actuator/health" -TimeoutSec 3
        return ($resp.status -eq 'UP')
    } catch {
        # 端口还没监听或还在初始化，交给调用方重试
        return $false
    }
}

function Wait-ServiceHealthy([int]$port, [int]$timeoutSeconds) {
    $deadline = (Get-Date).AddSeconds($timeoutSeconds)
    while ((Get-Date) -lt $deadline) {
        if (Test-ServiceHealthy $port) { return $true }
        Start-Sleep -Seconds 2
    }
    return $false
}

Start-Service-Module 'ticket-eureka-server' 'eureka'
if (-not (Wait-ServiceHealthy 8761 90)) {
    Write-Host 'Eureka 90 秒内未就绪，后续服务无法注册；先看 logs\eureka.log 的首条 [ERROR]。' -ForegroundColor Red
    exit 1
}

$modules = @(
    @{ m = 'ticket-gateway'; n = 'gateway' },
    @{ m = 'ticket-user-service'; n = 'user-service' },
    @{ m = 'ticket-program-service'; n = 'program-service' },
    @{ m = 'ticket-trade-service'; n = 'trade-service' },
    @{ m = 'ticket-notification-service'; n = 'notification-service' },
    @{ m = 'ticket-pay-service'; n = 'pay-service' },
    @{ m = 'ticket-agent-service'; n = 'agent-service' },
    @{ m = 'ticket-admin-service'; n = 'admin-service' }
)
foreach ($item in $modules) {
    Start-Service-Module $item.m $item.n
    Start-Sleep -Seconds 3
}

Write-Host ''
Write-Host '全部服务已启动，等待健康状态（最多 180 秒）...' -ForegroundColor Yellow
$services = @(
    @{ p = 8761; n = 'eureka' },
    @{ p = 8080; n = 'gateway' },
    @{ p = 8091; n = 'user-service' },
    @{ p = 8083; n = 'program-service' },
    @{ p = 8084; n = 'trade-service' },
    @{ p = 8089; n = 'notification-service' },
    @{ p = 8085; n = 'pay-service' },
    @{ p = 8086; n = 'agent-service' },
    @{ p = 10082; n = 'admin-service' }
)
$deadline = (Get-Date).AddSeconds(180)
$pending = [System.Collections.ArrayList]::new()
foreach ($item in $services) { [void]$pending.Add($item) }
while ($pending.Count -gt 0 -and (Get-Date) -lt $deadline) {
    foreach ($item in @($pending)) {
        if (Test-ServiceHealthy $item.p) {
            Write-Host ("  {0,-16} :{1} => UP" -f $item.n, $item.p) -ForegroundColor Green
            [void]$pending.Remove($item)
        }
    }
    if ($pending.Count -gt 0) { Start-Sleep -Seconds 3 }
}
# 未就绪时直接把该服务日志的首条错误打出来，不用再逐个翻 logs\ 目录
foreach ($item in $pending) {
    Write-Host ("  {0,-16} :{1} => 未就绪" -f $item.n, $item.p) -ForegroundColor Red
    $serviceLog = Join-Path $logDir ("{0}.log" -f $item.n)
    if (Test-Path -LiteralPath $serviceLog) {
        $firstError = Select-String -LiteralPath $serviceLog -Pattern '^\[ERROR\]' | Select-Object -First 1
        if ($firstError) { Write-Host ("      日志首条错误：" + $firstError.Line) -ForegroundColor DarkYellow }
    }
}
Write-Host ''
Write-Host '访问入口：' -ForegroundColor Green
Write-Host '  统一接口文档   http://localhost:8080/swagger-ui.html（网关根路径 302 到这里）'
Write-Host '  Eureka 控制台  http://localhost:8761'
Write-Host '  前端 UI        cd frontend; npm run dev  ->  http://localhost:5173'
Write-Host ''
Write-Host '日志目录：' $logDir -ForegroundColor DarkGray
Write-Host '停止服务：Get-Process java | Stop-Process -Force' -ForegroundColor DarkGray
