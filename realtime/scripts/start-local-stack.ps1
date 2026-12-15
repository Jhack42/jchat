$ErrorActionPreference = 'Stop'

$repositoryRoot = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$realtimeDirectory = Join-Path $repositoryRoot 'realtime'
$backendDirectory = Join-Path $repositoryRoot 'backend'
$publicKeyPath = Join-Path $realtimeDirectory 'keys\realtime-public.pem'
$gradleWrapper = Join-Path $backendDirectory 'gradlew.bat'

if (-not (Test-Path -LiteralPath $publicKeyPath -PathType Leaf)) {
    throw "Falta la clave publica Rust en '$publicKeyPath'. Ejecuta primero 'cargo run -- keys generate' desde realtime."
}
if (-not (Test-Path -LiteralPath $gradleWrapper -PathType Leaf)) {
    throw "No se encontro el wrapper de Quarkus en '$gradleWrapper'."
}

$cargo = Get-Command cargo -ErrorAction Stop
foreach ($port in @(9016, 9020)) {
    $listeners = @(Get-NetTCPConnection -State Listen -LocalPort $port -ErrorAction SilentlyContinue)
    if ($listeners.Count -gt 0) {
        $processIds = ($listeners | Select-Object -ExpandProperty OwningProcess -Unique) -join ', '
        throw "El puerto $port ya esta ocupado (PID(s): $processIds). Deten las instancias existentes antes de iniciar este stack."
    }
}

$bytes = New-Object byte[] 32
$rng = [Security.Cryptography.RandomNumberGenerator]::Create()
try {
    $rng.GetBytes($bytes)
    $adminToken = ([BitConverter]::ToString($bytes)).Replace('-', '').ToLowerInvariant()
}
finally {
    $rng.Dispose()
    [Array]::Clear($bytes, 0, $bytes.Length)
}

$hadToken = Test-Path Env:REALTIME_ADMIN_TOKEN
$previousToken = $env:REALTIME_ADMIN_TOKEN
$hadBaseUrl = Test-Path Env:REALTIME_ADMIN_BASE_URL
$previousBaseUrl = $env:REALTIME_ADMIN_BASE_URL
try {
    $env:REALTIME_ADMIN_TOKEN = $adminToken
    $env:REALTIME_ADMIN_BASE_URL = 'http://127.0.0.1:9020'

    $rustProcess = Start-Process `
        -FilePath $cargo.Source `
        -ArgumentList @('run', '--release', '--', 'run') `
        -WorkingDirectory $realtimeDirectory `
        -PassThru

    $backendProcess = Start-Process `
        -FilePath $env:ComSpec `
        -ArgumentList ('/k call "{0}" quarkusDev' -f $gradleWrapper) `
        -WorkingDirectory $backendDirectory `
        -PassThru
}
finally {
    if ($hadToken) {
        $env:REALTIME_ADMIN_TOKEN = $previousToken
    }
    else {
        Remove-Item Env:REALTIME_ADMIN_TOKEN -ErrorAction SilentlyContinue
    }

    if ($hadBaseUrl) {
        $env:REALTIME_ADMIN_BASE_URL = $previousBaseUrl
    }
    else {
        Remove-Item Env:REALTIME_ADMIN_BASE_URL -ErrorAction SilentlyContinue
    }
}

Write-Host "Rust iniciado en una ventana nueva (PID $($rustProcess.Id))."
Write-Host "Quarkus iniciado en una ventana nueva (PID $($backendProcess.Id))."
Write-Host 'Se genero un secreto administrativo temporal compartido; no se guarda ni se muestra.'
Write-Host 'La web y NGINX deben iniciarse por separado.'
