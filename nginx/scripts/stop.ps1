. (Join-Path $PSScriptRoot 'common.ps1')

Assert-NginxExecutable
Assert-NginxRunning
Invoke-Nginx @('-s', 'quit')
Write-Host 'Se solicito el apagado ordenado de NGINX.'
