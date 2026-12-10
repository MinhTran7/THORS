import { useEffect, useState } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import { Alert, Box, Button, Chip, IconButton, Stack, TextField, Typography } from '@mui/material';
import CloseOutlined from '@ant-design/icons/CloseOutlined';
import MainCard from 'components/MainCard';
import { api } from 'services/http';
import { useWarehouse } from './WarehouseContext';
import { active } from './components';
import { docCode, locationLabel, number } from './model';

/** Thông tin bước xác nhận (lý do thiếu, cách xử lý thừa) giữ tạm khi chuyển từ phiếu nhập sang sơ đồ kho. */
export const pendingReceiveKey = (id) => `thorsReceive:${id}`;

/** Tầng nhận thêm hàng được: tầng và kệ đang hoạt động, tầng còn chỗ. */
export const canHold = (data, t) =>
  Boolean(t) && active(t.is_active) && t.status === 'AVAILABLE' && data.racks.some((r) => r.rack_id === t.rack_id && active(r.is_active));

/** Khu tạm: "kệ" mang khu vực "Kho tạm" (sàn kho, phòng sau…), luôn nhận hàng khi kho đầy. */
export const TEMP_ZONE = 'Kho tạm';
export const isTempRack = (r) => r?.zone === TEMP_ZONE;

/** Cửa hàng: "kệ" mang khu vực "Cửa hàng" (hàng đang bày bán), mỗi kho một khu; bán tại quầy lấy hàng ở đây trước. */
export const SHOP_ZONE = 'Cửa hàng';
export const isShopRack = (r) => r?.zone === SHOP_ZONE;

/** Hàng sẽ vào kho của phiếu: mỗi màu/size một dòng, số = số đã quét. */
export const receiveLines = (doc) =>
  (doc?.items || []).filter((i) => Number(i.scanned_quantity || 0) > 0).map((i) => ({ ...i, need: Number(i.scanned_quantity) }));

/**
 * Bước cất hàng khi xác nhận nhập kho, hiện trên trang sơ đồ kho (?receive=<mã phiếu>).
 * Chọn một màu/size rồi bấm vào tầng trên sơ đồ để chọn kệ, rồi ghi số chiếc để ở từng kệ.
 * Tổng số các kệ phải bằng số nhập kho của màu/size đó: mọi chiếc phải có chỗ để (kệ chính, Khu tạm hoặc Cửa hàng)
 * thì mới nhập kho, tồn mới tăng. Kho hết chỗ thì tạo Khu tạm rồi cất vào đó.
 * Chủ cửa hàng bấm "Xác nhận nhập kho" thì tồn tăng và hàng lên kệ cùng lúc.
 * Người nhà bấm "Gửi chủ xác nhận": kho chưa đổi; chủ cửa hàng mở lại bước này thấy sẵn các kệ người nhà đã chọn,
 * bấm xác nhận thì hàng mới vào kệ và tồn mới tăng.
 */
