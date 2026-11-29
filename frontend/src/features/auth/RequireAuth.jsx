import { Navigate, Outlet, useLocation, useOutletContext } from 'react-router-dom';
import { Alert, CircularProgress, Stack } from '@mui/material';
import { useAuth } from './AuthProvider';
// Route bọc (chỉ kiểm tra quyền) phải chuyển tiếp context của layout cha xuống trang con:
// useOutletContext() chỉ đọc được Outlet gần nhất, bọc thêm 1 tầng <Outlet /> trần là mất
// (vd danh sách danh mục của StorefrontLayout -> bộ lọc Danh mục chỉ còn "Tất cả").
export default function RequireAuth({ roles }) {
  const context = useOutletContext();
  const { account, loading, failure } = useAuth();
  const location = useLocation();
  if (loading)
    return (
      <Stack sx={{ pt: 12, alignItems: 'center' }}>
        <CircularProgress />
      </Stack>
    );
  if (failure) return <Alert severity="error">{failure}</Alert>;
  if (!account) return <Navigate to={`/login?returnTo=${encodeURIComponent(location.pathname + location.search)}`} replace />;
  // Chưa đổi mật khẩu lần đầu thì chỉ được ở trang đổi mật khẩu
  if (account.passwordChangeRequired && location.pathname !== '/profile/password') return <Navigate to="/profile/password" replace />;
  if (roles && !roles.includes(account.role)) return <Navigate to={homeFor(account.role)} replace />;
  return <Outlet context={context} />;
}

// Trang chủ theo vai trò: khách về cửa hàng, các vai trò quản trị về Bảng điều khiển
const homeFor = (role) => (role === 'CUSTOMER' ? '/' : '/workspace');

/**
 * Trang cửa hàng công khai (trang chủ, sản phẩm, phối đồ, tra cứu đơn): người chưa đăng nhập và khách hàng xem được;
 * tài khoản quản trị (chủ shop, người nhà, admin…) đã đăng nhập thì không vào trang của khách, đưa về Bảng điều khiển.
 */
export function GuestOrCustomer() {
  const context = useOutletContext();
  const { account, loading } = useAuth();
  if (loading)
    return (
      <Stack sx={{ pt: 12, alignItems: 'center' }}>
        <CircularProgress />
      </Stack>
    );
  if (account && account.role !== 'CUSTOMER') return <Navigate to="/workspace" replace />;
  return <Outlet context={context} />;
}
