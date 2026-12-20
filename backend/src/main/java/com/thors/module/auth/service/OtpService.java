package com.thors.module.auth.service;

import com.thors.common.ApiException;
import com.thors.config.Settings;
import com.thors.config.OtpKeyProvider;
import com.thors.integration.otp.OtpSender;
import com.thors.module.account.repository.AccountRepository;
import com.thors.module.auth.entity.OtpChallenge;
import com.thors.module.auth.entity.PendingRegistration;
import com.thors.module.auth.repository.OtpRepository;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.*;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * MÃ OTP (mã 6 chữ số gửi qua email): tạo, gửi và kiểm tra. AuthController gọi vào đây.
 *
 * Hai kiểu lưu mã:
 *   - Tài khoản ĐÃ CÓ trong DB (kích hoạt, quên mật khẩu, xác minh email hồ sơ): issue() / verify().
 *     Mã, số lần sai, lần gửi lưu trong DB qua OtpRepository.
 *   - ĐĂNG KÝ (tài khoản chưa có trong DB): issueRegistration() / verifyRegistration().
 *     Mọi thứ nằm trong PendingRegistration, cất trong phiên.
 *
 * Luật chung (số lấy từ application.yml, thors.auth.*):
 *   - Chỉ gửi qua EMAIL.
 *   - Mã hết hạn sau otpSeconds; phải chờ resendSeconds mới được gửi lại; tối đa maxSendsPerHour lần / giờ.
 *   - Nhập sai 5 lần → mã bị hủy, khóa 15 phút.
 *   - Mã dùng 1 lần: đúng xong là hủy.
 *   - KHÔNG lưu mã thật, chỉ lưu HMAC của mã (xem hash()). Lộ DB cũng không đọc được mã.
 *
 * "context" = luồng đang dùng mã: REGISTER (đăng ký), ACTIVATE (kích hoạt tài khoản chưa xác minh),
 * RESET (quên mật khẩu), CONTACT (xác minh email trong hồ sơ).
 */
@Service
public class OtpService {
  private final OtpRepository codes;
  private final AccountRepository users;
  private final OtpSender sender;
  private final Settings settings;
  private final OtpKeyProvider keys;
  private final SecureRandom random = new SecureRandom();

  public OtpService(
          OtpRepository codes, AccountRepository users, OtpSender sender, Settings settings, OtpKeyProvider keys) {
    this.codes = codes;
    this.users = users;
    this.sender = sender;
    this.settings = settings;
    this.keys = keys;
  }

  /**
   * Bắt buộc hệ thống gửi được mã qua kênh này (đã cấu hình máy chủ mail). Gọi trước khi bắt đầu đăng ký.
   *
   * @param channel kênh gửi (EMAIL)
   * @throws ApiException 503 DELIVERY_NOT_CONFIGURED nếu chưa cấu hình
   */
  public void requireAvailable(String channel) {
    if (!sender.available(channel))
      throw new ApiException(503, "DELIVERY_NOT_CONFIGURED",
              "EMAIL".equals(channel) ? "Dịch vụ email OTP chưa được cấu hình." : "Dịch vụ SMS chưa được cấu hình. Vui lòng đăng ký bằng email.");
  }

  /**
   * Kết quả kiểm tra mã. Trả về thay vì ném lỗi, để nơi gọi tự quyết (vd luồng quên mật khẩu
   * đổi mọi lỗi thành một câu chung).
   *
   * @param success true = mã đúng
   * @param code    mã kết quả: OK, OTP_INVALID, OTP_EXPIRED, OTP_LOCKED, ACCOUNT_BLOCKED
   * @param message câu báo cho người dùng
   */
  public record Check(boolean success, String code, String message) {}

