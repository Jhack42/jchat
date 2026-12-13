. (Join-Path $PSScriptRoot 'common.ps1')

Assert-NginxExecutable
Initialize-NginxDirectories
Invoke-Nginx @('-t')
