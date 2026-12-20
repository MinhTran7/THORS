/**
 * THANH TOÁN VỚI NHÀ CUNG CẤP trong chi tiết phiếu:
 *   - Phiếu nhập: số còn nợ, ghi trả tiền / trừ nợ / dùng tiền NCC đang giữ, khai số đã trả trước (phiếu cũ).
 *   - Phiếu trả đã xuất: NCC hoàn tiền / trừ nợ phiếu nhập khác / giữ lại tiền / đổi hàng.
 * Mọi khoản chỉ hủy (kèm lý do), không xóa.
 */
import { useRef, useState } from 'react';
import { TimedAlert } from 'components/FlashAlert';
import useSWR from 'swr';
import { Alert, Box, Button, Chip, Dialog, DialogActions, DialogContent, DialogTitle, Link, MenuItem, Stack, Tooltip, Typography } from '@mui/material';
import { api } from 'services/http';
import DateInput from 'components/DateInput';
import { useWarehouse } from './WarehouseContext';
import { ActionDialog, Choice, DataTable, Field, DialogClose, MoneyInput, useAutoHide, ERROR_MS } from './components';
import {
  docCode,
  money,
  number,
  paymentMethodLabel,
  settlementStatusLabel,
  settlementTypeLabel,
  supplierKey,
  variantLabel,
  when
} from './model';

const statusColor = { UNSETTLED: 'warning', PARTIAL: 'info', SETTLED: 'success', NOT_APPLICABLE: 'default' };

/** Nhãn tình trạng thanh toán của phiếu (chưa trả, trả một phần, xong...). */
export function SettlementStatus({ value }) {
  return <Chip size="small" variant="outlined" color={statusColor[value] || 'default'} label={settlementStatusLabel[value] || value} />;
}

/** Số còn đổi được của một dòng phiếu trả = số trả − số NCC đã đồng ý đổi. */
const exchangeLeft = (i) => Number(i.quantity) - Number(i.exchanged_quantity || 0);
/** Ngày hôm nay dạng yyyy-mm-dd (giờ máy). */
const today = () => new Date().toLocaleDateString('en-CA'); // yyyy-mm-dd in local time
/** Mã phiếu: tiền tố + 5 chữ số, vd PN00012. */
const code = (prefix, id) => `${prefix}${String(id).padStart(5, '0')}`;

const intro = {
  PAYMENT: 'Ghi nhận số tiền cửa hàng đã thanh toán cho phiếu nhập này. Có thể thanh toán nhiều lần đến khi hết nợ.',
  REFUND: 'Ghi nhận số tiền nhà cung cấp đã trả lại cho cửa hàng. Có thể ghi nhiều lần cho đến khi trả đủ.',
  DEBT_OFFSET: 'Trừ giá trị hàng trả vào số còn nợ của một phiếu nhập cùng nhà cung cấp.',
  CREDIT_HOLD: 'Nhà cung cấp giữ lại số tiền này để đối trừ vào công nợ các phiếu nhập sau.',
  EXCHANGE:
    'Ghi nhận nhà cung cấp sẽ giao lại hàng cùng màu/size. Tồn kho chưa thay đổi: khi hàng về, lập phiếu nhập tại trang Nhập hàng với nguồn là phiếu trả này và chờ chủ cửa hàng xác nhận.',
  CREDIT_USE: 'Dùng tiền nhà cung cấp đang giữ để trừ vào số còn nợ của phiếu nhập này.'
};

/**
 * Hộp thoại GHI MỘT KHOẢN thanh toán / đối trừ / đổi hàng theo loại {@code type}, kèm requestKey chống ghi trùng.
 *
 * @param doc     phiếu đang xem
 * @param type    loại khoản (PAYMENT, REFUND, DEBT_OFFSET, CREDIT_HOLD, CREDIT_USE, EXCHANGE)
 * @param info    số liệu tiền của phiếu (còn nợ, còn phải hoàn...)
 * @param onClose đóng hộp thoại
 */
