import { useCallback, useEffect, useRef, useState } from 'react';
import useSWR from 'swr';
import { getProductById, getProducts } from 'services/productService';
import { ordersApi } from 'features/order/api';
import { getImageColors, imagesForColor } from 'features/product/productDescription';
import { scanToCartLine } from 'features/warehouse/scanToCart';
import { salesApi } from './api';
import { CHECKING_OUT, CONNECTION_ERROR, HOLD_MS, HOLD_WARN_MS, KEEP_MS, MAX_ORDERS, STOCK_POLL_MS, TRANSFER_POLL_MS } from './constants';
import { isActive, lineLabel, newRequestId, normalizeCode, saleTotals } from './utils';

// Giá bán và số còn bán được của các biến thể một sản phẩm (lỗi thì trả rỗng)
const variantSalesOf = (productId) => salesApi.variantSales(productId).catch(() => ({}));

// Giảm giá và tiền khách đưa của hóa đơn trống
const EMPTY_PAYMENT = { discount: '', discountType: 'amount', customerPaid: '' };

// Tạo một tab hóa đơn trống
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

// Mỗi tab trình duyệt lưu hóa đơn vào một ngăn riêng (mở 2 tab không ghi đè nhau).
// Tab đang mở giữ "quyền" ngăn bằng dấu còn sống, làm mới mỗi 5 giây; đóng / tải lại tab thì bỏ dấu.
// Tải lại tab: lấy lại đúng ngăn cũ (nhớ trong sessionStorage). Tab mới: nhận ngăn của tab đã đóng còn hóa đơn, không có thì tạo ngăn mới
const PAGE_ID = newRequestId();
const LEASE_MS = 15 * 1000;
const aliveKey = (slot) => `${slot}|alive`;
// Ngăn đang được tab khác (đang mở) dùng
const takenByOther = (slot) => {
  const [owner, at] = String(localStorage.getItem(aliveKey(slot)) ?? '').split('@');
  return owner !== PAGE_ID && Date.now() - Number(at || 0) < LEASE_MS;
};
const markAlive = (slot) => localStorage.setItem(aliveKey(slot), `${PAGE_ID}@${Date.now()}`);
// Ngăn có hóa đơn còn hàng / chờ chuyển khoản không (ngăn trống của tab đã đóng thì dọn đi)
const hasWork = (slot) => {
  try {
    return JSON.parse(localStorage.getItem(slot))?.orders?.some((o) => o.cart?.length || o.transfer) ?? false;
  } catch {
    return false;
  }
};

function claimSlot(accountId) {
  const legacy = `pos-orders-${accountId}`;
  const prefix = `${legacy}:`;
  const sessionKey = `pos-slot-${accountId}`;
  try {
    const mine = sessionStorage.getItem(sessionKey);
    let slot = mine && !takenByOther(mine) ? mine : null;
    const others = Object.keys(localStorage).filter((k) => k.startsWith(prefix) && !k.endsWith('|alive') && k !== slot && !takenByOther(k));
    if (!slot) slot = others.find(hasWork) ?? prefix + newRequestId();
    // Bản lưu kiểu cũ (một ngăn chung) thì chuyển sang ngăn này
    if (localStorage.getItem(legacy) != null) {
      if (localStorage.getItem(slot) == null) localStorage.setItem(slot, localStorage.getItem(legacy));
      localStorage.removeItem(legacy);
    }
    others.filter((k) => k !== slot && !hasWork(k)).forEach((k) => {
      localStorage.removeItem(k);
      localStorage.removeItem(aliveKey(k));
    });
    markAlive(slot);
    sessionStorage.setItem(sessionKey, slot);
    return slot;
  } catch {
    return legacy;
  }
}

