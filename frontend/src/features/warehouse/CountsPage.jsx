/**
 * Trang KIỂM KÊ (/warehouse/counts): danh sách phiếu kiểm kê, lập / sửa phiếu, xem chi tiết.
 * Mỗi dòng ghi tồn hệ thống và số đếm được theo màu/size; dòng lệch phải chọn lý do.
 * Thành viên gia đình gửi phiếu cho chủ cửa hàng; chủ cửa hàng xác nhận thì tồn được đặt bằng số đếm.
 */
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
  Tab,
  Tabs,
  TextField,
  Typography
} from '@mui/material';
import FlashAlert, { TimedAlert } from 'components/FlashAlert';
import useSWR from 'swr';
import MainCard from 'components/MainCard';
import { api } from 'services/http';
import { useWarehouse } from './WarehouseContext';
import { ActionDialog, DataTable, Metrics, Status, StatusTabs, Title, useAutoHide, ERROR_MS } from './components';
import {
  countCode,
  countReasonLabel,
  countReasonsFor,
  countStatusLabel,
  countStatusValue,
  countTab,
  locationLabel,
  number,
  variantLabel,
  when
} from './model';

const historyNames = {
  COUNT_CREATE: 'Lập phiếu',
  COUNT_EDIT: 'Sửa / lưu lại (cập nhật số hệ thống)',
  COUNT_SUBMIT: 'Gửi chủ cửa hàng',
  COUNT_CONFIRM: 'Xác nhận, cập nhật tồn',
  COUNT_REJECT: 'Từ chối',
  COUNT_CANCEL: 'Hủy phiếu',
  // Hiển thị gộp (không có trong audit_log): chủ cửa hàng lưu rồi xác nhận ngay trong một lần bấm
  COUNT_CREATE_CONFIRM: 'Lập và xác nhận, cập nhật tồn',
  COUNT_EDIT_CONFIRM: 'Sửa và xác nhận, cập nhật tồn'
};
// Chỉ hủy / từ chối mới có thông tin riêng (lý do); các thao tác khác chỉ ghi lại mã phiếu nên không hiện.
const hasReason = (h) => (h.action_type === 'COUNT_REJECT' || h.action_type === 'COUNT_CANCEL') && Boolean(h.new_value);
/**
 * Lưu (lập / sửa) rồi xác nhận liền sau, cùng một người → gộp thành một dòng lịch sử.
 * Chủ cửa hàng bấm "Xác nhận kiểm kê" ngay trong form thì lưu + xác nhận là một lần bấm.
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

/** Các kệ đang có màu/size này (chỉ để biết đi đếm ở đâu, không ghi số theo kệ). */
const placesOf = (data, detailId) =>
  data.locations
    .filter((l) => l.detail_id === detailId && Number(l.quantity) > 0)
    .map((l) => locationLabel(data, l.shelf_level_id))
    .join(', ') || 'Chưa xếp kệ';

/** Kho không đếm số lượng theo kệ: mỗi màu/size một dòng, số trên máy = tổng tồn. */
function linesFor(data, variant) {
  return [
    {
      key: String(variant.detail_id),
      detailId: variant.detail_id,
      label: variantLabel(variant),
      place: placesOf(data, variant.detail_id),
      system: Number(variant.stock_quantity),
      counted: '',
      reason: '',
      note: ''
    }
  ];
}

/**
 * Hộp thoại LẬP / SỬA PHIẾU KIỂM KÊ: thêm màu/size (tìm hoặc quét mã), nhập số đếm, chọn lý do cho dòng lệch,
 * rồi lưu nháp / gửi (người nhà) / xác nhận (chủ cửa hàng).
 *
 * @param count          phiếu đang sửa (trống = lập mới)
 * @param initialVariant màu/size thêm sẵn khi mở từ trang tồn kho
 * @param onClose        đóng hộp thoại
 * @param onSaved        gọi sau khi lưu, kèm id phiếu
 */
