# Deploy THORS: Vercel (frontend) + Oracle Cloud Always Free (backend)

Thay cho ngrok: deploy xong thì máy bạn tắt cũng được, cả nhóm vào `https://<ten>.vercel.app` để dùng.

```
Khách → https://<ten>.vercel.app ── trang React (Vercel Hobby)
                    └── /api, /oauth2, /login/oauth2 ── chuyển tiếp ──→ https://<ten>.duckdns.org (VM Oracle)
                                                                          Caddy (HTTPS) → backend Java (Docker)
                                                                                           └── MySQL Aiven (giữ nguyên)
```

Tất cả miễn phí: Vercel Hobby + máy ảo Oracle Always Free (không ngủ, đủ RAM để **bật tìm kiếm bằng ảnh**) + DuckDNS.

File có sẵn trong repo:

| File | Dùng để |
|---|---|
| `backend/Dockerfile` | Build backend |
| `deploy/oracle/docker-compose.yml` | Chạy backend + Caddy trên VM |
| `deploy/oracle/Caddyfile` | Caddy tự lấy chứng chỉ HTTPS và chuyển vào backend |
| `deploy/oracle/.env.example` | Mẫu cấu hình (tên miền, địa chỉ Vercel) |
| `frontend/vercel.json` | Vercel build frontend và chuyển `/api` sang backend |

---

## Bước 1. Tạo tài khoản và máy ảo Oracle

1. Đăng ký https://signup.cloud.oracle.com (cần thẻ Visa/Mastercard để xác minh, không bị trừ tiền).
   **Home Region chọn `Singapore`** — chọn rồi không đổi được, và máy free chỉ tạo được ở Home Region.
2. Menu ☰ → **Compute** → **Instances** → **Create instance**:
   - **Image**: `Canonical Ubuntu 24.04` (bản thường, không phải Minimal)
   - **Shape**: *Change shape* → **Ampere** → `VM.Standard.A1.Flex`, **2 OCPU, 12 GB RAM** (hạn mức free là 4 OCPU / 24 GB)
   - **Networking**: để mặc định (tạo VCN mới, *Assign a public IPv4 address* = Yes)
   - **Add SSH keys**: *Generate a key pair for me* → **Save private key** (file `.key`, giữ kỹ)
   - **Create**.
3. Nếu báo **"Out of capacity"**: thử lại sau vài giờ, đổi *Availability domain*, hoặc nâng tài khoản lên
   **Pay As You Go** (vẫn miễn phí nếu ở trong hạn mức, nhưng dễ tạo máy hơn hẳn).
4. Ghi lại **Public IP address** của máy.

## Bước 2. Mở cổng 80 và 443 (2 chỗ)

**a) Trên Oracle Cloud:** trang instance → **Subnet** → **Security Lists** → *Default Security List* →
**Add Ingress Rules**, thêm 2 dòng:

| Source CIDR | IP Protocol | Destination Port |
|---|---|---|
| `0.0.0.0/0` | TCP | `80` |
| `0.0.0.0/0` | TCP | `443` |

**b) Trong máy ảo** (Ubuntu của Oracle chặn sẵn bằng iptables — thiếu bước này là không vào được).
SSH vào máy (PowerShell trên Windows):

```powershell
ssh -i C:\duong-dan\ssh-key.key ubuntu@<PUBLIC_IP>
```

Rồi chạy:

```bash
sudo iptables -I INPUT 6 -m state --state NEW -p tcp --dport 80 -j ACCEPT
sudo iptables -I INPUT 6 -m state --state NEW -p tcp --dport 443 -j ACCEPT
sudo netfilter-persistent save
```

## Bước 3. Tên miền miễn phí (DuckDNS)

HTTPS cần tên miền (PayOS, Facebook webhook và Vercel đều cần HTTPS).

1. Vào https://www.duckdns.org → đăng nhập bằng GitHub/Google.
2. Gõ tên (ví dụ `thors-shop`) → **add domain** → ô *current ip* điền **Public IP** của VM → **update ip**.
3. Tên miền backend là `thors-shop.duckdns.org`.

## Bước 4. Cài Docker và lấy code

Trong máy ảo:

```bash
curl -fsSL https://get.docker.com | sudo sh
sudo usermod -aG docker ubuntu
exit
```

SSH vào lại (để quyền docker có hiệu lực), rồi:

```bash
git clone https://github.com/<to-chuc>/THORS.git
```

Repo private thì GitHub hỏi mật khẩu: dán **Personal Access Token** (GitHub → Settings → Developer settings →
*Fine-grained tokens* → chỉ cho đọc repo THORS, quyền *Contents: Read-only*).

## Bước 5. Cấu hình bí mật

**Trên máy bạn** (PowerShell, ở thư mục `D:\THORS`), copy `local.properties` lên VM:

