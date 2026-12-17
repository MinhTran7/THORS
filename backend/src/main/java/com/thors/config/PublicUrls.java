package com.thors.config;

import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Các địa chỉ web THORS được mở (vd. http://localhost:3000 và https://thors-shop.duckdns.org).
 * Đăng nhập Google/Facebook dùng địa chỉ trùng với trang người dùng đang mở, nên cùng một backend chạy được
 * cả trên localhost lẫn tên miền. Chỉ nhận địa chỉ có trong danh sách (không tin bừa header Host).
 */
@Component
public class PublicUrls {
  /** Proxy (nginx...) ghi tên miền gốc vào header này khi chuyển tiếp. */
  private static final String FORWARDED_HOST_HEADER = "X-Forwarded-Host";
  private static final String HOST_HEADER = "Host";
  private static final String LIST_SEPARATOR = ",";
  private static final String TRAILING_SLASHES = "/+$";

  private final List<String> urls;

  public PublicUrls(@Value("${thors.public-urls:}") String urls) {
    this.urls = Arrays.stream(urls.split(LIST_SEPARATOR))
        .map(String::trim)
        .filter(u -> !u.isEmpty())
        .map(u -> u.replaceAll(TRAILING_SLASHES, ""))
        .toList();
  }

  /** Địa chỉ trong danh sách khớp với trang đang mở; không khớp cái nào thì trả {@code fallback}. */
  public String baseFor(HttpServletRequest req, String fallback) {
    String host = firstValue(req.getHeader(FORWARDED_HOST_HEADER));
    if (host == null) host = firstValue(req.getHeader(HOST_HEADER));
    if (host != null) {
      for (String url : urls) {
        if (host.equalsIgnoreCase(authority(url))) return url;
      }
    }
    return fallback == null ? null : fallback.replaceAll(TRAILING_SLASHES, "");
  }

  /** Có địa chỉ nào trong danh sách khớp với trang đang mở không. */
  public boolean matches(HttpServletRequest req) {
    return baseFor(req, null) != null;
  }

  private static String firstValue(String header) {
    if (header == null || header.isBlank()) return null;
    return header.split(LIST_SEPARATOR)[0].trim().toLowerCase(Locale.ROOT);
  }

  /** "https://thors-shop.duckdns.org" → "thors-shop.duckdns.org"; "http://localhost:3000" → "localhost:3000". */
  private static String authority(String url) {
    var u = URI.create(url);
    return u.getPort() < 0 ? u.getHost() : u.getHost() + ":" + u.getPort();
  }
}
