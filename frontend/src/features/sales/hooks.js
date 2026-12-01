import { useCallback, useEffect, useRef, useState } from 'react';
import { getProducts } from 'services/productService';
import { getSale, getVariantBarcodes, getVariantSales, holdDraft, releaseDraft } from 'services/salesService';
import { ordersApi } from 'features/order/api';
import { getImageColors, imagesForColor } from 'features/product/productDescription';
import { addScannedLine, scanToCartLine } from 'features/warehouse/scanToCart';
import { isActive, lineLabel, newRequestId, normalizeCode } from './utils';

const MAX_ORDERS = 8;
const KEEP_MS = 24 * 3600 * 1000;
const PREFETCH_MS = 15 * 1000; // dữ liệu tải sẵn của một mã dùng được trong 15 giây, quá thì tải lại cho đúng giá/tồn

export const variantSalesOf = (productId) => getVariantSales(productId).catch(() => ({}));

const blankOrder = (id, label) => ({
  id,
  label,
  createdAt: Date.now(),
  requestId: newRequestId(),
  draftKey: newRequestId(), // mã hóa đơn chờ trên server: hàng trong giỏ được giữ theo mã này đến khi thanh toán / đóng tab
  cart: [],
  discount: '',
  discountType: 'amount',
  customerPaid: '',
  transfer: null, // đang chờ chuyển khoản
  paid: null // đã thanh toán, chờ mở tab để in hóa đơn: { sale, received }
});

// Hóa đơn chờ đã lưu trên trình duyệt; dropped: mã hóa đơn chờ của các tab quá hạn (cần nhả hàng đang giữ)
function loadSaved(key) {
  try {
    const saved = JSON.parse(localStorage.getItem(key));
    const fresh = (o) => Date.now() - o.createdAt < KEEP_MS;
    const orders = saved.orders.filter(fresh).map((o) => (o.draftKey ? o : { ...o, draftKey: newRequestId() }));
    const dropped = saved.orders.filter((o) => !fresh(o) && o.draftKey && !o.transfer && !o.paid).map((o) => o.draftKey);
    return { orders, activeOrderId: saved.activeOrderId, dropped };
  } catch {
    return null;
  }
}

const toItems = (cart) => cart.map((line) => ({ detailId: line.variantId, quantity: line.quantity }));

// Ảnh của một màu theo phần gắn màu cho ảnh ở trang Sửa sản phẩm; màu chưa có ảnh riêng thì ảnh chính
const colorImageOf = (product, color) => {
  const imageColors = getImageColors(product.description);
  return imagesForColor([product.primaryImageUrl, ...Object.keys(imageColors)], imageColors, color)[0] || '';
};

// Mã vạch của mọi biến thể thuộc sản phẩm đang bán: mã, tên, màu, size, số có thể bán, ảnh đúng màu
export function useSaleCodes() {
  const [codes, setCodes] = useState([]);

  const reload = useCallback(
    () =>
      Promise.all([getProducts(), getVariantBarcodes()]).then(([products, variants]) => {
        const selling = new Map(products.filter(isActive).map((p) => [Number(p.productId), p]));
        setCodes(
          variants
            .filter((v) => v.barcode && selling.has(Number(v.product_id)))
            .map((v) => ({
              code: normalizeCode(v.barcode),
              productId: Number(v.product_id),
              productName: v.product_name,
              color: v.color,
              size: v.size,
              stock: Math.max(0, Number(v.available_quantity ?? v.stock_quantity ?? 0)),
              image: colorImageOf(selling.get(Number(v.product_id)), v.color)
            }))
        );
      }),
    []
  );

  return { codes, reload };
}

