# Ticket-System 一键构建并启动（Windows PowerShell / PowerShell 7）
# 用法：在项目根目录执行  .\docker\build-and-run.ps1
# 前置：JDK 21、Maven、Docker Desktop 已启动
#
# 重要：本文件必须保存为「UTF-8 with BOM」。
# Windows PowerShell 5.1 不会把无 BOM 的 UTF-8 当 UTF-8，而是按系统 ANSI 代码页(GBK)解码：
# 中文变成乱码，全角标点（如 ）：）的尾字节还会吞掉后面紧跟的引号，
# 导致字符串不闭合、后面的命令（docker compose build / up -d）被当成字符串内容而不执行。

param([switch]$RedisSentinel)

$ErrorActionPreference = 'Stop'
$composeArgs = @('compose', '-f', 'docker/docker-compose.yml')
if ($RedisSentinel) {
    $composeArgs += @('-f', 'docker/docker-compose.sentinel.yml')
    Write-Host '使用 Redis 哨兵模式（独立数据卷，不迁移单机数据）' -ForegroundColor Yellow
}

# 让 docker / mvn 等原生命令输出的 UTF-8 中文能正确显示（PS 5.1 默认按 GBK 解码）
try {
    $utf8 = New-Object System.Text.UTF8Encoding $false
    [Console]::OutputEncoding = $utf8
    $OutputEncoding = $utf8
} catch { }

$root = Split-Path -Parent $PSScriptRoot
Set-Location $root

# 使用本机 Maven 默认仓库；如需指定仓库，请在运行前自行设置 MAVEN_OPTS
& (Join-Path $root 'tools/use-java21.ps1')

if (-not $env:SERVICE_IDENTITY_DIR) {
    $identityTool = Join-Path $root 'ticket-framework/ticket-common-core/src/main/java/com/ticket/common/core/util/ServiceIdentityKeys.java'
    & (Join-Path $env:JAVA_HOME 'bin/java.exe') $identityTool (Join-Path $root '.service-identities')
    if ($LASTEXITCODE -ne 0) { throw '服务身份密钥生成失败' }
}

Write-Host '==> 1/3 全量打包（跳过测试）' -ForegroundColor Cyan
mvn -B -DskipTests package

if ($LASTEXITCODE -ne 0) {
    Write-Error 'Maven 打包失败，请先修复编译错误'
    exit 1
}

Write-Host '==> 2/3 构建镜像并启动容器' -ForegroundColor Cyan
docker @composeArgs build

if ($LASTEXITCODE -ne 0) {
    Write-Error '镜像构建失败，请查看上面的构建日志'
    exit 1
}

docker @composeArgs up -d

if ($LASTEXITCODE -ne 0) {
    Write-Error '容器启动失败。宿主机端口冲突是最常见原因：docker-compose.yml 里 mysql/redis 的宿主机端口由 TICKET_MYSQL_HOST_PORT / TICKET_REDIS_HOST_PORT 控制'
    exit 1
}

Write-Host '==> 3/3 等待 Nacos 就绪并发布默认配置' -ForegroundColor Cyan
$nacosReady = $false
for ($i = 0; $i -lt 90; $i++) {
    try {
        $health = Invoke-RestMethod 'http://localhost:8848/nacos/v1/console/health/readiness' -TimeoutSec 2
        if ("$health" -match 'OK') { $nacosReady = $true; break }
    } catch { }
    Start-Sleep -Seconds 2
}
if ($nacosReady) {
    & powershell -NoProfile -ExecutionPolicy Bypass -File (Join-Path $root 'tools\nacos\seed-config.ps1')
} else {
    Write-Host 'WARN: Nacos 未在 180 秒内就绪，跳过默认配置发布；服务会用本地配置启动（optional 降级）。' -ForegroundColor Yellow
}

Write-Host ''
Write-Host '等待健康检查（约 60~120 秒）...' -ForegroundColor Yellow
Start-Sleep -Seconds 30
docker @composeArgs ps

Write-Host ''
Write-Host '访问地址：' -ForegroundColor Green
Write-Host '  网关           http://localhost:8080'
Write-Host '  Eureka 控制台  http://localhost:8761'
Write-Host '  Swagger 示例   http://localhost:8080/swagger-ui.html（经网关访问各服务的 /v3/api-docs）'
Write-Host ''
Write-Host "查看日志：docker $($composeArgs -join ' ') logs -f gateway" -ForegroundColor DarkGray

# 显式成功退出，避免 PowerShell 把最后一条原生命令的退出码当作脚本退出码
exit 0
