package com.thors.module.order.dto;

import java.time.LocalDateTime;
import java.util.List;

/** Các kiểu dữ liệu đơn hàng trả cho giao diện (chỉ chứa dữ liệu, không có nghiệp vụ). */
public class OrderViews {

    /** Một dòng sản phẩm rút gọn trong danh sách đơn: ảnh, tên, phân loại, số lượng, giá. */
    public record Preview(
            String productName,
            String size,
            String color,
            int quantity,
            long unitPrice,
            String imageUrl,
            // Biến thể đã mua, dùng cho nút "Mua lại" (thêm lại vào giỏ)
            int detailId) {}

    /** Một dòng trong danh sách đơn hàng. */
    public record ListItem(
            int id,
            String orderNumber,
            LocalDateTime orderDate,
            String orderStatus,
            String paymentMethod,
            String paymentStatus,
            long totalAmount,
            String deliveryName,
            String deliveryPhone,
            String deliveryAddress,
            long itemCount,
            String firstItemName,
            String shippingCarrier,
            List<Preview> lines,
            // Chỉ có khi khách xem đơn của mình: hạn cuối được yêu cầu trả hàng (giao thành công + 3 ngày,
            // null = đơn chưa giao / không còn trả được) và trạng thái yêu cầu trả hàng mới nhất (null = chưa có)
            LocalDateTime returnDeadline,
            String returnStatus,
            // Chỉ có ở màn hình cửa hàng (lọc theo tab): giao vận, mốc xác nhận / hủy, yêu cầu trả hàng
            StoreInfo store) {

        // record không sửa được sau khi tạo: ba hàm with... trả về bản sao có thay một phần dữ liệu
        public ListItem withLines(List<Preview> newLines) {
            return new ListItem(
                    id, orderNumber, orderDate, orderStatus, paymentMethod, paymentStatus,
                    totalAmount, deliveryName, deliveryPhone, deliveryAddress, itemCount, firstItemName,
                    shippingCarrier, newLines, returnDeadline, returnStatus, store);
        }

        public ListItem withReturn(LocalDateTime deadline, String status) {
            return new ListItem(
                    id, orderNumber, orderDate, orderStatus, paymentMethod, paymentStatus,
                    totalAmount, deliveryName, deliveryPhone, deliveryAddress, itemCount, firstItemName,
                    shippingCarrier, lines, deadline, status, store);
        }

        public ListItem withStore(StoreInfo info) {
            return new ListItem(
                    id, orderNumber, orderDate, orderStatus, paymentMethod, paymentStatus,
                    totalAmount, deliveryName, deliveryPhone, deliveryAddress, itemCount, firstItemName,
                    shippingCarrier, lines, returnDeadline, returnStatus, info);
        }
    }

    /** Thông tin thêm cho một dòng đơn ở màn hình cửa hàng. */
    public record StoreInfo(
            String shipmentStatus,
            String trackingNumber,
            LocalDateTime confirmedAt,
            LocalDateTime cancelledAt,
            String cancelReason,
            LocalDateTime deliveredAt,
            // Lý do giao không thành công gần nhất (cửa hàng tự giao); null nếu không có
            String deliveryFailReason) {}

    /** Một trang của danh sách đơn kèm tổng số đơn và tổng số trang. */
    public record Page(List<ListItem> items, int page, int size, long total, int totalPages) {}

    /** Một dòng hàng trong chi tiết đơn; tên, size, màu, giá là giá trị lúc đặt. */
    public record Line(
            int orderItemId,
            int detailId,
            Integer productId,
            String productName,
            String size,
            String color,
            int quantity,
            long unitPrice,
            long lineTotal,
            String imageUrl) {}

    /** Thông tin vận chuyển; null khi đơn chưa có thông tin giao vận. */
    public record Shipment(
            String carrier,
            String trackingNumber,
            String status,
            LocalDateTime createdAt,
            LocalDateTime pickedUpAt,
            LocalDateTime deliveredAt,
            // Lý do giao không thành công gần nhất (cửa hàng tự giao); null nếu không có / DB chưa có cột
            String failReason) {

        /** Không có lý do giao không thành công (giữ chữ ký cũ cho các chỗ tạo Shipment sẵn có). */
        public Shipment(
                String carrier,
                String trackingNumber,
                String status,
                LocalDateTime createdAt,
                LocalDateTime pickedUpAt,
                LocalDateTime deliveredAt) {
            this(carrier, trackingNumber, status, createdAt, pickedUpAt, deliveredAt, null);
        }
    }

    /**
     * Tài khoản ngân hàng (bankBin = mã BIN NAPAS, dùng tạo mã VietQR). DB không lưu tên ngân hàng nên
     * bankName đọc từ DB luôn null; giao diện tra tên theo bankBin.
     */
    public record BankAccount(String bankBin, String bankName, String accountNumber, String accountName) {}

    /** Thông tin khách đặt đơn; chỉ trả cho Owner và Family Member. */
    public record Customer(int userId, String fullName, String email, String phone) {}

    /** Toàn bộ thông tin của trang chi tiết đơn. */
    public record Detail(
            int id,
            String orderNumber,
            LocalDateTime orderDate,
            String orderStatus,
            String paymentMethod,
            String paymentStatus,
            LocalDateTime paymentExpiresAt,
            long itemsAmount,
            String promotionName,
            // Tổng tiền giảm của đơn (khuyến mãi + giảm tay của nhân viên)
            long discountAmount,
            long shippingFee,
            long totalAmount,
            String deliveryName,
            String deliveryPhone,
            String deliveryAddress,
            LocalDateTime confirmedAt,
            String confirmedByName,
            LocalDateTime cancelledAt,
            String cancelReason,
            Shipment shipment,
            Customer customer,
            List<Line> lines,
            // Tài khoản nhận tiền hoàn (đơn đã thanh toán online bị hủy / từ chối); null = chưa có
            BankAccount refundAccount,
            // Tài khoản khách đã dùng để chuyển khoản (PayOS gửi kèm); dùng điền sẵn khi hoàn tiền
            BankAccount payerAccount,
            // Trạng thái yêu cầu trả hàng mới nhất của đơn (PENDING / APPROVED / RECEIVED / COMPLETED / REJECTED); null = chưa có
            String returnStatus) {}
}