package com.thors.module.payment;

import static org.junit.jupiter.api.Assertions.*;

import com.thors.module.payment.util.PayOSSignatureUtils;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Bổ sung cho PayOSSignatureUtilsTest: vector chuẩn, chuỗi ký đúng thứ tự, các nhánh null / rỗng. */
class PayOSSignatureUtilsUnitTest {

    private final String checksumKey = "ad6ef479d6609c2abb01733a5b4a148b0a739f3b094984d606ca57c3e618041a";

    @Test
    @DisplayName("UTC-PAY-027: HMAC-SHA256 matches the known vector")
    void computeHmacSha256_matchesKnownVector() {
        // Vector chuẩn HMAC-SHA256 (RFC 2104 / Wikipedia)
        String sig = PayOSSignatureUtils.computeHmacSha256("The quick brown fox jumps over the lazy dog", "key");
        assertEquals("f7bc83f430538424b13298e6aa6fb143ef4d59a14946175997479dbc2d1a3cd8", sig);
        // Cùng đầu vào luôn ra cùng chữ ký
        assertEquals(sig, PayOSSignatureUtils.computeHmacSha256("The quick brown fox jumps over the lazy dog", "key"));
    }

    @Test
    @DisplayName("UTC-PAY-028: Null data or key throws IllegalArgumentException")
    void computeHmacSha256_nullDataOrKeyThrows() {
        IllegalArgumentException e1 = assertThrows(IllegalArgumentException.class,
                () -> PayOSSignatureUtils.computeHmacSha256(null, checksumKey));
        assertEquals("Dữ liệu và checksumKey không được null", e1.getMessage());
        IllegalArgumentException e2 = assertThrows(IllegalArgumentException.class,
                () -> PayOSSignatureUtils.computeHmacSha256("amount=1000", null));
        assertEquals("Dữ liệu và checksumKey không được null", e2.getMessage());
    }

    @Test
    @DisplayName("UTC-PAY-029: Payment link signature uses keys in A-Z order")
    void createPaymentLinkSignature_signsAlphabeticalQueryString() {
        String sig = PayOSSignatureUtils.createPaymentLinkSignature(
                250000, "http://localhost:3000/orders/1", "DH ORD1", 1793600000L,
                "http://localhost:3000/orders/1?payment=success", checksumKey);
        String expected = PayOSSignatureUtils.computeHmacSha256(
                "amount=250000&cancelUrl=http://localhost:3000/orders/1&description=DH ORD1"
                        + "&orderCode=1793600000&returnUrl=http://localhost:3000/orders/1?payment=success",
                checksumKey);
        assertEquals(expected, sig);
    }

    @Test
    @DisplayName("UTC-PAY-030: Null text fields are treated as empty")
    void createPaymentLinkSignature_nullTextFieldsTreatedAsEmpty() {
        String sig = PayOSSignatureUtils.createPaymentLinkSignature(1000, null, null, 1L, null, checksumKey);
        String expected = PayOSSignatureUtils.computeHmacSha256(
                "amount=1000&cancelUrl=&description=&orderCode=1&returnUrl=", checksumKey);
        assertEquals(expected, sig);
    }

    @Test
    @DisplayName("UTC-PAY-031: Null or empty data returns an empty signature")
    void createDataSignature_nullOrEmptyMapReturnsEmptyString() {
        assertEquals("", PayOSSignatureUtils.createDataSignature(null, checksumKey));
        assertEquals("", PayOSSignatureUtils.createDataSignature(new HashMap<>(), checksumKey));
    }

    @Test
    @DisplayName("UTC-PAY-032: Data signature sorts keys and skips null / nested values")
    void createDataSignature_sortsKeysAndSkipsNullAndNestedValues() {
        Map<String, Object> data = new HashMap<>();
        data.put("orderCode", 123L);
        data.put("amount", 2000);
        data.put("code", "00");
        data.put("desc", null);
        data.put("nested", Map.of("a", 1));
        data.put("list", List.of(1, 2));

        String expected = PayOSSignatureUtils.computeHmacSha256("amount=2000&code=00&orderCode=123", checksumKey);
        assertEquals(expected, PayOSSignatureUtils.createDataSignature(data, checksumKey));
    }

    @Test
    @DisplayName("UTC-PAY-035: Null or blank signature or null data returns false")
    void verifyWebhookSignature_nullOrBlankSignatureOrNullDataReturnsFalse() {
        Map<String, Object> data = new HashMap<>();
        data.put("orderCode", 1793600000L);
        String sig = PayOSSignatureUtils.createDataSignature(data, checksumKey);

        assertFalse(PayOSSignatureUtils.verifyWebhookSignature(data, checksumKey, null));
        assertFalse(PayOSSignatureUtils.verifyWebhookSignature(data, checksumKey, "   "));
        assertFalse(PayOSSignatureUtils.verifyWebhookSignature(null, checksumKey, sig));
    }
}