function CountForm({ count, initialVariant, onClose, onSaved }) {
  const { data, owner, run, busy } = useWarehouse();
  const [requestKey] = useState(() => crypto.randomUUID());
  const [note, setNote] = useState(count?.note || '');
  const [lines, setLines] = useState(() => {
    if (count) {
      // Mỗi màu/size một dòng. Phiếu cũ còn tách theo kệ thì gộp lại, cộng số đếm của các kệ.
      const merged = new Map();
      for (const l of count.lines) {
        const old = merged.get(l.detail_id);
        if (old) {
          old.counted = String(Number(old.counted) + Number(l.counted_quantity));
          continue;
        }
        merged.set(l.detail_id, {
          key: String(l.detail_id),
          detailId: l.detail_id,
          label: `${l.product_name} · ${l.color} · ${l.size}`,
          place: placesOf(data, l.detail_id),
          system: Number(l.current_quantity ?? l.system_quantity),
          counted: String(l.counted_quantity),
          reason: l.reason_code || '',
          note: l.note || ''
        });
      }
      // Lý do không hợp chiều lệch thì bỏ chọn để chọn lại (số đã báo mất chưa biết lúc này nên tạm cho phép "tìm lại")
      return [...merged.values()].map((l) =>
        countReasonsFor(l.counted, l.system, Infinity).includes(l.reason) ? l : { ...l, reason: '' }
      );
    }
    const v = data.variants.find((x) => x.detail_id === initialVariant);
    return v ? linesFor(data, v) : [];
  });
  const [error, setError] = useState('');
  useAutoHide(error, () => setError(''), ERROR_MS); // báo lỗi tự ẩn sau 6 giây
  // Số hàng đã báo mất (ở phiếu kiểm kê đã xác nhận hoặc mất lúc nhập kho) mà chưa tìm lại, theo màu/size
  const { data: recoverable } = useSWR('/warehouse/counts/recoverable', api);
  /** Số hàng đã báo mất mà chưa tìm lại của màu/size (giới hạn cho lý do "Tìm lại hàng đã báo mất"). */
  const openLost = (l) => Number(recoverable?.[l.detailId] || 0);
  // Đổi số đếm thì lý do phải hợp chiều lệch: chỉ còn một lý do thì tự chọn sẵn,
  // lý do đang chọn không còn hợp thì bỏ chọn.
  const fitReason = (l) => {
    const allowed = countReasonsFor(l.counted, l.system, openLost(l));
    if (l.counted === '' || Number(l.counted) === l.system) return l;
    if (allowed.length === 1) return { ...l, reason: allowed[0] };
    return allowed.includes(l.reason) ? l : { ...l, reason: '' };
  };
  /** Sửa một dòng đếm rồi chỉnh lại lý do cho hợp với chiều lệch mới. */
  const change = (key, patch) => setLines((all) => all.map((l) => (l.key === key ? fitReason({ ...l, ...patch }) : l)));
  const problems = lines.filter(
    (l) =>
      l.counted === '' ||
      Number(l.counted) < 0 ||
      !Number.isInteger(Number(l.counted)) ||
      (Number(l.counted) !== l.system && !l.reason) ||
      // Tìm lại không được nhiều hơn số đã báo mất mà chưa tìm lại
      (l.reason === 'FOUND' && Number(l.counted) - l.system > openLost(l))
  );
  const payload = {
    note,
    requestKey: count ? undefined : requestKey,
    lines: lines.map((l) => ({
      detailId: l.detailId,
      counted: Number(l.counted),
      reason: Number(l.counted) !== l.system ? l.reason : null,
      note: l.note || null
    }))
  };
  /**
   * Lưu phiếu (tạo hoặc sửa), rồi tùy nút bấm: gửi cho chủ cửa hàng (submit) hoặc xác nhận (confirm).
   *
   * @param next '' (chỉ lưu nháp), 'submit' hoặc 'confirm'
   */
  const save = async (next) => {
    setError('');
    try {
      const saved = await run(() =>
        count
          ? api(`/warehouse/counts/${count.count_id}`, { method: 'PUT', body: payload })
          : api('/warehouse/counts', { method: 'POST', body: payload })
      );
      if (next === 'submit')
        await run(() => api(`/warehouse/counts/${saved.count_id}/submit`, { method: 'POST' }), 'Đã gửi phiếu kiểm kê cho chủ cửa hàng.');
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
  /** Thêm một màu/size vào phiếu (đã có thì báo, không thêm trùng). */
  const addVariant = (v) => {
    setSearch('');
    if (used.has(v.detail_id)) return setScanHint(`${variantLabel(v)} đã có trong phiếu.`);
    setScanHint('');
    // Kiểm tra trùng ngay trong lúc cập nhật, phòng hai lần thêm liên tiếp trước khi giao diện kịp vẽ lại
    setLines((all) => (all.some((l) => l.detailId === v.detail_id) ? all : [...all, ...linesFor(data, v)]));
  };
  /**
   * Ô tìm thay đổi: chỉ khi người dùng gõ / quét; chữ kết thúc bằng đúng một mã vạch thì thêm luôn màu/size đó.
   */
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
            Mỗi màu/size một dòng: đếm tổng số đang có trong kho. Lệch so với máy thì chọn lý do. Tồn kho chỉ thay đổi khi phiếu được xác
            nhận.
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
              <TextField {...p} size="small" label="Thêm biến thể cần kiểm (tên, màu, size, mã vạch)" helperText={scanHint || undefined} />
            )}
          />
          <DataTable
            rows={lines.map((l) => ({ ...l, _key: l.key }))}
            empty="Chưa chọn biến thể nào."
            columns={[
              {
                key: 'label',
                label: 'Sản phẩm',
                render: (l) => (
                  <>
                    <Typography variant="subtitle2">{l.label}</Typography>
                    <Typography variant="caption" color="text.secondary">
                      Ở kệ: {l.place}
                    </Typography>
                  </>
                )
              },
              { key: 'system', label: 'Số lượng trên hệ thống', align: 'right', render: (l) => number(l.system) },
              {
                key: 'counted',
                label: 'Thực đếm',
                render: (l) => (
                  <TextField
                    size="small"
                    type="number"
                    value={l.counted}
                    onChange={(e) => change(l.key, { counted: e.target.value })}
                    slotProps={{ htmlInput: { min: 0, step: 1, 'aria-label': `Thực đếm ${l.label}` } }}
                    sx={{ width: 100 }}
                  />
                )
              },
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
                          ? `Chỉ tìm lại được tối đa ${number(openLost(l))} cái. Nếu dư nhiều hơn, chọn “Thừa chưa rõ nguồn gốc”.`
                          : undefined
                      }
                      slotProps={{
                        select: {
                          displayEmpty: true,
                          // Ô trống hiện chữ gợi ý mờ "Chọn lý do" (không phải một lựa chọn trong danh sách)
                          renderValue: (v) =>
                            v ? (
                              countReasonLabel[v]
                            ) : (
                              <Typography component="span" color="text.disabled">
                                Chọn lý do
                              </Typography>
                            ),
                          inputProps: { 'aria-label': `Lý do ${l.label}` }
                        }
                      }}
                    >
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
          {problems.length ? `${problems.length} mặt hàng chưa nhập số đếm hoặc chưa chọn lý do` : `${lines.length} mặt hàng`}
        </Typography>
        <Button disabled={busy} onClick={onClose}>
          Đóng
        </Button>
        {/* Ai cũng lưu nháp được (đếm dở, làm tiếp sau). Chủ cửa hàng sửa phiếu đang chờ xác nhận thì không hiện,
            vì lưu lại không đưa phiếu đó về nháp. */}
        {(!owner || !count || count.status === 'DRAFT') && (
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
              Gửi chủ cửa hàng
            </Button>
          )
        )}
      </DialogActions>
    </Dialog>
  );
}