```powershell
ssh -i C:\duong-dan\ssh-key.key ubuntu@<PUBLIC_IP> "mkdir -p ~/thors-secrets"
scp -i C:\duong-dan\ssh-key.key backend\local.properties ubuntu@<PUBLIC_IP>:~/thors-secrets/local.properties
```

**Trên VM**, sửa file (`nano ~/thors-secrets/local.properties`, lưu: Ctrl+O, Enter, Ctrl+X):

```properties
thors.google.redirect-uri=https://<ten>.vercel.app/login/oauth2/code/google
FACEBOOK_REDIRECT_URI=https://<ten>.vercel.app/login/oauth2/code/facebook
thors.image-search.enabled=true
```

- Chưa có địa chỉ Vercel thì để tạm, làm xong Bước 7 quay lại sửa rồi chạy lại lệnh ở Bước 6.
- Có `thors.auth.otp-secret=` để trống thì điền chuỗi ngẫu nhiên ≥ 32 ký tự.

Tạo file `.env`:

```bash
cd ~/THORS/deploy/oracle
cp .env.example .env
nano .env      # sửa DOMAIN=thors-shop.duckdns.org và FRONTEND_URL=https://<ten>.vercel.app
```

## Bước 6. Chạy backend

```bash
cd ~/THORS/deploy/oracle
docker compose up -d --build
docker compose logs -f backend      # chờ dòng "Started ThorsApplication", Ctrl+C để thoát xem log
```

Lần đầu build khoảng 5–10 phút; bật tìm kiếm bằng ảnh thì lần chạy đầu tải thêm ~360 MB mô hình AI.

Thử: mở `https://thors-shop.duckdns.org/api/auth/csrf` → thấy JSON có `token` là xong
(nếu lỗi chứng chỉ: xem `docker compose logs caddy`, thường do chưa mở cổng 80/443 ở Bước 2).

Từ giờ máy ảo khởi động lại thì backend tự chạy lại (`restart: unless-stopped`).

## Bước 7. Frontend trên Vercel

1. Mở `frontend/vercel.json`, thay **cả 3 chỗ** `THAY-BANG-TEN-MIEN-BACKEND` bằng `thors-shop.duckdns.org`
   (giữ nguyên `https://` phía trước, không thêm `/` ở cuối). Commit và push lên `main`.
2. https://vercel.com → đăng nhập bằng **GitHub** → **Add New… → Project** → **Import** repo **THORS**.
3. **Root Directory** → **Edit** → chọn `frontend`. Framework tự nhận **Vite**. Không cần biến môi trường.
4. **Deploy** → có địa chỉ `https://<ten>.vercel.app`. Đây là địa chỉ gửi cho mọi người.
5. Quay lại Bước 5 sửa 2 dòng redirect + `FRONTEND_URL` nếu lúc trước để tạm, rồi `docker compose up -d`.

## Bước 8. Đổi địa chỉ ở các dịch vụ bên ngoài

| Dịch vụ | Chỗ sửa | Giá trị mới |
|---|---|---|
| Google Cloud Console | OAuth Client → *Authorized redirect URIs* | `https://<ten>.vercel.app/login/oauth2/code/google` |
| Facebook Developers | Facebook Login → *Valid OAuth Redirect URIs* | `https://<ten>.vercel.app/login/oauth2/code/facebook` |
| Facebook Developers | Messenger → Webhooks → *Callback URL* | `https://thors-shop.duckdns.org/api/facebook/webhook` |
| PayOS (my.payos.vn) | Kênh thanh toán → *Webhook URL* | `https://thors-shop.duckdns.org/api/payment/payos/webhook` |
| GHN (nếu dùng webhook) | Cấu hình webhook | `https://thors-shop.duckdns.org/api/ghn/webhook/<thors.ghn.webhook-secret>` |

Nếu Aiven có bật danh sách IP được phép kết nối: thêm **Public IP** của VM.

Sau bước này **không cần chạy ngrok nữa** (webhook đã trỏ vào VM; chạy ngrok lại sẽ cướp webhook về máy bạn).

---

## Cập nhật code sau này

- **Frontend**: push lên `main` → Vercel tự build lại.
- **Backend**: không tự build. SSH vào VM rồi:
  ```bash
  cd ~/THORS && git pull && cd deploy/oracle && docker compose up -d --build
  ```

## Cần biết

- **Database dùng chung** với cả nhóm (Aiven): bản deploy đọc/ghi đúng dữ liệu mọi người đang thử.
- **Không commit** `local.properties` hay `deploy/oracle/.env` (đã có trong `.gitignore`).
- Mỗi lần backend khởi động lại (cập nhật code) mọi người bị **đăng xuất** (phiên lưu trong bộ nhớ).
- Oracle có thể thu hồi máy free nếu **gần như không dùng CPU suốt 7 ngày**; có người vào dùng thì không sao.
- Vercel Hobby chỉ cho dùng **phi thương mại** (đồ án: được).
- GHN và PayOS đang dùng tài khoản thử nghiệm; chạy thật với tiền thật phải đổi token thật.
