import { useEffect, useMemo, useRef, useState } from 'react';
import { Link, Navigate, useLocation, useNavigate } from 'react-router-dom';
import {
  Alert,
  Autocomplete,
  Box,
  Button,
  Card,
  Checkbox,
  Chip,
  CircularProgress,
  Dialog,
  DialogActions,
  DialogContent,
  DialogTitle,
  Divider,
  FormControlLabel,
  IconButton,
  Radio,
  RadioGroup,
  Stack,
  TextField,
  Typography
} from '@mui/material';
import { TagOutlined, CloseOutlined, ShoppingCartOutlined, DownOutlined, StarFilled, StarOutlined, PlusOutlined, ArrowLeftOutlined, EnvironmentOutlined } from '@ant-design/icons';
import { StoreCrumb } from 'features/account/components/StoreAccount';
import { api } from 'services/http';
import { useAuth } from 'features/auth/AuthProvider';
import { toLocalPhone } from 'features/account/validation';
import { fetchProvinces, fetchWards } from './vnAddress';
import { takePendingBuyNow } from './checkout';
import { ordersApi } from 'features/order/api';
import PayOSPaymentModal from 'features/order/components/PayOSPaymentModal';
import { getPromotions } from 'services/promotionService';

// Phí ship do backend tính từ địa chỉ đã chọn (/checkout/shipping-fee): quãng đường đi từ cửa hàng không quá 5 km
// thì cửa hàng tự giao, miễn phí; còn lại theo giá GHN, GHN không trả lời được thì phí mặc định 30.000đ.

const PAYMENT_METHODS = [
  { value: 'COD', label: 'Thanh toán khi nhận hàng (COD)', hint: 'Trả tiền mặt cho nhân viên giao hàng.' },
  { value: 'ONLINE', label: 'Thanh toán trực tuyến (PayOS / VietQR)', hint: 'Quét mã VietQR chuyển khoản nhanh 24/7 qua mọi ứng dụng ngân hàng.' }
];

const NEW = 'new';
const ONE_OFF = 'one-off'; // địa chỉ chỉ dùng cho đơn này (không lưu vào sổ địa chỉ)
const STORAGE_KEY = 'thors:checkout';
const readStored = () => {
  // Bản dự phòng "Mua ngay" (localStorage) luôn bị lấy ra và xóa, để lần sau mở /checkout không hiện lại
  const pending = takePendingBuyNow();
  let stored = null;
  try {
    stored = JSON.parse(sessionStorage.getItem(STORAGE_KEY));
  } catch {
    stored = null;
  }
  if (stored) return stored;
  // sessionStorage bị mất (vd. sau khi đăng nhập Google): dùng bản dự phòng và ghi lại vào sessionStorage
  if (pending) {
    try {
      sessionStorage.setItem(STORAGE_KEY, JSON.stringify(pending));
    } catch {
      /* bỏ qua */
    }
  }
  return pending;
};

const money = (n) => `${new Intl.NumberFormat('vi-VN').format(n || 0)} ₫`;

const dateTimeText = (value) =>
  value ? new Date(value).toLocaleString('vi-VN', { hour: '2-digit', minute: '2-digit', day: '2-digit', month: '2-digit', year: 'numeric' }) : '—';

const pick = (obj, ...keys) => {
  for (const k of keys) if (obj?.[k] != null) return obj[k];
  return undefined;
};


function normalize(item) {
  const originalPrice = Number(pick(item, 'unitPrice', 'price') ?? 0);
  return {
    id: pick(item, 'id', 'cartItemId', 'variantId'),
    name: pick(item, 'productName', 'name', 'title') ?? 'Sản phẩm',
    image: pick(item, 'imageUrl', 'image', 'thumbnail', 'productImage'),
    size: pick(item, 'size', 'sizeName'),
    color: pick(item, 'color', 'colorName'),
    originalPrice,
    price: Number(item.salePrice ?? originalPrice),
    quantity: Number(pick(item, 'quantity', 'qty') ?? 1)
  };
}


function normalizeAddress(a) {
  return {
    id: pick(a, 'id', 'addressId'),
    name: pick(a, 'recipientName', 'recipient_name', 'receiverName') ?? '',
    phone: pick(a, 'phone') ?? '',
    province: pick(a, 'provinceName', 'province_name') ?? '',
    ward: pick(a, 'wardName', 'ward_name') ?? '',
    detail: pick(a, 'addressDetail', 'address_detail') ?? '',
    isDefault: Boolean(pick(a, 'isDefault', 'is_default'))
  };
}

const fullAddress = (a) => [a.detail, a.ward, a.province].filter(Boolean).join(', ');

// Mỗi tài khoản lưu tối đa 5 địa chỉ (khớp backend AddressService / ShippingAddressService)
const MAX_ADDRESSES = 5;

// Họ tên người nhận: chỉ chữ cái (có dấu tiếng Việt) và khoảng trắng, ít nhất 4 ký tự
const NAME_RE = /^[\p{L}\p{M}]+( [\p{L}\p{M}]+)*$/u;
const cleanName = (s) => String(s || '').trim().replace(/\s+/g, ' ');
const NAME_MAX = 30;
// Số mới nhập: 10 chữ số, bắt đầu bằng 0. Số +84… chỉ được khi đã có sẵn (số tài khoản, địa chỉ đã lưu)
const PHONE_RE = /^0\d{9}$/;

function validateAddress(f) {
  const e = {};
  const name = cleanName(f.receiverName);
  if (!name) e.receiverName = 'Vui lòng nhập họ tên người nhận';
  else if (!NAME_RE.test(name)) e.receiverName = 'Họ tên chỉ được gồm chữ cái và khoảng trắng (không số, ký tự đặc biệt, emoji)';
  else if (name.length < 4) e.receiverName = 'Họ tên cần ít nhất 4 ký tự';
  else if (name.length > NAME_MAX) e.receiverName = `Họ tên tối đa ${NAME_MAX} ký tự`;
  const phone = f.receiverPhone.trim();
  if (!phone) e.receiverPhone = 'Vui lòng nhập số điện thoại';
  // Cùng luật với trang Địa chỉ giao hàng: đúng 10 chữ số, bắt đầu bằng 0
  else if (!PHONE_RE.test(phone)) e.receiverPhone = 'Số điện thoại phải gồm 10 chữ số và bắt đầu bằng số 0.';
  if (!f.province) e.province = 'Vui lòng chọn tỉnh / thành phố';
  if (!f.ward) e.ward = 'Vui lòng chọn phường / xã';
  if (!f.address.trim()) e.address = 'Vui lòng nhập địa chỉ cụ thể';
  // Khớp ràng buộc bảng shipping_address: địa chỉ cụ thể ít nhất 2 ký tự (vd. "12 Lê Lợi")
  else if (f.address.trim().length < 2) e.address = 'Địa chỉ cụ thể cần ít nhất 2 ký tự (số nhà, tên đường)';
  return e;
}

function SectionCard({ title, icon, children }) {
  return (
    <Card variant="outlined" sx={{ p: 3, borderRadius: 3 }}>
      <Stack direction="row" spacing={1} sx={{ alignItems: 'center', mb: 2 }}>
        {icon}
        <Typography variant="h5">
          {title}
        </Typography>
      </Stack>
      {children}
    </Card>
  );
}

function Row({ label, value }) {
  return (
    <Stack direction="row" sx={{ justifyContent: 'space-between', alignItems: 'center' }}>
      <Typography color="text.secondary">{label}</Typography>
      <Typography sx={{ fontWeight: 500 }}>{value}</Typography>
    </Stack>
  );
}


