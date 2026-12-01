import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react';
import { Link as RouterLink } from 'react-router-dom';
import { useSWRConfig } from 'swr';
import useMediaQuery from '@mui/material/useMediaQuery';
import {
  Alert,
  Avatar,
  Badge,
  Box,
  Button,
  Card,
  Chip,
  CircularProgress,
  Dialog,
  DialogActions,
  DialogContent,
  DialogTitle,
  Divider,
  FormControlLabel,
  IconButton,
  InputAdornment,
  Radio,
  RadioGroup,
  Select,
  Stack,
  TextField,
  Tooltip,
  Typography
} from '@mui/material';
import {
  SendOutlined,
  PictureOutlined,
  ShoppingOutlined,
  SearchOutlined,
  CheckCircleOutlined,
  PlusOutlined,
  MinusOutlined,
  DeleteOutlined,
  ReloadOutlined,
  MessageOutlined,
  LinkOutlined,
  QrcodeOutlined,
  UserOutlined,
  CheckOutlined,
  CopyOutlined,
  CloseOutlined,
  BulbOutlined,
  SwapOutlined,
  ScanOutlined,
  LeftOutlined,
  RightOutlined
} from '@ant-design/icons';
import { getProducts, getProductById } from '../../services/productService';
// Mã vạch biến thể (TH…) dùng chung với Bán hàng tại quầy: gõ / quét đúng mã là thêm thẳng vào giỏ
import { useSaleCodes } from '../sales/hooks';
import { normalizeCode } from '../sales/utils';
import CameraScanDialog from 'features/warehouse/CameraScanDialog';
import AutoDismissAlert from 'components/AutoDismissAlert';
import useBarcodeScanner from 'features/warehouse/useBarcodeScanner';
import { getVouchers } from '../../services/promotionService';
import { api } from '../../services/http';
import { useAuth } from '../auth/AuthProvider';
import { useCrumbs } from '../../layouts/crumbs';
import { brand } from '../account/tokens';
import { ordersApi, refreshAllOrders } from '../order/api';
import { pageTitleSx } from 'themes/pageType';
import ShippingAddressFields from './ShippingAddressFields';
import { composeAddress, findPhoneInText, normalizePhone, parseAddressText, stripPhones } from './addressParser';

const EMPTY_ADDRESS = { province: null, ward: null, street: '' };

// Bảng màu chuẩn đồng nhất theo toàn bộ hệ thống THORS
const C = {
  text: '#202D42',
  muted: '#75869F',
  border: '#E5EBF2',
  main: '#8DE9F2',
  selected: '#DDF7FA',
  bg: '#F8FAFC',
  disabled: '#F0F3F7',
  success: '#1B7A43',
  danger: '#B42318'
};

// Nhãn đặt phía trên ô nhập (Design System) cho form "Thông tin người nhận"
const formLabelSx = { fontSize: 13, fontWeight: 600, color: '#1E293B', mb: 0.5 };
const formInputSx = {
  '& .MuiOutlinedInput-root': {
    borderRadius: '8px',
    fontSize: 13,
    '& fieldset': { borderColor: '#E2E8F0' },
    '&:hover fieldset': { borderColor: '#8EECF5' },
    '&.Mui-focused fieldset': { borderColor: '#8EECF5' }
  },
  '& .MuiFormHelperText-root': { mx: 0.25, fontSize: 12 }
};

const money = (value) => `${Number(value || 0).toLocaleString('vi-VN')} ₫`;
const getId = (p) => p?.productId ?? p?.id;
// Có thể bán = tồn − hàng đang giữ cho đơn chờ xác nhận (backend trả sellableQuantity); thiếu thì dùng tồn
const getStock = (v) => Number(v?.sellableQuantity ?? v?.stockQuantity ?? v?.stock ?? 0);
const getPrice = (v) => Number(v?.price ?? v?.salePrice ?? 0);

// Nút ‹ › của hàng biến thể trượt ngang: tròn nhỏ, nằm đè mép trái / phải
const variantArrowSx = (side) => ({
  position: 'absolute',
  top: '50%',
  [side]: -10,
  transform: 'translateY(-50%)',
  zIndex: 1,
  width: 24,
  height: 24,
  bgcolor: '#fff',
  border: '1px solid #E2E8F0',
  color: '#0F172A',
  '&:hover': { bgcolor: '#F0FCFE', borderColor: '#8EECF5' }
});

// Thông báo trên trang: cùng kiểu trang Danh mục
const pageAlertSx = { mb: 1.5, borderRadius: 2.5, fontSize: 13.5, fontWeight: 600, flexShrink: 0 };

