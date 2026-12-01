import { useEffect, useMemo, useRef, useState } from 'react';
import { Pager } from 'features/account/components/Blocks';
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
  DialogActions,
  DialogContent,
  DialogTitle,
  MenuItem,
  Stack,
  TextField,
  Typography
} from '@mui/material';
import FlashAlert from 'components/FlashAlert';

import { AppstoreOutlined, DatabaseOutlined, EditOutlined, InboxOutlined, StopOutlined } from '@ant-design/icons';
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
  Title, DialogClose, useAutoHide } from './components';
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
import MoveRequestsPanel from './MoveRequestsPanel';
import ReceivePlacement, { canHold, receiveLines } from './ReceivePlacement';

function RackForm({ rack, tier, rackId, onClose }) {
  const { data, run } = useWarehouse();
  const [error, setError] = useState('');
  useAutoHide(error, () => setError('')); // báo lỗi tự ẩn sau 3 giây
  const isTier = rackId != null;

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
          status: tier?.status || 'AVAILABLE',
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
          number: Yup.number()
            .integer()
            .min(1)
            .max(50)
            .required()
        })
      : Yup.object({
          code: Yup.string()
            .matches(
              /^[\p{L}\p{N}_-]{1,20}$/u,
              'Mã kệ: tối đa 20 chữ/số, dấu - hoặc _.'
            )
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
                      code: values.code,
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

  const field = (name, label, type = 'text') => (
    <Field
      id={`rack-${name}`}
      label={label}
      name={name}
      value={f.values[name]}
      type={type}
      onChange={f.handleChange}
      error={f.touched[name] && Boolean(f.errors[name])}
      helperText={f.touched[name] && f.errors[name]}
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
                {field('number', 'Số tầng (1–50)', 'number')}

                <Choice
                  label="Trạng thái tầng"
                  name="status"
                  value={f.values.status}
                  onChange={f.handleChange}
                >
                  {[
                    'AVAILABLE',
                    'FULL',
                    'BLOCKED',
                    'MAINTENANCE'
                  ].map((s) => (
                    <MenuItem key={s} value={s}>
                      {statusLabel[s]}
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
                  <Alert
                    severity={
                      placementMessage.error
                        ? 'warning'
                        : 'info'
                    }
                  >
                    {placementMessage.text}
                  </Alert>
                )}
              </>
            )}

            {error && <Alert severity="error">{error}</Alert>}
          </Stack>
        </DialogContent>

        <DialogActions>
          <Button
            type="submit"
            variant="contained"
            disabled={f.isSubmitting}
          >
            Lưu
          </Button>
        </DialogActions>
      </Box>
    </Dialog>
  );
}

// Giá trị đích "Đưa về chưa xếp". Để trống ('') nghĩa là chưa chọn đích và bị chặn.
const UNASSIGNED = 'UNASSIGNED';

/**
 * mode = 'place': xếp hàng chưa xếp lên kệ (nguồn cố định là hàng chưa xếp).
 * mode = 'move': chuyển từ một tầng (nguồn cố định là dòng hàng của tầng đó).
 * Không truyền mode: form chung, được chọn nguồn.
 */
