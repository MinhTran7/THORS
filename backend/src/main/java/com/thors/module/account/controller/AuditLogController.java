package com.thors.module.account.controller;

import com.thors.module.account.dto.AuditLogViews.Filter;
import com.thors.module.account.service.AuditLogService;
import com.thors.security.SessionAccess;
import java.time.LocalDate;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.*;

/**
 * API NHẬT KÝ HỆ THỐNG /api/audit-logs/** — chỉ Admin (frontend: SystemLogPage).
 * Đọc bảng audit_log: ai làm gì, với tài khoản nào, lúc nào.
 */
@RestController
@RequestMapping("/api/audit-logs")
public class AuditLogController {
    private final AuditLogService service;
    private final SessionAccess sessions;

    public AuditLogController(AuditLogService service, SessionAccess sessions) {
        this.service = service;
        this.sessions = sessions;
    }

    /**
     * GET /api/audit-logs?q=&status=&action=&actorId=&targetId=&from=2026-10-01&to=2026-10-12&offset=420&page=0&size=20
     * Danh sách nhật ký có lọc và phân trang.
     *
     * @param q        từ khóa
     * @param status   lọc kết quả (thành công / thất bại)
     * @param action   lọc loại hành động, vd LOGIN
     * @param actorId  lọc người thực hiện
     * @param targetId lọc tài khoản bị ảnh hưởng
     * @param from     từ ngày (theo giờ người xem)
     * @param to       đến ngày
     * @param offset   chênh lệch múi giờ của người xem (phút, vd 420 = GMT+7)
     * @param page     trang (từ 0)
     * @param size     số dòng mỗi trang
     * @return một trang nhật ký
     */
    @GetMapping
    Object list(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String action,
            @RequestParam(required = false) Integer actorId,
            @RequestParam(required = false) Long targetId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "0") int offset,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return service.list(
                sessions.current(),
                new Filter(action, actorId, targetId, from, to, q, status, offset),
                page,
                size);
    }

    /**
     * GET /api/audit-logs/summary?from=2026-10-14&to=2026-11-05&offset=420 — số liệu cho các thẻ
     * thống kê trong khoảng ngày đang lọc; bỏ from/to là tính toàn bộ lịch sử.
     *
     * @param from   từ ngày
     * @param to     đến ngày
     * @param offset chênh lệch múi giờ của người xem (phút)
     * @return số liệu tổng hợp
     */
    @GetMapping("/summary")
    Object summary(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "0") int offset) {
        return service.summary(sessions.current(), from, to, offset);
    }

    /**
     * GET /api/audit-logs/actions — danh sách loại hành động có trong nhật ký (cho ô lọc).
     *
     * @return các loại hành động
     */
    @GetMapping("/actions")
    Object actions() {
        return service.actions(sessions.current());
    }
}