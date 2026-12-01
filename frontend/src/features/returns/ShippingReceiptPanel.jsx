import { useState } from 'react';
import PropTypes from 'prop-types';
import useSWR from 'swr';
import { Alert, Box, CircularProgress, Dialog, IconButton, TextField } from '@mui/material';
import { CheckCircleOutlined, CloseOutlined, CloudUploadOutlined, EditOutlined } from '@ant-design/icons';
import { getMyShippingReceipt, submitShippingReceipt, uploadReturnEvidence } from '../../services/returnService';
import { C, panelSx, panelTitleSx, storeBtnSx, storeInputsSx } from '../order/storeStyle';
import { formatVnd } from '../order/constants';

/**
 * Khung "Gửi hàng trả về" trên trang chi tiết đơn của khách: sau khi cửa hàng duyệt yêu cầu trả hàng (APPROVED),
 * khách nhập mã vận đơn, tiền cước đã trả và ảnh biên lai cước để cửa hàng biết bồi hoàn bao nhiêu (nếu lỗi do shop).
 * Sửa lại được tới khi cửa hàng nhận hàng; sau đó chỉ hiện lại thông tin đã báo.
 */

// Nhãn đặt phía trên ô nhập (giống form yêu cầu trả hàng)
const labelSx = { display: 'block', fontSize: 13, fontWeight: 600, color: C.ink, mb: 0.75 };
const req = <span style={{ color: '#D14343' }}>*</span>;

function Row({ label, children }) {
  return (
    <Box sx={{ display: 'flex', justifyContent: 'space-between', gap: 2, py: 0.75, fontSize: 14 }}>
      <Box component="span" sx={{ color: C.muted }}>
        {label}
      </Box>
      <Box component="span" sx={{ textAlign: 'right', fontWeight: 600, wordBreak: 'break-word' }}>
        {children}
      </Box>
    </Box>
  );
}

Row.propTypes = { label: PropTypes.node, children: PropTypes.node };