export function MoveForm({ variant, selectedShelf, from, mode, initialQuantity, onClose }) {
  const { data, run, owner } = useWarehouse();
  const [error, setError] = useState('');
  useAutoHide(error, () => setError('')); // báo lỗi tự ẩn sau 3 giây
  const requestKey = useRef(crypto.randomUUID());
  const lockSource = mode === 'place' || mode === 'move';

  const sourceOf = (fromLocationId) =>
    data.locations.find(
      (l) => l.product_location_id === Number(fromLocationId)
    );

  const availableOf = (fromLocationId) => {
    const src = fromLocationId ? sourceOf(fromLocationId) : null;
    return src
      ? Number(src.quantity)
      : Number(variant.unassigned_quantity);
  };

  const f = useFormik({
    initialValues: {
      fromLocationId: mode === 'place' ? '' : from || '',
      toShelfId: selectedShelf || '',
      // Mở từ phiếu nhập vừa nhận: điền sẵn số vừa nhận (không quá số đang chưa xếp).
      quantity: initialQuantity ? Math.max(1, Math.min(initialQuantity, Number(variant.unassigned_quantity) || 1)) : 1,
      description: '',
      photoKeys: []
    },

    validateOnMount: true,

    validate: (values) => {
      const errors = {};
      const quantity = Number(values.quantity);
      const available = availableOf(values.fromLocationId);

      if (!values.toShelfId) {
        errors.toShelfId = 'Chọn vị trí đích.';
      } else if (
        values.toShelfId === UNASSIGNED &&
        !values.fromLocationId
      ) {
        errors.toShelfId = 'Hàng đang ở chưa xếp; hãy chọn một tầng.';
      }

      if (values.quantity === '' || !Number.isInteger(quantity)) {
        errors.quantity = 'Số lượng phải là số nguyên.';
      } else if (quantity < 1) {
        errors.quantity = 'Số lượng tối thiểu là 1.';
      } else if (quantity > available) {
        errors.quantity = `Vượt số lượng nguồn hiện có (${number(available)}).`;
      }

      return errors;
    },

    onSubmit: async (values) => {
      setError('');

      try {
        await run(
          () =>
            // Owner: saved at once. Family: becomes a request the owner confirms.
            api(owner ? '/warehouse/moves' : '/warehouse/move-requests', {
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
          owner ? 'Đã sắp xếp vị trí.' : 'Đã gửi yêu cầu. Kho sẽ cập nhật khi chủ cửa hàng xác nhận.'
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

  const available = availableOf(f.values.fromLocationId);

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
              Chỉ đổi vị trí, tổng tồn không đổi.
              {!owner && ' Kho cập nhật khi chủ cửa hàng xác nhận.'}
            </FlashAlert>

            <Choice
              label="Lấy hàng từ"
              value={f.values.fromLocationId}
              disabled={lockSource}
              onChange={(e) =>
                f.setFieldValue('fromLocationId', e.target.value)
              }
            >
              <MenuItem value="">
                Chưa xếp vị trí ({number(variant.unassigned_quantity)})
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
                    {locationLabel(data, l.shelf_level_id)}
                    {' '}({number(l.quantity)})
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
                  Đưa về chưa xếp (không đặt trên kệ)
                </MenuItem>
              )}
            </Choice>

            <Field
              id="move-qty"
              label={`Số lượng (nguồn hiện có ${number(available)})`}
              name="quantity"
              type="number"
              value={f.values.quantity}
              onChange={f.handleChange}
              onBlur={f.handleBlur}
              error={Boolean(f.errors.quantity)}
              helperText={f.errors.quantity}
              slotProps={{
                htmlInput: { min: 1, max: available, step: 1 }
              }}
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
              !f.isValid ||
              available < 1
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
  useAutoHide(error, () => setError('')); // báo lỗi tự ẩn sau 3 giây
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
  { Icon: StopOutlined, tint: '#FEF2F2', color: '#DC2626', bar: null }
];

export default function LocationsPage() {
  const { data, owner, busy, run, documents } = useWarehouse();
  // Bố cục kho không còn là trang riêng: chủ cửa hàng bấm "Sửa bố cục kho" ngay trên trang này.
  const [editLayout, setEditLayout] = useState(false);
  const [params, setParams] = useSearchParams();
  const [selected, setSelected] = useState(null);
  const [unplacedPage, setUnplacedPage] = useState(0); // phân trang danh sách Hàng chưa xếp
  const [unplacedSize, setUnplacedSize] = useState(10);
  const [statusPick, setStatusPick] = useState(''); // bấm chip trạng thái: làm nổi các tầng có trạng thái đó
  const [rackForm, setRackForm] = useState(null);
  const [move, setMove] = useState(null);
  const [metadata, setMetadata] = useState(null);
  const [positions, setPositions] = useState({});
  const [layoutError, setLayoutError] = useState('');
  useAutoHide(layoutError, () => setLayoutError('')); // báo lỗi tự ẩn sau 3 giây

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
    if (!canHold(data, t)) return setReceiveHint('Tầng này đang đầy, bảo trì hoặc tạm khóa. Chọn tầng khác.');
    const rows = receivePlaces[line.detail_id] || [];
    const left = line.need - rows.reduce((n, r) => n + Number(r.quantity || 0), 0);
    if (left <= 0) return setReceiveHint(`${variantLabel(line)} đã đặt đủ. Sửa số ở từng tầng nếu muốn chia lại.`);
    const next = rows.some((r) => r.shelfId === t.shelf_level_id)
      ? rows.map((r) => (r.shelfId === t.shelf_level_id ? { ...r, quantity: Number(r.quantity || 0) + left } : r))
      : [...rows, { shelfId: t.shelf_level_id, quantity: left }];
    const all = { ...receivePlaces, [line.detail_id]: next };
    setReceivePlaces(all);
    // Đặt đủ dòng này thì tự chuyển sang dòng tiếp theo còn thiếu
    const pendingLine = lines.find((i) => (all[i.detail_id] || []).reduce((n, r) => n + Number(r.quantity || 0), 0) < i.need);
    if (pendingLine) setReceiveCurrent(pendingLine.detail_id);
  };

  const selectedVariant = (receiving && receiveCurrent) || Number(params.get('variant')) || '';
  // ?back=... : trang chi tiết đã mở trang này (vd Tồn kho → Chi tiết). Chỉ nhận đường dẫn nội bộ của kho.
  const back = params.get('back');
  const backTo = back && back.startsWith('/warehouse/') ? back : null;

  const variant = data.variants.find(
    (v) => v.detail_id === selectedVariant
  );

  // ?variant=..&move=1 (from Tồn kho) opens the existing place/move form for that variant.
  // ?variant=..&place=1 opens "Xếp lên kệ" with source = hàng chưa xếp of that variant.
  useEffect(() => {
    if (!variant) return;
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
  }, [variant, params, setParams]);

  const unplaced = data.variants.filter(
    (v) => Number(v.unassigned_quantity) > 0
  );
  // Trang đang xem của Hàng chưa xếp (lùi về trang cuối nếu danh sách ngắn lại)
  const unplacedFrom = Math.min(unplacedPage, Math.max(0, Math.ceil(unplaced.length / unplacedSize) - 1)) * unplacedSize;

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

  const tidy = async () => {
    setLayoutError('');

    try {
      await run(
        () =>
          api('/warehouse/racks/tidy', {
            method: 'POST'
          }),
        'Đã căn thẳng hàng và chừa lối đi giữa các kệ.'
      );
    } catch {
      // WarehouseContext hiển thị lỗi từ backend.
    }
  };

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
            ? 'Đặt kệ theo hướng trên, dưới, trái, phải; kéo thả để điều chỉnh hoặc xếp gọn theo hàng.'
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
                onClick={tidy}
                disabled={busy || !layout.length}
              >
                Xếp gọn theo hàng
              </Button>

              <Button
                variant="outlined"
                onClick={addRack}
                disabled={busy}
              >
                Thêm kệ
              </Button>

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
              'Chưa xếp vị trí',
              data.variants.reduce(
                (n, v) => n + Number(v.unassigned_quantity),
                0
              ),
              'Đã được tính trong tổng tồn'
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

      {!editLayout && <MoveRequestsPanel />}

      {/* Bước cất hàng khi xác nhận nhập kho: chọn tầng trên sơ đồ bên dưới */}
      {receiveId && !editLayout && (
        <ReceivePlacement
          doc={receiveDoc}
          places={receivePlaces}
          setPlaces={setReceivePlaces}
          current={receiveCurrent}
          setCurrent={setReceiveCurrent}
          hint={receiveHint}
        />
      )}

      <Box
        sx={{
          display: 'grid',
          gridTemplateColumns: {
            xs: '1fr',
            xl: 'minmax(0,1fr) 310px'
          },
          gap: 2.5
        }}
      >
        <MainCard title="Sơ đồ kho 2D">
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
              {' '}· Chưa xếp {number(variant.unassigned_quantity)}

              {Number(variant.unassigned_quantity) > 0 && (
                <Button
                  size="small"
                  onClick={() =>
                    setMove({ variant, mode: 'place' })
                  }
                >
                  Xếp lên kệ
                </Button>
              )}

              {/* Family can shelve too; the owner confirms the request. */}
              {(
                <Button
                  size="small"
                  onClick={() => setMove({ variant })}
                >
                  Xếp / chuyển vị trí
                </Button>
              )}
            </Alert>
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
              'BLOCKED',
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
            <Chip
              size="small"
              label="Viền xanh: vị trí tìm thấy"
              variant="outlined"
              aria-disabled
              sx={{ pointerEvents: 'none', cursor: 'default', opacity: 0.55, color: 'text.secondary', borderStyle: 'dashed' }}
            />
          </Stack>

          {layoutError && (
            <Alert
              severity="warning"
              onClose={() => setLayoutError('')}
              sx={{ mb: 2 }}
            >
              {layoutError}
            </Alert>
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
                    border: '1px solid',
                    borderColor: 'grey.300',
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
                      bgcolor: 'grey.100',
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
                      title={`Kệ ${r.rack_code}`}
                    >
                      Kệ {r.rack_code}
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

                        return (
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
                              border:
                                selected === t.shelf_level_id || hit || picked || chosenHere
                                  ? '2px solid'
                                  : '1px solid',
                              borderColor: chosenHere
                                ? 'success.main'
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
                                    : t.status === 'BLOCKED'
                                      ? 'grey.200'
                                      : hit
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
                              {number(
                                locations.reduce(
                                  (n, l) => n + l.quantity,
                                  0
                                )
                              )}
                              {' '}· {statusLabel[t.status]}
                            </Typography>
                          </Button>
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
                          : `#${l.detail_id}`}
                      </Typography>

                      <Typography sx={{ my: 1 }}>
                        Số lượng: <b>{number(l.quantity)}</b>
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

                {variant &&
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

      {!editLayout && (
        <MainCard
          title={`Hàng chưa xếp (${number(
            unplaced.reduce(
              (n, v) => n + Number(v.unassigned_quantity),
              0
            )
          )})`}
          sx={{ mt: 2.5 }}
        >
          {!unplaced.length ? (
            <Typography color="text.secondary">
              Toàn bộ hàng đã được xếp vị trí.
            </Typography>
          ) : (
            <Stack spacing={1}>
              {unplaced
                .slice(unplacedFrom, unplacedFrom + unplacedSize)
                .map((v) => (
                <Stack
                  key={v.detail_id}
                  direction="row"
                  sx={{
                    alignItems: 'center',
                    justifyContent: 'space-between',
                    gap: 1,
                    flexWrap: 'wrap',
                    borderTop: '1px solid',
                    borderColor: 'divider',
                    pt: 1
                  }}
                >
                  <Typography>
                    {variantLabel(v)}
                    {' '}· Chưa xếp{' '}
                    <b>{number(v.unassigned_quantity)}</b>
                    {' '}/ tổng tồn {number(v.stock_quantity)}
                  </Typography>

                  {(
                    <Button
                      size="small"
                      variant="outlined"
                      onClick={() =>
                        setMove({ variant: v, mode: 'place' })
                      }
                    >
                      Xếp lên kệ
                    </Button>
                  )}
                </Stack>
              ))}
              <Pager
                page={Math.min(unplacedPage, Math.max(0, Math.ceil(unplaced.length / unplacedSize) - 1))}
                total={unplaced.length}
                size={unplacedSize}
                noun="dòng"
                onPage={setUnplacedPage}
                onSize={(v) => (setUnplacedSize(v), setUnplacedPage(0))}
                sizeOptions={[10, 20, 50]}
              />
            </Stack>
          )}
        </MainCard>
      )}

      {rackForm && owner && (
        <RackForm
          {...rackForm}
          onClose={() => setRackForm(null)}
        />
      )}

      {move && (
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