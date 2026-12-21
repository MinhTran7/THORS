import { Link as RouterLink } from 'react-router-dom';
import { Alert, Box, Button, Skeleton, Typography } from '@mui/material';
import { C, SERIF } from 'features/shop/storeTheme';
import { StoreAccountShell, storePanelSx, storePanelTitleSx } from '../components/StoreAccount';
import { Stack } from '../components/Flex';
import {
  CalendarOutlined,
  EditOutlined,
  KeyOutlined,
  MailOutlined,
  PhoneOutlined,
  UserOutlined
} from '@ant-design/icons';
import { useAuth } from 'features/auth/AuthProvider';
import { useCrumbs } from 'layouts/crumbs';
import { formatMonthYear } from '../format';
import { useProfile } from '../hooks';
import { brand, cardSx, fs } from '../tokens';
import { BrandButton, OutlineButton } from '../components/Brand';
import { RoleChip } from '../components/Chips';
import { PageHeader } from '../components/Blocks';
import UserAvatar from '../components/UserAvatar';

const CRUMBS = ['Hồ sơ'];

// TODO: đưa các màu này vào tokens.js (brand) khi có dịp.
const surface = { base: '#FBFBF8', hover: '#F6F7F0', hoverBorder: '#DCDDD5' };

const iconBoxSx = {
  borderRadius: '10px',
  bgcolor: brand.cyanSoft,
  color: brand.inkOnCyan,
  display: 'flex',
  alignItems: 'center',
  justifyContent: 'center',
  flexShrink: 0
};

// TODO: có thể chuyển SectionHeader và SecurityRow sang components/Blocks.jsx để dùng chung.
function SectionHeader({ icon, title, subtitle }) {
  return (
    <Stack direction="row" alignItems="center" spacing={1.25} sx={{ mb: 2 }}>
      <Box sx={{ ...iconBoxSx, width: 38, height: 38, fontSize: 18 }}>{icon}</Box>
      <Box>
        <Typography variant="h5" component="h2" sx={{ color: brand.ink, fontSize: fs.cardTitle, fontWeight: 600 }}>
          {title}
        </Typography>
        {subtitle && <Typography sx={{ color: brand.muted, fontSize: fs.caption }}>{subtitle}</Typography>}
      </Box>
    </Stack>
  );
}

// Một ô thông tin trong giao diện quản trị
function InfoItem({ label, value, icon }) {
  return (
    <Box
      sx={{
        bgcolor: surface.base,
        border: `1px solid ${brand.line}`,
        borderRadius: '12px',
        p: 2,
        transition: 'background-color 0.2s ease, border-color 0.2s ease',
        '&:hover': { bgcolor: surface.hover, borderColor: surface.hoverBorder },
        minWidth: 0,
        flex: 1
      }}
    >
      <Stack direction="row" spacing={1.5} alignItems="flex-start">
        {icon && <Box sx={{ ...iconBoxSx, width: 42, height: 42, fontSize: 18 }}>{icon}</Box>}
        <Box sx={{ minWidth: 0, flex: 1 }}>
          <Typography sx={{ color: brand.muted, fontSize: fs.caption, fontWeight: 500, lineHeight: 1.2 }}>{label}</Typography>
          <Typography
            component="div"
            sx={{
              color: brand.ink,
              fontWeight: 600,
              fontSize: fs.body,
              mt: 0.35,
              whiteSpace: 'nowrap',
              overflow: 'hidden',
              textOverflow: 'ellipsis'
            }}
            title={typeof value === 'string' ? value : undefined}
          >
            {value || '—'}
          </Typography>
        </Box>
      </Stack>
    </Box>
  );
}

/* ------------------------------------------------------------------ Khách hàng (giao diện cửa hàng) */

// Một dòng thông tin trong giao diện cửa hàng
function StoreInfoRow({ label, children }) {
  return (
    <Box
      sx={{
        display: 'flex',
        justifyContent: 'space-between',
        alignItems: 'baseline',
        gap: 2,
        py: 1.75,
        borderTop: `1px solid ${C.line}`,
        fontSize: 14
      }}
    >
      <Box component="span" sx={{ color: C.muted, flexShrink: 0 }}>
        {label}
      </Box>
      <Box component="span" sx={{ textAlign: 'right', fontWeight: 500, minWidth: 0, overflowWrap: 'anywhere' }}>
        {children || '—'}
      </Box>
    </Box>
  );
}

