package com.thors.module.auth.service;

import com.thors.common.*;
import com.thors.module.account.entity.Account;
import com.thors.module.account.repository.AccountRepository;
import com.thors.module.account.repository.PasswordChangeRequirementRepository;
import com.thors.module.auth.dto.AuthRequests.*;
import com.thors.module.auth.entity.PendingRegistration;
import com.thors.module.auth.repository.OtpRepository;
import com.thors.module.notification.service.NotificationPublisher;
import com.thors.module.notification.service.NotificationTypes;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * NGHIỆP VỤ XÁC THỰC: các quy tắc về mật khẩu và tài khoản. AuthController gọi vào đây;
 * lớp này không biết gì về request / phiên, chỉ làm việc với dữ liệu và DB.
 *
 * Các việc:
 *   - startRegistration / completeRegistration : đăng ký 2 bước (kiểm tra → nhập đúng OTP mới tạo tài khoản)
 *   - authenticate                             : kiểm tra email + mật khẩu khi đăng nhập
 *   - reset                                    : đặt lại mật khẩu sau khi quên (đã qua OTP)
 *   - change                                   : đổi mật khẩu khi đang đăng nhập
 *   - confirm                                  : kiểm tra mật khẩu mới hợp lệ và khớp ô xác nhận
 *
 * Đổi / đặt lại mật khẩu đều: mã hóa mật khẩu mới (BCrypt), hủy mã OTP cũ, ghi audit_log
 * và gửi thông báo bảo mật. Ghi mật khẩu mới làm phiên cũ hết hiệu lực trên mọi thiết bị
 * (AccountRepository.password ghi PASSWORD_INVALIDATE).
 */
@Service
public class AuthService {
  private final AccountRepository users;
  private final PasswordEncoder passwords;
  private final OtpRepository codes;
  private final OtpService otp;
  private final NotificationPublisher notices;
  private final PasswordChangeRequirementRepository passwordChanges;
  private final String dummy;

  public AuthService(
          AccountRepository users,
          PasswordEncoder passwords,
          OtpRepository codes,
          OtpService otp,
          NotificationPublisher notices,
          PasswordChangeRequirementRepository passwordChanges) {
    this.users = users;
    this.passwords = passwords;
    this.codes = codes;
    this.otp = otp;
    this.notices = notices;
    this.passwordChanges = passwordChanges;
    this.dummy = passwords.encode(java.util.UUID.randomUUID().toString());
  }

  /**
   * ĐĂNG KÝ bước 1: kiểm tra dữ liệu và email chưa có tài khoản. CHƯA ghi gì vào DB —
   * thông tin giữ trong PendingRegistration (AuthController cất vào session rồi gửi OTP).
   *
   * @param r { fullName, identifier (email), password, confirmPassword }
   * @return thông tin đăng ký đã chuẩn hóa (họ tên gọn, email chữ thường, mật khẩu đã mã hóa)
   * @throws ApiException 400 mật khẩu sai luật / không khớp / email sai dạng; 503 DELIVERY_NOT_CONFIGURED
   *                      chưa cấu hình gửi email; 409 EMAIL_IN_USE email đã có tài khoản đã xác minh
   */
  public PendingRegistration startRegistration(Register r) {
    confirm(r.password(), r.confirmPassword());
    String email = ContactNormalizer.newEmail(r.identifier());
    String name = ContactNormalizer.personName(r.fullName());
    otp.requireAvailable("EMAIL");
    var found = users.byIdentifier(email);
    // Tài khoản cũ còn CHƯA xác minh thì vẫn cho đăng ký lại (xem completeRegistration)
    if (found.isPresent() && !found.get().pending())
      throw new ApiException(409, "EMAIL_IN_USE", "Email đã được sử dụng.");
    return new PendingRegistration(name, email, passwords.encode(r.password()));
  }

  /**
   * ĐĂNG KÝ bước 2 — chỉ gọi khi đã nhập ĐÚNG OTP: lúc này mới tạo tài khoản trong DB,
   * đã xác minh email và hoạt động ngay (ACTIVE).
   * Khóa bảng định danh (lockIdentityRegistry) để hai người đăng ký cùng email cùng lúc không tạo trùng.
   *
   * @param p thông tin đăng ký lấy từ phiên (đã qua bước 1)
   * @return tài khoản vừa tạo (vai trò CUSTOMER) hoặc tài khoản cũ chưa xác minh vừa được kích hoạt
   * @throws ApiException 409 EMAIL_IN_USE nếu trong lúc chờ OTP đã có người đăng ký xong email này
   */
  @Transactional
  public Account completeRegistration(PendingRegistration p) {
    users.lockIdentityRegistry();
    var found = users.byIdentifier(p.email);
    if (found.isPresent()) {
      var a = found.get();
      // Có người vừa đăng ký xong email này trong lúc chờ OTP
      if (!a.pending()) throw new ApiException(409, "EMAIL_IN_USE", "Email đã được sử dụng.");
      // Tài khoản cũ chưa từng xác minh (tạo từ trước khi đổi luồng): chủ email đã chứng minh qua OTP
      // → ghi đè họ tên + mật khẩu theo lần đăng ký này rồi kích hoạt.
      users.name(a.id(), p.name);
      users.password(a.id(), p.passwordHash, true);
      users.verify(a.id(), "EMAIL", true);
      users.audit(a.id(), "ACCOUNT_VERIFIED", a.id(), "EMAIL");
      return a;
    }
    var a = users.create("CUSTOMER", p.name, p.passwordHash, p.email, null, "ACTIVE", null, null, true);
    users.audit(a.id(), "ACCOUNT_VERIFIED", a.id(), "EMAIL");
    return a;
  }

