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
  MenuItem,
  Stack,
  TextField,
  Typography
} from '@mui/material';
import FlashAlert, { TimedAlert } from 'components/FlashAlert';

import { AppstoreOutlined, DatabaseOutlined, DeleteOutlined, EditOutlined, InboxOutlined, ShopOutlined } from '@ant-design/icons';
import StatusCard from 'components/StatusCard';
import MainCard from 'components/MainCard';
import { api } from 'services/http';
import { useWarehouse } from './WarehouseContext';
import {
  active,
  Choice,
  Field,
  PhotoPicker,
  Status,
  Title, DialogClose, useAutoHide, ERROR_MS } from './components';
import {
  locationLabel,
  tierName,
  number,
  statusLabel,
  variantLabel
} from './model';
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
import ReceivePlacement, { canHold, isShopRack, isTempRack, receiveLines } from './ReceivePlacement';

function RackForm({ rack, tier, rackId, startDelete = false, onClose }) {
  const { data, run } = useWarehouse();
  const [error, setError] = useState('');
  useAutoHide(error, () => setError(''), ERROR_MS); // báo lỗi tự ẩn sau 6 giây
  const isTier = rackId != null;
  // Tầng đang sửa còn hàng không (còn hàng thì không cho chuyển sang Bảo trì)
  const tierHasStock = Boolean(
    tier && data.locations.some((l) => l.shelf_level_id === tier.shelf_level_id && l.quantity > 0)
  );
  // Xóa kệ / tầng: chỉ khi không còn hàng (máy chủ kiểm tra lại)
  // startDelete: mở từ nút xóa cạnh tầng trên sơ đồ → hiện luôn bước xác nhận xóa
  const [confirmDelete, setConfirmDelete] = useState(startDelete);
  const [deleting, setDeleting] = useState(false);
  const deleteTarget = isTier ? tier : rack;
  const rackTierIds = rack ? data.tiers.filter((t) => t.rack_id === rack.rack_id).map((t) => t.shelf_level_id) : [];
  const hasStock = isTier
    ? tierHasStock
    : data.locations.some((l) => rackTierIds.includes(l.shelf_level_id) && l.quantity > 0);
  const deleteName = isTier ? (tier ? tierName(rack || data.racks.find((r) => r.rack_id === rackId), tier) : '') : `Kệ ${rack?.rack_code || ''}`;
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

  const layout = useMemo(
    () => buildRackLayout(data.racks, data.tiers),
    [data.racks, data.tiers]
  );

  const references = layout.filter(
    (r) => r.rack_id !== rack?.rack_id
  );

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
    direction: rack
      ? 'KEEP'
      : references.length
        ? 'RIGHT'
        : 'FIRST'
  };

  if (!rack && !isTier) {
    outer: for (const ref of references) {
      for (const direction of ['RIGHT', 'BELOW', 'LEFT', 'ABOVE']) {
        try {
          relativePlacement(
            candidate,
            layout,
            ref.rack_id,
            direction
          );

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

  const f = useFormik({
    initialValues: isTier
      ? {
          number: tier?.level_number || 1,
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

    validationSchema: isTier
      ? Yup.object({
          name: Yup.string().max(50, 'Tên tầng tối đa 50 ký tự.'),
          // Mỗi kệ tối đa 10 tầng
          number: Yup.number()
            .typeError('Số tầng phải là số.')
            .integer('Số tầng phải là số nguyên.')
            .min(1, 'Số tầng từ 1 đến 10.')
            .max(10, 'Số tầng từ 1 đến 10.')
            .required('Nhập số tầng.')
        })
      : Yup.object({
          // Mã kệ: chữ (có dấu), số, dấu cách, - hoặc _; tối đa 100 ký tự (dấu cách thừa tự gộp khi lưu)
          code: Yup.string()
            .trim()
            .max(100, 'Mã kệ tối đa 100 ký tự.')
            .matches(/^[\p{L}\p{M}\p{N} _-]+$/u, 'Mã kệ chỉ gồm chữ, số, dấu cách, dấu - hoặc _.')
            .required('Nhập mã kệ.'),
          direction: Yup.string()
            .oneOf([
              'KEEP',
              'FIRST',
              'RIGHT',
              'LEFT',
              'ABOVE',
              'BELOW'
            ])
            .required(),
          zone: Yup.string().max(50)
        }),

    onSubmit: async (values) => {
      setError('');

      try {
        const id = isTier
          ? tier?.shelf_level_id
          : rack?.rack_id;

        if (isTier) {
          const current = layout.find(
            (r) => r.rack_id === rackId
          );

          const next = {
            ...current,
            height: rackHeight(
              data.tiers.filter(
                (t) => t.rack_id === rackId
              ).length + (tier ? 0 : 1)
            )
          };

          const conflict = findCollision(next, layout);

          if (conflict) {
            throw new Error(
              `Thêm tầng sẽ vướng kệ ${conflict.rack_code}. Hãy chuyển kệ ra chỗ trống trước.`
            );
          }
        } else {
          relativePlacement(
            candidate,
            layout,
            values.referenceId,
            values.direction
          );
        }

        await run(
          () =>
            api(
              isTier
                ? `/warehouse/racks/${rackId}/tiers${id ? `/${id}` : ''}`
                : `/warehouse/racks${id ? `/${id}` : ''}/relative`,
              {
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
                      referenceRackId:
                        values.direction === 'KEEP' ||
                        values.direction === 'FIRST'
                          ? null
                          : Number(values.referenceId)
                    }
              }
            ),
          'Đã lưu cấu hình kho.'
        );

        onClose();
      } catch (e) {
        setError(e.message);
      }
    }
  });

  let placementMessage = null;

  if (
    !isTier &&
    references.length &&
    f.values.direction !== 'KEEP'
  ) {
    try {
      const preview = relativePlacement(
        candidate,
        layout,
        f.values.referenceId,
        f.values.direction
      );

      const ref = references.find(
        (r) => r.rack_id === Number(f.values.referenceId)
      );

      const labels = {
        RIGHT: 'bên phải',
        LEFT: 'bên trái',
        ABOVE: 'phía trên',
        BELOW: 'phía dưới'
      };

      placementMessage = {
        text:
          `Kệ sẽ được đặt ${labels[f.values.direction]} kệ ${ref.rack_code}, căn thẳng và chừa lối đi.` +
          (
            preview.shifted
              ? ' Sơ đồ sẽ tự chừa thêm chỗ ở mép.'
              : ''
          )
      };
    } catch (e) {
      placementMessage = {
        error: true,
        text: e.message
      };
    }
  }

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
    <Dialog
      open
      fullWidth
      maxWidth="sm"
      onClose={() => !f.isSubmitting && onClose()}
    >
      <Box component="form" onSubmit={f.handleSubmit} sx={{ display: 'flex', flexDirection: 'column', minHeight: 0 }}>
        <DialogTitle>
          {isTier
            ? tier
              ? 'Sửa tầng'
              : 'Thêm tầng'
            : rack
              ? 'Sửa kệ'
              : 'Thêm kệ'}
        </DialogTitle>
        <DialogClose onClick={onClose} disabled={f.isSubmitting} />

        <DialogContent>
          <Stack spacing={2} sx={{ pt: 1 }}>
            {isTier ? (
              <>
                {field('name', 'Tên tầng (không bắt buộc · để trống = mã kệ + số tầng, vd A2)')}
                {field('number', 'Số tầng (1–10)', 'number', { min: 1, max: 10, step: 1 })}

                <Choice
                  label="Trạng thái tầng"
                  name="status"
                  value={f.values.status}
                  onChange={f.handleChange}
                >
                  {[
                    'AVAILABLE',
                    'FULL',
                    'MAINTENANCE'
                  ].map((s) => (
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
                    <Choice
                      label="Đặt kệ ở đâu?"
                      name="direction"
                      value={f.values.direction}
                      onChange={f.handleChange}
                    >
                      {rack && (
                        <MenuItem value="KEEP">
                          Giữ nguyên vị trí
                        </MenuItem>
                      )}
                      <MenuItem value="RIGHT">Bên phải</MenuItem>
                      <MenuItem value="LEFT">Bên trái</MenuItem>
                      <MenuItem value="ABOVE">Phía trên</MenuItem>
                      <MenuItem value="BELOW">Phía dưới</MenuItem>
                    </Choice>

                    {f.values.direction !== 'KEEP' && (
                      <Choice
                        label="So với kệ"
                        name="referenceId"
                        value={f.values.referenceId}
                        onChange={f.handleChange}
                      >
                        {references.map((r) => (
                          <MenuItem
                            key={r.rack_id}
                            value={r.rack_id}
                          >
                            Kệ {r.rack_code}
                          </MenuItem>
                        ))}
                      </Choice>
                    )}
                  </>
                ) : (
                  <FlashAlert severity="info">
                    {rack
                      ? 'Giữ nguyên vị trí kệ.'
                      : 'Đây là kệ đầu tiên. Hệ thống tự đặt vào sơ đồ.'}
                  </FlashAlert>
                )}

                {placementMessage && (
                  <TimedAlert
                    severity={
                      placementMessage.error
                        ? 'warning'
                        : 'info'
                    }
                  >
                    {placementMessage.text}
                  </TimedAlert>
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
          <Button
            type="submit"
            variant="contained"
            disabled={f.isSubmitting || deleting}
          >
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
 * mode = 'place': xếp hàng chưa lên kệ (vd hàng khách trả về) lên kệ; nguồn cố định là hàng chưa lên kệ.
 * mode = 'move': chuyển từ một tầng (nguồn cố định là dòng hàng của tầng đó).
 * Không truyền mode: form chung, được chọn nguồn.
 */
export function MoveForm({ variant, selectedShelf, from, mode, onClose }) {
  const { data, run, owner } = useWarehouse();
  const [error, setError] = useState('');
  useAutoHide(error, () => setError(''), ERROR_MS); // báo lỗi tự ẩn sau 6 giây
  const requestKey = useRef(crypto.randomUUID());
  const lockSource = mode === 'place' || mode === 'move';

  const sourceOf = (fromLocationId) =>
    data.locations.find(
      (l) => l.product_location_id === Number(fromLocationId)
    );

  // Số chiếc tối đa chuyển được: số đang ở kệ nguồn, hoặc số chưa lên kệ khi xếp từ hàng chưa lên kệ
  const available = (fromLocationId) =>
    fromLocationId ? Number(sourceOf(fromLocationId)?.quantity || 0) : Number(variant.unassigned_quantity || 0);

  const f = useFormik({
    initialValues: {
      fromLocationId: mode === 'place' ? '' : from || '',
      toShelfId: selectedShelf || '',
      quantity: available(mode === 'place' ? '' : from || '') || '',
      description: '',
      photoKeys: []
    },

    validateOnMount: true,

    validate: (values) => {
      const errors = {};

      if (!values.toShelfId) {
        errors.toShelfId = 'Chọn vị trí đích.';
      } else if (
        values.toShelfId === UNASSIGNED &&
        !values.fromLocationId
      ) {
        errors.toShelfId = 'Hãy chọn một tầng.';
      }

      const max = available(values.fromLocationId);
      const qty = Number(values.quantity);
      if (!Number.isInteger(qty) || qty < 1) {
        errors.quantity = 'Nhập số chiếc cần chuyển (từ 1 trở lên).';
      } else if (qty > max) {
        errors.quantity = values.fromLocationId
          ? `Kệ nguồn chỉ còn ${max} chiếc.`
          : `Chỉ còn ${max} chiếc chưa lên kệ.`;
      }

      return errors;
    },

    onSubmit: async (values) => {
      setError('');

      try {
        await run(
          () =>
            // Chỉ chủ cửa hàng được xếp / chuyển kệ
            api('/warehouse/moves', {
              method: 'POST',
              body: {
                detailId: variant.detail_id,
                fromLocationId: values.fromLocationId
                  ? Number(values.fromLocationId)
                  : null,
                toShelfId:
                  values.toShelfId === UNASSIGNED
                    ? null
                    : Number(values.toShelfId),
                quantity: Number(values.quantity),
                description: values.description,
                photoKeys: values.photoKeys,
                requestKey: requestKey.current
              }
            }),
          'Đã sắp xếp vị trí.'
        );

        onClose();
      } catch (e) {
        setError(e.message);
      }
    }
  });

  const currentFrom = f.values.fromLocationId
    ? sourceOf(f.values.fromLocationId)
    : undefined;

  const toShelf =
    f.values.toShelfId && f.values.toShelfId !== UNASSIGNED;

  const existing = data.locations.find(
    (l) =>
      l.detail_id === variant.detail_id &&
      l.shelf_level_id === Number(f.values.toShelfId)
  );

  const needMetadata =
    toShelf &&
    (
      !existing ||
      !existing.description?.trim() ||
      !data.images.some(
        (i) =>
          i.product_location_id === existing.product_location_id
      )
    );

  const title =
    mode === 'place'
      ? 'Xếp lên kệ'
      : mode === 'move'
        ? 'Chuyển vị trí'
        : 'Xếp / chuyển vị trí';

  return (
    <Dialog
      open
      fullWidth
      maxWidth="md"
      onClose={() => !f.isSubmitting && onClose()}
    >
      <Box component="form" onSubmit={f.handleSubmit} sx={{ display: 'flex', flexDirection: 'column', minHeight: 0 }}>
        <DialogTitle>
          {title} · {variantLabel(variant)}
        </DialogTitle>
        <DialogClose onClick={onClose} disabled={f.isSubmitting} />

        <DialogContent>
          <Stack spacing={2} sx={{ pt: 1 }}>
            <FlashAlert severity="info">
              Chuyển số chiếc sang kệ khác, tổng tồn không đổi.
              {!owner && ' Kho cập nhật khi chủ cửa hàng xác nhận.'}
            </FlashAlert>

            <Choice
              label="Chuyển từ"
              value={f.values.fromLocationId}
              disabled={lockSource}
              onChange={(e) => {
                f.setFieldValue('fromLocationId', e.target.value);
                f.setFieldValue('quantity', available(e.target.value) || '');
              }}
            >
              <MenuItem value="">
                Hàng chưa lên kệ (còn {Number(variant.unassigned_quantity || 0)} chiếc)
              </MenuItem>

              {data.locations
                .filter(
                  (l) =>
                    l.detail_id === variant.detail_id &&
                    l.quantity > 0
                )
                .map((l) => (
                  <MenuItem
                    key={l.product_location_id}
                    value={l.product_location_id}
                  >
                    {locationLabel(data, l.shelf_level_id)} · {l.quantity} chiếc
                  </MenuItem>
                ))}
            </Choice>

            <Choice
              label="Chuyển đến"
              value={f.values.toShelfId}
              onChange={(e) =>
                f.setFieldValue('toShelfId', e.target.value)
              }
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
                    data.racks.some(
                      (r) =>
                        r.rack_id === t.rack_id &&
                        active(r.is_active)
                    ) &&
                    t.shelf_level_id !== currentFrom?.shelf_level_id
                )
                .map((t) => (
                  <MenuItem
                    key={t.shelf_level_id}
                    value={t.shelf_level_id}
                  >
                    {locationLabel(data, t.shelf_level_id)}
                  </MenuItem>
                ))}

              {f.values.fromLocationId && (
                <MenuItem
                  value={UNASSIGNED}
                  sx={{ fontStyle: 'italic', color: 'text.secondary' }}
                >
                  Bỏ khỏi kệ này (thành hàng chưa lên kệ)
                </MenuItem>
              )}
            </Choice>

            <Field
              id="move-qty"
              label="Số chiếc chuyển"
              name="quantity"
              type="number"
              value={f.values.quantity}
              onChange={f.handleChange}
              error={Boolean(f.errors.quantity)}
              helperText={f.errors.quantity || `Tối đa ${available(f.values.fromLocationId)} chiếc`}
              slotProps={{ htmlInput: { min: 1, max: available(f.values.fromLocationId) } }}
            />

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
                  keys={f.values.photoKeys}
                  title="Ảnh thực tế tại vị trí (không bắt buộc · JPG/PNG, tối đa 5 MB/ảnh)"
                  onChange={(keys) =>
                    f.setFieldValue('photoKeys', keys)
                  }
                />
              </>
            )}

            {error && <Alert severity="error">{error}</Alert>}
          </Stack>
        </DialogContent>

        <DialogActions>

          <Button
            type="submit"
            variant="contained"
            disabled={
              f.isSubmitting ||
              !f.isValid
            }
          >
            {owner ? 'Lưu vị trí' : 'Gửi yêu cầu'}
          </Button>
        </DialogActions>
      </Box>
    </Dialog>
  );
}

function MetadataForm({ location, onClose }) {
  const { data, run } = useWarehouse();
  const [description, setDescription] = useState(
    location.description || ''
  );
  const [keys, setKeys] = useState([]);
  const [keep, setKeep] = useState(
    data.images.filter(
      (i) =>
        i.product_location_id === location.product_location_id
    )
  );
  const [error, setError] = useState('');
  useAutoHide(error, () => setError(''), ERROR_MS); // báo lỗi tự ẩn sau 6 giây
  const [waiting, setWaiting] = useState(false);

  return (
    <Dialog
      open
      fullWidth
      maxWidth="sm"
      onClose={() => !waiting && onClose()}
    >
      <DialogTitle>Mô tả và ảnh vị trí</DialogTitle>
      <DialogClose onClick={onClose} disabled={waiting} />

      <DialogContent>
        <Stack spacing={2} sx={{ pt: 1 }}>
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

          <Stack
            direction="row"
            sx={{ gap: 1, flexWrap: 'wrap' }}
          >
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

                <Button
                  size="small"
                  onClick={() =>
                    setKeep(keep.filter((x) => x !== i))
                  }
                >
                  Bỏ ảnh
                </Button>
              </Box>
            ))}
          </Stack>

          <PhotoPicker keys={keys} onChange={setKeys} />

          {error && <Alert severity="error">{error}</Alert>}
        </Stack>
      </DialogContent>

      <DialogActions>

        <Button
          variant="contained"
          disabled={
            waiting ||
            keep.length + keys.length > 8
          }
          onClick={async () => {
            setWaiting(true);

            try {
              await run(
                () =>
                  api(
                    `/warehouse/locations/${location.product_location_id}`,
                    {
                      method: 'PATCH',
                      body: {
                        description,
                        keepImageIds: keep.map(
                          (i) => i.product_location_image_id
                        ),
                        photoKeys: keys
                      }
                    }
                  ),
                'Đã lưu thông tin vị trí.'
              );

              onClose();
            } catch (e) {
              setError(e.message);
            } finally {
              setWaiting(false);
            }
          }}
        >
          Lưu thông tin
        </Button>
      </DialogActions>
    </Dialog>
  );
}

// Biểu tượng + màu cho 4 thẻ số liệu (cùng thứ tự với mảng số liệu)
const LOCATION_CARD_STYLE = [
  { Icon: DatabaseOutlined, tint: '#EEF2F6', color: '#0F172A', bar: null },
  { Icon: AppstoreOutlined, tint: '#ECFEFF', color: '#0E7490', bar: null },
  { Icon: InboxOutlined, tint: '#FFF7ED', color: '#B45309', bar: null },
  { Icon: ShopOutlined, tint: '#F0FDF4', color: '#15803D', bar: null }
];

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

  const layout = useMemo(
    () => buildRackLayout(data.racks, data.tiers),
    [data.racks, data.tiers]
  );

  // ?receive=<mã phiếu nhập>: bước cất hàng khi xác nhận nhập kho (chọn tầng trên sơ đồ cho từng màu/size)
  const receiveId = Number(params.get('receive')) || null;
  const receiveDoc = receiveId ? (documents || []).find((d) => d.receipt_id === receiveId) : null;
  const [receivePlaces, setReceivePlaces] = useState({}); // detail_id -> [{ shelfId, quantity }]
  const [receiveCurrent, setReceiveCurrent] = useState(null); // màu/size đang chọn để đặt
  const [receiveHint, setReceiveHint] = useState('');
  useAutoHide(receiveHint, () => setReceiveHint(''));
  const receiving = Boolean(receiveDoc && receiveDoc.status === 'APPROVED' && !editLayout);
  // Vào trang: chọn sẵn màu/size đầu tiên
  useEffect(() => {
    if (receiving && receiveCurrent == null) setReceiveCurrent(receiveLines(receiveDoc)[0]?.detail_id ?? null);
  }, [receiving, receiveDoc, receiveCurrent]);
  // Bấm vào tầng khi đang cất hàng: đặt phần còn lại của màu/size đang chọn vào tầng đó
  const placeOnTier = (t) => {
    const lines = receiveLines(receiveDoc);
    const line = lines.find((i) => i.detail_id === receiveCurrent);
    if (!line) return setReceiveHint('Chọn một màu/size trong khung "Cất hàng" trước.');
    if (!canHold(data, t)) return setReceiveHint('Tầng này đã đầy hoặc đang bảo trì, không xếp thêm hàng được. Chọn tầng khác.');
    // Bấm tầng = thêm kệ cho màu/size này với số còn lại chưa xếp (sửa số ở khung "Cất hàng"); bấm lại tầng đã chọn thì bỏ chọn
    const rows = receivePlaces[line.detail_id] || [];
    const placed = rows.reduce((sum, r) => sum + Number(r.quantity || 0), 0);
    if (!rows.some((r) => r.shelfId === t.shelf_level_id) && placed >= line.need)
      return setReceiveHint(`Đã xếp đủ ${line.need} chiếc. Muốn chia sang kệ này thì giảm số ở kệ khác trước.`);
    const next = rows.some((r) => r.shelfId === t.shelf_level_id)
      ? rows.filter((r) => r.shelfId !== t.shelf_level_id)
      : [...rows, { shelfId: t.shelf_level_id, quantity: line.need - placed }];
    const all = { ...receivePlaces, [line.detail_id]: next };
    setReceivePlaces(all);
    // Màu/size này đã xếp đủ thì tự chuyển sang dòng tiếp theo chưa xếp đủ
    const full = (i) => (all[i.detail_id] || []).reduce((sum, r) => sum + Number(r.quantity || 0), 0) === i.need;
    const pendingLine = next.length > rows.length && full(line) && lines.find((i) => !full(i));
    if (pendingLine) setReceiveCurrent(pendingLine.detail_id);
  };

  // Đang cất hàng: không viền các tầng đang chứa sẵn màu/size đó, chỉ tô tầng người dùng bấm chọn
  const selectedVariant = receiving ? '' : Number(params.get('variant')) || '';
  // ?back=... : trang chi tiết đã mở trang này (vd Tồn kho → Chi tiết). Chỉ nhận đường dẫn nội bộ của kho.
  const back = params.get('back');
  const backTo = back && back.startsWith('/warehouse/') ? back : null;

  const variant = data.variants.find(
    (v) => v.detail_id === selectedVariant
  );

  // ?variant=..&move=1 (from Tồn kho) opens the existing place/move form for that variant.
  // ?variant=..&place=1 opens "Xếp lên kệ" with source = hàng chưa xếp of that variant.
  useEffect(() => {
    if (!variant || !owner) return;
    const place = params.get('place') === '1';
    if (!place && params.get('move') !== '1') return;
    setMove(
      place && Number(variant.unassigned_quantity) > 0
        ? { variant, mode: 'place' }
        : { variant }
    );
    const next = new URLSearchParams(params);
    next.delete('move');
    next.delete('place');
    setParams(next, { replace: true });
  }, [variant, owner, params, setParams]);

  const tier = data.tiers.find(
    (t) => t.shelf_level_id === selected
  );

  const contents = data.locations.filter(
    (l) =>
      l.shelf_level_id === selected &&
      l.quantity > 0
  );

  const rack = data.racks.find(
    (r) => r.rack_id === tier?.rack_id
  );

  // Bỏ tính năng ẩn: sơ đồ luôn hiện mọi kệ/tầng
  const visible = layout;

  const canvasWidth = Math.max(
    850,
    ...visible.map(
      (r) =>
        (positions[r.rack_id]?.x ?? r.x) +
        r.width +
        40
    )
  );

  const canvasHeight = Math.max(
    520,
    ...visible.map(
      (r) =>
        (positions[r.rack_id]?.y ?? r.y) +
        r.height +
        40
    )
  );

  const clearDrag = () => {
    drag.current = null;
    setPositions({});
  };

  const targetAt = (e, d) => {
    const clamp = (v) =>
      Math.round(
        Math.max(0, Math.min(MAX_COORDINATE, v)) * 100
      ) / 100;

    return snapRack(
      {
        ...layout.find((r) => r.rack_id === d.id),
        x: clamp(
          d.x +
          e.clientX -
          d.startX +
          (canvasScroll.current?.scrollLeft || 0) -
          d.scrollLeft +
          window.scrollX -
          d.windowX
        ),
        y: clamp(
          d.y +
          e.clientY -
          d.startY +
          (canvasScroll.current?.scrollTop || 0) -
          d.scrollTop +
          window.scrollY -
          d.windowY
        )
      },
      layout
    );
  };

  const blockedAt = (id, point) =>
    findCollision(
      {
        ...layout.find((r) => r.rack_id === id),
        ...point
      },
      layout
    );

  const beginDrag = (e, r) => {
    if (
      !editLayout ||
      !owner ||
      busy ||
      drag.current ||
      e.button !== 0
    ) {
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

  const updateDrag = (e) => {
    const d = drag.current;

    if (!d || e.pointerId !== d.pointerId) return;

    const point = targetAt(e, d);
    const conflict = blockedAt(d.id, point);

    if (conflict) {
      setLayoutError(
        `Vị trí đang bị kệ ${conflict.rack_code} chiếm. Kệ sẽ không được đặt chồng lên nhau.`
      );
      return;
    }

    setLayoutError('');
    setPositions({ [d.id]: point });
  };

  const endDrag = async (e, r) => {
    const d = drag.current;

    if (!d || e.pointerId !== d.pointerId) return;

    drag.current = null;

    const point = targetAt(e, d);
    const conflict = blockedAt(d.id, point);

    if (conflict) {
      setLayoutError(
        `Không thể đặt kệ ${r.rack_code} chồng lên kệ ${conflict.rack_code}. Đã giữ vị trí cũ.`
      );
      setPositions({});
      return;
    }

    if (
      Math.abs(point.x - d.x) +
      Math.abs(point.y - d.y) < 3
    ) {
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

  const addRack = () => {
    setLayoutError('');
    setRackForm({});
  };

  // Khu tạm: chỗ để hàng ngoài kệ (hàng để dưới sàn, phòng sau…) khi kệ đã đầy; tạo được nhiều khu, mỗi khu một tên
  const [tempName, setTempName] = useState(null); // null = hộp tạo Khu tạm đang đóng
  const addTempArea = () => {
    const name = tempName.trim();
    setLayoutError('');
    run(() => api('/warehouse/racks/temporary', { method: 'POST', body: { name: name || null } }))
      .then(() => setTempName(null))
      .catch(() => {
        // WarehouseContext hiển thị lỗi từ backend; hộp vẫn mở để sửa tên.
      });
  };

  // Cửa hàng: hàng đang bày bán; mỗi kho một khu
  const shopRack = data.racks.find((r) => active(r.is_active) && isShopRack(r));
  const addShopArea = () => {
    setLayoutError('');
    run(() => api('/warehouse/racks/store', { method: 'POST' }));
  };

  // Hàng đã vào kho nhưng chưa lên kệ nào (hàng cũ, hàng trả về…): xếp lên kệ khi có chỗ
  const waiting = data.variants.filter((v) => Number(v.unassigned_quantity) > 0);

  // Số lượng thực tế = Cửa hàng + kệ chính + Khu tạm (+ hàng chờ xếp kệ còn sót), để đối chiếu khi kiểm kê
  const rackOfTier = new Map(data.tiers.map((t) => [t.shelf_level_id, t.rack_id]));
  const rackById = new Map(data.racks.map((r) => [r.rack_id, r]));
  const totals = { shop: 0, shelf: 0, temp: 0 };
  for (const l of data.locations) {
    const q = Number(l.quantity || 0);
    if (q <= 0) continue;
    const r = rackById.get(rackOfTier.get(l.shelf_level_id));
    if (!r || !active(r.is_active)) continue;
    totals[isShopRack(r) ? 'shop' : isTempRack(r) ? 'temp' : 'shelf'] += q;
  }
  const waitingTotal = waiting.reduce((sum, v) => sum + Number(v.unassigned_quantity), 0);

  return (
    <>
      <Title
        title={
          editLayout
            ? 'Bố cục kho'
            : 'Vị trí lưu kho'
        }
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
            <Stack
              direction="row"
              spacing={1}
              sx={{ flexWrap: 'wrap', gap: 1 }}
            >
              <Button
                variant="outlined"
                onClick={addRack}
                disabled={busy}
              >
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

              {!shopRack && (
                <Button
                  variant="outlined"
                  color="success"
                  onClick={addShopArea}
                  disabled={busy}
                  title="Chỗ để hàng đang bày bán ngoài cửa hàng, để biết cửa hàng đang có bao nhiêu sản phẩm"
                >
                  Tạo khu Cửa hàng
                </Button>
              )}

              <Button
                variant="contained"
                onClick={() => setEditLayout(false)}
                disabled={busy}
              >
                Xong
              </Button>
            </Stack>
          ) : (
            <Button
              variant="outlined"
              onClick={() => setEditLayout(true)}
              disabled={busy}
            >
              Sửa bố cục kho
            </Button>
          ))}
          </Stack>
        }
      />

      {/* Thẻ số liệu kiểu thẻ trang Sản phẩm / Tồn kho (components/StatusCard), chỉ để xem: không bấm, không thanh tỷ lệ.
          Nội dung và cách tính giữ nguyên như khối Metrics cũ */}
      <Box sx={{ display: 'grid', gridTemplateColumns: { xs: '1fr', sm: 'repeat(2, minmax(0, 1fr))', lg: 'repeat(4, minmax(0, 1fr))' }, gap: 1.5, mb: 3 }}>
        {[
          [
              'Kệ đang sử dụng',
              data.racks.filter(
                (r) => active(r.is_active)
              ).length,
              'Trong một kho của cửa hàng'
            ],
            [
              'Tầng đang sử dụng',
              data.tiers.filter(
                (t) =>
                  active(t.is_active) &&
                  data.racks.some(
                    (r) =>
                      r.rack_id === t.rack_id &&
                      active(r.is_active)
                  )
              ).length,
              'Có thể thay đổi theo bố cục'
            ],
            [
              'Tầng đã đầy / bảo trì',
              data.tiers.filter(
                (t) =>
                  active(t.is_active) &&
                  data.racks.some(
                    (r) =>
                      r.rack_id === t.rack_id &&
                      active(r.is_active)
                  ) &&
                  ['FULL', 'MAINTENANCE'].includes(t.status)
              ).length,
              'Không nhận thêm hàng'
            ],
            [
              'Số lượng thực tế',
              totals.shop + totals.shelf + totals.temp + waitingTotal,
              `Cửa hàng ${number(totals.shop)} · Trên kệ ${number(totals.shelf)} · Khu tạm ${number(totals.temp)}` +
                (waitingTotal > 0 ? ` · Chờ xếp kệ ${number(waitingTotal)}` : '') +
                (shopRack ? '' : ' (chưa có khu Cửa hàng)')
            ]
        ].map(([label, value, hint], i) => (
          <StatusCard
            key={label}
            tab={{ key: label, label, ...LOCATION_CARD_STYLE[i] }}
            display={number(value)}
            hint={hint}
          />
        ))}
      </Box>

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

      {!receiving && !editLayout && waiting.length > 0 && (
        <Alert severity="warning" sx={{ mb: 2.5 }}>
          <Typography variant="subtitle2" sx={{ mb: 1 }}>
            Hàng chờ xếp kệ: {number(waitingTotal)} chiếc đã vào kho, vẫn bán
            được nhưng chưa nằm trên kệ nào.{owner ? ' Khi có chỗ, bấm vào từng dòng để xếp lên kệ.' : ''}
          </Typography>
          <Stack direction="row" sx={{ flexWrap: 'wrap', gap: 1 }}>
            {waiting.map((v) => (
              <Chip
                key={v.detail_id}
                variant="outlined"
                color="warning"
                label={`${variantLabel(v)}: ${number(v.unassigned_quantity)} chiếc`}
                onClick={owner ? () => setMove({ variant: v, mode: 'place' }) : undefined}
                sx={{ bgcolor: 'background.paper' }}
              />
            ))}
          </Stack>
        </Alert>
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
          {receiving && (() => {
            const line = receiveLines(receiveDoc).find((i) => i.detail_id === receiveCurrent);
            return (
              <Alert severity={line ? 'info' : 'success'} sx={{ mb: 2 }}>
                {line
                  ? <>Đang xếp: <b>{variantLabel(line)}</b> ({number(line.need)} chiếc). Bấm vào tầng để cất vào đó, bấm lại để bỏ.</>
                  : 'Chọn một màu/size ở cột bên trái rồi bấm vào tầng để cất hàng.'}
              </Alert>
            );
          })()}
          {/* Đang cất hàng khi nhập kho: ẩn ô tìm kiếm, chỉ tập trung vào các màu/size của phiếu */}
          {!receiving && (
          <>
          <Stack
            direction={{ xs: 'column', sm: 'row' }}
            spacing={2}
            sx={{ mb: 2 }}
          >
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
              {variantLabel(variant)}
              {' '}· Tổng tồn {number(variant.stock_quantity)}
              {Number(variant.unassigned_quantity) > 0 &&
                ` · Chờ xếp kệ ${number(variant.unassigned_quantity)} chiếc`}

              {owner && Number(variant.unassigned_quantity) > 0 && (
                <Button
                  size="small"
                  onClick={() =>
                    setMove({ variant, mode: 'place' })
                  }
                >
                  Xếp lên kệ
                </Button>
              )}

              {/* Chỉ chủ cửa hàng được xếp / chuyển kệ */}
              {owner && (
                <Button
                  size="small"
                  onClick={() => setMove({ variant })}
                >
                  Xếp / chuyển vị trí
                </Button>
              )}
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
            {[
              'AVAILABLE',
              'FULL',
              'MAINTENANCE'
            ].map((s) => (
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
                  label="Viền xanh: tầng đang có sẵn màu/size này"
                  variant="outlined"
                  color="primary"
                  aria-disabled
                  sx={{ pointerEvents: 'none', cursor: 'default', bgcolor: 'primary.lighter' }}
                />
                <Chip
                  size="small"
                  label="Nền xanh lá: tầng đã chọn để đặt"
                  variant="outlined"
                  color="success"
                  aria-disabled
                  sx={{ pointerEvents: 'none', cursor: 'default', bgcolor: 'success.lighter' }}
                />
              </>
            ) : null}
          </Stack>

          {layoutError && (
            <TimedAlert
              severity="warning"
              onClose={() => setLayoutError('')}
              sx={{ mb: 2 }}
            >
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
                backgroundImage:
                  'radial-gradient(#cfd6df .8px, transparent .8px)',
                backgroundSize: '20px 20px'
              }}
            >
              {!visible.length && (
                <Typography sx={{ p: 4 }}>
                  Chưa có kệ. Chủ cửa hàng bấm “Sửa bố cục kho”
                  để thêm kệ.
                </Typography>
              )}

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
                    // Khu tạm: viền nét đứt màu cam; Cửa hàng: viền xanh lá, để phân biệt với kệ thật
                    border: isTempRack(r) ? '2px dashed' : isShopRack(r) ? '2px solid' : '1px solid',
                    borderColor: isTempRack(r) ? 'warning.main' : isShopRack(r) ? 'success.main' : 'grey.300',
                    borderRadius: 1,
                    boxShadow: 1,
                    opacity: active(r.is_active) ? 1 : 0.5
                  }}
                >
                  <Box
                    role={
                      editLayout && owner
                        ? 'button'
                        : undefined
                    }
                    tabIndex={
                      editLayout && owner
                        ? 0
                        : undefined
                    }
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
                      bgcolor: isTempRack(r) ? 'warning.lighter' : isShopRack(r) ? 'success.lighter' : 'grey.100',
                      cursor:
                        owner && editLayout
                          ? 'grab'
                          : 'default',
                      touchAction:
                        owner && editLayout
                          ? 'none'
                          : 'auto'
                    }}
                  >
                    <Typography
                      variant="h5"
                      noWrap
                      title={isTempRack(r) || isShopRack(r) ? r.rack_code : `Kệ ${r.rack_code}`}
                    >
                      {isTempRack(r) || isShopRack(r) ? r.rack_code : `Kệ ${r.rack_code}`}
                    </Typography>

                    <Typography
                      variant="caption"
                      color="text.secondary"
                      noWrap
                      component="div"
                      title={r.zone || 'Kho cửa hàng'}
                    >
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
                      .filter(
                        (t) => t.rack_id === r.rack_id
                      )
                      .sort(
                        (a, b) =>
                          b.level_number - a.level_number
                      )
                      .map((t) => {
                        const locations = data.locations.filter(
                          (l) =>
                            l.shelf_level_id === t.shelf_level_id
                        );

                        const hit =
                          selectedVariant &&
                          locations.some(
                            (l) =>
                              l.detail_id === selectedVariant &&
                              l.quantity > 0
                          );

                        // Đang chọn một trạng thái: tầng khớp được viền đậm, tầng khác mờ đi
                        const picked = statusPick && t.status === statusPick;
                        const dimmed = statusPick && !picked;
                        // Đang cất hàng: tầng đã chọn cho màu/size đang đặt được tô xanh lá
                        const chosenHere =
                          receiving && (receivePlaces[receiveCurrent] || []).some((p) => p.shelfId === t.shelf_level_id);
                        // Đang cất hàng: gợi ý tầng đang có sẵn màu/size đang chọn (viền xanh, chưa phải đã chọn)
                        const suggestedHere =
                          receiving &&
                          !chosenHere &&
                          locations.some((l) => l.detail_id === receiveCurrent && l.quantity > 0);

                        // Đang sửa bố cục: nút xóa cạnh từng tầng; tầng còn hàng thì không xóa được
                        const tierStock = locations.reduce((sum, l) => sum + Number(l.quantity || 0), 0);
                        const tierButton = (
                          <Button
                            key={t.shelf_level_id}
                            onClick={() => {
                              setSelected(t.shelf_level_id);
                              if (receiving) placeOnTier(t);
                              // Đang sửa bố cục: bấm vào tầng là sửa tên / số / trạng thái của tầng đó.
                              if (editLayout && owner)
                                setRackForm({ tier: t, rackId: t.rack_id });
                            }}
                            title={editLayout && owner ? `Sửa tầng ${tierName(r, t)}` : undefined}
                            aria-pressed={
                              selected === t.shelf_level_id
                            }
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
                              opacity:
                                dimmed ? 0.3 : active(t.is_active) ? 1 : 0.45,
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
                              {editLayout && owner && (
                                <EditOutlined style={{ fontSize: 12, marginRight: 4 }} />
                              )}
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
                              {statusLabel[t.status]}
                            </Typography>
                          </Button>
                        );
                        if (!(editLayout && owner)) return tierButton;
                        return (
                          <Stack
                            key={t.shelf_level_id}
                            direction="row"
                            spacing={0.5}
                            sx={{ height: RACK_TIER, flexShrink: 0, alignItems: 'center', '& > .MuiButton-root': { flex: 1, minWidth: 0 } }}
                          >
                            {tierButton}
                            <Box
                              component="span"
                              title={
                                tierStock > 0
                                  ? `${tierName(r, t)} còn ${number(tierStock)} chiếc hàng nên chưa xóa được. Hãy chuyển hết hàng đi trước.`
                                  : `Xóa ${tierName(r, t)}`
                              }
                            >
                              <IconButton
                                size="small"
                                color="error"
                                disabled={tierStock > 0}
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

                        <Button
                          size="small"
                          onClick={() =>
                            setRackForm({ rackId: r.rack_id })
                          }
                        >
                          Thêm tầng
                        </Button>
                      </Stack>
                    )}
                  </Box>
                </Box>
              ))}
            </Box>
          </Box>

          <Typography
            variant="caption"
            color="text.secondary"
            sx={{ display: 'block', mt: 1 }}
          >
            Tầng cao hiển thị phía trên; tầng 1 nằm dưới.
            Kéo thanh cuộn để xem các kệ ngoài khung.
          </Typography>
        </MainCard>

        <MainCard
          title={
            tier
              ? `Vị trí ${locationLabel(data, tier.shelf_level_id)}`
              : 'Thông tin vị trí'
          }
        >
          <Stack spacing={2}>
            {tier ? (
              <>
                <Status value={tier.status} />

                <Typography color="text.secondary">
                  Khu vực: {rack?.zone || 'Kho cửa hàng'}
                </Typography>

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

                {!contents.length && (
                  <Typography color="text.secondary">
                    Chưa có hàng tại tầng này.
                  </Typography>
                )}

                {contents.map((l) => {
                  const v = data.variants.find(
                    (x) => x.detail_id === l.detail_id
                  );

                  return (
                    <Box
                      key={l.product_location_id}
                      sx={{
                        borderTop: '1px solid',
                        borderColor: 'divider',
                        pt: 2
                      }}
                    >
                      <Typography variant="subtitle2">
                        {v
                          ? variantLabel(v)
                          : 'Sản phẩm không còn trong danh sách'}
                        {` · ${number(l.quantity)} chiếc`}
                      </Typography>

                      <Typography
                        color="text.secondary"
                        sx={{ whiteSpace: 'pre-wrap' }}
                      >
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
                          .filter(
                            (i) =>
                              i.product_location_id ===
                              l.product_location_id
                          )
                          .map((i) => (
                            <Box
                              component="a"
                              href={i.image_url}
                              target="_blank"
                              rel="noreferrer"
                              key={i.product_location_image_id}
                            >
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

                      {(
                        <Stack
                          direction="row"
                          sx={{ flexWrap: 'wrap' }}
                        >
                          {owner && v && (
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

                          {owner && (
                            <Button
                              size="small"
                              onClick={() => setMetadata(l)}
                            >
                              Sửa mô tả / ảnh
                            </Button>
                          )}
                        </Stack>
                      )}
                    </Box>
                  );
                })}

                {owner &&
                  variant &&
                  tier.status === 'AVAILABLE' && (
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
              <Typography color="text.secondary">
                Chọn một tầng trên sơ đồ để xem số lượng,
                mô tả và ảnh thực tế.
              </Typography>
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
              Khu tạm là chỗ để hàng ngoài kệ, ví dụ hàng để dưới sàn hoặc ở phòng sau. Khu tạm luôn nhận hàng, có sẵn 3 ô, muốn
              thêm ô thì bấm &quot;Thêm tầng&quot;.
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

      {rackForm && owner && (
        <RackForm
          {...rackForm}
          onClose={() => setRackForm(null)}
        />
      )}

      {move && owner && (
        <MoveForm
          {...move}
          onClose={() => setMove(null)}
        />
      )}

      {metadata && owner && (
        <MetadataForm
          location={metadata}
          onClose={() => setMetadata(null)}
        />
      )}
    </>
  );
}