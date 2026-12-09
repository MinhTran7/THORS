import { useEffect, useState } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import { Alert, Box, Button, Chip, IconButton, Stack, TextField, Typography } from '@mui/material';
import CloseOutlined from '@ant-design/icons/CloseOutlined';
import MainCard from 'components/MainCard';
import { api } from 'services/http';
import { useWarehouse } from './WarehouseContext';
import { active } from './components';
import { docCode, locationLabel, number, variantLabel } from './model';

/** Thông tin bước xác nhận (lý do thiếu, cách xử lý thừa) giữ tạm khi chuyển từ phiếu nhập sang sơ đồ kho. */
export const pendingReceiveKey = (id) => `thorsReceive:${id}`;

/** Tầng nhận thêm hàng được: tầng và kệ đang hoạt động, tầng còn chỗ. */
export const canHold = (data, t) =>
  Boolean(t) && active(t.is_active) && t.status === 'AVAILABLE' && data.racks.some((r) => r.rack_id === t.rack_id && active(r.is_active));

/** Hàng sẽ vào kho của phiếu: mỗi màu/size một dòng, số = số đã quét. */
export const receiveLines = (doc) =>
  (doc?.items || []).filter((i) => Number(i.scanned_quantity || 0) > 0).map((i) => ({ ...i, need: Number(i.scanned_quantity) }));

/**
 * Bước cất hàng khi xác nhận nhập kho, hiện trên trang sơ đồ kho (?receive=<mã phiếu>).
 * Chọn một màu/size rồi bấm vào tầng trên sơ đồ để chọn kệ, rồi ghi số chiếc để ở từng kệ.
 * Tổng số các kệ phải bằng số nhập kho của màu/size đó.
 * Chủ cửa hàng bấm "Xác nhận nhập kho" thì tồn tăng và hàng lên kệ cùng lúc.
 * Người nhà bấm "Gửi chủ xác nhận": kho chưa đổi; chủ cửa hàng mở lại bước này thấy sẵn các kệ người nhà đã chọn,
 * bấm xác nhận thì hàng mới vào kệ và tồn mới tăng.
 */
