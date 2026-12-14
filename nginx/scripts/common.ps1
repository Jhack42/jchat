$script:NginxRoot = Split-Path -Parent $PSScriptRoot
$script:NginxExecutable = Join-Path $script:NginxRoot 'bin\windows\nginx.exe'
if (-not (Test-Path -LiteralPath $script:NginxExecutable -PathType Leaf)) {
    $script:NginxExecutable = Join-Path $script:NginxRoot 'bin\nginx.exe'
}
$script:NginxPrefix = ($script:NginxRoot -replace '\\', '/') + '/'
$script:NginxConfig = 'conf/nginx.conf'
$script:NginxPidFile = Join-Path $script:NginxRoot 'logs\nginx.pid'

function Assert-NginxExecutable {
    if (-not (Test-Path -LiteralPath $script:NginxExecutable -PathType Leaf)) {
        throw "No se encontro nginx.exe. Extrae la distribucion oficial de NGINX para Windows en nginx\bin\windows\."
    }
}

function Initialize-NginxDirectories {
    $directories = @(
        (Join-Path $script:NginxRoot 'logs'),
        (Join-Path $script:NginxRoot 'temp\client_body'),
        (Join-Path $script:NginxRoot 'temp\proxy'),
        (Join-Path $script:NginxRoot 'temp\fastcgi'),
        (Join-Path $script:NginxRoot 'temp\uwsgi'),
        (Join-Path $script:NginxRoot 'temp\scgi')
    )
    foreach ($directory in $directories) {
        New-Item -ItemType Directory -Force -Path $directory | Out-Null
    }
}

function Invoke-Nginx {
    param([string[]]$Arguments)

    & $script:NginxExecutable -p $script:NginxPrefix -c $script:NginxConfig @Arguments
    if ($LASTEXITCODE -ne 0) {
        throw "NGINX termino con codigo $LASTEXITCODE."
    }
}

function Get-NginxMasterPid {
    if (-not (Test-Path -LiteralPath $script:NginxPidFile)) {
        return $null
    }

    $pidText = Get-Content -LiteralPath $script:NginxPidFile -Raw
    if ([string]::IsNullOrWhiteSpace($pidText)) {
        Remove-Item -LiteralPath $script:NginxPidFile
        return $null
    }
    $pidText = $pidText.Trim()
    if ($pidText -notmatch '^\d+$') {
        throw "El archivo PID de NGINX no es valido: $script:NginxPidFile"
    }

    $process = Get-Process -Id ([int]$pidText) -ErrorAction SilentlyContinue
    if ($null -eq $process) {
        Remove-Item -LiteralPath $script:NginxPidFile
        return $null
    }
    if ($process.ProcessName -ne 'nginx') {
        throw "El PID guardado ($pidText) pertenece a '$($process.ProcessName)', no a NGINX. No se enviara ninguna senal."
    }

    return [int]$pidText
}

function Assert-NginxStopped {
    $masterPid = Get-NginxMasterPid
    if ($null -ne $masterPid) {
        throw "La instancia de NGINX de este proyecto ya esta activa (PID $masterPid)."
    }
}

function Assert-NginxPortsAvailable {
    foreach ($port in @(8080)) {
        $listeners = @(Get-NetTCPConnection -State Listen -LocalPort $port -ErrorAction SilentlyContinue)
        if ($listeners.Count -gt 0) {
            $processIds = ($listeners | Select-Object -ExpandProperty OwningProcess -Unique) -join ', '
            throw "El puerto TCP $port ya esta ocupado (PID(s): $processIds). No se iniciara otra instancia."
        }
    }
}

function Assert-NginxRunning {
    $masterPid = Get-NginxMasterPid
    if ($null -eq $masterPid) {
        throw 'No hay una instancia activa de NGINX para este proyecto.'
    }
}
