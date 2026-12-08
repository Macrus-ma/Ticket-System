# Ticket-System 一键构建并启动（Windows PowerShell）
# 用法：在项目根目录执行  .\docker\build-and-run.ps1
# 前置：JDK 21（或 JDK 25 兼容编译）、Maven、Docker Desktop 已启动

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root

# 使用本机 Maven 默认仓库；如需指定仓库，请在运行前自行设置 MAVEN_OPTS
if (-not $env:JAVA_HOME) { $env:JAVA_HOME = 'E:\JDK' }

Write-Host '==> 1/2 全量打包（跳过测试）' -ForegroundColor Cyan
mvn -B -DskipTests package

if ($LASTEXITCODE -ne 0) {
    Write-Error 'Maven 打包失败，请先修复编译错误'
    exit 1
}

Write-Host '==> 2/2 构建镜像并启动容器' -ForegroundColor Cyan
docker compose -f docker/docker-compose.yml build
docker compose -f docker/docker-compose.yml up -d

Write-Host ''
Write-Host '等待健康检查（约 60~120 秒）...' -ForegroundColor Yellow
Start-Sleep -Seconds 30
docker compose -f docker/docker-compose.yml ps

Write-Host ''
Write-Host '访问地址：' -ForegroundColor Green
Write-Host '  网关           http://localhost:8080'
Write-Host '  Eureka 控制台  http://localhost:8761'
Write-Host '  Swagger 示例   http://localhost:8080/swagger-ui.html（经网关访问各服务的 /v3/api-docs）'
Write-Host ''
Write-Host '查看日志：docker compose -f docker/docker-compose.yml logs -f gateway' -ForegroundColor DarkGray