export default function ReceivePlacement({ doc, places, setPlaces, current, setCurrent, hint }) {
  const { data, owner, reload } = useWarehouse();
  const navigate = useNavigate();
  const [error, setError] = useState('');
  const [saving, setSaving] = useState(false);
  const [creatingTemp, setCreatingTemp] = useState(false);
  const [tempChoice, setTempChoice] = useState(''); // ô Khu tạm chọn cho nút "Cất phần còn lại"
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
  const unplacedTotal = lines.reduce((sum, i) => sum + Math.max(0, i.need - placedOf(i.detail_id)), 0);

  // Tầng còn nhận hàng; các ô Khu tạm còn nhận hàng (có thể nhiều Khu tạm). Nút "Cất phần còn lại" dùng ô đang chọn.
  const openTiers = data.tiers.filter((t) => canHold(data, t));
  const tempRackIds = new Set(data.racks.filter((r) => active(r.is_active) && isTempRack(r)).map((r) => r.rack_id));
  const hasTemp = tempRackIds.size > 0;
  const tempTiers = openTiers
    .filter((t) => tempRackIds.has(t.rack_id))
    .sort((a, b) => a.rack_id - b.rack_id || a.level_number - b.level_number);
  const tempTier = tempTiers.find((t) => t.shelf_level_id === Number(tempChoice)) || tempTiers[0];
  // Kệ chính hết chỗ (chỉ còn Khu tạm / Cửa hàng nhận hàng)
  const shopRackIds = new Set(data.racks.filter((r) => isShopRack(r)).map((r) => r.rack_id));
  const noRoom = openTiers.every((t) => tempRackIds.has(t.rack_id) || shopRackIds.has(t.rack_id));
  const toTemp = (i) => {
    const left = i.need - placedOf(i.detail_id);
    if (!tempTier || left <= 0) return;
    setPlaces((m) => {
      const rows = m[i.detail_id] || [];
      const has = rows.some((r) => r.shelfId === tempTier.shelf_level_id);
      return {
        ...m,
        [i.detail_id]: has
          ? rows.map((r) => (r.shelfId === tempTier.shelf_level_id ? { ...r, quantity: Number(r.quantity || 0) + left } : r))
          : [...rows, { shelfId: tempTier.shelf_level_id, quantity: left }]
      };
    });
  };
  const createTemp = async () => {
    setCreatingTemp(true);
    setError('');
    try {
      await api('/warehouse/racks/temporary', { method: 'POST' });
      await reload();
    } catch (e) {
      setError(e.message);
    } finally {
      setCreatingTemp(false);
    }
  };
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

  // Gom các màu/size theo sản phẩm (giữ thứ tự trên phiếu) để danh sách ngắn, dễ dò
  const groups = [];
  for (const i of lines) {
    const g = groups.find((x) => x.name === i.product_name);
    if (g) g.items.push(i);
    else groups.push({ name: i.product_name, items: [i] });
  }
  const doneCount = lines.filter(lineOk).length;

  return (
    <MainCard
      title={`Cất hàng phiếu ${docCode(doc)} lên kệ`}
      sx={{ width: '100%', display: 'flex', flexDirection: 'column', minHeight: 0, border: '2px solid', borderColor: 'primary.main' }}
      contentSX={{ flex: 1, minHeight: 0, overflowY: 'auto', p: 0, '&:last-child': { pb: 0 } }}
    >
      <Stack spacing={1.5} sx={{ p: 2 }}>
        <Typography variant="body2" color="text.secondary">
          Chọn một màu/size rồi bấm vào tầng trên sơ đồ bên phải. Để ở nhiều kệ thì bấm nhiều tầng và sửa số chiếc ở từng kệ.
        </Typography>
        {owner && request && (
          <Alert severity="info">
            {request.requester_name || 'Người nhà'} đã xếp kệ và gửi lúc {new Date(request.requested_at).toLocaleString('vi-VN')}.
            Kiểm tra các kệ đã điền sẵn rồi bấm "Xác nhận nhập kho".
          </Alert>
        )}
        {!owner && request && (
          <Alert severity="info">Bạn đã gửi chủ cửa hàng xác nhận. Gửi lại thì chủ cửa hàng sẽ thấy các kệ mới nhất bạn chọn.</Alert>
        )}
        {hint && <Alert severity="warning">{hint}</Alert>}
        {noRoom && (
          <Alert
            severity="warning"
            action={
              owner && !hasTemp ? (
                <Button color="inherit" size="small" disabled={creatingTemp} onClick={createTemp}>
                  {creatingTemp ? 'Đang tạo…' : 'Tạo Khu tạm'}
                </Button>
              ) : null
            }
          >
            {hasTemp
              ? 'Các kệ đã hết chỗ. Hãy cất phần còn lại vào Khu tạm.'
              : owner
                ? 'Các kệ đã hết chỗ. Tạo Khu tạm (sàn kho, phòng sau…) để cất hàng; hàng phải có chỗ để thì mới nhập kho được.'
                : 'Các kệ đã hết chỗ. Hãy nhờ chủ cửa hàng tạo Khu tạm để cất hàng.'}
          </Alert>
        )}
        {error && <Alert severity="error">{error}</Alert>}

        <Typography variant="subtitle2" color={doneCount === lines.length ? 'success.main' : 'text.primary'}>
          Đã xếp đủ {doneCount}/{lines.length} màu/size
        </Typography>

        {tempTiers.length > 1 && unplacedTotal > 0 && (
          <TextField
            select
            size="small"
            label="Cất phần còn lại vào"
            value={tempTier?.shelf_level_id ?? ''}
            onChange={(e) => setTempChoice(e.target.value)}
            slotProps={{ select: { native: true }, inputLabel: { shrink: true } }}
          >
            {tempTiers.map((t) => (
              <option key={t.shelf_level_id} value={t.shelf_level_id}>
                {locationLabel(data, t.shelf_level_id)}
              </option>
            ))}
          </TextField>
        )}

        {groups.map((g) => (
          <Box key={g.name}>
            <Typography variant="subtitle2" sx={{ mb: 0.5 }}>
              {g.name}
            </Typography>
            <Stack spacing={0.75}>
              {g.items.map((i) => {
                const placed = placedOf(i.detail_id);
                const done = lineOk(i);
                const chosen = current === i.detail_id;
                const rows = places[i.detail_id] || [];
                return (
                  <Box
                    key={i.detail_id}
                    onClick={() => setCurrent(i.detail_id)}
                    sx={{
                      px: 1.25,
                      py: 0.75,
                      borderRadius: 1,
                      cursor: 'pointer',
                      border: chosen ? '2px solid' : '1px solid',
                      borderColor: chosen ? 'primary.main' : done ? 'success.light' : 'divider',
                      bgcolor: chosen ? 'primary.lighter' : 'background.paper'
                    }}
                  >
                    <Stack direction="row" spacing={1} sx={{ alignItems: 'center' }}>
                      <Typography variant="body2" sx={{ flex: 1, fontWeight: chosen ? 600 : 400 }}>
                        {i.color} · {i.size}
                      </Typography>
                      <Typography variant="body2" color="text.secondary">
                        {number(i.need)} chiếc
                      </Typography>
                      <Chip
                        size="small"
                        variant="outlined"
                        color={done ? 'success' : 'warning'}
                        label={
                          done
                            ? 'Đủ'
                            : placed > i.need
                              ? `Thừa ${number(placed - i.need)}`
                              : placed === 0
                                  ? 'Chưa xếp'
                                  : `Thiếu ${number(i.need - placed)}`
                        }
                      />
                    </Stack>
                    {tempTier && placed < i.need && (
                      <Button
                        size="small"
                        sx={{ mt: 0.5, p: 0, minWidth: 0 }}
                        onClick={(e) => {
                          e.stopPropagation();
                          toTemp(i);
                        }}
                      >
                        Cất {number(i.need - placed)} chiếc còn lại vào {locationLabel(data, tempTier.shelf_level_id)}
                      </Button>
                    )}
                    {rows.length > 0 && (
                      <Stack spacing={0.5} sx={{ mt: 0.75 }} onClick={(e) => e.stopPropagation()}>
                        {rows.map((r) => (
                          <Stack key={r.shelfId} direction="row" spacing={0.75} sx={{ alignItems: 'center' }}>
                            <Typography variant="body2" sx={{ minWidth: 56 }}>
                              {locationLabel(data, r.shelfId)}
                            </Typography>
                            <TextField
                              size="small"
                              type="number"
                              value={r.quantity}
                              onChange={(e) => setQuantity(i.detail_id, r.shelfId, e.target.value)}
                              slotProps={{ htmlInput: { min: 1, 'aria-label': 'Số chiếc ở kệ này' } }}
                              sx={{ width: 80 }}
                            />
                            <Typography variant="body2" color="text.secondary" sx={{ flex: 1 }}>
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
          </Box>
        ))}
      </Stack>

      {/* Nút luôn nằm cuối cột, không bị cuộn mất */}
      <Box sx={{ position: 'sticky', bottom: 0, p: 2, pt: 1, bgcolor: 'background.paper', borderTop: '1px solid', borderColor: 'divider' }}>
      {unplacedTotal > 0 && (
        <Typography variant="body2" color="warning.main" sx={{ mb: 1 }}>
          Còn {number(unplacedTotal)} chiếc chưa có chỗ để. Hàng phải được xếp lên kệ hoặc Khu tạm thì mới nhập kho, tồn mới tăng.
        </Typography>
      )}
      <Stack direction="row" spacing={1}>
        <Button variant="outlined" component={Link} to={back} disabled={saving} sx={{ flex: 1 }}>
          Quay lại phiếu
        </Button>
        <Button variant="contained" disabled={!ready || saving} onClick={confirm} sx={{ flex: 1 }}>
          {saving ? 'Đang lưu…' : owner ? 'Xác nhận nhập kho' : 'Gửi chủ xác nhận'}
        </Button>
      </Stack>
      </Box>
    </MainCard>
  );
}
