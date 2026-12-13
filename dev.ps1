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
#
# A machine-local JDK path may also be written to <LogDir>\.java-home; this file
# is ignored by git and AIWORKER_JAVA_HOME still wins.
$ProjectRoot  = Split-Path -Parent $MyInvocation.MyCommand.Path
$ServerDir    = Join-Path $ProjectRoot 'aiworker-server'
$UiDir        = Join-Path $ProjectRoot 'aiworker-ui'
# H2 resolves a relative database path against the process working directory.
# Pin one canonical DB so every launcher (dev.ps1 / start.bat / run_backend.sh)
# reads the same file regardless of where the JVM happens to be started.
# Existing data lives under <repo>/aiworker-server/data, NOT <repo>/data.
$DataDir      = Join-Path $ServerDir 'data'
$DbUrl        = if ($env:AIWORKER_DB_URL) { $env:AIWORKER_DB_URL } else { 'jdbc:h2:file:' + ($DataDir -replace '\\', '/') + '/aiworker;MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE' }
# The backend launch strips NODE_OPTIONS (see Start-BackendService). Keep the
# caller's original value so the frontend can still inherit its node shims.
$OriginalNodeOptions = $env:NODE_OPTIONS
$MavenHome    = $env:AIWORKER_MAVEN_HOME
$LogDir       = if ($env:AIWORKER_LOG_DIR) { $env:AIWORKER_LOG_DIR } else { Join-Path $ProjectRoot 'logs' }
$PidDir       = Join-Path $LogDir 'aiworker-pids'
$JavaHomeFile = Join-Path $LogDir '.java-home'
$JavaHome     = if ($env:AIWORKER_JAVA_HOME) {
    $env:AIWORKER_JAVA_HOME
} elseif (Test-Path $JavaHomeFile) {
    (Get-Content $JavaHomeFile -Raw).Trim().Trim('"')
} else {
    $env:JAVA_HOME
}
$BackendPort  = if ($env:AIWORKER_BACKEND_PORT)  { [int]$env:AIWORKER_BACKEND_PORT }  else { 18088 }
$FrontendPort = if ($env:AIWORKER_FRONTEND_PORT) { [int]$env:AIWORKER_FRONTEND_PORT } else { 5173 }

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

function Assert-Jdk21 {
    $javaExe = if ($JavaHome) { Join-Path $JavaHome 'bin\java.exe' } else { $null }
    if (-not $javaExe -or -not (Test-Path $javaExe)) {
        throw 'AIWORKER_JAVA_HOME (or JAVA_HOME) must point at a JDK 21 install.'
    }
    # java -version writes to stderr; with ErrorActionPreference=Stop that would
    # otherwise abort the script before the version can be inspected.
    $previousErrorAction = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        $version = (& $javaExe -version 2>&1 | Out-String)
    } finally {
        $ErrorActionPreference = $previousErrorAction
    }
    if ($version -notmatch 'version "21\.') {
        throw ("JDK 21 is required but '{0}' is not 21. Set AIWORKER_JAVA_HOME or write a JDK 21 path to '{1}'." -f $JavaHome, $JavaHomeFile)
    }
    return $javaExe
}

