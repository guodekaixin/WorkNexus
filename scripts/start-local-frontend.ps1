param(
  [int]$Port = 5173,
  [string]$BackendUrl = "http://localhost:18090"
)

$ErrorActionPreference = "Stop"
$repo = Split-Path -Parent $PSScriptRoot
Set-Location (Join-Path $repo "frontend")

$env:WORKNEXUS_BACKEND_URL = $BackendUrl
Write-Host "Frontend: http://localhost:$Port  (proxy -> $BackendUrl)"
if (-not (Test-Path "node_modules")) {
  Write-Host "node_modules not found, running npm install ..."
  npm install
  if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
}
npm run dev -- --port $Port
exit $LASTEXITCODE
