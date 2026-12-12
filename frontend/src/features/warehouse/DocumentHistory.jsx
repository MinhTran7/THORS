import useSWR from 'swr';
import { Alert, Stack, Typography } from '@mui/material';
import { api } from 'services/http';
import { DataTable } from './components';
import { money, number, variantLabel, when } from './model';

const historyNames = {
  DOCUMENT_CREATE: 'Lập phiếu',
  DOCUMENT_EDIT: 'Sửa nháp',
  DOCUMENT_SUBMIT: 'Gửi duyệt',
  DOCUMENT_APPROVE: 'Duyệt phiếu',
  DOCUMENT_DISPATCH: 'Xác nhận xuất trả',
  DOCUMENT_CONFIRM: 'Xác nhận',
  DOCUMENT_RECEIVE: 'Xác nhận nhập kho',
  DOCUMENT_REJECT: 'Từ chối',
  DOCUMENT_CANCEL: 'Hủy phiếu',
  DOCUMENT_REFUND: 'Nhận hoàn tiền',
  DOCUMENT_DEBT_OFFSET: 'Giảm công nợ',
  DOCUMENT_CREDIT_HOLD: 'Giữ tiền đối trừ',
  DOCUMENT_CREDIT_USE: 'Dùng tiền đối trừ',
  DOCUMENT_EXCHANGE: 'Đổi hàng',
  DOCUMENT_SETTLEMENT_VOID: 'Hủy lần trả / xử lý tiền',
  DOCUMENT_PAYMENT: 'Thanh toán nhập hàng',
  DOCUMENT_PAYMENT_BASIS: 'Khai báo số đã trả trước khi theo dõi'
};
const moneyActions = [
  'DOCUMENT_PAYMENT',
  'DOCUMENT_REFUND',
  'DOCUMENT_DEBT_OFFSET',
  'DOCUMENT_CREDIT_HOLD',
  'DOCUMENT_CREDIT_USE',
  'DOCUMENT_EXCHANGE'
];

/** Lịch sử của một phiếu kho (đặt hàng / nhập hàng / trả NCC): thao tác (audit_log) + biến động kho (stock_adjustment). */
export default function DocumentHistory({ id }) {
  const { data, error } = useSWR(`/warehouse/documents/${id}/history`, api);
  if (error) return <Alert severity="error">{error.message}</Alert>;
  if (!data) return <Typography color="text.secondary">Đang tải lịch sử…</Typography>;
  return (
    <Stack spacing={1}>
      <Typography variant="subtitle2">Lịch sử thao tác</Typography>
      {data.actions.map((h, index) => (
        <Typography key={index} variant="body2">
          {when(h.performed_at)} · {historyNames[h.action_type] || h.action_type} · {h.actor_name || 'Hệ thống'}
          {['DOCUMENT_REJECT', 'DOCUMENT_CANCEL', 'DOCUMENT_SETTLEMENT_VOID', 'DOCUMENT_PAYMENT_BASIS'].includes(h.action_type) &&
          h.new_value
            ? ` · ${h.new_value}`
            : ''}
          {moneyActions.includes(h.action_type) && h.new_value ? ` · ${money(h.new_value)}` : ''}
        </Typography>
      ))}
      {data.movements.length > 0 && (
        <>
          <Typography variant="subtitle2">Lịch sử kho</Typography>
          <DataTable
            rows={data.movements.map((m) => ({ ...m, _key: m.adjustment_id }))}
            columns={[
              { key: 'adjusted_at', label: 'Thời điểm', render: (m) => when(m.adjusted_at) },
              { key: 'variant', label: 'Sản phẩm · màu · size', render: variantLabel },
              { key: 'quantity_change', label: 'Thay đổi tồn', align: 'right', render: (m) => number(m.quantity_change) },
              { key: 'actor_name', label: 'Người thực hiện' }
            ]}
          />
        </>
      )}
    </Stack>
  );
}
