# THORS Authentication — database hiện tại, 29 bảng

Bản 0.2.0 dành cho file `thors_mysql84_init (2).sql` bạn đã gửi. Database tên **thors**. Backend chỉ dùng `user`, `role`, `audit_log` đang có. Không tạo/thêm/sửa bảng, cột, view, trigger; không chạy migration hoặc SQL khởi tạo khi mở ứng dụng.

## Chạy trên Windows

1. Giải nén ZIP sang thư mục mới. Dùng source và JAR trong bản này cùng nhau.
2. Mở **backend/local.properties**. Điền mật khẩu Aiven ngay sau `spring.datasource.password=`. Host, port 10006, db thors và user avnadmin đã điền theo thông tin của bạn. Không thêm dấu ngoặc kép, dấu nháy hoặc `${...}`. Nếu đã đổi thông tin Aiven, sửa đúng ba dòng datasource trong file này.
3. Cấu hình ít nhất một kênh OTP theo **docs/CONFIGURATION.md**. Email/SMS/Google cần thông tin dịch vụ thật của bạn; gói này không chứa mật khẩu hay credential của bạn.
4. Cài Java 17 trở lên, Node.js 22.12 trở lên. Bấm **start-backend.cmd**, rồi **start-frontend.cmd**. JAR đã build sẵn; không cần Maven để chạy JAR. Frontend tự `npm ci` lần đầu, cần Internet.
5. Mở **http://localhost:3000**. Giữ hai cửa sổ chạy ứng dụng mở.

Với IntelliJ: mở `backend/pom.xml`, chạy `ThorsApplication`, working directory là thư mục **backend** hoặc **THORS**. Spring tự đọc cùng `backend/local.properties`; không cần khai báo thủ công biến môi trường. Không mở source/JAR cũ nữa.

Linux/macOS: `bash scripts/start-backend.sh` và `bash scripts/start-frontend.sh` trong hai terminal. Build lại sau khi sửa Java: `cd backend`, `mvn clean package`, rồi chạy JAR mới.

## Các luồng đã triển khai

- Customer đăng ký họ tên/email/phone/mật khẩu/xác nhận, xác minh email hoặc SMS trước khi dùng.
- Đăng nhập bằng email hoặc số điện thoại. Nhận được cả định dạng số Việt Nam cũ, không tự sửa dữ liệu đang có. Số đã trùng giữa nhiều tài khoản: yêu cầu đăng nhập bằng email.
- OTP 6 số: 5 phút, tối đa 5 lần sai, gửi lại sau 60 giây, tối đa 10 lần/giờ/tài khoản; một mã đang hoạt động cho mỗi tài khoản.
- Quên/đổi mật khẩu, xác minh thêm liên hệ, logout, thu hồi phiên sau đổi mật khẩu hoặc đổi trạng thái qua backend.
- Google tạo Customer không bắt buộc phone; tài khoản có email trùng phải đăng nhập mật khẩu và liên kết từ hồ sơ. Google đã liên kết giữ nguyên vai trò và kiểm tra trạng thái tài khoản.
- Admin tạo Owner; Owner tạo/quản lý Staff và Family Member do mình tạo. Tài khoản nội bộ mới hoặc được quản lý đặt lại mật khẩu đều cần OTP để kích hoạt.
- Cookie HttpOnly, CSRF, bảo vệ route và đường dẫn quay lại nội bộ.

## Database và dữ liệu hiện có

**Không chạy lại `docs/database/thors_mysql84_init.sql` trên database của bạn.** Đây chỉ là bản sao nguyên file SQL để đối chiếu, không phải bước cài Authentication.

Không có các cột `google_subject`, `auth_version`, `created_by`, và không có bảng `verification_code` trong schema hiện tại. Backend mới không truy vấn chúng. OTP dùng các cột `verification_*` trong user. Google, người tạo tài khoản và thu hồi phiên được tra từ lịch sử audit_log có sẵn. **Không xóa log Authentication** nếu muốn giữ liên kết Google, quyền Owner và dấu thu hồi phiên. Chi tiết trong docs/AUTHENTICATION_FLOW.md.

Không tạo tài khoản mẫu khi chạy. Nếu đã có Admin, đăng nhập bằng tài khoản đó. Nếu database chưa có Admin, bật bootstrap theo docs/CONFIGURATION.md một lần; Admin vẫn phải OTP, rồi tắt bootstrap.

