import { useEffect, useMemo, useRef, useState } from 'react';
import useSWR from 'swr';
import { useFormik } from 'formik';
import * as Yup from 'yup';
import { Alert, Box, CircularProgress, Typography } from '@mui/material';
import { Stack } from '../components/Flex';
import { Link as RouterLink } from 'react-router-dom';
import { CloudUploadOutlined, InfoCircleOutlined, KeyOutlined, UserOutlined } from '@ant-design/icons';
import { formatMonthYear } from '../format';
import { RoleChip } from '../components/Chips';
import { useAuth } from 'features/auth/AuthProvider';
import { useCrumbs } from 'layouts/crumbs';
import { imageError } from 'services/imageUpload';
import { accountsApi } from '../api';
import { brand, cardSx, fs } from '../tokens';
import { fullName, phone, toLocalPhone } from '../validation';
import { BrandButton, OutlineButton } from '../components/Brand';
import { FormField, TextInput } from '../components/Form';
import { NoticeBox, PageHeader } from '../components/Blocks';
import { useToast } from '../components/Toast';
import UserAvatar from '../components/UserAvatar';
import { C } from 'features/shop/storeTheme';
import { StoreAccountShell, storeNoticeSx, storePanelSx, useIsCustomer } from '../components/StoreAccount';

const schema = Yup.object({ fullName, phone });

/** Một dòng thông tin chỉ để xem trong phần Tài khoản & bảo mật. */
function AccountFact({ label, children }) {
  return (
    <Box>
      <Typography sx={{ color: brand.muted, fontSize: fs.caption }}>{label}</Typography>
      <Box sx={{ color: brand.ink, fontSize: fs.body, fontWeight: 600, mt: 0.5 }}>{children}</Box>
    </Box>
  );
}