function ReceiptForm({ orderId, info, onSaved, onCancel }) {
  const [tracking, setTracking] = useState(info.trackingCode || '');
  const [fee, setFee] = useState(info.shippingFee != null ? String(Math.round(Number(info.shippingFee))) : '');
  const [receiptUrl, setReceiptUrl] = useState(info.receiptUrl || '');
  const [uploading, setUploading] = useState(false);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState('');
  const shopPays = info.returnShippingPayer === 'SHOP';
  const feeNumber = Number(fee || 0);

  const upload = async (e) => {
    const file = e.target.files?.[0];
    e.target.value = '';
    if (!file) return;
    if (!file.type.startsWith('image/')) {
      setError('Biên lai cần là ảnh (chụp hoặc tải ảnh lên).');
      return;
    }
    setUploading(true);
    setError('');
    try {
      const res = await uploadReturnEvidence(file);
      if (res?.url) setReceiptUrl(res.url);
    } catch (err) {
      setError(err.message || 'Không tải được ảnh biên lai, vui lòng thử lại.');
    } finally {
      setUploading(false);
    }
  };

  const save = async () => {
    if (!tracking.trim()) return setError('Vui lòng nhập mã vận đơn.');
    if (fee === '') return setError('Vui lòng nhập tiền cước đã trả (nhập 0 nếu không mất phí).');
    if (feeNumber > 0 && !receiptUrl) return setError('Vui lòng tải lên ảnh biên lai cước.');
    setSaving(true);
    setError('');
    try {
      const updated = await submitShippingReceipt(orderId, { trackingCode: tracking.trim(), shippingFee: feeNumber, receiptUrl: receiptUrl || null });
      onSaved(updated);
    } catch (err) {
      setError(err.message || 'Không lưu được thông tin gửi hàng.');
    } finally {
      setSaving(false);
    }
  };

  return (
    <Box sx={{ display: 'grid', gap: 2, mt: 2, ...storeInputsSx }}>
      <Box sx={{ display: 'grid', gridTemplateColumns: { xs: '1fr', sm: 'repeat(2, minmax(0, 1fr))' }, gap: 2, alignItems: 'start' }}>
        <Box>
          <Box component="label" htmlFor="return-tracking" sx={labelSx}>
            Mã vận đơn {req}
          </Box>
          <TextField
            id="return-tracking"
            fullWidth
            size="small"
            placeholder="Ví dụ: S12345678"
            value={tracking}
            onChange={(e) => setTracking(e.target.value.slice(0, 100))}
          />
        </Box>
        <Box>
          <Box component="label" htmlFor="return-fee" sx={labelSx}>
            Tiền cước đã trả {req}
          </Box>
          <TextField
            id="return-fee"
            fullWidth
            size="small"
            placeholder="Ví dụ: 30.000"
            // Hiện có dấu chấm ngăn cách hàng nghìn (30.000); lưu chuỗi chữ số
            value={fee === '' ? '' : Number(fee).toLocaleString('vi-VN')}
            onChange={(e) => {
              const digits = e.target.value.replace(/\D/g, '').slice(0, 7);
              setFee(digits === '' ? '' : String(Number(digits)));
            }}
            helperText={shopPays ? 'Lỗi do cửa hàng: cửa hàng bồi hoàn khoản này theo biên lai' : 'Bạn tự trả cước; vẫn nhập để cửa hàng theo dõi'}
            slotProps={{
              htmlInput: { inputMode: 'numeric' },
              input: { endAdornment: <Box component="span" sx={{ color: C.muted, fontSize: 13 }}>₫</Box> },
              formHelperText: { sx: { mx: 0 } }
            }}
          />
        </Box>
      </Box>

      <Box>
        <Box component="span" sx={labelSx}>
          Ảnh biên lai cước {feeNumber > 0 && req}
        </Box>
        {receiptUrl ? (
          <Box sx={{ display: 'flex', alignItems: 'center', gap: 1.5 }}>
            <Box sx={{ width: 72, height: 72, borderRadius: '10px', overflow: 'hidden', border: `1px solid ${C.line}`, flexShrink: 0 }}>
              <Box component="img" src={receiptUrl} alt="Biên lai cước" sx={{ width: '100%', height: '100%', objectFit: 'cover' }} />
            </Box>
            <Box component="label" sx={{ ...storeBtnSx('outline'), py: '8px', px: '14px', fontSize: 12, cursor: 'pointer' }}>
              ĐỔI ẢNH
              <input type="file" accept="image/*" hidden onChange={upload} disabled={uploading} />
            </Box>
            <IconButton size="small" aria-label="Xóa ảnh biên lai" onClick={() => setReceiptUrl('')}>
              <CloseOutlined style={{ fontSize: 12 }} />
            </IconButton>
          </Box>
        ) : (
          <Box
            component="label"
            sx={{
              display: 'flex',
              alignItems: 'center',
              justifyContent: 'center',
              gap: 1,
              height: 44,
              maxWidth: 360,
              borderRadius: '14px',
              border: `1.5px dashed ${C.line}`,
              color: C.muted,
              fontSize: 13,
              cursor: uploading ? 'wait' : 'pointer',
              '&:hover': { borderColor: C.cyan, color: C.ink }
            }}
          >
            {uploading ? <CircularProgress size={14} /> : <CloudUploadOutlined />}
            {uploading ? 'Đang tải ảnh…' : 'Chụp hoặc chọn ảnh biên lai'}
            <input type="file" accept="image/*" hidden onChange={upload} disabled={uploading} />
          </Box>
        )}
      </Box>

      {error && (
        <Alert severity="error" sx={{ borderRadius: '14px', fontSize: 13 }}>
          {error}
        </Alert>
      )}

      <Box sx={{ display: 'flex', gap: 1.25, flexWrap: 'wrap' }}>
        <Box component="button" type="button" disabled={saving || uploading} onClick={save} sx={storeBtnSx('dark')}>
          {saving ? <CircularProgress size={14} color="inherit" /> : <CheckCircleOutlined />}
          {saving ? 'ĐANG LƯU…' : 'XÁC NHẬN ĐÃ GỬI HÀNG'}
        </Box>
        {onCancel && (
          <Box component="button" type="button" disabled={saving} onClick={onCancel} sx={storeBtnSx('outline')}>
            HỦY
          </Box>
        )}
      </Box>
    </Box>
  );
}