Tài khoản cũ phải có password_hash BCrypt để đăng nhập bằng mật khẩu; hệ thống không chuyển mật khẩu thường sang hash và không tự kích hoạt tài khoản cũ. Staff/Family cũ thiếu lịch sử người tạo vẫn có thể đăng nhập nếu ACTIVE, nhưng Owner không tự được gán quyền quản lý họ; Admin quản lý theo role.

## Kiểm thử

`cd backend` → `mvn test` chạy trên database H2 riêng cho test. Không trỏ profile test vào database Aiven đang dùng vì test xóa tài khoản/nhật ký trong database kiểm thử. Kết quả kiểm thử MySQL 8.4 và trình duyệt ghi ở docs/VERIFICATION.md.

Frontend `npm run build`; các trang dùng Mantis/MUI, Formik, React Router. Đây là module Authentication; trang workspace là điểm vào sau đăng nhập, chưa triển khai nghiệp vụ bán hàng/kho.

## Module Nhập hàng & Kho — quy tắc Owner / Family

Cập nhật: 12/12/2026. Ghi lại các quy tắc đã chốt cho module Nhập hàng (Đặt hàng nhập, Phiếu nhập hàng,
Trả hàng NCC, Nhà cung cấp) và Kho hàng. Chat / người sau đọc phần này trước khi sửa các trang trên.

### 1. Nguyên tắc chung

- **Hai vai trò tách riêng:** Chủ cửa hàng (OWNER) và Người nhà (FAMILY_MEMBER). Không để nhãn, nút
  hay dữ liệu riêng của bên này hiện sang bên kia.
- **Nháp là việc riêng của bên lập:**
  - Nháp của chủ cửa hàng → người nhà không thấy.
  - Nháp chưa gửi của người nhà → chủ cửa hàng không thấy.
  - Ẩn hoàn toàn: không hiện trong danh sách, không tính vào số đếm tab, mở bằng link `?id=` báo
    "Không tìm thấy", không sao chép được.
  - Người nhà với nhau vẫn thấy nháp của nhau (chỉ tách owner / family).
- **Phiếu của ai người đó quản lý:** chủ cửa hàng không cần thấy phiếu trả của người nhà đã bị hủy.
- **Người nhà không tự xác nhận:** mọi việc làm thay đổi kho / tiền đều do chủ cửa hàng bấm xác nhận.
  Người nhà chỉ lập phiếu và "Gửi chủ cửa hàng".
- **Nút phải bấm được ngay:** thiếu thông tin (vd. lý do) thì hỏi ngay trong hộp thoại hoặc nhảy tới ô
  cần nhập, không làm mờ nút bắt người dùng tự đi tìm.
- **Chữ trên giao diện:** tiếng Việt dễ hiểu, nói rõ đã làm gì / đang chờ gì.

### 2. Bảng tên trạng thái (theo người xem)

| Trang | Tình huống | Người nhà thấy | Chủ cửa hàng thấy |
|---|---|---|---|
| Đặt hàng nhập | Chủ cửa hàng tự lập, nháp | (không thấy) | Nháp |
| Đặt hàng nhập | Người nhà lập, chưa gửi | Nháp - chưa gửi | (không thấy) |
| Đặt hàng nhập | Người nhà đã gửi | Nháp - đã gửi | Family đặt - chờ xác nhận |
| Đặt hàng nhập | Đã chốt với NCC | Đã đặt hàng | Đã đặt hàng |
| Phiếu nhập | Người nhà chưa gửi | Nháp - chưa gửi | (không thấy) |
| Phiếu nhập | Người nhà đã kiểm số lượng, gửi | Đã kiểm - chờ chủ xác nhận | Family đã kiểm - chờ xác nhận |
| Phiếu nhập | Người nhà đã xếp kệ, gửi | Nhập kho | Xác nhận nhập hàng - family gửi |
| Phiếu nhập | Đã nhập kho xong | Hoàn tất | Hoàn tất |
| Trả hàng NCC | Chủ cửa hàng tự lập, nháp | (không thấy) | Nháp |
| Trả hàng NCC | Người nhà lập, chưa gửi | Nháp - chưa gửi | (không thấy) |
| Trả hàng NCC | Người nhà đã gửi duyệt | Nháp - đã gửi | Family trả hàng - chờ duyệt |
| Trả hàng NCC | Người nhà lập, chủ cửa hàng hủy | Chủ cửa hàng đã hủy | (không thấy) |
| Kiểm kê | Chủ cửa hàng tự lập, nháp | (không thấy) | Nháp |
| Kiểm kê | Người nhà lập, chưa gửi | Nháp - chưa gửi | (không thấy) |
| Kiểm kê | Người nhà đã gửi | Nháp - đã gửi | Family kiểm kê - chờ xác nhận |
| Kiểm kê | Phiếu đã hủy | chỉ bên lập phiếu thấy | chỉ bên lập phiếu thấy |

