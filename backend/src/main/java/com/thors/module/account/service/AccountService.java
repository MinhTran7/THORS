package com.thors.module.account.service;

import com.thors.common.*;
import com.thors.module.account.dto.AccountDetail;
import com.thors.module.account.dto.AccountPage;
import com.thors.module.account.dto.AccountSummary;
import com.thors.module.account.dto.AccountRequests.*;
import com.thors.module.account.entity.Account;
import com.thors.module.account.mapper.AccountMapper;
import com.thors.module.account.repository.AccountRepository;
import com.thors.module.account.repository.PasswordChangeRequirementRepository;
import com.thors.module.auth.repository.OtpRepository;
import com.thors.module.auth.service.AuthService;
import com.thors.module.notification.service.NotificationPublisher;
import com.thors.module.notification.service.NotificationTypes;
import java.util.List;
import java.util.Objects;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * NGHIỆP VỤ QUẢN LÝ TÀI KHOẢN (gọi từ AccountController, PasswordResetRequestController).
 *   - Hồ sơ của chính mình: xem, sửa tên / số điện thoại, ảnh đại diện.
 *   - Quản lý tài khoản: Admin quản lý mọi tài khoản, chỉ tạo được OWNER;
 *     Owner chỉ xem / quản lý STAFF và FAMILY_MEMBER do chính mình tạo.
 *   - Trạng thái: ACTIVE / DISABLED (Owner, Admin), LOCKED (chỉ Admin).
 *   - Đặt lại mật khẩu thay người dùng và yêu cầu đặt lại của chủ cửa hàng.
 * Mọi thay đổi đều ghi audit_log.
 */
@Service
public class AccountService {
  /** Các vai trò Owner được tạo và quản lý. */
  private static final List<String> MANAGED_ROLES = List.of("STAFF", "FAMILY_MEMBER");
  private static final List<String> ROLES =
          List.of("ADMIN", "OWNER", "FAMILY_MEMBER", "STAFF", "CUSTOMER");
  private static final List<String> STATUSES =
          List.of("PENDING_VERIFICATION", "ACTIVE", "LOCKED", "DISABLED");
  private static final int MAX_PAGE_SIZE = 100;

  private final AccountRepository users;
  private final OtpRepository codes;
  private final PasswordEncoder passwords;
  private final NotificationPublisher notices;
  private final PasswordChangeRequirementRepository passwordChanges;

  public AccountService(
          AccountRepository users,
          OtpRepository codes,
          PasswordEncoder passwords,
          NotificationPublisher notices,
          PasswordChangeRequirementRepository passwordChanges) {
    this.users = users;
    this.codes = codes;
    this.passwords = passwords;
    this.notices = notices;
    this.passwordChanges = passwordChanges;
  }

  // ---------------------------------------------------------------- View / Update Profile

  /** View Profile: thông tin của chính người đang đăng nhập. */
  public AccountDetail profile(Account actor) {
    return detail(users.byId(actor.id()).orElseThrow());
  }

  /**
   * Update Profile: tên, số điện thoại. Email không đổi được; ảnh đại diện đổi qua
   * AvatarImageService. phone để trống = giữ nguyên.
   */
  @Transactional
  public AccountDetail updateProfile(Account actor, UpdateProfile r) {
    boolean phoneChanges = r.phone() != null && !r.phone().isBlank();
    if (phoneChanges) users.lockIdentityRegistry(); // tuần tự hóa việc kiểm tra trùng số điện thoại
    var a = users.lock(actor.id());
    String name = ContactNormalizer.name(r.fullName());
    String phone = phoneChanges ? ContactNormalizer.phoneInput(r.phone()) : a.phone();
    users.updateProfile(a.id(), name, phone);
    users.audit(a.id(), "PROFILE_UPDATE", a.id(), "Cập nhật thông tin hồ sơ");
    return detail(users.byId(a.id()).orElseThrow());
  }