  /**
   * TẠO VÀ GỬI MÃ cho tài khoản ĐÃ CÓ trong DB (kích hoạt, quên mật khẩu, xác minh email hồ sơ).
   * Kiểm tra lần lượt: kênh là EMAIL → tài khoản không bị khóa → có email (và đã xác minh nếu yêu cầu)
   * → không đang khóa 15 phút → đã qua thời gian chờ gửi lại → chưa vượt số lần gửi / giờ
   * → hệ thống gửi được mail. Qua hết thì tạo mã 6 số, lưu HMAC vào DB, gửi email.
   *
   * @param userId          id tài khoản nhận mã
   * @param context         luồng: ACTIVATE, RESET, CONTACT
   * @param channel         kênh gửi (chỉ nhận EMAIL)
   * @param requireVerified true = email phải đã xác minh mới gửi (luồng quên mật khẩu)
   * @return yêu cầu OTP để AuthController cất vào phiên (OTP_CHALLENGE); KHÔNG chứa mã thật
   * @throws ApiException 400 CHANNEL / CONTACT_UNVERIFIED; 403 ACCOUNT_BLOCKED;
   *                      429 OTP_LOCKED / OTP_COOLDOWN / OTP_LIMIT; 503 DELIVERY_NOT_CONFIGURED
   */
  @Transactional
  public OtpChallenge issue(int userId, String context, String channel, boolean requireVerified) {
    if (!"EMAIL".equals(channel))
      throw new ApiException(400, "CHANNEL", "THORS chỉ hỗ trợ OTP qua email.");
    var a = users.lock(userId);
    if (!a.active() && !a.pending())
      throw new ApiException(403, "ACCOUNT_BLOCKED", "Tài khoản không thể thực hiện thao tác này.");
    String destination = a.email();
    if (destination == null || (requireVerified && !a.verified(channel)))
      throw new ApiException(
              400, "CONTACT_UNVERIFIED", "Kênh này chưa được xác minh cho tài khoản.");
    var now = LocalDateTime.now(Clock.systemUTC());
    if (codes.otpCoolingDown(userId))
      throw new ApiException(429, "OTP_LOCKED", "Đã nhập sai OTP 5 lần. Vui lòng đợi hết 15 phút kể từ lần sai thứ 5 rồi gửi mã mới.");
    var last = codes.lastSent(userId);
    if (last != null && last.plusSeconds(settings.auth().resendSeconds()).isAfter(now))
      throw new ApiException(429, "OTP_COOLDOWN", "Vui lòng đợi 60 giây trước khi gửi lại OTP.");
    if (codes.sentLastHour(userId) >= settings.auth().maxSendsPerHour())
      throw new ApiException(429, "OTP_LIMIT", "Đã đạt giới hạn gửi OTP. Vui lòng thử lại sau.");
    if (!sender.available(channel))
      throw new ApiException(503, "DELIVERY_NOT_CONFIGURED", "Kênh gửi OTP chưa được cấu hình.");
    String purpose = context + "_" + channel;
    String value = String.format("%06d", random.nextInt(1000000));
    String token = java.util.UUID.randomUUID().toString();
    String id =
            codes.create(
                    userId,
                    purpose,
                    token,
                    hash(userId, purpose, token, value),
                    now.plusSeconds(settings.auth().otpSeconds()));
    sender.send(channel, destination, value, settings.auth().otpSeconds());
    return new OtpChallenge(id, userId, purpose, channel, destination, a.authVersion(), context);
  }

