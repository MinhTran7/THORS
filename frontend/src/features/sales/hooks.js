import { useCallback, useEffect, useRef, useState } from 'react';
import useSWR from 'swr';
import { getProductById, getProducts } from 'services/productService';
import { ordersApi } from 'features/order/api';
import { getImageColors, imagesForColor } from 'features/product/productDescription';
import { scanToCartLine } from 'features/warehouse/scanToCart';
import { salesApi } from './api';
import { CONNECTION_ERROR, HOLD_MS, HOLD_WARN_MS, KEEP_MS, MAX_ORDERS, TRANSFER_POLL_MS } from './constants';
import { isActive, lineLabel, newRequestId, normalizeCode, saleTotals } from './utils';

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

// Đọc các tab đã lưu trong trình duyệt (giữ nguyên hạn giữ hàng cũ, không gia hạn); tab quá 24 giờ thì bỏ và trả lại hàng
function loadSaved(key) {
  try {
    const saved = JSON.parse(localStorage.getItem(key));
    const fresh = (o) => Date.now() - o.createdAt < KEEP_MS;
    // Bản lưu cũ chỉ có heldAt (lúc giữ hàng) thì đổi sang hạn giữ
    const holdUntilOf = (o) => o.holdUntil ?? (o.heldAt ? o.heldAt + HOLD_MS : 0);
    const orders = saved.orders
      .filter(fresh)
      .map(({ heldAt, ...o }) => ({ ...o, draftKey: o.draftKey || newRequestId(), holdUntil: holdUntilOf({ ...o, heldAt }) }));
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

// Thêm 1 chiếc vào giỏ: có dòng đó rồi thì tăng số lượng, chưa có thì thêm dòng mới
const addOne = (cart, line) =>
  cart.some((item) => item.key === line.key)
    ? cart.map((item) =>
        item.key === line.key ? { ...item, quantity: item.quantity + 1, stock: Math.max(item.stock ?? 0, item.quantity + 1) } : item
      )
    : [...cart, line];

// Đổi số lượng một dòng (0 = xóa dòng); giỏ không có gì thay đổi thì trả lại đúng giỏ cũ để khỏi gọi server
const withQuantity = (cart, key, quantity) => {
  const line = cart.find((item) => item.key === key);
  if (!line || line.quantity === quantity) return cart;
  return quantity > 0 ? cart.map((item) => (item === line ? { ...item, quantity } : item)) : cart.filter((item) => item !== line);
};

// Đổi một mã trong danh sách đã tải sẵn thành dòng hàng của giỏ (giá và tồn chính xác do server trả về khi giữ hàng)
const lineOfCode = (entry) => ({
  key: `${entry.productId}-${entry.variantId}`,
  productId: entry.productId,
  variantId: entry.variantId,
  name: entry.productName || 'Sản phẩm',
  image: entry.image,
  size: entry.size ?? '',
  color: entry.color ?? '',
  originalPrice: Number(entry.originalPrice),
  price: Number(entry.price),
  stock: entry.stock,
  quantity: 1
});

// Câu báo các dòng bị giảm / bị bỏ khi giữ lại hàng theo số còn bán được (không có dòng nào thì rỗng)
export const trimNote = (trimmed) =>
  trimmed
    .map(({ line, kept }) =>
      kept > 0 ? `${lineLabel(line)} chỉ còn ${kept}, đã giảm về ${kept}` : `${lineLabel(line)} đã hết hàng, đã xóa khỏi hóa đơn`
    )
    .join('; ');

// Ảnh của sản phẩm đúng với màu biến thể
const colorImageOf = (product, color) => {
  const imageColors = getImageColors(product.description);
  return imagesForColor([product.primaryImageUrl, ...Object.keys(imageColors)], imageColors, color)[0] || '';
};

// Danh sách mã đã tải lần trước: quay lại trang bán hàng là dùng được ngay, danh sách mới tải ở nền
let lastCodes = [];

// Danh sách mã vạch của các sản phẩm đang bán (cho ô tìm kiếm)
export function useSaleCodes() {
  const [codes, setCodes] = useState(lastCodes);

  const reload = useCallback(
    () =>
      Promise.all([getProducts(), salesApi.variantBarcodes(), salesApi.salePrices().catch(() => ({}))]).then(
        ([products, variants, prices]) => {
          const selling = new Map(products.filter(isActive).map((p) => [Number(p.productId), p]));
          lastCodes = variants
            .filter((v) => selling.has(v.productId))
            .map((v) => ({
              code: normalizeCode(v.barcode),
              variantId: v.detailId,
              productId: v.productId,
              productName: v.productName,
              color: v.color,
              size: v.size,
              // Tồn kho thật (chưa trừ hàng đang giữ); thiếu hàng thì báo khi thêm vào hóa đơn
              stock: Math.max(0, v.stockQuantity),
              // Giá sau khuyến mãi đang chạy và giá gốc (để hiện trong ô tìm kiếm); giá chốt vẫn lấy lại khi thêm vào hóa đơn
              price: prices[v.detailId]?.price ?? v.price ?? null,
              originalPrice: prices[v.detailId]?.originalPrice ?? v.price ?? null,
              image: colorImageOf(selling.get(v.productId), v.color)
            }));
          setCodes(lastCodes);
        }
      ),
    []
  );

  return { codes, reload };
}

// Quản lý các tab hóa đơn ở trang bán hàng: giỏ hàng, giữ hàng, thanh toán
export function usePosOrders(accountId, codes) {
  const storageKey = `pos-orders-${accountId}`;
  const [saved] = useState(() => loadSaved(storageKey));
  const [orders, setOrders] = useState(() => (saved?.orders.length ? saved.orders : [blankOrder(1, 'Hóa đơn 1')]));
  const [activeOrderId, setActiveOrderId] = useState(() => (saved?.orders.length ? saved.activeOrderId : 1));
  const ordersRef = useRef(orders);
  ordersRef.current = orders;
  // Các thay đổi giỏ đã hiện trên màn hình nhưng server chưa giữ hàng xong: [{ id, tabId, change }] (không lưu vào trình duyệt)
  const [pending, setPending] = useState([]);
  const pendingId = useRef(0);
  const failedEdits = useRef(new Map());
  const latestEdits = useRef(new Map());
  const dropPending = (id) => setPending((prev) => (prev.some((p) => p.id === id) ? prev.filter((p) => p.id !== id) : prev));
  const codesRef = useRef(codes);
  codesRef.current = codes;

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

  // Đổi giỏ hàng của tab rồi báo server giữ hàng, lưu hạn giữ server trả về (các lần gọi chạy lần lượt).
  // fit = true: giữ theo số còn bán được; trả về các dòng bị giảm / bị bỏ [{ line, kept }].
  // editId: id thay đổi đang hiện tạm, bỏ cùng lúc với cập nhật giỏ để số lượng không bị nháy
  const holdCart = useCallback(
    (tabId, change, { force = false, fit = false, editId = null } = {}) => {
      const run = settled(tabId).then(async () => {
        const order = ordersRef.current.find((o) => o.id === tabId);
        if (!order) return [];
        const next = change(order.cart);
        if (next === order.cart && !force) return [];
        const { orderNumber, lines, holdSeconds } = await salesApi.holdDraft(order.draftKey, toItems(next), fit);
        const held = new Map(lines.map((l) => [l.detailId, l]));
        const trimmed = fit
          ? next
              .filter((line) => (held.get(line.variantId)?.quantity ?? 0) < line.quantity)
              .map((line) => ({ line, kept: held.get(line.variantId)?.quantity ?? 0 }))
          : [];
        const cart = next
          .filter((line) => !fit || held.has(line.variantId))
          .map((line) => {
            const h = held.get(line.variantId);
            if (!h) return line;
            // Giá mới nhất server vừa tính khi giữ hàng
            const prices = { price: Number(h.price ?? line.price), originalPrice: Number(h.originalPrice ?? line.originalPrice) };
            return { ...line, ...prices, quantity: fit ? h.quantity : line.quantity, stock: h.max };
          });
        // Giỏ trống thì bỏ luôn giảm giá và tiền khách đưa
        const holdUntil = cart.length ? Date.now() + Number(holdSeconds || 0) * 1000 : 0;
        const patch = { cart, draftNumber: orderNumber, holdUntil, ...(cart.length ? {} : EMPTY_PAYMENT) };
        // Số còn trống (chưa ai giữ) của từng món: các tab khác cùng món bán được tối đa số đang có + số trống,
        // để bấm + ở tab khác biết ngay là hết hàng thay vì hiện số mới rồi bị server trả về
        const free = new Map(lines.map((l) => [l.detailId, Math.max(0, l.max - l.quantity)]));
        const update = (o) =>
          o.id === tabId
            ? { ...o, ...patch }
            : o.cart.some((line) => free.has(line.variantId))
              ? { ...o, cart: o.cart.map((line) => (free.has(line.variantId) ? { ...line, stock: line.quantity + free.get(line.variantId) } : line)) }
              : o;
        ordersRef.current = ordersRef.current.map(update);
        setOrders((prev) => prev.map(update));
        if (editId != null) dropPending(editId);
        return trimmed;
      });
      queues.current.set(tabId, run);
      return run;
    },
    [settled]
  );

  // Mở lại trang: trả hàng của tab quá 24 giờ; các tab còn giỏ chỉ cập nhật giá và số còn bán được,
  // không gia hạn giữ hàng (đã hết hạn thì popup giữ hàng tự hiện)
  useEffect(() => {
    saved?.dropped.forEach((key) => salesApi.releaseDraft(key).catch(() => {}));
    saved?.orders.filter((o) => o.cart.length && !o.transfer && !o.paid).forEach((o) => refreshPrices(o.id, Date.now() < o.holdUntil));
  }, [saved, refreshPrices]);

  // Tự lưu các tab mỗi khi thay đổi
  useEffect(() => {
    saveOrders(storageKey, { orders, activeOrderId });
  }, [storageKey, orders, activeOrderId]);

  // Giỏ đang hiện = giỏ đã giữ hàng + các thay đổi còn chờ server
  const heldOrder = orders.find((o) => o.id === activeOrderId) || orders[0];
  const waiting = pending.filter((p) => p.tabId === heldOrder.id);
  const activeOrder = waiting.length ? { ...heldOrder, cart: waiting.reduce((lines, p) => p.change(lines), heldOrder.cart) } : heldOrder;
  const cart = activeOrder.cart;

  // Sửa thông tin một tab
  const updateOrder = (id, patchOrFn) =>
    setOrders((prev) => prev.map((o) => (o.id !== id ? o : typeof patchOrFn === 'function' ? patchOrFn(o) : { ...o, ...patchOrFn })));
  // Sửa thông tin tab đang mở
  const updateActiveOrder = (patchOrFn) => updateOrder(activeOrder.id, patchOrFn);

  // Đổi giỏ của tab đang mở: hiện ngay trên màn hình rồi giữ hàng ở nền; server không giữ được thì trả giỏ về như cũ và ném lỗi.
  // lineKey: dòng được đặt số lượng mới; bấm +/- liên tiếp thì chỉ gửi lần cuối của dòng đó
  async function editCart(change, lineKey = null) {
    const tabId = activeOrder.id;
    const id = ++pendingId.current;
    const editKey = `${tabId}|${lineKey}`;
    if (lineKey) latestEdits.current.set(editKey, id);
    const replaced = () => lineKey && latestEdits.current.get(editKey) !== id;
    setPending((prev) => [...prev, { id, tabId, change }]);
    try {
      await holdCart(tabId, (current) => (replaced() ? current : change(current)), { editId: id });
    } catch (err) {
      failedEdits.current.set(tabId, failedEditsOf(tabId) + 1);
      throw err;
    } finally {
      dropPending(id);
    }
  }

  // Lấy tab sau khi các thao tác giữ hàng đã xong
  const latestOrder = async (id) => {
    await settled(id);
    return ordersRef.current.find((o) => o.id === id);
  };

  // Số lần đổi giỏ thất bại của tab (để biết giỏ có bị trả về như cũ trong lúc chờ thanh toán không)
  const failedEditsOf = (id) => failedEdits.current.get(id) ?? 0;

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

  // Đóng một tab: tab biến mất ngay, chưa thanh toán thì trả hàng về kho ở nền
  // (trả không được thì server tự trả sau 20 phút)
  async function removeOrder(id) {
    const order = ordersRef.current.find((o) => o.id === id);
    const fresh = blankOrder(Date.now(), 'Hóa đơn 1');
    const rest = ordersRef.current.filter((o) => o.id !== id);
    // Bỏ tab khỏi danh sách trước, để các lượt giữ hàng còn xếp hàng của tab này tự dừng
    ordersRef.current = rest;
    setOrders((prev) => {
      const left = prev.filter((o) => o.id !== id);
      return left.length ? left : [fresh];
    });
    setActiveOrderId((cur) => (cur !== id ? cur : (rest[rest.length - 1]?.id ?? fresh.id)));
    await settled(id);
    queues.current.delete(id);
    if (order && !order.paid && !order.transfer) await salesApi.releaseDraft(order.draftKey);
  }

  // Xóa hết giỏ của tab đang mở (giảm giá và tiền khách đưa cũng được bỏ theo)
  const clearActiveOrder = () => editCart((current) => (current.length ? [] : current));

  // Gia hạn giữ hàng cho giỏ đang soạn theo số còn bán được; trả về câu báo các dòng bị giảm / bị bỏ (rỗng nếu đủ hàng)
  const keepHolding = (id) => holdCart(id, (current) => current, { force: true, fit: true }).then(trimNote);

  // Lưu thông tin chuyển khoản (mã QR) của tab; lần đầu tạo QR thì hạn giữ là 20 phút như server
  const setTransfer = (id, transfer) =>
    updateOrder(id, (o) => ({ ...o, transfer, holdUntil: o.transfer ? o.holdUntil : Date.now() + HOLD_MS }));

  // Gia hạn giữ hàng cho đơn đang chờ chuyển khoản (server gia hạn thêm 20 phút)
  const keepTransfer = async (id) => {
    const order = ordersRef.current.find((o) => o.id === id);
    const sale = await salesApi.keepTransfer(order.transfer.orderId);
    if (sale.orderStatus === 'AWAITING_PAYMENT') updateOrder(id, { holdUntil: Date.now() + HOLD_MS });
    return sale;
  };

  // Mở lại tab để sửa sau khi hủy chuyển khoản
  const reopenOrder = (id) => updateOrder(id, { transfer: null, requestId: newRequestId() });

  // Đơn chuyển khoản bị hủy do quá hạn: mở lại tab rồi giữ lại hàng theo số còn bán được.
  // Trong lúc đang giữ thì không hiện popup; giữ không được thì để hết hạn để popup hiện cho người bán thử lại
  const reopenAndHold = async (id) => {
    updateOrder(id, { transfer: null, requestId: newRequestId(), holdUntil: Date.now() + HOLD_MS });
    try {
      return await keepHolding(id);
    } catch (err) {
      updateOrder(id, { holdUntil: Date.now() });
      throw err;
    }
  };

  // Gửi yêu cầu thanh toán. Trong lúc chờ không hiện popup giữ hàng (server sẽ bỏ hóa đơn chờ và
  // giữ hàng bằng đơn mới 20 phút); lỗi thì trả lại hạn giữ cũ vì hóa đơn chờ vẫn còn nguyên
  const checkout = async (order, paymentMethod) => {
    const totals = saleTotals(order);
    updateOrder(order.id, { holdUntil: Date.now() + HOLD_MS });
    try {
      return await salesApi.create({
        requestId: order.requestId,
        draftKey: order.draftKey,
        items: toItems(order.cart),
        discountAmount: totals.discount,
        paymentMethod,
        expectedSubtotal: totals.subtotal
      });
    } catch (err) {
      updateOrder(order.id, { holdUntil: order.holdUntil });
      throw err;
    }
  };

  // Hủy chuyển khoản; keepItems = true thì server giữ luôn hàng lại cho giỏ của tab
  const cancelTransfer = (tabId, orderId, keepItems = true) =>
    salesApi.cancel(orderId, keepItems ? ordersRef.current.find((o) => o.id === tabId)?.draftKey : null);

  // Tạo link payOS, lấy tài khoản nhận tiền để vẽ QR
  const transferAccount = (orderId) => ordersApi.createPayOSLink(orderId);

  // Giả lập khách đã chuyển khoản thành công, trả về đơn sau khi chốt
  const simulatePaid = (orderId) => salesApi.simulatePaid(orderId);

  // Đánh dấu tab đã thanh toán để hiện hóa đơn
  const markPaid = (id, sale, received = Number(sale.totalAmount)) => updateOrder(id, { transfer: null, paid: { sale, received } });

  // Xóa một dòng khỏi giỏ
  const removeLine = (key) => editCart((current) => withQuantity(current, key, 0), key);

  // Đổi số lượng một dòng; vượt số bán được thì giữ nguyên số cũ và trả về thông báo lỗi
  async function setLineQuantity(line, qty) {
    if (qty <= 0) {
      await removeLine(line.key);
      return '';
    }
    const max = Math.max(1, line.stock ?? qty);
    if (qty > max) {
      // Số bán được đã nhớ có thể cũ (hóa đơn khác vừa trả bớt hàng): hỏi server, server còn đủ thì giữ thêm
      try {
        await holdCart(activeOrder.id, (current) => withQuantity(current, line.key, qty));
        return '';
      } catch (err) {
        return err?.message || `${lineLabel(line)} chỉ có ${max} sản phẩm có thể bán.`;
      }
    }
    if (qty !== line.quantity) await editCart((current) => withQuantity(current, line.key, qty), line.key);
    return '';
  }

  // Hỏi server thông tin dòng hàng theo mã vạch (mã chưa có trong danh sách đã tải, hoặc danh sách báo hết hàng / chưa có giá)
  async function loadLine(code) {
    const line = await scanToCartLine(code);
    const sale = (await variantSalesOf(line.productId))[line.variantId];
    const image = codesRef.current?.find((entry) => entry.code === normalizeCode(code))?.image || line.image;
    return { ...line, image, originalPrice: line.price, price: Number(sale?.price ?? line.price), stock: sale?.available ?? line.stock };
  }

  // Thêm sản phẩm vừa quét vào giỏ. Mã có sẵn trong danh sách thì hiện ngay rồi giữ hàng ở nền: server không giữ được
  // thì rút món đó lại và gọi onFailed(err). Mã khác thì chờ server; lỗi thì ném ra.
  // Trả về true nếu đã giữ hàng xong, false nếu còn đang giữ ở nền
  async function addScanned(code, onFailed) {
    const tabId = activeOrder.id;
    const entry = codesRef.current.find((item) => item.code === normalizeCode(code));
    if (entry && entry.price != null && entry.stock > 0) {
      const line = lineOfCode(entry);
      const inCart = activeOrder.cart.find((item) => item.key === line.key);
      // Hóa đơn đã có đủ số bán được đã nhớ: hỏi server trước, không hiện số mới rồi bị trả về
      if (inCart && inCart.quantity >= (inCart.stock ?? Infinity)) {
        await holdCart(tabId, (current) => addOne(current, line));
        return true;
      }
      editCart((current) => addOne(current, line)).catch(onFailed);
      return false;
    }
    const line = await loadLine(code);
    await holdCart(tabId, (current) => {
      const inThis = current.find((item) => item.key === line.key)?.quantity ?? 0;
      // Không còn hàng trống để giữ thêm: báo số tối đa hóa đơn này bán được
      if (line.stock <= 0) throw new Error(`${lineLabel(line)} chỉ có ${inThis} sản phẩm có thể bán.`);
      return addOne(current, line);
    });
    return true;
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
    reopenAndHold,
    checkout,
    cancelTransfer,
    transferAccount,
    simulatePaid,
    markPaid,
    removeLine,
    setLineQuantity,
    addScanned,
    failedEditsOf,
    refreshPrices
  };
}

// Tab đầu tiên còn dưới 5 phút giữ hàng hoặc đã hết hạn (để hiện popup giữ hàng)
export function useIdleOrder(orders) {
  const [now, setNow] = useState(() => Date.now());

  useEffect(() => {
    const timer = setInterval(() => setNow(Date.now()), 15 * 1000);
    return () => clearInterval(timer);
  }, []);

  return orders.find((o) => o.cart.length && !o.paid && o.holdUntil && now >= o.holdUntil - HOLD_WARN_MS) ?? null;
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
      // Chưa tới hạn giữ hàng thì server chưa hủy đơn, chưa cần hỏi
      const order = latest.current.orders.find((o) => o.id === tabId);
      if (!order?.holdUntil || Date.now() < order.holdUntil) return;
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
