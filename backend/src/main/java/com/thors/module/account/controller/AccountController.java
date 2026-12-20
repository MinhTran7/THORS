package com.thors.module.account.controller;

import com.thors.module.account.dto.AccountCreated;
import com.thors.module.account.dto.AccountRequests.*;
import com.thors.module.account.mapper.AccountMapper;
import com.thors.module.account.service.AccountMailService;
import com.thors.module.account.service.AccountService;
import com.thors.module.account.service.AuditLogService;
import com.thors.module.account.service.AvatarImageService;
import com.thors.security.SessionAccess;
import jakarta.validation.Valid;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

/**
 * API QUẢN LÝ TÀI KHOẢN /api/accounts/** (frontend: features/account/api.js).
 *   - /profile/**: hồ sơ của chính người đang đăng nhập (mọi vai trò).
 *   - Còn lại: Admin / Owner quản lý tài khoản (SecurityConfig chặn vai trò; AccountService kiểm tra thêm
 *     Owner chỉ được đụng tới STAFF / FAMILY_MEMBER do chính mình tạo).
 * Controller chỉ lấy người đang đăng nhập (SessionAccess.current) rồi chuyển việc cho service.
 */
@RestController
@RequestMapping("/api/accounts")
public class AccountController {
  private final AccountService service;
  private final AuditLogService audits;
  private final AvatarImageService avatars;
  private final SessionAccess sessions;
  private final AccountMailService mails;

  public AccountController(
      AccountService service,
      AuditLogService audits,
      AvatarImageService avatars,
      SessionAccess sessions,
      AccountMailService mails) {
    this.service = service;
    this.audits = audits;
    this.avatars = avatars;
    this.sessions = sessions;
    this.mails = mails;
  }

  // ----- Profile (mọi người dùng đã đăng nhập) -----

  /**
   * GET /api/accounts/profile — hồ sơ của người đang đăng nhập (ProfilePage).
   *
   * @return thông tin chi tiết tài khoản
   */
  @GetMapping("/profile")
  Object profile() {
    return service.profile(sessions.current());
  }

  /**
   * PATCH /api/accounts/profile — sửa họ tên, số điện thoại của chính mình (UpdateProfilePage).
   *
   * @param r { fullName, phone } — phone để trống = giữ nguyên
   * @return hồ sơ sau khi sửa
   */
  @PatchMapping("/profile")
  Object updateProfile(@Valid @RequestBody UpdateProfile r) {
    return service.updateProfile(sessions.current(), r);
  }

