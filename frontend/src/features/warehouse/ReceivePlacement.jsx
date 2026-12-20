import { useEffect, useState } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import { Alert, Box, Button, Chip, IconButton, LinearProgress, Stack, TextField, Typography } from '@mui/material';
import CloseOutlined from '@ant-design/icons/CloseOutlined';
import MainCard from 'components/MainCard';
import { api } from 'services/http';
import { useWarehouse } from './WarehouseContext';
import { active, PhotoPicker } from './components';
import { docCode, locationLabel, number } from './model';

/** Thông tin bước xác nhận (lý do thiếu, cách xử lý thừa) giữ tạm khi chuyển từ phiếu nhập sang sơ đồ kho. */
export const pendingReceiveKey = (id) => `thorsReceive:${id}`;

/** Tầng nhận thêm hàng được: tầng và kệ đang hoạt động, tầng còn chỗ. */
export const canHold = (data, t) =>
  Boolean(t) && active(t.is_active) && t.status === 'AVAILABLE' && data.racks.some((r) => r.rack_id === t.rack_id && active(r.is_active));

/** Khu tạm: "kệ" mang khu vực "Kho tạm" (sàn kho, phòng sau…), luôn nhận hàng khi kho đầy. */
export const TEMP_ZONE = 'Kho tạm';
/** Kệ có phải Khu tạm không. */
export const isTempRack = (r) => r?.zone === TEMP_ZONE;

/** Hàng sẽ vào kho của phiếu: mỗi màu/size một dòng, số = số đã quét. */
export const receiveLines = (doc) =>
  (doc?.items || []).filter((i) => Number(i.scanned_quantity || 0) > 0).map((i) => ({ ...i, need: Number(i.scanned_quantity) }));

/**
 * Bước cất hàng khi xác nhận nhập kho, hiện trên trang sơ đồ kho (?receive=<mã phiếu>).
 * Chọn một màu/size rồi bấm vào tầng trên sơ đồ để chọn chỗ để (kệ chính hoặc Khu tạm). Kho không đếm số lượng
 * theo kệ: mỗi màu/size chỉ cần ít nhất một tầng thì mới nhập kho được. Kho hết chỗ thì tạo Khu tạm rồi cất vào đó.
 * Chủ cửa hàng bấm "Xác nhận nhập kho" thì tồn tăng và hàng lên kệ cùng lúc.
 * Người nhà bấm "Gửi chủ cửa hàng": kho chưa đổi; chủ cửa hàng mở lại bước này thấy sẵn các kệ người nhà đã chọn,
 * bấm xác nhận thì hàng mới vào kệ và tồn mới tăng.
 */
