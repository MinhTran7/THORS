package com.thors.module.promotion.service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;

public final class ShopTime {

    // Múi giờ của cửa hàng (Việt Nam)
    public static final ZoneId ZONE = ZoneId.of("Asia/Ho_Chi_Minh");

    private ShopTime() {
    }

    // Giờ hiện tại theo giờ Việt Nam (dùng cho ngày khuyến mãi)
    public static LocalDateTime now() {
        return LocalDateTime.now(ZONE);
    }

    // Ngày hôm nay theo giờ Việt Nam
    public static LocalDate today() {
        return LocalDate.now(ZONE);
    }

    // Giờ hiện tại theo UTC (dùng cho thời gian đơn hàng)
    public static LocalDateTime nowUtc() {
        return LocalDateTime.now(ZoneOffset.UTC);
    }

    // Đổi giờ Việt Nam sang UTC
    public static LocalDateTime toUtc(LocalDateTime shopTime) {
        return shopTime.atZone(ZONE).withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime();
    }

    // Đổi giờ UTC sang giờ Việt Nam
    public static LocalDateTime fromUtc(LocalDateTime utc) {
        return utc == null ? null : utc.atOffset(ZoneOffset.UTC).atZoneSameInstant(ZONE).toLocalDateTime();
    }
}