/**
 * Dòng "Thiếu chứng từ" của phiếu đã xác nhận: đã lập chứng từ bù chưa (backend đối chiếu thẻ kho từ lúc đếm:
 * dư → phiếu nhập, thiếu → đơn bán / phiếu trả NCC).
 */
function DocumentFollowUp({ line: l }) {
  const surplus = l.difference > 0;
  const kind = surplus ? 'phiếu nhập' : 'đơn bán / phiếu trả NCC';
  const codes = (l.document_codes || []).join(', ');
  const text =
    l.document_status === 'DONE'
      ? `Đã lập ${kind}: ${codes}`
      : l.document_status === 'PARTIAL'
        ? `Mới lập ${number(l.document_done)}/${number(l.document_needed)} cái: ${codes}`
        : `Chưa lập ${kind} (cần ${number(l.document_needed)} cái)`;
  return (
    <Typography
      variant="caption"
      color={l.document_status === 'DONE' ? 'success.main' : 'warning.main'}
      sx={{ display: 'block', whiteSpace: 'normal' }}
    >
      {text}
    </Typography>
  );
}

/**
 * Hộp thoại CHI TIẾT PHIẾU KIỂM KÊ: các dòng đếm, chênh lệch, lý do; nút sửa / gửi / xác nhận / hủy
 * theo vai trò và trạng thái. Báo khi tồn đã đổi sau lúc đếm (cần lưu lại phiếu để lấy số mới).
 *
 * @param id      id phiếu
 * @param onClose đóng hộp thoại
 * @param onEdit  mở form sửa
 */