  /**
   * Đặt (url khác null) hoặc gỡ (null) ảnh đại diện của chính người đang đăng nhập. Trả về đường dẫn
   * ảnh cũ để AvatarImageService xóa trên Cloudinary sau khi giao dịch này đã commit.
   */
  @Transactional
  public String setAvatar(Account actor, String url) {
    var a = users.lock(actor.id());
    users.avatar(a.id(), url);
    users.audit(a.id(), "PROFILE_UPDATE", a.id(), url == null ? "Xóa ảnh đại diện" : "Đổi ảnh đại diện");
    return a.avatarUrl();
  }

  /** Giữ lại cho client cũ: thêm số điện thoại khi tài khoản chưa có. */
  @Transactional
  public Account phone(Account actor, String input) {
    users.lockIdentityRegistry();
    var a = users.lock(actor.id());
    if (a.phone() != null)
      throw new ApiException(400, "PHONE_EXISTS", "Tài khoản đã có số điện thoại.");
    String p = ContactNormalizer.phoneInput(input);
    if (p == null) throw new ApiException(400, "PHONE", "Nhập số điện thoại.");
    users.addPhone(a.id(), p);
    users.audit(a.id(), "PHONE_ADDED", a.id(), "Thêm số điện thoại");
    return users.byId(a.id()).orElseThrow();
  }

  // ---------------------------------------------------------------- Lists and details

  /**
   * View Staff List (Owner) và View Account List (Admin). Admin thấy mọi tài khoản; Owner chỉ thấy
   * STAFF và FAMILY_MEMBER do mình tạo. Có tìm kiếm (q), lọc role/status và phân trang.
   */
  public AccountPage list(
          Account actor, String q, String role, String status, int page, int size) {
    manager(actor);
    if (page < 0) throw new ApiException(400, "PAGE", "Trang không hợp lệ.");
    if (size < 1 || size > MAX_PAGE_SIZE)
      throw new ApiException(400, "PAGE_SIZE", "Kích thước trang phải từ 1 đến " + MAX_PAGE_SIZE + ".");
    role = emptyToNull(role);
    status = emptyToNull(status);
    q = emptyToNull(q);
    if (role != null && !ROLES.contains(role))
      throw new ApiException(400, "ROLE_FILTER", "Vai trò lọc không hợp lệ.");
    if (status != null && !STATUSES.contains(status))
      throw new ApiException(400, "STATUS_FILTER", "Trạng thái lọc không hợp lệ.");
    if (q != null && q.length() > 100)
      throw new ApiException(400, "QUERY", "Từ khóa tìm kiếm quá dài.");
    var result = users.search(actor, q, role, status, page, size);
    int totalPages = (int) ((result.total() + size - 1) / size);
    return new AccountPage(
            result.items().stream().map(AccountMapper::view).toList(),
            page,
            size,
            result.total(),
            totalPages);
  }

  /** Số lượng tài khoản theo trạng thái/vai trò cho các thẻ thống kê (cùng phạm vi với danh sách). */
  public AccountSummary summary(Account actor) {
    manager(actor);
    return users.summary(actor);
  }

  /** View Staff Details. */
  public AccountDetail detail(Account actor, int id) {
    manager(actor);
    var a =
            users
                    .byId(id)
                    .orElseThrow(
                            () -> new ApiException(404, "ACCOUNT_NOT_FOUND", "Không tìm thấy tài khoản."));
    ownership(actor, a);
    return detail(a);
  }

  // ---------------------------------------------------------------- Create

  /**
   * Create Staff Account: Owner tạo STAFF/FAMILY_MEMBER; Admin chỉ tạo OWNER. Tài khoản mới ở trạng
   * thái PENDING_VERIFICATION, phải xác minh email/OTP mới thành ACTIVE (giống main).
   */
  @Transactional
  public Account create(Account actor, Create r) {
    manager(actor);
    boolean allowed =
            "ADMIN".equals(actor.role())
                    ? "OWNER".equals(r.role())
                    : MANAGED_ROLES.contains(r.role());
    if (!allowed) throw new ApiException(403, "ROLE", "Không được tạo vai trò này.");
    AuthService.confirm(r.password(), r.confirmPassword());
    var created = users.create(
            r.role(),
            ContactNormalizer.name(r.fullName()),
            passwords.encode(r.password()),
            ContactNormalizer.email(r.email()),
            ContactNormalizer.phoneInput(r.phone()),
            "PENDING_VERIFICATION",
            actor.id(),
            null,
            false);
    // Mật khẩu do người tạo đặt: người dùng phải đổi ở lần đăng nhập đầu tiên.
    passwordChanges.require(created.id());
    return created;
  }

