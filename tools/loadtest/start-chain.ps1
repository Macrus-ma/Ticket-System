# 压测链路启动器
#
# 两种形态：
#   1) 默认（全量）：ES 检索开启、Kafka 异步落单开启、订单分库分表开启
#      —— 依赖本机（或容器）已提供 MySQL / Redis / Kafka(9092) / Elasticsearch(9200)
#   2) -Degraded：ES 关闭、Kafka 关闭（同步落单）、订单走单库
#      —— 只有 MySQL + Redis 时用，能跑通但测的是降级路径，结论必须按降级口径写
#
# 启动集合：eureka → gateway、user、program、pay → order
#   （agent / mcp / admin / customize 与下单链路的压测无关，不启动以省内存）
#
# 用法：
#   .\tools\loadtest\start-chain.ps1                 # 全量（推荐，Kafka/ES 可用时）
#   .\tools\loadtest\start-chain.ps1 -Degraded       # 降级（无 Kafka/ES）
#   .\tools\loadtest\start-chain.ps1 -HealthTimeoutSeconds 150
#
# 停止：Get-Process java | Stop-Process -Force
#
# 注意：本文件必须保存为 UTF-8 with BOM，否则 Windows PowerShell 5.1 会按 GBK 解析导致语法错误。

param(
    [switch]$Degraded,
    [int]$HealthTimeoutSeconds = 120,
    [string]$LogDir = '',
    [int]$RateLimitOrder = 100000,
    [int]$RateLimitProgram = 100000
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
Set-Location $root
if (-not $LogDir) { $LogDir = Join-Path $root 'logs' }
New-Item -ItemType Directory -Force -Path $LogDir | Out-Null

# ---------- 读取 docker\.env（密钥不落脚本，缺失则直接失败） ----------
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

$required = @('MYSQL_PASSWORD', 'JWT_SECRET', 'DATA_KEY')
$missing = @()
foreach ($name in $required) {
    if (-not (Get-Config $name '')) { $missing += $name }
}
if ($missing.Count -gt 0) {
    Write-Host ("缺少必填配置：{0}；请先按 docker\.env.example 配置 docker\.env" -f ($missing -join ', ')) -ForegroundColor Red
    exit 1
}

# ---------- 子进程共用的环境变量 ----------
$env:MYSQL_HOST = Get-Config 'MYSQL_HOST' '127.0.0.1'
$env:MYSQL_PORT = Get-Config 'MYSQL_PORT' '3306'
$env:MYSQL_USER = Get-Config 'MYSQL_USER' 'ticket'
$env:MYSQL_PASSWORD = Get-Config 'MYSQL_PASSWORD' ''
$env:REDIS_HOST = Get-Config 'REDIS_HOST' '127.0.0.1'
$env:REDIS_PORT = Get-Config 'REDIS_PORT' '6379'
$env:REDIS_PASSWORD = Get-Config 'REDIS_PASSWORD' ''
$env:EUREKA_URL = 'http://localhost:8761/eureka/'
$env:JWT_SECRET = Get-Config 'JWT_SECRET' ''
$env:JWT_EXPIRE_MINUTES = Get-Config 'JWT_EXPIRE_MINUTES' '120'
$env:DATA_KEY = Get-Config 'DATA_KEY' ''
$env:SHARDING_SQL_SHOW = 'false'

# ---------- 形态差异：全量 vs 降级 ----------
$mode = if ($Degraded) { 'degraded' } else { 'full' }
if ($Degraded) {
    $env:PROGRAM_ES_ENABLED = 'false'
    $env:PROGRAM_ES_REINDEX_ON_STARTUP = 'false'
    $env:ORDER_ASYNC_ENABLED = 'false'
    $env:KAFKA_BOOTSTRAP_SERVERS = 'localhost:9092'
} else {
    $env:PROGRAM_ES_ENABLED = 'true'
    $env:PROGRAM_ES_REINDEX_ON_STARTUP = 'true'
    $env:ELASTICSEARCH_URIS = 'http://localhost:9200'
    $env:ORDER_ASYNC_ENABLED = 'true'
    $env:KAFKA_BOOTSTRAP_SERVERS = 'localhost:9092'
}

# 压测要打穿网关限流才能测容量基线；结果必须按「限流已放大」口径写进文档
$env:GATEWAY_RATE_LIMIT_ENABLED = 'true'
$env:GATEWAY_RATE_LIMIT_ORDER = "$RateLimitOrder"
$env:GATEWAY_RATE_LIMIT_PROGRAM = "$RateLimitProgram"
$env:GATEWAY_RATE_LIMIT_DYNAMIC_ENABLED = 'false'

$javaHome = if (Test-Path 'E:\JDK\bin\java.exe') { 'E:\JDK' } else { $env:JAVA_HOME }
$java = Join-Path $javaHome 'bin\java.exe'
if (-not (Test-Path -LiteralPath $java)) { Write-Host "找不到 java：$java（请设置 JAVA_HOME）" -ForegroundColor Red; exit 1 }

$identityDir = Join-Path $root '.service-identities'
$identityTool = Join-Path $root 'ticket-framework/ticket-common-core/src/main/java/com/ticket/common/core/util/ServiceIdentityKeys.java'
& $java $identityTool $identityDir
if ($LASTEXITCODE -ne 0) { throw '服务身份密钥生成失败' }
$env:TICKET_SERVICE_IDENTITY_PUBLIC_KEYS = Join-Path $identityDir 'public'

function Start-Service-Jar([string]$module, [string]$logName, [string[]]$extraArgs) {
    $identityFile = Join-Path $identityDir "private/$module.key"
    $env:TICKET_SERVICE_IDENTITY_PRIVATE_KEY = if (Test-Path -LiteralPath $identityFile) { $identityFile } else { '' }
    $jar = Get-ChildItem -LiteralPath (Join-Path $root "ticket-services\$module\target") -Filter '*-1.0.0.jar' -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -notlike '*.original' } | Select-Object -First 1
    if (-not $jar) {
        Write-Host ("缺少构建产物：ticket-services\{0}\target\*-1.0.0.jar，请先执行 mvn -DskipTests package" -f $module) -ForegroundColor Red
        exit 1
    }
    $arguments = @('-jar', $jar.FullName, '-XX:+UseSerialGC', '-Xms128m', '-Xmx512m') + $extraArgs
    $out = Join-Path $LogDir "$logName.out.log"
    $err = Join-Path $LogDir "$logName.err.log"
    Write-Host ("启动 {0} ..." -f $logName) -ForegroundColor Cyan
    return Start-Process -FilePath $java -ArgumentList $arguments -PassThru `
        -RedirectStandardOutput $out -RedirectStandardError $err -WindowStyle Hidden
}

function Wait-Health([int]$port, [int]$timeoutSeconds, [string]$name) {
    $deadline = (Get-Date).AddSeconds($timeoutSeconds)
    while ((Get-Date) -lt $deadline) {
        try {
            $resp = Invoke-RestMethod "http://localhost:$port/actuator/health" -TimeoutSec 3
            if ($resp.status -eq 'UP') { return $true }
        } catch {
            # 还没起来，继续等
        }
        Start-Sleep -Seconds 2
    }
    Write-Host ("{0}（:{1}）在 {2} 秒内未就绪，看 logs\{3}.out.log" -f $name, $port, $timeoutSeconds, $name) -ForegroundColor Red
    return $false
}

$started = @()
$started += Start-Service-Jar 'ticket-eureka-server' 'eureka' @()
if (-not (Wait-Health 8761 60 'eureka')) { exit 1 }

$started += Start-Service-Jar 'ticket-gateway' 'gateway' @()
$started += Start-Service-Jar 'ticket-user-service' 'user' @()
$started += Start-Service-Jar 'ticket-program-service' 'program' @()
$payProfiles = if ($Degraded) { 'local,single-db' } else { 'local' }
$started += Start-Service-Jar 'ticket-pay-service' 'pay' @("--spring.profiles.active=$payProfiles")
if (-not (Wait-Health 8091 $HealthTimeoutSeconds 'user')) { exit 1 }
if (-not (Wait-Health 8083 $HealthTimeoutSeconds 'program')) { exit 1 }
if (-not (Wait-Health 8085 $HealthTimeoutSeconds 'pay')) { exit 1 }

$orderArgs = @()
if ($Degraded) { $orderArgs = @('--spring.profiles.active=single-db') }
$started += Start-Service-Jar 'ticket-order-service' 'order' $orderArgs

$ok = $true
$ok = (Wait-Health 8080 $HealthTimeoutSeconds 'gateway') -and $ok
$ok = (Wait-Health 8084 $HealthTimeoutSeconds 'order') -and $ok

Write-Host ''
Write-Host ("=== 链路状态（{0}）===" -f $mode) -ForegroundColor Cyan
$ports = @(
    @{ p = 8761; n = 'eureka' },
    @{ p = 8080; n = 'gateway' },
    @{ p = 8091; n = 'user-service' },
    @{ p = 8083; n = 'program-service' },
    @{ p = 8085; n = 'pay-service' },
    @{ p = 8084; n = 'order-service' }
)
foreach ($item in $ports) {
    try {
        $resp = Invoke-RestMethod "http://localhost:$($item.p)/actuator/health" -TimeoutSec 3
        Write-Host ("  {0,-16} :{1} => {2}" -f $item.n, $item.p, $resp.status) -ForegroundColor Green
    } catch {
        Write-Host ("  {0,-16} :{1} => 未就绪" -f $item.n, $item.p) -ForegroundColor Red
    }
}
Write-Host ''
if ($Degraded) {
    Write-Host '口径：ES 关闭（走 MySQL）、Kafka 关闭（同步落单）、order 单库' -ForegroundColor Yellow
} else {
    Write-Host '口径：ES 检索开启、Kafka 异步落单开启、订单分库分表开启' -ForegroundColor Yellow
}
Write-Host ("限流：/api/order/** 放大到 {0}/分钟，/api/program/** 放大到 {1}/分钟（压测口径，非生产配置）" -f $RateLimitOrder, $RateLimitProgram) -ForegroundColor Yellow
Write-Host ("日志目录：{0}" -f $LogDir) -ForegroundColor DarkGray
Write-Host ("进程号：{0}" -f (($started | ForEach-Object { $_.Id }) -join ', ')) -ForegroundColor DarkGray
if (-not $ok) { exit 1 }