  /**
   * KIỂM TRA MÃ cho tài khoản ĐÃ CÓ trong DB.
   * Mã chỉ hợp lệ khi: không đang khóa 15 phút, mã còn trong DB, chưa sai 5 lần, chưa hết hạn,
   * mật khẩu / trạng thái tài khoản chưa đổi kể từ lúc gửi (authVersion), email chưa đổi.
   * Sai → cộng 1 lần sai (đủ 5 thì hủy mã, khóa 15 phút). Đúng → hủy mã (dùng 1 lần), rồi:
   *   - REGISTER / ACTIVATE: đánh dấu email đã xác minh và kích hoạt tài khoản, ghi audit ACCOUNT_VERIFIED.
   *   - CONTACT            : đánh dấu email đã xác minh (không đổi trạng thái tài khoản).
   *   - RESET              : không làm gì thêm; AuthController cấp RESET_GRANT.
   * So mã bằng MessageDigest.isEqual (thời gian so không phụ thuộc mã đúng bao nhiêu ký tự → khó dò).
   *
   * @param challenge yêu cầu OTP lấy từ phiên
   * @param value     mã người dùng nhập
   * @return kết quả (xem Check); không ném lỗi khi mã sai
   */
  @Transactional
  public Check verify(OtpChallenge challenge, String value) {
    var a = users.lock(challenge.userId());
    if (codes.otpCoolingDown(a.id()))
      return new Check(false, "OTP_LOCKED", "Đã nhập sai OTP 5 lần. Vui lòng đợi hết 15 phút kể từ lần sai thứ 5 rồi gửi mã mới.");
    var c = codes.lock(challenge.codeId(), challenge.userId());
    String dest = a.email();
    if (c == null
            || !"EMAIL".equals(challenge.channel())
            || !challenge.purpose().equals(challenge.context() + "_EMAIL")
            || c.attempts() >= 5
            || c.expires() == null
            || !c.expires().isAfter(LocalDateTime.now(Clock.systemUTC()))
            || a.authVersion() != challenge.authVersion()
            || !java.util.Objects.equals(dest, challenge.destination()))
      return new Check(false, "OTP_EXPIRED", "Mã đã hết hạn hoặc không còn hiệu lực.");
    if (!a.active() && !a.pending())
      return new Check(false, "ACCOUNT_BLOCKED", "Tài khoản không thể thực hiện thao tác này.");
    if (value == null
            || !MessageDigest.isEqual(
            c.hash().getBytes(StandardCharsets.UTF_8),
            hash(a.id(), challenge.purpose(), challenge.codeId(), value).getBytes(StandardCharsets.UTF_8))) {
      codes.wrong(c);
      if (c.attempts() + 1 >= 5)
        return new Check(false, "OTP_LOCKED", "Đã nhập sai OTP 5 lần. Mã đã bị hủy; vui lòng đợi 15 phút rồi gửi mã mới.");
      return new Check(false, "OTP_INVALID", "Mã OTP không đúng. Tối đa 5 lần thử.");
    }
    codes.used(c);
    if ("REGISTER".equals(challenge.context()) || "ACTIVATE".equals(challenge.context())) {
      users.verify(a.id(), challenge.channel(), true);
      users.audit(a.id(), "ACCOUNT_VERIFIED", a.id(), challenge.channel());
    }
    if ("CONTACT".equals(challenge.context())) users.verify(a.id(), "EMAIL", false);
    return new Check(true, "OK", "Xác minh thành công.");
  }

  // ===== OTP cho ĐĂNG KÝ: tài khoản chưa có trong DB nên mã + giới hạn gửi / nhập sai giữ trong session =====

  /**
   * Gửi (hoặc gửi lại) mã OTP đăng ký tới email trong PendingRegistration.
   * Cùng luật với issue() (khóa 15 phút, chờ gửi lại, tối đa số lần / giờ) nhưng đếm trong đối tượng p
   * thay vì DB. Gửi email TRƯỚC rồi mới thay mã: gửi lỗi thì mã cũ vẫn dùng được.
   *
   * @param p thông tin đăng ký trong phiên; hàm này ghi mã mới (HMAC), hạn dùng, lần gửi vào p
   * @return yêu cầu OTP (userId = 0 vì chưa có tài khoản)
   * @throws ApiException 429 OTP_LOCKED / OTP_COOLDOWN / OTP_LIMIT; 503 DELIVERY_NOT_CONFIGURED
   */
  public OtpChallenge issueRegistration(PendingRegistration p) {
    long now = System.currentTimeMillis();
    if (p.lockedUntil > now)
      throw new ApiException(429, "OTP_LOCKED", "Đã nhập sai OTP 5 lần. Vui lòng đợi hết 15 phút kể từ lần sai thứ 5 rồi gửi mã mới.");
    p.sentAt.removeIf(t -> t < now - 3_600_000L);
    if (!p.sentAt.isEmpty() && p.sentAt.get(p.sentAt.size() - 1) + settings.auth().resendSeconds() * 1000L > now)
      throw new ApiException(429, "OTP_COOLDOWN", "Vui lòng đợi 60 giây trước khi gửi lại OTP.");
    if (p.sentAt.size() >= settings.auth().maxSendsPerHour())
      throw new ApiException(429, "OTP_LIMIT", "Đã đạt giới hạn gửi OTP. Vui lòng thử lại sau.");
    requireAvailable("EMAIL");
    String value = String.format("%06d", random.nextInt(1000000));
    String token = java.util.UUID.randomUUID().toString();
    // Gửi email trước; gửi lỗi thì mã cũ (nếu có) vẫn giữ nguyên
    sender.send("EMAIL", p.email, value, settings.auth().otpSeconds());
    p.token = token;
    p.codeHash = hash(0, "REGISTER_EMAIL:" + p.email, token, value);
    p.expiresAt = now + settings.auth().otpSeconds() * 1000L;
    p.attempts = 0;
    p.sentAt.add(now);
    return new OtpChallenge(token, 0, "REGISTER_EMAIL", "EMAIL", p.email, 0, "REGISTER");
  }

