# Ticket-System 本地一键启动（不使用 Docker，需本机已有 MySQL 与 Redis）
# 用法：.\docker\start-local.ps1
# 注意：该脚本会为每个服务打开一个隐藏窗口，日志写到项目根目录 logs\ 下
param(
    [string]$MySqlHost = '127.0.0.1',
    [string]$MySqlPort = '3306',
    [string]$MySqlUser = 'ticket',
    [string]$MySqlPassword = '269962ma',
    [string]$RedisHost = '127.0.0.1',
    [string]$RedisPort = '6379',
    [string]$RedisPassword = '',
    [string]$JwtSecret = 'ZEiwUSEL5DJFJoCYH32voxMbXjNqFP9mEe6gaBf4aqGWBPCG',
    [string]$InternalToken = 'RUyaxPecM3cb72hCQZ5ufK5rVPkHtSo3RL4XQ3ye',
    [string]$DataKey = 'DW8PM5UQo5itbz33sFBvQkyFL4udj6FzAVcMIz2dkx4=',
    [string]$AiBaseUrl = 'https://api.deepseek.com',
    [string]$AiApiKey = '',
    [string]$AiModel = 'deepseek-flash'
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root
$logDir = Join-Path $root 'logs'
New-Item -ItemType Directory -Force -Path $logDir | Out-Null

# 使用本机 Maven 默认仓库；如需指定仓库，请在运行前自行设置 MAVEN_OPTS
if (-not $env:JAVA_HOME) { $env:JAVA_HOME = 'E:\JDK' }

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
$env:INTERNAL_TOKEN = $InternalToken
$env:DATA_KEY = $DataKey
$env:AI_BASE_URL = $AiBaseUrl
$env:AI_API_KEY = $AiApiKey
$env:AI_MODEL = $AiModel

function Start-Service-Module([string]$module, [string]$logName) {
    $out = Join-Path $logDir "$logName.log"
    $err = Join-Path $logDir "$logName.err.log"
    Write-Host "启动 $module ..." -ForegroundColor Cyan
    Start-Process -FilePath 'E:\Maven\apache-maven-3.9.15\bin\mvn.cmd' `
        -ArgumentList '-B', '-q', '-pl', "ticket-services/$module", 'spring-boot:run' `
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
