# Mở THORS ra Internet bằng ngrok (xem NGROK.md).
# Cần: backend đang chạy ở localhost:8080 (start-backend.cmd hoặc IntelliJ), đã cài ngrok và chạy
# "ngrok config add-authtoken <token>" một lần.
# Dùng: start-ngrok.cmd <ten-mien-ngrok>   vd: start-ngrok.cmd abc-xyz.ngrok-free.app
param([string]$Domain)
$ErrorActionPreference = 'Stop'
$rootPath = Split-Path $PSScriptRoot -Parent
$domainFile = Join-Path $rootPath 'scripts\.ngrok-domain'

# Nhớ tên miền cho lần sau
if (-not $Domain -and (Test-Path $domainFile)) { $Domain = (Get-Content $domainFile -Raw).Trim() }
if (-not $Domain) { $Domain = Read-Host 'Ten mien ngrok (vd abc-xyz.ngrok-free.app)' }
$Domain = ($Domain -replace '^https?://', '').Trim('/ ')
Set-Content -Path $domainFile -Value $Domain -Encoding ascii

if (-not (Get-Command ngrok -ErrorAction SilentlyContinue)) {
  Write-Host 'Chua cai ngrok. Chay: winget install ngrok.ngrok  (roi mo lai cua so nay)' -ForegroundColor Red
  exit 1
}
try { Invoke-WebRequest 'http://localhost:8080/api/auth/csrf' -UseBasicParsing -TimeoutSec 5 | Out-Null }
catch { Write-Host 'Backend chua chay o localhost:8080: bat start-backend.cmd (hoac IntelliJ) truoc.' -ForegroundColor Yellow }

# Build frontend rồi chạy bản đã build (nhẹ và nhanh hơn chế độ dev khi đi qua ngrok).
# Nếu cổng 3000 đã có frontend đang chạy (npm run dev / start-frontend.cmd) thì dùng luôn.
$preview = $null
if (Get-NetTCPConnection -LocalPort 3000 -State Listen -ErrorAction SilentlyContinue) {
  Write-Host 'Cong 3000 da co frontend dang chay: dung luon (khong build lai).' -ForegroundColor Yellow
} else {
  Set-Location (Join-Path $rootPath 'frontend')
  if (-not (Test-Path 'node_modules')) { & npm ci; if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE } }
  & npm run build
  if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
  $preview = Start-Process -FilePath 'cmd.exe' -ArgumentList '/c', 'npm run preview' -PassThru -WindowStyle Minimized
}

Write-Host ''
Write-Host "THORS: https://$Domain   (dong cua so nay de tat)" -ForegroundColor Green
Write-Host ''
try { & ngrok http 3000 --url "https://$Domain" }
finally { if ($preview -and -not $preview.HasExited) { & taskkill /PID $preview.Id /T /F | Out-Null } }
