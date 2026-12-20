/**
 * Trang SƠ ĐỒ KHO (/warehouse/locations): vẽ các kệ / tầng / Khu tạm, xem hàng đang nằm ở từng tầng.
 *   - Chủ cửa hàng: thêm / sửa / xóa kệ và tầng, kéo thả kệ trên sơ đồ ("Sửa bố cục kho"), tạo Khu tạm,
 *     xếp / chuyển hàng, sửa mô tả - ảnh vị trí, xác nhận / hủy yêu cầu của người nhà.
 *   - Thành viên gia đình: xếp / chuyển / sửa mô tả - ảnh chỉ gửi YÊU CẦU, chờ chủ cửa hàng xác nhận.
 * Kho không đếm số lượng theo tầng, chỉ ghi màu/size nằm ở những tầng nào.
 */
import { useEffect, useMemo, useRef, useState } from 'react';
import { Link, useSearchParams } from 'react-router-dom';
import { useFormik } from 'formik';
import * as Yup from 'yup';
import {
  Alert,
  Autocomplete,
  Box,
  Button,
  Chip,
  Dialog,
  IconButton,
  DialogActions,
  DialogContent,
  DialogTitle,
  Menu,
  MenuItem,
  Stack,
  TextField,
  Typography
} from '@mui/material';
import FlashAlert, { TimedAlert } from 'components/FlashAlert';

import { AppstoreOutlined, ClockCircleOutlined, DatabaseOutlined, DeleteOutlined, EditOutlined, InboxOutlined } from '@ant-design/icons';
import StatusCard from 'components/StatusCard';
import MainCard from 'components/MainCard';
import { api } from 'services/http';
import { useWarehouse } from './WarehouseContext';
import { useAuth } from 'features/auth/AuthProvider';
import { active, Choice, Field, PhotoPicker, Status, Title, DialogClose, useAutoHide, ERROR_MS } from './components';
import { locationLabel, tierName, number, statusLabel, variantLabel, when } from './model';
import {
  buildRackLayout,
  findCollision,
  relativePlacement,
  snapRack,
  rackHeight,
  RACK_WIDTH,
  RACK_HEADER,
  RACK_FOOTER,
  RACK_TIER,
  RACK_TIER_GAP,
  MAX_COORDINATE
} from './rackLayout';
import ReceivePlacement, { canHold, isTempRack, receiveLines } from './ReceivePlacement';

/**
 * Hộp thoại THÊM / SỬA / XÓA KỆ hoặc TẦNG (có rackId = đang làm với tầng của kệ đó).
 * Tầng còn hàng thì không chuyển sang Bảo trì được; chỉ xóa được kệ / tầng khi đã hết hàng.
 *
 * @param rack        kệ đang sửa (trống = thêm kệ)
 * @param tier        tầng đang sửa (trống = thêm tầng)
 * @param rackId      id kệ khi làm với tầng
 * @param startDelete mở sẵn bước xác nhận xóa
 * @param onClose     đóng hộp thoại
 */
