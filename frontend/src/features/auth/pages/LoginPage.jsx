import ShopAuthShell, { ShopField } from '../components/ShopAuthShell';
import { FacebookIcon, GoogleIcon } from '../components/ShopAuthArt';
import { LockOutlined, MailOutlined } from '@ant-design/icons';
import { Link, useNavigate, useLocation } from 'react-router-dom';
import { Alert, AlertTitle, Button, Divider } from '@mui/material';
import * as Yup from 'yup';
import { FieldsForm } from '../components/AuthForm';
import { useCapabilities } from '../components/ChannelPicker';
import { useAuth } from '../AuthProvider';
import { identity, landingAfterLogin, safeReturn } from '../validation';
import { forgetReturn, recallReturn, rememberReturn } from '../returnTo';
import { post } from 'services/http';
import { useEffect, useState } from 'react';
import { useAutoClear } from '../components/useAutoClear';
/**
 * MÀN HÌNH ĐĂNG NHẬP (đường dẫn /login, khai báo ở routes/index.jsx).
 *
 * Luồng đăng nhập bằng email + mật khẩu:
 *   1. FieldsForm (components/AuthForm.jsx) kiểm tra dữ liệu nhập theo `schema` bên dưới.
 *   2. Hợp lệ → gọi hàm login() → post('/auth/login') trong services/http.js.
 *   3. Backend: AuthController.login → AuthService.authenticate → SessionAccess.login.
 *   4. Kết quả:
 *        - lỗi (400/401/403/429): AuthForm hiện khung đỏ với câu lỗi từ server;
 *        - verificationRequired = true: chuyển sang bước "Gửi mã xác minh";
 *        - thành công: lưu tài khoản vào AuthProvider rồi chuyển trang.
 *
 * Bảng dưới là câu báo lỗi khi Google / Facebook chuyển về /login?error=<mã>.
 * Đăng nhập bằng email KHÔNG dùng bảng này.
 */
const googleMessages = {
  facebook_failed: 'Đăng nhập Facebook bị hủy hoặc chưa thành công. Vui lòng thử lại.',
  facebook_expired: 'Phiên Facebook đã hết hạn. Vui lòng thử lại.',
  facebook_in_use: 'Facebook đã liên kết tài khoản khác.',
  facebook_already_linked: 'Tài khoản THORS đã liên kết Facebook khác.',
  facebook_email_required: 'Hãy đăng nhập THORS và xác minh email trong hồ sơ trước.',
  link_expired: 'Phiên liên kết đã hết hiệu lực. Hãy đăng nhập lại.',
  facebook_link_required: 'Email đã có tài khoản THORS. Đăng nhập rồi liên kết Facebook trong hồ sơ.',
  google_link_required: 'Email này đã có tài khoản THORS. Hãy đăng nhập bằng mật khẩu rồi liên kết Google trong hồ sơ.',
  google_email_mismatch: 'Email Google phải trùng email tài khoản THORS.',
  account_blocked: 'Tài khoản chưa kích hoạt, đã bị khóa hoặc vô hiệu hóa.',
  google_in_use: 'Google đã liên kết với tài khoản khác.',
  google_failed: 'Đăng nhập Google chưa thành công. Vui lòng thử lại.'
};
/** Tiêu đề khung lỗi: cho biết lỗi đến từ nút Google hay nút Facebook. */
const socialTitle = (code) =>
  code.startsWith('google') ? 'Đăng nhập bằng Google chưa được' : code.startsWith('facebook') ? 'Tiếp tục với Facebook chưa được' : 'Chưa đăng nhập được';
/**
 * Trang ĐĂNG NHẬP: form email + mật khẩu, nút Google / Facebook (nếu server bật).
 * Tài khoản chưa xác minh email thì chuyển sang bước gửi mã xác minh.
 * Đăng nhập xong quay lại trang returnTo (chỉ nhận đường dẫn nội bộ an toàn).
 */
