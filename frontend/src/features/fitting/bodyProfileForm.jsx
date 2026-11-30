import PropTypes from 'prop-types';
import { Box, Button, InputAdornment, TextField } from '@mui/material';
import { C, outlineButtonSx } from 'features/shippingaddress/theme';

/*
 * Phần dùng chung của form số đo cơ thể: trang "Số đo của tôi" (BodyProfilePage)
 * và hộp thoại nhập số đo ngay trên trang sản phẩm (BodyProfileDialog).
 */

// Khoảng hợp lệ: giống hệt BodyProfileService (backend) để báo lỗi ngay khi gõ, không phải đợi máy chủ
export const FIELDS = [
  { key: 'heightCm', label: 'Chiều cao', unit: 'cm', min: 120, max: 220, required: true },
  { key: 'weightKg', label: 'Cân nặng', unit: 'kg', min: 30, max: 200, required: true },
  { key: 'chestCm', label: 'Vòng ngực', unit: 'cm', min: 60, max: 150, hint: 'Đo vòng quanh chỗ rộng nhất của ngực' },
  { key: 'waistCm', label: 'Vòng eo', unit: 'cm', min: 50, max: 150, hint: 'Đo vòng quanh chỗ nhỏ nhất của eo' },
  { key: 'hipCm', label: 'Vòng hông', unit: 'cm', min: 60, max: 160, hint: 'Đo vòng quanh chỗ rộng nhất của mông' },
  // Dùng để gợi ý size giày dép
  {
    key: 'footLengthCm',
    label: 'Chiều dài bàn chân',
    unit: 'cm',
    min: 9,
    max: 35,
    hint: 'Đứng lên tờ giấy, đo từ gót tới đầu ngón chân dài nhất'
  }
];
export const BASIC_FIELDS = FIELDS.filter((f) => f.required);
export const DETAIL_FIELDS = FIELDS.filter((f) => !f.required);

export const GENDERS = [
  ['MALE', 'Nam'],
  ['FEMALE', 'Nữ']
];
export const FITS = [
  ['SLIM', 'Ôm'],
  ['REGULAR', 'Vừa'],
  ['LOOSE', 'Rộng']
];
export const EMPTY = { gender: '', heightCm: '', weightKg: '', chestCm: '', waistCm: '', hipCm: '', footLengthCm: '', fitPreference: 'REGULAR' };

export const inputSx = (hasError) => ({
  '& .MuiOutlinedInput-root': {
    borderRadius: '14px',
    bgcolor: '#FAFDFD',
    '& fieldset': { borderWidth: '1.5px', borderColor: hasError ? C.error : C.border },
    '&:hover fieldset, &.Mui-focused fieldset': { borderColor: hasError ? C.error : C.cyan }
  }
});

// Nhóm nút chọn một (giới tính, kiểu mặc).
// color="inherit": StorefrontLayout ép chữ đỏ cho nút màu primary (html body .MuiButton-text.MuiButton-colorPrimary),
// mạnh hơn sx nên phải tránh màu primary thì sx mới có tác dụng.
export function Choice({ options, value, onChange }) {
  return (
    <Box sx={{ display: 'flex', gap: 1, flexWrap: 'wrap' }}>
      {options.map(([key, label]) => (
        <Button
          key={key}
          color="inherit"
          aria-pressed={value === key}
          onClick={() => onChange(key)}
          sx={{ ...outlineButtonSx, height: 40, px: 2.5, ...(value === key && { bgcolor: C.cyan, borderColor: C.cyan, color: C.cyanInk }) }}
        >
          {label}
        </Button>
      ))}
    </Box>
  );
}

// "170,5" hoặc "170.5" -> 170.5 ; ô trống -> null
export const toNumber = (text) => (String(text).trim() === '' ? null : Number(String(text).replace(',', '.')));

export function validate(form) {
  const errors = {};
  if (!form.gender) errors.gender = 'Vui lòng chọn giới tính.';
  FIELDS.forEach(({ key, label, unit, min, max, required }) => {
    const n = toNumber(form[key]);
    if (n === null) {
      if (required) errors[key] = `${label} là bắt buộc.`;
    } else if (Number.isNaN(n) || n < min || n > max) {
      errors[key] = `${label} phải từ ${min} đến ${max} ${unit}.`;
    }
  });
  return errors;
}

Choice.propTypes = {
  options: PropTypes.array.isRequired,
  value: PropTypes.string,
  onChange: PropTypes.func.isRequired
};

// Một ô số đo (nhãn + đơn vị + lỗi / gợi ý cách đo)
export function MeasureField({ field, value, error, onChange }) {
  const { key, label, unit, hint } = field;
  return (
    <TextField
      key={key}
      label={label}
      value={value}
      onChange={(e) => onChange(key, e.target.value.replace(/[^\d.,]/g, ''))}
      error={Boolean(error)}
      helperText={error || hint || ' '}
      autoComplete="off"
      sx={inputSx(error)}
      slotProps={{
        htmlInput: { inputMode: 'decimal', maxLength: 5 },
        input: { endAdornment: <InputAdornment position="end">{unit}</InputAdornment> }
      }}
    />
  );
}

MeasureField.propTypes = {
  field: PropTypes.object.isRequired,
  value: PropTypes.oneOfType([PropTypes.string, PropTypes.number]),
  error: PropTypes.string,
  onChange: PropTypes.func.isRequired
};

// Hồ sơ đã lưu -> giá trị form (ô trống = '')
export const toForm = (profile) => (profile ? Object.fromEntries(Object.keys(EMPTY).map((k) => [k, profile[k] ?? ''])) : EMPTY);

// Giá trị form -> body gửi PUT /body-profile/me
export function toBody(form) {
  const body = { gender: form.gender, fitPreference: form.fitPreference };
  FIELDS.forEach(({ key }) => (body[key] = toNumber(form[key])));
  return body;
}