function SettlementDialog({ doc, type, info, onClose }) {
  const { documents, run } = useWarehouse();
  const requestKey = useRef(crypto.randomUUID());
  const isReturn = doc.receipt_type === 'SUPPLIER_RETURN';
  // Debt offsets go to purchase receipts of the same supplier whose debt is known and open.
  const targets = documents.filter(
    (d) =>
      d.receipt_type === 'RECEIPT' && supplierKey(d.manufacturer_name) === supplierKey(doc.manufacturer_name) && Number(d.debt_amount) > 0
  );
  const exchangeable = isReturn ? doc.items.filter((i) => exchangeLeft(i) > 0) : [];
  const [target, setTarget] = useState(
    targets.some((t) => t.receipt_id === doc.source_receipt_id) ? doc.source_receipt_id : targets[0]?.receipt_id || ''
  );
  const [item, setItem] = useState(exchangeable[0]?.receipt_item_id || '');
  const [quantity, setQuantity] = useState('1');
  const [method, setMethod] = useState('CASH');
  const [date, setDate] = useState(today());
  const [error, setError] = useState('');
  useAutoHide(error, () => setError(''), ERROR_MS); // báo lỗi tự ẩn sau 6 giây
  const [waiting, setWaiting] = useState(false);

  const targetDebt = Number(documents.find((d) => d.receipt_id === Number(target))?.debt_amount || 0);
  const debt = Number(info.debt?.debt_amount || 0);
  const limit = {
    PAYMENT: debt,
    CREDIT_USE: Math.min(Number(info.supplier_credit), debt),
    DEBT_OFFSET: Math.min(Number(doc.unsettled_amount), targetDebt),
    REFUND: Number(doc.unsettled_amount),
    CREDIT_HOLD: Number(doc.unsettled_amount)
  }[type];
  const [amount, setAmount] = useState(String(Math.max(0, limit || 0)));
  const line = exchangeable.find((i) => i.receipt_item_id === Number(item));
  const exchangeAmount = line ? Number(quantity) * Number(line.unit_price) : 0;

  // Ngày sớm nhất: phiếu trả thì từ ngày lập phiếu trả, phiếu nhập thì từ ngày đặt hàng (đơn nguồn).
  const origin = isReturn ? doc : documents.find((d) => d.receipt_id === doc.source_receipt_id);
  const earliest = origin?.receipt_date ? new Date(origin.receipt_date).toLocaleDateString('en-CA') : '';
  const earliestLabel = isReturn ? 'ngày lập phiếu trả' : 'ngày đặt hàng';

  const problem =
    !date || date > today()
      ? 'Chọn ngày giao dịch, không sau hôm nay.'
      : earliest && date < earliest
        ? `Ngày giao dịch không được trước ${earliestLabel} (${new Date(origin.receipt_date).toLocaleDateString('vi-VN')}).`
      : type === 'EXCHANGE'
        ? !line
          ? 'Không còn dòng hàng nào có thể đổi.'
          : !Number.isInteger(Number(quantity)) || Number(quantity) < 1 || Number(quantity) > exchangeLeft(line)
            ? `Số lượng đổi từ 1 đến ${number(exchangeLeft(line))}.`
            : exchangeAmount > Number(doc.unsettled_amount)
              ? `Giá trị hàng đổi ${money(exchangeAmount)} vượt phần chưa xử lý ${money(doc.unsettled_amount)}.`
              : ''
        : type === 'DEBT_OFFSET' && !targets.length
          ? 'Không có phiếu nhập nào của nhà cung cấp này còn nợ (đã xác định). Khai báo số đã trả trước cho phiếu nhập cũ trước.'
          : !Number.isInteger(Number(amount)) || Number(amount) < 1 || Number(amount) > limit
            ? `Số tiền là số nguyên từ 1 đến ${money(limit)}.`
            : '';

  return (
    <Dialog open onClose={() => !waiting && onClose()} fullWidth maxWidth="sm">
      <DialogTitle>
        {type === 'REFUND' ? 'Ghi nhận NCC trả tiền' : settlementTypeLabel[type]} · {docCode(doc)}
      </DialogTitle>
      <DialogClose onClick={onClose} disabled={waiting} />
      <DialogContent>
        <Stack spacing={2} sx={{ pt: 1 }}>
          <Typography color="text.secondary">{intro[type]}</Typography>
          {type === 'DEBT_OFFSET' && targets.length > 0 && (
            <Choice label="Phiếu nhập được giảm công nợ" value={target} onChange={(e) => setTarget(e.target.value)}>
              {targets.map((t) => (
                <MenuItem key={t.receipt_id} value={t.receipt_id}>
                  {docCode(t)} · còn nợ {money(t.debt_amount)}
                </MenuItem>
              ))}
            </Choice>
          )}
          {type === 'EXCHANGE' && line && (
            <>
              <Choice label="Dòng hàng đổi" value={item} onChange={(e) => setItem(e.target.value)}>
                {exchangeable.map((i) => (
                  <MenuItem key={i.receipt_item_id} value={i.receipt_item_id}>
                    {variantLabel(i)} · còn đổi được {number(exchangeLeft(i))}
                  </MenuItem>
                ))}
              </Choice>
              <Field
                id="exchange-quantity"
                label="Số lượng nhà cung cấp sẽ đổi"
                type="number"
                value={quantity}
                onChange={(e) => setQuantity(e.target.value)}
                slotProps={{ htmlInput: { min: 1, max: exchangeLeft(line), step: 1 } }}
              />
              <Typography>Giá trị hàng đổi: {money(exchangeAmount)}</Typography>
            </>
          )}
          {type !== 'EXCHANGE' && (
            <Field id="settlement-amount" label="Số tiền (VNĐ)">
              <MoneyInput
                id="settlement-amount"
                value={amount}
                onChange={setAmount}
                helperText={
                  limit > 0 ? (
                    // Bấm vào để điền luôn số tiền tối đa
                    <Link component="button" type="button" variant="caption" onClick={() => setAmount(String(limit))}>
                      Tối đa {money(limit)}
                    </Link>
                  ) : (
                    `Tối đa ${money(limit)}`
                  )
                }
              />
            </Field>
          )}
          {['PAYMENT', 'REFUND'].includes(type) && (
            <Choice label="Hình thức" value={method} onChange={(e) => setMethod(e.target.value)}>
              {Object.entries(paymentMethodLabel).map(([k, v]) => (
                <MenuItem key={k} value={k}>
                  {v}
                </MenuItem>
              ))}
            </Choice>
          )}
          <Field id="settlement-date" label="Ngày giao dịch">
            {/* Hiện ngày/tháng/năm thay vì định dạng theo ngôn ngữ máy */}
            <DateInput
              id="settlement-date"
              size="small"
              fullWidth
              value={date}
              onChange={(e) => setDate(e.target.value)}
              slotProps={{ htmlInput: { min: earliest || undefined, max: today() } }}
            />
          </Field>
          {problem && <TimedAlert severity="warning">{problem}</TimedAlert>}
          {error && <Alert severity="error">{error}</Alert>}
        </Stack>
      </DialogContent>
      <DialogActions>
        <Button
          variant="contained"
          disabled={waiting || Boolean(problem)}
          onClick={async () => {
            setWaiting(true);
            setError('');
            try {
              await run(
                () =>
                  api('/warehouse/settlements', {
                    method: 'POST',
                    body: {
                      type,
                      returnId: isReturn ? doc.receipt_id : null,
                      targetReceiptId: type === 'DEBT_OFFSET' ? Number(target) : isReturn ? null : doc.receipt_id,
                      itemId: type === 'EXCHANGE' ? Number(item) : null,
                      quantity: type === 'EXCHANGE' ? Number(quantity) : null,
                      amount: type === 'EXCHANGE' ? null : Number(amount),
                      method: ['PAYMENT', 'REFUND'].includes(type) ? method : null,
                      date,
                      note: null,
                      requestKey: requestKey.current
                    }
                  }),
                type === 'REFUND' ? 'Đã ghi nhận tiền NCC trả.' : `Đã ghi nhận: ${settlementTypeLabel[type].toLowerCase()}.`
              );
              onClose();
            } catch (e) {
              setError(e.message);
            } finally {
              setWaiting(false);
            }
          }}
        >
          {waiting ? 'Đang lưu…' : 'Ghi nhận'}
        </Button>
      </DialogActions>
    </Dialog>
  );
}

