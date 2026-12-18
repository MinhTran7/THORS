import { useState, useMemo, useRef, useEffect } from 'react';
import {
  Dialog,
  DialogTitle,
  DialogContent,
  DialogActions,
  Button,
  TextField,
  Typography,
  Box,
  Alert,
  CircularProgress,
  Table,
  TableBody,
  TableCell,
  TableContainer,
  TableHead,
  TableRow,
  Checkbox,
  FormControlLabel,
  Divider,
  Paper,
  MenuItem,
  Select,
  FormControl,
  Grid,
  IconButton
} from '@mui/material';
import {
  CheckCircleOutlined,
  RollbackOutlined,
  CloudUploadOutlined,
  CloseOutlined,
  VideoCameraOutlined
} from '@ant-design/icons';
import { createPublicReturnRequest, createReturnRequest, uploadReturnEvidence } from '../../services/returnService';
import { VIETNAMESE_BANKS } from '../../utils/vietqr';
import useCloseOnScroll from '../../hooks/useCloseOnScroll';
// Stack bọc lại: MUI 9 bỏ qua alignItems/justifyContent truyền thẳng vào Stack
import { Stack } from '../account/components/Flex';

// Tên chủ tài khoản như ngân hàng hiển thị: viết hoa, bỏ dấu (vd "Nguyễn Văn A" -> "NGUYEN VAN A")
const toBankName = (value) =>
  String(value || '')
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .replace(/đ/g, 'd')
    .replace(/Đ/g, 'D')
    .toUpperCase();

const COLORS = {
  text: '#202D42',
  muted: '#75869F',
  border: '#E5EBF2',
  cyan: '#8DE9F2',
  green: '#25856A',
  red: '#D04D4D',
  primary: '#1677FF',
  warning: '#FAAD14'
};

const RETURN_REASONS = [
  {
    id: 'DEFECT',
    label: 'Sản phẩm lỗi kỹ thuật, rách, bung chỉ',
    payer: 'SHOP',
    requireEvidence: true,
    badgeText: 'Shop bồi hoàn cước gửi sau kiểm nhận'
  },
  {
    id: 'WRONG_ITEM',
    label: 'Giao sai mẫu, sai màu hoặc sai kích cỡ so với đơn',
    payer: 'SHOP',
    requireEvidence: true,
    badgeText: 'Shop bồi hoàn cước gửi sau kiểm nhận'
  },
  {
    id: 'NOT_MATCH_DESC',
    label: 'Hàng không đúng mô tả / hình ảnh',
    payer: 'SHOP',
    requireEvidence: true,
    badgeText: 'Shop bồi hoàn cước gửi sau kiểm nhận'
  },
  {
    id: 'WRONG_SIZE_CUSTOMER',
    label: 'Tôi chọn nhầm kích cỡ, mặc không vừa',
    payer: 'CUSTOMER',
    requireEvidence: false,
    badgeText: 'Khách tự trả cước cho đơn vị vận chuyển'
  },
  {
    id: 'CHANGE_MIND',
    label: 'Tôi đổi ý không còn nhu cầu sử dụng',
    payer: 'CUSTOMER',
    requireEvidence: false,
    badgeText: 'Khách tự trả cước cho đơn vị vận chuyển'
  },
  {
    id: 'OTHER',
    label: 'Lý do khác',
    payer: 'CUSTOMER',
    requireEvidence: false,
    badgeText: 'Khách tự trả cước cho đơn vị vận chuyển'
  }
];

// Danh sách chọn xổ xuống ngay dưới ô (mặc định MUI mở đè lên ô, canh theo dòng đang chọn); không khoá cuộn trang,
// cuộn trang thì danh sách tự đóng (useCloseOnScroll)
const dropdownMenuProps = {
  anchorOrigin: { vertical: 'bottom', horizontal: 'left' },
  transformOrigin: { vertical: 'top', horizontal: 'left' },
  disableScrollLock: true,
  slotProps: { paper: { sx: { mt: 0.5, maxHeight: 320 } } }
};

// Nhãn đặt phía trên ô nhập (không dùng nhãn nổi trong viền ô)
const refundLabelSx = { display: 'block', fontSize: 13, fontWeight: 600, color: COLORS.text, mb: 0.75 };

function formatPrice(val) {
  if (val == null) return '0 ₫';
  return `${Number(val).toLocaleString('vi-VN')} ₫`;
}

/**
 * Form yêu cầu trả hàng & hoàn tiền của khách.
 * asPage = true: hiện thẳng trong một trang (OrderReturnPage, /orders/:id/return) thay vì hộp thoại;
 * khi đó onClose = nút "Hủy bỏ" (quay lại trang trước), open bị bỏ qua.
 */
