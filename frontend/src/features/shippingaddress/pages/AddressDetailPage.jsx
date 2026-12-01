import { useEffect, useState } from 'react';
import { Box, CircularProgress, Typography } from '@mui/material';
import { EditOutlined, EnvironmentOutlined, StarFilled } from '@ant-design/icons';
import { useNavigate, useParams } from 'react-router-dom';
import { useCrumbs } from 'layouts/crumbs';
import { StoreAccountShell } from 'features/account/components/StoreAccount';
import { C as STORE } from 'features/shop/storeTheme';
import { getShippingAddress } from 'services/shippingAddressService';
import { C, YELLOW, addButtonSx, cardSx } from '../theme';
import { fullAddress } from '../utils';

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

// Chi tiết một địa chỉ giao hàng của khách: người nhận, địa chỉ, bản đồ và nút Chỉnh sửa
export default function AddressDetailPage() {
  useCrumbs(['Tài khoản', 'Địa chỉ của tôi', 'Chi tiết địa chỉ']);
  const { id } = useParams();
  const navigate = useNavigate();
  const [address, setAddress] = useState(null);
  const [error, setError] = useState('');

  useEffect(() => {
    getShippingAddress(id)
      .then(setAddress)
      .catch((err) => setError(err.message || 'Không thể tải địa chỉ giao hàng.'));
  }, [id]);

  return (
    <StoreAccountShell
      back={{ to: '/addresses', label: 'Địa chỉ giao hàng', icon: <EnvironmentOutlined /> }}
      title="Chi tiết địa chỉ"
      action={
        address && (
          <Box component="button" type="button" onClick={() => navigate(`/addresses/${id}/edit`)} sx={addButtonSx}>
            <EditOutlined />
            Chỉnh sửa
          </Box>
        )
      }
    >
      {error ? (
        <Typography sx={{ textAlign: 'center', py: 12, color: C.error }}>{error}</Typography>
      ) : !address ? (
        <Box sx={{ display: 'flex', justifyContent: 'center', py: 12 }}>
          <CircularProgress size={36} sx={{ color: STORE.accent }} />
        </Box>
      ) : (
        <Box sx={{ ...cardSx, boxShadow: 'none', border: `1px solid ${C.border}`, p: { xs: 2.5, sm: 4 } }}>
          {address.isDefault && (
            <Box
              sx={{
                display: 'inline-flex',
                alignItems: 'center',
                gap: 0.5,
                mb: 2.5,
                px: 1.25,
                py: 0.35,
                borderRadius: 99,
                bgcolor: YELLOW.bg,
                border: `1px solid ${YELLOW.border}`,
                color: YELLOW.text,
                fontSize: 12,
                fontWeight: 800
              }}
            >
              <StarFilled style={{ fontSize: 11, color: YELLOW.star }} />
              Địa chỉ mặc định
            </Box>
          )}

          <Box>
            <Row label="Tên người nhận">{address.recipientName}</Row>
            <Row label="Số điện thoại">{address.phone}</Row>
            <Row label="Số nhà, tên đường">{address.addressDetail}</Row>
            <Row label="Phường/Xã">{address.wardName}</Row>
            <Row label="Tỉnh/Thành phố">{address.provinceName}</Row>
          </Box>

          <Box sx={{ mt: 3 }}>
            <Typography sx={{ fontSize: 14, color: C.muted, mb: 1 }}>Vị trí trên bản đồ</Typography>
            <Box
              component="iframe"
              title="Bản đồ địa chỉ"
              src={`https://maps.google.com/maps?q=${encodeURIComponent(
                fullAddress(address.addressDetail, address.wardName, address.provinceName)
              )}&z=16&output=embed`}
              loading="lazy"
              referrerPolicy="no-referrer-when-downgrade"
              sx={{ display: 'block', width: '100%', height: 260, border: `1px solid ${C.border}`, borderRadius: 2.5 }}
            />
          </Box>
        </Box>
      )}
    </StoreAccountShell>
  );
}
