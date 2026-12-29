param(
    [switch]$PrebuiltFrontend,
    [switch]$Gpu,
    [switch]$UseGhcr
)
$ErrorActionPreference = 'Stop'
Set-Location -LiteralPath $PSScriptRoot
if (-not (Test-Path -LiteralPath '.env')) {
    $lines = @('HTTP_PORT=18120', 'API_REPLICAS=1', 'WORKER_REPLICAS=1', 'OCR_REPLICAS=1')
    foreach ($key in @('DB_PASSWORD','DB_ROOT_PASSWORD','S3_ACCESS_KEY','S3_SECRET_KEY','BOOTSTRAP_PASSWORD','CONFIG_ENCRYPTION_KEY')) {
        $bytes = New-Object byte[] 32
        $rng = [Security.Cryptography.RandomNumberGenerator]::Create()
        try { $rng.GetBytes($bytes) } finally { $rng.Dispose() }
        $value = [BitConverter]::ToString($bytes).Replace('-', '').ToLowerInvariant()
        $lines += "$key=$value"
    }
    [IO.File]::WriteAllLines((Join-Path $PSScriptRoot '.env'), $lines, [Text.UTF8Encoding]::new($false))
}
$settings = @{}
foreach ($line in Get-Content -LiteralPath '.env') {
    if ($line -match '^([A-Z_]+)=(.*)$') { $settings[$Matches[1]] = $Matches[2] }
}
if (-not $settings.ContainsKey('HTTP_PORT')) { $settings['HTTP_PORT'] = '18120' }
if (-not $settings.ContainsKey('OCR_REPLICAS')) { $settings['OCR_REPLICAS'] = '1' }
foreach ($key in @('API_REPLICAS','WORKER_REPLICAS','OCR_REPLICAS')) {
    if ($settings[$key] -notmatch '^[1-9][0-9]*$') { throw "Invalid $key" }
}
$composeFiles = @('-f', 'compose.yaml')
if ($PrebuiltFrontend) { $composeFiles += @('-f', 'compose.prebuilt.yaml') }
if ($Gpu) { $composeFiles += @('-f', 'compose.gpu.yaml') }
if ($UseGhcr -and (Test-Path -LiteralPath 'compose.ghcr.yaml')) { $composeFiles += @('-f', 'compose.ghcr.yaml') }

if ($UseGhcr -and -not $Gpu -and (Test-Path -LiteralPath 'compose.ghcr.yaml')) {
    & docker compose @composeFiles pull
    if ($LASTEXITCODE -ne 0) { throw 'Image pull failed; inspect network or GHCR access.' }
    & docker compose @composeFiles up -d --no-build --wait --wait-timeout 600 --scale "api=$($settings['API_REPLICAS'])" --scale "worker=$($settings['WORKER_REPLICAS'])" --scale "ocr=$($settings['OCR_REPLICAS'])"
} else {
    & docker compose @composeFiles up -d --build --wait --wait-timeout 600 --scale "api=$($settings['API_REPLICAS'])" --scale "worker=$($settings['WORKER_REPLICAS'])" --scale "ocr=$($settings['OCR_REPLICAS'])"
}
if ($LASTEXITCODE -ne 0) { throw 'Deployment failed; inspect Compose status and logs.' }
# Refresh upstream addresses after recreated API containers may receive different IPs.
& docker compose @composeFiles up -d --no-build --no-deps --force-recreate --wait gateway
if ($LASTEXITCODE -ne 0) { throw 'Gateway refresh failed; inspect Compose status and logs.' }
Write-Output "Ready: http://localhost:$($settings['HTTP_PORT'])"
if ($Gpu) { Write-Output 'OCR GPU mode enabled (PP-OCRv6 medium / server edition).' }
Write-Output 'Account: admin. Read BOOTSTRAP_PASSWORD in .env locally; change it on first login.'
