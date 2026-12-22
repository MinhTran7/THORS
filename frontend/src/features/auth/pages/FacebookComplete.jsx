/**
 * Trang HOÀN TẤT ĐĂNG NHẬP FACEBOOK (/auth/facebook/complete). Facebook không cho biết email chắc chắn,
 * nên sau khi Facebook chuyển về, người dùng phải xác minh email bằng OTP:
 *   1. Nhập email (hoặc khi đang liên kết: gửi tới email của tài khoản THORS đang đăng nhập).
 *   2. Nhập mã OTP 6 số → server tạo / liên kết tài khoản và đăng nhập → chuyển tới trang phù hợp.
 */
import { useEffect, useState } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import { Alert, Button } from '@mui/material';
import FlashAlert from 'components/FlashAlert';
import { MailOutlined, SafetyOutlined } from '@ant-design/icons';
import * as Yup from 'yup';
import { FieldsForm } from '../components/AuthForm';
import { useAutoClear } from '../components/useAutoClear';
import ShopAuthShell, { ShopField } from '../components/ShopAuthShell';
import { useAuth } from '../AuthProvider';
import { landingAfterLogin, newEmail } from '../validation';
import { forgetReturn, recallReturn } from '../returnTo';
import { api, post, clearCsrf } from 'services/http';

/** Màn hình 2 bước: gửi mã về email → nhập mã OTP. Có nút gửi lại mã (đếm ngược) và nhập email khác. */
export default function FacebookComplete() {
  const [context, setContext] = useState(null);
  const [error, setError] = useState('');
  useAutoClear(error, () => setError('')); // lỗi hiện 5 giây rồi tự ẩn
  const [seconds, setSeconds] = useState(0);
  const [busy, setBusy] = useState(false);
  const { setAccount } = useAuth();
  const navigate = useNavigate();
  useEffect(() => {
    clearCsrf();
    setAccount(null);
    api('/auth/facebook/context').then((c) => {
      setContext(c);
      if (c.sent) setSeconds(c.resendSeconds);
    }).catch((e) => setError(e.message));
  }, [setAccount]);
  useEffect(() => {
    const timer = setInterval(() => setSeconds((s) => Math.max(0, s - 1)), 1000);
    return () => clearInterval(timer);
  }, []);
  return (
    <ShopAuthShell variant="card" title={context?.linking ? 'Xác minh liên kết Facebook' : 'Hoàn tất đăng ký Facebook'}
      subtitle="Xác minh email để hoàn tất. Những lần đăng nhập Facebook sau không cần OTP email lại.">
      {error && <Alert severity="error">{error}</Alert>}
      {context && !context.sent && (
        <FieldsForm initialValues={{ email: context.email }}
          schema={context.linking ? undefined : Yup.object({ email: newEmail })}
          submitLabel="Gửi mã xác minh email"
          onSubmit={async (v) => {
            setError('');
            const c = await post('/auth/facebook/email', v);
            setContext({ ...context, ...c, sent: true });
            setSeconds(c.resendSeconds);
          }}>
          {(form) => context.linking
            ? <FlashAlert severity="info">OTP sẽ gửi đến email của tài khoản THORS bạn vừa đăng nhập.</FlashAlert>
            : <ShopField form={form} name="email" label="Email của bạn" icon={<MailOutlined />} autoComplete="email" />}
        </FieldsForm>
      )}
      {context?.sent && <>
        <FlashAlert severity="info">Mã OTP đã gửi đến {context.destination}. Mã có hiệu lực 5 phút. Nhập sai 5 lần sẽ tạm khóa OTP 15 phút.</FlashAlert>
        <FieldsForm initialValues={{ code: '' }}
          schema={Yup.object({ code: Yup.string().matches(/^[0-9]{6}$/, 'Nhập đúng 6 chữ số.').required('Nhập mã OTP.') })}
          submitLabel="Xác minh và vào THORS"
          onSubmit={async (v) => {
            const r = await post('/auth/facebook/verify', v);
            clearCsrf();
            setAccount(r.account);
            const target = landingAfterLogin(r.account, sessionStorage.getItem('thorsReturnTo') || recallReturn());
            sessionStorage.removeItem('thorsReturnTo');
            forgetReturn();
            navigate(target, { replace: true });
          }}>
          {(form) => <ShopField form={form} name="code" label="Mã OTP" icon={<SafetyOutlined />} autoComplete="one-time-code"
            inputMode="numeric" maxLength={6} />}
        </FieldsForm>
        <Button disabled={busy || seconds > 0} onClick={async () => {
          setBusy(true); setError('');
          try {
            const c = await post('/auth/facebook/resend');
            setContext({ ...context, ...c }); setSeconds(c.resendSeconds);
          } catch (e) { setError(e.message); } finally { setBusy(false); }
        }}>{seconds > 0 ? `Gửi lại mã sau ${seconds}s` : 'Gửi lại mã'}</Button>
        {!context.linking && <Button onClick={() => setContext({ ...context, sent: false })}>Nhập email khác</Button>}
      </>}
      <p className="shop-auth__switch"><Link to="/login">Quay lại đăng nhập</Link></p>
    </ShopAuthShell>
  );
}
