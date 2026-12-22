package com.thors.module.order.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Minh chứng giao hàng của đơn cửa hàng tự giao: ảnh nằm trong bảng media (owner_type = 'DELIVERY_PROOF',
 * owner_id = shipment_id của chuyến giao đi), ghi chú và người xác nhận nằm ở shipment.note /
 * shipment.delivered_by, thời điểm là shipment.delivered_at.
 */
@Repository
public class DeliveryProofRepository {

    /** Ảnh, ghi chú, thời điểm và người xác nhận đã giao. */
    public record Proof(List<String> imageUrls, String note, LocalDateTime createdAt, String createdByName) {}

    /** Ảnh đã đẩy lên Cloudinary: đường dẫn và public_id (để xóa / thay sau này). */
    public record Image(String url, String publicId) {}

    /** Chuyến giao đi của đơn, nơi gắn ghi chú và ảnh minh chứng. */
    private record Shipment(int id, String note, LocalDateTime deliveredAt, String deliveredByName) {}

    private final JdbcTemplate db;

    public DeliveryProofRepository(JdbcTemplate db) {
        this.db = db;
    }

    /** Chuyến giao đi (OUTBOUND) của đơn; empty khi đơn chưa được giao. */
    private Optional<Shipment> outbound(int orderId) {
        return db.query(
                        """
                        SELECT s.shipment_id, s.note, s.delivered_at, u.full_name
                        FROM shipment s LEFT JOIN `user` u ON u.user_id = s.delivered_by
                        WHERE s.order_id = ? AND s.direction = 'OUTBOUND'
                        """,
                        (rs, i) ->
                                new Shipment(
                                        rs.getInt("shipment_id"),
                                        rs.getString("note"),
                                        rs.getObject("delivered_at", LocalDateTime.class),
                                        rs.getString("full_name")),
                        orderId)
                .stream()
                .findFirst();
    }

    /**
     * Lưu minh chứng vào chuyến giao đi của đơn. Gọi sau khi đơn đã chuyển sang "Đã giao" (chuyến giao đi
     * luôn có từ lúc đơn chuyển sang "Đang giao").
     */
    public void insert(int orderId, List<Image> images, String note, int deliveredBy) {
        int shipmentId =
                outbound(orderId)
                        .orElseThrow(() -> new IllegalStateException("Đơn " + orderId + " chưa có chuyến giao đi"))
                        .id();
        db.update("UPDATE shipment SET note = ?, delivered_by = ? WHERE shipment_id = ?", note, deliveredBy, shipmentId);
        for (Image image : images)
            db.update(
                    "INSERT INTO media (owner_type, owner_id, url, cloud_public_id, uploaded_by)"
                            + " VALUES ('DELIVERY_PROOF', ?, ?, ?, ?)",
                    shipmentId,
                    image.url(),
                    image.publicId(),
                    deliveredBy);
    }

    /** Minh chứng của đơn; rỗng nếu đơn chưa có ảnh minh chứng (đơn GHN, đơn chưa giao...). */
    public Optional<Proof> find(int orderId) {
        Shipment s = outbound(orderId).orElse(null);
        if (s == null) return Optional.empty();
        List<String> urls =
                db.queryForList(
                        "SELECT url FROM media WHERE owner_type = 'DELIVERY_PROOF' AND owner_id = ? AND deleted_at IS NULL"
                                + " ORDER BY media_id",
                        String.class,
                        s.id());
        if (urls.isEmpty()) return Optional.empty();
        return Optional.of(new Proof(urls, s.note(), s.deliveredAt(), s.deliveredByName()));
    }
}
