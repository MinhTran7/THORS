import { Box, IconButton, Typography } from '@mui/material';
import {
  CloseOutlined,
  DeleteOutlined,
  EditOutlined,
  EnvironmentOutlined,
  ExclamationCircleOutlined,
  PhoneOutlined,
  PlusOutlined,
  StarOutlined,
  UserOutlined
} from '@ant-design/icons';
import { C as STORE, focusRing } from 'features/shop/storeTheme';
import { C, RED, YELLOW, addButtonSx, cardSx } from '../theme';
import { DefaultBadge } from './AddressDisplay';

// Màu của các nút thao tác
const TONES = {
  neutral: { color: C.text, bg: C.surface, border: C.border, hover: C.hover },
  danger: { color: RED.strong, bg: C.surface, border: RED.border, hover: RED.bg }
};

// Nút thao tác nhỏ trên thẻ địa chỉ
function ActionButton({ tone, icon, children, ...props }) {
  const t = TONES[tone];
  return (
    <Box
      component="button"
      type="button"
      {...props}
      sx={{
        display: 'inline-flex',
        alignItems: 'center',
        gap: 0.75,
        height: 34,
        px: 1.5,
        borderRadius: '10px',
        border: `1px solid ${t.border}`,
        bgcolor: t.bg,
        color: t.color,
        fontFamily: 'inherit',
        fontSize: 13,
        fontWeight: 700,
        whiteSpace: 'nowrap',
        cursor: 'pointer',
        transition: 'background-color 0.15s ease',
        '&:hover': { bgcolor: t.hover },
        '&:disabled': { opacity: 0.6, cursor: 'default' },
        ...focusRing
      }}
    >
      {icon}
      {children}
    </Box>
  );
}

// Thẻ một địa chỉ trong danh sách: xem, đặt mặc định, sửa, xóa
export function AddressCard({ address: a, onOpen, onDefault, onEdit, onDelete }) {
  return (
    <Box
      onClick={(e) => !e.target.closest('button') && onOpen()}
      sx={{
        bgcolor: C.surface,
        borderRadius: '18px',
        border: a.isDefault ? `1.5px solid ${STORE.accent}` : `1px solid ${C.border}`,
        p: { xs: 2, sm: 2.5 },
        display: 'flex',
        flexDirection: 'column',
        gap: 2,
        cursor: 'pointer'
      }}
    >
      <Box sx={{ display: 'flex', alignItems: 'flex-start', gap: 1.5 }}>
        <Box
          sx={{
            width: 42,
            height: 42,
            borderRadius: '12px',
            flexShrink: 0,
            display: 'flex',
            alignItems: 'center',
            justifyContent: 'center',
            bgcolor: a.isDefault ? YELLOW.bg : STORE.sand,
            color: a.isDefault ? YELLOW.text : STORE.accent
          }}
        >
          <EnvironmentOutlined style={{ fontSize: 19 }} />
        </Box>

        <Box sx={{ flex: 1, minWidth: 0 }}>
          <Box sx={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 1 }}>
            <Typography sx={{ fontWeight: 800, fontSize: 15.5, color: C.heading, lineHeight: 1.3, wordBreak: 'break-word' }}>
              {a.addressDetail}
            </Typography>
            {a.isDefault ? (
              <DefaultBadge />
            ) : (
              <IconButton
                size="small"
                disableRipple
                title="Đặt làm mặc định"
                aria-label="Đặt làm mặc định"
                onClick={onDefault}
                sx={{ flexShrink: 0, mt: -0.5, mr: -0.5, '&:hover': { bgcolor: 'transparent' } }}
              >
                <StarOutlined style={{ fontSize: 20, color: YELLOW.star }} />
              </IconButton>
            )}
          </Box>
          <Typography sx={{ fontSize: 13.5, color: C.muted, mt: 0.25, lineHeight: 1.5 }}>
            {a.wardName}, {a.provinceName}
          </Typography>
        </Box>
      </Box>

      <Box sx={{ display: 'flex', flexWrap: 'wrap', alignItems: 'center', columnGap: 2.5, rowGap: 0.5, color: C.label, fontSize: 13.5 }}>
        <Box title="Tên người nhận" sx={{ display: 'inline-flex', alignItems: 'center', gap: 0.75, fontWeight: 700 }}>
          <UserOutlined style={{ fontSize: 14, color: C.muted }} />
          {a.recipientName}
        </Box>
        <Box title="Số điện thoại" sx={{ display: 'inline-flex', alignItems: 'center', gap: 0.75 }}>
          <PhoneOutlined style={{ fontSize: 14, color: C.muted }} />
          {a.phone}
        </Box>
      </Box>

      <Box sx={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', flexWrap: 'wrap', gap: 1 }}>
        {a.isDefault ? <Typography sx={{ fontSize: 13, color: C.muted }}>Ưu tiên khi thanh toán</Typography> : <Box />}

        <Box sx={{ display: 'flex', gap: 1 }}>
          <ActionButton tone="neutral" onClick={onEdit} icon={<EditOutlined style={{ fontSize: 13 }} />}>
            Chỉnh sửa
          </ActionButton>
          <ActionButton tone="danger" onClick={onDelete} icon={<DeleteOutlined style={{ fontSize: 13 }} />}>
            Xóa
          </ActionButton>
        </Box>
      </Box>
    </Box>
  );
}

// Màn hình khi chưa có địa chỉ
export function EmptyAddresses({ onAdd }) {
  return (
    <Box sx={{ ...cardSx, p: { xs: 4, md: 8 }, textAlign: 'center', boxShadow: 'none', border: `1px solid ${C.border}` }}>
      <Box
        sx={{
          width: 112,
          height: 112,
          mx: 'auto',
          mb: 2.5,
          borderRadius: '50%',
          bgcolor: STORE.sand,
          display: 'flex',
          alignItems: 'center',
          justifyContent: 'center'
        }}
      >
        <EnvironmentOutlined style={{ fontSize: 40, color: STORE.accent }} />
      </Box>
      <Typography sx={{ fontSize: 18, fontWeight: 800, mb: 1 }}>Bạn chưa lưu địa chỉ giao hàng nào</Typography>
      <Typography sx={{ fontSize: 13.5, color: C.muted, maxWidth: 420, mx: 'auto', mb: 3, lineHeight: 1.6 }}>
        Thêm địa chỉ nhận hàng để thanh toán nhanh hơn và theo dõi đơn hàng chính xác.
      </Typography>
      <Box component="button" type="button" onClick={onAdd} sx={addButtonSx}>
        <PlusOutlined />
        Thêm địa chỉ giao hàng
      </Box>
    </Box>
  );
}

// Dải báo lỗi có nút đóng
export function ErrorBanner({ message, onClose }) {
  if (!message) return null;
  return (
    <Box
      sx={{
        display: 'flex',
        alignItems: 'center',
        gap: 1.25,
        mb: 2.5,
        px: 2,
        py: 1.25,
        borderRadius: '12px',
        bgcolor: RED.bg,
        border: `1px solid ${RED.border}`,
        color: RED.text,
        fontSize: 13.5,
        fontWeight: 600
      }}
    >
      <ExclamationCircleOutlined style={{ fontSize: 16 }} />
      <Box sx={{ flex: 1 }}>{message}</Box>
      <IconButton size="small" onClick={onClose} sx={{ color: RED.text }}>
        <CloseOutlined style={{ fontSize: 12 }} />
      </IconButton>
    </Box>
  );
}
