# Quy ước cấu trúc code THORS

Tài liệu này để cả nhóm đặt file **cùng một kiểu**, đọc module của người khác vẫn biết tìm ở đâu.
Code mới làm theo quy ước này; code cũ lệch thì chủ module tự sửa dần (xem bảng hiện trạng cuối trang).

Module mẫu đã đúng chuẩn để tham khảo: backend `product`, `category`, `facebook`, `tryon`;
frontend `features/category`, `features/facebook`, `features/promotion`.

---

## 1. Backend (`backend/src/main/java/com/thors/`)

```
com/thors/
├── ThorsApplication.java
├── common/          lỗi API dùng chung (ApiException, ApiErrors), tiện ích chung
├── config/          cấu hình toàn hệ thống (SecurityConfig, CloudinaryConfig, Settings...)
├── security/        filter, phiên đăng nhập (SessionAccess)
├── integration/     dịch vụ ngoài dùng chung nhiều module (otp...)
└── module/
    └── <tên-module>/            vd: product, order, facebook
        ├── controller/          @RestController: nhận request, gọi service, trả response
        ├── dto/                 record request / response (dữ liệu đi qua API)
        ├── entity/              record / class ánh xạ bảng DB (nếu có)
        ├── mapper/              chuyển entity <-> dto (nếu cần)
        ├── repository/          SQL (JdbcTemplate): chỉ đọc / ghi DB
        └── service/             nghiệp vụ, kiểm tra dữ liệu, @Transactional
```

### Vai trò từng lớp

| Lớp | Được làm | Không được làm |
|---|---|---|
| **controller** | Nhận tham số, gọi **service**, trả DTO; kiểm tra rỗng đơn giản | Viết SQL, gọi thẳng repository, chứa nghiệp vụ |
| **service** | Nghiệp vụ, phân quyền theo vai trò, kiểm tra dữ liệu, `@Transactional`, gọi nhiều repository | Viết SQL trực tiếp |
| **repository** | Câu SQL, map kết quả sang record | Nghiệp vụ, ném lỗi nghiệp vụ |
| **dto** | `record` request/response, đặt tên `XxxRequest`, `XxxResponse` | Logic |

Quy tắc chính:

- **Luôn có service**, kể cả module nhỏ: controller -> service -> repository.
  Ghi nhiều bảng trong một thao tác thì đặt `@Transactional` ở service để lỗi giữa chừng được rollback.
- **Body / kết quả API dùng `record` trong `dto/`**, không dùng `Map<String, Object>`.
  Ngoại lệ được phép: JSON do bên ngoài gửi tới có cấu trúc thay đổi (vd payload webhook Facebook).
- **Lỗi nghiệp vụ** ném `ApiException(status, "MA_LOI", "Thông báo tiếng Việt")`.
- **Thư mục phụ** chỉ thêm khi có nhóm class rõ ràng, đặt tên theo vai trò:
  `config/`, `provider/` (nhiều cách gọi dịch vụ ngoài), `delivery/` (GHN), `util/`.
- Một class một file. Không gom nhiều controller vào một file bằng class lồng nhau.

### Test (`backend/src/test/java/`)

- Test nằm **cùng package** với class được test: `module/tryon/service/TryOnPlan.java`
  -> `test/.../module/tryon/service/TryOnPlanTest.java`.
- Đổi constructor / bỏ hàm ở main thì **sửa test trong cùng commit**. Test không biên dịch được
  làm `mvn verify` của cả nhóm fail.
- Trước khi merge vào `main`: chạy `mvn verify` (máy yếu đặt `MAVEN_OPTS=-Xmx768m`).

---

## 2. Frontend (`frontend/src/`)

```
src/
├── components/      component dùng ở NHIỀU feature (DateInput, StatusCard, CategoryTreeSelect...)
├── layouts/         khung trang: AppHeader, ThorsLayout, navigation, crumbs
├── services/        gọi API dùng chung nhiều feature + http.js
├── routes/          khai báo route
├── themes/          theme MUI, pageType
└── features/
    └── <tên-feature>/           vd: category, facebook, order
        ├── XxxPage.jsx          trang (route trỏ vào): giữ state + xử lý sự kiện
        ├── components/          phần giao diện của trang: bảng, hộp thoại, panel...
        ├── hooks/               logic tách riêng, tên useXxx.js (polling, cuộn, đo kích thước...)
        ├── api.js               gọi API chỉ feature này dùng
        ├── constants.js         hằng số, nhãn, style (sx) dùng chung trong feature
        └── utils.js             hàm thuần (định dạng, tính toán), không dùng state
```

