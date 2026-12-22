package com.thors.module.facebook.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.thors.common.ApiException;
import com.thors.module.account.entity.Account;
import com.thors.module.website.WebsiteSettingRepository;
import com.thors.security.SessionAccess;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Câu nhắn nhanh của trang Facebook: đọc (mặc định / đã lưu) và lưu (chỉ chủ shop, làm sạch dữ liệu). */
class FacebookQuickRepliesTest {

    private WebsiteSettingRepository settings;
    private SessionAccess sessions;
    private FacebookQuickReplies service;

    @BeforeEach
    void setUp() {
        settings = mock(WebsiteSettingRepository.class);
        sessions = mock(SessionAccess.class);
        service = new FacebookQuickReplies(settings, sessions);
    }

    private static Account account(String role) {
        return new Account(1, role, "User", "hash", "u@shop.com", null, null, "ACTIVE",
                LocalDateTime.now(), LocalDateTime.now(), null, 0L, null);
    }

    @Test
    @DisplayName("UTC-FB-058: Chưa từng lưu thì trả 3 câu mặc định")
    void defaultsWhenNeverSaved() {
        when(settings.findAll()).thenReturn(Map.of());
        assertThat(service.list()).isEqualTo(FacebookQuickReplies.DEFAULTS);
    }

    @Test
    @DisplayName("UTC-FB-059: Đã lưu thì trả đúng các dòng, bỏ dòng trống; đã xóa hết thì trả rỗng")
    void savedLines() {
        when(settings.findAll()).thenReturn(Map.of(FacebookQuickReplies.KEY, "Câu 1\r\n\n  Câu 2  \n"));
        assertThat(service.list()).containsExactly("Câu 1", "Câu 2");

        when(settings.findAll()).thenReturn(Map.of(FacebookQuickReplies.KEY, ""));
        assertThat(service.list()).isEmpty();
    }

    @Test
    @DisplayName("UTC-FB-060: Đọc cài đặt lỗi thì vẫn trả câu mặc định")
    void defaultsOnError() {
        when(settings.findAll()).thenThrow(new RuntimeException("db down"));
        assertThat(service.list()).isEqualTo(FacebookQuickReplies.DEFAULTS);
    }

    @Test
    @DisplayName("UTC-FB-061: Chủ shop lưu: bỏ dòng trống, gộp khoảng trắng, bỏ câu trùng")
    void ownerSavesCleanList() {
        when(sessions.current()).thenReturn(account("OWNER"));
        List<String> saved = service.save(Arrays.asList("  Chào  bạn ", "", null, "Chào bạn", "Shop còn hàng"));
        assertThat(saved).containsExactly("Chào bạn", "Shop còn hàng");
        verify(settings).saveAll(Map.of(FacebookQuickReplies.KEY, "Chào bạn\nShop còn hàng"));
    }

    @Test
    @DisplayName("UTC-FB-062: Người nhà không được sửa câu nhắn nhanh (403)")
    void familyCannotSave() {
        when(sessions.current()).thenReturn(account("FAMILY_MEMBER"));
        assertThatThrownBy(() -> service.save(List.of("Câu")))
                .isInstanceOf(ApiException.class)
                .hasMessage("Chỉ chủ cửa hàng được sửa câu nhắn nhanh.");
        verify(settings, never()).saveAll(any());
    }

    @Test
    @DisplayName("UTC-FB-063: Quá 20 câu hoặc câu dài quá 500 ký tự thì báo lỗi, không lưu")
    void limits() {
        when(sessions.current()).thenReturn(account("OWNER"));
        List<String> tooMany = java.util.stream.IntStream.rangeClosed(1, 21).mapToObj(i -> "Câu " + i).toList();
        assertThatThrownBy(() -> service.save(tooMany)).hasMessage("Tối đa 20 câu nhắn nhanh.");
        assertThatThrownBy(() -> service.save(List.of("a".repeat(501))))
                .hasMessage("Mỗi câu nhắn nhanh tối đa 500 ký tự.");
        verify(settings, never()).saveAll(any());
    }
}
