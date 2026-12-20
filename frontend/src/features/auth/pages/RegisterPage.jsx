/**
 * Trang ĐĂNG KÝ (/register): nhập họ tên, email, mật khẩu; server gửi OTP rồi chuyển sang trang nhập mã.
 */
import ShopAuthShell, { ShopField } from '../components/ShopAuthShell';
import { FacebookIcon, GoogleIcon } from '../components/ShopAuthArt';
import { LockOutlined, MailOutlined, SafetyOutlined, UserOutlined } from '@ant-design/icons';
import { Link, useLocation, useNavigate } from 'react-router-dom';
import { Button, Divider } from '@mui/material';
import { FieldsForm } from '../components/AuthForm';
import { useCapabilities } from '../components/ChannelPicker';
import { PASSWORD_HINT, registerSchema, safeReturn, tidyEmail, tidyName } from '../validation';
import { post } from 'services/http';
/**
 * Form đăng ký. Gửi POST /api/auth/register (tên và email đã chuẩn hóa), nhớ trang cần quay lại,
 * rồi sang /auth/verify kèm thông tin lần gửi mã (khỏi hỏi lại server).
 */
export default function RegisterPage() {
  const navigate = useNavigate();
  const location = useLocation();
  const capabilities = useCapabilities();
  // Trang cần quay lại sau khi đăng ký / xác minh xong (vd /cart). Không có thì về trang chủ.
  const returnParam = new URLSearchParams(location.search).get('returnTo');
  const returnTo = returnParam ? safeReturn(returnParam) : '/';
  /** Nhớ trang cần quay lại sau khi xác minh xong (sessionStorage thorsReturnTo). */
  const rememberReturn = () => sessionStorage.setItem('thorsReturnTo', returnTo);
  return (
    <ShopAuthShell variant="register" title="Tạo tài khoản" subtitle="Chào bạn! Cùng bắt đầu hành trình với THORS.">
      <FieldsForm
        initialValues={{ fullName: '', identifier: '', password: '', confirmPassword: '' }}
        schema={registerSchema}
        submitLabel="Đăng ký và nhận OTP"
        onSubmit={async (v) => {
          // 1.22: server trả sẵn email đã che + thời gian gửi lại → mang sang trang nhập mã, khỏi hỏi lại.
          const challenge = await post('/auth/register', {
            ...v,
            fullName: tidyName(v.fullName),
            identifier: tidyEmail(v.identifier)
          });
          rememberReturn(); // xác minh OTP xong (VerifyPage) sẽ đăng nhập rồi quay lại trang này
          navigate('/auth/verify', { state: { challenge } });
        }}
      >
        {(form) => (
          <>
            <ShopField
              form={form}
              name="fullName"
              label="Họ tên"
              icon={<UserOutlined />}
              autoComplete="name"
              // Rời ô họ tên: tự gộp khoảng trắng thừa giữa các chữ còn 1, bỏ khoảng trắng đầu/cuối
              onBlur={(e) => {
                form.setFieldValue('fullName', tidyName(e.target.value));
                form.handleBlur(e);
              }}
            />
            <ShopField
              form={form}
              name="identifier"
              label="Email"
              icon={<MailOutlined />}
              autoComplete="username"
              // Rời ô email: tự bỏ khoảng trắng đầu/cuối và đổi sang chữ thường
              onBlur={(e) => {
                form.setFieldValue('identifier', tidyEmail(e.target.value));
                form.handleBlur(e);
              }}
            />
            <ShopField
              form={form}
              name="password"
              label="Mật khẩu"
              type="password"
              icon={<LockOutlined />}
              hint={`${PASSWORD_HINT} Bạn sẽ nhận mã OTP để xác minh email.`}
              autoComplete="new-password"
            />
            <ShopField
              form={form}
              name="confirmPassword"
              label="Xác nhận mật khẩu"
              type="password"
              icon={<SafetyOutlined />}
              autoComplete="new-password"
            />
          </>
        )}
      </FieldsForm>
      <Divider>hoặc đăng ký với</Divider>
      <div className="shop-auth__social-row">
        <Button
          variant="outlined"
          size="large"
          startIcon={<GoogleIcon />}
          disabled={!capabilities?.google}
          onClick={() => {
            rememberReturn();
            window.location.assign('/oauth2/authorization/google');
          }}
        >
          Google
        </Button>
        <Button
          variant="outlined"
          size="large"
          startIcon={<FacebookIcon />}
          disabled={!capabilities?.facebook}
          onClick={() => {
            rememberReturn();
            window.location.assign('/oauth2/authorization/facebook');
          }}
        >
          Facebook
        </Button>
      </div>
      <p className="shop-auth__switch">
        Đã có tài khoản? <Link to={`/login${location.search}`}>Đăng nhập</Link>
      </p>
    </ShopAuthShell>
  );
}
