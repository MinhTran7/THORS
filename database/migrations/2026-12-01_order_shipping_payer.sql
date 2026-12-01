-- Đơn Facebook: ai chịu phí ship (nhân viên chọn lúc chốt đơn, ghi vào tin nhắn chốt gửi khách).
-- Tiền ship do khách trả trực tiếp cho bên giao hàng hoặc shop tự chịu, KHÔNG cộng vào tổng đơn;
-- cột chỉ để nhân viên xem lại thỏa thuận (vd. khi khách trả hàng). SHOP = shop chịu, CUSTOMER = khách trả;
-- NULL với đơn web / tại quầy và đơn Facebook tạo trước khi có cột này.
ALTER TABLE orders
    ADD COLUMN shipping_payer VARCHAR(10) NULL AFTER shipping_fee;
