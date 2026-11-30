import { useEffect, useState } from 'react';
import {
  Box,
  Button,
  CircularProgress,
  Dialog,
  DialogActions,
  DialogContent,
  DialogTitle,
  InputAdornment,
  TextField,
  Typography
} from '@mui/material';
import { useCrumbs } from 'layouts/crumbs';
import { StoreAccountShell } from 'features/account/components/StoreAccount';
import { C, cardSx, outlineButtonSx, primaryButtonSx } from 'features/shippingaddress/theme';
import { deleteBodyProfile, getBodyProfile, saveBodyProfile } from './api';
import { BASIC_FIELDS, Choice, DETAIL_FIELDS, EMPTY, FIELDS, FITS, GENDERS, inputSx, toNumber, validate } from './bodyProfileForm';

// Trường, kiểm tra hợp lệ, nút chọn: dùng chung với hộp thoại nhập số đo trên trang sản phẩm
/** Khách nhập / sửa / xóa số đo cơ thể (dùng cho gợi ý size và phối đồ). */
export default function BodyProfilePage() {
  useCrumbs(['Tài khoản', 'Số đo của tôi']);
  const [form, setForm] = useState(EMPTY);
  const [saved, setSaved] = useState(null); // hồ sơ đang lưu trên máy chủ (null = chưa có)
  const [errors, setErrors] = useState({});
  const [loading, setLoading] = useState(true);
  const [saving, setSaving] = useState(false);
  const [message, setMessage] = useState({ type: '', text: '' });
  const [confirmDelete, setConfirmDelete] = useState(false);
  // Lỗi xóa số đo: hiện trong hộp thoại xác nhận, đóng hộp thoại là xoá
  const [deleteError, setDeleteError] = useState('');
  const closeConfirm = () => {
    if (saving) return;
    setConfirmDelete(false);
    setDeleteError('');
  };

  const fill = (p) => setForm(p ? Object.fromEntries(Object.keys(EMPTY).map((k) => [k, p[k] ?? ''])) : EMPTY);

  useEffect(() => {
    getBodyProfile()
      .then((p) => {
        setSaved(p);
        fill(p);
      })
      .catch((e) => setMessage({ type: 'error', text: e.message }))
      .finally(() => setLoading(false));
  }, []);

  const set = (key, value) => {
    setForm((f) => ({ ...f, [key]: value }));
    setErrors((e) => ({ ...e, [key]: undefined }));
    setMessage({ type: '', text: '' });
  };

  const save = async () => {
    const found = validate(form);
    setErrors(found);
    if (Object.keys(found).length) return;
    setSaving(true);
    try {
      const body = { gender: form.gender, fitPreference: form.fitPreference };
      FIELDS.forEach(({ key }) => (body[key] = toNumber(form[key])));
      const p = await saveBodyProfile(body);
      setSaved(p);
      fill(p);
      setMessage({ type: 'success', text: 'Đã lưu số đo.' });
    } catch (e) {
      setMessage({ type: 'error', text: e.message || 'Không lưu được số đo.' });
    } finally {
      setSaving(false);
    }
  };

  const remove = async () => {
    setSaving(true);
    setDeleteError('');
    try {
      await deleteBodyProfile();
      setSaved(null);
      fill(null);
      setConfirmDelete(false);
      setMessage({ type: 'success', text: 'Đã xóa số đo.' });
    } catch (e) {
      setDeleteError(e.message || 'Không xóa được số đo.');
    } finally {
      setSaving(false);
    }
  };

  return (
    <StoreAccountShell title="Số đo của tôi" subtitle="Dùng để gợi ý size phù hợp khi bạn mua quần áo. Chỉ bạn xem được số đo này.">
      {loading ? (
        <Box sx={{ display: 'flex', justifyContent: 'center', py: 10 }}>
          <CircularProgress size={36} sx={{ color: C.cyan }} />
        </Box>
      ) : (
        // Không còn mô hình 3D: một thẻ rộng chia 2 cột — trái thông tin cơ bản (bắt buộc), phải số đo chi tiết (không bắt buộc)
        <Box sx={{ ...cardSx, p: { xs: 2.5, md: 4 }, maxWidth: 1040 }}>
          <Box
            sx={{
              display: 'grid',
              gridTemplateColumns: { xs: '1fr', md: 'minmax(0, 1fr) minmax(0, 1fr)' },
              columnGap: 5,
              rowGap: 3
            }}
          >
            {/* CỘT TRÁI: thông tin cơ bản */}
            <Box sx={{ minWidth: 0 }}>
              <Typography sx={{ fontWeight: 800, fontSize: 16, color: '#0F172A' }}>Thông tin cơ bản</Typography>
              <Typography sx={{ fontSize: 13, color: C.muted, mt: 0.25, mb: 2.5 }}>Bắt buộc để gợi ý size.</Typography>

              <Typography sx={{ fontWeight: 700, mb: 1 }}>Giới tính</Typography>
              <Choice options={GENDERS} value={form.gender} onChange={(v) => set('gender', v)} />
              {errors.gender && <Typography sx={{ color: C.error, fontSize: 13, mt: 0.5 }}>{errors.gender}</Typography>}

              <Box sx={{ display: 'grid', gridTemplateColumns: { xs: '1fr', sm: '1fr 1fr' }, gap: 2, mt: 3 }}>
                {BASIC_FIELDS.map(({ key, label, unit, hint }) => (
                  <TextField
                    key={key}
                    label={label}
                    value={form[key]}
                    onChange={(e) => set(key, e.target.value.replace(/[^\d.,]/g, ''))}
                    error={Boolean(errors[key])}
                    helperText={errors[key] || hint || ' '}
                    autoComplete="off"
                    sx={inputSx(errors[key])}
                    slotProps={{
                      htmlInput: { inputMode: 'decimal', maxLength: 5 },
                      input: { endAdornment: <InputAdornment position="end">{unit}</InputAdornment> }
                    }}
                  />
                ))}
              </Box>

              <Typography sx={{ fontWeight: 700, mt: 1, mb: 1 }}>Bạn thích mặc</Typography>
              <Choice options={FITS} value={form.fitPreference} onChange={(v) => set('fitPreference', v)} />
            </Box>

            {/* CỘT PHẢI: số đo chi tiết, có thì gợi ý size chính xác hơn */}
            <Box
              sx={{
                minWidth: 0,
                pl: { md: 5 },
                borderLeft: { md: `1px solid ${C.border}` },
                pt: { xs: 3, md: 0 },
                borderTop: { xs: `1px solid ${C.border}`, md: 'none' }
              }}
            >
              <Typography sx={{ fontWeight: 800, fontSize: 16, color: '#0F172A' }}>Số đo chi tiết</Typography>
              <Typography sx={{ fontSize: 13, color: C.muted, mt: 0.25, mb: 2.5 }}>
                Không bắt buộc. Có thêm số đo thì gợi ý size chính xác hơn.
              </Typography>
              <Box sx={{ display: 'grid', gridTemplateColumns: { xs: '1fr', sm: '1fr 1fr' }, gap: 2 }}>
                {DETAIL_FIELDS.map(({ key, label, unit, hint }) => (
                  <TextField
                    key={key}
                    label={label}
                    value={form[key]}
                    onChange={(e) => set(key, e.target.value.replace(/[^\d.,]/g, ''))}
                    error={Boolean(errors[key])}
                    helperText={errors[key] || hint || ' '}
                    autoComplete="off"
                    sx={inputSx(errors[key])}
                    slotProps={{
                      htmlInput: { inputMode: 'decimal', maxLength: 5 },
                      input: { endAdornment: <InputAdornment position="end">{unit}</InputAdornment> }
                    }}
                  />
                ))}
              </Box>
            </Box>
          </Box>

          {message.text && (
            <Typography sx={{ mt: 2.5, fontSize: 13.5, fontWeight: 600, color: message.type === 'error' ? C.error : C.teal }}>
              {message.text}
            </Typography>
          )}

          {/* color="inherit": tránh luật chữ đỏ của StorefrontLayout làm nút đỏ mất chữ */}
          <Box sx={{ display: 'flex', gap: 1.5, mt: 3, pt: 3, borderTop: `1px solid ${C.border}`, flexWrap: 'wrap' }}>
            <Button color="inherit" onClick={save} disabled={saving} sx={primaryButtonSx}>
              {saving ? 'Đang lưu…' : 'Lưu số đo'}
            </Button>
            {saved && (
              <Button color="inherit" onClick={() => setConfirmDelete(true)} disabled={saving} sx={{ ...outlineButtonSx, color: C.error }}>
                Xóa số đo
              </Button>
            )}
          </Box>
        </Box>
      )}

      <Dialog open={confirmDelete} onClose={closeConfirm} maxWidth="xs" fullWidth>
        <DialogTitle sx={{ fontWeight: 800 }}>Xóa số đo?</DialogTitle>
        <DialogContent>
          <Typography sx={{ color: C.muted, fontSize: 14 }}>Bạn sẽ không nhận được gợi ý size cho đến khi nhập lại.</Typography>
          {deleteError && <Typography sx={{ mt: 1.5, fontSize: 13.5, fontWeight: 600, color: C.error }}>{deleteError}</Typography>}
        </DialogContent>
        <DialogActions sx={{ px: 3, pb: 2.5 }}>
          <Button color="inherit" onClick={closeConfirm} disabled={saving} sx={outlineButtonSx}>
            Quay lại
          </Button>
          <Button
            color="inherit"
            onClick={remove}
            disabled={saving}
            sx={{ ...primaryButtonSx, bgcolor: C.error, color: '#fff', '&:hover': { bgcolor: '#B83737' } }}
          >
            Xóa
          </Button>
        </DialogActions>
      </Dialog>
    </StoreAccountShell>
  );
}
