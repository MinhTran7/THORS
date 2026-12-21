/**
 * Trang Google / Facebook chuyển về (/auth/google/callback, /auth/facebook/callback) sau khi đăng nhập thành công (server đã tạo phiên).
 * Trang hỏi lại GET /api/auth/me để biết ai vừa đăng nhập rồi chuyển tới trang phù hợp.
 */
import { useEffect } from 'react';
import { useNavigate } from 'react-router-dom';
import { CircularProgress, Stack, Typography } from '@mui/material';
import { api, clearCsrf } from 'services/http';
import { useAuth } from '../AuthProvider';
import { landingAfterLogin, safeReturn } from '../validation';
import { forgetReturn, recallReturn } from '../returnTo';
/**
 * Hiện "Đang đăng nhập…" trong lúc hỏi server. Xong thì: đang liên kết từ trang Hồ sơ → quay lại Hồ sơ;
 * còn lại → trang đã lưu (thorsReturnTo) hoặc trang mặc định theo vai trò. Lỗi thì về trang đăng nhập.
 *
 * @param provider google hoặc facebook
 */
export default function GoogleCallback({ provider = 'google' }) {
  const { setAccount } = useAuth();
  const navigate = useNavigate();
  useEffect(() => {
    clearCsrf();
    api('/auth/me')
      .then((a) => {
        setAccount(a);
        // sessionStorage có thể mất khi đi qua trang Google: dùng bản đã nhớ trong localStorage (returnTo.js)
        const saved = sessionStorage.getItem('thorsReturnTo') || recallReturn();
        // Đang liên kết Google từ trang Hồ sơ (đã đăng nhập sẵn) thì quay lại Hồ sơ cho mọi vai trò
        const linking = sessionStorage.getItem('thorsLinking') === '1';
        sessionStorage.removeItem('thorsReturnTo');
        sessionStorage.removeItem('thorsLinking');
        forgetReturn();
        navigate(linking ? safeReturn(saved) : landingAfterLogin(a, saved), { replace: true });
      })
      .catch(() => navigate('/login?error=' + provider + '_failed', { replace: true }));
  }, [navigate, setAccount, provider]);
  return (
    <Stack spacing={2} sx={{ pt: 12, alignItems: 'center' }}>
      <CircularProgress />
      <Typography>Đang đăng nhập…</Typography>
    </Stack>
  );
}