function CountDetail({ id, onClose, onEdit }) {
  const { owner, account, run, busy } = useWarehouse();
  const { data: c, error } = useSWR(`/warehouse/counts/${id}`, api);
  const [ending, setEnding] = useState(null);
  const [result, setResult] = useState(null);
  // Hai trang trong cùng phiếu như phiếu nhập / trả NCC: thông tin phiếu và lịch sử
  const [view, setView] = useState('info');
  const open = c && ['DRAFT', 'PENDING_CONFIRMATION'].includes(c.status);
  const mine = c && c.created_by === account.id;
  const stale = c?.lines?.some((l) => l.changed_since_count);
  return (
    <Dialog open onClose={onClose} fullWidth maxWidth="lg">
      <DialogTitle>
        {c ? `Phiếu kiểm kê ${c.code}` : 'Phiếu kiểm kê'} {c && <Status value={countStatusValue(c)} label={countStatusLabel(c, owner)} />}
      </DialogTitle>
      <Tabs value={view} onChange={(e, v) => setView(v)} sx={{ px: 3, borderBottom: 1, borderColor: 'divider' }}>
        <Tab value="info" label="Thông tin phiếu" />
        <Tab value="history" label="Lịch sử" />
      </Tabs>
      <DialogContent>
        {error ? (
          <Alert severity="error">{error.message}</Alert>
        ) : !c ? (
          <CircularProgress aria-label="Đang tải phiếu kiểm kê" />
        ) : view === 'history' ? (
          <Stack spacing={2} sx={{ pt: 1 }}>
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
        ) : (
          <Stack spacing={2} sx={{ pt: 1 }}>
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
                    <Typography variant="subtitle2">
                      {l.product_name} · {l.color} · {l.size}
                    </Typography>
                  )
                },
                {
                  key: 'system_quantity',
                  label: 'Số lượng trên hệ thống lúc đếm',
                  align: 'right',
                  render: (l) => number(l.system_quantity)
                },
                { key: 'counted_quantity', label: 'Thực đếm', align: 'right', render: (l) => number(l.counted_quantity) },
                {
                  key: 'difference',
                  label: 'Chênh lệch',
                  align: 'right',
                  render: (l) => `${l.difference > 0 ? '+' : ''}${number(l.difference)}`
                },
                {
                  key: 'reason_label',
                  label: 'Lý do',
                  render: (l) => (
                    <>
                      {l.reason_label || '—'}
                      {l.document_status && <DocumentFollowUp line={l} />}
                    </>
                  )
                },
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
        {!owner && mine && c?.status === 'DRAFT' && (
          <Button
            variant="contained"
            disabled={busy}
            onClick={() =>
              run(() => api(`/warehouse/counts/${id}/submit`, { method: 'POST' }), 'Đã gửi phiếu kiểm kê cho chủ cửa hàng.').catch(() => {})
            }
          >
            Gửi chủ cửa hàng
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
          title="Hủy phiếu kiểm kê"
          text={`Hủy phiếu ${c?.code || ''}? Tồn kho không thay đổi.`}
          onClose={() => setEnding(null)}
          onConfirm={() => run(() => api(`/warehouse/counts/${id}/cancel`, { method: 'POST', body: {} }))}
        />
      )}
    </Dialog>
  );
}

/**
 * Trang danh sách phiếu kiểm kê: tab trạng thái, bảng phiếu, nút lập phiếu; lọc theo màu/size khi URL có ?variant=.
 */
export default function CountsPage() {
  const { owner, data: warehouse } = useWarehouse();
  const [params, setParams] = useSearchParams();
  const variant = Number(params.get('variant')) || null;
  const filtered = warehouse.variants.find((v) => v.detail_id === variant);
  const [status, setStatus] = useState('');
  const [form, setForm] = useState(() => (params.get('new') ? { variant } : null));
  const [detail, setDetail] = useState(() => (params.get('id') ? Number(params.get('id')) : null));
  const { data, error, isLoading, mutate } = useSWR(`/warehouse/counts${variant ? `?detail=${variant}` : ''}`, api);
  const rows = useMemo(() => (data || []).filter((c) => !status || countTab(c) === status), [data, status]);
  return (
    <>
      <Title
        title="Kiểm kê"
        back={{ to: '/warehouse/inventory', label: 'Quay lại Tồn kho' }}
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
      {/* Thanh trạng thái dạng tab ngang, giống trang Nhập hàng: phiếu đã gửi vẫn ở tab Nháp, không có tab Chờ xác nhận / Từ chối */}
      <StatusTabs
        value={status}
        onChange={setStatus}
        tabs={[
          ['ALL', 'Tất cả', (data || []).length],
          ...[
            ['DRAFT', 'Nháp'],
            ['CONFIRMED', 'Đã xác nhận'],
            ['CANCELLED', 'Đã hủy']
          ].map(([s, label]) => [s, label, (data || []).filter((c) => countTab(c) === s).length])
        ]}
      />
      <MainCard>
        <Stack direction={{ xs: 'column', sm: 'row' }} spacing={1.5} sx={{ mb: variant ? 2 : 0 }}>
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
              { key: 'creator_name', label: 'Người lập phiếu' },
              { key: 'line_count', label: 'Số mặt hàng đã đếm', align: 'center', render: (c) => number(c.line_count) },
              { key: 'diff_lines', label: 'Số mặt hàng bị lệch', align: 'center', render: (c) => number(c.diff_lines) },
              {
                key: 'status',
                label: 'Trạng thái',
                render: (c) => <Status value={countStatusValue(c)} label={countStatusLabel(c, owner)} />
              }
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