# Keep the previous run's output when a service restarts: a native JVM crash
# otherwise loses the only evidence because the log file is truncated.
function Archive-ServiceLog([string]$BaseName) {
    $archiveDir = Join-Path $LogDir 'archive'
    if (-not (Test-Path $archiveDir)) { New-Item -ItemType Directory -Path $archiveDir -Force | Out-Null }
    $stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
    foreach ($suffix in @('', '.err')) {
        $source = Join-Path $LogDir ("aiworker-{0}{1}.log" -f $BaseName, $suffix)
        if (Test-Path $source) {
            $dest = Join-Path $archiveDir ("aiworker-{0}{1}-{2}.log" -f $BaseName, $suffix, $stamp)
            try {
                Move-Item -LiteralPath $source -Destination $dest -Force -ErrorAction Stop
            } catch {
                Write-Warning ("[{0}] could not archive {1}: {2}" -f $BaseName, $source, $_.Exception.Message)
            }
        }
    }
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
        # An empty pid file (we blank it below instead of deleting it, because
        # Remove-Item on a network-mapped drive can fail closed) makes
        # Get-Content -Raw return $null, and $null.Trim() aborts the whole
        # restart. Treat a blank file as "no saved pid".
        $rawPid = Get-Content $pidFile -Raw
        if ($rawPid -and [int]::TryParse($rawPid.Trim(), [ref]$savedPid)) {
            & $stopper $savedPid
        }
        # Avoid Remove-Item here: network-mapped drives may route deletes
        # through a trash helper that fails closed and aborts the whole
        # restart. An empty pid file is treated as "no saved pid" above.
        try { [System.IO.File]::WriteAllText($pidFile, '') } catch { }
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
    $javaExe = Assert-Jdk21
    $env:JAVA_HOME = $JavaHome
    $env:PATH = if ($MavenHome) { "$JavaHome\bin;$MavenHome\bin;$env:PATH" } else { "$JavaHome\bin;$env:PATH" }
    # Portable node bootstrap: ACP / MCP agents are spawned as `npx ...`
    # children of the JVM. A JVM launched from a desktop/IDE shell may not
    # carry the user's node PATH, and non-default install dirs (e.g.
    # C:\tools\nodejs\<ver>) are absent from ProcessPathHelper's candidate
    # list, so npx is unreachable and every delegation dies with "ACP
    # process exited before responding". Resolve THIS machine's node dir
    # dynamically and prepend it, so the fix follows node wherever it is
    # installed — nothing machine-specific is committed. The frontend
    # launcher already resolves node the same way (see Start-FrontendService).
    $nodeCmd = Get-Command node -ErrorAction SilentlyContinue
    $nodeDir = if ($nodeCmd) { Split-Path -Parent $nodeCmd.Source -ErrorAction SilentlyContinue } else { $null }
    if (-not $nodeDir -or -not (Test-Path $nodeDir)) {
        $fallbackNode = Join-Path $env:ProgramFiles 'nodejs\node.exe'
        if (Test-Path $fallbackNode) { $nodeDir = Split-Path -Parent $fallbackNode }
    }
    if ($nodeDir -and (Test-Path $nodeDir)) {
        $env:PATH = "$nodeDir;$env:PATH"
        Write-Host ("[backend] node dir prepended to PATH: {0}" -f $nodeDir)
    }
    $mvnCmd = if ($MavenHome) { Join-Path $MavenHome 'bin\mvn.cmd' } else { 'mvn.cmd' }
    # Prefer the already-built JAR: `mvn spring-boot:run` recompiles on every
    # restart (slow) and its child process can be terminated by an IDE/proxy
    # timeout. Fall back to spring-boot:run only when no JAR exists yet.
    $jar = Get-ChildItem (Join-Path $ServerDir 'target\aiworker-server-*.jar') -ErrorAction SilentlyContinue |
           Sort-Object LastWriteTime -Descending | Select-Object -First 1
    $useJar = $null -ne $jar
    # Pin the H2 URL explicitly: removes any dependence on the JVM working
    # directory and keeps dev.ps1 in sync with start.bat / run_backend.sh.
    $env:AIWORKER_DB_URL = $DbUrl
    # CodeBuddy injects NODE_OPTIONS=--require=<node-language-shim.cjs> into the
    # shell. That shim rewrites fs.promises.rm into a trash() call, which fails
    # on network-mapped drives. The backend JVM inherits it and passes it to
    # spawned ACP/npx children, so npx dies while deleting its concurrency.lock
    # and the ACP initialize times out. Strip it from the child environment.
    $env:NODE_OPTIONS = ''
    Archive-ServiceLog 'backend'
    $logOut = Join-Path $LogDir 'aiworker-backend.log'
    $logErr = Join-Path $LogDir 'aiworker-backend.err.log'
    # Make native JVM crashes leave a dump in the log directory instead of only
    # an opaque process exit code. %p is expanded by the JVM, not by PowerShell.
    $previousJavaToolOptions = $env:JAVA_TOOL_OPTIONS
    $env:JAVA_TOOL_OPTIONS = "-XX:ErrorFile=$LogDir\hs_err_pid%p.log -XX:+HeapDumpOnOutOfMemoryError -XX:HeapDumpPath=$LogDir"
    try {
        if ($useJar) {
            $proc = Start-Process -FilePath $javaExe `
                                  -ArgumentList @('-jar', $jar.FullName) `
                                  -WorkingDirectory $ServerDir `
                                  -RedirectStandardOutput $logOut `
                                  -RedirectStandardError $logErr `
                                  -PassThru -WindowStyle Hidden
        } else {
            Write-Host '[backend] no JAR found, falling back to mvn spring-boot:run'
            $proc = Start-Process -FilePath $mvnCmd `
                                  -ArgumentList @('-B', 'spring-boot:run') `
                                  -WorkingDirectory $ServerDir `
                                  -RedirectStandardOutput $logOut `
                                  -RedirectStandardError $logErr `
                                  -PassThru -WindowStyle Hidden
        }
    } finally {
        $env:JAVA_TOOL_OPTIONS = $previousJavaToolOptions
        # Restore the caller's NODE_OPTIONS so the frontend keeps its shims.
        $env:NODE_OPTIONS = $OriginalNodeOptions
    }
    $proc.Id | Set-Content (Join-Path $PidDir 'backend.pid') -Force
    $mode = if ($useJar) { "JAR $($jar.Name)" } else { 'mvn spring-boot:run' }
    Write-Host ("[backend] starting via {0}, PID {1}, log: {2}" -f $mode, $proc.Id, $logOut)
}