// Receipts confirmed before payment tracking: the Owner states what had already been paid.
/** Hộp thoại KHAI SỐ ĐÃ TRẢ TRƯỚC của phiếu nhập cũ (trước khi có theo dõi thanh toán). */
function BasisDialog({ doc, debt, onClose }) {
  const { run } = useWarehouse();
  const max = Number(debt.value) - Number(debt.paid_amount) - Number(debt.offset_amount);
  const [value, setValue] = useState('');
  const [error, setError] = useState('');
  useAutoHide(error, () => setError(''), ERROR_MS); // báo lỗi tự ẩn sau 6 giây
  const bad = value === '' || !Number.isInteger(Number(value)) || Number(value) < 0 || Number(value) > max;
  return (
    <Dialog open onClose={onClose} fullWidth maxWidth="sm">
      <DialogTitle>Khai báo số đã thanh toán trước · {docCode(doc)}</DialogTitle>
      <DialogClose onClick={onClose} />
      <DialogContent>
        <Stack spacing={2} sx={{ pt: 1 }}>
          <Typography color="text.secondary">
            Phiếu này có từ trước khi theo dõi công nợ. Nhập số tiền đã trả nhà cung cấp (0 nếu chưa trả).
          </Typography>
          <Field id="paid-before" label="Số đã thanh toán trước khi theo dõi (VNĐ)">
            <MoneyInput id="paid-before" value={value} onChange={setValue} helperText={`Từ 0 đến ${money(max)}`} />
          </Field>
          {error && <Alert severity="error">{error}</Alert>}
        </Stack>
      </DialogContent>
      <DialogActions>
        <Button
          variant="contained"
          disabled={bad}
          onClick={async () => {
            try {
              await run(
                () => api(`/warehouse/documents/${doc.receipt_id}/payment-basis`, { method: 'POST', body: { paidBefore: Number(value) } }),
                'Đã khai báo số đã thanh toán.'
              );
              onClose();
            } catch (e) {
              setError(e.message);
            }
          }}
        >
          Lưu khai báo
        </Button>
      </DialogActions>
    </Dialog>
  );
}

