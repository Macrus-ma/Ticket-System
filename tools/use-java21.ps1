$javaHome = $env:TICKET_JAVA_HOME
if (-not $javaHome) {
    $javaHome = [Environment]::GetEnvironmentVariable('TICKET_JAVA_HOME', 'User')
}
if (-not $javaHome) {
    $javaHome = $env:JAVA_HOME
}
if (-not $javaHome) {
    throw 'Set JAVA_HOME or TICKET_JAVA_HOME to a JDK 21 directory.'
}

$releaseFile = Join-Path $javaHome 'release'
$javac = Join-Path $javaHome 'bin/javac.exe'
if (!(Test-Path -LiteralPath $javac -PathType Leaf) -or
    !(Select-String -LiteralPath $releaseFile -Pattern '^JAVA_VERSION="21(?:[.+-]|")' -Quiet -ErrorAction SilentlyContinue)) {
    throw "JDK 21 is required. Check JAVA_HOME or TICKET_JAVA_HOME ($javaHome)."
}

$env:JAVA_HOME = (Resolve-Path -LiteralPath $javaHome).Path
$javaBin = Join-Path $env:JAVA_HOME 'bin'
if (($env:Path -split ';', 2)[0] -ne $javaBin) {
    $env:Path = "$javaBin;$env:Path"
}
