import { useCallback, useEffect, useRef, useState } from 'react';
import { Alert, Box, GlobalStyles, Snackbar, useMediaQuery } from '@mui/material';
import { useAuth } from 'features/auth/AuthProvider';
import CameraScanDialog from 'features/warehouse/CameraScanDialog';
import useBarcodeScanner from 'features/warehouse/useBarcodeScanner';
import { useCrumbs } from 'layouts/crumbs';
import CartLines from '../components/CartLines';
import CheckoutPanel from '../components/CheckoutPanel';
import DiscountDialog from '../components/DiscountDialog';
import ProductInfoDialog from '../components/ProductInfoDialog';
import ProductSearch from '../components/ProductSearch';
import ReceiptDialog from '../components/ReceiptDialog';
import TransferDialog from '../components/TransferDialog';
import HoldExpiryDialog from '../components/HoldExpiryDialog';
import { useIdleOrder, usePosOrders, useSaleCodes, useTransferWatcher } from '../hooks';
import { C, NO_EFFECTS, noEffectStyles, noticeSx } from '../theme';
import { CONNECTION_ERROR, FAMILY_DISCOUNT_PERCENT, LOCKED, STOCK_REFRESH_MS } from '../constants';
import { discountError, isPaid, saleTotals } from '../utils';

