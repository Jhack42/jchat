$ErrorActionPreference = 'Stop'

$repositoryRoot = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$realtimeDirectory = Join-Path $repositoryRoot 'realtime'
$backendDirectory = Join-Path $repositoryRoot 'backend'
$keyDirectory = Join-Path $env:LOCALAPPDATA 'JChat\Realtime\keys'
$publicKeyPath = Join-Path $keyDirectory 'realtime-public.pem'
$privateKeyPath = Join-Path $keyDirectory 'realtime-private.pem'
$gradleWrapper = Join-Path $backendDirectory 'gradlew.bat'

if (-not (Test-Path -LiteralPath $privateKeyPath -PathType Leaf)) {
    throw "Falta la clave privada de Quarkus en '$privateKeyPath'. Ejecuta primero 'cargo run -- keys generate' desde realtime."
}
if (-not (Test-Path -LiteralPath $gradleWrapper -PathType Leaf)) {
    throw "No se encontro el wrapper de Quarkus en '$gradleWrapper'."
}

$cargo = Get-Command cargo -ErrorAction Stop
$env:REALTIME_JWT_PUBLIC_KEY_PATH = $publicKeyPath
$env:REALTIME_JWT_PRIVATE_KEY_PATH = $privateKeyPath
if ((-not (Test-Path -LiteralPath $publicKeyPath -PathType Leaf)) `
        -and (Test-Path -LiteralPath $privateKeyPath -PathType Leaf)) {
    Push-Location $realtimeDirectory
    try {
        & $cargo.Source run --release -- keys recover-public
        if ($LASTEXITCODE -ne 0) {
            throw "No se pudo recuperar la clave publica Realtime desde la clave privada."
        }
    }
    finally {
        Pop-Location
    }
}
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
$hadPublicKeyPath = Test-Path Env:REALTIME_JWT_PUBLIC_KEY_PATH
$previousPublicKeyPath = $env:REALTIME_JWT_PUBLIC_KEY_PATH
$hadPrivateKeyPath = Test-Path Env:REALTIME_JWT_PRIVATE_KEY_PATH
$previousPrivateKeyPath = $env:REALTIME_JWT_PRIVATE_KEY_PATH
try {
    $env:REALTIME_ADMIN_TOKEN = $adminToken
    $env:REALTIME_ADMIN_BASE_URL = 'http://127.0.0.1:9020'
    $env:REALTIME_JWT_PUBLIC_KEY_PATH = $publicKeyPath
    $env:REALTIME_JWT_PRIVATE_KEY_PATH = $privateKeyPath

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

    if ($hadPublicKeyPath) {
        $env:REALTIME_JWT_PUBLIC_KEY_PATH = $previousPublicKeyPath
    }
    else {
        Remove-Item Env:REALTIME_JWT_PUBLIC_KEY_PATH -ErrorAction SilentlyContinue
    }

    if ($hadPrivateKeyPath) {
        $env:REALTIME_JWT_PRIVATE_KEY_PATH = $previousPrivateKeyPath
    }
    else {
        Remove-Item Env:REALTIME_JWT_PRIVATE_KEY_PATH -ErrorAction SilentlyContinue
    }
}

Write-Host "Rust iniciado en una ventana nueva (PID $($rustProcess.Id))."
Write-Host "Quarkus iniciado en una ventana nueva (PID $($backendProcess.Id))."
Write-Host 'Se genero un secreto administrativo temporal compartido; no se guarda ni se muestra.'
Write-Host 'Quarkus y Rust usan el mismo par RSA de Realtime.'
Write-Host 'La web y NGINX deben iniciarse por separado.'