  /**
   * Admin sửa họ tên và (nếu có) trạng thái tài khoản. Owner không được sửa, chỉ xem.
   * Kiểm tra trạng thái trước khi ghi để lỗi không để lại thay đổi dở dang.
   *
   * @param actor người đang đăng nhập
   * @param id    id tài khoản cần sửa
   * @param r     { fullName, status }
   * @return tài khoản sau khi sửa
   * @throws ApiException 403 ROLE nếu là Owner; lỗi trạng thái từ checkStatus
   */
  @Transactional
  public Account edit(Account actor, int id, Edit r) {
    // Chủ cửa hàng chỉ xem chi tiết thành viên gia đình / nhân viên, không sửa thông tin của họ
    if ("OWNER".equals(actor.role()))
      throw new ApiException(403, "ROLE", "Chủ cửa hàng chỉ được xem thông tin thành viên, không được sửa.");
    var target = target(actor, id);
    // Kiểm tra trạng thái trước khi ghi gì vào DB để lỗi 400 không để lại thay đổi dở dang.
    if (r.status() != null) checkStatus(actor, target, r.status());
    users.name(id, ContactNormalizer.name(r.fullName()));
    if (r.status() != null) applyStatus(actor, target, r.status());
    users.audit(actor.id(), "ACCOUNT_EDIT", id, "Cập nhật thông tin / trạng thái tài khoản");
    return users.byId(id).orElseThrow();
  }

  // ---------------------------------------------------------------- Status, lock / unlock

  /**
   * Change Staff Account Status. Owner chỉ kích hoạt (ACTIVE) hoặc vô hiệu hóa (DISABLED) tài khoản
   * mình tạo; khóa (LOCKED) chỉ Admin được làm. Không thể ép ACTIVE khi tài khoản chưa xác minh.
   */
  @Transactional
  public Account changeStatus(Account actor, int id, String status) {
    applyStatus(actor, target(actor, id), status);
    return users.byId(id).orElseThrow();
  }

  /** Lock Account (Admin). Tài khoản bị khóa không đăng nhập được cho đến khi được mở khóa. */
  @Transactional
  public Account lock(Account actor, int id) {
    admin(actor);
    return changeStatus(actor, id, "LOCKED");
  }

  /** Unlock Account (Admin). Chỉ áp dụng cho tài khoản đang LOCKED. */
  @Transactional
  public Account unlock(Account actor, int id) {
    admin(actor);
    var target = target(actor, id);
    if (!"LOCKED".equals(target.status()))
      throw new ApiException(400, "NOT_LOCKED", "Tài khoản không ở trạng thái khóa.");
    applyStatus(actor, target, "ACTIVE");
    return users.byId(id).orElseThrow();
  }

  /** Các kiểm tra hợp lệ của việc đổi trạng thái (không ghi DB). */
  private void checkStatus(Account actor, Account target, String status) {
    if (status.equals(target.status())) return;
    if (target.id() == actor.id())
      throw new ApiException(
              400, "SELF_LOCK", "Không thể thay trạng thái tài khoản của chính mình.");
    if (!List.of("ACTIVE", "LOCKED", "DISABLED").contains(status))
      throw new ApiException(400, "STATUS", "Trạng thái không hợp lệ.");
    // Tài khoản chưa xác minh email/OTP không được ép sang ACTIVE (kể cả Admin).
    if ("ACTIVE".equals(status) && "PENDING_VERIFICATION".equals(target.status()))
      throw new ApiException(
              400, "ACCOUNT_UNVERIFIED", "Tài khoản chưa xác minh, không thể kích hoạt thủ công.");
    if (!"ADMIN".equals(actor.role())) {
      if ("LOCKED".equals(status))
        throw new ApiException(403, "LOCK_ADMIN_ONLY", "Chỉ quản trị viên được khóa tài khoản.");
      if ("LOCKED".equals(target.status()))
        throw new ApiException(
                403, "LOCKED_BY_ADMIN", "Tài khoản đang bị quản trị viên khóa, chỉ Admin mở khóa được.");
    }
  }

