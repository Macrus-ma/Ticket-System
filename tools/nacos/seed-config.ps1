# 把 docker/nacos/config 下的 yml 发布到 Nacos 配置中心（可反复执行，覆盖同名配置）
#
# 用法：
#   powershell -File tools/nacos/seed-config.ps1
#   powershell -File tools/nacos/seed-config.ps1 -ServerAddr 127.0.0.1:8848 -Group ticket-system
#   powershell -File tools/nacos/seed-config.ps1 -Username nacos -Password nacos
#   powershell -File tools/nacos/seed-config.ps1 -DryRun
#
# 说明：
#   - 每个文件按 dataId=<文件名>、group=<Group>、type=yaml 发布，内容为文件原文；
#   - Nacos 未开启鉴权时不要传 -Username/-Password；
#   - 只发布配置，不负责启动/停止 Nacos 服务。

param(
    [string]$ServerAddr = '127.0.0.1:8848',
    [string]$Group = 'ticket-system',
    [string]$ConfigDir = '',
    [string]$Username = '',
    [string]$Password = '',
    [switch]$DryRun
)

$ErrorActionPreference = 'Stop'

$root = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
if (-not $ConfigDir) { $ConfigDir = Join-Path $root 'docker\nacos\config' }
if (-not (Test-Path -LiteralPath $ConfigDir)) { throw "配置目录不存在：$ConfigDir" }

$base = $ServerAddr.TrimEnd('/')
if ($base -notmatch '^https?://') { $base = "http://$base" }

$token = ''
if ($Username -and -not $DryRun) {
    try {
        $login = Invoke-RestMethod -Method Post -Uri "$base/nacos/v1/auth/login" `
            -Body @{ username = $Username; password = $Password } -TimeoutSec 10
        $token = $login.accessToken
        if (-not $token) { throw '登录接口没有返回 accessToken' }
    } catch {
        throw "Nacos 登录失败（$base）：$($_.Exception.Message)"
    }
}

$publishUri = "$base/nacos/v1/cs/configs"
if ($token) { $publishUri = "${publishUri}?accessToken=$([uri]::EscapeDataString($token))" }

$files = @(Get-ChildItem -LiteralPath $ConfigDir -Filter '*.yml' | Sort-Object Name)
if ($files.Count -eq 0) { throw "配置目录里没有 *.yml：$ConfigDir" }

Write-Host "配置目录：$ConfigDir"
Write-Host "目标 Nacos：$base（group=$Group，共 $($files.Count) 个 dataId）"

$success = 0
$failed = @()
foreach ($file in $files) {
    $dataId = $file.Name
    # 显式 UTF8：Windows PowerShell 5.1 默认按 ANSI 读无 BOM 的 UTF-8，会把中文注释读坏
    $content = Get-Content -LiteralPath $file.FullName -Raw -Encoding UTF8
    if ($DryRun) {
        $byteCount = [Text.Encoding]::UTF8.GetByteCount($content)
        Write-Host ("[dry-run] {0}（{1} 字节）" -f $dataId, $byteCount) -ForegroundColor DarkGray
        continue
    }
    $body = 'dataId=' + [uri]::EscapeDataString($dataId) +
        '&group=' + [uri]::EscapeDataString($Group) +
        '&type=yaml&content=' + [uri]::EscapeDataString($content)
    try {
        $result = Invoke-RestMethod -Method Post -Uri $publishUri -Body $body `
            -ContentType 'application/x-www-form-urlencoded' -TimeoutSec 15
        if ("$result" -eq 'true') {
            $success++
            Write-Host ("[OK] {0}" -f $dataId) -ForegroundColor Green
        } else {
            $failed += $dataId
            Write-Host ("[FAIL] {0} => {1}" -f $dataId, $result) -ForegroundColor Red
        }
    } catch {
        $failed += $dataId
        Write-Host ("[FAIL] {0} => {1}" -f $dataId, $_.Exception.Message) -ForegroundColor Red
    }
}

if ($DryRun) {
    Write-Host 'dry-run 结束，未实际发布。' -ForegroundColor Yellow
    exit 0
}

Write-Host ("完成：成功 {0}，失败 {1}" -f $success, $failed.Count)
if ($failed.Count -gt 0) {
    Write-Host ("失败列表：{0}" -f ($failed -join ', ')) -ForegroundColor Red
    exit 1
}
Write-Host 'SEED_CONFIG_OK' -ForegroundColor Green
