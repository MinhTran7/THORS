import { useCallback, useEffect, useRef, useState } from 'react';
import useSWR from 'swr';
import { getProductById, getProducts } from 'services/productService';
import { ordersApi } from 'features/order/api';
import { getImageColors, imagesForColor } from 'features/product/productDescription';
import { addScannedLine, scanToCartLine } from 'features/warehouse/scanToCart';
import { salesApi } from './api';
import { CONNECTION_ERROR, HOLD_IDLE_MS, KEEP_MS, MAX_ORDERS, PREFETCH_MS, TRANSFER_POLL_MS } from './constants';
import { isActive, isPaid, lineLabel, newRequestId, normalizeCode, saleTotals } from './utils';

// Giá bán và số còn bán được của các biến thể một sản phẩm (lỗi thì trả rỗng)
export const variantSalesOf = (productId) => salesApi.variantSales(productId).catch(() => ({}));

// Tạo một tab hóa đơn trống
// Giảm giá và tiền khách đưa của hóa đơn trống
const EMPTY_PAYMENT = { discount: '', discountType: 'amount', customerPaid: '' };

const blankOrder = (id, label) => ({
  id,
  label,
  createdAt: Date.now(),
  requestId: newRequestId(),
  draftKey: newRequestId(),
  cart: [],
  ...EMPTY_PAYMENT,
  transfer: null,
  paid: null
});

// Đọc các tab đã lưu trong trình duyệt; tab quá 24 giờ thì bỏ và trả lại hàng
function loadSaved(key) {
  try {
    const saved = JSON.parse(localStorage.getItem(key));
    const fresh = (o) => Date.now() - o.createdAt < KEEP_MS;
    const orders = saved.orders.filter(fresh).map((o) => ({ ...o, draftKey: o.draftKey || newRequestId(), heldAt: Date.now() }));
    const dropped = saved.orders.filter((o) => !fresh(o) && o.draftKey && !o.transfer && !o.paid).map((o) => o.draftKey);
    return { orders, activeOrderId: saved.activeOrderId, dropped };
  } catch {
    return null;
  }
}

// Lưu các tab vào trình duyệt
const saveOrders = (key, value) => {
  try {
    localStorage.setItem(key, JSON.stringify(value));
    return true;
  } catch {
    return false;
  }
};

// Đổi giỏ hàng thành danh sách gửi lên server
const toItems = (cart) => cart.map((line) => ({ detailId: line.variantId, quantity: line.quantity }));

// Ảnh của sản phẩm đúng với màu biến thể
const colorImageOf = (product, color) => {
  const imageColors = getImageColors(product.description);
  return imagesForColor([product.primaryImageUrl, ...Object.keys(imageColors)], imageColors, color)[0] || '';
};

// Danh sách mã vạch của các sản phẩm đang bán (cho ô tìm kiếm)
export function useSaleCodes() {
  const [codes, setCodes] = useState([]);

  const reload = useCallback(
    () =>
      Promise.all([getProducts(), salesApi.variantBarcodes(), salesApi.salePrices().catch(() => ({}))]).then(
        ([products, variants, prices]) => {
          const selling = new Map(products.filter(isActive).map((p) => [Number(p.productId), p]));
          setCodes(
            variants
              .filter((v) => v.barcode && selling.has(Number(v.product_id)))
              .map((v) => ({
                code: normalizeCode(v.barcode),
                variantId: Number(v.detail_id),
                productId: Number(v.product_id),
                productName: v.product_name,
                color: v.color,
                size: v.size,
                // Tồn kho thật (chưa trừ hàng đang giữ); thiếu hàng thì báo khi thêm vào hóa đơn
                stock: Math.max(0, Number(v.stock_quantity ?? 0)),
                // Giá sau khuyến mãi đang chạy và giá gốc (để hiện trong ô tìm kiếm); giá chốt vẫn lấy lại khi thêm vào hóa đơn
                price: prices[v.detail_id]?.price ?? v.price ?? null,
                originalPrice: prices[v.detail_id]?.originalPrice ?? v.price ?? null,
                image: colorImageOf(selling.get(Number(v.product_id)), v.color)
              }))
          );
        }
      ),
    []
  );

  return { codes, reload };
}