/** Money/exchange settlement of a dispatched return, or purchase debt and payments of a confirmed receipt. */
export default function SettlementPanel({ doc, readOnly = false }) {
  const { owner, busy, run } = useWarehouse();
  const { data, error } = useSWR(`/warehouse/documents/${doc.receipt_id}/settlements`, api);
  const [dialog, setDialog] = useState(null);
  const [basis, setBasis] = useState(false);
  const [voiding, setVoiding] = useState(null);
  const isReturn = doc.receipt_type === 'SUPPLIER_RETURN';
  if (isReturn && doc.status !== 'CONFIRMED')
    return (
      <Typography color="text.secondary">
        Theo dõi tiền nhà cung cấp trả lại bắt đầu sau khi xác nhận xuất trả.
      </Typography>
    );
  if (error) return <Alert severity="error">{error.message}</Alert>;
  if (!data) return <Typography color="text.secondary">Đang tải công nợ / xử lý tiền…</Typography>;
  if (!isReturn && !data.debt)
    return (
      <Typography color="text.secondary">
        Phiếu nhập hàng đổi theo phiếu trả {code('PT', doc.source_receipt_id)}: hàng đổi đã được trừ bằng hàng trả, không phát sinh công nợ.
      </Typography>
    );
  const canAct = owner && !readOnly;
  const open = Number(doc.unsettled_amount || 0);
  const credit = Number(data.supplier_credit);
  const debt = data.debt;
  const known = debt && debt.debt_amount !== null && debt.debt_amount !== undefined;
  const figures = isReturn
    ? [
        // Chỉ 3 số: NCC phải trả lại bao nhiêu, đã trả bao nhiêu, còn nợ bao nhiêu.
        // "Đã trả" tính mọi khoản đã xử lý (kể cả đối trừ / đổi hàng ghi nhận trước đây) để khớp với "Còn nợ".
        ['NCC phải trả', money(doc.total_amount)],
        ['Đã trả', money(Number(doc.total_amount || 0) - open)],
        ['Còn nợ', money(open)]
      ]
    : [
        ['Tổng tiền phiếu', money(debt.value)],
        // Đã trả = mọi khoản làm giảm nợ: thanh toán, trả trước khi theo dõi, đối trừ hàng trả / tiền giữ.
        ['Đã trả', known ? money(Number(debt.value) - Number(debt.debt_amount)) : 'Chưa xác định'],
        ['Còn nợ', known ? money(debt.debt_amount) : 'Chưa xác định']
      ];
  // Chỉ nhắc khi có: phần "Đã trả" không phải tiền mặt/chuyển khoản, và tiền NCC đang giữ của mình.
  const offsetNote = !isReturn && Number(debt.offset_amount) > 0 ? `gồm ${money(debt.offset_amount)} đối trừ bằng hàng trả / tiền giữ` : '';
  return (
    <Stack spacing={1.5}>
      <Stack direction="row" spacing={1} sx={{ alignItems: 'center' }}>
        <Typography variant="subtitle2">{isReturn ? 'Tiền nhà cung cấp trả lại' : 'Công nợ nhà cung cấp'}</Typography>
        {isReturn && <SettlementStatus value={doc.settlement_status} />}
      </Stack>
      <Box sx={{ display: 'grid', gridTemplateColumns: { xs: 'repeat(2, minmax(0, 1fr))', md: 'repeat(3, minmax(0, 1fr))' }, gap: 1 }}>
        {figures.map(([label, v]) => (
          <Typography key={label} variant="body2">
            {label}: <b>{v}</b>
          </Typography>
        ))}
      </Box>
      {!isReturn && (offsetNote || credit > 0) && (
        <Typography variant="caption" color="text.secondary">
          {[offsetNote && `Đã trả ${offsetNote}.`, credit > 0 && `Nhà cung cấp đang giữ ${money(credit)} tiền đối trừ của cửa hàng.`]
            .filter(Boolean)
            .join(' ')}
        </Typography>
      )}
      {isReturn &&
        doc.items
          .filter((i) => Number(i.exchanged_quantity) > 0)
          .map((i) => (
            <Typography key={i.receipt_item_id} variant="body2">
              Hàng đổi {variantLabel(i)}: nhà cung cấp đổi {number(i.exchanged_quantity)}, đã nhập kho {number(i.handled_quantity)} qua
              phiếu nhập
              {Number(i.exchanged_quantity) > Number(i.handled_quantity) &&
                ' · lập phiếu nhập từ phiếu trả này tại trang Nhập hàng khi hàng về'}
            </Typography>
          ))}
      {!isReturn && !known && (
        <TimedAlert severity="warning">
          Phiếu nhập được xác nhận trước khi theo dõi công nợ nên chưa biết đã thanh toán bao nhiêu. Cần khai báo trước khi ghi thanh toán
          hoặc đối trừ.
        </TimedAlert>
      )}
      {canAct && isReturn && open > 0 && (
        <Stack direction="row" sx={{ flexWrap: 'wrap', gap: 1 }}>
          <Button size="small" variant="outlined" disabled={busy} onClick={() => setDialog('REFUND')}>
            Ghi nhận NCC trả tiền
          </Button>
        </Stack>
      )}
      {canAct && !isReturn && (
        <Stack direction="row" sx={{ flexWrap: 'wrap', gap: 1 }}>
          {!known && (
            <Button size="small" variant="outlined" disabled={busy} onClick={() => setBasis(true)}>
              Khai báo số đã thanh toán trước
            </Button>
          )}
          {known && Number(debt.debt_amount) > 0 && (
            <Button size="small" variant="outlined" disabled={busy} onClick={() => setDialog('PAYMENT')}>
              Thanh toán
            </Button>
          )}
          {known && Number(debt.debt_amount) > 0 && credit > 0 && (
            <Button size="small" variant="outlined" disabled={busy} onClick={() => setDialog('CREDIT_USE')}>
              Dùng tiền đối trừ
            </Button>
          )}
        </Stack>
      )}
      {data.entries.length > 0 && (
        <DataTable
          rows={data.entries.map((e) => ({ ...e, _key: e.settlement_id }))}
          columns={[
            { key: 'transaction_date', label: 'Ngày', render: (e) => new Date(e.transaction_date).toLocaleDateString('vi-VN') },
            {
              key: 'type',
              label: 'Loại',
              // Dòng trả / nhận tiền: hiện cách trả (Tiền mặt / Chuyển khoản); dòng khác (đổi hàng, đối trừ): hiện loại
              render: (e) => paymentMethodLabel[e.payment_method] || settlementTypeLabel[e.settlement_type]
            },
            {
              key: 'amount',
              label: 'Số tiền',
              align: 'right',
              // Dòng đã hủy: gạch ngang để thấy ngay là không còn được tính.
              render: (e) => (e.voided_at ? <s>{money(e.amount)}</s> : money(e.amount))
            },
            // pl: tách xa cột Số tiền (căn phải) cho dễ đọc
            { key: 'creator_name', label: 'Người ghi nhận', sx: { pl: 5 }, render: (e) => `${e.creator_name} · ${when(e.created_at)}` },
            {
              key: 'state',
              label: 'Trạng thái',
              render: (e) =>
                e.voided_at ? (
                  <Typography variant="body2" color="error">
                    Đã hủy
                  </Typography>
                ) : canAct ? (
                  <Tooltip title="Dùng khi ghi nhầm: dòng này giữ lại trong lịch sử nhưng không còn được tính tiền.">
                    <Button size="small" color="error" disabled={busy} onClick={() => setVoiding(e)}>
                      {isReturn ? 'Hủy dòng này' : 'Hủy lần trả này'}
                    </Button>
                  </Tooltip>
                ) : (
                  'Hiệu lực'
                )
            },
            // Cột cuối: chỉ hiện lý do hủy (nếu dòng đã hủy), tách khỏi cột Trạng thái
            {
              key: 'note',
              label: 'Ghi chú',
              render: (e) =>
                e.voided_at && e.void_reason ? (
                  <Typography variant="body2" color="error">
                    Lý do hủy: {e.void_reason}
                  </Typography>
                ) : (
                  '—'
                )
            }
          ]}
        />
      )}
      {dialog && <SettlementDialog doc={doc} type={dialog} info={data} onClose={() => setDialog(null)} />}
      {basis && <BasisDialog doc={doc} debt={debt} onClose={() => setBasis(false)} />}
      {voiding && (
        <ActionDialog
          title={`Hủy ${isReturn ? 'dòng' : 'lần trả'} ${settlementTypeLabel[voiding.settlement_type].toLowerCase()} ${money(voiding.amount)}?`}
          text={
            isReturn
              ? 'Dòng này vẫn giữ trong lịch sử với chữ “Đã hủy” nhưng không còn được tính vào số đã xử lý. Nhập lý do hủy:'
              : `Số tiền ${money(voiding.amount)} sẽ không được tính vào “Đã trả” nữa (dòng vẫn giữ trong lịch sử với chữ “Đã hủy”). Nhập lý do hủy:`
          }
          reason
          onClose={() => setVoiding(null)}
          onConfirm={(reason) =>
            run(() => api(`/warehouse/settlements/${voiding.settlement_id}/void`, { method: 'POST', body: { reason } }), isReturn ? 'Đã hủy dòng.' : 'Đã hủy lần trả.')
          }
        />
      )}
    </Stack>
  );
}
