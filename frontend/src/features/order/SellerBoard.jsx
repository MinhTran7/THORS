// Thanh trạng thái của màn hình "Đơn hàng online" phía cửa hàng, theo kiểu Kênh người bán Shopee: tab trạng
// thái + tab con, lọc đơn vị vận chuyển và sắp xếp. Bảng đơn vẫn nằm ở OrderListPage.
// Các tab khớp backend OrderBoard (GET /orders?tab=&sub=&carrier=&sort=, GET /orders/board-counts).
import { Box, MenuItem, Tab, Tabs, TextField } from '@mui/material';
import { brand } from 'features/account/tokens';

/* ------------------------------------------------------------------ Cấu hình tab */

export const BOARD_TABS = [
  { key: 'ALL', label: 'Tất cả' },
  { key: 'PENDING', label: 'Chờ xác nhận', alert: true },
  {
    key: 'TO_SHIP',
    label: 'Chờ lấy hàng',
    subs: [
      // Tự giao thì bấm "Giao hàng" là sang Đang giao ngay; chỉ đơn GHN mới dừng ở "Chờ GHN lấy hàng"
      { key: 'UNPROCESSED', label: 'Chưa giao vận chuyển', alert: true },
      { key: 'PROCESSED', label: 'Chờ GHN lấy hàng' }
    ]
  },
  { key: 'SHIPPING', label: 'Đang giao' },
  {
    key: 'DELIVERED',
    label: 'Đã giao',
    subs: [
      { key: 'AWAITING_CUSTOMER', label: 'Chờ khách xác nhận' },
      { key: 'COMPLETED', label: 'Hoàn thành' }
    ]
  },
  {
    key: 'CANCELLED',
    label: 'Đơn hủy',
    subs: [
      { key: 'REFUND_PENDING', label: 'Chờ hoàn tiền', alert: true },
      { key: 'CANCELLED', label: 'Đã hủy' },
      { key: 'REJECTED', label: 'Shop từ chối' },
      { key: 'EXPIRED', label: 'Hết hạn thanh toán' }
    ]
  },
  // Trả hàng / hoàn tiền không có tab ở đây: đã có trang Trả hàng riêng (/returns, module returns)
  {
    key: 'FAILED',
    label: 'Giao không thành công',
    subs: [
      { key: 'FAILED', label: 'Giao thất bại', alert: true },
      { key: 'RETURNING', label: 'Đang hoàn hàng' },
      { key: 'RETURNED', label: 'Đã hoàn hàng' }
    ]
  }
];

export const CARRIER_FILTERS = [
  { value: '', label: 'Tất cả' },
  { value: 'SELF', label: 'Cửa hàng tự giao' },
  { value: 'GHN', label: 'Giao Hàng Nhanh' },
  { value: 'NONE', label: 'Chưa giao vận chuyển' }
];

const SORT = {
  ORDER_DESC: 'Ngày đặt: Gần - Xa nhất',
  ORDER_ASC: 'Ngày đặt: Xa - Gần nhất',
  CONFIRMED_DESC: 'Ngày xác nhận: Gần - Xa nhất',
  CONFIRMED_ASC: 'Ngày xác nhận: Xa - Gần nhất',
  CANCELLED_DESC: 'Thời gian hủy: Gần - Xa nhất',
  CANCELLED_ASC: 'Thời gian hủy: Xa - Gần nhất',
  TOTAL_DESC: 'Tổng tiền: Cao - Thấp',
  TOTAL_ASC: 'Tổng tiền: Thấp - Cao'
};

/** Các cách sắp xếp hợp với từng tab; phần tử đầu là mặc định. */
export const sortOptionsFor = (tab) => {
  const keys =
    tab === 'CANCELLED'
      ? ['CANCELLED_DESC', 'CANCELLED_ASC', 'ORDER_DESC', 'ORDER_ASC']
      : ['TO_SHIP', 'SHIPPING', 'DELIVERED'].includes(tab)
        ? ['ORDER_DESC', 'ORDER_ASC', 'CONFIRMED_DESC', 'CONFIRMED_ASC']
        : ['ORDER_DESC', 'ORDER_ASC'];
  return [...keys, 'TOTAL_DESC', 'TOTAL_ASC'].map((value) => ({ value, label: SORT[value] }));
};

/* ------------------------------------------------------------------ Thanh tab */

// Số đơn bên cạnh tên tab
function CountBadge({ count, alert }) {
  if (!count) return null;
  return (
    <Box
      component="span"
      sx={{
        minWidth: 20,
        height: 20,
        px: 0.75,
        borderRadius: '10px',
        fontSize: 12,
        fontWeight: 700,
        display: 'inline-flex',
        alignItems: 'center',
        justifyContent: 'center',
        color: alert ? '#fff' : brand.ink,
        bgcolor: alert ? '#EF4444' : brand.neutralBg
      }}
    >
      {count > 999 ? '999+' : count}
    </Box>
  );
}

