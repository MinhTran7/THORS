/**
 * Trang NHẬP MÃ OTP (/auth/verify), dùng cho cả đăng ký, xác minh email và quên mật khẩu.
 * Hiện đếm ngược gửi lại mã, số lần nhập còn lại, thời gian bị khóa (sai 5 lần khóa 15 phút).
 * F5 chỉ hỏi lại trạng thái mã (GET /api/auth/otp/context), không gửi mã mới.
 */
import { useEffect, useState } from 'react';
import { Link, useLocation, useNavigate } from 'react-router-dom';
import { Alert, Button, Typography } from '@mui/material';
import { SafetyOutlined } from '@ant-design/icons';
import * as Yup from 'yup';
import { FieldsForm } from '../components/AuthForm';
import { useAutoClear } from '../components/useAutoClear';
import ShopAuthShell, { ShopField } from '../components/ShopAuthShell';
import { api, post } from 'services/http';
import { useAuth } from '../AuthProvider';
import { safeReturn } from '../validation';
/**
 * Form nhập mã 6 số + nút "Gửi lại mã". Nhập đúng thì:
 *   - quên mật khẩu (RESET) → sang trang đặt lại mật khẩu;
 *   - xác minh email mới ở Hồ sơ (CONTACT) → tải lại tài khoản, về trang Hồ sơ;
 *   - đăng ký / xác minh tài khoản → về trang đăng nhập kèm câu báo, đăng nhập xong quay lại trang đã nhớ.
 * Nhập sai thì hỏi lại server số lần còn lại / thời gian khóa.
 */