function RackForm({ rack, tier, rackId, startDelete = false, onClose }) {
  const { data, run } = useWarehouse();
  const [error, setError] = useState('');
  useAutoHide(error, () => setError(''), ERROR_MS); // báo lỗi tự ẩn sau 6 giây
  const isTier = rackId != null;
  // Tầng đang sửa còn hàng không (còn hàng thì không cho chuyển sang Bảo trì)
  const tierHasStock = Boolean(tier && data.locations.some((l) => l.shelf_level_id === tier.shelf_level_id && l.quantity > 0));
  // Xóa kệ / tầng: chỉ khi không còn hàng (máy chủ kiểm tra lại)
  // startDelete: mở từ nút xóa cạnh tầng trên sơ đồ → hiện luôn bước xác nhận xóa
  const [confirmDelete, setConfirmDelete] = useState(startDelete);
  const [deleting, setDeleting] = useState(false);
  const deleteTarget = isTier ? tier : rack;
  const rackTierIds = rack ? data.tiers.filter((t) => t.rack_id === rack.rack_id).map((t) => t.shelf_level_id) : [];
  const hasStock = isTier ? tierHasStock : data.locations.some((l) => rackTierIds.includes(l.shelf_level_id) && l.quantity > 0);
  const deleteName = isTier
    ? tier
      ? tierName(rack || data.racks.find((r) => r.rack_id === rackId), tier)
      : ''
    : `Kệ ${rack?.rack_code || ''}`;
  /** Xóa kệ hoặc tầng đang mở (DELETE), xong thì đóng hộp thoại; lỗi thì hiện câu lỗi. */
  const remove = async () => {
    setDeleting(true);
    setError('');
    try {
      await run(
        () =>
          api(isTier ? `/warehouse/racks/${rackId}/tiers/${tier.shelf_level_id}` : `/warehouse/racks/${rack.rack_id}`, {
            method: 'DELETE'
          }),
        isTier ? `Đã xóa tầng ${deleteName}.` : `Đã xóa kệ ${rack.rack_code}.`
      );
      onClose();
    } catch (e) {
      setError(e.message);
      setConfirmDelete(false);
    } finally {
      setDeleting(false);
    }
  };

  const layout = useMemo(() => buildRackLayout(data.racks, data.tiers), [data.racks, data.tiers]);

  const references = layout.filter((r) => r.rack_id !== rack?.rack_id);

  const candidate = rack
    ? layout.find((r) => r.rack_id === rack.rack_id)
    : {
        rack_id: -1,
        x: 40,
        y: 40,
        width: RACK_WIDTH,
        height: rackHeight(0)
      };

  let suggested = {
    referenceId: references[0]?.rack_id || '',
    direction: rack ? 'KEEP' : references.length ? 'RIGHT' : 'FIRST'
  };

  if (!rack && !isTier) {
    outer: for (const ref of references) {
      for (const direction of ['RIGHT', 'BELOW', 'LEFT', 'ABOVE']) {
        try {
          relativePlacement(candidate, layout, ref.rack_id, direction);

          suggested = {
            referenceId: ref.rack_id,
            direction
          };

          break outer;
        } catch {
          // Thử hướng tiếp theo để tìm vị trí gợi ý.
        }
      }
    }
  }

  // Số tầng luôn liền nhau 1, 2, 3… từ dưới lên (máy chủ tự dồn). Thêm tầng: nhập số tầng muốn thêm, tầng mới
  // nằm trên cùng (mỗi kệ tối đa 10 tầng). Sửa tầng: số tầng = vị trí của tầng, đổi số thì các tầng khác tự dồn.
  const addingTiers = isTier && !tier;
  const rackTierCount = data.tiers.filter((t) => t.rack_id === rackId).length;
  const freeNumbers = [...Array(Math.max(0, 10 - rackTierCount)).keys()].map((i) => rackTierCount + i + 1);

  const f = useFormik({
    initialValues: isTier
      ? {
          count: 1,
          // Vị trí thật của tầng từ dưới lên (kệ còn lệch số từ trước, vd 1, 3, 4, vẫn hiện 1, 2, 3)
          number: tier
            ? data.tiers
                .filter((t) => t.rack_id === rackId)
                .sort((x, y) => x.level_number - y.level_number)
                .findIndex((t) => t.shelf_level_id === tier.shelf_level_id) + 1
            : 1,
          name: tier?.level_name || '',
          // Bỏ trạng thái "Tạm khóa": tầng đang tạm khóa mở ra là "Còn chỗ"
          status: tier?.status && tier.status !== 'BLOCKED' ? tier.status : 'AVAILABLE',
          active: true // Không còn ẩn kệ/tầng: lưu lại luôn là đang sử dụng
        }
      : {
          code: rack?.rack_code || '',
          zone: rack?.zone || '',
          ...suggested,
          active: true // Không còn ẩn kệ/tầng: lưu lại luôn là đang sử dụng
        },

    validationSchema: addingTiers
      ? Yup.object({
          name: Yup.string().max(50, 'Tên tầng tối đa 50 ký tự.'),
          count: Yup.number()
            .typeError('Số tầng phải là số.')
            .integer('Số tầng phải là số nguyên.')
            .min(1, 'Thêm ít nhất 1 tầng.')
            .max(
              freeNumbers.length,
              freeNumbers.length
                ? `Kệ này chỉ thêm được tối đa ${freeNumbers.length} tầng nữa (mỗi kệ tối đa 10 tầng).`
                : 'Kệ này đã đủ 10 tầng.'
            )
            .required('Nhập số tầng muốn thêm.')
        })
      : isTier
        ? Yup.object({
            name: Yup.string().max(50, 'Tên tầng tối đa 50 ký tự.'),
            // Mỗi kệ tối đa 10 tầng
            number: Yup.number()
              .typeError('Vị trí tầng phải là số.')
              .integer('Vị trí tầng phải là số nguyên.')
              .min(1, `Vị trí tầng từ 1 đến ${rackTierCount}.`)
              .max(Math.max(1, rackTierCount), `Vị trí tầng từ 1 đến ${rackTierCount}.`)
              .required('Nhập vị trí tầng.')
          })
        : Yup.object({
            // Mã kệ: chữ (có dấu), số, dấu cách, - hoặc _; tối đa 100 ký tự (dấu cách thừa tự gộp khi lưu)
            code: Yup.string()
              .trim()
              .max(100, 'Mã kệ tối đa 100 ký tự.')
              .matches(/^[\p{L}\p{M}\p{N} _-]+$/u, 'Mã kệ chỉ gồm chữ, số, dấu cách, dấu - hoặc _.')
              .required('Nhập mã kệ.'),
            direction: Yup.string().oneOf(['KEEP', 'FIRST', 'RIGHT', 'LEFT', 'ABOVE', 'BELOW']).required(),
            zone: Yup.string().max(50)
          }),

    onSubmit: async (values) => {
      setError('');

      try {
        const id = isTier ? tier?.shelf_level_id : rack?.rack_id;

        if (isTier) {
          const current = layout.find((r) => r.rack_id === rackId);

          const next = {
            ...current,
            height: rackHeight(data.tiers.filter((t) => t.rack_id === rackId).length + (tier ? 0 : Number(values.count)))
          };

          const conflict = findCollision(next, layout);

          if (conflict) {
            throw new Error(`Thêm tầng sẽ vướng kệ ${conflict.rack_code}. Hãy chuyển kệ ra chỗ trống trước.`);
          }
        } else {
          relativePlacement(candidate, layout, values.referenceId, values.direction);
        }

        if (addingTiers) {
          // Thêm nhiều tầng: lần lượt từng tầng với số tiếp theo; tên tầng chỉ dùng khi thêm 1 tầng
          const count = Number(values.count);
          const numbers = freeNumbers.slice(0, count);
          await run(
            async () => {
              for (const n of numbers)
                await api(`/warehouse/racks/${rackId}/tiers`, {
                  method: 'POST',
                  body: { ...values, count: undefined, number: n, name: count === 1 ? values.name : '' }
                });
            },
            count === 1 ? 'Đã thêm 1 tầng.' : `Đã thêm ${count} tầng.`
          );
          onClose();
          return;
        }

        await run(
          () =>
            api(isTier ? `/warehouse/racks/${rackId}/tiers${id ? `/${id}` : ''}` : `/warehouse/racks${id ? `/${id}` : ''}/relative`, {
              method: id ? 'PUT' : 'POST',
              body: isTier
                ? {
                    ...values,
                    number: Number(values.number)
                  }
                : {
                    code: values.code.trim().replace(/\s+/g, ' '),
                    zone: values.zone,
                    active: values.active,
                    direction: values.direction,
                    referenceRackId: values.direction === 'KEEP' || values.direction === 'FIRST' ? null : Number(values.referenceId)
                  }
            }),
          'Đã lưu cấu hình kho.'
        );

        onClose();
      } catch (e) {
        setError(e.message);
      }
    }
  });

  let placementMessage = null;

  if (!isTier && references.length && f.values.direction !== 'KEEP') {
    try {
      const preview = relativePlacement(candidate, layout, f.values.referenceId, f.values.direction);

      const ref = references.find((r) => r.rack_id === Number(f.values.referenceId));

      const labels = {
        RIGHT: 'bên phải',
        LEFT: 'bên trái',
        ABOVE: 'phía trên',
        BELOW: 'phía dưới'
      };

      placementMessage = {
        text:
          `Kệ sẽ được đặt ${labels[f.values.direction]} kệ ${ref.rack_code}, căn thẳng và chừa lối đi.` +
          (preview.shifted ? ' Sơ đồ sẽ tự chừa thêm chỗ ở mép.' : '')
      };
    } catch (e) {
      placementMessage = {
        error: true,
        text: e.message
      };
    }
  }

  /** Vẽ một ô nhập của form kệ / tầng. */
  const field = (name, label, type = 'text', htmlInput) => (
    <Field
      id={`rack-${name}`}
      label={label}
      name={name}
      value={f.values[name]}
      type={type}
      onChange={f.handleChange}
      // Số tầng: báo lỗi ngay khi gõ, không đợi rời ô
      error={(f.touched[name] || type === 'number') && Boolean(f.errors[name])}
      helperText={(f.touched[name] || type === 'number') && f.errors[name]}
      slotProps={htmlInput ? { htmlInput } : undefined}
    />
  );

  return (
    <Dialog open fullWidth maxWidth="sm" onClose={() => !f.isSubmitting && onClose()}>
      <Box component="form" onSubmit={f.handleSubmit} sx={{ display: 'flex', flexDirection: 'column', minHeight: 0 }}>
        <DialogTitle>{isTier ? (tier ? 'Sửa tầng' : 'Thêm tầng') : rack ? 'Sửa kệ' : 'Thêm kệ'}</DialogTitle>
        <DialogClose onClick={onClose} disabled={f.isSubmitting} />

        <DialogContent>
          <Stack spacing={2} sx={{ pt: 1 }}>
            {isTier ? (
              <>
                {addingTiers ? (
                  <>
                    {field('count', 'Số tầng muốn thêm', 'number', { min: 1, max: Math.max(1, freeNumbers.length), step: 1 })}
                    <Typography variant="body2" color="text.secondary">
                      {freeNumbers.length
                        ? `Kệ đang có ${rackTierCount} tầng, thêm được tối đa ${freeNumbers.length} tầng nữa. Tầng mới được đặt lên trên cùng và tự đánh số.`
                        : 'Kệ này đã đủ 10 tầng, không thêm được nữa.'}
                    </Typography>
                    {Number(f.values.count) === 1 && field('name', 'Tên tầng (không bắt buộc · để trống = mã kệ + số tầng, vd A2)')}
                  </>
                ) : (
                  <>
                    {field('name', 'Tên tầng (không bắt buộc · để trống = mã kệ + số tầng, vd A2)')}
                    {field('number', `Vị trí tầng (1 = dưới cùng, ${rackTierCount} = trên cùng)`, 'number', {
                      min: 1,
                      max: rackTierCount,
                      step: 1
                    })}
                    <Typography variant="body2" color="text.secondary">
                      Đổi vị trí thì tầng này chuyển tới chỗ đó, các tầng khác tự dồn lên hoặc xuống. Hàng trên tầng đi theo tầng.
                    </Typography>
                  </>
                )}

                <Choice label="Trạng thái tầng" name="status" value={f.values.status} onChange={f.handleChange}>
                  {['AVAILABLE', 'FULL', 'MAINTENANCE'].map((s) => (
                    // Chỉ chuyển sang Bảo trì khi tầng không còn hàng
                    <MenuItem key={s} value={s} disabled={s === 'MAINTENANCE' && tierHasStock && tier?.status !== 'MAINTENANCE'}>
                      {statusLabel[s]}
                      {s === 'MAINTENANCE' && tierHasStock && tier?.status !== 'MAINTENANCE' && ' (chuyển hết hàng đi trước)'}
                    </MenuItem>
                  ))}
                </Choice>
              </>
            ) : (
              <>
                {field('code', 'Mã kệ')}
                {field('zone', 'Khu vực')}

                {references.length ? (
                  <>
                    <Choice label="Đặt kệ ở đâu?" name="direction" value={f.values.direction} onChange={f.handleChange}>
                      {rack && <MenuItem value="KEEP">Giữ nguyên vị trí</MenuItem>}
                      <MenuItem value="RIGHT">Bên phải</MenuItem>
                      <MenuItem value="LEFT">Bên trái</MenuItem>
                      <MenuItem value="ABOVE">Phía trên</MenuItem>
                      <MenuItem value="BELOW">Phía dưới</MenuItem>
                    </Choice>

                    {f.values.direction !== 'KEEP' && (
                      <Choice label="So với kệ" name="referenceId" value={f.values.referenceId} onChange={f.handleChange}>
                        {references.map((r) => (
                          <MenuItem key={r.rack_id} value={r.rack_id}>
                            Kệ {r.rack_code}
                          </MenuItem>
                        ))}
                      </Choice>
                    )}
                  </>
                ) : (
                  <FlashAlert severity="info">
                    {rack ? 'Giữ nguyên vị trí kệ.' : 'Đây là kệ đầu tiên. Hệ thống tự đặt vào sơ đồ.'}
                  </FlashAlert>
                )}

                {placementMessage && (
                  <TimedAlert severity={placementMessage.error ? 'warning' : 'info'}>{placementMessage.text}</TimedAlert>
                )}
              </>
            )}

            {error && <Alert severity="error">{error}</Alert>}

            {deleteTarget && hasStock && (
              <Typography variant="caption" color="text.secondary">
                {isTier ? 'Tầng' : 'Kệ'} còn hàng nên chưa xóa được. Hãy chuyển hết hàng sang {isTier ? 'tầng' : 'kệ'} khác trước.
              </Typography>
            )}

            {confirmDelete && (
              <Alert
                severity="warning"
                action={
                  <Stack direction="row" spacing={1}>
                    <Button color="error" variant="contained" size="small" onClick={remove} disabled={deleting}>
                      Xóa
                    </Button>
                    <Button color="inherit" size="small" onClick={() => setConfirmDelete(false)} disabled={deleting}>
                      Không
                    </Button>
                  </Stack>
                }
              >
                Xóa {isTier ? `tầng ${deleteName}` : deleteName}
                {isTier ? '' : ' cùng các tầng của kệ'}? Không hoàn tác được.
              </Alert>
            )}
          </Stack>
        </DialogContent>

        <DialogActions>
          {deleteTarget && (
            <Button
              color="error"
              onClick={() => setConfirmDelete(true)}
              disabled={f.isSubmitting || deleting || hasStock || confirmDelete}
              sx={{ mr: 'auto' }}
            >
              {isTier ? 'Xóa tầng' : 'Xóa kệ'}
            </Button>
          )}
          <Button type="submit" variant="contained" disabled={f.isSubmitting || deleting}>
            Lưu
          </Button>
        </DialogActions>
      </Box>
    </Dialog>
  );
}

