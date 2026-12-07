package com.thors.module.account.repository;

import org.springframework.stereotype.Component;

/** Nhóm repository JPA của tài khoản, để AccountRepository / OtpRepository nhận một tham số. */
@Component
public record AccountJpa(UserJpaRepository users, AuditLogJpaRepository logs) {}
