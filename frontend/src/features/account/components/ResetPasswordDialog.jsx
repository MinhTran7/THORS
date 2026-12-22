import { useState } from 'react';
import { useFormik } from 'formik';
import * as Yup from 'yup';
import { Alert, Dialog, DialogActions, DialogContent, DialogTitle, Typography } from '@mui/material';
import { Stack } from './Flex';
import { accountsApi } from '../api';
import { brand } from '../tokens';
import { confirmPassword, newPassword } from '../validation';
import { BrandButton, OutlineButton } from './Brand';
import { FormField, PasswordInput } from './Form';

const schema = Yup.object({ password: newPassword, confirmPassword });

// Dùng cho: Admin đặt lại mật khẩu Shop Owner, Owner đặt lại mật khẩu Family Member.
export default function ResetPasswordDialog({ account, onClose, onDone }) {
  const [error, setError] = useState('');
  const form = useFormik({
    initialValues: { password: '', confirmPassword: '' },
    validationSchema: schema,
    onSubmit: async (values) => {
      setError('');
      try {
        await accountsApi.resetPassword(account.id, values);
        onDone(`Đã đặt lại mật khẩu cho ${account.fullName}.`);
      } catch (e) {
        setError(e.message);
      }
    }
  });
  const fieldError = (name) => (form.touched[name] && form.errors[name]) || '';

  return (
    <Dialog open={Boolean(account)} onClose={onClose} fullWidth maxWidth="xs">
      <form onSubmit={form.handleSubmit} noValidate>
        <DialogTitle>Đặt lại mật khẩu</DialogTitle>
        <DialogContent>
          <Typography variant="body2" sx={{ color: brand.muted, mb: 2 }}>
            {`Đặt mật khẩu mới cho ${account?.fullName}. Tài khoản sẽ bị đăng xuất khỏi mọi thiết bị và nên đổi mật khẩu sau khi đăng nhập lại.`}
          </Typography>
          {error && (
            <Alert severity="error" sx={{ mb: 2 }}>
              {error}
            </Alert>
          )}
          <Stack spacing={2}>
            <FormField label="Mật khẩu mới" error={fieldError('password')}>
              <PasswordInput
                label="Mật khẩu mới"
                name="password"
                autoComplete="new-password"
                value={form.values.password}
                onChange={form.handleChange}
                onBlur={form.handleBlur}
                error={Boolean(fieldError('password'))}
              />
            </FormField>
            <FormField label="Xác nhận mật khẩu" error={fieldError('confirmPassword')}>
              <PasswordInput
                label="Xác nhận mật khẩu"
                name="confirmPassword"
                autoComplete="new-password"
                value={form.values.confirmPassword}
                onChange={form.handleChange}
                onBlur={form.handleBlur}
                error={Boolean(fieldError('confirmPassword'))}
              />
            </FormField>
          </Stack>
        </DialogContent>
        <DialogActions sx={{ px: 3, pb: 2.5 }}>
          <OutlineButton onClick={onClose}>Hủy</OutlineButton>
          <BrandButton type="submit" disabled={form.isSubmitting}>
            {form.isSubmitting ? 'Đang đặt lại…' : 'Đặt lại mật khẩu'}
          </BrandButton>
        </DialogActions>
      </form>
    </Dialog>
  );
}