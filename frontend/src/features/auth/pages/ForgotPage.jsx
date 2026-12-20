/**
 * Trang QUÊN MẬT KHẨU (/forgot-password): nhập email đã xác minh, server gửi OTP, rồi chuyển sang trang nhập mã.
 */
import { Link, useNavigate } from 'react-router-dom';
import { MailOutlined } from '@ant-design/icons';
import * as Yup from 'yup';
import ShopAuthShell, { ShopField } from '../components/ShopAuthShell';
import { FieldsForm } from '../components/AuthForm';
import { newEmail } from '../validation';
import { post } from 'services/http';

/** Form một ô email; gửi thành công thì sang /auth/verify?reset=1. */
export default function ForgotPage() {
  const navigate = useNavigate();

  /** Gửi POST /api/auth/forgot-password rồi sang trang nhập mã OTP. */
  async function sendCode(values) {
    await post('/auth/forgot-password', values);
    navigate('/auth/verify?reset=1');
  }

  return (
    <ShopAuthShell variant="card" title="Quên mật khẩu" subtitle="Nhận OTP qua email đã xác minh.">
      <FieldsForm
        initialValues={{ identifier: '' }}
        // Email sai định dạng → báo lỗi ngay, không gửi yêu cầu OTP (luật chung newEmail trong validation.js)
        schema={Yup.object({ identifier: newEmail })}
        submitLabel="Gửi mã xác minh"
        onSubmit={sendCode}
      >
        {(form) => <ShopField form={form} name="identifier" label="Email" icon={<MailOutlined />} autoComplete="username" />}
      </FieldsForm>
      <p className="shop-auth__switch">
        <Link to="/login">Quay lại đăng nhập</Link>
      </p>
    </ShopAuthShell>
  );
}
