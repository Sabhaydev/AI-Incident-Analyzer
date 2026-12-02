# Starts the AI service, backend and frontend for local development (no Docker needed).
# Usage: powershell -ExecutionPolicy Bypass -File scripts\dev-start.ps1
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot

Write-Host '==> AI service (http://localhost:8000)' -ForegroundColor Cyan
$ai = Join-Path $root 'ai-service'
if (-not (Test-Path (Join-Path $ai '.venv'))) {
    python -m venv (Join-Path $ai '.venv')
    & (Join-Path $ai '.venv\Scripts\python.exe') -m pip install -q -r (Join-Path $ai 'requirements.txt')
}
Start-Process -FilePath (Join-Path $ai '.venv\Scripts\python.exe') -ArgumentList '-m', 'uvicorn', 'app.main:app', '--port', '8000' -WorkingDirectory $ai

Write-Host '==> Backend (http://localhost:8080, Swagger at /swagger-ui.html)' -ForegroundColor Cyan
$backend = Join-Path $root 'backend'
Start-Process -FilePath 'mvn' -ArgumentList 'spring-boot:run' -WorkingDirectory $backend

Write-Host '==> Frontend (http://localhost:4200)' -ForegroundColor Cyan
$frontend = Join-Path $root 'frontend'
if (-not (Test-Path (Join-Path $frontend 'node_modules'))) {
    Push-Location $frontend; npm install --no-audit --no-fund; Pop-Location
}
Start-Process -FilePath 'npx' -ArgumentList 'ng', 'serve', '--port', '4200' -WorkingDirectory $frontend

Write-Host ''
Write-Host 'Open http://localhost:4200 and sign in with a demo account (see README).' -ForegroundColor Green
