package com.thors.module.fitting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.thors.common.ApiException;
import com.thors.module.account.entity.Account;
import com.thors.module.fitting.dto.BodyProfileRequest;
import com.thors.module.fitting.repository.BodyProfileRepository;
import com.thors.module.fitting.service.BodyProfileService;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.LocalDateTime;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.jdbc.BadSqlGrammarException;

/** Hồ sơ số đo: kiểm tra từng giới hạn, mã lỗi + thông báo, quyền và xóa hồ sơ. */
class BodyProfileServiceUnitTest {

    private BodyProfileRepository repo;
    private BodyProfileService service;

    @BeforeEach
    void setUp() {
        repo = mock(BodyProfileRepository.class);
        service = new BodyProfileService(repo);
    }

    private static Account account(int id, String role) {
        return new Account(id, role, "User " + id, "hash", "u" + id + "@mail.com", null, null, null,
                "ACTIVE", LocalDateTime.now(), LocalDateTime.now(), null, 0, null);
    }

    private static BigDecimal dec(String v) {
        return v == null ? null : new BigDecimal(v);
    }

    private static BodyProfileRequest req(String gender, String height, String weight, String chest, String waist,
            String hip, String foot, String fit) {
        return new BodyProfileRequest(gender, dec(height), dec(weight), dec(chest), dec(waist), dec(hip), dec(foot), fit);
    }

    private static void assertApi(int status, String code, String message, Executable call) {
        ApiException e = assertThrows(ApiException.class, call);
        assertEquals(status, e.status);
        assertEquals(code, e.code);
        assertEquals(message, e.getMessage());
    }

    @Test
    @DisplayName("UTC-FIT-002: Missing gender (BODY_PROFILE_INVALID)")
    void validate_genderNull_throwsGenderRequired() {
        assertApi(400, "BODY_PROFILE_INVALID", "Vui lòng chọn giới tính (Nam / Nữ).",
                () -> BodyProfileService.validate(req(null, "170", "65", null, null, null, null, null)));
    }

    @Test
    @DisplayName("UTC-FIT-003: Missing height (BODY_PROFILE_INVALID)")
    void validate_heightNull_throwsHeightRequired() {
        assertApi(400, "BODY_PROFILE_INVALID", "Chiều cao là bắt buộc.",
                () -> BodyProfileService.validate(req("MALE", null, "65", null, null, null, null, null)));
    }

    @Test
    @DisplayName("UTC-FIT-004: Height 119.9 cm (BODY_PROFILE_INVALID)")
    void validate_heightBelow120_throwsRange() {
        assertApi(400, "BODY_PROFILE_INVALID", "Chiều cao phải từ 120 đến 220 cm.",
                () -> BodyProfileService.validate(req("MALE", "119.9", "65", null, null, null, null, null)));
    }

    @Test
    @DisplayName("UTC-FIT-005: Weight 200.1 kg (BODY_PROFILE_INVALID)")
    void validate_weightAbove200_throwsRange() {
        assertApi(400, "BODY_PROFILE_INVALID", "Cân nặng phải từ 30 đến 200 kg.",
                () -> BodyProfileService.validate(req("MALE", "170", "200.1", null, null, null, null, null)));
    }

    @Test
    @DisplayName("UTC-FIT-006: Minimum and maximum of every measurement are accepted")
    void validate_allLimitValues_accepted() {
        BodyProfileRequest low = BodyProfileService.validate(req("FEMALE", "120", "30", "60", "50", "60", "9", null));
        assertEquals(new BigDecimal("120.0"), low.heightCm());
        assertEquals(new BigDecimal("30.0"), low.weightKg());
        assertEquals(new BigDecimal("60.0"), low.chestCm());
        assertEquals(new BigDecimal("50.0"), low.waistCm());
        assertEquals(new BigDecimal("60.0"), low.hipCm());
        assertEquals(new BigDecimal("9.0"), low.footLengthCm());
        BodyProfileRequest high = BodyProfileService.validate(req("MALE", "220", "200", "150", "150", "160", "35", "LOOSE"));
        assertEquals(new BigDecimal("220.0"), high.heightCm());
        assertEquals(new BigDecimal("200.0"), high.weightKg());
        assertEquals(new BigDecimal("150.0"), high.chestCm());
        assertEquals(new BigDecimal("150.0"), high.waistCm());
        assertEquals(new BigDecimal("160.0"), high.hipCm());
        assertEquals(new BigDecimal("35.0"), high.footLengthCm());
        assertEquals("LOOSE", high.fitPreference());
    }

    @Test
    @DisplayName("UTC-FIT-007: Unknown fit preference (BODY_PROFILE_INVALID)")
    void validate_unknownFit_throwsFitInvalid() {
        assertApi(400, "BODY_PROFILE_INVALID", "Kiểu mặc không hợp lệ.",
                () -> BodyProfileService.validate(req("MALE", "170", "65", null, null, null, null, "TIGHT")));
    }

    @Test
    @DisplayName("UTC-FIT-009: Owner reads measurements (CUSTOMER_ONLY)")
    void get_owner_throwsCustomerOnly() {
        assertApi(403, "CUSTOMER_ONLY", "Chỉ khách hàng mới lưu được số đo cơ thể.",
                () -> service.get(account(1, "OWNER")));
        verify(repo, never()).findByUserId(anyInt());
    }

    @Test
    @DisplayName("UTC-FIT-010: body_profile table missing (BODY_PROFILE_UNAVAILABLE)")
    void get_missingTable_throws503() {
        when(repo.findByUserId(anyInt())).thenThrow(new BadSqlGrammarException("x", "SELECT", new SQLException()));
        assertApi(503, "BODY_PROFILE_UNAVAILABLE", "Tính năng số đo chưa sẵn sàng (chưa tạo bảng body_profile).",
                () -> service.get(account(7, "CUSTOMER")));
    }

    @Test
    @DisplayName("UTC-FIT-012: Save with height 300 cm is rejected")
    void save_invalidHeight_throws400AndDoesNotUpsert() {
        assertApi(400, "BODY_PROFILE_INVALID", "Chiều cao phải từ 120 đến 220 cm.",
                () -> service.save(account(7, "CUSTOMER"), req("FEMALE", "300", "50", null, null, null, null, null)));
        verify(repo, never()).upsert(anyInt(), any());
    }

    @Test
    @DisplayName("UTC-FIT-013: Customer deletes own measurements")
    void delete_customer_deletesOwnProfile() {
        service.delete(account(7, "CUSTOMER"));
        verify(repo).delete(7);
    }
    @Test
    @DisplayName("UTC-FIT-037: Chest 150.1 cm (BODY_PROFILE_INVALID)")
    void validate_chestAbove150_throwsRange() {
        assertApi(400, "BODY_PROFILE_INVALID", "Vòng ngực phải từ 60 đến 150 cm.",
                () -> BodyProfileService.validate(req("MALE", "170", "65", "150.1", null, null, null, null)));
    }

    @Test
    @DisplayName("UTC-FIT-038: Foot length 8.9 cm (BODY_PROFILE_INVALID)")
    void validate_footLengthBelow9_throwsRange() {
        assertApi(400, "BODY_PROFILE_INVALID", "Chiều dài bàn chân phải từ 9 đến 35 cm.",
                () -> BodyProfileService.validate(req("FEMALE", "160", "50", null, null, null, "8.9", null)));
    }
}