  /**
   * Kiểm tra mã OTP đăng ký. Đúng → mã bị hủy (dùng 1 lần).
   * Sai → cộng lần sai trong p; đủ 5 lần thì hủy mã và khóa 15 phút.
   * Nơi gọi phải cất lại p vào phiên để lưu số lần sai.
   *
   * @param p     thông tin đăng ký trong phiên
   * @param value mã người dùng nhập
   * @return kết quả (xem Check)
   */
  public Check verifyRegistration(PendingRegistration p, String value) {
    long now = System.currentTimeMillis();
    if (p.lockedUntil > now)
      return new Check(false, "OTP_LOCKED", "Đã nhập sai OTP 5 lần. Vui lòng đợi hết 15 phút kể từ lần sai thứ 5 rồi gửi mã mới.");
    if (p.codeHash == null || p.expiresAt <= now)
      return new Check(false, "OTP_EXPIRED", "Mã đã hết hạn hoặc không còn hiệu lực.");
    if (value == null
            || !MessageDigest.isEqual(
            p.codeHash.getBytes(StandardCharsets.UTF_8),
            hash(0, "REGISTER_EMAIL:" + p.email, p.token, value).getBytes(StandardCharsets.UTF_8))) {
      p.attempts++;
      if (p.attempts >= 5) {
        p.codeHash = null;
        p.lockedUntil = now + 15 * 60_000L;
        return new Check(false, "OTP_LOCKED", "Đã nhập sai OTP 5 lần. Mã đã bị hủy; vui lòng đợi 15 phút rồi gửi mã mới.");
      }
      return new Check(false, "OTP_INVALID", "Mã OTP không đúng. Tối đa 5 lần thử.");
    }
    p.codeHash = null;
    return new Check(true, "OK", "Xác minh thành công.");
  }

  /**
   * Tạo "dấu vân tay" HMAC-SHA256 của mã, dùng khóa bí mật của server (OtpKeyProvider).
   * DB / phiên chỉ lưu dấu vân tay này. Kiểm tra mã = tạo lại dấu vân tay từ mã người dùng nhập rồi so.
   * Trộn thêm user, purpose, token nên cùng một mã 6 số ở hai lần gửi khác nhau cho dấu vân tay khác nhau.
   *
   * @param user    id tài khoản (0 khi đăng ký)
   * @param purpose mục đích, vd RESET_EMAIL
   * @param token   mã ngẫu nhiên riêng của lần gửi này
   * @param code    mã 6 số
   * @return chuỗi hex của HMAC
   */
  private String hash(int user, String purpose, String token, String code) {
    try {
      Mac m = Mac.getInstance("HmacSHA256");
      m.init(
              new SecretKeySpec(
                      keys.value().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
      return HexFormat.of()
              .formatHex(
                      m.doFinal((user + ":" + purpose + ":" + token + ":" + code).getBytes(StandardCharsets.UTF_8)));
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }
}