export default function FacebookPOSPage() {
  useCrumbs(['Bán hàng Facebook']);
  const { account } = useAuth();
  const { mutate: globalMutate } = useSWRConfig();

  // Danh sách hội thoại và tin nhắn
  const [conversations, setConversations] = useState([]);
  const [messages, setMessages] = useState([]);
  const [selectedPsid, setSelectedPsid] = useState(null);
  const [searchConv, setSearchConv] = useState('');
  const [replyText, setReplyText] = useState('');
  const [sendingMsg, setSendingMsg] = useState(false);

  // Sản phẩm trong kho THORS
  const [products, setProducts] = useState([]);
  const [searchProd, setSearchProd] = useState('');
  const { codes: saleCodes, reload: reloadSaleCodes } = useSaleCodes();
  // Mã TH đang chờ thêm thẳng vào giỏ (sau khi tải xong giá / tồn của sản phẩm đó)
  const [pendingAddCode, setPendingAddCode] = useState(null);
  // Thông tin khách đã đủ thì thu gọn 1 dòng; bấm Sửa để mở lại
  const [editCustomer, setEditCustomer] = useState(false);
  // Danh sách sản phẩm chỉ xổ ra khi gõ tìm hoặc bấm "Xem tất cả" (không chiếm chỗ cố định)
  const [showAllProducts, setShowAllProducts] = useState(false);
  const [cameraOpen, setCameraOpen] = useState(false); // hộp thoại quét mã bằng camera
  useEffect(() => {
    reloadSaleCodes().catch(() => {});
  }, [reloadSaleCodes]);
  // Gõ / quét đúng mã TH của một màu/size đang bán
  const codeMatch = useMemo(() => {
    const code = normalizeCode(searchProd);
    return code ? saleCodes.find((entry) => entry.code === code) || null : null;
  }, [saleCodes, searchProd]);
  const [selectedProduct, setSelectedProduct] = useState(null);
  const [variants, setVariants] = useState([]);
  const variantRowRef = useRef(null); // hàng biến thể trượt ngang
  const [loadingVariants, setLoadingVariants] = useState(false);
  const [selectedVariant, setSelectedVariant] = useState(null);
  const [cart, setCart] = useState([]);

  // Thông tin khách hàng chốt đơn & Validate
  const [customerName, setCustomerName] = useState('');
  const [customerPhone, setCustomerPhone] = useState('');
  // Địa chỉ 3 phần (Tỉnh → Phường/Xã → Số nhà); chuỗi lưu vào đơn = "Số nhà, Phường/Xã, Tỉnh" như đơn web
  const [addressParts, setAddressParts] = useState(EMPTY_ADDRESS);
  const customerAddress = composeAddress(addressParts);
  // Kết quả kiểm tra địa chỉ trên bản đồ: { status, precision, matchedAddress, loading, address }
  const [addressCheck, setAddressCheck] = useState(null);
  const [vouchers, setVouchers] = useState([]);
  const [selectedPromotionId, setSelectedPromotionId] = useState('');
  const [shippingFeeInput, setShippingFeeInput] = useState('0');
  const [paymentMethod, setPaymentMethod] = useState('ONLINE');
  // Ai chịu phí ship (thỏa thuận qua tin nhắn): khách trả cho bên giao hàng hoặc shop chịu. Không cộng vào tổng đơn,
  // chỉ ghi vào tin nhắn chốt + lưu vào đơn (orders.shipping_payer) để xem lại khi cần.
  const [shippingPayer, setShippingPayer] = useState('CUSTOMER');
  const [submitAttempted, setSubmitAttempted] = useState(false);
  const [creatingOrder, setCreatingOrder] = useState(false);
  const [orderSuccessMsg, setOrderSuccessMsg] = useState('');
  const [errorMsg, setErrorMsg] = useState('');

  // Dialog hiển thị Mã QR VietQR PayOS
  const [qrModal, setQrModal] = useState({
    open: false,
    orderId: null,
    orderNumber: '',
    totalAmount: 0,
    qrImageUrl: '',
    payUrl: '',
    bankName: '',
    accountNumber: '',
    accountName: '',
    copied: false,
    paid: false,
    checking: false,
    checkNotice: ''
  });

  // Tự động kiểm tra trạng thái thanh toán PayOS mỗi 4 giây khi modal QR đang mở
  useEffect(() => {
    if (!qrModal.open || !qrModal.orderId || qrModal.paid) return undefined;
    let active = true;
    const check = async () => {
      try {
        const res = await ordersApi.checkPayOSStatus(qrModal.orderId);
        if (active && res?.paid) {
          refreshAllOrders(globalMutate);
          setQrModal((prev) => ({
            ...prev,
            paid: true,
            checkNotice: 'Đã nhận thanh toán thành công! Đơn hàng đã được tính vào doanh thu Dashboard.'
          }));
        }
      } catch {
        // Bỏ qua lỗi mạng khi polling ngầm
      }
    };
    const timer = setInterval(check, 4000);
    return () => {
      active = false;
      clearInterval(timer);
    };
  }, [qrModal.open, qrModal.orderId, qrModal.paid, globalMutate]);

  const handleManualPayCheck = async () => {
    if (!qrModal.orderId) return;
    setQrModal((prev) => ({ ...prev, checking: true, checkNotice: '' }));
    try {
      const res = await ordersApi.checkPayOSStatus(qrModal.orderId);
      if (res?.paid) {
        refreshAllOrders(globalMutate);
        setQrModal((prev) => ({
          ...prev,
          checking: false,
          paid: true,
          checkNotice: 'Đã nhận thanh toán thành công! Đơn hàng đã được tính vào doanh thu Dashboard.'
        }));
      } else {
        setQrModal((prev) => ({
          ...prev,
          checking: false,
          checkNotice: 'PayOS chưa ghi nhận thanh toán cho đơn này.'
        }));
      }
    } catch (e) {
      setQrModal((prev) => ({
        ...prev,
        checking: false,
        checkNotice: e?.message || 'Không kiểm tra được trạng thái PayOS.'
      }));
    }
  };

  const chatBoxRef = useRef(null);

  // ==========================================
  // VỪA KHÍT MÀN HÌNH (desktop): trang không cuộn, từng cột tự cuộn bên trong.
  // Chiều cao = phần còn trống từ đầu trang POS tới trên footer (trừ padding dưới của <main>),
  // tính lại khi đổi kích thước cửa sổ. Màn hình nhỏ (< md) giữ cuộn bình thường vì 3 cột xếp dọc.
  // ==========================================
  const rootRef = useRef(null);
  const isDesktop = useMediaQuery((theme) => theme.breakpoints.up('md'));
  const [fitHeight, setFitHeight] = useState(null);

  useLayoutEffect(() => {
    if (!isDesktop) {
      setFitHeight(null);
      return undefined;
    }

    const measure = () => {
      const el = rootRef.current;
      if (!el) return;
      const top = el.getBoundingClientRect().top + window.scrollY;
      const main = el.closest('main');
      const mainPaddingBottom = main ? parseFloat(window.getComputedStyle(main).paddingBottom) || 0 : 0;
      const footer = document.querySelector('footer');
      const footerHeight = footer ? footer.getBoundingClientRect().height : 0;
      // Tối thiểu 480px để vẫn dùng được trên màn hình thấp (khi đó trang cuộn nhẹ)
      setFitHeight(Math.max(480, Math.floor(window.innerHeight - top - mainPaddingBottom - footerHeight)));
    };

    measure();
    window.addEventListener('resize', measure);
    return () => window.removeEventListener('resize', measure);
  }, [isDesktop]);

  // 1. Tải danh sách hội thoại & tin nhắn từ Backend Webhook
  const fetchConversationsAndMessages = async () => {
    try {
      const [resMsgs, resConvs] = await Promise.all([api('/facebook/webhook/messages'), api('/facebook/webhook/conversations')]);

      const msgList = Array.isArray(resMsgs) ? resMsgs : [];
      const convList = Array.isArray(resConvs) ? resConvs : [];

      setMessages(msgList);
      setConversations(convList);

      // Nếu chưa chọn khách hàng nào và có khách gửi tin nhắn, tự động chọn khách đầu tiên (dùng functional update để không ghi đè khi đang chọn khách khác)
      setSelectedPsid((current) => {
        if (!current && convList.length > 0) {
          return convList[0].psid;
        }
        return current;
      });
    } catch (e) {
      // Bỏ qua lỗi polling nền
    }
  };

  // Đồng bộ thủ công toàn bộ lịch sử tin nhắn từ Facebook Graph API
  // 2. Tải danh sách sản phẩm từ kho THORS
  useEffect(() => {
    getProducts()
      .then((res) => {
        const list = Array.isArray(res) ? res : (res?.data ?? []);
        setProducts(list.filter((p) => String(p?.status || '').toUpperCase() === 'ACTIVE'));
      })
      .catch(() => {});

    getVouchers()
      .then((res) => {
        setVouchers(Array.isArray(res) ? res : []);
      })
      .catch(() => {});

    fetchConversationsAndMessages();

    // Thăm dò tin nhắn mới mỗi 3.5 giây (Real-time polling)
    const interval = setInterval(fetchConversationsAndMessages, 3500);
    return () => clearInterval(interval);
  }, []);

  // Khi chọn một sản phẩm, tải các biến thể (Size/Màu/Tồn kho)
  useEffect(() => {
    if (!selectedProduct) {
      setVariants([]);
      setSelectedVariant(null);
      return;
    }
    const pid = getId(selectedProduct);
    if (!pid) return;

    setLoadingVariants(true);
    Promise.all([getProductById(pid), api(`/in-store-sales/prices/${pid}`).catch(() => ({}))])
      .then(([res, saleMap]) => {
        const rawList = res?.variants ?? [];
        const vList = rawList.map((v) => {
          const vId = v.detailId ?? v.variantId ?? v.id;
          const basePrice = Number(v.price ?? v.salePrice ?? 0);
          const sale = saleMap?.[vId];
          const effectivePrice = sale?.price != null ? Number(sale.price) : basePrice;
          return {
            ...v,
            originalPrice: basePrice,
            price: effectivePrice,
            ...(sale?.available != null ? { sellableQuantity: Number(sale.available) } : {})
          };
        });
        setVariants(vList);
        if (vList.length > 0) {
          // Đang tìm bằng đúng mã TH của một màu/size -> chọn sẵn biến thể đó; không thì ưu tiên biến thể còn hàng
          const typedCode = searchProd.trim().toUpperCase();
          const byCode = typedCode ? vList.find((v) => String(v.code || '').toUpperCase() === typedCode) : null;
          const inStock = vList.find((v) => getStock(v) > 0) || vList[0];
          setSelectedVariant(byCode || inStock);
          if (pendingAddCode && byCode && String(byCode.code || '').toUpperCase() === pendingAddCode) {
            addToCart(selectedProduct, byCode);
            setPendingAddCode(null);
            setSearchProd('');
            setSelectedProduct(null);
          }
        } else {
          setSelectedVariant(null);
        }
      })
      .catch(() => {
        setVariants([]);
        setSelectedVariant(null);
      })
      .finally(() => setLoadingVariants(false));
  }, [selectedProduct]);

  // Ô biến thể đang chọn nằm ngoài khung (vd chọn sẵn theo mã TH) -> trượt hàng ngang tới ô đó
  useEffect(() => {
    const row = variantRowRef.current;
    const vid = selectedVariant?.detailId ?? selectedVariant?.variantId ?? selectedVariant?.id;
    if (!row || vid == null) return;
    const el = row.querySelector(`[data-vid="${vid}"]`);
    if (el && (el.offsetLeft < row.scrollLeft || el.offsetLeft + el.offsetWidth > row.scrollLeft + row.clientWidth)) {
      row.scrollTo({ left: el.offsetLeft, behavior: 'smooth' });
    }
  }, [selectedVariant]);

  // Chuyển đổi mốc thời gian sang millisecond để sắp xếp chuẩn xác 100%
  const parseMsgTime = (msg) => {
    if (msg.rawTime) {
      const d = new Date(msg.rawTime);
      if (!isNaN(d.getTime())) return d.getTime();
    }
    if (msg.timestamp && msg.timestamp.includes('/')) {
      try {
        const [timePart, datePart] = msg.timestamp.split(' ');
        if (datePart && timePart) {
          const [day, month, year] = datePart.split('/');
          const [hour, min, sec] = timePart.split(':');
          const d = new Date(year, month - 1, day, hour, min, sec);
          if (!isNaN(d.getTime())) return d.getTime();
        }
      } catch (ignored) {}
    }
    return 0;
  };

  // Tin nhắn lọc theo khách hàng đang chọn (sắp xếp tăng dần theo thời gian & khử trùng lặp)
  const currentChatMessages = useMemo(() => {
    if (!selectedPsid) return [];
    const list = messages.filter((m) => m.senderPsid === selectedPsid).sort((a, b) => parseMsgTime(a) - parseMsgTime(b));

    const unique = [];
    const seenKeys = new Set();
    for (const msg of list) {
      const key = msg.mid || `${msg.from}_${msg.text?.trim()}`;
      if (seenKeys.has(key)) continue;
      seenKeys.add(key);

      // Nếu là tin nhắn từ Shop, kiểm tra xem tin ngay trước đó có cùng nội dung không (tránh duplicate bubble)
      const prev = unique[unique.length - 1];
      if (prev && prev.from === msg.from && prev.text?.trim() === msg.text?.trim()) {
        const timeDiff = Math.abs(parseMsgTime(msg) - parseMsgTime(prev));
        if (timeDiff < 10000) continue; // trùng lặp nội dung trong vòng 10 giây
      }

      unique.push(msg);
    }
    return unique;
  }, [messages, selectedPsid]);

  // ==========================================
  // TỰ CUỘN KHUNG CHAT
  // Trang tải lại tin nhắn mỗi 3,5 giây; KHÔNG kéo về đáy mỗi lần tải (làm mất vị trí khi đang đọc tin cũ).
  // Chỉ cuộn xuống đáy khi: đổi khách hàng; shop vừa gửi tin; hoặc có tin mới và người dùng đang ở sát đáy.
  // Đang cuộn lên đọc tin cũ mà khách nhắn mới => hiện nút "↓ N tin nhắn mới" thay vì tự kéo xuống.
  // ==========================================
  const stickToBottomRef = useRef(true);
  const lastChatRef = useRef({ psid: null, count: 0, lastMid: null });
  const [atBottom, setAtBottom] = useState(true);
  const [unseenCount, setUnseenCount] = useState(0);

  const scrollChatToBottom = (smooth = false) => {
    const el = chatBoxRef.current;
    if (!el) return;
    el.scrollTo({ top: el.scrollHeight, behavior: smooth ? 'smooth' : 'auto' });
    stickToBottomRef.current = true;
    setAtBottom(true);
    setUnseenCount(0);
  };

  const handleChatScroll = () => {
    const el = chatBoxRef.current;
    if (!el) return;
    const nearBottom = el.scrollHeight - el.scrollTop - el.clientHeight < 80;
    stickToBottomRef.current = nearBottom;
    setAtBottom(nearBottom);
    if (nearBottom) setUnseenCount(0);
  };

  useEffect(() => {
    const prev = lastChatRef.current;
    const last = currentChatMessages[currentChatMessages.length - 1];
    const lastMid = last?.mid ?? null;
    const switched = prev.psid !== selectedPsid;
    const changed = !switched && lastMid !== prev.lastMid && currentChatMessages.length > 0;
    const added = Math.max(0, currentChatMessages.length - prev.count);

    lastChatRef.current = { psid: selectedPsid, count: currentChatMessages.length, lastMid };

    if (switched) {
      // Mở hội thoại khác: luôn bắt đầu ở tin mới nhất
      requestAnimationFrame(() => scrollChatToBottom(false));
      return;
    }
    if (!changed) return; // Lần tải lại không có tin mới => giữ nguyên vị trí cuộn

    if (stickToBottomRef.current || last?.from === 'SHOP') {
      requestAnimationFrame(() => scrollChatToBottom(true));
    } else if (added > 0) {
      setUnseenCount((count) => count + added);
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [currentChatMessages, selectedPsid]);

  // Ảnh (mã QR...) tải xong làm khung cao thêm: nếu đang ở đáy thì giữ ở đáy
  const handleChatImageLoad = () => {
    if (stickToBottomRef.current) scrollChatToBottom(false);
  };

  // Hiển thị link trong tin nhắn thành link bấm được, tự xuống dòng (không tràn ngang khung chat)
  const renderMessageText = (text) =>
    String(text)
      .split(/(https?:\/\/[^\s]+)/g)
      .map((part, idx) =>
        /^https?:\/\//.test(part) ? (
          <Box
            key={idx}
            component="a"
            href={part}
            target="_blank"
            rel="noopener noreferrer"
            onClick={(event) => event.stopPropagation()}
            sx={{ color: 'inherit', textDecoration: 'underline', textUnderlineOffset: 2, wordBreak: 'break-all' }}
          >
            {part}
          </Box>
        ) : (
          part
        )
      );

  // Cuộc trò chuyện của khách đang chọn
  const activeConversation = useMemo(() => {
    return conversations.find((c) => c.psid === selectedPsid);
  }, [conversations, selectedPsid]);

  // Quét thông minh số điện thoại từ các tin nhắn khách hàng gửi đến
  // (nhận cả "0566 238 971", "+84 566.238.971"...; kết quả đã chuẩn hóa về 0xxxxxxxxx)
  const detectedPhone = useMemo(() => {
    if (!currentChatMessages.length) return null;
    for (let i = currentChatMessages.length - 1; i >= 0; i--) {
      const msg = currentChatMessages[i];
      if (msg.from === 'CUSTOMER' && msg.text) {
        const phone = findPhoneInText(msg.text);
        if (phone) return phone;
      }
    }
    return null;
  }, [currentChatMessages]);

  // Quét thông minh Địa chỉ giao hàng từ tin nhắn của khách
  const detectedAddress = useMemo(() => {
    if (!currentChatMessages.length) return null;

    const addressKeywords = [
      'địa chỉ',
      'đc:',
      'dc:',
      'ship về',
      'ship đến',
      'giao đến',
      'giao về',
      'giao ở',
      'ở tại',
      'em ở',
      'mình ở',
      'đường',
      'phố',
      'ngõ',
      'ngách',
      'hẻm',
      'số nhà',
      'tòa nhà',
      'chung cư',
      'phường',
      'xã',
      'thị trấn',
      'quận',
      'huyện',
      'thị xã',
      'tp.',
      'tp ',
      'hà nội',
      'hồ chí minh',
      'hcm',
      'sài gòn',
      'đà nẵng',
      'hải phòng',
      'cần thơ',
      'bắc ninh',
      'bắc giang',
      'nam định',
      'thái bình',
      'quảng ninh',
      'hải dương',
      'thanh hóa',
      'nghệ an',
      'bình dương',
      'đồng nai',
      'vĩnh phúc',
      'phú thọ'
    ];

    for (let i = currentChatMessages.length - 1; i >= 0; i--) {
      const msg = currentChatMessages[i];
      if (msg.from === 'CUSTOMER' && msg.text) {
        const textLower = msg.text.toLowerCase().trim();
        if (textLower.length < 8) continue;

        const withoutPhone = stripPhones(msg.text).replace(/\s+/g, ' ').trim();
        const hasKeyword = addressKeywords.some((kw) => textLower.includes(kw));

        if (hasKeyword && withoutPhone.length >= 6) {
          let cleanAddr = withoutPhone
            .replace(/^(địa chỉ|đc|dc|ship về|ship đến|giao đến|giao về|giao qua|giao ở|mình ở|em ở|nhà ở)[\s:,-]+/i, '')
            .trim();
          if (cleanAddr.length >= 6) {
            return cleanAddr;
          }
        }
      }
    }
    return null;
  }, [currentChatMessages]);

  // Quét sản phẩm KHÁCH nhắc đến trong chat (10 tin gần nhất của khách), trả về NHIỀU sản phẩm:
  //  - bỏ dấu / hoa thường, chỉ khớp NGUYÊN TỪ ("ab" không khớp "abc");
  //  - tên nhiều từ: khớp đủ cụm tên, hoặc khớp phần lớn các từ (>= 2 từ và >= 2/3 số từ) để chịu gõ sai nhẹ
  //    ("áo baby boll" vẫn gợi ý "Áo baby doll"); tên 1 từ: phải khớp nguyên từ.
  // Chỉ là gợi ý: nhân viên vẫn bấm "Chọn" mới thêm. Tin cũ hơn / khớp kém hơn xếp sau, tối đa 5 gợi ý.
  const detectedProductSuggestions = useMemo(() => {
    if (!products.length || !currentChatMessages.length) return [];
    const norm = (v) =>
      String(v ?? '')
        .normalize('NFD')
        .replace(/[\u0300-\u036f]/g, '')
        .replace(/đ/gi, 'd')
        .toLowerCase();
    const words = (v) => norm(v).split(/[^a-z0-9]+/).filter(Boolean);
    const customerMsgs = currentChatMessages.filter((m) => m.from === 'CUSTOMER' && m.text).slice(-10);
    const found = new Map(); // productId -> { product, score }
    customerMsgs.forEach((msg, idx) => {
      const msgWords = words(msg.text);
      if (!msgWords.length) return;
      const msgSet = new Set(msgWords);
      const msgText = ` ${msgWords.join(' ')} `;
      const recency = idx / customerMsgs.length; // tin mới hơn điểm cao hơn
      products.forEach((p) => {
        const nameWords = words(p.productName);
        if (!nameWords.length) return;
        let score = 0;
        if (msgText.includes(` ${nameWords.join(' ')} `)) {
          score = 2; // khớp nguyên cụm tên
        } else if (nameWords.length >= 2) {
          const hit = nameWords.filter((w) => msgSet.has(w)).length;
          if (hit >= 2 && hit / nameWords.length >= 2 / 3) score = hit / nameWords.length;
        }
        if (!score) return;
        const total = score + recency;
        const id = getId(p);
        if (!found.has(id) || found.get(id).score < total) found.set(id, { product: p, score: total });
      });
    });
    return [...found.values()].sort((a, b) => b.score - a.score).slice(0, 5);
  }, [products, currentChatMessages]);

  // Bộ lọc tìm kiếm nhanh sản phẩm
  const filteredProducts = useMemo(() => {
    if (!products || !products.length) return [];
    if (!searchProd.trim()) return products.slice(0, 10);
    // Tìm theo tên, mã SKU (vd TH00012), mã biến thể (searchText) hoặc #id, không phân biệt dấu / hoa thường (giống trang Sản phẩm)
    const norm = (v) =>
      String(v ?? '')
        .normalize('NFD')
        .replace(/[̀-ͯ]/g, '')
        .replace(/đ/gi, 'd')
        .toLowerCase()
        .trim();
    const kw = norm(searchProd);
    const idMatch = kw.match(/^#?(\d+)$/);
    return products.filter(
      (p) =>
        (idMatch && String(p.productId) === idMatch[1]) ||
        norm(p.productName).includes(kw) ||
        norm(p.sku).includes(kw) ||
        norm(p.searchText).includes(kw)
    );
  }, [products, searchProd]);

  // Kiểm tra tính hợp lệ dữ liệu (Validation)
  const nameValid = Boolean(customerName && customerName.trim().length >= 2);
  const phoneValid = normalizePhone(customerPhone) !== null;
  const addressValid = Boolean(addressParts.province && addressParts.ward && addressParts.street.trim().length >= 2);
  const cartValid = cart.length > 0;
  const customerComplete = nameValid && phoneValid && addressValid;
  const customerSummary = customerComplete && !editCustomer;

  // Tách địa chỉ khách nhắn (vd. "12 Lê Lợi, P. Bến Thành, Sài Gòn") thành Tỉnh / Phường / Số nhà rồi điền form.
  // psid: chỉ điền nếu nhân viên vẫn đang ở đúng hội thoại đó khi tách xong (tách cần tải danh sách địa giới).
  const selectedPsidRef = useRef(selectedPsid);
  selectedPsidRef.current = selectedPsid;

  // Form đang hiện địa chỉ tự điền từ tin nhắn nào (null = chưa điền), hoặc 'MANUAL' nếu nhân viên đã sửa tay.
  // Còn tự điền => khách nhắn địa chỉ mới thì tự cập nhật theo tin mới nhất; đã sửa tay => không ghi đè,
  // chỉ báo "Có địa chỉ mới trong tin nhắn" để nhân viên bấm điền khi muốn.
  const addressSourceRef = useRef(null);
  const [addressManual, setAddressManual] = useState(false);
  const [newAddressInChat, setNewAddressInChat] = useState(false);
  // Tương tự cho SĐT
  const phoneManualRef = useRef(false);

  const applyAddressText = async (text, psid = selectedPsid) => {
    const parsed = await parseAddressText(text);
    if (selectedPsidRef.current !== psid) return;
    setAddressParts(parsed);
    addressSourceRef.current = text;
    setAddressManual(false);
    setNewAddressInChat(false);
  };

  const editAddressManually = (next) => {
    setAddressParts(next);
    addressSourceRef.current = 'MANUAL';
    setAddressManual(true);
  };

  const editPhoneManually = (value) => {
    setCustomerPhone(value);
    phoneManualRef.current = true;
  };

  // Tự động điền thông tin khách hàng khi chọn hoặc chuyển đổi cuộc hội thoại
  useEffect(() => {
    setAddressCheck(null);
    if (!selectedPsid) {
      setCustomerName('');
      setCustomerPhone('');
      setAddressParts(EMPTY_ADDRESS);
      return;
    }

    if (activeConversation?.name && !activeConversation.name.startsWith('Khách FB #')) {
      setCustomerName(activeConversation.name);
    } else {
      setCustomerName(`Khách hàng FB (#${selectedPsid.slice(-6)})`);
    }

    setCustomerPhone(detectedPhone || '');
    phoneManualRef.current = false;
    setAddressParts(EMPTY_ADDRESS);
    addressSourceRef.current = null;
    setAddressManual(false);
    setNewAddressInChat(false);
    if (detectedAddress) applyAddressText(detectedAddress, selectedPsid);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [selectedPsid]);

  // Kiểm tra địa chỉ trên bản đồ khi đã đủ Tỉnh + Phường + Số nhà (chờ ngừng gõ 0,8 giây).
  // Cùng dịch vụ mà bước Owner xác nhận đơn dùng: không tìm thấy => cảnh báo ngay khi chốt đơn.
  useEffect(() => {
    if (!addressValid) {
      setAddressCheck(null);
      return undefined;
    }
    const address = customerAddress;
    setAddressCheck({ loading: true, address });
    const timer = setTimeout(async () => {
      try {
        const result = await api(`/facebook/webhook/address-check?address=${encodeURIComponent(address)}`);
        setAddressCheck((current) => (current?.address === address ? { ...result, address, loading: false } : current));
      } catch (err) {
        // Lỗi gọi API của THORS (khác với "dịch vụ bản đồ không phản hồi" do backend trả về)
        const message =
          err?.status === 404
            ? 'Backend chưa có chức năng kiểm tra địa chỉ — hãy khởi động lại backend bản mới.'
            : err?.message || 'Không gọi được máy chủ THORS.';
        setAddressCheck((current) => (current?.address === address ? { status: 'ERROR', message, address, loading: false } : current));
      }
    }, 800);
    return () => clearTimeout(timer);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [customerAddress, addressValid]);

  useEffect(() => {
    if (activeConversation?.name && !activeConversation.name.startsWith('Khách FB #')) {
      setCustomerName(activeConversation.name);
    }
  }, [activeConversation?.name]);

  // Khách nhắn SĐT mới: tự cập nhật nếu nhân viên chưa sửa tay ô SĐT (đã sửa tay => vẫn có chip "Dùng SĐT trong chat")
  useEffect(() => {
    if (detectedPhone && (!customerPhone || !phoneManualRef.current)) {
      setCustomerPhone(detectedPhone);
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [detectedPhone]);

  // Khách nhắn địa chỉ mới: tự điền lại nếu form đang là địa chỉ tự điền; đã sửa tay => chỉ báo có địa chỉ mới
  useEffect(() => {
    if (!detectedAddress || addressSourceRef.current === detectedAddress) return;
    if (addressSourceRef.current === 'MANUAL') {
      setNewAddressInChat(true);
      return;
    }
    applyAddressText(detectedAddress);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [detectedAddress]);

  // Thêm sản phẩm vào giỏ chốt đơn
  const addToCart = (product = selectedProduct, variant = selectedVariant) => {
    // Gọi từ quét mã: truyền thẳng sản phẩm + biến thể; gọi từ nút: dùng cái đang chọn
    const selectedProduct = product;
    const selectedVariant = variant;
    if (!selectedProduct || !selectedVariant) return;
    const vId = selectedVariant.detailId ?? selectedVariant.variantId ?? selectedVariant.id;
    const stock = getStock(selectedVariant);

    if (stock <= 0) {
      setErrorMsg('Biến thể này hiện đã hết hàng trong kho!');
      return;
    }

    setCart((prev) => {
      const idx = prev.findIndex((item) => item.variantId === vId);
      if (idx >= 0) {
        if (prev[idx].quantity >= stock) {
          setErrorMsg('Số lượng vượt quá tồn kho thực tế!');
          return prev;
        }
        const updated = [...prev];
        updated[idx] = { ...updated[idx], quantity: updated[idx].quantity + 1 };
        return updated;
      }
      return [
        ...prev,
        {
          productId: getId(selectedProduct),
          productName: selectedProduct.productName,
          image: selectedProduct.primaryImageUrl || selectedProduct.imageUrl || '',
          variantId: vId,
          size: selectedVariant.size,
          color: selectedVariant.color,
          originalPrice: Number(selectedVariant.originalPrice ?? getPrice(selectedVariant)),
          price: getPrice(selectedVariant),
          stock,
          quantity: 1
        }
      ];
    });
    setErrorMsg('');
  };

  // Thêm theo mã TH: chọn sản phẩm của mã, đánh dấu chờ thêm -> khi tải xong biến thể sẽ tự thêm đúng màu/size vào giỏ
  const addByCode = (entry) => {
    if (!entry || entry.stock <= 0) {
      setErrorMsg('Mã này hiện đã hết hàng trong kho!');
      return { ok: false, message: 'Mã này đã hết hàng' };
    }
    const product = products.find((p) => Number(getId(p)) === Number(entry.productId));
    if (!product) {
      setErrorMsg('Sản phẩm của mã này không còn bán.');
      return { ok: false, message: 'Sản phẩm không còn bán' };
    }
    // Sản phẩm đang mở sẵn: biến thể đã tải, thêm luôn đúng màu/size
    if (selectedProduct && Number(getId(selectedProduct)) === Number(entry.productId)) {
      const v = variants.find((x) => String(x.code || '').toUpperCase() === entry.code);
      if (v) {
        addToCart(selectedProduct, v);
        setSearchProd('');
        return { ok: true, message: `Đã thêm ${entry.productName} (${[entry.color, entry.size].filter(Boolean).join(' / ')})` };
      }
    }
    // Đặt ô tìm = mã để bước tải biến thể chọn đúng màu/size, rồi tự thêm vào giỏ
    setSearchProd(entry.code);
    setPendingAddCode(entry.code);
    setSelectedProduct(product);
    return { ok: true, message: `Đã thêm ${entry.productName} (${[entry.color, entry.size].filter(Boolean).join(' / ')})` };
  };

  // Mã từ camera / máy quét cầm tay
  const addScannedCode = (raw) => {
    const code = normalizeCode(raw);
    const entry = saleCodes.find((c) => c.code === code);
    if (!entry) {
      setErrorMsg(`Không tìm thấy sản phẩm đang bán có mã ${code}.`);
      return { ok: false, message: `Không tìm thấy mã ${code}` };
    }
    return addByCode(entry);
  };

  // Máy quét cầm tay (USB / Bluetooth): bóp cò là thêm vào giỏ, không cần bấm vào ô tìm; hook tự bỏ qua khi đang gõ trong ô nhập
  useBarcodeScanner(addScannedCode, !cameraOpen);

  const updateQuantity = (variantId, delta) => {
    setCart((prev) =>
      prev
        .map((item) => {
          if (item.variantId === variantId) {
            const nextQty = item.quantity + delta;
            if (nextQty <= 0) return null;
            if (nextQty > item.stock) {
              setErrorMsg('Không thể tăng thêm do vượt quá tồn kho!');
              return item;
            }
            return { ...item, quantity: nextQty };
          }
          return item;
        })
        .filter(Boolean)
    );
  };

  const removeFromCart = (variantId) => {
    setCart((prev) => prev.filter((item) => item.variantId !== variantId));
  };

  // Giỏ chưa giữ hàng (chỉ giữ khi chốt đơn) nên trong lúc soạn đơn, quầy / web / đơn khác có thể mua mất:
  // cứ vài giây tải lại "Còn bán" của các món trong giỏ để báo đỏ ngay, nhân viên kịp báo khách trước khi chốt.
  const cartProductKey = useMemo(() => [...new Set(cart.map((c) => c.productId))].sort().join(','), [cart]);
  const refreshCartStock = useCallback(async () => {
    const ids = cartProductKey ? cartProductKey.split(',') : [];
    if (ids.length === 0) return;
    const maps = await Promise.all(ids.map((pid) => api(`/in-store-sales/prices/${pid}`).catch(() => null)));
    const available = {};
    maps.forEach((m) => {
      Object.entries(m || {}).forEach(([detailId, info]) => {
        if (info?.available != null) available[detailId] = Number(info.available);
      });
    });
    setCart((prev) =>
      prev.map((item) =>
        available[item.variantId] != null && available[item.variantId] !== item.stock ? { ...item, stock: available[item.variantId] } : item
      )
    );
  }, [cartProductKey]);

  useEffect(() => {
    if (!cartProductKey) return undefined;
    refreshCartStock();
    const timer = setInterval(() => document.visibilityState === 'visible' && refreshCartStock(), 8000);
    window.addEventListener('focus', refreshCartStock);
    return () => {
      clearInterval(timer);
      window.removeEventListener('focus', refreshCartStock);
    };
  }, [cartProductKey, refreshCartStock]);

  // Món trong giỏ nhiều hơn số còn bán (bị mua mất trong lúc soạn đơn)
  const cartShortages = cart.filter((item) => item.quantity > Number(item.stock ?? 0));
  const shortageText = (item) =>
    Number(item.stock) > 0 ? `chỉ còn ${item.stock}, giỏ đang có ${item.quantity}` : 'đã hết hàng';

  // Tổng số món (cộng số lượng từng dòng)
  const cartQty = cart.reduce((sum, item) => sum + item.quantity, 0);
  const cartTotal = useMemo(() => {
    return cart.reduce((sum, item) => sum + item.price * item.quantity, 0);
  }, [cart]);

  const selectedVoucher = useMemo(
    () => vouchers.find((v) => String(v.promotionId) === String(selectedPromotionId)) || null,
    [vouchers, selectedPromotionId]
  );

  const voucherEvaluation = useMemo(() => {
    if (!selectedVoucher || cart.length === 0) return { eligible: false, discount: 0, reason: '' };
    const now = new Date();
    if (selectedVoucher.startDate && new Date(selectedVoucher.startDate) > now) {
      return { eligible: false, discount: 0, reason: 'Chưa đến thời gian áp dụng mã.' };
    }
    if (selectedVoucher.endDate && new Date(selectedVoucher.endDate) <= now) {
      return { eligible: false, discount: 0, reason: 'Mã giảm giá đã hết hạn.' };
    }
    if (selectedVoucher.remaining != null && Number(selectedVoucher.remaining) <= 0) {
      return { eligible: false, discount: 0, reason: 'Mã giảm giá đã hết lượt.' };
    }
    const minOrder = Number(selectedVoucher.minOrderValue || 0);
    if (cartTotal < minOrder) {
      return { eligible: false, discount: 0, reason: `Cần đơn tối thiểu ${money(minOrder)}.` };
    }
    const val = Number(selectedVoucher.discountValue || 0);
    const discount =
      selectedVoucher.discountType === 'PERCENT' ? Math.round((cartTotal * val) / 100) : Math.min(val, cartTotal);
    return { eligible: true, discount: Math.min(discount, cartTotal), reason: '' };
  }, [selectedVoucher, cart.length, cartTotal]);

  const voucherDiscount = voucherEvaluation.eligible ? voucherEvaluation.discount : 0;
  const shippingFee = useMemo(() => {
    const num = Number(String(shippingFeeInput || '0').replace(/[^0-9]/g, ''));
    return Number.isFinite(num) && num >= 0 ? num : 0;
  }, [shippingFeeInput]);
  const finalTotal = Math.max(0, cartTotal - voucherDiscount) + shippingFee;

  // 3. Gửi tin nhắn trả lời khách hàng qua Messenger API
  // Gửi ảnh từ máy cho khách (khách xin ảnh mẫu): tải lên Cloudinary rồi gửi qua Messenger, mỗi ảnh một tin
  const imageInputRef = useRef(null);
  const [sendingImages, setSendingImages] = useState(0); // số ảnh còn đang gửi
  const handleSendImages = async (fileList) => {
    const files = Array.from(fileList || []);
    if (!files.length || !selectedPsid) return;
    const targetPsid = selectedPsid;
    const bad = files.find((file) => !file.type.startsWith('image/') || file.size > 10 * 1024 * 1024);
    if (bad) {
      setErrorMsg(`"${bad.name}" không gửi được: chỉ nhận tệp ảnh, tối đa 10MB.`);
      return;
    }
    setErrorMsg('');
    setSendingImages(files.length);
    let failed = 0;
    for (const file of files) {
      try {
        const form = new FormData();
        form.append('file', file);
        const up = await api('/facebook/webhook/upload-image', { method: 'POST', form });
        const res = await api('/facebook/webhook/send-image', {
          method: 'POST',
          body: { recipientPsid: targetPsid, imageUrl: up.url }
        });
        if (res?.success === false) throw new Error('send failed');
        const now = new Date();
        setMessages((prev) => [
          ...prev,
          {
            mid: 'local_img_' + Date.now() + '_' + Math.random().toString(36).slice(2, 6),
            senderPsid: targetPsid,
            senderName: 'THORS',
            text: '',
            imageUrl: up.url,
            rawTime: now.toISOString(),
            timestamp: now.toLocaleTimeString('vi-VN') + ' ' + now.toLocaleDateString('vi-VN'),
            from: 'SHOP'
          }
        ]);
      } catch {
        failed++;
      } finally {
        setSendingImages((n) => Math.max(0, n - 1));
      }
    }
    if (failed) {
      setErrorMsg(
        `Không gửi được ${failed}/${files.length} ảnh. Nếu khách đã quá 24h chưa nhắn cho Page, hãy nhờ khách gửi 1 tin rồi thử lại.`
      );
    }
    fetchConversationsAndMessages();
  };

  // Gửi MẪU sản phẩm trong kho cho khách: tối đa 3 ảnh của sản phẩm + 1 tin (tên, giá, màu/size còn bán, link xem
  // trên web). Chỉ liệt kê biến thể đang bán còn hàng để khách không chọn trúng mẫu đã hết.
  const [sendingSampleId, setSendingSampleId] = useState(null);
  const sendProductSample = async (product) => {
    const pid = getId(product);
    if (!pid || !selectedPsid || sendingSampleId) return;
    const targetPsid = selectedPsid;
    setSendingSampleId(pid);
    setErrorMsg('');
    try {
      const [detail, saleMap] = await Promise.all([
        getProductById(pid),
        api(`/in-store-sales/prices/${pid}`).catch(() => ({}))
      ]);
      const variantsInStock = (detail?.variants ?? [])
        .filter((v) => (v.status ?? 'ACTIVE') === 'ACTIVE')
        .map((v) => {
          const vId = v.detailId ?? v.variantId ?? v.id;
          const sale = saleMap?.[vId];
          return {
            size: v.size,
            color: v.color,
            price: sale?.price != null ? Number(sale.price) : Number(v.price ?? 0),
            available: sale?.available != null ? Number(sale.available) : getStock(v)
          };
        })
        .filter((v) => v.available > 0);

      const prices = variantsInStock.map((v) => v.price).filter((p) => p > 0);
      const priceText = prices.length
        ? Math.min(...prices) === Math.max(...prices)
          ? money(Math.min(...prices))
          : `${money(Math.min(...prices))} – ${money(Math.max(...prices))}`
        : null;
      const byColor = new Map();
      variantsInStock.forEach((v) => {
        const key = v.color || 'Mặc định';
        if (!byColor.has(key)) byColor.set(key, []);
        if (v.size && !byColor.get(key).includes(v.size)) byColor.get(key).push(v.size);
      });
      const stockText = byColor.size
        ? [...byColor.entries()].map(([color, sizes]) => (sizes.length ? `${color} (${sizes.join(', ')})` : color)).join('; ')
        : 'Tạm hết hàng';
      const name = detail?.product?.productName || product.productName;
      const text =
        `👗 ${name}\n` +
        (priceText ? `💰 Giá: ${priceText}\n` : '') +
        `🎨 Còn hàng: ${stockText}\n` +
        `🔗 Xem chi tiết: ${window.location.origin}/shop/products/${pid}`;

      const imageUrls = (detail?.images ?? []).map((img) => img.imageUrl).filter(Boolean).slice(0, 3);
      if (!imageUrls.length && (product.primaryImageUrl || product.imageUrl)) imageUrls.push(product.primaryImageUrl || product.imageUrl);

      let failed = 0;
      for (const imageUrl of imageUrls) {
        const res = await api('/facebook/webhook/send-image', { method: 'POST', body: { recipientPsid: targetPsid, imageUrl } }).catch(
          () => ({ success: false })
        );
        if (res?.success === false) failed++;
      }
      const sendRes = await api('/facebook/webhook/send', { method: 'POST', body: { recipientPsid: targetPsid, message: text } }).catch(
        (e) => ({ success: false, error: e?.message })
      );
      if (sendRes?.success === false) {
        setErrorMsg(sendRes.error || 'Không gửi được thông tin mẫu qua Facebook.');
      } else if (failed) {
        setErrorMsg(`Đã gửi thông tin mẫu nhưng ${failed}/${imageUrls.length} ảnh không gửi được.`);
      }
      await fetchConversationsAndMessages();
    } catch (e) {
      setErrorMsg('Không gửi được mẫu: ' + (e?.message || 'vui lòng thử lại'));
    } finally {
      setSendingSampleId(null);
    }
  };

  const handleSendMessage = async (textToSend) => {
    const text = textToSend || replyText;
    if (!text.trim() || !selectedPsid || sendingMsg) return;

    setSendingMsg(true);
    setErrorMsg('');
    const targetPsid = selectedPsid;
    try {
      const now = new Date();
      const sendRes = await api('/facebook/webhook/send', {
        method: 'POST',
        body: {
          recipientPsid: targetPsid,
          message: text.trim()
        }
      });

      if (sendRes && sendRes.success === false) {
        setErrorMsg(sendRes.error || 'Không thể gửi tin nhắn qua Facebook.');
        return;
      }

      // Hiển thị ngay lập tức tin nhắn của Shop vào khung chat
      const localMsg = {
        mid: 'local_' + Date.now(),
        senderPsid: targetPsid,
        senderName: 'THORS',
        text: text.trim(),
        rawTime: now.toISOString(),
        timestamp: now.toLocaleTimeString('vi-VN') + ' ' + now.toLocaleDateString('vi-VN'),
        from: 'SHOP'
      };
      setMessages((prev) => [...prev, localMsg]);
      setReplyText('');
      await fetchConversationsAndMessages();
    } catch (e) {
      setErrorMsg('Không thể gửi tin nhắn qua Facebook: ' + (e.message || 'Lỗi mạng'));
    } finally {
      setSendingMsg(false);
    }
  };

  // 4. Chốt đơn & Tự động tạo link PayOS + Mã VietQR gửi vào Messenger cho khách
  const handleCreateOrderAndSendPayOS = async () => {
    setSubmitAttempted(true);

    if (!selectedPsid) {
      setErrorMsg('Chưa chọn khách hàng Facebook để gửi link đơn!');
      return;
    }
    if (!nameValid) {
      setErrorMsg('Vui lòng nhập họ tên người nhận (tối thiểu 2 ký tự)!');
      return;
    }
    if (!phoneValid) {
      setErrorMsg('Số điện thoại không hợp lệ! Vui lòng nhập đúng 10 số di động (ví dụ: 0987654321).');
      return;
    }
    if (!addressValid) {
      setErrorMsg('Vui lòng chọn Tỉnh/Thành phố, Phường/Xã và nhập số nhà, tên đường!');
      return;
    }
    if (!cartValid) {
      setErrorMsg('Vui lòng chọn ít nhất 1 sản phẩm vào đơn hàng!');
      return;
    }
    if (cartShortages.length > 0) {
      setErrorMsg(
        'Không đủ hàng: ' +
          cartShortages.map((item) => `${item.productName} (${item.size}/${item.color}) ${shortageText(item)}`).join('; ') +
          '. Giảm số lượng hoặc bỏ món rồi chốt lại.'
      );
      return;
    }
    // Địa chỉ không có trên bản đồ: Owner sẽ bị chặn khi xác nhận đơn => hỏi lại trước khi tạo
    if (
      addressCheck?.status === 'NOT_FOUND' &&
      !window.confirm(
        'Địa chỉ này không tìm thấy trên bản đồ, chủ shop sẽ không xác nhận được đơn cho tới khi sửa địa chỉ.\n\nVẫn tạo đơn?'
      )
    ) {
      return;
    }

    const phone = normalizePhone(customerPhone);
    setCustomerPhone(phone);
    setCreatingOrder(true);
    setErrorMsg('');
    setOrderSuccessMsg('');

    try {
      if (selectedVoucher && !voucherEvaluation.eligible) {
        setErrorMsg(voucherEvaluation.reason || 'Mã giảm giá chưa đủ điều kiện áp dụng.');
        return;
      }

      // Bước A: Tạo đơn hàng (chờ xác nhận) và GIỮ hàng; chủ shop xác nhận đơn mới trừ kho
      const isOnline = paymentMethod === 'ONLINE';
      const orderResult = await api('/facebook/webhook/order', {
        method: 'POST',
        body: {
          items: cart.map((line) => ({
            detailId: line.variantId,
            quantity: line.quantity
          })),
          customerName: customerName.trim(),
          customerPhone: phone,
          customerAddress,
          psid: selectedPsid,
          paymentMethod,
          promotionId: voucherEvaluation.eligible ? selectedVoucher.promotionId : null,
          shippingFee,
          shippingPayer
        }
      });

      const orderId = orderResult?.orderId;
      const orderNumber = orderResult?.orderNumber || `#${orderId}`;
      const itemsAmount = Number(orderResult?.itemsAmount ?? cartTotal);
      const promoDiscountApplied = Number(orderResult?.promotionDiscountAmount ?? voucherDiscount);
      const promoNameApplied = orderResult?.promotionName || selectedVoucher?.name || '';
      const shippingApplied = Number(orderResult?.shippingFee ?? shippingFee);
      const totalAmount = Number(orderResult?.totalAmount ?? finalTotal);
      refreshAllOrders(globalMutate);

      // Bước B: Nếu chọn chuyển khoản PayOS thì tạo link & Mã VietQR
      const trackingUrl = `${window.location.origin}/tracking/${encodeURIComponent(orderNumber)}`;
      let payUrl = trackingUrl;
      let qrImageUrl = '';
      let bankInfo = null;

      if (isOnline) {
        try {
          const payRes = await api('/payment/payos/create-link', {
            method: 'POST',
            body: { orderId }
          });
          if (payRes?.checkoutUrl) {
            payUrl = payRes.checkoutUrl;
          }
          if (payRes?.bin && payRes?.accountNumber) {
            const desc = `DH ${orderNumber.replace(/[^a-zA-Z0-9]/g, '').slice(0, 20)}`;
            qrImageUrl = `https://img.vietqr.io/image/${payRes.bin}-${payRes.accountNumber}-compact2.png?amount=${payRes.amount || totalAmount}&addInfo=${encodeURIComponent(desc)}&accountName=${encodeURIComponent(payRes.accountName || 'THORS')}`;
            bankInfo = {
              bin: payRes.bin,
              accountNumber: payRes.accountNumber,
              accountName: payRes.accountName || 'THORS'
            };
          }
        } catch (ignored) {
          // Fallback tạo mã QR dẫn thẳng vào trang theo dõi đơn hàng công khai
          qrImageUrl = `https://api.qrserver.com/v1/create-qr-code/?size=300x300&data=${encodeURIComponent(payUrl)}`;
        }
      }

      // Bước C: Tạo tin nhắn xác nhận kèm thông tin thanh toán phù hợp và link theo dõi
      const paymentSection = isOnline
        ? `\n💳 Bạn vui lòng quét mã VietQR hình bên dưới hoặc truy cập link sau để thanh toán online:\n` +
          `${payUrl}\n\n`
        : `\n🚚 Hình thức thanh toán: Thanh toán khi nhận hàng (COD)\n\n`;
      const closingLine = isOnline
        ? 'Shop sẽ đóng gói và giao hàng ngay khi nhận được thanh toán ạ! ❤️'
        : 'Shop sẽ xác nhận và giao hàng cho bạn trong thời gian sớm nhất ạ! ❤️';

      const pricingLines =
        (promoDiscountApplied > 0 || shippingApplied > 0
          ? `\nTiền hàng: ${money(itemsAmount)}`
          : '') +
        (promoDiscountApplied > 0
          ? `\n🎁 Giảm giá (${promoNameApplied}): -${money(promoDiscountApplied)}`
          : '') +
        (shippingApplied > 0
          ? `\n🚛 Phí vận chuyển: ${money(shippingApplied)}`
          : // Phí ship không tính vào đơn: ghi rõ thỏa thuận để khách không bất ngờ khi nhận hàng
            shippingPayer === 'SHOP'
            ? '\n🚛 Miễn phí vận chuyển (shop chịu phí ship)'
            : '\n🚛 Phí ship bạn thanh toán trực tiếp cho bên giao hàng khi nhận hàng');

      const paymentMsg =
        `🎉 Cảm ơn bạn đã đặt hàng tại THORS!\n\n` +
        `📦 THÔNG TIN ĐƠN HÀNG ${orderNumber}:\n` +
        cart.map((c) => ` • ${c.productName} (${c.size}/${c.color}) x${c.quantity} : ${money(c.price * c.quantity)}`).join('\n') +
        pricingLines +
        `\n\n💵 TỔNG CỘNG: ${money(totalAmount)}\n` +
        `📍 Địa chỉ nhận hàng: ${customerAddress}\n` +
        `📞 SĐT: ${phone}\n` +
        paymentSection +
        `🔍 Theo dõi hành trình giao hàng & yêu cầu đổi trả online tại:\n` +
        `${trackingUrl}\n\n` +
        closingLine;

      // Bước D: Bắn tin nhắn qua Messenger cho khách hàng
      let sendSuccess = true;
      let sendWarningMsg = '';
      try {
        const sendRes = await api('/facebook/webhook/send', {
          method: 'POST',
          body: {
            recipientPsid: selectedPsid,
            message: paymentMsg
          }
        });
        if (sendRes && sendRes.success === false) {
          sendSuccess = false;
          sendWarningMsg = sendRes.error || '';
        }
      } catch (err) {
        sendSuccess = false;
        sendWarningMsg = err.message || '';
      }

      // Bước E: Gửi trực tiếp ảnh Mã QR VietQR vào Messenger nếu là đơn ONLINE
      if (isOnline && qrImageUrl && sendSuccess) {
        try {
          await api('/facebook/webhook/send-image', {
            method: 'POST',
            body: {
              recipientPsid: selectedPsid,
              imageUrl: qrImageUrl
            }
          });
        } catch (ignored) {}
      }

      // Mở modal hiển thị mã QR VietQR nếu là đơn chuyển khoản PayOS
      if (isOnline) {
        setQrModal({
          open: true,
          orderId,
          orderNumber,
          totalAmount,
          qrImageUrl,
          payUrl,
          bankName: bankInfo ? `Ngân hàng (BIN: ${bankInfo.bin})` : 'VietQR / PayOS',
          accountNumber: bankInfo?.accountNumber || '',
          accountName: bankInfo?.accountName || 'THORS',
          copied: false,
          paid: false,
          checking: false,
          checkNotice: ''
        });
      }

      const channelNote = isOnline ? 'gửi link + mã QR cho khách' : 'tạo đơn thu hộ COD cho khách';
      if (sendSuccess) {
        setOrderSuccessMsg(
          `Tạo đơn ${orderNumber} thành công, đã giữ hàng và ${channelNote}. Đơn đang chờ xử lý ở mục "Đơn hàng Facebook" (xác nhận mới trừ kho).`
        );
      } else {
        setOrderSuccessMsg(
          `Tạo đơn ${orderNumber} thành công, đã giữ hàng. Đơn đang chờ xử lý ở mục "Đơn hàng Facebook" (xác nhận mới trừ kho).`
        );
        setErrorMsg(
          `Chưa gửi được tin nhắn Messenger: ${sendWarningMsg || 'Khách đã quá 24h chưa nhắn tin cho Page, vui lòng bảo khách gửi 1 tin vào Page để nhận tin nhắn!'}`
        );
      }
      setCart([]);
      setSelectedPromotionId('');
      setShippingFeeInput('0');
      setSubmitAttempted(false);
      getVouchers()
        .then((res) => setVouchers(Array.isArray(res) ? res : []))
        .catch(() => {});
      await fetchConversationsAndMessages();
    } catch (e) {
      if (e?.code === 'OUT_OF_STOCK' || /chỉ còn/.test(e?.message || '')) {
        // Giữ nguyên giỏ, cập nhật số còn bán để món thiếu hiện đỏ; nhân viên sửa rồi chốt lại
        refreshCartStock();
        setErrorMsg('Không đủ hàng: ' + (e.message || '') + ' Giỏ đã cập nhật số còn bán, sửa số lượng rồi chốt lại.');
      } else {
        setErrorMsg('Lỗi tạo đơn: ' + (e.message || 'Vui lòng thử lại'));
      }
    } finally {
      setCreatingOrder(false);
    }
  };

  // Mẫu câu trả lời nhanh tiện lợi
  const quickReplies = [
    'Dạ chào bạn! THORS có thể hỗ trợ gì cho bạn ạ?',
    'Mẫu này bên shop đang có sẵn đủ Size và Màu nha bạn!',
    'Dạ bạn cho shop xin Số điện thoại và Địa chỉ nhận hàng nhé!'
  ];

  return (
    <Box
      ref={rootRef}
      sx={{
        display: 'flex',
        flexDirection: 'column',
        // Desktop: cao đúng phần màn hình còn trống => không cuộn cả trang
        height: fitHeight ?? 'auto'
      }}
    >
      {/* Tiêu đề trang & Thanh trạng thái kết nối Fanpage */}
      <Stack
        direction="row"
        sx={{ alignItems: 'center', justifyContent: 'space-between', mb: 1.5, flexShrink: 0, gap: 2, flexWrap: 'wrap' }}
      >
        <Box>
          <Stack direction="row" spacing={1.5} sx={{ alignItems: 'center' }}>
            <Typography variant="h3" sx={{ ...pageTitleSx, color: C.text }}>
              Bán hàng qua Facebook
            </Typography>
            <Chip
              icon={<CheckCircleOutlined style={{ color: C.success }} />}
              label="Fanpage THORS: Đang kết nối"
              size="small"
              sx={{
                bgcolor: '#DCFCE7',
                color: C.success,
                fontWeight: 600,
                fontSize: 13,
                height: 26,
                borderRadius: '999px'
              }}
            />
          </Stack>
        </Box>
        {/* Không còn giờ cập nhật + nút đồng bộ tay: trang tự tải tin mỗi 3,5 giây, backend tự kéo từ Facebook mỗi 10 giây */}
      </Stack>

      {/* Thông báo cùng kiểu trang Danh mục: chữ 13.5 đậm vừa, bo góc; tự tắt (thành công 4 giây, lỗi 6 giây),
          thanh thời gian ở đáy, rê chuột để tạm dừng */}
      {orderSuccessMsg && (
        <AutoDismissAlert severity="success" onClose={() => setOrderSuccessMsg('')} sx={pageAlertSx}>
          {orderSuccessMsg}{' '}
          <Box component={RouterLink} to="/facebook-orders" sx={{ color: 'inherit', fontWeight: 700, whiteSpace: 'nowrap' }}>
            Xem đơn Facebook →
          </Box>
        </AutoDismissAlert>
      )}
      {errorMsg && (
        // Lỗi cũng tự tắt (6 giây, dài hơn thông báo thành công để kịp đọc); rê chuột để giữ lại
        <AutoDismissAlert severity="error" duration={6000} onClose={() => setErrorMsg('')} sx={pageAlertSx}>
          {errorMsg}
        </AutoDismissAlert>
      )}

      {/* Bố cục 3 Cột chuẩn Sapo / Pancake POS — chiếm hết phần còn lại, mỗi cột tự cuộn */}
      <Box
        sx={{
          display: 'grid',
          // Cột hội thoại hẹp lại để khung chat ở giữa rộng hơn
          gridTemplateColumns: { xs: '1fr', md: '220px minmax(0, 1fr) 360px', xl: '250px minmax(0, 1fr) 400px' },
          gridTemplateRows: { md: 'minmax(0, 1fr)' },
          gap: 2,
          flex: 1,
          minHeight: 0,
          // Cho phép từng cột co lại theo chiều cao khung (nội dung cuộn bên trong cột)
          '& > *': { minHeight: 0 },
          // Màn hình nhỏ: 3 cột xếp dọc, mỗi cột cao cố định để vẫn chat / lên đơn được
          // Không đổ bóng quanh 3 khung (chỉ giữ viền)
          '& > .MuiCard-root': { height: { xs: '75vh', md: 'auto' }, boxShadow: 'none' }
        }}
      >
        {/* ==================== CỘT 1: DANH SÁCH KHÁCH HÀNG / HỘI THOẠI ==================== */}
        <Card
          sx={{
            bgcolor: '#fff',
            borderRadius: '14px',
            border: `1px solid ${C.border}`,
            display: 'flex',
            flexDirection: 'column',
            overflow: 'hidden'
          }}
        >
          <Box sx={{ px: 1.5, py: 1, flexShrink: 0, borderBottom: `1px solid ${C.border}` }}>
            <Typography sx={{ fontWeight: 700, fontSize: 14, color: C.text, mb: 0.75 }}>
              Hội thoại Messenger ({conversations.length})
            </Typography>
            <TextField
              fullWidth
              size="small"
              placeholder="Tìm khách hàng..."
              value={searchConv}
              onChange={(e) => setSearchConv(e.target.value)}
              // MUI 9 bỏ InputProps (biểu tượng trong ô bị bỏ qua) -> dùng slotProps.input
              slotProps={{
                input: {
                  startAdornment: (
                    <InputAdornment position="start">
                      <SearchOutlined style={{ color: C.muted }} />
                    </InputAdornment>
                  ),
                  sx: { borderRadius: '8px', fontSize: 13, bgcolor: '#F8FAFC', height: 34 }
                }
              }}
            />
          </Box>

          <Box sx={{ flex: 1, minHeight: 0, overflowY: 'auto', p: 1 }}>
            {conversations.length === 0 ? (
              <Box sx={{ textAlign: 'center', py: 6, px: 2 }}>
                <MessageOutlined style={{ fontSize: 32, color: '#CBD5E1', marginBottom: 8 }} />
                <Typography sx={{ fontSize: 13, color: C.muted, fontWeight: 600 }}>Chưa có tin nhắn mới từ Fanpage</Typography>
                <Typography sx={{ fontSize: 12, color: C.muted, mt: 0.5 }}>Gửi tin nhắn vào Page THORS để bắt đầu hội thoại!</Typography>
              </Box>
            ) : (
              conversations
                .filter(
                  (c) =>
                    !searchConv ||
                    c.psid.includes(searchConv) ||
                    (c.name && c.name.toLowerCase().includes(searchConv.toLowerCase())) ||
                    (c.lastMessage && c.lastMessage.toLowerCase().includes(searchConv.toLowerCase()))
                )
                .map((c) => {
                  const isSelected = selectedPsid === c.psid;
                  return (
                    <Box
                      key={c.psid}
                      onClick={() => setSelectedPsid(c.psid)}
                      sx={{
                        p: 1.5,
                        mb: 1,
                        borderRadius: '10px',
                        cursor: 'pointer',
                        border: `1px solid ${isSelected ? C.main : 'transparent'}`,
                        bgcolor: isSelected ? C.selected : '#fff',
                        transition: 'all 0.15s ease',
                        '&:hover': { bgcolor: isSelected ? C.selected : '#F1F5F9' }
                      }}
                    >
                      <Stack direction="row" spacing={1.25} sx={{ alignItems: 'center' }}>
                        <Avatar src={c.avatar} sx={{ bgcolor: isSelected ? '#087F8C' : '#94A3B8', width: 32, height: 32, fontSize: 13 }}>
                          {c.name ? c.name[0] : <UserOutlined />}
                        </Avatar>
                        <Box sx={{ flex: 1, minWidth: 0 }}>
                          <Stack direction="row" sx={{ justifyContent: 'space-between', alignItems: 'center' }}>
                            <Typography sx={{ fontWeight: 700, fontSize: 13, color: C.text }}>
                              {c.name || `Khách FB #${c.psid.slice(-6)}`}
                            </Typography>
                            <Typography sx={{ fontSize: 11.5, color: C.muted }}>{c.lastTimestamp?.split(' ')[0] || ''}</Typography>
                          </Stack>
                          <Typography
                            sx={{
                              fontSize: 12.5,
                              color: C.muted,
                              whiteSpace: 'nowrap',
                              overflow: 'hidden',
                              textOverflow: 'ellipsis',
                              mt: 0.25
                            }}
                          >
                            {c.lastMessage || 'Hình ảnh / tệp đính kèm'}
                          </Typography>
                        </Box>
                      </Stack>
                    </Box>
                  );
                })
            )}
          </Box>
        </Card>

        {/* ==================== CỘT 2: KHUNG CHAT TRỰC TIẾP 2 CHIỀU ==================== */}
        <Card
          sx={{
            bgcolor: '#fff',
            borderRadius: '14px',
            border: `1px solid ${C.border}`,
            display: 'flex',
            flexDirection: 'column',
            overflow: 'hidden'
          }}
        >
          {/* Header khung chat */}
          <Box sx={{ px: 1.5, py: 0.75, flexShrink: 0, borderBottom: `1px solid ${C.border}`, bgcolor: '#FAFAFA' }}>
            <Stack direction="row" sx={{ justifyContent: 'space-between', alignItems: 'center' }}>
              <Stack direction="row" spacing={1.25} sx={{ alignItems: 'center' }}>
                <Avatar src={activeConversation?.avatar} sx={{ bgcolor: '#087F8C', width: 28, height: 28, fontSize: 12 }}>
                  {activeConversation?.name ? activeConversation.name[0] : <UserOutlined />}
                </Avatar>
                {/* Tên + trạng thái trên một dòng cho gọn */}
                <Box sx={{ display: 'flex', alignItems: 'baseline', gap: 1, flexWrap: 'wrap', minWidth: 0 }}>
                  <Typography sx={{ fontWeight: 700, fontSize: 14, color: C.text }}>
                    {activeConversation?.name || (selectedPsid ? `Khách hàng Facebook (#${selectedPsid})` : 'Chọn khách hàng để chat')}
                  </Typography>
                  <Typography sx={{ fontSize: 11.5, color: C.success, fontWeight: 600 }}>● Messenger</Typography>
                </Box>
              </Stack>
            </Stack>
          </Box>

          {/* Danh sách tin nhắn */}
          <Box sx={{ position: 'relative', flex: 1, minHeight: 0, display: 'flex', flexDirection: 'column' }}>
            <Box
              ref={chatBoxRef}
              onScroll={handleChatScroll}
              sx={{ flex: 1, minHeight: 0, overflowY: 'auto', overflowX: 'hidden', p: 2, bgcolor: '#F8FAFC' }}
            >
              {!selectedPsid ? (
                <Box sx={{ textAlign: 'center', py: 10 }}>
                  <Typography sx={{ color: C.muted, fontSize: 13 }}>Vui lòng chọn một cuộc trò chuyện ở cột bên trái</Typography>
                </Box>
              ) : currentChatMessages.length === 0 ? (
                <Box sx={{ textAlign: 'center', py: 10 }}>
                  <Typography sx={{ color: C.muted, fontSize: 13 }}>Chưa có lịch sử tin nhắn với khách hàng này</Typography>
                </Box>
              ) : (
                currentChatMessages.map((msg, i) => {
                  const isShop = msg.from === 'SHOP';
                  return (
                    <Box
                      key={msg.mid || i}
                      sx={{
                        display: 'flex',
                        justifyContent: isShop ? 'flex-end' : 'flex-start',
                        mb: 1.75
                      }}
                    >
                      {/* Bong bóng rộng hơn (90%), đệm và giãn dòng nhỏ lại: tin dài (xác nhận đơn) thấp hơn, thấy được nhiều tin */}
                      <Box sx={{ maxWidth: '90%', minWidth: 0 }}>
                        <Box
                          sx={{
                            px: 1.5,
                            py: 1,
                            borderRadius: isShop ? '14px 14px 2px 14px' : '14px 14px 14px 2px',
                            bgcolor: isShop ? '#E6FAFC' : '#fff',
                            color: C.text,
                            border: isShop ? '1px solid #BDEFF5' : `1px solid ${C.border}`,
                            whiteSpace: 'pre-wrap',
                            // Link / chuỗi dài tự xuống dòng thay vì làm tràn ngang khung chat
                            overflowWrap: 'anywhere',
                            wordBreak: 'break-word',
                            fontSize: 13,
                            lineHeight: 1.35
                          }}
                        >
                          {msg.imageUrl && (
                            <Box
                              component="img"
                              src={msg.imageUrl}
                              alt="Hình ảnh"
                              onLoad={handleChatImageLoad}
                              sx={{
                                maxWidth: '100%',
                                maxHeight: 220,
                                borderRadius: '8px',
                                mb: msg.text ? 1 : 0,
                                display: 'block'
                              }}
                            />
                          )}
                          {/* Không có chữ: chỉ hiện ảnh / nhãn dán (nếu có); không còn dòng chữ thay thế */}
                          {msg.text ? renderMessageText(msg.text) : null}
                        </Box>
                        <Typography
                          sx={{
                            fontSize: 11.5,
                            color: C.muted,
                            mt: 0.4,
                            textAlign: isShop ? 'right' : 'left'
                          }}
                        >
                          {isShop ? 'Shop THORS' : msg.senderName || 'Khách hàng'} • {msg.timestamp || ''}
                        </Typography>
                      </Box>
                    </Box>
                  );
                })
              )}
            </Box>

            {/* Nút xuống tin mới nhất: hiện khi đang cuộn lên đọc tin cũ */}
            {selectedPsid && !atBottom && (
              <Button
                size="small"
                onClick={() => scrollChatToBottom(true)}
                sx={{
                  position: 'absolute',
                  bottom: 12,
                  left: '50%',
                  transform: 'translateX(-50%)',
                  zIndex: 2,
                  textTransform: 'none',
                  fontSize: 13,
                  fontWeight: 700,
                  px: 1.75,
                  py: 0.5,
                  borderRadius: 99,
                  bgcolor: unseenCount > 0 ? C.main : '#fff',
                  color: '#0F172A',
                  border: `1px solid ${unseenCount > 0 ? '#74DCE7' : C.border}`,
                  boxShadow: '0 4px 12px rgba(15, 23, 42, 0.12)',
                  '&:hover': { bgcolor: unseenCount > 0 ? '#76E5EF' : '#F8FAFC' }
                }}
              >
                {unseenCount > 0 ? `↓ ${unseenCount} tin nhắn mới` : '↓ Tin mới nhất'}
              </Button>
            )}
          </Box>

          {/* Các nút trả lời nhanh: một hàng, kéo ngang khi không đủ chỗ (không xuống nhiều dòng chiếm chỗ khung tin nhắn) */}
          <Box
            sx={{
              px: 1.25,
              pt: 0.75,
              bgcolor: '#fff',
              borderTop: `1px solid ${C.border}`,
              display: 'flex',
              gap: 0.75,
              flexWrap: 'nowrap',
              overflowX: 'auto',
              flexShrink: 0,
              scrollbarWidth: 'none',
              '&::-webkit-scrollbar': { display: 'none' },
              '& .MuiChip-root': { flexShrink: 0 }
            }}
          >
            {quickReplies.map((qr, index) => (
              <Chip
                key={index}
                label={qr}
                size="small"
                clickable
                onClick={() => handleSendMessage(qr)}
                sx={{
                  fontSize: 12,
                  fontWeight: 500,
                  height: 24,
                  bgcolor: '#fff',
                  border: `1px solid ${C.border}`,
                  borderRadius: '999px',
                  '&:hover': { bgcolor: C.selected, borderColor: '#BDEFF5' }
                }}
              />
            ))}
          </Box>

          {/* Ô nhập tin nhắn */}
          <Box sx={{ px: 1.25, py: 0.75, flexShrink: 0, bgcolor: '#fff' }}>
            <Stack direction="row" spacing={1}>
              {/* Gửi ảnh mẫu cho khách: chọn 1 hoặc nhiều ảnh từ máy */}
              <input
                ref={imageInputRef}
                type="file"
                accept="image/*"
                multiple
                hidden
                onChange={(e) => {
                  handleSendImages(e.target.files);
                  e.target.value = '';
                }}
              />
              <Tooltip title={sendingImages ? `Đang gửi ${sendingImages} ảnh...` : 'Gửi ảnh cho khách'}>
                <span>
                  <IconButton
                    aria-label="Gửi ảnh cho khách"
                    disabled={!selectedPsid || sendingImages > 0}
                    onClick={() => imageInputRef.current?.click()}
                    sx={{ border: `1px solid ${C.border}`, borderRadius: '10px', width: 40, height: 40, color: '#087F8C' }}
                  >
                    {sendingImages > 0 ? <CircularProgress size={16} /> : <PictureOutlined />}
                  </IconButton>
                </span>
              </Tooltip>
              <TextField
                fullWidth
                size="small"
                placeholder={selectedPsid ? 'Nhập tin nhắn phản hồi cho khách...' : 'Chọn khách để gửi tin...'}
                disabled={!selectedPsid || sendingMsg}
                value={replyText}
                onChange={(e) => setReplyText(e.target.value)}
                onKeyDown={(e) => {
                  if (e.key === 'Enter' && !e.shiftKey) {
                    e.preventDefault();
                    handleSendMessage();
                  }
                }}
                sx={{ '& .MuiOutlinedInput-root': { borderRadius: '10px', fontSize: 13 } }}
              />
              <Button
                variant="contained"
                disabled={!selectedPsid || !replyText.trim() || sendingMsg}
                onClick={() => handleSendMessage()}
                sx={{
                  bgcolor: '#087F8C',
                  color: '#fff',
                  borderRadius: '10px',
                  minWidth: 48,
                  px: 2,
                  '&:hover': { bgcolor: '#066670' }
                }}
              >
                {sendingMsg ? <CircularProgress size={16} sx={{ color: '#fff' }} /> : <SendOutlined />}
              </Button>
            </Stack>
          </Box>
        </Card>

        {/* ==================== CỘT 3: WIDGET CHỐT ĐƠN & GỬI LINK PAYOS ==================== */}
        <Card
          sx={{
            bgcolor: '#fff',
            borderRadius: '14px',
            border: `1px solid ${C.border}`,
            display: 'flex',
            flexDirection: 'column',
            overflow: 'hidden'
          }}
        >
          <Box sx={{ px: 1.5, py: 1, flexShrink: 0, borderBottom: `1px solid ${C.border}`, bgcolor: '#FAFAFA' }}>
            <Stack direction="row" spacing={1} sx={{ alignItems: 'center' }}>
              <ShoppingOutlined style={{ fontSize: 16, color: '#087F8C' }} />
              <Typography sx={{ fontWeight: 700, fontSize: 14, color: C.text }}>Tạo đơn nhanh</Typography>
            </Stack>
          </Box>

          <Box sx={{ flex: 1, minHeight: 0, overflowY: 'auto', p: 2 }}>
            {/* 1. Người nhận: đủ họ tên + SĐT + địa chỉ thì gọn thành 1 dòng (Sửa để mở lại); thiếu / bấm chốt bị lỗi thì mở form */}
            {customerSummary ? (
              <Box sx={{ display: 'flex', alignItems: 'flex-start', gap: 1, p: 1.25, mb: 1.5, borderRadius: '10px', border: `1px solid ${C.border}`, bgcolor: '#F8FAFC' }}>
                <UserOutlined style={{ fontSize: 15, color: '#087F8C', marginTop: 2 }} />
                <Box sx={{ flex: 1, minWidth: 0 }}>
                  <Typography sx={{ fontSize: 13, fontWeight: 700, color: C.text }} noWrap>
                    {customerName.trim()} · {normalizePhone(customerPhone) || customerPhone}
                  </Typography>
                  <Typography sx={{ fontSize: 12, color: C.muted, lineHeight: 1.35 }}>
                    {[addressParts.street, addressParts.ward?.name, addressParts.province?.name].filter(Boolean).join(', ')}
                  </Typography>
                </Box>
                <Button size="small" onClick={() => setEditCustomer(true)} sx={{ minWidth: 0, px: 1, py: 0, fontSize: 12, fontWeight: 700, textTransform: 'none', color: '#087F8C' }}>
                  Sửa
                </Button>
              </Box>
            ) : (
              <>
            <Box sx={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', mb: 1 }}>
              <Typography sx={{ fontSize: 12.5, fontWeight: 700, color: C.text }}>1. Thông tin người nhận</Typography>
              {customerComplete && (
                <Button size="small" onClick={() => setEditCustomer(false)} sx={{ minWidth: 0, px: 1, py: 0, fontSize: 12, fontWeight: 700, textTransform: 'none', color: '#087F8C' }}>
                  Xong
                </Button>
              )}
            </Box>
            <Box sx={{ display: 'flex', flexDirection: 'column', gap: 1.25, mb: 2 }}>
              {/* Họ tên */}
              <Box>
                <Typography sx={formLabelSx}>
                  Họ tên người nhận{' '}
                  <Box component="span" sx={{ color: C.danger }}>
                    *
                  </Box>
                </Typography>
                <TextField
                  fullWidth
                  size="small"
                  placeholder="VD: Nguyễn Văn A"
                  value={customerName}
                  onChange={(e) => setCustomerName(e.target.value)}
                  error={submitAttempted && !nameValid}
                  helperText={submitAttempted && !nameValid ? 'Nhập họ tên (tối thiểu 2 ký tự)' : ''}
                  slotProps={{ htmlInput: { maxLength: 100 } }}
                  sx={formInputSx}
                />
              </Box>

              {/* Số điện thoại: nhận mọi kiểu viết, tự chuẩn hóa khi rời ô */}
              <Box>
                <Typography sx={formLabelSx}>
                  Số điện thoại{' '}
                  <Box component="span" sx={{ color: C.danger }}>
                    *
                  </Box>
                </Typography>
                <TextField
                  fullWidth
                  size="small"
                  placeholder="VD: 0912 345 678"
                  value={customerPhone}
                  onChange={(e) => editPhoneManually(e.target.value)}
                  onBlur={() => {
                    const phone = normalizePhone(customerPhone);
                    if (phone) setCustomerPhone(phone);
                  }}
                  error={(submitAttempted || customerPhone.replace(/\D/g, '').length >= 10) && !phoneValid}
                  helperText={
                    (submitAttempted || customerPhone.replace(/\D/g, '').length >= 10) && !phoneValid
                      ? 'SĐT di động 10 số, đầu 03/05/07/08/09 (VD: 0912345678)'
                      : ''
                  }
                  slotProps={{ htmlInput: { inputMode: 'tel', maxLength: 20 } }}
                  sx={formInputSx}
                />
                {detectedPhone && normalizePhone(customerPhone) !== detectedPhone && (
                  <Chip
                    size="small"
                    label={`Dùng SĐT trong chat: ${detectedPhone}`}
                    onClick={() => {
                      setCustomerPhone(detectedPhone);
                      phoneManualRef.current = false;
                    }}
                    sx={{ mt: 0.5, fontSize: 12, cursor: 'pointer', bgcolor: '#E0F2FE', color: '#0E7490', fontWeight: 600 }}
                  />
                )}
              </Box>

              {/* Địa chỉ 3 phần + kiểm tra bản đồ */}
              <Box>
                <Box sx={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 1, mb: 0.75 }}>
                  <Typography sx={{ ...formLabelSx, mb: 0 }}>Địa chỉ giao hàng</Typography>
                  {detectedAddress && (addressManual || addressSourceRef.current !== detectedAddress) && (
                    <Tooltip title={`Tách địa chỉ khách nhắn: "${detectedAddress}"`}>
                      <Chip
                        size="small"
                        label={newAddressInChat ? 'Có địa chỉ mới trong tin nhắn — điền' : 'Điền lại từ tin nhắn'}
                        onClick={() => applyAddressText(detectedAddress)}
                        sx={{
                          fontSize: 12,
                          cursor: 'pointer',
                          bgcolor: '#FFF7AE',
                          color: '#713F12',
                          fontWeight: newAddressInChat ? 700 : 600,
                          border: newAddressInChat ? '1px solid #EAB308' : 'none'
                        }}
                      />
                    </Tooltip>
                  )}
                </Box>
                <ShippingAddressFields
                  value={addressParts}
                  onChange={editAddressManually}
                  showErrors={submitAttempted}
                  check={addressCheck}
                />
              </Box>
            </Box>

              </>
            )}

            <Divider sx={{ my: 1.5, borderColor: C.border }} />

            {/* 2. Chọn sản phẩm từ Kho THORS */}
            <Typography sx={{ fontSize: 12.5, fontWeight: 700, color: C.text, mb: 1 }}>2. Chọn sản phẩm từ kho THORS</Typography>

            {/* Gợi ý các sản phẩm khách nhắc trong chat (bỏ qua món đang mở / đã có trong giỏ) */}
            {(() => {
              const inCartIds = new Set(cart.map((c) => String(c.productId)));
              const suggestions = detectedProductSuggestions.filter(
                ({ product }) =>
                  !inCartIds.has(String(getId(product))) && (!selectedProduct || getId(selectedProduct) !== getId(product))
              );
              if (!suggestions.length) return null;
              return (
              <Box
                sx={{
                  mb: 1.5,
                  p: 1.2,
                  borderRadius: '8px',
                  bgcolor: '#FEF9C3',
                  border: '1px dashed #EAB308'
                }}
              >
                <Stack direction="row" spacing={0.5} sx={{ alignItems: 'center', mb: 0.5 }}>
                  <BulbOutlined style={{ color: '#CA8A04', fontSize: 13 }} />
                  <Typography sx={{ fontSize: 12, fontWeight: 700, color: '#854D0E' }}>Phát hiện trong hội thoại:</Typography>
                </Stack>
                {suggestions.map(({ product }) => (
                <Box key={getId(product)} sx={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 1, py: 0.35 }}>
                  <Typography sx={{ fontSize: 12, color: '#713F12', fontWeight: 600, minWidth: 0, flex: 1 }} noWrap>
                    {product.productName}
                  </Typography>
                  <Button
                    size="small"
                    disabled={!selectedPsid || Boolean(sendingSampleId)}
                    onClick={() => sendProductSample(product)}
                    sx={{ fontSize: 12, fontWeight: 700, textTransform: 'none', color: '#854D0E', px: 0.75, py: 0.3, minWidth: 'auto', whiteSpace: 'nowrap' }}
                  >
                    {sendingSampleId === getId(product) ? <CircularProgress size={12} color="inherit" /> : 'Gửi mẫu'}
                  </Button>
                <Button
                  size="small"
                  variant="contained"
                  onClick={() => setSelectedProduct(product)}
                  sx={{
                    bgcolor: '#EAB308',
                    color: '#713F12',
                    fontSize: 12,
                    fontWeight: 700,
                    textTransform: 'none',
                    px: 1,
                    py: 0.3,
                    minWidth: 'auto',
                    boxShadow: 'none',
                    whiteSpace: 'nowrap',
                    '&:hover': { bgcolor: '#CA8A04', color: '#fff' }
                  }}
                >
                  + Chọn
                </Button>
                </Box>
                ))}
              </Box>
              );
            })()}

            {/* Tìm kiếm nhanh & Chọn sản phẩm */}
            {!selectedProduct ? (
              <Stack spacing={1} sx={{ mb: 1.5 }}>
                <TextField
                  fullWidth
                  size="small"
                  placeholder="Gõ tên, nhập hoặc quét mã (TH...)"
                  value={searchProd}
                  onChange={(e) => setSearchProd(e.target.value)}
                  onKeyDown={(e) => {
                    if (e.key === 'Enter' && codeMatch) {
                      e.preventDefault();
                      addByCode(codeMatch);
                    }
                  }}
                  // MUI 9 bỏ InputProps (biểu tượng trong ô bị bỏ qua) -> dùng slotProps.input
                  slotProps={{
                    input: {
                      startAdornment: (
                        <InputAdornment position="start">
                          <SearchOutlined style={{ color: C.muted, fontSize: 13 }} />
                        </InputAdornment>
                      ),
                      endAdornment: (
                        <InputAdornment position="end">
                          {searchProd && (
                            <IconButton size="small" aria-label="Xóa ô tìm" onClick={() => setSearchProd('')} sx={{ p: 0.25 }}>
                              <CloseOutlined style={{ fontSize: 11.5 }} />
                            </IconButton>
                          )}
                          <IconButton
                            size="small"
                            aria-label="Quét mã bằng camera"
                            title="Có máy quét: cứ bóp cò là thêm vào giỏ. Không có máy quét: bấm để quét bằng camera."
                            onClick={() => setCameraOpen(true)}
                            sx={{ p: 0.25, ml: 0.25 }}
                          >
                            <ScanOutlined style={{ fontSize: 15, color: C.muted }} />
                          </IconButton>
                        </InputAdornment>
                      )
                    }
                  }}
                  sx={{ '& .MuiOutlinedInput-root': { borderRadius: '8px', fontSize: 12.5 } }}
                />

                {/* Đúng mã TH: hiện đúng màu/size (ảnh, mã · màu · size, tồn), Thêm hoặc Enter là vào giỏ */}
                {codeMatch && (
                  <Box
                    onClick={() => addByCode(codeMatch)}
                    sx={{
                      display: 'flex',
                      alignItems: 'center',
                      gap: 1.25,
                      p: 1,
                      borderRadius: '8px',
                      border: '1.5px solid #8EECF5',
                      bgcolor: '#F0FCFE',
                      cursor: codeMatch.stock > 0 ? 'pointer' : 'not-allowed',
                      opacity: codeMatch.stock > 0 ? 1 : 0.6
                    }}
                  >
                    <Avatar src={codeMatch.image || undefined} variant="rounded" sx={{ width: 40, height: 40, bgcolor: '#E0F2FE', color: '#0284C7' }}>
                      {(codeMatch.productName || 'P').charAt(0).toUpperCase()}
                    </Avatar>
                    <Box sx={{ flex: 1, minWidth: 0 }}>
                      <Typography sx={{ fontSize: 12.5, fontWeight: 700, color: C.text }} noWrap>
                        {codeMatch.productName}
                      </Typography>
                      <Typography sx={{ fontSize: 11.5, color: C.muted }} noWrap>
                        <Box component="span" sx={{ fontFamily: 'monospace', fontWeight: 600, color: C.text }}>
                          {codeMatch.code}
                        </Box>
                        {[codeMatch.color, codeMatch.size].filter(Boolean).map((part) => ` · ${part}`)}
                        {codeMatch.stock > 0 ? ` · Tồn ${codeMatch.stock}` : ' · Hết hàng'}
                      </Typography>
                    </Box>
                    <Chip
                      size="small"
                      label={pendingAddCode === codeMatch.code ? 'Đang thêm…' : 'Thêm ↵'}
                      sx={{ fontSize: 11.5, height: 22, bgcolor: '#087F8C', color: '#fff', fontWeight: 700, cursor: 'pointer' }}
                    />
                  </Box>
                )}

                {!searchProd.trim() && !showAllProducts ? (
                  <Button
                    size="small"
                    onClick={() => setShowAllProducts(true)}
                    sx={{ alignSelf: 'flex-start', px: 0.5, fontSize: 12, fontWeight: 600, textTransform: 'none', color: '#087F8C' }}
                  >
                    Xem tất cả sản phẩm ▾
                  </Button>
                ) : (
                <Box
                  sx={{
                    maxHeight: 210,
                    overflowY: 'auto',
                    border: `1px solid ${C.border}`,
                    borderRadius: '8px',
                    bgcolor: '#FAFAFA'
                  }}
                >
                  {filteredProducts.length === 0 ? (
                    <Box sx={{ p: 2, textAlign: 'center' }}>
                      <Typography sx={{ fontSize: 12.5, color: C.muted }}>Không tìm thấy sản phẩm nào</Typography>
                    </Box>
                  ) : (
                    filteredProducts.map((p) => {
                      const pId = getId(p);
                      // API /products trả ảnh chính ở primaryImageUrl (giống trang Sản phẩm); imageUrl / images để dự phòng
                      const pImg = p.primaryImageUrl || p.imageUrl || p.images?.[0]?.imageUrl;
                      return (
                        <Box
                          key={pId}
                          onClick={() => setSelectedProduct(p)}
                          sx={{
                            p: 1,
                            display: 'flex',
                            alignItems: 'center',
                            gap: 1.2,
                            cursor: 'pointer',
                            borderBottom: `1px solid ${C.border}`,
                            '&:last-child': { borderBottom: 'none' },
                            '&:hover': { bgcolor: '#F0F9FF' },
                            transition: 'background-color 0.15s'
                          }}
                        >
                          {pImg ? (
                            <Avatar src={pImg} variant="rounded" sx={{ width: 32, height: 32 }} />
                          ) : (
                            <Avatar
                              variant="rounded"
                              sx={{ width: 32, height: 32, bgcolor: '#E0F2FE', color: '#0284C7', fontSize: 12.5, fontWeight: 700 }}
                            >
                              {(p.productName || 'P').charAt(0).toUpperCase()}
                            </Avatar>
                          )}
                          <Box sx={{ flex: 1, minWidth: 0 }}>
                            <Typography sx={{ fontSize: 12.5, fontWeight: 600, color: C.text }} noWrap>
                              {p.productName}
                            </Typography>
                            {/* Giá + mã SKU (vd AO-0002) để đối chiếu khi khách gửi mã */}
                            <Typography sx={{ fontSize: 12, color: '#087F8C', fontWeight: 600 }} noWrap>
                              {p.priceRange || (p.minPrice != null ? money(p.minPrice) : 'Liên hệ')}
                              {p.sku && (
                                <Box component="span" sx={{ color: C.muted, fontWeight: 500, ml: 0.75 }}>
                                  · {p.sku}
                                </Box>
                              )}
                            </Typography>
                          </Box>
                          <Chip
                            size="small"
                            label="Chọn"
                            sx={{ fontSize: 11.5, height: 22, bgcolor: '#E0F2FE', color: '#0284C7', fontWeight: 700, cursor: 'pointer' }}
                          />
                        </Box>
                      );
                    })
                  )}
                </Box>
                )}
                {showAllProducts && !searchProd.trim() && (
                  <Button size="small" onClick={() => setShowAllProducts(false)} sx={{ alignSelf: 'flex-start', px: 0.5, fontSize: 12, textTransform: 'none', color: C.muted }}>
                    Thu gọn ▴
                  </Button>
                )}
              </Stack>
            ) : (
              /* Đã chọn sản phẩm -> Hiển thị thông tin & Các biến thể trực quan */
              <Box sx={{ mb: 1.5 }}>
                <Box
                  sx={{
                    p: 1.2,
                    bgcolor: '#F0F9FF',
                    borderRadius: '8px',
                    border: '1px solid #BAE6FD',
                    display: 'flex',
                    alignItems: 'center',
                    justifyContent: 'space-between',
                    gap: 1,
                    mb: 1
                  }}
                >
                  <Box sx={{ minWidth: 0 }}>
                    <Typography sx={{ fontSize: 11.5, color: '#0369A1', fontWeight: 700, textTransform: 'uppercase' }}>
                      Sản phẩm đang chọn
                    </Typography>
                    <Typography sx={{ fontSize: 12.5, fontWeight: 700, color: C.text }} noWrap>
                      {selectedProduct.productName}
                    </Typography>
                  </Box>
                  {/* Gửi ảnh + giá + màu/size còn hàng của sản phẩm này cho khách */}
                  <Button
                    size="small"
                    variant="contained"
                    disableElevation
                    disabled={!selectedPsid || Boolean(sendingSampleId)}
                    startIcon={
                      sendingSampleId === getId(selectedProduct) ? <CircularProgress size={12} color="inherit" /> : <PictureOutlined />
                    }
                    onClick={() => sendProductSample(selectedProduct)}
                    sx={{
                      fontSize: 12,
                      textTransform: 'none',
                      bgcolor: '#0284C7',
                      py: 0.25,
                      px: 1,
                      borderRadius: '6px',
                      whiteSpace: 'nowrap',
                      flexShrink: 0,
                      '&:hover': { bgcolor: '#0369A1' }
                    }}
                  >
                    Gửi mẫu
                  </Button>
                  <Button
                    size="small"
                    variant="outlined"
                    startIcon={<SwapOutlined />}
                    onClick={() => {
                      setSelectedProduct(null);
                      setSelectedVariant(null);
                    }}
                    sx={{
                      fontSize: 12,
                      textTransform: 'none',
                      borderColor: '#0284C7',
                      color: '#0284C7',
                      py: 0.25,
                      px: 1,
                      borderRadius: '6px',
                      whiteSpace: 'nowrap',
                      '&:hover': { bgcolor: '#E0F2FE', borderColor: '#0284C7' }
                    }}
                  >
                    Đổi món
                  </Button>
                </Box>

                <Typography sx={{ fontSize: 12, fontWeight: 700, color: C.muted, mb: 0.75 }}>Chọn biến thể (Size / Màu sắc):</Typography>

                {loadingVariants ? (
                  <Box sx={{ textAlign: 'center', py: 1.5 }}>
                    <CircularProgress size={16} />
                  </Box>
                ) : variants.length === 0 ? (
                  <Typography sx={{ fontSize: 12, color: C.danger, mb: 1 }}>Sản phẩm này chưa có biến thể trong kho</Typography>
                ) : (
                  <Box sx={{ display: 'flex', flexDirection: 'column', gap: 1.25 }}>
                    {/* Lưới biến thể: số "Còn bán" = tồn − hàng đang giữ cho đơn khác chờ xác nhận */}
                    {/* Một hàng trượt ngang (2 ô mỗi lần nhìn), nhiều hơn thì bấm ‹ › hoặc vuốt ngang */}
                    <Box sx={{ position: 'relative' }}>
                    {variants.length > 2 && (
                      <>
                        <IconButton
                          size="small"
                          aria-label="Xem biến thể trước"
                          onClick={() => variantRowRef.current?.scrollBy({ left: -variantRowRef.current.clientWidth, behavior: 'smooth' })}
                          sx={variantArrowSx('left')}
                        >
                          <LeftOutlined style={{ fontSize: 11 }} />
                        </IconButton>
                        <IconButton
                          size="small"
                          aria-label="Xem biến thể tiếp"
                          onClick={() => variantRowRef.current?.scrollBy({ left: variantRowRef.current.clientWidth, behavior: 'smooth' })}
                          sx={variantArrowSx('right')}
                        >
                          <RightOutlined style={{ fontSize: 11 }} />
                        </IconButton>
                      </>
                    )}
                    <Box
                      ref={variantRowRef}
                      sx={{
                        display: 'flex',
                        gap: 0.75,
                        overflowX: 'auto',
                        scrollSnapType: 'x mandatory',
                        scrollbarWidth: 'none',
                        '&::-webkit-scrollbar': { display: 'none' },
                        // Mỗi ô rộng nửa khung (thấy 2 ô), không co lại
                        '& > [data-vid]': { flex: '0 0 calc(50% - 3px)', minWidth: 0, scrollSnapAlign: 'start' }
                      }}
                    >
                      {variants.map((v) => {
                        const vId = v.detailId ?? v.variantId ?? v.id;
                        const stock = getStock(v);
                        const isSelected =
                          selectedVariant && (selectedVariant.detailId ?? selectedVariant.variantId ?? selectedVariant.id) === vId;
                        const outOfStock = stock <= 0;
                        const inCart = cart.find((item) => item.variantId === vId)?.quantity ?? 0;

                        return (
                          <Box
                            key={vId}
                            data-vid={vId}
                            role="button"
                            aria-pressed={Boolean(isSelected)}
                            onClick={() => {
                              if (!outOfStock) setSelectedVariant(v);
                            }}
                            sx={{
                              position: 'relative',
                              p: '8px 10px',
                              borderRadius: '10px',
                              border: isSelected ? '1.5px solid #0E7490' : `1px ${outOfStock ? 'dashed' : 'solid'} ${C.border}`,
                              bgcolor: isSelected ? '#F0FCFE' : outOfStock ? '#F8FAFC' : '#fff',
                              boxShadow: isSelected ? '0 0 0 3px rgba(142, 236, 245, 0.35)' : 'none',
                              cursor: outOfStock ? 'not-allowed' : 'pointer',
                              transition: 'all 0.15s ease',
                              '&:hover': !outOfStock && !isSelected ? { borderColor: '#8EECF5', bgcolor: '#FAFEFF' } : {}
                            }}
                          >
                            <Box sx={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 0.5 }}>
                              <Typography
                                sx={{ fontSize: 12.5, fontWeight: 700, color: outOfStock ? '#94A3B8' : isSelected ? '#0E7490' : '#0F172A' }}
                                noWrap
                              >
                                {v.size} / {v.color}
                              </Typography>
                              {isSelected && <CheckOutlined style={{ fontSize: 12, color: '#0E7490' }} />}
                            </Box>
                            {/* Mã TH (mã vạch) của màu/size này, để đối chiếu khi khách gửi mã */}
                            {v.code && (
                              <Typography sx={{ fontSize: 11, color: '#64748B', fontFamily: 'monospace', letterSpacing: 0.2 }} noWrap>
                                {v.code}
                              </Typography>
                            )}
                            <Box sx={{ display: 'flex', alignItems: 'baseline', gap: 0.5, mt: 0.25, flexWrap: 'wrap' }}>
                              <Typography
                                sx={{
                                  fontSize: 12.5,
                                  fontWeight: 700,
                                  color: outOfStock ? '#94A3B8' : Number(v.originalPrice) > getPrice(v) ? '#B91C1C' : '#0F172A',
                                  textDecoration: outOfStock ? 'line-through' : 'none'
                                }}
                              >
                                {money(getPrice(v))}
                              </Typography>
                              {!outOfStock && Number(v.originalPrice) > getPrice(v) && (
                                <Typography sx={{ fontSize: 11.5, color: '#94A3B8', textDecoration: 'line-through' }}>
                                  {money(v.originalPrice)}
                                </Typography>
                              )}
                            </Box>
                            <Box sx={{ display: 'flex', alignItems: 'center', gap: 0.5, mt: 0.5, flexWrap: 'wrap' }}>
                              <Box
                                component="span"
                                sx={{
                                  px: 0.75,
                                  py: '1px',
                                  borderRadius: '6px',
                                  fontSize: 11.5,
                                  fontWeight: 700,
                                  bgcolor: outOfStock ? '#FEE2E2' : stock <= 3 ? '#FFF7AE' : '#E7F6F1',
                                  color: outOfStock ? '#B91C1C' : stock <= 3 ? '#713F12' : '#168B70'
                                }}
                              >
                                {outOfStock ? 'Hết hàng' : `Còn bán ${stock}`}
                              </Box>
                              {inCart > 0 && (
                                <Box component="span" sx={{ fontSize: 11.5, fontWeight: 600, color: '#0E7490' }}>
                                  · Trong giỏ {inCart}
                                </Box>
                              )}
                            </Box>
                          </Box>
                        );
                      })}
                    </Box>
                    </Box>

                    <Button
                      fullWidth
                      variant="contained"
                      onClick={() => addToCart()}
                      disabled={!selectedVariant || getStock(selectedVariant) <= 0}
                      startIcon={<ShoppingOutlined />}
                      sx={{
                        height: 40,
                        bgcolor: '#8EECF5',
                        color: '#0F172A',
                        borderRadius: '10px',
                        textTransform: 'none',
                        fontWeight: 700,
                        fontSize: 13,
                        boxShadow: 'none',
                        '&:hover': { bgcolor: '#76E5EF', boxShadow: '0 2px 8px rgba(142, 236, 245, 0.4)' },
                        '&.Mui-disabled': { bgcolor: '#E2E8F0', color: '#94A3B8' }
                      }}
                    >
                      {selectedVariant ? 'Thêm vào giỏ hàng' : 'Chọn size / màu để thêm vào giỏ'}
                    </Button>
                  </Box>
                )}
              </Box>
            )}

            <Divider sx={{ my: 1.5, borderColor: C.border }} />

            {/* 3. Giỏ hàng chốt đơn */}
            <Typography sx={{ fontSize: 12.5, fontWeight: 700, color: C.text, mb: 1 }}>Giỏ hàng ({cartQty} món)</Typography>

            {submitAttempted && !cartValid && (
              <Alert severity="error" sx={{ mb: 1, py: 0.5, fontSize: 12 }}>
                Vui lòng chọn ít nhất 1 sản phẩm vào giỏ hàng!
              </Alert>
            )}
            {cart.length === 0 ? (
              <Typography sx={{ fontSize: 12.5, color: C.muted, fontStyle: 'italic', py: 1 }}>Chưa có món nào được chọn</Typography>
            ) : (
              <Stack spacing={1} sx={{ mb: 2 }}>
                {cart.map((item) => (
                  <Box
                    key={item.variantId}
                    sx={{
                      display: 'flex',
                      gap: 1.25,
                      p: 1,
                      borderRadius: '10px',
                      // Bị mua mất trong lúc soạn đơn: viền đỏ để nhân viên thấy ngay
                      border: `1px solid ${item.quantity > Number(item.stock ?? 0) ? '#FCA5A5' : C.border}`,
                      bgcolor: item.quantity > Number(item.stock ?? 0) ? '#FEF2F2' : '#fff'
                    }}
                  >
                    <Avatar src={item.image || undefined} variant="rounded" sx={{ width: 44, height: 44, bgcolor: '#E0F2FE', color: '#0284C7', fontSize: 13, fontWeight: 700 }}>
                      {(item.productName || 'P').charAt(0).toUpperCase()}
                    </Avatar>
                    <Box sx={{ flex: 1, minWidth: 0 }}>
                      <Stack direction="row" sx={{ justifyContent: 'space-between', alignItems: 'flex-start', gap: 1 }}>
                        <Typography sx={{ fontSize: 12.5, fontWeight: 700, lineHeight: 1.25, color: C.text }}>{item.productName}</Typography>
                        <IconButton size="small" aria-label="Bỏ khỏi giỏ" onClick={() => removeFromCart(item.variantId)} sx={{ p: 0.25, color: '#94A3B8', '&:hover': { color: C.danger } }}>
                          <DeleteOutlined style={{ fontSize: 12 }} />
                        </IconButton>
                      </Stack>
                      <Typography sx={{ fontSize: 11.5, color: C.muted }}>
                        {item.size} / {item.color} · {money(item.price)}
                        {Number(item.originalPrice) > item.price && (
                          <Box component="span" sx={{ ml: 0.5, textDecoration: 'line-through', color: '#94A3B8' }}>
                            {money(item.originalPrice)}
                          </Box>
                        )}
                      </Typography>
                      <Stack direction="row" sx={{ justifyContent: 'space-between', alignItems: 'center', mt: 0.5 }}>
                        <Stack direction="row" sx={{ alignItems: 'center', border: `1px solid ${C.border}`, borderRadius: '8px' }}>
                          <IconButton size="small" aria-label="Bớt 1" onClick={() => updateQuantity(item.variantId, -1)} sx={{ p: 0.4 }}>
                            <MinusOutlined style={{ fontSize: 10.5 }} />
                          </IconButton>
                          <Typography sx={{ fontSize: 12.5, fontWeight: 700, minWidth: 22, textAlign: 'center' }}>{item.quantity}</Typography>
                          <IconButton size="small" aria-label="Thêm 1" onClick={() => updateQuantity(item.variantId, 1)} sx={{ p: 0.4 }}>
                            <PlusOutlined style={{ fontSize: 10.5 }} />
                          </IconButton>
                        </Stack>
                        <Typography sx={{ fontSize: 13, fontWeight: 700, color: C.text }}>{money(item.price * item.quantity)}</Typography>
                      </Stack>
                      {item.quantity > Number(item.stock ?? 0) && (
                        <Typography sx={{ fontSize: 11.5, fontWeight: 700, color: '#B91C1C', mt: 0.5 }}>
                          Không đủ hàng: {shortageText(item)}
                        </Typography>
                      )}
                    </Box>
                  </Box>
                ))}

              </Stack>
            )}
          </Box>

          {/* Chọn phương thức thanh toán & Chốt đơn */}
          <Box sx={{ p: 1.75, flexShrink: 0, borderTop: `1px solid ${C.border}`, bgcolor: '#fff' }}>
            {/* Tổng tiền luôn thấy (đơn Facebook không áp mã, phí vận chuyển 0 ₫) */}
            <Stack direction="row" sx={{ justifyContent: 'space-between', alignItems: 'baseline', mb: 0.75 }}>
              <Typography sx={{ fontSize: 12.5, color: C.muted }}>
                Tổng {cartQty} món{voucherDiscount > 0 ? ` · giảm ${money(voucherDiscount)}` : ''} ·{' '}
                {shippingFee > 0 ? `ship ${money(shippingFee)}` : shippingPayer === 'SHOP' ? 'shop chịu ship' : 'khách trả ship'}
              </Typography>
              <Typography sx={{ fontSize: 17, fontWeight: 800, color: '#087F8C' }}>{money(finalTotal)}</Typography>
            </Stack>
            {/* Phí ship: chỉ để ghi vào tin nhắn chốt & lưu lại thỏa thuận, không cộng vào tổng */}
            <Box sx={{ mb: 0.5 }}>
              <Typography sx={{ fontSize: 11.5, fontWeight: 700, color: C.muted, mb: 0.25 }}>
                Phí ship
              </Typography>
              <RadioGroup row value={shippingPayer} onChange={(e) => setShippingPayer(e.target.value)} sx={{ gap: 1 }}>
                <FormControlLabel
                  value="CUSTOMER"
                  control={<Radio size="small" />}
                  label={<Typography sx={{ fontSize: 12.5, fontWeight: 600 }}>Khách trả ship</Typography>}
                  sx={{ mr: 1 }}
                />
                <FormControlLabel
                  value="SHOP"
                  control={<Radio size="small" />}
                  label={<Typography sx={{ fontSize: 12.5, fontWeight: 600 }}>Shop chịu ship</Typography>}
                  sx={{ mr: 0 }}
                />
              </RadioGroup>
            </Box>
            <Box sx={{ mb: 1.25 }}>
              <Typography sx={{ fontSize: 11.5, fontWeight: 700, color: C.muted, mb: 0.25 }}>
                Hình thức thanh toán
              </Typography>
              <RadioGroup
                row
                value={paymentMethod}
                onChange={(e) => setPaymentMethod(e.target.value)}
                sx={{ gap: 1 }}
              >
                <FormControlLabel
                  value="ONLINE"
                  control={<Radio size="small" />}
                  label={<Typography sx={{ fontSize: 12.5, fontWeight: 600 }}>Chuyển khoản PayOS</Typography>}
                  sx={{ mr: 1 }}
                />
                <FormControlLabel
                  value="COD"
                  control={<Radio size="small" />}
                  label={<Typography sx={{ fontSize: 12.5, fontWeight: 600 }}>Thu hộ (COD)</Typography>}
                  sx={{ mr: 0 }}
                />
              </RadioGroup>
            </Box>
            {errorMsg && (
              <Alert severity="warning" onClose={() => setErrorMsg('')} sx={{ mb: 1.5, fontSize: 11.5, py: 0.5, borderRadius: '8px' }}>
                {errorMsg}
              </Alert>
            )}
            <Button
              fullWidth
              variant="contained"
              disabled={creatingOrder || !selectedPsid}
              onClick={handleCreateOrderAndSendPayOS}
              startIcon={
                creatingOrder ? (
                  <CircularProgress size={16} sx={{ color: '#0F172A' }} />
                ) : paymentMethod === 'ONLINE' ? (
                  <QrcodeOutlined />
                ) : (
                  <CheckCircleOutlined />
                )
              }
              sx={{
                bgcolor: '#8EECF5',
                color: '#0F172A',
                py: 1.2,
                borderRadius: '12px',
                fontWeight: 700,
                fontSize: 14,
                textTransform: 'none',
                boxShadow: 'none',
                '&:hover': { bgcolor: '#76E5EF', boxShadow: 'none' },
                '&.Mui-disabled': { bgcolor: '#E5E7EB', color: '#9CA3AF' }
              }}
            >
              {creatingOrder
                ? paymentMethod === 'ONLINE'
                  ? 'Đang tạo đơn & PayOS...'
                  : 'Đang tạo đơn COD...'
                : paymentMethod === 'ONLINE'
                  ? 'Chốt đơn & Gửi Link PayOS'
                  : 'Chốt đơn COD & Nhắn khách'}
            </Button>
          </Box>
        </Card>
      </Box>

      {/* ==================== MODAL XEM MÃ QR VIETQR PAYOS ==================== */}
      <Dialog
        open={qrModal.open}
        onClose={() => setQrModal((prev) => ({ ...prev, open: false }))}
        maxWidth="xs"
        fullWidth
        PaperProps={{
          sx: { borderRadius: '16px', overflow: 'hidden' }
        }}
      >
        <DialogTitle
          sx={{ p: 2, bgcolor: '#087F8C', color: '#fff', display: 'flex', alignItems: 'center', justifyContent: 'space-between' }}
        >
          <Stack direction="row" spacing={1} sx={{ alignItems: 'center' }}>
            <QrcodeOutlined style={{ fontSize: 20 }} />
            <Typography sx={{ fontWeight: 700, fontSize: 15, color: '#fff' }}>Mã VietQR Thanh Toán Đơn Hàng</Typography>
          </Stack>
          <IconButton size="small" onClick={() => setQrModal((prev) => ({ ...prev, open: false }))} sx={{ color: '#fff' }}>
            <CloseOutlined />
          </IconButton>
        </DialogTitle>

        <DialogContent sx={{ p: 2.5, textAlign: 'center' }}>
          <Box sx={{ mb: 1 }}>
            <Chip label={`Đơn hàng ${qrModal.orderNumber}`} color="success" size="small" sx={{ fontWeight: 700, fontSize: 12.5, mb: 1 }} />
            <Typography sx={{ fontSize: 20, fontWeight: 900, color: '#087F8C' }}>{money(qrModal.totalAmount)}</Typography>
          </Box>

          {/* Ảnh QR VietQR */}
          <Box
            sx={{
              p: 1.5,
              bgcolor: '#fff',
              border: '2px solid #E5EBF2',
              borderRadius: '12px',
              display: 'inline-block',
              boxShadow: '0 4px 12px rgba(0,0,0,0.06)',
              my: 1
            }}
          >
            {qrModal.qrImageUrl ? (
              <Box
                component="img"
                src={qrModal.qrImageUrl}
                alt="VietQR PayOS"
                sx={{ width: 220, height: 220, objectFit: 'contain', display: 'block', mx: 'auto' }}
              />
            ) : (
              <Box sx={{ width: 220, height: 220, display: 'flex', alignItems: 'center', justifyContent: 'center' }}>
                <CircularProgress size={30} />
              </Box>
            )}
          </Box>

          <Alert severity={qrModal.paid ? 'success' : 'info'} icon={qrModal.paid ? <CheckCircleOutlined /> : undefined} sx={{ mt: 1.5, textAlign: 'left', fontSize: 12.5 }}>
            {qrModal.paid
              ? 'Khách đã thanh toán thành công! Đơn hàng đã được cập nhật Đã thanh toán và tính vào doanh thu Dashboard.'
              : 'Ảnh mã QR này đã được gửi trực tiếp vào Messenger cho khách. Hệ thống đang tự động kiểm tra thanh toán PayOS...'}
          </Alert>
          {qrModal.checkNotice && !qrModal.paid && (
            <Alert severity="warning" sx={{ mt: 1, textAlign: 'left', fontSize: 11.5 }}>
              {qrModal.checkNotice}
            </Alert>
          )}

          {/* Thông tin chuyển khoản */}
          {qrModal.accountNumber && (
            <Box sx={{ mt: 2, p: 1.5, bgcolor: '#F8FAFC', borderRadius: '10px', border: `1px solid ${C.border}`, textAlign: 'left' }}>
              <Typography sx={{ fontSize: 12, color: C.muted, fontWeight: 600 }}>TÀI KHOẢN THỤ HƯỞNG</Typography>
              <Typography sx={{ fontSize: 12.5, fontWeight: 700, color: C.text, mt: 0.25 }}>
                {qrModal.bankName} - {qrModal.accountName}
              </Typography>
              <Stack direction="row" sx={{ alignItems: 'center', justifyContent: 'space-between', mt: 0.5 }}>
                <Typography sx={{ fontSize: 13, fontWeight: 700, color: '#087F8C', letterSpacing: 0.5 }}>
                  STK: {qrModal.accountNumber}
                </Typography>
                <Button
                  size="small"
                  startIcon={<CopyOutlined />}
                  onClick={() => {
                    navigator.clipboard.writeText(qrModal.accountNumber);
                    setQrModal((prev) => ({ ...prev, copied: true }));
                    setTimeout(() => setQrModal((prev) => ({ ...prev, copied: false })), 2000);
                  }}
                  sx={{ fontSize: 12, textTransform: 'none', py: 0.2, px: 1 }}
                >
                  {qrModal.copied ? 'Đã chép!' : 'Sao chép STK'}
                </Button>
              </Stack>
            </Box>
          )}
        </DialogContent>

        <DialogActions sx={{ p: 2, pt: 0, justifyContent: 'space-between', flexWrap: 'wrap', gap: 1 }}>
          <Stack direction="row" spacing={1}>
            {qrModal.payUrl && (
              <Button
                variant="outlined"
                size="small"
                startIcon={<LinkOutlined />}
                onClick={() => window.open(qrModal.payUrl, '_blank')}
                sx={{ textTransform: 'none', borderRadius: '8px', fontSize: 12.5 }}
              >
                Mở link thanh toán
              </Button>
            )}
            {qrModal.orderId && !qrModal.paid && (
              <Button
                variant="outlined"
                size="small"
                disabled={qrModal.checking}
                startIcon={qrModal.checking ? <CircularProgress size={13} /> : <ReloadOutlined />}
                onClick={handleManualPayCheck}
                sx={{ textTransform: 'none', borderRadius: '8px', fontSize: 12.5 }}
              >
                {qrModal.checking ? 'Đang kiểm tra...' : 'Kiểm tra thanh toán'}
              </Button>
            )}
          </Stack>
          <Button
            variant="contained"
            size="small"
            onClick={() => setQrModal((prev) => ({ ...prev, open: false }))}
            sx={{
              bgcolor: '#087F8C',
              color: '#fff',
              textTransform: 'none',
              borderRadius: '8px',
              fontWeight: 700,
              fontSize: 12.5,
              '&:hover': { bgcolor: '#066670' }
            }}
          >
            Đóng
          </Button>
        </DialogActions>
      </Dialog>

      {/* Quét mã bằng camera (không có máy quét): mỗi mã quét được thêm vào giỏ, camera vẫn bật cho món tiếp theo */}
      {cameraOpen && <CameraScanDialog title="Quét mã thêm vào giỏ" onDetected={addScannedCode} onClose={() => setCameraOpen(false)} />}
    </Box>
  );
}