// Hàng tab trạng thái; counts lấy từ API /orders/board-counts
export function BoardTabs({ tab, onTab, counts }) {
  return (
    <Box sx={{ bgcolor: brand.surface, border: '1px solid #E2E8F0', borderRadius: '12px 12px 0 0', borderBottom: 0, px: 0.5 }}>
      <Tabs
        value={tab}
        onChange={(_, value) => onTab(value)}
        variant="scrollable"
        scrollButtons="auto"
        allowScrollButtonsMobile
        aria-label="Lọc đơn theo trạng thái"
        sx={{
          minHeight: 50,
          // Cùng màu tab trang Trả hàng: gạch chân cyan, tab đang chọn chữ đậm màu mực
          '& .MuiTabs-indicator': { bgcolor: brand.cyan, height: 3, borderRadius: '3px 3px 0 0' },
          '& .MuiTab-root': {
            minHeight: 50,
            px: { xs: 1.5, sm: 2 },
            textTransform: 'none',
            fontWeight: 600,
            fontSize: 14,
            color: brand.muted,
            '&.Mui-selected': { color: brand.ink, fontWeight: 700 },
            '&:hover': { color: brand.ink }
          }
        }}
      >
        {BOARD_TABS.map((t) => (
          <Tab
            key={t.key}
            value={t.key}
            // Giãn đều cả thanh như tab trang Trả hàng (không co theo độ dài chữ)
            sx={{ flex: 1, minWidth: { xs: 100, sm: 120 } }}
            label={
              <Box component="span" sx={{ display: 'inline-flex', alignItems: 'center', gap: 0.75, whiteSpace: 'nowrap' }}>
                {t.label}
                {t.key !== 'ALL' && <CountBadge count={counts?.[t.key]} alert={t.alert} />}
              </Box>
            }
          />
        ))}
      </Tabs>
    </Box>
  );
}

/** Hàng tab con dạng nút viên thuốc (Tất cả | Chưa xử lý | Đã xử lý ...). */
export function SubTabs({ tab, sub, onSub, counts }) {
  const def = BOARD_TABS.find((t) => t.key === tab);
  if (!def?.subs) return null;
  const items = [{ key: '', label: 'Tất cả' }, ...def.subs];
  return (
    <Box
      role="tablist"
      aria-label="Lọc chi tiết"
      sx={{ display: 'flex', flexWrap: 'wrap', gap: 1, px: 2, py: 1.5, bgcolor: '#FAFBFC', borderTop: '1px solid #EEF1F4' }}
    >
      {items.map((s) => {
        const active = s.key === sub;
        const count = s.key ? counts?.[`${tab}.${s.key}`] : counts?.[tab];
        return (
          <Box
            key={s.key || 'all'}
            component="button"
            type="button"
            role="tab"
            aria-selected={active}
            onClick={() => onSub(s.key)}
            sx={{
              display: 'inline-flex',
              alignItems: 'center',
              gap: 0.75,
              height: 34,
              px: 1.75,
              borderRadius: '17px',
              border: `1px solid ${active ? brand.cyan : '#E2E8F0'}`,
              bgcolor: active ? '#EAFBFD' : '#FFFFFF',
              color: brand.ink,
              font: 'inherit',
              fontSize: 13.5,
              fontWeight: active ? 700 : 500,
              cursor: 'pointer',
              '&:hover': { borderColor: brand.cyan },
              '&:focus-visible': { outline: `2px solid ${brand.teal}`, outlineOffset: 2 }
            }}
          >
            {s.label}
            {count > 0 && (
              <Box component="span" sx={{ color: s.alert && s.key ? '#EF4444' : brand.muted, fontWeight: 700 }}>
                ({count})
              </Box>
            )}
          </Box>
        );
      })}
    </Box>
  );
}

/* ------------------------------------------------------------------ Ô chọn nhỏ có nhãn (kiểu "Sắp xếp theo") */

// Ô chọn có nhãn, dùng cho bộ lọc và sắp xếp
export function LabeledSelect({ label, value, onChange, options, width = 230 }) {
  return (
    <TextField
      select
      size="small"
      label={label}
      value={value}
      onChange={(e) => onChange(e.target.value)}
      slotProps={{ select: { displayEmpty: true }, inputLabel: { shrink: true } }}
      sx={{
        width: { xs: '100%', sm: width },
        '& .MuiOutlinedInput-root': {
          bgcolor: '#FFFFFF',
          borderRadius: '10px',
          height: 44,
          fontSize: 13.5,
          '& fieldset': { borderColor: '#E2E8F0' },
          '&:hover fieldset': { borderColor: brand.cyan },
          '&.Mui-focused fieldset': { borderColor: brand.teal }
        },
        '& .MuiInputLabel-root.Mui-focused': { color: brand.teal }
      }}
    >
      {options.map((o) => (
        <MenuItem key={o.value || 'all'} value={o.value} sx={{ fontSize: 13.5 }}>
          {o.label}
        </MenuItem>
      ))}
    </TextField>
  );
}