// Giá trị đích "Bỏ khỏi kệ" (thành hàng chưa lên kệ). Để trống ('') nghĩa là chưa chọn đích và bị chặn.
const UNASSIGNED = 'UNASSIGNED';

/**
 * Kho không đếm số lượng theo kệ: chỉ ghi màu/size để ở tầng nào, tổng tồn không đổi.
 * mode = 'place': xếp hàng chưa lên kệ (vd hàng khách trả về) lên kệ; nguồn cố định là hàng chưa lên kệ.
 * mode = 'move': chuyển từ một tầng (nguồn cố định là dòng hàng của tầng đó).
 * Không truyền mode: form chung, được chọn nguồn.
 */
export function MoveForm({ variant, selectedShelf, from, mode, mainOnly, onClose }) {
  const { data, run, owner } = useWarehouse();
  const [error, setError] = useState('');
  useAutoHide(error, () => setError(''), ERROR_MS); // báo lỗi tự ẩn sau 6 giây
  const requestKey = useRef(crypto.randomUUID());
  const lockSource = mode === 'place' || mode === 'move';

  /** Vị trí nguồn (tầng hàng đang nằm) theo id. */
  const sourceOf = (fromLocationId) => data.locations.find((l) => l.product_location_id === Number(fromLocationId));

  const f = useFormik({
    initialValues: {
      fromLocationId: mode === 'place' ? '' : from || '',
      toShelfId: selectedShelf || '',
      description: '',
      photoKeys: []
    },

    validateOnMount: true,

    validate: (values) => {
      const errors = {};

      if (!values.toShelfId) {
        errors.toShelfId = 'Chọn vị trí đích.';
      } else if (values.toShelfId === UNASSIGNED && !values.fromLocationId) {
        errors.toShelfId = 'Hãy chọn một tầng.';
      }

      return errors;
    },

    onSubmit: async (values) => {
      setError('');

      try {
        await run(
          () =>
            // Chủ cửa hàng: đổi ngay. Family: gửi yêu cầu, chủ cửa hàng xác nhận mới đổi
            api('/warehouse/moves', {
              method: 'POST',
              body: {
                detailId: variant.detail_id,
                fromLocationId: values.fromLocationId ? Number(values.fromLocationId) : null,
                toShelfId: values.toShelfId === UNASSIGNED ? null : Number(values.toShelfId),
                description: values.description,
                photoKeys: values.photoKeys,
                requestKey: requestKey.current
              }
            }),
          owner ? 'Đã sắp xếp vị trí.' : 'Đã gửi, chờ chủ cửa hàng xác nhận. Vị trí trong kho chưa thay đổi.'
        );

        onClose();
      } catch (e) {
        setError(e.message);
      }
    }
  });

  const currentFrom = f.values.fromLocationId ? sourceOf(f.values.fromLocationId) : undefined;

  const toShelf = f.values.toShelfId && f.values.toShelfId !== UNASSIGNED;

  const existing = data.locations.find((l) => l.detail_id === variant.detail_id && l.shelf_level_id === Number(f.values.toShelfId));

  const needMetadata =
    toShelf &&
    (!existing || !existing.description?.trim() || !data.images.some((i) => i.product_location_id === existing.product_location_id));

  const title = mainOnly || mode === 'place' ? 'Xếp lên kệ' : mode === 'move' ? 'Chuyển vị trí' : 'Xếp / chuyển vị trí';

  return (
    <Dialog open fullWidth maxWidth="md" onClose={() => !f.isSubmitting && onClose()}>
      <Box component="form" onSubmit={f.handleSubmit} sx={{ display: 'flex', flexDirection: 'column', minHeight: 0 }}>
        <DialogTitle>
          {title} · {variantLabel(variant)}
        </DialogTitle>
        <DialogClose onClick={onClose} disabled={f.isSubmitting} />

        <DialogContent>
          <Stack spacing={2} sx={{ pt: 1 }}>
            <FlashAlert severity="info">
              Chỉ ghi sản phẩm để ở kệ nào, tổng tồn không đổi.
              {!owner && ' Kho cập nhật khi chủ cửa hàng xác nhận.'}
            </FlashAlert>

            <Choice
              label="Chuyển từ"
              value={f.values.fromLocationId}
              disabled={lockSource}
              onChange={(e) => f.setFieldValue('fromLocationId', e.target.value)}
            >
              <MenuItem value="">
                {data.locations.some((l) => l.detail_id === variant.detail_id && l.quantity > 0)
                  ? 'Không chuyển — thêm kệ mới cho sản phẩm'
                  : 'Hàng chưa có chỗ'}
              </MenuItem>

              {data.locations
                .filter((l) => l.detail_id === variant.detail_id && l.quantity > 0)
                .map((l) => (
                  <MenuItem key={l.product_location_id} value={l.product_location_id}>
                    {locationLabel(data, l.shelf_level_id)}
                  </MenuItem>
                ))}
            </Choice>

            <Choice
              label="Chuyển đến"
              value={f.values.toShelfId}
              onChange={(e) => f.setFieldValue('toShelfId', e.target.value)}
              error={Boolean(f.errors.toShelfId)}
              helperText={f.errors.toShelfId}
            >
              <MenuItem value="" disabled>
                Chọn kệ / tầng đích…
              </MenuItem>

              {data.tiers
                .filter(
                  (t) =>
                    active(t.is_active) &&
                    t.status === 'AVAILABLE' &&
                    data.racks.some((r) => r.rack_id === t.rack_id && active(r.is_active)) &&
                    t.shelf_level_id !== currentFrom?.shelf_level_id &&
                    // Xếp lên kệ: chỉ kệ chính (Khu tạm vẫn tính là chưa xếp lên kệ)
                    !(mainOnly && isTempRack(data.racks.find((r) => r.rack_id === t.rack_id)))
                )
                .map((t) => (
                  <MenuItem key={t.shelf_level_id} value={t.shelf_level_id}>
                    {locationLabel(data, t.shelf_level_id)}
                  </MenuItem>
                ))}

              {f.values.fromLocationId && (
                <MenuItem value={UNASSIGNED} sx={{ fontStyle: 'italic', color: 'text.secondary' }}>
                  Bỏ khỏi kệ này (không để ở kệ nào khác)
                </MenuItem>
              )}
            </Choice>

            {needMetadata && (
              <>
                <Field
                  id="move-desc"
                  label="Mô tả thực tế tại vị trí mới (không bắt buộc)"
                  name="description"
                  value={f.values.description}
                  onChange={f.handleChange}
                  multiline
                  minRows={2}
                  slotProps={{
                    htmlInput: { maxLength: 2000 }
                  }}
                />

                <PhotoPicker
                  anyone
                  keys={f.values.photoKeys}
                  title="Ảnh thực tế tại vị trí (không bắt buộc · JPG/PNG, tối đa 5 MB/ảnh)"
                  onChange={(keys) => f.setFieldValue('photoKeys', keys)}
                />
              </>
            )}

            {error && <Alert severity="error">{error}</Alert>}
          </Stack>
        </DialogContent>

        <DialogActions>
          <Button type="submit" variant="contained" disabled={f.isSubmitting || !f.isValid}>
            {owner ? 'Lưu vị trí' : 'Gửi yêu cầu'}
          </Button>
        </DialogActions>
      </Box>
    </Dialog>
  );
}

/**
 * Hộp thoại SỬA MÔ TẢ VÀ ẢNH của một vị trí hàng: sửa mô tả, bỏ ảnh cũ, thêm ảnh mới.
 * Thành viên gia đình bấm lưu thì chỉ gửi yêu cầu.
 *
 * @param location vị trí đang sửa
 * @param onClose  đóng hộp thoại
 */
