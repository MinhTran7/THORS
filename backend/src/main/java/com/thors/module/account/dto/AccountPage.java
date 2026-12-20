package com.thors.module.account.dto;

import java.util.List;

/**
 * Một trang danh sách tài khoản (GET /api/accounts).
 *
 * @param items      các tài khoản trong trang
 * @param page       trang hiện tại (từ 0)
 * @param size       số dòng mỗi trang
 * @param total      tổng số tài khoản khớp bộ lọc
 * @param totalPages tổng số trang
 */
public record AccountPage(
        List<AccountView> items, int page, int size, long total, int totalPages) {}