  /** Dùng chung cho edit, changeStatus, lock và unlock. Cùng trạng thái thì không làm gì. */
  private void applyStatus(Account actor, Account target, String status) {
    if (status.equals(target.status())) return;
    checkStatus(actor, target, status);
    users.status(target.id(), status);
    // Mã OTP đã gửi trước đó không còn dùng được sau khi đổi trạng thái
    codes.invalidateAll(target.id());
    users.audit(
            actor.id(),
            statusAction(target.status(), status),
            target.id(),
            target.status() + " -> " + status);
  }

  /**
   * Chọn loại hành động ghi audit_log theo trạng thái cũ → mới
   * (ACCOUNT_LOCK, ACCOUNT_UNLOCK, ACCOUNT_DEACTIVATE, ACCOUNT_ACTIVATE).
   *
   * @param from trạng thái cũ
   * @param to   trạng thái mới
   * @return loại hành động
   */
  private static String statusAction(String from, String to) {
    if ("LOCKED".equals(to)) return "ACCOUNT_LOCK";
    if ("LOCKED".equals(from) && "ACTIVE".equals(to)) return "ACCOUNT_UNLOCK";
    if ("DISABLED".equals(to)) return "ACCOUNT_DEACTIVATE";
    return "ACCOUNT_ACTIVATE";
  }

  // ---------------------------------------------------------------- Reset password

  /**
   * Reset Shop Owner Password (Admin): chỉ khi Owner đã gửi yêu cầu. Owner cũng đặt lại được mật
   * khẩu cho STAFF/FAMILY_MEMBER do mình tạo (không cần yêu cầu). Sau khi đặt lại, tài khoản đang
   * ACTIVE quay về PENDING_VERIFICATION và phải kích hoạt lại bằng OTP với mật khẩu mới.
   */
  @Transactional
  public void resetByManager(Account actor, int id, Password r) {
    var target = target(actor, id);
    boolean admin = "ADMIN".equals(actor.role());
    boolean allowed = admin ? "OWNER".equals(target.role()) : MANAGED_ROLES.contains(target.role());
    if (!allowed)
      throw new ApiException(
              403, "RESET_ROLE", "Vai trò này cần khôi phục mật khẩu theo luồng riêng.");
    if (admin && !users.hasOpenResetRequest(id))
      throw new ApiException(
              400, "NO_RESET_REQUEST", "Chủ cửa hàng chưa gửi yêu cầu đặt lại mật khẩu.");
    AuthService.confirm(r.password(), r.confirmPassword());
    // Chỉ lưu bản băm của mật khẩu, không lưu mật khẩu gốc
    users.password(id, passwords.encode(r.password()), false);
    if ("ACTIVE".equals(target.status())) users.status(id, "PENDING_VERIFICATION");
    codes.invalidateAll(id);
    users.audit(
            actor.id(),
            "PASSWORD_RESET_ADMIN",
            id,
            "Mật khẩu được đặt lại bởi " + actor.role() + "; cần kích hoạt lại; đã đăng xuất mọi phiên");
    notices.toUser(
            id,
            NotificationTypes.ACCOUNT_SECURITY,
            "Mật khẩu đã được đặt lại",
            "Mật khẩu của bạn vừa được " + (admin ? "quản trị viên" : "chủ cửa hàng")
                    + " đặt lại. Hãy đăng nhập bằng mật khẩu mới và hoàn tất bước kích hoạt. Nếu bạn không yêu cầu việc này, hãy liên hệ quản trị viên.");
  }

