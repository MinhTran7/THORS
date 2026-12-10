package com.thors.module.shippingaddress.entity;

import jakarta.persistence.*;
import java.time.LocalDateTime;
import org.hibernate.annotations.DynamicInsert;

@Entity
@Table(name = "shipping_address")
@DynamicInsert
public class ShippingAddressEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "address_id")
    private Integer addressId;

    @Column(name = "user_id", nullable = false, updatable = false)
    private int userId;

    @Column(name = "recipient_name", nullable = false)
    private String recipientName;

    @Column(name = "phone", nullable = false)
    private String phone;

    @Column(name = "province_code", nullable = false)
    private String provinceCode;

    @Column(name = "province_name", nullable = false)
    private String provinceName;

    @Column(name = "ward_code", nullable = false)
    private String wardCode;

    @Column(name = "ward_name", nullable = false)
    private String wardName;

    @Column(name = "address_detail", nullable = false)
    private String addressDetail;

    @Column(name = "is_default", nullable = false)
    private int defaultFlag;

    @Column(name = "is_deleted", nullable = false)
    private int deletedFlag;

    @Column(name = "created_at", insertable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", insertable = false, updatable = false)
    private LocalDateTime updatedAt;

    protected ShippingAddressEntity() {
    }

    // Địa chỉ mới của một khách
    public ShippingAddressEntity(int userId) {
        this.userId = userId;
    }

    // Các hàm đọc thông tin địa chỉ
    public Integer addressId() {
        return addressId;
    }

    public int userId() {
        return userId;
    }

    public String recipientName() {
        return recipientName;
    }

    public String phone() {
        return phone;
    }

    public String provinceCode() {
        return provinceCode;
    }

    public String provinceName() {
        return provinceName;
    }

    public String wardCode() {
        return wardCode;
    }

    public String wardName() {
        return wardName;
    }

    public String addressDetail() {
        return addressDetail;
    }

    public boolean isDefault() {
        return defaultFlag == 1;
    }

    // Đặt / bỏ địa chỉ mặc định
    public void setDefault(boolean value) {
        defaultFlag = value ? 1 : 0;
    }

    // Xóa mềm: ẩn địa chỉ nhưng vẫn giữ cho các đơn cũ
    // Địa chỉ đã bị xóa mềm chưa
    public boolean isDeleted() {
        return deletedFlag == 1;
    }

    public void markDeleted() {
        deletedFlag = 1;
    }

    // Sửa nội dung địa chỉ
    public void edit(String recipientName, String phone, String provinceCode, String provinceName,
                     String wardCode, String wardName, String addressDetail) {
        this.recipientName = recipientName;
        this.phone = phone;
        this.provinceCode = provinceCode;
        this.provinceName = provinceName;
        this.wardCode = wardCode;
        this.wardName = wardName;
        this.addressDetail = addressDetail;
    }
}