// Trang bán hàng tại quầy
export default function InStoreSalesPage() {
  const { account } = useAuth();
  useCrumbs(['Bán hàng tại quầy', 'Bán hàng']);
  const isDesktop = useMediaQuery((theme) => theme.breakpoints.up('lg'));

  const [notice, setNotice] = useState({ error: '', success: '' });
  const { codes, reload, updateStock } = useSaleCodes();
  const pos = usePosOrders(account?.id, codes, updateStock);
  const { activeOrder, cart } = pos;
  // Giỏ server đã giữ xong của tab đang mở (cart = giỏ này + các thay đổi còn chờ; không còn chờ thì là cùng một mảng)
  const heldCart = pos.orders.find((o) => o.id === activeOrder.id)?.cart ?? cart;
  const idleOrder = useIdleOrder(pos.orders);
  const receipt = activeOrder.paid;
  const locked = Boolean(activeOrder.transfer || receipt);
  const { subtotal, discount, total, paid, change } = saleTotals(activeOrder);
  const maxPercent = account?.role === 'FAMILY_MEMBER' ? FAMILY_DISCOUNT_PERCENT : null;
  // Bớt hàng làm mức giảm đã nhập không còn hợp lệ: giữ nguyên số đã nhập, báo lỗi và chặn thanh toán
  const discountProblem = cart.length ? discountError(activeOrder.discountType, activeOrder.discount, subtotal, maxPercent) : '';
  // Hóa đơn trống (chưa thanh toán) thì không có giảm giá: bỏ mức giảm còn sót (vd nhập lúc chưa có hàng ở bản cũ)
  const staleDiscount = !cart.length && !activeOrder.paid && !activeOrder.transfer && activeOrder.discount !== '';
  useEffect(() => {
    if (staleDiscount) pos.updateActiveOrder({ discount: '', discountType: 'amount' });
  }, [staleDiscount]); // eslint-disable-line react-hooks/exhaustive-deps

  const [submitting, setSubmitting] = useState(false);
  const submittingRef = useRef(false);
  const [discountOpen, setDiscountOpen] = useState(false);
  const [cameraOpen, setCameraOpen] = useState(false);
  const [infoLine, setInfoLine] = useState(null);
  const [transferOpen, setTransferOpen] = useState(false);
  const [transferWorking, setTransferWorking] = useState(false);
  // Đang tạo đơn chuyển khoản: { tabId, amount } để mở popup QR ngay khi bấm
  const [creatingQr, setCreatingQr] = useState(null);

  // Hiện thông báo lỗi / thành công
  const showError = (error) => setNotice({ error, success: '' });
  const showSuccess = (success) => setNotice({ error: '', success });
  // Tắt thông báo lỗi nếu vẫn đang hiện đúng câu đó (không tắt nhầm thông báo mới hơn)
  const dismissError = (error) => setNotice((n) => (n.error === error ? { error: '', success: '' } : n));

  // Màn hình lớn: khóa cuộn trang để giỏ hàng và khung thanh toán luôn vừa màn hình
  useEffect(() => {
    if (!isDesktop) return undefined;
    const html = document.documentElement;
    const prev = html.style.overflow;
    html.style.overflow = 'hidden';
    return () => {
      html.style.overflow = prev;
    };
  }, [isDesktop]);

  // Tải lại danh sách mã vạch rồi cập nhật số bán được của các hóa đơn theo số mới
  const syncStockRef = useRef(pos.syncStock);
  syncStockRef.current = pos.syncStock;
  const lastRefresh = useRef(0);
  const refreshStock = useCallback(() => {
    const requestedAt = Date.now();
    lastRefresh.current = requestedAt;
    return reload().then((list) => syncStockRef.current(list, requestedAt));
  }, [reload]);

  // Tải danh sách mã vạch khi mở trang; sau đó tự tải lại mỗi phút và khi quay lại trang,
  // để số còn bán được không đứng yên ở lúc mở trang (quầy khác / đơn online đã bán bớt)
  useEffect(() => {
    refreshStock().catch((err) => setNotice({ error: err.message || CONNECTION_ERROR, success: '' }));
    const quiet = () => {
      if (document.visibilityState === 'visible' && Date.now() - lastRefresh.current > 5000) refreshStock().catch(() => {});
    };
    const timer = setInterval(quiet, STOCK_REFRESH_MS);
    document.addEventListener('visibilitychange', quiet);
    window.addEventListener('focus', quiet);
    return () => {
      clearInterval(timer);
      document.removeEventListener('visibilitychange', quiet);
      window.removeEventListener('focus', quiet);
    };
  }, [refreshStock]);

  // Mở thêm tab hóa đơn
  function addTab() {
    showError(pos.addOrder());
  }

  // Chuyển sang tab khác; tab đang chờ chuyển khoản thì mở lại mã QR
  function switchTab(id) {
    pos.setActiveOrderId(id);
    setTransferOpen(Boolean(pos.orders.find((o) => o.id === id).transfer));
    showError('');
  }

  // Mở mã QR của tab đang chờ chuyển khoản
  function openTransfer(id) {
    pos.setActiveOrderId(id);
    setTransferOpen(true);
    showError(LOCKED);
  }

  // Chạy thao tác, lỗi thì hiện thông báo
  const guard = (promise) => promise.catch((err) => showError(err.message || CONNECTION_ERROR));

  // Đóng tab: đang chờ chuyển khoản thì mở QR, tab cuối cùng thì chỉ xóa giỏ
  function closeTab(id, e) {
    e?.stopPropagation();
    const order = pos.orders.find((o) => o.id === id);
    if (order.transfer) openTransfer(id);
    else if (order.paid || pos.orders.length > 1) guard(pos.removeOrder(id));
    else cancelInvoice();
  }

  // Bấm "Hủy hóa đơn": xóa giỏ và trả hàng
  function cancelInvoice() {
    if (!cart.length) return showError('Hóa đơn đang trống, không có gì để hủy.');
    guard(pos.clearActiveOrder().then(() => showSuccess('Đã hủy hóa đơn.')));
  }

  // Thêm sản phẩm từ máy quét, camera hoặc ô tìm kiếm. Hàng hiện ngay, giữ hàng ở nền; giữ không được thì báo lỗi sau
  async function addScanned(code) {
    if (locked) {
      showError(LOCKED);
      return { ok: false, message: LOCKED };
    }
    let message = '';
    try {
      const held = await pos.addScanned(
        code,
        (err) => showError(err.message || CONNECTION_ERROR),
        () => dismissError(message)
      );
      // Còn giữ ở nền thì không xóa thông báo: có thể đang báo lỗi của món quét trước.
      // Mã chưa có trong danh sách (vừa nhập kho): tải lại danh sách ở nền để lần quét sau hiện ngay
      if (held) {
        showError('');
        refreshStock().catch(() => {});
      }
      return { ok: true, message: code };
    } catch (err) {
      message = err.message;
      showError(err.message);
      return { ok: false, message: err.message };
    }
  }

  // Đổi số lượng một dòng (gõ số / bấm +-); vượt số đã nhớ thì báo ngay. Server báo thật ra còn hàng thì tự đổi tiếp
  // và tắt câu báo đó
  function changeQuantity(run) {
    let message = '';
    const later = { onDone: () => dismissError(message), onFailed: (err) => showError(err.message || CONNECTION_ERROR) };
    return guard(
      run(later).then((error) => {
        message = error;
        if (error) showError(error);
      })
    );
  }
  const onSetQuantity = (line, qty) => changeQuantity((later) => pos.setLineQuantity(line, qty, later));
  const onStep = (line, delta) => changeQuantity((later) => pos.stepLine(line, delta, later));

  useBarcodeScanner(addScanned, !receipt && !discountOpen && !cameraOpen && !transferOpen && !creatingQr && !idleOrder && !infoLine);

  // Đơn đã thanh toán: hiện hóa đơn và tải lại tồn kho
  function finishOrder(tabId, sale, received) {
    if (tabId === activeOrder.id) setTransferOpen(false);
    pos.markPaid(tabId, sale, received);
    refreshStock().catch(() => {});
  }

  // Đơn chuyển khoản bị hủy do quá hạn: mở lại tab và giữ lại hàng theo số còn bán được
  function transferExpired(tabId) {
    const order = pos.orders.find((o) => o.id === tabId);
    if (!order) return;
    if (tabId === activeOrder.id) setTransferOpen(false);
    const expired = `${order.label}: hết thời gian chờ chuyển khoản nên đơn đã bị hủy.`;
    showError(expired);
    pos
      .reopenAndHold(tabId)
      .then((note) => note && showError(`${expired} ${note}.`))
      .catch((err) => showError(`${expired} ${err.message || 'Không giữ lại được hàng.'}`));
  }

  useTransferWatcher(
    pos.orders,
    (tabId, sale) => {
      const order = pos.orders.find((o) => o.id === tabId);
      if (!order) return;
      if (tabId !== activeOrder.id) showSuccess(`${order.label} đã nhận chuyển khoản.`);
      finishOrder(tabId, sale);
    },
    transferExpired
  );

  // Bấm "Tiếp tục giữ" ở popup hết giờ giữ hàng
  function keepIdle(id) {
    const order = pos.orders.find((o) => o.id === id);
    if (!order?.transfer) {
      return guard(
        pos
          .keepHolding(id)
          .then((note) => (note ? showError(`${order.label}: ${note}.`) : showSuccess(`${order.label}: đã gia hạn giữ hàng.`)))
      );
    }
    return guard(
      pos.keepTransfer(id).then((sale) => {
        if (isPaid(sale)) finishOrder(id, sale);
        else if (sale.orderStatus === 'CANCELLED') transferExpired(id);
      })
    );
  }

  // Hủy đơn chuyển khoản nhưng khách đã trả trước đó: báo cho người bán và chốt đơn
  function paidBeforeCancel(tabId, sale) {
    if (!isPaid(sale)) return false;
    showSuccess('Khách đã chuyển khoản thành công nên không hủy được.');
    finishOrder(tabId, sale);
    return true;
  }

  // Bấm "Hủy hóa đơn" ở popup hết giờ giữ hàng: hủy đơn và trả hàng về kho
  function cancelIdle(id) {
    const order = pos.orders.find((o) => o.id === id);
    const done = () => {
      showSuccess('Đã hủy hóa đơn.');
      return pos.removeOrder(id);
    };
    if (!order?.transfer) return guard(done());
    return guard(
      pos.cancelTransfer(id, order.transfer.orderId, false).then((sale) => {
        if (paidBeforeCancel(id, sale)) return undefined;
        if (id === activeOrder.id) setTransferOpen(false);
        return done();
      })
    );
  }

  // Tạo mã QR chuyển khoản cho tab
  async function createQr(tabId, transfer) {
    try {
      const { bin, accountNumber, accountName } = await pos.transferAccount(transfer.orderId);
      pos.setTransfer(tabId, { ...transfer, link: { bin, accountNumber, accountName }, error: '' });
    } catch (err) {
      pos.setTransfer(tabId, { ...transfer, link: null, error: err.message || 'Không tạo được mã QR.' });
    }
  }

  // Chạy một thao tác trên mã QR, khóa nút trong lúc chạy
  async function runTransfer(action) {
    const tabId = activeOrder.id;
    setTransferWorking(true);
    try {
      await action(tabId, activeOrder.transfer);
    } catch (err) {
      showError(err.message || CONNECTION_ERROR);
    } finally {
      setTransferWorking(false);
    }
  }

  // Bấm "Giả lập thanh toán thành công": chốt đơn như khi khách đã chuyển khoản rồi hiện hóa đơn
  const simulateQr = () =>
    runTransfer(async (tabId, transfer) => {
      const sale = await pos.simulatePaid(transfer.orderId);
      if (isPaid(sale)) finishOrder(tabId, sale);
    });

  // Bấm "Hủy thanh toán chuyển khoản": hủy QR nhưng vẫn giữ hàng để đổi sang tiền mặt
  const cancelQr = () =>
    runTransfer(async (tabId, transfer) => {
      const sale = await pos.cancelTransfer(tabId, transfer.orderId);
      if (paidBeforeCancel(tabId, sale)) return;
      pos.reopenOrder(tabId);
      setTransferOpen(false);
      showSuccess('Đã hủy thanh toán chuyển khoản.');
      // Cập nhật lại hạn giữ và số còn bán được ở nền; có dòng bị giảm / bị bỏ thì báo
      pos
        .keepHolding(tabId)
        .then((note) => note && showError(`Đã hủy thanh toán chuyển khoản. ${note}.`))
        .catch((err) => showError(err.message || CONNECTION_ERROR));
    });

  // Bấm thanh toán: tiền mặt thì hiện hóa đơn, chuyển khoản thì hiện mã QR
  async function completeSale(paymentMethod) {
    const cash = paymentMethod === 'CASH';
    if (!cart.length) return showError('Vui lòng thêm sản phẩm vào hóa đơn.');
    if (discountProblem) return showError(discountProblem);
    if (!cash && total <= 0) return showError('Hóa đơn 0 đ chỉ thanh toán được bằng tiền mặt.');
    if (cash && activeOrder.customerPaid !== '' && paid < total) return showError('Tiền khách trả chưa đủ.');
    if (submittingRef.current) return;
    submittingRef.current = true;
    setSubmitting(true);
    // Khóa giỏ trong lúc chốt đơn: quét / bấm thêm lúc này sẽ được báo, không lọt vào giỏ mà không được bán
    const unlock = pos.lockCheckout(activeOrder.id);
    showError('');
    if (!cash) setCreatingQr({ tabId: activeOrder.id, amount: total });
    const failedBefore = pos.failedEditsOf(activeOrder.id);
    const order = await pos.latestOrder(activeOrder.id);
    const totals = saleTotals(order);
    try {
      // Có thay đổi vừa làm mà server không giữ được hàng: dừng lại để người bán xem giỏ (lỗi đã được báo)
      if (!order.cart.length || pos.failedEditsOf(order.id) !== failedBefore) return;
      // Server vừa cập nhật giá khác với giá đang hiện lúc bấm thanh toán
      const priceOf = new Map(cart.map((line) => [line.key, line.price]));
      if (order.cart.some((line) => priceOf.has(line.key) && priceOf.get(line.key) !== line.price))
        return showError('Giá sản phẩm vừa thay đổi. Vui lòng kiểm tra lại hóa đơn rồi thanh toán.');
      const lateProblem = discountError(order.discountType, order.discount, totals.subtotal, maxPercent);
      if (lateProblem) return showError(lateProblem);
      const sale = await pos.checkout(order, paymentMethod);
      if (isPaid(sale)) {
        finishOrder(order.id, sale, cash && totals.paid > 0 ? totals.paid : undefined);
        return;
      }
      await createQr(order.id, {
        orderId: sale.orderId,
        orderNumber: sale.orderNumber,
        amount: Number(sale.totalAmount)
      });
      setTransferOpen(true);
    } catch (err) {
      if (err.code === 'PRICE_CHANGED' || err.code === 'INVALID_SALE') await pos.refreshPrices(order.id);
      if (err.code === 'SALE_ALREADY_CREATED') pos.reopenOrder(order.id);
      showError(err.message || CONNECTION_ERROR);
    } finally {
      unlock();
      submittingRef.current = false;
      setSubmitting(false);
      setCreatingQr(null);
    }
  }

  const message = notice.error || notice.success;

  return (
    <Box
      className={NO_EFFECTS}
      sx={{
        maxWidth: 1600,
        mx: 'auto',
        color: C.text,
        display: { lg: 'flex' },
        flexDirection: 'column',
        height: { lg: 'calc(100vh - 135px)' }
      }}
    >
      <GlobalStyles styles={noEffectStyles} />
      <Box
        sx={{
          display: 'grid',
          gridTemplateColumns: { xs: '1fr', lg: 'minmax(0, 1fr) 390px' },
          gridTemplateRows: { lg: 'minmax(0, 1fr)' },
          gap: 2.5,
          flex: 1,
          minHeight: 0
        }}
      >
        <Box sx={{ display: 'flex', flexDirection: 'column', minHeight: 0 }}>
          {/* key theo hóa đơn: đổi hóa đơn thì ô tìm kiếm trống lại, không mang chữ / danh sách của hóa đơn trước */}
          <ProductSearch
            key={activeOrder.id}
            codes={codes}
            onScan={addScanned}
            onOpenCamera={() => setCameraOpen(true)}
            onInfo={(entry) => setInfoLine({ productId: entry.productId, variantId: entry.variantId, image: entry.image })}
          />
          <CartLines
            cart={cart}
            locked={locked}
            onInfo={setInfoLine}
            onSetQuantity={onSetQuantity}
            onStep={onStep}
            onRemove={(key) => guard(pos.removeLine(key))}
          />
        </Box>

        <CheckoutPanel
          orders={pos.orders}
          activeOrder={activeOrder}
          onSwitch={switchTab}
          onCloseTab={closeTab}
          onAddTab={addTab}
          subtotal={subtotal}
          discountType={activeOrder.discountType}
          discountNumber={Number(activeOrder.discount) || 0}
          discountValue={discountProblem && activeOrder.discountType === 'amount' ? Number(activeOrder.discount) : discount}
          discountError={discountProblem}
          onOpenDiscount={() => (cart.length ? setDiscountOpen(true) : showError('Vui lòng thêm sản phẩm vào hóa đơn.'))}
          total={total}
          customerPaid={activeOrder.customerPaid}
          onCustomerPaid={(customerPaid) => pos.updateActiveOrder({ customerPaid })}
          changeAmount={change}
          submitting={submitting}
          onComplete={() => completeSale('CASH')}
          onTransfer={() => completeSale('TRANSFER')}
          onCancel={cancelInvoice}
          onOpenTransfer={() => setTransferOpen(true)}
        />
      </Box>

      <DiscountDialog
        open={discountOpen}
        type={activeOrder.discountType}
        value={activeOrder.discount}
        subtotal={subtotal}
        maxPercent={maxPercent}
        onApply={(discountType, value) => {
          pos.updateActiveOrder({ discount: value, discountType });
          setDiscountOpen(false);
        }}
        onClose={() => setDiscountOpen(false)}
      />

      {cameraOpen && <CameraScanDialog title="Quét mã thêm vào hóa đơn" onDetected={addScanned} onClose={() => setCameraOpen(false)} />}

      <Snackbar
        key={message}
        open={Boolean(message)}
        autoHideDuration={3000}
        onClose={(_, reason) => reason !== 'clickaway' && showError('')}
        anchorOrigin={{ vertical: 'top', horizontal: 'right' }}
        sx={{ top: { xs: 64, sm: 72 } }}
      >
        <Alert severity={notice.error ? 'error' : 'success'} onClose={() => showError('')} sx={noticeSx(Boolean(notice.error))}>
          {message}
        </Alert>
      </Snackbar>

      <ReceiptDialog
        open={Boolean(receipt)}
        onClose={() => guard(pos.removeOrder(activeOrder.id))}
        sale={receipt?.sale}
        receivedAmount={receipt?.received}
        changeAmount={receipt && Math.max(0, receipt.received - Number(receipt.sale.totalAmount))}
      />

      {/* Đơn đang chờ chuyển khoản giữ hàng dưới mã đơn bán; đơn đã thanh toán thì hàng đã trừ kho, không còn giữ */}
      <ProductInfoDialog
        line={infoLine}
        draftNumber={activeOrder.transfer?.orderNumber ?? activeOrder.draftNumber}
        cart={receipt ? [] : cart}
        heldCart={receipt ? [] : heldCart}
        settled={Boolean(receipt) || heldCart === cart}
        holdActive={Boolean(activeOrder.transfer) || activeOrder.holdUntil > Date.now()}
        onClose={() => setInfoLine(null)}
      />

      <HoldExpiryDialog order={idleOrder} onCancelOrder={cancelIdle} onKeep={keepIdle} />

      {creatingQr?.tabId === activeOrder.id && <TransferDialog order={activeOrder} creating amount={creatingQr.amount} />}

      {!creatingQr && transferOpen && activeOrder.transfer && (
        <TransferDialog
          order={activeOrder}
          working={transferWorking}
          onRetry={() => runTransfer((tabId, transfer) => createQr(tabId, transfer))}
          onCancel={cancelQr}
          onSimulate={simulateQr}
          onClose={() => setTransferOpen(false)}
        />
      )}
    </Box>
  );
}