export default function LoginPage() {
  const capabilities = useCapabilities();
  const { setAccount } = useAuth();
  const navigate = useNavigate();
  const location = useLocation();
  // pending: khác null khi tài khoản chưa xác minh email → màn hình đổi sang bước gửi mã xác minh
  const [pending, setPending] = useState(null);
  // Tham số trên URL: returnTo = trang cần quay lại sau khi đăng nhập; message/error = thông báo hiện ở đầu form
  const params = new URLSearchParams(location.search);
  // safeReturn (validation.js) chỉ nhận đường dẫn nội bộ an toàn, sai thì về /workspace
  // Không có ?returnTo (quay về từ Google lỗi, sau khi đặt lại mật khẩu...) thì dùng trang đã nhớ trước đó (returnTo.js)
  const returnParam = params.get('returnTo');
  const returnTo = safeReturn(returnParam || recallReturn());
  // Có ?returnTo thì nhớ lại, để rẽ sang Google / Quên mật khẩu rồi quay về vẫn đúng trang
  useEffect(() => {
    if (returnParam) rememberReturn(safeReturn(returnParam));
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);
  // Thông báo thành công chỉ hiện một lần: giữ lại trong state rồi xoá khỏi URL, F5 sẽ không hiện lại
  const [message, setMessage] = useState(() => params.get('message'));
  // Lỗi khi Google / Facebook chuyển về (?error=<mã>): cũng chỉ hiện một lần, không dính sang bước sau
  const [socialError, setSocialError] = useState(() => params.get('error'));
  // Thông báo thành công hiện khoảng 3 giây, lỗi hiện 5 giây rồi tự ẩn
  useEffect(() => {
    if (!message) return;
    const timer = setTimeout(() => setMessage(null), 3000);
    return () => clearTimeout(timer);
  }, [message]);
  useAutoClear(socialError, () => setSocialError(null));
  // Xóa message / error khỏi URL ngay khi đọc xong: F5 hoặc chuyển bước sẽ không hiện lại
  useEffect(() => {
    if (!params.has('message') && !params.has('error')) return;
    params.delete('message');
    params.delete('error');
    const rest = params.toString();
    navigate({ pathname: location.pathname, search: rest ? '?' + rest : '' }, { replace: true });
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  /**
   * Chạy khi bấm "Đăng nhập" VÀ dữ liệu đã qua kiểm tra (FieldsForm chỉ gọi hàm này khi không còn lỗi).
   * values = { identifier: email, password: mật khẩu }.
   * Nếu server báo lỗi, post() ném lỗi ra ngoài → FieldsForm bắt và hiện khung đỏ (không xử lý ở đây).
   */
  async function login(values) {
    // Gửi POST /api/auth/login (services/http.js tự lấy CSRF token trước nếu chưa có)
    const result = await post('/auth/login', values);
    // Tài khoản chưa xác minh email: backend KHÔNG tạo phiên đăng nhập.
    // Nhớ lại email + mật khẩu để bước sau gọi POST /auth/activation gửi mã xác minh.
    if (result.verificationRequired) {
      setSocialError(null);
      setPending({ ...values, channel: result.channel, deliveryAvailable: result.deliveryAvailable });
      sessionStorage.setItem('thorsReturnTo', returnTo);
      return;
    }
    // Đăng nhập thành công: lưu tài khoản vào AuthProvider để cả app biết ai đang đăng nhập
    setAccount(result.account);
    sessionStorage.removeItem('thorsReturnTo');
    forgetReturn();
    // Tài khoản do Admin / Owner tạo: phải đổi mật khẩu trước khi vào hệ thống
    if (result.passwordChangeRequired) {
      navigate('/profile/password', { replace: true });
      return;
    }
    // Chuyển trang (validation.js): khách hàng về trang đang xem dở, vai trò khác vào /workspace.
    // replace: true → bấm Back không quay lại trang đăng nhập
    navigate(landingAfterLogin(result.account, returnTo), { replace: true });
  }
  return (
    <ShopAuthShell
      title={pending ? 'Xác minh tài khoản' : 'Đăng nhập'}
      subtitle={pending ? 'Xác minh email trước khi sử dụng tài khoản.' : 'Đăng nhập để tiếp tục trải nghiệm mua sắm của bạn.'}
    >
      {message && <Alert severity="success">{message}</Alert>}
      {socialError && !pending && (
        <Alert severity="error">
          <AlertTitle>{socialTitle(socialError)}</AlertTitle>
          {googleMessages[socialError] || 'Vui lòng thử lại.'}
        </Alert>
      )}
      {pending ? (
        <>
          <FieldsForm
            initialValues={{}}
            onSubmit={async () => {
              await post('/auth/activation', { identifier: pending.identifier, password: pending.password });
              navigate('/auth/verify');
            }}
            submitLabel="Gửi mã xác minh"
          >
            {() => (
              <Alert severity={pending.deliveryAvailable ? 'info' : 'warning'}>
                {pending.deliveryAvailable
                  ? `Mã xác minh sẽ gửi qua ${pending.channel === 'EMAIL' ? 'email' : 'SMS'} đến liên hệ bạn vừa nhập.`
                  : `Dịch vụ ${pending.channel === 'EMAIL' ? 'email OTP' : 'SMS'} chưa được cấu hình.`}
              </Alert>
            )}
          </FieldsForm>
          <Button onClick={() => setPending(null)}>Quay lại đăng nhập</Button>
        </>
      ) : (
        <>
          {/* Form đăng nhập email. initialValues: 2 ô ban đầu trống.
              schema: luật kiểm tra dữ liệu nhập (Yup) — email đúng dạng + không trống (identity trong validation.js),
              mật khẩu chỉ cần không trống (đăng nhập không ép độ dài như lúc đăng ký).
              onSubmit={login}: FieldsForm gọi login() khi dữ liệu hợp lệ. */}
          <FieldsForm
            initialValues={{ identifier: '', password: '' }}
            schema={Yup.object({ identifier: identity, password: Yup.string().required('Nhập mật khẩu.') })}
            onSubmit={login}
            submitLabel="Đăng nhập"
          >
            {(form) => (
              <>
                <ShopField form={form} name="identifier" label="Email" icon={<MailOutlined />} autoComplete="username" />
                <ShopField
                  form={form}
                  name="password"
                  label="Mật khẩu"
                  type="password"
                  icon={<LockOutlined />}
                  autoComplete="current-password"
                />
                <Link to="/forgot-password" className="shop-auth__forgot">
                  Quên mật khẩu?
                </Link>
              </>
            )}
          </FieldsForm>
          <Divider>hoặc</Divider>
          <Button
            variant="outlined"
            size="large"
            startIcon={<GoogleIcon />}
            disabled={!capabilities?.google}
            onClick={() => {
              sessionStorage.setItem('thorsReturnTo', returnTo);
              sessionStorage.removeItem('thorsLinking'); // đây là đăng nhập, không phải liên kết tài khoản
              window.location.assign('/oauth2/authorization/google');
            }}
          >
            Đăng nhập bằng Google
          </Button>
          <Button
            variant="outlined"
            size="large"
            startIcon={<FacebookIcon />}
            disabled={!capabilities?.facebook}
            onClick={() => {
              sessionStorage.setItem('thorsReturnTo', returnTo);
              sessionStorage.removeItem('thorsLinking'); // đây là đăng nhập, không phải liên kết tài khoản
              window.location.assign('/oauth2/authorization/facebook');
            }}
          >
            Tiếp tục với Facebook
          </Button>
          <p className="shop-auth__switch">
            Chưa có tài khoản? <Link to={`/register${location.search}`}>Đăng ký</Link>
          </p>
        </>
      )}
    </ShopAuthShell>
  );
}