  /**
   * KIỂM TRA ĐĂNG NHẬP bằng email + mật khẩu (gọi từ AuthController.login và AuthController.activation).
   * Trả Account nếu được phép đăng nhập; không thì ném ApiException:
   *   - 400 EMAIL           : email sai dạng (ContactNormalizer.email)
   *   - 401 CREDENTIALS     : không có tài khoản hoặc sai mật khẩu (cùng một câu, để không lộ email nào có tài khoản)
   *   - 429 LOGIN_COOLDOWN  : mật khẩu ĐÚNG nhưng đang bị khóa 15 phút do sai 5 lần liên tiếp
   *   - 403 ACCOUNT_BLOCKED : mật khẩu ĐÚNG nhưng tài khoản bị khóa / vô hiệu hóa
   * noRollbackFor = ApiException: khi ném lỗi, các dòng audit_log đã ghi (LOGIN_FAILURE, LOGIN_LOCK) VẪN được lưu.
   *
   * @param identifier email người dùng nhập
   * @param password   mật khẩu người dùng nhập
   * @return tài khoản được phép đăng nhập (có thể đang chờ xác minh — AuthController tự xử lý trường hợp đó)
   */
  @Transactional(noRollbackFor = ApiException.class)
  public Account authenticate(String identifier, String password) {
    // Kiểm tra + chuẩn hóa email (bỏ khoảng trắng, chữ thường), rồi tìm tài khoản: SELECT user WHERE email = ?
    var a = users.byIdentifier(ContactNormalizer.email(identifier));
    // Khóa dòng user (SELECT ... FOR UPDATE) để 2 lần đăng nhập cùng lúc không đếm sai số lần sai
    if (a.isPresent()) a = java.util.Optional.of(users.lock(a.get().id()));
    // Không có tài khoản thì vẫn so với một hash giả (dummy) để thời gian trả lời như nhau,
    // kẻ dò không đoán được email nào có tài khoản qua tốc độ phản hồi
    String hash = a.map(Account::passwordHash).orElse(dummy);
    // So mật khẩu bằng BCrypt. Hash bắt đầu bằng "!" = tài khoản không có mật khẩu (vd tạo bằng Google) → luôn sai
    boolean correct =
            passwords.matches(password == null ? "" : password, hash.startsWith("!") ? dummy : hash);
    // Đang bị khóa 15 phút không? (đọc audit_log, xem OtpRepository.loginCoolingDown)
    boolean coolingDown = a.isPresent() && codes.loginCoolingDown(a.get().id());
    // SAI: không có tài khoản / không có mật khẩu / sai mật khẩu
    if (a.isEmpty() || hash.startsWith("!") || !correct) {
      // Ghi lần sai (đủ 5 lần liên tiếp thì ghi thêm LOGIN_LOCK). Đang khóa thì không đếm thêm.
      if (a.isPresent() && !coolingDown) codes.loginFailure(a.get().id());
      // Identical error for missing accounts, incorrect passwords and blocked guessing.
      throw new ApiException(401, "CREDENTIALS", "Email hoặc mật khẩu không đúng. Nếu đã sai 5 lần liên tiếp, vui lòng đợi 15 phút.");
    }
    // ĐÚNG mật khẩu nhưng đang trong 15 phút bị khóa
    if (coolingDown)
      throw new ApiException(429, "LOGIN_COOLDOWN", "Đã nhập sai mật khẩu 5 lần. Vui lòng đợi hết 15 phút kể từ lần sai thứ 5.");
    var account = a.get();
    // ĐÚNG mật khẩu nhưng tài khoản bị khóa / vô hiệu hóa. Tài khoản chờ xác minh (pending) vẫn đi tiếp,
    // AuthController sẽ trả verificationRequired cho nó.
    if (!account.active() && !account.pending())
      throw new ApiException(403, "ACCOUNT_BLOCKED", "Tài khoản đã bị khóa hoặc vô hiệu hóa.");
    // Thành công: ghi LOGIN_SUCCESS (dòng này cũng "xóa" chuỗi sai liên tiếp vì loginFailure đếm tới khi gặp nó)
    codes.loginSuccess(account.id());
    return account;
  }

