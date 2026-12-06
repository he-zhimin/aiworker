<#
.SYNOPSIS
    AIWorker dev service controller for backend and frontend.

.EXAMPLE
    .\dev.ps1 start              Start both backend and frontend
    .\dev.ps1 stop               Stop both
    .\dev.ps1 restart            Restart both
    .\dev.ps1 status             Show service status
    .\dev.ps1 restart backend    Restart backend only
    .\dev.ps1 start frontend     Start frontend only
#>
param(
    [Parameter(Mandatory = $true, Position = 0)]
    [ValidateSet('start', 'stop', 'restart', 'status')]
    [string]$Action,

    [Parameter(Position = 1)]
    [ValidateSet('all', 'backend', 'frontend')]
    [string]$Target = 'all'
)

$ErrorActionPreference = 'Stop'

# Toolchain locations come from the environment; nothing machine-specific is
# committed. Set AIWORKER_JAVA_HOME (JDK 21) and optionally AIWORKER_MAVEN_HOME,
# AIWORKER_LOG_DIR, AIWORKER_NPM_CACHE, AIWORKER_BACKEND_PORT,
# AIWORKER_FRONTEND_PORT.
$ProjectRoot  = Split-Path -Parent $MyInvocation.MyCommand.Path
$ServerDir    = Join-Path $ProjectRoot 'aiworker-server'
$UiDir        = Join-Path $ProjectRoot 'aiworker-ui'
$JavaHome     = if ($env:AIWORKER_JAVA_HOME) { $env:AIWORKER_JAVA_HOME } else { $env:JAVA_HOME }
$MavenHome    = $env:AIWORKER_MAVEN_HOME
$LogDir       = if ($env:AIWORKER_LOG_DIR) { $env:AIWORKER_LOG_DIR } else { Join-Path $ProjectRoot 'logs' }
$PidDir       = Join-Path $LogDir 'aiworker-pids'
$BackendPort  = if ($env:AIWORKER_BACKEND_PORT)  { [int]$env:AIWORKER_BACKEND_PORT }  else { 18088 }
$FrontendPort = if ($env:AIWORKER_FRONTEND_PORT) { [int]$env:AIWORKER_FRONTEND_PORT } else { 5173 }

if (-not $JavaHome -or -not (Test-Path (Join-Path $JavaHome 'bin\java.exe'))) {
    throw 'AIWORKER_JAVA_HOME (or JAVA_HOME) must point at a JDK 21 install.'
}

foreach ($dir in @($LogDir, $PidDir)) {
    if (-not (Test-Path $dir)) { New-Item -ItemType Directory -Path $dir -Force | Out-Null }
}

# Local-only secrets are generated once under the ignored logs directory so no
# signing/encryption key is committed to the repository.
$SecretFile = Join-Path $LogDir '.dev-secrets.json'
if (-not (Test-Path $SecretFile)) {
    @{
        JWT_SECRET = [guid]::NewGuid().ToString('N')
        AIWORKER_DATASOURCE_ENCRYPT_KEY = [guid]::NewGuid().ToString('N')
    } | ConvertTo-Json | Set-Content -Path $SecretFile -Encoding UTF8
}
$DevSecrets = Get-Content $SecretFile -Raw | ConvertFrom-Json
if (-not $env:JWT_SECRET) { $env:JWT_SECRET = $DevSecrets.JWT_SECRET }
if (-not $env:AIWORKER_DATASOURCE_ENCRYPT_KEY) {
    $env:AIWORKER_DATASOURCE_ENCRYPT_KEY = $DevSecrets.AIWORKER_DATASOURCE_ENCRYPT_KEY
}

function Test-PortListening([int]$Port) {
    return [bool](Get-NetTCPConnection -LocalPort $Port -State Listen -ErrorAction SilentlyContinue)
}

function Get-PortPids([int]$Port) {
    return @(Get-NetTCPConnection -LocalPort $Port -State Listen -ErrorAction SilentlyContinue |
             Select-Object -ExpandProperty OwningProcess -Unique)
}

function Stop-ProcessTree([int]$ProcId) {
    if ($ProcId -le 0) { return }
    # A stale pid file may point to a process that already exited. With
    # $ErrorActionPreference='Stop', native stderr from taskkill would abort
    # the whole restart, so treat "not found" as success.
    try { taskkill /T /F /PID $ProcId 2>$null | Out-Null } catch { }
}

# Graceful shutdown for the backend: a plain `taskkill /F` kills the JVM
# without running Spring's @PreDestroy, so the Feishu long-connection
# WebSocket is never closed on our side. The Feishu server keeps the stale
# connection until heartbeat timeout, and after a few restarts we hit
# "1000040350: the number of connections exceeded the limit".
# Send a non-forced termination first so the JVM shutdown hook can call
# FeishuChannelAdapter.stop() -> wsClient.close(), then force-kill as a
# fallback only if the process is still alive.
function Stop-ProcessGraceful([int]$ProcId) {
    if ($ProcId -le 0) { return }
    try { taskkill /PID $ProcId 2>$null | Out-Null } catch { }
    for ($i = 0; $i -lt 20; $i++) {
        if (-not (Get-Process -Id $ProcId -ErrorAction SilentlyContinue)) { return }
        Start-Sleep -Milliseconds 500
    }
    # Fallback: still alive after ~10s -> force kill tree.
    Stop-ProcessTree $ProcId
}