// Trang Cập nhật hồ sơ: tên, số điện thoại, ảnh đại diện. Không có thay đổi nào được gửi đi trước khi bấm Lưu
export default function UpdateProfilePage() {
  useCrumbs(['Hồ sơ', 'Cập nhật hồ sơ']);
  const { account, reload } = useAuth();
  const isCustomer = useIsCustomer();
  const { data, mutate } = useSWR('account-profile', accountsApi.profile, { revalidateOnFocus: false });
  const [toast, showToast] = useToast();
  const [error, setError] = useState('');
  // undefined = giữ ảnh hiện tại, '' = xóa ảnh khi Lưu, File = ảnh mới sẽ được đẩy lên khi Lưu
  const [photo, setPhoto] = useState(undefined);
  const [photoError, setPhotoError] = useState('');
  const inputRef = useRef(null);

  // Ảnh mới chỉ xem trước bằng URL tạm của trình duyệt, chưa gửi đi đâu cả.
  const preview = useMemo(() => (photo instanceof File ? URL.createObjectURL(photo) : null), [photo]);
  useEffect(() => () => preview && URL.revokeObjectURL(preview), [preview]);
  const avatar = photo === undefined ? data?.avatarUrl : photo === '' ? '' : preview;

  const form = useFormik({
    enableReinitialize: true,
    initialValues: { fullName: data?.fullName ?? '', phone: toLocalPhone(data?.phone) },
    validationSchema: schema,
    onSubmit: async (values) => {
      setError('');
      try {
        if (form.dirty) {
          await accountsApi.updateProfile({ fullName: values.fullName.trim(), phone: values.phone.trim() || undefined });
        }
        // Backend đẩy ảnh mới lên Cloudinary, lưu vào hồ sơ rồi xóa ảnh cũ.
        if (photo instanceof File) await accountsApi.replaceAvatar(photo);
        else if (photo === '') await accountsApi.removeAvatar();
        setPhoto(undefined);
        await Promise.all([mutate(), reload()]);
        showToast('Hồ sơ của bạn đã được cập nhật.');
      } catch (e) {
        // Thông tin đã lưu (nếu có) vẫn được tải lại; ảnh chưa lưu thì giữ để người dùng thử lại.
        await mutate();
        setError(e.message);
      }
    }
  });

  function pickFile(file) {
    if (inputRef.current) inputRef.current.value = '';
    if (!file) return;
    const problem = imageError(file);
    setPhotoError(problem);
    if (!problem) setPhoto(file);
  }

  const role = data?.role ?? account?.role;
  const passwordEnabled = data?.passwordEnabled ?? account?.passwordEnabled;
  const changed = form.dirty || photo !== undefined;
  const saving = form.isSubmitting;
  const fieldError = (name) => (form.touched[name] && form.errors[name]) || '';

  const header = {
    back: { to: '/profile', label: 'Hồ sơ cá nhân', icon: <UserOutlined /> },
    title: 'Cập nhật hồ sơ',
    subtitle: 'Giữ thông tin luôn mới để chúng tôi có thể liên lạc với bạn.'
  };
  // Khách hàng: khung cửa hàng (khung vuông, nút đen); các vai trò khác giữ giao diện quản trị
  const card = isCustomer ? storePanelSx : cardSx;
  const Shell = isCustomer ? StoreAccountShell : Box;
  const shellProps = isCustomer ? header : {};

  return (
    <Shell {...shellProps}>
      {!isCustomer && <PageHeader {...header} />}
      {error && (
        <Alert severity="error" sx={{ mb: 2 }}>
          {error}
        </Alert>
      )}
      {/* Hai khung chia khoảng 3 : 2 và cao bằng nhau (khung phải giãn theo khung trái) */}
      <Box
        sx={{
          display: 'grid',
          gridTemplateColumns: { xs: '1fr', md: 'minmax(0, 3fr) minmax(0, 2fr)' },
          gap: 3,
          alignItems: 'stretch'
        }}
      >
        <Box
          component="form"
          onSubmit={form.handleSubmit}
          noValidate
          sx={{ ...card, p: { xs: 3, md: 4 }, display: 'flex', flexDirection: 'column' }}
        >
          <Typography variant="h5" sx={{ color: brand.ink, fontSize: fs.cardTitle }}>
            Thông tin chi tiết
          </Typography>
          <Stack spacing={3} sx={{ mt: 3 }}>
            <FormField label="Họ và tên" error={fieldError('fullName')}>
              <TextInput
                label="Họ và tên"
                name="fullName"
                value={form.values.fullName}
                onChange={form.handleChange}
                onBlur={form.handleBlur}
                error={Boolean(fieldError('fullName'))}
              />
            </FormField>
            <Box sx={{ display: 'grid', gridTemplateColumns: { xs: '1fr', sm: '1fr 1fr' }, gap: 2.5 }}>
              <FormField label="Số điện thoại" error={fieldError('phone')}>
                <TextInput
                  label="Số điện thoại"
                  name="phone"
                  autoComplete="tel"
                  value={form.values.phone}
                  onChange={form.handleChange}
                  onBlur={form.handleBlur}
                  error={Boolean(fieldError('phone'))}
                />
              </FormField>
              <FormField label="Email">
                <TextInput label="Email" value={data?.email ?? ''} disabled />
              </FormField>
            </Box>
            <NoticeBox icon={<InfoCircleOutlined />} sx={isCustomer ? storeNoticeSx : undefined}>
              Email là tên đăng nhập nên không thể thay đổi.
            </NoticeBox>
            <Stack direction={{ xs: 'column', sm: 'row' }} justifyContent="flex-end" alignItems={{ sm: 'center' }} spacing={1.5}>
              <BrandButton type="submit" disabled={!changed || saving} sx={{ fontSize: fs.body }}>
                {saving ? 'Đang lưu…' : 'Lưu'}
              </BrandButton>
            </Stack>
          </Stack>

          {/* Tài khoản & bảo mật: chỉ để xem, kèm lối tắt sang Đổi mật khẩu */}
          <Box sx={{ mt: 3, pt: 3, borderTop: `1px solid ${isCustomer ? C.line : brand.line}` }}>
            <Typography variant="h5" sx={{ color: brand.ink, fontSize: fs.cardTitle }}>
              Tài khoản &amp; bảo mật
            </Typography>
            <Box
              sx={{
                mt: 2.5,
                display: 'grid',
                gridTemplateColumns: 'repeat(auto-fit, minmax(min(180px, 100%), 1fr))',
                gap: 2.5
              }}
            >
              {/* Khách không cần thấy vai trò của mình */}
              {!isCustomer && <AccountFact label="Vai trò">{role ? <RoleChip role={role} /> : '—'}</AccountFact>}
              <AccountFact label="Thành viên từ">{data?.createdAt ? formatMonthYear(data.createdAt) : '—'}</AccountFact>
              <AccountFact label="Đăng nhập bằng">{passwordEnabled ? 'Email và mật khẩu' : 'Tài khoản liên kết'}</AccountFact>
            </Box>
            {passwordEnabled && (
              <OutlineButton
                component={RouterLink}
                to="/profile/password"
                startIcon={<KeyOutlined />}
                sx={{ mt: 2.5, fontSize: fs.body }}
              >
                Đổi mật khẩu
              </OutlineButton>
            )}
          </Box>
        </Box>

        <Box>
          <Box sx={{ ...card, p: { xs: 3, md: 4 }, height: '100%', boxSizing: 'border-box', display: 'flex', flexDirection: 'column' }}>
            <Typography variant="h5" sx={{ color: brand.ink, mb: 2, fontSize: fs.cardTitle }}>
              Ảnh đại diện
            </Typography>
            {/* Ảnh nằm giữa phần trống còn lại của khung */}
            <Stack alignItems="center" justifyContent="center" spacing={1.25} sx={{ flex: 1, py: 2 }}>
              <UserAvatar name={form.values.fullName || data?.fullName} src={avatar} size={180} />
              <Typography sx={{ color: brand.muted, fontSize: fs.caption }}>
                {photo === undefined ? 'Ảnh hiện tại' : photo === '' ? 'Ảnh sẽ bị xóa' : 'Ảnh mới (lưu để áp dụng)'}
              </Typography>
            </Stack>
            <Box
              component="label"
              onDragOver={(event) => event.preventDefault()}
              onDrop={(event) => {
                event.preventDefault();
                if (!saving) pickFile(event.dataTransfer.files?.[0]);
              }}
              sx={{
                mt: 2.5,
                p: 4,
                display: 'block',
                textAlign: 'center',
                border: `1.5px dashed ${isCustomer ? C.ink : brand.cyan}`,
                borderRadius: isCustomer ? 0 : '12px',
                bgcolor: isCustomer ? C.sand : '#F4FCFD',
                cursor: saving ? 'not-allowed' : 'pointer',
                opacity: saving ? 0.6 : 1
              }}
            >
              <input
                ref={inputRef}
                type="file"
                hidden
                accept="image/png,image/jpeg"
                disabled={saving}
                onChange={(event) => pickFile(event.target.files?.[0])}
              />
              {saving && photo instanceof File ? <CircularProgress size={26} /> : <CloudUploadOutlined style={{ fontSize: 30 }} />}
              <Typography variant="subtitle2" sx={{ color: brand.ink, mt: 0.5, fontSize: fs.body }}>
                {saving && photo instanceof File ? 'Đang tải lên…' : 'Chọn ảnh mới'}
              </Typography>
              <Typography sx={{ color: brand.muted, fontSize: fs.caption }}>Ảnh vuông, JPG hoặc PNG · tối đa 5 MB</Typography>
            </Box>
            {photoError && (
              <Alert severity="error" sx={{ mt: 1.5 }}>
                {photoError}
              </Alert>
            )}
            <OutlineButton
              fullWidth
              sx={{ mt: 1.5, fontSize: fs.body }}
              disabled={!avatar || saving}
              onClick={() => {
                setPhotoError('');
                // Đánh dấu xóa ảnh khi Lưu; chưa có ảnh đã lưu thì chỉ cần bỏ ảnh vừa chọn.
                setPhoto(data?.avatarUrl ? '' : undefined);
              }}
            >
              Xóa ảnh
            </OutlineButton>
          </Box>
        </Box>
      </Box>
      {toast}
    </Shell>
  );
}