// Quản lý các tab hóa đơn ở trang bán hàng: giỏ hàng, giữ hàng, thanh toán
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

  // Cập nhật lại giá và số còn lại của các dòng trong một tab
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

  const queues = useRef(new Map());
  // Chờ thao tác giữ hàng trước đó của tab chạy xong
  const settled = useCallback((tabId) => (queues.current.get(tabId) ?? Promise.resolve()).catch(() => {}), []);

  // Đổi giỏ hàng của tab rồi báo server giữ hàng (các lần gọi chạy lần lượt)
  const holdCart = useCallback(
    (tabId, change, { force = false } = {}) => {
      const run = settled(tabId).then(async () => {
        const order = ordersRef.current.find((o) => o.id === tabId);
        if (!order) return null;
        const next = change(order.cart);
        if (next === order.cart && !force) return next;
        const { orderNumber, lines } = await salesApi.holdDraft(order.draftKey, toItems(next));
        const max = new Map(lines.map((l) => [l.detailId, l.max]));
        const cart = next.map((line) => (max.has(line.variantId) ? { ...line, stock: max.get(line.variantId) } : line));
        // Giỏ trống thì bỏ luôn giảm giá và tiền khách đưa
        const patch = { cart, draftNumber: orderNumber, heldAt: Date.now(), ...(cart.length ? {} : EMPTY_PAYMENT) };
        ordersRef.current = ordersRef.current.map((o) => (o.id === tabId ? { ...o, ...patch } : o));
        setOrders((prev) => prev.map((o) => (o.id === tabId ? { ...o, ...patch } : o)));
        return cart;
      });
      queues.current.set(tabId, run);
      return run;
    },
    [settled]
  );

  // Mở lại trang: trả hàng của tab quá hạn, giữ lại hàng cho các tab còn giỏ
  useEffect(() => {
    saved?.dropped.forEach((key) => salesApi.releaseDraft(key).catch(() => {}));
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

  // Tự lưu các tab mỗi khi thay đổi
  useEffect(() => {
    saveOrders(storageKey, { orders, activeOrderId });
  }, [storageKey, orders, activeOrderId]);

  const activeOrder = orders.find((o) => o.id === activeOrderId) || orders[0];
  const cart = activeOrder.cart;

  // Sửa thông tin một tab
  const updateOrder = (id, patchOrFn) =>
    setOrders((prev) => prev.map((o) => (o.id !== id ? o : typeof patchOrFn === 'function' ? patchOrFn(o) : { ...o, ...patchOrFn })));
  // Sửa thông tin tab đang mở
  const updateActiveOrder = (patchOrFn) => updateOrder(activeOrder.id, patchOrFn);
  // Đổi giỏ hàng của tab đang mở
  const setCart = (fn) => holdCart(activeOrder.id, fn);

  // Lấy tab sau khi các thao tác giữ hàng đã xong
  const latestOrder = async (id) => {
    await settled(id);
    return ordersRef.current.find((o) => o.id === id);
  };

  // Mở thêm tab hóa đơn mới; đủ MAX_ORDERS tab thì trả về thông báo
  function addOrder() {
    if (orders.length >= MAX_ORDERS) return `Chỉ mở được tối đa ${MAX_ORDERS} hóa đơn cùng lúc. Vui lòng thanh toán hoặc đóng bớt hóa đơn.`;
    const used = orders.map((o) => Number(o.label.match(/\d+/)?.[0] ?? 0));
    let next = 1;
    while (used.includes(next)) next++;
    const id = Date.now();
    setOrders((prev) => [...prev, blankOrder(id, `Hóa đơn ${next}`)]);
    setActiveOrderId(id);
    return '';
  }

  // Đóng một tab; chưa thanh toán thì trả hàng về kho
  async function removeOrder(id) {
    const order = ordersRef.current.find((o) => o.id === id);
    if (order && !order.paid && !order.transfer) {
      await settled(id);
      await salesApi.releaseDraft(order.draftKey);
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

  // Xóa hết giỏ của tab đang mở (giảm giá và tiền khách đưa cũng được bỏ theo)
  const clearActiveOrder = () => holdCart(activeOrder.id, () => []);

  // Gia hạn giữ hàng cho giỏ đang soạn
  const keepHolding = (id) =>
    holdCart(id, (current) => current, { force: true }).catch((err) => {
      updateOrder(id, { heldAt: Date.now() });
      refreshPrices(id, false);
      throw err;
    });

  // Lưu thông tin chuyển khoản (mã QR) của tab
  const setTransfer = (id, transfer) => updateOrder(id, (o) => ({ ...o, transfer, heldAt: o.transfer ? o.heldAt : Date.now() }));

  // Gia hạn giữ hàng cho đơn đang chờ chuyển khoản
  const keepTransfer = async (id) => {
    const order = ordersRef.current.find((o) => o.id === id);
    const sale = await salesApi.keepTransfer(order.transfer.orderId);
    if (sale.orderStatus === 'AWAITING_PAYMENT') updateOrder(id, { heldAt: Date.now() });
    return sale;
  };

  // Mở lại tab để sửa sau khi hủy chuyển khoản
  const reopenOrder = (id) => updateOrder(id, { transfer: null, requestId: newRequestId() });

  // Gửi yêu cầu thanh toán
  const checkout = (order, paymentMethod) => {
    const totals = saleTotals(order);
    return salesApi.create({
      requestId: order.requestId,
      draftKey: order.draftKey,
      items: toItems(order.cart),
      discountAmount: totals.discount,
      paymentMethod,
      expectedSubtotal: totals.subtotal
    });
  };

  // Hủy chuyển khoản; keepItems = true thì giữ lại hàng trong giỏ
  const cancelTransfer = async (tabId, orderId, keepItems = true) => {
    const draftKey = keepItems ? ordersRef.current.find((o) => o.id === tabId)?.draftKey : null;
    const sale = await salesApi.cancel(orderId, draftKey);
    if (keepItems && !isPaid(sale)) await holdCart(tabId, (cart) => cart, { force: true }).catch(() => {});
    return sale;
  };

  // Tạo link payOS, lấy tài khoản nhận tiền để vẽ QR
  const transferAccount = (orderId) => ordersApi.createPayOSLink(orderId);

  // Giả lập khách đã chuyển khoản thành công, trả về đơn sau khi chốt
  const simulatePaid = (orderId) => salesApi.simulatePaid(orderId);

  // Đánh dấu tab đã thanh toán để hiện hóa đơn
  const markPaid = (id, sale, received = Number(sale.totalAmount)) => updateOrder(id, { transfer: null, paid: { sale, received } });

  // Xóa một dòng khỏi giỏ
  const removeLine = (key) => setCart((current) => current.filter((line) => line.key !== key));

  // Đổi số lượng một dòng; vượt số bán được thì giữ nguyên số cũ và trả về thông báo lỗi
  async function setLineQuantity(line, qty) {
    if (qty <= 0) {
      await removeLine(line.key);
      return '';
    }
    const max = Math.max(1, line.stock ?? qty);
    if (qty > max) return `${lineLabel(line)} chỉ có ${max} sản phẩm có thể bán.`;
    if (qty !== line.quantity) {
      await setCart((current) => current.map((item) => (item.key === line.key ? { ...item, quantity: qty } : item)));
    }
    return '';
  }

  const prefetched = useRef(new Map());
  // Tải thông tin dòng hàng theo mã vạch (nhớ tạm 15 giây)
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

  // Tải trước dòng hàng khi người bán đang chọn trong ô tìm kiếm
  const prefetchLine = useCallback((code, productId) => loadLine(code, productId).catch(() => {}), [loadLine]);

  // Thêm sản phẩm vừa quét vào giỏ
  async function addScanned(code) {
    const line = await loadLine(code);
    await setCart((cart) => {
      const inThis = cart.find((item) => item.key === line.key)?.quantity ?? 0;
      // Không còn hàng trống để giữ thêm: báo số tối đa hóa đơn này bán được
      if (line.stock <= 0) throw new Error(`${lineLabel(line)} chỉ có ${inThis} sản phẩm có thể bán.`);
      const result = addScannedLine(cart, { ...line, stock: line.stock + inThis });
      if (result.error) throw new Error(result.error);
      return result.cart;
    });
    prefetched.current.delete(code);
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
    keepHolding,
    keepTransfer,
    setTransfer,
    reopenOrder,
    checkout,
    cancelTransfer,
    transferAccount,
    simulatePaid,
    markPaid,
    removeLine,
    setLineQuantity,
    addScanned,
    prefetchLine,
    refreshPrices
  };
}

// Tab đầu tiên quá 15 phút không thao tác (để hiện popup giữ hàng)
export function useIdleOrder(orders) {
  const [now, setNow] = useState(() => Date.now());

  useEffect(() => {
    const timer = setInterval(() => setNow(Date.now()), 15 * 1000);
    return () => clearInterval(timer);
  }, []);

  return orders.find((o) => o.cart.length && !o.paid && o.heldAt && now - o.heldAt >= HOLD_IDLE_MS) ?? null;
}

// Theo dõi các đơn chờ chuyển khoản: báo khi khách đã trả hoặc đơn đã bị hủy do quá hạn
export function useTransferWatcher(orders, onPaid, onExpired) {
  const latest = useRef({ orders, onPaid, onExpired });
  const handled = useRef(new Set());
  const watching = orders.some((o) => o.transfer);

  useEffect(() => {
    latest.current = { orders, onPaid, onExpired };
  });

  useEffect(() => {
    if (!watching) return undefined;
    const check = async (tabId, orderId) => {
      const { paid } = await ordersApi.checkPayOSStatus(orderId);
      if (handled.current.has(orderId)) return;
      if (paid) {
        handled.current.add(orderId);
        latest.current.onPaid(tabId, await salesApi.detail(orderId));
        return;
      }
      const order = latest.current.orders.find((o) => o.id === tabId);
      if (!order?.heldAt || Date.now() - order.heldAt < HOLD_IDLE_MS) return;
      const sale = await salesApi.detail(orderId);
      if (sale.orderStatus !== 'CANCELLED' || handled.current.has(orderId)) return;
      handled.current.add(orderId);
      latest.current.onExpired(tabId);
    };
    const timer = setInterval(
      () => latest.current.orders.filter((o) => o.transfer).forEach((o) => check(o.id, o.transfer.orderId).catch(() => {})),
      TRANSFER_POLL_MS
    );
    return () => clearInterval(timer);
  }, [watching]);
}

// Chi tiết một hóa đơn
export function useSale(orderId) {
  return useSWR(orderId ? ['in-store-sale', orderId] : null, () => salesApi.detail(orderId));
}

// Danh sách người bán cho bộ lọc
export function useSellers() {
  const { data } = useSWR('in-store-sellers', salesApi.sellers, { revalidateOnFocus: false });
  return data ?? [];
}

// Một trang lịch sử hóa đơn theo bộ lọc
export function useSalesHistory(params, enabled = true) {
  return useSWR(enabled ? ['in-store-sales', JSON.stringify(params)] : null, () => salesApi.list(params), {
    keepPreviousData: true,
    revalidateOnFocus: false
  });
}

// Tổng tiền mặt / chuyển khoản theo khoảng ngày
export function usePaymentSummary(from, to) {
  return useSWR(['in-store-payment-summary', from, to], () => salesApi.paymentSummary({ from, to }), { keepPreviousData: true });
}

// Thông tin sản phẩm và giá bán các biến thể (cho popup thông tin)
export function useProductInfo(line) {
  const [data, setData] = useState(null);
  const [salePrices, setSalePrices] = useState({});
  const [error, setError] = useState('');

  useEffect(() => {
    if (!line) return undefined;
    let active = true;
    setData(null);
    setSalePrices({});
    setError('');
    getProductById(line.productId)
      .then((res) => active && setData(res))
      .catch((err) => active && setError(err.message || CONNECTION_ERROR));
    variantSalesOf(line.productId).then((res) => active && setSalePrices(res));
    return () => {
      active = false;
    };
  }, [line]);

  return { data, salePrices, error };
}

// Tồn kho, vị trí kệ và hàng đang giữ của một biến thể
export function useVariantStock(detailId) {
  const [stock, setStock] = useState(null);

  useEffect(() => {
    if (!detailId) return undefined;
    let active = true;
    setStock(null);
    salesApi
      .variantInventory(detailId)
      .then((res) => active && setStock(res))
      .catch(() => active && setStock({}));
    return () => {
      active = false;
    };
  }, [detailId]);

  return stock;
}
