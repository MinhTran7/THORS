package com.thors.module.sales.repository;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class InStoreSalesColorImageTest {

    private static final List<String> IMAGES = List.of("https://x/chinh.jpg", "https://x/den.jpg", "https://x/be.jpg");
    private static final String DESC = "{\"v\":1,\"intro\":\"Áo\",\"imageColors\":{\"https://x/den.jpg\":\"Đen\",\"https://x/be.jpg\":\"Be\"}}";

    @Test
    void anhDungMauKhongPhanBietHoaThuongVaDau() {
        assertEquals("https://x/den.jpg", InStoreSalesRepository.colorImage(IMAGES, DESC, "den"));
        assertEquals("https://x/be.jpg", InStoreSalesRepository.colorImage(IMAGES, DESC, " BE "));
    }

    @Test
    void mauChuaCoAnhRiengHoacMoTaChuThuongThiLayAnhChinh() {
        assertEquals("https://x/chinh.jpg", InStoreSalesRepository.colorImage(IMAGES, DESC, "Trắng"));
        assertEquals("https://x/chinh.jpg", InStoreSalesRepository.colorImage(IMAGES, "Áo thun cotton", "Đen"));
        assertEquals("https://x/chinh.jpg", InStoreSalesRepository.colorImage(IMAGES, null, null));
    }

    @Test
    void anhDaXoaTrongImageColorsBiBoQua() {
        String desc = "{\"v\":1,\"imageColors\":{\"https://x/da-xoa.jpg\":\"Đen\"}}";
        assertEquals("https://x/chinh.jpg", InStoreSalesRepository.colorImage(IMAGES, desc, "Đen"));
    }

    @Test
    void khongCoAnhThiTraNull() {
        assertNull(InStoreSalesRepository.colorImage(List.of(), DESC, "Đen"));
    }
}
