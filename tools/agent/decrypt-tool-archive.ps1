<#
.SYNOPSIS
    管理员解密工具结果归档：按 handle 查询 ticket_agent.d_agent_tool_archive，输出未脱敏原文。

.DESCRIPTION
    自动从 ~/.m2/repository/com/mysql/mysql-connector-j/*/*.jar 查找最新 MySQL JDBC 驱动，
    用 JDK 21 单文件源程序 tools\agent\ToolArchiveAdmin.java 连接 ticket_agent 库并解密
    encrypted_raw_payload（AES-256-GCM），把原文写到标准输出。

    所需环境变量（均必填）：
      AGENT_TOOL_ARCHIVE_KEY   Base64 编码的 32 字节密钥，必须与 agent-service 归档时一致
      MYSQL_HOST / MYSQL_PORT / MYSQL_USER / MYSQL_PASSWORD  ticket_agent 库连接信息

    脚本只检查变量是否存在，不回显密码和密钥；格式校验与退出码由 Java 程序负责。

.PARAMETER Arguments
    归档记录的 handle（必填）。也可传 --help / -h 查看完整用法和退出码。

.EXAMPLE
    . .\tools\local-env.ps1
    $env:MYSQL_HOST = '127.0.0.1'
    $env:MYSQL_PORT = '13306'
    .\tools\agent\decrypt-tool-archive.ps1 6f1c0f8e4b2a4d5e9c7b1a2b3c4d5e6f

.EXAMPLE
    .\tools\agent\decrypt-tool-archive.ps1 --help
#>
# 本文件保存为 UTF-8 with BOM，Windows PowerShell 5.1 才能正确识别中文。
[CmdletBinding()]
param(
    [Parameter(Position = 0, ValueFromRemainingArguments = $true)]
    [string[]]$Arguments = @()
)

$ErrorActionPreference = 'Stop'

# Java 固定输出 UTF-8；切到 UTF-8 代码页，避免中文提示和明文在 PS 5.1 下乱码。
try {
    $utf8 = New-Object System.Text.UTF8Encoding $false
    [Console]::OutputEncoding = $utf8
    $OutputEncoding = $utf8
} catch { }

$sourceFile = Join-Path $PSScriptRoot 'ToolArchiveAdmin.java'
if (-not (Test-Path -LiteralPath $sourceFile -PathType Leaf)) {
    Write-Host ("找不到源程序：{0}" -f $sourceFile) -ForegroundColor Red
    exit 3
}

$javaCommand = Get-Command java -ErrorAction SilentlyContinue
if (-not $javaCommand) {
    Write-Host '未找到 java 命令。' -ForegroundColor Red
    Write-Host '提示：请安装 JDK 21 并在当前窗口执行  . .\tools\use-java21.ps1  后重试（或先设置 JAVA_HOME）。' -ForegroundColor Yellow
    exit 3
}
$javaExe = $javaCommand.Source

# 用法错误和 --help 直接交给 Java 处理，不要求环境变量和驱动。
$isPassThrough = ($Arguments.Count -ne 1) -or ([string]::IsNullOrWhiteSpace($Arguments[0])) -or
        $Arguments[0].StartsWith('-')
if ($isPassThrough) {
    & $javaExe $sourceFile @Arguments
    exit $LASTEXITCODE
}

$requiredVariables = @('AGENT_TOOL_ARCHIVE_KEY', 'MYSQL_HOST', 'MYSQL_PORT', 'MYSQL_USER', 'MYSQL_PASSWORD')
$missingVariables = @()
foreach ($name in $requiredVariables) {
    $value = [Environment]::GetEnvironmentVariable($name, 'Process')
    if ([string]::IsNullOrWhiteSpace($value)) {
        $missingVariables += $name
    }
}
if ($missingVariables.Count -gt 0) {
    Write-Host ('缺少环境变量：{0}' -f ($missingVariables -join '、')) -ForegroundColor Red
    Write-Host '提示：在仓库根目录先执行  . .\tools\local-env.ps1  注入 docker\.env 中的变量（AGENT_TOOL_ARCHIVE_KEY 需先在 docker\.env 填写），' -ForegroundColor Yellow
    Write-Host '      再按实际连接设置 $env:MYSQL_HOST / $env:MYSQL_PORT；Docker Compose 默认从宿主机连 127.0.0.1:13306。' -ForegroundColor Yellow
    Write-Host '      也可手动设置全部变量后重试；密钥和密码只放环境变量，不要写进命令或脚本。' -ForegroundColor Yellow
    exit 3
}

$driverRoot = Join-Path $HOME '.m2\repository\com\mysql\mysql-connector-j'
$driverJar = $null
if (Test-Path -LiteralPath $driverRoot -PathType Container) {
    $candidates = @(
        Get-ChildItem -LiteralPath $driverRoot -Directory | ForEach-Object {
            $versionDirectory = $_
            Get-ChildItem -LiteralPath $versionDirectory.FullName -File -Filter '*.jar' |
                Where-Object { $_.Name -notmatch '-(sources|javadoc)\.jar$' } |
                ForEach-Object {
                    [pscustomobject]@{
                        Version = $versionDirectory.Name
                        Path    = $_.FullName
                    }
                }
        }
    )
    if ($candidates.Count -gt 0) {
        $driverJar = ($candidates |
            Sort-Object -Property @{ Expression = {
                try { [version]$_.Version } catch { [version]'0.0.0' }
            } } -Descending |
            Select-Object -First 1).Path
    }
}
if (-not $driverJar) {
    Write-Host ("未找到 MySQL JDBC 驱动 jar（期望位于 {0}\<版本>\mysql-connector-j-<版本>.jar）。" -f $driverRoot) -ForegroundColor Red
    Write-Host '提示：在仓库根目录执行  mvn -B -ntp -pl ticket-services/ticket-agent-service -am compile  下载依赖后重试。' -ForegroundColor Yellow
    exit 3
}

& $javaExe '-cp' $driverJar $sourceFile @Arguments
exit $LASTEXITCODE
