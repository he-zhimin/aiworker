Start-Sleep -Seconds 3
$b = (netstat -ano | Select-String ':18088 ' | Select-String 'LISTENING')
$f = (netstat -ano | Select-String ':5173 ' | Select-String 'LISTENING')
Write-Host ('backend free: ' + (-not $b))
Write-Host ('frontend free: ' + (-not $f))
