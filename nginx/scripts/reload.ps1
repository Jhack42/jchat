. (Join-Path $PSScriptRoot 'common.ps1')

Assert-NginxExecutable
Assert-NginxRunning
Invoke-Nginx @('-t')
Invoke-Nginx @('-s', 'reload')
Write-Host 'Configuracion de NGINX recargada.'