ReceiptForm.propTypes = { orderId: PropTypes.number.isRequired, info: PropTypes.object.isRequired, onSaved: PropTypes.func.isRequired, onCancel: PropTypes.func };

export default function ShippingReceiptPanel({ order }) {
  // Chỉ cần khi cửa hàng đã duyệt (khách gửi hàng) hoặc sau đó (xem lại thông tin đã báo)
  const enabled = Boolean(order?.id) && ['APPROVED', 'RECEIVED', 'COMPLETED'].includes(order?.returnStatus);
  const { data: info, mutate } = useSWR(enabled ? ['my-shipping-receipt', order.id, order.returnStatus] : null, () =>
    getMyShippingReceipt(order.id)
  );
  const [editing, setEditing] = useState(false);
  const [preview, setPreview] = useState(false);

  if (!info) return null;
  const submitted = Boolean(info.trackingCode);
  const editable = info.status === 'APPROVED';
  if (!submitted && !editable) return null;
  const showForm = editable && (!submitted || editing);

  return (
    <Box component="section" sx={{ ...panelSx, p: { xs: 2.5, sm: 3.5 } }}>
      <Box component="h2" sx={{ ...panelTitleSx, mb: 0.5 }}>
        Gửi hàng trả về
      </Box>
      {showForm && (
        <Box sx={{ fontSize: 14, color: C.muted }}>
          Gửi xong, nhập mã vận đơn và tiền cước kèm ảnh biên lai để cửa hàng theo dõi
          {info.returnShippingPayer === 'SHOP' ? ' và bồi hoàn cước cho bạn.' : '.'}
        </Box>
      )}

      {submitted && !showForm && (
        <Box sx={{ mt: 1.5 }}>
          <Row label="Mã vận đơn">{info.trackingCode}</Row>
          <Row label="Tiền cước đã trả">{formatVnd(Number(info.shippingFee || 0))}</Row>
          {info.receiptUrl && (
            <Row label="Biên lai">
              <Box
                component="button"
                type="button"
                onClick={() => setPreview(true)}
                sx={{ p: 0, border: 0, bgcolor: 'transparent', color: C.teal, fontWeight: 700, cursor: 'zoom-in', fontSize: 14 }}
              >
                Xem ảnh
              </Box>
            </Row>
          )}
          {editable && (
            <Box component="button" type="button" onClick={() => setEditing(true)} sx={{ ...storeBtnSx('outline'), mt: 1.5 }}>
              <EditOutlined /> SỬA THÔNG TIN GỬI HÀNG
            </Box>
          )}
        </Box>
      )}

      {showForm && (
        <ReceiptForm
          orderId={order.id}
          info={info}
          onCancel={submitted ? () => setEditing(false) : undefined}
          onSaved={(updated) => {
            mutate(updated, { revalidate: false });
            setEditing(false);
          }}
        />
      )}

      <Dialog open={preview} onClose={() => setPreview(false)} maxWidth="md">
        <Box sx={{ position: 'relative', bgcolor: '#000', lineHeight: 0 }}>
          {info.receiptUrl && (
            <Box component="img" src={info.receiptUrl} alt="Biên lai cước" sx={{ maxWidth: '100%', maxHeight: '80vh', display: 'block' }} />
          )}
          <IconButton
            aria-label="Đóng"
            onClick={() => setPreview(false)}
            sx={{ position: 'absolute', top: 8, right: 8, bgcolor: 'rgba(0,0,0,0.6)', color: '#FFF', '&:hover': { bgcolor: 'rgba(0,0,0,0.8)' } }}
          >
            <CloseOutlined style={{ fontSize: 14 }} />
          </IconButton>
        </Box>
      </Dialog>
    </Box>
  );
}

ShippingReceiptPanel.propTypes = { order: PropTypes.object.isRequired };