export default function CustomerReturnDialog({
  open,
  onClose,
  orderData,
  isPublic = false,
  verifiedPhone = '',
  onSuccess,
  asPage = false
}) {
  const [selectedReasonKey, setSelectedReasonKey] = useState('DEFECT');
  // Danh sách Lý do / Ngân hàng tự đóng khi cuộn trang
  const reasonMenu = useCloseOnScroll();
  const bankMenu = useCloseOnScroll();
  const [customReasonNote, setCustomReasonNote] = useState('');
  const [phoneConfirm, setPhoneConfirm] = useState(verifiedPhone || '');
  const [selectedItems, setSelectedItems] = useState({});
  // Khách tự nhập tài khoản nhận tiền hoàn (không lấy sẵn tài khoản đã thanh toán, tránh lộ thông tin)
  const [bankCode, setBankCode] = useState('MB');
  const [bankAccountNumber, setBankAccountNumber] = useState('');
  const [bankAccountName, setBankAccountName] = useState('');
  // Khách tích xác nhận đã kiểm tra thông tin nhận tiền (sửa ô nào thì phải xác nhận lại)
  const [refundConfirmed, setRefundConfirmed] = useState(false);

  // Upload evidence states
  const [evidenceFiles, setEvidenceFiles] = useState([]); // [{ url, resourceType, name }]
  const [uploading, setUploading] = useState(false);
  const [uploadError, setUploadError] = useState('');
  const [previewFile, setPreviewFile] = useState(null); // ảnh / video đang xem to

  const [submitting, setSubmitting] = useState(false);
  const [submitError, setSubmitError] = useState('');
  // Báo lỗi xong thì cuộn tới khung lỗi để khách thấy ngay mình thiếu gì
  const errorRef = useRef(null);
  useEffect(() => {
    if (submitError) errorRef.current?.scrollIntoView({ behavior: 'smooth', block: 'center' });
  }, [submitError]);

  const normalizedItems = useMemo(() => {
    if (orderData?.items && orderData.items.length > 0) return orderData.items;
    if (orderData?.lines && orderData.lines.length > 0) {
      return orderData.lines.map((line) => ({
        orderItemId: line.orderItemId,
        productName: line.productName,
        size: line.size,
        color: line.color,
        unitPrice: line.unitPrice,
        quantityPurchased: line.quantity,
        quantityReturnable: line.quantityReturnable !== undefined ? line.quantityReturnable : line.quantity
      }));
    }
    return [];
  }, [orderData]);

  // Tỉ lệ khách thực trả cho tiền hàng (đơn có voucher thì < 1), cùng cách backend tính tiền hoàn mặc định:
  // (tổng đơn - phí ship) / tiền hàng trước giảm giá; không đủ dữ liệu thì 1
  // Giữ dạng phân số paid / items, nhân trước chia sau (như backend) để không lệch 1 đồng do làm tròn tỉ lệ
  const paidRatio = useMemo(() => {
    const items = normalizedItems.reduce((sum, it) => sum + Number(it.unitPrice || 0) * Number(it.quantityPurchased || 0), 0);
    const paid = Number(orderData?.totalAmount ?? 0) - Number(orderData?.shippingFee ?? 0);
    if (!items || !(paid > 0) || paid >= items) return { paid: 1, items: 1 };
    return { paid, items };
  }, [normalizedItems, orderData]);
  const refundOf = (item, qty) => Math.floor((Number(item.unitPrice || 0) * qty * paidRatio.paid) / paidRatio.items);

  // Pre-fill selected items when orderData changes
  const activeReason = useMemo(() => {
    return RETURN_REASONS.find((r) => r.id === selectedReasonKey) || RETURN_REASONS[0];
  }, [selectedReasonKey]);
  // Lý do khác: bắt buộc mô tả; chỉ báo đỏ sau khi khách đã gõ rồi xoá hoặc bấm gửi (không đỏ ngay khi vừa chọn)
  const noteRequired = selectedReasonKey === 'OTHER';
  const [noteTouched, setNoteTouched] = useState(false);
  const noteMissing = noteRequired && noteTouched && !customReasonNote.trim();

  const handleItemCheck = (orderItemId, checked) => {
    setSelectedItems((prev) => {
      const cur = prev[orderItemId] || { quantity: 1, itemReason: '' };
      return {
        ...prev,
        [orderItemId]: { ...cur, checked }
      };
    });
  };

  const handleItemQtyChange = (orderItemId, val, maxQty) => {
    let q = parseInt(val, 10);
    if (isNaN(q) || q < 1) q = 1;
    if (q > maxQty) q = maxQty;

    setSelectedItems((prev) => ({
      ...prev,
      [orderItemId]: { ...(prev[orderItemId] || { checked: true }), quantity: q }
    }));
  };

  const calculateSubtotal = () => {
    return normalizedItems.reduce((sum, item) => {
      const state = selectedItems[item.orderItemId];
      if (state?.checked) {
        return sum + refundOf(item, state.quantity || 1);
      }
      return sum;
    }, 0);
  };

  const totalItemRefund = calculateSubtotal();

  const handleFileUpload = async (e) => {
    const files = Array.from(e.target.files || []);
    if (files.length === 0) return;

    if (evidenceFiles.length + files.length > 5) {
      setUploadError('Quý khách chỉ có thể tải lên tối đa 5 ảnh hoặc video.');
      return;
    }

    setUploading(true);
    setUploadError('');

    try {
      const uploadedResults = [];
      for (const file of files) {
        if (file.size > 25 * 1024 * 1024) {
          throw new Error(`Tệp "${file.name}" vượt quá dung lượng tối đa 25MB.`);
        }
        const res = await uploadReturnEvidence(file);
        if (res?.url) {
          uploadedResults.push({
            url: res.url,
            resourceType: res.resourceType || (file.type.startsWith('video') ? 'video' : 'image'),
            name: file.name
          });
        }
      }
      setEvidenceFiles((prev) => [...prev, ...uploadedResults]);
    } catch (err) {
      console.error('Evidence upload error:', err);
      setUploadError(err.message || 'Không thể tải lên tệp. Vui lòng thử lại.');
    } finally {
      setUploading(false);
      e.target.value = '';
    }
  };

  const handleRemoveFile = (indexToRemove) => {
    setEvidenceFiles((prev) => prev.filter((_, idx) => idx !== indexToRemove));
  };

  const resetDialog = () => {
    setSelectedReasonKey('DEFECT');
    setCustomReasonNote('');
    setNoteTouched(false);
    setPhoneConfirm(verifiedPhone || '');
    setSelectedItems({});
    setBankCode('MB');
    setRefundConfirmed(false);
    setBankAccountNumber('');
    setBankAccountName('');
    setEvidenceFiles([]);
    setUploadError('');
    setSubmitError('');
    setSubmitting(false);
  };

  const handleClose = () => {
    if (submitting) return;
    resetDialog();
    onClose();
  };

  const handleSubmit = async () => {
    if (!orderData) return;

    const itemsToReturn = Object.entries(selectedItems)
      .filter(([_, val]) => val.checked)
      .map(([id, val]) => ({
        orderItemId: Number(id),
        quantityReturned: val.quantity,
        quantityReceived: 0,
        quantityRestocked: 0,
        itemReason: val.itemReason || activeReason.label
      }));

    if (itemsToReturn.length === 0) {
      setSubmitError('Vui lòng chọn ít nhất 1 sản phẩm bạn muốn hoàn trả.');
      return;
    }

    // Anti-spam rule: Must provide evidence photo if claiming Shop Fault
    if (noteRequired && !customReasonNote.trim()) {
      setNoteTouched(true);
      setSubmitError('Bạn chọn "Lý do khác", vui lòng mô tả lý do muốn trả hàng.');
      return;
    }

    if (activeReason.requireEvidence && evidenceFiles.length === 0) {
      setSubmitError(
        'Để đảm bảo tính xác thực khi báo lỗi từ phía Cửa hàng, quý khách vui lòng tải lên ít nhất 1 ảnh/video chụp rõ lỗi sản phẩm và tem mác.'
      );
      return;
    }

    if (isPublic && !orderData.verified && !phoneConfirm.trim()) {
      setSubmitError('Vui lòng nhập số điện thoại đặt hàng để xác nhận danh tính.');
      return;
    }

    if (!bankAccountNumber.trim()) {
      setSubmitError('Vui lòng nhập số tài khoản ngân hàng để nhận lại tiền.');
      return;
    }

    if (!bankAccountName.trim()) {
      setSubmitError('Vui lòng nhập tên chủ tài khoản ngân hàng.');
      return;
    }

    if (!/^\d{6,20}$/.test(bankAccountNumber.replace(/\s+/g, ''))) {
      setSubmitError('Số tài khoản chỉ gồm chữ số, từ 6 đến 20 số.');
      return;
    }

    if (!refundConfirmed) {
      setSubmitError('Vui lòng kiểm tra lại và xác nhận thông tin nhận tiền hoàn.');
      return;
    }

    const payload = {
      orderNumber: orderData.orderNumber,
      customerName: orderData.customerName || 'Khách hàng',
      customerPhone: phoneConfirm.trim() || orderData.customerPhone || orderData.deliveryPhone,
      reason: `${activeReason.label}${customReasonNote.trim() ? ` — Chi tiết: ${customReasonNote.trim()}` : ''}`,
      requestType: 'RETURN',
      instantComplete: false,
      bankCode,
      bankAccountNumber: bankAccountNumber.replace(/\s+/g, ''),
      bankAccountName: toBankName(bankAccountName).trim(),
      returnShippingFee: 0,
      returnShippingPayer: activeReason.payer,
      evidenceUrls: evidenceFiles.map((f) => f.url).join(','),
      items: itemsToReturn
    };

    try {
      setSubmitting(true);
      setSubmitError('');

      if (isPublic) {
        await createPublicReturnRequest(payload);
      } else {
        await createReturnRequest(payload);
      }

      // Dạng trang: không gọi onClose (trang tự chuyển đi trong onSuccess)
      resetDialog();
      if (!asPage) onClose();
      if (onSuccess) {
        onSuccess(
          `Yêu cầu hoàn hàng cho đơn ${orderData.orderNumber} đã gửi thành công! Cửa hàng sẽ kiểm tra và phản hồi sớm nhất.`
        );
      }
    } catch (err) {
      console.error('Submit return request failed:', err);
      setSubmitError(err?.message || 'Không thể gửi yêu cầu hoàn hàng. Vui lòng kiểm tra lại thông tin.');
    } finally {
      setSubmitting(false);
    }
  };

  // Cùng một nội dung, khung bao ngoài là hộp thoại hoặc khối trong trang (kiểu cố định theo asPage nên không mất focus khi gõ)
  const Root = asPage ? Box : Dialog;
  const Head = asPage ? Box : DialogTitle;
  const Body = asPage ? Box : DialogContent;
  const Foot = asPage ? Box : DialogActions;
  const rootProps = asPage ? {} : { open, onClose: handleClose, maxWidth: 'md', fullWidth: true };
  const headProps = asPage ? { sx: { mb: 2.5 } } : { sx: { fontWeight: 700, color: COLORS.text, pb: 1 } };
  const bodyProps = asPage ? {} : { dividers: true, sx: { pt: 2 } };
  const footProps = asPage
    ? { sx: { display: 'flex', justifyContent: 'flex-end', flexWrap: 'wrap', gap: 1.5, mt: 3 } }
    : { sx: { px: 3, py: 2 } };

  // Đơn Facebook (backend trả facebookOrder): phí ship thỏa thuận qua Messenger
  const fbOrder = Boolean(orderData?.facebookOrder);

  return (
    <Root {...rootProps}>
      <Head {...headProps}>
        {/* Dạng trang đã có tiêu đề trang riêng */}
        {!asPage && (
          <Stack direction="row" alignItems="center" spacing={1}>
            <RollbackOutlined style={{ color: COLORS.primary }} />
            <span>Yêu cầu Trả hàng & Hoàn tiền</span>
          </Stack>
        )}
        <Typography fontSize={13} color={COLORS.muted} sx={{ mt: asPage ? 0 : 0.5 }}>
          Đơn hàng: <strong>{orderData?.orderNumber}</strong> • Khách hàng: {orderData?.customerName || 'Khách hàng'}
        </Typography>
      </Head>

      <Body {...bodyProps}>
        {/* Đơn Facebook: phí ship do nhân viên thỏa thuận qua Messenger, không áp quy định cước của đơn web */}
        {fbOrder && (
          <Paper elevation={0} sx={{ p: 2, mb: 2.5, bgcolor: '#F0F9FF', border: '1px solid #BAE6FD', borderRadius: 2 }}>
            <Typography fontSize={13} fontWeight={700} color="#0369A1" sx={{ mb: 0.5 }}>
              📦 Gửi hàng trả & phí vận chuyển
            </Typography>
            <Typography fontSize={12} color={COLORS.text} sx={{ mb: 0.5 }}>
              • Đơn của bạn đặt qua Facebook, nên <strong>cách gửi hàng trả và phí vận chuyển nhân viên sẽ trao đổi với bạn qua Messenger</strong> sau
              khi cửa hàng duyệt yêu cầu.
            </Typography>
            <Typography fontSize={12} color={COLORS.text}>
              • Cửa hàng hoàn <strong>100% tiền hàng</strong> vào tài khoản ngân hàng của bạn sau khi kiểm nhận hàng trả về.
            </Typography>
            <Divider sx={{ my: 1, borderColor: '#BAE6FD' }} />
            <Typography fontSize={11} color="#B45309" sx={{ fontStyle: 'italic' }}>
              ⚠️ Sản phẩm phải còn nguyên tem mác, chưa qua sử dụng hoặc giặt tẩy.
            </Typography>
          </Paper>
        )}

        {/* POLICY ALERT BANNER - OPTION 1 TRANSPARENT POLICY (đơn đặt trên website) */}
        {!fbOrder && (
        <Paper
          elevation={0}
          sx={{
            p: 2,
            mb: 2.5,
            bgcolor: '#F0F9FF',
            border: '1px solid #BAE6FD',
            borderRadius: 2
          }}
        >
          <Typography fontSize={13} fontWeight={700} color="#0369A1" sx={{ mb: 0.5 }}>
            📦 Quy định Vận chuyển & Hoàn tiền minh bạch:
          </Typography>
          <Typography fontSize={12} color={COLORS.text} sx={{ mb: 0.5 }}>
            • <strong>Hình thức gửi hàng:</strong> Sau khi shop duyệt yêu cầu, quý khách đóng gói sản phẩm và gửi về kho shop qua đơn vị vận chuyển tùy chọn (GHTK, Viettel Post, GHN, VNPost...): <strong>gọi nhân viên đến lấy hàng tận nơi</strong> hoặc <strong>mang ra bưu cục gần nhất</strong>. Quý khách <strong>thanh toán cước vận chuyển thực tế trực tiếp với đơn vị vận chuyển</strong>.
          </Typography>
          <Typography fontSize={12} color={COLORS.text} sx={{ mb: 0.5 }}>
            • <strong>Khách đổi ý / Chọn nhầm size:</strong> Quý khách <strong>tự chi trả toàn bộ phí dịch vụ vận chuyển</strong> khi gửi hàng về (cửa hàng không bồi hoàn khoản phí này). Cửa hàng hoàn trả <strong>100% tiền hàng</strong> vào tài khoản ngân hàng ngay khi kiểm nhận kiện hàng gửi về.
          </Typography>
          <Typography fontSize={12} color={COLORS.text}>
            • <strong>Hàng lỗi do Shop (rách, sai mẫu):</strong> Shop hoàn <strong>100% tiền hàng + bồi hoàn tiền cước gửi hàng</strong> cho quý khách (quý khách giữ lại biên lai / phiếu thu cước vận chuyển).
          </Typography>
          <Divider sx={{ my: 1, borderColor: '#BAE6FD' }} />
          <Typography fontSize={11} color="#B45309" sx={{ fontStyle: 'italic' }}>
            ⚠️ Lưu ý kiểm định: Shop quay video đồng kiểm khi mở gói hàng hoàn. Sản phẩm phải còn nguyên tem mác, chưa qua sử dụng hoặc giặt tẩy. Nếu khách báo lỗi shop nhưng kiểm tra hàng không có lỗi, shop sẽ không bồi hoàn tiền cước gửi hàng.
          </Typography>
        </Paper>
        )}

        {/* STEP 1: SELECT ITEMS */}
        <Typography fontSize={13} fontWeight={700} color={COLORS.text} sx={{ mb: 1 }}>
          1. Chọn sản phẩm bạn muốn hoàn trả:
        </Typography>

        <TableContainer component={Paper} variant="outlined" sx={{ mb: 2.5, borderRadius: 2 }}>
          <Table size="small">
            <TableHead sx={{ bgcolor: '#F8FAFC' }}>
              <TableRow>
                <TableCell padding="checkbox" />
                <TableCell align="center" sx={{ fontSize: 12, fontWeight: 700, color: COLORS.muted, width: 48 }}>
                  STT
                </TableCell>
                <TableCell sx={{ fontSize: 12, fontWeight: 700, color: COLORS.muted }}>SẢN PHẨM</TableCell>
                <TableCell align="right" sx={{ fontSize: 12, fontWeight: 700, color: COLORS.muted }}>ĐƠN GIÁ</TableCell>
                <TableCell align="center" sx={{ fontSize: 12, fontWeight: 700, color: COLORS.muted }}>ĐÃ MUA</TableCell>
                <TableCell align="center" sx={{ fontSize: 12, fontWeight: 700, color: COLORS.muted }}>CÒN ĐƯỢC TRẢ</TableCell>
                <TableCell align="center" sx={{ fontSize: 12, fontWeight: 700, color: COLORS.muted }}>SL TRẢ</TableCell>
                <TableCell align="right" sx={{ fontSize: 12, fontWeight: 700, color: COLORS.muted }}>TẠM TÍNH</TableCell>
              </TableRow>
            </TableHead>
            <TableBody>
              {normalizedItems.map((item, index) => {
                const itemState = selectedItems[item.orderItemId] || { checked: false, quantity: 1 };
                const canReturn = (item.quantityReturnable || 0) > 0;
                const subTotal = refundOf(item, itemState.quantity || 1);

                return (
                  <TableRow key={item.orderItemId} hover sx={{ opacity: canReturn ? 1 : 0.5 }}>
                    <TableCell padding="checkbox">
                      <Checkbox
                        checked={itemState.checked}
                        disabled={!canReturn || submitting}
                        onChange={(e) => handleItemCheck(item.orderItemId, e.target.checked)}
                      />
                    </TableCell>
                    <TableCell align="center">
                      <Typography fontSize={12} color={COLORS.muted}>
                        {index + 1}
                      </Typography>
                    </TableCell>
                    <TableCell>
                      <Typography fontSize={13} fontWeight={600} color={COLORS.text}>
                        {item.productName}
                      </Typography>
                      <Typography fontSize={11} color={COLORS.muted}>
                        Phân loại: Size {item.size} • Màu {item.color}
                      </Typography>
                    </TableCell>
                    <TableCell align="right">
                      <Typography fontSize={12} color={COLORS.text}>
                        {formatPrice(item.unitPrice)}
                      </Typography>
                    </TableCell>
                    <TableCell align="center">
                      <Typography fontSize={12} color={COLORS.text}>
                        {item.quantityPurchased}
                      </Typography>
                    </TableCell>
                    <TableCell align="center">
                      <Typography fontSize={12} fontWeight={700} color={canReturn ? COLORS.green : COLORS.red}>
                        {item.quantityReturnable}
                      </Typography>
                    </TableCell>
                    <TableCell align="center" sx={{ width: 80 }}>
                      <TextField
                        size="small"
                        type="number"
                        disabled={!itemState.checked || submitting}
                        value={itemState.quantity}
                        slotProps={{
                          htmlInput: {
                            min: 1,
                            max: item.quantityReturnable,
                            style: { textAlign: 'center', fontSize: 12, padding: '4px 6px' }
                          }
                        }}
                        onChange={(e) =>
                          handleItemQtyChange(item.orderItemId, e.target.value, item.quantityReturnable)
                        }
                      />
                    </TableCell>
                    <TableCell align="right">
                      <Typography fontSize={13} fontWeight={600} color={itemState.checked ? COLORS.primary : COLORS.muted}>
                        {itemState.checked ? formatPrice(subTotal) : '—'}
                      </Typography>
                    </TableCell>
                  </TableRow>
                );
              })}
            </TableBody>
          </Table>
        </TableContainer>

        {/* STEP 2: REASON SELECTION */}
        <Typography fontSize={13} fontWeight={700} color={COLORS.text} sx={{ mb: 1 }}>
          2. Lý do hoàn trả:
        </Typography>

        <Grid container spacing={2} sx={{ mb: 2.5 }}>
          <Grid size={{ xs: 12, sm: fbOrder ? 12 : 8 }}>
            <Typography component="label" htmlFor="return-reason" sx={refundLabelSx}>
              Lý do <span style={{ color: COLORS.red }}>*</span>
            </Typography>
            <FormControl fullWidth size="small">
              <Select
                id="return-reason"
                {...reasonMenu}
                MenuProps={dropdownMenuProps}
                inputProps={{ 'aria-label': 'Lý do hoàn trả' }}
                value={selectedReasonKey}
                disabled={submitting}
                onChange={(e) => setSelectedReasonKey(e.target.value)}
              >
                {RETURN_REASONS.map((r) => (
                  <MenuItem key={r.id} value={r.id}>
                    {r.label}
                  </MenuItem>
                ))}
              </Select>
            </FormControl>
          </Grid>
          {!fbOrder && (
          <Grid size={{ xs: 12, sm: 4 }}>
            {/* Nhãn phía trên để hộp cước thẳng hàng với ô chọn lý do */}
            <Typography sx={refundLabelSx}>Cước gửi hàng về shop</Typography>
            <Paper
              elevation={0}
              sx={{
                p: 1,
                minHeight: 40,
                boxSizing: 'border-box',
                bgcolor: activeReason.payer === 'SHOP' ? '#E6F7FF' : '#F6FFED',
                border: `1px solid ${activeReason.payer === 'SHOP' ? '#91D5FF' : '#B7EB8F'}`,
                borderRadius: 1,
                display: 'flex',
                alignItems: 'center',
                justifyContent: 'center',
                textAlign: 'center'
              }}
            >
              <Typography fontSize={11} fontWeight={600} color={activeReason.payer === 'SHOP' ? '#0050B3' : '#389E0D'}>
                {activeReason.badgeText}
              </Typography>
            </Paper>
          </Grid>
          )}
          <Grid size={12}>
            <Typography component="label" htmlFor="return-note" sx={refundLabelSx}>
              Mô tả thêm{' '}
              {/* Lý do khác: bắt buộc mô tả để cửa hàng hiểu khách muốn trả vì sao */}
              {noteRequired ? (
                <span style={{ color: COLORS.red }}>*</span>
              ) : (
                <Box component="span" sx={{ fontWeight: 400, color: COLORS.muted }}>
                  (không bắt buộc)
                </Box>
              )}
            </Typography>
            <TextField
              id="return-note"
              size="small"
              fullWidth
              multiline
              rows={2}
              placeholder={noteRequired ? 'Vui lòng cho cửa hàng biết lý do bạn muốn trả hàng...' : 'Mô tả cụ thể tình trạng hàng hoặc yêu cầu thêm...'}
              value={customReasonNote}
              disabled={submitting}
              onChange={(e) => setCustomReasonNote(e.target.value.slice(0, 500))}
              onBlur={() => setNoteTouched(true)}
              error={noteMissing}
              helperText={noteMissing ? 'Chọn "Lý do khác" thì cần mô tả lý do.' : undefined}
              slotProps={{ formHelperText: { sx: { mx: 0 } } }}
            />
          </Grid>
        </Grid>

        {/* STEP 3: REFUND BANK INFORMATION & DIRECT FILE UPLOAD */}
        <Typography fontSize={13} fontWeight={700} color={COLORS.text} sx={{ mb: 1 }}>
          3. Tài khoản ngân hàng nhận tiền hoàn & Tải lên Bằng chứng:
        </Typography>

        <Paper elevation={0} sx={{ p: 2, mb: 2.5, bgcolor: '#FAFAFA', border: `1px solid ${COLORS.border}`, borderRadius: 2 }}>
          <Grid container spacing={2}>
            <Grid size={{ xs: 12, sm: 4 }}>
              <Typography component="label" htmlFor="refund-bank" sx={refundLabelSx}>
                Ngân hàng <span style={{ color: COLORS.red }}>*</span>
              </Typography>
              <FormControl fullWidth size="small">
                <Select
                  id="refund-bank"
                  {...bankMenu}
                  MenuProps={dropdownMenuProps}
                  inputProps={{ 'aria-label': 'Ngân hàng' }}
                  value={bankCode}
                  // Ô đã chọn chỉ hiện tên ngắn (TPBank) cho gọn; danh sách vẫn hiện tên đầy đủ
                  renderValue={(code) => VIETNAMESE_BANKS.find((b) => b.code === code)?.shortName || code}
                  disabled={submitting}
                  onChange={(e) => {
                    setBankCode(e.target.value);
                    setRefundConfirmed(false);
                  }}
                >
                  {VIETNAMESE_BANKS.map((b) => (
                    <MenuItem key={b.code} value={b.code}>
                      {b.shortName} - {b.name}
                    </MenuItem>
                  ))}
                </Select>
              </FormControl>
            </Grid>
            <Grid size={{ xs: 12, sm: 4 }}>
              <Typography component="label" htmlFor="refund-account-number" sx={refundLabelSx}>
                Số tài khoản <span style={{ color: COLORS.red }}>*</span>
              </Typography>
              <TextField
                id="refund-account-number"
                size="small"
                fullWidth
                placeholder="Ví dụ: 0386868686"
                value={bankAccountNumber}
                disabled={submitting}
                onChange={(e) => {
                  setBankAccountNumber(e.target.value.replace(/[^\d\s]/g, ''));
                  setRefundConfirmed(false);
                }}
                slotProps={{ htmlInput: { inputMode: 'numeric', maxLength: 24 } }}
                helperText="Chỉ gồm chữ số"
              />
            </Grid>
            <Grid size={{ xs: 12, sm: 4 }}>
              <Typography component="label" htmlFor="refund-account-name" sx={refundLabelSx}>
                Tên chủ tài khoản <span style={{ color: COLORS.red }}>*</span>
              </Typography>
              <TextField
                id="refund-account-name"
                size="small"
                fullWidth
                placeholder="NGUYEN VAN A"
                value={bankAccountName}
                disabled={submitting}
                onChange={(e) => {
                  setBankAccountName(toBankName(e.target.value));
                  setRefundConfirmed(false);
                }}
                helperText="Viết hoa, không dấu, đúng như trên app ngân hàng"
              />
            </Grid>

            {/* XÁC NHẬN LẠI THÔNG TIN NHẬN TIỀN: tránh nhập sai khiến cửa hàng chuyển nhầm / không chuyển được */}
            {bankAccountNumber.trim() && bankAccountName.trim() && (
              <Grid size={12}>
                <Box sx={{ p: 1.5, borderRadius: 1.5, bgcolor: '#FFFBEB', border: '1px solid #FDE68A' }}>
                  <Typography fontSize={13} color="#92400E" sx={{ mb: 0.5 }}>
                    Tiền hoàn sẽ chuyển vào:{' '}
                    <strong>
                      {VIETNAMESE_BANKS.find((b) => b.code === bankCode)?.shortName || bankCode} · {bankAccountNumber.replace(/\s+/g, '')} ·{' '}
                      {bankAccountName}
                    </strong>
                  </Typography>
                  <FormControlLabel
                    control={
                      <Checkbox
                        size="small"
                        checked={refundConfirmed}
                        disabled={submitting}
                        onChange={(e) => setRefundConfirmed(e.target.checked)}
                      />
                    }
                    label={<Typography fontSize={13}>Tôi đã kiểm tra, thông tin nhận tiền ở trên là chính xác.</Typography>}
                  />
                </Box>
              </Grid>
            )}

            {/* VERIFY PHONE FOR PUBLIC / GUEST USERS IF NOT ALREADY VERIFIED */}
            {isPublic && !orderData?.verified && (
              <Grid size={12}>
                <TextField
                  size="small"
                  fullWidth
                  label="Số điện thoại nhận hàng (Bảo mật xác minh)"
                  placeholder="Nhập đầy đủ hoặc 4 số cuối SĐT"
                  value={phoneConfirm}
                  disabled={submitting}
                  onChange={(e) => setPhoneConfirm(e.target.value)}
                  helperText="Dùng để xác thực bạn đúng là người nhận đơn hàng này."
                />
              </Grid>
            )}

            {/* DIRECT FILE UPLOAD ZONE (PHOTOS / VIDEOS) */}
            <Grid size={12}>
              <Box sx={{ mt: 1 }}>
                <Typography fontSize={13} fontWeight={600} color={COLORS.text} sx={{ mb: 0.5 }}>
                  {activeReason.requireEvidence
                    ? 'Ảnh / Video minh chứng lỗi sản phẩm & tem mác (* Bắt buộc đối với lỗi do Shop):'
                    : 'Ảnh / Video sản phẩm (Tùy chọn):'}
                </Typography>
                <Typography fontSize={11} color={COLORS.muted} sx={{ mb: 1.5 }}>
                  Quý khách có thể chụp ảnh trực tiếp từ điện thoại hoặc tải ảnh/video từ máy tính (Tối đa 5 tệp, dung lượng &lt; 25MB mỗi tệp).
                </Typography>

                <input
                  type="file"
                  id="return-evidence-file-input"
                  accept="image/*,video/*"
                  multiple
                  hidden
                  onChange={handleFileUpload}
                  disabled={uploading || submitting || evidenceFiles.length >= 5}
                />
                <label htmlFor="return-evidence-file-input" style={{ width: '100%', display: 'block' }}>
                  <Paper
                    variant="outlined"
                    sx={{
                      p: 2.5,
                      textAlign: 'center',
                      cursor: uploading || evidenceFiles.length >= 5 ? 'not-allowed' : 'pointer',
                      border: `1.5px dashed ${
                        activeReason.requireEvidence && evidenceFiles.length === 0 ? COLORS.warning : COLORS.border
                      }`,
                      bgcolor: '#F8FAFC',
                      borderRadius: 2,
                      transition: 'all 0.2s',
                      '&:hover': {
                        bgcolor: '#F0F9FF',
                        borderColor: COLORS.primary
                      }
                    }}
                  >
                    {uploading ? (
                      <Stack direction="row" spacing={1} sx={{ justifyContent: 'center', alignItems: 'center' }}>
                        <CircularProgress size={20} />
                        <Typography fontSize={13} color={COLORS.primary} fontWeight={600}>
                          Đang tải ảnh/video lên hệ thống... Vui lòng chờ...
                        </Typography>
                      </Stack>
                    ) : (
                      <Stack spacing={0.5} sx={{ alignItems: 'center' }}>
                        <CloudUploadOutlined style={{ fontSize: 32, color: COLORS.primary }} />
                        <Typography fontSize={13} fontWeight={600} color={COLORS.text}>
                          Bấm vào đây để chọn ảnh/video từ máy ({evidenceFiles.length}/5)
                        </Typography>
                        <Typography fontSize={11} color={COLORS.muted}>
                          Hỗ trợ ảnh chụp JPG, PNG, WebP hoặc video ngắn MP4, MOV quay trực tiếp
                        </Typography>
                      </Stack>
                    )}
                  </Paper>
                </label>

                {uploadError && (
                  <Typography fontSize={12} color={COLORS.red} sx={{ mt: 1 }}>
                    {uploadError}
                  </Typography>
                )}

                {/* THUMBNAILS PREVIEW */}
                {evidenceFiles.length > 0 && (
                  <Stack direction="row" spacing={1.5} useFlexGap sx={{ flexWrap: 'wrap', mt: 1.5 }}>
                    {evidenceFiles.map((file, idx) => (
                      <Box
                        key={idx}
                        // Bấm vào ảnh / video để xem to
                        role="button"
                        tabIndex={0}
                        title="Bấm để xem to"
                        onClick={() => setPreviewFile(file)}
                        onKeyDown={(e) => {
                          if (e.key === 'Enter' || e.key === ' ') {
                            e.preventDefault();
                            setPreviewFile(file);
                          }
                        }}
                        sx={{
                          position: 'relative',
                          width: 85,
                          height: 85,
                          borderRadius: 2,
                          overflow: 'hidden',
                          border: `1px solid ${COLORS.border}`,
                          bgcolor: '#000',
                          cursor: 'zoom-in',
                          '&:hover, &:focus-visible': { outline: `2px solid ${COLORS.primary}`, outlineOffset: 1 }
                        }}
                      >
                        {file.resourceType === 'video' ? (
                          <Box
                            sx={{
                              width: '100%',
                              height: '100%',
                              display: 'flex',
                              alignItems: 'center',
                              justifyContent: 'center',
                              bgcolor: '#1E293B'
                            }}
                          >
                            <VideoCameraOutlined style={{ fontSize: 26, color: '#FFF' }} />
                          </Box>
                        ) : (
                          <img
                            src={file.url}
                            alt="Minh chứng"
                            style={{ width: '100%', height: '100%', objectFit: 'cover' }}
                          />
                        )}
                        <IconButton
                          size="small"
                          aria-label="Xóa tệp"
                          onClick={(e) => {
                            e.stopPropagation(); // không mở xem to khi bấm nút xóa
                            handleRemoveFile(idx);
                          }}
                          sx={{
                            position: 'absolute',
                            top: 2,
                            right: 2,
                            bgcolor: 'rgba(0,0,0,0.65)',
                            color: '#FFF',
                            p: '3px',
                            '&:hover': { bgcolor: 'rgba(208, 77, 77, 0.95)' }
                          }}
                        >
                          <CloseOutlined style={{ fontSize: 11 }} />
                        </IconButton>
                      </Box>
                    ))}
                  </Stack>
                )}

                {/* XEM TO ẢNH / VIDEO MINH CHỨNG */}
                <Dialog open={Boolean(previewFile)} onClose={() => setPreviewFile(null)} maxWidth="md">
                  <Box sx={{ position: 'relative', bgcolor: '#000', lineHeight: 0 }}>
                    {previewFile?.resourceType === 'video' ? (
                      <video src={previewFile.url} controls autoPlay style={{ maxWidth: '100%', maxHeight: '80vh', display: 'block' }} />
                    ) : (
                      previewFile && (
                        <img src={previewFile.url} alt={previewFile.name || 'Minh chứng'} style={{ maxWidth: '100%', maxHeight: '80vh', display: 'block' }} />
                      )
                    )}
                    <IconButton
                      aria-label="Đóng"
                      onClick={() => setPreviewFile(null)}
                      sx={{ position: 'absolute', top: 8, right: 8, bgcolor: 'rgba(0,0,0,0.6)', color: '#FFF', '&:hover': { bgcolor: 'rgba(0,0,0,0.8)' } }}
                    >
                      <CloseOutlined style={{ fontSize: 14 }} />
                    </IconButton>
                  </Box>
                </Dialog>
              </Box>
            </Grid>
          </Grid>
        </Paper>

        {/* STEP 4: REFUND CALCULATION PREVIEW */}
        <Paper
          elevation={0}
          sx={{
            p: 2,
            bgcolor: '#F0F5FF',
            border: '1px solid #ADC6FF',
            borderRadius: 2
          }}
        >
          <Stack spacing={1}>
            <Stack direction="row" sx={{ justifyContent: 'space-between' }}>
              <Typography fontSize={13} color={COLORS.muted}>
                Tổng giá trị hàng hoàn lại:
              </Typography>
              <Typography fontSize={13} fontWeight={600} color={COLORS.text}>
                {formatPrice(totalItemRefund)}
              </Typography>
            </Stack>

            <Stack direction="row" sx={{ justifyContent: 'space-between' }}>
              <Typography fontSize={13} color={COLORS.muted}>
                Cước phí gửi hàng về kho shop:
              </Typography>
              <Typography fontSize={13} fontWeight={600} color={COLORS.text}>
                {fbOrder ? 'Trao đổi với nhân viên qua Messenger' : 'Khách tự thanh toán cho bên vận chuyển theo cước thực tế'}
              </Typography>
            </Stack>

            <Divider />

            <Stack direction="row" sx={{ justifyContent: 'space-between', alignItems: 'center' }}>
              <Typography fontSize={14} fontWeight={700} color={COLORS.text}>
                Tiền hàng Shop chuyển khoản hoàn lại:
              </Typography>
              <Typography fontSize={18} fontWeight={700} color={COLORS.primary}>
                {formatPrice(totalItemRefund)}
              </Typography>
            </Stack>
            {!fbOrder && (
              <Typography fontSize={11} color={COLORS.muted} sx={{ fontStyle: 'italic' }}>
                * Nếu xác nhận lỗi do Shop, cửa hàng sẽ chuyển khoản hoàn 100% tiền hàng + bồi hoàn tiền cước gửi hàng cho quý khách.
              </Typography>
            )}
          </Stack>
        </Paper>

        {submitError && (
          <Alert ref={errorRef} severity="error" sx={{ mt: 2 }}>
            {submitError}
          </Alert>
        )}
      </Body>

      <Foot {...footProps}>
        <Button onClick={handleClose} disabled={submitting} color="inherit">
          Hủy bỏ
        </Button>
        <Button
          variant="contained"
          onClick={handleSubmit}
          // Chỉ khoá khi đang gửi; thiếu thông tin thì handleSubmit báo lỗi cụ thể (trước đây khoá im lặng, khách không biết thiếu gì)
          disabled={submitting}
          startIcon={submitting ? <CircularProgress size={16} color="inherit" /> : <CheckCircleOutlined />}
          sx={{
            bgcolor: COLORS.primary,
            fontWeight: 600,
            textTransform: 'none',
            px: 3
          }}
        >
          {submitting ? 'Đang gửi...' : 'Gửi yêu cầu hoàn hàng'}
        </Button>
      </Foot>
    </Root>
  );
}
