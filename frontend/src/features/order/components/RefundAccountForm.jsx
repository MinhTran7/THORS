import PropTypes from 'prop-types';
import { Box, MenuItem, TextField, Typography } from '@mui/material';
import { VIETNAMESE_BANKS } from 'utils/vietqr';

// Tài khoản nhận tiền hoàn: { bankBin, bankName, accountNumber, accountName }

const INTERMEDIARY_KEYWORDS = ['CONG TY', 'DICH VU DI DONG', 'M_SERVICE', 'ZALOPAY', 'SHOPEEPAY', 'VNPAY'];

export function isLikelyIntermediaryAccount(account) {
  if (!account?.accountNumber) return false;
  const name = String(account.accountName || '').trim().toUpperCase();
  if (!name) return true;
  return INTERMEDIARY_KEYWORDS.some((kw) => name.includes(kw));
}

// Một số ngân hàng (vd TPBank) qua PayOS chỉ gửi mã CITAD 8 số (2 số tỉnh + 3 số ngân hàng + 3 số chi nhánh, vd 01358001)
// thay cho BIN 970xxx, kèm số tài khoản nội bộ liên ngân hàng (không phải TK cá nhân). Bảng mã 3 số ngân hàng -> BIN.
const CITAD_BANK_TO_BIN = {
  201: '970415', // VietinBank
  202: '970418', // BIDV
  203: '970436', // Vietcombank
  204: '970405', // Agribank
  302: '970426', // MSB
  303: '970403', // Sacombank
  307: '970416', // ACB
  309: '970432', // VPBank
  310: '970407', // Techcombank
  311: '970422', // MB
  314: '970441', // VIB
  321: '970437', // HDBank
  333: '970448', // OCB
  348: '970443', // SHB
  357: '970449', // LPBank
  358: '970423' // TPBank
};

/** Ngân hàng (trong VIETNAMESE_BANKS) của tài khoản PayOS gửi về: theo BIN, hoặc theo mã CITAD. viaCitad = true khi chỉ có mã CITAD. */
export function payerBankOf(account) {
  const code = String(account?.bankBin || '').trim();
  const byBin = VIETNAMESE_BANKS.find((b) => b.bin === code);
  if (byBin) return { bank: byBin, viaCitad: false };
  const bin = /^\d{8}$/.test(code) ? CITAD_BANK_TO_BIN[code.slice(2, 5)] : null;
  const byCitad = bin ? VIETNAMESE_BANKS.find((b) => b.bin === bin) : null;
  return byCitad ? { bank: byCitad, viaCitad: true } : null;
}

export function isUsableRefundAccount(account) {
  return Boolean(
    account?.bankBin &&
      // BIN 6 số; mã CITAD 8 số đi kèm số TK nội bộ liên ngân hàng -> không phải TK cá nhân, không dùng được
      /^\d{6}$/.test(String(account.bankBin).trim()) &&
      /^\d{6,19}$/.test(String(account.accountNumber || '').replace(/\s/g, '')) &&
      String(account.accountName || '').trim() &&
      !isLikelyIntermediaryAccount(account)
  );
}

/** Tài khoản rỗng; chỉ điền sẵn nếu PayOS trả về tài khoản ngân hàng cá nhân đầy đủ (bỏ qua ví trung gian). */
export function initialRefundAccount(payer) {
  if (isUsableRefundAccount(payer)) {
    const bank = VIETNAMESE_BANKS.find((b) => b.bin === String(payer.bankBin || ''));
    return {
      bankBin: payer.bankBin || '',
      bankName: bank?.shortName || payer.bankName || '',
      accountNumber: payer.accountNumber || '',
      accountName: (payer.accountName || '').toUpperCase()
    };
  }
  return { bankBin: '', bankName: '', accountNumber: '', accountName: '' };
}

/** '' = hợp lệ; còn lại là câu báo lỗi (cùng luật với backend). */
export function validateRefundAccount(account) {
  if (!account?.bankBin) return 'Vui lòng chọn ngân hàng nhận tiền hoàn.';
  if (!/^\d{6,19}$/.test(String(account.accountNumber || '').replace(/\s/g, ''))) {
    return 'Số tài khoản chỉ gồm 6–19 chữ số.';
  }
  if (!String(account.accountName || '').trim()) return 'Vui lòng nhập tên chủ tài khoản.';
  if (isLikelyIntermediaryAccount(account)) {
    return 'Không dùng tài khoản trung gian ví điện tử. Hãy nhập tài khoản ngân hàng cá nhân của khách.';
  }
  return '';
}

/**
 * Form nhập tài khoản nhận tiền hoàn (cửa hàng không hoàn tiền tự động: chủ shop quét mã VietQR tạo từ
 * tài khoản này để chuyển trả). prefilled = true khi đã điền sẵn từ tài khoản khách dùng để thanh toán.
 */
export default function RefundAccountForm({ value, onChange, disabled, prefilled }) {
  // Ngân hàng của tài khoản người chuyển có thể không nằm trong danh sách phổ biến -> vẫn hiện để chọn
  const banks =
    value.bankBin && !VIETNAMESE_BANKS.some((b) => b.bin === value.bankBin)
      ? [{ bin: value.bankBin, shortName: value.bankName || value.bankBin, name: value.bankName || value.bankBin }, ...VIETNAMESE_BANKS]
      : VIETNAMESE_BANKS;

  const set = (patch) => onChange({ ...value, ...patch });

  return (
    <Box sx={{ display: 'grid', gap: 1.5 }}>
      <Typography variant="body2" sx={{ fontWeight: 600 }}>
        Tài khoản nhận tiền hoàn
      </Typography>
      {prefilled && (
        <Typography variant="caption" sx={{ color: 'text.secondary', mt: -1 }}>
          Đã điền sẵn tài khoản bạn dùng để thanh toán. Kiểm tra lại hoặc sửa nếu muốn nhận vào tài khoản khác.
        </Typography>
      )}
      <TextField
        select
        fullWidth
        size="small"
        label="Ngân hàng"
        value={value.bankBin}
        disabled={disabled}
        onChange={(event) => {
          const bank = banks.find((b) => b.bin === event.target.value);
          set({ bankBin: event.target.value, bankName: bank?.shortName || '' });
        }}
        slotProps={{ select: { MenuProps: { slotProps: { paper: { sx: { maxHeight: 320 } } } } } }}
      >
        {banks.map((bank) => (
          <MenuItem key={bank.bin} value={bank.bin}>
            {bank.name}
          </MenuItem>
        ))}
      </TextField>
      <TextField
        fullWidth
        size="small"
        label="Số tài khoản"
        value={value.accountNumber}
        disabled={disabled}
        onChange={(event) => set({ accountNumber: event.target.value.replace(/\D/g, '').slice(0, 19) })}
        slotProps={{ htmlInput: { inputMode: 'numeric', autoComplete: 'off' } }}
      />
      <TextField
        fullWidth
        size="small"
        label="Tên chủ tài khoản"
        placeholder="VD: NGUYEN VAN A"
        value={value.accountName}
        disabled={disabled}
        onChange={(event) => set({ accountName: event.target.value.toUpperCase().slice(0, 100) })}
        slotProps={{ htmlInput: { autoComplete: 'off' } }}
      />
    </Box>
  );
}

RefundAccountForm.propTypes = {
  value: PropTypes.object.isRequired,
  onChange: PropTypes.func.isRequired,
  disabled: PropTypes.bool,
  prefilled: PropTypes.bool
};
