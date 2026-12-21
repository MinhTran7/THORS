package com.thors.module.facebook.service;

import com.thors.common.ApiException;
import com.thors.module.account.entity.Account;
import com.thors.module.website.WebsiteSettingRepository;
import com.thors.security.SessionAccess;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/**
 * Câu nhắn nhanh của trang Bán hàng Facebook (các nút câu mẫu trên ô nhập tin Messenger), riêng với mẫu câu của
 * chat web. Lưu một dòng trong bảng khóa - giá trị website_setting (khóa {@link #KEY}, mỗi dòng một câu), nên không
 * cần thêm bảng / cột. Chưa từng lưu thì dùng 3 câu mặc định; chủ shop xóa hết thì không còn câu nào.
 */
@Service
public class FacebookQuickReplies {

    static final String KEY = "facebookQuickReplies";
    static final int MAX_ITEMS = 20;
    static final int MAX_LENGTH = 500;

    /** Câu mặc định (trước đây viết cứng trong trang Facebook). */
    public static final List<String> DEFAULTS = List.of(
            "Dạ chào bạn! THORS có thể hỗ trợ gì cho bạn ạ?",
            "Mẫu này bên shop đang có sẵn đủ Size và Màu nha bạn!",
            "Dạ bạn cho shop xin Số điện thoại và Địa chỉ nhận hàng nhé!");

    private final WebsiteSettingRepository settings;
    private final SessionAccess sessions;

    public FacebookQuickReplies(WebsiteSettingRepository settings, SessionAccess sessions) {
        this.settings = settings;
        this.sessions = sessions;
    }

    /** Danh sách câu nhắn nhanh hiện tại (đọc lỗi thì trả câu mặc định để màn hình vẫn dùng được). */
    public List<String> list() {
        try {
            Map<String, String> all = settings.findAll();
            return all.containsKey(KEY) ? lines(all.get(KEY)) : DEFAULTS;
        } catch (RuntimeException e) {
            return DEFAULTS;
        }
    }

    /**
     * Lưu lại toàn bộ danh sách (chỉ chủ shop). Bỏ dòng trống và câu trùng; tối đa {@link #MAX_ITEMS} câu, mỗi câu
     * tối đa {@link #MAX_LENGTH} ký tự. Trả về danh sách đã lưu.
     */
    public List<String> save(List<String> replies) {
        Account actor = sessions.current();
        if (!"OWNER".equals(actor.role())) {
            throw new ApiException(403, "FORBIDDEN", "Chỉ chủ cửa hàng được sửa câu nhắn nhanh.");
        }
        List<String> clean = replies == null ? List.of() : replies.stream()
                .map(s -> s == null ? "" : s.replaceAll("\\s+", " ").trim())
                .filter(s -> !s.isEmpty())
                .distinct()
                .toList();
        if (clean.size() > MAX_ITEMS) {
            throw new ApiException(400, "VALIDATION", "Tối đa " + MAX_ITEMS + " câu nhắn nhanh.");
        }
        for (String s : clean) {
            if (s.length() > MAX_LENGTH) {
                throw new ApiException(400, "VALIDATION", "Mỗi câu nhắn nhanh tối đa " + MAX_LENGTH + " ký tự.");
            }
        }
        settings.saveAll(Map.of(KEY, String.join("\n", clean)));
        return clean;
    }

    private static List<String> lines(String text) {
        if (text == null) return List.of();
        return Arrays.stream(text.split("\\r?\\n")).map(String::trim).filter(s -> !s.isEmpty()).toList();
    }
}
