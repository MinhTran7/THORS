import PropTypes from 'prop-types';
import { Box, Skeleton, Typography } from '@mui/material';

// Thẻ trạng thái kiêm tab lọc (dùng chung trang Sản phẩm, Danh mục): icon + nhãn + số lớn + thanh tỷ lệ so với tổng.
// tab: { key, label, Icon, tint (nền icon), color (màu icon), bar (màu thanh) }; key 'ALL' = thẻ tổng, thanh luôn đầy.
const C = {
  muted: '#64748B',
  border: '#E2E8F0',
  borderLight: '#F1F5F9',
  surface: '#FFFFFF',
  cyanHover: '#76E5EF',
  cyanText: '#0E7490'
};

// hint (tùy chọn): dòng chữ nhỏ mô tả thẻ, nằm dưới số lớn (vd "Màu/size tồn = 0"); hintTitle: tooltip giải thích thêm.
// display (tùy chọn): giá trị hiện thay cho count (vd số tiền đã định dạng). tab.bar = null: không vẽ thanh tỷ lệ.
// Không truyền onClick: thẻ chỉ để xem (div, không hover/bấm).
// valueSize (tùy chọn): cỡ chữ số lớn, mặc định 24 (Bảng điều khiển dùng nhỏ hơn cho số tiền dài).
export default function StatusCard({ tab, count, total, selected, loading, disabled, noun = 'mục', hint, hintTitle, display, onClick, valueSize = 24 }) {
  const { label, Icon, tint, color, bar } = tab;
  const clickable = Boolean(onClick);
  // Thanh tỷ lệ so với tổng (không ghi số %, chỉ để nhìn)
  const fill = tab.key === 'ALL' ? (total > 0 ? 100 : 0) : total > 0 ? (count / total) * 100 : 0;
  const shown = display ?? count;

  return (
    <Box
      {...(clickable
        ? { component: 'button', type: 'button', disabled, 'aria-pressed': selected, onClick }
        : { component: 'div', role: 'group' })}
      aria-label={`${label}: ${loading ? 'đang tải' : display ? shown : `${count} ${noun}`}${hintTitle ? `. ${hintTitle}` : ''}`}
      title={hintTitle || undefined}
      sx={{
        display: 'grid',
        gridTemplateColumns: 'auto 1fr',
        columnGap: 1.5,
        rowGap: 0.25,
        alignItems: 'center',
        p: '14px 16px',
        textAlign: 'left',
        font: 'inherit',
        bgcolor: C.surface,
        border: '1.5px solid',
        borderColor: selected ? C.cyanText : C.border,
        borderRadius: '14px',
        boxShadow: selected ? '0 0 0 3px #ECFEFF, 0 6px 16px rgba(14,116,144,0.08)' : 'none',
        cursor: clickable && !disabled ? 'pointer' : 'default',
        transition: 'border-color .2s, box-shadow .2s, transform .2s',
        ...(clickable && { '&:hover:not(:disabled)': { borderColor: selected ? C.cyanText : C.cyanHover, transform: 'translateY(-1px)' } }),
        '&:focus-visible': { outline: `2px solid ${C.cyanText}`, outlineOffset: 2 },
        '&:disabled': { opacity: 0.7 },
        '@media (prefers-reduced-motion: reduce)': { transition: 'none', '&:hover:not(:disabled)': { transform: 'none' } }
      }}
    >
      <Box
        aria-hidden
        sx={{ gridRow: 'span 2', width: 40, height: 40, borderRadius: '12px', bgcolor: tint, color, display: 'grid', placeItems: 'center', fontSize: 19 }}
      >
        <Icon />
      </Box>
      <Typography component="span" sx={{ fontSize: 13, fontWeight: 600, color: C.muted, lineHeight: 1.3 }}>
        {label}
      </Typography>
      <Box component="span" sx={{ display: 'flex', alignItems: 'baseline', gap: 0.75, lineHeight: 1.1 }}>
        {loading ? (
          <Skeleton variant="text" width={40} sx={{ fontSize: valueSize }} />
        ) : (
          <Box component="span" sx={{ fontSize: valueSize, fontWeight: 800, color: '#0F172A', fontVariantNumeric: 'tabular-nums' }}>
            {shown}
          </Box>
        )}
      </Box>
      {hint && (
        <Box
          component="span"
          sx={{
            gridColumn: '1 / -1',
            mt: 0.75,
            fontSize: 12.5,
            lineHeight: 1.45,
            color: C.muted,
            fontVariantNumeric: 'tabular-nums',
            '& b': { color: '#0F172A', fontWeight: 700 }
          }}
        >
          {hint}
        </Box>
      )}
      {bar && (
        <Box aria-hidden sx={{ gridColumn: '1 / -1', mt: 1, height: 4, borderRadius: 4, bgcolor: C.borderLight, overflow: 'hidden' }}>
          <Box
            sx={{
              height: '100%',
              width: `${loading ? 0 : fill}%`,
              borderRadius: 4,
              bgcolor: bar,
              transition: 'width .3s',
              '@media (prefers-reduced-motion: reduce)': { transition: 'none' }
            }}
          />
        </Box>
      )}
    </Box>
  );
}

StatusCard.propTypes = {
  tab: PropTypes.object.isRequired,
  count: PropTypes.number,
  total: PropTypes.number,
  selected: PropTypes.bool,
  loading: PropTypes.bool,
  disabled: PropTypes.bool,
  noun: PropTypes.string,
  hint: PropTypes.node,
  hintTitle: PropTypes.string,
  display: PropTypes.node,
  onClick: PropTypes.func,
  valueSize: PropTypes.number
};
