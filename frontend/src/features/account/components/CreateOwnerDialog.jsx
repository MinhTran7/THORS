import { useState } from 'react';
import { useFormik } from 'formik';
import * as Yup from 'yup';
import { Alert, Box, Dialog, DialogActions, DialogContent, DialogTitle, Typography } from '@mui/material';
import { Stack } from './Flex';
import { accountsApi } from '../api';
import { brand, fs } from '../tokens';
import { fullName, newPassword, phone } from '../validation';
import { BrandButton, OutlineButton } from './Brand';
import { FormField, PasswordInput, TextInput } from './Form';

// Admin chỉ được tạo tài khoản Chủ cửa hàng (backend AccountService.create chặn các vai trò khác).
const OWNER_ROLE = 'OWNER';

const schema = Yup.object({
  fullName,
  email: Yup.string().trim().required('Vui lòng nhập địa chỉ email.').email('Địa chỉ email không hợp lệ.'),
  phone: phone.required('Vui lòng nhập số điện thoại.'),
  password: newPassword,
  confirmPassword: Yup.string()
    .required('Vui lòng nhập lại mật khẩu.')
    .oneOf([Yup.ref('password')], 'Mật khẩu nhập lại không khớp.')
});

const EMPTY = { fullName: '', email: '', phone: '', password: '', confirmPassword: '' };

/** Hộp thoại "Tạo tài khoản chủ cửa hàng" trên trang Accounts của Admin. onCreated nhận tài khoản vừa tạo. */
export default function CreateOwnerDialog({ open, onClose, onCreated }) {
  const [error, setError] = useState('');
  const form = useFormik({
    initialValues: EMPTY,
    validationSchema: schema,
    onSubmit: async (values, helpers) => {
      setError('');
      try {
        const created = await accountsApi.create({
          role: OWNER_ROLE,
          fullName: values.fullName.trim(),
          email: values.email.trim(),
          phone: values.phone.trim(),
          password: values.password,
          confirmPassword: values.confirmPassword
        });
        helpers.resetForm();
        onCreated(created);
      } catch (e) {
        setError(e.message);
      }
    }
  });

  const close = () => {
    if (form.isSubmitting) return;
    form.resetForm();
    setError('');
    onClose();
  };
  const fieldError = (name) => (form.touched[name] && form.errors[name]) || '';
  const bind = (name) => ({
    name,
    value: form.values[name],
    onChange: form.handleChange,
    onBlur: form.handleBlur,
    error: Boolean(fieldError(name))
  });

  return (
    <Dialog open={open} onClose={close} fullWidth maxWidth="sm">
      <Box component="form" onSubmit={form.handleSubmit} noValidate>
        <DialogTitle sx={{ fontSize: fs.cardTitle }}>Tạo tài khoản chủ cửa hàng</DialogTitle>
        <DialogContent>
          <Typography variant="caption" sx={{ color: brand.muted, display: 'block', mb: 2 }}>
            Tất cả các trường đều bắt buộc. Chủ cửa hàng xác minh email rồi phải đổi mật khẩu ở lần đăng nhập đầu tiên.
          </Typography>
          {error && (
            <Alert severity="error" sx={{ mb: 2 }}>
              {error}
            </Alert>
          )}
          <Stack spacing={2.5}>
            <FormField label="Họ và tên" error={fieldError('fullName')}>
              <TextInput label="Họ và tên" placeholder="Nhập họ và tên" autoFocus {...bind('fullName')} />
            </FormField>
            <Box sx={{ display: 'grid', gridTemplateColumns: { xs: '1fr', sm: '1fr 1fr' }, gap: 2.5 }}>
              <FormField label="Email" error={fieldError('email')}>
                <TextInput label="Email" placeholder="name@example.com" autoComplete="off" {...bind('email')} />
              </FormField>
              <FormField label="Số điện thoại" error={fieldError('phone')}>
                <TextInput label="Số điện thoại" placeholder="0912 345 678" autoComplete="off" {...bind('phone')} />
              </FormField>
            </Box>
            <Box sx={{ display: 'grid', gridTemplateColumns: { xs: '1fr', sm: '1fr 1fr' }, gap: 2.5 }}>
              <FormField label="Mật khẩu tạm thời" error={fieldError('password')} helper="Tối thiểu 10 ký tự.">
                <PasswordInput label="Mật khẩu tạm thời" placeholder="Tạo mật khẩu tạm thời" autoComplete="new-password" {...bind('password')} />
              </FormField>
              <FormField label="Nhập lại mật khẩu" error={fieldError('confirmPassword')}>
                <PasswordInput label="Nhập lại mật khẩu" placeholder="Nhập lại mật khẩu" autoComplete="new-password" {...bind('confirmPassword')} />
              </FormField>
            </Box>
          </Stack>
        </DialogContent>
        <DialogActions sx={{ px: 3, pb: 2.5 }}>
          <OutlineButton onClick={close} disabled={form.isSubmitting} sx={{ fontSize: fs.body }}>
            Hủy
          </OutlineButton>
          <BrandButton type="submit" disabled={form.isSubmitting} sx={{ fontSize: fs.body }}>
            {form.isSubmitting ? 'Đang tạo…' : 'Tạo tài khoản'}
          </BrandButton>
        </DialogActions>
      </Box>
    </Dialog>
  );
}
