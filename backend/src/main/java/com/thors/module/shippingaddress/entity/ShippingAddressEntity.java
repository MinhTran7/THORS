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
    public Integer addressId;

    @Column(name = "user_id", nullable = false, updatable = false)
    public int userId;

    @Column(name = "recipient_name", nullable = false)
    public String recipientName;

    @Column(name = "phone", nullable = false)
    public String phone;

    @Column(name = "province_code", nullable = false)
    public String provinceCode;

    @Column(name = "province_name", nullable = false)
    public String provinceName;

    @Column(name = "ward_code", nullable = false)
    public String wardCode;

    @Column(name = "ward_name", nullable = false)
    public String wardName;

    @Column(name = "address_detail", nullable = false)
    public String addressDetail;

    @Column(name = "is_default", nullable = false)
    public int defaultFlag;

    @Column(name = "is_deleted", nullable = false)
    public int deletedFlag;

    @Column(name = "created_at", insertable = false, updatable = false)
    public LocalDateTime createdAt;

    @Column(name = "updated_at", insertable = false, updatable = false)
    public LocalDateTime updatedAt;

    public boolean isDefault() {
        return defaultFlag == 1;
    }

    public void setDefault(boolean value) {
        defaultFlag = value ? 1 : 0;
    }
}