function MetadataForm({ location, onClose }) {
  const { data, run, owner } = useWarehouse();
  const [description, setDescription] = useState(location.description || '');
  const [keys, setKeys] = useState([]);
  const [keep, setKeep] = useState(data.images.filter((i) => i.product_location_id === location.product_location_id));
  const [error, setError] = useState('');
  useAutoHide(error, () => setError(''), ERROR_MS); // báo lỗi tự ẩn sau 6 giây
  const [waiting, setWaiting] = useState(false);

  return (
    <Dialog open fullWidth maxWidth="sm" onClose={() => !waiting && onClose()}>
      <DialogTitle>Mô tả và ảnh vị trí</DialogTitle>
      <DialogClose onClick={onClose} disabled={waiting} />

      <DialogContent>
        <Stack spacing={2} sx={{ pt: 1 }}>
          {!owner && <FlashAlert severity="info">Mô tả và ảnh thay đổi khi chủ cửa hàng xác nhận.</FlashAlert>}
          <Field
            id="location-description"
            label="Mô tả thực tế (không bắt buộc)"
            multiline
            minRows={3}
            value={description}
            onChange={(e) => setDescription(e.target.value)}
            slotProps={{
              htmlInput: { maxLength: 2000 }
            }}
          />

          <Stack direction="row" sx={{ gap: 1, flexWrap: 'wrap' }}>
            {keep.map((i) => (
              <Box key={i.product_location_image_id}>
                <Box
                  component="img"
                  src={i.image_url}
                  alt="Ảnh vị trí đã lưu"
                  sx={{
                    width: 100,
                    height: 80,
                    objectFit: 'cover'
                  }}
                />

                <Button size="small" onClick={() => setKeep(keep.filter((x) => x !== i))}>
                  Bỏ ảnh
                </Button>
              </Box>
            ))}
          </Stack>

          <PhotoPicker anyone keys={keys} onChange={setKeys} />

          {error && <Alert severity="error">{error}</Alert>}
        </Stack>
      </DialogContent>

      <DialogActions>
        <Button
          variant="contained"
          disabled={waiting || keep.length + keys.length > 8}
          onClick={async () => {
            setWaiting(true);

            try {
              await run(
                () =>
                  api(`/warehouse/locations/${location.product_location_id}`, {
                    method: 'PATCH',
                    body: {
                      description,
                      keepImageIds: keep.map((i) => i.product_location_image_id),
                      photoKeys: keys
                    }
                  }),
                owner ? 'Đã lưu thông tin vị trí.' : 'Đã gửi, chờ chủ cửa hàng xác nhận. Mô tả và ảnh chưa thay đổi.'
              );

              onClose();
            } catch (e) {
              setError(e.message);
            } finally {
              setWaiting(false);
            }
          }}
        >
          {owner ? 'Lưu thông tin' : 'Gửi yêu cầu'}
        </Button>
      </DialogActions>
    </Dialog>
  );
}

// Biểu tượng + màu cho 3 thẻ số liệu (cùng thứ tự với mảng số liệu)
const LOCATION_CARD_STYLE = [
  { Icon: DatabaseOutlined, tint: '#EEF2F6', color: '#0F172A', bar: null },
  { Icon: AppstoreOutlined, tint: '#ECFEFF', color: '#0E7490', bar: null },
  { Icon: InboxOutlined, tint: '#FFF7ED', color: '#B45309', bar: null },
  { Icon: InboxOutlined, tint: '#FFF7ED', color: '#B45309', bar: null },
  { Icon: ClockCircleOutlined, tint: '#FFF7ED', color: '#B45309', bar: null }
];

/** Câu mô tả một yêu cầu của Family (xếp / chuyển / sửa mô tả - ảnh). */
function requestText(data, l) {
  const v = data.variants.find((x) => x.detail_id === l.detail_id);
  const item = v ? variantLabel(v) : 'Sản phẩm';
  const here = locationLabel(data, l.shelf_level_id);
  if (l.pending_action === 'PLACE') return `Xếp ${item} lên ${here}`;
  if (l.pending_action === 'MOVE')
    return l.pending_shelf_level_id
      ? `Chuyển ${item} từ ${here} sang ${locationLabel(data, l.pending_shelf_level_id)}`
      : `Bỏ ${item} khỏi ${here}`;
  return `Sửa mô tả / ảnh của ${item} tại ${here}`;
}

/** Một yêu cầu đang chờ: chủ cửa hàng Xác nhận / Hủy; Family (người gửi) Hủy yêu cầu. Kho chỉ đổi khi xác nhận. */
function RequestCard({ location: l }) {
  const { data, owner, run, busy } = useWarehouse();
  const { account } = useAuth();
  const current = data.images.filter((i) => i.product_location_id === l.product_location_id);
  const keep = l.pending_keep_image_ids;
  const dropped = keep ? current.filter((i) => !keep.includes(i.product_location_image_id)).length : 0;
  const newImages = l.pending_image_urls || [];
  /** Xác nhận hoặc hủy yêu cầu (POST .../request/{kind}), xong thì hiện câu báo {@code done}. */
  const act = (kind, done) =>
    run(() => api(`/warehouse/locations/${l.product_location_id}/request/${kind}`, { method: 'POST', body: {} }), done).catch(() => {});

  return (
    <Box sx={{ p: 1.5, border: '1px dashed', borderColor: 'warning.main', borderRadius: 1.5, bgcolor: 'warning.lighter' }}>
      <Typography variant="caption" sx={{ display: 'block', color: 'warning.dark', fontWeight: 600 }}>
        {owner ? 'Family đề xuất - chờ xác nhận' : 'Đã gửi - chờ duyệt'}
      </Typography>
      <Typography variant="subtitle2" sx={{ mt: 0.5 }}>
        {requestText(data, l)}
      </Typography>
      <Typography variant="caption" color="text.secondary" sx={{ display: 'block' }}>
        {l.requested_by_name || 'Family'} · {when(l.requested_at)}
      </Typography>
      {(l.pending_action === 'EDIT' || l.pending_description) && (
        <Typography variant="body2" sx={{ mt: 1, whiteSpace: 'pre-wrap' }}>
          {l.pending_action === 'EDIT' && (
            <>
              Mô tả cũ: {l.description || 'Chưa có mô tả'}
              {'\n'}
            </>
          )}
          Mô tả mới: {l.pending_description || 'Để trống'}
        </Typography>
      )}
      {dropped > 0 && (
        <Typography variant="body2" sx={{ mt: 0.5 }}>
          Bỏ {dropped} ảnh đang có
        </Typography>
      )}
      {newImages.length > 0 && (
        <Stack direction="row" sx={{ flexWrap: 'wrap', gap: 0.75, mt: 1 }}>
          {newImages.map((url) => (
            <Box component="a" href={url} target="_blank" rel="noreferrer" key={url}>
              <Box component="img" src={url} alt="Ảnh mới đề xuất" sx={{ width: 80, height: 64, objectFit: 'cover', borderRadius: 1 }} />
            </Box>
          ))}
        </Stack>
      )}
      <Stack direction="row" sx={{ gap: 1, mt: 1.5 }}>
        {owner && (
          <Button size="small" variant="contained" disabled={busy} onClick={() => act('approve', 'Đã xác nhận, kho đã cập nhật.')}>
            Xác nhận
          </Button>
        )}
        {(owner || l.requested_by === account?.id) && (
          <Button size="small" color="error" disabled={busy} onClick={() => act('cancel', 'Đã hủy yêu cầu. Vị trí trong kho giữ nguyên.')}>
            {owner ? 'Hủy' : 'Hủy yêu cầu'}
          </Button>
        )}
      </Stack>
    </Box>
  );
}

/**
 * Trang sơ đồ kho: danh sách / sơ đồ kệ, bảng hàng của tầng đang chọn, các yêu cầu đang chờ,
 * chế độ sửa bố cục (kéo thả kệ) cho chủ cửa hàng.
 */
