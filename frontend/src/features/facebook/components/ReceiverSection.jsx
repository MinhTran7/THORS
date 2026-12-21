import { useEffect, useState } from 'react';
import { normalizePhone } from '../addressParser';
import { Box, Button, Chip, TextField, Tooltip, Typography } from '@mui/material';
import { EnvironmentOutlined } from '@ant-design/icons';
import ShippingAddressFields from '../ShippingAddressFields';
import { C as POS, cardSx, primaryButtonSx } from '../../sales/theme';
import { C, formInputSx, formLabelSx } from '../constants';

/** Bước 2 - Chốt đơn: thông tin người nhận (gọn 1 dòng khi đủ, hoặc form nhập). */
export default function ReceiverSection({
  customerSummary,
  customerName,
  customerPhone,
  addressParts,
  onSaveReceiver,
  onStartEdit,
  onCancelEdit,
  editCustomer,
  customerComplete,
  setCustomerName,
  submitAttempted,
  nameValid,
  editPhoneManually,
  setCustomerPhone,
  phoneValid,
  detectedPhone,
  phoneManualRef,
  detectedAddress,
  addressManual,
  addressSourceRef,
  newAddressInChat,
  applyAddressText,
  editAddressManually,
  addressCheck,
  formKey
}) {
  // Ô đã rời khỏi (blur): báo lỗi ngay dưới ô đó, không đợi bấm chốt đơn. Đổi khách (formKey) thì xóa.
  const [touched, setTouched] = useState({});
  useEffect(() => setTouched({}), [formKey]);
  const touch = (field) => setTouched((t) => (t[field] ? t : { ...t, [field]: true }));
  const showNameError = (submitAttempted || touched.name) && !nameValid;
  const showPhoneError = (submitAttempted || touched.phone || customerPhone.replace(/\D/g, '').length >= 10) && !phoneValid;

  return (
    <>
      {customerSummary ? (
        <Box sx={{ ...cardSx, borderRadius: '14px', display: 'flex', alignItems: 'center', gap: 1.25, p: 1.5, mb: 1.5 }}>
          <Box sx={{ width: 36, height: 36, flexShrink: 0, borderRadius: '50%', display: 'grid', placeItems: 'center', bgcolor: '#E0F7FA', color: POS.cyanText }}>
            <EnvironmentOutlined style={{ fontSize: 17 }} />
          </Box>
          <Box sx={{ flex: 1, minWidth: 0 }}>
            <Typography sx={{ fontSize: 13, fontWeight: 700, color: POS.text }} noWrap>
              {customerName.trim()} · {normalizePhone(customerPhone) || customerPhone}
            </Typography>
            <Typography sx={{ fontSize: 12, color: POS.muted, lineHeight: 1.4 }}>
              {[addressParts.street, addressParts.ward?.name, addressParts.province?.name].filter(Boolean).join(', ')}
            </Typography>
          </Box>
          <Button size="small" onClick={onStartEdit} sx={{ minWidth: 0, px: 1, fontSize: 12.5, fontWeight: 700, textTransform: 'none', color: POS.cyanText }}>
            Sửa
          </Button>
        </Box>
      ) : (
        <Box sx={{ ...cardSx, borderRadius: '14px', p: 1.5, mb: 1.5 }}>
      <Typography sx={{ fontSize: 13, fontWeight: 700, color: POS.text, mb: 1 }}>Thông tin người nhận</Typography>
      <Box sx={{ display: 'flex', flexDirection: 'column', gap: 1.25 }}>
        {/* Họ tên */}
        <Box>
          <Typography sx={formLabelSx}>
            Họ tên người nhận{' '}
            <Box component="span" sx={{ color: C.danger }}>
              *
            </Box>
          </Typography>
          <TextField
            fullWidth
            size="small"
            placeholder="VD: Nguyễn Văn A"
            value={customerName}
            onChange={(e) => setCustomerName(e.target.value)}
            onBlur={() => touch('name')}
            error={showNameError}
            helperText={
              showNameError
                ? customerName.trim()
                  ? 'Họ tên chỉ gồm chữ cái (ít nhất 2 chữ), không có số hay ký hiệu'
                  : 'Nhập họ tên người nhận'
                : ''
            }
            slotProps={{ htmlInput: { maxLength: 100 } }}
            sx={formInputSx}
          />
        </Box>

        {/* Số điện thoại: nhận mọi kiểu viết, tự chuẩn hóa khi rời ô */}
        <Box>
          <Typography sx={formLabelSx}>
            Số điện thoại{' '}
            <Box component="span" sx={{ color: C.danger }}>
              *
            </Box>
          </Typography>
          <TextField
            fullWidth
            size="small"
            placeholder="VD: 0912 345 678"
            value={customerPhone}
            onChange={(e) => editPhoneManually(e.target.value)}
            onBlur={() => {
              touch('phone');
              const phone = normalizePhone(customerPhone);
              if (phone) setCustomerPhone(phone);
            }}
            error={showPhoneError}
            helperText={
              showPhoneError
                ? customerPhone.trim()
                  ? 'SĐT di động 10 số, đầu 03/05/07/08/09 (VD: 0912345678)'
                  : 'Nhập số điện thoại người nhận'
                : ''
            }
            slotProps={{ htmlInput: { inputMode: 'tel', maxLength: 20 } }}
            sx={formInputSx}
          />
          {detectedPhone && normalizePhone(customerPhone) !== detectedPhone && (
            <Chip
              size="small"
              label={`Dùng SĐT trong chat: ${detectedPhone}`}
              onClick={() => {
                setCustomerPhone(detectedPhone);
                phoneManualRef.current = false;
              }}
              sx={{ mt: 0.5, fontSize: 12, cursor: 'pointer', bgcolor: '#E0F2FE', color: '#0E7490', fontWeight: 600 }}
            />
          )}
        </Box>

        {/* Địa chỉ 3 phần + kiểm tra bản đồ */}
        <Box>
          <Box sx={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', flexWrap: 'wrap', gap: 1, mb: 0.75 }}>
            <Typography sx={{ ...formLabelSx, mb: 0 }}>Địa chỉ giao hàng</Typography>
            {/* Đã bỏ nút "Điền lại từ tin nhắn" (luôn hiện khi sửa tay); chỉ còn gợi ý khi khách nhắn địa chỉ MỚI */}
            {detectedAddress && newAddressInChat && (addressManual || addressSourceRef.current !== detectedAddress) && (
              <Tooltip title={`Tách địa chỉ khách nhắn: "${detectedAddress}"`}>
                <Chip
                  size="small"
                  label="Có địa chỉ mới trong tin nhắn — điền"
                  onClick={() => applyAddressText(detectedAddress)}
                  sx={{
                    fontSize: 12,
                    cursor: 'pointer',
                    bgcolor: '#FFF7AE',
                    color: '#713F12',
                    fontWeight: newAddressInChat ? 700 : 600,
                    border: newAddressInChat ? '1px solid #EAB308' : 'none'
                  }}
                />
              </Tooltip>
            )}
          </Box>
          <ShippingAddressFields
            value={addressParts}
            onChange={editAddressManually}
            showErrors={submitAttempted}
            check={addressCheck}
            formKey={formKey}
          />
        </Box>

        {/* Hủy / Lưu đặt cuối phần người nhận: điền xong ở dưới là bấm luôn, không phải lướt ngược lên đầu */}
        <Box sx={{ display: 'flex', justifyContent: 'flex-end', gap: 1 }}>
          {/* "Hủy" (chỉ khi đang sửa từ dòng thu gọn): bỏ phần vừa sửa, trả về như trước khi bấm Sửa rồi thu gọn */}
          {editCustomer && (
            <Button size="small" variant="outlined" onClick={onCancelEdit} sx={{ fontSize: 12.5, fontWeight: 600, textTransform: 'none', borderRadius: '8px', color: C.muted, borderColor: C.border }}>
              Hủy
            </Button>
          )}
          {/* "Lưu": nhớ thông tin của khách này (đổi khách / tải lại trang vẫn giữ) rồi thu gọn thành 1 dòng.
              Chưa đủ / sai thông tin thì mờ nút (ô nào sai đã báo đỏ ở trên) */}
          <Button
            size="small"
            variant="contained"
            disableElevation
            disabled={!customerComplete}
            onClick={onSaveReceiver}
            sx={{
              ...primaryButtonSx,
              fontSize: 12.5,
              borderRadius: '8px'
            }}
          >
            Lưu thông tin
          </Button>
        </Box>
      </Box>
        </Box>
      )}
    </>
  );
}
