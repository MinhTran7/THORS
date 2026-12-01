import { useState } from 'react';
import PropTypes from 'prop-types';
import {
  Dialog,
  DialogTitle,
  DialogContent,
  DialogActions,
  Button,
  IconButton,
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
  Checkbox
} from '@mui/material';
import { CloseOutlined, SearchOutlined } from '@ant-design/icons';
import { Stack } from '../account/components/Flex';
import { BrandButton } from '../account/components/Brand';
import { getReturnableOrder, createReturnRequest } from '../../services/returnService';

const COLORS = {
  text: '#202D42',
  muted: '#75869F',
  border: '#E5EBF2',
  cyan: '#8DE9F2',
  cyanLight: '#EAFBFD',
  green: '#25856A',
  red: '#D04D4D'
};

// Tiêu đề từng bước
const stepSx = { fontSize: 14, fontWeight: 700, color: COLORS.text, mb: 1 };

// Ô nhập bo góc như các ô khác trong trang Đổi trả
const inputSx = { '& .MuiOutlinedInput-root': { borderRadius: '10px', bgcolor: '#FFF' } };

// Nút chính cùng màu nút "Duyệt yêu cầu" / "Xác nhận hoàn tất & nhập kho" ở hộp xử lý đổi trả
const primaryActionSx = {
  bgcolor: '#0E7A88',
  color: '#FFF',
  textTransform: 'none',
  fontWeight: 700,
  boxShadow: 'none',
  '&:hover': { bgcolor: '#095B66', boxShadow: 'none' }
};

function formatPrice(val) {
  if (val == null) return '0 ₫';
  return `${Number(val).toLocaleString('vi-VN')} ₫`;
}

