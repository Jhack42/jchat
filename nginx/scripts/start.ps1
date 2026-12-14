. (Join-Path $PSScriptRoot 'common.ps1')

Assert-NginxExecutable
Initialize-NginxDirectories
Assert-NginxStopped
Assert-NginxPortsAvailable
Invoke-Nginx @('-t')
Invoke-Nginx @()

$deadline = (Get-Date).AddSeconds(5)
while (-not (Test-Path -LiteralPath $script:NginxPidFile) -and (Get-Date) -lt $deadline) {
    Start-Sleep -Milliseconds 100
}
if ($null -eq (Get-NginxMasterPid)) {
    throw "NGINX no creo un PID valido. Revisa $($script:NginxRoot)\logs\error.log."
}
Write-Host 'NGINX de JChat iniciado en el puerto 8080.'
