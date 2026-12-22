import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { Link as RouterLink, useLocation } from 'react-router-dom';
import { useSWRConfig } from 'swr';
import { Box, Card, Chip, Stack, Typography } from '@mui/material';
import { CheckCircleOutlined } from '@ant-design/icons';
import { getProducts, getProductById } from '../../services/productService';
// Mã vạch biến thể (TH…) dùng chung với Bán hàng tại quầy: gõ / quét đúng mã là thêm thẳng vào giỏ
import { useSaleCodes } from '../sales/hooks';
import { discountAmount, discountError, normalizeCode } from '../sales/utils';
import { FAMILY_DISCOUNT_PERCENT } from '../sales/constants';
import CameraScanDialog from 'features/warehouse/CameraScanDialog';
import { useToast } from 'features/account/components/Toast';
import useBarcodeScanner from 'features/warehouse/useBarcodeScanner';
import { getVouchers } from '../../services/promotionService';
import { api } from '../../services/http';
import { useAuth } from '../auth/AuthProvider';
import { useCrumbs } from '../../layouts/crumbs';
import { refreshAllOrders } from '../order/api';
import { colorImageOf } from './colorImage';
// Hộp hỏi gia hạn giữ hàng dùng chung với Bán hàng tại quầy
import HoldExpiryDialog from '../sales/components/HoldExpiryDialog';
import { pageTitleSx } from 'themes/pageType';
import { composeAddress, findPhoneInText, isValidReceiverName, isValidStreet, normalizePhone, parseAddressText, stripPhones } from './addressParser';

// Hằng số / style dùng chung và các phần giao diện đã tách ra (constants.js, components/)
import { C, EMPTY_ADDRESS, getId, getPrice, getStock, money } from './constants';
import ConversationList from './components/ConversationList';
import ChatPanel from './components/ChatPanel';
import ReceiverSection from './components/ReceiverSection';
import ProductPicker from './components/ProductPicker';
import CartSection from './components/CartSection';
import CheckoutOptions from './components/CheckoutOptions';
import CheckoutFooter, { CartBar } from './components/CheckoutFooter';
import OrderSteps from './components/OrderSteps';
import VariantSheet from './components/VariantSheet';
import PayosQrDialog from './components/PayosQrDialog';
import usePayosQrModal from './hooks/usePayosQrModal';
import useFitHeight from './hooks/useFitHeight';
import useChatAutoScroll from './hooks/useChatAutoScroll';
import { parseMsgTime, renderMessageText } from './messageUtils';
// Mốc đã xem của từng hội thoại Messenger: dùng chung với nút Facebook trên thanh đầu trang
import { readSeenMap, unreadPsidSet, writeSeenMap } from './unread';

// Thông tin người nhận nhân viên bấm "Lưu" cho từng khách (psid -> { customerName, customerPhone, customerAddress, savedAt }).
// Lưu trên trình duyệt (không thêm gì vào DB): đổi khách / tải lại trang vẫn giữ, kể cả khi hóa đơn chưa có món
// (hóa đơn có món thì thông tin còn được lưu kèm nháp trên server). Chốt đơn xong thì xóa; quá 30 ngày tự bỏ.
const FB_RECEIVER_KEY = 'thors.fb.receiver';

// Độ rộng cột hội thoại (trái) và cột tạo đơn (phải) do nhân viên kéo chỉnh: chỉ nhớ trong tab đang mở (sessionStorage),
// F5 vẫn giữ; đóng tab / mở tab mới thì về mặc định (máy dùng chung, mỗi người một kiểu)
const FB_COLS_KEY = 'thors.fb.cols';
const COL_LIMITS = { left: [180, 480], right: [300, 640], middleMin: 320 };
const defaultCols = () => (window.innerWidth >= 1536 ? { left: 250, right: 400 } : { left: 220, right: 360 });
function readSavedCols() {
  try {
    const saved = JSON.parse(sessionStorage.getItem(FB_COLS_KEY));
    if (Number(saved?.left) > 0 && Number(saved?.right) > 0) return { left: Number(saved.left), right: Number(saved.right) };
  } catch {
    // localStorage hỏng / bị chặn: dùng mặc định
  }
  return defaultCols();
}

// Câu nhắn nhanh mặc định (giống server) để hiện ngay khi trang vừa mở, trước khi tải xong câu chủ shop đã sửa
const DEFAULT_QUICK_REPLIES = [
  'Dạ chào bạn! THORS có thể hỗ trợ gì cho bạn ạ?',
  'Mẫu này bên shop đang có sẵn đủ Size và Màu nha bạn!',
  'Dạ bạn cho shop xin Số điện thoại và Địa chỉ nhận hàng nhé!'
];
const RECEIVER_KEEP_MS = 30 * 24 * 60 * 60 * 1000;

function readSavedReceivers() {
  try {
    const all = JSON.parse(localStorage.getItem(FB_RECEIVER_KEY)) || {};
    const now = Date.now();
    return Object.fromEntries(Object.entries(all).filter(([, v]) => v && now - Number(v.savedAt || 0) < RECEIVER_KEEP_MS));
  } catch {
    return {};
  }
}

function readSavedReceiver(psid) {
  return (psid && readSavedReceivers()[psid]) || null;
}

/** value = null: xóa thông tin đã lưu của khách đó */
function writeSavedReceiver(psid, value) {
  if (!psid) return;
  try {
    const all = readSavedReceivers();
    if (value) all[psid] = value;
    else delete all[psid];
    localStorage.setItem(FB_RECEIVER_KEY, JSON.stringify(all));
  } catch {
    // Trình duyệt chặn / hết dung lượng localStorage: bỏ qua, chỉ không nhớ được sau khi tải lại trang
  }
}

