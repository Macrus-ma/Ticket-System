# Ticket-System 本地一键启动（不使用 Docker，需本机已有 MySQL 与 Redis）
# 用法：.\docker\start-local.ps1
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
    [string]$JwtSecret,
    [string]$DataKey,
    [string]$AiBaseUrl,
    [string]$AiApiKey,
    [string]$AiModel,
    [string]$NacosServerAddr,
    # 首次启动时把 docker\nacos\config 下的默认配置发布到 Nacos（会覆盖 Nacos 里同名 dataId）
    [switch]$SeedConfig
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root
$logDir = Join-Path $root 'logs'
New-Item -ItemType Directory -Force -Path $logDir | Out-Null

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
$JwtSecret = Resolve-Config $JwtSecret 'JWT_SECRET' ''
$DataKey = Resolve-Config $DataKey 'DATA_KEY' ''
$AiBaseUrl = Resolve-Config $AiBaseUrl 'AI_BASE_URL' 'https://api.deepseek.com'
$AiApiKey = Resolve-Config $AiApiKey 'AI_API_KEY' ''
$AiModel = Resolve-Config $AiModel 'AI_MODEL' 'deepseek-chat'
# 配置中心是可选依赖：Nacos 不可用时服务会用本地 application.yml 启动（import 写了 optional:）
$NacosServerAddr = Resolve-Config $NacosServerAddr 'NACOS_SERVER_ADDR' '127.0.0.1:8848'

$missing = @()
if (-not $MySqlPassword) { $missing += 'MYSQL_PASSWORD' }
if (-not $JwtSecret) { $missing += 'JWT_SECRET' }
if (-not $DataKey) { $missing += 'DATA_KEY' }
if ($missing.Count -gt 0) {
    Write-Host ("缺少必填配置：{0}" -f ($missing -join ', ')) -ForegroundColor Red
    Write-Host '处理方法：复制 docker\.env.example 为 docker\.env 并填写真实值（该文件已被 .gitignore 忽略）。' -ForegroundColor Yellow
    Write-Host '临时方案：$env:JWT_SECRET=''...''; .\docker\start-local.ps1' -ForegroundColor Yellow
    exit 1
}
# 强度提醒只警告不阻断：泄露过的密钥必须轮换，长度只是最低要求
if ($JwtSecret.Length -lt 32) { Write-Host 'WARN: JWT_SECRET 建议至少 32 字符' -ForegroundColor Yellow }
if ($DataKey.Length -lt 40) { Write-Host 'WARN: DATA_KEY 应为 32 字节的 Base64（约 44 字符）' -ForegroundColor Yellow }

# 使用本机 Maven 默认仓库；如需指定仓库，请在运行前自行设置 MAVEN_OPTS
if (-not $env:JAVA_HOME) { $env:JAVA_HOME = 'E:\JDK' }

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
$env:EUREKA_URL = 'http://localhost:8761/eureka/'
$env:JWT_SECRET = $JwtSecret
$env:DATA_KEY = $DataKey
$env:AI_BASE_URL = $AiBaseUrl
$env:AI_API_KEY = $AiApiKey
$env:AI_MODEL = $AiModel
$env:NACOS_SERVER_ADDR = $NacosServerAddr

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

function Start-Service-Module([string]$module, [string]$logName) {
    $identityFile = Join-Path $identityDir "private/$module.key"
    $env:TICKET_SERVICE_IDENTITY_PRIVATE_KEY = if (Test-Path -LiteralPath $identityFile) { $identityFile } else { '' }
    $out = Join-Path $logDir "$logName.log"
    $err = Join-Path $logDir "$logName.err.log"
    Write-Host "启动 $module ..." -ForegroundColor Cyan
    $runArgs = @('-B', '-q', '-pl', "ticket-services/$module", 'spring-boot:run')
    if ($module -eq 'ticket-pay-service') { $runArgs += '-Dspring-boot.run.profiles=local' }
    Start-Process -FilePath 'E:\Maven\apache-maven-3.9.15\bin\mvn.cmd' `
        -ArgumentList $runArgs `
        -RedirectStandardOutput $out -RedirectStandardError $err -WindowStyle Hidden
}

Start-Service-Module 'ticket-eureka-server' 'eureka'
Write-Host '等待 Eureka 就绪（15 秒）...' -ForegroundColor Yellow
Start-Sleep -Seconds 15

$modules = @(
    @{ m = 'ticket-gateway'; n = 'gateway' },
    @{ m = 'ticket-user-service'; n = 'user-service' },
    @{ m = 'ticket-base-data-service'; n = 'base-data-service' },
    @{ m = 'ticket-program-service'; n = 'program-service' },
    @{ m = 'ticket-order-service'; n = 'order-service' },
    @{ m = 'ticket-pay-service'; n = 'pay-service' },
    @{ m = 'ticket-agent-service'; n = 'agent-service' },
    @{ m = 'ticket-mcp-server'; n = 'mcp-server' }
)
foreach ($item in $modules) {
    Start-Service-Module $item.m $item.n
    Start-Sleep -Seconds 3
}

Write-Host ''
Write-Host '全部服务已启动，等待 40 秒后检查健康状态...' -ForegroundColor Yellow
Start-Sleep -Seconds 40
$ports = @(8761, 8080, 8091, 8082, 8083, 8084, 8085, 8086, 8087)
foreach ($port in $ports) {
    try {
        $resp = Invoke-RestMethod "http://localhost:$port/actuator/health" -TimeoutSec 3
        Write-Host ("  {0} => {1}" -f $port, $resp.status) -ForegroundColor Green
    } catch {
        Write-Host ("  {0} => 未就绪" -f $port) -ForegroundColor Red
    }
}
Write-Host ''
Write-Host '日志目录：' $logDir -ForegroundColor DarkGray
Write-Host '停止服务：Get-Process java | Stop-Process -Force' -ForegroundColor DarkGray
