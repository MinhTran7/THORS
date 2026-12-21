import { Box, Typography } from '@mui/material';
import { C } from '../../sales/theme';

const STEPS = [
  { id: 1, label: 'Chọn hàng' },
  { id: 2, label: 'Hóa đơn' }
];

/** Cột 3 - đầu: tên khách đang lên đơn và 2 bước Chọn hàng / Hóa đơn (bấm để chuyển qua lại). */
export default function OrderSteps({ step, setStep, customerName, cartQty }) {
  return (
    <Box sx={{ px: 2, pt: 1.5, flexShrink: 0, bgcolor: C.surface, borderBottom: `1px solid ${C.border}` }}>
      <Box sx={{ display: 'flex', justifyContent: 'space-between', alignItems: 'baseline', gap: 2 }}>
        <Typography sx={{ fontSize: 16.5, fontWeight: 800, color: C.text, flexShrink: 0 }}>Tạo đơn</Typography>
        <Typography sx={{ fontSize: 12.5, color: C.muted }} noWrap>
          {customerName}
        </Typography>
      </Box>
      <Box role="tablist" aria-label="Các bước tạo đơn" sx={{ display: 'flex', mt: 0.75 }}>
        {STEPS.map(({ id, label }) => {
          const active = step === id;
          return (
            <Box
              key={id}
              component="button"
              type="button"
              role="tab"
              aria-selected={active}
              onClick={() => setStep(id)}
              sx={{
                flex: 1,
                display: 'flex',
                alignItems: 'center',
                justifyContent: 'center',
                gap: 0.9,
                py: 1,
                border: 0,
                borderBottom: `3px solid ${active ? C.cyan : 'transparent'}`,
                bgcolor: 'transparent',
                fontFamily: 'inherit',
                fontSize: 13,
                fontWeight: active ? 800 : 600,
                color: active ? C.text : C.muted,
                cursor: 'pointer',
                '&:focus-visible': { outline: `2px solid ${C.cyanText}`, outlineOffset: -2 }
              }}
            >
              <Box
                component="span"
                sx={{
                  width: 20,
                  height: 20,
                  borderRadius: '50%',
                  display: 'grid',
                  placeItems: 'center',
                  fontSize: 11.5,
                  fontWeight: 700,
                  bgcolor: active ? C.cyan : C.borderLight
                }}
              >
                {/* Luôn hiện số bước (không đổi thành dấu tích khi đã chọn hàng) */}
                {id}
              </Box>
              {label}
            </Box>
          );
        })}
      </Box>
    </Box>
  );
}
