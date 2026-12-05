param(
    [ValidateSet('build','buildAndRunClient','runClient','runServer','runData','tasks')]
    [string]$Task = 'build',
    [switch]$Offline,
    [switch]$UseMirrorProxy
)
$ErrorActionPreference = 'Stop'
$jdk = 'G:\File\Tech\tools\jdk-21.0.13.1+2'
if (-not (Test-Path -LiteralPath (Join-Path $jdk 'bin\java.exe'))) { throw 'Project JDK 21 was not found.' }
$env:JAVA_HOME = $jdk
$env:Path = (Join-Path $jdk 'bin') + ';' + $env:Path
$localGradle = 'G:\File\Tech\tools\gradle-9.2.1\bin\gradle.bat'
$gradle = if (Test-Path -LiteralPath $localGradle) { $localGradle } else { Join-Path $PSScriptRoot 'gradlew.bat' }
$proxyProcess = $null
$oldOptions = $env:JAVA_TOOL_OPTIONS
Push-Location -LiteralPath $PSScriptRoot
try {
    if ($UseMirrorProxy) {
        if (Get-NetTCPConnection -LocalPort 18790 -State Listen -ErrorAction SilentlyContinue) { throw 'Local proxy port 18790 is already in use.' }
        $python = 'C:\Program Files\WindowsApps\OpenAI.CodexPrimaryRuntime.v26-1123-915-0_26.1123.915.0_x64__3k8sg7r9htsxt\dependencies\python\python.exe'
        $proxyScript = 'G:\File\Tech\tools\trusted_dns_proxy.py'
        if (-not (Test-Path -LiteralPath $python) -or -not (Test-Path -LiteralPath $proxyScript)) { throw 'Project proxy or Python runtime not found.' }
        $proxyProcess = Start-Process -FilePath $python -ArgumentList @($proxyScript,'--port','18790') -WindowStyle Hidden -PassThru
        $ready = $false
        for ($i=0; $i -lt 30; $i++) {
            $tcp = [System.Net.Sockets.TcpClient]::new()
            try { $tcp.Connect('127.0.0.1',18790); $ready=$true; break } catch { Start-Sleep -Milliseconds 200 } finally { $tcp.Dispose() }
        }
        if (-not $ready) { throw 'Project proxy failed to start.' }
        $env:JAVA_TOOL_OPTIONS = "$oldOptions -Dhttps.proxyHost=127.0.0.1 -Dhttps.proxyPort=18790".Trim()
    }
    $tasks = if ($Task -eq 'buildAndRunClient') { 'build', 'runClient' } else { $Task }
    $arguments = @('--console','plain')
    if ($Offline) { $arguments += '--offline' }
    foreach ($gradleTask in $tasks) {
        if ($Task -eq 'buildAndRunClient' -and $gradleTask -eq 'runClient') {
            $projectClient = "-Dfml.modFolders=tech_geology%%$PSScriptRoot\"
            $runningClient = Get-CimInstance Win32_Process -Filter "Name='java.exe' OR Name='javaw.exe'" |
                Where-Object { $_.CommandLine -like "*$projectClient*" -and $_.CommandLine -like '*clientRunProgramArgs.txt*' } |
                Select-Object -First 1
            if ($runningClient) { throw 'The project Minecraft client is still open. Exit it before launching again.' }
        }
        & $gradle $gradleTask @arguments
        $result = $LASTEXITCODE
        if ($result -ne 0) { break }
    }
} finally {
    if ($proxyProcess -and -not $proxyProcess.HasExited) { Stop-Process -Id $proxyProcess.Id -ErrorAction SilentlyContinue }
    $env:JAVA_TOOL_OPTIONS = $oldOptions
    Pop-Location
}
exit $result
