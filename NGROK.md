# Mở THORS ra Internet bằng ngrok (chạy trên máy mình)

```
Khách → https://<ten>.ngrok-free.app ──→ ngrok ──→ máy bạn: frontend :3000 ──(/api)──→ backend :8080
```

Backend và frontend chạy **trên máy bạn như bình thường** (đủ mọi tính năng, kể cả tìm bằng ảnh); ngrok chỉ cho một
địa chỉ HTTPS công khai trỏ về máy bạn. Trang chỉ chạy khi máy bật, đang chạy backend + `start-ngrok.cmd`, có mạng.

## Làm một lần

1. **Đăng ký** https://ngrok.com → *Sign up* (có thể dùng tài khoản GitHub/Google).
2. **Cài ngrok**: mở PowerShell, chạy
   ```
   winget install ngrok.ngrok
   ```
   rồi **mở cửa sổ PowerShell mới**.
3. **Gắn tài khoản**: trên https://dashboard.ngrok.com → *Getting Started* → *Your Authtoken* → copy, rồi chạy
   ```
   ngrok config add-authtoken <authtoken-vua-copy>
   ```
4. **Lấy tên miền cố định miễn phí**: dashboard → *Domains* (hoặc *Universal Gateway → Domains*) → *+ New Domain* /
   *Create Domain*. Ghi lại tên dạng `abc-xyz.ngrok-free.app`.
5. **Sửa `backend/local.properties`** (thay `<ten>` bằng tên miền ở bước 4), thêm vào cuối file:
   ```properties
   thors.frontend-url=https://<ten>.ngrok-free.app
   thors.google.redirect-uri=https://<ten>.ngrok-free.app/login/oauth2/code/google
   FACEBOOK_REDIRECT_URI=https://<ten>.ngrok-free.app/login/oauth2/code/facebook
   ```
   Muốn quay về chạy chỉ trên localhost: xóa 3 dòng này.
6. **Đổi địa chỉ ở các dịch vụ bên ngoài** (giữ cả địa chỉ localhost cũ nếu dịch vụ cho nhiều địa chỉ):

   | Dịch vụ | Chỗ sửa | Giá trị |
   |---|---|---|
   | Google Cloud Console | OAuth Client → *Authorized redirect URIs* → thêm | `https://<ten>.ngrok-free.app/login/oauth2/code/google` |
   | Facebook Developers | Facebook Login → *Valid OAuth Redirect URIs* → thêm | `https://<ten>.ngrok-free.app/login/oauth2/code/facebook` |
   | Facebook Developers | Messenger → Webhooks → *Callback URL* | `https://<ten>.ngrok-free.app/api/facebook/webhook` |
   | PayOS (my.payos.vn) | Kênh thanh toán → *Webhook URL* | `https://<ten>.ngrok-free.app/api/payment/payos/webhook` |
   | GHN (nếu dùng webhook) | Cấu hình webhook | `https://<ten>.ngrok-free.app/api/ghn/webhook/<thors.ghn.webhook-secret>` |

   Mỗi dịch vụ chỉ có **một** địa chỉ webhook: trỏ về ngrok của bạn thì máy của bạn khác trong nhóm không nhận
   webhook nữa. GHN vẫn cập nhật nhờ hỏi định kỳ 30 giây.

## Mỗi lần chạy

1. Bật **backend** (IntelliJ hoặc `start-backend.cmd`). Đã sửa `local.properties` thì phải **chạy lại backend**.
2. Bấm đúp **`start-ngrok.cmd`** ở thư mục THORS (lần đầu nhập tên miền ngrok; các lần sau tự nhớ).
   - Nếu frontend đang chạy (`npm run dev`) thì dùng luôn; nếu chưa, script tự build và chạy bản đã build.
3. Mở `https://<ten>.ngrok-free.app`. Lần đầu ngrok hiện trang cảnh báo *"You are about to visit…"* → bấm
   **Visit Site** (gói miễn phí, mỗi trình duyệt một lần).
4. Tắt: đóng cửa sổ `start-ngrok.cmd`.

## Cần biết

- Muốn chạy lâu: tắt chế độ ngủ của máy (*Settings → System → Power → Screen and sleep → Never*) và cắm sạc.
- Gói miễn phí giới hạn dung lượng truyền mỗi tháng: đủ demo, không đủ cho nhiều khách thật.
- Database vẫn là database chung của nhóm trên Aiven.
- Không chia sẻ authtoken ngrok; nó nằm trong cấu hình ngrok trên máy bạn, không ở trong repo.
