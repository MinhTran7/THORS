import { useState } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import { Alert, Box, Button, Chip, Stack, Typography } from '@mui/material';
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
 * Chọn một màu/size rồi bấm vào tầng trên sơ đồ để chọn kệ; mỗi màu/size cần ít nhất một kệ.
 * Kho không đếm số lượng theo vị trí nên không chia số cho từng kệ.
 * Bấm "Xác nhận nhập kho" thì tồn tăng và hàng lên kệ cùng lúc.
 */
export default function ReceivePlacement({ doc, places, setPlaces, current, setCurrent, hint }) {
  const { data, owner, reload } = useWarehouse();
  const navigate = useNavigate();
  const [error, setError] = useState('');
  const [saving, setSaving] = useState(false);
  const back = `/warehouse/receipts?id=${doc?.receipt_id}`;

  // Danh sách phiếu đang tải: chưa hiện gì
  if (!doc) return null;
  if (doc.status !== 'APPROVED')
    return (
      <Alert severity="info" sx={{ mb: 2 }} action={<Button component={Link} to={back}>Về phiếu nhập</Button>}>
        Phiếu này không còn ở bước nhập kho.
      </Alert>
    );

  const lines = receiveLines(doc);
  const shelvesOf = (detail) => (places[detail] || []).length;
  const ready = lines.every((i) => shelvesOf(i.detail_id) > 0);
  const remove = (detail, shelfId) => setPlaces((m) => ({ ...m, [detail]: (m[detail] || []).filter((r) => r.shelfId !== shelfId) }));

  const confirm = async () => {
    setSaving(true);
    setError('');
    try {
      let pending = {};
      try {
        pending = JSON.parse(sessionStorage.getItem(pendingReceiveKey(doc.receipt_id)) || '{}');
      } catch {
        pending = {};
      }
      await api(`/warehouse/documents/${doc.receipt_id}/receive`, {
        method: 'POST',
        body: {
          reason: pending.reason || null,
          surplus: pending.surplus || null,
          lost: Boolean(pending.lost),
          places: Object.entries(places).flatMap(([detailId, rows]) =>
            rows.map((r) => ({ detailId: Number(detailId), shelfId: r.shelfId, quantity: 1 }))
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
            {saving ? 'Đang lưu…' : 'Xác nhận nhập kho'}
          </Button>
        </Stack>
      }
    >
      <Stack spacing={1.5}>
        <Typography color="text.secondary">
          Chọn một màu/size bên dưới rồi bấm vào tầng trên sơ đồ để chọn kệ cất hàng (để ở nhiều kệ thì bấm nhiều tầng). Mọi dòng
          đã có kệ thì bấm "Xác nhận nhập kho": tồn kho tăng và hàng lên kệ cùng lúc.
          {owner ? '' : ' Vị trí sẽ được cập nhật khi chủ cửa hàng xác nhận.'}
        </Typography>
        {hint && <Alert severity="warning">{hint}</Alert>}
        {error && <Alert severity="error">{error}</Alert>}
        {lines.map((i) => {
          const done = shelvesOf(i.detail_id) > 0;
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
                  label={done ? 'Đã chọn kệ' : 'Chưa chọn kệ'}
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
                    <Chip key={r.shelfId} label={locationLabel(data, r.shelfId)} onDelete={() => remove(i.detail_id, r.shelfId)} />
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
