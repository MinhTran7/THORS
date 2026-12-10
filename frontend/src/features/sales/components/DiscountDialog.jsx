import { useEffect, useState } from 'react';
import { Box, Button, Dialog, InputAdornment, TextField, Typography } from '@mui/material';
import { C, choiceSx, NO_EFFECTS, outlineButtonSx, primaryButtonSx } from '../theme';
import { DISCOUNT_TYPES } from '../constants';
import { cleanPercentInput, discountAmount, formatNumberInput, money, percentText } from '../utils';

// Popup nhập giảm giá cho hóa đơn
export default function DiscountDialog({ open, type, value, subtotal, maxPercent, onApply, onClose }) {
  const [draftType, setDraftType] = useState(type);
  const [draftValue, setDraftValue] = useState(value);
  const [draftError, setDraftError] = useState('');

  // Mỗi lần mở popup thì lấy lại giá trị hiện tại
  useEffect(() => {
    if (!open) return;
    setDraftType(type);
    setDraftValue(value);
    setDraftError('');
  }, [open, type, value]);

  // Kiểm tra mức giảm rồi áp dụng
  function apply() {
    const number = Number(draftValue) || 0;
    if ((draftType === 'percent' && number > 100) || (draftType === 'amount' && number > subtotal))
      return setDraftError('Giảm giá không được vượt tổng tiền hàng.');
    const amount = discountAmount(draftType, number, subtotal);
    if (maxPercent != null && amount * 100 > subtotal * maxPercent)
      return setDraftError(`Thành viên gia đình chỉ được giảm tối đa ${maxPercent}% tổng tiền hàng.`);
    onApply(draftType, draftValue);
  }

  return (
    <Dialog
      className={NO_EFFECTS}
      open={open}
      onClose={onClose}
      fullWidth
      slotProps={{ paper: { sx: { maxWidth: 380, borderRadius: 3.5, m: 2 } } }}
    >
      <Box sx={{ p: 2.5 }}>
        <Typography sx={{ fontSize: 16.5, fontWeight: 800, color: C.text, mb: 2 }}>Giảm giá</Typography>

        <Box sx={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 1, mb: 2 }}>
          {DISCOUNT_TYPES.map((opt) => {
            const selected = draftType === opt.value;
            return (
              <Box
                key={opt.value}
                component="button"
                type="button"
                onClick={() => {
                  setDraftType(opt.value);
                  setDraftValue('');
                  setDraftError('');
                }}
                sx={{ ...choiceSx(selected), height: 36 }}
              >
                {opt.label}
              </Box>
            );
          })}
        </Box>

        <TextField
          fullWidth
          autoFocus
          size="small"
          placeholder={draftType === 'percent' ? 'Nhập % giảm' : 'Nhập số tiền giảm'}
          value={draftType === 'amount' ? formatNumberInput(draftValue) : percentText(draftValue)}
          onChange={(e) => {
            const raw = e.target.value;
            setDraftValue(draftType === 'percent' ? cleanPercentInput(raw) : raw.replace(/\D/g, '').slice(0, 12));
            setDraftError('');
          }}
          onKeyDown={(e) => e.key === 'Enter' && apply()}
          error={Boolean(draftError)}
          helperText={
            draftError ||
            (draftType === 'percent' && Number(draftValue) > 0
              ? `= ${money(discountAmount('percent', draftValue, subtotal))}`
              : `Tổng tiền hàng: ${money(subtotal)}${maxPercent != null ? ` · Giảm tối đa ${maxPercent}%` : ''}`)
          }
          slotProps={{
            input: { endAdornment: <InputAdornment position="end">{draftType === 'percent' ? '%' : 'đ'}</InputAdornment> },
            htmlInput: { inputMode: draftType === 'percent' ? 'decimal' : 'numeric' }
          }}
          sx={{ '& .MuiOutlinedInput-root': { borderRadius: 2, height: 40 } }}
        />

        <Box sx={{ display: 'flex', justifyContent: 'flex-end', gap: 1, mt: 2.5 }}>
          <Button type="button" onClick={onClose} sx={{ ...outlineButtonSx, fontSize: 12.5, height: 34, px: 2 }}>
            Hủy
          </Button>
          <Button
            type="button"
            variant="contained"
            onClick={apply}
            sx={{ ...primaryButtonSx, fontSize: 12.5, height: 34, px: 2, borderRadius: 1.5 }}
          >
            Áp dụng
          </Button>
        </Box>
      </Box>
    </Dialog>
  );
}