Các phiếu "đã gửi" vẫn nằm trong **tab Nháp** (không có tab Chờ duyệt / Chờ xác nhận riêng).

### 3. Đặt hàng nhập

1. Người nhà lập phiếu → "Lưu phiếu nháp" hoặc "Gửi chủ cửa hàng".
2. Chủ cửa hàng mở phiếu "Family đặt - chờ xác nhận" → sửa nếu cần → "Xác nhận đặt hàng".
3. Cả hai bên đều có nút **"Sao chép thành phiếu nháp"**; phiếu mới là nháp riêng của người bấm.

### 4. Phiếu nhập hàng

1. Người nhà nhận hàng: form chỉ có nút **"Gửi chủ cửa hàng"** (không có lưu nháp).
2. Bước kiểm hàng (quét tem): nút của người nhà là **"Xếp hàng lên kệ"** (chủ cửa hàng: "Xác nhận nhập kho").
3. Người nhà chọn kệ / Khu tạm giống chủ cửa hàng → bấm **"Gửi chủ cửa hàng"**. Kho và kệ chưa đổi.
4. Chủ cửa hàng mở phiếu "Xác nhận nhập hàng - family gửi" → kệ người nhà chọn được điền sẵn → xác nhận
   thì hàng mới lên kệ, tồn mới tăng.
5. Danh sách phiếu nhập không có nút "Hủy phiếu" bên ngoài; hủy trong chi tiết phiếu.

### 5. Trả hàng nhà cung cấp

- **Bỏ bước "Chờ xuất trả".** Luồng: Nháp → chủ cửa hàng bấm "Xác nhận và xuất trả" (phiếu người nhà:
  "Duyệt và xuất trả") → tồn giảm ngay → Chờ NCC trả tiền → NCC trả một phần → Hoàn tất.
- Người nhà: form có "Lưu phiếu nháp" và "Gửi chủ cửa hàng duyệt".
- Lý do trả hàng: nháp không bắt buộc; khi gửi / xác nhận mà thiếu thì form tự cuộn tới ô lý do, bôi
  đỏ; trong chi tiết phiếu thì hộp thoại xác nhận / gửi duyệt hỏi lý do ngay.
- **Chỉ có "Hủy phiếu", không có "Từ chối".** Hủy phiếu trả **không cần lý do**.
- Chi tiết phiếu có 2 tab: **Thông tin phiếu** và **Lịch sử** (lịch sử thao tác + lịch sử kho).
- Tab danh sách: Tất cả, Nháp, Chờ NCC trả tiền, NCC trả một phần, Hoàn tất, Đã hủy.

### 6. Nhà cung cấp

- Bấm một NCC → hộp thoại lịch sử **chỉ hiện phiếu của tab đang mở**:
  tab Nhập hàng = phiếu đặt + phiếu nhập; tab Trả hàng = phiếu trả.
- Cột Trạng thái dùng **cùng tên với 3 trang trên**, theo người đang xem (hàm `docStatusLabel`).

### 7. Kho hàng

- **Chỉ chủ cửa hàng sửa bố cục kho** (thêm / sửa / xóa kệ, tầng, Khu tạm, chuyển hàng giữa tầng).
  Nút "Sửa bố cục kho" chỉ hiện cho chủ cửa hàng; backend chặn bằng `policy.owner`.
- Người nhà được xem sơ đồ và chọn kệ khi xếp hàng nhập (chỉ ghi khi chủ cửa hàng xác nhận).

### 7b. Kiểm kê