Quy tắc chính:

- **Trang chỉ giữ state và xử lý sự kiện**; phần JSX lớn (bảng, mỗi hộp thoại, mỗi panel) tách vào `components/`.
- **File quá ~800 dòng thì tách.** Mỗi component một file, tên file = tên component (PascalCase).
- **Gọi API:** chỉ feature mình dùng -> `features/<x>/api.js`; nhiều feature cùng dùng -> `src/services/`.
  Không gọi `fetch` / `api()` rải rác trong JSX.
- **Không copy component sang feature khác.** Cần dùng chung thì chuyển vào `src/components/`
  (hiện `CategoryTreeSelect` đang có 2 bản: `components/` và `features/warehouse/`).
- **Style / màu theo design system** (`features/shippingaddress/theme.js`, `themes/pageType`);
  không tạo thêm file `theme.js` riêng cho từng feature.
- Thư mục `src/layout/`, `src/menu-items/`, `src/api/menu.js` là code thừa của template Mantis, không dùng:
  **đừng thêm code vào đó** (layout thật nằm ở `src/layouts/`).
- Trước khi merge: `npx vite build` phải thành công.

---

## 3. Chung

- Comment tiếng Việt, giải thích **vì sao**; không xóa comment của người khác.
- Không commit `local.properties`, `.env`, file log `hs_err_pid*.log`, ảnh upload trong `data/`,
  `backend/classpath.txt` (đường dẫn máy cá nhân).
- Migration DB: file mới trong `database/migrations/` tên `YYYY-MM-DD_mo-ta.sql`, báo nhóm trước khi chạy lên DB chung.
- Đổi cấu trúc thư mục module của mình: báo nhóm để ai đang sửa file đó merge `main` trước, tránh conflict.

---

## 4. Hiện trạng (05/12/2026) và việc cần làm

| Module | Backend | Frontend | Việc cần làm |
|---|---|---|---|
| account | ✅ | ✅ | — |
| address | ✅ | (dùng chung) | — |
| auth | ✅ | ✅ | Sửa test `AuthServiceTest`, `AuthServiceUnitTest` (đang không biên dịch) |
| cart | ✅ | file phẳng | Nên chia `components/` |
| category | ✅ | ✅ | — |
| chat | ⚠️ 15 file phẳng | file phẳng | Chia `controller/ service/ repository/ dto/`; sửa test `ChatBot*`, `ChatRagUnitTest`, `ChatIntegrationTest` (thiếu `GeminiClient`) |
| dashboard | ⚠️ 2 file phẳng | (trong account) | Chia `controller/ service/` (+ `repository/` nếu tách SQL); sửa test `DashboardService*Test` (constructor mới) |
| facebook | ✅ | ✅ | — |
| fitting | ✅ | file phẳng | — |
| imagesearch | ✅ | file phẳng | — |
| notification | ✅ | file phẳng | — |
| order | ✅ | gần đúng | — |
| outfit | ✅ | file phẳng | — |
| payment | ✅ | — | — |
| product | ✅ | file phẳng, file lớn | Nên tách `ProductDetailPage`, `AddProductPage` vào `components/` |
| promotion | ✅ | ✅ | Bỏ `theme.js` riêng, dùng theme chung |
| returns | ✅ | file phẳng | — |
| sales | ✅ | ✅ | Bỏ `theme.js` riêng, dùng theme chung |
| shippingaddress | ✅ | ✅ | — |
| shop | ⚠️ thiếu `service/` | file phẳng | Thêm `service/` giữa controller và repository |
| tryon | ✅ | file phẳng | — |
| warehouse | ⚠️ 15 service, 1 dto | ⚠️ 34 file phẳng | Tách DTO khỏi `Map`; frontend chia `pages/ components/ hooks/`; gộp `CategoryTreeSelect` về `src/components/`; xem lại `FacebookOrderLedgerTest` đang fail |
| website | ⚠️ thiếu `service/`, file phẳng | file phẳng | Chia `controller/ service/ repository/` |