// Đặt lại số bán được (stock) cho các dòng của mọi tab trừ tab skipId; stockOf(line) trả undefined thì giữ nguyên dòng
const withStock = (orders, skipId, stockOf) =>
  orders.map((o) =>
    o.id === skipId || !o.cart.some((l) => stockOf(l) !== undefined)
      ? o
      : { ...o, cart: o.cart.map((l) => (stockOf(l) === undefined ? l : { ...l, stock: stockOf(l) })) }
  );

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
const trimNote = (trimmed) =>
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

  // Tải lại danh sách từ server; trả về danh sách mới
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
              // Số còn bán được (tồn trừ hàng đang giữ và hàng lỗi); được cập nhật lại sau mỗi lần giữ hàng
              stock: Math.max(0, v.available ?? v.stockQuantity),
              // Giá sau khuyến mãi đang chạy và giá gốc (để hiện trong ô tìm kiếm); giá chốt vẫn lấy lại khi thêm vào hóa đơn
              price: prices[v.detailId]?.price ?? v.price ?? null,
              originalPrice: prices[v.detailId]?.originalPrice ?? v.price ?? null,
              image: colorImageOf(selling.get(v.productId), v.color)
            }));
          setCodes(lastCodes);
          return lastCodes;
        }
      ),
    []
  );

  // Đặt lại số còn bán được của các mã: stockOf(entry) trả số mới, undefined thì giữ nguyên
  const updateStock = useCallback((stockOf) => {
    const next = (list) => list.map((e) => (stockOf(e) === undefined ? e : { ...e, stock: Math.max(0, stockOf(e)) }));
    lastCodes = next(lastCodes);
    setCodes(next);
  }, []);

  return { codes, reload, updateStock };
}

// Quản lý các tab hóa đơn ở trang bán hàng: giỏ hàng, giữ hàng, thanh toán
const noop = () => {};

