# 把 docker\.env 的配置注入当前 PowerShell 窗口，供「手动逐个启动服务」使用。
#
# 用法（前面那个点不能省，点源才会作用在当前窗口）：
#   . .\tools\local-env.ps1
#   . .\tools\local-env.ps1 -Quiet     # 只打印校验结果，不打印变量清单
#
# 什么时候需要它：
#   - 用 .\docker\start-local.ps1 启动：不需要，脚本自己会读 docker\.env；
#   - 手动跑 mvn -pl ticket-services/xxx spring-boot:run：需要，先把配置放进当前进程。
#
# 两个必须知道的点：
#   1) 环境变量只对**当前窗口**和它启动的子进程有效。换窗口、重开终端、或者在 IDEA 里点
#      绿色三角 Run（IDEA 是另一个进程，读不到这里设的变量）都要重新加载一次。
#   2) PowerShell 里赋值不加引号会把右边当命令执行，密码/密钥一定要用单引号包起来，
#      否则会报「无法将"xxx"项识别为 cmdlet」，或者更糟：数字开头的值被截断后静默写错。
#
# 本脚本只读取 docker\.env，不写文件、不打印明文密钥。

[CmdletBinding()]
param(
    # 只输出校验结果，不列出注入的变量
    [switch]$Quiet
)

$ErrorActionPreference = 'Stop'

$repoRoot = Split-Path -Parent $PSScriptRoot
$dotEnvPath = Join-Path $repoRoot 'docker\.env'
$requiredKeys = @('MYSQL_PASSWORD', 'JWT_SECRET', 'DATA_KEY', 'TICKET_ID_HMAC_KEY', 'TICKET_QR_SIGNING_KEY', 'RABBITMQ_PASSWORD')

function ConvertTo-DisplayText([string]$Name, [string]$Value) {
    if ([string]::IsNullOrEmpty($Value)) { return '(空)' }
    # 只对密钥类打码；端口/账号/模型名要看清楚才好排查
    if ($Name -notmatch '(?i)(PASSWORD|SECRET|TOKEN|DATA_KEY|API_KEY|HMAC|SIGNING_KEY|ARCHIVE_KEY)') { return $Value }
    if ($Value.Length -le 6) { return ('*' * $Value.Length) }
    return $Value.Substring(0, 2) + ('*' * 3) + $Value.Substring($Value.Length - 2)
}

if (-not (Test-Path -LiteralPath $dotEnvPath)) {
    Write-Host ("找不到 {0}" -f $dotEnvPath) -ForegroundColor Red
    Write-Host '先执行：copy docker\.env.example docker\.env，然后填真实值。' -ForegroundColor Yellow
    return
}

# ---------- 解析 KEY=VALUE（跳过空行与 # 注释，值两端成对的引号会被去掉） ----------
$loaded = [ordered]@{}
foreach ($line in Get-Content -LiteralPath $dotEnvPath -Encoding UTF8) {
    $text = $line.Trim()
    if (-not $text -or $text.StartsWith('#')) { continue }
    $sep = $text.IndexOf('=')
    if ($sep -lt 1) { continue }
    $name = $text.Substring(0, $sep).Trim()
    $value = $text.Substring($sep + 1).Trim()
    if ($value.Length -ge 2) {
        $first = $value.Substring(0, 1)
        $last = $value.Substring($value.Length - 1, 1)
        if (($first -eq '"' -and $last -eq '"') -or ($first -eq "'" -and $last -eq "'")) {
            $value = $value.Substring(1, $value.Length - 2)
        }
    }
    Set-Item -Path ('Env:' + $name) -Value $value
    $loaded[$name] = $value
}

# ---------- 和代码里的强校验对齐：缺项/长度不对时提前报，而不是等 9 个服务轮流启动失败 ----------
$problems = New-Object System.Collections.Generic.List[string]

foreach ($key in $requiredKeys) {
    if (-not $loaded.Contains($key) -or [string]::IsNullOrWhiteSpace([string]$loaded[$key])) {
        $problems.Add(('缺少必填项 {0}（docker\.env 里没有或为空）' -f $key))
    }
}

$jwt = $env:JWT_SECRET
if ($jwt -and $jwt.Length -lt 32) {
    $problems.Add(('JWT_SECRET 只有 {0} 个字符，代码要求 ≥32' -f $jwt.Length))
}
foreach ($key in @('TICKET_ID_HMAC_KEY', 'TICKET_QR_SIGNING_KEY')) {
    $value = [string](Get-Item -Path ('Env:' + $key)).Value
    if ($value -and $value.Length -lt 32) {
        $problems.Add(('{0} 只有 {1} 个字符，代码要求 ≥32' -f $key, $value.Length))
    }
}

$dataKeyBytes = 0
if ($env:DATA_KEY) {
    try {
        $dataKeyBytes = [Convert]::FromBase64String($env:DATA_KEY).Length
        if ($dataKeyBytes -ne 32) {
            $problems.Add(('DATA_KEY 解码后是 {0} 字节，必须正好 32 字节' -f $dataKeyBytes))
        }
    } catch {
        $problems.Add('DATA_KEY 不是合法的 Base64 字符串')
    }
}

if (-not $Quiet) {
    Write-Host ("已从 docker\.env 注入 {0} 个环境变量（仅对当前窗口及其子进程有效）" -f $loaded.Count) -ForegroundColor Cyan
    foreach ($key in $loaded.Keys) {
        $note = ''
        if ($key -eq 'DATA_KEY' -and $dataKeyBytes -eq 32) { $note = '32 字节' }
        Write-Host ('  {0,-24} = {1,-12} {2}' -f $key, (ConvertTo-DisplayText $key ([string]$loaded[$key])), $note)
    }
}

if ($problems.Count -gt 0) {
    Write-Host '配置有问题，服务启动会失败：' -ForegroundColor Red
    foreach ($problem in $problems) { Write-Host ('  - ' + $problem) -ForegroundColor Red }
    Write-Host '改 docker\.env 后重新执行：. .\tools\local-env.ps1' -ForegroundColor Yellow
    return
}

Write-Host ('校验通过：JWT_SECRET {0} 字符、DATA_KEY 32 字节、HMAC/QR 密钥 ≥32 字符，可以 mvn spring-boot:run 了。' -f $jwt.Length) -ForegroundColor Green