// Hồ sơ theo giao diện cửa hàng, dành cho khách
function CustomerProfile({ data, loading, fullName, passwordEnabled, errorText }) {
  return (
    <StoreAccountShell title="Hồ sơ của tôi" subtitle="Thông tin cá nhân và bảo mật tài khoản của bạn.">
      {errorText && (
        <Alert severity="error" sx={{ mb: 3 }}>
          {errorText}
        </Alert>
      )}

      <Box sx={{ display: 'grid', gridTemplateColumns: { xs: '1fr', md: '320px minmax(0, 1fr)' }, gap: 3, alignItems: 'start' }}>
        {/* Cột trái: ảnh, tên và nút thao tác */}
        <Box sx={{ ...storePanelSx, p: { xs: 3, sm: 4 }, textAlign: 'center' }}>
          {loading ? (
            <Skeleton variant="circular" width={112} height={112} sx={{ mx: 'auto' }} />
          ) : (
            <UserAvatar
              name={fullName}
              src={data?.avatarUrl}
              size={112}
              sx={{ mx: 'auto', bgcolor: C.photo, color: C.ink, fontFamily: SERIF }}
            />
          )}
          <Box
            component="h2"
            sx={{ m: 0, mt: 2.5, fontFamily: SERIF, fontWeight: 400, fontSize: 26, lineHeight: 1.2, overflowWrap: 'anywhere' }}
          >
            {fullName}
          </Box>
          {data?.createdAt && <Box sx={{ fontSize: 13, color: C.muted, mt: 1 }}>Thành viên từ {formatMonthYear(data.createdAt)}</Box>}
          <Stack spacing={1.25} sx={{ mt: 3.5 }}>
            <Button component={RouterLink} to="/profile/edit" variant="contained" fullWidth sx={{ py: 1.5 }}>
              CẬP NHẬT HỒ SƠ
            </Button>
            {passwordEnabled && (
              <Button component={RouterLink} to="/profile/password" variant="outlined" fullWidth sx={{ py: 1.5 }}>
                ĐỔI MẬT KHẨU
              </Button>
            )}
          </Stack>
        </Box>

        {/* Cột phải: thông tin cá nhân */}
        <Box component="section" sx={{ ...storePanelSx, p: { xs: 3, sm: 4 } }}>
          <Box component="h2" sx={{ ...storePanelTitleSx, mb: 1 }}>
            Thông tin cá nhân
          </Box>
          <StoreInfoRow label="Họ và tên">{loading ? <Skeleton width={140} /> : data?.fullName}</StoreInfoRow>
          <StoreInfoRow label="Email">{loading ? <Skeleton width={180} /> : data?.email}</StoreInfoRow>
          <StoreInfoRow label="Số điện thoại">{loading ? <Skeleton width={110} /> : data?.phone}</StoreInfoRow>
        </Box>
      </Box>
    </StoreAccountShell>
  );
}