function Start-FrontendService {
    if (Test-PortListening $FrontendPort) {
        Write-Host ("[frontend] already running on port {0}" -f $FrontendPort)
        return
    }
    # Network-mapped drive does not support fs.watch, so Vite must poll.
    $env:CHOKIDAR_USEPOLLING = 'true'
    if ($env:AIWORKER_NPM_CACHE) { $env:npm_config_cache = $env:AIWORKER_NPM_CACHE }
    # Launch Vite directly with node instead of `npm.cmd run dev`: a cmd.exe
    # shim spawned on a UNC/mapped drive exits immediately (its stdout/stderr
    # redirect stays empty and no listener is opened). Running vite.js with
    # node avoids that wrapper entirely and survives the parent shell exit.
    $nodeExe = (Get-Command node -ErrorAction SilentlyContinue).Source
    if (-not $nodeExe) { $nodeExe = Join-Path $env:ProgramFiles 'nodejs\node.exe' }
    if (-not (Test-Path $nodeExe)) { throw 'node must be on PATH (Node.js 20+).' }
    $viteBin = Join-Path $UiDir 'node_modules\vite\bin\vite.js'
    if (-not (Test-Path $viteBin)) { throw 'aiworker-ui/node_modules missing; run a package install first.' }
    $env:NODE_OPTIONS = $OriginalNodeOptions
    Archive-ServiceLog 'frontend'
    $logOut = Join-Path $LogDir 'aiworker-frontend.log'
    $logErr = Join-Path $LogDir 'aiworker-frontend.err.log'
    $proc = Start-Process -FilePath $nodeExe `
                          -ArgumentList @($viteBin) `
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
            $health = ''
            if ($svc.Name -eq 'backend') {
                try {
                    $resp = Invoke-WebRequest -Uri ("http://localhost:{0}/actuator/health" -f $svc.Port) -UseBasicParsing -TimeoutSec 3
                    $health = if ($resp.StatusCode -eq 200) { '  health=UP' } else { "  health=HTTP$($resp.StatusCode)" }
                } catch {
                    $health = '  health=UNREACHABLE'
                }
            }
            Write-Host ("[{0}] RUNNING  http://localhost:{1}  PID(s): {2}{3}" -f $svc.Name, $svc.Port, ($pids -join ','), $health)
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
