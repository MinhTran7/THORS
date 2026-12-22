import { Box, Typography } from '@mui/material';
import { DollarOutlined, QrcodeOutlined } from '@ant-design/icons';
import { C, choiceSx } from '../../sales/theme';
import { money } from '../constants';

/** Nhóm nút chọn 1 trong 2, mục đang chọn nền vàng như Bán hàng tại quầy. */
function ChoiceGroup({ label, note, options, value, onChange }) {
  return (
    <Box sx={{ mt: 2 }}>
      <Box sx={{ display: 'flex', justifyContent: 'space-between', alignItems: 'baseline', gap: 1, mb: 1 }}>
        <Typography sx={{ fontSize: 12.5, fontWeight: 700, color: C.label }}>{label}</Typography>
        {note && <Typography sx={{ fontSize: 11.5, color: C.muted }}>{note}</Typography>}
      </Box>
      <Box role="group" aria-label={label} sx={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 1 }}>
        {options.map((opt) => (
          <Box
            key={opt.value}
            component="button"
            type="button"
            aria-pressed={value === opt.value}
            onClick={() => onChange(opt.value)}
            sx={{ ...choiceSx(value === opt.value), borderRadius: '11px', minHeight: 42, px: 1, py: 0.75 }}
          >
            {opt.icon}
            <Box component="span" sx={{ textAlign: opt.hint ? 'left' : 'center' }}>
              {opt.label}
              {opt.hint && (
                <Box component="span" sx={{ display: 'block', fontSize: 11.5, fontWeight: 500 }}>
                  {opt.hint}
                </Box>
              )}
            </Box>
          </Box>
        ))}
      </Box>
    </Box>
  );
}

/** Bước 2 - Chốt đơn: ai trả ship (lưu shipment.fee_payer) và cách thanh toán. */
export default function CheckoutOptions({ shipQuote, shippingPayer, setShippingPayer, paymentMethod, setPaymentMethod }) {
  // Phí tính theo địa chỉ, hiện cả khi shop chịu để người bán biết mình đang chịu bao nhiêu
  let shipNote = 'Nhập địa chỉ để tính ship';
  if (shipQuote?.status === 'loading') shipNote = 'Đang tính ship…';
  else if (shipQuote?.status === 'error') shipNote = 'Chưa tính được ship';
  else if (shipQuote) {
    const distance = shipQuote.distanceKm != null ? ` · ~${shipQuote.distanceKm.toLocaleString('vi-VN')} km` : '';
    shipNote = `${shipQuote.fee > 0 ? money(shipQuote.fee) : 'Miễn ship'}${distance}`;
  }
  return (
    <>
      <ChoiceGroup
        label="Phí ship"
        note={shipNote}
        value={shippingPayer}
        onChange={setShippingPayer}
        options={[
          { value: 'CUSTOMER', label: 'Khách trả ship' },
          { value: 'SHOP', label: 'Shop chịu ship' }
        ]}
      />
      <ChoiceGroup
        label="Thanh toán"
        value={paymentMethod}
        onChange={setPaymentMethod}
        options={[
          { value: 'ONLINE', label: 'Chuyển khoản', hint: 'Gửi link PayOS', icon: <QrcodeOutlined style={{ fontSize: 17 }} /> },
          { value: 'COD', label: 'COD', hint: 'Thu khi giao', icon: <DollarOutlined style={{ fontSize: 17 }} /> }
        ]}
      />
    </>
  );
}