export default function CreateReturnDialog({ open, onClose, onSuccess }) {
  const [orderNumber, setOrderNumber] = useState('');
  const [searching, setSearching] = useState(false);
  const [searchError, setSearchError] = useState('');
  const [orderData, setOrderData] = useState(null);

  // Return form state
  const [reason, setReason] = useState('');
  const [selectedItems, setSelectedItems] = useState({}); // { [orderItemId]: { checked, quantity, itemReason, restock } }
  const [submitting, setSubmitting] = useState(false);
  const [submitError, setSubmitError] = useState('');

  const resetDialog = () => {
    setOrderNumber('');
    setSearching(false);
    setSearchError('');
    setOrderData(null);
    setReason('');
    setSelectedItems({});
    setSubmitting(false);
    setSubmitError('');
  };

  const handleClose = () => {
    if (submitting) return;
    resetDialog();
    onClose();
  };

  const handleSearchOrder = async () => {
    if (!orderNumber.trim()) {
      setSearchError('Vui lòng nhập mã hóa đơn (INV-...) hoặc mã đơn hàng (ORD-...).');
      return;
    }

    try {
      setSearching(true);
      setSearchError('');
      setOrderData(null);
      setSelectedItems({});

      const data = await getReturnableOrder(orderNumber.trim());
      setOrderData(data);

      // Pre-populate items
      const initial = {};
      data.items?.forEach((item) => {
        initial[item.orderItemId] = {
          checked: false,
          quantity: item.quantityReturnable,
          itemReason: '',
          restock: true
        };
      });
      setSelectedItems(initial);
    } catch (err) {
      console.error('Failed to lookup order:', err);
      setSearchError(err?.message || 'Không tìm thấy đơn hàng hoặc đơn hàng chưa hoàn tất.');
    } finally {
      setSearching(false);
    }
  };

  const handleItemCheck = (orderItemId, checked) => {
    setSelectedItems((prev) => ({
      ...prev,
      [orderItemId]: {
        ...prev[orderItemId],
        checked
      }
    }));
  };

  const handleItemQtyChange = (orderItemId, qty, maxQty) => {
    const val = Math.max(1, Math.min(maxQty, Number(qty) || 1));
    setSelectedItems((prev) => ({
      ...prev,
      [orderItemId]: {
        ...prev[orderItemId],
        quantity: val
      }
    }));
  };

  const handleItemRestockToggle = (orderItemId, restock) => {
    setSelectedItems((prev) => ({
      ...prev,
      [orderItemId]: {
        ...prev[orderItemId],
        restock
      }
    }));
  };

  const handleItemReasonChange = (orderItemId, itemReason) => {
    setSelectedItems((prev) => ({
      ...prev,
      [orderItemId]: {
        ...prev[orderItemId],
        itemReason
      }
    }));
  };

  const handleSubmit = async () => {
    if (!reason.trim()) {
      setSubmitError('Vui lòng nhập lý do hoàn hàng tổng quát.');
      return;
    }

    const itemsToReturn = Object.entries(selectedItems)
      .filter(([_, val]) => val.checked)
      .map(([id, val]) => ({
        orderItemId: Number(id),
        quantityReturned: val.quantity,
        quantityReceived: val.quantity,
        quantityRestocked: val.restock === false ? 0 : val.quantity,
        itemReason: val.itemReason || reason.trim()
      }));

    if (itemsToReturn.length === 0) {
      setSubmitError('Vui lòng chọn ít nhất một sản phẩm cần hoàn trả.');
      return;
    }

    try {
      setSubmitting(true);
      setSubmitError('');

      await createReturnRequest({
        orderNumber: orderData.orderNumber,
        customerName: orderData.customerName,
        customerPhone: orderData.customerPhone,
        reason: reason.trim(),
        requestType: 'RETURN',
        instantComplete: true,
        items: itemsToReturn
      });

      handleClose();
      if (onSuccess) {
        onSuccess(`Cửa hàng đã hoàn tất trả hàng & tự động cộng lại tồn kho cho đơn ${orderData.orderNumber}!`);
      }
    } catch (err) {
      console.error('Submit return request failed:', err);
      setSubmitError(err?.message || 'Không thể tạo yêu cầu hoàn hàng. Vui lòng kiểm tra lại.');
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <Dialog open={open} onClose={handleClose} maxWidth="md" fullWidth>
      {/* Cùng kiểu hộp "Xác nhận & Xử lý hoàn hàng": tiêu đề + dòng phụ, nút ✕ ở góc */}
      <DialogTitle sx={{ pb: 1, pr: 7, position: 'relative' }}>
        <Typography fontSize={18} fontWeight={700} color={COLORS.text}>
          Trả hàng tại quầy
        </Typography>
        <Typography fontSize={12.5} color={COLORS.muted}>
          Kiểm hàng khách mang tới, hoàn tiền trực tiếp; hàng còn bán được tự cộng lại tồn kho.
        </Typography>
        <IconButton
          aria-label="Đóng"
          onClick={handleClose}
          disabled={submitting}
          sx={{ position: 'absolute', top: 12, right: 12, color: COLORS.muted }}
        >
          <CloseOutlined style={{ fontSize: 16 }} />
        </IconButton>
      </DialogTitle>

      <DialogContent dividers>
        {/* BƯỚC 1: TRA ĐƠN */}
        <Typography sx={stepSx}>1. Tra cứu đơn hàng</Typography>
        <Stack direction="row" spacing={1}>
          <TextField
            size="small"
            fullWidth
            placeholder="Mã hóa đơn (INV-...) hoặc mã đơn hàng (ORD-...)"
            value={orderNumber}
            disabled={searching || submitting}
            onChange={(e) => setOrderNumber(e.target.value)}
            onKeyDown={(e) => {
              if (e.key === 'Enter') {
                e.preventDefault();
                handleSearchOrder();
              }
            }}
            sx={inputSx}
          />
          <BrandButton
            disableElevation
            startIcon={searching ? <CircularProgress size={16} color="inherit" /> : <SearchOutlined />}
            disabled={searching || submitting}
            onClick={handleSearchOrder}
            sx={{ minWidth: 120, flexShrink: 0 }}
          >
            {searching ? 'Đang tìm...' : 'Tra cứu'}
          </BrandButton>
        </Stack>

        {searchError && (
          <Alert severity="error" sx={{ mt: 1.5 }}>
            {searchError}
          </Alert>
        )}

        {/* BƯỚC 2: CHỌN SẢN PHẨM */}
        {orderData && (
          <Box sx={{ mt: 2.5 }}>
            {/* Thông tin đơn: một dòng gọn */}
            <Box
              sx={{
                p: 1.75,
                mb: 2.5,
                bgcolor: '#F8FAFC',
                border: `1px solid ${COLORS.border}`,
                borderRadius: 2,
                display: 'flex',
                flexWrap: 'wrap',
                columnGap: 3,
                rowGap: 0.5,
                fontSize: 13,
                color: COLORS.muted
              }}
            >
              <span>
                Đơn: <strong style={{ color: COLORS.text }}>{orderData.orderNumber}</strong>
              </span>
              <span>
                Tổng đơn: <strong style={{ color: COLORS.text }}>{formatPrice(orderData.totalAmount)}</strong>
              </span>
            </Box>

            <Typography sx={stepSx}>2. Chọn sản phẩm khách trả</Typography>

            <TableContainer sx={{ border: `1px solid ${COLORS.border}`, borderRadius: 2, mb: 2.5 }}>
              <Table size="small">
                <TableHead>
                  <TableRow sx={{ '& th': { bgcolor: '#F8FAFC', color: '#475569', fontSize: 12.5, fontWeight: 600, py: 1.25, whiteSpace: 'nowrap' } }}>
                    <TableCell padding="checkbox" />
                    <TableCell>Sản phẩm</TableCell>
                    <TableCell align="right">Đơn giá</TableCell>
                    <TableCell align="center">Đã mua</TableCell>
                    <TableCell align="center">Còn trả được</TableCell>
                    <TableCell align="center">SL trả</TableCell>
                    <TableCell align="center">Nhập lại kho</TableCell>
                    <TableCell>Ghi chú</TableCell>
                  </TableRow>
                </TableHead>
                <TableBody>
                  {orderData.items?.map((item) => {
                    const itemState = selectedItems[item.orderItemId] || { checked: false, quantity: 1, itemReason: '', restock: true };
                    const isReturnable = item.quantityReturnable > 0;

                    return (
                      <TableRow key={item.orderItemId} hover sx={{ opacity: isReturnable ? 1 : 0.5, '& td': { fontSize: 13, color: COLORS.text } }}>
                        <TableCell padding="checkbox">
                          <Checkbox
                            size="small"
                            checked={itemState.checked}
                            disabled={!isReturnable || submitting}
                            onChange={(e) => handleItemCheck(item.orderItemId, e.target.checked)}
                          />
                        </TableCell>
                        <TableCell>
                          <Typography fontSize={13} fontWeight={600} color={COLORS.text}>
                            {item.productName}
                          </Typography>
                          <Typography fontSize={12} color={COLORS.muted}>
                            {[item.size, item.color].filter(Boolean).join(' · ')}
                          </Typography>
                        </TableCell>
                        <TableCell align="right" sx={{ whiteSpace: 'nowrap' }}>
                          {formatPrice(item.unitPrice)}
                        </TableCell>
                        <TableCell align="center">{item.quantityPurchased}</TableCell>
                        <TableCell align="center" sx={{ fontWeight: 700, ...(isReturnable ? {} : { color: `${COLORS.red} !important` }) }}>
                          {item.quantityReturnable}
                        </TableCell>
                        <TableCell align="center" sx={{ width: 80 }}>
                          <TextField
                            size="small"
                            type="number"
                            disabled={!itemState.checked || submitting}
                            value={itemState.quantity}
                            slotProps={{ htmlInput: { min: 1, max: item.quantityReturnable, style: { textAlign: 'center', fontSize: 13, padding: '5px 6px' } } }}
                            onChange={(e) => handleItemQtyChange(item.orderItemId, e.target.value, item.quantityReturnable)}
                            sx={inputSx}
                          />
                        </TableCell>
                        <TableCell align="center">
                          {/* Bỏ tích = hàng lỗi, không cộng lại tồn kho */}
                          <Checkbox
                            size="small"
                            checked={itemState.restock !== false}
                            disabled={!itemState.checked || submitting}
                            onChange={(e) => handleItemRestockToggle(item.orderItemId, e.target.checked)}
                            slotProps={{ input: { 'aria-label': 'Nhập lại kho' } }}
                            title={itemState.restock !== false ? 'Cộng lại tồn kho' : 'Hàng lỗi, không cộng tồn kho'}
                          />
                        </TableCell>
                        <TableCell sx={{ minWidth: 150 }}>
                          <TextField
                            size="small"
                            fullWidth
                            placeholder="Không bắt buộc"
                            disabled={!itemState.checked || submitting}
                            value={itemState.itemReason}
                            slotProps={{ htmlInput: { style: { fontSize: 13, padding: '5px 8px' } } }}
                            onChange={(e) => handleItemReasonChange(item.orderItemId, e.target.value)}
                            sx={inputSx}
                          />
                        </TableCell>
                      </TableRow>
                    );
                  })}
                </TableBody>
              </Table>
            </TableContainer>

            {/* BƯỚC 3: LÝ DO */}
            <Typography sx={stepSx}>
              3. Lý do trả hàng{' '}
              {/* Bắt buộc nhập */}
              <Box component="span" sx={{ color: COLORS.red }}>
                *
              </Box>
            </Typography>
            <TextField
              size="small"
              fullWidth
              multiline
              rows={2}
              placeholder="Ví dụ: chật, muốn đổi size L; lỗi khóa kéo; không ưng màu..."
              disabled={submitting}
              value={reason}
              onChange={(e) => setReason(e.target.value)}
              sx={inputSx}
            />

            {submitError && (
              <Alert severity="error" sx={{ mt: 2 }}>
                {submitError}
              </Alert>
            )}
          </Box>
        )}
      </DialogContent>

      {/* Chỉ hiện nút xác nhận khi đã tra được đơn; đóng hộp bằng ✕ */}
      {orderData && (
        <DialogActions sx={{ px: 3, py: 2 }}>
          <Button
            variant="contained"
            disabled={submitting}
            onClick={handleSubmit}
            startIcon={submitting ? <CircularProgress size={16} color="inherit" /> : undefined}
            sx={primaryActionSx}
          >
            {submitting ? 'Đang xử lý...' : 'Xác nhận hoàn hàng & nhập kho'}
          </Button>
        </DialogActions>
      )}
    </Dialog>
  );
}

CreateReturnDialog.propTypes = {
  open: PropTypes.bool,
  onClose: PropTypes.func.isRequired,
  onSuccess: PropTypes.func
};
