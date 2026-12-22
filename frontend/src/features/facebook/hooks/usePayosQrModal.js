import { useEffect, useState } from 'react';

import { api } from '../../../services/http';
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
    checkNotice: '',
    // Hủy đơn ngay trong hộp QR: null -> 'confirm' (hỏi lại) -> 'working' -> 'done' (đã từ chối đơn)
    cancelState: null,
    cancelError: ''
  });

  // Khách đã trả tiền: xác nhận đơn luôn (trừ kho, chuyển "Chờ lấy hàng") bằng API xác nhận của Quản lý đơn,
  // khỏi vào mục Đơn hàng bấm lại. Đơn đã được xác nhận trước đó (ORDER_TRANSITION) thì thôi. Trả câu báo kết quả.
  const confirmAfterPaid = async (orderId, paidNote) => {
    let note = paidNote;
    try {
      await ordersApi.changeStatus(orderId, 'AWAITING_PICKUP');
      note += ' Đơn đã được xác nhận và trừ kho, đang chờ lấy hàng.';
    } catch (e) {
      note +=
        e?.code === 'ORDER_TRANSITION'
          ? ' Đơn đã được xác nhận trước đó.'
          : ` Chưa tự xác nhận được đơn (${e?.message || 'lỗi không rõ'}), hãy xác nhận ở mục "Đơn hàng Facebook".`;
    }
    refreshAllOrders(globalMutate);
    return note;
  };

  // Tự động kiểm tra trạng thái thanh toán PayOS mỗi 4 giây khi modal QR đang mở
  useEffect(() => {
    if (!qrModal.open || !qrModal.orderId || qrModal.paid || qrModal.cancelState === 'done') return undefined;
    let active = true;
    const check = async () => {
      try {
        const res = await ordersApi.checkPayOSStatus(qrModal.orderId);
        if (active && res?.paid) {
          active = false;
          setQrModal((prev) => ({ ...prev, paid: true, checkNotice: 'Đã nhận thanh toán thành công! Đang xác nhận đơn...' }));
          const note = await confirmAfterPaid(qrModal.orderId, 'Đã nhận thanh toán thành công!');
          setQrModal((prev) => ({ ...prev, checkNotice: note }));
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
  }, [qrModal.open, qrModal.orderId, qrModal.paid, qrModal.cancelState, globalMutate]);

  const handleManualPayCheck = async () => {
    if (!qrModal.orderId) return;
    setQrModal((prev) => ({ ...prev, checking: true, checkNotice: '' }));
    try {
      const res = await ordersApi.checkPayOSStatus(qrModal.orderId);
      if (res?.paid) {
        setQrModal((prev) => ({ ...prev, paid: true }));
        const note = await confirmAfterPaid(qrModal.orderId, 'Đã nhận thanh toán thành công!');
        setQrModal((prev) => ({ ...prev, checking: false, checkNotice: note }));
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

  // Owner xác nhận tay đã nhận tiền (khách đã chuyển, tiền đã về tài khoản nhưng PayOS chưa tự báo)
  const handleConfirmPaid = async () => {
    if (!qrModal.orderId) return;
    if (!window.confirm(`Xác nhận đã nhận đủ ${Number(qrModal.totalAmount || 0).toLocaleString('vi-VN')} đ cho đơn ${qrModal.orderNumber}?\nChỉ bấm khi đã kiểm tra tiền về tài khoản.`)) return;
    setQrModal((prev) => ({ ...prev, checking: true, checkNotice: '' }));
    try {
      await ordersApi.confirmPaid(qrModal.orderId);
      setQrModal((prev) => ({ ...prev, paid: true }));
      const note = await confirmAfterPaid(qrModal.orderId, 'Đã ghi nhận thanh toán thủ công.');
      setQrModal((prev) => ({ ...prev, checking: false, checkNotice: note }));
    } catch (e) {
      setQrModal((prev) => ({
        ...prev,
        checking: false,
        checkNotice: e?.message || 'Không xác nhận được thanh toán.'
      }));
    }
  };

  // Hủy thanh toán chuyển khoản: hủy link PayOS trước (khách hết chuyển được), rồi từ chối đơn để hàng giữ trả về kho.
  // Cửa hàng chỉ được "từ chối" đơn online chưa xác nhận (không có trạng thái "hủy" cho chủ shop).
  const askCancel = () => setQrModal((prev) => ({ ...prev, cancelState: 'confirm', cancelError: '' }));
  const abortCancel = () => setQrModal((prev) => ({ ...prev, cancelState: null, cancelError: '' }));
  const handleCancelOrder = async () => {
    if (!qrModal.orderId) return;
    setQrModal((prev) => ({ ...prev, cancelState: 'working', cancelError: '' }));
    try {
      const res = await api(`/payment/payos/cancel/${qrModal.orderId}`, { method: 'POST' });
      if (res?.paid) {
        // Khách vừa chuyển khoản xong: không hủy được nữa, chốt đơn như khi nhận tiền
        setQrModal((prev) => ({ ...prev, cancelState: null, paid: true }));
        const note = await confirmAfterPaid(qrModal.orderId, 'Khách vừa thanh toán xong nên không hủy được đơn.');
        setQrModal((prev) => ({ ...prev, checkNotice: note }));
        return;
      }
      await ordersApi.changeStatus(qrModal.orderId, 'REJECTED', 'Hủy thanh toán chuyển khoản');
      refreshAllOrders(globalMutate);
      setQrModal((prev) => ({ ...prev, cancelState: 'done' }));
    } catch (e) {
      setQrModal((prev) => ({ ...prev, cancelState: 'confirm', cancelError: e?.message || 'Không hủy được đơn, vui lòng thử lại.' }));
    }
  };

  return { qrModal, setQrModal, handleManualPayCheck, handleConfirmPaid, askCancel, abortCancel, handleCancelOrder };
}
