import { Box, CircularProgress, Typography } from '@mui/material';
import { StarFilled } from '@ant-design/icons';
import { C as STORE } from 'features/shop/storeTheme';
import { C, YELLOW, cardSx } from '../theme';
import { fullAddress } from '../utils';

// Bản đồ Google theo địa chỉ
export function AddressMap({ query }) {
  return (
    <Box
      component="iframe"
      title="Bản đồ địa chỉ"
      src={`https://maps.google.com/maps?q=${encodeURIComponent(query)}&z=16&output=embed`}
      loading="lazy"
      referrerPolicy="no-referrer-when-downgrade"
      sx={{ display: 'block', width: '100%', height: 260, border: `1px solid ${C.border}`, borderRadius: 2.5 }}
    />
  );
}

// Nhãn Mặc định
export function DefaultBadge({ label = 'Mặc định', fontSize = 11.5, sx }) {
  return (
    <Box
      sx={{
        display: 'inline-flex',
        alignItems: 'center',
        gap: 0.5,
        flexShrink: 0,
        px: 1.25,
        py: 0.35,
        borderRadius: 99,
        bgcolor: YELLOW.bg,
        border: `1px solid ${YELLOW.border}`,
        color: YELLOW.text,
        fontSize,
        fontWeight: 800,
        ...sx
      }}
    >
      <StarFilled style={{ fontSize: 11, color: YELLOW.star }} />
      {label}
    </Box>
  );
}

// Đang tải hoặc báo lỗi
export function PageStatus({ error }) {
  if (error) return <Typography sx={{ textAlign: 'center', py: 12, color: C.error }}>{error}</Typography>;
  return (
    <Box sx={{ display: 'flex', justifyContent: 'center', py: 12 }}>
      <CircularProgress size={36} sx={{ color: STORE.accent }} />
    </Box>
  );
}

// Một dòng nhãn - nội dung
function Row({ label, children }) {
  return (
    <Box
      sx={{
        display: 'grid',
        gridTemplateColumns: { xs: '1fr', sm: '180px 1fr' },
        gap: { xs: 0.25, sm: 2 },
        py: 1.5,
        borderTop: `1px solid ${C.borderLight}`,
        '&:first-of-type': { borderTop: 0, pt: 0 }
      }}
    >
      <Typography sx={{ fontSize: 14, color: C.muted }}>{label}</Typography>
      <Typography sx={{ fontSize: 15, fontWeight: 700, color: C.text, wordBreak: 'break-word' }}>{children}</Typography>
    </Box>
  );
}

// Thẻ chi tiết địa chỉ kèm bản đồ
export function AddressDetailCard({ address }) {
  return (
    <Box sx={{ ...cardSx, boxShadow: 'none', border: `1px solid ${C.border}`, p: { xs: 2.5, sm: 4 } }}>
      {address.isDefault && <DefaultBadge label="Địa chỉ mặc định" fontSize={12} sx={{ mb: 2.5 }} />}

      <Box>
        <Row label="Tên người nhận">{address.recipientName}</Row>
        <Row label="Số điện thoại">{address.phone}</Row>
        <Row label="Số nhà, tên đường">{address.addressDetail}</Row>
        <Row label="Phường/Xã">{address.wardName}</Row>
        <Row label="Tỉnh/Thành phố">{address.provinceName}</Row>
      </Box>

      <Box sx={{ mt: 3 }}>
        <Typography sx={{ fontSize: 14, color: C.muted, mb: 1 }}>Vị trí trên bản đồ</Typography>
        <AddressMap query={fullAddress(address.addressDetail, address.wardName, address.provinceName)} />
      </Box>
    </Box>
  );
}
