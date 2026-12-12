import { useEffect, useState } from 'react';

import { ordersApi, refreshAllOrders } from '../../order/api';

/**
 * Hộp thoại mã QR VietQR / PayOS của đơn vừa chốt: tự kiểm tra thanh toán mỗi 4 giây khi đang mở,
 * kèm nút kiểm tra thủ công. globalMutate (SWR) để làm mới danh sách đơn khi đã thanh toán.
 */
export default function usePayosQrModal(globalMutate) {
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

  return { qrModal, setQrModal, handleManualPayCheck };
}
