# 仓库密钥泄露检查
#
# 背景：2026-12 曾把 MySQL 口令、JWT_SECRET、INTERNAL_TOKEN、DATA_KEY 明文写进
# docker\start-local.ps1 与 docs\deployment.md，并随提交进入 git 历史（已轮换，未改写历史）。
# 这个脚本只扫「已被 git 跟踪」的文件，防止同类问题再次发生。
#
# 检查三类：
#   1. 已知泄露过的具体值（按 SHA-256 指纹比对，脚本本身不保存明文）
#   2. 常见密钥形态：sk- 开头的 API Key、PEM 私钥块
#   3. 配置型赋值：password/secret/token 等键后面跟了不像占位符、也不像变量引用的字面量
#
# 用法：
#   powershell -File tools/ci/check-secrets.ps1
#   powershell -File tools/ci/check-secrets.ps1 -IncludeUntracked
#
# 退出码：0 未发现问题；1 发现可疑内容。
#
# 注意：本文件必须保存为 UTF-8 with BOM，否则 Windows PowerShell 5.1 会按 GBK 解析导致语法错误。

param(
    [switch]$IncludeUntracked
)

$ErrorActionPreference = 'Stop'

$root = & git -C $PSScriptRoot rev-parse --show-toplevel 2>$null
if ($LASTEXITCODE -ne 0) {
    Write-Host '[FAIL] 当前目录不是 git 仓库，或 git 不可用' -ForegroundColor Red
    exit 1
}
Push-Location $root
try {
    $tracked = & git ls-files 2>$null
    if ($LASTEXITCODE -ne 0) {
        Write-Host '[FAIL] 当前目录不是 git 仓库，或 git 不可用' -ForegroundColor Red
        exit 1
    }
    $binaryExt = '\.(png|jpg|jpeg|gif|ico|jar|class|zip|gz|woff2?|ttf|eot|pdf|xlsx?|docx?|pptx?)$'
    $files = @($tracked | Where-Object { $_ -and $_ -notmatch $binaryExt })
    if ($IncludeUntracked) {
        $files += @(& git ls-files --others --exclude-standard 2>$null | Where-Object { $_ -notmatch $binaryExt })
    }
} finally {
    Pop-Location
}

# 已经泄露并轮换过的旧值：只保存 SHA-256 指纹，避免检查脚本本身再次泄露明文。
$knownLeakHashes = @{
    '639c5ac58c4eb924540a6956a1c3b9bff0e0f3a43b069c29212792d4dca77a5c' = 'MySQL 本地口令'
    'be8d2387983e62c120d9308b00e21a5e52003f5cde7348110c505c0bf0b6f717' = '旧 JWT_SECRET'
    'cb82a6b5362bda3a6e7fd7a420aebd215701797db6e35246c327df5b005a9aad' = '旧 INTERNAL_TOKEN'
    '0469c976b35ec533aefde3c54cdea41b575ab29ac09540d69856478c95541e8a' = '旧 DATA_KEY'
}

$findings = New-Object System.Collections.Generic.List[string]
$sha256 = [System.Security.Cryptography.SHA256]::Create()

function Get-Sha256Hex([string]$text) {
    $bytes = [System.Text.Encoding]::UTF8.GetBytes($text)
    $hash = $sha256.ComputeHash($bytes)
    return [System.BitConverter]::ToString($hash).Replace('-', '').ToLowerInvariant()
}

function Add-Finding([string]$file, [int]$line, [string]$reason, [string]$snippet) {
    $text = "{0}:{1}  {2}  ->  {3}" -f $file, $line, $reason, $snippet
    $findings.Add($text) | Out-Null
}

# 键名形态：password= / "apiKey": / jwt_secret:
$secretKeyPattern = '(?i)^\s*[-\s]*["'']?(password|passwd|pwd|secret|token|api[_-]?key|apikey|access[_-]?key|private[_-]?key|data[_-]?key|jwt[_-]?secret)["'']?\s*[:=]'
# 占位符与变量引用不算泄露
$placeholderPattern = '(?i)change-?me|please-|your[-_]|example|placeholder|<[^>]*>|\$\{|\$env:|%[A-Z_]+%|xxx|\*\*\*'
# 纯标识符 / 成员引用（storedToken、form.password、$Token）不是字面密钥
$identifierPattern = '^\s*["'']?[A-Za-z_$][\w.$]*["'']?\s*$'
# 候选密钥 token：长度 >= 8 的连续字母数字/Base64 字符
$tokenPattern = '[A-Za-z0-9+/=_.\-]{8,}'

foreach ($rel in $files) {
    $full = Join-Path $root $rel
    if (-not (Test-Path -LiteralPath $full)) { continue }
    try {
        $lines = Get-Content -LiteralPath $full -Encoding UTF8 -ErrorAction Stop
    } catch {
        continue
    }
    # 本脚本自身只含哈希指纹，不含明文；仍然跳过，避免把已知指纹当成“配置型密钥”误报
    if ([System.IO.Path]::GetFullPath($full) -eq $PSCommandPath) { continue }
    $isExampleFile = ($rel -match '(?i)\.(example|sample|template)$') -or ($rel -match '(?i)\.env\.example$')
    $lineNo = 0
    foreach ($line in $lines) {
        $lineNo++
        if (-not $line) { continue }

        # 1. 已知泄露值：对行内每个候选 token 做 SHA-256 比对
        foreach ($match in [regex]::Matches($line, $tokenPattern)) {
            $hash = Get-Sha256Hex $match.Value
            if ($knownLeakHashes.ContainsKey($hash)) {
                Add-Finding $rel $lineNo ("命中已知泄露值：" + $knownLeakHashes[$hash]) $line.Trim()
            }
        }

        # 2. 常见密钥形态
        if ($line -match 'sk-[A-Za-z0-9]{20,}') {
            Add-Finding $rel $lineNo '疑似 API Key（sk- 前缀）' $line.Trim()
        }
        if ($line -match 'BEGIN (RSA |EC |OPENSSH )?PRIVATE KEY') {
            Add-Finding $rel $lineNo '疑似私钥块' $line.Trim()
        }

        # 3. 配置型字面密钥
        if ($isExampleFile) { continue }
        if ($line -match $secretKeyPattern) {
            $valuePart = ($line -split '[:=]', 2)[1]
            if (-not $valuePart) { continue }
            $literal = $valuePart.Trim().TrimEnd(',', ';', ')').Trim()
            $looksLikeCode = ($literal -match $identifierPattern) -or ($literal -match '[\$\(\)\[\]{}]')
            if ((-not $looksLikeCode) -and (-not ($literal -match $placeholderPattern)) -and $literal.Length -ge 8) {
                Add-Finding $rel $lineNo '配置项疑似写了字面密钥' $line.Trim()
            }
        }
    }
}

Write-Host ("扫描 {0} 个文件" -f $files.Count) -ForegroundColor Cyan
if ($findings.Count -eq 0) {
    Write-Host '[OK] 未发现明文密钥' -ForegroundColor Green
    Write-Host 'SECRETS_OK'
    exit 0
}

Write-Host ("[FAIL] 发现 {0} 处可疑内容：" -f $findings.Count) -ForegroundColor Red
foreach ($f in $findings) { Write-Host ("  " + $f) -ForegroundColor Yellow }
Write-Host ''
Write-Host '处理建议：真实值放 docker\.env（已被 .gitignore 忽略），代码里只保留环境变量读取与占位符。' -ForegroundColor Yellow
exit 1