export default function CheckoutPage() {
  const { account } = useAuth();
  const navigate = useNavigate();
  const { state } = useLocation();

  
  const source = useMemo(() => (state?.itemIds?.length || state?.buyNow ? state : readStored()), [state]);
  const itemIds = source?.itemIds;
  const buyNow = source?.buyNow;

  const [items, setItems] = useState(() => (buyNow ? [normalize(buyNow)] : []));
  const [loading, setLoading] = useState(!buyNow);
  const [loadError, setLoadError] = useState('');
  const [submitting, setSubmitting] = useState(false);
  const [submitError, setSubmitError] = useState('');

  
  const [addresses, setAddresses] = useState([]);
  // Địa chỉ nhập trong hộp thoại nhưng KHÔNG tick "Lưu địa chỉ này": chỉ dùng cho đơn này, không vào sổ địa chỉ
  const [oneOffAddress, setOneOffAddress] = useState(null);
  const [addrLoading, setAddrLoading] = useState(true);
  const [selectedAddressId, setSelectedAddressId] = useState('');
  const [saveAddress, setSaveAddress] = useState(true);
  const [errors, setErrors] = useState({});
  const [addr, setAddr] = useState({
    receiverName: account?.fullName ?? '',
    // Số cũ dạng +84… đổi về 0… (giống trang Địa chỉ giao hàng)
    receiverPhone: toLocalPhone(account?.phone ?? ''),
    province: null, 
    ward: null, 
    address: ''
  });
  const [provinces, setProvinces] = useState([]);
  const [wards, setWards] = useState([]);
  const [provincesLoading, setProvincesLoading] = useState(true);
  const [wardsLoading, setWardsLoading] = useState(false);
  const [geoError, setGeoError] = useState('');

  const [form, setForm] = useState({ paymentMethod: 'COD' });
  // Thanh toán trực tuyến: đặt hàng xong hiện mã QR ngay tại trang (giống Shopee / TikTok Shop)
  // { data: link PayOS, successState: dữ liệu cho trang đặt hàng thành công, paid }
  const [payment, setPayment] = useState(null);
  // Mã chống gửi trùng cho lần đặt hàng này: gửi lại cùng mã (bấm 2 lần, mạng tự gửi lại) thì backend trả về
  // đúng đơn đã tạo thay vì tạo đơn thứ hai. Đặt lỗi thì backend bỏ mã, bấm lại vẫn đặt bình thường.
  const requestIdRef = useRef(
    typeof crypto !== 'undefined' && crypto.randomUUID ? crypto.randomUUID() : `${Date.now()}-${Math.random().toString(36).slice(2)}`
  );

  useEffect(() => {
    if (state?.itemIds?.length || state?.buyNow) {
      try {
        sessionStorage.setItem(STORAGE_KEY, JSON.stringify(state));
      } catch {
        
      }
    }
  }, [state]);

  
  useEffect(() => {
    if (buyNow || !itemIds?.length) return;
    let alive = true;
    (async () => {
      try {
        const data = await api('/cart');
        const selected = (data.items || []).map(normalize).filter((i) => itemIds.includes(i.id));
        if (alive) setItems(selected);
      } catch (e) {
        if (alive) setLoadError(e.message || 'Không tải được giỏ hàng');
      } finally {
        if (alive) setLoading(false);
      }
    })();
    return () => {
      alive = false;
    };
  }, [itemIds, buyNow]);

  
  useEffect(() => {
    let alive = true;
    (async () => {
      try {
        const data = await api('/addresses');
        const list = (Array.isArray(data) ? data : data?.items || []).map(normalizeAddress);
        if (!alive) return;
        setAddresses(list);
        const preferred = list.find((a) => a.isDefault) ?? list[0];
        setSelectedAddressId(preferred ? String(preferred.id) : NEW);
      } catch {
        if (alive) setSelectedAddressId(NEW);
      } finally {
        if (alive) setAddrLoading(false);
      }
    })();
    return () => {
      alive = false;
    };
  }, []);

  
  useEffect(() => {
    let alive = true;
    fetchProvinces()
      .then((list) => alive && setProvinces(list))
      .catch(() => alive && setGeoError('Không tải được danh sách tỉnh / thành phố. Vui lòng tải lại trang.'))
      .finally(() => alive && setProvincesLoading(false));
    return () => {
      alive = false;
    };
  }, []);

  
  const provinceCode = addr.province?.code;
  useEffect(() => {
    if (!provinceCode) {
      setWards([]);
      return undefined;
    }
    let alive = true;
    setWardsLoading(true);
    fetchWards(provinceCode)
      .then((list) => alive && setWards(list))
      .catch(() => alive && setGeoError('Không tải được danh sách phường / xã. Vui lòng thử lại.'))
      .finally(() => alive && setWardsLoading(false));
    return () => {
      alive = false;
    };
  }, [provinceCode]);

  const [openPromoDialog, setOpenPromoDialog] = useState(false);
  const [allPromotions, setAllPromotions] = useState([]);
  const [promosLoading, setPromosLoading] = useState(false);
  const [expandedPromoId, setExpandedPromoId] = useState(null);
  const [openAddressDialog, setOpenAddressDialog] = useState(false);
  const [isCreatingAddress, setIsCreatingAddress] = useState(false);
  const [savingAddress, setSavingAddress] = useState(false);
  // Lỗi lưu địa chỉ mới: hiện trong hộp thoại địa chỉ, đóng hộp thoại là xoá (không hiện cạnh nút Đặt hàng)
  const [addressError, setAddressError] = useState('');

  const closeAddressDialog = () => {
    if (savingAddress) return;
    setOpenAddressDialog(false);
    setIsCreatingAddress(false);
    setAddressError('');
  };

  const handleSaveNewAddress = async () => {
    const found = validateAddress(addr);
    setErrors(found);
    if (Object.keys(found).length) return;

    // Không tick "Lưu địa chỉ này cho lần mua sau": không lưu vào sổ địa chỉ, chỉ giao đơn này tới địa chỉ vừa nhập
    if (!saveAddress) {
      const fields = {
        recipientName: cleanName(addr.receiverName),
        phone: addr.receiverPhone.trim(),
        provinceName: addr.province.name,
        wardName: addr.ward.name,
        addressDetail: addr.address.trim()
      };
      setOneOffAddress({ ...normalizeAddress({ id: ONE_OFF, ...fields }), oneOff: true, fields });
      setSelectedAddressId(ONE_OFF);
      setAddressError('');
      setIsCreatingAddress(false);
      setOpenAddressDialog(false);
      return;
    }

    setAddressError('');
    setSavingAddress(true);
    setAddressError('');
    try {
      const payload = {
        recipientName: cleanName(addr.receiverName),
        phone: addr.receiverPhone.trim(),
        provinceCode: addr.province.code,
        provinceName: addr.province.name,
        wardCode: addr.ward.code,
        wardName: addr.ward.name,
        addressDetail: addr.address.trim(),
        isDefault: addresses.length === 0
      };
      const res = await api('/addresses', { method: 'POST', body: payload });
      const newId = res?.id;
      const refetched = await api('/addresses');
      const list = (Array.isArray(refetched) ? refetched : refetched?.items || []).map(normalizeAddress);
      setAddresses(list);
      if (newId != null) {
        setSelectedAddressId(String(newId));
      } else if (list.length > 0) {
        setSelectedAddressId(String(list[list.length - 1].id));
      }
      setIsCreatingAddress(false);
      setOpenAddressDialog(false);
    } catch (e) {
      setAddressError(e.message || 'Không thể lưu địa chỉ');
    } finally {
      setSavingAddress(false);
    }
  };

  const [voucher, setVoucher] = useState(() => {
    try {
      const raw = sessionStorage.getItem('thors:applied_voucher');
      return raw ? JSON.parse(raw) : null;
    } catch {
      return null;
    }
  });

  const subtotal = useMemo(() => items.reduce((s, i) => s + i.price * i.quantity, 0), [items]);
  const totalQty = useMemo(() => items.reduce((s, i) => s + i.quantity, 0), [items]);

  const voucherStatus = (p) => {
    const now = new Date();
    if (p.status !== 'ACTIVE') return { reason: 'Chương trình hiện không khả dụng' };
    if (new Date(p.startDate) > now) return { reason: 'Chưa đến thời gian áp dụng' };
    if (new Date(p.endDate) <= now) return { reason: 'Mã đã hết hạn sử dụng' };
    if (subtotal < Number(p.minOrderValue)) return {};
    const value = Number(p.discountValue);
    const percent = Math.round((subtotal * value) / 100);
    // Mã giảm % có thể bị chặn bởi mức giảm tối đa (backend tính giống vậy khi đặt hàng)
    return {
      eligible: true,
      discount: p.discountType === 'PERCENT' ? Math.min(percent, Number(p.maxDiscountAmount) || percent) : Math.min(value, subtotal)
    };
  };

  const voucherResult = voucher && voucherStatus(voucher);
  const discountAmount = voucherResult?.eligible ? voucherResult.discount : 0;

  // Tỉnh / Phường-Xã của địa chỉ đang chọn, để tính phí ship
  const feeTarget =
    selectedAddressId === NEW
      ? { province: addr.province?.name, ward: addr.ward?.name, detail: addr.address }
      : [oneOffAddress, ...addresses].find((a) => a && String(a.id) === selectedAddressId);
  const feeProvince = feeTarget?.province || '';
  const feeWard = feeTarget?.ward || '';
  const typedDetail = (feeTarget?.detail || '').trim();
  // Khách đang gõ địa chỉ mới: đợi ngừng gõ 0,8 giây mới tính lại phí, tránh hỏi vị trí mỗi lần gõ phím
  const [feeDetail, setFeeDetail] = useState(typedDetail);
  useEffect(() => {
    if (selectedAddressId !== NEW) {
      setFeeDetail(typedDetail);
      return undefined;
    }
    const t = setTimeout(() => setFeeDetail(typedDetail), 800);
    return () => clearTimeout(t);
  }, [typedDetail, selectedAddressId]);

  // Phí ship tính ở backend từ chính địa chỉ đã chọn (không cho khách ghim vị trí riêng): vị trí chính xác của
  // địa chỉ (không thấy trên bản đồ thì điểm giữa Phường/Xã), quãng đường đi từ cửa hàng không quá 5 km thì cửa
  // hàng tự giao, miễn phí; còn lại theo GHN.
  // status: none (chưa chọn địa chỉ) | loading | ready | error
  const [shipFee, setShipFee] = useState({ status: 'none', fee: 0, source: null, distanceKm: null });
  const [feeReload, setFeeReload] = useState(0);
  useEffect(() => {
    if (!feeProvince || !feeWard) {
      setShipFee({ status: 'none', fee: 0, source: null, distanceKm: null });
      return undefined;
    }
    let cancelled = false;
    setShipFee((s) => ({ ...s, status: 'loading', error: null }));
    api('/checkout/shipping-fee', {
      method: 'POST',
      body: { provinceName: feeProvince, wardName: feeWard, addressDetail: feeDetail }
    })
      .then((r) => {
        if (!cancelled)
          setShipFee({
            status: 'ready',
            fee: Number(r?.shippingFee) || 0,
            source: r?.source ?? null,
            distanceKm: r?.distanceKm ?? null,
            freeRadiusKm: r?.freeRadiusKm ?? null
          });
      })
      .catch((e) => {
        if (cancelled) return;
        // Ghi kèm mã HTTP để biết nguyên nhân (vd 404/403: backend chưa chạy lại bản mới, 401: hết phiên đăng nhập)
        const reason = e?.message || 'Không xử lý được yêu cầu.';
        setShipFee({
          status: 'error',
          fee: 0,
          source: null,
          distanceKm: null,
          error: e?.status ? `${reason} (mã lỗi ${e.status})` : reason
        });
      });
    return () => {
      cancelled = true;
    };
  }, [feeProvince, feeWard, feeDetail, feeReload]);
  const shippingFee = shipFee.status === 'ready' ? shipFee.fee : 0;
  const total = subtotal - discountAmount + shippingFee;

  const applyVoucher = (value) => {
    try {
      if (value) sessionStorage.setItem('thors:applied_voucher', JSON.stringify(value));
      else sessionStorage.removeItem('thors:applied_voucher');
    } catch {}
    setVoucher(value);
  };

  const syncVoucher = async (current) => {
    if (!current) return;
    const res = await getPromotions().catch(() => null);
    if (!res) return;
    const fresh = (Array.isArray(res) ? res : res?.data || []).find((p) => p.promotionId === current.promotionId);
    applyVoucher(fresh || null);
    if (!fresh) setSubmitError(`Mã "${current.name}" đã hết lượt hoặc không còn khả dụng. Vui lòng chọn mã khác.`);
  };

  useEffect(() => {
    syncVoucher(voucher);
  }, []);

  
  // Đã đặt hàng, đang chờ quét mã thanh toán (giỏ hàng đã được xóa nên phải hiện trước kiểm tra giỏ trống)
  if (payment) {
    const { successState } = payment;
    const finish = () =>
      payment.paid
        ? navigate('/order-success', { replace: true, state: { ...successState, paid: true } })
        : navigate(`/orders/${successState.orderId}`, { replace: true });
    return (
      <Box sx={{ py: 8, textAlign: 'center' }}>
        <Typography variant="h4" sx={{ mb: 1 }}>
          Đã tạo đơn {successState.orderCode}
        </Typography>
        <Typography color="text.secondary" sx={{ mb: 3 }}>
          Quét mã QR để thanh toán {money(successState.total)} trong 10 phút. Quá 10 phút chưa thanh toán thì đơn tự hủy.
        </Typography>
        <Button variant="contained" onClick={() => setPayment((p) => ({ ...p, reopen: Date.now() }))}>
          Mở lại mã thanh toán
        </Button>
        <PayOSPaymentModal
          key={payment.reopen || 0}
          open
          paymentData={payment.data}
          onSuccess={() => setPayment((p) => (p.paid ? p : { ...p, paid: true }))}
          onClose={finish}
        />
      </Box>
    );
  }

  if (!buyNow && !itemIds?.length) return <Navigate to="/cart" replace />;

  const isNew = selectedAddressId === NEW;
  // Danh sách để chọn: địa chỉ chỉ dùng cho đơn này (nếu có) + các địa chỉ đã lưu
  const allAddresses = oneOffAddress ? [oneOffAddress, ...addresses] : addresses;
  const chosen = allAddresses.find((a) => String(a.id) === selectedAddressId);

  // Số điện thoại / họ tên đã có sẵn trong database (tài khoản, địa chỉ đã lưu) được giữ nguyên dạng cũ

  const setAddrField = (key) => (event) => {
    let value = event.target.value;
    if (key === 'receiverPhone') value = value.replace(/\D/g, '').slice(0, 10); // chỉ số, tối đa 10 chữ số (giống trang Địa chỉ giao hàng)
    if (key === 'receiverName') value = value.slice(0, NAME_MAX);
    setAddr((a) => ({ ...a, [key]: value }));
    setErrors((e) => ({ ...e, [key]: undefined }));
  };
  const setFormField = (key) => (event) => setForm((f) => ({ ...f, [key]: event.target.value }));

  const submit = async () => {
    setSubmitError('');
    // Bắt buộc có địa chỉ nhận hàng trước khi đặt. Form nhập địa chỉ chỉ nằm trong hộp thoại, nên khách chưa có
    // địa chỉ nào (hoặc chưa chọn) thì báo lỗi rõ ràng và mở luôn hộp thoại; trước đây bấm Đặt hàng không có phản hồi.
    if (!chosen) {
      setSubmitError(addresses.length ? 'Vui lòng chọn địa chỉ nhận hàng.' : 'Vui lòng thêm địa chỉ nhận hàng trước khi đặt hàng.');
      setIsCreatingAddress(addresses.length === 0);
      setOpenAddressDialog(true);
      return;
    }
    if (isNew) {
      const found = validateAddress(addr);
      setErrors(found);
      if (Object.keys(found).length) return;
    }

    setSubmitting(true);
    try {
      
      let addressPart;
      if (chosen?.oneOff) {
        addressPart = { shippingAddress: chosen.fields };
      } else if (chosen && !isNew) {
        addressPart = { shippingAddressId: chosen.id };
      } else {
        const fields = {
          recipientName: cleanName(addr.receiverName),
          phone: addr.receiverPhone.trim(),
          provinceCode: addr.province.code,
          provinceName: addr.province.name,
          wardCode: addr.ward.code,
          wardName: addr.ward.name,
          addressDetail: addr.address.trim()
        };
        if (saveAddress) {
          
          // Lưu không được (vd. đã đủ 5 địa chỉ) thì vẫn đặt hàng bằng địa chỉ vừa nhập, chỉ là không lưu lại
          const saved = await api('/addresses', { method: 'POST', body: { ...fields, isDefault: addresses.length === 0 } }).catch(() => null);
          if (saved?.id != null) {
            addressPart = { shippingAddressId: saved.id };
            // Đã lưu thì chuyển sang dùng địa chỉ vừa lưu: nếu bước đặt hàng lỗi, bấm lại không lưu thêm bản trùng
            const savedAddress = normalizeAddress({ id: saved.id, ...fields, isDefault: addresses.length === 0 });
            setAddresses((list) => [savedAddress, ...list.filter((a) => a.id !== saved.id)]);
            setSelectedAddressId(String(saved.id));
          } else {
            addressPart = { shippingAddress: fields };
          }
        } else {
          addressPart = { shippingAddress: fields };
        }
      }

      
      
      const appliedPromoId = voucherResult?.eligible ? voucher.promotionId : null;
      const base = {
        ...addressPart,
        paymentMethod: form.paymentMethod,
        requestId: requestIdRef.current,
        // Phí ship khách đang thấy: backend tự tính lại, khác thì báo lỗi để khách xem lại tổng tiền
        ...(shipFee.status === 'ready' && { shippingFee: shipFee.fee }),
        ...(appliedPromoId != null && { promotionId: appliedPromoId })
      };
      const body = buyNow
        ? { ...base, items: [{ productVariantId: buyNow.variantId, quantity: buyNow.quantity }] }
        : { ...base, cartItemIds: items.map((i) => i.id) };
      const result = await api('/checkout', { method: 'POST', body });

      try {
        sessionStorage.removeItem(STORAGE_KEY);
        sessionStorage.removeItem('thors:applied_voucher');
      } catch {
        
      }
      window.dispatchEvent(new Event('thors:cart-changed'));
      const receiver = chosen && !isNew ? chosen.name : cleanName(addr.receiverName);
      const receiverAddress =
        chosen && !isNew
          ? fullAddress(chosen)
          : [addr.address.trim(), addr.ward?.name, addr.province?.name].filter(Boolean).join(', ');

      
      const successState = {
        orderId: result?.id,
        orderCode: result?.orderNumber ?? result?.id,
        total: result?.totalAmount ?? total,
        paymentMethod: form.paymentMethod,
        receiver,
        address: receiverAddress
      };

      // Thanh toán trực tuyến: tạo mã QR ngay, khách quét luôn tại trang này
      if (form.paymentMethod === 'ONLINE' && result?.id != null) {
        try {
          const link = await ordersApi.createPayOSLink(result.id);
          setPayment({ data: link, successState, paid: false });
          return;
        } catch {
          // Không tạo được mã: đơn vẫn đã đặt, khách thanh toán sau ở trang chi tiết đơn
          successState.paymentPending = true;
        }
      }

      navigate('/order-success', { replace: true, state: successState });
    } catch (e) {
      setSubmitError(e.message || 'Đặt hàng thất bại, vui lòng thử lại');
      setFeeReload((n) => n + 1); // phí ship có thể vừa đổi: lấy lại để tổng tiền đúng
      await syncVoucher(voucher);
    } finally {
      setSubmitting(false);
    }
  };

  const newAddressForm = (
    <Box sx={{ mt: addresses.length ? 2 : 0 }}>
      {geoError && (
        <Alert severity="warning" sx={{ mb: 2 }}>
          {geoError}
        </Alert>
      )}
      <Box sx={{ display: 'grid', gap: 2, gridTemplateColumns: { xs: '1fr', sm: '1fr 1fr' } }}>
        <TextField label="Họ tên người nhận" value={addr.receiverName} onChange={setAddrField('receiverName')} error={!!errors.receiverName} helperText={errors.receiverName} required />
        <TextField label="Số điện thoại" value={addr.receiverPhone} onChange={setAddrField('receiverPhone')} error={!!errors.receiverPhone} helperText={errors.receiverPhone} required slotProps={{ htmlInput: { inputMode: 'numeric', maxLength: 10, placeholder: 'Nhập số điện thoại (10 chữ số)' } }} />
        <Autocomplete
          options={provinces}
          value={addr.province}
          loading={provincesLoading}
          getOptionLabel={(o) => o.name}
          isOptionEqualToValue={(o, v) => o.code === v.code}
          noOptionsText="Không tìm thấy"
          loadingText="Đang tải..."
          onChange={(_, value) => {
            setAddr((a) => ({ ...a, province: value, ward: null }));
            setErrors((e) => ({ ...e, province: undefined, ward: undefined }));
          }}
          renderInput={(params) => <TextField {...params} label="Tỉnh / Thành phố" required error={!!errors.province} helperText={errors.province} />}
        />
        <Autocomplete
          options={wards}
          value={addr.ward}
          disabled={!addr.province}
          loading={wardsLoading}
          getOptionLabel={(o) => o.name}
          isOptionEqualToValue={(o, v) => o.code === v.code}
          noOptionsText="Không tìm thấy"
          loadingText="Đang tải..."
          onChange={(_, value) => {
            setAddr((a) => ({ ...a, ward: value }));
            setErrors((e) => ({ ...e, ward: undefined }));
          }}
          renderInput={(params) => (
            <TextField
              {...params}
              label="Phường / Xã"
              required
              error={!!errors.ward}
              helperText={errors.ward || (!addr.province ? 'Chọn tỉnh / thành phố trước' : undefined)}
            />
          )}
        />
        <TextField
          label="Địa chỉ cụ thể (số nhà, đường)"
          value={addr.address}
          onChange={setAddrField('address')}
          error={!!errors.address}
          helperText={errors.address}
          required
          sx={{ gridColumn: { sm: '1 / -1' } }}
        />
      </Box>
      <FormControlLabel
        sx={{ mt: 1 }}
        control={<Checkbox checked={saveAddress} onChange={(e) => setSaveAddress(e.target.checked)} />}
        label="Lưu địa chỉ này cho lần mua sau"
      />
    </Box>
  );

  return (
    <Box sx={{ maxWidth: 1180, mx: 'auto', px: { xs: 1, md: 3 }, pt: 0, pb: 4, mt: { xs: -1, md: -2.5 } }}>
      {!buyNow && <StoreCrumb back={{ to: '/cart', label: 'Giỏ hàng', icon: <ShoppingCartOutlined /> }} current="Đặt hàng" />}
      <Stack spacing={0.5} sx={{ mb: 2 }}>
        <Typography variant="h2">Đặt hàng</Typography>
        
      </Stack>

      {loadError && (
        <Alert severity="error" sx={{ mb: 2 }}>
          {loadError}
        </Alert>
      )}

      {loading ? (
        <Stack sx={{ alignItems: 'center', py: 8 }}>
          <CircularProgress />
        </Stack>
      ) : items.length === 0 ? (
        <Alert severity="warning" action={<Button component={Link} to="/cart">Về giỏ hàng</Button>}>
          Các sản phẩm đã chọn không còn trong giỏ hàng.
        </Alert>
      ) : (
        <Box sx={{ display: 'grid', gap: 2.5, gridTemplateColumns: { xs: '1fr', md: 'minmax(0, 1fr) 380px' }, alignItems: 'start' }}>
          <Stack spacing={2.5}>
            <Card variant="outlined" sx={{ p: 2.5, borderRadius: 3 }}>
              <Stack direction="row" sx={{ justifyContent: 'space-between', alignItems: 'center', mb: chosen ? 1.5 : 0 }}>
                <Stack direction="row" spacing={1} sx={{ alignItems: 'center' }}>
                  <EnvironmentOutlined style={{ color: '#DC2626', fontSize: 16 }} />
                  <Typography variant="subtitle1" sx={{ fontWeight: 700, color: '#DC2626' }}>
                    Địa chỉ nhận hàng
                  </Typography>
                </Stack>
                <Button
                  size="small"
                  disableRipple
                  disableElevation
                  onClick={() => {
                    setIsCreatingAddress(false);
                    setOpenAddressDialog(true);
                  }}
                  sx={{
                    textTransform: 'none',
                    color: '#8A2B2B !important',
                    fontWeight: 600,
                    fontSize: 13,
                    p: 0,
                    minWidth: 'auto',
                    bgcolor: 'transparent !important',
                    boxShadow: 'none !important',
                    '&:hover': { bgcolor: 'transparent !important', color: '#8A2B2B !important', textDecoration: 'none' },
                    '&::after': { display: 'none !important' }
                  }}
                >
                  <span style={{ color: '#8A2B2B' }}>Thay đổi</span>
                </Button>
              </Stack>

              {addrLoading ? (
                <CircularProgress size={20} />
              ) : chosen ? (
                <Box
                  sx={{
                    pt: 1,
                    display: 'flex',
                    flexDirection: { xs: 'column', sm: 'row' },
                    alignItems: { xs: 'flex-start', sm: 'center' },
                    gap: { xs: 1, sm: 3.5 }
                  }}
                >
                  <Box sx={{ flexShrink: 0, minWidth: { sm: 160 } }}>
                    <Typography sx={{ fontWeight: 700, fontSize: 14, color: '#111111', lineHeight: 1.3 }}>
                      {chosen.name}
                    </Typography>
                    <Typography sx={{ fontWeight: 700, fontSize: 13.5, color: '#111111', mt: 0.25 }}>
                      {chosen.phone}
                    </Typography>
                  </Box>

                  <Box sx={{ flex: 1, minWidth: 0, display: 'flex', alignItems: 'center', flexWrap: 'wrap', gap: 1 }}>
                    <Typography sx={{ fontSize: 13, color: '#4B5563', lineHeight: 1.5 }}>
                      {fullAddress(chosen)}
                    </Typography>
                    {chosen.isDefault && (
                      <Chip
                        size="small"
                        color="primary"
                        variant="outlined"
                        label="Mặc định"
                        sx={{ height: 20, fontSize: 11, flexShrink: 0 }}
                      />
                    )}
                    {chosen.oneOff && (
                      <Chip size="small" variant="outlined" label="Chỉ dùng cho đơn này" sx={{ height: 20, fontSize: 11, flexShrink: 0 }} />
                    )}
                  </Box>
                </Box>
              ) : (
                <Typography sx={{ fontSize: 13, color: '#64748B', pt: 0.5 }}>
                  Chưa chọn địa chỉ nhận hàng
                </Typography>
              )}
            </Card>

            <SectionCard title={`Sản phẩm (${items.length})`}>
              <Stack divider={<Divider flexItem />} spacing={2}>
                {items.map((i) => (
                  <Stack key={i.id} direction="row" spacing={2} sx={{ alignItems: 'center' }}>
                    <Box
                      component="img"
                      src={i.image}
                      alt={i.name}
                      sx={{ width: 64, height: 64, borderRadius: 2, objectFit: 'cover', bgcolor: 'action.hover', flexShrink: 0 }}
                    />
                    <Box sx={{ flexGrow: 1, minWidth: 0 }}>
                      <Typography variant="subtitle1" noWrap>
                        {i.name}
                      </Typography>
                      <Typography variant="caption" color="text.secondary">
                        {[i.size && `Size ${i.size}`, i.color].filter(Boolean).join(' · ')}
                      </Typography>
                      <Typography variant="caption" color="text.secondary" sx={{ display: 'block' }}>
                        {i.price < i.originalPrice && (
                          <Box component="s" sx={{ mr: 0.75 }}>
                            {money(i.originalPrice)}
                          </Box>
                        )}
                        {money(i.price)} × {i.quantity}
                      </Typography>
                    </Box>
                    <Typography variant="subtitle1" color="primary" sx={{ fontWeight: 600 }}>
                      {money(i.price * i.quantity)}
                    </Typography>
                  </Stack>
                ))}
              </Stack>
            </SectionCard>

            <SectionCard title="Phương thức thanh toán">
              <RadioGroup value={form.paymentMethod} onChange={setFormField('paymentMethod')}>
                {PAYMENT_METHODS.map((m) => (
                  <FormControlLabel
                    key={m.value}
                    value={m.value}
                    disabled={m.disabled}
                    control={<Radio sx={{ color: '#9CA3AF', '&.Mui-checked': { color: '#8A2B2B !important' } }} />}
                    sx={{ alignItems: 'flex-start', mb: 1 }}
                    label={
                      <Box sx={{ pt: 0.75 }}>
                        <Typography variant="subtitle1">{m.label}</Typography>
                        <Typography variant="caption" color="text.secondary">
                          {m.hint}
                        </Typography>
                      </Box>
                    }
                  />
                ))}
              </RadioGroup>
            </SectionCard>
          </Stack>

          <Stack spacing={2} sx={{ position: { md: 'sticky' }, top: { md: 80 } }}>
            <Card variant="outlined" sx={{ p: 2.5, borderRadius: 3 }}>
              <Stack direction="row" sx={{ justifyContent: 'space-between', alignItems: 'center', mb: voucher ? 1.5 : 0 }}>
                <Stack direction="row" spacing={1} sx={{ alignItems: 'center' }}>
                  <TagOutlined style={{ color: '#8A2B2B', fontSize: 16 }} />
                  <Typography variant="subtitle1" sx={{ fontWeight: 700 }}>
                    Mã giảm giá
                  </Typography>
                </Stack>
                <Button
                  size="small"
                  disableRipple
                  disableElevation
                  onClick={() => {
                    setOpenPromoDialog(true);
                    setPromosLoading(true);
                    getPromotions()
                      .then((res) => setAllPromotions((Array.isArray(res) ? res : res?.data || []).filter((p) => Number(p.minOrderValue) > 0)))
                      .catch(() => setAllPromotions([]))
                      .finally(() => setPromosLoading(false));
                  }}
                  sx={{
                    textTransform: 'none',
                    color: '#8A2B2B !important',
                    fontWeight: 600,
                    fontSize: 13,
                    p: 0,
                    minWidth: 'auto',
                    bgcolor: 'transparent !important',
                    boxShadow: 'none !important',
                    '&:hover': { bgcolor: 'transparent !important', color: '#8A2B2B !important', textDecoration: 'none' },
                    '&::after': { display: 'none !important' }
                  }}
                >
                  <span style={{ color: '#8A2B2B' }}>{voucher ? 'Đổi mã khác' : 'Chọn mã'}</span>
                </Button>
              </Stack>

              {voucher && (
                <Box
                  sx={{
                    p: 1.5,
                    borderRadius: 2,
                    bgcolor: '#FFFFFF',
                    border: '1px solid #E6E3DE'
                  }}
                >
                  <Stack direction="row" sx={{ justifyContent: 'space-between', alignItems: 'flex-start' }}>
                    <Box sx={{ minWidth: 0, pr: 1 }}>
                      <Typography sx={{ fontWeight: 700, fontSize: 13.5, color: '#111111' }}>
                        {voucher.name}
                      </Typography>
                      <Typography sx={{ fontSize: 12, color: '#64748B', mt: 0.25 }}>
                        {voucher.discountType === 'PERCENT'
                          ? `Giảm ${voucher.discountValue}%`
                          : `Giảm ${new Intl.NumberFormat('vi-VN').format(voucher.discountValue)} ₫`}
                        {voucher.maxDiscountAmount > 0 && ` · Tối đa ${new Intl.NumberFormat('vi-VN').format(voucher.maxDiscountAmount)} ₫`}
                        {voucher.minOrderValue > 0 && ` · Đơn từ ${new Intl.NumberFormat('vi-VN').format(voucher.minOrderValue)} ₫`}
                      </Typography>
                    </Box>
                    <IconButton size="small" onClick={() => applyVoucher(null)} sx={{ color: '#94A3B8', p: 0.5 }}>
                      <CloseOutlined style={{ fontSize: 12 }} />
                    </IconButton>
                  </Stack>

                  {!voucherResult.eligible && (
                    <Typography sx={{ mt: 1, fontSize: 12, color: '#8A2B2B', fontWeight: 600 }}>
                      {voucherResult.reason || 'Đơn hàng chưa đạt giá trị tối thiểu để dùng mã này.'}
                    </Typography>
                  )}
                </Box>
              )}
            </Card>

            <Card variant="outlined" sx={{ p: 3, borderRadius: 3 }}>
              <Typography variant="h5" sx={{ mb: 2 }}>
                Tóm tắt đơn hàng
              </Typography>
              <Stack spacing={1.5}>
                <Row label="Số sản phẩm" value={`${items.length}`} />
                <Row label="Tổng số lượng" value={`${totalQty}`} />
                <Row label="Tạm tính" value={money(subtotal)} />
                {discountAmount > 0 && (
                  <Row
                    label="Giảm giá voucher"
                    value={<Typography sx={{ color: '#8A2B2B', fontWeight: 700 }}>-{money(discountAmount)}</Typography>}
                  />
                )}
                <Row
                  label="Phí vận chuyển"
                  value={
                    shipFee.status === 'ready'
                      ? shipFee.source === 'SELF'
                        ? 'Miễn phí'
                        : money(shipFee.fee)
                      : shipFee.status === 'loading'
                        ? 'Đang tính...'
                        : shipFee.status === 'error'
                          ? 'Chưa tính được'
                          : 'Chọn địa chỉ để tính'
                  }
                />
                {shipFee.status === 'ready' && shipFee.source === 'SELF' && (
                  <Typography variant="caption" color="success.main" sx={{ mt: -1 }}>
                    Cửa hàng tự giao (quãng đường khoảng {shipFee.distanceKm} km).
                  </Typography>
                )}
                {shipFee.status === 'ready' && shipFee.source !== 'SELF' && shipFee.distanceKm != null && (
                  <Typography variant="caption" color="text.secondary" sx={{ mt: -1 }}>
                    Quãng đường khoảng {shipFee.distanceKm} km, quá {shipFee.freeRadiusKm} km nên giao qua GHN.
                  </Typography>
                )}
                {shipFee.status === 'ready' && shipFee.source === 'DEFAULT' && (
                  <Typography variant="caption" color="text.secondary" sx={{ mt: -1 }}>
                    Chưa lấy được giá từ GHN nên áp dụng phí vận chuyển mặc định.
                  </Typography>
                )}
                {shipFee.status === 'error' && shipFee.error && (
                  <Typography variant="caption" color="error" sx={{ mt: -1 }}>
                    {shipFee.error}
                  </Typography>
                )}
                {shipFee.status === 'error' && (
                  <Button size="small" sx={{ alignSelf: 'flex-end', mt: -1 }} onClick={() => setFeeReload((n) => n + 1)}>
                    Tính lại phí vận chuyển
                  </Button>
                )}
                <Divider />
                <Stack direction="row" sx={{ justifyContent: 'space-between', alignItems: 'baseline' }}>
                  <Typography variant="subtitle1">Tổng thanh toán</Typography>
                  <Typography variant="h4" color="primary">
                    {money(total)}
                  </Typography>
                </Stack>
              </Stack>

            {submitError && (
              <Alert severity="error" sx={{ mt: 2 }}>
                {submitError}
              </Alert>
            )}

            <Button fullWidth variant="contained" size="large" sx={{ mt: 2 }} onClick={submit} disabled={submitting || addrLoading || shipFee.status === 'loading' || shipFee.status === 'error'}>
              {submitting
                ? 'Đang đặt hàng...'
                : form.paymentMethod === 'ONLINE'
                  ? 'Đặt hàng & thanh toán'
                  : 'Đặt hàng'}
            </Button>
            <Button fullWidth sx={{ mt: 1 }} disabled={submitting} onClick={() => navigate(buyNow ? -1 : '/cart')}>
              {buyNow ? 'Quay lại' : 'Quay lại giỏ hàng'}
            </Button>
          </Card>
          </Stack>
        </Box>
      )}

      <Dialog
        open={openPromoDialog}
        onClose={() => setOpenPromoDialog(false)}
        maxWidth="sm"
        fullWidth
        PaperProps={{
          sx: {
            maxWidth: 490,
            width: '100%',
            borderRadius: '20px',
            p: 1,
            maxHeight: '85vh',
            bgcolor: '#FFFFFF',
            boxShadow: 'none'
          }
        }}
      >
        <DialogTitle sx={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', px: 2, py: 1.5 }}>
          <Stack direction="row" spacing={1} sx={{ alignItems: 'center' }}>
            <TagOutlined style={{ color: '#8A2B2B', fontSize: 19 }} />
            <Typography sx={{ fontWeight: 800, fontSize: 18, color: '#1F2937' }}>
              Chọn mã giảm giá
            </Typography>
          </Stack>
          <IconButton size="small" onClick={() => setOpenPromoDialog(false)} sx={{ color: '#6B7280', '&:hover': { bgcolor: '#F3F4F6' } }}>
            <CloseOutlined style={{ fontSize: 15 }} />
          </IconButton>
        </DialogTitle>

        <DialogContent dividers sx={{ borderColor: '#F1F5F9', maxHeight: 520, p: { xs: 1.5, sm: 2 } }}>
          {promosLoading ? (
            <Box sx={{ display: 'flex', justifyContent: 'center', py: 6 }}>
              <CircularProgress size={32} sx={{ color: '#8A2B2B' }} />
            </Box>
          ) : allPromotions.length === 0 ? (
            <Box sx={{ textAlign: 'center', py: 6 }}>
              <Typography sx={{ fontSize: 14, color: '#6B7280' }}>
                Hiện không có mã khuyến mãi nào khả dụng.
              </Typography>
            </Box>
          ) : (
            <Stack spacing={2}>
              {allPromotions
                .map((p) => ({ p, status: voucherStatus(p) }))
                .sort((a, b) => b.status.eligible - a.status.eligible)
                .map(({ p, status }) => {
                const isPercentType = p.discountType === 'PERCENT';
                const dVal = Number(p.discountValue || 0);
                const isCurrent = voucher?.promotionId === p.promotionId;
                const isExpanded = expandedPromoId === p.promotionId;

                return (
                  <Card
                    key={p.promotionId}
                    variant="outlined"
                    onClick={
                      status.eligible
                        ? () => {
                            applyVoucher(isCurrent ? null : p);
                            setSubmitError('');
                            setOpenPromoDialog(false);
                          }
                        : undefined
                    }
                    sx={{
                      cursor: status.eligible ? 'pointer' : 'default',
                      borderRadius: '16px',
                      border: '2px solid',
                      borderColor: isCurrent ? '#8A2B2B' : '#E6E3DE',
                      bgcolor: '#FFFFFF',
                      overflow: 'hidden',
                      boxShadow: 'none !important',
                      opacity: status.eligible ? 1 : 0.55
                    }}
                  >
                    <Box sx={{ display: 'flex', flexDirection: { xs: 'column', sm: 'row' } }}>
                      <Box
                        sx={{
                          width: { xs: '100%', sm: 105 },
                          minWidth: { xs: '100%', sm: 105 },
                          bgcolor: '#EFEBE5',
                          borderRight: { sm: '1.5px dashed #CFC8BE' },
                          borderBottom: { xs: '1.5px dashed #CFC8BE', sm: 'none' },
                          display: 'flex',
                          flexDirection: 'column',
                          alignItems: 'center',
                          justifyContent: 'center',
                          p: 1.5,
                          textAlign: 'center'
                        }}
                      >
                        <Typography sx={{ fontSize: 20, fontWeight: 800, color: status.eligible ? '#8A2B2B' : '#94A3B8', lineHeight: 1.1 }}>
                          {isPercentType ? `${dVal}%` : dVal >= 1000 ? `${Math.round(dVal / 1000)}K` : `${dVal}đ`}
                        </Typography>
                        <Typography sx={{ fontSize: 10, fontWeight: 700, color: status.eligible ? '#8A2B2B' : '#94A3B8', mt: 0.5, textTransform: 'uppercase' }}>
                          {isPercentType ? 'GIẢM GIÁ' : 'GIẢM TIỀN'}
                        </Typography>
                      </Box>

                      <Box sx={{ flex: 1, p: 2, display: 'flex', flexDirection: 'column', justifyContent: 'space-between' }}>
                        <Box>
                          <Typography sx={{ fontWeight: 700, fontSize: 14, color: status.eligible ? '#1F2937' : '#94A3B8' }}>
                            {p.name}
                          </Typography>
                          <Typography sx={{ fontSize: 12.5, color: '#6B7280', mt: 0.5 }}>
                            Đơn tối thiểu: <strong>{money(p.minOrderValue)}</strong>
                            {isPercentType && p.maxDiscountAmount > 0 && (
                              <>
                                {' · '}Tối đa <strong>{money(p.maxDiscountAmount)}</strong>
                              </>
                            )}
                          </Typography>
                          {status.reason && (
                            <Typography sx={{ fontSize: 12, color: '#8A2B2B', fontWeight: 600, mt: 0.75 }}>
                              {status.reason}
                            </Typography>
                          )}
                        </Box>

                        <Box sx={{ display: 'flex', alignItems: 'center', pt: 1, mt: 1, borderTop: '1px solid #E6E3DE' }}>
                          <Button
                            size="small"
                            disableRipple
                            onClick={(e) => {
                              e.stopPropagation();
                              setExpandedPromoId((prev) => (prev === p.promotionId ? null : p.promotionId));
                            }}
                            sx={{
                              textTransform: 'none',
                              fontSize: 12,
                              fontWeight: 600,
                              color: '#111111',
                              p: 0,
                              minWidth: 'auto',
                              bgcolor: 'transparent !important',
                              boxShadow: 'none !important',
                              display: 'flex',
                              alignItems: 'center',
                              gap: 0.5,
                              '&:hover': { bgcolor: 'transparent !important', textDecoration: 'none', color: '#111111', boxShadow: 'none !important' },
                              '&:active': { bgcolor: 'transparent !important', boxShadow: 'none !important' }
                            }}
                          >
                            <span>Điều kiện</span>
                            <DownOutlined
                              style={{
                                fontSize: 10,
                                transform: isExpanded ? 'rotate(180deg)' : 'none'
                              }}
                            />
                          </Button>
                        </Box>
                      </Box>
                    </Box>

                    {isExpanded && (
                      <Box
                        sx={{
                          p: 2,
                          bgcolor: '#F7F5F2',
                          borderTop: '1px dashed #CFC8BE',
                          fontSize: 12.5,
                          color: '#4B5563'
                        }}
                      >
                        {p.description && (
                          <Typography sx={{ fontSize: 12.5, color: '#4B5563', mb: 1, fontStyle: 'italic' }}>
                            {p.description}
                          </Typography>
                        )}
                        <Box sx={{ display: 'grid', gridTemplateColumns: { xs: '1fr', sm: '1fr 1fr' }, gap: 1 }}>
                          <Box>
                            <Typography sx={{ fontSize: 11.5, color: '#6B7280' }}>Mức ưu đãi</Typography>
                            <Typography sx={{ fontSize: 12.5, fontWeight: 700, color: '#8A2B2B' }}>
                              {isPercentType ? `Giảm ${dVal}%` : `Giảm ${money(dVal)}`}
                              {isPercentType && p.maxDiscountAmount > 0 && `, tối đa ${money(p.maxDiscountAmount)}`}
                            </Typography>
                          </Box>
                          <Box>
                            <Typography sx={{ fontSize: 11.5, color: '#6B7280' }}>Đơn tối thiểu</Typography>
                            <Typography sx={{ fontSize: 12.5, fontWeight: 700, color: '#1F2937' }}>
                              {money(p.minOrderValue)}
                            </Typography>
                          </Box>
                          <Box sx={{ gridColumn: { xs: 'span 1', sm: 'span 2' } }}>
                            <Typography sx={{ fontSize: 11.5, color: '#6B7280' }}>Phạm vi áp dụng</Typography>
                            <Typography sx={{ fontSize: 12.5, fontWeight: 600, color: '#1F2937' }}>
                              Toàn bộ đơn hàng
                            </Typography>
                          </Box>
                          <Box sx={{ gridColumn: { xs: 'span 1', sm: 'span 2' } }}>
                            <Typography sx={{ fontSize: 11.5, color: '#6B7280' }}>Thời gian áp dụng</Typography>
                            <Typography sx={{ fontSize: 12, color: '#1F2937' }}>
                              {dateTimeText(p.startDate)} đến {dateTimeText(p.endDate)}
                            </Typography>
                          </Box>
                        </Box>
                      </Box>
                    )}
                  </Card>
                );
              })}
            </Stack>
          )}
        </DialogContent>
      </Dialog>
      <Dialog
        open={openAddressDialog}
        onClose={closeAddressDialog}
        maxWidth="xs"
        fullWidth
        PaperProps={{
          sx: {
            borderRadius: '20px',
            overflow: 'hidden',
            maxHeight: '85vh',
            width: '100%',
            maxWidth: '490px'
          }
        }}
      >
        <DialogTitle sx={{ p: 2, px: 2.5, display: 'flex', alignItems: 'center', justifyContent: 'space-between', borderBottom: '1px solid #F1F5F9' }}>
          <Stack direction="row" spacing={1} sx={{ alignItems: 'center' }}>
            {isCreatingAddress && (
              <IconButton size="small" onClick={() => setIsCreatingAddress(false)} sx={{ mr: 0.5, p: 0.5 }}>
                <ArrowLeftOutlined style={{ fontSize: 14 }} />
              </IconButton>
            )}
            <Typography sx={{ fontWeight: 800, fontSize: 16, color: '#1F2937' }}>
              {isCreatingAddress ? 'Thêm địa chỉ mới' : 'Địa chỉ nhận hàng'}
            </Typography>
          </Stack>
          <IconButton size="small" onClick={closeAddressDialog} sx={{ color: '#94A3B8' }}>
            <CloseOutlined style={{ fontSize: 14 }} />
          </IconButton>
        </DialogTitle>

        <DialogContent sx={{ p: 2, px: 2.5 }}>
          {isCreatingAddress ? (
            <>
              {newAddressForm}
            </>
          ) : allAddresses.length === 0 ? (
            <Box sx={{ textAlign: 'center', py: 4 }}>
              <Typography sx={{ fontSize: 14, color: '#6B7280' }}>
                Chưa có địa chỉ nào được lưu.
              </Typography>
            </Box>
          ) : (
            <Stack spacing={1.5}>
              {allAddresses.map((a) => {
                const isCurrent = selectedAddressId === String(a.id);
                return (
                  <Card
                    key={a.id}
                    variant="outlined"
                    onClick={() => {
                      setSelectedAddressId(String(a.id));
                      setOpenAddressDialog(false);
                    }}
                    sx={{
                      borderRadius: '16px',
                      border: '2px solid',
                      borderColor: isCurrent ? '#8A2B2B' : '#E6E3DE',
                      bgcolor: '#FFFFFF',
                      overflow: 'hidden',
                      boxShadow: 'none !important',
                      cursor: 'pointer',
                      p: 2,
                      transition: 'border-color 0.15s ease'
                    }}
                  >
                    <Box sx={{ display: 'flex', alignItems: 'flex-start', justifyContent: 'space-between', gap: 1 }}>
                      <Box sx={{ minWidth: 0, flex: 1 }}>
                        <Stack direction="row" spacing={1} sx={{ alignItems: 'center', flexWrap: 'wrap', mb: 0.5 }}>
                          <Typography sx={{ fontWeight: 700, fontSize: 14, color: '#1F2937' }}>
                            {a.name}
                          </Typography>
                          <Typography sx={{ fontSize: 13, color: '#64748B' }}>
                            {a.phone}
                          </Typography>
                          {a.isDefault && (
                            <Chip size="small" color="primary" variant="outlined" label="Mặc định" sx={{ height: 20, fontSize: 11 }} />
                          )}
                          {a.oneOff && <Chip size="small" variant="outlined" label="Chỉ dùng cho đơn này" sx={{ height: 20, fontSize: 11 }} />}
                        </Stack>
                        <Typography sx={{ fontSize: 12.5, color: '#4B5563', lineHeight: 1.4 }}>
                          {fullAddress(a)}
                        </Typography>
                      </Box>

                      <Box
                        sx={{
                          display: 'inline-flex',
                          alignItems: 'center',
                          justifyContent: 'center',
                          width: 26,
                          height: 26,
                          flexShrink: 0,
                          color: isCurrent ? '#FFB800' : '#9CA3AF'
                        }}
                      >
                        {isCurrent ? (
                          <StarFilled style={{ fontSize: 20, color: '#FFB800' }} />
                        ) : (
                          <StarOutlined style={{ fontSize: 20 }} />
                        )}
                      </Box>
                    </Box>
                  </Card>
                );
              })}
            </Stack>
          )}
        </DialogContent>

        {isCreatingAddress && addressError && (
          <Alert severity="error" sx={{ mx: 2, mb: 1.5 }}>
            {addressError}
          </Alert>
        )}

        <DialogActions sx={{ p: 1.5, px: 2, borderTop: '1px solid #F1F5F9' }}>
          {isCreatingAddress ? (
            <Button
              fullWidth
              variant="contained"
              disableRipple
              disabled={savingAddress}
              onClick={handleSaveNewAddress}
              sx={{
                bgcolor: '#8A2B2B',
                color: '#FFFFFF',
                fontWeight: 700,
                fontSize: 13.5,
                borderRadius: '12px',
                py: 0.85,
                boxShadow: 'none !important',
                textTransform: 'none',
                '&:hover': { bgcolor: '#6E1F1F', boxShadow: 'none !important' },
                '&:active': { bgcolor: '#5A1A1A', boxShadow: 'none !important' }
              }}
            >
              {savingAddress ? 'Đang lưu...' : 'Hoàn thành'}
            </Button>
          ) : (
            <Box sx={{ width: '100%' }}>
            {addresses.length >= MAX_ADDRESSES && (
              <Typography sx={{ fontSize: 13, color: '#8A2B2B', textAlign: 'center', mb: 1 }}>
                Bạn đã lưu đủ {MAX_ADDRESSES} địa chỉ. Xóa bớt ở trang Địa chỉ giao hàng để thêm địa chỉ mới.
              </Typography>
            )}
            <Button
              fullWidth
              variant="contained"
              disableRipple
              disabled={addresses.length >= MAX_ADDRESSES}
              onClick={() => {
                setAddressError('');
                setIsCreatingAddress(true);
              }}
              sx={{
                bgcolor: '#8A2B2B',
                color: '#FFFFFF',
                fontWeight: 700,
                fontSize: 13.5,
                borderRadius: '12px',
                py: 0.85,
                boxShadow: 'none !important',
                textTransform: 'none',
                display: 'flex',
                alignItems: 'center',
                justifyContent: 'center',
                gap: 0.75,
                '&:hover': { bgcolor: '#6E1F1F', boxShadow: 'none !important' },
                '&:active': { bgcolor: '#5A1A1A', boxShadow: 'none !important' },
                '&.Mui-disabled': { bgcolor: '#D9C3C3', color: '#FFFFFF' }
              }}
            >
              <PlusOutlined style={{ fontSize: 14 }} />
              <span>Thêm địa chỉ mới</span>
            </Button>
            </Box>
          )}
        </DialogActions>
      </Dialog>
    </Box>
  );
}