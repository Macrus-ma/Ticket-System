# 版本矩阵防漂移检查
#
# 背景：项目曾用 Boot 4.1.3 搭配 Cloud 2026.0.0，并靠关闭
# spring.cloud.compatibility-verifier 启动。2026-12 已升级到 Boot 4.2.0 并删除全部开关，
# 这个脚本防止后续改动再次造成“版本矩阵漂移却没人发现”。
#
# 检查项：
#   1. 根 POM 的 spring-boot.version 必须等于 Cloud BOM 声明的 spring-boot.version；
#   2. 各服务 yml 不得再出现 compatibility-verifier 开关（对齐后不应需要）；
#   3. 可选 -RunTests 执行 mvn test（CI 用）。
#
# 用法：
#   powershell -File tools/ci/verify-matrix.ps1
#   powershell -File tools/ci/verify-matrix.ps1 -RunTests
#   powershell -File tools/ci/verify-matrix.ps1 -MavenRepo E:\maven-user-home\repository

param(
    [string]$MavenRepo = '',
    [switch]$RunTests
)

$ErrorActionPreference = 'Stop'

function Fail([string]$message) {
    Write-Host "[FAIL] $message" -ForegroundColor Red
    exit 1
}

$root = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$pomPath = Join-Path $root 'pom.xml'
if (-not (Test-Path $pomPath)) { Fail "找不到根 POM：$pomPath" }

# 显式 UTF8：Windows PowerShell 5.1 默认按 ANSI 读无 BOM 的 UTF-8 文件，会把中文注释读坏导致 XML 解析失败
[xml]$pom = Get-Content $pomPath -Raw -Encoding UTF8
$bootVersion = [string]$pom.project.properties.'spring-boot.version'
$cloudVersion = [string]$pom.project.properties.'spring-cloud.version'
$aiVersion = [string]$pom.project.properties.'spring-ai.version'
if (-not $bootVersion) { Fail '根 POM 未声明 spring-boot.version' }

# 解析本地仓库：优先参数，其次 MAVEN_OPTS 里的 -Dmaven.repo.local，最后默认 ~/.m2/repository
if (-not $MavenRepo) {
    if ($env:MAVEN_OPTS -match '-Dmaven\.repo\.local=([^ ]+)') {
        $MavenRepo = $Matches[1]
    } elseif ($env:MAVEN_REPO) {
        $MavenRepo = $env:MAVEN_REPO
    } else {
        $MavenRepo = Join-Path $env:USERPROFILE '.m2\repository'
    }
}

$bomPath = Join-Path $MavenRepo "org\springframework\cloud\spring-cloud-dependencies\$cloudVersion\spring-cloud-dependencies-$cloudVersion.pom"
if (-not (Test-Path $bomPath)) {
    Fail "找不到 Cloud BOM：$bomPath（先执行一次 mvn compile 下载依赖，或用 -MavenRepo 指定仓库）"
}

[xml]$bom = Get-Content $bomPath -Raw -Encoding UTF8
$expectedBoot = [string]$bom.project.properties.'spring-boot.version'
if (-not $expectedBoot) {
    Fail "Cloud BOM 未声明 spring-boot.version，无法校验：$bomPath"
}

Write-Host '=== 版本矩阵 ==='
Write-Host ("Spring Boot 根 POM : {0}" -f $bootVersion)
Write-Host ("Cloud BOM 期望 Boot: {0}" -f $expectedBoot)
Write-Host ("Spring Cloud       : {0}" -f $cloudVersion)
Write-Host ("Spring AI          : {0}" -f $aiVersion)

if ($bootVersion -ne $expectedBoot) {
    Fail "Boot 版本漂移：根 POM=$bootVersion，Cloud BOM 期望=$expectedBoot。请改根 POM 或换 Cloud 版本。"
}

# 对齐后不应再出现兼容性校验开关：出现即说明有人在绕过校验
$ymlFiles = Get-ChildItem (Join-Path $root 'ticket-services') -Recurse -File -Include application.yml |
    Where-Object { $_.FullName -notmatch '[\\/]target[\\/]' }
$switches = $ymlFiles | Select-String -Pattern 'compatibility-verifier'
if ($switches) {
    $switches | ForEach-Object { Write-Host ("  {0}:{1}" -f $_.Path.Replace($root, ''), $_.LineNumber) -ForegroundColor Yellow }
    Fail "检测到 $($switches.Count) 处 compatibility-verifier 开关；版本已对齐，不应再关闭校验。"
}
Write-Host ("[OK] 版本对齐，且 {0} 个服务 yml 中无兼容性校验开关" -f $ymlFiles.Count) -ForegroundColor Green

if ($RunTests) {
    Write-Host '=== mvn test ==='
    Push-Location $root
    try {
        & mvn -o test
        if ($LASTEXITCODE -ne 0) { Fail "mvn test 失败，退出码 $LASTEXITCODE" }
    } finally {
        Pop-Location
    }
    Write-Host '[OK] mvn test 通过' -ForegroundColor Green
}

Write-Host 'VERSION_MATRIX_OK'