- Như "cân bằng kho" ở các phần mềm khác: chủ cửa hàng xác nhận thì tồn = số đếm. Lý do chỉ để ghi nhận
  (dư: Thừa chưa rõ nguồn gốc / Tìm lại hàng đã báo mất; thiếu: Sai lệch trước đây / Hư hỏng / Thất lạc - mất).
- Người nhà: "Lưu nháp" và "Gửi chủ cửa hàng". Chủ cửa hàng: "Lưu nháp" và "Xác nhận kiểm kê".
- **Chỉ có "Hủy phiếu", không có "Từ chối"** (phiếu từ chối cũ hiện là Đã hủy). Hủy **không cần lý do**.
- Tab danh sách: Tất cả, Nháp (gồm phiếu đã gửi), Đã xác nhận, Đã hủy.

### 7c. Vị trí kho (xếp / chuyển / sửa mô tả - ảnh)

- Hàng đã tăng tồn chỉ nằm ở **kệ chính (Kho cửa hàng)** hoặc **Khu tạm**; nhập hàng phải xếp vào 1 trong 2 khu đó.
- **Khu tạm = chưa xếp lên kệ.** Chỉ kệ chính mới tính là đã xếp (ô "Mặt hàng chưa xếp lên kệ", Tồn kho "Chưa xếp kệ").
- Bấm ô đó: danh sách hàng đang ở Khu tạm, chọn một dòng để đưa lên kệ chính. Ô Khu tạm có hàng hiện "Chờ lên kệ".

- Chủ cửa hàng làm thì có hiệu lực ngay.
- Người nhà làm thì chỉ là **yêu cầu**: kho chưa đổi cho tới khi chủ cửa hàng bấm "Xác nhận". Chủ cửa hàng nhận thông báo.
- Yêu cầu nằm ngay trên dòng `product_location` (cột `pending_*`, migration `2026-12-12_location_family_request.sql`); mỗi dòng tối đa một yêu cầu.
- Chủ cửa hàng thấy ô "Yêu cầu chờ duyệt", tầng có yêu cầu hiện "Chờ duyệt" trên sơ đồ; bấm "Xác nhận" hoặc "Hủy" (không cần lý do).
- Người gửi tự "Hủy yêu cầu" được. Xác nhận / hủy đều báo lại cho người gửi.

### 8. Vị trí code chính

| Việc | File |
|---|---|
| Ẩn nháp của bên kia (`hiddenDraft`) | `backend/.../warehouse/service/WarehouseOrders.java` |
| Lọc danh sách phiếu, hủy phiếu, sao chép | `backend/.../warehouse/service/WarehouseDocuments.java` |
| Người nhà gửi xếp kệ (RECEIVE_REQUEST) | `backend/.../warehouse/service/WarehouseReceiving.java` |
| Tên trạng thái: `draftLabel`, `returnDraftLabel`, `docStatusLabel`, `returnStage` | `frontend/src/features/warehouse/model.js` |
| Danh sách / chi tiết phiếu nhập & trả | `frontend/src/features/warehouse/DocumentsPage.jsx` |
| Form phiếu nhập / trả | `frontend/src/features/warehouse/DocumentForm.jsx` |
| Hộp thoại xuất trả (hỏi lý do) | `frontend/src/features/warehouse/ReturnDispatchDialog.jsx` |
| Đặt hàng nhập | `OrdersPage.jsx`, `OrderDetail.jsx` |
| Kiểm hàng / xếp kệ | `ReceiptCheck.jsx`, `ReceivePlacement.jsx`, `LocationsPage.jsx` |
| Nhà cung cấp | `SuppliersPage.jsx` |

Backend không có devtools: sửa Java xong phải chạy lại `mvn -q spring-boot:run -Dmaven.test.skip=true`
trong `backend/`. Frontend (Vite, cổng 3000) tự cập nhật; tab mở từ trước khi chạy lại frontend cần Ctrl+Shift+R.

### 9. Việc còn mở

- Đặt hàng nhập và Phiếu nhập: chủ cửa hàng vẫn thấy phiếu đã hủy của người nhà (Trả hàng NCC đã ẩn).
- Hủy phiếu đặt / phiếu nhập và đóng đơn đặt vẫn bắt nhập lý do.
- Form đặt hàng của người nhà vẫn có "Lưu phiếu nháp".
- Tách tab Lịch sử mới làm cho phiếu trả; phiếu nhập / phiếu đặt chưa có.
