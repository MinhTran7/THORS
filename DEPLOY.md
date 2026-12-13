# Deploy THORS: Vercel (frontend) + Render (backend)

```
Khách → https://<ten>.vercel.app ── trang React (Vercel)
                    └── /api, /oauth2, /login/oauth2 ── Vercel chuyển tiếp ──→ https://<ten>.onrender.com (backend Java, Render)
                                                                                     └── MySQL Aiven (đã online, giữ nguyên)
```

Khách chỉ thấy địa chỉ Vercel; nhờ Vercel chuyển tiếp `/api` nên cookie đăng nhập và CSRF chạy như trên máy.
Làm **Render trước** (cần địa chỉ backend để điền vào Vercel).

File đã có sẵn trong repo:

| File | Dùng để |
|---|---|
| `backend/Dockerfile` | Render build và chạy backend |
| `backend/.dockerignore` | Không đưa `local.properties`, `target/` vào bản build |
| `frontend/vercel.json` | Vercel build frontend và chuyển `/api` sang Render |

---

## Bước 1. Backend trên Render

1. Vào https://render.com → **Get Started** → đăng nhập bằng **GitHub**.
2. **New +** → **Web Service** → chọn repo **THORS** (nếu không thấy: *Configure account* → cho Render đọc repo).
3. Điền:
   - **Name**: ví dụ `thors-backend` (địa chỉ sẽ là `https://thors-backend.onrender.com`, có thể kèm vài ký tự)
   - **Branch**: `main`
   - **Root Directory**: `backend`
   - **Runtime / Language**: `Docker`
   - **Region**: `Singapore` (gần Việt Nam và gần database Aiven)
   - **Instance Type**: `Free`
4. **Advanced** → **Secret Files** → **Add Secret File**:
   - **Filename**: `local.properties`
   - **Contents**: dán toàn bộ nội dung `backend/local.properties` trên máy bạn, **rồi sửa các dòng dưới đây** (thay `<ten>.vercel.app` bằng địa chỉ Vercel; chưa biết thì để tạm, làm xong Bước 2 quay lại sửa):
     ```properties
     thors.google.redirect-uri=https://<ten>.vercel.app/login/oauth2/code/google
     FACEBOOK_REDIRECT_URI=https://<ten>.vercel.app/login/oauth2/code/facebook
     thors.image-search.enabled=false
     ```
     Nếu file có `thors.auth.otp-secret=` để trống, điền một chuỗi ngẫu nhiên ≥ 32 ký tự (để trống thì mỗi lần Render khởi động lại, mã OTP đang chờ bị mất hiệu lực).
5. **Environment Variables** → **Add Environment Variable**:
   - `THORS_FRONTEND_URL` = `https://<ten>.vercel.app`
6. **Advanced** → **Health Check Path**: `/api/auth/csrf`
7. Bấm **Create Web Service**. Lần đầu build mất khoảng 5–10 phút. Xong khi log có dòng `Started ThorsApplication`.
8. Thử: mở `https://<ten-render>.onrender.com/api/auth/csrf` → thấy một đoạn JSON có `token` là backend chạy.

> **Lưu ý RAM:** gói Free chỉ có 512 MB. Dockerfile đã giới hạn bộ nhớ Java, nhưng nếu log báo `OutOfMemoryError`
> hoặc Render báo *"exceeded memory limit"* thì gói Free không đủ: dùng gói trả phí có ≥ 1 GB RAM, hoặc chuyển
> backend sang VPS (Oracle Cloud Always Free / Azure for Students) với cùng Dockerfile.

## Bước 2. Frontend trên Vercel

1. Mở `frontend/vercel.json`, thay **cả 3 chỗ** `THAY-BANG-DIA-CHI-RENDER.onrender.com` bằng địa chỉ Render ở Bước 1
   (ví dụ `thors-backend.onrender.com`, **không** có `/` ở cuối). Commit và push lên `main`.
2. Vào https://vercel.com → **Sign Up / Log In** bằng **GitHub**.
3. **Add New…** → **Project** → **Import** repo **THORS**.
4. **Root Directory**: bấm **Edit** → chọn `frontend`. Framework tự nhận **Vite**. Không cần biến môi trường.
5. **Deploy**. Khoảng 1–2 phút có địa chỉ dạng `https://<ten>.vercel.app`.
6. Nếu ở Bước 1 bạn để tạm địa chỉ Vercel: quay lại Render → **Environment** sửa `THORS_FRONTEND_URL`, và
   **Secret Files** sửa 2 dòng redirect, rồi **Manual Deploy** → **Deploy latest commit**.

## Bước 3. Đổi địa chỉ ở các dịch vụ bên ngoài

| Dịch vụ | Chỗ sửa | Giá trị mới |
|---|---|---|
| Google Cloud Console | OAuth Client → *Authorized redirect URIs* | `https://<ten>.vercel.app/login/oauth2/code/google` |
| Facebook Developers | Facebook Login → *Valid OAuth Redirect URIs* | `https://<ten>.vercel.app/login/oauth2/code/facebook` |
| Facebook Developers | Messenger → Webhooks → *Callback URL* | `https://<ten-render>.onrender.com/api/facebook/webhook` (Verify token như trong `local.properties`) |
| PayOS (my.payos.vn) | Kênh thanh toán → *Webhook URL* | `https://<ten-render>.onrender.com/api/payment/payos/webhook` |
| GHN (nếu dùng webhook) | Cấu hình webhook | `https://<ten-render>.onrender.com/api/ghn/webhook/<thors.ghn.webhook-secret>` |

Webhook trỏ **thẳng vào Render** (không qua Vercel). Mỗi dịch vụ chỉ có **một** địa chỉ webhook: đổi sang Render thì
backend chạy trên máy dev không nhận webhook nữa (GHN vẫn được cập nhật nhờ hỏi định kỳ 30 giây).

## Bước 4. Giữ backend luôn thức (Render Free ngủ sau ~15 phút không có truy cập)

1. Đăng ký https://uptimerobot.com (miễn phí).
2. **Add New Monitor** → *HTTP(s)* → URL `https://<ten-render>.onrender.com/api/auth/csrf` → *Interval* 5 phút.

Khi ngủ: lần mở đầu tiên chờ ~1 phút, webhook đến lúc đó có thể lỡ, GHN ngừng hỏi định kỳ.

## Cập nhật sau này

Push lên `main` → Render và Vercel **tự build lại**. Đổi cấu hình bí mật: sửa Secret File / biến môi trường trên Render
rồi *Manual Deploy*.

## Cần biết

- **Database dùng chung** với cả nhóm (Aiven): bản deploy đọc/ghi đúng dữ liệu mọi người đang thử. Nếu Aiven có
  bật danh sách IP được phép kết nối, phải cho phép Render (Render → *Connect* → *Outbound IPs*).
- **Tìm kiếm bằng ảnh** tắt trên Render Free (cần thêm ~700 MB RAM).
- **Không commit `local.properties`** hay dán mật khẩu vào `vercel.json` / Dockerfile; bí mật chỉ để trong Secret File
  của Render.
- Mỗi lần Render khởi động lại (deploy mới, ngủ dậy) mọi người bị **đăng xuất** (phiên lưu trong bộ nhớ).
- GHN và PayOS đang dùng tài khoản thử nghiệm; chạy thật với tiền thật phải đổi token thật.