  /**
   * ĐẶT LẠI MẬT KHẨU sau khi quên (gọi từ AuthController.reset, khi đã nhập đúng OTP).
   * Kiểm tra mật khẩu mới → mã hóa và lưu → hủy mã OTP cũ → ghi audit PASSWORD_RESET → gửi thông báo.
   * Ghi mật khẩu mới làm mọi phiên đăng nhập cũ của tài khoản hết hiệu lực.
   *
   * @param user         id tài khoản
   * @param version      authVersion lúc nhập đúng OTP; khác hiện tại (mật khẩu / trạng thái đã đổi) thì từ chối
   * @param password     mật khẩu mới
   * @param confirmation ô xác nhận mật khẩu mới
   * @throws ApiException 400 RESET_INVALID nếu tài khoản bị khóa, là Admin, hoặc yêu cầu đã cũ;
   *                      400 lỗi luật mật khẩu / không khớp (confirm)
   */
  @Transactional
  public void reset(int user, long version, String password, String confirmation) {
    confirm(password, confirmation);
    var a = users.lock(user);
    if (!a.active() || a.authVersion() != version || "ADMIN".equals(a.role()))
      throw new ApiException(400, "RESET_INVALID", "Yêu cầu đặt lại mật khẩu không còn hiệu lực.");
    users.password(user, passwords.encode(password), false);
    codes.invalidateAll(user);
    users.audit(user, "PASSWORD_RESET", user, "Password replaced; sessions revoked");
    notices.toUser(
            user,
            NotificationTypes.ACCOUNT_SECURITY,
            "Mật khẩu đã được đặt lại",
            "Mật khẩu của bạn vừa được đặt lại và bạn đã bị đăng xuất khỏi mọi thiết bị. Nếu không phải bạn thực hiện, hãy liên hệ quản trị viên ngay.");
  }

  /**
   * ĐỔI MẬT KHẨU khi đang đăng nhập (gọi từ AuthController.change), gồm cả lần đổi bắt buộc đầu tiên.
   * Kiểm tra mật khẩu mới hợp lệ → đúng mật khẩu hiện tại → mật khẩu mới khác mật khẩu cũ
   * → lưu → bỏ cờ "bắt đổi mật khẩu" → hủy mã OTP cũ → ghi audit PASSWORD_CHANGE → gửi thông báo.
   *
   * @param actor   tài khoản đang đăng nhập (SessionAccess.current)
   * @param request { currentPassword, password, confirmPassword }
   * @throws ApiException 400 PASSWORD_CURRENT sai mật khẩu hiện tại (hoặc tài khoản không có mật khẩu,
   *                      vd tạo bằng Google); 400 PASSWORD_SAME mật khẩu mới trùng cũ; 400 lỗi luật mật khẩu
   */
  @Transactional
  public void change(Account actor, ChangePassword request) {
    confirm(request.password(), request.confirmPassword());
    var a = users.lock(actor.id());
    if (a.authVersion() != actor.authVersion()
            || !a.active()
            || a.passwordHash().startsWith("!")
            || !passwords.matches(request.currentPassword(), a.passwordHash()))
      throw new ApiException(400, "PASSWORD_CURRENT", "Mật khẩu hiện tại không đúng.");
    if (passwords.matches(request.password(), a.passwordHash()))
      throw new ApiException(400, "PASSWORD_SAME", "Mật khẩu mới phải khác mật khẩu hiện tại.");
    users.password(a.id(), passwords.encode(request.password()), false);
    passwordChanges.clear(a.id());
    codes.invalidateAll(a.id());
    users.audit(a.id(), "PASSWORD_CHANGE", a.id(), "Password replaced; sessions revoked");
    notices.toUser(
            a.id(),
            NotificationTypes.ACCOUNT_SECURITY,
            "Mật khẩu đã được thay đổi",
            "Mật khẩu của bạn vừa được thay đổi và bạn đã bị đăng xuất khỏi mọi thiết bị. Nếu không phải bạn thực hiện, hãy liên hệ quản trị viên ngay.");
  }

  /**
   * KIỂM TRA MẬT KHẨU MỚI: đúng luật (ContactNormalizer.password: 8–64 ký tự, có chữ và số,
   * không khoảng trắng, không quá 72 byte vì giới hạn của BCrypt) và trùng ô xác nhận. Dùng chung cho đăng ký, đổi và đặt lại mật khẩu.
   *
   * @param p            mật khẩu mới
   * @param confirmation ô xác nhận
   * @throws ApiException 400 lỗi luật mật khẩu; 400 PASSWORD_CONFIRM nếu không khớp
   */
  public static void confirm(String p, String confirmation) {
    ContactNormalizer.password(p);
    if (!p.equals(confirmation))
      throw new ApiException(400, "PASSWORD_CONFIRM", "Mật khẩu xác nhận không khớp.");
  }
}