// Trang Hồ sơ: khách thấy giao diện cửa hàng, các vai trò khác thấy giao diện quản trị; dữ liệu như nhau
export default function ProfilePage() {
  useCrumbs(CRUMBS);
  const { account } = useAuth();
  const { data, error: loadError, isLoading } = useProfile();

  // Chỉ hiện skeleton khi đang tải lần đầu; nếu lỗi thì hiện '—' thay vì quay mãi.
  const loading = isLoading && !data;
  const fullName = data?.fullName ?? account.fullName;
  const role = data?.role ?? account.role;
  const passwordEnabled = data?.passwordEnabled ?? account.passwordEnabled;
  const errorText = loadError ? loadError.message || 'Không thể tải hồ sơ. Vui lòng thử lại.' : '';

  if (role === 'CUSTOMER') {
    return <CustomerProfile data={data} loading={loading} fullName={fullName} passwordEnabled={passwordEnabled} errorText={errorText} />;
  }

  return (
    <Box>
      <PageHeader title="Hồ sơ cá nhân" />
      {errorText && (
        <Alert severity="error" sx={{ mb: 2.5, borderRadius: '10px' }}>
          {errorText}
        </Alert>
      )}

      {/* Cùng bố cục 3 : 2 với trang Cập nhật hồ sơ: trái là thông tin, phải là ảnh + nút; hai khung cao bằng nhau */}
      <Box
        sx={{
          display: 'grid',
          gridTemplateColumns: { xs: '1fr', md: 'minmax(0, 3fr) minmax(0, 2fr)' },
          gap: 3,
          alignItems: 'stretch'
        }}
      >
        {/* Thông tin cá nhân: mỗi ô một dòng */}
        <Box sx={{ ...cardSx, p: { xs: 3, md: 4 } }}>
          <SectionHeader icon={<UserOutlined />} title="Thông tin cá nhân" />
          <Stack spacing={2}>
            <InfoItem
              label="Họ và tên"
              value={loading ? <Skeleton width="70%" /> : data?.fullName}
              icon={<UserOutlined style={{ fontSize: 18 }} />}
            />
            <InfoItem
              label="Địa chỉ email"
              value={loading ? <Skeleton width="85%" /> : data?.email}
              icon={<MailOutlined style={{ fontSize: 18 }} />}
            />
            <InfoItem
              label="Số điện thoại"
              value={loading ? <Skeleton width="60%" /> : data?.phone}
              icon={<PhoneOutlined style={{ fontSize: 18 }} />}
            />
            <InfoItem
              label="Thành viên từ"
              value={loading ? <Skeleton width="50%" /> : data?.createdAt && formatMonthYear(data.createdAt)}
              icon={<CalendarOutlined style={{ fontSize: 18 }} />}
            />
          </Stack>
        </Box>

        {/* Ảnh, tên, vai trò; nút Cập nhật hồ sơ / Đổi mật khẩu ở đáy khung */}
        <Box sx={{ ...cardSx, overflow: 'hidden', display: 'flex', flexDirection: 'column' }}>
          <Box sx={{ background: `linear-gradient(135deg, ${brand.cyanSoft} 0%, #D2F4F7 45%, ${brand.yellowSoft} 100%)`, height: 96 }} />
          <Box
            sx={{
              px: { xs: 3, md: 4 },
              pb: { xs: 3, md: 4 },
              flex: 1,
              display: 'flex',
              flexDirection: 'column',
              alignItems: 'center',
              textAlign: 'center'
            }}
          >
            <Box sx={{ mt: '-72px', position: 'relative', zIndex: 2 }}>
              {loading ? (
                <Skeleton variant="circular" width={144} height={144} />
              ) : (
                <UserAvatar
                  name={fullName}
                  src={data?.avatarUrl}
                  size={144}
                  sx={{ border: '4px solid #fff', boxShadow: '0 4px 14px rgba(0, 0, 0, 0.1)', bgcolor: brand.cyanSoft }}
                />
              )}
            </Box>
            <Typography
              variant="h4"
              component="h2"
              sx={{ mt: 2, color: brand.ink, fontSize: 22, fontWeight: 700, letterSpacing: -0.2, overflowWrap: 'anywhere' }}
            >
              {fullName}
            </Typography>
            <Box sx={{ mt: 1 }}>
              <RoleChip role={role} />
            </Box>
            <Box sx={{ flex: 1, minHeight: 24 }} />
            <Stack spacing={1.25} sx={{ width: '100%' }}>
              <BrandButton component={RouterLink} to="/profile/edit" startIcon={<EditOutlined />} fullWidth sx={{ fontSize: fs.body, py: 1.1 }}>
                Cập nhật hồ sơ
              </BrandButton>
              {passwordEnabled && (
                <OutlineButton component={RouterLink} to="/profile/password" startIcon={<KeyOutlined />} fullWidth sx={{ fontSize: fs.body, py: 1.1 }}>
                  Đổi mật khẩu
                </OutlineButton>
              )}
            </Stack>
          </Box>
        </Box>
      </Box>
    </Box>
  );
}