// Các hóa đơn chờ (tab kiểu Sapo) và giỏ hàng của hóa đơn đang mở; lưu trên trình duyệt theo từng tài khoản.
// Hàng trong giỏ được giữ trên server (hóa đơn chờ theo draftKey) ngay khi thêm vào, đến khi thanh toán xong
// hoặc đóng tab, nên website / Facebook không bán được phần đó. Mọi thay đổi giỏ đi qua holdCart: server giữ
// được thì giỏ mới đổi, không đủ hàng thì ném lỗi và giỏ giữ nguyên.
// codes: danh sách mã của useSaleCodes, dùng lấy ảnh đúng màu cho dòng quét mã.
// onError: báo lỗi không gắn với thao tác nào (giữ lại hàng cho hóa đơn chờ mở lại từ trình duyệt)
export function usePosOrders(accountId, codes, onError) {
  const storageKey = `pos-orders-${accountId}`;
  const [saved] = useState(() => loadSaved(storageKey));
  const [orders, setOrders] = useState(() => (saved?.orders.length ? saved.orders : [blankOrder(1, 'Hóa đơn 1')]));
  const [activeOrderId, setActiveOrderId] = useState(() => (saved?.orders.length ? saved.activeOrderId : 1));
  const ordersRef = useRef(orders);
  ordersRef.current = orders;
  const codesRef = useRef(codes);
  codesRef.current = codes;
  const onErrorRef = useRef(onError);
  onErrorRef.current = onError;

  // Lấy lại giá sau khuyến mãi và số tối đa bán được cho các dòng của một hóa đơn.
  // held: giỏ đang được giữ trên server, nên số tối đa = số còn bán được + phần chính giỏ này đang giữ
  const refreshPrices = useCallback(async (orderId, held = true) => {
    const ids = [...new Set((ordersRef.current.find((o) => o.id === orderId)?.cart ?? []).map((line) => line.productId))];
    const sales = Object.assign({}, ...(await Promise.all(ids.map(variantSalesOf))));
    setOrders((prev) =>
      prev.map((o) =>
        o.id !== orderId
          ? o
          : {
              ...o,
              cart: o.cart.map((line) => {
                const sale = sales[line.variantId];
                return sale ? { ...line, price: Number(sale.price), stock: sale.available + (held ? line.quantity : 0) } : line;
              })
            }
      )
    );
  }, []);

  // Thao tác giỏ của từng tab chạy lần lượt (quét mã liên tục không gửi lệnh giữ hàng chồng chéo)
  const queues = useRef(new Map());
  const settled = useCallback((tabId) => (queues.current.get(tabId) ?? Promise.resolve()).catch(() => {}), []);

  // change(cart) -> giỏ mới (ném Error nếu không hợp lệ). Gửi cả giỏ mới lên server để giữ đúng số đó;
  // server trả số tối đa giữ được của từng biến thể, lưu vào line.stock
  const holdCart = useCallback(
    (tabId, change, { force = false } = {}) => {
      const run = settled(tabId).then(async () => {
        const order = ordersRef.current.find((o) => o.id === tabId);
        if (!order) return null;
        const next = change(order.cart);
        if (next === order.cart && !force) return next;
        const { lines } = await holdDraft(order.draftKey, toItems(next));
        const max = new Map(lines.map((l) => [l.detailId, l.max]));
        const cart = next.map((line) => (max.has(line.variantId) ? { ...line, stock: max.get(line.variantId) } : line));
        ordersRef.current = ordersRef.current.map((o) => (o.id === tabId ? { ...o, cart } : o));
        setOrders((prev) => prev.map((o) => (o.id === tabId ? { ...o, cart } : o)));
        return cart;
      });
      queues.current.set(tabId, run);
      return run;
    },
    [settled]
  );

  // Mở lại trang: nhả hàng của tab quá hạn; giữ lại hàng cho các tab còn hàng (tab tạo trước khi có giữ hàng
  // chưa giữ gì) và lấy lại giá (khuyến mãi có thể đã đổi). Không còn đủ hàng thì báo, các dòng hiện "Chỉ còn N"
  useEffect(() => {
    saved?.dropped.forEach((key) => releaseDraft(key).catch(() => {}));
    saved?.orders
      .filter((o) => o.cart.length && !o.transfer && !o.paid)
      .forEach((o) =>
        holdCart(o.id, (cart) => cart, { force: true })
          .then(() => refreshPrices(o.id))
          .catch((err) => {
            refreshPrices(o.id, false);
            onErrorRef.current?.(`${o.label}: ${err.message || 'không giữ được hàng.'} Vui lòng bớt số lượng.`);
          })
      );
  }, [saved, holdCart, refreshPrices]);

  useEffect(() => {
    try {
      localStorage.setItem(storageKey, JSON.stringify({ orders, activeOrderId }));
    } catch {
      /* trình duyệt chặn lưu: hóa đơn chờ chỉ mất khi tải lại trang */
    }
  }, [storageKey, orders, activeOrderId]);

  const activeOrder = orders.find((o) => o.id === activeOrderId) || orders[0];
  const cart = activeOrder.cart;

  const updateOrder = (id, patchOrFn) =>
    setOrders((prev) => prev.map((o) => (o.id !== id ? o : typeof patchOrFn === 'function' ? patchOrFn(o) : { ...o, ...patchOrFn })));
  const updateActiveOrder = (patchOrFn) => updateOrder(activeOrder.id, patchOrFn);
  const setCart = (fn) => holdCart(activeOrder.id, fn);

  // Hóa đơn mới nhất của tab sau khi mọi thao tác giỏ đang chờ đã xong (dùng trước khi thanh toán)
  const latestOrder = async (id) => {
    await settled(id);
    return ordersRef.current.find((o) => o.id === id);
  };

  // ---- Hóa đơn chờ ----

  function addOrder() {
    if (orders.length >= MAX_ORDERS) return `Đã đạt giới hạn tối đa ${MAX_ORDERS} hóa đơn chờ.`;
    const used = orders.map((o) => Number(o.label.match(/\d+/)?.[0] ?? 0));
    let next = 1;
    while (used.includes(next)) next++;
    const id = Date.now();
    setOrders((prev) => [...prev, blankOrder(id, `Hóa đơn ${next}`)]);
    setActiveOrderId(id);
    return '';
  }

  // Đóng một hóa đơn (nhả hàng đang giữ trước; lỗi thì ném, tab vẫn còn); hết hóa đơn thì mở hóa đơn trống mới
  async function removeOrder(id) {
    const order = ordersRef.current.find((o) => o.id === id);
    if (order && !order.paid && !order.transfer) {
      await settled(id);
      await releaseDraft(order.draftKey);
    }
    queues.current.delete(id);
    const fresh = blankOrder(Date.now(), 'Hóa đơn 1');
    const rest = ordersRef.current.filter((o) => o.id !== id);
    setOrders((prev) => {
      const left = prev.filter((o) => o.id !== id);
      return left.length ? left : [fresh];
    });
    setActiveOrderId((cur) => (cur !== id ? cur : (rest[rest.length - 1]?.id ?? fresh.id)));
  }

  // Hủy hóa đơn đang mở: nhả hết hàng đang giữ rồi xóa giỏ
  const clearActiveOrder = async () => {
    const id = activeOrder.id;
    await holdCart(id, () => []);
    updateOrder(id, { discount: '', discountType: 'amount', customerPaid: '' });
  };

  const setTransfer = (id, transfer) => updateOrder(id, { transfer });

  const reopenOrder = (id) => updateOrder(id, { transfer: null, requestId: newRequestId() });

  // Hóa đơn đã thanh toán: giữ tab đến khi người bán mở ra in hóa đơn
  const markPaid = (id, sale, received = Number(sale.totalAmount)) => updateOrder(id, { transfer: null, paid: { sale, received } });

  // ---- Dòng hàng ----

  const removeLine = (key) => setCart((current) => current.filter((line) => line.key !== key));

  // Đặt số lượng (nút +/− hoặc gõ số); về 0 thì xóa dòng. Trả về thông báo ('' nếu không có).
  // Vượt số tối đa giữ được (line.stock, server trả về) thì lấy mức tối đa nhưng không tự giảm dưới số đang có;
  // server vẫn kiểm tra lại và ném lỗi nếu hàng vừa bị kênh khác giữ mất
  async function setLineQuantity(line, qty) {
    if (qty <= 0) {
      await removeLine(line.key);
      return '';
    }
    const max = Math.max(1, line.stock ?? qty);
    const next = qty > max ? Math.max(max, line.quantity) : qty;
    if (next !== line.quantity) {
      await setCart((current) => current.map((item) => (item.key === line.key ? { ...item, quantity: next } : item)));
    }
    return qty > max ? `${lineLabel(line)}: chỉ còn ${max} sản phẩm có thể giữ cho hóa đơn này.` : '';
  }

  // Dòng hóa đơn của một mã (thông tin biến thể + giá sau khuyến mãi + số còn bán được).
  // Biết trước mã sản phẩm thì tải hai thứ song song; kết quả được nhớ ngắn hạn để bấm chọn là thêm ngay.
  const prefetched = useRef(new Map());
  const loadLine = useCallback((code, productId) => {
    const cached = prefetched.current.get(code);
    if (cached && Date.now() - cached.at < PREFETCH_MS) return cached.promise;
    const promise = Promise.all([scanToCartLine(code), productId ? variantSalesOf(productId) : null]).then(async ([line, sales]) => {
      const sale = (sales ?? (await variantSalesOf(line.productId)))[line.variantId];
      const image = codesRef.current?.find((entry) => entry.code === normalizeCode(code))?.image || line.image;
      return { ...line, image, originalPrice: line.price, price: Number(sale?.price ?? line.price), stock: sale?.available ?? line.stock };
    });
    prefetched.current.set(code, { promise, at: Date.now() });
    promise.catch(() => prefetched.current.delete(code));
    return promise;
  }, []);

  // Tải sẵn khi ô tìm kiếm vừa nhận ra mã, lỗi để lúc thêm mới báo
  const prefetchLine = useCallback((code, productId) => loadLine(code, productId).catch(() => {}), [loadLine]);

  // Quét mã vạch: thêm vào hóa đơn đang mở và giữ hàng ngay, quét lại cùng mã thì +1; lỗi thì ném Error.
  // line.stock của mã = số còn bán được (đã trừ mọi phần đang giữ, kể cả của chính hóa đơn này)
  async function addScanned(code) {
    const line = await loadLine(code);
    await setCart((cart) => {
      const inThis = cart.find((item) => item.key === line.key)?.quantity ?? 0;
      if (line.stock <= 0 && !inThis)
        throw new Error(`${lineLabel(line)}: không thêm được. Số còn lại đang được giữ cho đơn hoặc hóa đơn chờ khác.`);
      // bản sao: dữ liệu tải sẵn còn dùng lại cho lần quét sau
      const result = addScannedLine(cart, { ...line, stock: line.stock + inThis });
      if (result.error) throw new Error(result.error);
      return result.cart;
    });
    prefetched.current.delete(code); // số còn bán được vừa đổi
  }

  return {
    orders,
    activeOrder,
    cart,
    setActiveOrderId,
    updateActiveOrder,
    latestOrder,
    addOrder,
    removeOrder,
    clearActiveOrder,
    setTransfer,
    reopenOrder,
    markPaid,
    removeLine,
    setLineQuantity,
    addScanned,
    prefetchLine,
    refreshPrices
  };
}

export function useTransferWatcher(orders, onPaid) {
  const latest = useRef({ orders, onPaid });
  const handled = useRef(new Set());
  const watching = orders.some((o) => o.transfer);

  useEffect(() => {
    latest.current = { orders, onPaid };
  });

  useEffect(() => {
    if (!watching) return undefined;
    const check = async (tabId, orderId) => {
      const { paid } = await ordersApi.checkPayOSStatus(orderId);
      if (!paid || handled.current.has(orderId)) return;
      handled.current.add(orderId);
      latest.current.onPaid(tabId, await getSale(orderId));
    };
    const timer = setInterval(
      () => latest.current.orders.filter((o) => o.transfer).forEach((o) => check(o.id, o.transfer.orderId).catch(() => {})),
      3000
    );
    return () => clearInterval(timer);
  }, [watching]);
}
