# Deploy THORS: VPS + Docker

Cả frontend và backend chạy trên **một VPS** bằng Docker, cùng một tên miền: https://thors-shop.duckdns.org.
Database nằm riêng trên Aiven Cloud. Deploy xong thì máy của bạn tắt cũng được.

```
Khách ── HTTPS ──→ thors-shop.duckdns.org (VPS)
                     │
                     ├─ container web:     Caddy, phục vụ trang React đã build
                     │                     /api, /oauth2, /login/oauth2 chuyển sang backend:8080
                     │
                     └─ container backend: Spring Boot (Java 17)
                                             └──→ MySQL trên Aiven Cloud (không nằm trong Docker)
```

Image được build **ngay trên VPS**: copy code lên, `docker compose` build rồi chạy.

File trong repo:

| File | Dùng để |
|---|---|
| `backend/Dockerfile` | Build image backend: Maven tạo file JAR, rồi chạy bằng Java 17 |
| `frontend/Dockerfile` | Build image web: Node build trang React, rồi Caddy phục vụ |
| `deploy/oracle/docker-compose.yml` | Chạy hai container `backend` và `web` |
| `deploy/oracle/Caddyfile` | Caddy tự lấy chứng chỉ HTTPS, phục vụ trang web, chuyển API vào backend |
| `deploy/oracle/.env.example` | Mẫu cấu hình: tên miền, thư mục chứa `local.properties` |
| `update-vps.cmd` | Đưa code mới lên VPS và build lại (gọi `scripts/update-vps.ps1`) |

`deploy/oracle` chỉ là tên thư mục; script cập nhật đang dùng đường dẫn này nên không đổi tên.

---

## Cập nhật code lên VPS (việc hay làm nhất)

Trên máy Windows, bấm đúp `update-vps.cmd` ở thư mục gốc, nhập mật khẩu VPS 2 lần khi được hỏi. Script sẽ:

1. Nén code **đang có trên máy** (cả phần chưa commit), bỏ qua `local.properties` và `.env`.
2. Copy lên VPS.
3. Build lại phần có thay đổi. Build lỗi thì web cũ vẫn chạy.
4. Thay container mới và chờ web phản hồi.

- Build lại cả hai phần dù không thấy thay đổi: `update-vps.cmd -All`
- Push lên GitHub **không** tự cập nhật VPS. GitHub Actions chỉ build và chạy test.

---

## Cài đặt lần đầu

Cần một VPS chạy Ubuntu, có IP công khai và khoảng 4 GB RAM (tìm kiếm bằng ảnh cần thêm khoảng 700 MB).
Các lệnh dưới dùng `<USER>` là tài khoản đăng nhập VPS, `<PUBLIC_IP>` là IP của VPS.

### Bước 1. Mở cổng 80 và 443

Mở TCP `80` và `443` trong trang quản lý của nhà cung cấp VPS (nếu có tường lửa) và trong Ubuntu.
Thiếu bước này thì không vào được web và Caddy không lấy được chứng chỉ HTTPS.

### Bước 2. Tên miền miễn phí (DuckDNS)

HTTPS cần tên miền; PayOS và webhook của Facebook đều cần HTTPS.

1. Vào https://www.duckdns.org và đăng nhập.
2. Gõ tên (ví dụ `thors-shop`) → **add domain** → ô *current ip* điền IP của VPS → **update ip**.

### Bước 3. Cài Docker và lấy code

Trên VPS:

```bash
curl -fsSL https://get.docker.com | sudo sh
sudo usermod -aG docker $USER
exit
```

SSH vào lại để quyền docker có hiệu lực, rồi:

```bash
git clone https://github.com/<to-chuc>/THORS.git ~/THORS
```

Repo private thì GitHub hỏi mật khẩu: dán **Personal Access Token** (GitHub → Settings → Developer settings →
*Fine-grained tokens* → chỉ cho đọc repo THORS, quyền *Contents: Read-only*).

### Bước 4. Cấu hình

**Trên máy bạn** (PowerShell, ở thư mục gốc của repo), copy `local.properties` lên VPS:

```powershell
ssh <USER>@<PUBLIC_IP> "mkdir -p ~/thors-secrets"
scp backend\local.properties <USER>@<PUBLIC_IP>:~/thors-secrets/local.properties
```

**Trên VPS**, tạo file `.env` rồi sửa `DOMAIN` và `SECRETS_DIR` theo hướng dẫn trong file:

```bash
cd ~/THORS/deploy/oracle
cp .env.example .env
nano .env
```

- Địa chỉ web và địa chỉ quay về sau khi đăng nhập Google / Facebook được `docker-compose.yml` lấy theo `DOMAIN`,
  nên không phải sửa `localhost` trong `local.properties`.
- Muốn bật tìm kiếm bằng ảnh: `local.properties` phải có `thors.image-search.enabled=true`.

### Bước 5. Chạy

```bash
cd ~/THORS/deploy/oracle
docker compose up -d --build
docker compose ps                   # phải thấy backend và web đang chạy
docker compose logs -f backend      # chờ dòng "Started ThorsApplication", Ctrl+C để thoát xem log
```

Bật tìm kiếm bằng ảnh thì lần chạy đầu tải thêm khoảng 360 MB mô hình AI.

Thử: mở `https://<DOMAIN>/api/auth/csrf`, thấy JSON có `token` là backend đã chạy; mở `https://<DOMAIN>` để xem web.
Nếu lỗi chứng chỉ: xem `docker compose logs web`, thường do chưa mở cổng 80/443.

VPS khởi động lại thì hai container tự chạy lại (`restart: unless-stopped`).

### Bước 6. Khai báo địa chỉ ở các dịch vụ bên ngoài

| Dịch vụ | Chỗ sửa | Giá trị |
|---|---|---|
| Google Cloud Console | OAuth Client → *Authorized redirect URIs* | `https://thors-shop.duckdns.org/login/oauth2/code/google` |
| Facebook Developers | Facebook Login → *Valid OAuth Redirect URIs* | `https://thors-shop.duckdns.org/login/oauth2/code/facebook` |
| Facebook Developers | Messenger → Webhooks → *Callback URL* | `https://thors-shop.duckdns.org/api/facebook/webhook` |
| PayOS (my.payos.vn) | Kênh thanh toán → *Webhook URL* | `https://thors-shop.duckdns.org/api/payment/payos/webhook` |
| GHN (nếu dùng webhook) | Cấu hình webhook | `https://thors-shop.duckdns.org/api/ghn/webhook/<thors.ghn.webhook-secret>` |

Nếu Aiven có bật danh sách IP được phép kết nối: thêm IP của VPS.

Webhook đã trỏ vào VPS thì **không cần chạy ngrok**; chạy ngrok rồi đổi webhook sẽ kéo webhook về máy bạn.

---

## Cần biết

- **Database dùng chung** với cả nhóm (Aiven): bản trên VPS đọc/ghi đúng dữ liệu mọi người đang thử.
- **Không commit** `local.properties` hay `deploy/oracle/.env` (đã có trong `.gitignore`).
- `update-vps.cmd` không gửi `local.properties`. Đổi file đó thì copy lại như Bước 4, rồi trên VPS chạy
  `docker compose restart backend` trong `~/THORS/deploy/oracle`.
- Mỗi lần backend khởi động lại, mọi người bị **đăng xuất** (phiên lưu trong bộ nhớ).
- GHN và PayOS đang dùng tài khoản thử nghiệm; chạy thật với tiền thật phải đổi token thật.