export default function ReceivePlacement({ doc, places, setPlaces, current, setCurrent, hint }) {
  const { data, owner, reload } = useWarehouse();
  const navigate = useNavigate();
  const [error, setError] = useState('');
  const [saving, setSaving] = useState(false);
  const back = `/warehouse/receipts?id=${doc?.receipt_id}`;
  const request = doc?.receive_request || null;

  // Chủ cửa hàng mở phiếu người nhà đã gửi: điền sẵn các kệ người nhà đã chọn (vẫn sửa được)
  useEffect(() => {
    if (!owner || !request || Object.keys(places).length > 0) return;
    const next = {};
    for (const p of request.places || []) {
      next[p.detailId] = [...(next[p.detailId] || []), { shelfId: p.shelfId, quantity: Number(p.quantity || 0) }];
    }
    setPlaces(next);
    // chỉ điền một lần khi mở phiếu
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [owner, request]);

  // Danh sách phiếu đang tải: chưa hiện gì
  if (!doc) return null;
  if (doc.status !== 'APPROVED')
    return (
      <Alert severity="info" sx={{ mb: 2 }} action={<Button component={Link} to={back}>Về phiếu nhập</Button>}>
        Phiếu này không còn ở bước nhập kho.
      </Alert>
    );

  const lines = receiveLines(doc);
  const placedOf = (detail) => (places[detail] || []).reduce((sum, r) => sum + Number(r.quantity || 0), 0);
  const lineOk = (i) => placedOf(i.detail_id) === i.need && (places[i.detail_id] || []).every((r) => Number(r.quantity) > 0);
  const ready = lines.every(lineOk);
  const remove = (detail, shelfId) => setPlaces((m) => ({ ...m, [detail]: (m[detail] || []).filter((r) => r.shelfId !== shelfId) }));
  const setQuantity = (detail, shelfId, value) =>
    setPlaces((m) => ({
      ...m,
      [detail]: (m[detail] || []).map((r) => (r.shelfId === shelfId ? { ...r, quantity: value === '' ? '' : Math.max(0, Math.floor(Number(value) || 0)) } : r))
    }));

  const confirm = async () => {
    setSaving(true);
    setError('');
    try {
      let pending = null;
      try {
        pending = JSON.parse(sessionStorage.getItem(pendingReceiveKey(doc.receipt_id)) || 'null');
      } catch {
        pending = null;
      }
      // Chủ cửa hàng xác nhận yêu cầu người nhà gửi: dùng lý do / cách xử lý hàng thừa người nhà đã chọn
      if (!pending) pending = owner && request ? { reason: request.reason, surplus: request.surplus } : {};
      await api(`/warehouse/documents/${doc.receipt_id}/receive`, {
        method: 'POST',
        body: {
          reason: pending.reason || null,
          surplus: pending.surplus || null,
          lost: Boolean(pending.lost),
          places: Object.entries(places).flatMap(([detailId, rows]) =>
            rows.filter((r) => Number(r.quantity) > 0).map((r) => ({ detailId: Number(detailId), shelfId: r.shelfId, quantity: Number(r.quantity) }))
          )
        }
      });
      try {
        sessionStorage.removeItem(pendingReceiveKey(doc.receipt_id));
      } catch {
        // không lưu được cũng không sao
      }
      await reload();
      navigate(back, { replace: true });
    } catch (e) {
      setError(e.message);
    } finally {
      setSaving(false);
    }
  };

  return (
    <MainCard
      title={`Cất hàng phiếu ${docCode(doc)} lên kệ`}
      sx={{ mb: 2.5, border: '2px solid', borderColor: 'primary.main' }}
      secondary={
        <Stack direction="row" spacing={1}>
          <Button variant="outlined" component={Link} to={back} disabled={saving}>
            Quay lại phiếu
          </Button>
          <Button variant="contained" disabled={!ready || saving} onClick={confirm}>
            {saving ? 'Đang lưu…' : owner ? 'Xác nhận nhập kho' : 'Gửi chủ xác nhận'}
          </Button>
        </Stack>
      }
    >
      <Stack spacing={1.5}>
        <Typography color="text.secondary">
          Chọn một màu/size bên dưới rồi bấm vào tầng trên sơ đồ để chọn kệ cất hàng. Để ở nhiều kệ thì bấm nhiều tầng và ghi số
          chiếc ở từng kệ; tổng các kệ phải bằng số nhập.
          {owner
            ? ' Mọi dòng đã xếp đủ thì bấm "Xác nhận nhập kho": tồn kho tăng và hàng lên kệ cùng lúc.'
            : ' Mọi dòng đã xếp đủ thì bấm "Gửi chủ xác nhận". Tồn kho và kệ chỉ thay đổi khi chủ cửa hàng xác nhận.'}
        </Typography>
        {owner && request && (
          <Alert severity="info">
            {request.requester_name || 'Người nhà'} đã xếp kệ và gửi lúc {new Date(request.requested_at).toLocaleString('vi-VN')}.
            Các kệ đã được điền sẵn bên dưới; kiểm tra rồi bấm "Xác nhận nhập kho".
          </Alert>
        )}
        {!owner && request && (
          <Alert severity="info">
            Bạn đã gửi chủ cửa hàng xác nhận. Gửi lại thì chủ cửa hàng sẽ thấy các kệ mới nhất bạn chọn.
          </Alert>
        )}
        {hint && <Alert severity="warning">{hint}</Alert>}
        {error && <Alert severity="error">{error}</Alert>}
        {lines.map((i) => {
          const placed = placedOf(i.detail_id);
          const done = lineOk(i);
          const chosen = current === i.detail_id;
          return (
            <Box
              key={i.detail_id}
              onClick={() => setCurrent(i.detail_id)}
              sx={{
                p: 1.5,
                borderRadius: 1,
                cursor: 'pointer',
                border: chosen ? '2px solid' : '1px solid',
                borderColor: chosen ? 'primary.main' : done ? 'success.light' : 'warning.light',
                bgcolor: chosen ? 'primary.lighter' : 'background.paper'
              }}
            >
              <Stack direction="row" spacing={1} sx={{ alignItems: 'center', flexWrap: 'wrap', gap: 1 }}>
                <Typography sx={{ fontWeight: 600 }}>
                  {variantLabel(i)} · nhập {number(i.need)}
                </Typography>
                <Chip
                  size="small"
                  variant="outlined"
                  color={done ? 'success' : 'warning'}
                  label={
                    done
                      ? 'Đã xếp đủ'
                      : placed === 0
                        ? 'Chưa chọn kệ'
                        : placed < i.need
                          ? `Còn ${number(i.need - placed)} chiếc chưa xếp`
                          : `Xếp thừa ${number(placed - i.need)} chiếc`
                  }
                />
                {chosen && (
                  <Typography variant="caption" color="primary">
                    Bấm vào tầng trên sơ đồ để chọn kệ cất màu/size này
                  </Typography>
                )}
              </Stack>
              {(places[i.detail_id] || []).length > 0 && (
                <Stack direction="row" spacing={1} sx={{ mt: 1, flexWrap: 'wrap', gap: 1 }} onClick={(e) => e.stopPropagation()}>
                  {(places[i.detail_id] || []).map((r) => (
                    <Stack
                      key={r.shelfId}
                      direction="row"
                      spacing={0.5}
                      sx={{ alignItems: 'center', border: '1px solid', borderColor: 'divider', borderRadius: 1, pl: 1 }}
                    >
                      <Typography variant="body2">{locationLabel(data, r.shelfId)}</Typography>
                      <TextField
                        size="small"
                        type="number"
                        value={r.quantity}
                        onChange={(e) => setQuantity(i.detail_id, r.shelfId, e.target.value)}
                        slotProps={{ htmlInput: { min: 1, 'aria-label': 'Số chiếc ở kệ này' } }}
                        sx={{ width: 90 }}
                      />
                      <Typography variant="body2" color="text.secondary">
                        chiếc
                      </Typography>
                      <IconButton size="small" aria-label="Bỏ kệ này" onClick={() => remove(i.detail_id, r.shelfId)}>
                        <CloseOutlined />
                      </IconButton>
                    </Stack>
                  ))}
                </Stack>
              )}
            </Box>
          );
        })}
      </Stack>
    </MainCard>
  );
}
