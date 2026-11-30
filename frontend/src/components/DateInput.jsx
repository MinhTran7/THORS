import { useRef } from 'react';
import PropTypes from 'prop-types';
import { Box, TextField } from '@mui/material';

const pad2 = (n) => String(n).padStart(2, '0');

/**
 * Chuỗi hiển thị dạng ngày/tháng/năm cho giá trị của ô ngày gốc:
 * "2026-11-30" -> "30/11/2026", "2026-11-30T08:05" -> "30/11/2026 08:05".
 */
export function toDmy(value, type = 'date') {
  if (!value) return '';
  const [datePart, timePart] = String(value).split('T');
  const [y, m, d] = datePart.split('-');
  if (!y || !m || !d) return '';
  const date = `${pad2(d)}/${pad2(m)}/${y}`;
  return type === 'datetime-local' && timePart ? `${date} ${timePart.slice(0, 5)}` : date;
}

/**
 * Ô chọn ngày (type="date" / "datetime-local") luôn hiện ngày/tháng/năm.
 * Ô ngày gốc của trình duyệt hiện theo ngôn ngữ máy (máy tiếng Anh ra mm/dd/yyyy) và không đổi được bằng thuộc tính,
 * nên vẫn dùng ô gốc (lịch chọn, min / max, giá trị yyyy-MM-dd giữ nguyên) nhưng ẩn chữ của nó
 * và vẽ đè chữ dd/mm/yyyy lên trên. Bấm vào ô là mở lịch.
 * Nhận đủ props của TextField; value / onChange vẫn là chuỗi yyyy-MM-dd (hoặc yyyy-MM-ddTHH:mm).
 */
export default function DateInput({ type = 'date', value, sx, slotProps, disabled, ...props }) {
  const inputRef = useRef(null);
  const text = toDmy(value, type);
  const placeholder = type === 'datetime-local' ? 'dd/mm/yyyy --:--' : 'dd/mm/yyyy';

  const openPicker = () => {
    try {
      inputRef.current?.showPicker?.();
    } catch {
      // Trình duyệt cũ không có showPicker: vẫn mở được lịch bằng biểu tượng bên phải
    }
  };

  return (
    <TextField
      {...props}
      type={type}
      value={value || ''}
      disabled={disabled}
      inputRef={inputRef}
      onClick={disabled ? undefined : openPicker}
      slotProps={{
        ...slotProps,
        inputLabel: { shrink: true, ...slotProps?.inputLabel },
        input: {
          ...slotProps?.input,
          // Chữ ngày/tháng/năm vẽ đè đúng chỗ chữ của ô gốc; không chặn chuột để bấm vẫn vào ô gốc
          startAdornment: (
            <Box
              component="span"
              aria-hidden
              sx={{
                position: 'absolute',
                left: 14,
                top: '50%',
                transform: 'translateY(-50%)',
                pointerEvents: 'none',
                whiteSpace: 'nowrap',
                color: text ? (disabled ? 'text.disabled' : 'inherit') : 'text.disabled'
              }}
            >
              {text || placeholder}
            </Box>
          )
        }
      }}
      sx={[
        {
          '& .MuiInputBase-root': { position: 'relative', cursor: disabled ? 'default' : 'pointer' },
          // Ẩn chữ của ô gốc (Chrome / Edge / Safari), giữ biểu tượng lịch
          '& input::-webkit-datetime-edit': { opacity: 0 },
          '& input': { cursor: 'inherit' },
          // Firefox không có ::-webkit-datetime-edit: làm chữ trong suốt
          '@supports (-moz-appearance: none)': { '& input': { color: 'transparent' } }
        },
        ...(Array.isArray(sx) ? sx : [sx])
      ]}
    />
  );
}

DateInput.propTypes = {
  type: PropTypes.oneOf(['date', 'datetime-local']),
  value: PropTypes.string,
  sx: PropTypes.oneOfType([PropTypes.object, PropTypes.array, PropTypes.func]),
  slotProps: PropTypes.object,
  disabled: PropTypes.bool
};
