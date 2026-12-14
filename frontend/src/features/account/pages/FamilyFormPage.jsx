import { useState } from 'react';
import { Link as RouterLink, useNavigate } from 'react-router-dom';
import { useFormik } from 'formik';
import * as Yup from 'yup';
import { Alert, Box, Typography } from '@mui/material';
import { Stack } from '../components/Flex';
import { InfoCircleOutlined } from '@ant-design/icons';
import { useCrumbs } from 'layouts/crumbs';
import { accountsApi } from '../api';
import { brand, cardSx } from '../tokens';
import { fullName, newPassword, phone } from '../validation';
import { PASSWORD_HINT } from 'features/auth/validation';
import { BrandButton, BrandSwitch, OutlineButton } from '../components/Brand';
import { RoleChip } from '../components/Chips';
import { NoticeBox, PageHeader } from '../components/Blocks';
import { FormField, PasswordInput, TextInput } from '../components/Form';

// Chỉ còn tài khoản Family member nên role luôn cố định.
const FAMILY_ROLE = 'FAMILY_MEMBER';

const createSchema = Yup.object({
  fullName,
  email: Yup.string().trim().required('Vui lòng nhập địa chỉ email.').email('Địa chỉ email không hợp lệ.'),
  phone: phone.required('Vui lòng nhập số điện thoại.'),
  password: newPassword
});

// Chỉ tạo mới (/family/new). Chủ cửa hàng không sửa được thông tin của thành viên gia đình, chỉ xem chi tiết.
export default function FamilyFormPage() {
  useCrumbs(['Gia đình', 'Thêm thành viên gia đình']);
  const navigate = useNavigate();
  const [error, setError] = useState('');

  const form = useFormik({
    initialValues: { fullName: '', email: '', phone: '', password: '', activate: true },
    validationSchema: createSchema,
    onSubmit: async (values) => {
      setError('');
      try {
        const created = await accountsApi.create({
          role: FAMILY_ROLE,
          fullName: values.fullName.trim(),
          email: values.email.trim(),
          phone: values.phone.trim(),
          password: values.password,
          confirmPassword: values.password
        });
        if (!values.activate) await accountsApi.setStatus(created.id, 'DISABLED');
        navigate('/family', {
          state: {
            toast: created.mailSent
              ? `Đã tạo tài khoản cho ${created.fullName} và gửi thông tin đăng nhập tới ${created.email}.`
              : `Đã tạo tài khoản cho ${created.fullName} nhưng chưa gửi được email. Vui lòng tự báo thông tin đăng nhập cho người dùng.`
          }
        });
      } catch (e) {
        setError(e.message);
      }
    }
  });
  const fieldError = (name) => (form.touched[name] && form.errors[name]) || '';
  const bind = (name) => ({
    name,
    value: form.values[name],
    onChange: form.handleChange,
    onBlur: form.handleBlur,
    error: Boolean(fieldError(name))
  });

  return (
    <Box>
      <PageHeader title="Biểu mẫu thành viên gia đình" subtitle="Tạo tài khoản an toàn cho thành viên gia đình." />
      {error && (
        <Alert severity="error" sx={{ mb: 2 }}>
          {error}
        </Alert>
      )}
      <Box sx={{ display: 'grid', gridTemplateColumns: { xs: '1fr', md: 'minmax(0, 1fr) 320px' }, gap: 3, alignItems: 'start' }}>
        <Box component="form" onSubmit={form.handleSubmit} noValidate sx={{ ...cardSx, p: 3 }}>
          <Typography variant="h5" sx={{ color: brand.ink }}>
            Thông tin tài khoản
          </Typography>
          <Typography variant="caption" sx={{ color: brand.muted }}>
            Tất cả các trường đều bắt buộc. Mỗi người có một tài khoản đăng nhập riêng.
          </Typography>
          <Stack spacing={2.5} sx={{ mt: 2.5 }}>
            <FormField label="Tên" error={fieldError('fullName')}>
              <TextInput label="Tên" placeholder="Nhập họ và tên" {...bind('fullName')} />
            </FormField>
            <Box sx={{ display: 'grid', gridTemplateColumns: { xs: '1fr', sm: '1fr 1fr' }, gap: 2.5 }}>
              <FormField label="Email" error={fieldError('email')}>
                <TextInput label="Email" placeholder="name@example.com" autoComplete="off" {...bind('email')} />
              </FormField>
              <FormField label="Số điện thoại" error={fieldError('phone')}>
                <TextInput label="Số điện thoại" placeholder="0912 345 678" autoComplete="off" {...bind('phone')} />
              </FormField>
            </Box>
            <FormField
              label="Mật khẩu"
              error={fieldError('password')}
              helper={`${PASSWORD_HINT} Người dùng nên đổi mật khẩu sau lần đăng nhập đầu tiên.`}
            >
              <PasswordInput label="Mật khẩu" placeholder="Tạo mật khẩu tạm thời" autoComplete="new-password" {...bind('password')} />
            </FormField>
            <Stack
              direction="row"
              justifyContent="space-between"
              alignItems="center"
              spacing={2}
              sx={{ bgcolor: '#F7F8F4', borderRadius: '12px', p: 2 }}
            >
              <Box>
                <Typography variant="subtitle2" sx={{ color: brand.ink }}>
                  Kích hoạt tài khoản ngay
                </Typography>
                <Typography variant="caption" sx={{ color: brand.muted }}>
                  Người dùng có thể đăng nhập ngay khi tài khoản được tạo.
                </Typography>
              </Box>
              <BrandSwitch
                checked={form.values.activate}
                onChange={(event) => form.setFieldValue('activate', event.target.checked)}
                slotProps={{ input: { 'aria-label': 'Kích hoạt tài khoản ngay' } }}
              />
            </Stack>
            <Stack direction="row" spacing={1.5} justifyContent="flex-end">
              <OutlineButton component={RouterLink} to="/family">
                Hủy
              </OutlineButton>
              <BrandButton type="submit" disabled={form.isSubmitting}>
                {form.isSubmitting ? 'Đang lưu…' : 'Tạo tài khoản'}
              </BrandButton>
            </Stack>
          </Stack>
        </Box>

        <Stack spacing={2.5}>
          <Box sx={{ ...cardSx, p: 3 }}>
            <Typography variant="h5" sx={{ color: brand.ink, mb: 2 }}>
              Quyền truy cập của thành viên gia đình
            </Typography>
            <RoleChip role={FAMILY_ROLE} />
            <Typography variant="caption" sx={{ color: brand.muted, display: 'block', mt: 0.75 }}>
              Dành cho các thành viên gia đình đáng tin cậy. Tài khoản gia đình chỉ có quyền xem thông tin cửa hàng.
            </Typography>
          </Box>
          <NoticeBox title="Cửa hàng của bạn, quyền của bạn" icon={<InfoCircleOutlined />}>
            Chỉ Chủ cửa hàng mới có thể thêm tài khoản hoặc kích hoạt, vô hiệu hóa quyền truy cập.
          </NoticeBox>
          <NoticeBox title="Khởi đầu an toàn" icon={<InfoCircleOutlined />}>
            Hãy gửi thông tin đăng nhập tạm thời qua kênh riêng tư. Yêu cầu thành viên mới đổi mật khẩu sau khi đăng nhập.
          </NoticeBox>
        </Stack>
      </Box>
    </Box>
  );
}
