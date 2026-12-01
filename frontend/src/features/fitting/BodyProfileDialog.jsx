import { useEffect, useState } from 'react';
import PropTypes from 'prop-types';
import { Box, Button, CircularProgress, Dialog, DialogActions, DialogContent, DialogTitle, Typography } from '@mui/material';
import { C, outlineButtonSx, primaryButtonSx } from 'features/shippingaddress/theme';
import { getBodyProfile, saveBodyProfile } from './api';
import { BASIC_FIELDS, Choice, DETAIL_FIELDS, EMPTY, FITS, GENDERS, MeasureField, toBody, toForm, validate } from './bodyProfileForm';

/**
 * Hộp thoại nhập / sửa số đo ngay trên trang sản phẩm (không phải chuyển sang trang "Số đo của tôi" rồi mất chỗ đang xem).
 * Dùng chung trường + kiểm tra hợp lệ với trang Số đo (bodyProfileForm). Lưu xong gọi onSaved để trang sản phẩm tải lại gợi ý size.
 * shoes: sản phẩm giày dép -> đưa ô "Chiều dài bàn chân" lên đầu phần số đo chi tiết.
 */
export default function BodyProfileDialog({ open, onClose, onSaved, shoes = false }) {
  const [form, setForm] = useState(EMPTY);
  const [errors, setErrors] = useState({});
  const [loading, setLoading] = useState(false);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState('');

  // Mở hộp thoại: điền sẵn số đo đã lưu (nếu có)
  useEffect(() => {
    if (!open) return;
    setErrors({});
    setError('');
    setLoading(true);
    getBodyProfile()
      .then((p) => setForm(toForm(p)))
      .catch(() => setForm(EMPTY))
      .finally(() => setLoading(false));
  }, [open]);

  const set = (key, value) => {
    setForm((f) => ({ ...f, [key]: value }));
    setErrors((e) => ({ ...e, [key]: undefined }));
  };

  const save = async () => {
    const found = validate(form);
    setErrors(found);
    if (Object.keys(found).length) return;
    setSaving(true);
    setError('');
    try {
      const saved = await saveBodyProfile(toBody(form));
      onSaved?.(saved);
      onClose();
    } catch (e) {
      setError(e.message || 'Không lưu được số đo.');
    } finally {
      setSaving(false);
    }
  };

  // Giày dép: bàn chân lên trước
  const detailFields = shoes ? [...DETAIL_FIELDS].sort((a) => (a.key === 'footLengthCm' ? -1 : 0)) : DETAIL_FIELDS;

  return (
    <Dialog open={open} onClose={saving ? undefined : onClose} maxWidth="sm" fullWidth>
      <DialogTitle sx={{ fontWeight: 800, pb: 0.5 }}>Số đo của bạn</DialogTitle>
      <DialogContent>
        <Typography sx={{ fontSize: 13.5, color: C.muted, mb: 2.5 }}>
          Dùng để gợi ý size vừa với bạn. Chỉ bạn xem được số đo này, sửa lại bất cứ lúc nào ở trang Số đo của tôi.
        </Typography>

        {loading ? (
          <Box sx={{ display: 'flex', justifyContent: 'center', py: 5 }}>
            <CircularProgress size={30} sx={{ color: C.cyan }} />
          </Box>
        ) : (
          <>
            <Typography sx={{ fontWeight: 700, mb: 1 }}>Giới tính</Typography>
            <Choice options={GENDERS} value={form.gender} onChange={(v) => set('gender', v)} />
            {errors.gender && <Typography sx={{ color: C.error, fontSize: 13, mt: 0.5 }}>{errors.gender}</Typography>}

            <Box sx={{ display: 'grid', gridTemplateColumns: { xs: '1fr', sm: '1fr 1fr' }, gap: 2, mt: 2.5 }}>
              {BASIC_FIELDS.map((f) => (
                <MeasureField key={f.key} field={f} value={form[f.key]} error={errors[f.key]} onChange={set} />
              ))}
            </Box>

            <Typography sx={{ fontWeight: 700, mt: 0.5 }}>Số đo chi tiết</Typography>
            <Typography sx={{ fontSize: 12.5, color: C.muted, mb: 1.5 }}>Không bắt buộc. Có thêm số đo thì gợi ý size chính xác hơn.</Typography>
            <Box sx={{ display: 'grid', gridTemplateColumns: { xs: '1fr', sm: '1fr 1fr' }, gap: 2 }}>
              {detailFields.map((f) => (
                <MeasureField key={f.key} field={f} value={form[f.key]} error={errors[f.key]} onChange={set} />
              ))}
            </Box>

            <Typography sx={{ fontWeight: 700, mt: 1, mb: 1 }}>Bạn thích mặc</Typography>
            <Choice options={FITS} value={form.fitPreference} onChange={(v) => set('fitPreference', v)} />

            {error && <Typography sx={{ mt: 2, fontSize: 13.5, fontWeight: 600, color: C.error }}>{error}</Typography>}
          </>
        )}
      </DialogContent>
      {/* color="inherit": tránh luật chữ đỏ cho nút màu primary của StorefrontLayout (nút đỏ mất chữ) */}
      <DialogActions sx={{ px: 3, pb: 2.5, gap: 1 }}>
        <Button color="inherit" onClick={onClose} disabled={saving} sx={outlineButtonSx}>
          Để sau
        </Button>
        <Button color="inherit" onClick={save} disabled={saving || loading} sx={primaryButtonSx}>
          {saving ? 'Đang lưu…' : 'Lưu và xem gợi ý size'}
        </Button>
      </DialogActions>
    </Dialog>
  );
}

BodyProfileDialog.propTypes = {
  open: PropTypes.bool.isRequired,
  onClose: PropTypes.func.isRequired,
  onSaved: PropTypes.func,
  shoes: PropTypes.bool
};
