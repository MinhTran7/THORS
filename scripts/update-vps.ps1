# Đưa code đang có trên máy này lên VPS rồi build lại (web: https://thors-shop.duckdns.org).
# Dùng: bấm đúp update-vps.cmd ở thư mục THORS, nhập mật khẩu VPS 2 lần khi được hỏi.
#   update-vps.cmd -All    build lại cả web lẫn backend dù không thấy thay đổi
# Chỉ build phần có thay đổi: sửa mỗi giao diện thì backend không khởi động lại (không ai bị đăng xuất).
# KHÔNG gửi local.properties: đổi file đó thì tự copy lên ~/thors-secrets/ trên VPS.
param(
  [string]$Server = 'huan@103.82.20.53',
  [string]$Site = 'https://thors-shop.duckdns.org',
  [switch]$All
)
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.Encoding]::UTF8
$rootPath = Split-Path $PSScriptRoot -Parent

# git thường không có trong PATH trên máy chỉ cài GitHub Desktop
$git = (Get-Command git -ErrorAction SilentlyContinue).Source
if (-not $git) {
  $git = Get-ChildItem "$env:LOCALAPPDATA\GitHubDesktop\app-*\resources\app\git\cmd\git.exe" -ErrorAction SilentlyContinue |
    Sort-Object LastWriteTime -Descending | Select-Object -First 1 -ExpandProperty FullName
}
if (-not $git) { Write-Host 'Khong tim thay git (cai Git hoac GitHub Desktop).' -ForegroundColor Red; exit 1 }

# --- 1. Đóng gói: file git quản lý + file mới chưa commit, bỏ mọi file trong .gitignore (local.properties, .env...) ---
Write-Host "1/3 Dong goi code (nhanh $(& $git -C $rootPath branch --show-current))..." -ForegroundColor Cyan
$work = Join-Path $env:TEMP 'thors-update-vps'
New-Item -ItemType Directory -Force $work | Out-Null
$list = Join-Path $work 'files.txt'
$archive = Join-Path $work 'thors.tar.gz'
$remote = Join-Path $work 'thors-update.sh'
$files = & $git -C $rootPath -c core.quotepath=off ls-files -co --exclude-standard -- `
    backend/pom.xml backend/src/main backend/Dockerfile backend/.dockerignore frontend deploy |
  Where-Object { $_ -notmatch '^frontend/tests/' -and (Test-Path -LiteralPath (Join-Path $rootPath $_)) } | Sort-Object -Unique
$utf8 = New-Object Text.UTF8Encoding $false
[IO.File]::WriteAllLines($list, [string[]]$files, $utf8)
& "$env:SystemRoot\System32\tar.exe" -czf $archive -C $rootPath -T $list
if ($LASTEXITCODE -ne 0) { Write-Host 'Dong goi loi.' -ForegroundColor Red; exit 1 }

# --- Lệnh chạy trên VPS: build ở thư mục mới trước; build lỗi thì web cũ vẫn chạy nguyên ---
$script = @'
set -e
cd "$HOME"
rm -rf THORS.new
mkdir THORS.new
tar -xzf thors.tar.gz -C THORS.new
cp THORS/deploy/oracle/.env THORS.new/deploy/oracle/.env

services=""
recreate=""
diff -rq THORS/backend THORS.new/backend >/dev/null || services="backend"
diff -rq THORS/frontend THORS.new/frontend >/dev/null || services="$services web"
if [ "$1" = "all" ] || ! diff -rq THORS/deploy THORS.new/deploy >/dev/null; then
  services="backend web"
  recreate="--force-recreate"
fi
if [ -z "$services" ]; then
  rm -rf THORS.new
  echo "Code tren VPS da giong may ban, khong can build."
  exit 0
fi

echo "Build lai: $services"
cd "$HOME/THORS.new/deploy/oracle"
docker compose build $services
cd "$HOME"
rm -rf THORS.old
mv THORS THORS.old
mv THORS.new THORS
cd "$HOME/THORS/deploy/oracle"
docker compose up -d --no-deps $recreate $services
docker compose ps
'@
[IO.File]::WriteAllText($remote, ($script -replace "`r", '') + "`n", $utf8)

# --- 2. Copy lên VPS ---
Write-Host "2/3 Copy len VPS (nhap mat khau cua $Server)..." -ForegroundColor Cyan
& scp $archive $remote "${Server}:"
if ($LASTEXITCODE -ne 0) { Write-Host 'Copy loi: kiem tra mang va mat khau. Web tren VPS chua thay doi.' -ForegroundColor Red; exit 1 }

# --- 3. Build và chạy ---
Write-Host '3/3 Build tren VPS (nhap mat khau lan nua, doi vai phut, dung dong cua so)...' -ForegroundColor Cyan
$mode = if ($All) { 'all' } else { 'changed' }
& ssh -t $Server "bash thors-update.sh $mode"
if ($LASTEXITCODE -ne 0) { Write-Host 'Cap nhat LOI. Chup man hinh phan loi o tren.' -ForegroundColor Red; exit 1 }

# Backend khởi động mất khoảng 20-60 giây
Write-Host 'Dang doi web phan hoi...' -ForegroundColor Cyan
$ok = $false
for ($i = 0; $i -lt 30 -and -not $ok; $i++) {
  try { $ok = (Invoke-WebRequest "$Site/api/auth/csrf" -UseBasicParsing -TimeoutSec 5).StatusCode -eq 200 } catch { Start-Sleep -Seconds 4 }
}
if ($ok) { Write-Host "XONG: $Site  (bam Ctrl+F5 de thay ban moi)" -ForegroundColor Green }
else { Write-Host 'Da cap nhat nhung backend chua phan hoi. Tren VPS xem: cd ~/THORS/deploy/oracle && docker compose logs --tail 50 backend' -ForegroundColor Yellow; exit 1 }
