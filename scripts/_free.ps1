$backendPort  = if ($env:AIWORKER_BACKEND_PORT)  { [int]$env:AIWORKER_BACKEND_PORT }  else { 18088 }
$frontendPort = if ($env:AIWORKER_FRONTEND_PORT) { [int]$env:AIWORKER_FRONTEND_PORT } else { 5173 }
Start-Sleep -Seconds 3
$b = (netstat -ano | Select-String ":$backendPort " | Select-String 'LISTENING')
$f = (netstat -ano | Select-String ":$frontendPort " | Select-String 'LISTENING')
Write-Host ('backend free: ' + (-not $b))
Write-Host ('frontend free: ' + (-not $f))