export default function LocationsPage() {
  const { data, owner, busy, run, documents } = useWarehouse();
  // Bố cục kho không còn là trang riêng: chủ cửa hàng bấm "Sửa bố cục kho" ngay trên trang này.
  const [editLayout, setEditLayout] = useState(false);
  const [params, setParams] = useSearchParams();
  const [selected, setSelected] = useState(null);
  const [statusPick, setStatusPick] = useState(''); // bấm chip trạng thái: làm nổi các tầng có trạng thái đó
  const [rackForm, setRackForm] = useState(null);
  const [move, setMove] = useState(null);
  const [metadata, setMetadata] = useState(null);
  const [positions, setPositions] = useState({});
  const [layoutError, setLayoutError] = useState('');
  useAutoHide(layoutError, () => setLayoutError(''), ERROR_MS); // báo lỗi tự ẩn sau 6 giây

  const drag = useRef(null);
  const canvasScroll = useRef(null);

  const layout = useMemo(() => buildRackLayout(data.racks, data.tiers), [data.racks, data.tiers]);

  // ?receive=<mã phiếu nhập>: bước cất hàng khi xác nhận nhập kho (chọn tầng trên sơ đồ cho từng màu/size)
  const receiveId = Number(params.get('receive')) || null;
  const receiveDoc = receiveId ? (documents || []).find((d) => d.receipt_id === receiveId) : null;
  const [receivePlaces, setReceivePlaces] = useState({}); // detail_id -> [{ shelfId }]
  const [receiveCurrent, setReceiveCurrent] = useState(null); // màu/size đang chọn để đặt
  const [receiveHint, setReceiveHint] = useState('');
  useAutoHide(receiveHint, () => setReceiveHint(''));
  const receiving = Boolean(receiveDoc && receiveDoc.status === 'APPROVED' && !editLayout);
  // Vào trang: chọn sẵn màu/size đầu tiên
  useEffect(() => {
    if (receiving && receiveCurrent == null) setReceiveCurrent(receiveLines(receiveDoc)[0]?.detail_id ?? null);
  }, [receiving, receiveDoc, receiveCurrent]);
  // Bấm vào tầng khi đang cất hàng: chọn tầng đó cho màu/size đang chọn
  const placeOnTier = (t) => {
    const lines = receiveLines(receiveDoc);
    const line = lines.find((i) => i.detail_id === receiveCurrent);
    if (!line) return setReceiveHint('Chọn một màu/size trong khung "Cất hàng" trước.');
    if (!canHold(data, t)) return setReceiveHint('Tầng này đã đầy hoặc đang bảo trì, không xếp thêm hàng được. Chọn tầng khác.');
    // Kho không đếm số lượng theo kệ: bấm tầng = chọn kệ cho màu/size này (bấm lại tầng đã chọn thì bỏ chọn)
    const rows = receivePlaces[line.detail_id] || [];
    const next = rows.some((r) => r.shelfId === t.shelf_level_id)
      ? rows.filter((r) => r.shelfId !== t.shelf_level_id)
      : [...rows, { shelfId: t.shelf_level_id }];
    const all = { ...receivePlaces, [line.detail_id]: next };
    setReceivePlaces(all);
    // Vừa chọn kệ cho dòng này thì tự chuyển sang dòng tiếp theo chưa có kệ
    const pendingLine = next.length > rows.length && lines.find((i) => !(all[i.detail_id] || []).length);
    if (pendingLine) setReceiveCurrent(pendingLine.detail_id);
  };

  // Đang cất hàng: không viền các tầng đang chứa sẵn màu/size đó, chỉ tô tầng người dùng bấm chọn
  const selectedVariant = receiving ? '' : Number(params.get('variant')) || '';
  // ?back=... : trang chi tiết đã mở trang này (vd Tồn kho → Chi tiết). Chỉ nhận đường dẫn nội bộ của kho.
  const back = params.get('back');
  const backTo = back && back.startsWith('/warehouse/') ? back : null;

  const variant = data.variants.find((v) => v.detail_id === selectedVariant);

  // Ô Khu tạm đang có màu/size này (Khu tạm vẫn tính là chưa xếp lên kệ)
  const tempPlaces = (v) =>
    data.locations.filter(
      (l) =>
        l.detail_id === v.detail_id &&
        l.quantity > 0 &&
        isTempRack(data.racks.find((r) => r.rack_id === data.tiers.find((t) => t.shelf_level_id === l.shelf_level_id)?.rack_id))
    );
  // Xếp lên kệ chính: đang ở Khu tạm thì chuyển từ ô Khu tạm đó, chưa ở đâu thì xếp mới
  const startShelving = (v) => {
    const l = tempPlaces(v)[0];
    setMove(l ? { variant: v, mode: 'move', from: l.product_location_id, mainOnly: true } : { variant: v, mode: 'place', mainOnly: true });
  };

  // ?variant=..&move=1 (from Tồn kho) opens the existing place/move form for that variant.
  // ?variant=..&place=1 opens "Xếp lên kệ" with source = hàng chưa xếp of that variant.
  useEffect(() => {
    if (!variant) return;
    const place = params.get('place') === '1';
    if (!place && params.get('move') !== '1') return;
    if (place && Number(variant.unassigned_quantity) > 0) startShelving(variant);
    else setMove({ variant });
    const next = new URLSearchParams(params);
    next.delete('move');
    next.delete('place');
    setParams(next, { replace: true });
    // startShelving chỉ đọc dữ liệu hiện tại; effect chỉ chạy khi URL có ?place=1 / ?move=1
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [variant, params, setParams]);

  const tier = data.tiers.find((t) => t.shelf_level_id === selected);

  const contents = data.locations.filter((l) => l.shelf_level_id === selected && l.quantity > 0);
  // Yêu cầu của Family đang chờ chủ cửa hàng xác nhận (xếp / chuyển / sửa mô tả - ảnh)
  const requests = data.locations.filter((l) => l.pending_action);
  /** Các yêu cầu đang chờ liên quan tới một tầng (hàng đang ở đó hoặc sắp chuyển tới đó). */
  const requestsOn = (shelf) => requests.filter((l) => l.shelf_level_id === shelf || l.pending_shelf_level_id === shelf);
  const [showRequests, setShowRequests] = useState(false);

  const rack = data.racks.find((r) => r.rack_id === tier?.rack_id);

  // Bỏ tính năng ẩn: sơ đồ luôn hiện mọi kệ/tầng
  const visible = layout;

  const canvasWidth = Math.max(850, ...visible.map((r) => (positions[r.rack_id]?.x ?? r.x) + r.width + 40));

  const canvasHeight = Math.max(520, ...visible.map((r) => (positions[r.rack_id]?.y ?? r.y) + r.height + 40));

  /** Bỏ thao tác kéo đang dở, kệ về chỗ cũ trên màn hình. */
  const clearDrag = () => {
    drag.current = null;
    setPositions({});
  };

  /** Tính vị trí mới của kệ đang kéo theo con trỏ (tính cả cuộn trang), kẹp trong sơ đồ và hút vào lưới. */
  const targetAt = (e, d) => {
    /** Kẹp tọa độ trong 0..MAX_COORDINATE, làm tròn 2 chữ số. */
    const clamp = (v) => Math.round(Math.max(0, Math.min(MAX_COORDINATE, v)) * 100) / 100;

    return snapRack(
      {
        ...layout.find((r) => r.rack_id === d.id),
        x: clamp(d.x + e.clientX - d.startX + (canvasScroll.current?.scrollLeft || 0) - d.scrollLeft + window.scrollX - d.windowX),
        y: clamp(d.y + e.clientY - d.startY + (canvasScroll.current?.scrollTop || 0) - d.scrollTop + window.scrollY - d.windowY)
      },
      layout
    );
  };

  /** Kệ {@code id} đặt ở {@code point} có chồng lên kệ khác không; có thì trả kệ bị chồng. */
  const blockedAt = (id, point) =>
    findCollision(
      {
        ...layout.find((r) => r.rack_id === id),
        ...point
      },
      layout
    );

  /** Bắt đầu kéo một kệ (chỉ chủ cửa hàng, đang ở chế độ sửa bố cục, chuột trái). */
  const beginDrag = (e, r) => {
    if (!editLayout || !owner || busy || drag.current || e.button !== 0) {
      return;
    }

    e.currentTarget.setPointerCapture(e.pointerId);
    setLayoutError('');

    drag.current = {
      id: r.rack_id,
      pointerId: e.pointerId,
      startX: e.clientX,
      startY: e.clientY,
      x: r.x,
      y: r.y,
      scrollLeft: canvasScroll.current?.scrollLeft || 0,
      scrollTop: canvasScroll.current?.scrollTop || 0,
      windowX: window.scrollX,
      windowY: window.scrollY
    };
  };

  /** Đang kéo: dời kệ theo con trỏ trên màn hình (chưa lưu). */
  const updateDrag = (e) => {
    const d = drag.current;

    if (!d || e.pointerId !== d.pointerId) return;

    const point = targetAt(e, d);
    const conflict = blockedAt(d.id, point);

    if (conflict) {
      setLayoutError(`Vị trí đang bị kệ ${conflict.rack_code} chiếm. Kệ sẽ không được đặt chồng lên nhau.`);
      return;
    }

    setLayoutError('');
    setPositions({ [d.id]: point });
  };

  /**
   * Thả kệ: chồng lên kệ khác thì báo lỗi và giữ chỗ cũ; dời quá ít thì bỏ qua;
   * ngược lại lưu tọa độ mới (PUT /api/warehouse/racks/{id}).
   */
  const endDrag = async (e, r) => {
    const d = drag.current;

    if (!d || e.pointerId !== d.pointerId) return;

    drag.current = null;

    const point = targetAt(e, d);
    const conflict = blockedAt(d.id, point);

    if (conflict) {
      setLayoutError(`Không thể đặt kệ ${r.rack_code} chồng lên kệ ${conflict.rack_code}. Đã giữ vị trí cũ.`);
      setPositions({});
      return;
    }

    if (Math.abs(point.x - d.x) + Math.abs(point.y - d.y) < 3) {
      setPositions({});
      return;
    }

    setLayoutError('');
    setPositions({ [d.id]: point });

    try {
      await run(() =>
        api(`/warehouse/racks/${r.rack_id}`, {
          method: 'PUT',
          body: {
            code: r.rack_code,
            zone: r.zone || '',
            ...point,
            active: active(r.is_active)
          }
        })
      );
    } catch {
      // WarehouseContext hiển thị lỗi từ backend.
    } finally {
      setPositions({});
    }
  };

  /** Mở hộp thoại thêm kệ. */
  const addRack = () => {
    setLayoutError('');
    setRackForm({});
  };

  // Khu tạm: chỗ để hàng ngoài kệ (hàng để dưới sàn, phòng sau…) khi kệ đã đầy. Tạo được nhiều khu, mỗi khu một tên.
  const [tempName, setTempName] = useState(null); // null = hộp tạo Khu tạm đang đóng
  /** Tạo một Khu tạm mới (tên để trống = tự đặt "Khu tạm", "Khu tạm 2"...). */
  const addTempArea = () => {
    const name = tempName.trim();
    setLayoutError('');
    run(() => api('/warehouse/racks/temporary', { method: 'POST', body: { name: name || null } }))
      .then(() => setTempName(null))
      .catch(() => {
        // WarehouseContext hiển thị lỗi từ backend; hộp vẫn mở để sửa tên.
      });
  };

  // Khu tạm = chưa xếp lên kệ: màu/size đang ở Khu tạm, chưa có ở kệ chính nào
  const waiting = data.variants.filter((v) => Number(v.unassigned_quantity) > 0 && tempPlaces(v).length > 0);
  // Mỗi ô Khu tạm đang có màu/size là một dòng
  const inTemp = waiting.flatMap((v) => tempPlaces(v).map((l) => ({ v, l })));
  // Chủ cửa hàng bấm thẻ "Mặt hàng chưa xếp lên kệ" → mở danh sách để chọn mặt hàng cần xếp
  const [waitMenu, setWaitMenu] = useState(null);

  return (
    <>
      <Title
        title={editLayout ? 'Bố cục kho' : 'Vị trí lưu kho'}
        subtitle={
          editLayout
            ? 'Đặt kệ theo hướng trên, dưới, trái, phải; kéo thả để điều chỉnh.'
            : 'Chọn màu/size để tìm vị trí. Chọn một tầng để xem hàng và ảnh thực tế.'
        }
        action={
          <Stack direction="row" spacing={1} sx={{ flexWrap: 'wrap', gap: 1 }}>
            {backTo && !editLayout && (
              <Button variant="outlined" component={Link} to={backTo}>
                ← Quay lại chi tiết
              </Button>
            )}
            {owner &&
              (editLayout ? (
                <Stack direction="row" spacing={1} sx={{ flexWrap: 'wrap', gap: 1 }}>
                  <Button variant="outlined" onClick={addRack} disabled={busy}>
                    Thêm kệ
                  </Button>

                  <Button
                    variant="outlined"
                    color="warning"
                    onClick={() => setTempName('')}
                    disabled={busy}
                    title="Chỗ để hàng ngoài kệ (hàng để dưới sàn, phòng sau…) khi các kệ đã đầy"
                  >
                    Tạo Khu tạm
                  </Button>

                  <Button variant="contained" onClick={() => setEditLayout(false)} disabled={busy}>
                    Xong
                  </Button>
                </Stack>
              ) : (
                <Button variant="outlined" onClick={() => setEditLayout(true)} disabled={busy}>
                  Sửa bố cục kho
                </Button>
              ))}
          </Stack>
        }
      />

      {/* Thẻ số liệu kiểu thẻ trang Sản phẩm / Tồn kho (components/StatusCard), chỉ để xem: không bấm, không thanh tỷ lệ.
          Nội dung và cách tính giữ nguyên như khối Metrics cũ */}
      <Box
        sx={{
          display: 'grid',
          gridTemplateColumns: { xs: '1fr', sm: 'repeat(2, minmax(0, 1fr))', lg: `repeat(${owner ? 5 : 4}, minmax(0, 1fr))` },
          gap: 1.5,
          mb: 3
        }}
      >
        {[
          ['Kệ đang sử dụng', data.racks.filter((r) => active(r.is_active)).length, 'Trong một kho của cửa hàng'],
          [
            'Tầng đang sử dụng',
            data.tiers.filter((t) => active(t.is_active) && data.racks.some((r) => r.rack_id === t.rack_id && active(r.is_active))).length,
            'Có thể thay đổi theo bố cục'
          ],
          [
            'Tầng đã đầy / bảo trì',
            data.tiers.filter(
              (t) =>
                active(t.is_active) &&
                data.racks.some((r) => r.rack_id === t.rack_id && active(r.is_active)) &&
                ['FULL', 'MAINTENANCE'].includes(t.status)
            ).length,
            'Không nhận thêm hàng'
          ],
          [
            'Mặt hàng chưa xếp lên kệ',
            waiting.length,
            waiting.length ? 'Bấm để xếp lên kệ' : 'Hàng đã nằm hết trên kệ',
            waiting.length ? (e) => setWaitMenu(e.currentTarget) : undefined
          ],
          ...(owner
            ? [
                [
                  'Yêu cầu chờ duyệt',
                  requests.length,
                  requests.length ? 'Family đề xuất · bấm để xem' : 'Không có yêu cầu nào',
                  requests.length ? () => setShowRequests(true) : undefined
                ]
              ]
            : [])
        ].map(([label, value, hint, onClick], i) => (
          <StatusCard
            key={label}
            tab={{ key: label, label, ...LOCATION_CARD_STYLE[i] }}
            display={number(value)}
            hint={hint}
            onClick={onClick}
          />
        ))}
      </Box>
      <Menu anchorEl={waitMenu} open={Boolean(waitMenu)} onClose={() => setWaitMenu(null)}>
        {inTemp.map(({ v, l }) => (
          <MenuItem
            key={`t-${l.product_location_id}`}
            onClick={() => {
              setWaitMenu(null);
              setMove({ variant: v, mode: 'move', from: l.product_location_id, mainOnly: true });
            }}
          >
            {variantLabel(v)} ({locationLabel(data, l.shelf_level_id)})
          </MenuItem>
        ))}
      </Menu>

      {/* Phiếu không còn ở bước nhập kho / đang tải: chỉ hiện thông báo phía trên */}
      {receiveId && !editLayout && !receiving && (
        <ReceivePlacement
          doc={receiveDoc}
          places={receivePlaces}
          setPlaces={setReceivePlaces}
          current={receiveCurrent}
          setCurrent={setReceiveCurrent}
          hint={receiveHint}
        />
      )}

      {/* Đang cất hàng: danh sách màu/size cột trái (đứng yên khi cuộn), sơ đồ kho bên phải để bấm tầng ngay cạnh */}
      <Box
        sx={{
          display: 'grid',
          gridTemplateColumns: receiving ? { xs: '1fr', lg: '380px minmax(0,1fr)' } : '1fr',
          gap: 2.5,
          alignItems: 'start'
        }}
      >
        {receiving && (
          <Box
            sx={{
              position: { lg: 'sticky' },
              top: { lg: 64 },
              maxHeight: { lg: 'calc(100vh - 80px)' },
              display: 'flex',
              minHeight: 0
            }}
          >
            <ReceivePlacement
              doc={receiveDoc}
              places={receivePlaces}
              setPlaces={setReceivePlaces}
              current={receiveCurrent}
              setCurrent={setReceiveCurrent}
              hint={receiveHint}
            />
          </Box>
        )}
        <Box
          sx={{
            display: 'grid',
            gridTemplateColumns: {
              xs: '1fr',
              xl: receiving ? '1fr' : 'minmax(0,1fr) 310px'
            },
            gap: 2.5,
            minWidth: 0
          }}
        >
          <MainCard title="Sơ đồ kho 2D">
            {/* Nhắc màu/size đang xếp ngay trên sơ đồ, khỏi phải nhìn sang cột trái */}
            {receiving &&
              (() => {
                const line = receiveLines(receiveDoc).find((i) => i.detail_id === receiveCurrent);
                return (
                  <Alert severity={line ? 'info' : 'success'} sx={{ mb: 2 }}>
                    {line ? (
                      <>
                        Đang xếp: <b>{variantLabel(line)}</b>. Bấm vào một ô trên sơ đồ để chọn chỗ để, bấm lại ô đó để bỏ.
                      </>
                    ) : (
                      `Đã chọn chỗ để cho mọi màu/size. Bấm "${owner ? 'Xác nhận nhập kho' : 'Gửi chủ cửa hàng'}" ở cột bên trái.`
                    )}
                  </Alert>
                );
              })()}
            {/* Đang cất hàng khi nhập kho: ẩn ô tìm kiếm, chỉ tập trung vào các màu/size của phiếu */}
            {!receiving && (
              <>
                <Stack direction={{ xs: 'column', sm: 'row' }} spacing={2} sx={{ mb: 2 }}>
                  <Box sx={{ flex: 1 }}>
                    {/* Gõ tên, màu, size hoặc mã để tìm; xóa ô tìm = xem toàn bộ kho. */}
                    <Field label="Tìm vị trí theo sản phẩm / màu / size">
                      <Autocomplete
                        size="small"
                        options={data.variants}
                        value={variant || null}
                        onChange={(_, v) => {
                          const next = new URLSearchParams(params);
                          v ? next.set('variant', v.detail_id) : next.delete('variant');
                          setParams(next, { replace: true });
                        }}
                        getOptionLabel={(v) => variantLabel(v)}
                        isOptionEqualToValue={(a, b) => a.detail_id === b.detail_id}
                        filterOptions={(options, { inputValue }) => {
                          const words = inputValue.toLowerCase().trim().split(/\s+/).filter(Boolean);
                          return options
                            .filter((v) => {
                              const text = `${variantLabel(v)} ${v.barcode || ''}`.toLowerCase();
                              return words.every((w) => text.includes(w));
                            })
                            .slice(0, 100);
                        }}
                        renderOption={(props, v) => (
                          <li {...props} key={v.detail_id}>
                            <Stack direction="row" spacing={1} sx={{ width: '100%', justifyContent: 'space-between' }}>
                              <span>{variantLabel(v)}</span>
                              <Typography variant="caption" color="text.secondary" sx={{ whiteSpace: 'nowrap' }}>
                                {v.barcode ? `${v.barcode} · ` : ''}tồn {number(v.stock_quantity)}
                              </Typography>
                            </Stack>
                          </li>
                        )}
                        noOptionsText="Không tìm thấy hàng phù hợp"
                        renderInput={(input) => (
                          <TextField
                            {...input}
                            placeholder="Gõ tên sản phẩm, màu, size hoặc mã để tìm · để trống = xem toàn bộ kho"
                            slotProps={{
                              ...input.slotProps,
                              htmlInput: { ...input.slotProps?.htmlInput, 'aria-label': 'Tìm vị trí theo sản phẩm / màu / size' }
                            }}
                          />
                        )}
                      />
                    </Field>
                  </Box>
                </Stack>

                {variant && (
                  <Alert severity="info" sx={{ mb: 2 }}>
                    {variantLabel(variant)} · Tổng tồn {number(variant.stock_quantity)}
                    {Number(variant.unassigned_quantity) > 0 && ' · Chưa xếp kệ'}
                    {Number(variant.unassigned_quantity) > 0 && (
                      <Button size="small" onClick={() => startShelving(variant)}>
                        Xếp lên kệ
                      </Button>
                    )}
                    {/* Family: gửi yêu cầu, chủ cửa hàng xác nhận mới đổi */}
                    <Button size="small" onClick={() => setMove({ variant })}>
                      Xếp / chuyển vị trí
                    </Button>
                  </Alert>
                )}
              </>
            )}

            <Stack
              direction="row"
              sx={{
                flexWrap: 'wrap',
                gap: 1,
                mb: 2
              }}
            >
              {['AVAILABLE', 'FULL', 'MAINTENANCE'].map((s) => (
                <Box
                  key={s}
                  component="span"
                  role="button"
                  tabIndex={0}
                  aria-pressed={statusPick === s}
                  title={statusPick === s ? 'Bấm lần nữa để bỏ làm nổi' : 'Bấm để làm nổi các tầng có trạng thái này'}
                  onClick={() => setStatusPick((p) => (p === s ? '' : s))}
                  onKeyDown={(e) => (e.key === 'Enter' || e.key === ' ') && (e.preventDefault(), setStatusPick((p) => (p === s ? '' : s)))}
                  sx={{
                    cursor: 'pointer',
                    borderRadius: 1,
                    outline: statusPick === s ? '2px solid' : 'none',
                    outlineColor: 'primary.main',
                    outlineOffset: 2
                  }}
                >
                  <Status value={s} />
                </Box>
              ))}

              {/* Chỉ là chú thích, không bấm được: để chìm hơn các chip trạng thái */}
              {receiving ? (
                <>
                  {/* Đang cất hàng: gợi ý tầng đang có sẵn màu/size đang chọn, và tầng đã bấm chọn để đặt */}
                  <Chip
                    size="small"
                    label="Viền xanh: ô đang có sẵn món này"
                    variant="outlined"
                    color="primary"
                    aria-disabled
                    sx={{ pointerEvents: 'none', cursor: 'default', bgcolor: 'primary.lighter' }}
                  />
                  <Chip
                    size="small"
                    label="Nền xanh lá: ô bạn đã chọn để cất"
                    variant="outlined"
                    color="success"
                    aria-disabled
                    sx={{ pointerEvents: 'none', cursor: 'default', bgcolor: 'success.lighter' }}
                  />
                </>
              ) : null}
            </Stack>

            {layoutError && (
              <TimedAlert severity="warning" onClose={() => setLayoutError('')} sx={{ mb: 2 }}>
                {layoutError}
              </TimedAlert>
            )}

            <Box
              ref={canvasScroll}
              sx={{
                overflow: 'auto',
                maxHeight: 740,
                border: '1px solid',
                borderColor: 'divider',
                bgcolor: 'grey.50',
                borderRadius: 1
              }}
            >
              <Box
                sx={{
                  position: 'relative',
                  width: canvasWidth,
                  height: canvasHeight,
                  backgroundImage: 'radial-gradient(#cfd6df .8px, transparent .8px)',
                  backgroundSize: '20px 20px'
                }}
              >
                {!visible.length && <Typography sx={{ p: 4 }}>Chưa có kệ. Chủ cửa hàng bấm “Sửa bố cục kho” để thêm kệ.</Typography>}

                {visible.map((r) => (
                  <Box
                    key={r.rack_id}
                    data-rack-id={r.rack_id}
                    data-rack-code={r.rack_code}
                    sx={{
                      position: 'absolute',
                      width: r.width,
                      height: r.height,
                      boxSizing: 'border-box',
                      display: 'flex',
                      flexDirection: 'column',
                      left: positions[r.rack_id]?.x ?? r.x,
                      top: positions[r.rack_id]?.y ?? r.y,
                      bgcolor: 'background.paper',
                      // Khu tạm: viền nét đứt màu cam, để phân biệt với kệ thật
                      border: isTempRack(r) ? '2px dashed' : '1px solid',
                      borderColor: isTempRack(r) ? 'warning.main' : 'grey.300',
                      borderRadius: 1,
                      boxShadow: 1,
                      opacity: active(r.is_active) ? 1 : 0.5
                    }}
                  >
                    <Box
                      role={editLayout && owner ? 'button' : undefined}
                      tabIndex={editLayout && owner ? 0 : undefined}
                      aria-label={`Vị trí kệ ${r.rack_code}. Dùng nút Sửa kệ để chọn vị trí.`}
                      onPointerDown={(e) => beginDrag(e, r)}
                      onPointerMove={updateDrag}
                      onPointerUp={(e) => endDrag(e, r)}
                      onPointerCancel={clearDrag}
                      onLostPointerCapture={() => {
                        if (drag.current) clearDrag();
                      }}
                      sx={{
                        p: 1.5,
                        height: RACK_HEADER,
                        boxSizing: 'border-box',
                        flexShrink: 0,
                        overflow: 'hidden',
                        userSelect: 'none',
                        bgcolor: isTempRack(r) ? 'warning.lighter' : 'grey.100',
                        cursor: owner && editLayout ? 'grab' : 'default',
                        touchAction: owner && editLayout ? 'none' : 'auto'
                      }}
                    >
                      <Typography variant="h5" noWrap title={isTempRack(r) ? r.rack_code : `Kệ ${r.rack_code}`}>
                        {isTempRack(r) ? r.rack_code : `Kệ ${r.rack_code}`}
                      </Typography>

                      <Typography variant="caption" color="text.secondary" noWrap component="div" title={r.zone || 'Kho cửa hàng'}>
                        {r.zone || 'Kho cửa hàng'}
                      </Typography>
                    </Box>

                    <Stack
                      spacing={RACK_TIER_GAP / 8}
                      sx={{
                        p: 0.75,
                        flex: 1,
                        minHeight: 0,
                        overflow: 'hidden'
                      }}
                    >
                      {data.tiers
                        .filter((t) => t.rack_id === r.rack_id)
                        .sort((a, b) => b.level_number - a.level_number)
                        .map((t) => {
                          const locations = data.locations.filter((l) => l.shelf_level_id === t.shelf_level_id);

                          const hit = selectedVariant && locations.some((l) => l.detail_id === selectedVariant && l.quantity > 0);

                          // Đang chọn một trạng thái: tầng khớp được viền đậm, tầng khác mờ đi
                          const picked = statusPick && t.status === statusPick;
                          const dimmed = statusPick && !picked;
                          // Đang cất hàng: tầng đã chọn cho màu/size đang đặt được tô xanh lá
                          const chosenHere = receiving && (receivePlaces[receiveCurrent] || []).some((p) => p.shelfId === t.shelf_level_id);
                          // Đang cất hàng: gợi ý tầng đang có sẵn màu/size đang chọn (viền xanh, chưa phải đã chọn)
                          const suggestedHere =
                            receiving && !chosenHere && locations.some((l) => l.detail_id === receiveCurrent && l.quantity > 0);

                          // Đang sửa bố cục: nút xóa cạnh từng tầng; tầng còn hàng thì không xóa được
                          const tierItems = locations.filter((l) => l.quantity > 0).length;
                          const tierButton = (
                            <Button
                              key={t.shelf_level_id}
                              onClick={() => {
                                setSelected(t.shelf_level_id);
                                if (receiving) placeOnTier(t);
                                // Đang sửa bố cục: bấm vào tầng là sửa tên / số / trạng thái của tầng đó.
                                if (editLayout && owner) setRackForm({ tier: t, rackId: t.rack_id });
                              }}
                              title={editLayout && owner ? `Sửa tầng ${tierName(r, t)}` : undefined}
                              aria-pressed={selected === t.shelf_level_id}
                              sx={{
                                minHeight: RACK_TIER,
                                height: RACK_TIER,
                                flexShrink: 0,
                                overflow: 'hidden',
                                justifyContent: 'space-between',
                                border: suggestedHere
                                  ? '2px solid'
                                  : selected === t.shelf_level_id || hit || picked || chosenHere
                                    ? '2px solid'
                                    : '1px solid',
                                borderColor: chosenHere
                                  ? 'success.main'
                                  : suggestedHere
                                    ? 'primary.main'
                                    : picked
                                      ? { AVAILABLE: 'success.main', FULL: 'error.main', MAINTENANCE: 'warning.main' }[t.status] ||
                                        'grey.700'
                                      : selected === t.shelf_level_id || hit
                                        ? 'primary.main'
                                        : 'divider',
                                boxShadow: picked || chosenHere ? 3 : 'none',
                                bgcolor: chosenHere
                                  ? 'success.lighter'
                                  : t.status === 'FULL'
                                    ? 'error.lighter'
                                    : t.status === 'MAINTENANCE'
                                      ? 'warning.lighter'
                                      : hit || suggestedHere
                                        ? 'primary.lighter'
                                        : 'background.paper',
                                opacity: dimmed ? 0.3 : active(t.is_active) ? 1 : 0.45,
                                px: 1
                              }}
                            >
                              <Typography
                                variant="subtitle2"
                                noWrap
                                sx={{
                                  minWidth: 0,
                                  flex: 1,
                                  textAlign: 'left'
                                }}
                                title={tierName(r, t)}
                              >
                                {editLayout && owner && <EditOutlined style={{ fontSize: 12, marginRight: 4 }} />}
                                {tierName(r, t)}
                              </Typography>

                              <Typography
                                variant="caption"
                                color="text.secondary"
                                noWrap
                                sx={{
                                  ml: 0.5,
                                  flexShrink: 0
                                }}
                              >
                                {requestsOn(t.shelf_level_id).length ? (
                                  <Box component="span" sx={{ color: 'warning.dark', fontWeight: 600 }}>
                                    Chờ duyệt
                                  </Box>
                                ) : isTempRack(r) && tierItems > 0 ? (
                                  <Box component="span" sx={{ color: 'warning.dark' }}>
                                    Chờ lên kệ
                                  </Box>
                                ) : (
                                  statusLabel[t.status]
                                )}
                              </Typography>
                            </Button>
                          );
                          if (!(editLayout && owner)) return tierButton;
                          return (
                            <Stack
                              key={t.shelf_level_id}
                              direction="row"
                              spacing={0.5}
                              sx={{
                                height: RACK_TIER,
                                flexShrink: 0,
                                alignItems: 'center',
                                '& > .MuiButton-root': { flex: 1, minWidth: 0 }
                              }}
                            >
                              {tierButton}
                              <Box
                                component="span"
                                title={
                                  tierItems > 0
                                    ? `${tierName(r, t)} còn ${number(tierItems)} mặt hàng nên chưa xóa được. Hãy chuyển hết hàng đi trước.`
                                    : `Xóa ${tierName(r, t)}`
                                }
                              >
                                <IconButton
                                  size="small"
                                  color="error"
                                  disabled={tierItems > 0}
                                  aria-label={`Xóa ${tierName(r, t)}`}
                                  onClick={() => setRackForm({ tier: t, rackId: t.rack_id, startDelete: true })}
                                >
                                  <DeleteOutlined style={{ fontSize: 14 }} />
                                </IconButton>
                              </Box>
                            </Stack>
                          );
                        })}
                    </Stack>

                    <Box
                      sx={{
                        height: RACK_FOOTER,
                        flexShrink: 0,
                        boxSizing: 'border-box',
                        overflow: 'hidden'
                      }}
                    >
                      {editLayout && owner && (
                        <Stack direction="row" sx={{ p: 0.5 }}>
                          <Button
                            size="small"
                            onClick={() =>
                              setRackForm({
                                rack: {
                                  ...r,
                                  coordinate_x: r.x,
                                  coordinate_y: r.y
                                }
                              })
                            }
                          >
                            Sửa kệ
                          </Button>

                          <Button size="small" onClick={() => setRackForm({ rackId: r.rack_id })}>
                            Thêm tầng
                          </Button>
                        </Stack>
                      )}
                    </Box>
                  </Box>
                ))}
              </Box>
            </Box>

            <Typography variant="caption" color="text.secondary" sx={{ display: 'block', mt: 1 }}>
              Tầng cao hiển thị phía trên; tầng 1 nằm dưới. Kéo thanh cuộn để xem các kệ ngoài khung.
            </Typography>
          </MainCard>

          <MainCard title={tier ? `Vị trí ${locationLabel(data, tier.shelf_level_id)}` : 'Thông tin vị trí'}>
            <Stack spacing={2}>
              {tier ? (
                <>
                  <Status value={tier.status} />

                  <Typography color="text.secondary">Khu vực: {rack?.zone || 'Kho cửa hàng'}</Typography>

                  {editLayout && owner && (
                    <Button
                      variant="outlined"
                      onClick={() =>
                        setRackForm({
                          tier,
                          rackId: tier.rack_id
                        })
                      }
                    >
                      Sửa tầng / trạng thái
                    </Button>
                  )}

                  {requestsOn(tier.shelf_level_id).map((l) => (
                    <RequestCard key={`req-${l.product_location_id}`} location={l} />
                  ))}

                  {!contents.length && <Typography color="text.secondary">Chưa có hàng tại tầng này.</Typography>}

                  {contents.length > 0 && (
                    <Box sx={{ maxHeight: 460, overflowY: 'auto', pr: 1 }}>
                      {contents.map((l) => {
                        const v = data.variants.find((x) => x.detail_id === l.detail_id);

                        return (
                          <Box
                            key={l.product_location_id}
                            sx={{
                              borderTop: '1px solid',
                              borderColor: 'divider',
                              pt: 2
                            }}
                          >
                            <Typography variant="subtitle2">{v ? variantLabel(v) : 'Sản phẩm không còn trong danh sách'}</Typography>

                            <Typography color="text.secondary" sx={{ whiteSpace: 'pre-wrap' }}>
                              {l.description || 'Chưa có mô tả'}
                            </Typography>

                            <Stack
                              direction="row"
                              sx={{
                                flexWrap: 'wrap',
                                gap: 0.75,
                                my: 1
                              }}
                            >
                              {data.images
                                .filter((i) => i.product_location_id === l.product_location_id)
                                .map((i) => (
                                  <Box component="a" href={i.image_url} target="_blank" rel="noreferrer" key={i.product_location_image_id}>
                                    <Box
                                      component="img"
                                      src={i.image_url}
                                      alt={`Ảnh tại ${locationLabel(data, l.shelf_level_id)}`}
                                      sx={{
                                        width: 100,
                                        height: 80,
                                        objectFit: 'cover',
                                        borderRadius: 1
                                      }}
                                    />
                                  </Box>
                                ))}
                            </Stack>

                            {/* Đang có yêu cầu chờ duyệt ở dòng này thì chưa gửi thêm được */}
                            {!l.pending_action && (
                              <Stack direction="row" sx={{ flexWrap: 'wrap' }}>
                                {v && (
                                  <Button
                                    size="small"
                                    onClick={() =>
                                      setMove({
                                        variant: v,
                                        mode: 'move',
                                        from: l.product_location_id
                                      })
                                    }
                                  >
                                    Chuyển vị trí
                                  </Button>
                                )}

                                <Button size="small" onClick={() => setMetadata(l)}>
                                  Sửa mô tả / ảnh
                                </Button>
                              </Stack>
                            )}
                          </Box>
                        );
                      })}
                    </Box>
                  )}

                  {variant && tier.status === 'AVAILABLE' && (
                    <Button
                      variant="contained"
                      onClick={() =>
                        setMove({
                          variant,
                          selectedShelf: tier.shelf_level_id
                        })
                      }
                    >
                      Xếp hàng đang chọn vào đây
                    </Button>
                  )}
                </>
              ) : (
                <Typography color="text.secondary">Chọn một tầng trên sơ đồ để xem số lượng, mô tả và ảnh thực tế.</Typography>
              )}
            </Stack>
          </MainCard>
        </Box>
      </Box>

      {tempName !== null && owner && (
        <Dialog open fullWidth maxWidth="xs" onClose={() => !busy && setTempName(null)}>
          <DialogTitle>Tạo Khu tạm</DialogTitle>
          <DialogContent>
            <Typography variant="body2" color="text.secondary" sx={{ mb: 2 }}>
              Khu tạm là chỗ để hàng ngoài kệ, ví dụ hàng để dưới sàn hoặc ở phòng sau. Khu tạm luôn nhận hàng, có sẵn 3 ô, muốn thêm ô thì
              bấm &quot;Thêm tầng&quot;.
            </Typography>
            <TextField
              autoFocus
              fullWidth
              label="Tên khu tạm"
              placeholder="Ví dụ: Sàn kho, Phòng sau"
              helperText="Để trống thì app tự đặt tên Khu tạm, Khu tạm 2…"
              value={tempName}
              onChange={(e) => setTempName(e.target.value)}
              onKeyDown={(e) => e.key === 'Enter' && !busy && addTempArea()}
              slotProps={{ htmlInput: { maxLength: 40 } }}
            />
          </DialogContent>
          <DialogActions>
            <Button onClick={() => setTempName(null)} disabled={busy}>
              Hủy
            </Button>
            <Button variant="contained" onClick={addTempArea} disabled={busy}>
              Tạo
            </Button>
          </DialogActions>
        </Dialog>
      )}

      {rackForm && owner && <RackForm {...rackForm} onClose={() => setRackForm(null)} />}

      {move && <MoveForm {...move} onClose={() => setMove(null)} />}

      {metadata && <MetadataForm location={metadata} onClose={() => setMetadata(null)} />}

      {showRequests && owner && (
        <Dialog open fullWidth maxWidth="sm" onClose={() => setShowRequests(false)}>
          <DialogTitle>Yêu cầu chờ duyệt</DialogTitle>
          <DialogClose onClick={() => setShowRequests(false)} />
          <DialogContent>
            <Stack spacing={1.5} sx={{ pt: 1 }}>
              {requests.length ? (
                requests.map((l) => <RequestCard key={l.product_location_id} location={l} />)
              ) : (
                <Typography color="text.secondary">Không còn yêu cầu nào.</Typography>
              )}
            </Stack>
          </DialogContent>
        </Dialog>
      )}
    </>
  );
}