  /** Owner quên mật khẩu gửi yêu cầu (chưa đăng nhập). Luôn im lặng để không lộ tài khoản có tồn tại. */
  @Transactional
  public void requestOwnerReset(String identifier) {
    java.util.Optional<Account> found;
    try {
      found = users.byIdentifier(ContactNormalizer.identifier(identifier));
    } catch (ApiException e) {
      // Email / SĐT sai định dạng cũng im lặng, giống khi không có tài khoản
      return;
    }
    if (found.isEmpty()) return;
    var a = found.get();
    if (!"OWNER".equals(a.role()) || !a.active() || users.hasOpenResetRequest(a.id())) return;
    users.audit(null, "PASSWORD_RESET_REQUEST", a.id(), "Chủ cửa hàng gửi yêu cầu đặt lại mật khẩu");
    // Admin không có cách nào khác để biết có yêu cầu, nên báo cho mọi Admin đang hoạt động.
    notices.toRole(
            "ADMIN",
            NotificationTypes.PASSWORD_RESET_REQUEST,
            "Yêu cầu đặt lại mật khẩu",
            a.fullName() + " (Chủ cửa hàng) vừa gửi yêu cầu đặt lại mật khẩu. Hãy mở trang Tài khoản để xem yêu cầu và đặt mật khẩu mới.",
            NotificationTypes.ENTITY_USER,
            a.id());
  }

  /** Danh sách yêu cầu đặt lại mật khẩu của Owner chưa được xử lý (Admin). */
  public List<AccountRepository.OpenResetRequest> resetRequests(Account actor) {
    admin(actor);
    return users.openResetRequests();
  }

  // ---------------------------------------------------------------- helpers

  /**
   * Đổi tài khoản thành dữ liệu chi tiết gửi frontend: thêm tên người tạo, đã liên kết Google chưa,
   * có mật khẩu không (password_hash bắt đầu bằng "!" = chỉ đăng nhập bằng Google / Facebook).
   *
   * @param a tài khoản
   * @return thông tin chi tiết (không có mật khẩu)
   */
  private AccountDetail detail(Account a) {
    String creator =
            a.createdBy() == null
                    ? null
                    : users.byId(a.createdBy()).map(Account::fullName).orElse(null);
    return new AccountDetail(
            a.id(),
            a.role(),
            a.fullName(),
            a.email(),
            a.phone(),
            a.avatarUrl(),
            a.status(),
            a.googleSubject() != null,
            !a.passwordHash().startsWith("!"),
            a.createdAt(),
            a.createdBy(),
            creator);
  }

  /**
   * Lấy tài khoản cần thao tác: kiểm tra người làm là Admin / Owner, khóa dòng user,
   * kiểm tra Owner có quyền với tài khoản này.
   *
   * @param actor người đang đăng nhập
   * @param id    id tài khoản cần thao tác
   * @return tài khoản (đã khóa dòng)
   */
  private Account target(Account actor, int id) {
    manager(actor);
    var a = users.lock(id);
    ownership(actor, a);
    return a;
  }

  /** OWNER chỉ được xem/quản lý STAFF và FAMILY_MEMBER do chính mình tạo; ADMIN không bị giới hạn. */
  private void ownership(Account actor, Account a) {
    if ("OWNER".equals(actor.role())
            && (!Objects.equals(a.createdBy(), actor.id()) || !MANAGED_ROLES.contains(a.role())))
      throw new ApiException(403, "OWNERSHIP", "Không được quản lý tài khoản này.");
  }

  /**
   * Bắt buộc người làm là Admin hoặc Owner.
   *
   * @param actor người đang đăng nhập
   * @throws ApiException 403 ROLE
   */
  private void manager(Account actor) {
    if (!List.of("ADMIN", "OWNER").contains(actor.role()))
      throw new ApiException(403, "ROLE", "Không có quyền quản lý tài khoản.");
  }

  /**
   * Bắt buộc người làm là Admin.
   *
   * @param actor người đang đăng nhập
   * @throws ApiException 403 ROLE
   */
  private void admin(Account actor) {
    if (!"ADMIN".equals(actor.role()))
      throw new ApiException(403, "ROLE", "Chỉ quản trị viên được thực hiện thao tác này.");
  }

  /** Bỏ khoảng trắng hai đầu; chuỗi rỗng thì trả null (coi như không lọc). */
  private static String emptyToNull(String v) {
    if (v == null) return null;
    var s = v.trim();
    return s.isEmpty() ? null : s;
  }

}