  /**
   * PUT /api/accounts/profile/avatar (multipart, field "file"): gọi khi người dùng bấm Lưu. Đẩy ảnh lên
   * Cloudinary, đặt làm avatar, xóa ảnh cũ; trả về hồ sơ mới.
   */
  @PutMapping(value = "/profile/avatar", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  Object replaceAvatar(@RequestPart("file") MultipartFile file) {
    return avatars.replace(sessions.current(), file);
  }

  /** DELETE /api/accounts/profile/avatar: gỡ avatar và xóa ảnh trên Cloudinary; trả về hồ sơ mới. */
  @DeleteMapping("/profile/avatar")
  Object removeAvatar() {
    return avatars.remove(sessions.current());
  }

  /**
   * POST /api/accounts/profile/phone — thêm số điện thoại khi tài khoản chưa có (giữ cho giao diện cũ).
   *
   * @param r { phone }
   * @return tài khoản sau khi thêm
   */
  @PostMapping("/profile/phone")
  Object phone(@Valid @RequestBody Phone r) {
    return AccountMapper.view(service.phone(sessions.current(), r.phone()));
  }

  /**
   * GET /api/accounts/profile/activity — lần đăng nhập gần nhất và các hoạt động gần đây của chính mình.
   *
   * @param limit số hoạt động tối đa (mặc định 8)
   * @return danh sách hoạt động
   */
  @GetMapping("/profile/activity")
  Object activity(@RequestParam(defaultValue = "8") int limit) {
    return audits.mine(sessions.current(), limit);
  }

  // ----- Owner / Admin -----

  /**
   * GET /api/accounts?q=&role=&status=&page=0&size=20 — danh sách tài khoản (AccountListPage, FamilyListPage).
   * Admin thấy mọi tài khoản; Owner chỉ thấy STAFF / FAMILY_MEMBER do mình tạo.
   *
   * @param q      từ khóa tìm theo tên / email / số điện thoại
   * @param role   lọc vai trò
   * @param status lọc trạng thái
   * @param page   trang (từ 0)
   * @param size   số dòng mỗi trang (1–100)
   * @return một trang tài khoản
   */
  @GetMapping
  Object list(
          @RequestParam(required = false) String q,
          @RequestParam(required = false) String role,
          @RequestParam(required = false) String status,
          @RequestParam(defaultValue = "0") int page,
          @RequestParam(defaultValue = "20") int size) {
    return service.list(sessions.current(), q, role, status, page, size);
  }

  /**
   * GET /api/accounts/summary — số tài khoản theo trạng thái / vai trò cho các thẻ thống kê.
   *
   * @return số liệu tổng hợp (cùng phạm vi với danh sách)
   */
  @GetMapping("/summary")
  Object summary() {
    return service.summary(sessions.current());
  }

  /**
   * GET /api/accounts/password-reset-requests — Admin xem các yêu cầu đặt lại mật khẩu của chủ cửa hàng chưa xử lý.
   *
   * @return danh sách yêu cầu
   */
  @GetMapping("/password-reset-requests")
  Object resetRequests() {
    return service.resetRequests(sessions.current());
  }

  /**
   * GET /api/accounts/{id} — chi tiết một tài khoản (FamilyDetailPage, trang quản lý tài khoản).
   *
   * @param id id tài khoản
   * @return thông tin chi tiết
   * @throws ApiException 404 không có; 403 Owner xem tài khoản không do mình tạo
   */
  @GetMapping("/{id}")
  Object detail(@PathVariable int id) {
    return service.detail(sessions.current(), id);
  }

  /**
   * POST /api/accounts — tạo tài khoản (Admin tạo OWNER; Owner tạo FAMILY_MEMBER / STAFF).
   * Tạo xong mới gửi email báo: service.create() có @Transactional nên khi trả về thì tài khoản đã lưu.
   * Gửi mail lỗi không làm mất tài khoản; mailSent = false để giao diện nhắc người tạo tự báo.
   *
   * @param r thông tin tài khoản mới + mật khẩu ban đầu
   * @return { account, mailSent }
   */
  @PostMapping
  Object create(@Valid @RequestBody Create r) {
    var created = service.create(sessions.current(), r);
    boolean mailSent = mails.sendAccountCreated(created, r.password());
    return new AccountCreated(AccountMapper.view(created), mailSent);
  }

  /**
   * PATCH /api/accounts/{id} — Admin sửa họ tên / trạng thái tài khoản (Owner không được sửa).
   *
   * @param id id tài khoản
   * @param r  { fullName, status }
   * @return tài khoản sau khi sửa
   */
  @PatchMapping("/{id}")
  Object edit(@PathVariable int id, @Valid @RequestBody Edit r) {
    return AccountMapper.view(service.edit(sessions.current(), id, r));
  }

  /**
   * PATCH /api/accounts/{id}/status — đổi trạng thái: ACTIVE, DISABLED (Owner / Admin), LOCKED (chỉ Admin).
   *
   * @param id id tài khoản
   * @param r  { status }
   * @return tài khoản sau khi đổi
   */
  @PatchMapping("/{id}/status")
  Object status(@PathVariable int id, @Valid @RequestBody StatusChange r) {
    return AccountMapper.view(service.changeStatus(sessions.current(), id, r.status()));
  }

  /**
   * POST /api/accounts/{id}/lock — Admin khóa tài khoản (không đăng nhập được tới khi mở khóa).
   *
   * @param id id tài khoản
   * @return tài khoản sau khi khóa
   */
  @PostMapping("/{id}/lock")
  Object lock(@PathVariable int id) {
    return AccountMapper.view(service.lock(sessions.current(), id));
  }

  /**
   * POST /api/accounts/{id}/unlock — Admin mở khóa tài khoản đang LOCKED.
   *
   * @param id id tài khoản
   * @return tài khoản sau khi mở khóa
   */
  @PostMapping("/{id}/unlock")
  Object unlock(@PathVariable int id) {
    return AccountMapper.view(service.unlock(sessions.current(), id));
  }

  /**
   * POST /api/accounts/{id}/reset-password — đặt lại mật khẩu thay người dùng
   * (Admin cho Owner đã gửi yêu cầu; Owner cho thành viên do mình tạo). Người dùng bị đăng xuất mọi nơi.
   *
   * @param id id tài khoản
   * @param r  { password, confirmPassword }
   * @return { message }
   */
  @PostMapping("/{id}/reset-password")
  Object reset(@PathVariable int id, @Valid @RequestBody Password r) {
    service.resetByManager(sessions.current(), id, r);
    return Map.of("message", "Đã đặt lại mật khẩu. Người dùng cần đăng nhập lại bằng mật khẩu mới.");
  }
}