// updateCodeStock: hàm đặt lại số còn bán được trong danh sách mã (useSaleCodes().updateStock)
export function usePosOrders(accountId, codes, updateCodeStock = noop) {
  const [storageKey] = useState(() => claimSlot(accountId));
  const [saved] = useState(() => loadSaved(storageKey));
  const [orders, setOrders] = useState(() => (saved?.orders.length ? saved.orders : [blankOrder(1, 'Hóa đơn 1')]));
  const [activeOrderId, setActiveOrderId] = useState(() => (saved?.orders.length ? saved.activeOrderId : 1));
  const ordersRef = useRef(orders);
  ordersRef.current = orders;
  // Các thay đổi giỏ đã hiện trên màn hình nhưng server chưa giữ hàng xong: [{ id, tabId, change }] (không lưu vào trình duyệt)
  const [pending, setPending] = useState([]);
  // Bản đồng bộ của pending, cập nhật ngay lúc thêm / bỏ (không chờ vẽ lại màn hình), để 2 lần quét / bấm sát nhau
  // vẫn kiểm tra trên giỏ mới nhất
  const pendingRef = useRef(pending);
  const pendingId = useRef(0);
  const failedEdits = useRef(new Map());
  const latestEdits = useRef(new Map());
  const dropPending = (id) => {
    pendingRef.current = pendingRef.current.filter((p) => p.id !== id);
    setPending((prev) => (prev.some((p) => p.id === id) ? prev.filter((p) => p.id !== id) : prev));
  };
  // Giỏ mới nhất của tab (đã giữ + các thay đổi còn chờ server), đọc ngay không phụ thuộc lần vẽ màn hình
  const liveCart = (tabId) =>
    pendingRef.current
      .filter((p) => p.tabId === tabId)
      .reduce((lines, p) => p.change(lines), ordersRef.current.find((o) => o.id === tabId)?.cart ?? []);
  const codesRef = useRef(codes);
  codesRef.current = codes;
  // Số lượt giữ hàng đang chờ server của từng tab (tab đang chờ thì không ghi đè số bán được bằng số liệu tải định kỳ)
  const inflight = useRef(new Map());
  // Lúc nhận kết quả giữ hàng gần nhất: danh sách mã tải về trước mốc này đã cũ, không dùng để đồng bộ
  const lastHeldAt = useRef(0);
  // Số lượt giữ hàng đã xong (để biết số vừa hỏi server có bị lượt giữ hàng khác chen vào làm cũ không)
  const holdsDone = useRef(0);
  // Các tab đang thanh toán: khóa giỏ để không thêm / bớt hàng vào đơn đang chốt
  const closing = useRef(new Set());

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
        inflight.current.set(tabId, (inflight.current.get(tabId) ?? 0) + 1);
        let response;
        try {
          response = await salesApi.holdDraft(order.draftKey, toItems(next), fit);
        } finally {
          inflight.current.set(tabId, inflight.current.get(tabId) - 1);
          lastHeldAt.current = Date.now();
          holdsDone.current++;
        }
        const { orderNumber, lines, holdSeconds } = response;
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
        // Cập nhật số bán được của các tab khác cùng món, để báo hết hàng ngay mà không phải hỏi server:
        // món còn trong giỏ: số đang có + số còn trống (chưa ai giữ); món vừa bị xóa: cộng thêm số vừa trả lại
        const free = new Map(lines.map((l) => [l.detailId, Math.max(0, l.max - l.quantity)]));
        const released = new Map();
        order.cart.forEach((l) => !held.has(l.variantId) && released.set(l.variantId, (released.get(l.variantId) ?? 0) + l.quantity));
        const stockOf = (l) =>
          free.has(l.variantId)
            ? l.quantity + free.get(l.variantId)
            : released.has(l.variantId)
              ? (l.stock ?? l.quantity) + released.get(l.variantId)
              : undefined;
        const update = (list) => withStock(list.map((o) => (o.id === tabId ? { ...o, ...patch } : o)), tabId, stockOf);
        ordersRef.current = update(ordersRef.current);
        setOrders(update);
        // Danh sách mã (cho món chưa có trong giỏ): số còn trống mới nhất của các món vừa giữ / vừa trả
        updateCodeStock((e) =>
          free.has(e.variantId) ? free.get(e.variantId) : released.has(e.variantId) ? e.stock + released.get(e.variantId) : undefined
        );
        if (editId != null) dropPending(editId);
        return trimmed;
      });
      queues.current.set(tabId, run);
      return run;
    },
    [settled, updateCodeStock]
  );

  // Đặt số bán được của các dòng theo số còn trống server vừa trả (freeOf: mã biến thể -> số chưa ai giữ).
  // Bỏ qua tab đang chờ server, tab đã thanh toán / chờ chuyển khoản và tab đã hết hạn giữ hàng
  const applyFree = useCallback((freeOf) => {
    const now = Date.now();
    const sync = (o) =>
      o.paid ||
      o.transfer ||
      !o.cart.length ||
      (inflight.current.get(o.id) ?? 0) > 0 ||
      pendingRef.current.some((p) => p.tabId === o.id) ||
      !(o.holdUntil > now)
        ? o
        : { ...o, cart: o.cart.map((l) => (freeOf.has(l.variantId) ? { ...l, stock: freeOf.get(l.variantId) + l.quantity } : l)) };
    ordersRef.current = ordersRef.current.map(sync);
    setOrders((prev) => prev.map(sync));
  }, []);

  // Đồng bộ số bán được trong giỏ với danh sách mã vừa tải lại từ server (bắt thay đổi từ máy khác / đơn online).
  // requestedAt: lúc bắt đầu tải danh sách; có lần giữ hàng xong sau mốc đó thì danh sách đã cũ, bỏ qua
  const syncStock = useCallback(
    (list, requestedAt = Date.now()) => {
      if (lastHeldAt.current < requestedAt) applyFree(new Map(list.map((e) => [e.variantId, e.stock])));
    },
    [applyFree]
  );

  // Hỏi định kỳ số còn bán được của các món đang trong giỏ (một câu hỏi nhẹ), để quầy khác / đơn online vừa mua
  // thì bấm + báo hết ngay thay vì hiện số mới rồi bị server trả về. Chỉ hỏi khi trang đang hiện và giỏ có hàng
  useEffect(() => {
    let alive = true;
    let timer;
    const tick = async () => {
      const ids = [...new Set(ordersRef.current.filter((o) => !o.paid && !o.transfer).flatMap((o) => o.cart.map((l) => l.variantId)))];
      if (ids.length && document.visibilityState === 'visible') {
        const seq = holdsDone.current;
        try {
          const free = await salesApi.available(ids);
          // Có lượt giữ hàng xong trong lúc hỏi thì số này đã cũ
          if (alive && holdsDone.current === seq) {
            const freeOf = new Map(Object.entries(free).map(([id, n]) => [Number(id), Number(n)]));
            applyFree(freeOf);
            updateCodeStock((e) => freeOf.get(e.variantId));
          }
        } catch {
          // Mất mạng thì lần sau hỏi lại
        }
      }
      if (alive) timer = setTimeout(tick, STOCK_POLL_MS);
    };
    timer = setTimeout(tick, STOCK_POLL_MS);
    return () => {
      alive = false;
      clearTimeout(timer);
    };
  }, [applyFree, updateCodeStock]);

  // Giữ quyền ngăn lưu của tab này: làm mới dấu còn sống; đóng / tải lại tab hoặc rời trang thì bỏ dấu
  useEffect(() => {
    const touch = () => {
      try {
        markAlive(storageKey);
      } catch {
        // Trình duyệt chặn lưu trữ thì thôi
      }
    };
    const release = () => {
      try {
        localStorage.removeItem(aliveKey(storageKey));
      } catch {
        // Trình duyệt chặn lưu trữ thì thôi
      }
    };
    touch();
    const timer = setInterval(touch, 5000);
    window.addEventListener('pagehide', release);
    return () => {
      clearInterval(timer);
      window.removeEventListener('pagehide', release);
      release();
    };
  }, [storageKey]);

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
    if (closing.current.has(tabId)) throw new Error(CHECKING_OUT);
    const id = ++pendingId.current;
    const editKey = `${tabId}|${lineKey}`;
    if (lineKey) latestEdits.current.set(editKey, id);
    const replaced = () => lineKey && latestEdits.current.get(editKey) !== id;
    const entry = { id, tabId, change };
    pendingRef.current = [...pendingRef.current, entry];
    setPending((prev) => [...prev, entry]);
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
    if (order && !order.paid && !order.transfer) {
      await salesApi.releaseDraft(order.draftKey);
      // Hàng của tab vừa đóng đã trả lại: các tab khác cùng món bán được thêm chừng đó
      const back = new Map();
      order.cart.forEach((l) => back.set(l.variantId, (back.get(l.variantId) ?? 0) + l.quantity));
      const stockOf = (l) => (back.has(l.variantId) ? (l.stock ?? l.quantity) + back.get(l.variantId) : undefined);
      ordersRef.current = withStock(ordersRef.current, id, stockOf);
      setOrders((prev) => withStock(prev, id, stockOf));
      updateCodeStock((e) => (back.has(e.variantId) ? e.stock + back.get(e.variantId) : undefined));
    }
  }

  // Hỏi lại server số còn bán được của một món (chỉ hỏi, không giữ thêm hàng) rồi cập nhật cho mọi tab có món đó.
  // Chờ các lượt giữ hàng đang chạy xong rồi mới hỏi, để số server trả về khớp với giỏ đang có; trong lúc hỏi mà có
  // lượt giữ hàng khác xong / còn thay đổi chờ server thì số đó đã cũ, bỏ qua. Trả về số còn trống (chưa ai giữ), null nếu bỏ qua
  async function recheckStock(line) {
    await Promise.all(ordersRef.current.map((o) => settled(o.id)));
    const seq = holdsDone.current;
    return variantSalesOf(line.productId).then((sales) => {
      const sale = sales[line.variantId];
      if (!sale || holdsDone.current !== seq || pendingRef.current.length) return null;
      const free = Math.max(0, Number(sale.available));
      const stockOf = (l) => (l.variantId === line.variantId ? free + l.quantity : undefined);
      ordersRef.current = withStock(ordersRef.current, null, stockOf);
      setOrders((prev) => withStock(prev, null, stockOf));
      updateCodeStock((e) => (e.variantId === line.variantId ? free : undefined));
      return free;
    });
  }

  // Số đã nhớ báo hết nên đã báo lỗi ngay; hỏi lại server ở nền, nếu thật ra còn đủ need() chiếc (máy khác vừa nhập /
  // vừa trả hàng) thì tự làm tiếp thao tác đó rồi gọi onDone (để tắt thông báo), không bắt người bán bấm lại.
  // need() tính lúc có kết quả, theo số server đã giữ thật cho giỏ
  // Tab đã thanh toán / đang thanh toán / chờ chuyển khoản / đã đóng thì thôi, không sửa giỏ nữa
  function retryWhenFree(line, need, action, { onDone = noop, onFailed = noop } = {}) {
    const tabId = activeOrder.id;
    recheckStock(line).then((free) => {
      const order = ordersRef.current.find((o) => o.id === tabId);
      if (!order || order.paid || order.transfer || closing.current.has(tabId)) return;
      const n = need();
      if (free != null && n > 0 && free >= n) action().then(onDone, onFailed);
    });
  }

  // Khóa giỏ của tab trong lúc thanh toán; trả về hàm mở khóa
  const lockCheckout = (id) => {
    closing.current.add(id);
    return () => closing.current.delete(id);
  };

  // Số lượng server đã giữ cho một dòng của tab
  const heldQuantity = (tabId, key) =>
    ordersRef.current.find((o) => o.id === tabId)?.cart.find((l) => l.key === key)?.quantity ?? 0;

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
  // (server báo thật ra còn hàng thì tự đổi tiếp ở nền, xem retryWhenFree; later = { onDone, onFailed })
  async function setLineQuantity(line, qty, later) {
    if (closing.current.has(activeOrder.id)) return CHECKING_OUT;
    if (qty <= 0) {
      await removeLine(line.key);
      return '';
    }
    // Dòng mới nhất của giỏ (bấm + liên tục thì line trên màn hình có thể chưa kịp cập nhật)
    line = liveCart(activeOrder.id).find((l) => l.key === line.key) ?? line;
    if (qty === line.quantity) return '';
    const max = Math.max(1, line.stock ?? qty);
    if (qty > max) {
      // Báo ngay theo số đã nhớ; số đó có thể cũ nên hỏi lại server ở nền
      const tabId = activeOrder.id;
      retryWhenFree(line, () => qty - heldQuantity(tabId, line.key), () => editCart((current) => withQuantity(current, line.key, qty), line.key), later);
      return `${lineLabel(line)} chỉ có ${max} sản phẩm có thể bán.`;
    }
    await editCart((current) => withQuantity(current, line.key, qty), line.key);
    return '';
  }

  // Bấm +/-: tính từ số mới nhất của giỏ (bấm liên tục mà màn hình chưa kịp vẽ lại thì không bị mất lần bấm)
  function stepLine(line, delta, later) {
    const live = liveCart(activeOrder.id).find((l) => l.key === line.key) ?? line;
    return setLineQuantity(live, live.quantity + delta, later);
  }

  // Hỏi server thông tin dòng hàng theo mã vạch (mã chưa có trong danh sách đã tải, hoặc chưa có giá).
  // Giá sau khuyến mãi và số bán được lấy luôn từ lần giữ hàng ngay sau đó, không hỏi thêm server
  async function loadLine(code) {
    const line = await scanToCartLine(code);
    const image = codesRef.current?.find((entry) => entry.code === normalizeCode(code))?.image || line.image;
    return { ...line, image, originalPrice: line.price };
  }

  // Thêm sản phẩm vừa quét vào giỏ. Mã có sẵn trong danh sách thì kiểm tra theo số bán được đã nhớ: hết thì báo ngay
  // (hỏi lại server ở nền, thật ra còn thì tự thêm rồi gọi onDone), còn thì hiện ngay rồi giữ hàng ở nền; server không giữ được thì rút món đó lại và gọi
  // onFailed(err). Mã chưa có trong danh sách thì chờ server; lỗi thì ném ra.
  // Trả về true nếu đã giữ hàng xong, false nếu còn đang giữ ở nền
  async function addScanned(code, onFailed, onDone) {
    const tabId = activeOrder.id;
    if (closing.current.has(tabId)) throw new Error(CHECKING_OUT);
    const entry = codesRef.current.find((item) => item.code === normalizeCode(code));
    if (entry && entry.price != null) {
      const line = lineOfCode(entry);
      const inCart = liveCart(tabId).find((item) => item.key === line.key);
      // Món đã có trong giỏ: tối đa là số bán được của dòng đó; món mới: số còn trống trong danh sách mã
      const limit = inCart ? (inCart.stock ?? Infinity) : entry.stock;
      if ((inCart?.quantity ?? 0) >= limit) {
        retryWhenFree(inCart ?? line, () => 1, () => editCart((current) => addOne(current, line)), { onDone, onFailed });
        throw new Error(`${lineLabel(inCart ?? line)} chỉ có ${Math.max(0, limit)} sản phẩm có thể bán.`);
      }
      editCart((current) => addOne(current, line)).catch(onFailed);
      return false;
    }
    const line = await loadLine(code);
    if (closing.current.has(tabId)) throw new Error(CHECKING_OUT);
    // Món đã đủ trong giỏ: báo ngay, không gửi server
    const inCart = liveCart(tabId).find((item) => item.key === line.key);
    if (inCart && inCart.quantity >= (inCart.stock ?? Infinity)) {
      retryWhenFree(inCart, () => 1, () => editCart((current) => addOne(current, line)), { onDone, onFailed });
      throw new Error(`${lineLabel(inCart)} chỉ có ${Math.max(0, inCart.stock)} sản phẩm có thể bán.`);
    }
    await holdCart(tabId, (current) => {
      const inThis = current.find((item) => item.key === line.key)?.quantity ?? 0;
      // Không còn hàng để bán: báo số tối đa hóa đơn này bán được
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
    stepLine,
    lockCheckout,
    addScanned,
    failedEditsOf,
    refreshPrices,
    syncStock
  };
}

// Tab đầu tiên còn dưới 5 phút giữ hàng hoặc đã hết hạn (để hiện popup giữ hàng).
// Hẹn giờ đúng mốc cảnh báo / hết hạn gần nhất thay vì kiểm tra định kỳ, nên popup hiện đúng lúc
export function useIdleOrder(orders) {
  const [, setTick] = useState(0);
  const now = Date.now();
  const watched = orders.filter((o) => o.cart.length && !o.paid && o.holdUntil);
  const next = Math.min(...watched.flatMap((o) => [o.holdUntil - HOLD_WARN_MS, o.holdUntil]).filter((t) => t > now));

  useEffect(() => {
    if (!Number.isFinite(next)) return undefined;
    const timer = setTimeout(() => setTick((t) => t + 1), Math.min(next - Date.now(), 60 * 1000) + 50);
    return () => clearTimeout(timer);
  }, [next]);

  return watched.find((o) => now >= o.holdUntil - HOLD_WARN_MS) ?? null;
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
    refreshInterval: 60 * 1000
  });
}

