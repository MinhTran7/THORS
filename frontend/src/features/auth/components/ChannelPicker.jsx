// useEffect: chạy một việc "phụ" sau khi màn hình hiện ra (ở đây: gọi API). useState: lưu một giá trị mà
// khi đổi thì React vẽ lại màn hình.
import { useEffect, useState } from 'react';
// Các khối giao diện MUI dùng cho ô chọn kênh nhận mã (ChannelPicker bên dưới)
import { Alert, FormControl, InputLabel, MenuItem, Select, Stack } from '@mui/material';
// api(): hàm gọi backend dùng chung (services/http.js) — tự gắn cookie phiên, đổi lỗi server thành ApiError
import { api } from 'services/http';

/**
 * HOOK useCapabilities — hỏi backend "hệ thống đang bật những cách đăng nhập / gửi mã nào".
 *
 * Dùng ở: LoginPage.jsx (dòng `const capabilities = useCapabilities()`) và RegisterPage.jsx.
 * Mục đích: khóa (disabled) nút "Đăng nhập bằng Google" / "Tiếp tục với Facebook" nếu server chưa cấu hình,
 * và biết có gửi được email OTP không.
 *
 * Backend trả về (AuthController.capabilities, GET /api/auth/capabilities):
 *   {
 *     email: true/false      — đã cấu hình gửi email OTP chưa (ConfiguredOtpSender.available("EMAIL"):
 *                              bật email-enabled + có máy chủ mail + có địa chỉ gửi email-from)
 *     sms: false             — luôn false, hệ thống không gửi OTP qua SMS
 *     google: true/false    — đã bật đăng nhập Google trong cấu hình chưa
 *     facebook: true/false  — đã bật đăng nhập Facebook chưa
 *     otpSeconds: 300        — mã OTP có hiệu lực bao nhiêu giây
 *     resendSeconds: 60      — phải chờ bao nhiêu giây mới được gửi lại mã
 *   }
 * Đây là đường dẫn công khai (không cần đăng nhập) vì trang đăng nhập cần biết trước khi người dùng đăng nhập.
 *
 * Giá trị trả về của hook:
 *   - null           : đang hỏi server (chưa có câu trả lời) → nút Google/Facebook tạm bị khóa
 *   - object ở trên  : server đã trả lời
 *   - { email:false, sms:false, google:false } : gọi lỗi (mất mạng, backend tắt) → coi như tắt hết cho an toàn
 */
export function useCapabilities() {
  // capabilities = kết quả server trả về; setCapabilities = hàm cập nhật nó.
  // Ban đầu là null (chưa biết gì). Khi setCapabilities được gọi, màn hình dùng hook này sẽ vẽ lại.
  const [capabilities, setCapabilities] = useState(null);

  // useEffect với mảng phụ thuộc [] (dòng cuối của nó) → chỉ chạy MỘT LẦN khi màn hình vừa mở,
  // không chạy lại mỗi lần gõ phím / vẽ lại. Nhờ vậy chỉ gọi API một lần.
  useEffect(() => {
    // Gửi GET /api/auth/capabilities (http.js thêm tiền tố /api; GET không cần CSRF token)
    api('/auth/capabilities')
      // Thành công: lưu nguyên object server trả vào capabilities (viết gọn của .then((data) => setCapabilities(data)))
      .then(setCapabilities)
      // Lỗi: không hiện lỗi cho người dùng, chỉ coi như mọi kênh đều tắt → nút Google/Facebook bị khóa.
      // (facebook không ghi ở đây nhưng undefined cũng được hiểu là tắt: `!capabilities?.facebook` = true)
      .catch(() => setCapabilities({ email: false, sms: false, google: false }));
  }, []);

  // Trả kết quả cho màn hình gọi hook. LoginPage dùng: disabled={!capabilities?.google}
  //   (dấu ?. : nếu capabilities còn null thì không báo lỗi, kết quả là undefined → !undefined = true → nút bị khóa)
  return capabilities;
}

/**
 * Ô chọn "Nhận mã xác minh qua: Email / SMS".
 * LƯU Ý: hiện KHÔNG màn hình nào dùng component này nữa (đã bỏ SMS, chỉ còn email) — chỉ còn hook
 * useCapabilities ở trên là đang được dùng. Giữ lại để tham khảo / có thể xóa.
 *
 * form: đối tượng Formik của form chứa nó (có values.channel); capabilities: kết quả useCapabilities;
 * smsAllowed: màn hình có cho chọn SMS không.
 */
export default function ChannelPicker({ form, capabilities, smsAllowed = true }) {
  // Lấy giá trị đang nhập và hàm đổi giá trị một ô của Formik
  const { values, setFieldValue } = form;
  // Tự đổi kênh nếu kênh đang chọn không dùng được: email tắt mà SMS bật → chuyển sang SMS, và ngược lại.
  // Chạy lại mỗi khi kênh đang chọn hoặc capabilities thay đổi.
  useEffect(() => {
    if (!capabilities) return; // chưa có câu trả lời của server thì chưa làm gì
    if (values.channel === 'EMAIL' && !capabilities.email && capabilities.sms && smsAllowed) setFieldValue('channel', 'SMS');
    if (values.channel === 'SMS' && (!capabilities.sms || !smsAllowed) && capabilities.email) setFieldValue('channel', 'EMAIL');
  }, [values.channel, capabilities, smsAllowed, setFieldValue]);
  return (
    <Stack spacing={1}>
      <FormControl fullWidth>
        <InputLabel id="otp-channel">Nhận mã xác minh qua</InputLabel>
        {/* name="channel" + onChange={form.handleChange}: Formik tự lưu lựa chọn vào values.channel */}
        <Select labelId="otp-channel" name="channel" value={form.values.channel} label="Nhận mã xác minh qua" onChange={form.handleChange}>
          {/* Lựa chọn bị mờ (disabled) nếu server báo kênh đó chưa cấu hình */}
          <MenuItem value="EMAIL" disabled={capabilities && !capabilities.email}>
            Email
          </MenuItem>
          <MenuItem value="SMS" disabled={!smsAllowed || (capabilities && !capabilities.sms)}>
            SMS
          </MenuItem>
        </Select>
      </FormControl>
      {/* Cả email lẫn SMS đều tắt → báo người dùng liên hệ quản trị */}
      {capabilities && !capabilities.email && !capabilities.sms && (
        <Alert severity="info">Dịch vụ gửi mã xác minh chưa sẵn sàng. Vui lòng liên hệ người quản trị.</Alert>
      )}
    </Stack>
  );
}