export default function VerifyPage() {
  const navigate = useNavigate();
  const location = useLocation();
  // Đến từ trang đăng ký: dùng luôn kết quả bước 1.22, không gọi lại /otp/context.
  const passed = location.state?.challenge || null;
  // context = thông tin lần gửi mã server trả về, gồm cả:
  //   attemptsLeft (còn mấy lần nhập), lockSeconds (còn khóa bao lâu), resendIn (bao lâu nữa được gửi lại),
  //   codeActive (mã còn dùng được không). F5 chỉ HỎI LẠI thông tin này, KHÔNG gửi mã mới.
  const [context, setContext] = useState(passed);
  // seconds: đếm ngược tới lúc được bấm "Gửi lại mã"; lockLeft: đếm ngược thời gian bị khóa
  const [seconds, setSeconds] = useState(passed ? (passed.resendIn ?? passed.resendSeconds) : 0);
  const [lockLeft, setLockLeft] = useState(passed?.lockSeconds || 0);
  const [error, setError] = useState('');
  useAutoClear(error, () => setError('')); // lỗi hiện 5 giây rồi tự ẩn
  const [busy, setBusy] = useState(false);
  // Đổi formKey = vẽ lại form từ đầu → xóa lỗi cũ của nút "Xác minh" (chỉ hiện 1 thông báo mới nhất)
  const [formKey, setFormKey] = useState(0);
  const { reload } = useAuth();
  // Cập nhật màn hình theo thông tin server trả về
  function apply(c) {
    setContext(c);
    setSeconds(c.resendIn ?? c.resendSeconds);
    setLockLeft(c.lockSeconds || 0);
  }
  // Hỏi lại server trạng thái mã (sau khi nhập sai, hết khóa...) — KHÔNG gửi mã mới
  const refresh = () =>
    api('/auth/otp/context')
      .then((c) => {
        apply(c);
        return c;
      })
      .catch(() => null);
  useEffect(() => {
    if (passed) {
      // Xóa dữ liệu mang theo khỏi lịch sử: F5 sẽ hỏi lại server cho đúng đồng hồ đếm ngược.
      navigate(location.pathname + location.search, { replace: true, state: null });
      return;
    }
    // F5, hoặc mở từ đăng nhập / quên mật khẩu: hỏi server thông tin lần gửi mã đang lưu trong session.
    api('/auth/otp/context')
      .then(apply)
      .catch((e) => {
        if (!new URLSearchParams(location.search).has('reset')) setError(e.message);
      });
  }, [location.search]);
  useEffect(() => {
    const timer = setInterval(() => {
      setSeconds((s) => Math.max(0, s - 1));
      setLockLeft((s) => Math.max(0, s - 1));
    }, 1000);
    return () => clearInterval(timer);
  }, []);
  // Hết thời gian khóa → hỏi lại server để mở nút "Gửi lại mã"
  useEffect(() => {
    if (lockLeft === 0 && context?.lockSeconds > 0) refresh();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [lockLeft]);
  const locked = lockLeft > 0;
  // Mã không còn dùng được (hết hạn / đã hủy) hoặc đang khóa → khóa nút "Xác minh"
  const cannotVerify = locked || (context && context.codeActive === false);
  /** Đổi số giây thành dạng phút:giây, vd 125 → 2:05. */
  const clock = (s) => `${Math.floor(s / 60)}:${String(s % 60).padStart(2, '0')}`;
  return (
    <ShopAuthShell
      variant="card"
      title="Nhập mã xác minh"
      subtitle={
        context && context.context !== 'RESET'
          ? `Mã OTP đã gửi qua email đến ${context.destination}.`
          : 'Nếu tài khoản có kênh đã xác minh phù hợp, hệ thống sẽ gửi OTP.'
      }
    >
      {error && <Alert severity="error">{error}</Alert>}
      <Typography color="text.secondary">
        OTP gồm 6 chữ số, có hiệu lực 5 phút. Nhập sai 5 lần sẽ hủy mã và tạm dừng OTP 15 phút; sau đó cần gửi mã mới.
      </Typography>
      {/* Dòng trạng thái: đang khóa / còn mấy lần nhập / mã hết hiệu lực — luôn chỉ 1 thông báo */}
      {locked && !error && (
        <Alert severity="error">Đã nhập sai OTP 5 lần. Vui lòng đợi {clock(lockLeft)} rồi gửi mã mới.</Alert>
      )}
      {context && !locked && context.codeActive && (
        <Typography fontWeight={600}>Còn {context.attemptsLeft} lần nhập.</Typography>
      )}
      {context && !locked && context.codeActive === false && (
        <Typography fontWeight={600}>Mã đã hết hiệu lực. Bấm “Gửi lại mã” để nhận mã mới.</Typography>
      )}
      <FieldsForm
        key={formKey}
        disabled={cannotVerify}
        initialValues={{ code: '' }}
        schema={Yup.object({
          code: Yup.string()
            .matches(/^[0-9]{6}$/, 'Nhập đúng 6 chữ số.')
            .required('Nhập mã OTP.')
        })}
        submitLabel="Xác minh"
        onSubmit={async (v) => {
          // Bấm "Xác minh": xóa thông báo cũ của nút "Gửi lại mã"
          setError('');
          let result;
          try {
            result = await post('/auth/otp/verify', v);
          } catch (e) {
            // Nhập sai: cập nhật số lần còn lại / khóa.
            // Vừa bị khóa → chỉ hiện dòng "Đã nhập sai 5 lần..." bên trên, không hiện thêm khung lỗi của form.
            const c = await refresh();
            if (c?.lockSeconds > 0) {
              setFormKey((k) => k + 1);
              return;
            }
            throw e;
          }
          if (result.context === 'RESET') navigate('/auth/reset-password');
          else if (result.context === 'CONTACT') {
            await reload();
            navigate('/profile');
          } else {
            const target = safeReturn(sessionStorage.getItem('thorsReturnTo'));
            navigate(
              '/login?message=' +
                encodeURIComponent('Tài khoản đã được xác minh. Vui lòng đăng nhập.') +
                '&returnTo=' +
                encodeURIComponent(target)
            );
          }
        }}
      >
        {(form) => (
          <ShopField
            form={form}
            name="code"
            label="Mã OTP"
            icon={<SafetyOutlined />}
            autoComplete="one-time-code"
            inputMode="numeric"
            maxLength={6}
          />
        )}
      </FieldsForm>
      <Button
        disabled={seconds > 0 || busy || !context || locked}
        onClick={async () => {
          setBusy(true);
          setError('');
          // Bấm "Gửi lại mã": xóa thông báo cũ của nút "Xác minh"
          setFormKey((k) => k + 1);
          try {
            apply(await post('/auth/otp/resend'));
          } catch (e) {
            setError(e.message);
            await refresh();
          } finally {
            setBusy(false);
          }
        }}
      >
        {locked ? `Gửi lại mã sau ${clock(lockLeft)}` : seconds ? `Gửi lại mã sau ${seconds}s` : 'Gửi lại mã'}
      </Button>
      <p className="shop-auth__switch">
        <Link to="/login">Quay lại đăng nhập</Link>
      </p>
    </ShopAuthShell>
  );
}