// Tổng tiền mặt / chuyển khoản theo khoảng ngày
export function usePaymentSummary(from, to) {
  return useSWR(['in-store-payment-summary', from, to], () => salesApi.paymentSummary({ from, to }), {
    keepPreviousData: true,
    refreshInterval: 60 * 1000
  });
}

// Thông tin sản phẩm và các biến thể (cho popup thông tin); giá bán lấy cùng số liệu kho ở useVariantStock
export function useProductInfo(line) {
  const [data, setData] = useState(null);
  const [error, setError] = useState('');

  useEffect(() => {
    if (!line) return undefined;
    let active = true;
    setData(null);
    setError('');
    getProductById(line.productId)
      .then((res) => active && setData(res))
      .catch((err) => active && setError(err.message || CONNECTION_ERROR));
    return () => {
      active = false;
    };
  }, [line]);

  return { data, error };
}

// Số liệu kho của một biến thể cho popup thông tin: tồn, vị trí kệ, hàng đang giữ (stock) và số còn bán được (sales),
// tải cùng một lúc để khớp nhau. base: số lượng hóa đơn này đã giữ xong lúc tải (để tính phần giỏ đổi sau đó).
// ready = false (giỏ còn thay đổi chờ server giữ) thì chưa tải, vì server đang giữ dở thì số liệu chưa ổn định;
// giữ xong (base / draftNumber đổi) thì tải lại, trong lúc tải vẫn hiện số cũ để không bị nháy
export function useVariantStock(detailId, productId, base, draftNumber, ready = true) {
  const [snap, setSnap] = useState(null);

  useEffect(() => {
    if (!detailId) {
      setSnap(null);
      return undefined;
    }
    if (!ready) return undefined;
    let active = true;
    Promise.all([salesApi.variantInventory(detailId).catch(() => ({})), variantSalesOf(productId)]).then(
      ([stock, sales]) => active && setSnap({ detailId, base, stock, sales })
    );
    return () => {
      active = false;
    };
  }, [detailId, productId, base, draftNumber, ready]);

  return snap?.detailId === detailId ? snap : null;
}