export default function FacebookPOSPage() {
  useCrumbs(['Bán hàng Facebook']);
  const { account } = useAuth();
  const { mutate: globalMutate } = useSWRConfig();

  // Danh sách hội thoại và tin nhắn
  const [conversations, setConversations] = useState([]);
  // Lỗi tải danh sách hội thoại (vd. phiên đăng nhập hết hạn) -> báo ở cột hội thoại thay vì hiện danh sách rỗng
  const [convLoadError, setConvLoadError] = useState('');
  const [messages, setMessages] = useState([]);
  // Mở từ thông báo tin mới trên thanh đầu trang (FacebookHeaderButton): chọn sẵn đúng khách đó
  const location = useLocation();
  const [selectedPsid, setSelectedPsid] = useState(() => location.state?.psid ?? null);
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
  // Cột Tạo đơn chia 2 bước: 1 = Chọn hàng, 2 = Chốt đơn (người nhận, ship, thanh toán)
  const [orderStep, setOrderStep] = useState(1);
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
  const [loadingVariants, setLoadingVariants] = useState(false);
  // Gửi ngay hóa đơn nháp đang chờ (thêm / bớt / xóa món chỉ gửi sau 0,4 giây) rồi mới hỏi server số "có thể bán":
  // không thì vừa xóa món đã mở lại sản phẩm, server vẫn đang giữ số cũ nên báo nhầm "Hết hàng". Gán ở dưới flushDraft.
  const syncDraftRef = useRef(() => Promise.resolve());
  const [selectedVariant, setSelectedVariant] = useState(null);
  const [cart, setCart] = useState([]);
  // Khách đang sở hữu `cart` ở lần render này (đổi khách thì cart cập nhật trễ 1 nhịp so với selectedPsid)
  const [cartPsid, setCartPsid] = useState(null);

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
  // Giảm giá người bán tự nhập (như bán tại quầy): type = amount (VNĐ) | percent
  const [discount, setDiscount] = useState({ type: 'amount', value: '' });
  // Phí ship khách trả, backend tính theo địa chỉ như đơn web. status: loading | ready | error
  const [shipQuote, setShipQuote] = useState(null);
  const [paymentMethod, setPaymentMethod] = useState('ONLINE');
  // Ai chịu phí ship (thỏa thuận qua tin nhắn): khách trả thì phí ship tính theo địa chỉ và cộng vào tổng đơn,
  // shop chịu thì đơn để 0 ₫. Lưu vào shipment.fee_payer để xem lại khi cần.
  const [shippingPayer, setShippingPayer] = useState('CUSTOMER');
  const [submitAttempted, setSubmitAttempted] = useState(false);
  const [creatingOrder, setCreatingOrder] = useState(false);
  // Thông báo dùng chung toast của hệ thống (useToast) – nổi giữa đáy, tự ẩn.
  // Chỉ báo lỗi bằng toast đỏ này (đã bỏ dòng cảnh báo vàng cạnh nút chốt đơn để khỏi báo trùng 2 kiểu).
  const [toast, showToast] = useToast();
  const setErrorMsg = useCallback(
    (msg) => {
      if (msg) showToast(msg, 'error');
    },
    [showToast]
  );

  // Dialog hiển thị Mã QR VietQR PayOS, tự kiểm tra thanh toán mỗi 4 giây (hooks/usePayosQrModal)
  const { qrModal, setQrModal, handleConfirmPaid, askCancel, abortCancel, handleCancelOrder } = usePayosQrModal(globalMutate);

  // Đơn MỚI NHẤT của khách đang xem nếu còn chờ chuyển khoản (server trả): { psid, orderId, orderNumber, totalAmount } / null.
  // Hỏi lại mỗi 10 giây để nút "Mở mã QR" tự ẩn khi khách đã trả / đơn bị hủy / hết hạn (kể cả xử lý ở nơi khác).
  const [pendingTransfer, setPendingTransfer] = useState(null);
  // Tăng lên để hỏi lại server ngay (vd. bấm mở QR mà server báo đơn đã đóng)
  const [pendingTick, setPendingTick] = useState(0);
  useEffect(() => {
    if (!selectedPsid) {
      setPendingTransfer(null);
      return undefined;
    }
    let alive = true;
    const load = () =>
      api(`/payment/payos/pending-transfer?psid=${encodeURIComponent(selectedPsid)}`)
        .then((res) => {
          if (alive) setPendingTransfer(res?.orderId ? { ...res, psid: selectedPsid } : null);
        })
        .catch(() => {
          if (alive) setPendingTransfer(null);
        });
    load();
    const timer = setInterval(load, 10000);
    return () => {
      alive = false;
      clearInterval(timer);
    };
  }, [selectedPsid, qrModal.orderId, qrModal.paid, qrModal.cancelState, creatingOrder, pendingTick]);

  const chatBoxRef = useRef(null);

  // Vừa khít màn hình (desktop): trang không cuộn, từng cột tự cuộn bên trong (hooks/useFitHeight)
  const { rootRef, fitHeight } = useFitHeight();

  // Kéo vạch ngăn giữa các cột để đổi độ rộng (màn hình rộng). Bấm đúp vạch ngăn = trả về mặc định.
  const [cols, setCols] = useState(readSavedCols);
  const colsRef = useRef(cols);
  colsRef.current = cols;
  const gridRef = useRef(null);
  const startResize = (side) => (e) => {
    e.preventDefault();
    const startX = e.clientX;
    const start = colsRef.current;
    const total = gridRef.current?.getBoundingClientRect().width || 0;
    const clamp = (v, [min, max], room) => Math.max(min, Math.min(max, room, v));
    const move = (ev) => {
      const dx = ev.clientX - startX;
      setCols(
        side === 'left'
          ? { ...start, left: clamp(start.left + dx, COL_LIMITS.left, total - start.right - COL_LIMITS.middleMin) }
          : { ...start, right: clamp(start.right - dx, COL_LIMITS.right, total - start.left - COL_LIMITS.middleMin) }
      );
    };
    const up = () => {
      window.removeEventListener('pointermove', move);
      window.removeEventListener('pointerup', up);
      document.body.style.cursor = '';
      document.body.style.userSelect = '';
      try {
        sessionStorage.setItem(FB_COLS_KEY, JSON.stringify(colsRef.current));
      } catch {
        // không lưu được thì thôi, lần sau dùng mặc định
      }
    };
    document.body.style.cursor = 'col-resize';
    document.body.style.userSelect = 'none';
    window.addEventListener('pointermove', move);
    window.addEventListener('pointerup', up);
  };
  const resetCols = () => {
    setCols(defaultCols());
    try {
      sessionStorage.removeItem(FB_COLS_KEY);
    } catch {
      // bỏ qua
    }
  };

  // 1. Tải danh sách hội thoại & tin nhắn từ Backend Webhook
  const fetchConversationsAndMessages = async () => {
    try {
      const [resMsgs, resConvs] = await Promise.all([api('/facebook/webhook/messages'), api('/facebook/webhook/conversations')]);

      const msgList = Array.isArray(resMsgs) ? resMsgs : [];
      const convList = Array.isArray(resConvs) ? resConvs : [];

      setMessages(msgList);
      // Backend trả hội thoại theo thứ tự bảng băm (không theo thời gian) -> sắp tin nhắn mới nhất lên đầu như Messenger.
      // Cùng giờ thì xếp theo psid để danh sách không nhảy qua lại mỗi lần thăm dò 2 giây.
      // Facebook ghi tin cuối là ảnh / tệp (vd. ảnh mã QR shop vừa gửi) thành "Tin nhắn không hiển thị": thay bằng câu dễ
      // hiểu theo tin cuối thật của hội thoại. Tin của shop ghi "Bạn ..." để không bị tính là khách đang chờ trả lời.
      const describeLast = (conv) => {
        if (!/không hiển thị|not displayed|unavailable/i.test(conv.lastMessage || '')) return conv;
        let last = null;
        for (const m of msgList) {
          if (m.senderPsid === conv.psid && (!last || parseMsgTime(m) >= parseMsgTime(last))) last = m;
        }
        const shop = last?.from === 'SHOP';
        let text = 'Đã gửi một tệp đính kèm';
        if (last?.imageUrl) text = shop ? 'Bạn đã gửi 1 hình ảnh' : 'Đã gửi 1 hình ảnh';
        else if (last?.text?.trim()) text = shop ? `Bạn: ${last.text.trim()}` : last.text.trim();
        else if (shop) text = 'Bạn đã gửi một tệp đính kèm';
        return { ...conv, lastMessage: text };
      };
      const sortedConvs = [...convList].map(describeLast).sort(
        (a, b) => parseMsgTime({ timestamp: b.lastTimestamp }) - parseMsgTime({ timestamp: a.lastTimestamp }) || String(a.psid).localeCompare(String(b.psid))
      );
      setConversations(sortedConvs);
      setConvLoadError('');

      // Nếu chưa chọn khách hàng nào và có khách gửi tin nhắn, tự động chọn khách đầu tiên (dùng functional update để không ghi đè khi đang chọn khách khác)
      setSelectedPsid((current) => {
        if (!current && sortedConvs.length > 0) {
          return sortedConvs[0].psid;
        }
        return current;
      });
    } catch (e) {
      // Lỗi polling nền: giữ danh sách đang có, chỉ hiện dòng báo lỗi (lần tải sau thành công thì tự ẩn)
      const st = e?.status ?? e?.response?.status;
      setConvLoadError(
        st === 401 || st === 403
          ? 'Phiên đăng nhập đã hết hạn hoặc không đủ quyền. Hãy tải lại trang / đăng nhập lại.'
          : 'Không tải được hội thoại từ máy chủ. Hệ thống đang thử lại...'
      );
    }
  };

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

    // Thăm dò tin nhắn mới mỗi 2 giây (Real-time polling; backend chỉ đọc bộ nhớ nên rất nhẹ)
    const interval = setInterval(fetchConversationsAndMessages, 2000);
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

    // Đã đóng khung chọn size hoặc mở sản phẩm khác trước khi tải xong: không hiện màu/size của sản phẩm cũ
    let alive = true;
    setVariants([]);
    setSelectedVariant(null);
    setLoadingVariants(true);
    syncDraftRef
      .current()
      .then(() => Promise.all([getProductById(pid), api(`/sales/in-store/prices/${pid}`).catch(() => ({}))]))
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
        if (alive) setVariants(vList);
        if (vList.length > 0) {
          // Đang tìm bằng đúng mã TH của một màu/size -> chọn sẵn biến thể đó; không thì ưu tiên biến thể còn hàng
          const typedCode = searchProd.trim().toUpperCase();
          const byCode = typedCode ? vList.find((v) => String(v.code || '').toUpperCase() === typedCode) : null;
          const inStock = vList.find((v) => getStock(v) > 0) || vList[0];
          if (alive) setSelectedVariant(byCode || inStock);
          if (pendingAddCode && byCode && String(byCode.code || '').toUpperCase() === pendingAddCode) {
            addToCart(selectedProduct, byCode);
            if (alive) {
              setSearchProd('');
              setSelectedProduct(null);
            }
          }
        }
      })
      .catch(() => {})
      .finally(() => {
        if (!alive) return;
        setLoadingVariants(false);
        // Mã quét không khớp màu/size nào: bỏ chờ để khung chọn màu/size hiện ra
        setPendingAddCode(null);
      });
    return () => {
      alive = false;
    };
  }, [selectedProduct]);

  // Tin nhắn lọc theo khách hàng đang chọn (sắp xếp tăng dần theo thời gian & khử trùng lặp)
  const currentChatMessages = useMemo(() => {
    if (!selectedPsid) return [];
    const list = messages.filter((m) => m.senderPsid === selectedPsid).sort((a, b) => parseMsgTime(a) - parseMsgTime(b));

    const unique = [];
    const seenKeys = new Set();
    for (const msg of list) {
      const key = msg.mid || `${msg.from}_${msg.text?.trim()}_${msg.imageUrl || ''}`;
      if (seenKeys.has(key)) continue;
      seenKeys.add(key);

      // Nếu là tin nhắn từ Shop, kiểm tra xem tin ngay trước đó có cùng nội dung không (tránh duplicate bubble)
      // Chỉ so tin có chữ, không kèm ảnh: tin ảnh có text rỗng, so chữ thì 2 ảnh gửi liền nhau bị coi là trùng
      const prev = unique[unique.length - 1];
      const text = msg.text?.trim();
      if (prev && text && !msg.imageUrl && !prev.imageUrl && prev.from === msg.from && prev.text?.trim() === text) {
        const timeDiff = Math.abs(parseMsgTime(msg) - parseMsgTime(prev));
        if (timeDiff < 10000) continue; // trùng lặp nội dung trong vòng 10 giây
      }

      unique.push(msg);
    }
    return unique;
  }, [messages, selectedPsid]);

  // Tự cuộn khung chat (hooks/useChatAutoScroll): chỉ kéo xuống đáy khi đổi khách, shop vừa gửi, hoặc đang ở đáy
  const { atBottom, unseenCount, scrollChatToBottom, handleChatScroll, handleChatImageLoad } = useChatAutoScroll(
    chatBoxRef,
    currentChatMessages,
    selectedPsid
  );

  // Đã đọc / chưa đọc: lưu mốc thời gian tin cuối đã xem của từng hội thoại trên trình duyệt (localStorage, không thêm gì vào DB).
  // Chưa đọc = tin cuối do KHÁCH gửi và mới hơn mốc đã xem. Mở hội thoại (khi tab đang hiển thị) là tính đã đọc.
  const [seenMap, setSeenMap] = useState(readSeenMap);
  // Tin cuối là của khách và mới hơn lần xem gần nhất (quy tắc trong unread.js)
  const unreadPsids = useMemo(() => unreadPsidSet(conversations, seenMap), [conversations, seenMap]);
  useEffect(() => {
    if (!selectedPsid || !unreadPsids.has(selectedPsid)) return undefined;
    const markSeen = () => {
      if (document.visibilityState !== 'visible') return;
      const c = conversations.find((x) => x.psid === selectedPsid);
      const t = c ? parseMsgTime({ timestamp: c.lastTimestamp || '' }) : 0;
      if (!t) return;
      setSeenMap((prev) => {
        const next = { ...prev, [selectedPsid]: t };
        // Ghi localStorage + báo nút Facebook trên thanh đầu trang giảm số ngay
        writeSeenMap(next);
        return next;
      });
    };
    markSeen();
    // Tab đang ẩn lúc tin tới: quay lại tab mới tính là đã đọc
    document.addEventListener('visibilitychange', markSeen);
    return () => document.removeEventListener('visibilitychange', markSeen);
  }, [selectedPsid, unreadPsids, conversations]);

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

  // Quét sản phẩm KHÁCH nhắc đến trong chat (10 tin gần nhất của khách, chỉ trong 24 giờ qua để không gợi ý
  // lại món khách hỏi từ mấy hôm trước), trả về NHIỀU sản phẩm:
  //  - bỏ dấu / hoa thường, chỉ khớp NGUYÊN TỪ ("ab" không khớp "abc");
  //  - tên nhiều từ: khớp đủ cụm tên, hoặc khớp phần lớn các từ (>= 2 từ và >= 2/3 số từ) để chịu gõ sai nhẹ
  //    ("áo baby boll" vẫn gợi ý "Áo baby doll"); tên 1 từ: phải khớp nguyên từ.
  // Chỉ là gợi ý: nhân viên vẫn bấm "Chọn" mới thêm. Tin cũ hơn / khớp kém hơn xếp sau, tối đa 20 gợi ý
  // (khung gợi ý chia trang 3 món / trang, có nút ‹ › khi khách hỏi nhiều món một lúc).
  const detectedProductSuggestions = useMemo(() => {
    if (!products.length || !currentChatMessages.length) return [];
    const norm = (v) =>
      String(v ?? '')
        .normalize('NFD')
        .replace(/[\u0300-\u036f]/g, '')
        .replace(/đ/gi, 'd')
        .toLowerCase();
    const words = (v) => norm(v).split(/[^a-z0-9]+/).filter(Boolean);
    const since = Date.now() - 24 * 60 * 60 * 1000;
    const customerMsgs = currentChatMessages.filter((m) => m.from === 'CUSTOMER' && m.text && parseMsgTime(m) >= since).slice(-10);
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
    return [...found.values()].sort((a, b) => b.score - a.score).slice(0, 20);
  }, [products, currentChatMessages]);

  // Bộ lọc tìm kiếm nhanh sản phẩm
  const filteredProducts = useMemo(() => {
    if (!products || !products.length) return [];
    if (!searchProd.trim()) return products;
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
  const nameValid = isValidReceiverName(customerName);
  const phoneValid = normalizePhone(customerPhone) !== null;
  const addressValid = Boolean(addressParts.province && addressParts.ward && isValidStreet(addressParts.street));
  const provinceName = addressParts.province?.name;
  const wardName = addressParts.ward?.name;
  const street = addressParts.street.trim();
  const shipQuoteReady = shipQuote?.status === 'ready' && shipQuote.address === customerAddress;
  const shippingFee = shippingPayer === 'CUSTOMER' && shipQuoteReady ? shipQuote.fee : 0;
  // Chờ ngừng gõ 0,8 giây rồi mới tính. Chọn lại "Khách trả ship" là tính lại (khi lần trước lỗi)
  useEffect(() => {
    // Shop chịu ship vẫn tính: chỉ để người bán biết mình đang chịu bao nhiêu, không cộng vào tổng đơn
    if (!addressValid) {
      setShipQuote(null);
      return undefined;
    }
    let cancelled = false;
    const address = customerAddress;
    setShipQuote({ status: 'loading', address });
    const timer = setTimeout(() => {
      api(`/facebook/webhook/shipping-fee?${new URLSearchParams({ province: provinceName, ward: wardName, street })}`)
        .then((r) => {
          if (!cancelled) setShipQuote({ status: 'ready', address, fee: Number(r?.fee) || 0, distanceKm: r?.distanceKm ?? null });
        })
        .catch(() => {
          if (!cancelled) setShipQuote({ status: 'error', address });
        });
    }, 800);
    return () => {
      cancelled = true;
      clearTimeout(timer);
    };
  }, [shippingPayer, addressValid, customerAddress, provinceName, wardName, street]);

  // Miễn ship (phí 0 ₫, gần shop): tự chọn sẵn "Shop chịu ship". Mỗi địa chỉ chỉ tự chọn 1 lần, sau đó nhân viên đổi
  // tay thì giữ nguyên. Sang địa chỉ phải trả ship mà trước đó là do hệ thống tự chọn thì trả lại "Khách trả ship".
  const autoShipRef = useRef({ address: null, switched: false });
  useEffect(() => {
    if (!shipQuoteReady) return;
    const prev = autoShipRef.current;
    if (prev.address === shipQuote.address) return;
    autoShipRef.current = { address: shipQuote.address, switched: false };
    if (shipQuote.fee === 0) {
      if (shippingPayer === 'CUSTOMER') {
        autoShipRef.current.switched = true;
        setShippingPayer('SHOP');
      }
    } else if (prev.switched && shippingPayer === 'SHOP') {
      setShippingPayer('CUSTOMER');
    }
  }, [shipQuoteReady, shipQuote?.address, shipQuote?.fee, shippingPayer]);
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

  // Thông tin giao hàng của đơn Facebook gần nhất của khách (tên / SĐT / địa chỉ): chọn khách là tự điền phần
  // tin nhắn chưa có; tin nhắn có SĐT / địa chỉ mới thì ưu tiên tin nhắn (đã bỏ nút "Dùng thông tin đơn trước":
  // có Lưu / Hủy rồi, muốn đổi thì sửa tay).
  // psid -> đã điền lại thông tin đang soạn từ nháp trên server (khi đó không tự điền đè bằng đơn trước nữa)
  const draftInfoAppliedRef = useRef({});

  // Nút "Lưu" ở mục Thông tin người nhận: nhớ thông tin của khách này (đổi khách / tải lại trang vẫn giữ).
  // Coi như nhân viên đã chốt tay => khách nhắn SĐT / địa chỉ mới thì chỉ hiện nút gợi ý, không ghi đè.
  const saveReceiver = () => {
    if (!selectedPsid) return;
    writeSavedReceiver(selectedPsid, {
      customerName: customerName.trim(),
      customerPhone: normalizePhone(customerPhone) || customerPhone.trim(),
      customerAddress,
      savedAt: Date.now()
    });
    phoneManualRef.current = true;
    addressSourceRef.current = 'MANUAL';
    setAddressManual(true);
    setEditCustomer(false);
    showToast('Đã lưu thông tin người nhận của khách này.');
  };

  // Bấm "Sửa": chụp lại thông tin đang có; bấm "Hủy" thì trả về đúng như trước khi sửa rồi thu gọn
  // (không bắt buộc phải Lưu mới thoát được). Đã đổi sang khách khác thì chỉ thu gọn, không trả nhầm của khách cũ.
  const editSnapshotRef = useRef(null);
  const startEditCustomer = () => {
    editSnapshotRef.current = {
      psid: selectedPsid,
      customerName,
      customerPhone,
      addressParts,
      phoneManual: phoneManualRef.current,
      addressSource: addressSourceRef.current,
      addressManual
    };
    setEditCustomer(true);
  };
  const cancelEditCustomer = () => {
    const snap = editSnapshotRef.current;
    if (snap && snap.psid === selectedPsid) {
      setCustomerName(snap.customerName);
      setCustomerPhone(snap.customerPhone);
      setAddressParts(snap.addressParts);
      phoneManualRef.current = snap.phoneManual;
      addressSourceRef.current = snap.addressSource;
      setAddressManual(snap.addressManual);
    }
    editSnapshotRef.current = null;
    setEditCustomer(false);
  };

  // Giỏ đang soạn của từng khách (psid -> giỏ, mã giảm giá, phí ship...): đổi khách thì cất giỏ khách cũ,
  // lấy lại giỏ của khách mới, tránh chốt nhầm hàng của khách A cho khách B khi chat song song nhiều khách
  const cartDraftsRef = useRef({});
  const draftPsidRef = useRef(null);

  // Tự động điền thông tin khách hàng khi chọn hoặc chuyển đổi cuộc hội thoại
  useEffect(() => {
    // State ở lần render này vẫn là của khách vừa rời đi
    const prevPsid = draftPsidRef.current;
    if (prevPsid && prevPsid !== selectedPsid) {
      cartDraftsRef.current[prevPsid] = { cart, selectedPromotionId, discount, shippingPayer, paymentMethod };
    }
    draftPsidRef.current = selectedPsid;
    const draft = (selectedPsid && cartDraftsRef.current[selectedPsid]) || {};
    setCart(draft.cart ?? []);
    setCartPsid(selectedPsid);
    setSelectedPromotionId(draft.selectedPromotionId ?? '');
    setShippingPayer(draft.shippingPayer ?? 'CUSTOMER');
    setDiscount(draft.discount ?? { type: 'amount', value: '' });
    setPaymentMethod(draft.paymentMethod ?? 'ONLINE');
    setSubmitAttempted(false);
    setOrderStep(1);
    setSelectedProduct(null);
    // Mã quét đang chờ thêm của khách trước không còn ý nghĩa; tự chọn "Shop chịu ship" tính lại theo địa chỉ khách mới
    setPendingAddCode(null);
    setSearchProd('');
    autoShipRef.current = { address: null, switched: false };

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
    // Khách đã có thông tin bấm "Lưu" thì điền lại thông tin đó (ở effect đơn trước bên dưới), không lấy địa chỉ trong chat
    if (detectedAddress && !readSavedReceiver(selectedPsid)) applyAddressText(detectedAddress, selectedPsid);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [selectedPsid]);

  // Chọn khách: tải thông tin giao hàng đơn trước, điền vào những ô tin nhắn chưa điền được
  useEffect(() => {
    if (!selectedPsid) return undefined;
    const psid = selectedPsid;
    draftInfoAppliedRef.current[psid] = false;
    // Thông tin đã bấm "Lưu": ưu tiên hơn tin nhắn / đơn trước (đánh dấu đã điền => đơn trước không ghi đè tên).
    // Nháp trên server (hóa đơn có món) tải sau vẫn được điền đè vì đó là bản mới nhất.
    const savedReceiver = readSavedReceiver(psid);
    if (savedReceiver) restoreDraftInfo(savedReceiver, psid);
    let alive = true;
    api(`/facebook/webhook/last-delivery?psid=${encodeURIComponent(psid)}`)
      .then((last) => {
        if (!alive || selectedPsidRef.current !== psid || !last?.address) return;
        if (draftInfoAppliedRef.current[psid]) return;
        if (last.name) setCustomerName(last.name);
        if (!detectedPhone && !phoneManualRef.current && last.phone) setCustomerPhone(last.phone);
        if (!detectedAddress && addressSourceRef.current === null) applyAddressText(last.address, psid);
      })
      .catch(() => {});
    return () => {
      alive = false;
    };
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
  const addToCart = (selectedProduct, selectedVariant, quantity = 1) => {
    if (!selectedProduct || !selectedVariant) return;
    const vId = selectedVariant.detailId ?? selectedVariant.variantId ?? selectedVariant.id;
    const stock = getStock(selectedVariant);

    // Món đã có trong hóa đơn: hóa đơn đang giữ hàng nên "Còn bán" ở danh sách đã trừ phần của chính mình,
    // giới hạn đúng là item.stock (server trả: tồn − hàng giữ cho đơn khác)
    const inCart = cart.find((item) => item.variantId === vId);
    if (!inCart && stock <= 0) {
      setErrorMsg('Biến thể này hiện đã hết hàng trong kho!');
      return false;
    }

    // Báo lỗi NGOÀI hàm cập nhật của setCart: hàm đó chạy lúc React render (có khi chạy 2 lần / bị bỏ qua khi kết quả không đổi)
    // nên gọi setErrorMsg bên trong làm thông báo chớp rồi mất, bấm tiếp không báo nữa
    if (inCart && inCart.quantity + quantity > (inCart.stock ?? stock)) {
      setErrorMsg('Số lượng vượt quá tồn kho thực tế!');
      return false;
    }

    setCart((prev) => {
      const idx = prev.findIndex((item) => item.variantId === vId);
      if (idx >= 0) {
        // Bấm dồn nhiều lần trước khi vẽ lại: giữ nguyên số lượng (không vượt tồn), lần bấm sau đã có thông báo ở trên
        if (prev[idx].quantity + quantity > (prev[idx].stock ?? stock)) return prev;
        const updated = [...prev];
        updated[idx] = { ...updated[idx], quantity: updated[idx].quantity + quantity };
        return updated;
      }
      return [
        ...prev,
        {
          productId: getId(selectedProduct),
          productName: selectedProduct.productName,
          // Ảnh đúng màu đã chọn (không có ảnh riêng cho màu thì ảnh chính)
          image: colorImageOf(selectedProduct, selectedVariant.color),
          variantId: vId,
          size: selectedVariant.size,
          color: selectedVariant.color,
          originalPrice: Number(selectedVariant.originalPrice ?? getPrice(selectedVariant)),
          price: getPrice(selectedVariant),
          stock,
          quantity
        }
      ];
    });
    setErrorMsg('');
    return true;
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
    // Cùng sản phẩm đang mở (biến thể chưa tải xong): đưa đối tượng mới để bước tải biến thể chạy lại với mã đang chờ
    setSelectedProduct(selectedProduct && Number(getId(selectedProduct)) === Number(entry.productId) ? { ...product } : product);
    return { ok: true, message: `Đã thêm ${entry.productName} (${[entry.color, entry.size].filter(Boolean).join(' / ')})` };
  };

  // Bấm vào một món ở lưới / gợi ý: mở khung chọn màu, size
  const openProduct = (product) => {
    setPendingAddCode(null);
    setSelectedProduct(product);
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
    // Báo lỗi ngoài hàm cập nhật của setCart (xem ghi chú ở addToCart)
    const current = cart.find((item) => item.variantId === variantId);
    if (current && delta > 0 && current.quantity + delta > current.stock) {
      setErrorMsg('Không thể tăng thêm do vượt quá tồn kho!');
      return;
    }
    setCart((prev) =>
      prev
        .map((item) => {
          if (item.variantId === variantId) {
            const nextQty = item.quantity + delta;
            if (nextQty <= 0) return null;
            if (nextQty > item.stock) return item;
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

  // Cập nhật "số tối đa hóa đơn được có" (item.stock) của các món theo bảng detailId -> số do server trả
  const applyAvailable = useCallback((available) => {
    if (!available) return;
    setCart((prev) =>
      prev.map((item) => {
        const a = available[item.variantId];
        return a != null && Number(a) !== item.stock ? { ...item, stock: Number(a) } : item;
      })
    );
  }, []);

  // Hóa đơn đang soạn GIỮ HÀNG ở server (đơn nháp theo từng khách, như hóa đơn chờ ở bán tại quầy; không sửa gì
  // quá 30 phút thì server tự nhả). Mỗi lần thêm / bớt món: chờ 0,4 giây rồi gửi lại cả hóa đơn của khách đó.
  // Các lần gửi xếp hàng nối tiếp nhau để lần gửi sau luôn tới server sau (không bị bản cũ ghi đè).
  const cartHoldKey = useMemo(
    () =>
      cart
        .map((c) => `${c.variantId}:${c.quantity}`)
        .sort()
        .join(','),
    [cart]
  );
  const [draftReady, setDraftReady] = useState(null); // khách đã kiểm tra nháp trên server
  const draftChainRef = useRef(Promise.resolve());
  const draftPendingRef = useRef(null);
  const draftTimerRef = useRef(null);
  const draftSentRef = useRef({}); // psid -> cartHoldKey đã gửi gần nhất
  // psid -> lúc lưu nháp (có món) thành công gần nhất: server tính 30 phút giữ hàng từ mốc này
  const draftSavedAtRef = useRef({});

  const flushDraft = useCallback(() => {
    clearTimeout(draftTimerRef.current);
    const p = draftPendingRef.current;
    draftPendingRef.current = null;
    if (!p) return;
    draftSentRef.current[p.psid] = p.key;
    draftChainRef.current = draftChainRef.current
      .then(() => api('/facebook/webhook/draft', { method: 'PUT', body: { psid: p.psid, items: p.items, ...p.info } }))
      .then((res) => {
        if (p.items.length > 0) draftSavedAtRef.current[p.psid] = Date.now();
        else delete draftSavedAtRef.current[p.psid];
        if (p.psid === draftPsidRef.current) applyAvailable(res?.available);
      })
      .catch((e) => {
        delete draftSentRef.current[p.psid];
        if (p.psid === draftPsidRef.current) setErrorMsg(e?.message || 'Không giữ được hàng cho hóa đơn, vui lòng thử lại.');
      });
  }, [applyAvailable, setErrorMsg]);
  syncDraftRef.current = () => {
    flushDraft();
    return draftChainRef.current;
  };

  // Thông tin đang gõ đã lưu trong nháp trên server: điền lại (ưu tiên hơn thông tin đơn trước / tin nhắn cũ).
  // SĐT / địa chỉ coi như nhân viên đã sửa tay => khách nhắn SĐT / địa chỉ mới thì chỉ hiện nút gợi ý, không ghi đè.
  const restoreDraftInfo = (info, psid) => {
    draftInfoAppliedRef.current[psid] = true;
    if (info.customerName) setCustomerName(info.customerName);
    if (info.customerPhone) {
      setCustomerPhone(info.customerPhone);
      phoneManualRef.current = true;
    }
    if (info.customerAddress) {
      parseAddressText(info.customerAddress).then((parsed) => {
        if (selectedPsidRef.current !== psid) return;
        setAddressParts(parsed);
        addressSourceRef.current = 'MANUAL';
        setAddressManual(true);
      });
    }
    if (info.paymentMethod === 'COD' || info.paymentMethod === 'ONLINE') setPaymentMethod(info.paymentMethod);
    if (info.promotionId) setSelectedPromotionId(String(info.promotionId));
  };

  // Chọn khách: mở lại bản đang soạn của khách đó trên server (vd. vừa tải lại trang / đổi máy): các món (khi hóa đơn
  // trên trang đang trống) và thông tin đã gõ (người nhận, cách trả tiền, mã giảm giá, phí ship)
  useEffect(() => {
    if (!selectedPsid || cartPsid !== selectedPsid || draftReady === selectedPsid) return undefined;
    const psid = selectedPsid;
    let alive = true;
    api(`/facebook/webhook/draft?psid=${encodeURIComponent(psid)}`)
      .then((res) => {
        const items = res?.items || [];
        if (!alive || items.length === 0) return;
        restoreDraftInfo(res?.info || {}, psid);
        setCart((prev) =>
          prev.length > 0
            ? prev
            : items.map((it) => ({
                productId: it.product_id,
                productName: it.product_name,
                image: '',
                variantId: it.detail_id,
                size: it.size,
                color: it.color,
                originalPrice: Number(it.unit_price),
                price: Number(it.unit_price),
                stock: Number(res.available?.[it.detail_id] ?? it.quantity),
                quantity: Number(it.quantity)
              }))
        );
      })
      .catch(() => {})
      .finally(() => {
        if (alive) setDraftReady(psid);
      });
    return () => {
      alive = false;
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [selectedPsid, cartPsid, draftReady]);

  // Hóa đơn / thông tin đang gõ đổi -> hẹn gửi lên server; đổi sang khách khác thì gửi ngay phần còn hẹn của khách cũ.
  // Chỉ lưu khi hóa đơn có món (không tạo nháp cho khách chỉ mới bấm xem); hóa đơn trống = bỏ nháp.
  const draftInfo = useMemo(
    () => ({
      customerName,
      customerPhone,
      customerAddress,
      paymentMethod,
      promotionId: selectedPromotionId ? Number(selectedPromotionId) : null,
      shippingFee
    }),
    [customerName, customerPhone, customerAddress, paymentMethod, selectedPromotionId, shippingFee]
  );
  const draftSyncKey = cart.length > 0 ? `${cartHoldKey}|${JSON.stringify(draftInfo)}` : '';
  useEffect(() => {
    if (!selectedPsid || cartPsid !== selectedPsid || draftReady !== selectedPsid) return;
    if (draftPendingRef.current && draftPendingRef.current.psid !== selectedPsid) flushDraft();
    const sent = draftSentRef.current[selectedPsid];
    // Đã gửi đúng bản này rồi, hoặc khách mới mở mà hóa đơn trống (không có gì để lưu / bỏ)
    if (sent === draftSyncKey || (sent === undefined && draftSyncKey === '')) return;
    draftPendingRef.current = {
      psid: selectedPsid,
      key: draftSyncKey,
      items: cart.map((c) => ({ detailId: c.variantId, quantity: c.quantity })),
      info: draftInfo
    };
    clearTimeout(draftTimerRef.current);
    draftTimerRef.current = setTimeout(flushDraft, 400);
  }, [selectedPsid, cartPsid, draftReady, cart, draftInfo, draftSyncKey, flushDraft]);

  // Rời trang: gửi nốt phần còn hẹn
  useEffect(() => flushDraft, [flushDraft]);

  // Sắp hết giữ hàng (giống Bán hàng tại quầy): hóa đơn đang mở không sửa gì gần 30 phút (còn 5 phút) thì hỏi
  // "Tiếp tục giữ" (lưu lại nháp = server tính lại 30 phút) hay "Hủy hóa đơn" (bỏ các món, trả hàng về kho)
  const HOLD_WARN_AFTER_MS = (30 - 5) * 60 * 1000;
  const [holdNow, setHoldNow] = useState(() => Date.now());
  useEffect(() => {
    const timer = setInterval(() => setHoldNow(Date.now()), 30 * 1000);
    return () => clearInterval(timer);
  }, []);
  const holdSavedAt = selectedPsid ? draftSavedAtRef.current[selectedPsid] : null;
  const holdWarning = Boolean(
    selectedPsid && cart.length > 0 && holdSavedAt && holdNow - holdSavedAt >= HOLD_WARN_AFTER_MS && !creatingOrder && !qrModal.open
  );
  const keepHold = async () => {
    draftPendingRef.current = {
      psid: selectedPsid,
      key: draftSyncKey,
      items: cart.map((c) => ({ detailId: c.variantId, quantity: c.quantity })),
      info: draftInfo
    };
    flushDraft();
    await draftChainRef.current;
    setHoldNow(Date.now());
  };
  const cancelHeldInvoice = async () => {
    // Hóa đơn trống -> lần lưu nháp kế tiếp xóa nháp trên server, hàng đang giữ trả về kho
    setCart([]);
    delete draftSavedAtRef.current[selectedPsid];
    setHoldNow(Date.now());
  };

  // Trong lúc soạn đơn, quầy / web / đơn khác vẫn có thể mua phần hàng chưa giữ được: cứ vài giây tải lại số tối đa
  // hóa đơn được có của các món (đã cộng phần chính hóa đơn này đang giữ) để báo đỏ ngay, kịp báo khách trước khi chốt.
  const cartProductKey = useMemo(() => [...new Set(cart.map((c) => c.productId))].sort().join(','), [cart]);
  const cartVariantKey = useMemo(() => [...new Set(cart.map((c) => c.variantId))].sort().join(','), [cart]);

  // Món mở lại từ bản nháp trên server (tải lại trang / đổi khách) không kèm ảnh -> lấy ảnh đúng màu của món đó
  // từ danh sách sản phẩm theo productId (màu chưa có ảnh riêng thì ảnh chính)
  const productById = useMemo(() => new Map(products.map((p) => [Number(getId(p)), p])), [products]);
  const cartWithImages = useMemo(
    () => cart.map((item) => (item.image ? item : { ...item, image: colorImageOf(productById.get(Number(item.productId)), item.color) })),
    [cart, productById]
  );
  const refreshCartStock = useCallback(async () => {
    const psid = draftPsidRef.current;
    if (psid && cartVariantKey) {
      const res = await api(`/facebook/webhook/draft?psid=${encodeURIComponent(psid)}&ids=${cartVariantKey}`).catch(() => null);
      if (psid === draftPsidRef.current) applyAvailable(res?.available);
      return;
    }
    // Chưa chọn khách (không giữ hàng): đọc "Còn bán" như cũ
    const ids = cartProductKey ? cartProductKey.split(',') : [];
    if (ids.length === 0) return;
    const maps = await Promise.all(ids.map((pid) => api(`/sales/in-store/prices/${pid}`).catch(() => null)));
    const available = {};
    maps.forEach((m) => {
      Object.entries(m || {}).forEach(([detailId, info]) => {
        if (info?.available != null) available[detailId] = Number(info.available);
      });
    });
    applyAvailable(available);
  }, [cartProductKey, cartVariantKey, applyAvailable]);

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
    Number(item.stock) > 0 ? `chỉ còn ${item.stock}, hóa đơn đang có ${item.quantity}` : 'đã hết hàng';

  // Tổng số món (cộng số lượng từng dòng)
  const cartQty = cart.reduce((sum, item) => sum + item.quantity, 0);
  // Đơn chuyển khoản còn chờ của khách đang xem (để hiện nút "Mở mã QR" ở cả 2 bước)
  const pendingQrOrderNumber =
    pendingTransfer &&
    pendingTransfer.psid === selectedPsid &&
    !(qrModal.orderId === pendingTransfer.orderId && (qrModal.paid || qrModal.cancelState === 'done'))
      ? pendingTransfer.orderNumber
      : null;
  // Số sản phẩm khác nhau trong hóa đơn (nhiều màu/size của cùng sản phẩm tính là 1)
  const cartProductCount = new Set(cart.map((item) => String(item.productId))).size;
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
  const maxPercent = account?.role === 'FAMILY_MEMBER' ? FAMILY_DISCOUNT_PERCENT : null;
  // Bớt món làm mức giảm đã nhập không còn hợp lệ: giữ số đã nhập, báo lỗi và chặn chốt đơn
  const discountProblem = cart.length ? discountError(discount.type, discount.value, cartTotal, maxPercent) : '';
  const manualDiscount = discountAmount(discount.type, discount.value, cartTotal - voucherDiscount);
  const finalTotal = Math.max(0, cartTotal - voucherDiscount - manualDiscount) + shippingFee;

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
      await syncDraftRef.current();
      const [detail, saleMap] = await Promise.all([
        getProductById(pid),
        api(`/sales/in-store/prices/${pid}`).catch(() => ({}))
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
  // Mở lại hộp mã QR của đơn đang chờ. Luôn hỏi server (create-link) chứ không mở từ dữ liệu cũ trong trang: đơn còn hạn
  // và chưa trả thì server trả lại đúng mã cũ (không tạo mã mới); đã trả / đã hủy / hết hạn thì server báo lỗi, không mở.
  const openPendingQr = async () => {
    if (!pendingTransfer) return;
    try {
      const payRes = await api('/payment/payos/create-link', { method: 'POST', body: { orderId: pendingTransfer.orderId } });
      const orderNumber = payRes.orderNumber || pendingTransfer.orderNumber;
      const amount = payRes.amount || pendingTransfer.totalAmount;
      const desc = `DH ${String(orderNumber).replace(/[^a-zA-Z0-9]/g, '').slice(0, 20)}`;
      // Cùng đơn với hộp vừa đóng thì giữ lại dòng "đã gửi Messenger" của lần chốt đơn
      const sameOrder = qrModal.orderId === pendingTransfer.orderId;
      setQrModal({
        open: true,
        orderId: pendingTransfer.orderId,
        orderNumber,
        totalAmount: amount,
        qrImageUrl:
          payRes.bin && payRes.accountNumber
            ? `https://img.vietqr.io/image/${payRes.bin}-${payRes.accountNumber}-compact2.png?amount=${amount}&addInfo=${encodeURIComponent(desc)}&accountName=${encodeURIComponent(payRes.accountName || 'THORS')}`
            : '',
        payUrl: payRes.checkoutUrl || '',
        bankName: payRes.bin ? `Ngân hàng (BIN: ${payRes.bin})` : 'VietQR / PayOS',
        accountNumber: payRes.accountNumber || '',
        accountName: payRes.accountName || 'THORS',
        // Mở lại sau khi tải trang: không biết lần gửi trước có tới Messenger không -> không báo gì
        messengerSent: sameOrder ? qrModal.messengerSent : null,
        copied: false,
        paid: false,
        checking: false,
        checkNotice: '',
        cancelState: null,
        cancelError: ''
      });
    } catch (e) {
      setErrorMsg(e?.message || 'Không mở lại được mã QR của đơn này.');
      // Đơn không còn chờ thanh toán: ẩn nút ngay rồi hỏi lại server
      setPendingTransfer(null);
      setPendingTick((n) => n + 1);
    }
  };

  const handleCreateOrderAndSendPayOS = async () => {
    setSubmitAttempted(true);

    if (!selectedPsid) {
      setErrorMsg('Chưa chọn khách hàng Facebook để gửi link đơn!');
      return;
    }
    if (!nameValid) {
      setErrorMsg('Họ tên người nhận không hợp lệ: cần ít nhất 2 chữ cái, không có số hay ký hiệu!');
      return;
    }
    if (!phoneValid) {
      setErrorMsg('Số điện thoại không hợp lệ! Vui lòng nhập đúng 10 số di động (ví dụ: 0987654321).');
      return;
    }
    if (!addressValid) {
      setErrorMsg('Vui lòng chọn Tỉnh/Thành phố, Phường/Xã và nhập số nhà, tên đường (phải có chữ)!');
      return;
    }
    if (discountProblem) {
      setErrorMsg(discountProblem);
      return;
    }
    if (shippingPayer === 'CUSTOMER' && !shipQuoteReady) {
      setErrorMsg(
        shipQuote?.status === 'error'
          ? 'Không tính được phí ship. Chọn "Shop chịu ship" rồi chọn lại "Khách trả ship" để tính lại.'
          : 'Đang tính phí ship, vui lòng đợi vài giây rồi chốt lại.'
      );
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
    // Địa chỉ không có trên bản đồ (dễ là khách ghi sai số nhà / tên đường) => hỏi lại trước khi tạo.
    // Không chặn: schema v4 bỏ bước kiểm tra bản đồ khi xác nhận đơn, đơn COD vẫn được xác nhận ngay.
    if (
      addressCheck?.status === 'NOT_FOUND' &&
      !window.confirm('Địa chỉ này không tìm thấy trên bản đồ. Bạn đã kiểm tra lại số nhà, tên đường với khách chưa?\n\nVẫn tạo đơn?')
    ) {
      return;
    }

    const phone = normalizePhone(customerPhone);
    setCustomerPhone(phone);
    setCreatingOrder(true);
    setErrorMsg('');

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
          shippingPayer,
          manualDiscount
        }
      });

      const orderId = orderResult?.orderId;
      const orderNumber = orderResult?.orderNumber || `#${orderId}`;
      const itemsAmount = Number(orderResult?.itemsAmount ?? cartTotal);
      const promoDiscountApplied = Number(orderResult?.promotionDiscountAmount ?? voucherDiscount + manualDiscount);
      const promoNameApplied = orderResult?.promotionName || selectedVoucher?.name || '';
      const shippingApplied = Number(orderResult?.shippingFee ?? shippingFee);
      const totalAmount = Number(orderResult?.totalAmount ?? finalTotal);
      refreshAllOrders(globalMutate);

      // Bước B: Nếu chọn chuyển khoản PayOS thì tạo link & Mã VietQR
      const trackingUrl = `${window.location.origin}/tracking/${encodeURIComponent(orderNumber)}`;
      let payUrl = trackingUrl;
      let qrImageUrl = '';
      let bankInfo = null;
      // PayOS lỗi / không trả link: không gửi QR (trang theo dõi đơn không thanh toán được), báo nhân viên gửi STK tay
      let payosFailed = false;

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
        } catch {
          // Trước đây tạo mã QR dẫn vào trang theo dõi đơn, nhưng trang đó không có chức năng thanh toán
          payosFailed = true;
        }
        if (!qrImageUrl && payUrl === trackingUrl) payosFailed = true;
      }

      // Bước C: Tạo tin nhắn xác nhận kèm thông tin thanh toán phù hợp và link theo dõi
      const paymentSection = !isOnline
        ? `\n🚚 Hình thức thanh toán: Thanh toán khi nhận hàng (COD)\n\n`
        : payosFailed
          ? `\n💳 Hình thức thanh toán: Chuyển khoản. Shop sẽ gửi thông tin chuyển khoản cho bạn ngay sau tin nhắn này ạ.\n\n`
          : `\n💳 Bạn vui lòng quét mã VietQR hình bên dưới hoặc truy cập link sau để thanh toán online:\n` +
            `${payUrl}\n` +
            `⏰ Đơn được giữ 12 giờ, quá hạn chưa thanh toán sẽ tự hủy.\n\n`;
      const closingLine = isOnline
        ? 'Shop sẽ đóng gói và giao hàng ngay khi nhận được thanh toán ạ! ❤️'
        : 'Shop sẽ xác nhận và giao hàng cho bạn trong thời gian sớm nhất ạ! ❤️';

      const pricingLines =
        (promoDiscountApplied > 0 || shippingApplied > 0
          ? `\nTiền hàng: ${money(itemsAmount)}`
          : '') +
        (promoDiscountApplied > 0
          ? `\n🎁 Giảm giá${promoNameApplied ? ` (${promoNameApplied})` : ''}: -${money(promoDiscountApplied)}`
          : '') +
        (shippingApplied > 0
          ? `\n🚛 Phí vận chuyển: ${money(shippingApplied)} (đã cộng vào tổng)`
          : // Đơn 0 ₫ ship: chỉ báo loại ship cho khách, không ghi ai chịu phí
            '\n🚛 Miễn phí vận chuyển');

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
      // qrImageSent: ảnh QR có tới Messenger của khách không (hộp QR dựa vào đây để báo đúng, không ghi cứng "Đã gửi")
      let qrImageSent = false;
      if (isOnline && qrImageUrl && sendSuccess) {
        try {
          const imgRes = await api('/facebook/webhook/send-image', {
            method: 'POST',
            body: {
              recipientPsid: selectedPsid,
              imageUrl: qrImageUrl
            }
          });
          qrImageSent = !(imgRes && imgRes.success === false);
        } catch {
          qrImageSent = false;
        }
      }

      // Mở modal hiển thị mã QR VietQR nếu là đơn chuyển khoản PayOS
      if (isOnline && !payosFailed) {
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
          // Tin nhắn chốt đơn + ảnh QR đều gửi được thì mới báo "Đã gửi"; quá 24h (Meta chặn) thì hộp QR báo chưa gửi
          messengerSent: sendSuccess && qrImageSent,
          copied: false,
          paid: false,
          checking: false,
          checkNotice: ''
        });
      }

      const channelNote = !isOnline
        ? 'tạo đơn thu hộ COD cho khách'
        : payosFailed
          ? 'gửi xác nhận đơn cho khách'
          : 'gửi link + mã QR cho khách';
      // COD: server đã xác nhận luôn (trừ kho, chờ lấy hàng). Chuyển khoản: tự xác nhận khi khách trả tiền.
      const stateNote =
        orderResult?.status === 'AWAITING_PICKUP'
          ? 'Đơn đã được xác nhận và trừ kho, đang chờ lấy hàng ở mục "Đơn hàng Facebook".'
          : 'Đơn sẽ tự xác nhận (trừ kho) khi khách thanh toán xong; nếu khách trả mà đơn chưa tự đóng thì bấm "Xác nhận đã nhận tiền".';
      const successText = sendSuccess
        ? `Tạo đơn ${orderNumber} thành công và ${channelNote}. ${stateNote}`
        : `Tạo đơn ${orderNumber} thành công. ${stateNote}`;
      // Tạo đơn được nhưng còn trục trặc (PayOS / Messenger): toast chỉ hiện được 1 thông báo,
      // nên gộp cả hai vào một toast màu cảnh báo
      let warning = '';
      if (sendSuccess && payosFailed) {
        warning = `Không tạo được link thanh toán PayOS cho đơn ${orderNumber}. Hãy nhắn số tài khoản cho khách thủ công, hoặc hủy đơn rồi chốt lại bằng COD.`;
      } else if (!sendSuccess) {
        warning = `Chưa gửi được tin nhắn Messenger: ${sendWarningMsg || 'Khách đã quá 24h chưa nhắn tin cho Page, vui lòng bảo khách gửi 1 tin vào Page để nhận tin nhắn!'}`;
      }
      showToast(
        <>
          {successText}{' '}
          <Box component={RouterLink} to="/facebook-orders" sx={{ color: 'inherit', fontWeight: 700, whiteSpace: 'nowrap' }}>
            Xem đơn Facebook →
          </Box>
          {warning && <Box sx={{ mt: 0.5, fontWeight: 600 }}>{warning}</Box>}
        </>,
        warning ? 'warning' : 'success'
      );
      setCart([]);
      setDiscount({ type: 'amount', value: '' });
      setSelectedPromotionId('');
      setSubmitAttempted(false);
      setOrderStep(1);
      // Đã thành đơn: lần sau lấy theo "đơn trước" của khách, bỏ thông tin đã bấm Lưu
      writeSavedReceiver(selectedPsid, null);
      getVouchers()
        .then((res) => setVouchers(Array.isArray(res) ? res : []))
        .catch(() => {});
      await fetchConversationsAndMessages();
    } catch (e) {
      if (e?.code === 'OUT_OF_STOCK' || /chỉ còn/.test(e?.message || '')) {
        // Giữ nguyên giỏ, cập nhật số còn bán để món thiếu hiện đỏ; nhân viên sửa rồi chốt lại
        refreshCartStock();
        setErrorMsg('Không đủ hàng: ' + (e.message || '') + ' Hóa đơn đã cập nhật số còn bán, sửa số lượng rồi chốt lại.');
      } else {
        setErrorMsg('Lỗi tạo đơn: ' + (e.message || 'Vui lòng thử lại'));
      }
    } finally {
      setCreatingOrder(false);
    }
  };

  // Câu nhắn nhanh: chủ shop tự sửa (lưu trên server, riêng với mẫu câu của chat web). Tải lỗi thì giữ câu mặc định.
  const [quickReplies, setQuickReplies] = useState(DEFAULT_QUICK_REPLIES);
  useEffect(() => {
    api('/facebook/webhook/quick-replies')
      .then((res) => {
        if (Array.isArray(res)) setQuickReplies(res);
      })
      .catch(() => {});
  }, []);
  // Lưu cả danh sách (chỉ chủ shop); lỗi thì ném ra để hộp sửa hiện câu báo
  const saveQuickReplies = async (replies) => {
    const res = await api('/facebook/webhook/quick-replies', { method: 'PUT', body: { replies } });
    setQuickReplies(Array.isArray(res) ? res : replies);
  };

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
        {/* Không còn giờ cập nhật + nút đồng bộ tay: trang tự tải tin mỗi 2 giây, backend nhận tin tức thì qua webhook và tự kéo bù từ Facebook mỗi 4 giây */}
      </Stack>

      {/* Thông báo thành công / lỗi: toast chung của hệ thống */}
      {toast}

      {/* Bố cục 3 Cột chuẩn Sapo / Pancake POS — chiếm hết phần còn lại, mỗi cột tự cuộn */}
      <Box
        ref={gridRef}
        sx={{
          display: 'grid',
          position: 'relative',
          // Cột trái / phải theo độ rộng nhân viên kéo chỉnh (mặc định 220 / 360, màn hình rất rộng 250 / 400)
          gridTemplateColumns: { xs: '1fr', md: `${cols.left}px minmax(0, 1fr) ${cols.right}px` },
          gridTemplateRows: { md: 'minmax(0, 1fr)' },
          // Màn hình rộng: 3 cột khép sát thành một khung liền (kiểu hộp thư Meta), ngăn nhau bằng một đường viền
          gap: { xs: 2, md: 0 },
          flex: 1,
          minHeight: 0,
          // Cho phép từng cột co lại theo chiều cao khung (nội dung cuộn bên trong cột)
          '& > *': { minHeight: 0 },
          // Màn hình nhỏ: 3 cột xếp dọc, mỗi cột cao cố định để vẫn chat / lên đơn được
          // Không đổ bóng quanh 3 khung (chỉ giữ viền)
          '& > .MuiCard-root': { height: { xs: '75vh', md: 'auto' }, boxShadow: 'none' },
          // Viền + bo góc chuyển ra khung ngoài; các cột bên trong vuông góc, chỉ còn viền phải để ngăn cách
          '@media (min-width: 900px)': {
            border: `1px solid ${C.border}`,
            borderRadius: '14px',
            overflow: 'hidden',
            bgcolor: '#fff',
            '& > .MuiCard-root': { borderRadius: 0, border: 'none' },
            '& > .MuiCard-root:not(:last-of-type)': { borderRight: `1px solid ${C.border}` }
          }
        }}
      >
        {/* Vạch ngăn kéo được giữa các cột (đặt trước các cột: nằm đè, không chiếm ô lưới) */}
        {['left', 'right'].map((side) => (
          <Box
            key={side}
            role="separator"
            aria-orientation="vertical"
            aria-label={side === 'left' ? 'Kéo để đổi độ rộng cột hội thoại' : 'Kéo để đổi độ rộng cột tạo đơn'}
            title="Kéo để đổi độ rộng cột · bấm đúp để trả về mặc định"
            onPointerDown={startResize(side)}
            onDoubleClick={resetCols}
            sx={{
              display: { xs: 'none', md: 'block' },
              position: 'absolute',
              top: 0,
              bottom: 0,
              zIndex: 3,
              width: 10,
              cursor: 'col-resize',
              touchAction: 'none',
              ...(side === 'left' ? { left: cols.left - 5 } : { right: cols.right - 5 }),
              '&::after': { content: '""', position: 'absolute', top: 0, bottom: 0, left: 4, width: 2, bgcolor: 'transparent' },
              '&:hover::after': { bgcolor: '#8EECF5' }
            }}
          />
        ))}

        {/* ==================== CỘT 1: DANH SÁCH KHÁCH HÀNG / HỘI THOẠI ==================== */}
        <ConversationList
          conversations={conversations}
          searchConv={searchConv}
          setSearchConv={setSearchConv}
          selectedPsid={selectedPsid}
          setSelectedPsid={setSelectedPsid}
          loadError={convLoadError}
          unreadPsids={unreadPsids}
        />

        {/* ==================== CỘT 2: KHUNG CHAT TRỰC TIẾP 2 CHIỀU ==================== */}
        <ChatPanel
          activeConversation={activeConversation}
          selectedPsid={selectedPsid}
          chatBoxRef={chatBoxRef}
          handleChatScroll={handleChatScroll}
          currentChatMessages={currentChatMessages}
          handleChatImageLoad={handleChatImageLoad}
          renderMessageText={renderMessageText}
          atBottom={atBottom}
          scrollChatToBottom={scrollChatToBottom}
          unseenCount={unseenCount}
          quickReplies={quickReplies}
          onSaveQuickReplies={account?.role === 'OWNER' ? saveQuickReplies : undefined}
          handleSendMessage={handleSendMessage}
          imageInputRef={imageInputRef}
          handleSendImages={handleSendImages}
          sendingImages={sendingImages}
          sendingMsg={sendingMsg}
          replyText={replyText}
          setReplyText={setReplyText}
        />

        {/* ==================== CỘT 3: TẠO ĐƠN, 2 BƯỚC (màu theo trang Bán hàng tại quầy) ==================== */}
        <Card
          sx={{
            position: 'relative',
            bgcolor: '#fff',
            borderRadius: '14px',
            border: `1px solid ${C.border}`,
            display: 'flex',
            flexDirection: 'column',
            overflow: 'hidden'
          }}
        >
          <OrderSteps step={orderStep} setStep={setOrderStep} customerName={customerName} cartQty={cartQty} />

          {/* key: mỗi bước cuộn riêng, sang bước khác thì về đầu. Nền đặc (C.bg) để Chrome cuộn cả khối bằng GPU, không lệch */}
          <Box key={orderStep} sx={{ flex: 1, minHeight: 0, overflowY: 'auto', overscrollBehavior: 'contain', scrollbarWidth: 'thin', p: 2, bgcolor: C.bg }}>
            {orderStep === 1 ? (
              <ProductPicker
                cart={cart}
                detectedProductSuggestions={detectedProductSuggestions}
                sendProductSample={sendProductSample}
                onOpenProduct={openProduct}
                searchProd={searchProd}
                setSearchProd={setSearchProd}
                addByCode={addByCode}
                setCameraOpen={setCameraOpen}
                codeMatch={codeMatch}
                pendingAddCode={pendingAddCode}
                filteredProducts={filteredProducts}
                selectedPsid={selectedPsid}
                sendingSampleId={sendingSampleId}
              />
            ) : (
              <>
                {/* Người nhận: đủ họ tên + SĐT + địa chỉ thì gọn thành 1 thẻ (Sửa để mở lại); thiếu / bấm chốt bị lỗi thì mở form */}
                <ReceiverSection
                  customerSummary={customerSummary}
                  customerName={customerName}
                  customerPhone={customerPhone}
                  addressParts={addressParts}
                  onSaveReceiver={saveReceiver}
                  onStartEdit={startEditCustomer}
                  onCancelEdit={cancelEditCustomer}
                  editCustomer={editCustomer}
                  customerComplete={customerComplete}
                  setCustomerName={setCustomerName}
                  submitAttempted={submitAttempted}
                  nameValid={nameValid}
                  formKey={selectedPsid}
                  editPhoneManually={editPhoneManually}
                  setCustomerPhone={setCustomerPhone}
                  phoneValid={phoneValid}
                  detectedPhone={detectedPhone}
                  phoneManualRef={phoneManualRef}
                  detectedAddress={detectedAddress}
                  addressManual={addressManual}
                  addressSourceRef={addressSourceRef}
                  newAddressInChat={newAddressInChat}
                  applyAddressText={applyAddressText}
                  editAddressManually={editAddressManually}
                  addressCheck={addressCheck}
                />
                {/* Món mở lại từ nháp (tải lại trang) được gắn ảnh theo danh sách sản phẩm: cartWithImages */}
                <CartSection
                  cartQty={cartQty}
                  productCount={cartProductCount}
                  cart={cartWithImages}
                  removeFromCart={removeFromCart}
                  updateQuantity={updateQuantity}
                  shortageText={shortageText}
                  onAddMore={() => setOrderStep(1)}
                />
                <CheckoutOptions
                  shipQuote={shipQuote}
                  shippingPayer={shippingPayer}
                  setShippingPayer={setShippingPayer}
                  paymentMethod={paymentMethod}
                  setPaymentMethod={setPaymentMethod}
                />
              </>
            )}
          </Box>

          {/* Lỗi chỉ báo bằng toast đỏ (không thêm dòng cảnh báo vàng ở đây) */}
          {orderStep === 1 ? (
            <CartBar
              cartQty={cartQty}
              productCount={cartProductCount}
              cartTotal={cartTotal}
              onNext={() => setOrderStep(2)}
              pendingOrderNumber={pendingQrOrderNumber}
              onOpenQr={openPendingQr}
            />
          ) : (
            <CheckoutFooter
              cartQty={cartQty}
              productCount={cartProductCount}
              voucherDiscount={voucherDiscount}
              cartTotal={cartTotal}
              discount={discount}
              setDiscount={setDiscount}
              manualDiscount={manualDiscount}
              discountProblem={discountProblem}
              maxPercent={maxPercent}
              shippingFee={shippingFee}
              shippingPayer={shippingPayer}
              shipQuote={shipQuote}
              finalTotal={finalTotal}
              creatingOrder={creatingOrder}
              selectedPsid={selectedPsid}
              handleCreateOrderAndSendPayOS={handleCreateOrderAndSendPayOS}
              pendingOrderNumber={pendingQrOrderNumber}
              onOpenQr={openPendingQr}
            />
          )}

          {/* Chọn màu / size. Quét đúng mã TH thì thêm thẳng vào hóa đơn, không mở khung này */}
          {selectedProduct && !pendingAddCode && (
            <VariantSheet
              product={selectedProduct}
              variants={variants}
              loading={loadingVariants}
              selectedVariant={selectedVariant}
              setSelectedVariant={setSelectedVariant}
              cart={cart}
              addToCart={addToCart}
              sendProductSample={sendProductSample}
              selectedPsid={selectedPsid}
              sendingSampleId={sendingSampleId}
              onClose={() => setSelectedProduct(null)}
            />
          )}
        </Card>
      </Box>

      {/* Hóa đơn đang mở sắp hết thời gian giữ hàng */}
      <HoldExpiryDialog
        order={holdWarning ? { id: selectedPsid, label: `Hóa đơn của ${customerName || 'khách'}` } : null}
        onCancelOrder={cancelHeldInvoice}
        onKeep={keepHold}
      />

      {/* ==================== MODAL XEM MÃ QR VIETQR PAYOS ==================== */}
      <PayosQrDialog
        qrModal={qrModal}
        setQrModal={setQrModal}
        handleConfirmPaid={account?.role === 'OWNER' ? handleConfirmPaid : undefined}
        askCancel={askCancel}
        abortCancel={abortCancel}
        handleCancelOrder={handleCancelOrder}
      />

      {/* Quét mã bằng camera (không có máy quét): mỗi mã quét được thêm vào giỏ, camera vẫn bật cho món tiếp theo */}
      {cameraOpen && <CameraScanDialog title="Quét mã thêm vào hóa đơn" onDetected={addScannedCode} onClose={() => setCameraOpen(false)} />}
    </Box>
  );
}