function Stop-AiService([string]$Name, [int]$Port) {
    $stopper = if ($Name -eq 'backend') { Get-Command Stop-ProcessGraceful } else { Get-Command Stop-ProcessTree }
    $pidFile = Join-Path $PidDir "$Name.pid"
    if (Test-Path $pidFile) {
        $savedPid = 0
        if ([int]::TryParse((Get-Content $pidFile -Raw).Trim(), [ref]$savedPid)) {
            & $stopper $savedPid
        }
        Remove-Item $pidFile -Force -ErrorAction SilentlyContinue
    }
    foreach ($procId in (Get-PortPids $Port)) { & $stopper $procId }
    Start-Sleep -Milliseconds 800
    Write-Host ("[{0}] stopped" -f $Name)
}

function Start-BackendService {
    if (Test-PortListening $BackendPort) {
        Write-Host ("[backend] already running on port {0}" -f $BackendPort)
        return
    }
    $env:JAVA_HOME = $JavaHome
    $env:PATH = if ($MavenHome) { "$JavaHome\bin;$MavenHome\bin;$env:PATH" } else { "$JavaHome\bin;$env:PATH" }
    $mvnCmd = if ($MavenHome) { Join-Path $MavenHome 'bin\mvn.cmd' } else { 'mvn.cmd' }
    # CodeBuddy injects NODE_OPTIONS=--require=<node-language-shim.cjs> into the
    # shell. That shim rewrites fs.promises.rm into a trash() call, which fails
    # on network-mapped drives. The backend JVM inherits it and passes it to
    # spawned ACP/npx children, so npx dies while deleting its concurrency.lock
    # and the ACP initialize times out. Strip it from the child environment.
    $env:NODE_OPTIONS = ''
    $logOut = Join-Path $LogDir 'aiworker-backend.log'
    $logErr = Join-Path $LogDir 'aiworker-backend.err.log'
    $proc = Start-Process -FilePath $mvnCmd `
                          -ArgumentList @('-B', 'spring-boot:run') `
                          -WorkingDirectory $ServerDir `
                          -RedirectStandardOutput $logOut `
                          -RedirectStandardError $logErr `
                          -PassThru -WindowStyle Hidden
    $proc.Id | Set-Content (Join-Path $PidDir 'backend.pid') -Force
    Write-Host ("[backend] starting, PID {0}, log: {1}" -f $proc.Id, $logOut)
}

function Start-FrontendService {
    if (Test-PortListening $FrontendPort) {
        Write-Host ("[frontend] already running on port {0}" -f $FrontendPort)
        return
    }
    # Network-mapped drive does not support fs.watch, so Vite must poll.
    $env:CHOKIDAR_USEPOLLING = 'true'
    if ($env:AIWORKER_NPM_CACHE) { $env:npm_config_cache = $env:AIWORKER_NPM_CACHE }
    $logOut = Join-Path $LogDir 'aiworker-frontend.log'
    $logErr = Join-Path $LogDir 'aiworker-frontend.err.log'
    $proc = Start-Process -FilePath 'npm.cmd' `
                          -ArgumentList @('run', 'dev') `
                          -WorkingDirectory $UiDir `
                          -RedirectStandardOutput $logOut `
                          -RedirectStandardError $logErr `
                          -PassThru -WindowStyle Hidden
    $proc.Id | Set-Content (Join-Path $PidDir 'frontend.pid') -Force
    Write-Host ("[frontend] starting, PID {0}, log: {1}" -f $proc.Id, $logOut)
}

function Show-ServiceStatus {
    $services = @(
        @{ Name = 'backend';  Port = $BackendPort },
        @{ Name = 'frontend'; Port = $FrontendPort }
    )
    foreach ($svc in $services) {
        $pids = Get-PortPids $svc.Port
        if ($pids.Count -gt 0) {
            Write-Host ("[{0}] RUNNING  http://localhost:{1}  PID(s): {2}" -f $svc.Name, $svc.Port, ($pids -join ','))
        } else {
            Write-Host ("[{0}] STOPPED" -f $svc.Name)
        }
    }
}

switch ($Action) {
    'start' {
        if ($Target -in @('all', 'backend'))  { Start-BackendService }
        if ($Target -in @('all', 'frontend')) { Start-FrontendService }
    }
    'stop' {
        if ($Target -in @('all', 'backend'))  { Stop-AiService 'backend' $BackendPort }
        if ($Target -in @('all', 'frontend')) { Stop-AiService 'frontend' $FrontendPort }
    }
    'restart' {
        if ($Target -in @('all', 'backend')) {
            Stop-AiService 'backend' $BackendPort
            Start-BackendService
        }
        if ($Target -in @('all', 'frontend')) {
            Stop-AiService 'frontend' $FrontendPort
            Start-FrontendService
        }
    }
    'status' { Show-ServiceStatus }
}
