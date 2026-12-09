import { useMemo, useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import {
  Alert,
  Autocomplete,
  Button,
  CircularProgress,
  Dialog,
  DialogActions,
  DialogContent,
  DialogTitle,
  MenuItem,
  Stack,
  TextField,
  Typography
} from '@mui/material';
import FlashAlert, { TimedAlert } from 'components/FlashAlert';
import useSWR from 'swr';
import MainCard from 'components/MainCard';
import { api } from 'services/http';
import { useWarehouse } from './WarehouseContext';
import { ActionDialog, DataTable, Metrics, Status, Title, useAutoHide, ERROR_MS } from './components';
import { countCode, countReasonLabel, countReasonsFor, locationLabel, number, variantLabel, when } from './model';

const historyNames = {
  COUNT_CREATE: 'Lập phiếu',
  COUNT_EDIT: 'Sửa / lưu lại (cập nhật số hệ thống)',
  COUNT_SUBMIT: 'Gửi xác nhận',
  COUNT_CONFIRM: 'Xác nhận, cập nhật tồn',
  COUNT_REJECT: 'Từ chối',
  COUNT_CANCEL: 'Hủy phiếu',
  // Hiển thị gộp (không có trong audit_log): chủ cửa hàng lưu rồi xác nhận ngay trong một lần bấm
  COUNT_CREATE_CONFIRM: 'Lập và xác nhận, cập nhật tồn',
  COUNT_EDIT_CONFIRM: 'Sửa và xác nhận, cập nhật tồn'
};
// Chỉ hủy / từ chối mới có thông tin riêng (lý do); các thao tác khác chỉ ghi lại mã phiếu nên không hiện.
const hasReason = (h) => h.action_type === 'COUNT_REJECT' || h.action_type === 'COUNT_CANCEL';
/**
 * Lưu (lập / sửa) rồi xác nhận liền sau, cùng một người → gộp thành một dòng lịch sử.
 * Chủ cửa hàng không có "Lưu nháp": lưu + xác nhận luôn là một lần bấm "Xác nhận kiểm kê".
 */
const mergeHistory = (history = []) =>
  history.reduce((rows, h) => {
    const prev = rows[rows.length - 1];
    if (
      h.action_type === 'COUNT_CONFIRM' &&
      (prev?.action_type === 'COUNT_CREATE' || prev?.action_type === 'COUNT_EDIT') &&
      prev.actor_name === h.actor_name
    ) {
      rows[rows.length - 1] = { ...h, action_type: `${prev.action_type}_CONFIRM` };
      return rows;
    }
    return [...rows, h];
  }, []);

const UNSHELVED_LABEL = 'Chưa lên kệ (hàng trả về chờ xếp kệ)';

/**
 * Các chỗ cần đếm của một màu/size: mỗi kệ đang có hàng một ô, cộng phần chưa lên kệ (nếu có).
 * Màu/size chưa ở kệ nào thì vẫn có một ô "chưa lên kệ" để ghi số đếm được.
 */
function partsFor(data, variant) {
  const shelves = data.locations
    .filter((l) => l.detail_id === variant.detail_id && Number(l.quantity) > 0)
    .map((l) => ({
      locationId: l.product_location_id,
      label: locationLabel(data, l.shelf_level_id),
      system: Number(l.quantity),
      counted: ''
    }));
  const unshelved = Math.max(0, Number(variant.stock_quantity) - shelves.reduce((sum, p) => sum + p.system, 0));
  return unshelved > 0 || !shelves.length
    ? [...shelves, { locationId: null, label: UNSHELVED_LABEL, system: unshelved, counted: '' }]
    : shelves;
}

/** Tổng của một mặt hàng: số trên máy = cộng các ô; số đếm = cộng các ô khi đã đếm đủ mọi ô. */
const withTotals = (l) => ({
  ...l,
  system: l.parts.reduce((sum, p) => sum + p.system, 0),
  counted: l.parts.every((p) => p.counted !== '') ? String(l.parts.reduce((sum, p) => sum + Number(p.counted), 0)) : ''
});

/** Kiểm kê theo mặt hàng: mỗi màu/size một dòng, bên trong đếm từng kệ đang chứa nó. */
function linesFor(data, variant) {
  return [
    withTotals({
      key: String(variant.detail_id),
      detailId: variant.detail_id,
      label: variantLabel(variant),
      parts: partsFor(data, variant),
      reason: '',
      note: ''
    })
  ];
}

function CountForm({ count, initialVariant, onClose, onSaved }) {
  const { data, owner, run, busy } = useWarehouse();
  const [requestKey] = useState(() => crypto.randomUUID());
  const [note, setNote] = useState(count?.note || '');
  const [lines, setLines] = useState(() => {
    if (count) {
      // Mở lại phiếu: lấy các kệ hiện tại của từng mặt hàng, điền lại số đã đếm ở từng kệ
      const merged = new Map();
      for (const l of count.lines) {
        let item = merged.get(l.detail_id);
        if (!item) {
          const v = data.variants.find((x) => x.detail_id === l.detail_id);
          item = {
            key: String(l.detail_id),
            detailId: l.detail_id,
            label: `${l.product_name} · ${l.color} · ${l.size}`,
            parts: v ? partsFor(data, v) : [],
            reason: l.reason_code || '',
            note: l.note || ''
          };
          merged.set(l.detail_id, item);
        }
        const locationId = l.product_location_id ?? null;
        const part = item.parts.find((p) => p.locationId === locationId);
        if (part) part.counted = String(l.counted_quantity);
        else
          item.parts.push({
            locationId,
            label: locationId == null ? UNSHELVED_LABEL : l.location_label || 'Kệ cũ',
            system: Number(l.current_quantity ?? l.system_quantity),
            counted: String(l.counted_quantity)
          });
      }
      // Lý do không hợp chiều lệch thì bỏ chọn để chọn lại (số đã báo mất chưa biết lúc này nên tạm cho phép "tìm lại")
      return [...merged.values()]
        .map(withTotals)
        .map((l) => (countReasonsFor(l.counted, l.system, Infinity).includes(l.reason) ? l : { ...l, reason: '' }));
    }
    const v = data.variants.find((x) => x.detail_id === initialVariant);
    return v ? linesFor(data, v) : [];
  });
  const [error, setError] = useState('');
  useAutoHide(error, () => setError(''), ERROR_MS); // báo lỗi tự ẩn sau 6 giây
  // Số hàng đã báo mất (ở phiếu kiểm kê đã xác nhận) mà chưa tìm lại, theo màu/size
  const { data: recoverable } = useSWR('/warehouse/counts/recoverable', api);
  const openLost = (l) => Number(recoverable?.[l.detailId] || 0);
  // Đổi số đếm thì lý do phải hợp chiều lệch: chỉ còn một lý do thì tự chọn sẵn,
  // lý do đang chọn không còn hợp thì bỏ chọn.
  const fitReason = (l) => {
    const allowed = countReasonsFor(l.counted, l.system, openLost(l));
    if (l.counted === '' || Number(l.counted) === l.system) return l;
    if (allowed.length === 1) return { ...l, reason: allowed[0] };
    return allowed.includes(l.reason) ? l : { ...l, reason: '' };
  };
  const change = (key, patch) => setLines((all) => all.map((l) => (l.key === key ? fitReason(withTotals({ ...l, ...patch })) : l)));
  const changePart = (key, index, counted) =>
    setLines((all) =>
      all.map((l) =>
        l.key === key ? fitReason(withTotals({ ...l, parts: l.parts.map((p, i) => (i === index ? { ...p, counted } : p)) })) : l
      )
    );
  const problems = lines.filter(
    (l) =>
      l.counted === '' ||
      l.parts.some((p) => Number(p.counted) < 0 || !Number.isInteger(Number(p.counted))) ||
      (Number(l.counted) !== l.system && !l.reason) ||
      // Tìm lại không được nhiều hơn số đã báo mất mà chưa tìm lại
      (l.reason === 'FOUND' && Number(l.counted) - l.system > openLost(l))
  );
  // Dòng đang lệch mà chọn "Quên lập phiếu": phải lập phiếu gốc trước mới xác nhận được
  const missingDocLines = lines.filter(
    (l) => l.reason === 'MISSING_DOCUMENT' && l.counted !== '' && Number(l.counted) !== l.system
  );
  const payload = {
    note,
    requestKey: count ? undefined : requestKey,
    // Mỗi kệ một dòng gửi lên; lý do áp cho cả mặt hàng khi tổng lệch
    lines: lines.flatMap((l) =>
      l.parts.map((p) => ({
        detailId: l.detailId,
        locationId: p.locationId,
        counted: Number(p.counted),
        reason: Number(l.counted) !== l.system ? l.reason : null,
        note: l.note || null
      }))
    )
  };
  const save = async (next) => {
    setError('');
    try {
      const saved = await run(() =>
        count
          ? api(`/warehouse/counts/${count.count_id}`, { method: 'PUT', body: payload })
          : api('/warehouse/counts', { method: 'POST', body: payload })
      );
      if (next === 'submit')
        await run(() => api(`/warehouse/counts/${saved.count_id}/submit`, { method: 'POST' }), 'Đã gửi phiếu kiểm kê chờ xác nhận.');
      if (next === 'confirm')
        await run(() => api(`/warehouse/counts/${saved.count_id}/confirm`, { method: 'POST' }), 'Đã xác nhận kiểm kê, tồn đã cập nhật.');
      onSaved(saved.count_id);
    } catch (e) {
      setError(e.message);
    }
  };
  const used = new Set(lines.map((l) => l.detailId));
  // Ô tìm: mỗi lần quét xong một mã thì xóa trắng, lần quét sau tìm mã mới (không nối vào chữ cũ)
  const [search, setSearch] = useState('');
  const [scanHint, setScanHint] = useState('');
  const [listOpen, setListOpen] = useState(false);
  useAutoHide(scanHint, () => setScanHint(''));
  const addVariant = (v) => {
    setSearch('');
    if (used.has(v.detail_id)) return setScanHint(`${variantLabel(v)} đã có trong phiếu.`);
    setScanHint('');
    // Kiểm tra trùng ngay trong lúc cập nhật, phòng hai lần thêm liên tiếp trước khi giao diện kịp vẽ lại
    setLines((all) => (all.some((l) => l.detailId === v.detail_id) ? all : [...all, ...linesFor(data, v)]));
  };
  const onSearch = (_, text, reason) => {
    // Chỉ nhận mã vạch khi người dùng gõ / quét. Chọn một dòng trong danh sách cũng làm ô hiện tên dòng đó
    // (có mã vạch ở cuối) — không được coi là vừa quét, nếu không sản phẩm bị thêm 2 lần.
    if (reason !== 'input') return setSearch('');
    // Chữ gõ/quét kết thúc bằng đúng một mã vạch → thêm luôn biến thể đó, bỏ phần chữ cũ phía trước
    const upper = text.trim().toUpperCase();
    const hit = upper && data.variants.find((v) => v.barcode && upper.endsWith(v.barcode.toUpperCase()));
    if (hit) return addVariant(hit);
    setSearch(text);
  };
  return (
    <Dialog open onClose={() => !busy && onClose()} fullWidth maxWidth="lg">
      <DialogTitle>{count ? `Sửa phiếu kiểm kê ${countCode(count.count_id)}` : 'Lập phiếu kiểm kê'}</DialogTitle>
      <DialogContent>
        <Stack spacing={2} sx={{ pt: 1 }}>
          <FlashAlert severity="info">
            Mỗi màu/size một dòng: đếm ở từng kệ đang chứa nó (và phần chưa lên kệ nếu có). Tổng lệch so với máy thì chọn lý do;
            chỉ lệch giữa các kệ (để nhầm kệ) thì không cần lý do. Tồn kho và số theo kệ chỉ thay đổi khi phiếu được xác nhận.
          </FlashAlert>
          <Autocomplete
            options={data.variants.filter((v) => !used.has(v.detail_id))}
            getOptionLabel={(v) => `${variantLabel(v)}${v.barcode ? ` · ${v.barcode}` : ''}`}
            onChange={(_, v) => v && addVariant(v)}
            value={null}
            inputValue={search}
            onInputChange={onSearch}
            // Chỉ xổ danh sách khi đã gõ chữ; bấm vào ô trống thì không xổ
            open={listOpen && search.trim() !== ''}
            onOpen={() => setListOpen(true)}
            onClose={() => setListOpen(false)}
            forcePopupIcon={false}
            noOptionsText="Không tìm thấy sản phẩm phù hợp."
            renderInput={(p) => (
              <TextField
                {...p}
                size="small"
                label="Thêm biến thể cần kiểm (tên, màu, size, mã vạch)"
                helperText={scanHint || undefined}
              />
            )}
          />
          <DataTable
            rows={lines.map((l) => ({ ...l, _key: l.key }))}
            empty="Chưa chọn biến thể nào."
            columns={[
              {
                key: 'label',
                label: 'Sản phẩm',
                render: (l) => <Typography variant="subtitle2">{l.label}</Typography>
              },
              {
                key: 'counted',
                label: 'Đếm từng kệ (trên máy → thực đếm)',
                render: (l) => (
                  <Stack spacing={0.75}>
                    {l.parts.map((p, i) => (
                      <Stack key={p.locationId ?? 'unshelved'} direction="row" spacing={1} sx={{ alignItems: 'center' }}>
                        <Typography variant="body2" sx={{ minWidth: 160 }}>
                          {p.label} · máy {number(p.system)}
                        </Typography>
                        <TextField
                          size="small"
                          type="number"
                          value={p.counted}
                          onChange={(e) => changePart(l.key, i, e.target.value)}
                          slotProps={{ htmlInput: { min: 0, step: 1, 'aria-label': `Thực đếm ${l.label} ${p.label}` } }}
                          sx={{ width: 90 }}
                        />
                      </Stack>
                    ))}
                  </Stack>
                )
              },
              { key: 'system', label: 'Tổng trên máy', align: 'right', render: (l) => number(l.system) },
              { key: 'total', label: 'Tổng đếm', align: 'right', render: (l) => (l.counted === '' ? '—' : number(l.counted)) },
              {
                key: 'diff',
                label: 'Chênh lệch',
                align: 'right',
                render: (l) =>
                  l.counted === '' ? (
                    '—'
                  ) : (
                    <Typography color={Number(l.counted) - l.system ? 'warning.main' : 'text.secondary'}>
                      {Number(l.counted) - l.system > 0 ? '+' : ''}
                      {number(Number(l.counted) - l.system)}
                    </Typography>
                  )
              },
              {
                key: 'reason',
                label: 'Lý do chênh lệch',
                render: (l) =>
                  l.counted !== '' && Number(l.counted) !== l.system ? (
                    <TextField
                      select
                      size="small"
                      value={countReasonsFor(l.counted, l.system, openLost(l)).includes(l.reason) ? l.reason : ''}
                      onChange={(e) => change(l.key, { reason: e.target.value })}
                      sx={{ minWidth: 200 }}
                      error={l.reason === 'FOUND' && Number(l.counted) - l.system > openLost(l)}
                      helperText={
                        l.reason === 'FOUND' && Number(l.counted) - l.system > openLost(l)
                          ? `Chỉ tìm lại được tối đa ${number(openLost(l))} cái. Phần dư còn lại phải lập phiếu nhập.`
                          : undefined
                      }
                      slotProps={{ select: { displayEmpty: true, inputProps: { 'aria-label': `Lý do ${l.label}` } } }}
                    >
                      <MenuItem value="">Chọn lý do</MenuItem>
                      {countReasonsFor(l.counted, l.system, openLost(l)).map((k) => (
                        <MenuItem key={k} value={k}>
                          {countReasonLabel[k]}
                          {k === 'FOUND' && ` (còn ${number(openLost(l))} cái đã báo mất)`}
                        </MenuItem>
                      ))}
                    </TextField>
                  ) : (
                    '—'
                  )
              },
              {
                key: 'note',
                label: 'Ghi chú',
                render: (l) => (
                  <TextField
                    size="small"
                    value={l.note}
                    onChange={(e) => change(l.key, { note: e.target.value })}
                    slotProps={{ htmlInput: { maxLength: 255 } }}
                  />
                )
              },
              {
                key: 'remove',
                label: '',
                render: (l) => (
                  <Button size="small" color="error" onClick={() => setLines((all) => all.filter((x) => x.key !== l.key))}>
                    Bỏ
                  </Button>
                )
              }
            ]}
          />
          {/* Hiện suốt khi còn dòng chọn "Quên lập phiếu"; đổi sang lý do khác thì mới ẩn */}
          {missingDocLines.length > 0 && (
            <Alert severity="error">
              Phiếu kiểm kê không sửa tồn các dòng này. Tồn sẽ đúng khi bạn lập phiếu còn thiếu:
              {missingDocLines.map((l) => {
                const diff = Number(l.counted) - l.system;
                return (
                  <div key={l.key}>
                    • {l.label}:{' '}
                    {diff > 0
                      ? `dư ${number(diff)} cái → lập phiếu nhập ${number(diff)} cái.`
                      : `thiếu ${number(-diff)} cái → lập đơn bán hoặc phiếu trả NCC ${number(-diff)} cái.`}
                  </div>
                );
              })}
            </Alert>
          )}
          <TextField
            label="Ghi chú phiếu"
            size="small"
            value={note}
            onChange={(e) => setNote(e.target.value)}
            slotProps={{ htmlInput: { maxLength: 255 } }}
          />
          {error && <Alert severity="error">{error}</Alert>}
        </Stack>
      </DialogContent>
      <DialogActions>
        <Typography sx={{ mr: 'auto', ml: 2 }} color={problems.length ? 'warning.main' : 'text.secondary'}>
          {problems.length ? `${problems.length} mặt hàng chưa đếm đủ các kệ hoặc chưa chọn lý do` : `${lines.length} mặt hàng`}
        </Typography>
        <Button disabled={busy} onClick={onClose}>
          Đóng
        </Button>
        {/* Chủ cửa hàng xác nhận thẳng, không cần nháp; nháp chỉ dành cho thành viên trước khi gửi xác nhận. */}
        {!owner && (
          <Button variant="outlined" disabled={busy || !lines.length || problems.length > 0} onClick={() => save()}>
            Lưu nháp
          </Button>
        )}
        {owner ? (
          <Button variant="contained" disabled={busy || !lines.length || problems.length > 0} onClick={() => save('confirm')}>
            Xác nhận kiểm kê
          </Button>
        ) : (
          (!count || count.status === 'DRAFT') && (
            <Button variant="contained" disabled={busy || !lines.length || problems.length > 0} onClick={() => save('submit')}>
              Gửi xác nhận
            </Button>
          )
        )}
      </DialogActions>
    </Dialog>
  );
}

function CountDetail({ id, onClose, onEdit }) {
  const { owner, account, run, busy } = useWarehouse();
  const { data: c, error } = useSWR(`/warehouse/counts/${id}`, api);
  const [ending, setEnding] = useState(null);
  const [result, setResult] = useState(null);
  const open = c && ['DRAFT', 'PENDING_CONFIRMATION'].includes(c.status);
  const mine = c && c.created_by === account.id;
  const stale = c?.lines?.some((l) => l.changed_since_count);
  return (
    <Dialog open onClose={onClose} fullWidth maxWidth="lg">
      <DialogTitle>
        {c ? `Phiếu kiểm kê ${c.code}` : 'Phiếu kiểm kê'} {c && <Status value={c.status} />}
      </DialogTitle>
      <DialogContent>
        {error ? (
          <Alert severity="error">{error.message}</Alert>
        ) : !c ? (
          <CircularProgress aria-label="Đang tải phiếu kiểm kê" />
        ) : (
          <Stack spacing={2}>
            <Typography color="text.secondary">
              Người lập: {c.creator_name} · Đếm lúc {when(c.counted_at)}
              {c.note && ` · ${c.note}`}
            </Typography>
            {c.confirmer_name && (
              <Typography color="text.secondary">
                {c.status === 'CONFIRMED' ? 'Xác nhận' : 'Xử lý'}: {c.confirmer_name} lúc {when(c.confirmed_at)}
              </Typography>
            )}
            {c.rejection_reason && <Alert severity="warning">Lý do: {c.rejection_reason}</Alert>}
            {open && stale && (
              <TimedAlert severity="warning">
                Có dòng đã phát sinh biến động sau lúc đếm (cột “Hiện tại”). Không thể xác nhận bằng số đếm cũ — mở “Sửa / đếm lại” để kiểm
                tra và lưu lại.
              </TimedAlert>
            )}
            {result?.warnings?.map((w) => (
              <Alert key={w} severity="warning">
                {w}
              </Alert>
            ))}
            <DataTable
              rows={c.lines.map((l) => ({ ...l, _key: l.count_item_id }))}
              columns={[
                {
                  key: 'name',
                  label: 'Sản phẩm',
                  render: (l) => (
                    <>
                      <Typography variant="subtitle2">
                        {l.product_name} · {l.color} · {l.size}
                      </Typography>
                      <Typography variant="caption" color="text.secondary">
                        {/* Mỗi dòng là một kệ của mặt hàng, hoặc phần chưa lên kệ */}
                        {l.location_label || 'Chưa lên kệ'}
                      </Typography>
                    </>
                  )
                },
                { key: 'system_quantity', label: 'Số lượng trên hệ thống lúc đếm', align: 'right', render: (l) => number(l.system_quantity) },
                { key: 'counted_quantity', label: 'Thực đếm', align: 'right', render: (l) => number(l.counted_quantity) },
                {
                  key: 'difference',
                  label: 'Chênh lệch',
                  align: 'right',
                  render: (l) => `${l.difference > 0 ? '+' : ''}${number(l.difference)}`
                },
                { key: 'reason_label', label: 'Lý do', render: (l) => l.reason_label || '—' },
                { key: 'note', label: 'Ghi chú', render: (l) => l.note || '—' },
                ...(open
                  ? [
                      {
                        key: 'current_quantity',
                        label: 'Hiện tại',
                        align: 'right',
                        render: (l) => (
                          <Typography color={l.changed_since_count ? 'error' : 'text.secondary'}>{number(l.current_quantity)}</Typography>
                        )
                      }
                    ]
                  : [])
              ]}
            />
            <Typography variant="subtitle1">Lịch sử phiếu</Typography>
            <DataTable
              rows={mergeHistory(c.history).map((h, i) => ({ ...h, _key: i }))}
              columns={[
                { key: 'performed_at', label: 'Thời gian', render: (h) => when(h.performed_at) },
                { key: 'action_type', label: 'Thao tác', render: (h) => historyNames[h.action_type] || h.action_type },
                { key: 'actor_name', label: 'Người thực hiện' },
                ...(c.history.some(hasReason)
                  ? [{ key: 'new_value', label: 'Lý do', render: (h) => (hasReason(h) ? h.new_value : '—') }]
                  : [])
              ]}
            />
          </Stack>
        )}
      </DialogContent>
      <DialogActions>
        {open && (owner || (mine && c.status === 'DRAFT')) && (
          <Button disabled={busy} onClick={() => onEdit(c)}>
            Sửa / đếm lại
          </Button>
        )}
        {open && (owner || mine) && (
          <Button color="error" disabled={busy} onClick={() => setEnding('cancel')}>
            Hủy phiếu
          </Button>
        )}
        {owner && c?.status === 'PENDING_CONFIRMATION' && (
          <Button color="error" disabled={busy} onClick={() => setEnding('reject')}>
            Từ chối
          </Button>
        )}
        {!owner && mine && c?.status === 'DRAFT' && (
          <Button
            variant="contained"
            disabled={busy}
            onClick={() =>
              run(() => api(`/warehouse/counts/${id}/submit`, { method: 'POST' }), 'Đã gửi phiếu kiểm kê chờ xác nhận.').catch(() => {})
            }
          >
            Gửi xác nhận
          </Button>
        )}
        {owner && open && (
          <Button
            variant="contained"
            disabled={busy || stale}
            onClick={() =>
              run(() => api(`/warehouse/counts/${id}/confirm`, { method: 'POST' }), 'Đã xác nhận kiểm kê, tồn đã cập nhật.')
                .then(setResult)
                .catch(() => {})
            }
          >
            {c?.status === 'PENDING_CONFIRMATION' ? 'Duyệt và cập nhật tồn' : 'Xác nhận kiểm kê'}
          </Button>
        )}
        <Button onClick={onClose}>Đóng</Button>
      </DialogActions>
      {ending && (
        <ActionDialog
          title={ending === 'reject' ? 'Từ chối phiếu kiểm kê' : 'Hủy phiếu kiểm kê'}
          text="Tồn kho không thay đổi."
          reason
          onClose={() => setEnding(null)}
          onConfirm={(reason) => run(() => api(`/warehouse/counts/${id}/${ending}`, { method: 'POST', body: { reason } }))}
        />
      )}
    </Dialog>
  );
}

export default function CountsPage() {
  const { owner, data: warehouse } = useWarehouse();
  const [params, setParams] = useSearchParams();
  const variant = Number(params.get('variant')) || null;
  const filtered = warehouse.variants.find((v) => v.detail_id === variant);
  const [status, setStatus] = useState('');
  const [form, setForm] = useState(() => (params.get('new') ? { variant } : null));
  const [detail, setDetail] = useState(() => (params.get('id') ? Number(params.get('id')) : null));
  const { data, error, isLoading, mutate } = useSWR(`/warehouse/counts${variant ? `?detail=${variant}` : ''}`, api);
  const rows = useMemo(() => (data || []).filter((c) => !status || c.status === status), [data, status]);
  return (
    <>
      <Title
        title="Kiểm kê"
        subtitle={
          owner
            ? 'Ghi số hệ thống, số thực đếm, chênh lệch và lý do. Chủ cửa hàng xác nhận trực tiếp hoặc duyệt phiếu thành viên gửi.'
            : 'Lập phiếu kiểm kê và gửi chủ cửa hàng xác nhận. Phiếu chưa xác nhận không làm thay đổi tồn.'
        }
        action={
          <Stack direction="row" spacing={1}>
            <Button variant="contained" onClick={() => setForm({ variant })}>
              Lập phiếu kiểm kê
            </Button>
          </Stack>
        }
      />
      <Metrics
        items={[
          ['Tổng số phiếu', (data || []).length, variant ? 'Có biến thể đang lọc' : 'Tất cả phiếu kiểm kê'],
          ['Nháp', (data || []).filter((c) => c.status === 'DRAFT').length, 'Chưa gửi / chưa xác nhận'],
          ['Chờ xác nhận', (data || []).filter((c) => c.status === 'PENDING_CONFIRMATION').length, 'Cần chủ cửa hàng duyệt'],
          ['Đã xác nhận', (data || []).filter((c) => c.status === 'CONFIRMED').length, 'Đã cập nhật tồn và lịch sử']
        ]}
      />
      <MainCard>
        <Stack direction={{ xs: 'column', sm: 'row' }} spacing={1.5} sx={{ mb: 2 }}>
          <TextField
            select
            size="small"
            value={status}
            onChange={(e) => setStatus(e.target.value)}
            sx={{ minWidth: 200 }}
            slotProps={{ select: { displayEmpty: true, inputProps: { 'aria-label': 'Trạng thái phiếu' } } }}
          >
            <MenuItem value="">Tất cả trạng thái</MenuItem>
            {['DRAFT', 'PENDING_CONFIRMATION', 'CONFIRMED', 'REJECTED', 'CANCELLED'].map((s) => (
              <MenuItem key={s} value={s}>
                <Status value={s} />
              </MenuItem>
            ))}
          </TextField>
          {variant && (
            <Button
              onClick={() => {
                const next = new URLSearchParams(params);
                next.delete('variant');
                setParams(next, { replace: true });
              }}
            >
              Bỏ lọc {filtered ? variantLabel(filtered) : 'sản phẩm'}
            </Button>
          )}
        </Stack>
        {error ? (
          <Alert severity="error" action={<Button onClick={() => mutate()}>Thử lại</Button>}>
            {error.message}
          </Alert>
        ) : isLoading ? (
          <CircularProgress aria-label="Đang tải phiếu kiểm kê" />
        ) : (
          <DataTable
            rows={rows.map((c) => ({ ...c, _key: c.count_id }))}
            empty="Chưa có phiếu kiểm kê."
            onRow={(c) => setDetail(c.count_id)}
            columns={[
              { key: 'code', label: 'Mã phiếu', render: (c) => countCode(c.count_id) },
              { key: 'counted_at', label: 'Ngày đếm', render: (c) => when(c.counted_at) },
              { key: 'creator_name', label: 'Người đếm' },
              { key: 'line_count', label: 'Số mặt hàng đã đếm', align: 'right', render: (c) => number(c.line_count) },
              { key: 'diff_lines', label: 'Số mặt hàng bị lệch', align: 'right', render: (c) => number(c.diff_lines) },
              {
                key: 'net_difference',
                label: 'So với số lượng trên hệ thống',
                // Nói bằng lời: đếm được nhiều hơn / ít hơn số máy đang ghi bao nhiêu sản phẩm
                render: (c) =>
                  c.net_difference > 0
                    ? `Dư ${number(c.net_difference)} sản phẩm`
                    : c.net_difference < 0
                      ? `Thiếu ${number(-c.net_difference)} sản phẩm`
                      : 'Khớp'
              },
              { key: 'status', label: 'Trạng thái', render: (c) => <Status value={c.status} /> },
              { key: 'confirmer_name', label: 'Người duyệt', render: (c) => c.confirmer_name || '—' }
            ]}
          />
        )}
      </MainCard>
      {form && (
        <CountForm
          count={form.count}
          initialVariant={form.variant}
          onClose={() => setForm(null)}
          onSaved={(id) => {
            setForm(null);
            mutate();
            setDetail(id);
          }}
        />
      )}
      {detail && (
        <CountDetail
          id={detail}
          onClose={() => (setDetail(null), mutate())}
          onEdit={(c) => {
            setDetail(null);
            setForm({ count: c });
          }}
        />
      )}
    </>
  );
}