export default function ReceivePlacement({ doc, places, setPlaces, current, setCurrent, hint }) {
  const { data, owner, reload } = useWarehouse();
  const navigate = useNavigate();
  const [error, setError] = useState('');
  const [saving, setSaving] = useState(false);
  const [creatingTemp, setCreatingTemp] = useState(false);
  const [quickChoice, setQuickChoice] = useState(''); // ô chọn ở mục "Cất nhanh"
  const [photoOpen, setPhotoOpen] = useState(''); // ô đang mở phần thêm ảnh: "<detailId>:<shelfId>"
  const back = `/warehouse/receipts?id=${doc?.receipt_id}`;
  const request = doc?.receive_request || null;

  // Chủ cửa hàng mở phiếu người nhà đã gửi: điền sẵn các kệ người nhà đã chọn (vẫn sửa được)
  useEffect(() => {
    if (!owner || !request || Object.keys(places).length > 0) return;
    const next = {};
    for (const p of request.places || []) {
      next[p.detailId] = [...(next[p.detailId] || []), { shelfId: p.shelfId, photoKeys: p.photoKeys || [] }];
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
  /** Màu/size đã được chọn ít nhất một chỗ cất chưa (đủ thì mới nhập kho được). */
  const lineOk = (i) => (places[i.detail_id] || []).length > 0;
  const ready = lines.every(lineOk);

  // Các ô còn nhận hàng, chia 2 nhóm: kệ chính, Khu tạm. "Cất nhanh" dùng ô đang chọn trong danh sách,
  // khỏi phải bấm sơ đồ; mặc định là ô Khu tạm đầu tiên khi kệ chính đã hết chỗ.
  const openTiers = data.tiers.filter((t) => canHold(data, t));
  const rackById = new Map(data.racks.map((r) => [r.rack_id, r]));
  /** Tầng thuộc kệ chính ('main') hay Khu tạm ('temp'). */
  const kindOf = (t) => (isTempRack(rackById.get(t.rack_id)) ? 'temp' : 'main');
  /** Sắp tầng theo mã kệ rồi số tầng. */
  const byPlace = (a, b) =>
    String(rackById.get(a.rack_id)?.rack_code).localeCompare(String(rackById.get(b.rack_id)?.rack_code), 'vi') ||
    a.level_number - b.level_number;
  const groupsOfTiers = [
    ['main', 'Kệ chính'],
    ['temp', 'Khu tạm']
  ].map(([kind, label]) => ({ kind, label, tiers: openTiers.filter((t) => kindOf(t) === kind).sort(byPlace) }));
  const hasTemp = groupsOfTiers[1].tiers.length > 0;
  const noRoom = groupsOfTiers[0].tiers.length === 0; // kệ chính hết chỗ
  const quickTier =
    openTiers.find((t) => t.shelf_level_id === Number(quickChoice)) || (noRoom ? groupsOfTiers[1].tiers[0] : null) || null;
  const quickName = quickTier ? locationLabel(data, quickTier.shelf_level_id) : '';
  // Cất một (hoặc mọi) món chưa có chỗ để vào ô "Cất nhanh"
  const putAll = (items) => {
    if (!quickTier) return;
    setPlaces((m) => {
      const next = { ...m };
      for (const i of items) if (!(next[i.detail_id] || []).length) next[i.detail_id] = [{ shelfId: quickTier.shelf_level_id }];
      return next;
    });
  };
  /** Tạo thêm một Khu tạm (khi kệ chính hết chỗ) rồi tải lại dữ liệu kho. */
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
  /** Bỏ một chỗ cất đã chọn của màu/size. */
  const remove = (detail, shelfId) => setPlaces((m) => ({ ...m, [detail]: (m[detail] || []).filter((r) => r.shelfId !== shelfId) }));
  // Ảnh thực tế tại chỗ để (không bắt buộc)
  /** Gắn ảnh thực tế cho một chỗ cất của màu/size. */
  const setPhotos = (detail, shelfId, keys) =>
    setPlaces((m) => ({ ...m, [detail]: (m[detail] || []).map((r) => (r.shelfId === shelfId ? { ...r, photoKeys: keys } : r)) }));

  /**
   * XÁC NHẬN NHẬP KHO: gửi POST /api/warehouse/documents/{id}/receive kèm chỗ cất của từng màu/size,
   * lý do / cách xử lý hàng thừa đã chọn ở bước kiểm hàng (lưu tạm trong sessionStorage; chủ cửa hàng
   * xác nhận yêu cầu người nhà thì lấy từ yêu cầu). Xong thì xóa dữ liệu tạm.
   */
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
            rows.map((r) => ({ detailId: Number(detailId), shelfId: r.shelfId, photoKeys: r.photoKeys || [] }))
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
  const leftLines = lines.filter((i) => !lineOk(i));

  return (
    <MainCard
      title={`Xếp hàng vào kho · Phiếu ${docCode(doc)}`}
      sx={{ width: '100%', display: 'flex', flexDirection: 'column', minHeight: 0, border: '2px solid', borderColor: 'primary.main' }}
      contentSX={{ flex: 1, minHeight: 0, overflowY: 'auto', p: 0, '&:last-child': { pb: 0 } }}
    >
      <Stack spacing={1.5} sx={{ p: 2 }}>
        {/* Cách làm: các bước ngắn */}
        <Box component="ol" sx={{ m: 0, pl: 2.5, '& li': { typography: 'body2', color: 'text.secondary', mb: 0.25 } }}>
          <li>Bấm chọn một món ở danh sách dưới (món đang chọn có viền xanh).</li>
          <li>
            Bấm vào một ô trên sơ đồ (kệ chính hoặc Khu tạm) để chọn chỗ để. Để ở nhiều ô thì bấm thêm ô khác, bấm lại ô đó để bỏ.
          </li>
          <li>Muốn lưu ảnh hàng tại chỗ để thì bấm &quot;Thêm ảnh&quot; cạnh ô đó (không bắt buộc).</li>
          <li>Món nào cũng có chỗ để thì bấm &quot;{owner ? 'Xác nhận nhập kho' : 'Gửi chủ cửa hàng'}&quot;.</li>
        </Box>

        {owner && request && (
          <Alert severity="info">
            {request.requester_name || 'Người nhà'} đã xếp sẵn và gửi lúc {new Date(request.requested_at).toLocaleString('vi-VN')}.
            Kiểm tra lại rồi bấm &quot;Xác nhận nhập kho&quot;.
          </Alert>
        )}
        {!owner && request && (
          <Alert severity="info">Bạn đã gửi chủ cửa hàng xác nhận. Gửi lại thì chủ cửa hàng sẽ thấy chỗ để mới nhất bạn chọn.</Alert>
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
              ? 'Kệ chính đã hết chỗ. Hãy cất vào Khu tạm.'
              : owner
                ? 'Kệ chính đã hết chỗ. Tạo Khu tạm (sàn kho, phòng sau…) để cất hàng.'
                : 'Kệ chính đã hết chỗ. Hãy nhờ chủ cửa hàng tạo Khu tạm để cất hàng.'}
          </Alert>
        )}
        {error && <Alert severity="error">{error}</Alert>}

        {/* Tiến độ theo số món đã có chỗ để */}
        <Box>
          <Stack direction="row" sx={{ justifyContent: 'space-between', mb: 0.5 }}>
            <Typography variant="subtitle2" color={ready ? 'success.main' : 'text.primary'}>
              {ready ? 'Món nào cũng có chỗ để, có thể xác nhận' : 'Đang chọn chỗ để'}
            </Typography>
            <Typography variant="body2" color="text.secondary">
              {number(lines.filter(lineOk).length)}/{number(lines.length)} món
            </Typography>
          </Stack>
          <LinearProgress
            variant="determinate"
            color={ready ? 'success' : 'primary'}
            value={lines.length ? (lines.filter(lineOk).length * 100) / lines.length : 0}
            sx={{ height: 6, borderRadius: 3 }}
          />
        </Box>

        {/* Cất nhanh: chọn một ô rồi bấm nút, khỏi phải tìm trên sơ đồ */}
        {leftLines.length > 0 && (
          <Box sx={{ p: 1.25, borderRadius: 1, bgcolor: 'grey.50', border: '1px dashed', borderColor: 'divider' }}>
            <TextField
              select
              fullWidth
              size="small"
              label="Cất nhanh vào ô"
              value={quickTier?.shelf_level_id ?? ''}
              onChange={(e) => setQuickChoice(e.target.value)}
              slotProps={{ select: { native: true }, inputLabel: { shrink: true } }}
            >
              <option value="">— Chọn ô để cất nhanh —</option>
              {groupsOfTiers
                .filter((g) => g.tiers.length > 0)
                .map((g) => (
                  <optgroup key={g.kind} label={g.label}>
                    {g.tiers.map((t) => (
                      <option key={t.shelf_level_id} value={t.shelf_level_id}>
                        {locationLabel(data, t.shelf_level_id)}
                      </option>
                    ))}
                  </optgroup>
                ))}
            </TextField>
            {quickTier && (
              <Button size="small" variant="outlined" fullWidth sx={{ mt: 1 }} onClick={() => putAll(leftLines)}>
                Cất {number(leftLines.length)} món chưa có chỗ để vào {quickName}
              </Button>
            )}
          </Box>
        )}

        {groups.map((g) => (
          <Box key={g.name}>
            <Typography variant="subtitle2" sx={{ mb: 0.5 }}>
              {g.name}
            </Typography>
            <Stack spacing={0.75}>
              {g.items.map((i) => {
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
                      bgcolor: chosen ? 'primary.lighter' : done ? 'success.lighter' : 'background.paper'
                    }}
                  >
                    <Stack direction="row" spacing={1} sx={{ alignItems: 'center' }}>
                      <Typography variant="body2" sx={{ flex: 1, fontWeight: chosen ? 600 : 400 }}>
                        {i.color} · {i.size}
                        <Typography component="span" variant="body2" color="text.secondary">
                          {' '}
                          · {number(i.need)} chiếc
                        </Typography>
                      </Typography>
                      <Chip
                        size="small"
                        variant={done ? 'filled' : 'outlined'}
                        color={done ? 'success' : 'warning'}
                        label={done ? 'Đã có chỗ để' : 'Chưa chọn chỗ'}
                      />
                    </Stack>
                    {rows.length > 0 && (
                      <Stack spacing={0.5} sx={{ mt: 0.75 }} onClick={(e) => e.stopPropagation()}>
                        {rows.map((r) => {
                          const photoKey = `${i.detail_id}:${r.shelfId}`;
                          const photos = r.photoKeys || [];
                          return (
                            <Box key={r.shelfId}>
                              <Stack direction="row" spacing={0.75} sx={{ alignItems: 'center' }}>
                                <Typography variant="body2" sx={{ flex: 1, minWidth: 0 }} noWrap title={locationLabel(data, r.shelfId)}>
                                  {locationLabel(data, r.shelfId)}
                                </Typography>
                                <Button size="small" sx={{ minWidth: 0 }} onClick={() => setPhotoOpen(photoOpen === photoKey ? '' : photoKey)}>
                                  {photos.length ? `${photos.length} ảnh` : 'Thêm ảnh'}
                                </Button>
                                <IconButton size="small" aria-label="Bỏ ô này" title="Bỏ ô này" onClick={() => remove(i.detail_id, r.shelfId)}>
                                  <CloseOutlined />
                                </IconButton>
                              </Stack>
                              {photoOpen === photoKey && (
                                <Box sx={{ mt: 0.5 }}>
                                  <PhotoPicker
                                    anyone
                                    keys={photos}
                                    onChange={(keys) => setPhotos(i.detail_id, r.shelfId, keys)}
                                    title="Ảnh hàng tại chỗ để (không bắt buộc · JPG/PNG, tối đa 5 MB/ảnh)"
                                  />
                                </Box>
                              )}
                            </Box>
                          );
                        })}
                      </Stack>
                    )}
                    {quickTier && !done && (
                      <Button
                        size="small"
                        sx={{ mt: 0.5, p: 0, minWidth: 0 }}
                        onClick={(e) => {
                          e.stopPropagation();
                          putAll([i]);
                        }}
                      >
                        Cất vào {quickName}
                      </Button>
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
        {leftLines.length > 0 && (
          <Typography variant="body2" color="warning.main" sx={{ mb: 1 }}>
            Còn {number(leftLines.length)} món chưa có chỗ để. Chọn chỗ để cho mọi món thì mới nhập kho được.
          </Typography>
        )}
        <Stack direction="row" spacing={1}>
          <Button variant="outlined" component={Link} to={back} disabled={saving} sx={{ flex: 1 }}>
            Quay lại phiếu
          </Button>
          <Button variant="contained" disabled={!ready || saving} onClick={confirm} sx={{ flex: 1 }}>
            {saving ? 'Đang lưu…' : owner ? 'Xác nhận nhập kho' : 'Gửi chủ cửa hàng'}
          </Button>
        </Stack>
      </Box>
    </MainCard>
  );
}
